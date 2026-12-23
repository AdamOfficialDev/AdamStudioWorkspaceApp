package com.adamstudio.workspace.data.remote

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

private const val MASK_START_MARKER = "__ADAM_MASK_START__"
private const val MASK_END_MARKER = "__ADAM_MASK_END__"

private const val SELFIE_SEGMENTER_MODEL_URL =
    "https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_segmenter/float16/latest/selfie_segmenter.tflite"

data class DaytonaSubjectIsolateResult(
    val remotePath: String,
    val outputRelPath: String,
    val proxyRelPath: String?,
    val backend: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val frameCount: Int,
    val durationSec: Double,
    val outputSizeBytes: Long,
)

fun sanitizeMaskOutputName(rawName: String): String {
    val cleaned = rawName.trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        .trim('.')
    val base = cleaned.substringBeforeLast('.', cleaned)
        .take(64)
        .ifBlank { "clip_fg_mask" }
    return "${base}.webm"
}

fun buildSubjectIsolateScript(
    remotePathB64: String,
    outputRelPathB64: String,
    proxyRelPathB64: String?,
    startSec: Double? = null,
    endSec: Double? = null,
    fps: Int = 30,
    maxWidth: Int = 1080,
    threshold: Double = 0.5,
    makeProxy: Boolean = true,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanOutB64 = outputRelPathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanProxyB64 = proxyRelPathB64?.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }.orEmpty()
    val safeFps = fps.coerceIn(15, 60)
    val safeMaxW = maxWidth.coerceIn(320, 1920)
    val safeThr = threshold.coerceIn(0.15, 0.85)
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()
    val makeProxyPy = if (makeProxy && cleanProxyB64.isNotBlank()) "True" else "False"

    return """
set -e
if ! command -v ffmpeg >/dev/null 2>&1; then
  if command -v apt-get >/dev/null 2>&1; then
    if [ "${'$'}(id -u)" = "0" ]; then
      apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg >/dev/null 2>&1 || true
    elif command -v sudo >/dev/null 2>&1; then
      sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg >/dev/null 2>&1 || true
    fi
  fi
fi
if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "ERROR: ffmpeg tidak tersedia di sandbox untuk encode WebM transparan."
  exit 1
fi
${buildEnsureVisionVenvSnippet(listOf("mediapipe", "opencv-python-headless", "numpy"), "import mediapipe, cv2, numpy", failIfMissing = true)}
"${'$'}VISION_PY" - << 'PYEOF'
import base64
import json
import os
import subprocess
import sys
import urllib.request
import cv2
import numpy as np
import mediapipe as mp

src_path = base64.b64decode('$cleanSrcB64').decode('utf-8')
out_rel = base64.b64decode('$cleanOutB64').decode('utf-8')
proxy_b64 = '$cleanProxyB64'
proxy_rel = base64.b64decode(proxy_b64).decode('utf-8') if proxy_b64 else ''
start_s = float('$startStr') if '$startStr' else None
end_s = float('$endStr') if '$endStr' else None
target_fps = $safeFps
max_w = $safeMaxW
thr = $safeThr
make_proxy = $makeProxyPy
model_url = '$SELFIE_SEGMENTER_MODEL_URL'

if not os.path.isfile(src_path):
    print(f'ERROR: File video tidak ditemukan: {src_path}')
    sys.exit(1)

project_root = os.getcwd()
out_abs = os.path.normpath(os.path.join(project_root, out_rel))
if not out_abs.startswith(os.path.normpath(project_root) + os.sep):
    print(f'ERROR: Path output tidak valid: {out_rel}')
    sys.exit(1)
os.makedirs(os.path.dirname(out_abs), exist_ok=True)
proxy_abs = ''
if make_proxy and proxy_rel:
    proxy_abs = os.path.normpath(os.path.join(project_root, proxy_rel))
    if not proxy_abs.startswith(os.path.normpath(project_root) + os.sep):
        proxy_abs = ''
    else:
        os.makedirs(os.path.dirname(proxy_abs), exist_ok=True)

model_dir = os.path.expanduser('~/.adam-cache/models')
os.makedirs(model_dir, exist_ok=True)
model_path = os.path.join(model_dir, 'selfie_segmenter.tflite')

backend = ''
tasks_seg = None
legacy_seg = None
try:
    if not os.path.isfile(model_path) or os.path.getsize(model_path) < 10_000:
        req = urllib.request.Request(model_url, headers={'User-Agent': 'AdamStudio/1.0'})
        with urllib.request.urlopen(req, timeout=30) as resp, open(model_path + '.tmp', 'wb') as f:
            f.write(resp.read())
        os.replace(model_path + '.tmp', model_path)
    from mediapipe.tasks import python as mp_python
    from mediapipe.tasks.python import vision as mp_vision
    opts = mp_vision.ImageSegmenterOptions(
        base_options=mp_python.BaseOptions(model_asset_path=model_path),
        running_mode=mp_vision.RunningMode.IMAGE,
        output_confidence_masks=True,
    )
    tasks_seg = mp_vision.ImageSegmenter.create_from_options(opts)
    backend = 'mediapipe-tasks-selfie-segmenter'
except Exception as tasks_err:
    if hasattr(mp, 'solutions') and hasattr(mp.solutions, 'selfie_segmentation'):
        legacy_seg = mp.solutions.selfie_segmentation.SelfieSegmentation(model_selection=0)
        backend = 'mediapipe-solutions-selfie-legacy'
    else:
        print(f'ERROR: MediaPipe Selfie Segmenter gagal diinisialisasi: {tasks_err}')
        sys.exit(1)

cap = cv2.VideoCapture(src_path)
if not cap.isOpened():
    print(f'ERROR: OpenCV gagal membuka video: {src_path}')
    sys.exit(1)

src_fps = float(cap.get(cv2.CAP_PROP_FPS) or target_fps)
if src_fps <= 1.0 or src_fps > 240.0:
    src_fps = float(target_fps)
orig_w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH) or 0)
orig_h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT) or 0)
if orig_w <= 0 or orig_h <= 0:
    cap.release()
    print('ERROR: Dimensi video tidak valid.')
    sys.exit(1)

def even(n):
    v = int(round(n))
    return max(2, v if v % 2 == 0 else v - 1)

if orig_w > max_w:
    scale = float(max_w) / float(orig_w)
    out_w = even(orig_w * scale)
    out_h = even(orig_h * scale)
else:
    out_w = even(orig_w)
    out_h = even(orig_h)

start_frame = int(round(start_s * src_fps)) if (start_s is not None and start_s > 0.0) else 0
end_frame = int(round(end_s * src_fps)) if (end_s is not None and end_s > 0.0) else None
if start_frame > 0:
    cap.set(cv2.CAP_PROP_POS_FRAMES, start_frame)

ff_cmd = [
    'ffmpeg', '-y', '-v', 'error',
    '-f', 'rawvideo', '-pix_fmt', 'rgba',
    '-s', f'{out_w}x{out_h}', '-r', str(target_fps),
    '-i', '-',
    '-c:v', 'libvpx-vp9', '-pix_fmt', 'yuva420p',
    '-auto-alt-ref', '0',
    '-deadline', 'realtime', '-cpu-used', '4',
    '-crf', '30', '-b:v', '0',
    '-an',
    out_abs,
]
proc = subprocess.Popen(ff_cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
prev_alpha = None
thr_low = max(0.05, thr - 0.14)
thr_high = min(0.95, thr + 0.14)
written = 0
src_idx = start_frame
next_out_time = (start_s or 0.0)
dt = 1.0 / float(target_fps)

try:
    while True:
        if end_frame is not None and src_idx >= end_frame:
            break
        ok, bgr = cap.read()
        if not ok or bgr is None:
            break
        cur_time = src_idx / src_fps
        src_idx += 1
        if cur_time + (0.5 / src_fps) < next_out_time:
            continue
        if out_w != orig_w or out_h != orig_h:
            bgr = cv2.resize(bgr, (out_w, out_h), interpolation=cv2.INTER_AREA)
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        if tasks_seg is not None:
            mp_img = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
            res = tasks_seg.segment(mp_img)
            if res.confidence_masks:
                cm = res.confidence_masks[0].numpy_view()
                if cm.ndim == 3:
                    cm = cm[:, :, -1]
                mask = np.asarray(cm, dtype=np.float32)
            else:
                mask = np.zeros((out_h, out_w), dtype=np.float32)
        else:
            res = legacy_seg.process(rgb)
            mask = np.asarray(res.segmentation_mask if res.segmentation_mask is not None else np.zeros((out_h, out_w)), dtype=np.float32)

        if mask.shape[0] != out_h or mask.shape[1] != out_w:
            mask = cv2.resize(mask, (out_w, out_h), interpolation=cv2.INTER_LINEAR)
        # Soft feathering + mild temporal EMA reduces hairline flicker across frames
        mask = np.clip((mask - thr_low) / max(0.05, thr_high - thr_low), 0.0, 1.0)
        mask = cv2.GaussianBlur(mask, (5, 5), 0)
        if prev_alpha is not None:
            mask = 0.72 * mask + 0.28 * prev_alpha
        prev_alpha = mask
        alpha_u8 = np.clip(mask * 255.0, 0, 255).astype(np.uint8)
        rgba = np.dstack([rgb, alpha_u8])
        proc.stdin.write(rgba.tobytes())
        written += 1
        next_out_time += dt
finally:
    cap.release()
    if proc.stdin:
        proc.stdin.close()
    stderr_out = proc.stderr.read().decode('utf-8', errors='replace') if proc.stderr else ''
    rc = proc.wait()
    if tasks_seg is not None:
        tasks_seg.close()
    if legacy_seg is not None:
        legacy_seg.close()

if rc != 0 or written == 0 or not os.path.isfile(out_abs):
    print(f'ERROR: isolate_subject gagal (rc={rc}, frames={written}): {stderr_out.strip()}')
    sys.exit(1)

final_proxy_rel = ''
if make_proxy and proxy_abs:
    pcmd = [
        'ffmpeg', '-y', '-v', 'error', '-i', out_abs,
        '-vf', "scale='trunc(min(480,iw)/2)*2':-2,format=yuva420p",
        '-c:v', 'libvpx-vp9', '-pix_fmt', 'yuva420p',
        '-auto-alt-ref', '0',
        '-deadline', 'realtime', '-cpu-used', '5',
        '-crf', '34', '-b:v', '0',
        '-an',
        proxy_abs,
    ]
    prun = subprocess.run(pcmd, capture_output=True, text=True)
    if prun.returncode == 0 and os.path.isfile(proxy_abs):
        final_proxy_rel = proxy_rel

payload = {
    'remotePath': src_path,
    'outputRelPath': out_rel,
    'proxyRelPath': final_proxy_rel,
    'backend': backend,
    'width': out_w,
    'height': out_h,
    'fps': target_fps,
    'frameCount': written,
    'durationSec': round(written / float(target_fps), 3),
    'outputSizeBytes': os.path.getsize(out_abs),
}
print('$MASK_START_MARKER')
print(json.dumps(payload))
print('$MASK_END_MARKER')
PYEOF
""".trimIndent()
}

