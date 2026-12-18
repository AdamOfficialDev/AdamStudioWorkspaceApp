package com.adamstudio.workspace.data.remote

import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DaytonaClient(
    internal val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(260, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    internal val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    internal val toolboxUrlCache = ConcurrentHashMap<String, String>()
    internal val homeDirCache = ConcurrentHashMap<String, String>()
    internal val uploadedRawMediaCache = ConcurrentHashMap<String, String>()
    internal val verifiedActiveSandboxAt = ConcurrentHashMap<String, Long>()
    internal val syncedFileHashes = ConcurrentHashMap<String, Pair<String, Map<String, String>>>()
    internal val lastConfirmedSyncAt = ConcurrentHashMap<String, Pair<String, Long>>()

    internal fun uploadHttpClient(): OkHttpClient = httpClient.newBuilder()
        .writeTimeout(600, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    fun invalidateSandboxCache(sandboxId: String) {
        toolboxUrlCache.remove(sandboxId)
        homeDirCache.remove(sandboxId)
        uploadedRawMediaCache.keys.removeIf { it.startsWith("$sandboxId|") }
        verifiedActiveSandboxAt.remove(sandboxId)
        syncedFileHashes.remove(sandboxId)
        lastConfirmedSyncAt.remove(sandboxId)
    }

    internal fun contentSha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun contentSha256HexForSync(path: String, content: String): String {
        val clean = path.replace('\\', '/').trimStart('/')
        if (isBinaryMediaDataUri(clean, content)) {
            val rawB64 = content.substringAfter(";base64,", "").replace(Regex("\\s+"), "")
            val decoded = runCatching { Base64.getMimeDecoder().decode(rawB64) }.getOrNull()
            if (decoded != null) {
                val digest = MessageDigest.getInstance("SHA-256").digest(decoded)
                return digest.joinToString("") { "%02x".format(it) }
            }
        }
        return contentSha256Hex(content)
    }

    internal fun isProtectedVmRuntimePath(cleanPath: String): Boolean {
        val name = cleanPath.substringAfterLast('/')
        return name == ".env" ||
            name.startsWith(".env.") ||
            name.startsWith(".adam-") ||
            cleanPath.startsWith(".adam-media/") ||
            cleanPath.startsWith("public/clips/") ||
            cleanPath.startsWith("public/renders/") ||
            name in setOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb")
    }

    internal fun computeDeltaSyncPlan(
        sandboxId: String,
        projectId: String,
        files: List<Pair<String, String>>,
        deletedPaths: List<String>,
        forceFull: Boolean,
        partialSync: Boolean = false,
    ): Triple<List<Pair<String, String>>, List<String>, Map<String, String>> {
        val nextHashes = LinkedHashMap<String, String>(files.size)
        val normalizedFiles = ArrayList<Pair<String, String>>(files.size)
        for ((rawPath, content) in files) {
            val clean = rawPath.replace('\\', '/').trimStart('/')
            if (clean.isBlank() || clean.contains("..")) continue
            normalizedFiles.add(clean to content)
            nextHashes[clean] = contentSha256HexForSync(clean, content)
        }
        val explicitDeletes = deletedPaths
            .map { it.replace('\\', '/').trimStart('/') }
            .filter { it.isNotBlank() && !it.contains("..") }

        val prev = syncedFileHashes[sandboxId]
        if (forceFull || prev == null || (projectId.isNotBlank() && prev.first != projectId)) {
            return Triple(normalizedFiles, explicitDeletes.distinct(), nextHashes)
        }

        val prevMap = prev.second
        val changedFiles = normalizedFiles.filter { (clean, _) -> prevMap[clean] != nextHashes[clean] }
        val removedFiles = if (partialSync) {
            emptyList()
        } else {
            prevMap.keys.filter { it !in nextHashes && !isProtectedVmRuntimePath(it) }
        }
        val allDeletes = (explicitDeletes + removedFiles).distinct()
        return Triple(changedFiles, allDeletes, nextHashes)
    }

    internal fun markSyncedFiles(sandboxId: String, projectId: String, files: List<Pair<String, String>>) {
        val hashes = LinkedHashMap<String, String>(files.size)
        for ((rawPath, content) in files) {
            val clean = rawPath.replace('\\', '/').trimStart('/')
            if (clean.isNotBlank() && !clean.contains("..")) {
                hashes[clean] = contentSha256HexForSync(clean, content)
            }
        }
        syncedFileHashes[sandboxId] = projectId to hashes
    }

    internal fun updateSyncedFileHash(sandboxId: String, projectId: String, path: String, content: String) {
        val clean = path.replace('\\', '/').trimStart('/')
        if (clean.isBlank() || clean.contains("..")) return
        val existing = syncedFileHashes[sandboxId]
        val baseMap = if (existing != null && (projectId.isBlank() || existing.first == projectId)) {
            LinkedHashMap(existing.second)
        } else {
            LinkedHashMap()
        }
        baseMap[clean] = contentSha256HexForSync(clean, content)
        val effectivePid = projectId.ifBlank { existing?.first.orEmpty() }
        syncedFileHashes[sandboxId] = effectivePid to baseMap
    }

    internal val json = Json { ignoreUnknownKeys = true; isLenient = true }
    internal val mediaJson = "application/json".toMediaType()

    internal fun normalizeBaseUrl(rawUrl: String?): String =
        (rawUrl?.trim()?.ifBlank { null } ?: "https://app.daytona.io/api").trimEnd('/')

    internal fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    internal fun toB64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

    internal suspend fun daytonaRequest(
        url: String,
        apiKey: String,
        method: String = "GET",
        bodyJson: String? = null,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Accept", "application/json")
        when (method) {
            "POST" -> reqBuilder.post((bodyJson ?: "{}").toRequestBody(mediaJson))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.get()
        }
        httpClient.newCall(reqBuilder.build()).executeCancellable(activeCalls) { resp ->
            resp.code to resp.body?.string().orEmpty()
        }
    }

    internal fun extractErrorMessage(raw: String, code: Int): String {
        runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            return obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
                ?: obj["detail"]?.jsonPrimitive?.contentOrNull
                ?: "Daytona API error HTTP $code"
        }
        return raw.ifBlank { "Daytona API error HTTP $code" }
    }

    suspend fun ensureSandbox(
        sandboxId: String?,
        projectId: String = "",
        apiKey: String,
        apiUrl: String? = null,
        forceRefresh: Boolean = false,
    ): Result<String> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        if (!forceRefresh && !sandboxId.isNullOrBlank()) {
            val lastOk = verifiedActiveSandboxAt[sandboxId]
            if (lastOk != null && System.currentTimeMillis() - lastOk < 60_000L) {
                return@suspendRunCatching sandboxId
            }
        }
        var existingId: String? = null
        var existingState = ""

        if (!sandboxId.isNullOrBlank()) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val obj = json.parseToJsonElement(raw).jsonObject
                val st = obj["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (st.lowercase() !in setOf("error", "destroyed", "build_failed")) {
                    existingId = obj["id"]?.jsonPrimitive?.contentOrNull ?: sandboxId
                    existingState = st
                    if (st.lowercase() in setOf("started", "running")) {
                        verifiedActiveSandboxAt[existingId] = System.currentTimeMillis()
                        return@suspendRunCatching existingId
                    }
                } else {
                    invalidateSandboxCache(sandboxId)
                }
            } else if (code != 404) {
                error(extractErrorMessage(raw, code))
            } else {
                invalidateSandboxCache(sandboxId)
            }
        }

        // Reuse existing sandbox tagged for this Adam Studio project so we don't fail or create duplicate VMs
        if (existingId == null && projectId.isNotBlank()) {
            val existingList = suspendRunCatching { listSandboxes(apiKey, apiUrl) }.getOrDefault(emptyList())
            val reusable = existingList
                .filter { sb ->
                    sb.labels["adamProjectId"] == projectId &&
                        sb.state.lowercase() !in setOf("error", "destroyed", "build_failed")
                }
                .sortedBy { sb ->
                    when (sb.state.lowercase()) {
                        "started", "running" -> 0
                        "starting", "creating" -> 1
                        else -> 2
                    }
                }
                .firstOrNull()
            if (reusable != null) {
                existingId = reusable.id
                existingState = reusable.state
            }
        }

        if (existingId == null) {
            existingId = createCustomSandboxInternal(
                request = DaytonaCreateSandboxRequest(
                    snapshot = "daytona-large",
                    language = "typescript",
                    isPublic = true,
                    autoStopInterval = 15,
                    autoDeleteInterval = -1,
                ),
                projectId = projectId,
                apiKey = apiKey,
                apiUrl = apiUrl,
                pollUntilStarted = false,
            )
        } else if (existingState.lowercase() in setOf("stopped", "archived", "stopping")) {
            invalidateSandboxCache(existingId)
            val (code, raw) = daytonaRequest(
                "$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}/start",
                apiKey,
                method = "POST",
            )
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

        repeat(60) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                if (st == "started" || st == "running") {
                    verifiedActiveSandboxAt[existingId] = System.currentTimeMillis()
                    return@suspendRunCatching existingId
                }
                if (st == "error" || st == "destroyed" || st == "build_failed") error("Daytona sandbox state: $st")
            }
            delay(1500)
        }
        error("Timeout menunggu Daytona sandbox aktif.")
    }

    private suspend fun createCustomSandboxInternal(
        request: DaytonaCreateSandboxRequest,
        projectId: String = "",
        apiKey: String,
        apiUrl: String? = null,
        pollUntilStarted: Boolean = true,
    ): String {
        val base = normalizeBaseUrl(apiUrl)
        val labelsJson = buildJsonObject {
            put("app", "adam-studio")
            put("source", "adam-studio")
            if (projectId.isNotBlank()) put("adamProjectId", projectId)
            request.labels.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k.trim(), v.trim())
            }
        }
        val safeAutoStop = request.autoStopInterval.coerceAtLeast(0)
        val snapshotName = request.snapshot?.trim()?.takeIf { it.isNotBlank() }
        val languageName = request.language?.trim()?.takeIf { it.isNotBlank() } ?: "typescript"
        val cleanName = request.name?.trim()?.takeIf { it.isNotBlank() }
        val hasResources = (request.cpu != null && request.cpu > 0) ||
            (request.memory != null && request.memory > 0) ||
            (request.disk != null && request.disk > 0)

        fun buildPayload(
            useSnapshot: Boolean,
            includeResources: Boolean,
            includeArchiveDelete: Boolean = true,
        ): JsonObject = buildJsonObject {
            if (cleanName != null) put("name", cleanName)
            if (useSnapshot && snapshotName != null) {
                put("snapshot", snapshotName)
            } else {
                put("language", languageName)
            }
            put("public", request.isPublic)
            put("autoStopInterval", safeAutoStop)
            if (includeArchiveDelete) {
                request.autoArchiveInterval?.let { put("autoArchiveInterval", it.coerceAtLeast(0)) }
                request.autoDeleteInterval?.let { put("autoDeleteInterval", it) }
            }
            if (includeResources) {
                request.cpu?.takeIf { it > 0 }?.let { put("cpu", it) }
                request.memory?.takeIf { it > 0 }?.let { put("memory", it) }
                request.disk?.takeIf { it > 0 }?.let { put("disk", it) }
            }
            put("labels", labelsJson)
        }

        val candidates = buildList {
            if (snapshotName != null) {
                if (hasResources) add(buildPayload(useSnapshot = true, includeResources = true, includeArchiveDelete = true))
                add(buildPayload(useSnapshot = true, includeResources = false, includeArchiveDelete = true))
            }
            if (hasResources) add(buildPayload(useSnapshot = false, includeResources = true, includeArchiveDelete = true))
            add(buildPayload(useSnapshot = false, includeResources = false, includeArchiveDelete = true))
            if (snapshotName != null) {
                add(buildPayload(useSnapshot = true, includeResources = false, includeArchiveDelete = false))
            }
            add(buildPayload(useSnapshot = false, includeResources = false, includeArchiveDelete = false))
        }.distinct()

        var createdId: String? = null
        var lastErr = "Gagal membuat Daytona sandbox."
        for ((idx, cand) in candidates.withIndex()) {
            val (code, raw) = daytonaRequest("$base/sandbox", apiKey, method = "POST", bodyJson = cand.toString())
            if (code in 200..299) {
                createdId = json.parseToJsonElement(raw).jsonObject["id"]?.jsonPrimitive?.contentOrNull
                if (!createdId.isNullOrBlank()) break
            } else {
                lastErr = extractErrorMessage(raw, code)
                val hasMoreCandidates = idx < candidates.lastIndex
                val allow404SnapshotFallback = code == 404 && cand.containsKey("snapshot") && hasMoreCandidates
                if (code != 400 && code != 422 && !allow404SnapshotFallback) error(lastErr)
            }
        }
        val finalId = createdId ?: error(lastErr)
        if (!pollUntilStarted) return finalId

        repeat(60) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(finalId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                if (st == "started" || st == "running") {
                    verifiedActiveSandboxAt[finalId] = System.currentTimeMillis()
                    return finalId
                }
                if (st == "error" || st == "destroyed" || st == "build_failed") error("Daytona sandbox state: $st")
            }
            delay(1500)
        }
        error("Timeout menunggu Daytona sandbox aktif.")
    }

    suspend fun createCustomSandbox(
        request: DaytonaCreateSandboxRequest,
        projectId: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = suspendRunCatching {
        createCustomSandboxInternal(
            request = request,
            projectId = projectId,
            apiKey = apiKey,
            apiUrl = apiUrl,
            pollUntilStarted = true,
        )
    }

    suspend fun resolveToolboxBaseUrl(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
        forceRefresh: Boolean = false,
    ): String {
        if (!forceRefresh) {
            toolboxUrlCache[sandboxId]?.let { return it }
        }
        val base = normalizeBaseUrl(apiUrl)
        val encId = URLEncoder.encode(sandboxId, "UTF-8")
        suspendRunCatching {
            val (code, raw) = daytonaRequest("$base/sandbox/$encId/toolbox-proxy-url", apiKey)
            if (code in 200..299) {
                val obj = json.parseToJsonElement(raw).jsonObject
                val rawUrl = (obj["url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["toolboxProxyUrl"]?.jsonPrimitive?.contentOrNull).orEmpty().trimEnd('/')
                if (rawUrl.isNotBlank()) {
                    val resolved = when {
                        rawUrl.contains(sandboxId) -> rawUrl
                        rawUrl.endsWith("/toolbox") -> "$rawUrl/$encId"
                        else -> "$rawUrl/$encId"
                    }
                    toolboxUrlCache[sandboxId] = resolved
                    return resolved
                }
            }
        }
        val fallback = "$base/toolbox/$encId/toolbox"
        toolboxUrlCache[sandboxId] = fallback
        return fallback
    }

    suspend fun execCommand(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        command: String,
        cwd: String? = null,
        timeoutSec: Int = 120,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaExecResult {
        val base = normalizeBaseUrl(apiUrl)
        val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, base)
        val wrapped = if (!cwd.isNullOrBlank()) {
            "bash -lc ${shellQuote("mkdir -p $cwd && cd $cwd && $command")}"
        } else {
            "bash -lc ${shellQuote(command)}"
        }
        val body = buildJsonObject {
            put("command", wrapped)
            put("timeout", timeoutSec)
        }.toString()
        val endpoints = listOf(
            "$tb/process/execute",
            "$base/toolbox/${URLEncoder.encode(sandboxId, "UTF-8")}/toolbox/process/execute",
        ).distinct()

        var lastError = "Gagal mengeksekusi perintah di Daytona Toolbox."
        for (ep in endpoints) {
            val (code, raw) = daytonaRequest(ep, apiKey, method = "POST", bodyJson = body)
            if (code in 200..299) {
                verifiedActiveSandboxAt[sandboxId] = System.currentTimeMillis()
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val exitCode = obj?.get("exitCode")?.jsonPrimitive?.intOrNull ?: 0
                val output = obj?.get("result")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("output")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("stdout")?.jsonPrimitive?.contentOrNull
                    ?: raw
                return DaytonaExecResult(exitCode = exitCode, output = output, toolboxBaseUrl = tb)
            }
            lastError = extractErrorMessage(raw, code)
            if (code == 404) {
                toolboxUrlCache.remove(sandboxId)
            } else {
                verifiedActiveSandboxAt.remove(sandboxId)
                throw IllegalStateException(lastError)
            }
        }
        verifiedActiveSandboxAt.remove(sandboxId)
        throw IllegalStateException(lastError)
    }

    suspend fun execCommandResilient(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        command: String,
        cwd: String? = null,
        timeoutSec: Int = 240,
        apiKey: String,
        apiUrl: String? = null,
        onProgressOutput: ((String) -> Unit)? = null,
    ): DaytonaExecResult = execCommandResilientImpl(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = command,
        cwd = cwd,
        timeoutSec = timeoutSec,
        apiKey = apiKey,
        apiUrl = apiUrl,
        onProgressOutput = onProgressOutput,
    )

    suspend fun syncFiles(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        files: List<Pair<String, String>>,
        deletedPaths: List<String> = emptyList(),
        allowEmpty: Boolean = false,
        appDir: String = "\$HOME/adam-app",
        projectId: String = "",
        forceFull: Boolean = false,
        partialSync: Boolean = false,
        apiKey: String,
        apiUrl: String? = null,
    ): String = syncFilesImpl(sandboxId, toolboxBaseUrl, files, deletedPaths, allowEmpty, appDir, projectId, forceFull, partialSync, apiKey, apiUrl)

    suspend fun getPreviewUrl(sandboxId: String, port: Int = 5173, apiKey: String, apiUrl: String? = null): Pair<String, String?> =
        getPreviewUrlImpl(sandboxId, port, apiKey, apiUrl)

    suspend fun getSignedPreviewUrl(
        sandboxId: String,
        port: Int = 5173,
        expiresInSeconds: Int = 3600,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Pair<String, String?>> = getSignedPreviewUrlImpl(sandboxId, port, expiresInSeconds, apiKey, apiUrl)

    suspend fun deployAndPreview(
        sandboxId: String?,
        projectId: String = "",
        files: List<Pair<String, String>>,
        deletedPaths: List<String> = emptyList(),
        port: Int = 5173,
        preferBundle: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaDeployResult = deployAndPreviewImpl(sandboxId, projectId, files, deletedPaths, port, preferBundle, apiKey, apiUrl)

    suspend fun deployProductionHost(
        sandboxId: String?,
        projectId: String = "",
        files: List<Pair<String, String>>,
        deletedPaths: List<String> = emptyList(),
        port: Int = 5173,
        apiPort: Int? = null,
        alwaysOn: Boolean = true,
        makePublic: Boolean = true,
        startTunnel: Boolean = false,
        tunnelToken: String? = null,
        tunnelPublicUrl: String? = null,
        allowFallbackTunnel: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaHostingStatus = deployProductionHostImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        files = files,
        deletedPaths = deletedPaths,
        port = port,
        apiPort = apiPort,
        alwaysOn = alwaysOn,
        makePublic = makePublic,
        startTunnel = startTunnel,
        tunnelToken = tunnelToken,
        tunnelPublicUrl = tunnelPublicUrl,
        allowFallbackTunnel = allowFallbackTunnel,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun restartHostingService(
        sandboxId: String,
        port: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaHostingStatus = restartHostingServiceImpl(sandboxId, port, apiKey, apiUrl)

    suspend fun stopHostingService(
        sandboxId: String,
        port: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaHostingStatus = stopHostingServiceImpl(sandboxId, port, apiKey, apiUrl)

    suspend fun startQuickTunnel(
        sandboxId: String,
        port: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = startQuickTunnelImpl(sandboxId, port, apiKey, apiUrl)

    suspend fun startQuickTunnelDetailed(
        sandboxId: String,
        port: Int = 5173,
        tunnelToken: String? = null,
        customPublicUrl: String? = null,
        allowFallbackTunnel: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<DaytonaTunnelResult> = startQuickTunnelDetailedImpl(
        sandboxId = sandboxId,
        port = port,
        tunnelToken = tunnelToken,
        customPublicUrl = customPublicUrl,
        allowFallbackTunnel = allowFallbackTunnel,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun stopQuickTunnel(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = stopQuickTunnelImpl(sandboxId, apiKey, apiUrl)

    suspend fun checkHostingHealth(
        sandboxId: String,
        port: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<DaytonaHostingHealth> = checkHostingHealthImpl(sandboxId, port, apiKey, apiUrl)

    suspend fun readDevLogs(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaExecResult = readDevLogsImpl(sandboxId, apiKey, apiUrl)

    suspend fun readServerLogs(
        sandboxId: String?,
        projectId: String = "",
        lines: Int = 120,
        source: String = "all",
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaLogResult = readServerLogsImpl(sandboxId, projectId, lines, source, apiKey, apiUrl)

    suspend fun verifyE2eInSandbox(
        sandboxId: String?,
        projectId: String = "",
        files: List<Pair<String, String>> = emptyList(),
        deletedPaths: List<String> = emptyList(),
        port: Int = 5173,
        apiPort: Int? = null,
        route: String = "/",
        mode: String = "auto",
        viewports: List<String> = listOf("desktop"),
        steps: List<DaytonaE2eStep> = emptyList(),
        assertions: List<DaytonaE2eAssertion> = emptyList(),
        apiChecks: List<DaytonaE2eApiCheck> = emptyList(),
        failOnBrowserErrors: Boolean = true,
        failOnDomIssues: Boolean = true,
        stopOnActionError: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaE2eResult = verifyE2eInSandboxImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        files = files,
        deletedPaths = deletedPaths,
        port = port,
        apiPort = apiPort,
        route = route,
        mode = mode,
        viewports = viewports,
        steps = steps,
        assertions = assertions,
        apiChecks = apiChecks,
        failOnBrowserErrors = failOnBrowserErrors,
        failOnDomIssues = failOnDomIssues,
        stopOnActionError = stopOnActionError,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun pullTreeAndFiles(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        maxFiles: Int = 500,
        knownFileHashes: Map<String, String> = emptyMap(),
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Pair<List<String>, List<Pair<String, String>>>> =
        pullTreeAndFilesImpl(sandboxId, toolboxBaseUrl, maxFiles, knownFileHashes, apiKey, apiUrl)

    suspend fun pullWorkspaceFiles(
        sandboxId: String,
        maxFiles: Int = 500,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<List<Pair<String, String>>> =
        pullWorkspaceFilesImpl(sandboxId, maxFiles, apiKey, apiUrl)

    suspend fun initTemplateInSandbox(
        sandboxId: String?,
        projectId: String = "",
        template: String,
        projectTitle: String?,
        port: Int = 5173,
        extraDependencies: List<String> = emptyList(),
        installDeps: Boolean = true,
        overwrite: Boolean = false,
        designArchetype: String = "neutral",
        htmlLang: String = "id",
        apiKey: String,
        apiUrl: String? = null,
        onProgress: ((String) -> Unit)? = null,
    ): DaytonaCloneResult = initTemplateInSandboxImpl(
        sandboxId, projectId, template, projectTitle, port, extraDependencies, installDeps, overwrite, designArchetype, htmlLang, apiKey, apiUrl, onProgress,
    )

    suspend fun cloneGitHubIntoSandbox(
        sandboxId: String?,
        projectId: String = "",
        owner: String,
        repo: String,
        branch: String = "main",
        githubToken: String = "",
        maxWorkspaceFiles: Int = 500,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaCloneResult = cloneGitHubIntoSandboxImpl(
        sandboxId, projectId, owner, repo, branch, githubToken, maxWorkspaceFiles, apiKey, apiUrl,
    )

    suspend fun listTree(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        dir: String = "",
        query: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Pair<List<String>, String> = listTreeImpl(sandboxId, toolboxBaseUrl, dir, query, apiKey, apiUrl)

    suspend fun readFile(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        filePath: String,
        startLine: Int? = null,
        endLine: Int? = null,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Pair<String, Int>> = readFileImpl(sandboxId, toolboxBaseUrl, filePath, startLine, endLine, apiKey, apiUrl)

    private fun parseSandboxSummary(obj: JsonObject): DaytonaSandboxSummary? {
        val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: return null
        val labelsMap = (obj["labels"] as? JsonObject)
            ?.mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { k to it } }
            ?.toMap()
            ?: emptyMap()
        fun JsonObject.optInt(key: String): Int? =
            (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
        val resourcesObj = obj["resources"] as? JsonObject
        val cpu = obj.optInt("cpu") ?: resourcesObj?.optInt("cpu")
        val memory = obj.optInt("memory") ?: resourcesObj?.optInt("memory")
        val disk = obj.optInt("disk") ?: resourcesObj?.optInt("disk")
        val snapshotName = (obj["snapshot"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["snapshot"] as? JsonObject)?.let { (it["name"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
            ?: (obj["snapshotName"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        return DaytonaSandboxSummary(
            id = id,
            state = (obj["state"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: "unknown",
            name = (obj["name"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: labelsMap["name"],
            cpu = cpu,
            memory = memory,
            disk = disk,
            snapshot = snapshotName,
            isPublic = (obj["public"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull ?: false,
            autoStopInterval = obj.optInt("autoStopInterval"),
            autoArchiveInterval = obj.optInt("autoArchiveInterval"),
            autoDeleteInterval = obj.optInt("autoDeleteInterval"),
            createdAt = (obj["createdAt"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull,
            labels = labelsMap,
        )
    }

    suspend fun listSandboxesResult(apiKey: String, apiUrl: String? = null): Result<List<DaytonaSandboxSummary>> =
        suspendRunCatching {
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox", apiKey)
            if (code !in 200..299) error(extractErrorMessage(raw, code))
            val rootEl = json.parseToJsonElement(raw)
            val arr = when (rootEl) {
                is kotlinx.serialization.json.JsonArray -> rootEl
                is JsonObject -> {
                    listOf("items", "data", "sandboxes", "results")
                        .firstNotNullOfOrNull { key -> rootEl[key] as? kotlinx.serialization.json.JsonArray }
                        ?: error("Format respons daftar sandbox Daytona tidak dikenali.")
                }
                else -> error("Format respons daftar sandbox Daytona tidak valid.")
            }
            arr.mapNotNull { el -> (el as? JsonObject)?.let(::parseSandboxSummary) }
        }

    suspend fun listSandboxes(apiKey: String, apiUrl: String? = null): List<DaytonaSandboxSummary> =
        listSandboxesResult(apiKey, apiUrl).getOrDefault(emptyList())

    suspend fun getSandboxSummary(sandboxId: String, apiKey: String, apiUrl: String? = null): Result<DaytonaSandboxSummary> =
        suspendRunCatching {
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
            if (code !in 200..299) error(extractErrorMessage(raw, code))
            val obj = json.parseToJsonElement(raw).jsonObject
            parseSandboxSummary(obj) ?: error("Format respons sandbox Daytona tidak valid.")
        }

    suspend fun setAutoStopInterval(
        sandboxId: String,
        intervalMinutes: Int,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        val safeInterval = intervalMinutes.coerceAtLeast(0)
        val (code, raw) = daytonaRequest(
            "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/autostop/$safeInterval",
            apiKey,
            method = "POST",
        )
        if (code !in 200..299) error(extractErrorMessage(raw, code))
    }

    suspend fun setAutoArchiveInterval(
        sandboxId: String,
        intervalMinutes: Int,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        val safeInterval = intervalMinutes.coerceAtLeast(0)
        val (code, raw) = daytonaRequest(
            "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/autoarchive/$safeInterval",
            apiKey,
            method = "POST",
        )
        if (code !in 200..299) error(extractErrorMessage(raw, code))
    }

    suspend fun setAutoDeleteInterval(
        sandboxId: String,
        intervalMinutes: Int,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        val safeInterval = if (intervalMinutes < 0) -1 else intervalMinutes
        val (code, raw) = daytonaRequest(
            "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/autodelete/$safeInterval",
            apiKey,
            method = "POST",
        )
        if (code !in 200..299) error(extractErrorMessage(raw, code))
    }

    suspend fun setSandboxPublic(
        sandboxId: String,
        isPublic: Boolean,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        val (code, raw) = daytonaRequest(
            "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/public/$isPublic",
            apiKey,
            method = "POST",
        )
        if (code !in 200..299) error(extractErrorMessage(raw, code))
    }

    suspend fun startSandboxResult(sandboxId: String, apiKey: String, apiUrl: String? = null): Result<Unit> =
        suspendRunCatching {
            invalidateSandboxCache(sandboxId)
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/start", apiKey, method = "POST")
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

    suspend fun startSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean =
        startSandboxResult(sandboxId, apiKey, apiUrl).isSuccess

    suspend fun stopSandboxResult(sandboxId: String, apiKey: String, apiUrl: String? = null): Result<Unit> =
        suspendRunCatching {
            invalidateSandboxCache(sandboxId)
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/stop", apiKey, method = "POST")
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

    suspend fun stopSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean =
        stopSandboxResult(sandboxId, apiKey, apiUrl).isSuccess

    suspend fun archiveSandboxResult(sandboxId: String, apiKey: String, apiUrl: String? = null): Result<Unit> =
        suspendRunCatching {
            invalidateSandboxCache(sandboxId)
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/archive", apiKey, method = "POST")
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

    suspend fun archiveSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean =
        archiveSandboxResult(sandboxId, apiKey, apiUrl).isSuccess

    suspend fun restartSandboxAndResumeHosting(
        sandboxId: String,
        port: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Boolean> = suspendRunCatching {
        val base = normalizeBaseUrl(apiUrl)
        val encId = URLEncoder.encode(sandboxId, "UTF-8")
        invalidateSandboxCache(sandboxId)
        daytonaRequest("$base/sandbox/$encId/stop", apiKey, method = "POST")
        repeat(20) {
            val (code, raw) = daytonaRequest("$base/sandbox/$encId", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                if (st in setOf("stopped", "archived")) return@repeat
            }
            delay(1000)
        }
        val (startCode, startRaw) = daytonaRequest("$base/sandbox/$encId/start", apiKey, method = "POST")
        if (startCode !in 200..299) error(extractErrorMessage(startRaw, startCode))
        var active = false
        repeat(45) {
            val (code, raw) = daytonaRequest("$base/sandbox/$encId", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                if (st == "started" || st == "running") {
                    verifiedActiveSandboxAt[sandboxId] = System.currentTimeMillis()
                    active = true
                    return@repeat
                }
            }
            delay(1500)
        }
        if (!active) error("Timeout menunggu sandbox menyala kembali setelah restart.")
        resumeHostingOnBootIfConfiguredImpl(sandboxId, port, apiKey, apiUrl)
    }

    suspend fun deleteSandboxResult(sandboxId: String, apiKey: String, apiUrl: String? = null): Result<Unit> =
        suspendRunCatching {
            invalidateSandboxCache(sandboxId)
            val base = normalizeBaseUrl(apiUrl)
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey, method = "DELETE")
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

    suspend fun deleteSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean =
        deleteSandboxResult(sandboxId, apiKey, apiUrl).isSuccess

    suspend fun execShellWithCwdStreaming(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        command: String,
        currentCwd: String = "~/adam-app",
        timeoutSec: Int = 240,
        apiKey: String,
        apiUrl: String? = null,
        onProgressOutput: (String) -> Unit = {},
    ): Pair<DaytonaExecResult, String> = execShellWithCwdStreamingImpl(
        sandboxId, toolboxBaseUrl, command, currentCwd, timeoutSec, apiKey, apiUrl, onProgressOutput,
    )

    suspend fun inspectVmTelemetry(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        currentCwd: String = "~/adam-app",
        targetPort: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<DaytonaVmTelemetry> = inspectVmTelemetryImpl(
        sandboxId, toolboxBaseUrl, currentCwd, targetPort, apiKey, apiUrl,
    )

    suspend fun readEnvFile(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = readEnvFileImpl(sandboxId, apiKey, apiUrl)

    suspend fun writeEnvFile(
        sandboxId: String,
        envContent: String,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = writeEnvFileImpl(sandboxId, envContent, apiKey, apiUrl)

    suspend fun indexWorkspaceCode(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = indexWorkspaceCodeImpl(sandboxId, toolboxBaseUrl, apiKey, apiUrl)

    suspend fun locateCodeInSandbox(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        query: String,
        dir: String = "",
        kind: String = "all",
        isRegex: Boolean = false,
        includeSnippet: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = locateCodeInSandboxImpl(
        sandboxId, toolboxBaseUrl, query, dir, kind, isRegex, includeSnippet, apiKey, apiUrl,
    )

    suspend fun outlineFileInSandbox(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        filePath: String,
        query: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = outlineFileInSandboxImpl(sandboxId, toolboxBaseUrl, filePath, query, apiKey, apiUrl)

    suspend fun readSymbolInSandbox(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        filePath: String,
        symbolName: String,
        contextLines: Int = 6,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = readSymbolInSandboxImpl(
        sandboxId, toolboxBaseUrl, filePath, symbolName, contextLines, apiKey, apiUrl,
    )

    suspend fun traceFeatureInSandbox(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        query: String,
        entryPath: String = "",
        depth: Int = 2,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = traceFeatureInSandboxImpl(
        sandboxId, toolboxBaseUrl, query, entryPath, depth, apiKey, apiUrl,
    )

    suspend fun capturePreviewScreenshots(
        sandboxId: String?,
        projectId: String = "",
        files: List<Pair<String, String>> = emptyList(),
        deletedPaths: List<String> = emptyList(),
        port: Int = 5173,
        route: String = "/",
        viewports: List<String> = listOf("desktop", "mobile"),
        fullPage: Boolean = false,
        selector: String? = null,
        textTarget: String? = null,
        scrollPercent: Int? = null,
        captureScope: String = "auto",
        actions: List<DaytonaScreenshotAction> = emptyList(),
        allowGradients: Boolean = true,
        allowMultiStopGradients: Boolean = false,
        auditVariants: Boolean = true,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaScreenshotResult = capturePreviewScreenshotsImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        files = files,
        deletedPaths = deletedPaths,
        port = port,
        route = route,
        viewports = viewports,
        fullPage = fullPage,
        selector = selector,
        textTarget = textTarget,
        scrollPercent = scrollPercent,
        captureScope = captureScope,
        actions = actions,
        allowGradients = allowGradients,
        allowMultiStopGradients = allowMultiStopGradients,
        auditVariants = auditVariants,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun manageSandboxEnv(
        sandboxId: String?,
        projectId: String = "",
        action: String,
        targetFile: String = ".env",
        vars: Map<String, String> = emptyMap(),
        keys: List<String> = emptyList(),
        apiKey: String,
        apiUrl: String? = null,
    ): Result<JSONObject> = manageSandboxEnvImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        action = action,
        targetFile = targetFile,
        vars = vars,
        keys = keys,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun installPackagesInSandbox(
        sandboxId: String?,
        projectId: String = "",
        manager: String,
        packages: List<String>,
        dev: Boolean = false,
        subdir: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Result<JSONObject> = installPackagesInSandboxImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        manager = manager,
        packages = packages,
        dev = dev,
        subdir = subdir,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun runSandboxGit(
        sandboxId: String?,
        projectId: String = "",
        action: String,
        branch: String = "",
        create: Boolean = false,
        message: String = "",
        paths: List<String> = emptyList(),
        remote: String = "origin",
        limit: Int = 10,
        githubToken: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Result<JSONObject> = runSandboxGitImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        action = action,
        branch = branch,
        create = create,
        message = message,
        paths = paths,
        remote = remote,
        limit = limit,
        githubToken = githubToken,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )

    suspend fun inspectSqliteDb(
        sandboxId: String?,
        projectId: String = "",
        action: String,
        dbPath: String = "",
        sql: String = "",
        maxRows: Int = 50,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<JSONObject> = inspectSqliteDbImpl(
        sandboxId = sandboxId,
        projectId = projectId,
        action = action,
        dbPath = dbPath,
        sql = sql,
        maxRows = maxRows,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
}
