package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

internal data class RemotionCompositionInfo(
    val id: String,
    val fps: Int = 30,
    val width: Int = 1080,
    val height: Int = 1920,
    val durationInFrames: Int = 180,
) {
    val durationSeconds: Double
        get() = if (fps > 0) durationInFrames.toDouble() / fps else 6.0
}

internal data class DaytonaRemotionRenderResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val compositionId: String = "MainVideo",
    val renderType: String = "video",
    val codec: String = "h264",
    val scale: Double = 1.0,
    val muted: Boolean = false,
    val mimeType: String = "video/mp4",
    val fileName: String = "video.mp4",
    val outputPath: String = "out/video.mp4",
    val publicRenderPath: String = "public/renders/video.mp4",
    val sizeBytes: Long = 0L,
    val base64Data: String? = null,
    val thumbnailBase64: String? = null,
    val localFilePath: String? = null,
    val previewDownloadUrl: String? = null,
    val downloadWarning: String? = null,
    val message: String? = null,
    val output: String? = null,
)

private val SAFE_COMPOSITION_ID_RX = Regex("""^[A-Za-z0-9_-]{1,80}$""")
private val SAFE_ENTRY_PATH_RX = Regex("""^[A-Za-z0-9_./-]{1,180}$""")
private val SAFE_FRAME_RANGE_RX = Regex("""^\d{1,7}(?:-\d{1,7})?$""")
private val COMPOSITION_TAG_RX = Regex("""<Composition\b([\s\S]*?)/>""")
private val PROP_ID_RX = Regex("""\bid\s*=\s*["']([^"']+)["']""")
private val PROP_FPS_RX = Regex("""\bfps\s*=\s*\{(\d+)\}""")
private val PROP_WIDTH_RX = Regex("""\bwidth\s*=\s*\{(\d+)\}""")
private val PROP_HEIGHT_RX = Regex("""\bheight\s*=\s*\{(\d+)\}""")
private val PROP_DURATION_RX = Regex("""\bdurationInFrames\s*=\s*\{(\d+)\}""")
private val AUDIO_EXT_RX = Regex("""\.(?:wav|mp3|ogg|m4a|aac|flac|webm)$""", RegexOption.IGNORE_CASE)
private val PROGRESS_LINE_RX = Regex("""(?:Rendered|Encoded|Muxing|Stitching|Bundling)[^\r\n]{0,80}""", RegexOption.IGNORE_CASE)

internal fun hasRemotionProjectManifest(
    files: Map<String, WorkspaceFile>,
    vmFileTree: List<String> = emptyList(),
): Boolean {
    val pkgText = files["package.json"]?.content
        ?: files.entries.firstOrNull { it.key.endsWith("/package.json") }?.value?.content
    if (!pkgText.isNullOrBlank() && (pkgText.contains("\"remotion\"") || pkgText.contains("\"@remotion/"))) {
        return true
    }
    val allPaths = files.keys + vmFileTree
    return allPaths.any { p ->
        p.equals("remotion.config.ts", ignoreCase = true) ||
            p.equals("remotion.config.mjs", ignoreCase = true) ||
            p.equals("src/remotion/index.ts", ignoreCase = true) ||
            p.equals("src/remotion/Root.tsx", ignoreCase = true)
    }
}

internal fun parseRemotionCompositions(files: Map<String, WorkspaceFile>): List<RemotionCompositionInfo> {
    val candidates = files.entries
        .filter { it.key.endsWith(".tsx", ignoreCase = true) || it.key.endsWith(".jsx", ignoreCase = true) }
        .sortedByDescending { it.key.endsWith("Root.tsx", ignoreCase = true) }
    val seen = linkedSetOf<String>()
    val out = mutableListOf<RemotionCompositionInfo>()
    for ((_, wf) in candidates) {
        for (match in COMPOSITION_TAG_RX.findAll(wf.content)) {
            val attrs = match.groupValues[1]
            val id = PROP_ID_RX.find(attrs)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (id.isBlank() || !seen.add(id)) continue
            out.add(
                RemotionCompositionInfo(
                    id = id,
                    fps = PROP_FPS_RX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 30,
                    width = PROP_WIDTH_RX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1080,
                    height = PROP_HEIGHT_RX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1920,
                    durationInFrames = PROP_DURATION_RX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 180,
                )
            )
        }
    }
    if (out.isEmpty()) {
        out.add(RemotionCompositionInfo(id = "MainVideo"))
    }
    return out
}

