package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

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
private val PROGRESS_LINE_RX = Regex("""(?:Chunking\s+(?:ACTIVE|SKIPPED)[^\r\n]{0,80}|Chunk\s+\d+/\d+[^\r\n]{0,60}|(?:Rendered|Encoded|Muxing|Stitching|Bundling|Rendering\s+continuous\s+audio|Audio\s+track\s+resumed)[^\r\n]{0,80})""", RegexOption.IGNORE_CASE)
private val CHUNK_BADGE_RX = Regex("""(?:Chunk\s+\d+/\d+|Chunking\s+(?:ACTIVE|SKIPPED)|Rendering\s+continuous\s+audio|Audio\s+track\s+resumed|Muxing\s+(?:chunks|video-only)[^\r\n]{0,20})""", RegexOption.IGNORE_CASE)

internal fun formatRemotionProgressStatus(
    compId: String,
    outputChunk: String,
    previousBadge: String,
): Pair<String, String?> {
    val badgeMatch = CHUNK_BADGE_RX.findAll(outputChunk).lastOrNull()?.value?.trim()
    val nextBadge = if (!badgeMatch.isNullOrBlank()) {
        when {
            badgeMatch.contains("SKIPPED", ignoreCase = true) -> "SKIPPED"
            badgeMatch.contains("ACTIVE", ignoreCase = true) -> "Chunking"
            badgeMatch.contains("continuous audio", ignoreCase = true) ||
                badgeMatch.contains("Audio track resumed", ignoreCase = true) -> "Audio Pass"
            badgeMatch.contains("Muxing", ignoreCase = true) -> "Audio/Mux"
            else -> badgeMatch
        }
    } else {
        previousBadge
    }
    val progressMatch = PROGRESS_LINE_RX.findAll(outputChunk).lastOrNull()?.value?.trim()
    val statusText = if (!progressMatch.isNullOrBlank()) {
        if (nextBadge.isNotBlank() && !progressMatch.contains(nextBadge, ignoreCase = true)) {
            "Render $compId [$nextBadge]: $progressMatch"
        } else {
            "Render $compId: $progressMatch"
        }
    } else {
        null
    }
    return nextBadge to statusText
}

internal fun parseExplicitCompositionFrames(
    files: Map<String, WorkspaceFile>,
    compositionId: String,
): Int {
    val candidates = files.entries
        .filter { it.key.endsWith(".tsx", ignoreCase = true) || it.key.endsWith(".jsx", ignoreCase = true) }
        .sortedByDescending { it.key.endsWith("Root.tsx", ignoreCase = true) }
    for ((_, wf) in candidates) {
        for (match in COMPOSITION_TAG_RX.findAll(wf.content)) {
            val attrs = match.groupValues[1]
            val id = PROP_ID_RX.find(attrs)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (id.equals(compositionId, ignoreCase = true)) {
                val parsed = PROP_DURATION_RX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (parsed != null && parsed > 0) return parsed
            }
        }
    }
    return 0
}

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

        val compositions = parseRemotionCompositions(workspace.files)
        val compInfo = compositions.firstOrNull { it.id == cleanComp } ?: compositions.first()
        val (effectiveWidth, effectiveHeight) = resolveEffectiveRemotionDimensions(
            compInfo = compInfo,
            propsJson = propsJson,
            files = workspace.files,
        )
        val safeScale = resolveSafeRemotionScale(cleanScale, effectiveWidth, effectiveHeight)
        val explicitStartFrame = cleanRange?.substringBefore('-')?.toIntOrNull()?.coerceAtLeast(0)
        val explicitEndFrame = cleanRange?.let { r ->
            if (r.contains('-')) r.substringAfter('-').toIntOrNull()?.coerceAtLeast(0) else explicitStartFrame
        }
        val estFrames = if (cleanRenderType == "still") {
            1
        } else if (explicitStartFrame != null && explicitEndFrame != null) {
            (explicitEndFrame - explicitStartFrame + 1).coerceAtLeast(1)
        } else {
            compInfo.durationInFrames.coerceAtLeast(1)
        }
        val dynamicTimeoutSec = when {
            cleanRenderType == "still" -> 180
            cleanRange == null -> maxOf(1200, (300 + (estFrames * 0.5).toInt())).coerceIn(1200, 1800)
            else -> (300 + (estFrames * 0.5).toInt()).coerceIn(360, 1800)
        }

        val canonicalPropsStr = canonicalizeJsonForCheckpoint(propsJson)
        val propsB64 = propsJson?.toString()?.let {
            Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8))
        }.orEmpty()
        val canonicalPropsHash = if (canonicalPropsStr.isNotBlank()) {
            sha256Hex(canonicalPropsStr)
        } else {
            "noprops"
        }
        val fallbackCompFrames = parseExplicitCompositionFrames(workspace.files, cleanComp)
        val compB64 = Base64.getEncoder().encodeToString(cleanComp.toByteArray(StandardCharsets.UTF_8))
        val entryB64 = Base64.getEncoder().encodeToString(cleanEntry.toByteArray(StandardCharsets.UTF_8))
        val outNameB64 = Base64.getEncoder().encodeToString(finalFileName.toByteArray(StandardCharsets.UTF_8))

        val scaleFlag = if (abs(safeScale - 1.0) > 0.001) {
            "--scale=${formatRemotionScale(safeScale)}"
        } else {
            ""
        }
        val encodePerfFlags = when (cleanCodec) {
            "h264" -> "--image-format=jpeg --jpeg-quality=85 --x264-preset=veryfast --crf=18 --pixel-format=yuv420p"
            "vp8" -> "--image-format=jpeg --jpeg-quality=85"
            else -> ""
        }
        val explicitRangeArg = cleanRange ?: ""
        val mutedFlag = if (muted || cleanCodec == "gif") "--muted" else ""
        val stillFrame = cleanRange?.substringBefore('-')?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val thumbFrame = cleanRange?.substringBefore('-')?.toIntOrNull()?.coerceAtLeast(0)?.plus(15) ?: 24
        val thumbStillCmd = if (cleanRenderType == "still") {
            "if command -v ffmpeg >/dev/null 2>&1; then ffmpeg -y -i \"out/\${OUT_FILE}\" -vf \"scale='min(720,iw)':-2\" -q:v 4 \"out/_adam_thumb.jpg\" >/dev/null 2>&1 || true; fi"
        } else {
            "(npx remotion still \"\${RENDER_SRC}\" \"\${COMP_ID}\" \"out/_adam_thumb.jpg\" --image-format=jpeg --frame=$thumbFrame --scale=0.5 --gl=swangle --enable-multi-process-on-linux --overwrite \${PROPS_ARG} >/dev/null 2>&1 || npx remotion still \"\${RENDER_SRC}\" \"\${COMP_ID}\" \"out/_adam_thumb.jpg\" --image-format=jpeg --frame=0 --scale=0.5 --gl=swangle --enable-multi-process-on-linux --overwrite \${PROPS_ARG} >/dev/null 2>&1 || true)"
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

# Pastikan dependencies sistem Chromium/ffmpeg bila belum tercache di VM
SYS_MARKER="${'$'}HOME/.cache/adam-remotion-sys-ok"
if [ ! -f "${'$'}SYS_MARKER" ] || ! command -v ffmpeg >/dev/null 2>&1; then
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
  if command -v ffmpeg >/dev/null 2>&1; then
    mkdir -p "${'$'}HOME/.cache" && : > "${'$'}SYS_MARKER"
  fi
fi

mkdir -p out public/renders
rm -f out/_adam_thumb.jpg out/_seg_*.mp4 out/_adam_audio.m4a out/_adam_concat.txt
find /tmp -maxdepth 1 \( -name 'adam_remotion_props_*.json' -o -name 'adam_remotion_bundle_*.log' \) -mmin +60 -delete 2>/dev/null || true
_FREE_MB="${'$'}(df -Pm . 2>/dev/null | awk 'NR==2{print ${'$'}4}' || echo 0)"
if [ "${'$'}_FREE_MB" -gt 0 ] 2>/dev/null; then
  echo "Disk free: ${'$'}_FREE_MB MB"
  if [ "${'$'}_FREE_MB" -lt 1536 ]; then
    echo "WARNING: Disk tersisa rendah (${'$'}_FREE_MB MB). Membersihkan cache sementara..."
    rm -rf "${'$'}HOME/.cache/npm" /tmp/remotion-* 2>/dev/null || true
  fi
fi

# Skip browser ensure jika Chromium Headless Shell sudah tersedia di VM
CHROME_BIN="${'$'}(find "${'$'}HOME/.cache/remotion" "node_modules/.remotion" -maxdepth 5 -type f \( -name "chrome-headless-shell" -o -name "chrome" \) 2>/dev/null | head -n 1 || true)"
if [ -z "${'$'}CHROME_BIN" ]; then
  npx remotion browser ensure >/dev/null 2>&1 || true
fi

COMP_ID="${'$'}(printf '%s' '$compB64' | base64 -d)"
ENTRY_FILE="${'$'}(printf '%s' '$entryB64' | base64 -d)"
OUT_FILE="${'$'}(printf '%s' '$outNameB64' | base64 -d)"
PROPS_FILE=""
PROPS_ARG=""
BUNDLE_LOG="/tmp/adam_remotion_bundle_${'$'}${'$'}.log"
DETECT_ERR="/tmp/adam_remotion_detect_${'$'}${'$'}.err"
trap 'rm -f "${'$'}BUNDLE_LOG" "${'$'}DETECT_ERR" ${'$'}{PROPS_FILE:+"${'$'}PROPS_FILE"}' EXIT
if [ -n "$propsB64" ]; then
  PROPS_FILE="/tmp/adam_remotion_props_${'$'}${'$'}.json"
  printf '%s' '$propsB64' | base64 -d > "${'$'}PROPS_FILE"
  PROPS_ARG="--props=${'$'}PROPS_FILE"
fi

# Pre-bundle cache agar still/render tidak mengulang Webpack/Rspack bundle setiap kali dipanggil
SRC_HASH="${'$'}(node --input-type=commonjs -e "
const fs=require('fs'), path=require('path'), crypto=require('crypto');
const h=crypto.createHash('sha256');
const SAMPLE_BYTES=65536;
function hashLargeFile(p, size){
  h.update(p+':'+size+':');
  const fd=fs.openSync(p,'r');
  try {
    const head=Buffer.alloc(Math.min(SAMPLE_BYTES,size));
    fs.readSync(fd,head,0,head.length,0);
    h.update(head);
    if(size>SAMPLE_BYTES){
      const tailLen=Math.min(SAMPLE_BYTES,size-SAMPLE_BYTES);
      const tail=Buffer.alloc(tailLen);
      fs.readSync(fd,tail,0,tailLen,size-tailLen);
      h.update(tail);
    }
  } finally { fs.closeSync(fd); }
  h.update('\n');
}
function walk(p){
  if(!fs.existsSync(p)) return;
  const st=fs.statSync(p);
  if(st.isDirectory()){
    for(const name of fs.readdirSync(p).sort()){
      if(name==='renders'||name==='.adam-media'||name==='raw'||name==='node_modules'||name==='.git'||name==='.remotion'||name==='out'||name==='dist') continue;
      walk(path.join(p,name));
    }
  } else {
    if(st.size > 2*1024*1024){
      hashLargeFile(p, st.size);
    } else {
      h.update(p); h.update(':'); h.update(String(st.size)); h.update(':'); h.update(fs.readFileSync(p)); h.update('\n');
    }
  }
}
walk('package.json'); walk('remotion.config.ts'); walk('remotion.config.mjs'); walk('src'); walk('public');
console.log(h.digest('hex'));
" 2>/dev/null || echo "")"

BUNDLE_DIR=".remotion/bundle"
RENDER_SRC="${'$'}ENTRY_FILE"
if [ -n "${'$'}SRC_HASH" ] && [ -f "${'$'}BUNDLE_DIR/index.html" ] && [ -f "${'$'}BUNDLE_DIR/.adam-hash" ] && [ "${'$'}(cat "${'$'}BUNDLE_DIR/.adam-hash" 2>/dev/null || true)" = "${'$'}SRC_HASH" ]; then
  RENDER_SRC="${'$'}BUNDLE_DIR"
else
  echo "Bundling Remotion composition..."
  rm -rf "${'$'}BUNDLE_DIR"
  mkdir -p .remotion
  if npx remotion bundle "${'$'}ENTRY_FILE" --out-dir="${'$'}BUNDLE_DIR" >"${'$'}BUNDLE_LOG" 2>&1 && [ -f "${'$'}BUNDLE_DIR/index.html" ]; then
    if [ -n "${'$'}SRC_HASH" ]; then
      printf '%s' "${'$'}SRC_HASH" > "${'$'}BUNDLE_DIR/.adam-hash"
    fi
    RENDER_SRC="${'$'}BUNDLE_DIR"
  else
    echo "WARNING: Pre-bundle failed; falling back to entry file:"
    tail -n 20 "${'$'}BUNDLE_LOG" 2>/dev/null || true
  fi
fi

_NPROC="${'$'}(nproc 2>/dev/null || echo 2)"
_MEM_MB="${'$'}(awk '/^MemTotal:/{print int(${'$'}2/1024)}' /proc/meminfo 2>/dev/null || echo 0)"
if [ -r /sys/fs/cgroup/memory.max ]; then
  _CG_MAX="${'$'}(cat /sys/fs/cgroup/memory.max 2>/dev/null || echo max)"
  case "${'$'}_CG_MAX" in
    ''|max) ;;
    *[0-9]*)
      _CG_MB="${'$'}((_CG_MAX / 1024 / 1024))"
      if [ "${'$'}_CG_MB" -gt 0 ] && { [ "${'$'}_MEM_MB" -le 0 ] || [ "${'$'}_CG_MB" -lt "${'$'}_MEM_MB" ]; }; then
        _MEM_MB="${'$'}_CG_MB"
      fi
      ;;
  esac
