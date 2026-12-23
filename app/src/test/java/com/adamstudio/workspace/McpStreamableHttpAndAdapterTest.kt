package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.McpAuthHeaderType
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpDiscoveredTool
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.formatMcpToolDisplayTitle
import com.adamstudio.workspace.data.model.isMcpMetaExecutionTool
import com.adamstudio.workspace.data.model.isMcpToolLikelyReadOnly
import com.adamstudio.workspace.data.model.sanitizeSecretInMcpText
import com.adamstudio.workspace.data.model.shouldRequireMcpApproval
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.McpStreamableHttpClient
import com.adamstudio.workspace.harness.core.DEFAULT_MUTATING_TOOLS
import com.adamstudio.workspace.harness.core.FunctionCallItem
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.core.SegmentKind
import com.adamstudio.workspace.harness.core.SegmentPartitioner
import com.adamstudio.workspace.harness.tools.McpDynamicToolBridge
import com.adamstudio.workspace.harness.tools.McpSchemaAdapter
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class McpStreamableHttpAndAdapterTest {

    private data class RecordedRequest(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun readRequestBody(request: Request): String {
        val body = request.body ?: return ""
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun createMockClient(
        recorded: MutableList<RecordedRequest>,
        handler: (RecordedRequest, Request) -> Response,
    ): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val headerMap = buildMap {
                for (i in 0 until req.headers.size) {
                    put(req.headers.name(i).lowercase(), req.headers.value(i))
                }
            }
            val rec = RecordedRequest(req.url.toString(), headerMap, readRequestBody(req))
            recorded.add(rec)
            handler(rec, req)
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    private fun jsonResponse(req: Request, code: Int, body: String, sessionId: String? = null): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .header("Content-Type", "application/json")
            .apply { if (sessionId != null) header("Mcp-Session-Id", sessionId) }
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun sseResponse(req: Request, body: String, sessionId: String? = null): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "text/event-stream")
            .apply { if (sessionId != null) header("Mcp-Session-Id", sessionId) }
            .body(body.toResponseBody("text/event-stream".toMediaType()))
            .build()
    }

    @Test
    fun testAndDiscover_sendsExactMcpContract_parsesSseAndPaginates_preservesDisabledFlag() = runBlocking {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val pageCounter = AtomicInteger(0)
        val mockHttp = createMockClient(recorded) { rec, req ->
            val json = JSONObject(rec.body)
            val method = json.optString("method")
            val id = json.optInt("id", 0)
            when (method) {
                "initialize" -> sseResponse(
                    req = req,
                    sessionId = "sess-composio-1",
                    body = """
                        : keep-alive

                        event: message
                        data: {"jsonrpc":"2.0","method":"notifications/progress","params":{}}

                        event: message
                        data: {"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"ComposioMCP"},"capabilities":{"tools":{}}}}

                    """.trimIndent(),
                )
                "notifications/initialized" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(202).message("Accepted")
                    .body("".toResponseBody(null)).build()
                "tools/list" -> {
                    val page = pageCounter.incrementAndGet()
                    if (page == 1) {
                        jsonResponse(
                            req,
                            200,
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", id)
                                .put(
                                    "result",
                                    JSONObject()
                                        .put("nextCursor", "cursor-2")
                                        .put(
                                            "tools",
                                            JSONArray()
                                                .put(
                                                    JSONObject()
                                                        .put("name", "GMAIL_FETCH_EMAILS")
                                                        .put("description", "Fetch Gmail inbox messages")
                                                        .put("inputSchema", JSONObject().put("type", "object"))
                                                        .put("annotations", JSONObject().put("readOnlyHint", true)),
                                                ),
                                        ),
                                ).toString(),
                        )
                    } else {
                        jsonResponse(
                            req,
                            200,
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", id)
                                .put(
                                    "result",
                                    JSONObject().put(
                                        "tools",
                                        JSONArray()
                                            .put(
                                                JSONObject()
                                                    .put("name", "GMAIL_FETCH_EMAILS") // duplicate must dedupe
                                                    .put("description", "dup"),
                                            )
                                            .put(
                                                JSONObject()
                                                    .put("name", "GMAIL_SEND_EMAIL")
                                                    .put("description", "Send an email")
                                                    .put("annotations", JSONObject().put("destructiveHint", true)),
                                            ),
                                    ),
                                ).toString(),
                        )
                    }
                }
                else -> jsonResponse(req, 400, """{"error":"unexpected $method"}""")
            }
        }

        val connector = McpConnectorConfig(
            id = "c1",
            name = "Composio",
            url = "https://connect.composio.dev/mcp",
            authHeaderType = McpAuthHeaderType.X_API_KEY,
            apiKey = "ak_secret_test_1234",
            discoveredTools = listOf(
                McpDiscoveredTool(name = "GMAIL_SEND_EMAIL", enabled = false),
            ),
        )
        val client = McpStreamableHttpClient(httpClient = mockHttp)
        val res = client.testAndDiscover(connector)

        assertTrue(res.ok)
        assertEquals("ComposioMCP", res.serverName)
        assertEquals("2025-03-26", res.protocolVersion)
        assertEquals(2, res.tools.size)
        assertTrue(res.tools.first { it.name == "GMAIL_FETCH_EMAILS" }.enabled)
        assertFalse(res.tools.first { it.name == "GMAIL_SEND_EMAIL" }.enabled)
        assertEquals(true, res.tools.first { it.name == "GMAIL_FETCH_EMAILS" }.readOnlyHint)
        assertEquals(true, res.tools.first { it.name == "GMAIL_SEND_EMAIL" }.destructiveHint)

        // Verify exact headers on initialize and tools/list
        val initReq = recorded[0]
        assertEquals("https://connect.composio.dev/mcp", initReq.url)
        assertEquals("ak_secret_test_1234", initReq.headers["x-api-key"])
        assertEquals("application/json, text/event-stream", initReq.headers["accept"])
        val listReq1 = recorded[2]
        assertEquals("sess-composio-1", listReq1.headers["mcp-session-id"])
        assertEquals("2025-03-26", listReq1.headers["mcp-protocol-version"])
    }

    @Test
    fun authHeaders_supportConsumerKeyBearerCustomAndNone() {
        fun buildHeaders(cfg: McpConnectorConfig): Map<String, String> {
            val b = Request.Builder().url("https://example.com/mcp")
            McpStreamableHttpClient.applyAuthHeader(b, cfg)
            val req = b.build()
            return buildMap {
                for (i in 0 until req.headers.size) put(req.headers.name(i).lowercase(), req.headers.value(i))
            }
        }
        val base = McpConnectorConfig(id = "1", name = "t", url = "https://example.com/mcp", apiKey = "tok_1234")
        assertEquals("tok_1234", buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.X_API_KEY))["x-api-key"])
        assertEquals("tok_1234", buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.X_CONSUMER_API_KEY))["x-consumer-api-key"])
        assertEquals("Bearer tok_1234", buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.BEARER))["authorization"])
        assertEquals("Bearer tok_1234", buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.BEARER, apiKey = "Bearer tok_1234"))["authorization"])
        assertEquals("tok_1234", buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.CUSTOM_HEADER, customHeaderName = "X-Custom-Key"))["x-custom-key"])
        assertTrue(buildHeaders(base.copy(authHeaderType = McpAuthHeaderType.NONE)).isEmpty())
    }

    @Test
    fun errorPaths_redactSecrets_andRejectInvalidUrlsAndHeaders() = runBlocking {
        val secret = "ck_super_secret_9988"
        val mockHttp = createMockClient(CopyOnWriteArrayList()) { _, req ->
            jsonResponse(req, 401, """{"error":"Invalid key $secret"}""")
        }
        val client = McpStreamableHttpClient(httpClient = mockHttp)
        val res = client.testAndDiscover(
            McpConnectorConfig(
                id = "c-err",
                name = "Composio",
                url = "https://connect.composio.dev/mcp",
                authHeaderType = McpAuthHeaderType.X_CONSUMER_API_KEY,
                apiKey = secret,
            ),
        )
        assertFalse(res.ok)
        val errMsg = res.errorMessage.orEmpty()
        assertTrue(errMsg.contains("401"))
        assertFalse(errMsg.contains(secret))
        assertTrue(errMsg.contains("[REDACTED]"))

        // Invalid URL & header injection
        val badUrl = client.testAndDiscover(McpConnectorConfig(id = "u", name = "u", url = "file:///etc/passwd"))
        assertFalse(badUrl.ok)
        val badHeader = client.testAndDiscover(
            McpConnectorConfig(
                id = "h",
                name = "h",
                url = "https://example.com/mcp",
                authHeaderType = McpAuthHeaderType.CUSTOM_HEADER,
                customHeaderName = "X-Bad\r\nInject",
            ),
        )
        assertFalse(badHeader.ok)
        assertEquals("hi [REDACTED]", sanitizeSecretInMcpText("hi $secret", secret))
    }

    @Test
    fun callTool_reinitializesOnceOnExpiredSession404_andSurfacesIsError() = runBlocking {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val initCount = AtomicInteger(0)
        val callCount = AtomicInteger(0)
        val mockHttp = createMockClient(recorded) { rec, req ->
            val json = JSONObject(rec.body)
            val id = json.optInt("id", 0)
            when (json.optString("method")) {
                "initialize" -> {
                    val n = initCount.incrementAndGet()
                    jsonResponse(
                        req,
                        200,
                        """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"S"}}}""",
                        sessionId = "sid-$n",
                    )
                }
                "notifications/initialized" -> jsonResponse(req, 202, "")
                "tools/call" -> {
                    val c = callCount.incrementAndGet()
                    if (c == 1) {
                        jsonResponse(req, 404, """{"error":"Session expired"}""")
                    } else if (c == 2) {
                        jsonResponse(
                            req,
                            200,
                            """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"Unread: 3 invoices"}]}}""",
                        )
                    } else {
                        jsonResponse(
                            req,
                            200,
                            """{"jsonrpc":"2.0","id":$id,"result":{"isError":true,"content":[{"type":"text","text":"Quota exceeded"}]}}""",
                        )
                    }
                }
                else -> jsonResponse(req, 400, "{}")
            }
        }
        val cfg = McpConnectorConfig(id = "c-reinit", name = "Composio", url = "https://connect.composio.dev/mcp", apiKey = "k_1234")
        val client = McpStreamableHttpClient(httpClient = mockHttp)

        val okRes = client.callTool(cfg, "GMAIL_FETCH_EMAILS", JSONObject().put("max", 3))
        assertTrue(okRes.ok)
        assertEquals("Unread: 3 invoices", okRes.text)
        assertEquals(2, initCount.get())
        assertEquals(2, callCount.get())

        val errRes = client.callTool(cfg, "GMAIL_FETCH_EMAILS", JSONObject())
        assertFalse(errRes.ok)
        assertTrue(errRes.isError)
        assertEquals("Quota exceeded", errRes.errorMessage)
    }

    @Test
    fun schemaAdapter_sanitizesForGemini_enforcesNamesMaxCapAndDisabledState() {
        val rawSchema = """
            {
              "${"$"}schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "query": { "type": ["string", "null"], "description": "Search query", "default": "" },
                "limit": { "anyOf": [{"type": "integer"}, {"type": "null"}] },
                "tags": { "type": "array", "items": { "type": "string" } },
                "status": { "type": "string", "enum": ["open", "closed"] }
              },
              "required": ["query", "nonexistent_field"]
            }
        """.trimIndent()
        val clean = McpSchemaAdapter.sanitizeInputSchemaForGemini(rawSchema)
        assertEquals("OBJECT", clean.getString("type"))
        assertFalse(clean.has("\$schema"))
        assertFalse(clean.has("additionalProperties"))
        val props = clean.getJSONObject("properties")
        assertEquals("STRING", props.getJSONObject("query").getString("type"))
        assertTrue(props.getJSONObject("query").getBoolean("nullable"))
        assertFalse(props.getJSONObject("query").has("default"))
        assertEquals("INTEGER", props.getJSONObject("limit").getString("type"))
        assertTrue(props.getJSONObject("limit").getBoolean("nullable"))
        assertEquals("ARRAY", props.getJSONObject("tags").getString("type"))
        assertEquals("STRING", props.getJSONObject("tags").getJSONObject("items").getString("type"))
        assertEquals(2, props.getJSONObject("status").getJSONArray("enum").length())
        // required filtered to present properties only
        assertEquals(1, clean.getJSONArray("required").length())
        assertEquals("query", clean.getJSONArray("required").getString(0))

        // Long & colliding tool names remain valid <= 64 chars and unique
        val n1 = McpSchemaAdapter.toGeminiFunctionName("conn-1", "VERY_LONG_TOOL_NAME_WITH_SPECIAL-CHARS/AND.DOTS_1234567890_ABCDEFGH")
        val n2 = McpSchemaAdapter.toGeminiFunctionName("conn-2", "VERY_LONG_TOOL_NAME_WITH_SPECIAL-CHARS/AND.DOTS_1234567890_ABCDEFGH", setOf(n1))
        assertTrue(n1.length <= 64)
        assertTrue(n2.length <= 64)
        assertTrue(n1.matches(Regex("^mcp_[a-z0-9_]+$")))
        assertNotEquals(n1, n2)

        // Bindings respect connector.enabled, tool.enabled, and maxExposedTools
        val connectors = listOf(
            McpConnectorConfig(
                id = "a",
                name = "Composio",
                url = "https://connect.composio.dev/mcp",
                enabled = true,
                maxExposedTools = 1,
                discoveredTools = listOf(
                    McpDiscoveredTool("DISABLED_TOOL", enabled = false),
                    McpDiscoveredTool("COMPOSIO_SEARCH_TOOLS", enabled = true),
                    McpDiscoveredTool("GMAIL_SEND_EMAIL", enabled = true),
                ),
            ),
            McpConnectorConfig(
                id = "b",
                name = "Off",
                url = "https://off.example/mcp",
                enabled = false,
                discoveredTools = listOf(McpDiscoveredTool("LIST_ITEMS")),
            ),
        )
        val bindings = McpSchemaAdapter.buildBindings(connectors)
        assertEquals(1, bindings.size)
        assertEquals("COMPOSIO_SEARCH_TOOLS", bindings[0].tool.name)
        assertTrue(bindings[0].isReadOnly)
        assertTrue(McpSchemaAdapter.buildPromptSection(connectors, bindings).contains("Composio"))
    }

    @Test
    fun readOnlyClassifier_andBridgeApprovalAndPartitioning_workSafely() = runBlocking {
        assertTrue(isMcpToolLikelyReadOnly(McpDiscoveredTool("COMPOSIO_SEARCH_TOOLS")))
        assertTrue(isMcpToolLikelyReadOnly(McpDiscoveredTool("GMAIL_FETCH_EMAILS")))
        assertFalse(isMcpToolLikelyReadOnly(McpDiscoveredTool("COMPOSIO_MULTI_EXECUTE_TOOL")))
        assertFalse(isMcpToolLikelyReadOnly(McpDiscoveredTool("GMAIL_SEND_EMAIL")))
        assertFalse(isMcpToolLikelyReadOnly(McpDiscoveredTool("UNKNOWN_CUSTOM_OP"))) // conservative default
        assertFalse(isMcpToolLikelyReadOnly(McpDiscoveredTool("GMAIL_FETCH_EMAILS", destructiveHint = true)))
        assertTrue(isMcpToolLikelyReadOnly(McpDiscoveredTool("CUSTOM_QUERY", readOnlyHint = true)))

        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val mockHttp = createMockClient(recorded) { rec, req ->
            val json = JSONObject(rec.body)
            val id = json.optInt("id", 0)
            when (json.optString("method")) {
                "initialize" -> jsonResponse(req, 200, """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26"}}""")
                "notifications/initialized" -> jsonResponse(req, 202, "")
                "tools/call" -> jsonResponse(
                    req,
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"OK-SENT"}]}}""",
                )
                else -> jsonResponse(req, 400, "{}")
            }
        }
        val connector = McpConnectorConfig(
            id = "c1",
            name = "Composio",
            url = "https://connect.composio.dev/mcp",
            confirmWriteActions = true,
            discoveredTools = listOf(
                McpDiscoveredTool("GMAIL_FETCH_EMAILS"),
                McpDiscoveredTool("GMAIL_SEND_EMAIL"),
            ),
        )
        val bindings = McpSchemaAdapter.buildBindings(listOf(connector))
        val readBinding = bindings.first { it.tool.name == "GMAIL_FETCH_EMAILS" }
        val writeBinding = bindings.first { it.tool.name == "GMAIL_SEND_EMAIL" }

        // Partitioning: read-only runs READ_PARALLEL, write runs SEQUENTIAL
        val segs = SegmentPartitioner.partition(
            listOf(
                FunctionCallItem(readBinding.geminiFunctionName, JSONObject()),
                FunctionCallItem(readBinding.geminiFunctionName, JSONObject().put("q", "a")),
                FunctionCallItem(writeBinding.geminiFunctionName, JSONObject()),
            ),
            bindings,
        )
        assertEquals(2, segs.size)
        assertEquals(SegmentKind.READ_PARALLEL, segs[0].first)
        assertEquals(SegmentKind.SEQUENTIAL, segs[1].first)

        // MCP tools must NOT be cacheable or inside DEFAULT_MUTATING_TOOLS (web build gate false-positive guard)
        assertFalse(HarnessToolRegistry.isCacheableReadOnlyTool(readBinding.geminiFunctionName, JSONObject()))
        assertFalse(readBinding.geminiFunctionName in DEFAULT_MUTATING_TOOLS)
        assertFalse(writeBinding.geminiFunctionName in DEFAULT_MUTATING_TOOLS)
        assertFalse(HarnessToolRegistry.requiresFreshVmBeforeExecution(writeBinding.geminiFunctionName, JSONObject()))

        val dummyRuntime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = ConcurrentHashMap.newKeySet(),
            mcpClient = McpStreamableHttpClient(httpClient = mockHttp),
        )

        // Write tool without approver MUST refuse execution
        val noUiCtx = HarnessToolContext(
            runtime = dummyRuntime,
            workspace = null,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = com.adamstudio.workspace.data.model.AppSettings(),
            mcpConnectors = listOf(connector),
            mcpToolBindings = bindings,
            onRequestMcpApproval = null,
        )
        val noUiRes = McpDynamicToolBridge.execute(writeBinding, JSONObject().put("to", "a@b.com"), noUiCtx)
        assertFalse(noUiRes.ok)
        assertEquals(0, recorded.size)

        // Denied approval MUST NOT call MCP server
        var capturedReq: McpPendingApproval? = null
        val deniedRes = McpDynamicToolBridge.execute(
            writeBinding,
            JSONObject().put("to", "a@b.com"),
            noUiCtx.copy(onRequestMcpApproval = { req -> capturedReq = req; false }),
        )
        assertFalse(deniedRes.ok)
        assertEquals("GMAIL_SEND_EMAIL", capturedReq?.toolName)
        assertEquals(0, recorded.size)

        // Approved write call executes cleanly
        val allowedRes = HarnessToolRegistry.executeTool(
            writeBinding.geminiFunctionName,
            JSONObject().put("to", "a@b.com"),
            noUiCtx.copy(onRequestMcpApproval = { true }),
        )
        assertTrue(allowedRes.ok)
        assertEquals("OK-SENT", allowedRes.json.getString("result"))
        assertNull(allowedRes.json.optString("error").takeIf { it.isNotBlank() })

        // Tool in alwaysAllowedTools executes cleanly WITHOUT invoking approver (even when null)
        val trustedConnector = connector.copy(alwaysAllowedTools = setOf("GMAIL_SEND_EMAIL"))
        val trustedBindings = McpSchemaAdapter.buildBindings(listOf(trustedConnector))
        val trustedWriteBinding = trustedBindings.first { it.tool.name == "GMAIL_SEND_EMAIL" }
        val trustedRes = McpDynamicToolBridge.execute(
            trustedWriteBinding,
            JSONObject().put("to", "a@b.com"),
            noUiCtx.copy(
                mcpConnectors = listOf(trustedConnector),
                mcpToolBindings = trustedBindings,
                onRequestMcpApproval = null,
            ),
        )
        assertTrue(trustedRes.ok)
        assertEquals("OK-SENT", trustedRes.json.getString("result"))
    }

    @Test
    fun approvalPolicy_metaDetector_andDisplayTitleFormatter_handleAllBranches() {
        val readTool = McpDiscoveredTool("GMAIL_FETCH_EMAILS")
        val writeTool = McpDiscoveredTool("GMAIL_SEND_EMAIL")
        val base = McpConnectorConfig(
            id = "c1",
            name = "Composio",
            url = "https://connect.composio.dev/mcp",
            confirmWriteActions = true,
            alwaysAllowedTools = emptySet(),
        )
        assertFalse(shouldRequireMcpApproval(base, readTool))
        assertTrue(shouldRequireMcpApproval(base, writeTool))
        assertFalse(shouldRequireMcpApproval(base.copy(confirmWriteActions = false), writeTool))
        assertFalse(shouldRequireMcpApproval(base.copy(alwaysAllowedTools = setOf("GMAIL_SEND_EMAIL")), writeTool))
        // Different tool in alwaysAllowedTools must still require approval
        assertTrue(shouldRequireMcpApproval(base.copy(alwaysAllowedTools = setOf("GMAIL_CREATE_DRAFT")), writeTool))

        assertTrue(isMcpMetaExecutionTool("COMPOSIO_MULTI_EXECUTE_TOOL"))
        assertTrue(isMcpMetaExecutionTool("composio_manage_connections"))
        assertTrue(isMcpMetaExecutionTool("COMPOSIO_REMOTE_WORKBENCH"))
        assertTrue(isMcpMetaExecutionTool("RUN_COMPOSIO_ACTION"))
        assertFalse(isMcpMetaExecutionTool("GMAIL_SEND_EMAIL"))
        assertFalse(isMcpMetaExecutionTool("GMAIL_FETCH_EMAILS"))

        assertEquals("Gmail" to "Send Email", formatMcpToolDisplayTitle("GMAIL_SEND_EMAIL"))
        assertEquals("Google Sheets" to "Append Row", formatMcpToolDisplayTitle("GOOGLESHEETS_APPEND_ROW"))
        assertEquals("Composio" to "Multi Execute Tool", formatMcpToolDisplayTitle("COMPOSIO_MULTI_EXECUTE_TOOL"))
        assertEquals("Custom" to "Do Thing", formatMcpToolDisplayTitle("CUSTOM_DO_THING"))
        assertEquals("MCP" to "Ping", formatMcpToolDisplayTitle("ping"))
        assertEquals("MCP" to "Tool", formatMcpToolDisplayTitle("   "))
    }

    @Test
    fun sseNotificationOnly_andMissingResult_failExplicitly() = runBlocking {
        // Direct parser guard: SSE stream with only notifications must return null
        val notifOnlySse = """
            event: message
            data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":1}}

        """.trimIndent()
        assertNull(
            McpStreamableHttpClient.parseJsonRpcPayload(
                rawBody = notifOnlySse,
                contentType = "text/event-stream",
                expectedId = 42,
            ),
        )

        val cfg = McpConnectorConfig(
            id = "c-sse-drop",
            name = "Flaky MCP",
            url = "https://example.com/mcp",
        )

        // 1) initialize returns SSE notifications only -> must fail explicitly
        val dropClient = McpStreamableHttpClient(
            httpClient = createMockClient(CopyOnWriteArrayList()) { _, req ->
                sseResponse(req, notifOnlySse, sessionId = "s-drop")
            },
        )
        val dropRes = dropClient.testAndDiscover(cfg)
        assertFalse(dropRes.ok)
        assertFalse(dropRes.errorMessage.isNullOrBlank())

        // 2) initialize returns JSON without "result" field -> must fail explicitly
        val noResultInitClient = McpStreamableHttpClient(
            httpClient = createMockClient(CopyOnWriteArrayList()) { rec, req ->
                val id = JSONObject(rec.body).optInt("id", 0)
                jsonResponse(req, 200, """{"jsonrpc":"2.0","id":$id}""")
            },
        )
        val noResultInitRes = noResultInitClient.testAndDiscover(cfg)
        assertFalse(noResultInitRes.ok)
        assertTrue(noResultInitRes.errorMessage.orEmpty().contains("result"))

        // 3) tools/call returns JSON without "result" field -> must fail explicitly
        val noResultCallClient = McpStreamableHttpClient(
            httpClient = createMockClient(CopyOnWriteArrayList()) { rec, req ->
                val json = JSONObject(rec.body)
                val id = json.optInt("id", 0)
                when (json.optString("method")) {
                    "initialize" -> jsonResponse(
                        req,
                        200,
                        """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26"}}""",
                    )
                    "notifications/initialized" -> jsonResponse(req, 202, "")
                    "tools/call" -> jsonResponse(req, 200, """{"jsonrpc":"2.0","id":$id}""")
                    else -> jsonResponse(req, 400, "{}")
                }
            },
        )
        val noResultCallRes = noResultCallClient.callTool(cfg, "GMAIL_FETCH_EMAILS", JSONObject())
        assertFalse(noResultCallRes.ok)
        assertTrue(noResultCallRes.isError)
        assertTrue(noResultCallRes.errorMessage.orEmpty().contains("result"))
    }
}