internal fun listRemotionAudioTracks(files: Map<String, WorkspaceFile>): List<String> =
    files.keys
        .filter { path ->
            (path.startsWith("public/audio/", ignoreCase = true) || path.startsWith("public/", ignoreCase = true)) &&
                AUDIO_EXT_RX.containsMatchIn(path)
        }
        .sorted()

internal fun sanitizeRemotionFileName(raw: String?, defaultBase: String, ext: String): String {
    val base = raw.orEmpty()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('_')
        .ifBlank { defaultBase }
    val stem = base.substringBeforeLast('.', base).ifBlank { defaultBase }.take(64)
    return "$stem.$ext"
}

internal suspend fun DaytonaClient.renderRemotionVideoInSandbox(
    workspace: VirtualWorkspace,
    compositionId: String = "MainVideo",
    entryPoint: String = "src/remotion/index.ts",
    outputFileName: String? = null,
    codec: String = "h264",
    renderType: String = "video",
    scale: Double = 1.0,
    muted: Boolean = false,
    frameRange: String? = null,
    propsJson: JSONObject? = null,
    outputLocalDir: File? = null,
    port: Int = workspace.selectedPort,
    apiKey: String,
    apiUrl: String? = null,
    onStatus: (String) -> Unit = {},
): DaytonaRemotionRenderResult {
    val cleanComp = compositionId.trim().ifBlank { "MainVideo" }
    if (!SAFE_COMPOSITION_ID_RX.matches(cleanComp)) {
        return DaytonaRemotionRenderResult(
            ok = false,
            sandboxId = workspace.daytonaSandboxId,
            message = "compositionId tidak valid: '$compositionId'.",
        )
    }
    val cleanEntry = WorkspaceEngine.normalizeWorkspacePath(entryPoint.ifBlank { "src/remotion/index.ts" })
    if (cleanEntry.isBlank() || cleanEntry.contains("..") || !SAFE_ENTRY_PATH_RX.matches(cleanEntry)) {
        return DaytonaRemotionRenderResult(
            ok = false,
            sandboxId = workspace.daytonaSandboxId,
            message = "entryPoint Remotion tidak valid: '$entryPoint'.",
        )
    }
    val cleanRenderType = if (renderType.trim().lowercase() == "still") "still" else "video"
    val cleanScale = scale.coerceIn(0.25, 2.0)
    val cleanCodec = if (cleanRenderType == "still") {
        if (codec.trim().lowercase() in setOf("jpeg", "jpg")) "jpeg" else "png"
    } else {
        when (codec.trim().lowercase()) {
            "vp8", "webm" -> "vp8"
            "gif" -> "gif"
            else -> "h264"
        }
    }
    val (ext, mimeType) = if (cleanRenderType == "still") {
        if (cleanCodec == "jpeg") "jpg" to "image/jpeg" else "png" to "image/png"
    } else {
        when (cleanCodec) {
            "vp8" -> "webm" to "video/webm"
            "gif" -> "gif" to "image/gif"
            else -> "mp4" to "video/mp4"
        }
    }
    val cleanRange = frameRange?.trim()?.takeIf { it.isNotBlank() }
    if (cleanRange != null) {
        if (!SAFE_FRAME_RANGE_RX.matches(cleanRange)) {
            return DaytonaRemotionRenderResult(
                ok = false,
                sandboxId = workspace.daytonaSandboxId,
                message = "frameRange harus berformat 'start-end' (mis. '0-90') atau nomor frame (mis. '30' untuk still).",
            )
        }
        if (cleanRange.contains('-')) {
            val sFrame = cleanRange.substringBefore('-').toIntOrNull() ?: 0
            val eFrame = cleanRange.substringAfter('-').toIntOrNull() ?: 0
            if (eFrame < sFrame) {
                return DaytonaRemotionRenderResult(
                    ok = false,
                    sandboxId = workspace.daytonaSandboxId,
                    message = "frameRange tidak valid ($cleanRange): frame akhir ($eFrame) lebih kecil dari frame awal ($sFrame).",
                )
            }
        }
    }
    val finalFileName = sanitizeRemotionFileName(outputFileName, cleanComp.lowercase(), ext)
    val outRelPath = "out/$finalFileName"
    val publicRelPath = "public/renders/$finalFileName"
    val safePort = port.coerceIn(1024, 65535)

    var ensuredSbId: String? = workspace.daytonaSandboxId
    return suspendRunCatching {
        onStatus("Menghubungkan Daytona VM untuk render Remotion ($cleanComp)…")
        val sbId = ensureSandbox(
            workspace.daytonaSandboxId,
            workspace.projectId.orEmpty(),
            apiKey,
            apiUrl,
        ).getOrThrow().also { ensuredSbId = it }

        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        if (workspace.files.isNotEmpty() || workspace.deletedPaths.isNotEmpty()) {
            onStatus("Menyinkronkan proyek Remotion & audio ke VM…")
            val runnable = WorkspaceEngine.scaffoldRunnableProjectFiles(
                workspace.files,
                workspace.plan?.title,
                port = safePort,
            )
            tb = syncFiles(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                files = runnable,
                deletedPaths = workspace.deletedPaths,
                allowEmpty = workspace.deletedPaths.isNotEmpty(),
                projectId = workspace.projectId.orEmpty(),
                forceFull = false,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
        }

        val propsB64 = propsJson?.toString()?.let {
            Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8))
        }.orEmpty()
        val compB64 = Base64.getEncoder().encodeToString(cleanComp.toByteArray(StandardCharsets.UTF_8))
        val entryB64 = Base64.getEncoder().encodeToString(cleanEntry.toByteArray(StandardCharsets.UTF_8))
        val outNameB64 = Base64.getEncoder().encodeToString(finalFileName.toByteArray(StandardCharsets.UTF_8))

        val scaleFlag = if (kotlin.math.abs(cleanScale - 1.0) > 0.01) {
            "--scale=${String.format(Locale.US, "%.2f", cleanScale)}"
        } else {
            ""
        }
        val remotionCliCmd = if (cleanRenderType == "still") {
            val stillFrame = cleanRange?.substringBefore('-')?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            "npx remotion still \"\${ENTRY_FILE}\" \"\${COMP_ID}\" \"out/\${OUT_FILE}\" --image-format=$cleanCodec --frame=$stillFrame --overwrite $scaleFlag \${PROPS_ARG} 2>&1"
        } else {
            val framesFlag = cleanRange?.let { range ->
                if (range.contains('-')) "--frames=$range" else "--frames=0-$range"
            }.orEmpty()
            val mutedFlag = if (muted || cleanCodec == "gif") "--muted" else ""
            "npx remotion render \"\${ENTRY_FILE}\" \"\${COMP_ID}\" \"out/\${OUT_FILE}\" --codec=$cleanCodec --overwrite $framesFlag $scaleFlag $mutedFlag \${PROPS_ARG} 2>&1 || (echo 'Retrying Remotion render with --concurrency=1…' && npx remotion browser ensure 2>&1 || true && npx remotion render \"\${ENTRY_FILE}\" \"\${COMP_ID}\" \"out/\${OUT_FILE}\" --codec=$cleanCodec --concurrency=1 --overwrite $framesFlag $scaleFlag $mutedFlag \${PROPS_ARG} 2>&1)"
        }
        val thumbFrame = cleanRange?.substringBefore('-')?.toIntOrNull()?.coerceAtLeast(0)?.plus(15) ?: 24
        val thumbStillCmd = if (cleanRenderType == "still") {
            ""
        } else {
            "(npx remotion still \"\${ENTRY_FILE}\" \"\${COMP_ID}\" \"out/_adam_thumb.jpg\" --image-format=jpeg --frame=$thumbFrame --scale=0.5 --overwrite \${PROPS_ARG} >/dev/null 2>&1 || npx remotion still \"\${ENTRY_FILE}\" \"\${COMP_ID}\" \"out/_adam_thumb.jpg\" --image-format=jpeg --frame=0 --scale=0.5 --overwrite \${PROPS_ARG} >/dev/null 2>&1 || true)"
        }

        val renderScript = """
set -e
export CI=true
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}HOME/.volta/bin:${'$'}HOME/.fnm/current/bin:${'$'}HOME/.npm-global/bin:${'$'}PATH"
if ! command -v node >/dev/null 2>&1; then
  for _nvm in "${'$'}HOME/.nvm/nvm.sh" "/usr/local/nvm/nvm.sh" "/root/.nvm/nvm.sh"; do
    if [ -s "${'$'}_nvm" ]; then . "${'$'}_nvm" >/dev/null 2>&1 || true; break; fi
  done
fi
cd "${'$'}HOME/adam-app"

if [ ! -f package.json ]; then
  echo "ERROR: package.json tidak ditemukan di ~/adam-app. Jalankan workspace_init_project(template='remotion') dulu."
  exit 1
fi

if [ ! -d node_modules/@remotion/cli ] && [ ! -f node_modules/.bin/remotion ]; then
  unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
  npm install --include=dev --no-audit --no-fund --prefer-offline 2>&1 || npm install --include=dev --no-audit --no-fund --legacy-peer-deps 2>&1
fi

# Pastikan dependencies sistem Chromium/ffmpeg bila diperlukan (best-effort)
if command -v apt-get >/dev/null 2>&1; then
  MISSING_SYS=0
  if ! command -v ffmpeg >/dev/null 2>&1; then MISSING_SYS=1; fi
  if ! ldconfig -p 2>/dev/null | grep -q "libnss3\.so"; then MISSING_SYS=1; fi
  if ! ldconfig -p 2>/dev/null | grep -q "libgbm\.so"; then MISSING_SYS=1; fi
  if ! ldconfig -p 2>/dev/null | grep -q "libasound\.so"; then MISSING_SYS=1; fi
  if [ "${'$'}MISSING_SYS" = "1" ]; then
    if [ "${'$'}(id -u)" = "0" ]; then
      apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg libnss3 libatk1.0-0 libatk-bridge2.0-0 libcups2 libdrm2 libxkbcommon0 libxcomposite1 libxdamage1 libxfixes3 libxrandr2 libgbm1 libasound2 >/dev/null 2>&1 || true
    elif command -v sudo >/dev/null 2>&1; then
      sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg libnss3 libatk1.0-0 libatk-bridge2.0-0 libcups2 libdrm2 libxkbcommon0 libxcomposite1 libxdamage1 libxfixes3 libxrandr2 libgbm1 libasound2 >/dev/null 2>&1 || true
    fi
  fi
fi

mkdir -p out public/renders
npx remotion browser ensure >/dev/null 2>&1 || true

COMP_ID="${'$'}(printf '%s' '$compB64' | base64 -d)"
ENTRY_FILE="${'$'}(printf '%s' '$entryB64' | base64 -d)"
OUT_FILE="${'$'}(printf '%s' '$outNameB64' | base64 -d)"
PROPS_ARG=""
if [ -n "$propsB64" ]; then
  printf '%s' '$propsB64' | base64 -d > /tmp/adam_remotion_props.json
  PROPS_ARG="--props=/tmp/adam_remotion_props.json"
fi

$remotionCliCmd
$thumbStillCmd

cp -f "out/${'$'}OUT_FILE" "public/renders/${'$'}OUT_FILE"
node --input-type=commonjs -e "
const fs=require('fs');
const outFile=process.argv[1];
const comp=process.argv[2];
const codec=process.argv[3];
const mime=process.argv[4];
const rtype=process.argv[5];
const st=fs.statSync('out/'+outFile);
const latest={
  fileName: outFile,
  publicUrl: '/renders/'+outFile,
  sizeBytes: st.size,
  compositionId: comp,
  codec: codec,
  renderType: rtype,
  mimeType: mime,
  renderedAt: Date.now()
};
fs.writeFileSync('public/renders/latest.json', JSON.stringify(latest, null, 2));
console.log('__ADAM_REMOTION_META__=' + JSON.stringify(latest));
if (rtype === 'still' && st.size > 0 && st.size <= 1572864) {
  console.log('__ADAM_REMOTION_B64_START__');
  console.log(fs.readFileSync('out/'+outFile).toString('base64'));
  console.log('__ADAM_REMOTION_B64_END__');
}
if (fs.existsSync('out/_adam_thumb.jpg')) {
  const thSt = fs.statSync('out/_adam_thumb.jpg');
  if (thSt.size > 0 && thSt.size <= 460800) {
    console.log('__ADAM_REMOTION_THUMB_START__');
    console.log(fs.readFileSync('out/_adam_thumb.jpg').toString('base64'));
    console.log('__ADAM_REMOTION_THUMB_END__');
  }
}
" "${'$'}OUT_FILE" "${'$'}COMP_ID" "$cleanCodec" "$mimeType" "$cleanRenderType"
""".trimIndent()

        val labelMode = if (cleanRenderType == "still") "frame PNG" else "$cleanCodec"
        onStatus("Merender $labelMode ($cleanComp) di Daytona VM…")
        val exec = execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = renderScript,
            timeoutSec = 360,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = { chunk ->
                val progressMatch = PROGRESS_LINE_RX.findAll(chunk).lastOrNull()?.value?.trim()
                if (!progressMatch.isNullOrBlank()) {
                    onStatus("Render $cleanComp: $progressMatch")
                }
            },
        )
        tb = exec.toolboxBaseUrl

        val metaLine = exec.output.lineSequence()
            .firstOrNull { it.startsWith("__ADAM_REMOTION_META__=") }
            ?.removePrefix("__ADAM_REMOTION_META__=")
            ?.trim()
        val metaJson = metaLine?.let { runCatching { JSONObject(it) }.getOrNull() }
        val sizeBytes = metaJson?.optLong("sizeBytes", 0L) ?: 0L

        val b64Match = Regex(
            """__ADAM_REMOTION_B64_START__\s*([A-Za-z0-9+/=\r\n]+)\s*__ADAM_REMOTION_B64_END__""",
        ).find(exec.output)
        val rawB64 = b64Match?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), "")?.takeIf { it.isNotBlank() }

        val thumbMatch = Regex(
            """__ADAM_REMOTION_THUMB_START__\s*([A-Za-z0-9+/=\r\n]+)\s*__ADAM_REMOTION_THUMB_END__""",
        ).find(exec.output)
        val thumbB64 = thumbMatch?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), "")?.takeIf { it.isNotBlank() }

        val cleanConsoleLog = exec.output
            .replace(Regex("""__ADAM_REMOTION_B64_START__[\s\S]*?__ADAM_REMOTION_B64_END__"""), "[Media binary attached]")
            .replace(Regex("""__ADAM_REMOTION_THUMB_START__[\s\S]*?__ADAM_REMOTION_THUMB_END__"""), "[Thumbnail attached]")
            .trim()

        if (exec.exitCode != 0 || sizeBytes <= 0L) {
            val errTail = cleanConsoleLog.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.lastOrNull()?.take(240)
            return DaytonaRemotionRenderResult(
                ok = false,
                sandboxId = sbId,
                compositionId = cleanComp,
                renderType = cleanRenderType,
                codec = cleanCodec,
                scale = cleanScale,
                muted = muted,
                mimeType = mimeType,
                fileName = finalFileName,
                outputPath = outRelPath,
                publicRenderPath = publicRelPath,
                sizeBytes = sizeBytes,
                message = "Render Remotion gagal (exit ${exec.exitCode})${errTail?.let { ": $it" } ?: "."}",
                output = cleanConsoleLog.takeLast(3500),
            )
        }

        // Download rendered video/GIF/large still in safe binary chunks so local playback & export always work cleanly!
        var localFilePath: String? = null
        var downloadWarning: String? = null
        if (rawB64 == null && outputLocalDir != null && sizeBytes in 1L..157_286_400L) {
            val dlAttempt = runCatching {
                if (!outputLocalDir.exists()) outputLocalDir.mkdirs()
                val targetFile = File(outputLocalDir, "remotion_${System.currentTimeMillis()}_$finalFileName")
                val downloadedOk = downloadRemotionFileInChunks(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    vmRelPath = outRelPath,
                    totalBytes = sizeBytes,
                    targetFile = targetFile,
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                    onProgress = { done, total ->
                        val pct = ((done * 100L) / maxOf(1L, total)).toInt().coerceIn(0, 100)
                        onStatus("Mengunduh $finalFileName ($pct% • ${StudioFormatUtils.formatBytes(done)}/${StudioFormatUtils.formatBytes(total)})…")
                    },
                )
                if (downloadedOk && targetFile.exists() && targetFile.length() == sizeBytes) {
                    targetFile.absolutePath
                } else {
                    val actualLen = if (targetFile.exists()) targetFile.length() else 0L
                    runCatching { targetFile.delete() }
                    error("Unduhan chunked tidak lengkap ($actualLen/$sizeBytes byte)")
                }
            }
            dlAttempt.onSuccess { localFilePath = it }
            dlAttempt.onFailure { err ->
                downloadWarning = "Video berhasil dirender di VM, namun gagal diunduh ke cache lokal: ${err.message ?: "error jaringan"}."
            }
        } else if (rawB64 == null && sizeBytes > 157_286_400L) {
            downloadWarning = "Ukuran hasil render melebihi batas transfer otomatis (150 MB). Gunakan tautan Preview URL untuk mengunduh."
        }

        val previewPair = runCatching { getPreviewUrl(sbId, safePort, apiKey, apiUrl) }.getOrNull()
        val previewDownloadUrl = previewPair?.first?.trimEnd('/')?.let { base ->
            val tok = previewPair.second?.takeIf { it.isNotBlank() }
            if (tok != null) "$base/renders/$finalFileName?token=$tok" else "$base/renders/$finalFileName"
        } ?: workspace.daytonaPreviewUrl?.trimEnd('/')?.let { "$it/renders/$finalFileName" }

        val sizeLabel = StudioFormatUtils.formatBytes(sizeBytes)
        DaytonaRemotionRenderResult(
            ok = true,
            sandboxId = sbId,
            compositionId = cleanComp,
            renderType = cleanRenderType,
            codec = cleanCodec,
            scale = cleanScale,
            muted = muted,
            mimeType = mimeType,
            fileName = finalFileName,
            outputPath = outRelPath,
            publicRenderPath = publicRelPath,
            sizeBytes = sizeBytes,
            base64Data = rawB64,
            thumbnailBase64 = thumbB64,
            localFilePath = localFilePath,
            previewDownloadUrl = previewDownloadUrl,
            downloadWarning = downloadWarning,
            message = "Berhasil merender $finalFileName ($sizeLabel) untuk komposisi '$cleanComp'.",
            output = cleanConsoleLog.takeLast(2500),
        )
    }.getOrElse { err ->
        DaytonaRemotionRenderResult(
            ok = false,
            sandboxId = ensuredSbId,
            compositionId = cleanComp,
            renderType = cleanRenderType,
            codec = cleanCodec,
            scale = cleanScale,
            muted = muted,
            mimeType = mimeType,
            fileName = finalFileName,
            outputPath = outRelPath,
            publicRenderPath = publicRelPath,
            message = err.message ?: "Gagal merender Remotion di Daytona VM",
        )
    }
}

