package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

private const val FRAME_START_MARKER = "__ADAM_FRAMES_START__"
private const val FRAME_END_MARKER = "__ADAM_FRAMES_END__"
private const val GIF_START_MARKER = "__ADAM_GIF_START__"
private const val GIF_END_MARKER = "__ADAM_GIF_END__"
private const val STABILIZE_START_MARKER = "__ADAM_STABILIZE_START__"
private const val STABILIZE_END_MARKER = "__ADAM_STABILIZE_END__"

data class ExtractedFrameItem(
    val relPath: String,
    val timeSec: Double,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
)

data class DaytonaExtractFramesResult(
    val frames: List<ExtractedFrameItem>,
)

data class DaytonaGifExportResult(
    val outputRelPath: String,
    val outputSizeBytes: Long,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val fps: Int,
)

fun sanitizeAssetImagePrefix(raw: String?, fallback: String = "frame"): String {
    val cleaned = raw.orEmpty()
        .replace('\\', '/')
        .substringAfterLast('/')
        .substringBeforeLast('.')
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9_-]+"), "_")
        .trim('_')
        .take(48)
    return cleaned.ifBlank { fallback }
}

fun sanitizeGifOutputName(raw: String?, fallback: String = "clip_loop"): String {
    val cleaned = raw.orEmpty()
        .replace('\\', '/')
        .substringAfterLast('/')
        .lowercase(Locale.US)
        .removeSuffix(".gif")
        .replace(Regex("[^a-z0-9_-]+"), "_")
        .trim('_')
        .take(48)
        .ifBlank { fallback }
    return "$cleaned.gif"
}

