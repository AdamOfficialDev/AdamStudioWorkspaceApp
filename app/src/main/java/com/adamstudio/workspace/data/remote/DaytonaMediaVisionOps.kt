package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

private const val SCENES_START_MARKER = "__ADAM_SCENES_START__"
private const val SCENES_END_MARKER = "__ADAM_SCENES_END__"
private const val FACES_START_MARKER = "__ADAM_FACES_START__"
private const val FACES_END_MARKER = "__ADAM_FACES_END__"

private const val BLAZEFACE_MODEL_URL =
    "https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite"

data class SceneCutInterval(
    val index: Int,
    val startSec: Double,
    val endSec: Double,
    val durationSec: Double,
    val startFrame: Int,
    val endFrame: Int,
)

data class DaytonaSceneDetectResult(
    val remotePath: String,
    val detector: String,
    val threshold: Double,
    val durationSec: Double,
    val scenes: List<SceneCutInterval>,
) {
    val cutTimesSec: List<Double>
        get() = if (scenes.size <= 1) emptyList() else scenes.drop(1).map { it.startSec }
}

data class FaceBox(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
    val confidence: Double = 0.0,
)

data class FaceTrackSample(
    val timeSec: Double,
    val focusX: Double,
    val focusY: Double,
    val faceWidthNorm: Double,
    val confidence: Double,
    val faceCount: Int,
    val detected: Boolean,
    val faces: List<FaceBox> = emptyList(),
)

data class ReframeKeyframe(
    val timeSec: Double,
    val focusX: Double,
    val focusY: Double,
    val confidence: Double,
    val faceCount: Int = 1,
    val faces: List<FaceBox> = emptyList(),
)

data class WideShotRange(
    val startSec: Double,
    val endSec: Double,
    val maxFaceCount: Int,
    val avgFaceCount: Double,
)

data class DaytonaFaceTrackRawResult(
    val remotePath: String,
    val backend: String,
    val sampleFps: Double,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val samples: List<FaceTrackSample>,
)

data class DaytonaFaceTrackResult(
    val remotePath: String,
    val backend: String,
    val sampleFps: Double,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val sampleCount: Int,
    val detectedCount: Int,
    val keyframes: List<ReframeKeyframe>,
    val wideShotRanges: List<WideShotRange> = emptyList(),
    val dominantObjectFit: String = "cover",
    val recommendedWideShotLayout: String = "contain",
)

/**
 * Recommends a multi-speaker wide-shot presentation layout for portrait/cropped outputs:
 * - `'grid-3'` when any sustained wide-shot shows 3+ speakers at once
 * - `'grid-2'` when sustained wide-shots show 2 speakers at once
 * - `'contain'` when no multi-speaker wide-shots are present
 */
fun resolveRecommendedWideShotLayout(wideShotRanges: List<WideShotRange>): String {
    if (wideShotRanges.isEmpty()) return "contain"
    val peak = wideShotRanges.maxOf { it.maxFaceCount }
    return when {
        peak >= 3 -> "grid-3"
        peak == 2 -> "grid-2"
        else -> "contain"
    }
}

private fun round3v(value: Double): Double = (value * 1000.0).roundToLong() / 1000.0

private fun fmtV(value: Double, decimals: Int = 3): String =
    String.format(Locale.US, "%.${decimals}f", value)

/**
 * Smooths raw MediaPipe face-track samples into compact, jitter-free auto-reframe keyframes:
 * - Holds the last known focus on missed/low-confidence frames (no violent snap-back on blinks).
 * - Applies a deadzone so tiny micro-movements don't cause seasick camera drift.
 * - Uses exponential moving average (EMA) outside the deadzone for smooth pans.
 * - Snaps immediately across known [sceneCutTimesSec] with a hold pair `(cut - 0.001, sample)`
 *   so speaker angle switches cut crisply instead of panning slowly over empty background.
 * - Decimates redundant keyframes whose delta is below [minKeyframeDelta].
 */
