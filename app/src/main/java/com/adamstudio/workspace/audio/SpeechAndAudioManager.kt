package com.adamstudio.workspace.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

object TranscriptNormalizer {
    private val replacements: List<Pair<Regex, String>> = listOf(
        Regex("""\b(?:ui\s*ux|yu\s*ai\s*yu\s*eks|yu\s*i\s*yu\s*x|yui\s*ux|yui\s*ex|u\s*i\s*u\s*x)\b""", RegexOption.IGNORE_CASE) to "UI/UX",
        Regex("""\b(?:es\s*es\s*e|e\s*s\s*e|s\s*s\s*e)\b""", RegexOption.IGNORE_CASE) to "SSE",
        Regex("""\b(?:ef\s*pi\s*ai|a\s*p\s*i)\b""", RegexOption.IGNORE_CASE) to "API",
        Regex("""\b(?:api\s*ki|api\s*key)\b""", RegexOption.IGNORE_CASE) to "API key",
        Regex("""\b(?:taip\s*skrip|taipekrip|type\s*script)\b""", RegexOption.IGNORE_CASE) to "TypeScript",
        Regex("""\b(?:java\s*skrip|japa\s*skrip|java\s*script)\b""", RegexOption.IGNORE_CASE) to "JavaScript",
        Regex("""\b(?:shad\s*cn|set\s*cn|syad\s*cn|shet\s*sien|cat\s*cn)\b""", RegexOption.IGNORE_CASE) to "shadcn",
        Regex("""\b(?:pi\s*en\s*pi\s*em|p\s*n\s*p\s*m)\b""", RegexOption.IGNORE_CASE) to "pnpm",
        Regex("""\b(?:en\s*pi\s*em|n\s*p\s*m)\b""", RegexOption.IGNORE_CASE) to "npm",
        Regex("""\b(?:fait\s*js|vite\s*js|vait)\b""", RegexOption.IGNORE_CASE) to "Vite",
        Regex("""\b(?:riyek|react\s*js)\b""", RegexOption.IGNORE_CASE) to "React",
        Regex("""\b(?:ver\s*sel|fersel)\b""", RegexOption.IGNORE_CASE) to "Vercel",
        Regex("""\b(?:geit\s*hub|kit\s*hub|git\s*hub)\b""", RegexOption.IGNORE_CASE) to "GitHub",
        Regex("""\b(?:je\s*son|jayson)\b""", RegexOption.IGNORE_CASE) to "JSON",
        Regex("""\b(?:ha\s*te\s*em\s*el|h\s*t\s*m\s*l)\b""", RegexOption.IGNORE_CASE) to "HTML",
        Regex("""\b(?:ce\s*es\s*es|c\s*s\s*s)\b""", RegexOption.IGNORE_CASE) to "CSS",
        Regex("""\b(?:es\s*ke\s*el|es\s*kiu\s*el|s\s*q\s*l)\b""", RegexOption.IGNORE_CASE) to "SQL",
        Regex("""\b(?:pe\s*we\s*a|p\s*w\s*a)\b""", RegexOption.IGNORE_CASE) to "PWA",
        Regex("""\b(?:ai\s*studio)\b""", RegexOption.IGNORE_CASE) to "AI Studio",
        Regex("""\b(?:gemini\s*empat\s*hidrogen|gemini\s*4\s*hidrogen)\b""", RegexOption.IGNORE_CASE) to "Gemini 4 Hydrogen",
    )

    fun normalize(raw: String): String {
        var out = raw.trim()
        for ((pattern, replacement) in replacements) {
            out = pattern.replace(out, replacement)
        }
        return out
    }
}

