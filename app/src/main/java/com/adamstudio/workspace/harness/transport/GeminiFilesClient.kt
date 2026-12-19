package com.adamstudio.workspace.harness.transport

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.remote.DaytonaGeminiRelayPayload
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.data.remote.isDaytonaRelayEligibleMime
import com.adamstudio.workspace.data.remote.prepareGeminiRelayPayloadInSandbox
import com.adamstudio.workspace.data.remote.stageLocalMediaFileForRelay
import com.adamstudio.workspace.data.remote.suspendRunCatching
import com.adamstudio.workspace.data.remote.uploadVmFileToResumableUrl
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.HarnessRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

internal const val INLINE_ATTACHMENT_MAX_BYTES = 12_000_000L
internal const val FILES_API_ATTACHMENT_MAX_BYTES = 200_000_000L
internal const val PENDING_FILE_UPLOAD_MARKER_KEY = "__adamPendingFileUpload"
internal const val MAX_RELAY_UPLOAD_KEY_ATTEMPTS = 3
internal const val MAX_ROUNDS_WITH_RAW_MEDIA_REF = 2

internal class GeminiFileProcessingException(
    message: String,
    val isTimeout: Boolean = false,
) : IllegalStateException(message)

internal data class UploadedGeminiFile(
    val name: String,
    val uri: String,
    val mimeType: String,
    val state: String,
    val uploadedAtMs: Long = System.currentTimeMillis(),
)

internal data class DaytonaFilesRelayConfig(
    val sandboxIdProvider: suspend () -> String?,
    val apiKey: String,
    val apiUrl: String? = null,
)

internal data class StagedDaytonaRelayEntry(
    val sandboxId: String,
    val rawRemotePath: String,
    val payload: DaytonaGeminiRelayPayload,
    val toolboxBaseUrl: String?,
)

/**
 * Shared state for large Files API uploads across an entire streaming session
 * (all agent rounds plus outer `Auto-Continue` attempts) so retry caps and
 * Daytona-staged proxies are never reset mid-run.
 */
internal class FilesUploadRunTracker(
    val maxDirectKeysPerRun: Int = MAX_FILES_UPLOAD_KEY_ATTEMPTS,
    val maxRelayKeysPerRun: Int = MAX_RELAY_UPLOAD_KEY_ATTEMPTS,
    val relayConfig: DaytonaFilesRelayConfig? = null,
    val attemptedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    val stagedByLocalKey: ConcurrentHashMap<String, StagedDaytonaRelayEntry> = ConcurrentHashMap(),
    val stagedRemotePathsByLocalPath: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
    val relayDisabledForRun: AtomicBoolean = AtomicBoolean(false),
    val exhausted: AtomicBoolean = AtomicBoolean(false),
    val deliveredMediaRounds: AtomicInteger = AtomicInteger(0),
) {
    fun withRelayConfig(config: DaytonaFilesRelayConfig?): FilesUploadRunTracker =
        FilesUploadRunTracker(
            maxDirectKeysPerRun = maxDirectKeysPerRun,
            maxRelayKeysPerRun = maxRelayKeysPerRun,
            relayConfig = config,
            attemptedKeys = attemptedKeys,
            stagedByLocalKey = stagedByLocalKey,
            stagedRemotePathsByLocalPath = stagedRemotePathsByLocalPath,
            relayDisabledForRun = relayDisabledForRun,
            exhausted = exhausted,
            deliveredMediaRounds = deliveredMediaRounds,
        )

    fun isRelayCurrentlyAvailable(): Boolean = relayConfig != null && !relayDisabledForRun.get()

    fun activeKeyCap(): Int = if (isRelayCurrentlyAvailable()) maxRelayKeysPerRun else maxDirectKeysPerRun
}

private data class FileUploadCacheKey(
    val baseUrl: String,
    val keyFingerprint: String,
    val filePath: String,
    val fileSize: Long,
    val lastModified: Long,
)