fi
_HAS_CONFIG_CONC=0
if grep -Eq 'setConcurrency\s*\(' remotion.config.ts remotion.config.mjs 2>/dev/null; then
  _HAS_CONFIG_CONC=1
fi
_CONC_ARG=""
if [ "${'$'}_HAS_CONFIG_CONC" = "0" ]; then
  if [ "${'$'}_MEM_MB" -gt 0 ] && [ "${'$'}_MEM_MB" -lt 9216 ]; then
    # CPU-only VM <= 8 GB RAM (mis. Daytona Tier 1: 4 vCPU / 8 GB): jaga concurrency=1 agar Chromium swangle stabil & anti-OOM
    _CONC=1
  else
    _CONC="${'$'}_NPROC"
    if [ "${'$'}_CONC" -gt 2 ]; then _CONC=2; fi
    if [ "${'$'}_CONC" -lt 1 ]; then _CONC=1; fi
  fi
  _CONC_ARG="--concurrency=${'$'}_CONC"
fi
_RETRY_CONC_ARG="--concurrency=1"
_COMMON_FLAGS="--gl=swangle --enable-multi-process-on-linux"
CKPT_DIR=""

if [ "$cleanRenderType" = "still" ]; then
  npx remotion still "${'$'}RENDER_SRC" "${'$'}COMP_ID" "out/${'$'}OUT_FILE" --image-format=$cleanCodec --frame=$stillFrame ${'$'}_COMMON_FLAGS --overwrite $scaleFlag ${'$'}PROPS_ARG 2>&1
else
  EXPLICIT_RANGE="$explicitRangeArg"
  START_F=""
  END_F=""
  if [ -n "${'$'}EXPLICIT_RANGE" ]; then
    case "${'$'}EXPLICIT_RANGE" in
      *-*)
        START_F="${'$'}{EXPLICIT_RANGE%-*}"
        END_F="${'$'}{EXPLICIT_RANGE#*-}"
        ;;
      *)
        START_F="0"
        END_F="${'$'}EXPLICIT_RANGE"
        ;;
    esac
  else
    FALLBACK_COMP_FRAMES="$fallbackCompFrames"
    rm -f "${'$'}DETECT_ERR"
    COMP_FRAMES="${'$'}(_PROPS_FILE="${'$'}PROPS_FILE" _DETECT_ERR="${'$'}DETECT_ERR" node --input-type=commonjs -e "
const fs = require('fs');
const path = require('path');
(async () => {
  const { selectComposition } = require('@remotion/renderer');
  const p = process.env._PROPS_FILE && fs.existsSync(process.env._PROPS_FILE) ? JSON.parse(fs.readFileSync(process.env._PROPS_FILE, 'utf8')) : {};
  const serveTarget = fs.existsSync(process.argv[1]) ? path.resolve(process.argv[1]) : process.argv[1];
  const c = await selectComposition({
    serveUrl: serveTarget,
    id: process.argv[2],
    inputProps: p,
    logLevel: 'error',
    chromiumOptions: { gl: 'swangle', enableMultiProcessOnLinux: true },
  });
  if (c && Number.isFinite(c.durationInFrames) && c.durationInFrames > 0) console.log(Math.trunc(c.durationInFrames));
})().catch((e) => {
  const msg = 'selectComposition err: ' + (e && e.message ? e.message : e) + '\n';
  if (process.env._DETECT_ERR) try { fs.appendFileSync(process.env._DETECT_ERR, msg); } catch {}
  process.stderr.write(msg);
});
" "${'$'}RENDER_SRC" "${'$'}COMP_ID" 2>>"${'$'}DETECT_ERR" | grep -oE '^[0-9]+$' | tail -n 1 || true)"
    if [ -z "${'$'}COMP_FRAMES" ]; then
      if [ -s "${'$'}DETECT_ERR" ]; then
        echo "WARNING: $(tail -n 3 "${'$'}DETECT_ERR" | tr '\n' ' ')"
      fi
      _COMP_RAW="${'$'}(npx remotion compositions "${'$'}RENDER_SRC" ${'$'}PROPS_ARG ${'$'}_COMMON_FLAGS 2>&1 || true)"
      COMP_FRAMES="${'$'}(_COMP_RAW="${'$'}_COMP_RAW" node --input-type=commonjs -e "
