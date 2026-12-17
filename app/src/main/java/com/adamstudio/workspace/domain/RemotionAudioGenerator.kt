package com.adamstudio.workspace.domain

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class RemotionCaptionCue(
    val text: String,
    val startMs: Long,
    val endMs: Long,
) {
    fun toJson(fps: Int = 30): JSONObject = JSONObject()
        .put("text", text)
        .put("startMs", startMs)
        .put("endMs", endMs)
        .put("startFrame", ((startMs * fps) / 1000.0).roundToInt())
        .put("endFrame", max(((startMs * fps) / 1000.0).roundToInt() + 1, ((endMs * fps) / 1000.0).roundToInt()))
}

data class GeneratedRemotionAudio(
    val path: String,
    val publicUrl: String,
    val staticFileArg: String,
    val mimeType: String,
    val wavBytes: ByteArray,
    val dataUri: String,
    val durationSec: Double,
    val sampleRate: Int,
    val source: String,
    val captions: List<RemotionCaptionCue> = emptyList(),
)

/**
 * Generates real 16-bit PCM WAV audio tracks (BGM loops, motion SFX, and voiceover wrappers +
 * caption timings) for Remotion projects so videos export with synchronized sound out of the box.
 */
object RemotionAudioGenerator {

    const val DEFAULT_SAMPLE_RATE = 22_050

    fun normalizeAudioPath(rawPath: String?, kind: String, styleOrName: String, ext: String = "wav"): String {
        val cleanExt = ext.trim().lowercase().trimStart('.').ifBlank { "wav" }
        val raw = rawPath?.trim().orEmpty()
        if (raw.isNotBlank()) {
            val normalized = WorkspaceEngine.normalizeWorkspacePath(raw)
            if (normalized.isNotBlank()) {
                val withPublic = if (normalized.startsWith("public/")) normalized else "public/$normalized"
                val curExt = withPublic.substringAfterLast('.', "").lowercase()
                return if (curExt in setOf("wav", "mp3", "ogg", "m4a", "aac", "webm")) {
                    withPublic
                } else {
                    "$withPublic.$cleanExt"
                }
            }
        }
        val slug = styleOrName.lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .ifBlank { kind.lowercase().ifBlank { "track" } }
            .take(36)
        val prefix = when (kind.lowercase()) {
            "sfx" -> "sfx-"
            "voiceover", "tts", "narration" -> "vo-"
            else -> "bgm-"
        }
        val fileBase = if (slug.startsWith(prefix)) slug else "$prefix$slug"
        return "public/audio/$fileBase.$cleanExt"
    }

    fun toStaticFileArg(workspacePath: String): String {
        val clean = WorkspaceEngine.normalizeWorkspacePath(workspacePath)
        return clean.removePrefix("public/").trimStart('/')
    }

    fun toPublicUrl(workspacePath: String): String = "/" + toStaticFileArg(workspacePath)

