package com.adamstudio.workspace.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.data.model.LiveVoiceEffect
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-duplex audio I/O engine for Gemini Live:
 * - Captures 16 kHz mono 16-bit PCM with hardware AEC/NS (`VOICE_COMMUNICATION`).
 * - Configures Android `AudioManager` focus + explicit speaker/headset routing
 *   (`setCommunicationDevice` on API 31+, `isSpeakerphoneOn` fallback below API 31).
 * - Links `AudioTrack` to the recorder's `audioSessionId` so hardware AEC works cleanly,
 *   and falls back to `USAGE_MEDIA` if communication output cannot initialize or fails to write.
 */
open class LiveDuplexAudioEngine(
    context: Context? = null,
) {
    private val appContext: Context? = context?.applicationContext
    private val audioManager: AudioManager? = appContext?.getSystemService(AudioManager::class.java)

    private val inputSampleRate = GeminiLiveProtocol.INPUT_AUDIO_SAMPLE_RATE
    private val chunkSizeBytes = computePcmChunkSizeBytes(inputSampleRate, CAPTURE_CHUNK_MS) // 20ms @ 16kHz 16-bit mono = 640 bytes

    private val running = AtomicBoolean(false)
    private val micMuted = AtomicBoolean(false)
    private val sendSilenceWhenMuted = AtomicBoolean(false)
    private val writeErrorReported = AtomicBoolean(false)
    private val voiceDsp = LiveJarvisVoiceDsp()

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureThread: Thread? = null
    private var sharedAudioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

    private val trackLock = Any()
    private val trackGeneration = AtomicLong(0L)
    private var audioTrack: AudioTrack? = null
    private var currentOutputRate = GeminiLiveProtocol.DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE
    private var currentUseMediaFallback = false
    @Volatile
    private var routeLabel: String = "Speaker"

    private var previousAudioMode: Int? = null
    private var previousSpeakerphone: Boolean? = null
    private var focusRequest: AudioFocusRequest? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val mainHandler by lazy(LazyThreadSafetyMode.NONE) { Handler(Looper.getMainLooper()) }
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            -> {
                val am = audioManager
                if (running.get() && am != null && !currentUseMediaFallback) {
                    mainHandler.post {
                        if (running.get()) {
                            runCatching { applyCommunicationRoute(am) }
                        }
                    }
                }
            }
            else -> { /* keep output alive during transient focus changes */ }
        }
    }

    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var playbackChannel: Channel<Pair<ByteArray, Int>>? = null
    private var playbackJob: Job? = null
    private var speakingIdleJob: Job? = null
    private var speakingListener: ((Boolean) -> Unit)? = null
    private var errorListener: ((String) -> Unit)? = null

    open fun currentRouteLabel(): String = routeLabel

    open fun start(
        onMicChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit,
        onSpeakingChanged: (Boolean) -> Unit,
    ): Boolean {
        if (running.get()) return true
        speakingListener = onSpeakingChanged
        errorListener = onError
        writeErrorReported.set(false)
        currentUseMediaFallback = false

        configureAudioRouting()

        val ch = Channel<Pair<ByteArray, Int>>(capacity = 512)
        playbackChannel = ch

        val micStarted = startMicCapture(onMicChunk, onError)
        val outStarted = ensureOutputTrack(
            sampleRateHz = GeminiLiveProtocol.DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE,
        ) || ensureOutputTrack(
            sampleRateHz = GeminiLiveProtocol.DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE,
            forceMediaUsage = true,
        )

        if (!outStarted) {
            onError("Speaker audio output tidak tersedia pada perangkat ini.")
        }

        if (!micStarted && !outStarted) {
            stop()
            return false
        }

        running.set(true)
        startPlaybackLoop(ch)
        return micStarted
    }

    open fun setMicMuted(muted: Boolean) {
        micMuted.set(muted)
    }

    open fun setSendSilenceWhenMuted(enabled: Boolean) {
        sendSilenceWhenMuted.set(enabled)
    }

    open fun setVoiceEffect(effect: LiveVoiceEffect) {
        voiceDsp.setEffect(effect)
    }

    open fun currentVoiceEffect(): LiveVoiceEffect = voiceDsp.currentEffect()

    open fun enqueueOutputPcm(pcmBytes: ByteArray, sampleRateHz: Int) {
        if (!running.get() || pcmBytes.isEmpty()) return
        val rate = if (sampleRateHz in 8_000..48_000) {
            sampleRateHz
        } else {
            GeminiLiveProtocol.DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE
        }
        playbackChannel?.trySend(pcmBytes to rate)
    }

    open fun interruptPlayback() {
        trackGeneration.incrementAndGet()
        val ch = playbackChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) {
                // drain queued audio chunks on barge-in
            }
        }
        synchronized(trackLock) {
            runCatching {
                audioTrack?.let { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.pause()
                        track.flush()
                        track.play()
                    }
                }
            }
        }
        speakingIdleJob?.cancel()
        speakingIdleJob = null
        voiceDsp.reset()
        LiveAudioTelemetry.clearSource(LiveAudioSource.AI)
        speakingListener?.invoke(false)
    }

    open fun stop() {
        running.set(false)
        trackGeneration.incrementAndGet()
        micMuted.set(false)
        speakingIdleJob?.cancel()
        speakingIdleJob = null
        voiceDsp.reset()
        LiveAudioTelemetry.reset()
        speakingListener?.invoke(false)
        speakingListener = null
        errorListener = null

        playbackJob?.cancel()
        playbackJob = null
        playbackChannel?.close()
        playbackChannel = null

        runCatching { captureThread?.join(400) }
        captureThread = null

        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        sharedAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE

        synchronized(trackLock) {
            runCatching { audioTrack?.pause() }
            runCatching { audioTrack?.flush() }
            runCatching { audioTrack?.release() }
            audioTrack = null
            currentUseMediaFallback = false
        }

        restoreAudioRouting()
    }

    private fun configureAudioRouting() {
        val am = audioManager ?: run {
            routeLabel = "Speaker"
            return
        }
        runCatching {
            if (previousAudioMode == null) {
                previousAudioMode = am.mode
            }
            if (previousSpeakerphone == null) {
                @Suppress("DEPRECATION")
                previousSpeakerphone = am.isSpeakerphoneOn
            }

            // Request audio focus so other media ducks while Live speaks without harsh exclusive cuts.
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)

            am.mode = AudioManager.MODE_IN_COMMUNICATION
            applyCommunicationRoute(am)
            registerAudioDeviceCallback(am)
        }.onFailure {
            routeLabel = "Media"
            currentUseMediaFallback = true
        }
    }

    private fun applyCommunicationRoute(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = am.availableCommunicationDevices
            val external = devices.firstOrNull { isExternalHeadset(it.type) }
            val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            val target = external ?: speaker
            if (target != null) {
                val ok = am.setCommunicationDevice(target)
                routeLabel = when {
                    !ok -> "Media"
                    external != null -> headsetLabel(external.type)
                    else -> "Speaker"
                }
                if (!ok) {
                    currentUseMediaFallback = true
                    am.mode = AudioManager.MODE_NORMAL
                }
            } else {
                routeLabel = "Media"
                currentUseMediaFallback = true
                am.mode = AudioManager.MODE_NORMAL
            }
        } else {
            val hasExternal = hasLegacyExternalHeadset(am)
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = !hasExternal
            routeLabel = if (hasExternal) "Headset" else "Speaker"
        }
    }

    private fun registerAudioDeviceCallback(am: AudioManager) {
        if (audioDeviceCallback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (running.get()) runCatching { applyCommunicationRoute(am) }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (running.get()) runCatching { applyCommunicationRoute(am) }
            }
        }
        runCatching {
            am.registerAudioDeviceCallback(cb, mainHandler)
            audioDeviceCallback = cb
        }
    }

    private fun restoreAudioRouting() {
        val am = audioManager ?: return
        audioDeviceCallback?.let { cb ->
            runCatching { am.unregisterAudioDeviceCallback(cb) }
            audioDeviceCallback = null
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                previousSpeakerphone?.let { prev ->
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = prev
                }
            }
        }
        runCatching {
            previousAudioMode?.let { prev -> am.mode = prev }
        }
        runCatching {
            focusRequest?.let { req -> am.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
        previousAudioMode = null
        previousSpeakerphone = null
    }

    private fun isExternalHeadset(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        -> true
        else -> false
    }

    private fun headsetLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        -> "Bluetooth"
        else -> "Headset"
    }

    private fun hasLegacyExternalHeadset(am: AudioManager): Boolean {
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isExternalHeadset(it.type) }
    }

    @SuppressLint("MissingPermission")
    private fun startMicCapture(
        onMicChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        val ctx = appContext
        if (ctx != null &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val minBuf = AudioRecord.getMinBufferSize(
            inputSampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            onError("Mikrofon tidak mendukung format PCM 16 kHz pada perangkat ini.")
            return false
        }
        val bufSize = maxOf(minBuf * 2, chunkSizeBytes * 2)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                inputSampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
            )
        }.getOrElse { err ->
            onError("Gagal menginisialisasi mikrofon: ${err.message ?: "error"}")
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError("Mikrofon gagal diinisialisasi. Pastikan izin mikrofon aktif.")
            return false
        }

        sharedAudioSessionId = recorder.audioSessionId

        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply {
                    enabled = true
                }
            }
        }

        val started = runCatching {
            recorder.startRecording()
            true
        }.getOrElse { err ->
            runCatching { echoCanceler?.release() }
            echoCanceler = null
            runCatching { noiseSuppressor?.release() }
            noiseSuppressor = null
            recorder.release()
            sharedAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
            onError("Gagal merekam mikrofon: ${err.message ?: "error"}")
            return false
        }
        if (!started) return false

        audioRecord = recorder
        running.set(true)

        captureThread = Thread({
            val buf = ByteArray(chunkSizeBytes)
            val silenceBuf = ByteArray(chunkSizeBytes)
            var consecutiveErrors = 0
            while (running.get()) {
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0 && running.get()) {
                    consecutiveErrors = 0
                    if (!micMuted.get()) {
                        val copy = if (read == buf.size) buf.copyOf() else buf.copyOf(read)
                        LiveAudioTelemetry.pushPcm(copy, inputSampleRate, LiveAudioSource.USER)
                        onMicChunk(copy)
                    } else if (sendSilenceWhenMuted.get()) {
                        LiveAudioTelemetry.clearSource(LiveAudioSource.USER)
                        onMicChunk(if (read == silenceBuf.size) silenceBuf else ByteArray(read))
                    }
                } else if (read < 0 && running.get()) {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                        onError("Aliran mikrofon terhenti (kode $read). Periksa izin atau aplikasi lain yang memakai mic.")
                        break
                    }
                    try {
                        Thread.sleep(10L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }, "adam-live-mic").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun shouldPreferMediaUsage(): Boolean {
        if (currentUseMediaFallback) return true
        val am = audioManager ?: return false
        val callVol = runCatching { am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(1)
        return callVol <= 0
    }

    private fun ensureOutputTrack(sampleRateHz: Int, forceMediaUsage: Boolean = shouldPreferMediaUsage()): Boolean =
        synchronized(trackLock) {
            val existing = audioTrack
            if (
                existing != null &&
                existing.state == AudioTrack.STATE_INITIALIZED &&
                currentOutputRate == sampleRateHz &&
                currentUseMediaFallback == forceMediaUsage
            ) {
                if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { existing.play() }
                }
                return true
            }
            runCatching { existing?.release() }
            audioTrack = null

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) return false

            val usage = if (forceMediaUsage) {
                AudioAttributes.USAGE_MEDIA
            } else {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRateHz)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = runCatching {
                val builder = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(computePlaybackBufferBytes(minBuf, sampleRateHz))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                if (!forceMediaUsage && sharedAudioSessionId != AudioManager.AUDIO_SESSION_ID_GENERATE && sharedAudioSessionId > 0) {
                    builder.setSessionId(sharedAudioSessionId)
                }
                builder.build()
            }.getOrNull() ?: return false

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return false
            }

            currentOutputRate = sampleRateHz
            currentUseMediaFallback = forceMediaUsage
            if (forceMediaUsage) {
                routeLabel = "Media"
            }
            runCatching {
                track.setVolume(AudioTrack.getMaxVolume())
                track.play()
            }
            audioTrack = track
            return true
        }

    private fun writePcmNonBlocking(pcm: ByteArray, rate: Int, gen: Long): Int {
        // Slice into ~20ms chunks so interruptPlayback()/stop() never block on WRITE_BLOCKING.
        val sliceBytes = maxOf(640, (rate * 2) / 50)
        var offset = 0
        while (offset < pcm.size && running.get() && trackGeneration.get() == gen) {
            val remaining = pcm.size - offset
            val chunkLen = minOf(sliceBytes, remaining)
            val result = synchronized(trackLock) {
                val track = audioTrack ?: return AudioTrack.ERROR_INVALID_OPERATION
                if (track.state != AudioTrack.STATE_INITIALIZED) return AudioTrack.ERROR_INVALID_OPERATION
                runCatching {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }
                    track.write(pcm, offset, chunkLen, AudioTrack.WRITE_NON_BLOCKING)
                }.getOrElse { AudioTrack.ERROR }
            }
            if (result < 0) return result
            if (result == 0) {
                Thread.yield()
                try {
                    Thread.sleep(5L)
                } catch (_: InterruptedException) {
                    return 0
                }
            } else {
                LiveAudioTelemetry.pushPcm(
                    pcmBytes = pcm,
                    sampleRateHz = rate,
                    audioSource = LiveAudioSource.AI,
                    offset = offset,
                    length = result,
                )
                offset += result
            }
        }
        return offset
    }

    private fun startPlaybackLoop(ch: Channel<Pair<ByteArray, Int>>) {
        playbackJob = playbackScope.launch {
            while (isActive && running.get()) {
                val item = withTimeoutOrNull(500L) { ch.receiveCatching().getOrNull() } ?: continue
                val (pcm, rate) = item
                val gen = trackGeneration.get()
                val ready = ensureOutputTrack(rate) || ensureOutputTrack(rate, forceMediaUsage = true)
                if (!ready) {
                    reportWriteErrorOnce("Speaker audio gagal diinisialisasi pada perangkat ini.")
                    continue
                }
                if (!running.get() || trackGeneration.get() != gen) continue
                speakingIdleJob?.cancel()
                speakingListener?.invoke(true)

                val processedPcm = voiceDsp.processPcm(pcm, rate)
                val written = writePcmNonBlocking(processedPcm, rate, gen)
                if (written < 0 && running.get() && trackGeneration.get() == gen) {
                    // Retry once with USAGE_MEDIA if communication track died or failed routing.
                    val retried = if (!currentUseMediaFallback && ensureOutputTrack(rate, forceMediaUsage = true)) {
                        writePcmNonBlocking(processedPcm, rate, gen)
                    } else {
                        written
                    }
                    if (retried < 0) {
                        reportWriteErrorOnce("Gagal memutar suara Gemini Live (kode $retried).")
                    }
                }

                if (running.get() && trackGeneration.get() == gen) {
                    speakingIdleJob = launch {
                        delay(420L)
                        if (running.get() && trackGeneration.get() == gen && ch.isEmpty) {
                            LiveAudioTelemetry.clearSource(LiveAudioSource.AI)
                            speakingListener?.invoke(false)
                        }
                    }
                }
            }
        }
    }

    private fun reportWriteErrorOnce(message: String) {
        if (writeErrorReported.compareAndSet(false, true)) {
            errorListener?.invoke(message)
        }
    }

    companion object {
        const val CAPTURE_CHUNK_MS = 20
        const val PLAYBACK_TARGET_BUFFER_MS = 100
        private const val MAX_CONSECUTIVE_READ_ERRORS = 8

        internal fun computePcmChunkSizeBytes(sampleRateHz: Int, durationMs: Int): Int {
            val safeRate = sampleRateHz.coerceIn(8_000, 48_000)
            val safeMs = durationMs.coerceIn(10, 100)
            return ((safeRate * 2L * safeMs) / 1000L).toInt().coerceAtLeast(320)
        }

        internal fun computePlaybackBufferBytes(minBufBytes: Int, sampleRateHz: Int): Int {
            val targetBytes = computePcmChunkSizeBytes(sampleRateHz, PLAYBACK_TARGET_BUFFER_MS)
            return maxOf(minBufBytes * 2, targetBytes)
        }
    }
}
