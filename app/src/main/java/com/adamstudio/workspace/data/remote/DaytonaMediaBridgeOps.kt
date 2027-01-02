package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

const val DAYTONA_RAW_MEDIA_MAX_BYTES: Long = 200_000_000L
const val DAYTONA_RAW_MEDIA_DIR_NAME: String = ".adam-media"

private const val UPLOAD_CHUNK_BYTES: Long = 512L * 1024L
private const val UPLOAD_FLUSH_INTERVAL_BYTES: Long = 2L * 1024L * 1024L
private const val PROGRESS_THROTTLE_MS: Long = 250L

private val ALLOWED_MEDIA_EXTENSIONS: Set<String> = setOf(
    "mp4", "mov", "webm", "mkv", "m4v", "avi", "mpeg", "mpg", "3gp",
    "mp3", "wav", "m4a", "ogg", "aac",
)

val ALLOWED_WHISPER_MODELS: Set<String> = setOf("tiny", "base", "small", "medium", "large-v3-turbo")

const val WHISPER_LOW_CONFIDENCE_THRESHOLD: Double = 0.65
const val SPEECH_CLIP_MP3_MAX_BYTES: Long = 6_000_000L

private const val PROBE_START_MARKER = "__ADAM_PROBE_START__"
private const val PROBE_END_MARKER = "__ADAM_PROBE_END__"
private const val WHISPER_START_MARKER = "__ADAM_WHISPER_START__"
private const val WHISPER_END_MARKER = "__ADAM_WHISPER_END__"
private const val CLIP_START_MARKER = "__ADAM_CLIP_START__"
private const val CLIP_END_MARKER = "__ADAM_CLIP_END__"
private const val MEDIA_LIST_START_MARKER = "__ADAM_MEDIA_LIST_START__"
private const val MEDIA_LIST_END_MARKER = "__ADAM_MEDIA_LIST_END__"
private const val AUDIO_B64_START_MARKER = "__ADAM_AUDIO_B64_START__"
private const val AUDIO_B64_END_MARKER = "__ADAM_AUDIO_B64_END__"

data class DaytonaMediaUploadResult(
    val remotePath: String,
    val bytesUploaded: Long,
    val reusedCache: Boolean = false,
    val toolboxBaseUrl: String? = null,
)

data class SilenceInterval(
    val startSec: Double,
    val endSec: Double,
    val durationSec: Double,
)

data class DaytonaVideoProbeResult(
    val remotePath: String,
    val sizeBytes: Long,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val videoCodec: String,
    val audioCodec: String?,
    val hasAudio: Boolean,
    val avgFps: Double,
    val rFps: Double,
    val isVfr: Boolean,
    val silences: List<SilenceInterval>,
)

data class WhisperWord(
    val text: String,
    val startSec: Double,
    val endSec: Double,
    val confidence: Double = 1.0,
)

data class DaytonaWhisperResult(
    val model: String,
    val language: String,
    val durationSec: Double,
    val text: String,
    val words: List<WhisperWord>,
    val captionsCount: Int,
    val languageProbability: Double = 1.0,
    val avgConfidence: Double = 1.0,
    val lowConfidenceCount: Int = 0,
    val usedVadFallback: Boolean = false,
    val audioPreprocessed: Boolean = false,
)

data class ClipSegmentSpec(
    val startSec: Double,
    val endSec: Double,
)

data class DaytonaClipCutResult(
    val outputRelPath: String,
    val outputSizeBytes: Long,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val fps: Double,
    val hasAudio: Boolean,
    val proxyRelPath: String? = null,
    val proxySizeBytes: Long? = null,
    val colorGradeBaked: Boolean = false,
    val lutApplied: Boolean = false,
)

data class VmMediaEntry(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val modifiedEpochSec: Long,
    val scope: String,
)

internal fun round3(value: Double): Double = (value * 1000.0).roundToLong() / 1000.0

internal fun fmtDouble(value: Double, decimals: Int = 3): String =
    String.format(Locale.US, "%.${decimals}f", value)