/**
 * Streams large media/document attachments (> 12 MB up to 200 MB) to Gemini's official
 * Resumable Files API (`/upload/v1beta/files`) without buffering files into memory or
 * inflating payloads with Base64. When a Daytona VM sandbox is active, eligible video/audio
 * files are uploaded once from the phone to the VM, optionally compressed to a lightweight
 * 480p proxy inside the VM, and streamed from the VM to a pre-authorized single-use
 * `X-Goog-Upload-URL` so the Gemini API key never leaves the phone.
 */
internal object GeminiFilesClient {
    private val sessionCache = ConcurrentHashMap<FileUploadCacheKey, UploadedGeminiFile>()
    private const val CACHE_TTL_MS = 45L * 60L * 1000L
    private const val DIRECT_UPLOAD_PROGRESS_THROTTLE_MS = 400L
    private const val DIRECT_UPLOAD_CHUNK_BYTES = 512L * 1024L

    internal fun clearCacheForTest() {
        sessionCache.clear()
    }

    internal fun apiKeyFingerprint(apiKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(apiKey.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun localFileKey(file: File): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"

    internal fun buildPendingUploadMarker(
        localPath: String,
        mimeType: String,
        displayName: String,
        attachmentId: String = "",
    ): JSONObject = JSONObject().put(
        PENDING_FILE_UPLOAD_MARKER_KEY,
        JSONObject()
            .put("localPath", localPath)
            .put("mimeType", mimeType)
            .put("displayName", displayName)
            .apply { if (attachmentId.isNotBlank()) put("attachmentId", attachmentId) },
    )

    internal fun containsPendingFileUpload(contents: JSONArray): Boolean {
        for (i in 0 until contents.length()) {
            val parts = contents.optJSONObject(i)?.optJSONArray("parts") ?: continue
            for (j in 0 until parts.length()) {
                if (parts.optJSONObject(j)?.has(PENDING_FILE_UPLOAD_MARKER_KEY) == true) return true
            }
        }
        return false
    }

    internal fun containsRelayEligiblePendingFileUpload(contents: JSONArray): Boolean {
        for (i in 0 until contents.length()) {
            val parts = contents.optJSONObject(i)?.optJSONArray("parts") ?: continue
            for (j in 0 until parts.length()) {
                val marker = parts.optJSONObject(j)?.optJSONObject(PENDING_FILE_UPLOAD_MARKER_KEY) ?: continue
                if (isDaytonaRelayEligibleMime(marker.optString("mimeType"))) return true
            }
        }
        return false
    }

    internal fun areAllPendingUploadsCachedActive(
        contents: JSONArray,
        apiKey: String,
        geminiBaseUrl: String,
    ): Boolean {
        val normalizedBase = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val fp = apiKeyFingerprint(apiKey)
        val now = System.currentTimeMillis()
        var foundAny = false
        for (i in 0 until contents.length()) {
            val parts = contents.optJSONObject(i)?.optJSONArray("parts") ?: continue
            for (j in 0 until parts.length()) {
                val marker = parts.optJSONObject(j)?.optJSONObject(PENDING_FILE_UPLOAD_MARKER_KEY) ?: continue
                foundAny = true
                val file = File(marker.optString("localPath"))
                if (!file.exists() || !file.isFile) return false
                val key = FileUploadCacheKey(
                    baseUrl = normalizedBase,
                    keyFingerprint = fp,
                    filePath = file.absolutePath,
                    fileSize = file.length(),
                    lastModified = file.lastModified(),
                )
                val cached = sessionCache[key] ?: return false
                if (cached.state != "ACTIVE" || now - cached.uploadedAtMs > CACHE_TTL_MS) return false
            }
        }
        return foundAny
    }

    internal fun replacePendingFileUploadMarkersWithSummary(
        contents: JSONArray,
        stagedRemotePathsByLocalPath: Map<String, String> = emptyMap(),
    ): Int {
        var replaced = 0
        for (i in 0 until contents.length()) {
            val parts = contents.optJSONObject(i)?.optJSONArray("parts") ?: continue
            for (j in 0 until parts.length()) {
                val marker = parts.optJSONObject(j)?.optJSONObject(PENDING_FILE_UPLOAD_MARKER_KEY) ?: continue
                val localPath = marker.optString("localPath")
                val displayName = marker.optString("displayName", "attachment").ifBlank { "attachment" }
                val mimeType = marker.optString("mimeType", "application/octet-stream")
                val attachmentId = marker.optString("attachmentId", "")
                val file = File(localPath)
                val sizeLabel = if (file.exists() && file.length() > 0L) {
                    StudioFormatUtils.formatBytes(file.length())
                } else {
                    "ukuran besar"
                }
                val remotePath = stagedRemotePathsByLocalPath[localPath].orEmpty()
                val vmHint = buildString {
                    if (remotePath.isNotBlank()) {
                        append(" File asli sudah tersimpan di Daytona VM: `$remotePath`")
                        if (attachmentId.isNotBlank()) append(" (attachmentId=`$attachmentId`)")
                        append(" — langsung gunakan `sandbox_video_clipper` (`probe`/`transcribe`/`cut_clip`) tanpa mengunggah ulang.")
                    } else if (attachmentId.isNotBlank()) {
                        append(" (attachmentId=`$attachmentId`).")
                    }
                }
                parts.put(
                    j,
                    JSONObject().put(
                        "text",
                        "\n\n[Media Besar Sudah Dianalisis: $displayName ($mimeType, $sizeLabel) — sudah dikirim & diterima Gemini pada putaran awal sesi ini; referensi mentah dilepas untuk menghemat kuota token.$vmHint]",
                    ),
                )
                replaced += 1
            }
        }
        return replaced
    }

    internal suspend fun resolvePendingFileUploadParts(
        runtime: HarnessRuntime,
        contents: JSONArray,
        apiKey: String,
        geminiBaseUrl: String,
        onStatus: (String) -> Unit = {},
        runTracker: FilesUploadRunTracker? = null,
    ): Result<JSONArray> {
        if (!containsPendingFileUpload(contents)) {
            return Result.success(contents)
        }
        val cloned = JSONArray(contents.toString())
        for (i in 0 until cloned.length()) {
            val parts = cloned.optJSONObject(i)?.optJSONArray("parts") ?: continue
            for (j in 0 until parts.length()) {
                val part = parts.optJSONObject(j) ?: continue
                val marker = part.optJSONObject(PENDING_FILE_UPLOAD_MARKER_KEY) ?: continue
                val localPath = marker.optString("localPath")
                val mimeType = marker.optString("mimeType", "application/octet-stream")
                val displayName = marker.optString("displayName", "attachment")
                val attachmentId = marker.optString("attachmentId", "")
                val file = File(localPath)
                if (!file.exists() || !file.isFile) {
                    return Result.failure(
                        IllegalStateException("File lampiran '$displayName' tidak ditemukan lagi di penyimpanan lokal."),
                    )
                }
                val uploaded = uploadFileResumable(
                    runtime = runtime,
                    file = file,
                    mimeType = mimeType,
                    displayName = displayName,
                    apiKey = apiKey,
                    geminiBaseUrl = geminiBaseUrl,
                    onStatus = onStatus,
                    maxPolls = 36,
                    attachmentId = attachmentId,
                    runTracker = runTracker,
                ).getOrElse { err ->
                    return Result.failure(err)
                }
                parts.put(
                    j,
                    JSONObject().put(
                        "fileData",
                        JSONObject()
                            .put("mimeType", uploaded.mimeType.ifBlank { mimeType })
                            .put("fileUri", uploaded.uri),
                    ),
                )
            }
        }
        return Result.success(cloned)
    }

    internal suspend fun uploadFileResumable(
        runtime: HarnessRuntime,
        file: File,
        mimeType: String,
        displayName: String,
        apiKey: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onStatus: (String) -> Unit = {},
        maxPolls: Int = 36,
        attachmentId: String = "",
        runTracker: FilesUploadRunTracker? = null,
    ): Result<UploadedGeminiFile> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(IllegalStateException("File tidak ditemukan: ${file.name}"))
        }
        val fileSize = file.length()
        if (fileSize <= 0L) {
            return Result.failure(IllegalStateException("File kosong: ${file.name}"))
        }
        if (fileSize > FILES_API_ATTACHMENT_MAX_BYTES) {
            return Result.failure(
                IllegalStateException("Ukuran file melebihi batas maksimal ${FILES_API_ATTACHMENT_MAX_BYTES / (1024 * 1024)} MB"),
            )
        }

        val normalizedBase = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val cacheKey = FileUploadCacheKey(
            baseUrl = normalizedBase,
            keyFingerprint = apiKeyFingerprint(apiKey),
            filePath = file.absolutePath,
            fileSize = fileSize,
            lastModified = file.lastModified(),
        )
        sessionCache[cacheKey]?.let { cached ->
            val fresh = System.currentTimeMillis() - cached.uploadedAtMs <= CACHE_TTL_MS
            if (fresh && cached.state == "ACTIVE") {
                return Result.success(cached)
            }
            if (fresh && cached.state == "PROCESSING" && cached.name.isNotBlank()) {
                onStatus("Melanjutkan pengecekan media $displayName di server Gemini…")
                val polled = awaitFileActive(
                    runtime = runtime,
                    normalizedBase = normalizedBase,
                    fileName = cached.name,
                    fallbackMime = mimeType,
                    apiKey = apiKey,
                    maxPolls = maxPolls,
                ).getOrElse { err ->
                    if (err is GeminiFileProcessingException && !err.isTimeout) {
                        sessionCache.remove(cacheKey, cached)
                    }
                    return Result.failure(err)
                }
                val finalized = polled.copy(state = "ACTIVE", uploadedAtMs = System.currentTimeMillis())
                sessionCache[cacheKey] = finalized
                return Result.success(finalized)
            }
            sessionCache.remove(cacheKey, cached)
        }

        var uploaded: UploadedGeminiFile? = null
        if (runTracker != null && runTracker.isRelayCurrentlyAvailable() && isDaytonaRelayEligibleMime(mimeType)) {
            when (
                val relayOutcome = tryUploadViaDaytonaRelay(
                    runtime = runtime,
                    file = file,
                    mimeType = mimeType,
                    displayName = displayName,
                    attachmentId = attachmentId,
                    apiKey = apiKey,
                    normalizedBase = normalizedBase,
                    runTracker = runTracker,
                    onStatus = onStatus,
                )
            ) {
                is RelayOutcome.Uploaded -> uploaded = relayOutcome.file
                is RelayOutcome.GeminiRejected -> return Result.failure(relayOutcome.error)
                is RelayOutcome.FallbackToDirect -> {
                    runTracker.relayDisabledForRun.set(true)
                    onStatus("Relay Daytona terkendala (${relayOutcome.reason.take(80)}) — beralih ke upload langsung…")
                }
            }
        }

        if (uploaded == null) {
            uploaded = uploadDirectlyFromPhone(
                runtime = runtime,
                file = file,
                fileSize = fileSize,
                mimeType = mimeType,
                displayName = displayName,
                apiKey = apiKey,
                normalizedBase = normalizedBase,
                onStatus = onStatus,
            ).getOrElse { return Result.failure(it) }
        }

        var current = uploaded
        if (current.state == "PROCESSING" && current.name.isNotBlank()) {
            sessionCache[cacheKey] = current.copy(uploadedAtMs = System.currentTimeMillis())
            onStatus("Memproses media $displayName di server Gemini…")
            current = awaitFileActive(
                runtime = runtime,
                normalizedBase = normalizedBase,
                fileName = current.name,
                fallbackMime = mimeType,
                apiKey = apiKey,
                maxPolls = maxPolls,
            ).getOrElse { err ->
                if (err is GeminiFileProcessingException && !err.isTimeout) {
                    sessionCache.remove(cacheKey)
                }
                return Result.failure(err)
            }
        } else if (current.state == "FAILED") {
            return Result.failure(
                GeminiFileProcessingException(
                    "Server Gemini gagal memproses file '$displayName'.",
                    isTimeout = false,
                ),
            )
        }

        val finalized = current.copy(state = "ACTIVE", uploadedAtMs = System.currentTimeMillis())
        sessionCache[cacheKey] = finalized
        return Result.success(finalized)
    }

