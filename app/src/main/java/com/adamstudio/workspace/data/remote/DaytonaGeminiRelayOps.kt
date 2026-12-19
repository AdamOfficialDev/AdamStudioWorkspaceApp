package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.domain.StudioFormatUtils
import java.io.File
import java.util.Locale

const val GEMINI_RELAY_PROXY_DIR_NAME: String = ".gemini-proxies"
const val GEMINI_RELAY_PROXY_THRESHOLD_BYTES: Long = 18_000_000L

private const val PROXY_RESULT_PREFIX = "__ADAM_PROXY_RESULT__="
private const val RELAY_RC_PREFIX = "__ADAM_RELAY_RC__="
private const val RELAY_CODE_PREFIX = "__ADAM_RELAY_CODE__="
private const val RELAY_ERR_PREFIX = "__ADAM_RELAY_ERR__="
private const val RELAY_BODY_START = "__ADAM_RELAY_BODY_START__"
private const val RELAY_BODY_END = "__ADAM_RELAY_BODY_END__"

data class DaytonaStagedMedia(
    val sandboxId: String,
    val remotePath: String,
    val totalBytes: Long,
    val reusedExisting: Boolean,
    val toolboxBaseUrl: String? = null,
)

data class DaytonaGeminiRelayPayload(
    val remoteFilePath: String,
    val sizeBytes: Long,
    val mimeType: String,
    val isProxy: Boolean,
)

data class DaytonaGeminiRelayUploadResponse(
    val httpCode: Int,
    val responseBody: String,
)

fun isDaytonaRelayEligibleMime(mimeType: String?): Boolean {
    val norm = mimeType?.trim()?.lowercase(Locale.US)?.substringBefore(';').orEmpty()
    return norm.startsWith("video/") || norm.startsWith("audio/")
}

internal fun isSafeResumableUploadUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.length > 4096) return false
    if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return false
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F || it == '"' || it == '\\' }) {
        return false
    }
    return true
}

/**
 * Ensures [localFile] is stored once inside `$HOME/.adam-media/` on the Daytona VM.
 * Reuses the exact naming and cache-key convention of `sandbox_video_clipper` (`upload_attachment`)
 * so later clipping/transcribing skips re-uploading from the phone. Also checks remote file size
 * even when the in-memory cache is empty (e.g. after app restart).
 */