fun sanitizeRawMediaFileName(
    raw: String?,
    attachmentId: String,
    defaultExt: String = "mp4",
): String {
    val cleanDefaultExt = defaultExt.lowercase(Locale.US)
        .filter { it in 'a'..'z' || it in '0'..'9' }
        .takeIf { it in ALLOWED_MEDIA_EXTENSIONS } ?: "mp4"
    val base = raw.orEmpty()
        .replace('\\', '/')
        .substringAfterLast('/')
        .trim()
    val dotIdx = base.lastIndexOf('.')
    val rawStem = if (dotIdx > 0) base.substring(0, dotIdx) else base
    val rawExt = if (dotIdx > 0 && dotIdx < base.length - 1) base.substring(dotIdx + 1) else ""
    val ext = rawExt.lowercase(Locale.US)
        .filter { it in 'a'..'z' || it in '0'..'9' }
        .takeIf { it in ALLOWED_MEDIA_EXTENSIONS } ?: cleanDefaultExt
    val stem = rawStem
        .replace(Regex("[^A-Za-z0-9_-]+"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '-')
        .take(40)
        .ifBlank { "video" }
    val idTag = attachmentId
        .filter { it.isLetterOrDigit() }
        .lowercase(Locale.US)
        .takeLast(10)
        .ifBlank { Integer.toHexString(abs(attachmentId.hashCode())).take(8) }
    return "${stem}_${idTag}.$ext"
}

fun sanitizeClipOutputName(
    raw: String?,
    defaultBase: String = "clip_01",
): String {
    val base = raw.orEmpty()
        .replace('\\', '/')
        .substringAfterLast('/')
        .trim()
    val withoutExt = if (base.lowercase(Locale.US).endsWith(".mp4")) {
        base.dropLast(4)
    } else {
        base
    }
    val stem = withoutExt
        .replace(Regex("[^A-Za-z0-9_-]+"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '-')
        .take(48)
        .ifBlank {
            defaultBase.replace(Regex("[^A-Za-z0-9_-]+"), "_").ifBlank { "clip_01" }
        }
    return "$stem.mp4"
}

fun inferMediaExtensionFromMime(mimeType: String?): String = when (mimeType?.lowercase(Locale.US)?.substringBefore(';')?.trim()) {
    "video/quicktime" -> "mov"
    "video/webm" -> "webm"
    "video/x-matroska" -> "mkv"
    "video/x-m4v" -> "m4v"
    "video/x-msvideo" -> "avi"
    "video/mpeg" -> "mpeg"
    "video/3gpp" -> "3gp"
    "audio/mpeg" -> "mp3"
    "audio/wav", "audio/x-wav" -> "wav"
    "audio/mp4", "audio/x-m4a" -> "m4a"
    "audio/ogg" -> "ogg"
    else -> "mp4"
}

fun validateRemoteMediaPath(rawPath: String, homeDir: String): Result<String> {
    val home = homeDir.trim().replace('\\', '/').trimEnd('/')
    if (!home.startsWith("/") || home.length < 2 || home.contains('\u0000') ||
        home.any { it.code < 0x20 || it.code == 0x7F }
    ) {
        return Result.failure(IllegalArgumentException("Direktori home sandbox tidak valid."))
    }
    val homeSegs = home.split('/').filter { it.isNotEmpty() }
    if (homeSegs.any { it == ".." || it == "." }) {
        return Result.failure(IllegalArgumentException("Direktori home sandbox mengandung traversal."))
    }

    val trimmed = rawPath.trim()
    if (trimmed.isBlank()) {
        return Result.failure(IllegalArgumentException("Path media remote tidak boleh kosong."))
    }
    if (trimmed.contains('\u0000') || trimmed.any { it.code < 0x20 || it.code == 0x7F }) {
        return Result.failure(IllegalArgumentException("Path media remote mengandung karakter kontrol tidak valid."))
    }
    if (trimmed.contains('\\')) {
        return Result.failure(IllegalArgumentException("Path media remote tidak boleh mengandung backslash."))
    }

    val expanded = when {
        trimmed.startsWith("~/") -> "$home/${trimmed.removePrefix("~/")}"
        trimmed.startsWith("/") -> trimmed
        trimmed.startsWith("$DAYTONA_RAW_MEDIA_DIR_NAME/") -> "$home/$trimmed"
        trimmed.startsWith("public/") -> "$home/adam-app/$trimmed"
        else -> return Result.failure(
            IllegalArgumentException("Path media relatif harus diawali '$DAYTONA_RAW_MEDIA_DIR_NAME/' atau 'public/'."),
        )
    }

    val rawSegments = expanded.split('/').filter { it.isNotEmpty() }
    if (rawSegments.any { it == ".." || it == "." }) {
        return Result.failure(IllegalArgumentException("Path media remote mengandung path traversal ('..')."))
    }
    val normalized = "/" + rawSegments.joinToString("/")
    val allowedRawPrefix = "$home/$DAYTONA_RAW_MEDIA_DIR_NAME/"
    val allowedPublicPrefix = "$home/adam-app/public/"
    val isAllowed = (normalized.startsWith(allowedRawPrefix) && normalized.length > allowedRawPrefix.length) ||
        (normalized.startsWith(allowedPublicPrefix) && normalized.length > allowedPublicPrefix.length)
    if (!isAllowed) {
        return Result.failure(
            IllegalArgumentException("Path media harus berada di dalam $allowedRawPrefix atau $allowedPublicPrefix."),
        )
    }
    return Result.success(normalized)
}

fun computeNonSilentSegments(
    durationSec: Double,
    silences: List<SilenceInterval>,
    startSec: Double = 0.0,
    endSec: Double? = null,
    paddingSec: Double = 0.08,
    minSegmentSec: Double = 0.15,
): List<ClipSegmentSpec> {
    if (!durationSec.isFinite() || durationSec <= 0.0) return emptyList()
    val winStart = startSec.coerceIn(0.0, durationSec)
    val winEnd = (endSec ?: durationSec).coerceIn(winStart, durationSec)
    if (winEnd - winStart < 0.05) return emptyList()
    val pad = paddingSec.coerceAtLeast(0.0)
    val minSeg = minSegmentSec.coerceAtLeast(0.05)

    val rawCuts = ArrayList<Pair<Double, Double>>(silences.size)
    for (sil in silences) {
        if (!sil.startSec.isFinite() || !sil.endSec.isFinite()) continue
        if (sil.endSec <= winStart || sil.startSec >= winEnd) continue
        val cutStart = max(winStart, sil.startSec + pad)
        val cutEnd = min(winEnd, sil.endSec - pad)
        if (cutEnd - cutStart >= 0.04) {
            rawCuts.add(cutStart to cutEnd)
        }
    }
    if (rawCuts.isEmpty()) {
        return listOf(ClipSegmentSpec(round3(winStart), round3(winEnd)))
    }
    rawCuts.sortBy { it.first }
    val mergedCuts = ArrayList<Pair<Double, Double>>(rawCuts.size)
    for ((cs, ce) in rawCuts) {
        if (mergedCuts.isEmpty()) {
            mergedCuts.add(cs to ce)
        } else {
            val last = mergedCuts.last()
            if (cs <= last.second + 0.02) {
                mergedCuts[mergedCuts.lastIndex] = last.first to max(last.second, ce)
            } else {
                mergedCuts.add(cs to ce)
            }
        }
    }

    val kept = ArrayList<ClipSegmentSpec>(mergedCuts.size + 1)
    var cursor = winStart
    for ((cs, ce) in mergedCuts) {
        if (cs - cursor >= minSeg) {
            kept.add(ClipSegmentSpec(round3(cursor), round3(cs)))
        }
        cursor = max(cursor, ce)
    }
    if (winEnd - cursor >= minSeg) {
        kept.add(ClipSegmentSpec(round3(cursor), round3(winEnd)))
    }

    if (kept.isEmpty()) {
        return listOf(ClipSegmentSpec(round3(winStart), round3(winEnd)))
    }
    return kept
}

fun buildEnsureFfmpegSnippet(requirePython: Boolean = true): String {
    val pyPkg = if (requirePython) " python3" else ""
    val pyCheck = if (requirePython) {
        """
if ! command -v python3 >/dev/null 2>&1; then _NEED_PKGS=1; fi"""
    } else {
        ""
    }
    val pyVerify = if (requirePython) {
        """
if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 tidak tersedia di sandbox."
  exit 1
fi"""
    } else {
        ""
    }
    return """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
_NEED_PKGS=0
if ! command -v ffmpeg >/dev/null 2>&1; then _NEED_PKGS=1; fi
if ! command -v ffprobe >/dev/null 2>&1; then _NEED_PKGS=1; fi$pyCheck
if [ "${'$'}_NEED_PKGS" = "1" ] && command -v apt-get >/dev/null 2>&1; then
  if [ "${'$'}(id -u)" = "0" ]; then
    apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg$pyPkg >/dev/null 2>&1 || true
  elif command -v sudo >/dev/null 2>&1; then
    sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq ffmpeg$pyPkg >/dev/null 2>&1 || true
  fi
fi
if ! command -v ffmpeg >/dev/null 2>&1 || ! command -v ffprobe >/dev/null 2>&1; then
  echo "ERROR: ffmpeg/ffprobe tidak tersedia dan gagal dipasang otomatis di sandbox."
  exit 1
fi$pyVerify
""".trimIndent()
}

fun buildVideoProbeAndSilenceScript(
    remotePathB64: String,
    noiseDb: Double = -32.0,
    minSilenceSec: Double = 0.35,
): String {
    val cleanB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val clampedNoise = noiseDb.coerceIn(-60.0, -10.0)
    val clampedMinSil = minSilenceSec.coerceIn(0.08, 5.0)
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_PATH_B64='$cleanB64'
export ADAM_NOISE_DB='${fmtDouble(clampedNoise, 1)}'
export ADAM_MIN_SIL='${fmtDouble(clampedMinSil, 3)}'
python3 - <<'PYEOF'
import base64, json, os, re, subprocess, sys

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

path = base64.b64decode(os.environ['ADAM_PATH_B64']).decode('utf-8')
noise_db = os.environ['ADAM_NOISE_DB']
min_sil = os.environ['ADAM_MIN_SIL']

if not os.path.isfile(path):
    print(f'ERROR: File video tidak ditemukan: {path}')
    sys.exit(1)

size_bytes = os.path.getsize(path)
probe_cmd = ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', path]
probe = subprocess.run(probe_cmd, capture_output=True, text=True)
if probe.returncode != 0:
    print(f'ERROR: ffprobe gagal: {probe.stderr.strip()}')
    sys.exit(1)

data = json.loads(probe.stdout or '{}')
fmt = data.get('format') or {}
streams = data.get('streams') or []
v_stream = next((s for s in streams if s.get('codec_type') == 'video'), None)
a_stream = next((s for s in streams if s.get('codec_type') == 'audio'), None)

duration = 0.0
try:
    duration = float(fmt.get('duration') or (v_stream or {}).get('duration') or (a_stream or {}).get('duration') or 0.0)
except Exception:
    duration = 0.0

width = int((v_stream or {}).get('width') or 0)
height = int((v_stream or {}).get('height') or 0)
rotation = 0
if v_stream:
    tags = v_stream.get('tags') or {}
    if 'rotate' in tags:
        try:
            rotation = int(float(tags['rotate']))
        except Exception:
            rotation = 0
    if rotation == 0:
        for sd in (v_stream.get('side_data_list') or []):
            if 'rotation' in sd:
                try:
                    rotation = int(float(sd['rotation']))
                    break
                except Exception:
                    pass

avg_fps = round(parse_rate((v_stream or {}).get('avg_frame_rate')), 3)
r_fps = round(parse_rate((v_stream or {}).get('r_frame_rate')), 3)
is_vfr = bool(avg_fps > 0.0 and r_fps > 0.0 and (abs(r_fps - avg_fps) > 0.5 or r_fps > 120.0))
v_codec = str((v_stream or {}).get('codec_name') or '')
a_codec = str(a_stream.get('codec_name') or '') if a_stream else ''
has_audio = a_stream is not None

silences = []
if has_audio:
    sil_cmd = [
        'ffmpeg', '-hide_banner', '-nostats', '-i', path,
        '-af', f'silencedetect=noise={noise_db}dB:d={min_sil}',
        '-f', 'null', '-',
    ]
    sil_proc = subprocess.run(sil_cmd, capture_output=True, text=True)
    cur_start = None
    re_start = re.compile(r'silence_start:\s*([-0-9.]+)')
    re_end = re.compile(r'silence_end:\s*([-0-9.]+)(?:\s*\|\s*silence_duration:\s*([-0-9.]+))?')
    for line in (sil_proc.stderr or '').splitlines():
        ms = re_start.search(line)
        if ms:
            try:
                cur_start = max(0.0, float(ms.group(1)))
            except Exception:
                cur_start = None
            continue
        me = re_end.search(line)
        if me:
            try:
                end_v = float(me.group(1))
                dur_v = float(me.group(2)) if me.group(2) else (end_v - cur_start if cur_start is not None else 0.0)
                st_v = cur_start if cur_start is not None else max(0.0, end_v - dur_v)
                if end_v > st_v:
                    silences.append({
                        'startSec': round(st_v, 3),
                        'endSec': round(end_v, 3),
                        'durationSec': round(max(0.0, dur_v), 3),
                    })
            except Exception:
                pass
            cur_start = None
    if cur_start is not None and duration > cur_start:
        silences.append({
            'startSec': round(cur_start, 3),
            'endSec': round(duration, 3),
            'durationSec': round(duration - cur_start, 3),
        })

out = {
    'remotePath': path,
    'sizeBytes': size_bytes,
    'durationSec': round(duration, 3),
    'width': width,
    'height': height,
    'rotation': rotation,
    'videoCodec': v_codec,
    'audioCodec': a_codec if has_audio else None,
    'hasAudio': has_audio,
    'avgFps': avg_fps,
    'rFps': r_fps,
    'isVfr': is_vfr,
    'silences': silences,
}
print('$PROBE_START_MARKER')
print(json.dumps(out, ensure_ascii=False))
print('$PROBE_END_MARKER')
PYEOF
""".trimIndent()
}

fun buildWhisperTranscribeScript(
    remotePathB64: String,
    modelName: String = "small",
    language: String? = null,
    startSec: Double? = null,
    endSec: Double? = null,
    initialPrompt: String? = null,
): String {
    val cleanB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val safeModel = modelName.trim().lowercase(Locale.US).takeIf { it in ALLOWED_WHISPER_MODELS } ?: "small"
    val safeLang = language.orEmpty().trim().lowercase(Locale.US).filter { it in 'a'..'z' }.take(8)
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { fmtDouble(it, 3) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { fmtDouble(it, 3) }.orEmpty()
    val promptB64 = initialPrompt.orEmpty().trim().take(600)
        .takeIf { it.isNotEmpty() }
        ?.let { Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8)) }
        .orEmpty()
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
VENV_DIR="${'$'}HOME/.adam-whisper-venv"
PY_BIN=""
_PIP_LOG=""
if [ -x "${'$'}VENV_DIR/bin/python" ] && "${'$'}VENV_DIR/bin/python" -c "import faster_whisper" >/dev/null 2>&1; then
  PY_BIN="${'$'}VENV_DIR/bin/python"
elif python3 -c "import faster_whisper" >/dev/null 2>&1; then
  PY_BIN="python3"
else
  if [ ! -x "${'$'}VENV_DIR/bin/python" ]; then
    if ! python3 -m venv "${'$'}VENV_DIR" >/dev/null 2>&1; then
      if command -v apt-get >/dev/null 2>&1; then
        if [ "${'$'}(id -u)" = "0" ]; then
          apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-venv python3-pip >/dev/null 2>&1 || true
        elif command -v sudo >/dev/null 2>&1; then
          sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-venv python3-pip >/dev/null 2>&1 || true
        fi
        python3 -m venv "${'$'}VENV_DIR" >/dev/null 2>&1 || true
      fi
    fi
  fi
  _PIP_LOG="${'$'}(mktemp /tmp/adam-whisper-pip-XXXXXX.log 2>/dev/null || echo /tmp/adam-whisper-pip-$$.log)"
  : > "${'$'}_PIP_LOG"
  if [ -x "${'$'}VENV_DIR/bin/pip" ]; then
    echo "Installing faster-whisper into sandbox venv..."
    ("${'$'}VENV_DIR/bin/pip" install --quiet --no-cache-dir "faster-whisper" "av<14" >>"${'$'}_PIP_LOG" 2>&1 \
      || "${'$'}VENV_DIR/bin/pip" install --quiet --no-cache-dir faster-whisper >>"${'$'}_PIP_LOG" 2>&1) || true
    if "${'$'}VENV_DIR/bin/python" -c "import faster_whisper" >/dev/null 2>&1; then
      PY_BIN="${'$'}VENV_DIR/bin/python"
    fi
  fi
  if [ -z "${'$'}PY_BIN" ]; then
    echo "Installing faster-whisper via user pip fallback..."
    (python3 -m pip install --user --break-system-packages --quiet --no-cache-dir "faster-whisper" "av<14" >>"${'$'}_PIP_LOG" 2>&1 \
      || python3 -m pip install --user --break-system-packages --quiet --no-cache-dir faster-whisper >>"${'$'}_PIP_LOG" 2>&1 \
      || python3 -m pip install --user --quiet --no-cache-dir "faster-whisper" "av<14" >>"${'$'}_PIP_LOG" 2>&1 \
      || python3 -m pip install --user --quiet --no-cache-dir faster-whisper >>"${'$'}_PIP_LOG" 2>&1) || true
    if python3 -c "import faster_whisper" >/dev/null 2>&1; then
      PY_BIN="python3"
    fi
  fi
fi
if [ -z "${'$'}PY_BIN" ]; then
  echo "ERROR: faster-whisper gagal dipasang di sandbox."
  if [ -n "${'$'}_PIP_LOG" ] && [ -s "${'$'}_PIP_LOG" ]; then
    tail -n 25 "${'$'}_PIP_LOG"
  fi
  rm -f "${'$'}_PIP_LOG" 2>/dev/null || true
  exit 1
fi
rm -f "${'$'}_PIP_LOG" 2>/dev/null || true
export ADAM_PATH_B64='$cleanB64'
export ADAM_WHISPER_MODEL='$safeModel'
export ADAM_WHISPER_LANG='$safeLang'
export ADAM_START_SEC='$startStr'
export ADAM_END_SEC='$endStr'
export ADAM_INITIAL_PROMPT_B64='$promptB64'
"${'$'}PY_BIN" - <<'PYEOF'
import base64, json, os, subprocess, sys, tempfile
from faster_whisper import WhisperModel

path = base64.b64decode(os.environ['ADAM_PATH_B64']).decode('utf-8')
model_name = os.environ['ADAM_WHISPER_MODEL'] or 'small'
lang = os.environ['ADAM_WHISPER_LANG'] or None
start_raw = os.environ['ADAM_START_SEC'].strip()
end_raw = os.environ['ADAM_END_SEC'].strip()
prompt_b64 = os.environ.get('ADAM_INITIAL_PROMPT_B64', '').strip()
prompt_text = base64.b64decode(prompt_b64).decode('utf-8').strip() if prompt_b64 else None
if not prompt_text and lang == 'id':
    prompt_text = 'Transkrip percakapan bahasa Indonesia yang akurat, lengkap dengan tanda baca dan istilah Inggris bila diucapkan.'

offset = float(start_raw) if start_raw else 0.0
end_val = float(end_raw) if end_raw else None

if not os.path.isfile(path):
    print(f'ERROR: File video tidak ditemukan: {path}')
    sys.exit(1)

if end_val is not None and end_val <= offset:
    print('ERROR: endSec harus lebih besar dari startSec.')
    sys.exit(1)

fd, wav_path = tempfile.mkstemp(prefix='adam_whisper_', suffix='.wav')
os.close(fd)
audio_preprocessed = False
try:
    base_cmd = ['ffmpeg', '-y', '-v', 'error', '-i', path]
    if offset > 0.0:
        base_cmd += ['-ss', f'{offset:.3f}']
    if end_val is not None:
        base_cmd += ['-to', f'{end_val:.3f}']
    filtered_cmd = base_cmd + [
        '-vn', '-af', 'highpass=f=80,lowpass=f=7600,dynaudnorm=f=150:g=15,aresample=async=1:first_pts=0',
        '-ac', '1', '-ar', '16000', '-c:a', 'pcm_s16le', wav_path,
    ]
    ext = subprocess.run(filtered_cmd, capture_output=True, text=True)
    if ext.returncode == 0 and os.path.isfile(wav_path) and os.path.getsize(wav_path) >= 100:
        audio_preprocessed = True
    else:
        raw_cmd = base_cmd + ['-vn', '-af', 'aresample=async=1:first_pts=0', '-ac', '1', '-ar', '16000', '-c:a', 'pcm_s16le', wav_path]
        ext = subprocess.run(raw_cmd, capture_output=True, text=True)
        if ext.returncode != 0 or not os.path.isfile(wav_path) or os.path.getsize(wav_path) < 100:
            print(f'ERROR: Gagal mengekstrak audio 16kHz WAV: {ext.stderr.strip()}')
            sys.exit(1)

    def load_pcm_wav_input(file_path):
        try:
            import wave
            import numpy as np
            with wave.open(file_path, 'rb') as wf:
                if wf.getnchannels() == 1 and wf.getsampwidth() == 2 and wf.getframerate() == 16000:
                    pcm = wf.readframes(wf.getnframes())
                    return np.frombuffer(pcm, dtype=np.int16).astype(np.float32) / 32768.0
        except Exception:
            pass
        return file_path

    audio_input = load_pcm_wav_input(wav_path)
    model = WhisperModel(model_name, device='cpu', compute_type='int8')

    def run_pass(use_vad):
        kwargs = {
            'language': lang,
            'word_timestamps': True,
            'beam_size': 5,
            'best_of': 5,
            'temperature': [0.0, 0.2, 0.4],
            'condition_on_previous_text': False,
            'vad_filter': use_vad,
        }
        if use_vad:
            kwargs['vad_parameters'] = {
                'min_silence_duration_ms': 400,
                'speech_pad_ms': 150,
            }
        if prompt_text:
            kwargs['initial_prompt'] = prompt_text
        try:
            segs_it, info_obj = model.transcribe(audio_input, hallucination_silence_threshold=1.5, **kwargs)
        except TypeError:
            segs_it, info_obj = model.transcribe(audio_input, **kwargs)
        collected_words = []
        collected_parts = []
        for seg in segs_it:
            seg_text = (seg.text or '').strip()
            if not seg_text:
                continue
            no_speech = float(getattr(seg, 'no_speech_prob', 0.0) or 0.0)
            avg_lp = float(getattr(seg, 'avg_logprob', 0.0) or 0.0)
            if no_speech > 0.90 and avg_lp < -1.0:
                continue
            collected_parts.append(seg_text)
            seg_words = getattr(seg, 'words', None)
            if seg_words:
                for w in seg_words:
                    wt = (getattr(w, 'word', '') or '').strip()
                    if not wt:
                        continue
                    ws = max(0.0, float(w.start) + offset)
                    we = max(ws + 0.02, float(w.end) + offset)
                    prob_raw = getattr(w, 'probability', None)
                    prob = float(prob_raw) if prob_raw is not None else 1.0
                    prob = max(0.0, min(1.0, prob))
                    collected_words.append({
                        'text': wt,
                        'startSec': round(ws, 3),
                        'endSec': round(we, 3),
                        'confidence': round(prob, 3),
                    })
            else:
                ws = max(0.0, float(seg.start) + offset)
                we = max(ws + 0.05, float(seg.end) + offset)
                collected_words.append({
                    'text': seg_text,
                    'startSec': round(ws, 3),
                    'endSec': round(we, 3),
                    'confidence': 0.7,
                })
        # Pull overlapping previous endSec back to next startSec (never push next word forward).
        for idx in range(1, len(collected_words)):
            prev_w = collected_words[idx - 1]
            curr_w = collected_words[idx]
            if curr_w['startSec'] < prev_w['startSec']:
                curr_w['startSec'] = prev_w['startSec']
                curr_w['endSec'] = round(max(curr_w['startSec'] + 0.02, curr_w['endSec']), 3)
            if prev_w['endSec'] > curr_w['startSec']:
                prev_w['endSec'] = round(max(prev_w['startSec'] + 0.01, curr_w['startSec']), 3)
        return collected_words, collected_parts, info_obj

    words, full_parts, info = run_pass(True)
    used_vad_fallback = False
    if not words:
        words, full_parts, info = run_pass(False)
        used_vad_fallback = True

    avg_conf = round(sum(w['confidence'] for w in words) / len(words), 3) if words else 0.0
    low_conf = sum(1 for w in words if w['confidence'] < 0.65)
    out = {
        'model': model_name,
        'language': str(getattr(info, 'language', '') or (lang or '')),
        'languageProbability': round(float(getattr(info, 'language_probability', 1.0) or 1.0), 3),
        'durationSec': round(float(getattr(info, 'duration', 0.0) or 0.0), 3),
        'text': ' '.join(full_parts).strip(),
        'words': words,
        'captionsCount': len(words),
        'avgConfidence': avg_conf,
        'lowConfidenceCount': low_conf,
        'usedVadFallback': used_vad_fallback,
        'audioPreprocessed': audio_preprocessed,
    }
    print('$WHISPER_START_MARKER')
    print(json.dumps(out, ensure_ascii=False))
    print('$WHISPER_END_MARKER')
finally:
    if os.path.exists(wav_path):
        try:
            os.remove(wav_path)
        except Exception:
            pass
PYEOF
""".trimIndent()
}

fun buildExtractSpeechMp3B64Script(
    remotePathB64: String,
    startSec: Double? = null,
    endSec: Double? = null,
    maxBytes: Long = SPEECH_CLIP_MP3_MAX_BYTES,
): String {
    val cleanB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { fmtDouble(it, 3) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { fmtDouble(it, 3) }.orEmpty()
    val clampedMax = maxBytes.coerceIn(100_000L, 10_000_000L)
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_PATH_B64='$cleanB64'
export ADAM_START_SEC='$startStr'
export ADAM_END_SEC='$endStr'
export ADAM_MAX_MP3_BYTES='$clampedMax'
python3 - <<'PYEOF'
import base64, os, subprocess, sys, tempfile

path = base64.b64decode(os.environ['ADAM_PATH_B64']).decode('utf-8')
start_raw = os.environ['ADAM_START_SEC'].strip()
end_raw = os.environ['ADAM_END_SEC'].strip()
max_bytes = int(os.environ['ADAM_MAX_MP3_BYTES'])
offset = float(start_raw) if start_raw else 0.0
end_val = float(end_raw) if end_raw else None

if not os.path.isfile(path):
    print(f'ERROR: File video tidak ditemukan: {path}')
    sys.exit(1)

fd, mp3_path = tempfile.mkstemp(prefix='adam_proof_', suffix='.mp3')
os.close(fd)
try:
    cmd = ['ffmpeg', '-y', '-v', 'error', '-i', path]
    if offset > 0.0:
        cmd += ['-ss', f'{offset:.3f}']
    if end_val is not None:
        cmd += ['-to', f'{end_val:.3f}']
    cmd += [
        '-vn', '-af', 'highpass=f=80,lowpass=f=7600,dynaudnorm=f=150:g=15',
        '-ac', '1', '-ar', '16000', '-b:a', '48k', '-f', 'mp3', mp3_path,
    ]
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0 or not os.path.isfile(mp3_path):
        print(f'ERROR: Gagal mengekstrak MP3 audio: {res.stderr.strip()}')
        sys.exit(1)
    size = os.path.getsize(mp3_path)
    if size < 100:
        print('ERROR: File audio MP3 kosong.')
        sys.exit(1)
    if size > max_bytes:
        print(f'ERROR: Audio MP3 terlalu besar ({size} bytes > {max_bytes}).')
        sys.exit(1)
    with open(mp3_path, 'rb') as f:
        b64 = base64.b64encode(f.read()).decode('ascii')
    print('$AUDIO_B64_START_MARKER')
    print(b64)
    print('$AUDIO_B64_END_MARKER')
finally:
    if os.path.exists(mp3_path):
        try:
            os.remove(mp3_path)
        except Exception:
            pass
PYEOF
""".trimIndent()
}

fun buildClipCutNormalizeScript(
    remotePathB64: String,
    outputRelPathB64: String,
    proxyRelPathB64: String?,
    segmentsJsonB64: String,
    fps: Int = 30,
    normalizeLoudness: Boolean = true,
    targetLufs: Double = -14.0,
    makeProxy: Boolean = false,
    maxWidth: Int? = null,
    colorContrast: Double? = null,
    colorSaturate: Double? = null,
    colorBrightness: Double? = null,
    audioFx: String = "none",
    videoFilterPreset: String = "none",
    lookPreset: String = "none",
    lutPath: String? = null,
    lutPreset: String? = null,
    lutIntensity: Double = 1.0,
    voiceCleanup: Boolean = false,
    speedFactor: Double? = null,
    flipH: Boolean = false,
    flipV: Boolean = false,
    rotateDeg: Int = 0,
    vignette: Double = 0.0,
    denoiseVideo: Boolean = false,
    fadeInSec: Double = 0.0,
    fadeOutSec: Double = 0.0,
    reverse: Boolean = false,
    blurBackdropFill: Boolean = false,
    targetWidth: Int? = null,
    targetHeight: Int? = null,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanOutB64 = outputRelPathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanProxyB64 = proxyRelPathB64.orEmpty().filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val cleanSegsB64 = segmentsJsonB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val clampedFps = fps.coerceIn(15, 60)
    val clampedLufs = targetLufs.coerceIn(-24.0, -8.0)
    val clampedMaxW = maxWidth?.coerceIn(320, 3840)?.let { (it / 2) * 2 } ?: 0
    val safeTargetW = targetWidth?.coerceIn(320, 3840)?.let { (it / 2) * 2 } ?: 0
    val safeTargetH = targetHeight?.coerceIn(320, 3840)?.let { (it / 2) * 2 } ?: 0
    val safeContrast = colorContrast?.takeIf { it.isFinite() }?.coerceIn(0.5, 1.8) ?: 1.0
    val safeSaturate = colorSaturate?.takeIf { it.isFinite() }?.coerceIn(0.0, 2.2) ?: 1.0
    val safeBrightness = colorBrightness?.takeIf { it.isFinite() }?.coerceIn(0.5, 1.6) ?: 1.0
    val applyEq = kotlin.math.abs(safeContrast - 1.0) > 0.01 ||
        kotlin.math.abs(safeSaturate - 1.0) > 0.01 ||
        kotlin.math.abs(safeBrightness - 1.0) > 0.01
    val eqBrightnessDelta = (safeBrightness - 1.0).coerceIn(-0.5, 0.5)
    val eqExpr = if (applyEq) {
        "eq=contrast=${fmtDouble(safeContrast, 2)}:saturation=${fmtDouble(safeSaturate, 2)}:brightness=${fmtDouble(eqBrightnessDelta, 2)}"
    } else {
        ""
    }
    val normAudioFx = audioFx.trim().lowercase(Locale.US)
    val audioFxExpr = when (normAudioFx) {
        "radio-eq" -> "highpass=f=340,lowpass=f=3200,acompressor=threshold=-16dB:ratio=4"
        "dramatic-echo" -> "aecho=0.8:0.85:180|360:0.35|0.18"
        "podcast-warm" -> "highpass=f=85,equalizer=f=180:width_type=h:width=120:g=3,acompressor=threshold=-18dB:ratio=3"
        "megaphone" -> "highpass=f=500,lowpass=f=2800,acrusher=level_in=1:level_out=1:bits=8:mode=log:aa=1,acompressor=threshold=-20dB:ratio=6"
        "hall-reverb" -> "aecho=0.8:0.88:60|140|260|420:0.42|0.30|0.20|0.12"
        "underwater-muffled" -> "lowpass=f=480,equalizer=f=180:width_type=h:width=100:g=4"
        "telephone-old" -> "highpass=f=420,lowpass=f=2400,acompressor=threshold=-14dB:ratio=5"
        "stadium-pa" -> "highpass=f=220,lowpass=f=4800,aecho=0.85:0.88:110|240|390:0.40|0.28|0.16"
        "vinyl-lofi" -> "highpass=f=120,lowpass=f=3600,acrusher=level_in=1:level_out=1:bits=10:mode=log:aa=1,equalizer=f=240:width_type=h:width=140:g=2.5"
        "studio-broadcast" -> "highpass=f=75,equalizer=f=140:width_type=h:width=100:g=2.5,equalizer=f=3800:width_type=h:width=1000:g=2.0,acompressor=threshold=-18dB:ratio=3.5:attack=4:release=50"
        "bass-boost" -> "equalizer=f=90:width_type=h:width=80:g=6,equalizer=f=180:width_type=h:width=120:g=2.5"
        "de-mud-voice" -> "highpass=f=95,equalizer=f=320:width_type=h:width=160:g=-4,equalizer=f=3000:width_type=h:width=900:g=2.5"
        "robot-flanger" -> "flanger=delay=2:depth=4:regen=50:width=80:speed=1.8,acompressor=threshold=-16dB:ratio=4"
        "whisper-soft" -> "highpass=f=260,equalizer=f=4200:width_type=h:width=1600:g=3.5,acompressor=threshold=-24dB:ratio=2.5:attack=10:release=120"
        "deep-voice", "chipmunk" -> "" // Resolved dynamically in Python using probed stream sample_rate
        else -> ""
    }
    val audioPitchMode = when (normAudioFx) {
        "deep-voice", "chipmunk" -> normAudioFx
        else -> ""
    }
    val voiceCleanupExpr = if (voiceCleanup) {
        "afftdn=nf=-25,highpass=f=80,acompressor=threshold=-18dB:ratio=3:attack=5:release=60,treble=g=-2:f=6500"
    } else {
        ""
    }
    val videoPresetExpr = when (videoFilterPreset.trim().lowercase(Locale.US)) {
        "bw-dramatic" -> "hue=s=0,eq=contrast=1.32:brightness=-0.04"
        "sepia-vintage" -> "colorchannelmixer=.393:.769:.189:0:.349:.686:.168:0:.272:.534:.131,eq=contrast=1.06:brightness=-0.03"
        "high-contrast-news" -> "eq=contrast=1.18:saturation=1.12:brightness=0.01"
        "rgb-split" -> "rgbashift=rh=-5:bh=5:rv=1:bv=-1"
        "film-grain" -> "noise=alls=14:allf=t+u"
        "vhs-retro" -> "rgbashift=rh=-3:bh=3,eq=contrast=1.08:saturation=0.88:brightness=0.02,noise=alls=10:allf=t,drawgrid=w=0:h=4:t=1:c=black@0.20"
        "crisp-sharpen" -> "unsharp=5:5:0.75:3:3:0.0,eq=contrast=1.06"
        "duotone-cobalt" -> "hue=s=0,colorbalance=rs=-0.35:gs=-0.05:bs=0.45:rm=-0.15:gm=0.05:bm=0.25:rh=0.10:gh=0.12:bh=0.18,eq=contrast=1.22"
        "duotone-crimson" -> "hue=s=0,colorbalance=rs=0.42:gs=-0.18:bs=-0.20:rm=0.22:gm=-0.08:bm=-0.10,eq=contrast=1.22"
        "dreamy-soft" -> "curves=master='0/0.06 0.5/0.56 1/0.97',eq=saturation=0.92:contrast=0.96,colorbalance=rh=0.05:gh=0.02:bh=-0.02"
        "vignette-heavy" -> "vignette=angle=PI/3.5"
        "cool-slate-news" -> "colorbalance=rs=-0.06:gs=-0.01:bs=0.08:rh=-0.02:bh=0.04,eq=contrast=1.16:saturation=0.88"
        "warm-halation" -> "colorbalance=rh=0.14:gh=0.04:bh=-0.08:rm=0.05:bm=-0.03,curves=master='0/0.02 0.7/0.76 1/0.99',eq=saturation=1.08"
        "posterize-pop" -> "eq=contrast=1.22:saturation=1.28,curves=master='0/0 0.25/0.15 0.5/0.55 0.75/0.88 1/1'"
        "night-vision" -> "hue=s=0,colorchannelmixer=rr=0.08:gg=1.18:bb=0.08,noise=alls=16:allf=t+u,vignette=angle=PI/3.8"
        "negative-invert" -> "negate"
        "mirror-h" -> "hflip"
        "scanline-crt" -> "drawgrid=w=0:h=3:t=1:c=black@0.28,eq=contrast=1.12:saturation=0.92"
        "comic-edge" -> "edgedetect=low=0.08:high=0.22:mode=colormix,eq=contrast=1.25:saturation=1.20"
        "high-clarity-pop" -> "unsharp=5:5:1.15:3:3:0.0,eq=contrast=1.14:saturation=1.12"
        else -> ""
    }
    val lookPresetExpr = when (lookPreset.trim().lowercase(Locale.US)) {
        "teal-orange-subtle" -> "colorbalance=rs=-0.04:gs=0.0:bs=0.06:rh=0.06:gh=0.01:bh=-0.05,eq=contrast=1.08:saturation=1.06"
        "clean-editorial-warm" -> "colorbalance=rs=0.04:gs=0.015:bs=-0.03:rm=0.02:bm=-0.02,eq=contrast=1.05:saturation=1.04:brightness=0.01"
        "crisp-tech-cool" -> "colorbalance=rs=-0.03:gs=0.01:bs=0.05:rh=-0.01:bh=0.03,eq=contrast=1.10:saturation=1.03"
        "film-matte" -> "curves=master='0/0.05 0.25/0.24 0.75/0.78 1/0.95',eq=contrast=1.02:saturation=0.90"
        "golden-hour-glow" -> "colorbalance=rs=0.05:gs=0.02:bs=-0.04:rm=0.04:gm=0.01:bm=-0.05:rh=0.08:gh=0.02:bh=-0.07,eq=contrast=1.05:saturation=1.10"
        "moody-emerald" -> "colorbalance=rs=-0.05:gs=0.04:bs=0.03:rm=-0.02:gm=0.03:bm=0.01:rh=0.02:gh=0.01:bh=-0.02,eq=contrast=1.14:saturation=0.88"
        "warm-sepia-matte" -> "colorbalance=rs=0.06:gs=0.02:bs=-0.05:rm=0.03:gm=0.01:bm=-0.03,curves=master='0/0.06 0.5/0.52 1/0.94',eq=saturation=0.72"
        "high-fashion-bw" -> "hue=s=0,curves=master='0/0.02 0.22/0.14 0.5/0.52 0.8/0.88 1/0.99',eq=contrast=1.18"
        "tokyo-neon" -> "colorbalance=rs=-0.04:gs=-0.03:bs=0.09:rh=0.09:gh=-0.03:bh=0.07,eq=contrast=1.18:saturation=1.22"
        "nordic-cold" -> "colorbalance=rs=-0.05:gs=0.01:bs=0.06:rm=-0.03:bm=0.04:rh=-0.02:bh=0.03,eq=contrast=1.06:saturation=0.82"
        "sunset-magenta" -> "colorbalance=rs=0.07:gs=-0.02:bs=0.03:rh=0.10:gh=0.0:bh=0.02,eq=contrast=1.08:saturation=1.14"
        "indie-amber" -> "colorbalance=rs=0.05:gs=0.02:bs=-0.05:rm=0.04:gm=0.01:bm=-0.04,curves=master='0/0.04 0.5/0.52 1/0.95',eq=contrast=1.04:saturation=0.92"
        "desert-ochre" -> "colorbalance=rs=0.06:gs=0.03:bs=-0.06:rh=0.07:gh=0.03:bh=-0.06,eq=contrast=1.10:saturation=0.95"
        "velvet-noir" -> "hue=s=0,curves=master='0/0.04 0.25/0.18 0.5/0.48 0.8/0.86 1/0.96',eq=contrast=1.22:brightness=-0.02"
        "broadcast-neutral" -> "eq=contrast=1.06:saturation=1.04:brightness=0.01,unsharp=3:3:0.35:3:3:0.0"
        "cafe-latte" -> "colorbalance=rs=0.04:gs=0.02:bs=-0.03:rm=0.03:gm=0.01:bm=-0.02,curves=master='0/0.05 0.5/0.54 1/0.96',eq=saturation=0.86:contrast=0.98"
        else -> ""
    }
    val resolvedBuiltinLutSpec = com.adamstudio.workspace.domain.RemotionLutCatalog.findPreset(lutPreset)
        ?: com.adamstudio.workspace.domain.RemotionLutCatalog.findPreset(
            lutPath?.takeIf { it.trim().lowercase(Locale.US).startsWith(com.adamstudio.workspace.domain.RemotionLutCatalog.BUILTIN_PREFIX) },
        )
    val safeLutIntensity = lutIntensity.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
    val cleanLutSpecB64 = resolvedBuiltinLutSpec?.let { spec ->
        Base64.getEncoder().encodeToString(
            com.adamstudio.workspace.domain.RemotionLutCatalog.toParamsJson(spec).toByteArray(StandardCharsets.UTF_8),
        )
    }.orEmpty()
    val cleanLutB64 = if (resolvedBuiltinLutSpec != null && lutPath?.trim()?.lowercase(Locale.US)?.startsWith(com.adamstudio.workspace.domain.RemotionLutCatalog.BUILTIN_PREFIX) == true) {
        ""
    } else {
        lutPath?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8)) }
            .orEmpty()
    }
    val safeSpeed = speedFactor?.takeIf { it.isFinite() }?.coerceIn(0.25, 4.0) ?: 1.0
    val applySpeed = kotlin.math.abs(safeSpeed - 1.0) > 0.01
    val speedVideoExpr = if (applySpeed) {
        "setpts=PTS/${fmtDouble(safeSpeed, 4)}"
    } else {
        ""
    }
    val speedAudioExpr = if (applySpeed) {
        buildList {
            var remaining = safeSpeed
            while (remaining > 2.0) {
                add("atempo=2.0000")
                remaining /= 2.0
            }
            while (remaining < 0.5) {
                add("atempo=0.5000")
                remaining /= 0.5
            }
            add("atempo=${fmtDouble(remaining, 4)}")
        }.joinToString(",")
    } else {
        ""
    }
    val normRotate = ((rotateDeg % 360) + 360) % 360
    val geomFilterExpr = buildList {
        when (normRotate) {
            90 -> add("transpose=1")
            180 -> add("hflip,vflip")
            270 -> add("transpose=2")
        }
        if (flipH) add("hflip")
        if (flipV) add("vflip")
    }.joinToString(",")
    val safeVignette = vignette.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
    val vignetteExpr = if (safeVignette > 0.01) {
        "vignette=angle=${fmtDouble(1.45 - safeVignette * 0.72, 2)}"
    } else {
        ""
    }
    val denoiseExpr = if (denoiseVideo) "hqdn3d=1.5:1.5:6:6" else ""
    val safeFadeIn = fadeInSec.takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.0
    val safeFadeOut = fadeOutSec.takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.0
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
export ADAM_SRC_B64='$cleanSrcB64'
export ADAM_OUT_REL_B64='$cleanOutB64'
export ADAM_PROXY_REL_B64='$cleanProxyB64'
export ADAM_SEGS_B64='$cleanSegsB64'
export ADAM_FPS='$clampedFps'
export ADAM_NORM_LOUD='${if (normalizeLoudness) "1" else "0"}'
export ADAM_TARGET_LUFS='${fmtDouble(clampedLufs, 1)}'
export ADAM_MAKE_PROXY='${if (makeProxy && cleanProxyB64.isNotBlank()) "1" else "0"}'
export ADAM_MAX_WIDTH='$clampedMaxW'
export ADAM_TARGET_W='$safeTargetW'
export ADAM_TARGET_H='$safeTargetH'
export ADAM_BLUR_FILL='${if (blurBackdropFill && safeTargetW > 0 && safeTargetH > 0) "1" else "0"}'
export ADAM_EQ_FILTER='$eqExpr'
export ADAM_VIDEO_PRESET_FILTER="$videoPresetExpr"
export ADAM_LOOK_FILTER="$lookPresetExpr"
export ADAM_LUT_B64='$cleanLutB64'
export ADAM_LUT_SPEC_B64='$cleanLutSpecB64'
export ADAM_LUT_INTENSITY='${fmtDouble(safeLutIntensity, 3)}'
export ADAM_VOICE_CLEANUP_FILTER='$voiceCleanupExpr'
export ADAM_AUDIO_FX_FILTER='$audioFxExpr'
export ADAM_AUDIO_PITCH_MODE='$audioPitchMode'
export ADAM_SPEED_FACTOR='${fmtDouble(safeSpeed, 4)}'
export ADAM_SPEED_VIDEO_FILTER='$speedVideoExpr'
export ADAM_SPEED_AUDIO_FILTER='$speedAudioExpr'
export ADAM_GEOM_FILTER='$geomFilterExpr'
export ADAM_VIGNETTE_FILTER='$vignetteExpr'
export ADAM_DENOISE_FILTER='$denoiseExpr'
export ADAM_FADE_IN_SEC='${fmtDouble(safeFadeIn, 3)}'
export ADAM_FADE_OUT_SEC='${fmtDouble(safeFadeOut, 3)}'
export ADAM_REVERSE='${if (reverse) "1" else "0"}'
python3 - <<'PYEOF'
import base64, json, os, subprocess, sys, tempfile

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
segments = json.loads(base64.b64decode(os.environ['ADAM_SEGS_B64']).decode('utf-8'))
fps = int(os.environ['ADAM_FPS'])
norm_loud = os.environ['ADAM_NORM_LOUD'] == '1'
target_lufs = os.environ['ADAM_TARGET_LUFS']
make_proxy = os.environ['ADAM_MAKE_PROXY'] == '1' and bool(proxy_rel)
max_width = int(os.environ['ADAM_MAX_WIDTH'])
eq_filter = os.environ.get('ADAM_EQ_FILTER', '').strip()
vpreset_filter = os.environ.get('ADAM_VIDEO_PRESET_FILTER', '').strip()
look_filter = os.environ.get('ADAM_LOOK_FILTER', '').strip()
lut_b64 = os.environ.get('ADAM_LUT_B64', '').strip()
lut_spec_b64 = os.environ.get('ADAM_LUT_SPEC_B64', '').strip()
lut_intensity = max(0.0, min(1.0, float(os.environ.get('ADAM_LUT_INTENSITY', '1.0') or '1.0')))
voice_cleanup_filter = os.environ.get('ADAM_VOICE_CLEANUP_FILTER', '').strip()
afx_filter = os.environ.get('ADAM_AUDIO_FX_FILTER', '').strip()
audio_pitch_mode = os.environ.get('ADAM_AUDIO_PITCH_MODE', '').strip()
speed_v_filter = os.environ.get('ADAM_SPEED_VIDEO_FILTER', '').strip()
speed_a_filter = os.environ.get('ADAM_SPEED_AUDIO_FILTER', '').strip()
speed_factor_val = max(0.25, min(4.0, float(os.environ.get('ADAM_SPEED_FACTOR', '1.0') or '1.0')))
target_w = int(os.environ.get('ADAM_TARGET_W', '0') or '0')
target_h = int(os.environ.get('ADAM_TARGET_H', '0') or '0')
blur_fill = os.environ.get('ADAM_BLUR_FILL', '0') == '1' and target_w > 0 and target_h > 0
geom_filter = os.environ.get('ADAM_GEOM_FILTER', '').strip()
vignette_filter = os.environ.get('ADAM_VIGNETTE_FILTER', '').strip()
denoise_filter = os.environ.get('ADAM_DENOISE_FILTER', '').strip()
fade_in_sec = max(0.0, float(os.environ.get('ADAM_FADE_IN_SEC', '0') or '0'))
fade_out_sec = max(0.0, float(os.environ.get('ADAM_FADE_OUT_SEC', '0') or '0'))
reverse_clip = os.environ.get('ADAM_REVERSE', '0') == '1'

def _clamp01(v):
    return 0.0 if v < 0.0 else (1.0 if v > 1.0 else v)

def _scurve(x, strength):
    if strength <= 0.0:
        return x
    s = x * x * (3.0 - 2.0 * x)
    return x * (1.0 - strength) + s * strength

def _skin_mask(r, g, b):
    mx = max(r, g, b)
    mn = min(r, g, b)
    delta = mx - mn
    if delta < 0.04:
        return 0.0
    l = 0.5 * (mx + mn)
    sat = delta / max(1e-6, (2.0 - mx - mn) if l > 0.5 else (mx + mn))
    if mx == r:
        hue = (((g - b) / delta) % 6.0) * 60.0
    elif mx == g:
        hue = (((b - r) / delta) + 2.0) * 60.0
    else:
        hue = (((r - g) / delta) + 4.0) * 60.0
    if hue < 0.0:
        hue += 360.0
    hd = abs(hue - 28.0)
    if hd > 26.0:
        return 0.0
    hw = max(0.0, min(1.0, 1.0 - hd / 26.0))
    sw = max(0.0, min(1.0, 1.0 - abs(sat - 0.36) / 0.36))
    lw = max(0.0, min(1.0, 1.0 - abs(l - 0.56) / 0.42))
    return hw * hw * sw * lw

def generate_builtin_cube(spec, intensity=1.0, size=17):
    c = float(spec.get('contrast', 1.0))
    is_mono = bool(spec.get('monochrome'))
    sat = 0.0 if is_mono else float(spec.get('saturation', 1.0))
    lr, lg, lb = [float(x) for x in spec.get('lift', [0, 0, 0])]
    gr, gg, gb = [max(0.2, min(4.0, float(x))) for x in spec.get('gamma', [1, 1, 1])]
    kr, kg, kb = [float(x) for x in spec.get('gain', [1, 1, 1])]
    b_floor = float(spec.get('blackFloor', 0.0))
    w_ceil = float(spec.get('whiteCeil', 1.0))
    span = max(0.1, w_ceil - b_floor)
    sc = float(spec.get('sCurve', 0.0))
    skin_protect = max(0.0, min(1.0, float(spec.get('skinProtect', 0.0))))
    title = str(spec.get('label', spec.get('id', 'Adam LUT'))).replace('"', "'")
    lines = [
        f'TITLE "{title}"',
        f'LUT_3D_SIZE {size}',
        'DOMAIN_MIN 0.0 0.0 0.0',
        'DOMAIN_MAX 1.0 1.0 1.0',
    ]
    denom = float(size - 1)
    for bi in range(size):
        b_in = bi / denom
        for gi in range(size):
            g_in = gi / denom
            for ri in range(size):
                r_in = ri / denom
                r = _clamp01((r_in - 0.5) * c + 0.5 + lr)
                g = _clamp01((g_in - 0.5) * c + 0.5 + lg)
                b = _clamp01((b_in - 0.5) * c + 0.5 + lb)
                r = _clamp01((r ** (1.0 / gr)) * kr)
                g = _clamp01((g ** (1.0 / gg)) * kg)
                b = _clamp01((b ** (1.0 / gb)) * kb)
                r = _scurve(r, sc)
                g = _scurve(g, sc)
                b = _scurve(b, sc)
                luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                r = luma + (r - luma) * sat
                g = luma + (g - luma) * sat
                b = luma + (b - luma) * sat
                r = _clamp01(b_floor + _clamp01(r) * span)
                g = _clamp01(b_floor + _clamp01(g) * span)
                b = _clamp01(b_floor + _clamp01(b) * span)
                if not is_mono and skin_protect > 0.01:
                    sm = _skin_mask(r_in, g_in, b_in) * skin_protect * 0.65
                    if sm > 0.001:
                        r = r * (1.0 - sm) + r_in * sm
                        g = g * (1.0 - sm) + g_in * sm
                        b = b * (1.0 - sm) + b_in * sm
                rf = _clamp01(r_in * (1.0 - intensity) + r * intensity)
                gf = _clamp01(g_in * (1.0 - intensity) + g * intensity)
                bf = _clamp01(b_in * (1.0 - intensity) + b * intensity)
                lines.append(f'{rf:.6f} {gf:.6f} {bf:.6f}')
    fd_lut, path_lut = tempfile.mkstemp(prefix='adam_lut_', suffix='.cube')
    with os.fdopen(fd_lut, 'w', encoding='utf-8') as lf:
        lf.write('\n'.join(lines) + '\n')
    return path_lut

lut_filter = ''
lut_applied = False
temp_lut_path = ''
if lut_b64:
    raw_lut = base64.b64decode(lut_b64).decode('utf-8').strip()
    if '\x00' in raw_lut or '..' in raw_lut.replace('\\', '/').split('/'):
        print(f'ERROR: Path LUT tidak aman: {raw_lut}')
        sys.exit(1)
    if not raw_lut.lower().endswith('.cube'):
        print(f'ERROR: lutPath harus file .cube: {raw_lut}')
        sys.exit(1)
    media_dir = os.path.realpath(os.path.join(home, '.adam-media'))
    app_real = os.path.realpath(app_dir)
    if os.path.isabs(raw_lut):
        cand_lut = os.path.realpath(raw_lut)
    else:
        cand_lut = os.path.realpath(os.path.join(app_dir, raw_lut.lstrip('/')))
    in_app = cand_lut == app_real or cand_lut.startswith(app_real + os.sep)
    in_media = cand_lut == media_dir or cand_lut.startswith(media_dir + os.sep)
    if not (in_app or in_media):
        print(f'ERROR: lutPath harus berada di dalam ~/adam-app atau ~/.adam-media: {raw_lut}')
        sys.exit(1)
    if not os.path.isfile(cand_lut):
        print(f'ERROR: File LUT .cube tidak ditemukan: {cand_lut}')
        sys.exit(1)
    esc_lut = cand_lut.replace('\\', '\\\\').replace(':', '\\:').replace("'", "\\'")
    lut_filter = f"lut3d=file='{esc_lut}'"
    lut_applied = True
elif lut_spec_b64:
    lut_applied = True

if not os.path.isfile(src):
    print(f'ERROR: File sumber video tidak ditemukan: {src}')
    sys.exit(1)

if not isinstance(segments, list) or len(segments) == 0:
    print('ERROR: Daftar segments kosong.')
    sys.exit(1)

clean_segs = []
for seg in segments:
    s = max(0.0, float(seg['startSec']))
    e = float(seg['endSec'])
    if e - s >= 0.04:
        clean_segs.append((round(s, 3), round(e, 3)))
if not clean_segs:
    print('ERROR: Tidak ada segmen valid (durasi >= 0.04s).')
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
if pr.returncode != 0:
    print(f'ERROR: ffprobe sumber gagal: {pr.stderr.strip()}')
    sys.exit(1)
streams = (json.loads(pr.stdout or '{}')).get('streams') or []
has_video = any(s.get('codec_type') == 'video' for s in streams)
has_audio = any(s.get('codec_type') == 'audio' for s in streams)
if not has_video:
    print('ERROR: File sumber tidak memiliki stream video.')
    sys.exit(1)

min_s = min(s for s, _ in clean_segs)
max_e = max(e for _, e in clean_segs)
seek_start = round(max(0.0, min_s - 1.0), 3) if min_s > 2.0 else 0.0
seek_dur = round(max(0.5, (max_e + 0.5) - seek_start), 3) if seek_start > 0.0 else 0.0

fc_lines = []
for i, (s, e) in enumerate(clean_segs):
    adj_s = round(max(0.0, s - seek_start), 3)
    adj_e = round(max(adj_s + 0.04, e - seek_start), 3)
    fc_lines.append(f'[0:v]trim=start={adj_s:.3f}:end={adj_e:.3f},setpts=PTS-STARTPTS[v{i}]')
    if has_audio:
        fc_lines.append(f'[0:a]atrim=start={adj_s:.3f}:end={adj_e:.3f},asetpts=PTS-STARTPTS[a{i}]')

if len(clean_segs) == 1:
    v_in = '[v0]'
    a_in = '[a0]'
else:
    if has_audio:
        pairs = ''.join(f'[v{i}][a{i}]' for i in range(len(clean_segs)))
        fc_lines.append(f'{pairs}concat=n={len(clean_segs)}:v=1:a=1[vc][ac]')
        v_in, a_in = '[vc]', '[ac]'
    else:
        vs = ''.join(f'[v{i}]' for i in range(len(clean_segs)))
        fc_lines.append(f'{vs}concat=n={len(clean_segs)}:v=1:a=0[vc]')
        v_in, a_in = '[vc]', ''

fc_path = ''
try:
    if not lut_filter and lut_spec_b64:
        lut_spec = json.loads(base64.b64decode(lut_spec_b64).decode('utf-8'))
        temp_lut_path = generate_builtin_cube(lut_spec, intensity=lut_intensity, size=17)
        esc_lut = temp_lut_path.replace('\\', '\\\\').replace(':', '\\:').replace("'", "\\'")
        lut_filter = f"lut3d=file='{esc_lut}'"

    est_dur = sum(e - s for s, e in clean_segs) / speed_factor_val
    v_fade_in = f'fade=t=in:st=0:d={fade_in_sec:.3f}' if fade_in_sec >= 0.05 else ''
    v_fade_out = ''
    a_fade_in = f'afade=t=in:st=0:d={fade_in_sec:.3f}' if fade_in_sec >= 0.05 else ''
    a_fade_out = ''
    if fade_out_sec >= 0.05 and est_dur > 0.12:
        fd_out = min(fade_out_sec, est_dur * 0.45)
        st_out = max(0.0, est_dur - fd_out)
        v_fade_out = f'fade=t=out:st={st_out:.3f}:d={fd_out:.3f}'
        a_fade_out = f'afade=t=out:st={st_out:.3f}:d={fd_out:.3f}'

    rev_v = 'reverse' if reverse_clip else ''
    rev_a = 'areverse' if reverse_clip else ''

    post_filters = [
        f for f in (
            vpreset_filter, look_filter, lut_filter, eq_filter,
            vignette_filter, rev_v, v_fade_in, v_fade_out,
        ) if f
    ]
    post_part = (',' + ','.join(post_filters)) if post_filters else ''

    if blur_fill:
        pre_chain = ','.join(f for f in (speed_v_filter, f'fps={fps}', geom_filter, denoise_filter) if f)
        fc_lines.append(f'{v_in}{pre_chain},split=2[_bg_src][_fg_src]')
        fc_lines.append(f'[_bg_src]scale={target_w}:{target_h}:force_original_aspect_ratio=increase,crop={target_w}:{target_h},boxblur=20:2[_bg_blur]')
        fc_lines.append(f'[_fg_src]scale={target_w}:{target_h}:force_original_aspect_ratio=decrease[_fg_fit]')
        fc_lines.append(f'[_bg_blur][_fg_fit]overlay=(W-w)/2:(H-h)/2[v_sized]')
        fc_lines.append(f'[v_sized]{",".join(post_filters + ["format=yuv420p"])}[vout]')
    else:
        scale_expr = f"scale='trunc(min({max_width},iw)/2)*2':-2" if max_width > 0 else "scale=trunc(iw/2)*2:trunc(ih/2)*2"
        base_chain = ','.join(f for f in (speed_v_filter, f'fps={fps}', geom_filter, scale_expr, denoise_filter) if f)
        fc_lines.append(f'{v_in}{base_chain}{post_part},format=yuv420p[vout]')
    if has_audio:
        pitch_filter = ''
        if audio_pitch_mode in ('deep-voice', 'chipmunk'):
            a_stream = next((s for s in streams if s.get('codec_type') == 'audio'), None) or {}
            try:
                in_sr = int(a_stream.get('sample_rate') or 48000)
            except Exception:
                in_sr = 48000
            if in_sr < 8000 or in_sr > 192000:
                in_sr = 48000
            if audio_pitch_mode == 'deep-voice':
                pitch_filter = f'asetrate={int(round(in_sr * 0.80))},aresample={in_sr},atempo=1.2500'
            else:
                pitch_filter = f'asetrate={int(round(in_sr * 1.32))},aresample={in_sr},atempo=0.7576'
        a_filters = [f for f in (voice_cleanup_filter, afx_filter, pitch_filter, speed_a_filter, rev_a) if f]
        if norm_loud:
            # 2-pass linear EBU R128 loudnorm: measure actual loudness first to eliminate pumping
            import math as _math
            import re as _re
            ln_expr = f'loudnorm=I={target_lufs}:TP=-1.5:LRA=11'
            try:
                m_fc_lines = []
                for mi, (ms, me) in enumerate(clean_segs):
                    mas = round(max(0.0, ms - seek_start), 3)
                    mae = round(max(mas + 0.04, me - seek_start), 3)
                    m_fc_lines.append(f'[0:a]atrim=start={mas:.3f}:end={mae:.3f},asetpts=PTS-STARTPTS[ma{mi}]')
                if len(clean_segs) == 1:
                    m_in = '[ma0]'
                else:
                    m_in = '[mac]'
                    m_fc_lines.append(''.join(f'[ma{mi}]' for mi in range(len(clean_segs))) + f'concat=n={len(clean_segs)}:v=0:a=1[mac]')
                m_chain = ','.join(a_filters + [f'loudnorm=I={target_lufs}:TP=-1.5:LRA=11:print_format=json'])
                m_fc_lines.append(f'{m_in}{m_chain}[maout]')
                m_cmd = ['ffmpeg', '-hide_banner', '-nostats', '-y']
                if seek_start > 0.0:
                    m_cmd += ['-ss', f'{seek_start:.3f}', '-t', f'{seek_dur:.3f}']
                m_cmd += ['-i', src, '-filter_complex', ';'.join(m_fc_lines), '-map', '[maout]', '-f', 'null', '-']
                m_run = subprocess.run(m_cmd, capture_output=True, text=True)
                m_matches = _re.findall(r'\{[^{}]*"input_i"[^{}]*\}', m_run.stderr or '', _re.DOTALL)
                if m_run.returncode == 0 and m_matches:
                    mj = json.loads(m_matches[-1])
                    ii = float(mj.get('input_i', '-inf'))
                    itp = float(mj.get('input_tp', '-inf'))
                    ilra = float(mj.get('input_lra', '0'))
                    ith = float(mj.get('input_thresh', '-inf'))
                    tofs = float(mj.get('target_offset', '0'))
                    if all(_math.isfinite(x) for x in (ii, itp, ilra, ith, tofs)) and ii > -65.0:
                        ln_expr = (
                            f'loudnorm=I={target_lufs}:TP=-1.5:LRA=11'
                            f':measured_I={ii:.2f}:measured_TP={itp:.2f}'
                            f':measured_LRA={ilra:.2f}:measured_thresh={ith:.2f}'
                            f':offset={tofs:.2f}:linear=true'
                        )
            except Exception:
                pass
            a_filters.append(ln_expr)
        if a_fade_in:
            a_filters.append(a_fade_in)
        if a_fade_out:
            a_filters.append(a_fade_out)
        a_filters.append('aresample=48000,aformat=channel_layouts=stereo|mono')
        fc_lines.append(f'{a_in}' + ','.join(a_filters) + '[aout]')

    fd, fc_path = tempfile.mkstemp(prefix='adam_fc_', suffix='.txt')
    with os.fdopen(fd, 'w', encoding='utf-8') as f:
        f.write(';\n'.join(fc_lines))

    cmd = ['ffmpeg', '-y', '-v', 'error']
    if seek_start > 0.0:
        cmd += ['-ss', f'{seek_start:.3f}', '-t', f'{seek_dur:.3f}']
    cmd += [
        '-i', src,
        '-filter_complex_script', fc_path,
        '-map', '[vout]',
    ]
    if has_audio:
        cmd += ['-map', '[aout]']
    cmd += [
        '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '17',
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
        print(f'ERROR: ffmpeg cut_clip gagal: {run.stderr.strip()}')
        sys.exit(1)

    proxy_size = None
    if make_proxy and proxy_abs:
        pcmd = [
            'ffmpeg', '-y', '-v', 'error', '-i', out_abs,
            '-vf', "scale='trunc(min(480,iw)/2)*2':-2,format=yuv420p",
            '-c:v', 'libx264', '-preset', 'ultrafast', '-crf', '27',
            '-g', str(fps), '-keyint_min', str(fps), '-sc_threshold', '0',
            '-maxrate', '900k', '-bufsize', '1800k',
            '-movflags', '+faststart',
        ]
        if has_audio:
            pcmd += ['-c:a', 'aac', '-b:a', '64k']
        else:
            pcmd += ['-an']
        pcmd.append(proxy_abs)
        prun = subprocess.run(pcmd, capture_output=True, text=True)
        if prun.returncode == 0 and os.path.isfile(proxy_abs):
            proxy_size = os.path.getsize(proxy_abs)
        else:
            proxy_rel = ''
            proxy_size = None

    opr = subprocess.run(
        ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', out_abs],
        capture_output=True, text=True,
    )
    odata = json.loads(opr.stdout or '{}') if opr.returncode == 0 else {}
    ofmt = odata.get('format') or {}
    ostreams = odata.get('streams') or []
    ov = next((s for s in ostreams if s.get('codec_type') == 'video'), None) or {}
    oa = next((s for s in ostreams if s.get('codec_type') == 'audio'), None)
    out_dur = float(ofmt.get('duration') or ov.get('duration') or sum(e - s for s, e in clean_segs))
    out_fps = round(parse_rate(ov.get('avg_frame_rate')) or float(fps), 3)

    res = {
        'outputRelPath': out_rel,
        'outputSizeBytes': os.path.getsize(out_abs),
        'durationSec': round(out_dur, 3),
        'width': int(ov.get('width') or 0),
        'height': int(ov.get('height') or 0),
        'fps': out_fps,
        'hasAudio': oa is not None,
        'proxyRelPath': proxy_rel if proxy_size is not None else None,
        'proxySizeBytes': proxy_size,
        'colorGradeBaked': bool(eq_filter or vpreset_filter or look_filter or lut_applied),
        'lutApplied': bool(lut_applied),
    }
    print('$CLIP_START_MARKER')
    print(json.dumps(res, ensure_ascii=False))
    print('$CLIP_END_MARKER')
finally:
    for _tmp in (fc_path, temp_lut_path):
        if _tmp and os.path.exists(_tmp):
            try:
                os.remove(_tmp)
            except Exception:
                pass
PYEOF
""".trimIndent()
}

private val SCRIPT_ERROR_LINE_RX = Regex(
    """(?:Traceback \(most recent call last\)|^\s*(?:[A-Za-z_]*Error|Exception|ERROR)\s*:|No module named|Permission denied|command not found|Could not\b|Failed\b|OSError|RuntimeError|ImportError|ModuleNotFoundError)""",
    RegexOption.IGNORE_CASE,
)

internal fun extractScriptErrorSummary(raw: String, maxChars: Int = 1000): String {
    val lines = raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .toList()
    if (lines.isEmpty()) return "output kosong"

    val firstTraceIdx = lines.indexOfFirst { it.startsWith("Traceback (most recent call last)", ignoreCase = true) }
    val errorIndices = lines.indices.filter { idx -> SCRIPT_ERROR_LINE_RX.containsMatchIn(lines[idx]) }
    val text = when {
        firstTraceIdx >= 0 -> {
            val trace = lines.subList(firstTraceIdx, lines.size)
            val excLine = trace.lastOrNull {
                !it.startsWith("Traceback (most recent call last)", ignoreCase = true) &&
                    SCRIPT_ERROR_LINE_RX.containsMatchIn(it)
            }
            val traceBody = trace.joinToString("\n")
            if (excLine != null && !traceBody.startsWith(excLine)) {
                "$excLine | ${traceBody.takeLast((maxChars - excLine.length - 3).coerceAtLeast(120))}"
            } else {
                traceBody
            }
        }
        errorIndices.isNotEmpty() -> {
            val anchor = errorIndices.last()
            val start = maxOf(0, anchor - 3)
            val end = minOf(lines.lastIndex, anchor + 2)
            lines.subList(start, end + 1).joinToString("\n")
        }
        else -> lines.takeLast(12).joinToString("\n")
    }
    return text.take(maxChars).ifBlank { "output kosong" }
}

internal fun extractMarkedJson(
    raw: String,
    startMarker: String,
    endMarker: String,
    label: String,
): Result<JSONObject> {
    val startIdx = raw.lastIndexOf(startMarker)
    if (startIdx < 0) {
        val summary = extractScriptErrorSummary(raw, maxChars = 1000)
        return Result.failure(IllegalStateException("Marker $label tidak ditemukan di output VM: $summary"))
    }
    val payloadStart = startIdx + startMarker.length
    val endIdx = raw.indexOf(endMarker, payloadStart)
    if (endIdx < 0) {
        return Result.failure(IllegalStateException("Marker penutup $label tidak ditemukan di output VM."))
    }
    val body = raw.substring(payloadStart, endIdx).trim()
    return runCatching { JSONObject(body) }
        .recoverCatching { throw IllegalStateException("JSON $label tidak valid: ${it.message}") }
}

fun parseVideoProbeOutput(raw: String): Result<DaytonaVideoProbeResult> {
    return extractMarkedJson(raw, PROBE_START_MARKER, PROBE_END_MARKER, "probe").mapCatching { obj ->
        val silArr = obj.optJSONArray("silences") ?: JSONArray()
        val silences = buildList(silArr.length()) {
            for (i in 0 until silArr.length()) {
                val item = silArr.optJSONObject(i) ?: continue
                add(
                    SilenceInterval(
                        startSec = item.optDouble("startSec", 0.0),
                        endSec = item.optDouble("endSec", 0.0),
                        durationSec = item.optDouble("durationSec", 0.0),
                    ),
                )
            }
        }
        val audioCodec = if (obj.isNull("audioCodec")) null else obj.optString("audioCodec").ifBlank { null }
        DaytonaVideoProbeResult(
            remotePath = obj.optString("remotePath"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            durationSec = obj.optDouble("durationSec", 0.0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            rotation = obj.optInt("rotation", 0),
            videoCodec = obj.optString("videoCodec"),
            audioCodec = audioCodec,
            hasAudio = obj.optBoolean("hasAudio", audioCodec != null),
            avgFps = obj.optDouble("avgFps", 0.0),
            rFps = obj.optDouble("rFps", 0.0),
            isVfr = obj.optBoolean("isVfr", false),
            silences = silences,
        )
    }
}

fun parseWhisperOutput(raw: String): Result<DaytonaWhisperResult> {
    return extractMarkedJson(raw, WHISPER_START_MARKER, WHISPER_END_MARKER, "whisper").mapCatching { obj ->
        val wordsArr = obj.optJSONArray("words") ?: JSONArray()
        val words = buildList(wordsArr.length()) {
            for (i in 0 until wordsArr.length()) {
                val item = wordsArr.optJSONObject(i) ?: continue
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue
                val conf = item.optDouble("confidence", 1.0)
                    .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
                add(
                    WhisperWord(
                        text = text,
                        startSec = item.optDouble("startSec", 0.0),
                        endSec = item.optDouble("endSec", 0.0),
                        confidence = conf,
                    ),
                )
            }
        }
        val computedAvg = if (words.isNotEmpty()) {
            ((words.sumOf { it.confidence } / words.size) * 1000.0).roundToLong() / 1000.0
        } else {
            1.0
        }
        val computedLow = words.count { it.confidence < WHISPER_LOW_CONFIDENCE_THRESHOLD }
        DaytonaWhisperResult(
            model = obj.optString("model", "small"),
            language = obj.optString("language", ""),
            durationSec = obj.optDouble("durationSec", 0.0),
            text = obj.optString("text", ""),
            words = words,
            captionsCount = obj.optInt("captionsCount", words.size),
            languageProbability = obj.optDouble("languageProbability", 1.0)
                .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0,
            avgConfidence = obj.optDouble("avgConfidence", computedAvg)
                .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: computedAvg,
            lowConfidenceCount = obj.optInt("lowConfidenceCount", computedLow).coerceAtLeast(0),
            usedVadFallback = obj.optBoolean("usedVadFallback", false),
            audioPreprocessed = obj.optBoolean("audioPreprocessed", false),
        )
    }
}

fun parseSpeechMp3Base64Output(raw: String): Result<String> {
    val startIdx = raw.indexOf(AUDIO_B64_START_MARKER)
    val endIdx = raw.indexOf(AUDIO_B64_END_MARKER)
    if (startIdx < 0 || endIdx <= startIdx) {
        return Result.failure(IllegalStateException("Marker audio MP3 tidak ditemukan di output VM."))
    }
    val b64 = raw.substring(startIdx + AUDIO_B64_START_MARKER.length, endIdx)
        .filter { !it.isWhitespace() }
    if (b64.length < 32) {
        return Result.failure(IllegalStateException("Output audio MP3 kosong atau terlalu pendek."))
    }
    return Result.success(b64)
}

fun parseClipCutOutput(raw: String): Result<DaytonaClipCutResult> {
    return extractMarkedJson(raw, CLIP_START_MARKER, CLIP_END_MARKER, "clip").mapCatching { obj ->
        val proxyRel = if (obj.isNull("proxyRelPath")) null else obj.optString("proxyRelPath").ifBlank { null }
        val proxySize = if (obj.isNull("proxySizeBytes")) null else obj.optLong("proxySizeBytes", -1L).takeIf { it >= 0L }
        DaytonaClipCutResult(
            outputRelPath = obj.optString("outputRelPath"),
            outputSizeBytes = obj.optLong("outputSizeBytes", 0L),
            durationSec = obj.optDouble("durationSec", 0.0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            fps = obj.optDouble("fps", 30.0),
            hasAudio = obj.optBoolean("hasAudio", false),
            proxyRelPath = proxyRel,
            proxySizeBytes = proxySize,
            colorGradeBaked = obj.optBoolean("colorGradeBaked", false),
            lutApplied = obj.optBoolean("lutApplied", false),
        )
    }
}

private fun File.asStreamingRequestBody(
    mediaType: MediaType,
    onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null,
): RequestBody {
    val file = this
    val total = file.length()
    return object : RequestBody() {
        override fun contentType(): MediaType = mediaType
        override fun contentLength(): Long = total
        override fun isOneShot(): Boolean = false

        override fun writeTo(sink: BufferedSink) {
            var written = 0L
            var sinceFlush = 0L
            var lastEmit = 0L
            val buffer = Buffer()
            file.source().use { source ->
                while (true) {
                    val read = source.read(buffer, UPLOAD_CHUNK_BYTES)
                    if (read == -1L) break
                    sink.write(buffer, read)
                    written += read
                    sinceFlush += read
                    if (sinceFlush >= UPLOAD_FLUSH_INTERVAL_BYTES) {
                        sink.flush()
                        sinceFlush = 0L
                    }
                    if (onProgress != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= PROGRESS_THROTTLE_MS || written >= total) {
                            lastEmit = now
                            onProgress(written, total)
                        }
                    }
                }
            }
            sink.flush()
            onProgress?.invoke(written, total)
        }
    }
}

private fun ByteArray.asChunkedRequestBody(
    mediaType: MediaType,
    onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null,
): RequestBody {
    val bytes = this
    val total = bytes.size.toLong()
    return object : RequestBody() {
        override fun contentType(): MediaType = mediaType
        override fun contentLength(): Long = total
        override fun isOneShot(): Boolean = false

        override fun writeTo(sink: BufferedSink) {
            val chunk = UPLOAD_CHUNK_BYTES.toInt()
            var offset = 0
            var lastEmit = 0L
            while (offset < bytes.size) {
                val len = min(chunk, bytes.size - offset)
                sink.write(bytes, offset, len)
                offset += len
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= PROGRESS_THROTTLE_MS || offset >= bytes.size) {
                        lastEmit = now
                        onProgress(offset.toLong(), total)
                    }
                }
            }
            sink.flush()
            onProgress?.invoke(total, total)
        }
    }
}

suspend fun DaytonaClient.resolveSandboxHomeDir(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    homeDirCache[sandboxId]?.let { return@suspendRunCatching it }
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = "mkdir -p \"\$HOME/$DAYTONA_RAW_MEDIA_DIR_NAME\" && printf '__ADAM_HOME__%s__ADAM_HOME__' \"\$HOME\"",
        timeoutSec = 30,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    val start = res.output.indexOf("__ADAM_HOME__")
    val end = if (start >= 0) res.output.indexOf("__ADAM_HOME__", start + 13) else -1
    val home = if (start >= 0 && end > start) {
        res.output.substring(start + 13, end).trim().trimEnd('/')
    } else {
        ""
    }
    if (!home.startsWith("/") || home.length < 2) {
        error("Gagal membaca direktori HOME sandbox: ${res.output.take(200)}")
    }
    homeDirCache[sandboxId] = home
    home
}

private suspend fun DaytonaClient.uploadRequestBodyMultipart(
    sandboxId: String,
    validatedRemotePath: String,
    fileName: String,
    totalBytes: Long,
    fileBody: RequestBody,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
): Result<DaytonaMediaUploadResult> = suspendRunCatching {
    val base = normalizeBaseUrl(apiUrl)
    val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, base)
    val encId = URLEncoder.encode(sandboxId, "UTF-8")
    val encPath = URLEncoder.encode(validatedRemotePath, "UTF-8")
    val endpoints = listOf(
        "$tb/files/upload?path=$encPath",
        "$tb/files/upload-v2?path=$encPath",
        "$base/toolbox/$encId/toolbox/files/upload?path=$encPath",
    ).distinct()
    val client = uploadHttpClient()
    var lastError = "Gagal mengunggah media ke Daytona Toolbox."
    for (ep in endpoints) {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, fileBody)
            .build()
        val req = Request.Builder()
            .url(ep)
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Accept", "application/json")
            .post(multipart)
            .build()
        val (code, raw) = withContext(Dispatchers.IO) {
            client.newCall(req).executeCancellable(activeCalls) { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        }
        if (code in 200..299) {
            verifiedActiveSandboxAt[sandboxId] = System.currentTimeMillis()
            return@suspendRunCatching DaytonaMediaUploadResult(
                remotePath = validatedRemotePath,
                bytesUploaded = totalBytes,
                reusedCache = false,
                toolboxBaseUrl = tb,
            )
        }
        lastError = extractErrorMessage(raw, code)
        if (code != 404 && code != 405) {
            throw IllegalStateException("Upload gagal (HTTP $code): $lastError")
        }
    }
    throw IllegalStateException("Endpoint upload Daytona tidak tersedia: $lastError")
}

suspend fun DaytonaClient.uploadFileStreaming(
    sandboxId: String,
    localFile: File,
    remotePath: String,
    mimeType: String = "application/octet-stream",
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null,
): Result<DaytonaMediaUploadResult> {
    if (!localFile.exists() || !localFile.isFile) {
        return Result.failure(IllegalArgumentException("File lokal tidak ditemukan: ${localFile.name}"))
    }
    val size = localFile.length()
    if (size <= 0L) {
        return Result.failure(IllegalArgumentException("File lokal kosong (0 byte)."))
    }
    if (size > DAYTONA_RAW_MEDIA_MAX_BYTES) {
        val mb = size / (1024L * 1024L)
        return Result.failure(
            IllegalArgumentException("Ukuran file (${mb} MB) melebihi batas upload 200 MB."),
        )
    }
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val fileName = validated.substringAfterLast('/')
    val mediaType = mimeType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()!!
    return uploadRequestBodyMultipart(
        sandboxId = sandboxId,
        validatedRemotePath = validated,
        fileName = fileName,
        totalBytes = size,
        fileBody = localFile.asStreamingRequestBody(mediaType, onProgress),
        apiKey = apiKey,
        apiUrl = apiUrl,
        toolboxBaseUrl = toolboxBaseUrl,
    )
}

suspend fun DaytonaClient.uploadBytesStreaming(
    sandboxId: String,
    bytes: ByteArray,
    remotePath: String,
    mimeType: String = "application/octet-stream",
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null,
): Result<DaytonaMediaUploadResult> {
    val size = bytes.size.toLong()
    if (size <= 0L) {
        return Result.failure(IllegalArgumentException("Data media kosong (0 byte)."))
    }
    if (size > DAYTONA_RAW_MEDIA_MAX_BYTES) {
        return Result.failure(IllegalArgumentException("Ukuran data melebihi batas upload 200 MB."))
    }
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val fileName = validated.substringAfterLast('/')
    val mediaType = mimeType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()!!
    return uploadRequestBodyMultipart(
        sandboxId = sandboxId,
        validatedRemotePath = validated,
        fileName = fileName,
        totalBytes = size,
        fileBody = bytes.asChunkedRequestBody(mediaType, onProgress),
        apiKey = apiKey,
        apiUrl = apiUrl,
        toolboxBaseUrl = toolboxBaseUrl,
    )
}

suspend fun DaytonaClient.checkRemoteFileSize(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    remotePath: String,
    apiKey: String,
    apiUrl: String? = null,
): Long? = suspendRunCatching {
    val b64 = toB64(remotePath)
    val cmd = "P=\"\$(printf '%s' '$b64' | base64 -d)\"; if [ -f \"\$P\" ]; then stat -c '%s' \"\$P\" 2>/dev/null || wc -c < \"\$P\"; else echo -1; fi"
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = cmd,
        timeoutSec = 20,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    res.output.trim().lines().lastOrNull()?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
}.getOrNull()

suspend fun DaytonaClient.listVmMediaInSandbox(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    apiKey: String,
    apiUrl: String? = null,
): Result<List<VmMediaEntry>> = suspendRunCatching {
    val script = """
python3 - <<'PYEOF'
import json, os
home = os.path.expanduser('~')
items = []
for scope, rel in [('raw', '$DAYTONA_RAW_MEDIA_DIR_NAME'), ('clip', 'adam-app/public/clips')]:
    d = os.path.join(home, rel)
    if not os.path.isdir(d):
        continue
    for name in sorted(os.listdir(d)):
        p = os.path.join(d, name)
        if not os.path.isfile(p):
            continue
        st = os.stat(p)
        display_path = f'public/clips/{name}' if scope == 'clip' else p
        items.append({
            'name': name,
            'path': display_path,
            'sizeBytes': int(st.st_size),
            'modifiedEpochSec': int(st.st_mtime),
            'scope': scope,
        })
print('$MEDIA_LIST_START_MARKER')
print(json.dumps({'items': items}, ensure_ascii=False))
print('$MEDIA_LIST_END_MARKER')
PYEOF
""".trimIndent()
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = script,
        timeoutSec = 30,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    val obj = extractMarkedJson(res.output, MEDIA_LIST_START_MARKER, MEDIA_LIST_END_MARKER, "media_list")
        .getOrThrow()
    val arr = obj.optJSONArray("items") ?: JSONArray()
    buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            add(
                VmMediaEntry(
                    name = it.optString("name"),
                    path = it.optString("path"),
                    sizeBytes = it.optLong("sizeBytes", 0L),
                    modifiedEpochSec = it.optLong("modifiedEpochSec", 0L),
                    scope = it.optString("scope", "raw"),
                ),
            )
        }
    }
}