const raw = String(process.env._COMP_RAW || '').replace(new RegExp(String.fromCharCode(27) + '\\[[0-9;]*[A-Za-z]', 'g'), '');
const compId = String(process.argv[1] || '').toLowerCase();
const lines = raw.split(/\r?\n/);
let found = 0;
for (const line of lines) {
  if (!line.toLowerCase().split(/[^a-z0-9_-]+/).includes(compId)) continue;
  const f1 = /(\d+)\s*frames?\b/i.exec(line);
  if (f1 && Number(f1[1]) > 0) { found = Number(f1[1]); break; }
  const f2 = /(\d+)\s*\(\s*\d+(?:\.\d+)?\s*(?:sec|s)\b/i.exec(line);
  if (f2 && Number(f2[1]) > 0) { found = Number(f2[1]); break; }
  const f3 = /\b\d+\s*x\s*\d+\s+(\d+)(?![\d.]|\s*(?:sec|s|fps|ms)\b)/i.exec(line);
  if (f3 && Number(f3[1]) > 0) { found = Number(f3[1]); break; }
  const fpsM = /\b(\d+(?:\.\d+)?)\s*fps\b/i.exec(line);
  const secM = /\b(\d+(?:\.\d+)?)\s*(?:sec|s)\b/i.exec(line);
  if (fpsM && secM) {
    const est = Math.round(Number(fpsM[1]) * Number(secM[1]));
    if (est > 0) { found = est; break; }
  }
}
if (found > 0) console.log(found);
" "${'$'}COMP_ID" 2>/dev/null | grep -oE '^[0-9]+$' | tail -n 1 || true)"
      if [ -z "${'$'}COMP_FRAMES" ] && [ -n "${'$'}_COMP_RAW" ]; then
        echo "WARNING: compositions CLI output tidak dikenali: $(printf '%s' "${'$'}_COMP_RAW" | tail -n 5 | tr '\n' ' ' | cut -c1-240)"
      fi
    fi
    if [ -z "${'$'}COMP_FRAMES" ] && [ "${'$'}FALLBACK_COMP_FRAMES" -gt 0 ] 2>/dev/null; then
      echo "WARNING: Deteksi durasi CLI gagal; memakai fallback durasi komposisi (${'$'}FALLBACK_COMP_FRAMES frame) agar chunking tetap aktif."
      COMP_FRAMES="${'$'}FALLBACK_COMP_FRAMES"
    fi
    if [ -n "${'$'}COMP_FRAMES" ] && [ "${'$'}COMP_FRAMES" -gt 0 ] 2>/dev/null; then
      START_F="0"
      END_F="${'$'}((COMP_FRAMES - 1))"
    fi
  fi

  TOTAL_RANGE_FRAMES=0
  if [ -n "${'$'}START_F" ] && [ -n "${'$'}END_F" ]; then
    TOTAL_RANGE_FRAMES="${'$'}((END_F - START_F + 1))"
  fi

  CHUNK_SIZE=300
  SUB_CHUNK_SIZE=150
  if [ "$cleanCodec" = "h264" ] && [ "${'$'}TOTAL_RANGE_FRAMES" -gt "${'$'}CHUNK_SIZE" ] && command -v ffmpeg >/dev/null 2>&1; then
    TOTAL_CHUNKS="${'$'}(((TOTAL_RANGE_FRAMES + CHUNK_SIZE - 1) / CHUNK_SIZE))"
    PROPS_HASH="$canonicalPropsHash"
    CKPT_KEY="${'$'}(node --input-type=commonjs -e "
const crypto=require('crypto');
console.log(crypto.createHash('sha256').update(process.argv.slice(1).join('|')).digest('hex').slice(0,16));
" "${'$'}{SRC_HASH:-nosrc}" "${'$'}COMP_ID" "${'$'}START_F" "${'$'}END_F" "$cleanCodec" "$scaleFlag" "$mutedFlag" "${'$'}CHUNK_SIZE" "${'$'}PROPS_HASH")"
    CKPT_ROOT="out/.adam_ckpt"
    CKPT_DIR="${'$'}{CKPT_ROOT}/${'$'}{CKPT_KEY}"
    mkdir -p "${'$'}CKPT_ROOT"
    _CKPT_FREE_MB="${'$'}(df -Pm . 2>/dev/null | awk 'NR==2{print ${'$'}4}' || echo 0)"
    _KEEP_SIBLINGS=2
    if [ "${'$'}_CKPT_FREE_MB" -gt 0 ] 2>/dev/null && [ "${'$'}_CKPT_FREE_MB" -lt 2048 ]; then
      _KEEP_SIBLINGS=0
    fi
    _SIB_IDX=0
    while IFS= read -r _old_ckpt; do
      _old_ckpt="${'$'}{_old_ckpt%/}"
      if [ -d "${'$'}_old_ckpt" ] && [ "${'$'}(basename "${'$'}_old_ckpt")" != "${'$'}CKPT_KEY" ]; then
        _SIB_IDX="${'$'}((_SIB_IDX + 1))"
        if [ "${'$'}_SIB_IDX" -gt "${'$'}_KEEP_SIBLINGS" ]; then
          rm -rf "${'$'}_old_ckpt"
        fi
      fi
    done < <(ls -1dt "${'$'}CKPT_ROOT"/*/ 2>/dev/null || true)
    mkdir -p "${'$'}CKPT_DIR"
    touch "${'$'}CKPT_DIR"
    echo "Chunking ACTIVE: ${'$'}TOTAL_RANGE_FRAMES frames -> ${'$'}TOTAL_CHUNKS chunk(s) (size=${'$'}CHUNK_SIZE, key=${'$'}CKPT_KEY, conc=${'$'}_CONC_ARG)"
    CONCAT_FILE="${'$'}{CKPT_DIR}/concat.txt"
    : > "${'$'}CONCAT_FILE"
    CHUNK_IDX=0
    COMPLETED_CHUNKS=0
    CUR_S="${'$'}START_F"
    while [ "${'$'}CUR_S" -le "${'$'}END_F" ]; do
      CHUNK_IDX="${'$'}((CHUNK_IDX + 1))"
      CUR_E="${'$'}((CUR_S + CHUNK_SIZE - 1))"
      if [ "${'$'}CUR_E" -gt "${'$'}END_F" ]; then CUR_E="${'$'}END_F"; fi
      SEG_FILE="${'$'}{CKPT_DIR}/seg_${'$'}{CHUNK_IDX}.mp4"
      DONE_MARKER="${'$'}{CKPT_DIR}/seg_${'$'}{CHUNK_IDX}.done"
      EXPECTED_TAG="${'$'}{CUR_S}-${'$'}{CUR_E}"
      if [ -f "${'$'}DONE_MARKER" ] && [ -s "${'$'}SEG_FILE" ] && [ "${'$'}(cat "${'$'}DONE_MARKER" 2>/dev/null || true)" = "${'$'}EXPECTED_TAG" ]; then
        echo "Chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS} (frames ${'$'}{EXPECTED_TAG}) resumed from checkpoint."
      else
        rm -f "${'$'}DONE_MARKER"
        echo "Chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS} (frames ${'$'}{EXPECTED_TAG})..."
        SEG_OK=0
        if npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "${'$'}SEG_FILE" --codec=h264 --frames="${'$'}EXPECTED_TAG" $mutedFlag ${'$'}_CONC_ARG ${'$'}_COMMON_FLAGS $encodePerfFlags $scaleFlag --overwrite ${'$'}PROPS_ARG 2>&1 && [ -s "${'$'}SEG_FILE" ]; then
          SEG_OK=1
        else
          echo "Chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS} retrying with concurrency=1..."
          if npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "${'$'}SEG_FILE" --codec=h264 --frames="${'$'}EXPECTED_TAG" $mutedFlag ${'$'}_RETRY_CONC_ARG ${'$'}_COMMON_FLAGS $encodePerfFlags $scaleFlag --overwrite ${'$'}PROPS_ARG 2>&1 && [ -s "${'$'}SEG_FILE" ]; then
            SEG_OK=1
          fi
        fi
        CHUNK_LEN="${'$'}((CUR_E - CUR_S + 1))"
        if [ "${'$'}SEG_OK" = "0" ] && [ "${'$'}CHUNK_LEN" -gt "${'$'}SUB_CHUNK_SIZE" ]; then
          echo "Chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS} splitting into ${'$'}{SUB_CHUNK_SIZE}-frame sub-chunks..."
          SUB_LIST="${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}.txt"
          : > "${'$'}SUB_LIST"
          SUB_S="${'$'}CUR_S"
          SUB_IDX=0
          SUB_ALL_OK=1
          while [ "${'$'}SUB_S" -le "${'$'}CUR_E" ]; do
            SUB_IDX="${'$'}((SUB_IDX + 1))"
            SUB_E="${'$'}((SUB_S + SUB_CHUNK_SIZE - 1))"
            if [ "${'$'}SUB_E" -gt "${'$'}CUR_E" ]; then SUB_E="${'$'}CUR_E"; fi
            SUB_TAG="${'$'}{SUB_S}-${'$'}{SUB_E}"
            SUB_FILE="${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}_${'$'}{SUB_IDX}.mp4"
            SUB_DONE="${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}_${'$'}{SUB_IDX}.done"
            if [ -f "${'$'}SUB_DONE" ] && [ -s "${'$'}SUB_FILE" ] && [ "${'$'}(cat "${'$'}SUB_DONE" 2>/dev/null || true)" = "${'$'}SUB_TAG" ]; then
              echo "Sub-chunk ${'$'}{CHUNK_IDX}.${'$'}{SUB_IDX} (frames ${'$'}{SUB_TAG}) resumed."
            else
              rm -f "${'$'}SUB_DONE"
              echo "Sub-chunk ${'$'}{CHUNK_IDX}.${'$'}{SUB_IDX} (frames ${'$'}{SUB_TAG})..."
              if npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "${'$'}SUB_FILE" --codec=h264 --frames="${'$'}SUB_TAG" $mutedFlag ${'$'}_RETRY_CONC_ARG ${'$'}_COMMON_FLAGS $encodePerfFlags $scaleFlag --overwrite ${'$'}PROPS_ARG 2>&1 && [ -s "${'$'}SUB_FILE" ]; then
                printf '%s' "${'$'}SUB_TAG" > "${'$'}SUB_DONE.tmp" && mv -f "${'$'}SUB_DONE.tmp" "${'$'}SUB_DONE"
              else
                SUB_ALL_OK=0
                break
              fi
            fi
            printf "file '%s/%s'\n" "${'$'}PWD" "${'$'}SUB_FILE" >> "${'$'}SUB_LIST"
            SUB_S="${'$'}((SUB_E + 1))"
          done
          if [ "${'$'}SUB_ALL_OK" = "1" ]; then
            _SUB_AUDIO_ARGS="-c:v copy"
            if [ -z "$mutedFlag" ] && command -v ffprobe >/dev/null 2>&1; then
              _SUB_ALL_AUD=1
              for _sf in "${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}_"*.mp4; do
                if [ -s "${'$'}_sf" ] && ! ffprobe -v error -select_streams a -show_entries stream=codec_type -of csv=p=0 "${'$'}_sf" 2>/dev/null | grep -q "audio"; then
                  _SUB_ALL_AUD=0
                  break
                fi
              done
              if [ "${'$'}_SUB_ALL_AUD" = "1" ]; then
                _SUB_AUDIO_ARGS="-c:v copy -c:a aac -b:a 192k"
              fi
            fi
            if ffmpeg -y -f concat -safe 0 -i "${'$'}SUB_LIST" ${'$'}_SUB_AUDIO_ARGS "${'$'}SEG_FILE" 2>&1 && [ -s "${'$'}SEG_FILE" ]; then
              SEG_OK=1
              rm -f "${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}_"*.mp4 "${'$'}{CKPT_DIR}/sub_${'$'}{CHUNK_IDX}_"*.done "${'$'}SUB_LIST"
            fi
          fi
        fi
        if [ "${'$'}SEG_OK" = "0" ]; then
          echo "ERROR: Chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS} (frames ${'$'}{EXPECTED_TAG}) gagal. ${'$'}{COMPLETED_CHUNKS} chunk selesai tetap tersimpan di ${'$'}{CKPT_DIR} untuk resume tanpa mengulang dari frame 0."
          exit 1
        fi
        printf '%s' "${'$'}EXPECTED_TAG" > "${'$'}DONE_MARKER.tmp" && mv -f "${'$'}DONE_MARKER.tmp" "${'$'}DONE_MARKER"
        rm -rf /tmp/remotion-* /tmp/react-motion-render* 2>/dev/null || true
        _CHUNK_FREE_MB="${'$'}(df -Pm . 2>/dev/null | awk 'NR==2{print ${'$'}4}' || echo 0)"
        if [ "${'$'}_CHUNK_FREE_MB" -gt 0 ] 2>/dev/null && [ "${'$'}_CHUNK_FREE_MB" -lt 1024 ]; then
          echo "WARNING: Disk rendah setelah chunk ${'$'}{CHUNK_IDX}/${'$'}{TOTAL_CHUNKS}: ${'$'}{_CHUNK_FREE_MB} MB"
          rm -rf "${'$'}HOME/.cache/npm" 2>/dev/null || true
        fi
      fi
      COMPLETED_CHUNKS="${'$'}((COMPLETED_CHUNKS + 1))"
      printf "file '%s/%s'\n" "${'$'}PWD" "${'$'}SEG_FILE" >> "${'$'}CONCAT_FILE"
      CUR_S="${'$'}((CUR_E + 1))"
    done

    ALL_CHUNKS_HAVE_AUDIO=0
    if [ -z "$mutedFlag" ] && [ "${'$'}COMPLETED_CHUNKS" -gt 0 ] && command -v ffprobe >/dev/null 2>&1; then
      ALL_CHUNKS_HAVE_AUDIO=1
      _AUD_IDX=1
      while [ "${'$'}_AUD_IDX" -le "${'$'}COMPLETED_CHUNKS" ]; do
        _AUD_SEG="${'$'}{CKPT_DIR}/seg_${'$'}{_AUD_IDX}.mp4"
        if [ ! -s "${'$'}_AUD_SEG" ] || ! ffprobe -v error -select_streams a -show_entries stream=codec_type -of csv=p=0 "${'$'}_AUD_SEG" 2>/dev/null | grep -q "audio"; then
          ALL_CHUNKS_HAVE_AUDIO=0
          break
        fi
        _AUD_IDX="${'$'}((_AUD_IDX + 1))"
      done
    fi

    if [ "${'$'}ALL_CHUNKS_HAVE_AUDIO" = "1" ]; then
      echo "Muxing chunks with embedded audio (single-pass)..."
      ffmpeg -y -f concat -safe 0 -i "${'$'}CONCAT_FILE" -c:v copy -c:a aac -b:a 192k -movflags +faststart "out/${'$'}OUT_FILE" 2>&1
    else
      AUDIO_READY=0
      AUDIO_FILE="${'$'}{CKPT_DIR}/audio.m4a"
      AUDIO_DONE="${'$'}{CKPT_DIR}/audio.done"
      if [ -z "$mutedFlag" ]; then
        echo "Rendering continuous audio pass (missing embedded chunk audio)..."
        if [ -f "${'$'}AUDIO_DONE" ] && [ -s "${'$'}AUDIO_FILE" ]; then
          AUDIO_READY=1
          echo "Audio track resumed from checkpoint."
        elif npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "${'$'}AUDIO_FILE" --codec=aac --image-format=none --frames="${'$'}{START_F}-${'$'}{END_F}" --overwrite ${'$'}PROPS_ARG 2>&1 && [ -s "${'$'}AUDIO_FILE" ]; then
          printf 'ok' > "${'$'}AUDIO_DONE.tmp" && mv -f "${'$'}AUDIO_DONE.tmp" "${'$'}AUDIO_DONE"
          AUDIO_READY=1
        fi
      fi
      if [ "${'$'}AUDIO_READY" = "1" ]; then
        echo "Muxing chunks with continuous audio track..."
        ffmpeg -y -f concat -safe 0 -i "${'$'}CONCAT_FILE" -i "${'$'}AUDIO_FILE" -map 0:v:0 -map 1:a:0 -c:v copy -c:a copy -shortest -movflags +faststart "out/${'$'}OUT_FILE" 2>&1
      else
        _NO_AUDIO_ARG=""
        if [ -n "$mutedFlag" ]; then
          _NO_AUDIO_ARG="-an"
        else
          echo "WARNING: No audio track produced for chunked render; muxing video-only."
        fi
        ffmpeg -y -f concat -safe 0 -i "${'$'}CONCAT_FILE" -c:v copy ${'$'}_NO_AUDIO_ARG -movflags +faststart "out/${'$'}OUT_FILE" 2>&1
      fi
    fi
  else
    echo "WARNING: Chunking SKIPPED (codec=$cleanCodec, totalFrames=${'$'}TOTAL_RANGE_FRAMES, ffmpeg=$(command -v ffmpeg >/dev/null 2>&1 && echo ok || echo missing))."
    FRAMES_ARG=""
    if [ -n "${'$'}EXPLICIT_RANGE" ]; then
      case "${'$'}EXPLICIT_RANGE" in
        *-*) FRAMES_ARG="--frames=${'$'}EXPLICIT_RANGE" ;;
        *) FRAMES_ARG="--frames=0-${'$'}EXPLICIT_RANGE" ;;
      esac
    fi
    if ! npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "out/${'$'}OUT_FILE" --codec=$cleanCodec ${'$'}_CONC_ARG ${'$'}_COMMON_FLAGS $encodePerfFlags $scaleFlag $mutedFlag --overwrite ${'$'}FRAMES_ARG ${'$'}PROPS_ARG 2>&1; then
      echo "Retrying Remotion render with concurrency=1..."
      npx remotion render "${'$'}RENDER_SRC" "${'$'}COMP_ID" "out/${'$'}OUT_FILE" --codec=$cleanCodec ${'$'}_RETRY_CONC_ARG ${'$'}_COMMON_FLAGS $encodePerfFlags $scaleFlag $mutedFlag --overwrite ${'$'}FRAMES_ARG ${'$'}PROPS_ARG 2>&1
    fi
  fi
fi
$thumbStillCmd

mv -f "out/${'$'}OUT_FILE" "public/renders/${'$'}OUT_FILE"
if [ -s "public/renders/${'$'}OUT_FILE" ] && [ -n "${'$'}CKPT_DIR" ] && [ -d "${'$'}CKPT_DIR" ]; then
  rm -rf "${'$'}CKPT_DIR"
  rmdir out/.adam_ckpt 2>/dev/null || true
fi
node --input-type=commonjs -e "
const fs=require('fs');
const path=require('path');
const outFile=process.argv[1];
const comp=process.argv[2];
const codec=process.argv[3];
const mime=process.argv[4];
const rtype=process.argv[5];
const propsFile=process.argv[6] || '';
const pubFile=path.join('public','renders',outFile);
const st=fs.statSync(pubFile);
const kb=st.size/1024;
const sizeLabel=kb>=1024 ? (kb/1024).toFixed(2)+' MB' : Math.max(1,Math.round(kb))+' KB';
let renderedProps=null;
if (propsFile && fs.existsSync(propsFile)) {
  try { renderedProps=JSON.parse(fs.readFileSync(propsFile,'utf8')); } catch {}
}
let existingByClip = {};
const latestMetaPath = path.join('public', 'renders', 'latest.json');
if (fs.existsSync(latestMetaPath)) {
  try {
    const prev = JSON.parse(fs.readFileSync(latestMetaPath, 'utf8'));
    if (prev && prev.rendersByClip && typeof prev.rendersByClip === 'object') {
      existingByClip = { ...prev.rendersByClip };
    }
  } catch {}
}
const activeClipId = renderedProps && typeof renderedProps.activeClipId === 'string' && renderedProps.activeClipId.trim()
  ? renderedProps.activeClipId.trim()
  : null;
const latest={
  fileName: outFile,
  publicUrl: '/renders/'+outFile+'?v='+Date.now(),
  sizeBytes: st.size,
  sizeLabel: sizeLabel,
  compositionId: comp,
  clipId: activeClipId,
  codec: codec,
  renderType: rtype,
  mimeType: mime,
  renderedAt: Date.now(),
  renderedProps: renderedProps
};
if (activeClipId && rtype === 'video') {
  existingByClip[activeClipId] = { ...latest };
}
const trimmedByClip = Object.fromEntries(Object.entries(existingByClip).slice(-50));
const latestJson=JSON.stringify({ ...latest, rendersByClip: trimmedByClip }, null, 2);
fs.writeFileSync(latestMetaPath, latestJson);
if (fs.existsSync('dist')) {
  fs.mkdirSync(path.join('dist','renders'), { recursive: true });
  const distOut = path.join('dist','renders',outFile);
  try { if (fs.existsSync(distOut)) fs.unlinkSync(distOut); } catch {}
  try { fs.linkSync(pubFile, distOut); } catch { fs.copyFileSync(pubFile, distOut); }
  fs.writeFileSync(path.join('dist','renders','latest.json'), latestJson);
}
console.log('__ADAM_REMOTION_META__=' + JSON.stringify(latest));
if (rtype === 'still' && st.size > 0 && st.size <= 1572864) {
  console.log('__ADAM_REMOTION_B64_START__');
  console.log(fs.readFileSync(pubFile).toString('base64'));
  console.log('__ADAM_REMOTION_B64_END__');
}
if (fs.existsSync('out/_adam_thumb.jpg')) {
  const thSt = fs.statSync('out/_adam_thumb.jpg');
  if (thSt.size > 0 && thSt.size <= 460800) {
    console.log('__ADAM_REMOTION_THUMB_START__');
    console.log(fs.readFileSync('out/_adam_thumb.jpg').toString('base64'));
    console.log('__ADAM_REMOTION_THUMB_END__');
  }
  try { fs.unlinkSync('out/_adam_thumb.jpg'); } catch {}
}
" "${'$'}OUT_FILE" "${'$'}COMP_ID" "$cleanCodec" "$mimeType" "$cleanRenderType" "${'$'}PROPS_FILE"
""".trimIndent()

        val labelMode = if (cleanRenderType == "still") "frame PNG" else "$cleanCodec"
        onStatus("Merender $labelMode ($cleanComp) di Daytona VM…")
        val maxAutoResumeAttempts = if (cleanRenderType == "video" && cleanCodec == "h264") 3 else 1
        var exec = DaytonaExecResult(exitCode = 1, output = "", toolboxBaseUrl = tb)
        var prevCompletedCount = 0
        var activeChunkBadge = ""
        for (attempt in 1..maxAutoResumeAttempts) {
            if (attempt > 1) {
                onStatus("Timeout sesi — melanjutkan render $cleanComp dari checkpoint ($attempt/$maxAutoResumeAttempts)…")
            }
            exec = execCommandResilient(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                command = renderScript,
                timeoutSec = dynamicTimeoutSec,
                apiKey = apiKey,
                apiUrl = apiUrl,
                onProgressOutput = { chunk ->
                    val (nextBadge, statusText) = formatRemotionProgressStatus(cleanComp, chunk, activeChunkBadge)
                    activeChunkBadge = nextBadge
                    if (!statusText.isNullOrBlank()) {
                        onStatus(statusText)
                    }
                },
            )
            tb = exec.toolboxBaseUrl
            if (exec.exitCode != 124 || attempt >= maxAutoResumeAttempts) break
            val curCompletedCount = countCompletedChunksInLog(exec.output)
            if (curCompletedCount <= prevCompletedCount) break
            prevCompletedCount = curCompletedCount
        }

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
            val errSummary = extractRemotionErrorSummary(cleanConsoleLog)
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
                message = "Render Remotion gagal (exit ${exec.exitCode})${errSummary?.let { ": $it" } ?: "."}",
                output = cleanConsoleLog.takeLast(3500),
            )
        }

        val previewPair = runCatching { getPreviewUrl(sbId, safePort, apiKey, apiUrl) }.getOrNull()
        val previewDownloadUrl = previewPair?.first?.trimEnd('/')?.let { base ->
            val tok = previewPair.second?.takeIf { it.isNotBlank() }
            if (tok != null) "$base/renders/$finalFileName?token=$tok" else "$base/renders/$finalFileName"
        } ?: workspace.daytonaPreviewUrl?.trimEnd('/')?.let { "$it/renders/$finalFileName" }

        // Prefer direct binary HTTP streaming (parallel Range when supported); fall back to chunked exec only if unavailable.
        var localFilePath: String? = null
        var downloadWarning: String? = null
        if (rawB64 == null && outputLocalDir != null && sizeBytes in 1L..157_286_400L) {
            val dlAttempt = runCatching {
                if (!outputLocalDir.exists()) outputLocalDir.mkdirs()
                val targetFile = File(outputLocalDir, "remotion_${System.currentTimeMillis()}_$finalFileName")
                // Ensure an HTTP Range-capable server is actually reachable (critical when render runs from chat without Preview/Vite started).
                val dlServer = if (sizeBytes >= 262_144L) {
                    runCatching {
                        ensureRemotionDownloadPreviewServer(
                            sandboxId = sbId,
                            toolboxBaseUrl = tb,
                            preferredPort = safePort,
                            finalFileName = finalFileName,
                            requireRangeSupport = sizeBytes >= PARALLEL_RANGE_MIN_BYTES,
                            apiKey = apiKey,
                            apiUrl = apiUrl,
                        )
                    }.getOrNull()
                } else {
                    null
                }
                val activeDlPreviewPair = if (dlServer != null && dlServer.port != safePort) {
                    runCatching { getPreviewUrl(sbId, dlServer.port, apiKey, apiUrl) }.getOrNull() ?: previewPair
                } else {
                    previewPair
                }
                try {
                    val downloadStartMs = System.currentTimeMillis()
                    val progressFn: (Long, Long, String) -> Unit = { done, total, source ->
                        val pct = ((done * 100L) / maxOf(1L, total)).toInt().coerceIn(0, 100)
                        val elapsedSec = maxOf(0.25, (System.currentTimeMillis() - downloadStartMs) / 1000.0)
                        val bps = (done / elapsedSec).toLong().coerceAtLeast(0L)
                        val speedLabel = "${StudioFormatUtils.formatBytes(bps)}/s"
                        val srcTag = if (source.isNotBlank()) " • $source" else ""
                        onStatus("Mengunduh $finalFileName ($pct% • ${StudioFormatUtils.formatBytes(done)}/${StudioFormatUtils.formatBytes(total)} • $speedLabel$srcTag)…")
                    }
                    val directResult = downloadRemotionFileDirect(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        vmRelPath = publicRelPath,
                        totalBytes = sizeBytes,
                        targetFile = targetFile,
                        apiKey = apiKey,
                        apiUrl = apiUrl,
                        previewUrl = activeDlPreviewPair?.first ?: workspace.daytonaPreviewUrl,
                        previewToken = activeDlPreviewPair?.second ?: workspace.daytonaPreviewToken,
                        finalFileName = finalFileName,
                        onProgress = progressFn,
                    )
                    val downloadedOk = if (directResult.ok) {
                        if (directResult.errorSummary.isNotBlank()) {
                            downloadWarning = "Diunduh via ${directResult.sourceLabel} (${directResult.errorSummary.take(180)})."
                        }
                        true
                    } else {
                        if (directResult.errorSummary.isNotBlank()) {
                            onStatus("Download langsung gagal (${directResult.errorSummary.take(120)}) — mencoba fallback chunked…")
                            downloadWarning = "Download langsung gagal (${directResult.errorSummary.take(180)}), memakai fallback lambat."
                        }
                        downloadRemotionFileInChunks(
                            sandboxId = sbId,
                            toolboxBaseUrl = tb,
                            vmRelPath = publicRelPath,
                            totalBytes = sizeBytes,
                            targetFile = targetFile,
                            apiKey = apiKey,
                            apiUrl = apiUrl,
                            onProgress = { done, total -> progressFn(done, total, "chunked") },
                        )
                    }
                    if (downloadedOk && targetFile.exists() && targetFile.length() == sizeBytes) {
                        targetFile.absolutePath
                    } else {
                        val actualLen = if (targetFile.exists()) targetFile.length() else 0L
                        runCatching { targetFile.delete() }
                        error("Unduhan tidak lengkap ($actualLen/$sizeBytes byte)")
                    }
                } finally {
                    val spawnedPid = dlServer?.spawnedPid
                    if (spawnedPid != null && spawnedPid > 0) {
                        runCatching {
                            execCommand(
                                sandboxId = sbId,
                                toolboxBaseUrl = tb,
                                command = "kill -TERM $spawnedPid >/dev/null 2>&1 || true; rm -f /tmp/adam_dl_${spawnedPid}.port /tmp/adam_dl_${spawnedPid}.log /tmp/adam_dl_srv_${spawnedPid}.cjs",
                                timeoutSec = 10,
                                apiKey = apiKey,
                                apiUrl = apiUrl,
                            )
                        }
                    }
                }
            }
            dlAttempt.onSuccess { localFilePath = it }
            dlAttempt.onFailure { err ->
                downloadWarning = "Video berhasil dirender di VM, namun gagal diunduh ke cache lokal: ${err.message ?: "error jaringan"}."
            }
        } else if (rawB64 == null && sizeBytes > 157_286_400L) {
            downloadWarning = "Ukuran hasil render melebihi batas transfer otomatis (150 MB). Gunakan tautan Preview URL untuk mengunduh."
        }

        val sizeLabel = StudioFormatUtils.formatBytes(sizeBytes)
        DaytonaRemotionRenderResult(
            ok = true,
            sandboxId = sbId,
            compositionId = cleanComp,
            renderType = cleanRenderType,
            codec = cleanCodec,
            scale = safeScale,
            muted = muted,
            mimeType = mimeType,
            fileName = finalFileName,
            outputPath = publicRelPath,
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

private val explicitDraftRenderPromptRegex = Regex(
    """\b(?:draft|low[- ]?res|resolusi\s+rendah|540p?|480p?|720p?|preview\s+ringan|cepat\s+dulu)\b""",
    RegexOption.IGNORE_CASE,
)

internal fun resolveRequestedRemotionRenderScale(
    requestedScale: Double,
    renderType: String,
    codec: String,
    latestUserPrompt: String,
): Double {
    val clamped = requestedScale.takeIf { it.isFinite() }?.coerceIn(0.25, 2.0) ?: 1.0
    val cleanType = renderType.trim().lowercase(Locale.ROOT)
    val cleanCodec = codec.trim().lowercase(Locale.ROOT)
    if (cleanType == "video" && cleanCodec != "gif" && clamped < 1.0) {
        if (!explicitDraftRenderPromptRegex.containsMatchIn(latestUserPrompt)) {
            return 1.0
        }
    }
    return clamped
}

private val DEFAULT_ASPECT_PROP_RX = Regex("""DEFAULT_VIDEO_PROPS\b[\s\S]*?\baspect\s*:\s*['"](9:16|16:9|1:1|4:5)['"]""")

internal fun resolveEffectiveRemotionDimensions(
    compInfo: RemotionCompositionInfo,
    propsJson: JSONObject? = null,
    files: Map<String, WorkspaceFile> = emptyMap(),
): Pair<Int, Int> {
    val explicitAspect = propsJson?.optString("aspect", "")?.trim()?.takeIf { it.isNotBlank() }
    val defaultAspect = files["src/remotion/types.ts"]?.content
        ?.let { DEFAULT_ASPECT_PROP_RX.find(it)?.groupValues?.getOrNull(1) }
    val aspect = explicitAspect ?: defaultAspect
    return when (aspect) {
        "9:16" -> 1080 to 1920
        "16:9" -> 1920 to 1080
        "1:1" -> 1080 to 1080
        "4:5" -> 1080 to 1350
        else -> compInfo.width to compInfo.height
    }
}

internal fun resolveSafeRemotionScale(rawScale: Double, width: Int, height: Int): Double {
    val clamped = rawScale.takeIf { it.isFinite() }?.coerceIn(0.25, 2.0) ?: 1.0
    if (abs(clamped - 1.0) <= 0.01) return 1.0
    if (width <= 0 || height <= 0) return clamped

    fun isEvenInteger(v: Double): Boolean {
        val r = v.roundToInt()
        return r >= 2 && abs(v - r) < 1e-6 && (r % 2 == 0)
    }

    if (isEvenInteger(width * clamped) && isEvenInteger(height * clamped)) {
        return clamped
    }

    val steps = listOf(0.05, 0.1, 0.25)
    for (step in steps) {
        var best: Double? = null
        var bestDiff = Double.MAX_VALUE
        var i = (0.25 / step).roundToInt()
        val maxI = (2.0 / step).roundToInt()
        while (i <= maxI) {
            val cand = (i * step * 1000.0).roundToInt() / 1000.0
            if (cand in 0.25..2.0 && isEvenInteger(width * cand) && isEvenInteger(height * cand)) {
                val diff = abs(cand - clamped)
                if (diff < bestDiff) {
                    bestDiff = diff
                    best = cand
                }
            }
            i++
        }
        if (best != null) return best
    }
    return 1.0
}

internal fun formatRemotionScale(scale: Double): String =
    String.format(Locale.US, "%.4f", scale).trimEnd('0').trimEnd('.')

internal fun canonicalizeJsonForCheckpoint(obj: JSONObject?): String {
    if (obj == null) return ""
    fun writeCanonical(value: Any?, sb: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is JSONObject -> {
                sb.append('{')
                val keys = value.keys().asSequence().toList().sorted()
                keys.forEachIndexed { idx, k ->
                    if (idx > 0) sb.append(',')
                    sb.append(JSONObject.quote(k)).append(':')
                    writeCanonical(value.opt(k), sb)
                }
                sb.append('}')
            }
            is org.json.JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    writeCanonical(value.opt(i), sb)
                }
                sb.append(']')
            }
            is String -> sb.append(JSONObject.quote(value))
            is Number, is Boolean -> sb.append(value.toString())
            else -> sb.append(JSONObject.quote(value.toString()))
        }
    }
    return buildString { writeCanonical(obj, this) }
}

private fun sha256Hex(input: String): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    return md.digest(input.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

private val CHUNK_DONE_LOG_RX = Regex("""Chunk\s+(\d+)/(\d+)\s+\(frames\s+\d+-\d+\)\s+resumed from checkpoint\.""")
private val CHUNK_START_LOG_RX = Regex("""Chunk\s+(\d+)/(\d+)\s+\(frames\s+\d+-\d+\)\.\.\.""")

internal fun countCompletedChunksInLog(log: String): Int {
    val resumedMax = CHUNK_DONE_LOG_RX.findAll(log).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
    val startedNums = CHUNK_START_LOG_RX.findAll(log).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
    val completedByAdvance = if (startedNums.size >= 2) (startedNums.maxOrNull() ?: 1) - 1 else 0
    return maxOf(resumedMax, completedByAdvance)
}

internal fun buildRemotionToolboxDownloadUrls(
    toolboxBaseUrl: String,
    apiUrl: String?,
    sandboxId: String,
    absVmPath: String,
): List<String> {
    val encId = URLEncoder.encode(sandboxId, "UTF-8")
    val encPath = URLEncoder.encode(absVmPath, "UTF-8")
    val base = apiUrl?.trim()?.trimEnd('/').orEmpty()
    val list = mutableListOf(
        "${toolboxBaseUrl.trimEnd('/')}/files/download?path=$encPath",
        "${toolboxBaseUrl.trimEnd('/')}/files/download-v2?path=$encPath",
    )
    if (base.isNotBlank()) {
        list.add("$base/toolbox/$encId/toolbox/files/download?path=$encPath")
    }
    return list.distinct()
}

private const val DIRECT_DOWNLOAD_BUFFER_BYTES: Int = 256 * 1024
private const val PARALLEL_RANGE_MIN_BYTES: Long = 2L * 1024L * 1024L
private const val PARALLEL_RANGE_HIGH_MIN_BYTES: Long = 4L * 1024L * 1024L

internal fun computeParallelRangeWorkers(totalBytes: Long): Int = when {
    totalBytes >= PARALLEL_RANGE_HIGH_MIN_BYTES -> 6
    totalBytes >= PARALLEL_RANGE_MIN_BYTES -> 4
    else -> 1
}

internal fun buildRemotionParallelRangeClient(baseClient: OkHttpClient): OkHttpClient {
    val rangeDispatcher = Dispatcher().apply {
        maxRequests = 16
        maxRequestsPerHost = 8
    }
    return baseClient.newBuilder()
        .dispatcher(rangeDispatcher)
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()
}

internal data class EphemeralDownloadServerHandle(
    val port: Int,
    val spawnedPid: Int? = null,
)

internal fun buildRemotionDownloadServerScript(
    preferredPort: Int,
    finalFileName: String,
    requireRangeSupport: Boolean,
): String {
    val encodedName = URLEncoder.encode(finalFileName, "UTF-8").replace("+", "%20")
    val nodeProbeScript = """
const http=require('http');
const req=http.get({host:'127.0.0.1',port:$preferredPort,path:'/renders/$encodedName',headers:{Range:'bytes=0-0'},timeout:2500},(res)=>{
  const ct=String(res.headers['content-type']||'').toLowerCase();
  const okCode=${if (requireRangeSupport) "res.statusCode===206" else "(res.statusCode===206||res.statusCode===200)"};
  res.resume();
  process.exit(okCode&&!ct.startsWith('text/html')&&!ct.startsWith('application/json')?0:1);
});
req.on('error',()=>process.exit(1));
req.on('timeout',()=>{req.destroy();process.exit(1);});
""".trim().replace("\n", " ")

    val nodeServerJs = """
const http=require('http');
const fs=require('fs');
const path=require('path');
const root=path.resolve(process.cwd(),'public','renders');
const MIME={'.mp4':'video/mp4','.webm':'video/webm','.mov':'video/quicktime','.gif':'image/gif','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg','.json':'application/json; charset=utf-8'};
const srv=http.createServer((req,res)=>{
  const u=(req.url||'/').split('?')[0];
  if(!u.startsWith('/renders/')){res.writeHead(404);res.end();return;}
  let dec=u.slice('/renders/'.length);
  try{dec=decodeURIComponent(dec);}catch{res.writeHead(400);res.end();return;}
  const f=path.resolve(root,dec.replace(/^\/+/,''));
  if(!f.startsWith(root+path.sep)||!fs.existsSync(f)||!fs.statSync(f).isFile()){res.writeHead(404);res.end();return;}
  const st=fs.statSync(f),tot=st.size,ext=path.extname(f).toLowerCase();
  const hdr={'Content-Type':MIME[ext]||'application/octet-stream','Accept-Ranges':'bytes','Cache-Control':'no-store'};
  const rg=req.headers.range;
  if(rg&&rg.startsWith('bytes=')){
    const m=/^bytes=(\d*)-(\d*)$/.exec(rg.trim());
    if(!m){res.writeHead(416,{'Content-Range':'bytes */'+tot});res.end();return;}
    let s=m[1]?parseInt(m[1],10):0;
    let e=m[2]?parseInt(m[2],10):tot-1;
    if(!m[1]&&m[2]){s=Math.max(0,tot-parseInt(m[2],10));e=tot-1;}
    e=Math.min(e,tot-1);
    if(Number.isNaN(s)||Number.isNaN(e)||s>e||s>=tot){res.writeHead(416,{'Content-Range':'bytes */'+tot});res.end();return;}
    res.writeHead(206,{...hdr,'Content-Range':'bytes '+s+'-'+e+'/'+tot,'Content-Length':String(e-s+1)});
    if(req.method==='HEAD'){res.end();return;}
    const rs=fs.createReadStream(f,{start:s,end:e});
    rs.on('error',()=>{if(!res.destroyed)res.destroy();});
    res.on('close',()=>{if(!rs.destroyed)rs.destroy();});
    rs.pipe(res);
    return;
  }
  res.writeHead(200,{...hdr,'Content-Length':String(tot)});
  if(req.method==='HEAD'){res.end();return;}
  const rs=fs.createReadStream(f);
  rs.on('error',()=>{if(!res.destroyed)res.destroy();});
  res.on('close',()=>{if(!rs.destroyed)rs.destroy();});
  rs.pipe(res);
});
srv.listen(0,'0.0.0.0',()=>{
  const p=srv.address().port;
  fs.writeFileSync('/tmp/adam_dl_'+process.pid+'.port',String(p));
});
setTimeout(()=>process.exit(0),600000).unref();
""".trimIndent()
    val srvB64 = Base64.getEncoder().encodeToString(nodeServerJs.toByteArray(StandardCharsets.UTF_8))

    val quotedProbe = "'" + nodeProbeScript.replace("'", "'\\''") + "'"
    return """