internal fun buildExtractFramesScript(
    remotePathB64: String,
    prefixB64: String,
    timesJsonB64: String,
    imageFormat: String = "jpg",
    maxWidth: Int? = null,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanPrefixB64 = prefixB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanTimesB64 = timesJsonB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val fmt = if (imageFormat.trim().lowercase(Locale.US) == "png") "png" else "jpg"
    val clampedMaxW = maxWidth?.coerceIn(160, 3840)?.let { (it / 2) * 2 } ?: 0
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_SRC_B64='$cleanSrcB64'
export ADAM_FRAME_PREFIX_B64='$cleanPrefixB64'
export ADAM_FRAME_TIMES_B64='$cleanTimesB64'
export ADAM_FRAME_FMT='$fmt'
export ADAM_FRAME_MAX_W='$clampedMaxW'
python3 - <<'PYEOF'
import base64, json, os, subprocess, sys

home = os.path.expanduser('~')
app_dir = os.path.join(home, 'adam-app')
assets_dir = os.path.join(app_dir, 'public', 'assets')
os.makedirs(assets_dir, exist_ok=True)

src = base64.b64decode(os.environ['ADAM_SRC_B64']).decode('utf-8')
prefix = base64.b64decode(os.environ['ADAM_FRAME_PREFIX_B64']).decode('utf-8').strip() or 'frame'
times = json.loads(base64.b64decode(os.environ['ADAM_FRAME_TIMES_B64']).decode('utf-8'))
fmt = os.environ.get('ADAM_FRAME_FMT', 'jpg').strip().lower()
if fmt not in ('jpg', 'png'):
    fmt = 'jpg'
max_w = int(os.environ.get('ADAM_FRAME_MAX_W', '0') or '0')

if not os.path.isfile(src):
    print(f'ERROR: File sumber video tidak ditemukan: {src}')
    sys.exit(1)
if not isinstance(times, list) or len(times) == 0:
    print('ERROR: Daftar timesSec kosong.')
    sys.exit(1)

results = []
vf = f"scale='trunc(min({max_w},iw)/2)*2':-2" if max_w > 0 else "scale=trunc(iw/2)*2:trunc(ih/2)*2"
for idx, raw_t in enumerate(times[:24]):
    t = max(0.0, float(raw_t))
    suffix = f'_{idx + 1:02d}' if len(times) > 1 else ''
    fname = f'{prefix}{suffix}.{fmt}'
    out_rel = f'public/assets/{fname}'
    out_abs = os.path.join(app_dir, out_rel)
    cmd = ['ffmpeg', '-y', '-v', 'error', '-ss', f'{t:.3f}', '-i', src, '-frames:v', '1', '-vf', vf]
    if fmt == 'jpg':
        cmd += ['-q:v', '2']
    cmd.append(out_abs)
    run = subprocess.run(cmd, capture_output=True, text=True)
    if run.returncode != 0 or not os.path.isfile(out_abs):
        print(f'ERROR: Ekstrak frame di {t:.3f}s gagal: {run.stderr.strip()}')
        sys.exit(1)
    pr = subprocess.run(
        ['ffprobe', '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=width,height', '-of', 'json', out_abs],
        capture_output=True, text=True,
    )
    w, h = 0, 0
    if pr.returncode == 0:
        sts = (json.loads(pr.stdout or '{}')).get('streams') or []
        if sts:
            w = int(sts[0].get('width') or 0)
            h = int(sts[0].get('height') or 0)
    results.append({
        'relPath': out_rel,
        'timeSec': round(t, 3),
        'sizeBytes': os.path.getsize(out_abs),
        'width': w,
        'height': h,
    })

print('$FRAME_START_MARKER')
print(json.dumps({'frames': results}, ensure_ascii=False))
print('$FRAME_END_MARKER')
PYEOF
""".trimIndent()
}

internal fun parseExtractFramesOutput(raw: String): Result<DaytonaExtractFramesResult> {
    return extractMarkedJson(raw, FRAME_START_MARKER, FRAME_END_MARKER, "extract_frame").mapCatching { obj ->
        val arr = obj.optJSONArray("frames") ?: JSONArray()
        val items = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                add(
                    ExtractedFrameItem(
                        relPath = it.getString("relPath"),
                        timeSec = it.optDouble("timeSec", 0.0),
                        sizeBytes = it.optLong("sizeBytes", 0L),
                        width = it.optInt("width", 0),
                        height = it.optInt("height", 0),
                    ),
                )
            }
        }
        DaytonaExtractFramesResult(frames = items)
    }
}

internal fun buildExportGifScript(
    remotePathB64: String,
    outputRelPathB64: String,
    startSec: Double = 0.0,
    endSec: Double? = null,
    width: Int = 480,
    fps: Int = 12,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanOutB64 = outputRelPathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val safeStart = startSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
    val safeEnd = endSec?.takeIf { it.isFinite() && it > safeStart } ?: -1.0
    val safeW = width.coerceIn(160, 1280).let { (it / 2) * 2 }
    val safeFps = fps.coerceIn(5, 25)
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_SRC_B64='$cleanSrcB64'
export ADAM_OUT_REL_B64='$cleanOutB64'
export ADAM_GIF_START='${fmtDouble(safeStart, 3)}'
export ADAM_GIF_END='${fmtDouble(safeEnd, 3)}'
export ADAM_GIF_WIDTH='$safeW'
export ADAM_GIF_FPS='$safeFps'
python3 - <<'PYEOF'
import base64, json, os, subprocess, sys

home = os.path.expanduser('~')
app_dir = os.path.join(home, 'adam-app')
src = base64.b64decode(os.environ['ADAM_SRC_B64']).decode('utf-8')
out_rel = base64.b64decode(os.environ['ADAM_OUT_REL_B64']).decode('utf-8').lstrip('/')
start_sec = max(0.0, float(os.environ['ADAM_GIF_START']))
end_sec = float(os.environ['ADAM_GIF_END'])
width = int(os.environ['ADAM_GIF_WIDTH'])
fps = int(os.environ['ADAM_GIF_FPS'])

if not os.path.isfile(src):
    print(f'ERROR: File sumber video tidak ditemukan: {src}')
    sys.exit(1)

out_abs = os.path.join(app_dir, out_rel)
os.makedirs(os.path.dirname(out_abs), exist_ok=True)

vf = f'fps={fps},scale={width}:-1:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=128:stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3'
cmd = ['ffmpeg', '-y', '-v', 'error']
if start_sec > 0.0:
    cmd += ['-ss', f'{start_sec:.3f}']
if end_sec > start_sec:
    dur = max(0.2, min(20.0, end_sec - start_sec))
    cmd += ['-t', f'{dur:.3f}']
else:
    cmd += ['-t', '10.000']
cmd += ['-i', src, '-vf', vf, '-loop', '0', out_abs]
run = subprocess.run(cmd, capture_output=True, text=True)
if run.returncode != 0 or not os.path.isfile(out_abs):
    print(f'ERROR: Ekspor GIF gagal: {run.stderr.strip()}')
    sys.exit(1)

pr = subprocess.run(
    ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', out_abs],
    capture_output=True, text=True,
)
odata = json.loads(pr.stdout or '{}') if pr.returncode == 0 else {}
ofmt = odata.get('format') or {}
ov = next((s for s in (odata.get('streams') or []) if s.get('codec_type') == 'video'), None) or {}
dur_out = float(ofmt.get('duration') or (end_sec - start_sec if end_sec > start_sec else 0.0))

res = {
    'outputRelPath': out_rel,
    'outputSizeBytes': os.path.getsize(out_abs),
    'durationSec': round(dur_out, 3),
    'width': int(ov.get('width') or width),
    'height': int(ov.get('height') or 0),
    'fps': fps,
}
print('$GIF_START_MARKER')
print(json.dumps(res, ensure_ascii=False))
print('$GIF_END_MARKER')
PYEOF
""".trimIndent()
}