private suspend fun DaytonaClient.downloadRemotionFileInChunks(
    sandboxId: String,
    toolboxBaseUrl: String,
    vmRelPath: String,
    totalBytes: Long,
    targetFile: File,
    apiKey: String,
    apiUrl: String?,
    onProgress: (Long, Long) -> Unit,
): Boolean {
    val chunkSize = 360_000L
    val relB64 = Base64.getEncoder().encodeToString(vmRelPath.toByteArray(StandardCharsets.UTF_8))
    var tb = toolboxBaseUrl
    var offset = 0L
    FileOutputStream(targetFile, false).use { fos ->
        while (offset < totalBytes) {
            currentCoroutineContext().ensureActive()
            val len = minOf(chunkSize, totalBytes - offset)
            val cmd = """
                cd "${'$'}HOME/adam-app" && node --input-type=commonjs -e "
                const fs=require('fs');
                const p=Buffer.from('$relB64','base64').toString('utf8');
                const off=$offset;
                const len=$len;
                const fd=fs.openSync(p,'r');
                const buf=Buffer.alloc(len);
                const read=fs.readSync(fd,buf,0,len,off);
                fs.closeSync(fd);
                console.log('__CHUNK_B64__'+buf.subarray(0,read).toString('base64')+'__CHUNK_END__');
                "
            """.trimIndent()
            var decoded: ByteArray? = null
            var attempt = 0
            while (attempt < 3 && decoded == null) {
                attempt++
                val res = runCatching {
                    execCommand(
                        sandboxId = sandboxId,
                        toolboxBaseUrl = tb,
                        command = cmd,
                        timeoutSec = 60,
                        apiKey = apiKey,
                        apiUrl = apiUrl,
                    )
                }.getOrNull()
                if (res != null) {
                    tb = res.toolboxBaseUrl
                    if (res.exitCode == 0) {
                        val match = Regex("""__CHUNK_B64__([A-Za-z0-9+/=\r\n]+)__CHUNK_END__""").find(res.output)
                        val b64 = match?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), "")
                        if (!b64.isNullOrBlank()) {
                            decoded = runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                        }
                    }
                }
                if (decoded == null && attempt < 3) {
                    kotlinx.coroutines.delay(500L * attempt)
                }
            }
            if (decoded == null) return false
            if (decoded.isEmpty()) break
            fos.write(decoded)
            offset += decoded.size
            onProgress(offset, totalBytes)
        }
        fos.flush()
    }
    return offset >= totalBytes && targetFile.length() == totalBytes
}