class WavAudioRecorder {
    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    @Volatile
    private var isRecording = false
    private val pcmStream = ByteArrayOutputStream()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isRecording) return true
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return false
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        pcmStream.reset()
        audioRecord = record
        isRecording = true
        record.startRecording()

        recordingThread = Thread {
            val buf = ByteArray(minBuf)
            while (isRecording) {
                val read = record.read(buf, 0, buf.size)
                if (read > 0) {
                    synchronized(pcmStream) {
                        pcmStream.write(buf, 0, read)
                    }
                }
            }
        }.apply { start() }
        return true
    }

    fun stopAndEncodeWav(): ByteArray {
        isRecording = false
        runCatching { recordingThread?.join(500) }
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        recordingThread = null

        val pcmData = synchronized(pcmStream) { pcmStream.toByteArray() }
        pcmStream.reset()
        if (pcmData.isEmpty()) return ByteArray(0)

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcmData.size)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(16000) // Sample rate
            putInt(16000 * 2) // Byte rate
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray())
            putInt(pcmData.size)
        }.array()

        return header + pcmData
    }

    fun cancel() {
        isRecording = false
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        recordingThread = null
        synchronized(pcmStream) { pcmStream.reset() }
    }
}

class AndroidSpeechHelper(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening(
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!isAvailable()) {
            onError("Pengenalan suara perangkat tidak tersedia.")
            return
        }
        stop()
        val rec = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                onError("Pengenalan suara error ($error)")
            }
            override fun onResults(results: Bundle?) {
                val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val first = texts?.firstOrNull().orEmpty()
                if (first.isNotBlank()) onResult(TranscriptNormalizer.normalize(first))
                else onError("Suara tidak terdeteksi.")
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
        }
        rec.startListening(intent)
    }

    fun stop() {
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }
}

class StudioTtsController(context: Context) {
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var activeId: String? = null
    private var onStateChanged: ((String?) -> Unit)? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            isReady = status == TextToSpeech.SUCCESS
        }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "end_${activeId}") {
                        activeId = null
                        onStateChanged?.invoke(null)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    activeId = null
                    onStateChanged?.invoke(null)
                }
            })
        }
    }

    fun setStateListener(listener: (String?) -> Unit) {
        onStateChanged = listener
    }

    fun speakMessage(messageId: String, rawMarkdown: String) {
        if (!isReady) return
        if (activeId == messageId) {
            stop()
            return
        }
        stop()
        val clean = cleanMarkdownForTts(rawMarkdown)
        if (clean.isBlank()) return

        activeId = messageId
        onStateChanged?.invoke(messageId)
        val locale = detectLocale(clean)
        tts?.language = locale
        tts?.setSpeechRate(1.02f)

        val chunks = splitChunks(clean, 300)
        chunks.forEachIndexed { idx, chunk ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uttId = if (idx == chunks.lastIndex) "end_$messageId" else "part_${messageId}_$idx"
            tts?.speak(chunk, mode, null, uttId)
        }
    }

    fun stop() {
        activeId = null
        onStateChanged?.invoke(null)
        runCatching { tts?.stop() }
    }

    suspend fun synthesizeToWavBytes(
        cacheDir: java.io.File,
        text: String,
        speechRate: Float = 1.02f,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val clean = cleanMarkdownForTts(com.adamstudio.workspace.domain.RemotionAudioGenerator.stripInlineTtsTags(text))
        if (clean.isBlank() || !isReady || tts == null) return@withContext null
        val chunks = com.adamstudio.workspace.domain.RemotionAudioGenerator.splitScriptIntoTtsChunks(clean, maxChars = 1400)
        if (chunks.isEmpty()) return@withContext null
        val locale = detectLocale(clean)
        tts?.language = locale
        tts?.setSpeechRate(speechRate.coerceIn(0.65f, 1.6f))
        val chunkWavs = ArrayList<ByteArray>(chunks.size)
        for (chunk in chunks) {
            val tmp = runCatching { java.io.File.createTempFile("adam_vo_", ".wav", cacheDir) }.getOrNull()
                ?: return@withContext null
            try {
                val uttId = "synth_${UUID.randomUUID()}"
                val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
                val prevListener = object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == uttId) deferred.complete(true)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == uttId) deferred.complete(false)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == uttId) deferred.complete(false)
                    }
                }
                tts?.setOnUtteranceProgressListener(prevListener)
                val resCode = tts?.synthesizeToFile(chunk, null, tmp, uttId) ?: TextToSpeech.ERROR
                if (resCode != TextToSpeech.SUCCESS) return@withContext null
                val ok = kotlinx.coroutines.withTimeoutOrNull(25_000L) { deferred.await() } == true
                if (!ok || !tmp.exists() || tmp.length() <= 44L) return@withContext null
                chunkWavs.add(tmp.readBytes())
            } finally {
                runCatching { tmp.delete() }
            }
        }
        if (chunkWavs.size == 1) {
            chunkWavs.first()
        } else {
            com.adamstudio.workspace.domain.RemotionAudioGenerator.concatenateWavPcmTracks(chunkWavs, pauseMs = 120)
        }
    }

    fun shutdown() {
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun cleanMarkdownForTts(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " blok kode ")
            .replace(Regex("`([^`]+)`"), "$1")
            .replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), " ")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("https?://[^\\s)>\\]]+", RegexOption.IGNORE_CASE), " tautan ")
            .replace(Regex("^#{1,6}\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("[*_~>-]{1,3}"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun detectLocale(text: String): Locale {
        val sample = text.take(400).lowercase()
        val idHints = Regex("\\b(yang|dan|untuk|dengan|dari|pada|tidak|ini|itu|adalah|bisa|akan|sudah)\\b").findAll(sample).count()
        val enHints = Regex("\\b(the|and|for|with|from|this|that|is|are|can|will|have|you)\\b").findAll(sample).count()
        return if (enHints > idHints + 2) Locale.US else Locale.forLanguageTag("id-ID")
    }

    private fun splitChunks(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val chunks = mutableListOf<String>()
        var buf = StringBuilder()
        for (word in text.split(' ')) {
            if (buf.length + word.length + 1 > maxLen && buf.isNotEmpty()) {
                chunks.add(buf.toString().trim())
                buf = StringBuilder()
            }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(word)
        }
        if (buf.isNotEmpty()) chunks.add(buf.toString().trim())
        return chunks
    }
}