suspend fun DaytonaClient.probeVideoInSandbox(
    sandboxId: String,
    remotePath: String,
    noiseDb: Double = -32.0,
    minSilenceSec: Double = 0.35,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaVideoProbeResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val script = buildVideoProbeAndSilenceScript(
        remotePathB64 = Base64.getEncoder().encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        noiseDb = noiseDb,
        minSilenceSec = minSilenceSec,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 180,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        parseVideoProbeOutput(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.transcribeVideoWithWhisperInSandbox(
    sandboxId: String,
    remotePath: String,
    modelName: String = "small",
    language: String? = null,
    startSec: Double? = null,
    endSec: Double? = null,
    initialPrompt: String? = null,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaWhisperResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val script = buildWhisperTranscribeScript(
        remotePathB64 = Base64.getEncoder().encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        modelName = modelName,
        language = language,
        startSec = startSec,
        endSec = endSec,
        initialPrompt = initialPrompt,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 600,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        if (exec.exitCode != 0) {
            val summary = extractScriptErrorSummary(exec.output, maxChars = 1000)
            error("Proses Whisper keluar dengan exit ${exec.exitCode}: $summary")
        }
        parseWhisperOutput(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.extractSpeechMp3Base64InSandbox(
    sandboxId: String,
    remotePath: String,
    startSec: Double? = null,
    endSec: Double? = null,
    maxBytes: Long = SPEECH_CLIP_MP3_MAX_BYTES,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
): Result<String> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val script = buildExtractSpeechMp3B64Script(
        remotePathB64 = Base64.getEncoder().encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        startSec = startSec,
        endSec = endSec,
        maxBytes = maxBytes,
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
        parseSpeechMp3Base64Output(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.cutAndNormalizeClipInSandbox(
    sandboxId: String,
    remotePath: String,
    outputRelPath: String,
    segments: List<ClipSegmentSpec>,
    fps: Int = 30,
    normalizeLoudness: Boolean = true,
    targetLufs: Double = -14.0,
    makeProxy: Boolean = false,
    proxyRelPath: String? = null,
    maxWidth: Int? = null,
    colorContrast: Double? = null,
    colorSaturate: Double? = null,
    colorBrightness: Double? = null,
    audioFx: String = "none",
    videoFilterPreset: String = "none",
    lookPreset: String = "none",
    lutPath: String? = null,
    lutPreset: String? = null,
    lutIntensity: Double = 1.0,
    voiceCleanup: Boolean = false,
    speedFactor: Double? = null,
    flipH: Boolean = false,
    flipV: Boolean = false,
    rotateDeg: Int = 0,
    vignette: Double = 0.0,
    denoiseVideo: Boolean = false,
    fadeInSec: Double = 0.0,
    fadeOutSec: Double = 0.0,
    reverse: Boolean = false,
    blurBackdropFill: Boolean = false,
    targetWidth: Int? = null,
    targetHeight: Int? = null,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaClipCutResult> {
    if (segments.isEmpty()) {
        return Result.failure(IllegalArgumentException("Daftar segmen tidak boleh kosong."))
    }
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
    val segsJson = JSONArray().apply {
        for (seg in segments) {
            put(JSONObject().put("startSec", round3(seg.startSec)).put("endSec", round3(seg.endSec)))
        }
    }.toString()
    val enc = Base64.getEncoder()
    val script = buildClipCutNormalizeScript(
        remotePathB64 = enc.encodeToString(validatedSrc.toByteArray(StandardCharsets.UTF_8)),
        outputRelPathB64 = enc.encodeToString(cleanOutRel.toByteArray(StandardCharsets.UTF_8)),
        proxyRelPathB64 = cleanProxyRel?.let { enc.encodeToString(it.toByteArray(StandardCharsets.UTF_8)) },
        segmentsJsonB64 = enc.encodeToString(segsJson.toByteArray(StandardCharsets.UTF_8)),
        fps = fps,
        normalizeLoudness = normalizeLoudness,
        targetLufs = targetLufs,
        makeProxy = makeProxy && cleanProxyRel != null,
        maxWidth = maxWidth,
        colorContrast = colorContrast,
        colorSaturate = colorSaturate,
        colorBrightness = colorBrightness,
        audioFx = audioFx,
        videoFilterPreset = videoFilterPreset,
        lookPreset = lookPreset,
        lutPath = lutPath,
        lutPreset = lutPreset,
        lutIntensity = lutIntensity,
        voiceCleanup = voiceCleanup,
        speedFactor = speedFactor,
        flipH = flipH,
        flipV = flipV,
        rotateDeg = rotateDeg,
        vignette = vignette,
        denoiseVideo = denoiseVideo,
        fadeInSec = fadeInSec,
        fadeOutSec = fadeOutSec,
        reverse = reverse,
        blurBackdropFill = blurBackdropFill,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 360,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        if (exec.exitCode != 0) {
            val summary = extractScriptErrorSummary(exec.output, maxChars = 1000)
            error("Proses cut_clip keluar dengan exit ${exec.exitCode}: $summary")
        }
        parseClipCutOutput(exec.output).getOrThrow()
    }
}

internal fun buildGridPrecompositeScript(
    remotePathB64: String,
    outputRelPathB64: String,
    proxyRelPathB64: String?,
    facesJsonB64: String,
    layout: String = "grid-3",
    targetWidth: Int = 1080,
    targetHeight: Int = 1920,
    startSec: Double? = null,
    endSec: Double? = null,
    fps: Int = 30,
    makeProxy: Boolean = true,
    dividerColor: String = "#05070d",
    dividerPx: Int = 6,
): String {
    val cleanLayout = if (layout.trim().lowercase(Locale.US) == "grid-2") "grid-2" else "grid-3"
    val safeW = (targetWidth.coerceIn(320, 3840) / 2) * 2
    val safeH = (targetHeight.coerceIn(320, 3840) / 2) * 2
    val safeFps = fps.coerceIn(15, 60)
    val safeDivider = (dividerPx.coerceIn(0, 24) / 2) * 2
    val cleanColor = dividerColor.trim().replace(Regex("[^#A-Fa-f0-9]"), "").ifBlank { "#05070d" }
    val proxyFlagPy = if (makeProxy && !proxyRelPathB64.isNullOrBlank()) "True" else "False"
    val proxyB64Val = proxyRelPathB64.orEmpty()
    val startArgPy = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { String.format(Locale.US, "%.3f", it) } ?: "None"
    val endArgPy = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { String.format(Locale.US, "%.3f", it) } ?: "None"

    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
python3 - <<'PYEOF'
import base64, json, os, subprocess, sys, tempfile

src = base64.b64decode('$remotePathB64').decode('utf-8')
out_rel = base64.b64decode('$outputRelPathB64').decode('utf-8')
proxy_rel = base64.b64decode('$proxyB64Val').decode('utf-8') if '$proxyB64Val' else ''
faces_raw = json.loads(base64.b64decode('$facesJsonB64').decode('utf-8') or '[]')
layout = '$cleanLayout'
target_w = $safeW
target_h = $safeH
start_sec = $startArgPy
end_sec = $endArgPy
fps = $safeFps
make_proxy = $proxyFlagPy
divider_color = '$cleanColor'
divider_px = $safeDivider

if not os.path.isfile(src):
    print(f'ERROR: File video tidak ditemukan: {src}')
    sys.exit(1)

valid_faces = []
for f in (faces_raw or []):
    if not isinstance(f, dict):
        continue
    fx = float(f.get('x', 0.0))
    fy = float(f.get('y', 0.0))
    fw = float(f.get('w', 0.0))
    fh = float(f.get('h', 0.0))
    if fw > 0.01 and fh > 0.01:
        valid_faces.append({'x': max(0.0, min(1.0, fx)), 'y': max(0.0, min(1.0, fy)), 'w': max(0.02, min(1.0, fw)), 'h': max(0.02, min(1.0, fh))})

need_panels = 3 if (layout == 'grid-3' and len(valid_faces) >= 3) else 2
if len(valid_faces) < 2:
    print('ERROR: Minimal 2 face bounding boxes diperlukan untuk precomposite_grid.')
    sys.exit(1)
panels = valid_faces[:need_panels]
actual_layout = 'grid-3' if need_panels == 3 else 'grid-2'

app_dir = os.path.expanduser('~/adam-app')
out_abs = os.path.join(app_dir, out_rel)
proxy_abs = os.path.join(app_dir, proxy_rel) if (make_proxy and proxy_rel) else ''
os.makedirs(os.path.dirname(out_abs), exist_ok=True)
if proxy_abs:
    os.makedirs(os.path.dirname(proxy_abs), exist_ok=True)

pr = subprocess.run(
    ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', src],
    capture_output=True, text=True,
)
if pr.returncode != 0:
    print(f'ERROR: ffprobe gagal: {pr.stderr.strip()}')
    sys.exit(1)
pdata = json.loads(pr.stdout or '{}')
streams = pdata.get('streams') or []
vstream = next((s for s in streams if s.get('codec_type') == 'video'), None)
astream = next((s for s in streams if s.get('codec_type') == 'audio'), None)
if not vstream:
    print('ERROR: Stream video tidak ditemukan.')
    sys.exit(1)

src_w = int(vstream.get('width') or 0)
src_h = int(vstream.get('height') or 0)
has_audio = astream is not None
if src_w < 2 or src_h < 2:
    print('ERROR: Dimensi video sumber tidak valid.')
    sys.exit(1)

def parse_rate(rate_str):
    if not rate_str or '/' not in str(rate_str):
        return 0.0
    n, d = str(rate_str).split('/', 1)
    try:
        dn = float(d)
        return float(n) / dn if dn > 0 else 0.0
    except Exception:
        return 0.0

def even(val):
    v = int(val)
    return max(2, v - (v % 2))

def face_crop_expr(face, tile_w, tile_h):
    cx = (face['x'] + face['w'] * 0.5) * src_w
    cy = (face['y'] + face['h'] * 0.48) * src_h
    desired_ar = float(tile_w) / float(max(2, tile_h))
    # Give generous upper-body/headroom framing around each speaker face
    crop_h = max(face['h'] * src_h * 2.55, src_h * 0.52)
    crop_w = crop_h * desired_ar
    if crop_w > src_w:
        crop_w = float(src_w)
        crop_h = crop_w / desired_ar
    if crop_h > src_h:
        crop_h = float(src_h)
        crop_w = crop_h * desired_ar
    cw = min(src_w, even(crop_w))
    ch = min(src_h, even(crop_h))
    ox = int(round(cx - cw * 0.5))
    oy = int(round(cy - ch * 0.44))
    ox = max(0, min(src_w - cw, ox))
    oy = max(0, min(src_h - ch, oy))
    return f"crop={cw}:{ch}:{ox}:{oy},scale={tile_w}:{tile_h}:flags=lanczos,setsar=1"

is_portrait = target_h >= target_w
fc_lines = []
split_labels = ''.join(f'[s{i}]' for i in range(need_panels))
fc_lines.append(f"[0:v]fps={fps},split={need_panels}{split_labels}")

d = even(divider_px) if divider_px > 0 else 0
div_hex = divider_color if divider_color.startswith('#') else ('#' + divider_color)

if actual_layout == 'grid-2':
    if is_portrait:
        tw = even(target_w)
        th = even((target_h - d) // 2)
        fc_lines.append(f"[s0]{face_crop_expr(panels[0], tw, th)}[p0]")
        fc_lines.append(f"[s1]{face_crop_expr(panels[1], tw, th)}[p1]")
        fc_lines.append(f"[p0]pad={tw}:{th + d}:0:0:{div_hex}[p0p]")
        fc_lines.append(f"[p0p][p1]vstack=inputs=2,scale={target_w}:{target_h},format=yuv420p[vout]")
    else:
        tw = even((target_w - d) // 2)
        th = even(target_h)
        fc_lines.append(f"[s0]{face_crop_expr(panels[0], tw, th)}[p0]")
        fc_lines.append(f"[s1]{face_crop_expr(panels[1], tw, th)}[p1]")
        fc_lines.append(f"[p0]pad={tw + d}:{th}:0:0:{div_hex}[p0p]")
        fc_lines.append(f"[p0p][p1]hstack=inputs=2,scale={target_w}:{target_h},format=yuv420p[vout]")
else:
    if is_portrait:
        top_w = even((target_w - d) // 2)
        top_h = even((target_h - d) // 2)
        bot_w = even(target_w)
        bot_h = even(target_h - top_h - d)
        fc_lines.append(f"[s0]{face_crop_expr(panels[0], top_w, top_h)}[p0]")
        fc_lines.append(f"[s1]{face_crop_expr(panels[1], top_w, top_h)}[p1]")
        fc_lines.append(f"[s2]{face_crop_expr(panels[2], bot_w, bot_h)}[p2]")
        fc_lines.append(f"[p0]pad={top_w + d}:{top_h}:0:0:{div_hex}[p0p]")
        fc_lines.append(f"[p0p][p1]hstack=inputs=2,scale={target_w}:{top_h},pad={target_w}:{top_h + d}:0:0:{div_hex}[toprow]")
        fc_lines.append(f"[toprow][p2]vstack=inputs=2,scale={target_w}:{target_h},format=yuv420p[vout]")
    else:
        col_w = even((target_w - d * 2) // 3)
        col_h = even(target_h)
        fc_lines.append(f"[s0]{face_crop_expr(panels[0], col_w, col_h)}[p0]")
        fc_lines.append(f"[s1]{face_crop_expr(panels[1], col_w, col_h)}[p1]")
        fc_lines.append(f"[s2]{face_crop_expr(panels[2], col_w, col_h)}[p2]")
        fc_lines.append(f"[p0]pad={col_w + d}:{col_h}:0:0:{div_hex}[p0p]")
        fc_lines.append(f"[p1]pad={col_w + d}:{col_h}:0:0:{div_hex}[p1p]")
        fc_lines.append(f"[p0p][p1p][p2]hstack=inputs=3,scale={target_w}:{target_h},format=yuv420p[vout]")

if has_audio:
    fc_lines.append("[0:a]aresample=48000[aout]")

fd, fc_path = tempfile.mkstemp(prefix='adam_grid_fc_', suffix='.txt')
with os.fdopen(fd, 'w', encoding='utf-8') as f:
    f.write(';\n'.join(fc_lines))

try:
    cmd = ['ffmpeg', '-y', '-v', 'error']
    if start_sec is not None and start_sec > 0.0:
        cmd += ['-ss', f'{start_sec:.3f}']
    if end_sec is not None and (start_sec is None or end_sec > start_sec):
        dur = end_sec - (start_sec or 0.0)
        cmd += ['-t', f'{dur:.3f}']
    cmd += ['-i', src, '-filter_complex_script', fc_path, '-map', '[vout]']
    if has_audio:
        cmd += ['-map', '[aout]']
    cmd += [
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
        print(f'ERROR: ffmpeg precomposite_grid gagal: {run.stderr.strip()}')
        sys.exit(1)

    proxy_size = None
    if make_proxy and proxy_abs:
        pcmd = [
            'ffmpeg', '-y', '-v', 'error', '-i', out_abs,
            '-vf', "scale='trunc(min(480,iw)/2)*2':-2,format=yuv420p",
            '-c:v', 'libx264', '-preset', 'ultrafast', '-crf', '27',
            '-g', str(fps), '-keyint_min', str(fps), '-sc_threshold', '0',
            '-maxrate', '900k', '-bufsize', '1800k',
            '-movflags', '+faststart',
        ]
        if has_audio:
            pcmd += ['-c:a', 'aac', '-b:a', '64k']
        else:
            pcmd += ['-an']
        pcmd.append(proxy_abs)
        prun = subprocess.run(pcmd, capture_output=True, text=True)
        if prun.returncode == 0 and os.path.isfile(proxy_abs):
            proxy_size = os.path.getsize(proxy_abs)
        else:
            proxy_rel = ''
            proxy_size = None

    opr = subprocess.run(
        ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', out_abs],
        capture_output=True, text=True,
    )
    odata = json.loads(opr.stdout or '{}') if opr.returncode == 0 else {}
    ofmt = odata.get('format') or {}
    ostreams = odata.get('streams') or []
    ov = next((s for s in ostreams if s.get('codec_type') == 'video'), None) or {}
    oa = next((s for s in ostreams if s.get('codec_type') == 'audio'), None)
    out_dur = float(ofmt.get('duration') or ov.get('duration') or 0.0)
    out_fps = round(parse_rate(ov.get('avg_frame_rate')) or float(fps), 3)

    res = {
        'outputRelPath': out_rel,
        'outputSizeBytes': os.path.getsize(out_abs),
        'durationSec': round(out_dur, 3),
        'width': int(ov.get('width') or target_w),
        'height': int(ov.get('height') or target_h),
        'fps': out_fps,
        'hasAudio': oa is not None,
        'proxyRelPath': proxy_rel if proxy_size is not None else None,
        'proxySizeBytes': proxy_size,
        'colorGradeBaked': False,
    }
    print('$CLIP_START_MARKER')
    print(json.dumps(res, ensure_ascii=False))
    print('$CLIP_END_MARKER')
finally:
    if os.path.exists(fc_path):
        try:
            os.remove(fc_path)
        except Exception:
            pass
PYEOF
""".trimIndent()
}

suspend fun DaytonaClient.precompositeGridInSandbox(
    sandboxId: String,
    remotePath: String,
    outputRelPath: String,
    faces: List<FaceBox>,
    layout: String = "grid-3",
    targetWidth: Int = 1080,
    targetHeight: Int = 1920,
    startSec: Double? = null,
    endSec: Double? = null,
    fps: Int = 30,
    makeProxy: Boolean = true,
    proxyRelPath: String? = null,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaClipCutResult> {
    if (faces.size < 2) {
        return Result.failure(IllegalArgumentException("Minimal 2 koordinat wajah (faces[]) diperlukan untuk precomposite_grid."))
    }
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
    val facesJson = JSONArray().apply {
        for (face in faces.take(3)) {
            put(
                JSONObject()
                    .put("x", round3(face.x))
                    .put("y", round3(face.y))
                    .put("w", round3(face.w))
                    .put("h", round3(face.h)),
            )
        }
    }.toString()
    val enc = Base64.getEncoder()
    val script = buildGridPrecompositeScript(
        remotePathB64 = enc.encodeToString(validatedSrc.toByteArray(StandardCharsets.UTF_8)),
        outputRelPathB64 = enc.encodeToString(cleanOutRel.toByteArray(StandardCharsets.UTF_8)),
        proxyRelPathB64 = cleanProxyRel?.let { enc.encodeToString(it.toByteArray(StandardCharsets.UTF_8)) },
        facesJsonB64 = enc.encodeToString(facesJson.toByteArray(StandardCharsets.UTF_8)),
        layout = layout,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        startSec = startSec,
        endSec = endSec,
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
            onProgressOutput = onProgressOutput,
        )
        if (exec.exitCode != 0) {
            val summary = extractScriptErrorSummary(exec.output, maxChars = 1000)
            error("Proses precomposite_grid keluar dengan exit ${exec.exitCode}: $summary")
        }
        parseClipCutOutput(exec.output).getOrThrow()
    }
}