fun parseSubjectIsolateOutput(output: String): Result<DaytonaSubjectIsolateResult> {
    val startIdx = output.indexOf(MASK_START_MARKER)
    val endIdx = output.indexOf(MASK_END_MARKER, startIdx + MASK_START_MARKER.length)
    if (startIdx < 0 || endIdx < 0) {
        val errLine = output.lineSequence()
            .firstOrNull { it.trim().startsWith("ERROR:") }
            ?.trim()
            ?: output.trim().takeLast(300).ifBlank { "Output isolate_subject kosong." }
        return Result.failure(IllegalStateException(errLine))
    }
    val jsonStr = output.substring(startIdx + MASK_START_MARKER.length, endIdx).trim()
    return runCatching {
        val obj = JSONObject(jsonStr)
        DaytonaSubjectIsolateResult(
            remotePath = obj.optString("remotePath", ""),
            outputRelPath = obj.optString("outputRelPath", ""),
            proxyRelPath = obj.optString("proxyRelPath", "").ifBlank { null },
            backend = obj.optString("backend", "mediapipe-tasks-selfie-segmenter"),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            fps = obj.optInt("fps", 30),
            frameCount = obj.optInt("frameCount", 0),
            durationSec = obj.optDouble("durationSec", 0.0),
            outputSizeBytes = obj.optLong("outputSizeBytes", 0L),
        )
    }
}

suspend fun DaytonaClient.isolateSubjectInSandbox(
    sandboxId: String,
    remotePath: String,
    outputRelPath: String,
    proxyRelPath: String? = null,
    startSec: Double? = null,
    endSec: Double? = null,
    fps: Int = 30,
    maxWidth: Int = 1080,
    threshold: Double = 0.5,
    makeProxy: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaSubjectIsolateResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val enc = Base64.getEncoder()
    val script = buildSubjectIsolateScript(
        remotePathB64 = enc.encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        outputRelPathB64 = enc.encodeToString(outputRelPath.toByteArray(StandardCharsets.UTF_8)),
        proxyRelPathB64 = proxyRelPath?.let { enc.encodeToString(it.toByteArray(StandardCharsets.UTF_8)) },
        startSec = startSec,
        endSec = endSec,
        fps = fps,
        maxWidth = maxWidth,
        threshold = threshold,
        makeProxy = makeProxy,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 420,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        parseSubjectIsolateOutput(exec.output).getOrThrow()
    }
}
