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
    val channels: Int = 1,
)

/**
 * Generates real 16-bit PCM WAV audio tracks (stereo BGM loops, motion & foley SFX,
 * ambience/room-tone beds, and voiceover wrappers + caption timings) for Remotion projects
 * so videos export with studio-grade offline sound out of the box.
 */
object RemotionAudioGenerator {

    const val DEFAULT_SAMPLE_RATE = 44_100
    const val BUNDLE_BGM_SAMPLE_RATE = 22_050
    const val BUNDLE_BGM_DURATION_SEC = 12.0
    const val DEFAULT_BGM_DURATION_SEC = 16.0

    val SUPPORTED_BGM_STYLES: List<String> = listOf(
        "tech-pulse",
        "cinematic-rise",
        "lofi-chill",
        "upbeat-pop",
        "comedy-quirky",
        "investigative-tension",
        "motivation-piano-drive",
        "corporate-clean",
        "dark-synthwave",
        "acoustic-warm",
        "epic-trailer",
        "ambient-pad",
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
        "swoosh-fast",
        "glitch-zap",
        "cash-register",
        "notification-ping",
        "page-flip",
        "keyboard-tap",
        "alarm-buzz",
        "clock-tick",
        "level-up",
        "error-buzz",
    ) + RemotionAudioExtras.EXTRA_SFX_STYLES

    val SUPPORTED_AMBIENCE_STYLES: List<String> = RemotionAudioExtras.SUPPORTED_AMBIENCE_STYLES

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
            "ambience", "room-tone", "ambient" -> "amb-"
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

    private data class WavPcmLayout(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val blockAlign: Int,
        val byteRate: Int,
        val dataOffset: Int,
        val dataSize: Int,
    )

    private val INLINE_TTS_TAG_RX = Regex("""<[a-zA-Z][a-zA-Z0-9 _-]{0,32}>""")