fun smoothFaceTrackKeyframes(
    samples: List<FaceTrackSample>,
    emaAlpha: Double = 0.24,
    deadzoneX: Double = 0.045,
    deadzoneY: Double = 0.06,
    sceneCutTimesSec: List<Double> = emptyList(),
    minKeyframeDelta: Double = 0.015,
    minConfidence: Double = 0.35,
    defaultFocusX: Double = 0.5,
    defaultFocusY: Double = 0.38,
): List<ReframeKeyframe> {
    val defX = defaultFocusX.coerceIn(0.08, 0.92)
    val defY = defaultFocusY.coerceIn(0.12, 0.85)
    if (samples.isEmpty()) {
        return listOf(ReframeKeyframe(0.0, round3v(defX), round3v(defY), 0.0))
    }

    val sorted = samples.sortedBy { it.timeSec }
    val validDetections = sorted.filter {
        it.detected && it.confidence >= minConfidence && it.focusX.isFinite() && it.focusY.isFinite()
    }
    if (validDetections.isEmpty()) {
        return listOf(ReframeKeyframe(round3v(max(0.0, sorted.first().timeSec)), round3v(defX), round3v(defY), 0.0))
    }

    val alpha = emaAlpha.coerceIn(0.05, 1.0)
    val dzX = deadzoneX.coerceIn(0.0, 0.25)
    val dzY = deadzoneY.coerceIn(0.0, 0.25)
    val minDelta = minKeyframeDelta.coerceIn(0.001, 0.1)
    val cuts = sceneCutTimesSec.filter { it.isFinite() && it > 0.0 }.sorted()

    // Initialize at the first detected face (or default if far away from t=0)
    val firstDet = validDetections.first()
    var curX = firstDet.focusX.coerceIn(0.08, 0.92)
    var curY = firstDet.focusY.coerceIn(0.12, 0.85)
    var curConf = firstDet.confidence.coerceIn(0.0, 1.0)
    var curFaceCount = firstDet.faceCount.coerceAtLeast(1)
    var curFaces = firstDet.faces.take(4)
    var prevTime = sorted.first().timeSec

    val out = ArrayList<ReframeKeyframe>(min(sorted.size + cuts.size, 64))
    out.add(ReframeKeyframe(round3v(max(0.0, prevTime)), round3v(curX), round3v(curY), round3v(curConf), curFaceCount, curFaces))

    var cutIdx = 0
    while (cutIdx < cuts.size && cuts[cutIdx] <= prevTime) {
        cutIdx += 1
    }
    var pendingSnapAfterCut: Double? = null

    for (i in 1 until sorted.size) {
        val s = sorted[i]
        val t = max(prevTime, s.timeSec)
        val isLast = i == sorted.lastIndex

        while (cutIdx < cuts.size && cuts[cutIdx] <= t) {
            pendingSnapAfterCut = cuts[cutIdx]
            cutIdx += 1
        }

        val isValid = s.detected && s.confidence >= minConfidence && s.focusX.isFinite() && s.focusY.isFinite()
        if (isValid) {
            val rawX = s.focusX.coerceIn(0.08, 0.92)
            val rawY = s.focusY.coerceIn(0.12, 0.85)
            curConf = s.confidence.coerceIn(0.0, 1.0)
            curFaceCount = s.faceCount.coerceAtLeast(1)
            curFaces = s.faces.take(4)

            val crossedCut = pendingSnapAfterCut
            if (crossedCut != null) {
                // Emit a 1ms hold/snap pair right at the scene cut so the new shot is framed immediately without ramping across the cut.
                val lastKf = out.last()
                val snapTarget = crossedCut.coerceIn(lastKf.timeSec + 0.001, max(lastKf.timeSec + 0.001, t))
                val holdT = round3v(max(lastKf.timeSec, snapTarget - 0.001))
                val snapT = round3v(max(holdT + 0.001, snapTarget))
                if (holdT > lastKf.timeSec + 0.0005) {
                    out.add(ReframeKeyframe(holdT, round3v(curX), round3v(curY), round3v(lastKf.confidence), lastKf.faceCount, lastKf.faces))
                }
                curX = rawX
                curY = rawY
                out.add(ReframeKeyframe(snapT, round3v(curX), round3v(curY), round3v(curConf), curFaceCount, curFaces))
                pendingSnapAfterCut = null
                prevTime = t
                continue
            }

            val dx = rawX - curX
            val dy = rawY - curY
            if (abs(dx) > dzX) {
                curX = (curX + alpha * dx).coerceIn(0.08, 0.92)
            }
            if (abs(dy) > dzY) {
                curY = (curY + alpha * dy).coerceIn(0.12, 0.85)
            }
        }

        val last = out.last()
        val movedEnough = max(abs(curX - last.focusX), abs(curY - last.focusY)) >= minDelta
        val faceCountChanged = curFaceCount != last.faceCount
        val multiFaceShifted = curFaceCount >= 2 && curFaces.size == last.faces.size && curFaces.zip(last.faces).any { (a, b) ->
            max(abs(a.x - b.x), abs(a.y - b.y)) >= 0.06
        }
        if ((movedEnough || faceCountChanged || multiFaceShifted || (isLast && t > last.timeSec)) && t > last.timeSec) {
            out.add(ReframeKeyframe(round3v(t), round3v(curX), round3v(curY), round3v(curConf), curFaceCount, curFaces))
        }
        prevTime = t
    }

    return out
}

/**
 * Detects multi-speaker wide-shot time ranges (`faceCount >= minFaces`) so vertical outputs
 * (e.g. 9:16) automatically switch to `objectFit: 'contain'` and avoid cropping speakers at
 * the edges. Never merges spans across known [sceneCutTimesSec], and snaps whole shots
 * cleanly to cut boundaries when >= 50% of valid frames in that shot show multiple faces.
 */