suspend fun DaytonaClient.stageLocalMediaFileForRelay(
    sandboxId: String,
    localFile: File,
    attachmentId: String,
    displayName: String,
    mimeType: String,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onStatus: (String) -> Unit = {},
): Result<DaytonaStagedMedia> {
    if (!localFile.exists() || !localFile.isFile) {
        return Result.failure(IllegalArgumentException("File lokal tidak ditemukan: ${localFile.name}"))
    }
    val totalBytes = localFile.length()
    if (totalBytes <= 0L) {
        return Result.failure(IllegalArgumentException("File lokal kosong (0 byte)."))
    }
    if (totalBytes > DAYTONA_RAW_MEDIA_MAX_BYTES) {
        return Result.failure(
            IllegalArgumentException(
                "Ukuran file (${StudioFormatUtils.formatBytes(totalBytes)}) melebihi batas upload 200 MB.",
            ),
        )
    }

    val home = resolveSandboxHomeDir(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        apiKey = apiKey,
        apiUrl = apiUrl,
    ).getOrElse { return Result.failure(it) }

    val effectiveId = attachmentId.ifBlank {
        localFile.nameWithoutExtension.ifBlank { Integer.toHexString(localFile.absolutePath.hashCode()) }
    }
    val cleanMime = mimeType.ifBlank { "video/mp4" }
    val ext = inferMediaExtensionFromMime(cleanMime)
    val safeFile = sanitizeRawMediaFileName(displayName.ifBlank { localFile.name }, effectiveId, ext)
    val remotePath = "$home/$DAYTONA_RAW_MEDIA_DIR_NAME/$safeFile"
    val cacheKey = "$sandboxId|$effectiveId|$totalBytes|${localFile.lastModified()}"

    val existingSize = checkRemoteFileSize(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        remotePath = remotePath,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (existingSize == totalBytes) {
        uploadedRawMediaCache[cacheKey] = remotePath
        onStatus("File ${displayName.ifBlank { safeFile }} sudah ada di Daytona VM — melewati upload ulang dari HP.")
        return Result.success(
            DaytonaStagedMedia(
                sandboxId = sandboxId,
                remotePath = remotePath,
                totalBytes = totalBytes,
                reusedExisting = true,
                toolboxBaseUrl = toolboxBaseUrl,
            ),
        )
    }
    uploadedRawMediaCache.remove(cacheKey)

    val label = displayName.ifBlank { safeFile }
    onStatus("Mengunggah $label (${StudioFormatUtils.formatBytes(totalBytes)}) ke Daytona VM…")
    val uploadRes = uploadFileStreaming(
        sandboxId = sandboxId,
        localFile = localFile,
        remotePath = remotePath,
        mimeType = cleanMime,
        apiKey = apiKey,
        apiUrl = apiUrl,
        toolboxBaseUrl = toolboxBaseUrl,
        onProgress = { written, total ->
            val pct = if (total > 0L) ((written * 100L) / total).coerceIn(0L, 100L) else 0L
            onStatus("Mengunggah $label ke Daytona VM ($pct%)…")
        },
    ).getOrElse { return Result.failure(it) }

    uploadedRawMediaCache[cacheKey] = uploadRes.remotePath
    return Result.success(
        DaytonaStagedMedia(
            sandboxId = sandboxId,
            remotePath = uploadRes.remotePath,
            totalBytes = totalBytes,
            reusedExisting = false,
            toolboxBaseUrl = uploadRes.toolboxBaseUrl ?: toolboxBaseUrl,
        ),
    )
}

/**
 * Produces (or reuses) a lightweight 480p proxy inside `$HOME/.adam-media/.gemini-proxies/`
 * for large videos so the Daytona VM can upload quickly to Gemini Files API while the original
 * full-resolution file remains untouched for clipping and rendering. Falls back to the raw file
 * if `ffmpeg` is unavailable, fails, or produces a file that is not smaller.
 */
suspend fun DaytonaClient.prepareGeminiRelayPayloadInSandbox(
    sandboxId: String,
    remoteRawPath: String,
    rawSizeBytes: Long,
    mimeType: String,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onStatus: (String) -> Unit = {},
): Result<DaytonaGeminiRelayPayload> = suspendRunCatching {
    val home = resolveSandboxHomeDir(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        apiKey = apiKey,
        apiUrl = apiUrl,
    ).getOrThrow()
    val validatedRaw = validateRemoteMediaPath(remoteRawPath, home).getOrThrow()
    val cleanMime = mimeType.ifBlank { "application/octet-stream" }
    val rawFallback = DaytonaGeminiRelayPayload(
        remoteFilePath = validatedRaw,
        sizeBytes = rawSizeBytes,
        mimeType = cleanMime,
        isProxy = false,
    )

    if (!cleanMime.lowercase(Locale.US).startsWith("video/") || rawSizeBytes <= GEMINI_RELAY_PROXY_THRESHOLD_BYTES) {
        return@suspendRunCatching rawFallback
    }

    val rawName = validatedRaw.substringAfterLast('/')
    val stem = rawName.substringBeforeLast('.').ifBlank { "video" }
    val proxyCandidate = "$home/$DAYTONA_RAW_MEDIA_DIR_NAME/$GEMINI_RELAY_PROXY_DIR_NAME/${stem}_${rawSizeBytes}_480p.mp4"
    val validatedProxy = validateRemoteMediaPath(proxyCandidate, home).getOrElse {
        return@suspendRunCatching rawFallback
    }

    onStatus("Menyiapkan proxy video ringan di Daytona VM untuk Gemini…")
    val srcB64 = toB64(validatedRaw)
    val proxyB64 = toB64(validatedProxy)
    val script = """
set +e
SRC="$(printf '%s' '$srcB64' | base64 -d)"
PROXY="$(printf '%s' '$proxyB64' | base64 -d)"
PROXY_DIR="$(dirname "${'$'}PROXY")"
RAW_SZ=$rawSizeBytes
if [ -f "${'$'}PROXY" ]; then
  PSZ="$(stat -c '%s' "${'$'}PROXY" 2>/dev/null || wc -c < "${'$'}PROXY" | tr -d ' ')"
  if [ -n "${'$'}PSZ" ] && [ "${'$'}PSZ" -gt 0 ] && [ "${'$'}PSZ" -lt "${'$'}RAW_SZ" ]; then
    echo "${PROXY_RESULT_PREFIX}PROXY:${'$'}PSZ"
    exit 0
  fi
fi
if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "${PROXY_RESULT_PREFIX}RAW:${'$'}RAW_SZ"
  exit 0
fi
mkdir -p "${'$'}PROXY_DIR"
TMP_PROXY="${'$'}{PROXY}.tmp.${'$'}${'$'}.mp4"
trap 'rm -f "${'$'}TMP_PROXY"' EXIT
ffmpeg -y -nostdin -hide_banner -v error -i "${'$'}SRC" -map 0:v:0 -map 0:a:0? \
  -vf "scale='min(854,iw)':'min(480,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2" \
  -r 5 -c:v libx264 -preset ultrafast -crf 30 -maxrate 900k -bufsize 1800k \
  -pix_fmt yuv420p -movflags +faststart -c:a aac -b:a 64k -ac 1 "${'$'}TMP_PROXY" >/dev/null 2>&1
if [ -f "${'$'}TMP_PROXY" ]; then
  PSZ="$(stat -c '%s' "${'$'}TMP_PROXY" 2>/dev/null || wc -c < "${'$'}TMP_PROXY" | tr -d ' ')"
  if [ -n "${'$'}PSZ" ] && [ "${'$'}PSZ" -gt 0 ] && [ "${'$'}PSZ" -lt "${'$'}RAW_SZ" ]; then
    mv -f "${'$'}TMP_PROXY" "${'$'}PROXY"
    echo "${PROXY_RESULT_PREFIX}PROXY:${'$'}PSZ"
    exit 0
  fi
fi
rm -f "${'$'}PROXY"
echo "${PROXY_RESULT_PREFIX}RAW:${'$'}RAW_SZ"
    """.trimIndent()

    val execRes = suspendRunCatching {
        execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 240,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
    }.getOrNull() ?: return@suspendRunCatching rawFallback

    val markerLine = execRes.output.lineSequence()
        .map { it.trim() }
        .lastOrNull { it.startsWith(PROXY_RESULT_PREFIX) }
        ?.removePrefix(PROXY_RESULT_PREFIX)
        .orEmpty()

    if (markerLine.startsWith("PROXY:")) {
        val proxySize = markerLine.removePrefix("PROXY:").trim().toLongOrNull()
        if (proxySize != null && proxySize in 1L until rawSizeBytes) {
            return@suspendRunCatching DaytonaGeminiRelayPayload(
                remoteFilePath = validatedProxy,
                sizeBytes = proxySize,
                mimeType = "video/mp4",
                isProxy = true,
            )
        }
    }
    rawFallback
}

/**
 * Streams [remoteFilePath] from the Daytona VM directly into a pre-authorized, single-use
 * Gemini resumable upload URL (`X-Goog-Upload-URL`). The Gemini API key is never transmitted
 * to or stored inside the sandbox, and the upload URL is written to a `0600` temp config file
 * that is removed on exit so it never appears in `ps` or workspace logs.
 */
suspend fun DaytonaClient.uploadVmFileToResumableUrl(
    sandboxId: String,
    remoteFilePath: String,
    uploadUrl: String,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    timeoutSec: Int = 240,
): Result<DaytonaGeminiRelayUploadResponse> = suspendRunCatching {
    val cleanUrl = uploadUrl.trim()
    if (!isSafeResumableUploadUrl(cleanUrl)) {
        error("URL resumable upload Gemini tidak valid.")
    }
    val home = resolveSandboxHomeDir(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        apiKey = apiKey,
        apiUrl = apiUrl,
    ).getOrThrow()
    val validatedPath = validateRemoteMediaPath(remoteFilePath, home).getOrThrow()

    val srcB64 = toB64(validatedPath)
    val urlB64 = toB64(cleanUrl)
    val curlMaxTime = timeoutSec.coerceIn(30, 600)
    val script = """
set +e
umask 077
SRC="$(printf '%s' '$srcB64' | base64 -d)"
if [ ! -f "${'$'}SRC" ]; then
  echo "${RELAY_ERR_PREFIX}File media tidak ditemukan di VM."
  exit 2
fi
if ! command -v curl >/dev/null 2>&1; then
  echo "${RELAY_ERR_PREFIX}curl tidak tersedia di VM."
  exit 3
fi
CFG="/tmp/_adam_gem_cfg_${'$'}${'$'}"
RESP="/tmp/_adam_gem_resp_${'$'}${'$'}.json"
ERRF="/tmp/_adam_gem_err_${'$'}${'$'}.txt"
trap 'rm -f "${'$'}CFG" "${'$'}RESP" "${'$'}ERRF"' EXIT
{
  printf 'url = "'
  printf '%s' '$urlB64' | base64 -d
  printf '"\n'
} > "${'$'}CFG"
chmod 600 "${'$'}CFG" 2>/dev/null || true
CODE="$(curl -sS --connect-timeout 25 --max-time $curlMaxTime \
  -K "${'$'}CFG" \
  -o "${'$'}RESP" \
  -w '%{http_code}' \
  -X POST \
  -H 'X-Goog-Upload-Offset: 0' \
  -H 'X-Goog-Upload-Command: upload, finalize' \
  --data-binary @"${'$'}SRC" 2>"${'$'}ERRF")"
RC=$?
ERR_TXT="$(head -c 300 "${'$'}ERRF" 2>/dev/null | tr '\n' ' ')"
echo "${RELAY_RC_PREFIX}${'$'}{RC}"
echo "${RELAY_CODE_PREFIX}${'$'}{CODE}"
if [ -n "${'$'}ERR_TXT" ]; then
  echo "${RELAY_ERR_PREFIX}${'$'}{ERR_TXT}"
fi
echo "$RELAY_BODY_START"
head -c 32768 "${'$'}RESP" 2>/dev/null || true
echo ""
echo "$RELAY_BODY_END"
    """.trimIndent()

    val execRes = execCommandResilient(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = script,
        timeoutSec = curlMaxTime + 30,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    val lines = execRes.output.lines()
    val code = lines.lastOrNull { it.trim().startsWith(RELAY_CODE_PREFIX) }
        ?.trim()?.removePrefix(RELAY_CODE_PREFIX)?.trim()?.toIntOrNull()
    val rc = lines.lastOrNull { it.trim().startsWith(RELAY_RC_PREFIX) }
        ?.trim()?.removePrefix(RELAY_RC_PREFIX)?.trim()?.toIntOrNull() ?: execRes.exitCode
    val errTxt = lines.lastOrNull { it.trim().startsWith(RELAY_ERR_PREFIX) }
        ?.trim()?.removePrefix(RELAY_ERR_PREFIX)?.trim().orEmpty()

    if (code != null && code in 100..599) {
        val startIdx = execRes.output.indexOf(RELAY_BODY_START)
        val endIdx = execRes.output.indexOf(RELAY_BODY_END, startIndex = if (startIdx >= 0) startIdx else 0)
        val body = if (startIdx >= 0 && endIdx > startIdx) {
            execRes.output.substring(startIdx + RELAY_BODY_START.length, endIdx).trim()
        } else {
            ""
        }
        DaytonaGeminiRelayUploadResponse(httpCode = code, responseBody = body)
    } else {
        val detail = errTxt.ifBlank { "HTTP ${code ?: 0}, rc=$rc" }
        error("Relay Daytona ke Gemini gagal: $detail")
    }
}