    /**
     * Strips Gemini TTS inline point-in-time performance tags (e.g. `<short pause>`, `<laugh>`,
     * `<sigh>`) so they remain spoken cues for TTS without leaking into displayed captions.
     */
    fun stripInlineTtsTags(script: String): String =
        script.replace(INLINE_TTS_TAG_RX, " ")
            .replace(Regex("""\s+([,.!?;:])"""), "$1")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /**
     * Splits long voiceover scripts on sentence, clause, then whitespace boundaries so TTS requests
     * never silently truncate past model input limits.
     */
    fun splitScriptIntoTtsChunks(script: String, maxChars: Int = 1600): List<String> {
        val clean = script.trim().replace(Regex("""\s+"""), " ")
        if (clean.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(100)
        if (clean.length <= limit) return listOf(clean)

        val chunks = mutableListOf<String>()
        var remaining = clean
        while (remaining.length > limit) {
            val window = remaining.substring(0, limit + 1)
            val sentenceBreak = Regex("""[.!?](?:\s|$)""").findAll(window).lastOrNull()?.range?.first?.plus(1)
            val clauseBreak = Regex("""[,;:—](?:\s|$)""").findAll(window).lastOrNull()?.range?.first?.plus(1)
            val spaceBreak = window.lastIndexOf(' ').takeIf { it > 0 }
            val splitAt = when {
                sentenceBreak != null && sentenceBreak >= (limit * 0.35).toInt() -> sentenceBreak
                clauseBreak != null && clauseBreak >= (limit * 0.35).toInt() -> clauseBreak
                spaceBreak != null && spaceBreak >= (limit * 0.25).toInt() -> spaceBreak
                else -> limit
            }
            val head = remaining.substring(0, splitAt).trim()
            if (head.isNotEmpty()) chunks.add(head)
            remaining = remaining.substring(splitAt).trimStart()
        }
        if (remaining.isNotEmpty()) chunks.add(remaining)
        return chunks
    }

    fun isWavContainer(bytes: ByteArray): Boolean =
        bytes.size > 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE"

    private fun parseWavPcmLayout(wavBytes: ByteArray): WavPcmLayout? {
        if (!isWavContainer(wavBytes)) return null
        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var byteRate = 0
        var blockAlign = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0
        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4)
            val rawChunkSize = buf.getInt(offset + 4)
            if (rawChunkSize < 0) break
            val payloadOffset = offset + 8
            if (chunkId == "fmt " && rawChunkSize >= 16 && payloadOffset + 16 <= wavBytes.size) {
                audioFormat = buf.getShort(payloadOffset).toInt() and 0xFFFF
                channels = (buf.getShort(payloadOffset + 2).toInt() and 0xFFFF).coerceIn(1, 8)
                sampleRate = buf.getInt(payloadOffset + 4).coerceIn(8_000, 96_000)
                byteRate = buf.getInt(payloadOffset + 8).coerceAtLeast(0)
                blockAlign = (buf.getShort(payloadOffset + 12).toInt() and 0xFFFF).coerceIn(1, 32)
                bitsPerSample = buf.getShort(payloadOffset + 14).toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataOffset = payloadOffset
                dataSize = min(rawChunkSize, wavBytes.size - payloadOffset)
                break
            }
            val nextLong = payloadOffset.toLong() + rawChunkSize.toLong() + (rawChunkSize and 1).toLong()
            if (nextLong <= offset.toLong() || nextLong > wavBytes.size.toLong()) break
            offset = nextLong.toInt()
        }
        if (audioFormat != 1 || sampleRate <= 0 || blockAlign <= 0 || bitsPerSample <= 0 || dataOffset < 0 || dataSize <= 0) {
            return null
        }
        val effectiveByteRate = if (byteRate > 0) byteRate else sampleRate * blockAlign
        return WavPcmLayout(
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            blockAlign = blockAlign,
            byteRate = effectiveByteRate,
            dataOffset = dataOffset,
            dataSize = dataSize,
        )
    }

    /**
     * Concatenates multiple 16-bit PCM WAV tracks seamlessly with an optional silence gap in ms.
     * Resamples linearly when chunks differ in sample rate. Returns null if any chunk is not
     * valid 16-bit PCM WAV or has mismatched channel count.
     */
    fun concatenateWavPcmTracks(tracks: List<ByteArray>, pauseMs: Int = 120): ByteArray? {
        val nonEmpty = tracks.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null
        if (nonEmpty.size == 1) return nonEmpty.first().takeIf { parseWavPcmLayout(it) != null }

        val layouts = nonEmpty.map { parseWavPcmLayout(it) ?: return null }
        val targetRate = layouts.first().sampleRate
        val targetChannels = layouts.first().channels
        val targetBits = layouts.first().bitsPerSample
        if (targetBits != 16 || layouts.any { it.channels != targetChannels || it.bitsPerSample != 16 }) {
            return null
        }

        val outPcm = ByteArrayOutputStream()
        val gapFrames = if (pauseMs > 0) ((targetRate.toLong() * pauseMs) / 1000L).toInt() else 0
        val gapBytes = if (gapFrames > 0) ByteArray(gapFrames * targetChannels * 2) else ByteArray(0)

        nonEmpty.forEachIndexed { idx, bytes ->
            val layout = layouts[idx]
            if (idx > 0 && gapBytes.isNotEmpty()) outPcm.write(gapBytes)
            val usableSize = layout.dataSize - (layout.dataSize % layout.blockAlign)
            if (usableSize <= 0) return@forEachIndexed
            if (layout.sampleRate == targetRate) {
                outPcm.write(bytes, layout.dataOffset, usableSize)
            } else {
                val srcFrames = usableSize / layout.blockAlign
                val dstFrames = ((srcFrames.toLong() * targetRate) / layout.sampleRate).toInt().coerceAtLeast(1)
                val srcBuf = ByteBuffer.wrap(bytes, layout.dataOffset, usableSize).order(ByteOrder.LITTLE_ENDIAN)
                val dstBuf = ByteBuffer.allocate(dstFrames * targetChannels * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (df in 0 until dstFrames) {
                    val pos = df.toDouble() * (srcFrames - 1).coerceAtLeast(0) / (dstFrames - 1).coerceAtLeast(1)
                    val i0 = pos.toInt().coerceIn(0, srcFrames - 1)
                    val i1 = min(i0 + 1, srcFrames - 1)
                    val frac = pos - i0
                    for (ch in 0 until targetChannels) {
                        val s0 = srcBuf.getShort((i0 * targetChannels + ch) * 2).toDouble()
                        val s1 = srcBuf.getShort((i1 * targetChannels + ch) * 2).toDouble()
                        val sample = (s0 + (s1 - s0) * frac).roundToInt().coerceIn(-32768, 32767)
                        dstBuf.putShort(sample.toShort())
                    }
                }
                outPcm.write(dstBuf.array())
            }
        }
        val pcmBytes = outPcm.toByteArray()
        return if (pcmBytes.isEmpty()) null else wrapRawL16PcmToWav(pcmBytes, sampleRate = targetRate, channels = targetChannels)
    }

    fun estimateWavDurationSec(wavBytes: ByteArray, fallbackRate: Int = DEFAULT_SAMPLE_RATE): Double {
        if (!isWavContainer(wavBytes)) return 0.0
        val pcmLayout = parseWavPcmLayout(wavBytes)
        if (pcmLayout != null && pcmLayout.byteRate > 0) {
            return pcmLayout.dataSize.toDouble() / pcmLayout.byteRate.toDouble()
        }
        // Handle non-PCM RIFF/WAVE containers honestly via fmt byteRate + data chunk size.
        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var byteRate = 0
        var dataSize = 0
        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4)
            val rawChunkSize = buf.getInt(offset + 4)
            if (rawChunkSize < 0) break
            val payloadOffset = offset + 8
            if (chunkId == "fmt " && rawChunkSize >= 16 && payloadOffset + 16 <= wavBytes.size) {
                byteRate = buf.getInt(payloadOffset + 8).coerceAtLeast(0)
            } else if (chunkId == "data") {
                dataSize = min(rawChunkSize, wavBytes.size - payloadOffset)
                break
            }
            val nextLong = payloadOffset.toLong() + rawChunkSize.toLong() + (rawChunkSize and 1).toLong()
            if (nextLong <= offset.toLong() || nextLong > wavBytes.size.toLong()) break
            offset = nextLong.toInt()
        }
        return if (byteRate > 0 && dataSize > 0) {
            dataSize.toDouble() / byteRate.toDouble()
        } else {
            0.0
        }
    }

    fun buildAudioDataUri(bytes: ByteArray, mimeType: String = "audio/wav"): String {
        val cleanMime = mimeType.ifBlank { "audio/wav" }
        val b64 = Base64.getEncoder().encodeToString(bytes)
        return "data:$cleanMime;base64,$b64"
    }

    fun generateBgmTrack(
        style: String = "tech-pulse",
        durationSec: Double = DEFAULT_BGM_DURATION_SEC,
        targetPath: String? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "tech-pulse" }
        val safeDur = durationSec.coerceIn(2.0, 32.0)
        val totalSamples = (safeDur * sampleRate).roundToInt().coerceAtLeast(sampleRate)
        val left = DoubleArray(totalSamples)
        val right = DoubleArray(totalSamples)

        val bpm = when (cleanStyle) {
            "ambient-pad" -> 72.0
            "lofi-chill" -> 86.0
            "investigative-tension" -> 92.0
            "acoustic-warm" -> 94.0
            "cinematic-rise" -> 96.0
            "epic-trailer" -> 104.0
            "motivation-piano-drive" -> 110.0
            "corporate-clean" -> 116.0
            "dark-synthwave" -> 118.0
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
            "corporate-clean" -> listOf(
                doubleArrayOf(261.63, 329.63, 392.00, 493.88), // Cmaj7
                doubleArrayOf(196.00, 246.94, 293.66, 440.00), // Gadd9
                doubleArrayOf(220.00, 261.63, 329.63, 392.00), // Am7
                doubleArrayOf(174.61, 220.00, 261.63, 392.00), // Fadd9
            )
            "dark-synthwave" -> listOf(
                doubleArrayOf(110.00, 130.81, 164.81, 246.94), // Am(add9)
                doubleArrayOf(87.31, 130.81, 174.61, 220.00),  // Fmaj7 low
                doubleArrayOf(98.00, 146.83, 196.00, 246.94),  // G
                doubleArrayOf(82.41, 123.47, 164.81, 196.00),  // Em
            )
            "acoustic-warm" -> listOf(
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G
                doubleArrayOf(164.81, 196.00, 246.94, 329.63), // Em
                doubleArrayOf(130.81, 196.00, 261.63, 329.63), // C
                doubleArrayOf(146.83, 220.00, 293.66, 369.99), // D
            )
            "epic-trailer" -> listOf(
                doubleArrayOf(73.42, 110.00, 146.83, 220.00),  // D5 heavy
                doubleArrayOf(58.27, 87.31, 116.54, 174.61),   // Bb5
                doubleArrayOf(65.41, 98.00, 130.81, 196.00),   // C5
                doubleArrayOf(82.41, 110.00, 164.81, 220.00),  // Asus4/E
            )
            "ambient-pad" -> listOf(
                doubleArrayOf(174.61, 220.00, 261.63, 329.63), // Fmaj7 airy
                doubleArrayOf(130.81, 196.00, 246.94, 329.63), // Cmaj7
                doubleArrayOf(196.00, 246.94, 293.66, 392.00), // G6
                doubleArrayOf(164.81, 220.00, 246.94, 329.63), // Em7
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
            "corporate-clean" -> doubleArrayOf(523.25, 659.25, 783.99, 659.25, 587.33, 783.99, 987.77, 783.99)
            "dark-synthwave" -> doubleArrayOf(220.00, 261.63, 329.63, 220.00, 246.94, 329.63, 392.00, 329.63)
            "acoustic-warm" -> doubleArrayOf(392.00, 493.88, 587.33, 493.88, 392.00, 523.25, 659.25, 587.33)
            "epic-trailer" -> doubleArrayOf(146.83, 220.00, 293.66, 220.00, 146.83, 174.61, 220.00, 293.66)
            "ambient-pad" -> doubleArrayOf(349.23, 440.00, 523.25, 440.00, 329.63, 392.00, 523.25, 392.00)
            else -> doubleArrayOf(523.25, 659.25, 783.99, 987.77, 783.99, 659.25, 523.25, 392.00)
        }

        val rng = RemotionDspSynth.NoiseRng(1337u)
        val padLp = RemotionDspSynth.BiquadFilter(sampleRate)
        val padLpR = RemotionDspSynth.BiquadFilter(sampleRate)
        val padCutoffHz = when (cleanStyle) {
            "lofi-chill", "ambient-pad" -> 1450.0
            "investigative-tension", "dark-synthwave" -> 1650.0
            "acoustic-warm" -> 2400.0
            "epic-trailer", "cinematic-rise" -> 2200.0
            else -> 3100.0
        }
        padLp.configure("lp", padCutoffHz, 0.75)
        padLpR.configure("lp", padCutoffHz, 0.75)
        val hatHp = RemotionDspSynth.BiquadFilter(sampleRate)
        hatHp.configure("hp", 5200.0, 0.8)
        val reverb = RemotionDspSynth.StereoReverb(
            sampleRate = sampleRate,
            roomSize = when (cleanStyle) {
                "ambient-pad", "cinematic-rise", "epic-trailer" -> 0.78
                "motivation-piano-drive", "acoustic-warm" -> 0.58
                "lofi-chill" -> 0.45
                else -> 0.38
            },
            damping = if (cleanStyle == "lofi-chill") 0.58 else 0.36,
        )

        val usePluckArp = cleanStyle in setOf("acoustic-warm", "comedy-quirky", "lofi-chill")
        val useFmKeys = cleanStyle in setOf("motivation-piano-drive", "corporate-clean", "upbeat-pop")
        val pluckCache = if (usePluckArp) {
            val pluckLen = (eighthSec * sampleRate * 1.45).roundToInt().coerceAtLeast(512)
            arpNotes.mapIndexed { idx, freq ->
                RemotionDspSynth.karplusStrongPluck(
                    freq = freq,
                    sampleRate = sampleRate,
                    sampleCount = pluckLen,
                    damping = if (cleanStyle == "comedy-quirky") 0.986 else 0.994,
                    brightness = if (cleanStyle == "lofi-chill") 0.32 else 0.62,
                    seed = (701 + idx * 97).toUInt(),
                )
            }
        } else {
            emptyList()
        }

        val fadeSamples = (0.14 * sampleRate).roundToInt().coerceAtLeast(1)
        var snareLp = 0.0
        val padShape = when (cleanStyle) {
            "dark-synthwave", "epic-trailer" -> "saw"
            "ambient-pad", "cinematic-rise" -> "tri"
            else -> "sine"
        }

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val barPos = t / (beatSec * 4.0)
            val barIdx = barPos.toInt()
            val chordIdx = barIdx % chordProgression.size
            val chord = chordProgression[chordIdx]
            val rootFreq = chord[0] * 0.5
            // Subtle 4-bar arrangement variation so longer loops breathe organically
            val sectionLift = 0.88 + 0.12 * sin(2.0 * PI * (barIdx % 8) / 8.0)

            // Warm detuned unison pad chords split gently across stereo field
            var padL = 0.0
            var padR = 0.0
            for ((ci, freq) in chord.withIndex()) {
                val voice = RemotionDspSynth.detunedUnison(freq, t, voices = 3, detuneCents = 9.0, shape = padShape) * 0.55 +
                    sin(2.0 * PI * freq * 0.5 * t) * 0.25
                val pan = ci.toDouble() / (chord.size - 1).coerceAtLeast(1)
                padL += voice * (1.0 - pan * 0.38)
                padR += voice * (0.62 + pan * 0.38)
            }
            val normDiv = chord.size.toDouble().coerceAtLeast(1.0)
            val padMix = when (cleanStyle) {
                "comedy-quirky" -> 0.18
                "investigative-tension" -> 0.32
                "motivation-piano-drive" -> 0.44
                "ambient-pad" -> 0.62
                else -> 0.38
            } * sectionLift
            padL = padLp.process(padL / normDiv) * padMix
            padR = padLpR.process(padR / normDiv) * padMix * 0.96

            // Anchored bassline groove following chord root
            val beatIdx = (t / beatSec).toInt()
            val beatLocal = t - beatIdx * beatSec
            val bassFreq = when (cleanStyle) {
                "comedy-quirky" -> if (beatIdx % 2 == 1) rootFreq * 1.5 else rootFreq
                "investigative-tension" -> if (beatIdx % 4 == 3) rootFreq * 1.189 else rootFreq
                else -> rootFreq
            }.coerceIn(38.0, 220.0)
            val bassDecay = when (cleanStyle) {
                "comedy-quirky" -> 9.5
                "cinematic-rise", "epic-trailer" -> 2.4
                "investigative-tension" -> 4.8
                else -> 5.8
            }
            val bassEnv = exp(-beatLocal * bassDecay) * min(1.0, beatLocal / 0.008)
            val bassGain = when (cleanStyle) {
                "comedy-quirky" -> 0.24
                "cinematic-rise", "epic-trailer" -> 0.34
                "investigative-tension" -> 0.30
                else -> 0.26
            }
            val bass = (sin(2.0 * PI * bassFreq * t) + 0.22 * RemotionDspSynth.warmSaw(2.0 * PI * bassFreq * t)) * bassEnv * bassGain

            // Kick on rhythmic beats with transient click + low sub sweep
            val hasKick = when (cleanStyle) {
                "ambient-pad" -> false
                "cinematic-rise" -> beatIdx % 4 == 0
                "lofi-chill", "investigative-tension" -> beatIdx % 2 == 0
                else -> true
            }
            val kick = if (hasKick && beatLocal < 0.20) {
                val baseLow = if (cleanStyle == "investigative-tension" || cleanStyle == "epic-trailer") 42.0 else 48.0
                val pitchEnv = baseLow + 112.0 * exp(-beatLocal * 30.0)
                val ampEnv = exp(-beatLocal * 14.5) * min(1.0, beatLocal / 0.003)
                val click = if (beatLocal < 0.012) rng.pink() * exp(-beatLocal * 190.0) * 0.28 else 0.0
                val gain = if (cleanStyle == "comedy-quirky") 0.32 else 0.44
                (sin(2.0 * PI * pitchEnv * beatLocal) + click) * ampEnv * gain
            } else {
                0.0
            }

            // Crisp snare/clap backbeat using pink noise + woody body
            val isBackbeat = beatIdx % 2 == 1
            val snare = when (cleanStyle) {
                "tech-pulse", "upbeat-pop", "motivation-piano-drive", "dark-synthwave" -> if (isBackbeat && beatLocal < 0.14) {
                    snareLp += 0.42 * (rng.pink() - snareLp)
                    val tone = sin(2.0 * PI * 190.0 * beatLocal) * exp(-beatLocal * 34.0) * 0.30
                    (snareLp * 0.85 + tone) * exp(-beatLocal * 22.0) * 0.32
                } else 0.0
                "lofi-chill" -> if (isBackbeat && beatLocal < 0.11) {
                    snareLp += 0.25 * (rng.pink() - snareLp)
                    snareLp * exp(-beatLocal * 26.0) * 0.20
                } else 0.0
                "comedy-quirky" -> if (isBackbeat && beatLocal < 0.07) {
                    (sin(2.0 * PI * 680.0 * beatLocal) * 0.55 + rng.white() * 0.45) * exp(-beatLocal * 56.0) * 0.20
                } else 0.0
                else -> 0.0
            }

            // Hi-hat / woodblock / suspense tick on 8th notes with slight stereo pan
            val eighthIdx = (t / eighthSec).toInt()
            val eighthLocal = t - eighthIdx * eighthSec
            val hatAmp = if (eighthIdx % 2 == 1) 0.10 else 0.042
            val hat = when (cleanStyle) {
                "cinematic-rise", "ambient-pad" -> 0.0
                "investigative-tension" -> if (eighthLocal < 0.038) {
                    (sin(2.0 * PI * 1950.0 * eighthLocal) * 0.48 + hatHp.process(rng.white()) * 0.52) *
                        exp(-eighthLocal * 88.0) * (if (eighthIdx % 2 == 0) 0.15 else 0.07)
                } else 0.0
                "comedy-quirky" -> if (eighthLocal < 0.05) {
                    val woodFreq = if (eighthIdx % 2 == 1) 980.0 else 740.0
                    RemotionDspSynth.fmVoice(woodFreq, eighthLocal, 1.9, 1.1, 45.0, 62.0, 0.002) * 0.18
                } else 0.0
                else -> if (eighthLocal < 0.048) {
                    hatHp.process(rng.white()) * exp(-eighthLocal * 92.0) * hatAmp
                } else 0.0
            }
            val hatPan = if (eighthIdx % 2 == 0) 0.35 else 0.65

            // Subtle warm vinyl crackle texture for lofi-chill
            val crackle = if (cleanStyle == "lofi-chill") {
                val n = rng.white()
                if (n > 0.9962) (n - 0.9962) * 26.0 else 0.0
            } else {
                0.0
            }

            // Melodic Karplus-Strong pluck, 2-op FM felt piano, or warm harmonic arp
            val arpNoteIdx = (eighthIdx + (barIdx % 2) * 2) % arpNotes.size
            val arpNote = arpNotes[arpNoteIdx]
            val localSample = (eighthLocal * sampleRate).roundToInt().coerceAtLeast(0)
            val arpGain = when (cleanStyle) {
                "comedy-quirky" -> 0.30
                "motivation-piano-drive" -> 0.28
                "acoustic-warm" -> 0.32
                "ambient-pad" -> 0.14
                "investigative-tension" -> 0.16
                else -> 0.20
            } * sectionLift
            val arpBody = when {
                usePluckArp && localSample < pluckCache[arpNoteIdx].size -> pluckCache[arpNoteIdx][localSample]
                useFmKeys -> RemotionDspSynth.fmVoice(
                    carrierFreq = arpNote,
                    t = eighthLocal,
                    modRatio = if (cleanStyle == "motivation-piano-drive") 2.0 else 3.0,
                    modIndex = if (cleanStyle == "motivation-piano-drive") 1.35 else 0.95,
                    modDecay = 9.0,
                    ampDecay = 5.2,
                    attack = 0.006,
                )
                else -> {
                    val decay = if (cleanStyle == "investigative-tension") 13.0 else 9.0
                    (sin(2.0 * PI * arpNote * t) + 0.24 * sin(2.0 * PI * arpNote * 2.0 * t)) * exp(-eighthLocal * decay)
                }
            }
            val arp = arpBody * arpGain
            val arpPan = 0.3 + 0.4 * ((eighthIdx % 4) / 3.0)

            // Dynamic swell for cinematic, epic, and motivation arcs
            val swellGain = when (cleanStyle) {
                "cinematic-rise" -> 0.58 + 0.42 * (t / safeDur)
                "epic-trailer" -> 0.64 + 0.36 * (t / safeDur)
                "motivation-piano-drive" -> 0.80 + 0.20 * (t / safeDur)
                else -> 1.0
            }

            val loopFade = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > totalSamples - fadeSamples -> (totalSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }

            val center = bass + kick + snare * 0.9 + crackle
            val dryL = (padL + center + hat * (1.0 - hatPan) * 1.4 + arp * (1.0 - arpPan) * 1.4) * swellGain
            val dryR = (padR + center + hat * hatPan * 1.4 + arp * arpPan * 1.4) * swellGain
            val revWet = when (cleanStyle) {
                "ambient-pad", "cinematic-rise", "epic-trailer" -> 0.34
                "motivation-piano-drive", "acoustic-warm", "lofi-chill" -> 0.24
                else -> 0.16
            }
            val (revL, revR) = reverb.process(dryL, dryR, revWet)
            left[i] = revL * loopFade
            right[i] = revR * loopFade
        }

        val stereoPcm = RemotionDspSynth.masterStereo(
            left = left,
            right = right,
            width = if (cleanStyle == "ambient-pad" || cleanStyle == "cinematic-rise") 1.38 else 1.24,
            drive = 1.06,
            targetPeak = 0.90,
        )
        val wavBytes = RemotionDspSynth.encodeInterleavedWav(stereoPcm, sampleRate = sampleRate, channels = 2)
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
            channels = 2,
        )
    }

    fun generateAmbienceTrack(
        style: String = "studio-air",
        durationSec: Double = 10.0,
        targetPath: String? = null,
        sampleRate: Int = BUNDLE_BGM_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "studio-air" }
        val safeDur = durationSec.coerceIn(2.0, 30.0)
        val (left, right) = RemotionAudioExtras.synthesizeAmbienceStereo(cleanStyle, sampleRate, safeDur)
        val stereoPcm = RemotionDspSynth.masterStereo(
            left = left,
            right = right,
            width = 1.30,
            drive = 1.0,
            targetPeak = 0.65,
        )
        val wavBytes = RemotionDspSynth.encodeInterleavedWav(stereoPcm, sampleRate = sampleRate, channels = 2)
        val path = normalizeAudioPath(targetPath, kind = "ambience", styleOrName = cleanStyle)
        return GeneratedRemotionAudio(
            path = path,
            publicUrl = toPublicUrl(path),
            staticFileArg = toStaticFileArg(path),
            mimeType = "audio/wav",
            wavBytes = wavBytes,
            dataUri = buildAudioDataUri(wavBytes, "audio/wav"),
            durationSec = safeDur,
            sampleRate = sampleRate,
            source = "synthesizer:ambience:$cleanStyle",
            channels = 2,
        )
    }

    private val starterAudioBundleCache: Map<String, String> by lazy {
        val bundle = LinkedHashMap<String, String>()
        for (style in SUPPORTED_BGM_STYLES) {
            val targetPath = if (style == "tech-pulse") {
                "public/audio/bgm-pulse.wav"
            } else {
                "public/audio/bgm-$style.wav"
            }
            val track = generateBgmTrack(
                style = style,
                durationSec = BUNDLE_BGM_DURATION_SEC,
                targetPath = targetPath,
                sampleRate = BUNDLE_BGM_SAMPLE_RATE,
            )
            bundle[track.path] = track.dataUri
        }
        for (style in SUPPORTED_SFX_STYLES) {
            val track = generateSfxTrack(
                style = style,
                targetPath = "public/audio/sfx-$style.wav",
                sampleRate = BUNDLE_BGM_SAMPLE_RATE,
            )
            bundle[track.path] = track.dataUri
        }
        for (style in SUPPORTED_AMBIENCE_STYLES) {
            val track = generateAmbienceTrack(
                style = style,
                durationSec = 8.0,
                targetPath = "public/audio/amb-$style.wav",
                sampleRate = BUNDLE_BGM_SAMPLE_RATE,
            )
            bundle[track.path] = track.dataUri
        }
        bundle
    }

    /**
     * Returns all pre-bundled stereo starter WAV tracks (12 genre BGMs + 42 pro SFX + 4 ambience beds)
     * as `public/audio/ *.wav` -> data URI map, cached lazily so project scaffolding is instant.
     */
    fun getStarterAudioBundle(): Map<String, String> = starterAudioBundleCache

    fun generateSfxTrack(
        style: String = "whoosh",
        targetPath: String? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): GeneratedRemotionAudio {
        val cleanStyle = style.trim().lowercase().ifBlank { "whoosh" }
        val extraDur = RemotionAudioExtras.durationForExtraSfx(cleanStyle)
        if (extraDur != null) {
            val extraPair = RemotionAudioExtras.synthesizeExtraSfxStereo(cleanStyle, sampleRate, extraDur)
            if (extraPair != null) {
                val (el, er) = extraPair
                val fadeSamples = (0.012 * sampleRate).roundToInt().coerceIn(32, el.size / 4)
                for (i in 0 until fadeSamples) {
                    val g = i.toDouble() / fadeSamples
                    el[el.size - 1 - i] *= g
                    er[er.size - 1 - i] *= g
                }
                val pcm = RemotionDspSynth.masterStereo(el, er, width = 1.28, drive = 1.08, targetPeak = 0.92)
                val wavBytes = RemotionDspSynth.encodeInterleavedWav(pcm, sampleRate = sampleRate, channels = 2)
                val path = normalizeAudioPath(targetPath, kind = "sfx", styleOrName = cleanStyle)
                return GeneratedRemotionAudio(
                    path = path,
                    publicUrl = toPublicUrl(path),
                    staticFileArg = toStaticFileArg(path),
                    mimeType = "audio/wav",
                    wavBytes = wavBytes,
                    dataUri = buildAudioDataUri(wavBytes, "audio/wav"),
                    durationSec = extraDur,
                    sampleRate = sampleRate,
                    source = "synthesizer:sfx-$cleanStyle",
                    channels = 2,
                )
            }
        }
        val durationSec = when (cleanStyle) {
            "typewriter-tick", "keyboard-tap" -> 0.14
            "clock-tick" -> 0.16
            "pop", "tick", "swoosh-fast" -> 0.24
            "camera-shutter", "page-flip" -> 0.26
            "glitch-zap" -> 0.30
            "error-buzz" -> 0.34
            "highlight-swish", "notification-ping" -> 0.38
            "censor-bleep" -> 0.42
            "cash-register" -> 0.46
            "record-scratch" -> 0.52
            "chime", "alarm-buzz" -> 0.55
            "rimshot" -> 0.58
            "level-up" -> 0.68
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
                "swoosh-fast" -> {
                    val bellEnv = sin(PI * norm)
                    val cutoff = 0.08 + 0.55 * bellEnv
                    lpState += cutoff * (noise() - lpState)
                    val air = sin(2.0 * PI * (340.0 + 1250.0 * norm) * t) * 0.22
                    (lpState * 0.82 + air) * bellEnv * 0.88
                }
                "glitch-zap" -> {
                    val stepFreq = if (((t * 48.0).toInt() % 2) == 0) 980.0 - 600.0 * norm else 220.0 + 1400.0 * norm
                    phaseAcc += 2.0 * PI * stepFreq / sampleRate
                    val env = exp(-t * 9.0) * min(1.0, t / 0.003)
                    (sin(phaseAcc) * 0.65 + noise() * 0.35) * env * 0.80
                }
                "cash-register" -> {
                    val kaching1 = if (t < 0.12) sin(2.0 * PI * 2093.0 * t) * exp(-t * 22.0) * 0.55 else 0.0
                    val t2 = t - 0.09
                    val kaching2 = if (t2 >= 0.0) (sin(2.0 * PI * 2637.0 * t2) * 0.6 + sin(2.0 * PI * 3951.0 * t2) * 0.35) * exp(-t2 * 7.5) * 0.78 else 0.0
                    val drawer = if (t < 0.06) noise() * exp(-t * 48.0) * 0.35 else 0.0
                    (kaching1 + kaching2 + drawer) * 0.82
                }
                "notification-ping" -> {
                    val env1 = exp(-t * 14.0) * min(1.0, t / 0.005)
                    val t2 = t - 0.08
                    val n2 = if (t2 >= 0.0) sin(2.0 * PI * 1318.5 * t2) * exp(-t2 * 10.0) * 0.68 else 0.0
                    (sin(2.0 * PI * 880.0 * t) * env1 * 0.55 + n2) * 0.80
                }
                "page-flip" -> {
                    lpState += 0.32 * (noise() - lpState)
                    val env = sin(PI * norm) * exp(-t * 4.5)
                    lpState * env * 0.92
                }
                "keyboard-tap" -> {
                    val env = exp(-t * 95.0) * min(1.0, t / 0.002)
                    val body = sin(2.0 * PI * 1750.0 * t) * 0.35 + sin(2.0 * PI * 620.0 * t) * 0.30
                    (body + noise() * 0.55) * env * 0.76
                }
                "alarm-buzz" -> {
                    val pulse = if ((t * 12.0).toInt() % 2 == 0) 1.0 else 0.15
                    val tone = sin(2.0 * PI * 880.0 * t) * 0.6 + sin(2.0 * PI * 1760.0 * t) * 0.28
                    tone * pulse * min(1.0, t / 0.01) * 0.68
                }
                "clock-tick" -> {
                    val env = exp(-t * 88.0) * min(1.0, t / 0.002)
                    (sin(2.0 * PI * 2400.0 * t) * 0.5 + noise() * 0.4) * env * 0.72
                }
                "level-up" -> {
                    val noteFreq = when {
                        t < 0.12 -> 523.25
                        t < 0.24 -> 659.25
                        t < 0.36 -> 783.99
                        else -> 1046.50
                    }
                    val localT = when {
                        t < 0.12 -> t
                        t < 0.24 -> t - 0.12
                        t < 0.36 -> t - 0.24
                        else -> t - 0.36
                    }
                    val env = exp(-localT * (if (t >= 0.36) 5.5 else 11.0)) * min(1.0, localT / 0.006)
                    (sin(2.0 * PI * noteFreq * t) * 0.7 + sin(2.0 * PI * noteFreq * 2.0 * t) * 0.25) * env * 0.78
                }
                "error-buzz" -> {
                    val gate = if (t < 0.14 || (t in 0.18..0.32)) 1.0 else 0.0
                    val buzz = sin(2.0 * PI * 155.0 * t) * 0.55 + sin(2.0 * PI * 232.0 * t) * 0.40
                    buzz * gate * min(1.0, t / 0.006) * 0.78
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

        // Upgrade classic mono SFX buffer into rich stereo with Schroeder room tail & soft-clip limiter
        val left = DoubleArray(totalSamples)
        val right = DoubleArray(totalSamples)
        val reverb = RemotionDspSynth.StereoReverb(sampleRate, roomSize = 0.42, damping = 0.40)
        val wet = when (cleanStyle) {
            "vine-boom", "sub-impact", "bass-drop", "cinematic-riser", "news-stinger", "chime", "cash-register" -> 0.22
            "whoosh", "swoosh-fast", "highlight-swish", "rimshot", "level-up" -> 0.14
            else -> 0.06
        }
        for (i in 0 until totalSamples) {
            val mono = pcm[i].toDouble() / Short.MAX_VALUE.toDouble()
            val norm = i.toDouble() / totalSamples.toDouble()
            val pan = when (cleanStyle) {
                "whoosh", "swoosh-fast", "highlight-swish" -> 0.25 + 0.5 * norm
                else -> 0.5
            }
            val inL = mono * (1.2 - pan * 0.4)
            val inR = mono * (0.8 + pan * 0.4)
            val (rl, rr) = reverb.process(inL, inR, wet)
            left[i] = rl
            right[i] = rr
        }
        val stereoPcm = RemotionDspSynth.masterStereo(left, right, width = 1.26, drive = 1.08, targetPeak = 0.92)
        val wavBytes = RemotionDspSynth.encodeInterleavedWav(stereoPcm, sampleRate = sampleRate, channels = 2)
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
            channels = 2,
        )
    }

    /**
     * Pulls overlapping previous word endMs back to the next word's startMs so words never flash
     * simultaneously and NEVER push subsequent words forward (eliminates cumulative drift).
     */
    fun normalizeMonotonicCues(
        cues: List<RemotionCaptionCue>,
        totalMs: Long = Long.MAX_VALUE,
    ): List<RemotionCaptionCue> {
        if (cues.isEmpty()) return emptyList()
        val hasBound = totalMs < Long.MAX_VALUE && totalMs > 0L
        val ordered = cues
            .filter { it.text.isNotBlank() }
            .sortedBy { it.startMs }
        if (ordered.isEmpty()) return emptyList()

        val out = ArrayList<RemotionCaptionCue>(ordered.size)
        for (i in ordered.indices) {
            val raw = ordered[i]
            var startMs = raw.startMs.coerceAtLeast(0L)
            if (hasBound) startMs = startMs.coerceAtMost(max(0L, totalMs - 20L))
            var endMs = max(startMs + 20L, raw.endMs)
            if (hasBound) endMs = endMs.coerceAtMost(totalMs)

            if (out.isNotEmpty()) {
                val prev = out.last()
                if (startMs < prev.startMs) {
                    startMs = prev.startMs
                    endMs = max(startMs + 20L, endMs)
                    if (hasBound) endMs = endMs.coerceAtMost(totalMs)
                }
                if (prev.endMs > startMs) {
                    val clampedPrevEnd = if (startMs > prev.startMs) {
                        max(prev.startMs + 1L, startMs)
                    } else {
                        prev.endMs
                    }
                    out[out.lastIndex] = prev.copy(endMs = clampedPrevEnd)
                }
            }
            out.add(RemotionCaptionCue(text = raw.text.trim(), startMs = startMs, endMs = max(startMs + 1L, endMs)))
        }
        return out
    }

    private fun findWavPcmLayout(wavBytes: ByteArray): Triple<Int, Int, Int>? {
        val layout = parseWavPcmLayout(wavBytes) ?: return null
        if (layout.dataSize < layout.blockAlign * 4) return null
        return Triple(layout.sampleRate, layout.blockAlign, layout.dataOffset)
    }

    /**
     * Detects real spoken phrase segments in a 16-bit PCM WAV by finding silence gaps >= [minSilenceMs],
     * so offline voiceover captions wait naturally during pauses instead of racing ahead.
     */
    fun detectSpeechSegmentsMs(
        wavBytes: ByteArray?,
        totalMs: Long,
        minSilenceMs: Long = 180L,
        minSpeechMs: Long = 60L,
    ): List<Pair<Long, Long>> {
        if (totalMs <= 0L) return emptyList()
        if (wavBytes == null) return listOf(0L to totalMs)
        val layout = parseWavPcmLayout(wavBytes) ?: return listOf(0L to totalMs)
        if (layout.bitsPerSample != 16 || layout.dataSize < layout.blockAlign * 4) return listOf(0L to totalMs)
        val sampleRate = layout.sampleRate
        val blockAlign = layout.blockAlign
        val dataOffset = layout.dataOffset
        val pcmBytes = layout.dataSize.coerceAtLeast(0)
        val totalSamples = pcmBytes / blockAlign
        val winMs = 20L
        val winSamples = max(1, (sampleRate * 0.02).roundToInt())
        val winCount = totalSamples / winSamples
        if (winCount < 4) return listOf(0L to totalMs)

        val rms = DoubleArray(winCount)
        var peak = 0.0
        val pcmBuf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (w in 0 until winCount) {
            var sumSq = 0.0
            val baseByte = w * winSamples * blockAlign
            for (s in 0 until winSamples) {
                val sampleIdx = baseByte + s * blockAlign
                if (sampleIdx + 1 >= pcmBytes) break
                val v = pcmBuf.getShort(dataOffset + sampleIdx).toDouble() / 32768.0
                sumSq += v * v
            }
            val r = kotlin.math.sqrt(sumSq / winSamples.toDouble())
            rms[w] = r
            if (r > peak) peak = r
        }
        if (peak <= 0.001) return listOf(0L to totalMs)

        val sortedRms = rms.sortedArray()
        val noiseFloor = sortedRms[(winCount * 0.15).toInt().coerceIn(0, winCount - 1)]
        val threshold = max(peak * 0.032, noiseFloor * 2.2).coerceAtMost(peak * 0.35)
        val minSilenceWins = max(1, (minSilenceMs / winMs).toInt())
        val minSpeechWins = max(1, (minSpeechMs / winMs).toInt())

        val rawSegs = mutableListOf<Pair<Int, Int>>()
        var inSpeech = false
        var segStart = 0
        var lastSpeechWin = 0
        var silenceRun = 0
        for (w in 0 until winCount) {
            if (rms[w] >= threshold) {
                if (!inSpeech) {
                    inSpeech = true
                    segStart = w
                }
                lastSpeechWin = w
                silenceRun = 0
            } else if (inSpeech) {
                silenceRun += 1
                if (silenceRun >= minSilenceWins) {
                    if (lastSpeechWin - segStart + 1 >= minSpeechWins) {
                        rawSegs.add(segStart to (lastSpeechWin + 1))
                    }
                    inSpeech = false
                    silenceRun = 0
                }
            }
        }
        if (inSpeech && lastSpeechWin - segStart + 1 >= minSpeechWins) {
            rawSegs.add(segStart to (lastSpeechWin + 1))
        }
        if (rawSegs.isEmpty()) return listOf(0L to totalMs)

        val padded = ArrayList<Pair<Long, Long>>(rawSegs.size)
        for ((idx, seg) in rawSegs.withIndex()) {
            val rawS = (seg.first * winMs - 20L).coerceIn(0L, totalMs)
            val rawE = (seg.second * winMs + 40L).coerceIn(min(totalMs, rawS + 40L), totalMs)
            if (idx > 0) {
                val prev = padded.last()
                if (rawS <= prev.second) {
                    padded[padded.lastIndex] = prev.first to max(prev.second, rawE)
                    continue
                }
            }
            padded.add(rawS to rawE)
        }
        return padded
    }

    private fun estimateSyllableWeight(rawWord: String): Double {
        val cleanLower = rawWord.lowercase().replace(Regex("[^a-z0-9]"), "")
        if (cleanLower.isEmpty()) return 1.0
        val vowelGroups = Regex("[aeiouy]+").findAll(cleanLower).count()
        val syllables = max(1, vowelGroups).toDouble()
        val lengthFactor = (cleanLower.length.coerceIn(1, 14) * 0.22)
        val shortConnectors = setOf("di", "ke", "dari", "dan", "yang", "atau", "in", "on", "at", "to", "of", "a", "an", "the")
        val connectorAdj = if (cleanLower in shortConnectors) -0.35 else 0.0
        val pauseBoost = when {
            rawWord.endsWith(".") || rawWord.endsWith("!") || rawWord.endsWith("?") -> 1.65
            rawWord.endsWith(",") || rawWord.endsWith(";") || rawWord.endsWith(":") -> 0.85
            else -> 0.0
        }
        return (syllables * 1.35 + lengthFactor + connectorAdj + pauseBoost).coerceAtLeast(0.8)
    }

    private fun splitWordsIntoClauses(words: List<String>): List<List<String>> {
        val clauses = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        for (w in words) {
            current.add(w)
            if (w.endsWith(".") || w.endsWith("!") || w.endsWith("?") ||
                w.endsWith(",") || w.endsWith(";") || w.endsWith(":") || w.endsWith("—")
            ) {
                clauses.add(current.toList())
                current.clear()
            }
        }
        if (current.isNotEmpty()) clauses.add(current.toList())
        return clauses
    }

    private fun distributeWordsAcrossWindow(
        words: List<String>,
        startMs: Long,
        endMs: Long,
    ): List<RemotionCaptionCue> {
        if (words.isEmpty()) return emptyList()
        val safeEnd = max(startMs + (words.size * 25L), endMs)
        val activeMs = (safeEnd - startMs).coerceAtLeast(25L)
        val weights = words.map(::estimateSyllableWeight)
        val totalWeight = weights.sum().coerceAtLeast(1.0)
        var cursorMs = startMs
        val out = ArrayList<RemotionCaptionCue>(words.size)
        words.forEachIndexed { idx, word ->
            val sliceMs = if (idx == words.lastIndex) {
                (safeEnd - cursorMs).coerceAtLeast(25L)
            } else {
                ((weights[idx] / totalWeight) * activeMs).roundToInt().toLong().coerceAtLeast(45L)
            }
            val nextEnd = min(safeEnd, cursorMs + sliceMs)
            out.add(RemotionCaptionCue(text = word, startMs = cursorMs, endMs = max(cursorMs + 25L, nextEnd)))
            cursorMs = nextEnd
        }
        return out
    }

    fun buildWordCaptionCues(
        text: String,
        durationSec: Double,
        wavBytes: ByteArray? = null,
    ): List<RemotionCaptionCue> {
        val cleanText = stripInlineTtsTags(text)
        val words = cleanText.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val totalMs = max(500L, (durationSec * 1000.0).roundToInt().toLong())
        val speechSegments = detectSpeechSegmentsMs(wavBytes, totalMs)
            .ifEmpty { listOf(0L to totalMs) }

        val cues = if (speechSegments.size >= 2) {
            val clauses = splitWordsIntoClauses(words)
            if (clauses.size == speechSegments.size) {
                // Exact 1:1 clause-to-speech-phrase lock!
                clauses.zip(speechSegments).flatMap { (clauseWords, seg) ->
                    distributeWordsAcrossWindow(clauseWords, seg.first, seg.second)
                }
            } else {
                // Proportional allocation across real active speech segments (skips real silences!).
                val totalSpeechMs = speechSegments.sumOf { (it.second - it.first).coerceAtLeast(1L) }.toDouble()
                val weights = words.map(::estimateSyllableWeight)
                val totalWeight = weights.sum().coerceAtLeast(1.0)
                val cumSpeech = DoubleArray(speechSegments.size + 1)
                speechSegments.forEachIndexed { idx, seg ->
                    cumSpeech[idx + 1] = cumSpeech[idx] + (seg.second - seg.first).coerceAtLeast(1L)
                }
                fun speechPosToMs(pos: Double): Long {
                    val clamped = pos.coerceIn(0.0, totalSpeechMs)
                    for (idx in speechSegments.indices) {
                        val s0 = cumSpeech[idx]
                        val s1 = cumSpeech[idx + 1]
                        if (clamped <= s1 || idx == speechSegments.lastIndex) {
                            val local = (clamped - s0).coerceAtLeast(0.0)
                            return (speechSegments[idx].first + local.roundToInt()).coerceIn(0L, totalMs)
                        }
                    }
                    return totalMs
                }
                var accWeight = 0.0
                words.mapIndexed { idx, word ->
                    val wStart = speechPosToMs((accWeight / totalWeight) * totalSpeechMs)
                    accWeight += weights[idx]
                    val wEnd = max(wStart + 25L, speechPosToMs((accWeight / totalWeight) * totalSpeechMs))
                    RemotionCaptionCue(text = word, startMs = wStart, endMs = min(totalMs, wEnd))
                }
            }
        } else {
            val seg = speechSegments.first()
            distributeWordsAcrossWindow(words, seg.first, seg.second)
        }
        return normalizeMonotonicCues(cues, totalMs)
    }

    private fun normalizeAlignToken(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]"), "")

    private fun alignTokensMatch(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (a.length >= 4 && b.length >= 4 && (a.startsWith(b.take(4)) || b.startsWith(a.take(4)))) return true
        if (kotlin.math.abs(a.length - b.length) <= 1 && max(a.length, b.length) >= 4) {
            var i = 0
            var j = 0
            var edits = 0
            while (i < a.length && j < b.length) {
                if (a[i] == b[j]) {
                    i++; j++
                } else {
                    edits++
                    if (edits > 1) return false
                    when {
                        a.length > b.length -> i++
                        b.length > a.length -> j++
                        else -> { i++; j++ }
                    }
                }
            }
            return edits + (a.length - i) + (b.length - j) <= 1
        }
        return false
    }

    /**
     * Aligns the exact verified [scriptText] (preserving spelling, casing, and punctuation) onto
     * real acoustic word timestamps returned by faster-whisper. Unmatched tokens interpolate smoothly
     * between neighboring matched anchors so captions stay locked to the actual voiceover waveform.
     */
    fun alignScriptToWhisperWords(
        scriptText: String,
        whisperWords: List<RemotionCaptionCue>,
        totalMs: Long,
    ): List<RemotionCaptionCue> {
        val cleanScript = stripInlineTtsTags(scriptText)
        val scriptTokens = cleanScript.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (scriptTokens.isEmpty()) return normalizeMonotonicCues(whisperWords, totalMs)
        val cleanWhisper = normalizeMonotonicCues(whisperWords, totalMs)
        if (cleanWhisper.isEmpty()) return buildWordCaptionCues(cleanScript, totalMs / 1000.0)

        val normS = scriptTokens.map(::normalizeAlignToken)
        val normW = cleanWhisper.map { normalizeAlignToken(it.text) }
        val m = scriptTokens.size
        val n = cleanWhisper.size

        // Guard DP table size for unusually long scripts.
        val anchorMap = arrayOfNulls<RemotionCaptionCue>(m)
        if (m * n <= 250_000) {
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in m - 1 downTo 0) {
                for (j in n - 1 downTo 0) {
                    dp[i][j] = if (alignTokensMatch(normS[i], normW[j])) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        max(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < m && j < n) {
                if (alignTokensMatch(normS[i], normW[j])) {
                    anchorMap[i] = cleanWhisper[j]
                    i++; j++
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    i++
                } else {
                    j++
                }
            }
        } else {
            // Greedy monotonic fallback for very long transcripts.
            var j = 0
            for (i in 0 until m) {
                val limit = min(n, j + 8)
                for (k in j until limit) {
                    if (alignTokensMatch(normS[i], normW[k])) {
                        anchorMap[i] = cleanWhisper[k]
                        j = k + 1
                        break
                    }
                }
            }
        }

        val matchedCount = anchorMap.count { it != null }
        if (matchedCount == 0) {
            return cleanWhisper
        }

        val safeTotal = max(totalMs, cleanWhisper.last().endMs)
        val result = ArrayList<RemotionCaptionCue>(m)
        var idx = 0
        while (idx < m) {
            val anchor = anchorMap[idx]
            if (anchor != null) {
                result.add(RemotionCaptionCue(text = scriptTokens[idx], startMs = anchor.startMs, endMs = anchor.endMs))
                idx++
                continue
            }
            val gapStartIdx = idx
            while (idx < m && anchorMap[idx] == null) idx++
            val gapEndIdx = idx
            val prevAnchorEnd = if (gapStartIdx > 0) result.last().endMs else 0L
            val nextAnchorStart = if (gapEndIdx < m) anchorMap[gapEndIdx]!!.startMs else safeTotal
            val winStart = prevAnchorEnd.coerceIn(0L, safeTotal)
            val winEnd = max(winStart + (gapEndIdx - gapStartIdx) * 25L, nextAnchorStart).coerceAtMost(safeTotal)
            val gapWords = scriptTokens.subList(gapStartIdx, gapEndIdx)
            result.addAll(distributeWordsAcrossWindow(gapWords, winStart, max(winStart + 25L, winEnd)))
        }
        return normalizeMonotonicCues(result, safeTotal)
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
