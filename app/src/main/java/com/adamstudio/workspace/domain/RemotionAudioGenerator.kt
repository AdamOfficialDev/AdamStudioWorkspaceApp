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

    val SUPPORTED_BGM_STYLES: List<String> = listOf(
        "tech-pulse",
        "cinematic-rise",
        "lofi-chill",
        "upbeat-pop",
        "comedy-quirky",
        "investigative-tension",
        "motivation-piano-drive",
    )

    val SUPPORTED_SFX_STYLES: List<String> = listOf(
        "whoosh",
        "pop",
        "chime",
        "bass-drop",
        "tick",
        "vine-boom",
        "record-scratch",
        "sad-deflate",
        "rimshot",
        "censor-bleep",
        "news-stinger",
        "typewriter-tick",
        "camera-shutter",
        "highlight-swish",
        "cinematic-riser",
        "sub-impact",
        "heartbeat-pulse",
    )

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
            "investigative-tension" -> 92.0
            "cinematic-rise" -> 96.0
            "motivation-piano-drive" -> 110.0
            "upbeat-pop" -> 124.0
            "comedy-quirky" -> 128.0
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
            "comedy-quirky" -> listOf(
                doubleArrayOf(261.63, 329.63, 392.00, 493.88), // Cmaj7 playful
                doubleArrayOf(293.66, 369.99, 440.00, 523.25), // D7 cheeky lift
                doubleArrayOf(174.61, 220.00, 261.63, 329.63), // Fmaj7
                doubleArrayOf(196.00, 246.94, 293.66, 349.23), // G7 turnaround
            )
            "investigative-tension" -> listOf(
                doubleArrayOf(110.00, 130.81, 164.81, 220.00), // Am dark
                doubleArrayOf(110.00, 123.47, 164.81, 207.65), // Am(add9/b6) suspense
                doubleArrayOf(82.41, 123.47, 146.83, 196.00),  // Em7
                doubleArrayOf(92.50, 130.81, 164.81, 220.00),  // F#m7b5 tension
            )
            "motivation-piano-drive" -> listOf(
                doubleArrayOf(220.00, 261.63, 329.63, 440.00), // Am
                doubleArrayOf(174.61, 220.00, 261.63, 349.23), // F
                doubleArrayOf(261.63, 329.63, 392.00, 523.25), // C
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G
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
            "comedy-quirky" -> doubleArrayOf(523.25, 659.25, 587.33, 783.99, 739.99, 783.99, 1046.50, 659.25)
            "investigative-tension" -> doubleArrayOf(440.00, 329.63, 493.88, 329.63, 523.25, 329.63, 493.88, 311.13)
            "motivation-piano-drive" -> doubleArrayOf(440.00, 523.25, 659.25, 880.00, 659.25, 783.99, 880.00, 1046.50)
            else -> doubleArrayOf(523.25, 659.25, 783.99, 987.77, 783.99, 659.25, 523.25, 392.00)
        }

        var noiseSeed = 1337u
        fun nextWhiteNoise(): Double {
            noiseSeed = noiseSeed * 1664525u + 1013904223u
            return ((noiseSeed shr 16).toInt() / 32768.0) - 1.0
        }

        val fadeSamples = (0.06 * sampleRate).roundToInt().coerceAtLeast(1)
        var snareLp = 0.0
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val barPos = (t / (beatSec * 4.0))
            val chordIdx = (barPos.toInt()) % chordProgression.size
            val chord = chordProgression[chordIdx]
            val rootFreq = chord[0] * 0.5

            // Warm detuned pad chords (lighter/plucky on comedy-quirky)
            var pad = 0.0
            for (freq in chord) {
                pad += sin(2.0 * PI * freq * t) * 0.19 +
                    sin(2.0 * PI * (freq * 1.003) * t) * 0.08 +
                    sin(2.0 * PI * freq * 0.5 * t) * 0.10
            }
            pad /= chord.size.toDouble()
            val padMix = when (cleanStyle) {
                "comedy-quirky" -> 0.22
                "investigative-tension" -> 0.36
                "motivation-piano-drive" -> 0.50
                else -> 0.44
            }

            // Anchored bassline groove following chord root
            val beatIdx = (t / beatSec).toInt()
            val beatLocal = t - beatIdx * beatSec
            val bassFreq = when (cleanStyle) {
                "comedy-quirky" -> if (beatIdx % 2 == 1) rootFreq * 1.5 else rootFreq
                "investigative-tension" -> if (beatIdx % 4 == 3) rootFreq * 1.189 else rootFreq
                else -> rootFreq
            }.coerceIn(40.0, 220.0)
            val bassDecay = when (cleanStyle) {
                "comedy-quirky" -> 11.0
                "cinematic-rise" -> 2.8
                "investigative-tension" -> 5.5
                else -> 6.5
            }
            val bassEnv = exp(-beatLocal * bassDecay) * min(1.0, beatLocal / 0.008)
            val bassGain = when (cleanStyle) {
                "comedy-quirky" -> 0.24
                "cinematic-rise" -> 0.32
                "investigative-tension" -> 0.30
                else -> 0.26
            }
            val bass = (sin(2.0 * PI * bassFreq * t) + 0.22 * sin(2.0 * PI * bassFreq * 2.0 * t)) * bassEnv * bassGain

            // Kick on every beat (style-specific rhythmic emphasis)
            val hasKick = when (cleanStyle) {
                "cinematic-rise" -> beatIdx % 4 == 0
                "lofi-chill" -> beatIdx % 2 == 0
                "investigative-tension" -> beatIdx % 2 == 0
                else -> true
            }
            val kick = if (hasKick && beatLocal < 0.18) {
                val baseLow = if (cleanStyle == "investigative-tension") 44.0 else 50.0
                val pitchEnv = baseLow + 104.0 * exp(-beatLocal * 29.0)
                val ampEnv = exp(-beatLocal * 15.5)
                val gain = if (cleanStyle == "comedy-quirky") 0.34 else 0.46
                sin(2.0 * PI * pitchEnv * beatLocal) * ampEnv * gain
            } else {
                0.0
            }

            // Crisp snare/clap backbeat on beats 2 & 4
            val isBackbeat = beatIdx % 2 == 1
            val snare = when (cleanStyle) {
                "tech-pulse", "upbeat-pop", "motivation-piano-drive" -> if (isBackbeat && beatLocal < 0.11) {
                    snareLp += 0.38 * (nextWhiteNoise() - snareLp)
                    val tone = sin(2.0 * PI * 195.0 * beatLocal) * exp(-beatLocal * 36.0) * 0.28
                    (snareLp * 0.78 + tone) * exp(-beatLocal * 24.0) * 0.30
                } else 0.0
                "lofi-chill" -> if (isBackbeat && beatLocal < 0.09) {
                    snareLp += 0.22 * (nextWhiteNoise() - snareLp)
                    snareLp * exp(-beatLocal * 28.0) * 0.18
                } else 0.0
                "comedy-quirky" -> if (isBackbeat && beatLocal < 0.06) {
                    (sin(2.0 * PI * 680.0 * beatLocal) * 0.55 + nextWhiteNoise() * 0.45) * exp(-beatLocal * 58.0) * 0.20
                } else 0.0
                else -> 0.0
            }

            // Soft hi-hat / woodblock / suspense tick on 8th notes
            val eighthIdx = (t / eighthSec).toInt()
            val eighthLocal = t - eighthIdx * eighthSec
            val hatAmp = if (eighthIdx % 2 == 1) 0.08 else 0.035
            val hat = when (cleanStyle) {
                "cinematic-rise" -> 0.0
                "investigative-tension" -> if (eighthLocal < 0.035) {
                    (sin(2.0 * PI * 1950.0 * eighthLocal) * 0.55 + nextWhiteNoise() * 0.45) *
                        exp(-eighthLocal * 90.0) * (if (eighthIdx % 2 == 0) 0.15 else 0.065)
                } else {
                    0.0
                }
                "comedy-quirky" -> if (eighthLocal < 0.05) {
                    val woodFreq = if (eighthIdx % 2 == 1) 980.0 else 740.0
                    (sin(2.0 * PI * woodFreq * eighthLocal) * 0.7 + nextWhiteNoise() * 0.25) *
                        exp(-eighthLocal * 65.0) * 0.14
                } else {
                    0.0
                }
                else -> if (eighthLocal < 0.045) {
                    nextWhiteNoise() * exp(-eighthLocal * 95.0) * hatAmp
                } else {
                    0.0
                }
            }

            // Subtle warm crackle texture for lofi-chill
            val crackle = if (cleanStyle == "lofi-chill") {
                val n = nextWhiteNoise()
                if (n > 0.996) (n - 0.996) * 28.0 else 0.0
            } else {
                0.0
            }

            // Melodic pluck / pizzicato / driving piano arp
            val arpNote = arpNotes[eighthIdx % arpNotes.size]
            val arpDecay = when (cleanStyle) {
                "lofi-chill" -> 7.0
                "comedy-quirky" -> 18.0
                "investigative-tension" -> 14.0
                "motivation-piano-drive" -> 7.8
                else -> 10.5
            }
            val arpEnv = exp(-eighthLocal * arpDecay)
            val arpBody = when (cleanStyle) {
                "comedy-quirky" -> sin(2.0 * PI * arpNote * t) + 0.35 * sin(2.0 * PI * arpNote * 3.0 * t)
                "motivation-piano-drive" -> sin(2.0 * PI * arpNote * t) +
                    0.34 * sin(2.0 * PI * arpNote * 2.0 * t) +
                    0.20 * sin(2.0 * PI * arpNote * 0.5 * t) +
                    0.10 * sin(2.0 * PI * (arpNote * 1.004) * t)
                else -> sin(2.0 * PI * arpNote * t) + 0.25 * sin(2.0 * PI * arpNote * 2.0 * t)
            }
            val arpGain = when (cleanStyle) {
                "comedy-quirky" -> 0.24
                "motivation-piano-drive" -> 0.23
                "investigative-tension" -> 0.16
                else -> 0.18
            }
            val arp = arpBody * arpEnv * arpGain

            // Dynamic swell for cinematic & motivation
            val swellGain = when (cleanStyle) {
                "cinematic-rise" -> 0.55 + 0.45 * (t / safeDur)
                "motivation-piano-drive" -> 0.78 + 0.22 * (t / safeDur)
                else -> 1.0
            }

            val loopFade = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > totalSamples - fadeSamples -> (totalSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }

            val mixed = (pad * padMix + bass + kick + snare + hat + crackle + arp) * swellGain * loopFade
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

    private val starterAudioBundleCache: Map<String, String> by lazy {
        val bundle = LinkedHashMap<String, String>()
        val bgmSampleRate = 16_000
        val bgmDurationSec = 6.0
        for (style in SUPPORTED_BGM_STYLES) {
            val targetPath = if (style == "tech-pulse") {
                "public/audio/bgm-pulse.wav"
            } else {
                "public/audio/bgm-$style.wav"
            }
            val track = generateBgmTrack(
                style = style,
                durationSec = bgmDurationSec,
                targetPath = targetPath,
                sampleRate = bgmSampleRate,
            )
            bundle[track.path] = track.dataUri
        }
        for (style in SUPPORTED_SFX_STYLES) {
            val track = generateSfxTrack(
                style = style,
                targetPath = "public/audio/sfx-$style.wav",
                sampleRate = DEFAULT_SAMPLE_RATE,
            )
            bundle[track.path] = track.dataUri
        }
        bundle
    }

    /**
     * Returns all 24 pre-bundled starter WAV tracks (7 genre BGMs + 17 punchline/news/cinematic SFX)
     * as `public/audio/ *.wav` -> data URI map, cached lazily so project scaffolding is instant.
     */
    fun getStarterAudioBundle(): Map<String, String> = starterAudioBundleCache

    fun generateSfxTrack(
        style: String = "whoosh",
        targetPath: String? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "whoosh" }
        val durationSec = when (cleanStyle) {
            "typewriter-tick" -> 0.14
            "pop", "tick" -> 0.24
            "camera-shutter" -> 0.26
            "highlight-swish" -> 0.38
            "censor-bleep" -> 0.42
            "record-scratch" -> 0.52
            "chime" -> 0.55
            "rimshot" -> 0.58
            "news-stinger", "sub-impact" -> 0.75
            "bass-drop", "sad-deflate", "heartbeat-pulse" -> 0.85
            "vine-boom" -> 0.95
            "cinematic-riser" -> 1.25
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
        var phaseAcc = 0.0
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
                "typewriter-tick" -> {
                    val env = exp(-t * 78.0) * min(1.0, t / 0.002)
                    val click = sin(2.0 * PI * 2100.0 * t) * 0.45 + sin(2.0 * PI * 860.0 * t) * 0.35
                    (click + noise() * 0.45) * env * 0.78
                }
                "camera-shutter" -> {
                    val click1 = if (t < 0.055) {
                        (sin(2.0 * PI * 1850.0 * t) * 0.45 + noise() * 0.55) * exp(-t * 70.0)
                    } else 0.0
                    val t2 = t - 0.075
                    val click2 = if (t2 >= 0.0 && t2 < 0.14) {
                        (sin(2.0 * PI * 1450.0 * t2) * 0.45 + noise() * 0.55) * exp(-t2 * 52.0)
                    } else 0.0
                    (click1 + click2 * 0.9) * 0.85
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
                "vine-boom" -> {
                    val instFreq = 160.0 * exp(-t * 14.0) + 38.0 * exp(-t * 0.55)
                    phaseAcc += 2.0 * PI * instFreq / sampleRate
                    val transient = if (t < 0.03) noise() * exp(-t * 110.0) * 0.55 else 0.0
                    val sub = sin(phaseAcc) + 0.35 * sin(phaseAcc * 2.0) + 0.14 * sin(phaseAcc * 3.0)
                    val env = exp(-t * 3.1) * min(1.0, t / 0.004)
                    (sub * 0.72 + transient) * env * 0.9
                }
                "sub-impact" -> {
                    val instFreq = 190.0 * exp(-t * 18.0) + 46.0
                    phaseAcc += 2.0 * PI * instFreq / sampleRate
                    val metal = (sin(2.0 * PI * 1240.0 * t) * 0.3 + noise() * 0.4) * exp(-t * 38.0)
                    val body = (sin(phaseAcc) + 0.28 * sin(phaseAcc * 2.0)) * exp(-t * 4.8) * min(1.0, t / 0.004)
                    (body * 0.8 + metal * 0.45) * 0.88
                }
                "record-scratch" -> {
                    // Comedic vinyl DJ scratch zip: sweep down/up/down rapidly
                    val sweepFreq = when {
                        norm < 0.28 -> 960.0 - 2200.0 * norm
                        norm < 0.62 -> 340.0 + 1850.0 * (norm - 0.28)
                        else -> 970.0 - 1900.0 * (norm - 0.62)
                    }.coerceIn(120.0, 1400.0)
                    phaseAcc += 2.0 * PI * sweepFreq / sampleRate
                    val rawScratch = sin(phaseAcc) * 0.65 + sin(phaseAcc * 2.0) * 0.28 + noise() * 0.22
                    val env = sin(PI * norm) * min(1.0, t / 0.012)
                    rawScratch * env * 0.82
                }
                "sad-deflate" -> {
                    // Comedic 3-step descending brass "wah-wah-waaaah"
                    val baseFreq = when {
                        t < 0.24 -> 311.13 - 22.0 * (t / 0.24)
                        t < 0.48 -> 277.18 - 22.0 * ((t - 0.24) / 0.24)
                        else -> 246.94 - 62.0 * ((t - 0.48) / 0.37)
                    }
                    val wobble = if (t >= 0.48) sin(2.0 * PI * 7.5 * t) * 7.5 else 0.0
                    phaseAcc += 2.0 * PI * (baseFreq + wobble) / sampleRate
                    val noteGap = when {
                        t in 0.22..0.25 -> 0.25
                        t in 0.46..0.49 -> 0.25
                        else -> 1.0
                    }
                    val brass = sin(phaseAcc) * 0.6 + sin(phaseAcc * 2.0) * 0.32 + sin(phaseAcc * 3.0) * 0.16
                    val env = exp(-t * 1.4) * min(1.0, t / 0.015) * noteGap
                    brass * env * 0.78
                }
                "rimshot" -> {
                    // Comedic Ba-Dum-Tss
                    val h1 = if (t < 0.12) (sin(2.0 * PI * 210.0 * exp(-t * 12.0) * t) + noise() * 0.45) * exp(-t * 28.0) else 0.0
                    val t2 = t - 0.14
                    val h2 = if (t2 >= 0.0 && t2 < 0.13) (sin(2.0 * PI * 245.0 * exp(-t2 * 10.0) * t2) + noise() * 0.5) * exp(-t2 * 26.0) else 0.0
                    val t3 = t - 0.28
                    val tss = if (t3 >= 0.0) {
                        lpState = 0.5 * noise() - 0.3 * lpState
                        (lpState + sin(2.0 * PI * 3600.0 * t3) * 0.2) * exp(-t3 * 9.5) * 0.72
                    } else 0.0
                    (h1 * 0.8 + h2 * 0.85 + tss) * 0.88
                }
                "censor-bleep" -> {
                    val attack = min(1.0, t / 0.01)
                    val release = min(1.0, (durationSec - t) / 0.015).coerceAtLeast(0.0)
                    sin(2.0 * PI * 1000.0 * t) * attack * release * 0.62
                }
                "news-stinger" -> {
                    // Crisp 3-hit authoritative broadcast chord stab
                    val env = exp(-t * 3.8) * min(1.0, t / 0.006)
                    val stab = sin(2.0 * PI * 523.25 * t) * 0.38 +
                        sin(2.0 * PI * 783.99 * t) * 0.34 +
                        sin(2.0 * PI * 1046.5 * t) * 0.28
                    val ping = if (t > 0.16) sin(2.0 * PI * 1567.98 * t) * exp(-(t - 0.16) * 6.5) * 0.32 else 0.0
                    val punch = if (t < 0.05) sin(2.0 * PI * 95.0 * t) * exp(-t * 30.0) * 0.45 else 0.0
                    (stab * env + ping + punch) * 0.78
                }
                "highlight-swish" -> {
                    val bellEnv = sin(PI * norm)
                    val cutoff = 0.12 + 0.42 * norm
                    lpState += cutoff * (noise() - lpState)
                    val shimmer = sin(2.0 * PI * (620.0 + 780.0 * norm) * t) * 0.32
                    (lpState * 0.65 + shimmer) * bellEnv * 0.75
                }
                "cinematic-riser" -> {
                    val rise = norm * norm
                    val swellFreq = 110.0 + 780.0 * rise
                    phaseAcc += 2.0 * PI * swellFreq / sampleRate
                    lpState += (0.04 + 0.45 * rise) * (noise() - lpState)
                    val peakFade = if (norm > 0.94) (1.0 - norm) / 0.06 else 1.0
                    (sin(phaseAcc) * 0.45 + sin(phaseAcc * 1.5) * 0.25 + lpState * 0.45) * rise * peakFade * 0.85
                }
                "heartbeat-pulse" -> {
                    fun beatPulse(localT: Double, baseHz: Double): Double {
                        if (localT < 0.0 || localT > 0.18) return 0.0
                        val f = baseHz + 38.0 * exp(-localT * 26.0)
                        return sin(2.0 * PI * f * localT) * exp(-localT * 18.0) * min(1.0, localT / 0.008)
                    }
                    (beatPulse(t - 0.02, 54.0) * 0.9 + beatPulse(t - 0.24, 48.0) * 0.72) * 0.88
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
