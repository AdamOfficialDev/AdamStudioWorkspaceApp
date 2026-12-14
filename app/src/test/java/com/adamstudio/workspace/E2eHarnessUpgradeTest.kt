package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildE2eVerificationRunnerJs
import com.adamstudio.workspace.data.remote.executeAgentTool
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class E2eHarnessUpgradeTest {

    @Test
    fun buildE2eVerificationRunnerJs_includesRichStepsAssertionsChainedApiAndVisibleLocators() {
        val jsBrowser = buildE2eVerificationRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            apiBaseUrl = "http://127.0.0.1:3001",
            stepsJson = JSONArray().put(JSONObject().put("type", "reload")).toString(),
            assertionsJson = JSONArray().put(JSONObject().put("type", "elementCount").put("selector", ".card").put("expected", ">=2")).toString(),
            apiChecksJson = JSONArray().put(JSONObject().put("method", "POST").put("path", "/api/auth").put("extract", JSONObject().put("token", "data.token"))).toString(),
            vpJson = """["desktop","mobile"]""",
            runBrowser = true,
        )
        assertTrue(jsBrowser.contains("pickFirstVisible"))
        assertTrue(jsBrowser.contains("t === 'reload'"))
        assertTrue(jsBrowser.contains("t === 'goto'"))
        assertTrue(jsBrowser.contains("t === 'wait_for'"))
        assertTrue(jsBrowser.contains("type === 'elementCount'"))
        assertTrue(jsBrowser.contains("type === 'hasClass'"))
        assertTrue(jsBrowser.contains("type === 'attributeEquals'"))
        assertTrue(jsBrowser.contains("isJsonSubsetMatch"))
        assertTrue(jsBrowser.contains("interpolateTemplate"))
        assertTrue(jsBrowser.contains("const runBrowser = true;"))

        val jsApiOnly = buildE2eVerificationRunnerJs(
            targetUrl = "http://127.0.0.1:8000/",
            apiBaseUrl = "http://127.0.0.1:8000",
            stepsJson = "[]",
            assertionsJson = "[]",
            apiChecksJson = JSONArray().put(JSONObject().put("method", "GET").put("path", "/health")).toString(),
            runBrowser = false,
        )
        assertTrue(jsApiOnly.contains("const runBrowser = false;"))
    }

    @Test
    fun sandboxE2eVerify_supportsApiOnlyFastModeDomFailureEnforcementAndAutoServerLogs() = runBlocking {
        val executedCommands = mutableListOf<String>()
        var e2eMockPayload = JSONObject()
            .put("ok", true)
            .put("browserRan", false)
            .put("viewportsTested", JSONArray())
            .put("results", JSONArray().put(JSONObject().put("kind", "api").put("target", "GET /health").put("passed", true).put("detail", "status=200")))
            .put("consoleErrors", JSONArray())
            .put("pageErrors", JSONArray())
            .put("httpErrors", JSONArray())
            .put("actionErrors", JSONArray())
            .toString()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/sandbox/sb-e2e") -> """{"id":"sb-e2e","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-e2e"}"""
                    url.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                        executedCommands.add(cmd)
                        when {
                            cmd.contains("__ALIVE__") ->
                                JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                            cmd.contains("base64 -d | python3 -") -> {
                                val logJson = JSONObject()
                                    .put("ok", true)
                                    .put("devLogTail", "TypeError: Cannot read properties of undefined at /api/orders")
                                    .put("extraLogs", JSONObject())
                                    .put("serverAlive", true)
                                    .put("activePids", JSONArray().put("888"))
                                    .put("listeningPorts", JSONArray().put(5173).put(3001))
                                    .toString()
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_LOG_JSON_START__\n$logJson\n__ADAM_LOG_JSON_END__").toString()
                            }
                            else ->
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_E2E_START__\n$e2eMockPayload\n__ADAM_E2E_END__").toString()
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val ws = VirtualWorkspace(projectId = "p-e2e", daytonaSandboxId = "sb-e2e")

        // 1. Fail fast when header has CRLF even if steps are present (0 process/execute calls)
        val badHeaderRes = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("steps", JSONArray().put(JSONObject().put("type", "reload")))
                .put(
                    "apiChecks",
                    JSONArray().put(
                        JSONObject()
                            .put("method", "GET")
                            .put("path", "/api/items")
                            .put("headers", JSONObject().put("X-Test", "bad\r\ninjection")),
                    ),
                ),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-test"),
            latestUserPrompt = "uji",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(badHeaderRes.ok)
        assertEquals(0, executedCommands.size)

        // 2. API-only auto mode skips Playwright installation & sets browserRan = false
        val apiOnlyRes = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("apiPort", 8000)
                .put(
                    "apiChecks",
                    JSONArray().put(
                        JSONObject()
                            .put("method", "POST")
                            .put("path", "/api/login")
                            .put("jsonBody", """{"email":"a@b.com"}""")
                            .put("jsonHasKeys", JSONArray().put("token"))
                            .put("extract", JSONObject().put("authToken", "token")),
                    ),
                ),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-test"),
            latestUserPrompt = "uji api",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(apiOnlyRes.ok)
        assertFalse(apiOnlyRes.json.getBoolean("browserRan"))
        assertTrue(executedCommands.any { it.contains("127.0.0.1:8000") })
        assertFalse(executedCommands.any { it.contains("PLAYWRIGHT_CHROMIUM_INSTALL_FAILED") })

        // 3. failOnDomIssues enforces horizontalOverflowPx/brokenImageCount & attaches serverLogTail on API failure
        e2eMockPayload = JSONObject()
            .put("ok", true)
            .put("browserRan", true)
            .put("viewportsTested", JSONArray().put("desktop").put("mobile"))
            .put(
                "results",
                JSONArray()
                    .put(JSONObject().put("kind", "assertion").put("target", "[mobile] selectorVisible:.card").put("passed", true).put("detail", "OK"))
                    .put(JSONObject().put("kind", "api").put("target", "GET /api/orders").put("passed", false).put("detail", "status=500")),
            )
            .put("consoleErrors", JSONArray())
            .put("pageErrors", JSONArray())
            .put("httpErrors", JSONArray().put("500 http://127.0.0.1:5173/api/orders"))
            .put("actionErrors", JSONArray())
            .put("brokenImageCount", 1)
            .put("horizontalOverflowPx", 24)
            .put("clsScore", 0.05)
            .toString()

        val domFailRes = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("viewports", JSONArray().put("desktop").put("mobile"))
                .put("assertions", JSONArray().put(JSONObject().put("type", "selectorVisible").put("selector", ".card"))),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-test"),
            latestUserPrompt = "uji ui",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(domFailRes.ok)
        assertTrue(domFailRes.json.getBoolean("browserRan"))
        assertTrue(domFailRes.json.optString("serverLogTail").contains("TypeError: Cannot read properties of undefined"))
        assertEquals(2, domFailRes.json.getJSONArray("listeningPorts").length())
    }

    @Test
    fun guardsAndDeclarationsReflectApiOnlyModeAndUpgradedE2eSchema() {
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file")
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        assertTrue(tracker.wroteUiFilesInRun)
        assertFalse(tracker.browserQaPassedInRun)

        // API-only E2E must NOT satisfy UI browser QA requirement
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("mode", "api_only"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", false)),
            mutating,
        )
        assertTrue(tracker.e2ePassedInRun)
        assertFalse(tracker.browserQaPassedInRun)

        // Full browser E2E with clean DOM DOES satisfy browser QA requirement
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("mode", "full"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("brokenImageCount", 0)
                    .put("horizontalOverflowPx", 0)
                    .put("clippedElementCount", 0),
            ),
            mutating,
        )
        assertTrue(tracker.browserQaPassedInRun)

        val scratchpad = AgentWorkingScratchpad()
        scratchpad.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("mode", "api_only"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", false).put("summary", "E2E LOLOS (API-Only)")),
            VirtualWorkspace(),
        )
        assertTrue(scratchpad.renderCompactBlock().contains("E2E-API=PASS"))

        val e2eDecl = buildDaytonaDeclarations().first { it.getString("name") == "sandbox_e2e_verify" }
        val props = e2eDecl.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("mode"))
        assertTrue(props.has("viewports"))
        assertTrue(props.has("failOnDomIssues"))
        assertTrue(props.has("stopOnActionError"))
        val stepProps = props.getJSONObject("steps").getJSONObject("items").getJSONObject("properties")
        assertTrue(stepProps.has("assertType"))
        assertTrue(stepProps.has("expected"))
        val stepEnums = stepProps.getJSONObject("type").getJSONArray("enum")
        val stepList = (0 until stepEnums.length()).map { stepEnums.getString(it) }
        assertTrue("reload" in stepList)
        assertTrue("goto" in stepList)
        assertTrue("wait_for" in stepList)
        assertTrue("assert" in stepList)
        val apiProps = props.getJSONObject("apiChecks").getJSONObject("items").getJSONObject("properties")
        assertTrue(apiProps.has("headers"))
        assertTrue(apiProps.has("jsonHasKeys"))
        assertTrue(apiProps.has("jsonContains"))
        assertTrue(apiProps.has("extract"))
    }

    @Test
    fun e2eUpgrades_coverGradientWcag_interleavedAssert_cookieJar_runIsolation_andDualPortProbe() = runBlocking {
        // 1. JS runner has gradient parser, interleaved assert, stopOnActionError, cookieJar, and runId isolation
        val js = buildE2eVerificationRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            apiBaseUrl = "http://127.0.0.1:8080",
            stepsJson = JSONArray()
                .put(JSONObject().put("type", "fill").put("selector", "#email").put("value", "user_{{viewport}}_{{runId}}@test.dev"))
                .put(JSONObject().put("type", "assert").put("assertType", "textVisible").put("text", "OK"))
                .toString(),
            assertionsJson = "[]",
            apiChecksJson = JSONArray().put(JSONObject().put("method", "POST").put("path", "/api/session")).toString(),
            vpJson = """["desktop","mobile"]""",
            runBrowser = true,
            stopOnActionError = true,
        )
        assertTrue(js.contains("parseGradientAvg"))
        assertTrue(js.contains("bg.unknown"))
        assertTrue(js.contains("runSingleAssertion"))
        assertTrue(js.contains("t === 'assert'"))
        assertTrue(js.contains("if (stopOnActionError) break;"))
        assertTrue(js.contains("const cookieJar = {};"))
        assertTrue(js.contains("storeSetCookies"))
        assertTrue(js.contains("viewport: vpName"))

        // 2. Fullstack probe checks BOTH frontend port (5173) and distinct backend apiPort (8080)
        val executedCommands = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/sandbox/sb-dual") -> """{"id":"sb-dual","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-dual"}"""
                    url.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                        executedCommands.add(cmd)
                        when {
                            cmd.contains("__ALIVE__") ->
                                JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                            else -> {
                                val okPayload = JSONObject()
                                    .put("ok", true)
                                    .put("browserRan", true)
                                    .put("viewportsTested", JSONArray().put("desktop"))
                                    .put("results", JSONArray())
                                    .put("consoleErrors", JSONArray())
                                    .put("pageErrors", JSONArray())
                                    .put("httpErrors", JSONArray())
                                    .put("actionErrors", JSONArray())
                                    .toString()
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_E2E_START__\n$okPayload\n__ADAM_E2E_END__").toString()
                            }
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val res = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("port", 5173)
                .put("apiPort", 8080)
                .put("mode", "full")
                .put("stopOnActionError", true)
                .put(
                    "steps",
                    JSONArray()
                        .put(JSONObject().put("type", "assert").put("assertType", "selectorVisible").put("selector", "#app")),
                ),
            workspace = VirtualWorkspace(projectId = "p-dual", daytonaSandboxId = "sb-dual"),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-test"),
            latestUserPrompt = "uji fullstack",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(res.ok)
        val probeCmd = executedCommands.first { it.contains("__ALIVE__") }
        assertTrue("Probe should check frontend port 5173", probeCmd.contains("5173"))
        assertTrue("Probe should check distinct backend apiPort 8080", probeCmd.contains("8080"))

        // 3. Expanded interactive flow detector picks up axios, useMutation, and express router.post
        val mutating = setOf("workspace_write_file")
        listOf(
            "src/hooks/useOrder.ts" to "export const m = useMutation(() => axios.post('/orders', data));",
            "server/orders.ts" to "router.post('/orders', (req, res) => res.json({ ok: true }));",
            "backend/main.py" to "@app.post('/items')\ndef create_item(): return {'ok': True}",
        ).forEach { (path, snippet) ->
            val tracker = BehavioralVerificationTracker()
            tracker.recordToolOutcome(
                "workspace_write_file",
                JSONObject().put("path", path).put("content", snippet),
                AgentToolResult(true, JSONObject().put("ok", true)),
                mutating,
            )
            assertTrue("Expected interactive code detection for $path", tracker.wroteInteractiveCodeInRun)
        }
    }
}
