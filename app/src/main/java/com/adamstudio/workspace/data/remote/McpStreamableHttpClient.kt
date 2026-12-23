package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.McpAuthHeaderType
import com.adamstudio.workspace.data.model.McpCallResult
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.McpDiscoveredTool
import com.adamstudio.workspace.data.model.sanitizeSecretInMcpText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private data class McpSessionEntry(
    val fingerprint: String,
    val sessionId: String?,
    val protocolVersion: String,
    val serverName: String,
)

/**
 * Streamable HTTP client for the Model Context Protocol (MCP), revision `2025-03-26`.
 * Supports both `application/json` and `text/event-stream` (SSE) JSON-RPC responses,
 * session negotiation via `Mcp-Session-Id`, cursor pagination for `tools/list`,
 * and single automatic re-initialization on expired sessions.
 */
class McpStreamableHttpClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet(),
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val requestCounter = AtomicInteger(1)
    private val sessionCache = ConcurrentHashMap<String, McpSessionEntry>()

    fun clearSession(connectorId: String) {
        sessionCache.remove(connectorId)
    }

    fun clearAllSessions() {
        sessionCache.clear()
    }

    fun cancelActiveCalls() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    suspend fun testAndDiscover(connector: McpConnectorConfig): McpConnectorTestResult = withContext(Dispatchers.IO) {
        val urlErr = validateEndpointUrl(connector.url)
        if (urlErr != null) {
            return@withContext McpConnectorTestResult(ok = false, errorMessage = urlErr)
        }
        val headerErr = validateHeaderConfig(connector)
        if (headerErr != null) {
            return@withContext McpConnectorTestResult(ok = false, errorMessage = headerErr)
        }

        clearSession(connector.id)
        val initResult = initializeSession(connector)
        if (initResult.isFailure) {
            val msg = sanitizeSecretInMcpText(
                initResult.exceptionOrNull()?.message ?: "Gagal initialize MCP server",
                connector.apiKey,
            )
            return@withContext McpConnectorTestResult(ok = false, errorMessage = msg)
        }
        val session = initResult.getOrThrow()

        val toolsResult = fetchAllTools(connector, session)
        if (toolsResult.isFailure) {
            val msg = sanitizeSecretInMcpText(
                toolsResult.exceptionOrNull()?.message ?: "Gagal mengambil daftar tool MCP",
                connector.apiKey,
            )
            return@withContext McpConnectorTestResult(
                ok = false,
                serverName = session.serverName,
                protocolVersion = session.protocolVersion,
                errorMessage = msg,
            )
        }

        val existingEnabledByName = connector.discoveredTools.associate { it.name to it.enabled }
        val mergedTools = toolsResult.getOrThrow().map { tool ->
            tool.copy(enabled = existingEnabledByName[tool.name] ?: true)
        }

        McpConnectorTestResult(
            ok = true,
            serverName = session.serverName,
            protocolVersion = session.protocolVersion,
            tools = mergedTools,
        )
    }

    suspend fun callTool(
        connector: McpConnectorConfig,
        toolName: String,
        arguments: JSONObject,
    ): McpCallResult = withContext(Dispatchers.IO) {
        val urlErr = validateEndpointUrl(connector.url)
        if (urlErr != null) {
            return@withContext McpCallResult(ok = false, isError = true, errorMessage = urlErr)
        }
        val headerErr = validateHeaderConfig(connector)
        if (headerErr != null) {
            return@withContext McpCallResult(ok = false, isError = true, errorMessage = headerErr)
        }

        val fp = sessionFingerprint(connector)
        val cached = sessionCache[connector.id]?.takeIf { it.fingerprint == fp }
        val session = if (cached != null) {
            cached
        } else {
            val initRes = initializeSession(connector)
            if (initRes.isFailure) {
                val msg = sanitizeSecretInMcpText(
                    initRes.exceptionOrNull()?.message ?: "Gagal terhubung ke MCP server",
                    connector.apiKey,
                )
                return@withContext McpCallResult(ok = false, isError = true, errorMessage = msg)
            }
            initRes.getOrThrow()
        }

        val firstAttempt = executeToolCallOnce(connector, session, toolName, arguments)
        val finalAttempt = if (firstAttempt.shouldReinitialize) {
            clearSession(connector.id)
            val reinit = initializeSession(connector)
            if (reinit.isFailure) {
                val msg = sanitizeSecretInMcpText(
                    reinit.exceptionOrNull()?.message ?: "Sesi MCP kadaluwarsa dan gagal reconnect",
                    connector.apiKey,
                )
                return@withContext McpCallResult(ok = false, isError = true, errorMessage = msg)
            }
            executeToolCallOnce(connector, reinit.getOrThrow(), toolName, arguments)
        } else {
            firstAttempt
        }

        finalAttempt.result
    }

    private data class CallAttempt(
        val result: McpCallResult,
        val shouldReinitialize: Boolean = false,
    )

    private data class RpcResponse(
        val statusCode: Int,
        val sessionIdHeader: String?,
        val json: JSONObject?,
        val rawBody: String,
    )

    private fun initializeSession(connector: McpConnectorConfig): Result<McpSessionEntry> {
        val reqId = requestCounter.getAndIncrement()
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", reqId)
            .put("method", "initialize")
            .put(
                "params",
                JSONObject()
                    .put("protocolVersion", PROTOCOL_VERSION)
                    .put("capabilities", JSONObject())
                    .put(
                        "clientInfo",
                        JSONObject()
                            .put("name", CLIENT_NAME)
                            .put("version", CLIENT_VERSION),
                    ),
            )

        val resp = runCatching {
            sendJsonRpc(
                connector = connector,
                bodyJson = payload,
                sessionId = null,
                protocolVersion = null,
                expectedId = reqId,
            )
        }.getOrElse { return Result.failure(it) }

        if (resp.statusCode !in 200..299) {
            return Result.failure(
                IllegalStateException(formatHttpError(resp.statusCode, resp.rawBody, connector.apiKey)),
            )
        }
        val root = resp.json
            ?: return Result.failure(IllegalStateException("Respons initialize MCP kosong atau bukan JSON-RPC valid."))
        root.optJSONObject("error")?.let { errObj ->
            val errMsg = errObj.optString("message").ifBlank { errObj.toString() }
            return Result.failure(
                IllegalStateException(sanitizeSecretInMcpText("MCP initialize error: $errMsg", connector.apiKey)),
            )
        }

        val result = root.optJSONObject("result")
            ?: return Result.failure(IllegalStateException("Respons initialize MCP tidak memuat field 'result' yang valid."))
        val negotiatedVersion = result.optString("protocolVersion").ifBlank { PROTOCOL_VERSION }
        val serverName = result.optJSONObject("serverInfo")?.optString("name").orEmpty()
        val entry = McpSessionEntry(
            fingerprint = sessionFingerprint(connector),
            sessionId = resp.sessionIdHeader?.takeIf { it.isNotBlank() },
            protocolVersion = negotiatedVersion,
            serverName = serverName,
        )
        sessionCache[connector.id] = entry

        // Send notifications/initialized (best-effort; servers may reply 202/204 with empty body)
        runCatching {
            val notifPayload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "notifications/initialized")
            sendJsonRpc(
                connector = connector,
                bodyJson = notifPayload,
                sessionId = entry.sessionId,
                protocolVersion = entry.protocolVersion,
                expectedId = null,
            )
        }

        return Result.success(entry)
    }

    private fun fetchAllTools(
        connector: McpConnectorConfig,
        session: McpSessionEntry,
    ): Result<List<McpDiscoveredTool>> {
        val collected = mutableListOf<McpDiscoveredTool>()
        val seenNames = HashSet<String>()
        var cursor: String? = null

        for (page in 0 until MAX_TOOL_PAGES) {
            val reqId = requestCounter.getAndIncrement()
            val params = JSONObject()
            if (!cursor.isNullOrBlank()) params.put("cursor", cursor)
            val payload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", reqId)
                .put("method", "tools/list")
                .put("params", params)

            val resp = runCatching {
                sendJsonRpc(
                    connector = connector,
                    bodyJson = payload,
                    sessionId = session.sessionId,
                    protocolVersion = session.protocolVersion,
                    expectedId = reqId,
                )
            }.getOrElse { return Result.failure(it) }

            if (resp.statusCode !in 200..299) {
                return Result.failure(
                    IllegalStateException(formatHttpError(resp.statusCode, resp.rawBody, connector.apiKey)),
                )
            }
            val root = resp.json
                ?: return Result.failure(IllegalStateException("Respons tools/list kosong atau bukan JSON-RPC valid."))
            root.optJSONObject("error")?.let { errObj ->
                val errMsg = errObj.optString("message").ifBlank { errObj.toString() }
                return Result.failure(
                    IllegalStateException(sanitizeSecretInMcpText("MCP tools/list error: $errMsg", connector.apiKey)),
                )
            }

            val result = root.optJSONObject("result")
                ?: return Result.failure(IllegalStateException("Respons tools/list tidak memuat field 'result' yang valid."))
            val toolsArr = result.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until toolsArr.length()) {
                val obj = toolsArr.optJSONObject(i) ?: continue
                val toolName = obj.optString("name").trim()
                if (toolName.isBlank() || !seenNames.add(toolName)) continue
                val desc = obj.optString("description").trim()
                val schemaObj = obj.optJSONObject("inputSchema") ?: JSONObject()
                val annotations = obj.optJSONObject("annotations")
                val readOnlyHint = if (annotations != null && annotations.has("readOnlyHint")) {
                    annotations.optBoolean("readOnlyHint")
                } else {
                    null
                }
                val destructiveHint = if (annotations != null && annotations.has("destructiveHint")) {
                    annotations.optBoolean("destructiveHint")
                } else {
                    null
                }
                collected.add(
                    McpDiscoveredTool(
                        name = toolName,
                        description = desc,
                        inputSchemaJson = schemaObj.toString(),
                        readOnlyHint = readOnlyHint,
                        destructiveHint = destructiveHint,
                        enabled = true,
                    ),
                )
                if (collected.size >= MAX_DISCOVERED_TOOLS) return Result.success(collected)
            }

            val nextCursor = result.optString("nextCursor").trim()
            if (nextCursor.isBlank() || nextCursor == cursor) break
            cursor = nextCursor
        }

        return Result.success(collected)
    }

    private fun executeToolCallOnce(
        connector: McpConnectorConfig,
        session: McpSessionEntry,
        toolName: String,
        arguments: JSONObject,
    ): CallAttempt {
        val reqId = requestCounter.getAndIncrement()
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", reqId)
            .put("method", "tools/call")
            .put(
                "params",
                JSONObject()
                    .put("name", toolName)
                    .put("arguments", arguments),
            )

        val resp = runCatching {
            sendJsonRpc(
                connector = connector,
                bodyJson = payload,
                sessionId = session.sessionId,
                protocolVersion = session.protocolVersion,
                expectedId = reqId,
            )
        }.getOrElse { err ->
            val msg = sanitizeSecretInMcpText(err.message ?: "Koneksi MCP gagal", connector.apiKey)
            return CallAttempt(McpCallResult(ok = false, isError = true, errorMessage = msg))
        }

        if (isSessionExpiredResponse(resp.statusCode, resp.rawBody)) {
            return CallAttempt(
                result = McpCallResult(
                    ok = false,
                    isError = true,
                    errorMessage = formatHttpError(resp.statusCode, resp.rawBody, connector.apiKey),
                ),
                shouldReinitialize = session.sessionId != null,
            )
        }

        if (resp.statusCode !in 200..299) {
            return CallAttempt(
                McpCallResult(
                    ok = false,
                    isError = true,
                    errorMessage = formatHttpError(resp.statusCode, resp.rawBody, connector.apiKey),
                ),
            )
        }

        val root = resp.json
            ?: return CallAttempt(
                McpCallResult(
                    ok = false,
                    isError = true,
                    errorMessage = "Respons tools/call bukan JSON-RPC valid.",
                ),
            )

        root.optJSONObject("error")?.let { errObj ->
            val errMsg = sanitizeSecretInMcpText(
                errObj.optString("message").ifBlank { errObj.toString() },
                connector.apiKey,
            )
            return CallAttempt(McpCallResult(ok = false, isError = true, errorMessage = errMsg))
        }

        val result = root.optJSONObject("result")
            ?: return CallAttempt(
                McpCallResult(
                    ok = false,
                    isError = true,
                    errorMessage = "Respons tools/call tidak memuat field 'result' yang valid.",
                ),
            )
        val isError = result.optBoolean("isError", false)
        val extractedText = extractContentText(result.optJSONArray("content"), connector.apiKey)
        val structured = result.opt("structuredContent")?.let { sc ->
            sanitizeSecretInMcpText(sc.toString(), connector.apiKey)
        }
        val combinedText = when {
            extractedText.isNotBlank() -> extractedText
            !structured.isNullOrBlank() -> structured
            else -> sanitizeSecretInMcpText(result.toString(), connector.apiKey)
        }
        return CallAttempt(
            McpCallResult(
                ok = !isError,
                isError = isError,
                text = combinedText,
                structuredJson = structured,
                errorMessage = if (isError) combinedText.take(600) else null,
            ),
        )
    }

    private fun sendJsonRpc(
        connector: McpConnectorConfig,
        bodyJson: JSONObject,
        sessionId: String?,
        protocolVersion: String?,
        expectedId: Int?,
    ): RpcResponse {
        val builder = Request.Builder()
            .url(connector.url.trim())
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(jsonMedia))

        applyAuthHeader(builder, connector)
        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        if (!protocolVersion.isNullOrBlank()) {
            builder.header("MCP-Protocol-Version", protocolVersion)
        }

        val call = httpClient.newCall(builder.build())
        activeCalls.add(call)
        return try {
            call.execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val sid = response.header("Mcp-Session-Id")
                val parsed = if (rawBody.isNotBlank() && expectedId != null) {
                    parseJsonRpcPayload(rawBody, contentType, expectedId)
                } else {
                    null
                }
                RpcResponse(
                    statusCode = response.code,
                    sessionIdHeader = sid,
                    json = parsed,
                    rawBody = rawBody,
                )
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"
        const val CLIENT_NAME = "AdamStudio"
        const val CLIENT_VERSION = "1.0.0"
        private const val MAX_TOOL_PAGES = 10
        private const val MAX_DISCOVERED_TOOLS = 200

        internal fun validateEndpointUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isBlank()) return "URL MCP server tidak boleh kosong."
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: return "Format URL MCP server tidak valid."
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "https" && scheme != "http") {
                return "URL MCP harus diawali https:// atau http://."
            }
            if (uri.host.isNullOrBlank()) {
                return "URL MCP tidak memiliki host yang valid."
            }
            return null
        }

        internal fun validateHeaderConfig(connector: McpConnectorConfig): String? {
            if (connector.authHeaderType == McpAuthHeaderType.CUSTOM_HEADER) {
                val h = connector.customHeaderName.trim()
                if (h.isBlank()) return "Nama custom header belum diisi."
                if (h.contains('\r') || h.contains('\n') || h.contains(':')) {
                    return "Nama custom header tidak valid."
                }
            }
            val key = connector.apiKey
            if (key.contains('\r') || key.contains('\n')) {
                return "Token/API Key mengandung karakter baris baru yang tidak valid."
            }
            return null
        }

        internal fun applyAuthHeader(builder: Request.Builder, connector: McpConnectorConfig) {
            val secret = connector.apiKey.trim()
            if (secret.isBlank() || connector.authHeaderType == McpAuthHeaderType.NONE) return
            when (connector.authHeaderType) {
                McpAuthHeaderType.X_API_KEY -> builder.header("x-api-key", secret)
                McpAuthHeaderType.X_CONSUMER_API_KEY -> builder.header("x-consumer-api-key", secret)
                McpAuthHeaderType.BEARER -> {
                    val value = if (secret.startsWith("Bearer ", ignoreCase = true)) secret else "Bearer $secret"
                    builder.header("Authorization", value)
                }
                McpAuthHeaderType.CUSTOM_HEADER -> {
                    val headerName = connector.customHeaderName.trim()
                    if (headerName.isNotBlank()) builder.header(headerName, secret)
                }
                McpAuthHeaderType.NONE -> Unit
            }
        }

        internal fun parseJsonRpcPayload(
            rawBody: String,
            contentType: String,
            expectedId: Int,
        ): JSONObject? {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) return null
            val isSse = contentType.contains("text/event-stream")
            if (!isSse && trimmed.startsWith("{")) {
                return runCatching { JSONObject(trimmed) }.getOrNull()
            }
            // Parse SSE events (supports multi-line data: fields separated by blank lines)
            val dataLines = mutableListOf<String>()
            var lastValidResponse: JSONObject? = null
            fun flushEvent(): JSONObject? {
                if (dataLines.isEmpty()) return null
                val joined = dataLines.joinToString("\n").trim()
                dataLines.clear()
                if (joined.isEmpty() || joined == "[DONE]") return null
                val obj = runCatching { JSONObject(joined) }.getOrNull() ?: return null
                val idVal = obj.opt("id")
                val idMatches = when (idVal) {
                    is Number -> idVal.toInt() == expectedId
                    is String -> idVal == expectedId.toString()
                    else -> false
                }
                if (idMatches) return obj
                // Track only real JSON-RPC responses (never stray notifications without result/error)
                if (obj.has("result") || obj.has("error")) {
                    lastValidResponse = obj
                }
                return null
            }

            val normalizedLines = trimmed.replace("\r\n", "\n").replace("\r", "\n").split('\n')
            for (line in normalizedLines) {
                if (line.isBlank()) {
                    flushEvent()?.let { return it }
                    continue
                }
                if (line.startsWith(":")) continue
                if (line.startsWith("data:")) {
                    dataLines.add(line.removePrefix("data:").trimStart())
                }
            }
            flushEvent()?.let { return it }
            return if (isSse) null else lastValidResponse ?: runCatching { JSONObject(trimmed) }.getOrNull()
        }

        internal fun extractContentText(contentArr: JSONArray?, secret: String): String {
            if (contentArr == null || contentArr.length() == 0) return ""
            val parts = mutableListOf<String>()
            for (i in 0 until contentArr.length()) {
                val item = contentArr.optJSONObject(i) ?: continue
                when (item.optString("type").lowercase()) {
                    "text" -> {
                        val txt = item.optString("text")
                        if (txt.isNotBlank()) parts.add(txt)
                    }
                    "resource" -> {
                        val res = item.optJSONObject("resource")
                        val txt = res?.optString("text").orEmpty()
                        val uri = res?.optString("uri").orEmpty()
                        if (txt.isNotBlank()) {
                            parts.add(if (uri.isNotBlank()) "[$uri]\n$txt" else txt)
                        } else if (uri.isNotBlank()) {
                            parts.add("[resource: $uri]")
                        }
                    }
                    "image" -> {
                        val mime = item.optString("mimeType").ifBlank { "image/*" }
                        parts.add("[image content: $mime]")
                    }
                    else -> {
                        val fallback = item.optString("text").ifBlank { item.toString() }
                        if (fallback.isNotBlank()) parts.add(fallback)
                    }
                }
            }
            return sanitizeSecretInMcpText(parts.joinToString("\n\n"), secret)
        }

        private fun isSessionExpiredResponse(statusCode: Int, rawBody: String): Boolean {
            if (statusCode == 404) return true
            if (statusCode == 400) {
                val lower = rawBody.lowercase()
                return lower.contains("session") && (lower.contains("expired") || lower.contains("invalid") || lower.contains("not found"))
            }
            return false
        }

        private fun formatHttpError(statusCode: Int, rawBody: String, secret: String): String {
            val detail = sanitizeSecretInMcpText(rawBody.trim().replace(Regex("\\s+"), " ").take(280), secret)
            val prefix = when (statusCode) {
                401 -> "Autentikasi ditolak (HTTP 401). Periksa API Key / header auth."
                403 -> "Akses ditolak (HTTP 403). Periksa izin key / konektor."
                404 -> "Endpoint MCP tidak ditemukan atau sesi kadaluwarsa (HTTP 404)."
                429 -> "Rate limit MCP tercapai (HTTP 429). Coba lagi sebentar."
                else -> "MCP server mengembalikan HTTP $statusCode."
            }
            return if (detail.isNotBlank()) "$prefix Detail: $detail" else prefix
        }

        private fun sessionFingerprint(connector: McpConnectorConfig): String =
            "${connector.url.trim()}|${connector.authHeaderType.id}|${connector.customHeaderName.trim()}|${connector.apiKey.hashCode()}"
    }
}