fun detectWideShotRanges(
    samples: List<FaceTrackSample>,
    durationSec: Double = 0.0,
    sceneCutTimesSec: List<Double> = emptyList(),
    minFaces: Int = 2,
    minDurationSec: Double = 0.35,
    minConfidence: Double = 0.35,
    mergeGapSec: Double = 0.45,
): List<WideShotRange> {
    if (samples.isEmpty()) return emptyList()
    val sorted = samples.sortedBy { it.timeSec }
    val safeMinFaces = minFaces.coerceAtLeast(2)
    val safeMinDur = minDurationSec.coerceAtLeast(0.0)
    val safeGap = mergeGapSec.coerceAtLeast(0.0)
    val firstT = max(0.0, sorted.first().timeSec)
    val inferredEnd = max(durationSec, sorted.last().timeSec)
    val cuts = sceneCutTimesSec
        .filter { it.isFinite() && it > firstT && it < inferredEnd }
        .sorted()
        .distinct()

    val sampleStep = if (sorted.size >= 2) {
        val diffs = sorted.zipWithNext { a, b -> b.timeSec - a.timeSec }.filter { it > 0.01 }.sorted()
        diffs.getOrNull(diffs.size / 2) ?: 0.33
    } else {
        0.5
    }
    val halfStep = sampleStep * 0.5

    val shotBounds = ArrayList<Pair<Double, Double>>(cuts.size + 1)
    var bStart = 0.0
    for (cut in cuts) {
        if (cut > bStart + 0.05) {
            shotBounds.add(bStart to cut)
            bStart = cut
        }
    }
    val tailEnd = max(bStart, inferredEnd)
    shotBounds.add(bStart to tailEnd)

    val soloWidths = sorted
        .filter { it.detected && it.confidence >= minConfidence && it.faceCount == 1 && it.faceWidthNorm > 0.01 }
        .map { it.faceWidthNorm }
        .sorted()
    val soloBaselineWidth = if (soloWidths.size >= 4) {
        soloWidths[soloWidths.size * 3 / 4]
    } else {
        0.0
    }

    val out = mutableListOf<WideShotRange>()
    for ((idx, bound) in shotBounds.withIndex()) {
        val (shotStart, shotEnd) = bound
        val isLastShot = idx == shotBounds.lastIndex
        val shotSamples = sorted.filter { s ->
            s.timeSec >= shotStart - 0.001 && (if (isLastShot) s.timeSec <= shotEnd + 0.001 else s.timeSec < shotEnd)
        }
        val valid = shotSamples.filter { it.detected && it.confidence >= minConfidence }
        if (valid.isEmpty()) continue
        val multiValid = valid.filter { it.faceCount >= safeMinFaces }
        if (multiValid.isEmpty()) {
            // Distant wide-table shot fallback: only 1 speaker faces camera, yet face size is far smaller than close-ups
            val shotWidths = valid.map { it.faceWidthNorm }.filter { it > 0.01 }.sorted()
            val shotMedianWidth = if (shotWidths.isNotEmpty()) shotWidths[shotWidths.size / 2] else 1.0
            val shotMaxWidth = shotWidths.maxOrNull() ?: 1.0
            val isDistantWideShot =
                cuts.isNotEmpty() &&
                    soloBaselineWidth >= 0.16 &&
                    valid.size >= 2 &&
                    (shotEnd - shotStart) >= max(safeMinDur, 1.0) &&
                    shotMaxWidth <= 0.145 &&
                    shotMedianWidth <= soloBaselineWidth * 0.65
            if (isDistantWideShot && shotEnd > shotStart) {
                val avg = valid.map { it.faceCount }.average()
                out.add(
                    WideShotRange(
                        startSec = round3v(shotStart),
                        endSec = round3v(shotEnd),
                        maxFaceCount = valid.maxOf { it.faceCount },
                        avgFaceCount = round3v(avg),
                    ),
                )
            }
            continue
        }

        val hasCutBoundaries = cuts.isNotEmpty()
        val majorityMulti = multiValid.size * 2 >= valid.size && (multiValid.size >= 2 || valid.size == 1)
        if (hasCutBoundaries && majorityMulti && shotEnd > shotStart) {
            val avg = multiValid.map { it.faceCount }.average()
            out.add(
                WideShotRange(
                    startSec = round3v(shotStart),
                    endSec = round3v(shotEnd),
                    maxFaceCount = multiValid.maxOf { it.faceCount },
                    avgFaceCount = round3v(avg),
                ),
            )
            continue
        }

        // Fallback: cluster consecutive multi-face spans within the shot.
        val rawSpans = mutableListOf<MutableList<FaceTrackSample>>()
        for (s in multiValid) {
            val prev = rawSpans.lastOrNull()
            if (prev != null && (s.timeSec - prev.last().timeSec) <= max(safeGap, sampleStep * 1.6)) {
                prev.add(s)
            } else {
                rawSpans.add(mutableListOf(s))
            }
        }
        for (span in rawSpans) {
            val rawStart = max(shotStart, span.first().timeSec - halfStep)
            val rawEnd = min(shotEnd, span.last().timeSec + halfStep)
            val dur = rawEnd - rawStart
            if (dur + 1e-6 >= safeMinDur || (span.size == 1 && shotSamples.size == 1)) {
                val avg = span.map { it.faceCount }.average()
                out.add(
                    WideShotRange(
                        startSec = round3v(rawStart),
                        endSec = round3v(max(rawStart + 0.1, rawEnd)),
                        maxFaceCount = span.maxOf { it.faceCount },
                        avgFaceCount = round3v(avg),
                    ),
                )
            }
        }
    }

    return out
}

