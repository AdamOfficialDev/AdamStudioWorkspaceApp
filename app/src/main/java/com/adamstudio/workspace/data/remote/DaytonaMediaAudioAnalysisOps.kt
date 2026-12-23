package com.adamstudio.workspace.data.remote

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

private const val BEAT_START_MARKER = "__ADAM_BEATS_START__"
private const val BEAT_END_MARKER = "__ADAM_BEATS_END__"

data class DaytonaAudioBeatAnalysisResult(
    val remotePath: String,
    val durationSec: Double,
    val bpm: Double,
    val bpmConfidence: Double,
    val beatTimesSec: List<Double>,
    val energyPeaksSec: List<Double>,
    val rmsBuckets: List<Double>,
    val backend: String,
)

fun buildAudioBeatAnalysisScript(
    remotePathB64: String,
    startSec: Double? = null,
    endSec: Double? = null,
    maxBeats: Int = 180,
    maxPeaks: Int = 40,
    rmsBucketCount: Int = 48,
): String {
    val cleanSrcB64 = remotePathB64.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    val safeMaxBeats = maxBeats.coerceIn(12, 600)
    val safeMaxPeaks = maxPeaks.coerceIn(4, 120)
    val safeBuckets = rmsBucketCount.coerceIn(8, 200)
    val startStr = startSec?.takeIf { it.isFinite() && it >= 0.0 }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()
    val endStr = endSec?.takeIf { it.isFinite() && it > 0.0 }?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()

    return """
set -e
${buildEnsureFfmpegSnippet(requirePython = true)}
${buildEnsureVisionVenvSnippet(listOf("numpy"), "import numpy", failIfMissing = true)}
export ADAM_BEAT_SRC_B64='$cleanSrcB64'
export ADAM_BEAT_START='$startStr'
export ADAM_BEAT_END='$endStr'
export ADAM_BEAT_MAX_BEATS='$safeMaxBeats'
export ADAM_BEAT_MAX_PEAKS='$safeMaxPeaks'
export ADAM_BEAT_BUCKETS='$safeBuckets'
"${'$'}VISION_PY" - <<'PYEOF'
import base64
import json
import os
import subprocess
import sys
import tempfile
import wave
import numpy as np

src_path = base64.b64decode(os.environ['ADAM_BEAT_SRC_B64']).decode('utf-8')
start_raw = os.environ.get('ADAM_BEAT_START', '').strip()
end_raw = os.environ.get('ADAM_BEAT_END', '').strip()
start_s = float(start_raw) if start_raw else None
end_s = float(end_raw) if end_raw else None
max_beats = int(os.environ.get('ADAM_BEAT_MAX_BEATS', '180'))
max_peaks = int(os.environ.get('ADAM_BEAT_MAX_PEAKS', '40'))
bucket_count = int(os.environ.get('ADAM_BEAT_BUCKETS', '48'))

if not os.path.isfile(src_path):
    print(f'ERROR: File media tidak ditemukan: {src_path}')
    sys.exit(1)

if start_s is not None and end_s is not None and end_s <= start_s:
    print('ERROR: Rentang endSec harus lebih besar dari startSec.')
    sys.exit(1)

pr = subprocess.run(
    ['ffprobe', '-v', 'error', '-select_streams', 'a:0', '-show_entries', 'stream=codec_type', '-of', 'json', src_path],
    capture_output=True, text=True,
)
if pr.returncode != 0:
    print(f'ERROR: ffprobe audio gagal: {pr.stderr.strip()}')
    sys.exit(1)
streams = (json.loads(pr.stdout or '{}')).get('streams') or []
if len(streams) == 0:
    print('ERROR: File media tidak memiliki stream audio untuk analisis beat.')
    sys.exit(1)

fd, wav_path = tempfile.mkstemp(prefix='adam_beats_', suffix='.wav')
os.close(fd)
try:
    cmd = ['ffmpeg', '-y', '-v', 'error']
    if start_s is not None and start_s > 0.0:
        cmd += ['-ss', f'{start_s:.3f}']
    if end_s is not None and end_s > 0.0:
        dur = end_s - (start_s or 0.0)
        if dur > 0.05:
            cmd += ['-t', f'{dur:.3f}']
    cmd += [
        '-i', src_path,
        '-vn', '-ac', '1', '-ar', '22050', '-f', 'wav',
        wav_path,
    ]
    run = subprocess.run(cmd, capture_output=True, text=True)
    if run.returncode != 0 or not os.path.isfile(wav_path) or os.path.getsize(wav_path) < 100:
        print(f'ERROR: Ekstraksi audio PCM gagal: {run.stderr.strip()}')
        sys.exit(1)

    with wave.open(wav_path, 'rb') as wf:
        sr = wf.getframerate()
        n_frames = wf.getnframes()
        raw_bytes = wf.readframes(n_frames)
    if n_frames <= 0 or sr <= 0:
        print('ERROR: Stream audio kosong.')
        sys.exit(1)

    samples = np.frombuffer(raw_bytes, dtype=np.int16).astype(np.float32) / 32768.0
    duration_sec = float(len(samples)) / float(sr)
    if duration_sec < 0.25:
        print(f'ERROR: Durasi audio terlalu pendek untuk analisis beat ({duration_sec:.2f}s).')
        sys.exit(1)

    # Frame RMS & spectral flux onset envelope
    hop = 512
    win = 1024
    env_fps = float(sr) / float(hop)
    if len(samples) < win:
        padded = np.zeros(win, dtype=np.float32)
        padded[:len(samples)] = samples
        samples = padded

    n_hops = max(1, (len(samples) - win) // hop + 1)
    window = np.hanning(win).astype(np.float32)
    rms = np.zeros(n_hops, dtype=np.float32)
    flux = np.zeros(n_hops, dtype=np.float32)
    prev_mag = None
    for i in range(n_hops):
        seg = samples[i * hop : i * hop + win]
        rms[i] = float(np.sqrt(np.mean(seg * seg) + 1e-12))
        mag = np.abs(np.fft.rfft(seg * window))
        if prev_mag is not None:
            diff = mag - prev_mag
            flux[i] = float(np.sum(np.maximum(diff, 0.0)))
        prev_mag = mag

    # Normalize onset envelope
    flux_smooth = np.convolve(flux, np.array([0.2, 0.6, 0.2], dtype=np.float32), mode='same')
    flux_mean = float(np.mean(flux_smooth))
    flux_std = float(np.std(flux_smooth))
    onset_env = np.maximum(0.0, flux_smooth - flux_mean)
    if float(np.max(onset_env)) > 1e-6:
        onset_env = onset_env / float(np.max(onset_env))

    # Autocorrelation BPM estimation (60..190 BPM)
    bpm = 0.0
    bpm_conf = 0.0
    if len(onset_env) >= int(env_fps * 2.0):
        centered = onset_env - float(np.mean(onset_env))
        ac = np.correlate(centered, centered, mode='full')
        ac = ac[len(centered) - 1 :]
        if ac[0] > 1e-9:
            ac = ac / ac[0]
        min_lag = max(1, int(round(env_fps * 60.0 / 190.0)))
        max_lag = min(len(ac) - 1, int(round(env_fps * 60.0 / 60.0)))
        if max_lag > min_lag:
            search = ac[min_lag : max_lag + 1]
            best_rel = int(np.argmax(search))
            best_lag = min_lag + best_rel
            raw_conf = float(max(0.0, min(1.0, search[best_rel])))
            if best_lag > 0 and raw_conf > 0.05:
                bpm = round(60.0 * env_fps / float(best_lag), 1)
                bpm_conf = round(raw_conf, 3)

    # Beat peak picking from onset envelope
    min_beat_gap = max(1, int(round(env_fps * 0.26)))
    thr = float(max(0.18, min(0.75, float(np.mean(onset_env)) + 0.85 * float(np.std(onset_env)))))
    if flux_std < 1e-6:
        beat_times = []
    else:
        cand = []
        for i in range(1, len(onset_env) - 1):
            v = float(onset_env[i])
            if v >= thr and v >= float(onset_env[i - 1]) and v >= float(onset_env[i + 1]):
                cand.append((i, v))
        cand_sorted = sorted(cand, key=lambda x: x[1], reverse=True)
        picked = []
        for idx, _val in cand_sorted:
            if all(abs(idx - p) >= min_beat_gap for p in picked):
                picked.append(idx)
                if len(picked) >= max_beats:
                    break
        picked.sort()
        beat_times = [round(idx / env_fps, 3) for idx in picked]

    # High-energy RMS peaks (for visual slams, zooms, flash cuts)
    rms_max = float(np.max(rms)) if len(rms) > 0 else 0.0
    if rms_max > 1e-6:
        rms_norm = rms / rms_max
    else:
        rms_norm = np.zeros_like(rms)
    min_peak_gap = max(1, int(round(env_fps * 0.75)))
    peak_thr = float(max(0.42, float(np.mean(rms_norm)) + 0.9 * float(np.std(rms_norm))))
    peak_cands = []
    for i in range(1, len(rms_norm) - 1):
        v = float(rms_norm[i])
        if v >= peak_thr and v >= float(rms_norm[i - 1]) and v >= float(rms_norm[i + 1]):
            peak_cands.append((i, v))
    peak_cands.sort(key=lambda x: x[1], reverse=True)
    picked_peaks = []
    for idx, _val in peak_cands:
        if all(abs(idx - p) >= min_peak_gap for p in picked_peaks):
            picked_peaks.append(idx)
            if len(picked_peaks) >= max_peaks:
                break
    picked_peaks.sort()
    energy_peaks = [round(idx / env_fps, 3) for idx in picked_peaks]

    # Downsampled RMS contour buckets (0..1)
    edges = np.linspace(0, len(rms_norm), num=bucket_count + 1, dtype=int)
    rms_buckets = []
    for bi in range(bucket_count):
        a, b = int(edges[bi]), int(edges[bi + 1])
        val = float(np.mean(rms_norm[a:b])) if b > a else 0.0
        rms_buckets.append(round(max(0.0, min(1.0, val)), 3))

    payload = {
        'remotePath': src_path,
        'durationSec': round(duration_sec, 3),
        'bpm': bpm,
        'bpmConfidence': bpm_conf,
        'beatTimesSec': beat_times,
        'energyPeaksSec': energy_peaks,
        'rmsBuckets': rms_buckets,
        'backend': 'ffmpeg-numpy-spectral-flux',
    }
    print('$BEAT_START_MARKER')
    print(json.dumps(payload))
    print('$BEAT_END_MARKER')
finally:
    if os.path.exists(wav_path):
        try:
            os.remove(wav_path)
        except Exception:
            pass
PYEOF
""".trimIndent()
}