$VM_PATH_BOOTSTRAP
cd "${'$'}HOME/adam-app" || exit 1
if node -e $quotedProbe >/dev/null 2>&1; then
  echo "__ADAM_DL_PORT__=$preferredPort"
  exit 0
fi
SRV_JS="/tmp/adam_dl_srv_${'$'}${'$'}.cjs"
printf '%s' '$srvB64' | base64 -d > "${'$'}SRV_JS"
nohup node "${'$'}SRV_JS" >/tmp/adam_dl_${'$'}${'$'}.log 2>&1 < /dev/null &
DL_PID=${'$'}!
mv -f "${'$'}SRV_JS" "/tmp/adam_dl_srv_${'$'}{DL_PID}.cjs" 2>/dev/null || true
PORT_FILE="/tmp/adam_dl_${'$'}{DL_PID}.port"
DL_PORT=""
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25; do
  if [ -s "${'$'}PORT_FILE" ]; then
    DL_PORT="${'$'}(cat "${'$'}PORT_FILE" 2>/dev/null | tr -dc '0-9')"
    if [ -n "${'$'}DL_PORT" ]; then
      break
    fi
  fi
  sleep 0.1
done
if [ -n "${'$'}DL_PORT" ]; then
  echo "__ADAM_DL_PORT__=${'$'}DL_PORT"
  echo "__ADAM_DL_PID__=${'$'}DL_PID"