internal fun parseExportGifOutput(raw: String): Result<DaytonaGifExportResult> {
    return extractMarkedJson(raw, GIF_START_MARKER, GIF_END_MARKER, "export_gif").mapCatching { obj ->
        DaytonaGifExportResult(
            outputRelPath = obj.getString("outputRelPath"),
            outputSizeBytes = obj.optLong("outputSizeBytes", 0L),
            durationSec = obj.optDouble("durationSec", 0.0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            fps = obj.optInt("fps", 12),
        )
    }
}

internal fun buildStabilizeClipScript(
    remotePathB64: String,
    outputRelPathB64: String,
    proxyRelPathB64: String?,
    fps: Int = 30,
    makeProxy: Boolean = true,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanOutB64 = outputRelPathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanProxyB64 = proxyRelPathB64.orEmpty().filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val clampedFps = fps.coerceIn(15, 60)
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_SRC_B64='$cleanSrcB64'
export ADAM_OUT_REL_B64='$cleanOutB64'
export ADAM_PROXY_REL_B64='$cleanProxyB64'
export ADAM_FPS='$clampedFps'
export ADAM_MAKE_PROXY='${if (makeProxy && cleanProxyB64.isNotBlank()) "1" else "0"}'
python3 - <<'PYEOF'
import base64, json, os, subprocess, sys

def parse_rate(val):
    if not val:
        return 0.0
    s = str(val).strip()
    if '/' in s:
        a, b = s.split('/', 1)
        try:
            den = float(b)
            return float(a) / den if den != 0.0 else 0.0
        except Exception:
            return 0.0
    try:
        return float(s)
    except Exception:
        return 0.0

home = os.path.expanduser('~')
app_dir = os.path.join(home, 'adam-app')
src = base64.b64decode(os.environ['ADAM_SRC_B64']).decode('utf-8')
out_rel = base64.b64decode(os.environ['ADAM_OUT_REL_B64']).decode('utf-8').lstrip('/')
proxy_rel_b64 = os.environ['ADAM_PROXY_REL_B64'].strip()
proxy_rel = base64.b64decode(proxy_rel_b64).decode('utf-8').lstrip('/') if proxy_rel_b64 else ''
fps = int(os.environ['ADAM_FPS'])
make_proxy = os.environ['ADAM_MAKE_PROXY'] == '1' and bool(proxy_rel)

if not os.path.isfile(src):
    print(f'ERROR: File sumber video tidak ditemukan: {src}')
    sys.exit(1)

out_abs = os.path.join(app_dir, out_rel)
os.makedirs(os.path.dirname(out_abs), exist_ok=True)
proxy_abs = os.path.join(app_dir, proxy_rel) if make_proxy else ''
if proxy_abs:
    os.makedirs(os.path.dirname(proxy_abs), exist_ok=True)

pr = subprocess.run(
    ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_streams', src],
    capture_output=True, text=True,
)
streams = (json.loads(pr.stdout or '{}')).get('streams') or [] if pr.returncode == 0 else []
has_audio = any(s.get('codec_type') == 'audio' for s in streams)

cmd = [
    'ffmpeg', '-y', '-v', 'error', '-i', src,
    '-vf', f'deshake=edge=mirror,fps={fps},scale=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p',
    '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '18',
    '-g', str(fps * 2), '-keyint_min', str(fps), '-sc_threshold', '0',
    '-pix_fmt', 'yuv420p', '-movflags', '+faststart',
]
if has_audio:
    cmd += ['-c:a', 'aac', '-b:a', '128k']
else:
    cmd += ['-an']
cmd.append(out_abs)
run = subprocess.run(cmd, capture_output=True, text=True)
if run.returncode != 0 or not os.path.isfile(out_abs):
    print(f'ERROR: Stabilisasi deshake gagal: {run.stderr.strip()}')
    sys.exit(1)

proxy_size = None
if make_proxy and proxy_abs:
    pcmd = [
        'ffmpeg', '-y', '-v', 'error', '-i', out_abs,
        '-vf', "scale='trunc(min(480,iw)/2)*2':-2,format=yuv420p",
        '-c:v', 'libx264', '-preset', 'ultrafast', '-crf', '27',
        '-g', str(fps), '-keyint_min', str(fps), '-sc_threshold', '0',
        '-maxrate', '900k', '-bufsize', '1800k', '-movflags', '+faststart',
    ]
    pcmd += ['-c:a', 'aac', '-b:a', '64k'] if has_audio else ['-an']
    pcmd.append(proxy_abs)
    prun = subprocess.run(pcmd, capture_output=True, text=True)
    if prun.returncode == 0 and os.path.isfile(proxy_abs):
        proxy_size = os.path.getsize(proxy_abs)
    else:
        proxy_rel = ''

opr = subprocess.run(
    ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', out_abs],
    capture_output=True, text=True,
)
odata = json.loads(opr.stdout or '{}') if opr.returncode == 0 else {}
ofmt = odata.get('format') or {}
ostreams = odata.get('streams') or []
ov = next((s for s in ostreams if s.get('codec_type') == 'video'), None) or {}
oa = next((s for s in ostreams if s.get('codec_type') == 'audio'), None)

res = {
    'outputRelPath': out_rel,
    'outputSizeBytes': os.path.getsize(out_abs),
    'durationSec': round(float(ofmt.get('duration') or ov.get('duration') or 0.0), 3),
    'width': int(ov.get('width') or 0),
    'height': int(ov.get('height') or 0),
    'fps': round(parse_rate(ov.get('avg_frame_rate')) or float(fps), 3),
    'hasAudio': oa is not None,
    'proxyRelPath': proxy_rel if proxy_size is not None else None,
    'proxySizeBytes': proxy_size,
}
print('$STABILIZE_START_MARKER')
print(json.dumps(res, ensure_ascii=False))
print('$STABILIZE_END_MARKER')
PYEOF
""".trimIndent()
}

internal fun parseStabilizeClipOutput(raw: String): Result<DaytonaClipCutResult> {
    return extractMarkedJson(raw, STABILIZE_START_MARKER, STABILIZE_END_MARKER, "stabilize_clip").mapCatching { obj ->
        DaytonaClipCutResult(
            outputRelPath = obj.getString("outputRelPath"),
            outputSizeBytes = obj.optLong("outputSizeBytes", 0L),
            durationSec = obj.optDouble("durationSec", 0.0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            fps = obj.optDouble("fps", 30.0),
            hasAudio = obj.optBoolean("hasAudio", false),
            proxyRelPath = obj.optString("proxyRelPath").takeIf { it.isNotBlank() && it != "null" },
            proxySizeBytes = if (obj.has("proxySizeBytes") && !obj.isNull("proxySizeBytes")) obj.optLong("proxySizeBytes") else null,
        )
    }
}

suspend fun DaytonaClient.extractFramesInSandbox(
    sandboxId: String,
    remotePath: String,
    outputPrefix: String,
    timesSec: List<Double>,
    imageFormat: String = "jpg",
    maxWidth: Int? = null,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
): Result<DaytonaExtractFramesResult> {
    val cleanTimes = timesSec.filter { it.isFinite() && it >= 0.0 }.take(24)
    if (cleanTimes.isEmpty()) {
        return Result.failure(IllegalArgumentException("timesSec harus berisi minimal 1 timestamp detik >= 0."))
    }
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validatedSrc = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val prefix = sanitizeAssetImagePrefix(outputPrefix, "frame")
    val timesJson = JSONArray().apply { cleanTimes.forEach { put(round3(it)) } }.toString()
    val enc = Base64.getEncoder()
    val script = buildExtractFramesScript(
        remotePathB64 = enc.encodeToString(validatedSrc.toByteArray(StandardCharsets.UTF_8)),
        prefixB64 = enc.encodeToString(prefix.toByteArray(StandardCharsets.UTF_8)),
        timesJsonB64 = enc.encodeToString(timesJson.toByteArray(StandardCharsets.UTF_8)),
        imageFormat = imageFormat,
        maxWidth = maxWidth,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 180,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        if (exec.exitCode != 0) {
            error("Proses extract_frame keluar dengan exit ${exec.exitCode}: ${extractScriptErrorSummary(exec.output)}")
        }
        parseExtractFramesOutput(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.exportGifInSandbox(
    sandboxId: String,
    remotePath: String,
    outputRelPath: String,
    startSec: Double = 0.0,
    endSec: Double? = null,
    width: Int = 480,
    fps: Int = 12,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
): Result<DaytonaGifExportResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validatedSrc = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val cleanOutRel = outputRelPath.trim().replace('\\', '/').trimStart('/')
    if (!(cleanOutRel.startsWith("public/clips/") || cleanOutRel.startsWith("public/renders/")) ||
        cleanOutRel.contains("..") || cleanOutRel.contains('\u0000')
    ) {
        return Result.failure(IllegalArgumentException("outputRelPath GIF harus di dalam public/clips/ atau public/renders/."))
    }
    val enc = Base64.getEncoder()
    val script = buildExportGifScript(
        remotePathB64 = enc.encodeToString(validatedSrc.toByteArray(StandardCharsets.UTF_8)),
        outputRelPathB64 = enc.encodeToString(cleanOutRel.toByteArray(StandardCharsets.UTF_8)),
        startSec = startSec,
        endSec = endSec,
        width = width,
        fps = fps,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 240,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        if (exec.exitCode != 0) {
            error("Proses export_gif keluar dengan exit ${exec.exitCode}: ${extractScriptErrorSummary(exec.output)}")
        }
        parseExportGifOutput(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.stabilizeClipInSandbox(
    sandboxId: String,
    remotePath: String,
    outputRelPath: String,
    fps: Int = 30,
    makeProxy: Boolean = true,
    proxyRelPath: String? = null,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
): Result<DaytonaClipCutResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validatedSrc = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val cleanOutRel = outputRelPath.trim().replace('\\', '/').trimStart('/')
    if (!cleanOutRel.startsWith("public/clips/") || cleanOutRel.contains("..") || cleanOutRel.contains('\u0000')) {
        return Result.failure(IllegalArgumentException("outputRelPath harus berada di dalam public/clips/."))
    }
    val cleanProxyRel = proxyRelPath?.trim()?.replace('\\', '/')?.trimStart('/')
        ?.takeIf { makeProxy && it.startsWith("public/clips/") && !it.contains("..") && !it.contains('\u0000') }
    val enc = Base64.getEncoder()
    val script = buildStabilizeClipScript(
        remotePathB64 = enc.encodeToString(validatedSrc.toByteArray(StandardCharsets.UTF_8)),
        outputRelPathB64 = enc.encodeToString(cleanOutRel.toByteArray(StandardCharsets.UTF_8)),
        proxyRelPathB64 = cleanProxyRel?.let { enc.encodeToString(it.toByteArray(StandardCharsets.UTF_8)) },
        fps = fps,
        makeProxy = makeProxy && cleanProxyRel != null,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 360,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        if (exec.exitCode != 0) {
            error("Proses stabilize_clip keluar dengan exit ${exec.exitCode}: ${extractScriptErrorSummary(exec.output)}")
        }
        parseStabilizeClipOutput(exec.output).getOrThrow()
    }
}