    private sealed interface RelayOutcome {
        data class Uploaded(val file: UploadedGeminiFile) : RelayOutcome
        data class GeminiRejected(val error: Throwable) : RelayOutcome
        data class FallbackToDirect(val reason: String) : RelayOutcome
    }

    private suspend fun tryUploadViaDaytonaRelay(
        runtime: HarnessRuntime,
        file: File,
        mimeType: String,
        displayName: String,
        attachmentId: String,
        apiKey: String,
        normalizedBase: String,
        runTracker: FilesUploadRunTracker,
        onStatus: (String) -> Unit,
    ): RelayOutcome {
        val relay = runTracker.relayConfig ?: return RelayOutcome.FallbackToDirect("konfigurasi kosong")
        val localKey = localFileKey(file)
        val stagedEntry = runTracker.stagedByLocalKey[localKey] ?: run {
            val sandboxId = try {
                relay.sandboxIdProvider()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return RelayOutcome.FallbackToDirect(e.message ?: "sandbox tidak siap")
            }
            if (sandboxId.isNullOrBlank()) {
                return RelayOutcome.FallbackToDirect("sandbox Daytona belum tersedia")
            }
            val staged = runtime.daytonaClient.stageLocalMediaFileForRelay(
                sandboxId = sandboxId,
                localFile = file,
                attachmentId = attachmentId,
                displayName = displayName,
                mimeType = mimeType,
                apiKey = relay.apiKey,
                apiUrl = relay.apiUrl,
                onStatus = onStatus,
            ).getOrElse { err ->
                if (err is CancellationException) throw err
                return RelayOutcome.FallbackToDirect(err.message ?: "gagal upload ke Daytona VM")
            }
            runTracker.stagedRemotePathsByLocalPath[file.absolutePath] = staged.remotePath
            val payload = runtime.daytonaClient.prepareGeminiRelayPayloadInSandbox(
                sandboxId = staged.sandboxId,
                remoteRawPath = staged.remotePath,
                rawSizeBytes = staged.totalBytes,
                mimeType = mimeType,
                apiKey = relay.apiKey,
                apiUrl = relay.apiUrl,
                toolboxBaseUrl = staged.toolboxBaseUrl,
                onStatus = onStatus,
            ).getOrElse { err ->
                if (err is CancellationException) throw err
                return RelayOutcome.FallbackToDirect(err.message ?: "gagal menyiapkan file di VM")
            }
            StagedDaytonaRelayEntry(
                sandboxId = staged.sandboxId,
                rawRemotePath = staged.remotePath,
                payload = payload,
                toolboxBaseUrl = staged.toolboxBaseUrl,
            ).also { runTracker.stagedByLocalKey[localKey] = it }
        }

        val payload = stagedEntry.payload
        val uploadUrl = startResumableUploadSession(
            runtime = runtime,
            normalizedBase = normalizedBase,
            apiKey = apiKey,
            displayName = displayName,
            contentLength = payload.sizeBytes,
            mimeType = payload.mimeType,
        ).getOrElse { err ->
            if (err is CancellationException) throw err
            return RelayOutcome.GeminiRejected(err)
        }

        val sizeLabel = StudioFormatUtils.formatBytes(payload.sizeBytes)
        if (payload.isProxy) {
            onStatus("Meneruskan proxy video ($sizeLabel) dari Daytona VM ke Gemini (tanpa upload ulang HP)…")
        } else {
            onStatus("Meneruskan $displayName ($sizeLabel) dari Daytona VM ke Gemini…")
        }

        val relayResp = runtime.daytonaClient.uploadVmFileToResumableUrl(
            sandboxId = stagedEntry.sandboxId,
            remoteFilePath = payload.remoteFilePath,
            uploadUrl = uploadUrl,
            apiKey = relay.apiKey,
            apiUrl = relay.apiUrl,
            toolboxBaseUrl = stagedEntry.toolboxBaseUrl,
        ).getOrElse { err ->
            if (err is CancellationException) throw err
            return RelayOutcome.FallbackToDirect(err.message ?: "relay HTTP gagal")
        }

        if (relayResp.httpCode !in 200..299) {
            val msg = extractGeminiErrorMessage(relayResp.responseBody, relayResp.httpCode)
            return RelayOutcome.GeminiRejected(
                IllegalStateException("Gagal mengunggah file ke Gemini Files API (${relayResp.httpCode}): $msg"),
            )
        }

        val parsed = runCatching {
            parseUploadedFileJson(relayResp.responseBody, fallbackMime = payload.mimeType)
        }.getOrElse { err ->
            return RelayOutcome.FallbackToDirect(err.message ?: "respons Gemini tidak valid")
        }
        return RelayOutcome.Uploaded(parsed)
    }