fun parseAudioBeatAnalysisOutput(output: String): Result<DaytonaAudioBeatAnalysisResult> {
    val startIdx = output.indexOf(BEAT_START_MARKER)
    val endIdx = output.indexOf(BEAT_END_MARKER, startIdx + BEAT_START_MARKER.length)
    if (startIdx < 0 || endIdx < 0) {
        val errLine = output.lineSequence()
            .firstOrNull { it.trim().startsWith("ERROR:") }
            ?.trim()
            ?: output.trim().takeLast(300).ifBlank { "Output analyze_audio_beats kosong." }
        return Result.failure(IllegalStateException(errLine))
    }
    val jsonStr = output.substring(startIdx + BEAT_START_MARKER.length, endIdx).trim()
    return runCatching {
        val obj = JSONObject(jsonStr)
        val beatsArr = obj.optJSONArray("beatTimesSec")
        val beats = buildList {
            if (beatsArr != null) {
                for (i in 0 until beatsArr.length()) {
                    val v = beatsArr.optDouble(i, Double.NaN)
                    if (v.isFinite() && v >= 0.0) add(v)
                }
            }
        }
        val peaksArr = obj.optJSONArray("energyPeaksSec")
        val peaks = buildList {
            if (peaksArr != null) {
                for (i in 0 until peaksArr.length()) {
                    val v = peaksArr.optDouble(i, Double.NaN)
                    if (v.isFinite() && v >= 0.0) add(v)
                }
            }
        }
        val bucketsArr = obj.optJSONArray("rmsBuckets")
        val buckets = buildList {
            if (bucketsArr != null) {
                for (i in 0 until bucketsArr.length()) {
                    val v = bucketsArr.optDouble(i, Double.NaN)
                    if (v.isFinite()) add(v.coerceIn(0.0, 1.0))
                }
            }
        }
        DaytonaAudioBeatAnalysisResult(
            remotePath = obj.optString("remotePath", ""),
            durationSec = obj.optDouble("durationSec", 0.0).coerceAtLeast(0.0),
            bpm = obj.optDouble("bpm", 0.0).coerceIn(0.0, 300.0),
            bpmConfidence = obj.optDouble("bpmConfidence", 0.0).coerceIn(0.0, 1.0),
            beatTimesSec = beats,
            energyPeaksSec = peaks,
            rmsBuckets = buckets,
            backend = obj.optString("backend", "ffmpeg-numpy-spectral-flux"),
        )
    }
}

suspend fun DaytonaClient.analyzeAudioBeatsInSandbox(
    sandboxId: String,
    remotePath: String,
    startSec: Double? = null,
    endSec: Double? = null,
    maxBeats: Int = 180,
    maxPeaks: Int = 40,
    rmsBucketCount: Int = 48,
    apiKey: String,
    apiUrl: String? = null,
    toolboxBaseUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): Result<DaytonaAudioBeatAnalysisResult> {
    val home = resolveSandboxHomeDir(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
        .getOrElse { return Result.failure(it) }
    val validated = validateRemoteMediaPath(remotePath, home)
        .getOrElse { return Result.failure(it) }
    val enc = Base64.getEncoder()
    val script = buildAudioBeatAnalysisScript(
        remotePathB64 = enc.encodeToString(validated.toByteArray(StandardCharsets.UTF_8)),
        startSec = startSec,
        endSec = endSec,
        maxBeats = maxBeats,
        maxPeaks = maxPeaks,
        rmsBucketCount = rmsBucketCount,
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
        parseAudioBeatAnalysisOutput(exec.output).getOrThrow()
    }
}