else
  kill -TERM "${'$'}DL_PID" >/dev/null 2>&1 || true
  rm -f "/tmp/adam_dl_srv_${'$'}{DL_PID}.cjs" "${'$'}PORT_FILE" 2>/dev/null || true
fi
""".trimIndent()
}

private suspend fun DaytonaClient.ensureRemotionDownloadPreviewServer(
    sandboxId: String,
    toolboxBaseUrl: String,
    preferredPort: Int,
    finalFileName: String,
    requireRangeSupport: Boolean,
    apiKey: String,
    apiUrl: String?,
): EphemeralDownloadServerHandle? {
    val script = buildRemotionDownloadServerScript(preferredPort, finalFileName, requireRangeSupport)
    val exec = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = script,
        timeoutSec = 15,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    val portVal = exec.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_DL_PORT__=") }
        ?.removePrefix("__ADAM_DL_PORT__=")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it in 1024..65535 }
        ?: return null
    val pidVal = exec.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_DL_PID__=") }
        ?.removePrefix("__ADAM_DL_PID__=")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
    return EphemeralDownloadServerHandle(port = portVal, spawnedPid = pidVal)
}

internal data class DirectDownloadResult(
    val ok: Boolean,
    val usedParallelRange: Boolean = false,
    val sourceLabel: String = "",
    val errorSummary: String = "",
)

internal fun buildRemotionPreviewDownloadRequest(
    previewUrl: String,
    previewToken: String?,
    finalFileName: String,
): Request {
    val cleanPreview = previewUrl.trim().trimEnd('/')
    val encodedName = URLEncoder.encode(finalFileName, "UTF-8").replace("+", "%20")
    val tok = previewToken?.trim()?.takeIf { it.isNotBlank() }
    val baseUrl = "$cleanPreview/renders/$encodedName"
    val url = if (tok != null) {
        val sep = if (baseUrl.contains("?")) "&" else "?"
        "$baseUrl${sep}token=${URLEncoder.encode(tok, "UTF-8")}"
    } else {
        baseUrl
    }
    val rb = Request.Builder()
        .url(url)
        .addHeader("Accept", "application/octet-stream, video/*, */*")
        .addHeader("Accept-Encoding", "identity")
        // Required so Daytona preview proxy bypasses its HTML warning interstitial.
        .addHeader("x-daytona-skip-preview-warning", "true")
    if (tok != null) {
        rb.addHeader("x-daytona-preview-token", tok)
    }
    return rb.get().build()
}

internal fun computeByteRanges(totalBytes: Long, parts: Int): List<LongRange> {
    if (totalBytes <= 0L) return emptyList()
    val safeParts = parts.coerceIn(1, 8).toLong()
    val chunkSize = (totalBytes + safeParts - 1L) / safeParts
    val ranges = ArrayList<LongRange>(safeParts.toInt())
    var start = 0L
    while (start < totalBytes) {
        val end = minOf(totalBytes - 1L, start + chunkSize - 1L)
        ranges.add(start..end)
        start = end + 1L
    }
    return ranges
}

private suspend fun DaytonaClient.tryParallelRangeDownload(
    client: OkHttpClient,
    templateRequest: Request,
    sourceLabel: String,
    workers: Int,
    totalBytes: Long,
    targetFile: File,
    onProgress: (Long, Long, String) -> Unit,
): Pair<DirectDownloadResult, Boolean> {
    val probeReq = templateRequest.newBuilder()
        .header("Range", "bytes=0-0")
        .header("Accept-Encoding", "identity")
        .build()
    var probeFail = ""
    var supportsRange = false
    for (attempt in 1..3) {
        currentCoroutineContext().ensureActive()
        var retryableProbe = false
        supportsRange = try {
            withContext(Dispatchers.IO) {
                client.newCall(probeReq).executeCancellable(activeCalls) { resp ->
                    val ctype = (resp.header("Content-Type") ?: resp.body?.contentType()?.toString()).orEmpty().lowercase(Locale.US)
                    if (ctype.startsWith("text/html") || ctype.startsWith("application/json")) {
                        probeFail = "range Content-Type=$ctype"
                        return@executeCancellable false
                    }
                    val acceptRanges = resp.header("Accept-Ranges").orEmpty().equals("bytes", ignoreCase = true)
                    val contentRange = resp.header("Content-Range").orEmpty()
                    val ok = resp.code == 206 && (acceptRanges || contentRange.startsWith("bytes 0-0/", ignoreCase = true))
                    if (!ok) {
                        probeFail = "range HTTP ${resp.code}"
                        retryableProbe = resp.code == 429 || resp.code == 502 || resp.code == 503 || resp.code == 504
                    }
                    ok
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            probeFail = "range probe err: ${err.message ?: err.javaClass.simpleName}"
            retryableProbe = err is java.io.IOException
            false
        }
        if (supportsRange || !retryableProbe || attempt >= 3) break
        kotlinx.coroutines.delay(500L * attempt)
    }
    if (!supportsRange) {
        return DirectDownloadResult(ok = false, errorSummary = probeFail.ifBlank { "range tidak didukung" }) to false
    }

    val ranges = computeByteRanges(totalBytes, workers)
    val channelTag = "$sourceLabel ${ranges.size}x"
    val downloaded = AtomicLong(0L)
    val lastReportMs = AtomicLong(0L)
    val firstPartFail = AtomicReference("")
    val res = runCatching {
        withContext(Dispatchers.IO) {
            RandomAccessFile(targetFile, "rw").use { raf ->
                raf.setLength(totalBytes)
            }
            val allOk = coroutineScope {
                ranges.map { range ->
                    async(Dispatchers.IO) {
                        val expectedLen = (range.last - range.first) + 1L
                        val partReq = templateRequest.newBuilder()
                            .header("Range", "bytes=${range.first}-${range.last}")
                            .header("Accept-Encoding", "identity")
                            .build()
                        var partOk = false
                        for (partAttempt in 1..3) {
                            currentCoroutineContext().ensureActive()
                            var writtenPart = 0L
                            var retryablePart = false
                            partOk = try {
                                client.newCall(partReq).executeCancellable(activeCalls) { resp ->
                                    if (resp.code != 206) {
                                        firstPartFail.compareAndSet("", "range part HTTP ${resp.code}")
                                        retryablePart = resp.code == 429 || resp.code == 502 || resp.code == 503 || resp.code == 504
                                        return@executeCancellable false
                                    }
                                    val ctype = (resp.header("Content-Type") ?: resp.body?.contentType()?.toString()).orEmpty().lowercase(Locale.US)
                                    if (ctype.startsWith("text/html") || ctype.startsWith("application/json")) {
                                        firstPartFail.compareAndSet("", "range part Content-Type=$ctype")
                                        return@executeCancellable false
                                    }
                                    val body = resp.body ?: run {
                                        firstPartFail.compareAndSet("", "range part body kosong")
                                        return@executeCancellable false
                                    }
                                    val buf = ByteArray(DIRECT_DOWNLOAD_BUFFER_BYTES)
                                    RandomAccessFile(targetFile, "rw").use { raf ->
                                        raf.seek(range.first)
                                        body.byteStream().use { ins ->
                                            while (true) {
                                                val n = ins.read(buf)
                                                if (n <= 0) break
                                                raf.write(buf, 0, n)
                                                writtenPart += n
                                                val totalNow = downloaded.addAndGet(n.toLong())
                                                val now = System.currentTimeMillis()
                                                val prev = lastReportMs.get()
                                                if ((now - prev >= 250L && lastReportMs.compareAndSet(prev, now)) || totalNow >= totalBytes) {
                                                    onProgress(totalNow.coerceAtMost(totalBytes), totalBytes, channelTag)
                                                }
                                            }
                                        }
                                    }
                                    val okPart = writtenPart == expectedLen
                                    if (!okPart) {
                                        firstPartFail.compareAndSet("", "range part truncated ($writtenPart/$expectedLen)")
                                        retryablePart = true
                                    }
                                    okPart
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                firstPartFail.compareAndSet("", "range part err: ${err.message ?: err.javaClass.simpleName}")
                                retryablePart = err is java.io.IOException
                                false
                            }
                            if (partOk) break
                            if (writtenPart > 0L) {
                                downloaded.addAndGet(-writtenPart)
                            }
                            if (!retryablePart || partAttempt >= 3) break
                            kotlinx.coroutines.delay(400L * partAttempt)
                        }
                        partOk
                    }
                }.awaitAll()
            }
            if (allOk.all { it } && targetFile.length() == totalBytes) {
                onProgress(totalBytes, totalBytes, channelTag)
                DirectDownloadResult(ok = true, usedParallelRange = true, sourceLabel = channelTag)
            } else {
                runCatching { targetFile.delete() }
                DirectDownloadResult(ok = false, errorSummary = firstPartFail.get().ifBlank { "range download tidak lengkap" })
            }
        }
    }.getOrElse { err ->
        if (err is CancellationException) throw err
        runCatching { targetFile.delete() }
        DirectDownloadResult(ok = false, errorSummary = "range err: ${err.message ?: err.javaClass.simpleName}")
    }
    return res to true
}

internal suspend fun DaytonaClient.downloadRemotionFileDirect(
    sandboxId: String,
    toolboxBaseUrl: String,
    vmRelPath: String,
    totalBytes: Long,
    targetFile: File,
    apiKey: String,
    apiUrl: String?,
    previewUrl: String?,
    previewToken: String?,
    finalFileName: String,
    onProgress: (Long, Long, String) -> Unit,
): DirectDownloadResult {
    // Force HTTP/1.1 + dedicated Dispatcher (>=8 per host) so all 6 range workers open simultaneous TCP sockets.
    val parallelClient = buildRemotionParallelRangeClient(uploadHttpClient())
    val singleClient = uploadHttpClient()
    val workers = computeParallelRangeWorkers(totalBytes)
    val failures = mutableListOf<String>()

    suspend fun tryCandidate(label: String, req: Request): DirectDownloadResult? {
        currentCoroutineContext().ensureActive()
        val displayFallbackNote = if (label.startsWith("toolbox") && failures.isNotEmpty()) {
            val shortCause = failures.first().take(48)
            " • fallback: $shortCause"
        } else {
            ""
        }
        val labeledProgress: (Long, Long, String) -> Unit = { done, total, src ->
            onProgress(done, total, "$src$displayFallbackNote")
        }
        if (workers > 1) {
            val (rangeRes, probeSupported) = tryParallelRangeDownload(
                client = parallelClient,
                templateRequest = req,
                sourceLabel = label,
                workers = workers,
                totalBytes = totalBytes,
                targetFile = targetFile,
                onProgress = labeledProgress,
            )
            if (rangeRes.ok) {
                return rangeRes.copy(errorSummary = failures.joinToString("; "))
            }
            if (rangeRes.errorSummary.isNotBlank()) {
                failures.add("$label(${rangeRes.errorSummary})")
            }
            // If probe worked (206 supported) but high concurrency failed transiently, step down to 3x before falling back to 1x/toolbox.
            if (probeSupported && workers > 3 && label == "preview") {
                val (gentlerRes, _) = tryParallelRangeDownload(
                    client = parallelClient,
                    templateRequest = req,
                    sourceLabel = label,
                    workers = 3,
                    totalBytes = totalBytes,
                    targetFile = targetFile,
                    onProgress = labeledProgress,
                )
                if (gentlerRes.ok) {
                    return gentlerRes.copy(errorSummary = failures.joinToString("; "))
                }
                if (gentlerRes.errorSummary.isNotBlank()) {
                    failures.add("$label-3x(${gentlerRes.errorSummary})")
                }
            }
        }

        val singleTag = "$label 1x"
        var singleFailReason = ""
        val ok = runCatching {
            withContext(Dispatchers.IO) {
                singleClient.newCall(req).executeCancellable(activeCalls) { resp ->
                    if (!resp.isSuccessful) {
                        singleFailReason = "HTTP ${resp.code}"
                        return@executeCancellable false
                    }
                    val ctype = (resp.header("Content-Type") ?: resp.body?.contentType()?.toString()).orEmpty().lowercase(Locale.US)
                    if (ctype.startsWith("text/html") || ctype.startsWith("application/json")) {
                        singleFailReason = "Content-Type=$ctype"
                        return@executeCancellable false
                    }
                    val body = resp.body ?: run {
                        singleFailReason = "body kosong"
                        return@executeCancellable false
                    }
                    var written = 0L
                    var lastReport = 0L
                    val buf = ByteArray(DIRECT_DOWNLOAD_BUFFER_BYTES)
                    FileOutputStream(targetFile, false).use { fos ->
                        body.byteStream().use { ins ->
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                written += n
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 250L || written >= totalBytes) {
                                    lastReport = now
                                    labeledProgress(written.coerceAtMost(totalBytes), totalBytes, singleTag)
                                }
                            }
                        }
                        fos.flush()
                    }
                    val complete = written == totalBytes && targetFile.length() == totalBytes
                    if (!complete) {
                        singleFailReason = "ukuran tidak cocok ($written/$totalBytes)"
                    }
                    complete
                }
            }
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            singleFailReason = err.message ?: err.javaClass.simpleName
            false
        }
        if (ok) {
            return DirectDownloadResult(
                ok = true,
                usedParallelRange = false,
                sourceLabel = singleTag,
                errorSummary = failures.joinToString("; "),
            )
        }
        failures.add("$label: ${singleFailReason.ifBlank { "gagal" }}")
        runCatching { targetFile.delete() }
        return null
    }

    // 1. Prioritize preview /renders/ (bypasses Daytona warning interstitial and supports 6x HTTP/1.1 byte-range streaming) WITHOUT paying an upfront homeDir exec roundtrip.
    val cleanPreview = previewUrl?.trim()?.trimEnd('/').orEmpty()
    if (cleanPreview.isNotBlank()) {
        val previewReq = buildRemotionPreviewDownloadRequest(cleanPreview, previewToken, finalFileName)
        tryCandidate("preview", previewReq)?.let { return it }
    }

    // 2. Lazy fallback: resolve $HOME only when preview isn't available or fails, then try toolbox endpoints.
    val homeDir = runCatching { resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl).getOrNull() }.getOrNull()
    if (!homeDir.isNullOrBlank()) {
        val absVmPath = "${homeDir.trimEnd('/')}/adam-app/${vmRelPath.trimStart('/')}"
        buildRemotionToolboxDownloadUrls(toolboxBaseUrl, apiUrl, sandboxId, absVmPath).forEachIndexed { idx, url ->
            val tbReq = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer ${apiKey.trim()}")
                .addHeader("Accept", "application/octet-stream, */*")
                .addHeader("Accept-Encoding", "identity")
                .get()
                .build()
            tryCandidate("toolbox#$idx", tbReq)?.let { return it }
        }
    }
    return DirectDownloadResult(ok = false, errorSummary = failures.joinToString("; "))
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
    val chunkSize = 1_500_000L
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

private val REMOTION_ERROR_LINE_RX = Regex(
    """(?:Multiple versions of Remotion|^\s*(?:[A-Za-z]*Error|ERROR)\s*:|Module not found|Cannot find module|Could not\b|Failed to\b|ERR_[A-Z_]+|ENOENT|EACCES|SIGKILL|out of memory|No browser executable)""",
    RegexOption.IGNORE_CASE,
)
private val REMOTION_NOISE_TAIL_RX = Regex(
    """^(?:Node\.js\s+v?\d+|at\s+(?:async\s+)?[^\s]+.*:\d+:\d+\)?|npm\s+notice\b|\s*)$""",
    RegexOption.IGNORE_CASE,
)

internal fun extractRemotionErrorSummary(consoleLog: String, maxChars: Int = 500): String? {
    val lines = consoleLog.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .toList()
    if (lines.isEmpty()) return null

    val errorIndices = lines.indices.filter { idx -> REMOTION_ERROR_LINE_RX.containsMatchIn(lines[idx]) }
    val selected = if (errorIndices.isNotEmpty()) {
        val anchor = errorIndices.last()
        val start = maxOf(0, anchor - 1)
        val end = minOf(lines.lastIndex, anchor + 2)
        lines.subList(start, end + 1)
            .filterNot { it.startsWith("Node.js v", ignoreCase = true) }
            .ifEmpty { listOf(lines[anchor]) }
    } else {
        val nonNoise = lines.filterNot { REMOTION_NOISE_TAIL_RX.containsMatchIn(it) }
        (if (nonNoise.isNotEmpty()) nonNoise else lines).takeLast(3)
    }

    return selected.joinToString(" | ").take(maxChars).ifBlank { null }
}