    private suspend fun startResumableUploadSession(
        runtime: HarnessRuntime,
        normalizedBase: String,
        apiKey: String,
        displayName: String,
        contentLength: Long,
        mimeType: String,
    ): Result<String> {
        val startUrl = "$normalizedBase/upload/v1beta/files"
        val startMetadata = JSONObject().put(
            "file",
            JSONObject().put("display_name", displayName.take(120)),
        ).toString()

        val startRequest = Request.Builder()
            .url(startUrl)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("X-Goog-Upload-Protocol", "resumable")
            .addHeader("X-Goog-Upload-Command", "start")
            .addHeader("X-Goog-Upload-Header-Content-Length", contentLength.toString())
            .addHeader("X-Goog-Upload-Header-Content-Type", mimeType)
            .addHeader("Content-Type", "application/json")
            .post(startMetadata.toRequestBody(runtime.mediaJson))
            .build()

        return suspendRunCatching {
            runtime.quickClient.newCall(startRequest).executeCancellable(runtime.activeCalls) { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    val msg = extractGeminiErrorMessage(errBody, resp.code)
                    val customHint = if ((resp.code == 404 || resp.code == 405 || resp.code == 501) &&
                        normalizedBase != AppSettings.DEFAULT_GEMINI_BASE_URL
                    ) {
                        " (Custom Gemini Base URL '$normalizedBase' belum mendukung endpoint /upload/v1beta/files)"
                    } else {
                        ""
                    }
                    error("Gagal memulai upload Files API (${resp.code}): $msg$customHint")
                }
                resp.header("X-Goog-Upload-URL")?.takeIf { it.isNotBlank() }
                    ?: resp.header("x-goog-upload-url")?.takeIf { it.isNotBlank() }
                    ?: error("Header X-Goog-Upload-URL tidak dikembalikan oleh Gemini Files API")
            }
        }
    }

    private suspend fun uploadDirectlyFromPhone(
        runtime: HarnessRuntime,
        file: File,
        fileSize: Long,
        mimeType: String,
        displayName: String,
        apiKey: String,
        normalizedBase: String,
        onStatus: (String) -> Unit,
    ): Result<UploadedGeminiFile> {
        val mbLabel = String.format(Locale.US, "%.1f MB", fileSize / (1024.0 * 1024.0))
        onStatus("Mengunggah $displayName ($mbLabel) via Gemini Files API…")

        val uploadUrl = startResumableUploadSession(
            runtime = runtime,
            normalizedBase = normalizedBase,
            apiKey = apiKey,
            displayName = displayName,
            contentLength = fileSize,
            mimeType = mimeType,
        ).getOrElse { return Result.failure(it) }

        val streamingBody = object : RequestBody() {
            override fun contentType(): MediaType? = mimeType.toMediaTypeOrNull()
            override fun contentLength(): Long = fileSize
            override fun isOneShot(): Boolean = true
            override fun writeTo(sink: BufferedSink) {
                var written = 0L
                var lastEmitMs = System.currentTimeMillis()
                val buf = Buffer()
                file.source().use { src ->
                    while (true) {
                        val read = src.read(buf, DIRECT_UPLOAD_CHUNK_BYTES)
                        if (read == -1L) break
                        sink.write(buf, read)
                        written += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= DIRECT_UPLOAD_PROGRESS_THROTTLE_MS || written >= fileSize) {
                            lastEmitMs = now
                            val pct = ((written * 100L) / fileSize).coerceIn(0L, 100L)
                            onStatus("Mengunggah $displayName ($pct%) via Gemini Files API…")
                        }
                    }
                }
            }
        }

        val uploadRequest = Request.Builder()
            .url(uploadUrl)
            .addHeader("X-Goog-Upload-Offset", "0")
            .addHeader("X-Goog-Upload-Command", "upload, finalize")
            .post(streamingBody)
            .build()

        return suspendRunCatching {
            runtime.uploadClient.newCall(uploadRequest).executeCancellable(runtime.activeCalls) { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = extractGeminiErrorMessage(rawBody, resp.code)
                    error("Gagal mengunggah file ke Gemini Files API (${resp.code}): $msg")
                }
                parseUploadedFileJson(rawBody, fallbackMime = mimeType)
            }
        }
    }

    private fun parseUploadedFileJson(rawJson: String, fallbackMime: String): UploadedGeminiFile {
        val root = JSONObject(rawJson)
        val fileObj = root.optJSONObject("file") ?: root
        val name = fileObj.optString("name", "")
        val uri = fileObj.optString("uri", "")
            .ifBlank { error("Response Gemini Files API tidak menyertakan file.uri") }
        val mime = fileObj.optString("mimeType", "").ifBlank { fallbackMime }
        val state = fileObj.optString("state", "ACTIVE").uppercase(Locale.US)
        return UploadedGeminiFile(name = name, uri = uri, mimeType = mime, state = state)
    }

    private suspend fun awaitFileActive(
        runtime: HarnessRuntime,
        normalizedBase: String,
        fileName: String,
        fallbackMime: String,
        apiKey: String,
        maxPolls: Int = 36,
    ): Result<UploadedGeminiFile> {
        val cleanName = fileName.trimStart('/')
        val encodedPath = cleanName.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8") }
        val statusUrl = "$normalizedBase/v1beta/$encodedPath"
        var delayMs = 1000L

        repeat(maxPolls) {
            if (!coroutineContext.isActive) throw CancellationException()
            val req = Request.Builder()
                .url(statusUrl)
                .addHeader("x-goog-api-key", apiKey)
                .get()
                .build()
            val pollResult = suspendRunCatching {
                runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("Gagal memeriksa status file (${resp.code}): ${extractGeminiErrorMessage(raw, resp.code)}")
                    }
                    parseUploadedFileJson(raw, fallbackMime = fallbackMime)
                }
            }
            val parsed = pollResult.getOrElse { return Result.failure(it) }
            when (parsed.state) {
                "ACTIVE" -> return Result.success(parsed)
                "FAILED" -> return Result.failure(
                    GeminiFileProcessingException(
                        "Pemrosesan file media gagal di server Gemini.",
                        isTimeout = false,
                    ),
                )
            }
            delay(delayMs)
            delayMs = (delayMs * 13L / 10L).coerceAtMost(3_500L)
        }
        return Result.failure(
            GeminiFileProcessingException(
                "Timeout menunggu file media selesai diproses di Gemini Files API.",
                isTimeout = true,
            ),
        )
    }
}