fun resolveDominantObjectFit(
    wideShotRanges: List<WideShotRange>,
    durationSec: Double,
    thresholdFraction: Double = 0.6,
): String {
    if (wideShotRanges.isEmpty() || durationSec <= 0.0) return "cover"
    val wideTotal = wideShotRanges.sumOf { max(0.0, it.endSec - it.startSec) }
    return if (wideTotal / durationSec >= thresholdFraction) "contain" else "cover"
}

fun buildEnsureVisionVenvSnippet(
    packages: List<String>,
    importCheck: String,
    failIfMissing: Boolean = true,
): String {
    val pkgArgs = packages.joinToString(" ") { p -> p.filter { it.isLetterOrDigit() || it in setOf('-', '_', '.', '=', '>', '<') } }
    val failBlock = if (failIfMissing) {
        """
if [ -z "${'$'}VISION_PY" ]; then
  echo "ERROR: Gagal memasang dependensi Python vision ($pkgArgs) di sandbox."
  exit 1
fi"""
    } else {
        ""
    }
    return """
VISION_VENV="${'$'}HOME/.adam-vision-venv"
VISION_PY=""
if [ -x "${'$'}VISION_VENV/bin/python" ] && "${'$'}VISION_VENV/bin/python" -c "$importCheck" >/dev/null 2>&1; then
  VISION_PY="${'$'}VISION_VENV/bin/python"
elif python3 -c "$importCheck" >/dev/null 2>&1; then
  VISION_PY="python3"
else
  if [ ! -x "${'$'}VISION_VENV/bin/python" ]; then
    if ! python3 -m venv "${'$'}VISION_VENV" >/dev/null 2>&1; then
      if command -v apt-get >/dev/null 2>&1; then
        if [ "${'$'}(id -u)" = "0" ]; then
          apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-venv python3-pip >/dev/null 2>&1 || true
        elif command -v sudo >/dev/null 2>&1; then
          sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-venv python3-pip >/dev/null 2>&1 || true
        fi
        python3 -m venv "${'$'}VISION_VENV" >/dev/null 2>&1 || true
      fi
    fi
  fi
  if [ -x "${'$'}VISION_VENV/bin/pip" ]; then
    echo "Installing vision packages ($pkgArgs) into sandbox venv..."
    "${'$'}VISION_VENV/bin/pip" install --quiet --no-cache-dir $pkgArgs 2>&1 || true
    if "${'$'}VISION_VENV/bin/python" -c "$importCheck" >/dev/null 2>&1; then
      VISION_PY="${'$'}VISION_VENV/bin/python"
    fi
  fi
  if [ -z "${'$'}VISION_PY" ]; then
    echo "Installing vision packages ($pkgArgs) via user pip fallback..."
    python3 -m pip install --user --break-system-packages --quiet --no-cache-dir $pkgArgs 2>&1 \
      || python3 -m pip install --user --quiet --no-cache-dir $pkgArgs 2>&1 || true
    if python3 -c "$importCheck" >/dev/null 2>&1; then
      VISION_PY="python3"
    fi
  fi
fi$failBlock
""".trimIndent()
}