object SoundChimePlayer {
    private const val SAMPLE_RATE = 44_100
    private const val DURATION_MS = 480

    internal fun buildCompletionChimePcm(): ShortArray {
        val totalSamples = (SAMPLE_RATE * DURATION_MS) / 1000
        val note2StartSample = (SAMPLE_RATE * 115) / 1000
        val out = ShortArray(totalSamples)
        val attackSamples = (SAMPLE_RATE * 10) / 1000

        for (i in 0 until totalSamples) {
            val t1 = i.toDouble() / SAMPLE_RATE
            val env1 = if (i < attackSamples) {
                i.toDouble() / attackSamples
            } else {
                exp(-8.5 * t1)
            }
            val tone1 = (sin(2.0 * PI * 1046.50 * t1) + 0.22 * sin(2.0 * PI * 2093.00 * t1)) * env1

            val tone2 = if (i >= note2StartSample) {
                val j = i - note2StartSample
                val t2 = j.toDouble() / SAMPLE_RATE
                val env2 = if (j < attackSamples) {
                    j.toDouble() / attackSamples
                } else {
                    exp(-7.2 * t2)
                }
                (sin(2.0 * PI * 1567.98 * t2) + 0.18 * sin(2.0 * PI * 3135.96 * t2)) * env2
            } else {
                0.0
            }

            // Smooth end taper over final 20ms to eliminate any click on release
            val remaining = totalSamples - 1 - i
            val tailWindow = (SAMPLE_RATE * 20) / 1000
            val tailGain = if (remaining < tailWindow) remaining.toDouble() / tailWindow else 1.0

            val mixed = ((tone1 * 0.52) + (tone2 * 0.68)) * tailGain
            val clamped = mixed.coerceIn(-0.92, 0.92)
            out[i] = (clamped * Short.MAX_VALUE).roundToInt().toShort()
        }
        return out
    }

    suspend fun playCompletionChime() {
        withContext(Dispatchers.IO + NonCancellable) {
            val pcm = buildCompletionChimePcm()
            val playedViaTrack = runCatching {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    track.release()
                    return@runCatching false
                }
                try {
                    track.write(pcm, 0, pcm.size)
                    track.setVolume(1.0f)
                    track.play()
                    delay(DURATION_MS + 60L)
                    true
                } finally {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
            }.getOrDefault(false)

            if (!playedViaTrack) {
                runCatching {
                    val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 95)
                    try {
                        tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 280)
                        delay(340L)
                    } finally {
                        runCatching { tone.release() }
                    }
                }
            }
        }
    }
}
