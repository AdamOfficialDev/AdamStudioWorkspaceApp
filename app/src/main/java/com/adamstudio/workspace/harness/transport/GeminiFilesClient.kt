package com.adamstudio.workspace.harness.transport

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.data.remote.suspendRunCatching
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
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

internal const val INLINE_ATTACHMENT_MAX_BYTES = 12_000_000L
internal const val FILES_API_ATTACHMENT_MAX_BYTES = 200_000_000L
internal const val PENDING_FILE_UPLOAD_MARKER_KEY = "__adamPendingFileUpload"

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
 * inflating payloads with Base64. Caches `(keyFingerprint, file)` entries so multi-round
 * agent runs do not re-upload, while key rotation automatically re-uploads for the active key.
 */
internal object GeminiFilesClient {
    private val sessionCache = ConcurrentHashMap<FileUploadCacheKey, UploadedGeminiFile>()
    private const val CACHE_TTL_MS = 45L * 60L * 1000L

    internal fun clearCacheForTest() {
        sessionCache.clear()
    }

    internal fun apiKeyFingerprint(apiKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(apiKey.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    internal fun buildPendingUploadMarker(
        localPath: String,
        mimeType: String,
        displayName: String,
    ): JSONObject = JSONObject().put(
        PENDING_FILE_UPLOAD_MARKER_KEY,
        JSONObject()
            .put("localPath", localPath)
            .put("mimeType", mimeType)
            .put("displayName", displayName),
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

    internal suspend fun resolvePendingFileUploadParts(
        runtime: HarnessRuntime,
        contents: JSONArray,
        apiKey: String,
        geminiBaseUrl: String,
        onStatus: (String) -> Unit = {},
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

        val mbLabel = String.format(java.util.Locale.US, "%.1f MB", fileSize / (1024.0 * 1024.0))
        onStatus("Mengunggah $displayName ($mbLabel) via Gemini Files API…")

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
            .addHeader("X-Goog-Upload-Header-Content-Length", fileSize.toString())
            .addHeader("X-Goog-Upload-Header-Content-Type", mimeType)
            .addHeader("Content-Type", "application/json")
            .post(startMetadata.toRequestBody(runtime.mediaJson))
            .build()

        val uploadUrlResult = suspendRunCatching {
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
        val uploadUrl = uploadUrlResult.getOrElse { return Result.failure(it) }

        val streamingBody = object : RequestBody() {
            override fun contentType(): MediaType? = mimeType.toMediaTypeOrNull()
            override fun contentLength(): Long = fileSize
            override fun writeTo(sink: BufferedSink) {
                file.source().use { src ->
                    sink.writeAll(src)
                }
            }
        }

        val uploadRequest = Request.Builder()
            .url(uploadUrl)
            .addHeader("X-Goog-Upload-Offset", "0")
            .addHeader("X-Goog-Upload-Command", "upload, finalize")
            .post(streamingBody)
            .build()

        val uploadedResult = suspendRunCatching {
            runtime.streamClient.newCall(uploadRequest).executeCancellable(runtime.activeCalls) { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = extractGeminiErrorMessage(rawBody, resp.code)
                    error("Gagal mengunggah file ke Gemini Files API (${resp.code}): $msg")
                }
                parseUploadedFileJson(rawBody, fallbackMime = mimeType)
            }
        }
        var uploaded = uploadedResult.getOrElse { return Result.failure(it) }

        if (uploaded.state == "PROCESSING" && uploaded.name.isNotBlank()) {
            sessionCache[cacheKey] = uploaded.copy(uploadedAtMs = System.currentTimeMillis())
            onStatus("Memproses media $displayName di server Gemini…")
            uploaded = awaitFileActive(
                runtime = runtime,
                normalizedBase = normalizedBase,
                fileName = uploaded.name,
                fallbackMime = mimeType,
                apiKey = apiKey,
                maxPolls = maxPolls,
            ).getOrElse { err ->
                if (err is GeminiFileProcessingException && !err.isTimeout) {
                    sessionCache.remove(cacheKey)
                }
                return Result.failure(err)
            }
        } else if (uploaded.state == "FAILED") {
            return Result.failure(
                GeminiFileProcessingException(
                    "Server Gemini gagal memproses file '$displayName'.",
                    isTimeout = false,
                ),
            )
        }

        val finalized = uploaded.copy(state = "ACTIVE", uploadedAtMs = System.currentTimeMillis())
        sessionCache[cacheKey] = finalized
        return Result.success(finalized)
    }

    private fun parseUploadedFileJson(rawJson: String, fallbackMime: String): UploadedGeminiFile {
        val root = JSONObject(rawJson)
        val fileObj = root.optJSONObject("file") ?: root
        val name = fileObj.optString("name", "")
        val uri = fileObj.optString("uri", "")
            .ifBlank { error("Response Gemini Files API tidak menyertakan file.uri") }
        val mime = fileObj.optString("mimeType", "").ifBlank { fallbackMime }
        val state = fileObj.optString("state", "ACTIVE").uppercase()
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