fun buildSceneDetectScript(
    remotePathB64: String,
    threshold: Double = 27.0,
    minSceneLenSec: Double = 0.6,
    startSec: Double? = null,
    endSec: Double? = null,
    downscale: Int = 2,
): String {
    val cleanB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val clampedThr = threshold.coerceIn(5.0, 90.0)
    val clampedMinLen = minSceneLenSec.coerceIn(0.15, 30.0)
    val clampedDown = downscale.coerceIn(1, 6)
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { fmtV(it, 3) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { fmtV(it, 3) }.orEmpty()
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
${buildEnsureVisionVenvSnippet(listOf("scenedetect", "opencv-python-headless"), "import scenedetect, cv2", failIfMissing = false)}
RUN_PY="${'$'}{VISION_PY:-python3}"
export ADAM_PATH_B64='$cleanB64'
export ADAM_SCENE_THR='${fmtV(clampedThr, 2)}'
export ADAM_MIN_SCENE_SEC='${fmtV(clampedMinLen, 3)}'
export ADAM_DOWNSCALE='$clampedDown'
export ADAM_START_SEC='$startStr'
export ADAM_END_SEC='$endStr'
"${'$'}RUN_PY" - <<'PYEOF'
import base64, json, os, re, subprocess, sys

path = base64.b64decode(os.environ['ADAM_PATH_B64']).decode('utf-8')
threshold = float(os.environ['ADAM_SCENE_THR'])
min_scene_sec = float(os.environ['ADAM_MIN_SCENE_SEC'])
downscale = int(os.environ['ADAM_DOWNSCALE'])
start_raw = os.environ['ADAM_START_SEC'].strip()
end_raw = os.environ['ADAM_END_SEC'].strip()
start_sec = float(start_raw) if start_raw else 0.0
end_sec = float(end_raw) if end_raw else None

if not os.path.isfile(path):
    print(f'ERROR: File video tidak ditemukan: {path}')
    sys.exit(1)

if end_sec is not None and end_sec <= start_sec:
    print('ERROR: endSec harus lebih besar dari startSec.')
    sys.exit(1)

def probe_dur_fps(p):
    pr = subprocess.run(
        ['ffprobe', '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', p],
        capture_output=True, text=True,
    )
    if pr.returncode != 0:
        return 0.0, 30.0
    d = json.loads(pr.stdout or '{}')
    fmt = d.get('format') or {}
    vs = next((s for s in (d.get('streams') or []) if s.get('codec_type') == 'video'), None) or {}
    dur = float(fmt.get('duration') or vs.get('duration') or 0.0)
    rate_str = str(vs.get('avg_frame_rate') or '30/1')
    fps = 30.0
    if '/' in rate_str:
        a, b = rate_str.split('/', 1)
        try:
            den = float(b)
            fps = float(a) / den if den > 0 else 30.0
        except Exception:
            fps = 30.0
    else:
        try:
            fps = float(rate_str)
        except Exception:
            fps = 30.0
    return dur, (fps if fps > 1.0 else 30.0)

total_dur, src_fps = probe_dur_fps(path)
eff_end = min(end_sec, total_dur) if (end_sec is not None and total_dur > 0) else (end_sec if end_sec is not None else total_dur)
scenes = []
detector_used = 'pyscenedetect'

try:
    from scenedetect import open_video, SceneManager, ContentDetector
    video = open_video(path)
    fps = float(getattr(video, 'frame_rate', src_fps) or src_fps)
    if fps <= 1.0:
        fps = src_fps
    min_frames = max(1, int(round(min_scene_sec * fps)))
    sm = SceneManager()
    sm.downscale = downscale
    sm.add_detector(ContentDetector(threshold=threshold, min_scene_len=min_frames))
    if start_sec > 0.0:
        video.seek(start_sec)
    if eff_end is not None and eff_end > start_sec:
        sm.detect_scenes(video=video, end_time=eff_end)
    else:
        sm.detect_scenes(video=video)
    raw_list = sm.get_scene_list(start_in_scene=True)
    for idx, (s_tc, e_tc) in enumerate(raw_list):
        ss = max(start_sec, float(s_tc.get_seconds()))
        es = float(e_tc.get_seconds())
        if eff_end is not None and eff_end > 0:
            es = min(es, eff_end)
        if es - ss >= 0.05:
            scenes.append({
                'index': idx,
                'startSec': round(ss, 3),
                'endSec': round(es, 3),
                'durationSec': round(es - ss, 3),
                'startFrame': int(round(ss * fps)),
                'endFrame': int(round(es * fps)),
            })
except Exception as py_err:
    # Honest pixel-difference fallback using FFmpeg select=gt(scene,...)
    detector_used = 'ffmpeg-select-fallback'
    ff_thr = max(0.08, min(0.75, threshold / 90.0))
    cmd = ['ffmpeg', '-hide_banner', '-nostats']
    if start_sec > 0.0:
        cmd += ['-ss', f'{start_sec:.3f}']
    cmd += ['-i', path]
    if eff_end is not None and eff_end > start_sec:
        cmd += ['-t', f'{eff_end - start_sec:.3f}']
    cmd += ['-vf', f"select='gt(scene,{ff_thr:.3f})',showinfo", '-f', 'null', '-']
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0 and not proc.stderr:
        print(f'ERROR: PySceneDetect gagal ({py_err}) dan fallback FFmpeg gagal.')
        sys.exit(1)
    pts_re = re.compile(r'pts_time:([0-9.]+)')
    cuts = []
    for line in (proc.stderr or '').splitlines():
        m = pts_re.search(line)
        if m:
            t_abs = start_sec + float(m.group(1))
            if (t_abs - start_sec) >= min_scene_sec and (not cuts or (t_abs - cuts[-1]) >= min_scene_sec):
                cuts.append(round(t_abs, 3))
    bound_end = eff_end if (eff_end is not None and eff_end > start_sec) else total_dur
    points = [start_sec] + [c for c in cuts if c < bound_end - 0.05] + ([bound_end] if bound_end > start_sec else [])
    for idx in range(max(0, len(points) - 1)):
        ss, es = points[idx], points[idx + 1]
        if es - ss >= 0.05:
            scenes.append({
                'index': idx,
                'startSec': round(ss, 3),
                'endSec': round(es, 3),
                'durationSec': round(es - ss, 3),
                'startFrame': int(round(ss * src_fps)),
                'endFrame': int(round(es * src_fps)),
            })

if not scenes and eff_end is not None and eff_end > start_sec:
    scenes.append({
        'index': 0,
        'startSec': round(start_sec, 3),
        'endSec': round(eff_end, 3),
        'durationSec': round(eff_end - start_sec, 3),
        'startFrame': int(round(start_sec * src_fps)),
        'endFrame': int(round(eff_end * src_fps)),
    })

out = {
    'remotePath': path,
    'detector': detector_used,
    'threshold': threshold,
    'durationSec': round(total_dur, 3),
    'scenes': scenes,
}
print('$SCENES_START_MARKER')
print(json.dumps(out, ensure_ascii=False))
print('$SCENES_END_MARKER')
PYEOF
""".trimIndent()
}

fun buildFaceTrackScript(
    remotePathB64: String,
    sampleFps: Double = 3.0,
    startSec: Double? = null,
    endSec: Double? = null,
    minConfidence: Double = 0.5,
    maxWidth: Int = 480,
): String {
    val cleanB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val clampedFps = sampleFps.coerceIn(0.5, 10.0)
    val clampedConf = minConfidence.coerceIn(0.15, 0.95)
    val clampedMaxW = maxWidth.coerceIn(160, 960)
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { fmtV(it, 3) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { fmtV(it, 3) }.orEmpty()
    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
${buildEnsureVisionVenvSnippet(listOf("mediapipe", "opencv-python-headless"), "import mediapipe, cv2", failIfMissing = true)}
export ADAM_PATH_B64='$cleanB64'
export ADAM_SAMPLE_FPS='${fmtV(clampedFps, 2)}'
export ADAM_MIN_CONF='${fmtV(clampedConf, 2)}'
export ADAM_MAX_WIDTH='$clampedMaxW'
export ADAM_START_SEC='$startStr'
export ADAM_END_SEC='$endStr'
export ADAM_MODEL_URL='$BLAZEFACE_MODEL_URL'
"${'$'}VISION_PY" - <<'PYEOF'
import base64, json, os, sys, urllib.request
import cv2
import mediapipe as mp

path = base64.b64decode(os.environ['ADAM_PATH_B64']).decode('utf-8')
sample_fps = float(os.environ['ADAM_SAMPLE_FPS'])
min_conf = float(os.environ['ADAM_MIN_CONF'])
max_width = int(os.environ['ADAM_MAX_WIDTH'])
start_raw = os.environ['ADAM_START_SEC'].strip()
end_raw = os.environ['ADAM_END_SEC'].strip()
model_url = os.environ['ADAM_MODEL_URL']
start_sec = float(start_raw) if start_raw else 0.0
end_sec = float(end_raw) if end_raw else None

if not os.path.isfile(path):
    print(f'ERROR: File video tidak ditemukan: {path}')
    sys.exit(1)

if end_sec is not None and end_sec <= start_sec:
    print('ERROR: endSec harus lebih besar dari startSec.')
    sys.exit(1)

cap = cv2.VideoCapture(path)
if not cap.isOpened():
    print(f'ERROR: OpenCV gagal membuka video: {path}')
    sys.exit(1)

src_fps = float(cap.get(cv2.CAP_PROP_FPS) or 30.0)
if src_fps <= 1.0 or src_fps > 240.0:
    src_fps = 30.0
frame_count = int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)
orig_w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH) or 0)
orig_h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT) or 0)
duration_sec = (frame_count / src_fps) if frame_count > 0 else 0.0

model_dir = os.path.expanduser('~/.adam-cache/models')
os.makedirs(model_dir, exist_ok=True)
model_path = os.path.join(model_dir, 'blaze_face_short_range.tflite')

backend = ''
tasks_detector = None
legacy_detector = None

try:
    if not os.path.isfile(model_path) or os.path.getsize(model_path) < 10_000:
        req = urllib.request.Request(model_url, headers={'User-Agent': 'AdamStudio/1.0'})
        with urllib.request.urlopen(req, timeout=25) as resp, open(model_path + '.tmp', 'wb') as out_f:
            out_f.write(resp.read())
        os.replace(model_path + '.tmp', model_path)
    from mediapipe.tasks import python as mp_python
    from mediapipe.tasks.python import vision as mp_vision
    opts = mp_vision.FaceDetectorOptions(
        base_options=mp_python.BaseOptions(model_asset_path=model_path),
        running_mode=mp_vision.RunningMode.IMAGE,
        min_detection_confidence=min_conf,
    )
    tasks_detector = mp_vision.FaceDetector.create_from_options(opts)
    backend = 'mediapipe-tasks-blazeface'
except Exception as tasks_err:
    if hasattr(mp, 'solutions') and hasattr(mp.solutions, 'face_detection'):
        legacy_detector = mp.solutions.face_detection.FaceDetection(
            model_selection=1,
            min_detection_confidence=min_conf,
        )
        backend = 'mediapipe-solutions-legacy'
    else:
        cap.release()
        print(f'ERROR: MediaPipe FaceDetector gagal diinisialisasi: {tasks_err}')
        sys.exit(1)

def detect_faces_norm(rgb):
    h, w = rgb.shape[:2]
    if w <= 0 or h <= 0:
        return []
    found = []
    if tasks_detector is not None:
        mp_img = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
        res = tasks_detector.detect(mp_img)
        for det in (res.detections or []):
            bb = det.bounding_box
            score = float(det.categories[0].score) if det.categories else min_conf
            cx = (bb.origin_x + bb.width * 0.5) / float(w)
            cy = (bb.origin_y + bb.height * 0.42) / float(h)
            ox = bb.origin_x / float(w)
            oy = bb.origin_y / float(h)
            wn = bb.width / float(w)
            hn = bb.height / float(h)
            if wn > 0.01 and hn > 0.01:
                found.append((
                    max(0.0, min(1.0, cx)),
                    max(0.0, min(1.0, cy)),
                    wn,
                    hn,
                    score,
                    max(0.0, min(1.0, ox)),
                    max(0.0, min(1.0, oy)),
                ))
    elif legacy_detector is not None:
        res = legacy_detector.process(rgb)
        for det in (res.detections or []):
            rbb = det.location_data.relative_bounding_box
            score = float(det.score[0]) if det.score else min_conf
            cx = rbb.xmin + rbb.width * 0.5
            cy = rbb.ymin + rbb.height * 0.42
            ox = rbb.xmin
            oy = rbb.ymin
            wn = rbb.width
            hn = rbb.height
            if wn > 0.01 and hn > 0.01:
                found.append((
                    max(0.0, min(1.0, cx)),
                    max(0.0, min(1.0, cy)),
                    wn,
                    hn,
                    score,
                    max(0.0, min(1.0, ox)),
                    max(0.0, min(1.0, oy)),
                ))
    return found

try:
    step = max(1, int(round(src_fps / sample_fps)))
    start_frame = max(0, int(round(start_sec * src_fps)))
    if start_frame > 0:
        cap.set(cv2.CAP_PROP_POS_FRAMES, start_frame)
    cur_frame = start_frame
    eff_end = end_sec if end_sec is not None else (duration_sec if duration_sec > 0 else 3600.0)
    prev_cx = None
    samples = []

    while True:
        t_sec = cur_frame / src_fps
        if t_sec > eff_end + 0.001:
            break
        ret, frame = cap.read()
        if not ret:
            break
        if orig_w == 0:
            orig_h, orig_w = frame.shape[:2]
        fh, fw = frame.shape[:2]
        if fw > max_width:
            scale = max_width / float(fw)
            frame = cv2.resize(frame, (max_width, max(1, int(round(fh * scale)))), interpolation=cv2.INTER_AREA)
        rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
        faces = detect_faces_norm(rgb)
        if faces:
            def rank_face(item):
                cx, cy, wn, hn, sc, _, _ = item
                area = wn * hn
                stick = 1.0
                if prev_cx is not None and abs(cx - prev_cx) < 0.14:
                    stick = 1.25
                return area * (0.5 + 0.5 * sc) * stick
            best = max(faces, key=rank_face)
            cx, cy, wn, _, sc, _, _ = best
            prev_cx = cx
            sorted_faces = sorted(faces, key=lambda item: item[0])[:4]
            face_boxes = [
                {
                    'x': round(fox, 3),
                    'y': round(foy, 3),
                    'w': round(fw_n, 3),
                    'h': round(fh_n, 3),
                    'c': round(fsc, 2),
                }
                for (_, _, fw_n, fh_n, fsc, fox, foy) in sorted_faces
            ]
            samples.append({
                'timeSec': round(t_sec, 3),
                'focusX': round(cx, 4),
                'focusY': round(cy, 4),
                'faceWidthNorm': round(wn, 4),
                'confidence': round(sc, 3),
                'faceCount': len(faces),
                'faces': face_boxes,
                'detected': True,
            })
        else:
            samples.append({
                'timeSec': round(t_sec, 3),
                'focusX': 0.5,
                'focusY': 0.38,
                'faceWidthNorm': 0.0,
                'confidence': 0.0,
                'faceCount': 0,
                'detected': False,
            })

        cur_frame += step
        if step > 1:
            cap.set(cv2.CAP_PROP_POS_FRAMES, cur_frame)

    if duration_sec <= 0.0 and samples:
        duration_sec = samples[-1]['timeSec']

    out = {
        'remotePath': path,
        'backend': backend,
        'sampleFps': sample_fps,
        'durationSec': round(duration_sec, 3),
        'width': orig_w,
        'height': orig_h,
        'samples': samples,
    }
    print('$FACES_START_MARKER')
    print(json.dumps(out, ensure_ascii=False))
    print('$FACES_END_MARKER')
finally:
    cap.release()
    if tasks_detector is not None:
        try:
            tasks_detector.close()
        except Exception:
            pass
    if legacy_detector is not None:
        try:
            legacy_detector.close()
        except Exception:
            pass
PYEOF
""".trimIndent()
}

fun parseSceneDetectOutput(raw: String): Result<DaytonaSceneDetectResult> {
    return extractMarkedJson(raw, SCENES_START_MARKER, SCENES_END_MARKER, "scenes").mapCatching { obj ->
        val arr = obj.optJSONArray("scenes") ?: JSONArray()
        val scenes = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                add(
                    SceneCutInterval(
                        index = it.optInt("index", i),
                        startSec = it.optDouble("startSec", 0.0),
                        endSec = it.optDouble("endSec", 0.0),
                        durationSec = it.optDouble("durationSec", 0.0),
                        startFrame = it.optInt("startFrame", 0),
                        endFrame = it.optInt("endFrame", 0),
                    ),
                )
            }
        }
        DaytonaSceneDetectResult(
            remotePath = obj.optString("remotePath"),
            detector = obj.optString("detector", "pyscenedetect"),
            threshold = obj.optDouble("threshold", 27.0),
            durationSec = obj.optDouble("durationSec", 0.0),
            scenes = scenes,
        )
    }
}