    fun encodeWavHeaderAndPcm(
        pcm16Mono: ShortArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = 1,
    ): ByteArray {
        val dataBytes = pcm16Mono.size * 2
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()
        out.write(header)
        val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm16Mono) pcmBuf.putShort(s)
        out.write(pcmBuf.array())
        return out.toByteArray()
    }

    fun wrapRawL16PcmToWav(
        rawPcmBytes: ByteArray,
        sampleRate: Int = 24_000,
        channels: Int = 1,
    ): ByteArray {
        val dataBytes = rawPcmBytes.size
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()
        return header + rawPcmBytes
    }

    fun estimateWavDurationSec(wavBytes: ByteArray, fallbackRate: Int = DEFAULT_SAMPLE_RATE): Double {
        if (wavBytes.size <= 44) return 0.0
        val bb = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val riff = String(wavBytes, 0, 4)
        if (riff == "RIFF") {
            val byteRate = bb.getInt(28).coerceAtLeast(fallbackRate * 2)
            val dataLen = (wavBytes.size - 44).coerceAtLeast(0)
            return dataLen.toDouble() / byteRate.toDouble()
        }
        return (wavBytes.size - 44).toDouble() / (fallbackRate * 2.0)
    }

    fun buildAudioDataUri(bytes: ByteArray, mimeType: String = "audio/wav"): String {
        val cleanMime = mimeType.ifBlank { "audio/wav" }
        val b64 = Base64.getEncoder().encodeToString(bytes)
        return "data:$cleanMime;base64,$b64"
    }

    fun generateBgmTrack(
        style: String = "tech-pulse",
        durationSec: Double = 6.0,
        targetPath: String? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "tech-pulse" }
        val safeDur = durationSec.coerceIn(2.0, 30.0)
        val totalSamples = (safeDur * sampleRate).roundToInt().coerceAtLeast(sampleRate)
        val pcm = ShortArray(totalSamples)

        val bpm = when (cleanStyle) {
            "lofi-chill" -> 86.0
            "cinematic-rise" -> 96.0
            "upbeat-pop" -> 124.0
            else -> 120.0
        }
        val beatSec = 60.0 / bpm
        val eighthSec = beatSec / 2.0

        val chordProgression: List<DoubleArray> = when (cleanStyle) {
            "lofi-chill" -> listOf(
                doubleArrayOf(220.00, 261.63, 329.63, 392.00), // Am7
                doubleArrayOf(174.61, 220.00, 261.63, 329.63), // Fmaj7
                doubleArrayOf(130.81, 196.00, 246.94, 329.63), // Cmaj7
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G6
            )
            "cinematic-rise" -> listOf(
                doubleArrayOf(146.83, 220.00, 293.66, 349.23), // Dm
                doubleArrayOf(116.54, 174.61, 233.08, 293.66), // Bb
                doubleArrayOf(130.81, 196.00, 261.63, 329.63), // C
                doubleArrayOf(146.83, 220.00, 293.66, 440.00), // Dm9
            )
            "upbeat-pop" -> listOf(
                doubleArrayOf(261.63, 329.63, 392.00, 523.25), // C
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G
                doubleArrayOf(220.00, 261.63, 329.63, 440.00), // Am
                doubleArrayOf(174.61, 220.00, 261.63, 349.23), // F
            )
            else -> listOf(
                doubleArrayOf(130.81, 196.00, 246.94, 329.63), // Cmaj7
                doubleArrayOf(110.00, 164.81, 220.00, 261.63), // Am
                doubleArrayOf(174.61, 220.00, 261.63, 349.23), // F
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G
            )
        }

        val arpNotes = when (cleanStyle) {
            "lofi-chill" -> doubleArrayOf(523.25, 659.25, 783.99, 659.25, 587.33, 659.25, 523.25, 440.00)
            "cinematic-rise" -> doubleArrayOf(293.66, 349.23, 440.00, 587.33, 523.25, 440.00, 349.23, 440.00)
            "upbeat-pop" -> doubleArrayOf(523.25, 659.25, 783.99, 1046.50, 783.99, 659.25, 587.33, 783.99)
            else -> doubleArrayOf(523.25, 659.25, 783.99, 987.77, 783.99, 659.25, 523.25, 392.00)
        }

        var noiseSeed = 1337u
        fun nextWhiteNoise(): Double {
            noiseSeed = noiseSeed * 1664525u + 1013904223u
            return ((noiseSeed shr 16).toInt() / 32768.0) - 1.0
        }

        val fadeSamples = (0.06 * sampleRate).roundToInt().coerceAtLeast(1)
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val barPos = (t / (beatSec * 4.0))
            val chordIdx = (barPos.toInt()) % chordProgression.size
            val chord = chordProgression[chordIdx]

            // Warm pad chords
            var pad = 0.0
            for (freq in chord) {
                pad += sin(2.0 * PI * freq * t) * 0.22 + sin(2.0 * PI * freq * 0.5 * t) * 0.12
            }
            pad /= chord.size.toDouble()

            // Kick on every beat (or 1 & 3 for lofi/cinematic)
            val beatIdx = (t / beatSec).toInt()
            val beatLocal = t - beatIdx * beatSec
            val hasKick = when (cleanStyle) {
                "cinematic-rise" -> beatIdx % 4 == 0
                "lofi-chill" -> beatIdx % 2 == 0
                else -> true
            }
            val kick = if (hasKick && beatLocal < 0.18) {
                val pitchEnv = 52.0 + 98.0 * exp(-beatLocal * 28.0)
                val ampEnv = exp(-beatLocal * 16.0)
                sin(2.0 * PI * pitchEnv * beatLocal) * ampEnv * 0.48
            } else {
                0.0
            }

            // Soft hi-hat pulse on 8th notes
            val eighthIdx = (t / eighthSec).toInt()
            val eighthLocal = t - eighthIdx * eighthSec
            val hatAmp = if (eighthIdx % 2 == 1) 0.075 else 0.035
            val hat = if (cleanStyle != "cinematic-rise" && eighthLocal < 0.045) {
                nextWhiteNoise() * exp(-eighthLocal * 95.0) * hatAmp
            } else {
                0.0
            }

            // Melodic pluck/arp
            val arpNote = arpNotes[eighthIdx % arpNotes.size]
            val arpEnv = exp(-eighthLocal * if (cleanStyle == "lofi-chill") 7.5 else 11.0)
            val arp = (sin(2.0 * PI * arpNote * t) + 0.25 * sin(2.0 * PI * arpNote * 2.0 * t)) * arpEnv * 0.18

            // Cinematic swell
            val swellGain = if (cleanStyle == "cinematic-rise") {
                0.55 + 0.45 * (t / safeDur)
            } else {
                1.0
            }

            val loopFade = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > totalSamples - fadeSamples -> (totalSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }

            val mixed = (pad * 0.45 + kick + hat + arp) * swellGain * loopFade
            val clamped = mixed.coerceIn(-0.92, 0.92)
            pcm[i] = (clamped * Short.MAX_VALUE).roundToInt().toShort()
        }

        val wavBytes = encodeWavHeaderAndPcm(pcm, sampleRate = sampleRate)
        val path = normalizeAudioPath(targetPath, kind = "bgm", styleOrName = cleanStyle)
        return GeneratedRemotionAudio(
            path = path,
            publicUrl = toPublicUrl(path),
            staticFileArg = toStaticFileArg(path),
            mimeType = "audio/wav",
            wavBytes = wavBytes,
            dataUri = buildAudioDataUri(wavBytes, "audio/wav"),
            durationSec = safeDur,
            sampleRate = sampleRate,
            source = "synthesizer:$cleanStyle",
        )
    }

    fun generateSfxTrack(
        style: String = "whoosh",
        targetPath: String? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "whoosh" }
        val durationSec = when (cleanStyle) {
            "pop", "tick" -> 0.24
            "chime" -> 0.55
            "bass-drop" -> 0.85
            else -> 0.48
        }
        val totalSamples = (durationSec * sampleRate).roundToInt().coerceAtLeast(1024)
        val pcm = ShortArray(totalSamples)
        var seed = 4242u
        fun noise(): Double {
            seed = seed * 1664525u + 1013904223u
            return ((seed shr 16).toInt() / 32768.0) - 1.0
        }

        var lpState = 0.0
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val norm = t / durationSec
            val fadeEnd = if (i > totalSamples - 250) (totalSamples - i) / 250.0 else 1.0
            val sample = when (cleanStyle) {
                "pop" -> {
                    val freq = 320.0 + 460.0 * norm
                    val env = exp(-t * 24.0) * min(1.0, t / 0.008)
                    sin(2.0 * PI * freq * t) * env * 0.72
                }
                "tick" -> {
                    val env = exp(-t * 65.0)
                    (sin(2.0 * PI * 1400.0 * t) * 0.5 + noise() * 0.35) * env * 0.65
                }
                "chime" -> {
                    val env = exp(-t * 7.5) * min(1.0, t / 0.01)
                    (sin(2.0 * PI * 1046.5 * t) * 0.55 + sin(2.0 * PI * 1567.98 * t) * 0.45) * env * 0.7
                }
                "bass-drop" -> {
                    val freq = 130.0 * exp(-t * 3.4) + 36.0
                    val env = exp(-t * 4.2) * min(1.0, t / 0.01)
                    (sin(2.0 * PI * freq * t) + 0.25 * sin(2.0 * PI * freq * 2.0 * t)) * env * 0.85
                }
                else -> {
                    // whoosh: smooth swept lowpass noise + subtle air tone
                    val bellEnv = sin(PI * norm) * sin(PI * norm)
                    val cutoff = 0.04 + 0.32 * sin(PI * norm)
                    lpState += cutoff * (noise() - lpState)
                    val airTone = sin(2.0 * PI * (180.0 + 420.0 * norm) * t) * 0.14
                    (lpState * 0.85 + airTone) * bellEnv * 0.85
                }
            }
            val clamped = (sample * fadeEnd).coerceIn(-0.92, 0.92)
            pcm[i] = (clamped * Short.MAX_VALUE).roundToInt().toShort()
        }

        val wavBytes = encodeWavHeaderAndPcm(pcm, sampleRate = sampleRate)
        val path = normalizeAudioPath(targetPath, kind = "sfx", styleOrName = cleanStyle)
        return GeneratedRemotionAudio(
            path = path,
            publicUrl = toPublicUrl(path),
            staticFileArg = toStaticFileArg(path),
            mimeType = "audio/wav",
            wavBytes = wavBytes,
            dataUri = buildAudioDataUri(wavBytes, "audio/wav"),
            durationSec = durationSec,
            sampleRate = sampleRate,
            source = "synthesizer:sfx-$cleanStyle",
        )
    }

    private fun detectSpeechWindowMs(wavBytes: ByteArray?, totalMs: Long): Pair<Long, Long> {
        if (wavBytes == null || wavBytes.size <= 44 + 256 || String(wavBytes, 0, min(4, wavBytes.size)) != "RIFF") {
            return 0L to totalMs
        }
        val hdr = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val sampleRate = hdr.getInt(24).coerceIn(8_000, 96_000)
        val blockAlign = hdr.getShort(32).toInt().coerceIn(2, 8)
        val pcmBytes = wavBytes.size - 44
        val totalSamples = pcmBytes / blockAlign
        val winSamples = max(1, (sampleRate * 0.02).roundToInt())
        val winCount = totalSamples / winSamples
        if (winCount < 4) return 0L to totalMs

        val rms = DoubleArray(winCount)
        var peak = 0.0
        val pcmBuf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (w in 0 until winCount) {
            var sumSq = 0.0
            val baseByte = w * winSamples * blockAlign
            for (s in 0 until winSamples) {
                val sampleIdx = baseByte + s * blockAlign
                if (sampleIdx + 1 >= pcmBytes) break
                val v = pcmBuf.getShort(44 + sampleIdx).toDouble() / 32768.0
                sumSq += v * v
            }
            val r = kotlin.math.sqrt(sumSq / winSamples.toDouble())
            rms[w] = r
            if (r > peak) peak = r
        }
        if (peak <= 0.001) return 0L to totalMs
        val threshold = peak * 0.028
        val firstActive = (0 until winCount).firstOrNull { rms[it] >= threshold } ?: 0
        val lastActive = (winCount - 1 downTo firstActive).firstOrNull { rms[it] >= threshold } ?: (winCount - 1)
        val startMs = ((firstActive * 20L) - 40L).coerceIn(0L, (totalMs * 0.35).toLong())
        val endMs = ((lastActive + 1) * 20L + 60L).coerceIn(min(totalMs, startMs + 400L), totalMs)
        return startMs to endMs
    }

    fun buildWordCaptionCues(
        text: String,
        durationSec: Double,
        wavBytes: ByteArray? = null,
    ): List<RemotionCaptionCue> {
        val words = text.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val totalMs = max(500L, (durationSec * 1000.0).roundToInt().toLong())
        val (speechStartMs, speechEndMs) = detectSpeechWindowMs(wavBytes, totalMs)
        val activeMs = max(400L, speechEndMs - speechStartMs)

        val shortConnectors = setOf("di", "ke", "dari", "dan", "yang", "atau", "in", "on", "at", "to", "of", "a", "an", "the")
        val weights = words.map { raw ->
            val cleanLower = raw.lowercase().replace(Regex("[^a-z0-9]"), "")
            val base = cleanLower.length.coerceIn(2, 14).toDouble() + 1.8
            val connectorAdj = if (cleanLower in shortConnectors) -0.55 else 0.0
            val pauseBoost = when {
                raw.endsWith(".") || raw.endsWith("!") || raw.endsWith("?") -> 3.4
                raw.endsWith(",") || raw.endsWith(";") || raw.endsWith(":") -> 1.7
                else -> 0.0
            }
            (base + connectorAdj + pauseBoost).coerceAtLeast(1.2)
        }
        val totalWeight = weights.sum().coerceAtLeast(1.0)
        var cursorMs = speechStartMs
        val cues = ArrayList<RemotionCaptionCue>(words.size)
        words.forEachIndexed { idx, word ->
            val sliceMs = if (idx == words.lastIndex) {
                (speechEndMs - cursorMs).coerceAtLeast(120L)
            } else {
                ((weights[idx] / totalWeight) * activeMs).roundToInt().toLong().coerceAtLeast(85L)
            }
            val endMs = min(totalMs, cursorMs + sliceMs)
            cues.add(RemotionCaptionCue(text = word, startMs = cursorMs, endMs = max(cursorMs + 80L, endMs)))
            cursorMs = endMs
        }
        return cues
    }

    fun captionsToJsonArray(cues: List<RemotionCaptionCue>, fps: Int = 30): JSONArray =
        JSONArray().apply { cues.forEach { put(it.toJson(fps)) } }

    fun buildCaptionsTsFile(
        cues: List<RemotionCaptionCue>,
        fps: Int = 30,
        audioPath: String = "",
        durationFrames: Int = 0,
    ): String {
        val arr = captionsToJsonArray(cues, fps).toString(2)
        val cleanAudioArg = toStaticFileArg(audioPath)
        val safeFrames = durationFrames.coerceAtLeast(0)
        return """export interface WordCaptionCue {
  text: string;
  startMs: number;
  endMs: number;
  startFrame: number;
  endFrame: number;
}

export const VOICEOVER_AUDIO_PATH = ${JSONObject.quote(cleanAudioArg)};
export const VOICEOVER_DURATION_FRAMES = $safeFrames;
export const VOICEOVER_CAPTIONS: WordCaptionCue[] = $arr;
"""
    }

    fun updateBgmPathInTypesTs(typesTsContent: String, bgmStaticFileArg: String): String {
        val cleanArg = toStaticFileArg(bgmStaticFileArg)
        if (cleanArg.isBlank()) return typesTsContent
        val rx = Regex("""(\bbgmPath\s*:\s*)(["'])([^"']*)(["'])""")
        return if (rx.containsMatchIn(typesTsContent)) {
            var replaced = false
            rx.replace(typesTsContent) { mr ->
                if (!replaced) {
                    replaced = true
                    "${mr.groupValues[1]}'$cleanArg'"
                } else {
                    mr.value
                }
            }
        } else {
            typesTsContent
        }
    }
}
