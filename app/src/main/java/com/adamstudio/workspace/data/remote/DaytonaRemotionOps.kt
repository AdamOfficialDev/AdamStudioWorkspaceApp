package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64

internal data class DaytonaRemotionRenderResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val compositionId: String = "MainVideo",
    val codec: String = "h264",
    val mimeType: String = "video/mp4",
    val fileName: String = "video.mp4",
    val outputPath: String = "out/video.mp4",
    val publicRenderPath: String = "public/renders/video.mp4",
    val sizeBytes: Long = 0L,
    val base64Data: String? = null,
    val previewDownloadUrl: String? = null,
    val message: String? = null,
    val output: String? = null,
)

private val SAFE_COMPOSITION_ID_RX = Regex("""^[A-Za-z0-9_-]{1,80}$""")
private val SAFE_ENTRY_PATH_RX = Regex("""^[A-Za-z0-9_./-]{1,180}$""")
private val SAFE_FRAME_RANGE_RX = Regex("""^\d{1,7}-\d{1,7}$""")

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
    frameRange: String? = null,
    propsJson: JSONObject? = null,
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
    val cleanCodec = when (codec.trim().lowercase()) {
        "vp8", "webm" -> "vp8"
        "gif" -> "gif"
        else -> "h264"
    }
    val (ext, mimeType) = when (cleanCodec) {
        "vp8" -> "webm" to "video/webm"
        "gif" -> "gif" to "image/gif"
        else -> "mp4" to "video/mp4"
    }
    val cleanRange = frameRange?.trim()?.takeIf { it.isNotBlank() }
    if (cleanRange != null && !SAFE_FRAME_RANGE_RX.matches(cleanRange)) {
        return DaytonaRemotionRenderResult(
            ok = false,
            sandboxId = workspace.daytonaSandboxId,
            message = "frameRange harus berformat 'start-end' (mis. '0-90').",
        )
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
            onStatus("Menyinkronkan proyek Remotion ke VM…")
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
        val framesFlag = cleanRange?.let { "--frames=$it" }.orEmpty()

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

npx remotion render "${'$'}ENTRY_FILE" "${'$'}COMP_ID" "out/${'$'}OUT_FILE" --codec=$cleanCodec --overwrite $framesFlag ${'$'}PROPS_ARG 2>&1

cp -f "out/${'$'}OUT_FILE" "public/renders/${'$'}OUT_FILE"
node --input-type=commonjs -e "
const fs=require('fs');
const outFile=process.argv[1];
const comp=process.argv[2];
const codec=process.argv[3];
const mime=process.argv[4];
const st=fs.statSync('out/'+outFile);
const latest={
  fileName: outFile,
  publicUrl: '/renders/'+outFile,
  sizeBytes: st.size,
  compositionId: comp,
  codec: codec,
  mimeType: mime,
  renderedAt: Date.now()
};
fs.writeFileSync('public/renders/latest.json', JSON.stringify(latest, null, 2));
console.log('__ADAM_REMOTION_META__=' + JSON.stringify(latest));
if (st.size > 0 && st.size <= 10485760) {
  console.log('__ADAM_REMOTION_B64_START__');
  console.log(fs.readFileSync('out/'+outFile).toString('base64'));
  console.log('__ADAM_REMOTION_B64_END__');
}
" "${'$'}OUT_FILE" "${'$'}COMP_ID" "$cleanCodec" "$mimeType"
""".trimIndent()

        onStatus("Merender video Remotion ($cleanComp, $cleanCodec) di Daytona VM…")
        val exec = execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = renderScript,
            timeoutSec = 300,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )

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

        val cleanConsoleLog = exec.output
            .replace(Regex("""__ADAM_REMOTION_B64_START__[\s\S]*?__ADAM_REMOTION_B64_END__"""), "[MP4 binary attached]")
            .trim()

        if (exec.exitCode != 0 || sizeBytes <= 0L) {
            val errTail = cleanConsoleLog.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.lastOrNull()?.take(240)
            return DaytonaRemotionRenderResult(
                ok = false,
                sandboxId = sbId,
                compositionId = cleanComp,
                codec = cleanCodec,
                mimeType = mimeType,
                fileName = finalFileName,
                outputPath = outRelPath,
                publicRenderPath = publicRelPath,
                sizeBytes = sizeBytes,
                message = "Render Remotion gagal (exit ${exec.exitCode})${errTail?.let { ": $it" } ?: "."}",
                output = cleanConsoleLog.takeLast(3500),
            )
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
            codec = cleanCodec,
            mimeType = mimeType,
            fileName = finalFileName,
            outputPath = outRelPath,
            publicRenderPath = publicRelPath,
            sizeBytes = sizeBytes,
            base64Data = rawB64,
            previewDownloadUrl = previewDownloadUrl,
            message = "Berhasil merender $finalFileName ($sizeLabel) untuk komposisi '$cleanComp'.",
            output = cleanConsoleLog.takeLast(2500),
        )
    }.getOrElse { err ->
        DaytonaRemotionRenderResult(
            ok = false,
            sandboxId = ensuredSbId,
            compositionId = cleanComp,
            codec = cleanCodec,
            mimeType = mimeType,
            fileName = finalFileName,
            outputPath = outRelPath,
            publicRenderPath = publicRelPath,
            message = err.message ?: "Gagal merender Remotion di Daytona VM",
        )
    }
}