fun parseFaceTrackOutput(raw: String): Result<DaytonaFaceTrackRawResult> {
    return extractMarkedJson(raw, FACES_START_MARKER, FACES_END_MARKER, "faces").mapCatching { obj ->
        val arr = obj.optJSONArray("samples") ?: JSONArray()
        val samples = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val facesArr = it.optJSONArray("faces")
                val parsedFaces = if (facesArr != null && facesArr.length() > 0) {
                    buildList(min(4, facesArr.length())) {
                        for (j in 0 until min(4, facesArr.length())) {
                            val fb = facesArr.optJSONObject(j) ?: continue
                            add(
                                FaceBox(
                                    x = fb.optDouble("x", 0.5).coerceIn(0.0, 1.0),
                                    y = fb.optDouble("y", 0.38).coerceIn(0.0, 1.0),
                                    w = fb.optDouble("w", 0.16).coerceIn(0.01, 1.0),
                                    h = fb.optDouble("h", 0.2).coerceIn(0.01, 1.0),
                                    confidence = fb.optDouble("c", fb.optDouble("confidence", 0.0)).coerceIn(0.0, 1.0),
                                ),
                            )
                        }
                    }
                } else {
                    emptyList()
                }
                add(
                    FaceTrackSample(
                        timeSec = it.optDouble("timeSec", 0.0),
                        focusX = it.optDouble("focusX", 0.5),
                        focusY = it.optDouble("focusY", 0.38),
                        faceWidthNorm = it.optDouble("faceWidthNorm", 0.0),
                        confidence = it.optDouble("confidence", 0.0),
                        faceCount = it.optInt("faceCount", 0),
                        detected = it.optBoolean("detected", false),
                        faces = parsedFaces,
                    ),
                )
            }
        }
        DaytonaFaceTrackRawResult(
            remotePath = obj.optString("remotePath"),
            backend = obj.optString("backend", "mediapipe-tasks-blazeface"),
            sampleFps = obj.optDouble("sampleFps", 3.0),
            durationSec = obj.optDouble("durationSec", 0.0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            samples = samples,
        )
    }
}

suspend fun DaytonaClient.detectScenesInSandbox(
    sandboxId: String,
    remotePath: String,
    threshold: Double = 27.0,
    minSceneLenSec: Double = 0.6,
    startSec: Double? = null,
    endSec: Double? = null,
    downscale: Int = 2,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaSceneDetectResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val script = buildSceneDetectScript(
        remotePathB64 = Base64.getEncoder().encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        threshold = threshold,
        minSceneLenSec = minSceneLenSec,
        startSec = startSec,
        endSec = endSec,
        downscale = downscale,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 240,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        parseSceneDetectOutput(exec.output).getOrThrow()
    }
}

suspend fun DaytonaClient.trackFacesInSandbox(
    sandboxId: String,
    remotePath: String,
    sampleFps: Double = 3.0,
    startSec: Double? = null,
    endSec: Double? = null,
    minConfidence: Double = 0.5,
    maxWidth: Int = 480,
    emaAlpha: Double = 0.24,
    deadzoneX: Double = 0.045,
    deadzoneY: Double = 0.06,
    sceneCutTimesSec: List<Double> = emptyList(),
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaFaceTrackResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val script = buildFaceTrackScript(
        remotePathB64 = Base64.getEncoder().encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        sampleFps = sampleFps,
        startSec = startSec,
        endSec = endSec,
        minConfidence = minConfidence,
        maxWidth = maxWidth,
    )
    return suspendRunCatching {
        val exec = execCommandResilient(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            timeoutSec = 300,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgressOutput,
        )
        val raw = parseFaceTrackOutput(exec.output).getOrThrow()
        val keyframes = smoothFaceTrackKeyframes(
            samples = raw.samples,
            emaAlpha = emaAlpha,
            deadzoneX = deadzoneX,
            deadzoneY = deadzoneY,
            sceneCutTimesSec = sceneCutTimesSec,
            minConfidence = minConfidence * 0.7,
        )
        val effectiveDur = if (raw.durationSec > 0.0) {
            raw.durationSec
        } else {
            raw.samples.maxOfOrNull { it.timeSec } ?: 0.0
        }
        val wideShotRanges = detectWideShotRanges(
            samples = raw.samples,
            durationSec = effectiveDur,
            sceneCutTimesSec = sceneCutTimesSec,
            minConfidence = minConfidence * 0.7,
        )
        val dominantFit = resolveDominantObjectFit(wideShotRanges, effectiveDur)
        val recWideLayout = resolveRecommendedWideShotLayout(wideShotRanges)
        DaytonaFaceTrackResult(
            remotePath = raw.remotePath,
            backend = raw.backend,
            sampleFps = raw.sampleFps,
            durationSec = raw.durationSec,
            width = raw.width,
            height = raw.height,
            sampleCount = raw.samples.size,
            detectedCount = raw.samples.count { it.detected },
            keyframes = keyframes,
            wideShotRanges = wideShotRanges,
            dominantObjectFit = dominantFit,
            recommendedWideShotLayout = recWideLayout,
        )
    }
}
