package com.adamstudio.workspace.data.remote

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.adamstudio.workspace.audio.LiveAudioSource
import com.adamstudio.workspace.audio.LiveAudioTelemetry
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.service.LiveScreenShareBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Native Android WebRTC transport for Gemini Live Interactions API (`/v1beta/interactions/{id}:webrtc`).
 */
open class GeminiLiveWebRtcClient(
    private val context: Context?,
    private val signalingClient: GeminiLiveWebRtcSignalingClient,
) : LiveSessionTransport {

    private val appContext: Context? = context?.applicationContext
    private val audioManager: AudioManager? = appContext?.getSystemService(AudioManager::class.java)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val generationCounter = AtomicLong(0L)
    private val setupCompleteDispatched = AtomicBoolean(false)
    private val remoteAnswerApplied = AtomicBoolean(false)
    private val eventsChannelOpen = AtomicBoolean(false)
    private val micMuted = AtomicBoolean(false)
    private val videoEnabled = AtomicBoolean(false)
    private val resourceLock = Any()

    @Volatile
    private var activeApiKey: String = ""
    @Volatile
    private var activeAuthToken: String = ""
    @Volatile
    private var activeAudioMode: LiveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION
    @Volatile
    private var activeAntiClipEnabled: Boolean = true
    @Volatile
    private var activeScreenFps: Int = 2
    @Volatile
    private var activeScreenMaxEdgePx: Int = 768
    @Volatile
    private var usingCommunicationRoute: Boolean = false
    @Volatile
    private var routeLabel: String = "Speaker"

    private var eglBase: EglBase? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var audioRtpSender: RtpSender? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoRtpSender: RtpSender? = null
    private var eventsChannel: DataChannel? = null
    private var localEventsChannel: DataChannel? = null
    private var remoteEventsChannel: DataChannel? = null
    private val outputAudioMuted = AtomicBoolean(false)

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
                if (am != null && usingCommunicationRoute) {
                    mainHandler.post { reapplyCommunicationDeviceRoute(am) }
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Transient focus loss during app launch; keep WebRTC pipeline warm without tearing down.
            }
        }
    }
    @Volatile
    private var activeCallbacks: GeminiLiveCallbacks? = null
    @Volatile
    private var connectJob: Job? = null
    @Volatile
    private var iceDisconnectJob: Job? = null
    @Volatile
    private var statsJob: Job? = null
    private var lastPacketsSent: Long = 0L
    private var lastPacketsReceived: Long = 0L
    private var lastPacketsLost: Long = 0L
    private var lastJitterBufferDelay: Double = 0.0
    private var lastJitterBufferEmittedCount: Long = 0L
    private var lastConcealedSamples: Long = 0L
    private var lastSilentConcealedSamples: Long = 0L
    private var lastAcceleratedSamples: Long = 0L
    private var lastQuality: LiveNetworkQuality = LiveNetworkQuality.UNKNOWN
    private var lastAudioEnergy: Double = 0.0
    @Volatile
    private var lastModelSpeaking: Boolean = false
    @Volatile
    private var lastSpeechOnsetMs: Long = 0L
    @Volatile
    private var lastToolResponseMs: Long = 0L
    private val interactionsParser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

    override val isConnected: Boolean
        get() = setupCompleteDispatched.get() && peerConnection != null && eventsChannelOpen.get()

    override val supportsTextInput: Boolean = false
    override val ownsAudioPipeline: Boolean = true
    override val supportsRawVideoTrack: Boolean = true

    override fun currentRouteLabel(): String = routeLabel

    override fun connect(
        geminiBaseUrl: String,
        apiKey: String,
        config: LiveSessionConfig,
        callbacks: GeminiLiveCallbacks,
    ) {
        disconnect()
        val ctx = appContext
        if (ctx == null) {
            callbacks.onFailure("Konteks Android tidak tersedia untuk WebRTC.")
            return
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            callbacks.onFailure("Tambahkan Gemini API Key di Pengaturan terlebih dahulu.")
            return
        }

        val myGen = generationCounter.incrementAndGet()
        activeApiKey = cleanKey
        activeAuthToken = ""
        activeAudioMode = config.webRtcAudioMode
        activeAntiClipEnabled = config.webRtcAntiClipEnabled
        activeScreenFps = config.fps.coerceIn(1, com.adamstudio.workspace.data.model.LiveModelCatalog.MAX_FPS)
        activeScreenMaxEdgePx = config.maxFrameEdgePx.coerceIn(384, 1280)
        activeCallbacks = callbacks
        setupCompleteDispatched.set(false)
        remoteAnswerApplied.set(false)
        eventsChannelOpen.set(false)
        micMuted.set(false)
        videoEnabled.set(false)
        resetTelemetryCounters()
        interactionsParser.reset()

        connectJob = ioScope.launch {
            try {
                val interactionId = signalingClient.createInteraction(geminiBaseUrl, cleanKey, config)
                    .getOrElse { err ->
                        if (isCurrent(myGen)) {
                            val httpCode = (err as? WebRtcSignalingError)?.statusCode
                            callbacks.onFailure(err.message ?: "Gagal membuat sesi WebRTC.", httpCode)
                        }
                        return@launch
                    }
                if (!isCurrent(myGen)) return@launch

                val authToken = signalingClient.mintAuthToken(geminiBaseUrl, cleanKey, interactionId)
                    .getOrElse { err ->
                        if (isCurrent(myGen)) {
                            val httpCode = (err as? WebRtcSignalingError)?.statusCode
                            callbacks.onFailure(err.message ?: "Gagal membuat token WebRTC.", httpCode)
                        }
                        return@launch
                    }
                if (!isCurrent(myGen)) return@launch
                activeAuthToken = authToken

                callbacks.onSocketOpened()

                val audioAttrs = configureAudioRouting()
                val iceGatheringDone = CompletableDeferred<Unit>()
                val pc = createPeerConnectionAndTracks(ctx, myGen, audioAttrs, callbacks, iceGatheringDone)
                if (pc == null || !isCurrent(myGen)) {
                    if (isCurrent(myGen)) {
                        disconnect()
                        callbacks.onFailure("Gagal menginisialisasi PeerConnection WebRTC.")
                    }
                    return@launch
                }

                val offerSdp = createAndSetLocalOffer(myGen, pc, iceGatheringDone).getOrElse { err ->
                    if (isCurrent(myGen)) {
                        disconnect()
                        callbacks.onFailure(err.message ?: "Gagal membuat SDP offer WebRTC.")
                    }
                    return@launch
                }
                if (!isCurrent(myGen)) return@launch

                val answerSdp = signalingClient.exchangeSdpOffer(
                    geminiBaseUrl = geminiBaseUrl,
                    apiKey = cleanKey,
                    interactionId = interactionId,
                    authToken = authToken,
                    offerSdp = offerSdp,
                ).getOrElse { err ->
                    if (isCurrent(myGen)) {
                        disconnect()
                        val httpCode = (err as? WebRtcSignalingError)?.statusCode
                        callbacks.onFailure(err.message ?: "Negosiasi WebRTC SDP gagal.", httpCode)
                    }
                    return@launch
                }
                if (!isCurrent(myGen)) return@launch

                setRemoteAnswer(myGen, pc, answerSdp).getOrElse { err ->
                    if (isCurrent(myGen)) {
                        disconnect()
                        callbacks.onFailure(err.message ?: "Gagal menerapkan SDP answer dari server.")
                    }
                    return@launch
                }
                if (!isCurrent(myGen)) return@launch
                remoteAnswerApplied.set(true)
                maybeEmitSetupComplete(myGen, callbacks)
            } catch (err: Throwable) {
                if (isCurrent(myGen)) {
                    val safeMsg = GeminiLiveWebRtcProtocol.redactSecrets(
                        err.message ?: "Inisialisasi WebRTC gagal.",
                        activeApiKey,
                        activeAuthToken,
                    )
                    disconnect()
                    callbacks.onFailure(safeMsg)
                }
            }
        }
    }

    private fun createPeerConnectionAndTracks(
        ctx: Context,
        myGen: Long,
        audioAttrs: AudioAttributes,
        callbacks: GeminiLiveCallbacks,
        iceGatheringDone: CompletableDeferred<Unit>,
    ): PeerConnection? = synchronized(resourceLock) {
        if (!isCurrent(myGen)) return null
        ensureWebRtcInitialized(ctx)

        val egl = EglBase.create().also { eglBase = it }
        // Disable hardware AEC/NS and low-latency mode to prevent double-stacking with WebRTC's
        // software AEC3/NS and AAudio/OpenSL underruns that clip opening syllables after tool calls.
        val adm = JavaAudioDeviceModule.builder(ctx)
            .setAudioAttributes(audioAttrs)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setUseLowLatency(false)
            .setAudioTrackStateCallback(object : JavaAudioDeviceModule.AudioTrackStateCallback {
                override fun onWebRtcAudioTrackStart() {
                    if (isCurrent(myGen) && usingCommunicationRoute) {
                        audioManager?.let { am -> mainHandler.post { reapplyCommunicationDeviceRoute(am) } }
                    }
                }

                override fun onWebRtcAudioTrackStop() {}
            })
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Inisialisasi mikrofon WebRTC gagal: $errorMessage")
                    }
                }

                override fun onWebRtcAudioRecordStartError(
                    errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                    errorMessage: String?,
                ) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Rekam mikrofon WebRTC gagal: $errorMessage")
                    }
                }

                override fun onWebRtcAudioRecordError(errorMessage: String?) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Error mikrofon WebRTC: $errorMessage")
                    }
                }
            })
            .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Inisialisasi speaker WebRTC gagal: $errorMessage")
                    }
                }

                override fun onWebRtcAudioTrackStartError(
                    errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                    errorMessage: String?,
                ) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Output speaker WebRTC gagal: $errorMessage")
                    }
                }

                override fun onWebRtcAudioTrackError(errorMessage: String?) {
                    if (isCurrent(myGen) && !errorMessage.isNullOrBlank()) {
                        callbacks.onFailure("Error speaker WebRTC: $errorMessage")
                    }
                }
            })
            .createAudioDeviceModule()
            .also { audioDeviceModule = it }

        val factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
            .also { peerConnectionFactory = it }

        val iceServers = GeminiLiveWebRtcProtocol.DEFAULT_ICE_SERVERS
            .filter { it.urls.any { u -> u.isNotBlank() } }
            .map { spec ->
                PeerConnection.IceServer.builder(spec.urls.filter { it.isNotBlank() }).apply {
                    if (spec.username.isNotBlank()) setUsername(spec.username)
                    if (spec.credential.isNotBlank()) setPassword(spec.credential)
                }.createIceServer()
            }
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            enableDscp = true
            audioJitterBufferMaxPackets = 200
            audioJitterBufferFastAccelerate = false
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = factory.createPeerConnection(
            rtcConfig,
            object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    if (!isCurrent(myGen)) return
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED,
                        -> {
                            iceDisconnectJob?.cancel()
                            iceDisconnectJob = null
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                                feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                                event = "webrtc_ice_disconnected",
                                message = "ICE WebRTC terputus sementara, menunggu pemulihan.",
                            )
                            iceDisconnectJob?.cancel()
                            callbacks.onConnectionReconnecting("Jaringan WebRTC tidak stabil, mencoba memulihkan…")
                            iceDisconnectJob = ioScope.launch {
                                delay(ICE_DISCONNECT_GRACE_MS)
                                if (isCurrent(myGen)) {
                                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                                        event = "webrtc_ice_timeout",
                                        message = "ICE WebRTC melewati grace period dan gagal pulih.",
                                    )
                                    callbacks.onFailure("Koneksi media WebRTC terputus. Coba mulai ulang atau beralih ke WebSocket.")
                                }
                            }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                                feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                                event = "webrtc_ice_failed",
                                message = "Koneksi media WebRTC (UDP/ICE) gagal.",
                            )
                            iceDisconnectJob?.cancel()
                            iceDisconnectJob = null
                            callbacks.onFailure("Koneksi media WebRTC (UDP/ICE) gagal. Coba beralih ke WebSocket di pengaturan Live.")
                        }
                        PeerConnection.IceConnectionState.CLOSED -> {
                            com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
                                feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                                event = "webrtc_ice_closed",
                                message = "Koneksi ICE WebRTC ditutup.",
                            )
                            iceDisconnectJob?.cancel()
                            iceDisconnectJob = null
                            callbacks.onClosed(1000, "webrtc_closed")
                        }
                        else -> Unit
                    }
                }

                override fun onIceConnectionReceivingChange(receiving: Boolean) {}

                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                    if (state == PeerConnection.IceGatheringState.COMPLETE) {
                        iceGatheringDone.complete(Unit)
                    }
                }

                override fun onIceCandidate(candidate: IceCandidate?) {}
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                    if (!isCurrent(myGen)) return
                    configureRemoteAudioReceiver(receiver)
                }

                override fun onTrack(transceiver: RtpTransceiver?) {
                    if (!isCurrent(myGen)) return
                    configureRemoteAudioReceiver(transceiver?.receiver)
                }

                override fun onDataChannel(dc: DataChannel?) {
                    if (!isCurrent(myGen) || dc == null) return
                    if (dc.label().equals(GeminiLiveWebRtcProtocol.EVENTS_DATA_CHANNEL_LABEL, ignoreCase = true)) {
                        attachEventsChannel(dc, isRemote = true, myGen = myGen, callbacks = callbacks)
                    }
                }
            },
        ) ?: return null

        val audioConstraints = buildAudioMediaConstraints()
        val aSource = factory.createAudioSource(audioConstraints).also { audioSource = it }
        val aTrack = factory.createAudioTrack("adam_live_audio", aSource).apply {
            setEnabled(!micMuted.get())
        }.also { localAudioTrack = it }
        val aSender = pc.addTrack(aTrack, listOf(STREAM_ID)).also { audioRtpSender = it }
        configureAudioRtpSender(aSender)

        val vSource = factory.createVideoSource(true).also { videoSource = it }
        val vTrack = factory.createVideoTrack("adam_live_screen", vSource).apply {
            setEnabled(videoEnabled.get())
        }.also { localVideoTrack = it }
        val vSender = pc.addTrack(vTrack, listOf(STREAM_ID)).also { videoRtpSender = it }
        configureVideoRtpSender(vSender, LiveNetworkQuality.GOOD)

        val dcInit = DataChannel.Init().apply { ordered = true }
        val localDc = pc.createDataChannel(GeminiLiveWebRtcProtocol.EVENTS_DATA_CHANNEL_LABEL, dcInit)
        if (localDc != null) {
            attachEventsChannel(localDc, isRemote = false, myGen = myGen, callbacks = callbacks)
        }

        peerConnection = pc
        return pc
    }

    internal fun attachEventsChannel(
        dc: DataChannel,
        isRemote: Boolean,
        myGen: Long,
        callbacks: GeminiLiveCallbacks,
    ) {
        val replacedChannel: DataChannel?
        synchronized(resourceLock) {
            replacedChannel = if (isRemote) {
                remoteEventsChannel.takeIf { it !== dc }.also { remoteEventsChannel = dc }
            } else {
                localEventsChannel.takeIf { it !== dc }.also { localEventsChannel = dc }
            }
            val currentActive = eventsChannel
            val currentActiveOpen = currentActive != null &&
                runCatching { currentActive.state() == DataChannel.State.OPEN }.getOrDefault(false)
            val newOpen = runCatching { dc.state() == DataChannel.State.OPEN }.getOrDefault(false)
            if (currentActive == null || !currentActiveOpen) {
                eventsChannel = dc
                eventsChannelOpen.set(newOpen)
            }
        }
        replacedChannel?.let { old ->
            val shouldClose = synchronized(resourceLock) { old !== eventsChannel && old !== dc }
            runCatching { old.unregisterObserver() }
            if (shouldClose) {
                runCatching { old.close() }
                runCatching { old.dispose() }
            }
        }
        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
            event = if (isRemote) "webrtc_dc_remote_attach" else "webrtc_dc_local_attach",
            message = "DataChannel ${if (isRemote) "remote" else "local"} terpasang (replaced=${replacedChannel != null}).",
            details = mapOf("state" to runCatching { dc.state().name }.getOrDefault("UNKNOWN")),
        )
        dc.registerObserver(
            object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {}

                override fun onStateChange() {
                    if (!isCurrent(myGen)) return
                    when (dc.state()) {
                        DataChannel.State.OPEN -> {
                            synchronized(resourceLock) {
                                val currentActive = eventsChannel
                                val currentActiveOpen = currentActive != null &&
                                    currentActive !== dc &&
                                    runCatching { currentActive.state() == DataChannel.State.OPEN }.getOrDefault(false)
                                if (!currentActiveOpen) {
                                    eventsChannel = dc
                                }
                                eventsChannelOpen.set(true)
                            }
                            maybeEmitSetupComplete(myGen, callbacks)
                        }
                        DataChannel.State.CLOSED -> {
                            val shouldNotifyClosed = synchronized(resourceLock) {
                                val fallback = if (isRemote) localEventsChannel else remoteEventsChannel
                                val fallbackOpen = fallback != null &&
                                    fallback !== dc &&
                                    runCatching { fallback.state() == DataChannel.State.OPEN }.getOrDefault(false)
                                if (eventsChannel === dc) {
                                    if (fallbackOpen) {
                                        eventsChannel = fallback
                                        eventsChannelOpen.set(true)
                                        false
                                    } else {
                                        eventsChannelOpen.set(false)
                                        true
                                    }
                                } else {
                                    val anyOpen = eventsChannel != null &&
                                        runCatching { eventsChannel?.state() == DataChannel.State.OPEN }.getOrDefault(false)
                                    eventsChannelOpen.set(anyOpen || fallbackOpen)
                                    false
                                }
                            }
                            if (shouldNotifyClosed && setupCompleteDispatched.get()) {
                                com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                                    feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                                    event = "webrtc_dc_closed",
                                    message = "DataChannel ${if (isRemote) "remote" else "local"} tertutup tanpa fallback aktif.",
                                )
                                callbacks.onClosed(1000, "events_channel_closed")
                            }
                        }
                        else -> Unit
                    }
                }

                override fun onMessage(buffer: DataChannel.Buffer?) {
                    if (!isCurrent(myGen) || buffer == null) return
                    val bytes = ByteArray(buffer.data.remaining())
                    buffer.data.get(bytes)
                    val text = String(bytes, StandardCharsets.UTF_8)
                    handleServerEventJson(text, callbacks)
                }
            },
        )
        if (dc.state() == DataChannel.State.OPEN) {
            synchronized(resourceLock) {
                val currentActive = eventsChannel
                val currentActiveOpen = currentActive != null &&
                    currentActive !== dc &&
                    runCatching { currentActive.state() == DataChannel.State.OPEN }.getOrDefault(false)
                if (!currentActiveOpen) {
                    eventsChannel = dc
                }
                eventsChannelOpen.set(true)
            }
            maybeEmitSetupComplete(myGen, callbacks)
        }
    }

    private fun maybeEmitSetupComplete(myGen: Long, callbacks: GeminiLiveCallbacks) {
        if (!isCurrent(myGen)) return
        if (remoteAnswerApplied.get() && eventsChannelOpen.get() && setupCompleteDispatched.compareAndSet(false, true)) {
            startStatsPolling(myGen, callbacks)
            callbacks.onSetupComplete()
        }
    }

    private fun configureRemoteAudioReceiver(receiver: RtpReceiver?) {
        if (receiver == null) return
        val track = runCatching { receiver.track() }.getOrNull()
        if (track is AudioTrack) {
            synchronized(resourceLock) {
                remoteAudioTrack = track
            }
            runCatching {
                track.setEnabled(true)
                track.setVolume(if (outputAudioMuted.get()) 0.0 else 1.0)
            }
        }
    }

    private fun resetTelemetryCounters() {
        lastPacketsSent = 0L
        lastPacketsReceived = 0L
        lastPacketsLost = 0L
        lastJitterBufferDelay = 0.0
        lastJitterBufferEmittedCount = 0L
        lastConcealedSamples = 0L
        lastSilentConcealedSamples = 0L
        lastAcceleratedSamples = 0L
        lastQuality = LiveNetworkQuality.UNKNOWN
        lastAudioEnergy = 0.0
        lastModelSpeaking = false
        lastSpeechOnsetMs = 0L
        lastToolResponseMs = 0L
    }

    private fun startStatsPolling(myGen: Long, callbacks: GeminiLiveCallbacks) {
        statsJob?.cancel()
        statsJob = ioScope.launch {
            while (isActive && isCurrent(myGen)) {
                val pc = synchronized(resourceLock) { peerConnection }
                if (pc == null) break
                val reportDeferred = CompletableDeferred<RTCStatsReport?>()
                val requested = runCatching {
                    pc.getStats { report -> reportDeferred.complete(report) }
                    true
                }.getOrDefault(false)
                if (requested) {
                    val report = withTimeoutOrNull(300L) { reportDeferred.await() }
                    if (report != null && isCurrent(myGen)) {
                        handleStatsReport(report, callbacks)
                    }
                }
                delay(STATS_POLL_INTERVAL_MS)
            }
        }
    }

    internal fun handleStatsReport(report: RTCStatsReport, callbacks: GeminiLiveCallbacks) {
        var sentCount = lastPacketsSent
        var recvCount = lastPacketsReceived
        var lostCount = lastPacketsLost
        var jitterSec = 0.0
        var hasJitter = false
        var jbDelay = lastJitterBufferDelay
        var jbEmitted = lastJitterBufferEmittedCount
        var concealedCount = lastConcealedSamples
        var silentConcealedCount = lastSilentConcealedSamples
        var hasSilentField = false
        var acceleratedCount = lastAcceleratedSamples
        var audioLevel = 0.0
        var totalEnergy = lastAudioEnergy
        for (stat in report.statsMap.values) {
            val members = stat.members
            val kind = (members["kind"] as? String) ?: (members["mediaType"] as? String)
            if (kind != "audio") continue
            when (stat.type) {
                "outbound-rtp" -> {
                    (members["packetsSent"] as? Number)?.toLong()?.let { sentCount = it }
                }
                "inbound-rtp" -> {
                    (members["packetsReceived"] as? Number)?.toLong()?.let { recvCount = it }
                    (members["packetsLost"] as? Number)?.toLong()?.let { lostCount = it.coerceAtLeast(0L) }
                    (members["jitter"] as? Number)?.toDouble()?.let {
                        jitterSec = it.coerceAtLeast(0.0)
                        hasJitter = true
                    }
                    (members["jitterBufferDelay"] as? Number)?.toDouble()?.let { jbDelay = it.coerceAtLeast(0.0) }
                    (members["jitterBufferEmittedCount"] as? Number)?.toLong()?.let { jbEmitted = it.coerceAtLeast(0L) }
                    (members["concealedSamples"] as? Number)?.toLong()?.let { concealedCount = it.coerceAtLeast(0L) }
                    (members["silentConcealedSamples"] as? Number)?.toLong()?.let {
                        silentConcealedCount = it.coerceAtLeast(0L)
                        hasSilentField = true
                    }
                    (members["removedSamplesForAcceleration"] as? Number)?.toLong()?.let { acceleratedCount = it.coerceAtLeast(0L) }
                    (members["audioLevel"] as? Number)?.toDouble()?.let { audioLevel = it }
                    (members["totalAudioEnergy"] as? Number)?.toDouble()?.let { totalEnergy = it }
                }
            }
        }
        val sentDelta = GeminiLiveWebRtcProtocol.computePacketDelta(lastPacketsSent, sentCount)
        val recvDelta = GeminiLiveWebRtcProtocol.computePacketDelta(lastPacketsReceived, recvCount)
        val lostDelta = GeminiLiveWebRtcProtocol.computePacketDelta(lastPacketsLost, lostCount)
        val activeConcealedDelta = GeminiLiveWebRtcProtocol.computeActiveConcealedDelta(
            previousTotalConcealed = lastConcealedSamples,
            currentTotalConcealed = concealedCount,
            previousSilentConcealed = lastSilentConcealedSamples,
            currentSilentConcealed = silentConcealedCount,
            hasSilentField = hasSilentField,
        )
        val acceleratedDelta = GeminiLiveWebRtcProtocol.computeLongDelta(lastAcceleratedSamples, acceleratedCount)
        val jbDelayDelta = (jbDelay - lastJitterBufferDelay).coerceAtLeast(0.0)
        val jbEmittedDelta = GeminiLiveWebRtcProtocol.computeLongDelta(lastJitterBufferEmittedCount, jbEmitted)
        val jbAvgMs = if (jbEmittedDelta > 0L) ((jbDelayDelta / jbEmittedDelta) * 1000.0).roundToInt().coerceAtLeast(0) else 0
        val jitterMs = if (hasJitter) (jitterSec * 1000.0).roundToInt().coerceAtLeast(0) else 0
        val energyDelta = (totalEnergy - lastAudioEnergy).coerceAtLeast(0.0)
        val speaking = GeminiLiveWebRtcProtocol.isRemoteAudioSpeaking(audioLevel, energyDelta)
        val wasSpeaking = lastModelSpeaking
        if (speaking && !wasSpeaking) {
            lastSpeechOnsetMs = System.currentTimeMillis()
        }
        val quality = GeminiLiveWebRtcProtocol.classifyNetworkQuality(
            packetsLostDelta = lostDelta,
            packetsRecvDelta = recvDelta,
            jitterMs = jitterMs,
            concealedSamplesDelta = activeConcealedDelta,
            acceleratedSamplesDelta = acceleratedDelta,
        )

        lastPacketsSent = sentCount
        lastPacketsReceived = recvCount
        lastPacketsLost = lostCount
        lastJitterBufferDelay = jbDelay
        lastJitterBufferEmittedCount = jbEmitted
        lastConcealedSamples = concealedCount
        if (hasSilentField) {
            lastSilentConcealedSamples = silentConcealedCount
        }
        lastAcceleratedSamples = acceleratedCount
        lastAudioEnergy = totalEnergy

        LiveAudioTelemetry.pushScalarLevel(
            rawLevel = audioLevel.toFloat(),
            audioSource = if (speaking) LiveAudioSource.AI else LiveAudioSource.IDLE,
        )
        if (sentDelta > 0 || recvDelta > 0 || speaking != wasSpeaking) {
            lastModelSpeaking = speaking
            callbacks.onTelemetry(
                micSentDelta = sentDelta,
                speakerReceivedDelta = recvDelta,
                isModelSpeaking = speaking,
            )
        }
        if (quality != LiveNetworkQuality.UNKNOWN &&
            (quality != lastQuality || lostDelta > 0 || activeConcealedDelta > 0L || acceleratedDelta > 0L)
        ) {
            if (quality != lastQuality) {
                synchronized(resourceLock) {
                    configureVideoRtpSender(videoRtpSender, quality)
                }
            }
            lastQuality = quality
            callbacks.onWebRtcQuality(
                LiveWebRtcQualityStats(
                    packetsLost = lostCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    jitterMs = jitterMs,
                    jitterBufferDelayMs = jbAvgMs,
                    concealedSamples = concealedCount,
                    acceleratedSamples = acceleratedCount,
                    quality = quality,
                ),
            )
        }
    }

    internal fun handleServerEventJson(rawJson: String, callbacks: GeminiLiveCallbacks) {
        val events = interactionsParser.parse(
            rawJson = rawJson,
            onUnknownEventType = { unknownType ->
                LiveScreenShareBridge.telemetry.recordUnknownProtocolEvent(unknownType)
                com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                    event = "unk_webrtc_event",
                    message = "Event WebRTC tidak dikenal: $unknownType",
                    details = mapOf("eventType" to unknownType),
                    rawPreview = com.adamstudio.workspace.data.local.UniversalTrackerRedactor.redactExternalSecrets(
                        rawJson,
                        listOf(activeApiKey, activeAuthToken),
                        maxChars = 500,
                    ),
                )
            },
        )
        for (event in events) {
            when (event) {
                LiveServerEvent.SetupComplete -> eventsChannelOpen.set(true)
                is LiveServerEvent.AudioChunk -> {
                    if (!lastModelSpeaking) {
                        lastSpeechOnsetMs = System.currentTimeMillis()
                    }
                }
                is LiveServerEvent.TextPart -> {
                    if (!lastModelSpeaking) {
                        lastSpeechOnsetMs = System.currentTimeMillis()
                    }
                    callbacks.onTextPart(event.text)
                }
                is LiveServerEvent.InputTranscription -> {
                    LiveScreenShareBridge.telemetry.recordInputTranscriptEvent()
                    callbacks.onInputTranscription(event.text, event.finished)
                }
                is LiveServerEvent.OutputTranscription -> {
                    LiveScreenShareBridge.telemetry.recordOutputTranscriptEvent()
                    if (!lastModelSpeaking) {
                        lastSpeechOnsetMs = System.currentTimeMillis()
                    }
                    callbacks.onOutputTranscription(event.text, event.finished)
                }
                is LiveServerEvent.ToolCall -> {
                    val lastName = event.calls.lastOrNull()?.name.orEmpty()
                    LiveScreenShareBridge.telemetry.recordToolCallReceived(lastName, event.calls.size)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "webrtc_tool_call_rx",
                        message = "Tool call diterima: ${event.calls.joinToString(",") { it.name }}",
                        details = mapOf("count" to event.calls.size.toString(), "lastTool" to lastName),
                    )
                    callbacks.onToolCalls(event.calls)
                }
                is LiveServerEvent.ToolCallCancelled -> callbacks.onToolCallsCancelled(event.ids)
                LiveServerEvent.Interrupted -> {
                    lastSpeechOnsetMs = 0L
                    lastModelSpeaking = false
                    callbacks.onInterrupted()
                }
                LiveServerEvent.TurnComplete -> callbacks.onTurnComplete()
                is LiveServerEvent.GoAway -> {
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "webrtc_go_away",
                        message = "Server mengirim GoAway (sisa=${event.timeLeft}).",
                    )
                    callbacks.onGoAway(event.timeLeft)
                }
                is LiveServerEvent.SessionResumptionUpdate -> {
                    callbacks.onSessionResumptionUpdate(event.newHandle, event.resumable)
                }
                is LiveServerEvent.Error -> {
                    val safeMsg = GeminiLiveWebRtcProtocol.redactSecrets(event.message, activeApiKey, activeAuthToken)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "webrtc_server_error",
                        message = safeMsg,
                    )
                    callbacks.onFailure(safeMsg)
                }
            }
        }
    }

    private suspend fun createAndSetLocalOffer(
        myGen: Long,
        pc: PeerConnection,
        iceGatheringDone: CompletableDeferred<Unit>,
    ): Result<String> {
        if (!isCurrent(myGen)) return Result.failure(IllegalStateException("Sesi WebRTC dibatalkan."))
        val offerDeferred = CompletableDeferred<Result<SessionDescription>>()
        // Empty constraints under Unified Plan let pc.addTrack() negotiate sendrecv cleanly,
        // accepting recvonly, sendrecv, sendonly, or inactive answers without direction mismatch.
        val constraints = MediaConstraints()
        pc.createOffer(
            object : SimpleSdpObserver() {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp != null) {
                        offerDeferred.complete(Result.success(sdp))
                    } else {
                        offerDeferred.complete(Result.failure(IllegalStateException("SDP offer kosong.")))
                    }
                }

                override fun onCreateFailure(error: String?) {
                    val detail = error?.trim().orEmpty()
                    val msg = if (detail.isNotEmpty()) "Gagal membuat SDP offer WebRTC ($detail)." else "Gagal membuat SDP offer WebRTC."
                    offerDeferred.complete(Result.failure(IllegalStateException(msg)))
                }
            },
            constraints,
        )
        val offerResult = withTimeoutOrNull(8_000L) { offerDeferred.await() }
            ?: return Result.failure(IllegalStateException("Timeout membuat SDP offer WebRTC."))
        val offer = offerResult.getOrElse { return Result.failure(it) }
        if (!isCurrent(myGen)) return Result.failure(IllegalStateException("Sesi WebRTC dibatalkan."))

        val tunedDescription = if (activeAntiClipEnabled) {
            val tunedSdp = GeminiLiveWebRtcProtocol.tuneAudioSdp(offer.description, antiClipEnabled = true)
            if (tunedSdp.startsWith("v=0") && tunedSdp != offer.description) {
                SessionDescription(SessionDescription.Type.OFFER, tunedSdp)
            } else {
                offer
            }
        } else {
            offer
        }

        suspend fun applyLocal(desc: SessionDescription): Result<Unit> {
            val setLocalDeferred = CompletableDeferred<Result<Unit>>()
            pc.setLocalDescription(
                object : SimpleSdpObserver() {
                    override fun onSetSuccess() { setLocalDeferred.complete(Result.success(Unit)) }
                    override fun onSetFailure(error: String?) {
                        val detail = error?.trim().orEmpty()
                        val msg = if (detail.isNotEmpty()) "Gagal menerapkan SDP offer lokal ($detail)." else "Gagal menerapkan SDP offer lokal."
                        setLocalDeferred.complete(Result.failure(IllegalStateException(msg)))
                    }
                },
                desc,
            )
            return withTimeoutOrNull(5_000L) { setLocalDeferred.await() }
                ?: Result.failure(IllegalStateException("Timeout menerapkan SDP offer lokal."))
        }

        val primaryResult = applyLocal(tunedDescription)
        val usedFallback = primaryResult.isFailure && tunedDescription !== offer
        val localResult = if (usedFallback) {
            // Safely fall back to untuned SDP if a device/WebRTC build rejects playout-delay extmap.
            applyLocal(offer)
        } else {
            primaryResult
        }
        val appliedDescription = if (usedFallback) offer else tunedDescription
        localResult.getOrElse { return Result.failure(it) }

        withTimeoutOrNull(ICE_GATHER_TIMEOUT_MS) { iceGatheringDone.await() }
        if (!isCurrent(myGen)) return Result.failure(IllegalStateException("Sesi WebRTC dibatalkan."))
        val finalOffer = GeminiLiveWebRtcProtocol.normalizeSdp(pc.localDescription?.description ?: appliedDescription.description)
        return if (finalOffer.isNotBlank()) {
            Result.success(finalOffer)
        } else {
            Result.failure(IllegalStateException("SDP offer lokal kosong."))
        }
    }

    private suspend fun setRemoteAnswer(
        myGen: Long,
        pc: PeerConnection,
        answerSdp: String,
    ): Result<Unit> {
        if (!isCurrent(myGen)) return Result.failure(IllegalStateException("Sesi WebRTC dibatalkan."))
        val normalizedSdp = GeminiLiveWebRtcProtocol.normalizeSdp(answerSdp)
        if (!normalizedSdp.startsWith("v=0")) {
            return Result.failure(IllegalStateException("SDP answer dari server tidak valid."))
        }
        val tunedSdp = if (activeAntiClipEnabled) {
            GeminiLiveWebRtcProtocol.tuneRemoteAudioAnswerSdp(normalizedSdp, antiClipEnabled = true)
        } else {
            normalizedSdp
        }

        suspend fun applyRemote(sdp: String): Result<Unit> {
            if (!isCurrent(myGen)) return Result.failure(IllegalStateException("Sesi WebRTC dibatalkan."))
            val deferred = CompletableDeferred<Result<Unit>>()
            val desc = SessionDescription(SessionDescription.Type.ANSWER, sdp)
            pc.setRemoteDescription(
                object : SimpleSdpObserver() {
                    override fun onSetSuccess() { deferred.complete(Result.success(Unit)) }
                    override fun onSetFailure(error: String?) {
                        val detail = GeminiLiveWebRtcProtocol.redactSecrets(
                            error?.trim().orEmpty(),
                            activeApiKey,
                            activeAuthToken,
                        )
                        val msg = if (detail.isNotEmpty()) {
                            "Gagal menerapkan SDP answer dari server ($detail)."
                        } else {
                            "Gagal menerapkan SDP answer dari server."
                        }
                        deferred.complete(Result.failure(IllegalStateException(msg)))
                    }
                },
                desc,
            )
            return withTimeoutOrNull(8_000L) { deferred.await() }
                ?: Result.failure(IllegalStateException("Timeout menerapkan SDP answer dari server."))
        }

        val primary = applyRemote(tunedSdp)
        if (primary.isFailure && tunedSdp != normalizedSdp && isCurrent(myGen)) {
            return applyRemote(normalizedSdp)
        }
        return primary
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = isConnected

    override fun sendScreenFrameArgb(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        timestampNs: Long,
    ): Boolean {
        if (!isConnected || width <= 0 || height <= 0 || argbPixels.size < width * height) return false
        val hasVideoPipeline = synchronized(resourceLock) { videoSource != null && localVideoTrack != null }
        if (!hasVideoPipeline) return false
        return runCatching {
            val i420 = JavaI420Buffer.allocate(width, height)
            var transferredToFrame = false
            try {
                GeminiLiveWebRtcProtocol.fillI420Planes(
                    argbPixels = argbPixels,
                    width = width,
                    height = height,
                    yPlane = i420.dataY,
                    yStride = i420.strideY,
                    uPlane = i420.dataU,
                    uStride = i420.strideU,
                    vPlane = i420.dataV,
                    vStride = i420.strideV,
                )
                val frame = VideoFrame(i420, 0, timestampNs)
                transferredToFrame = true
                try {
                    synchronized(resourceLock) {
                        val source = videoSource ?: return false
                        val track = localVideoTrack ?: return false
                        if (!isConnected) return false
                        if (!videoEnabled.get()) {
                            videoEnabled.set(true)
                            runCatching { track.setEnabled(true) }
                        }
                        source.capturerObserver.onFrameCaptured(frame)
                    }
                    true
                } finally {
                    frame.release()
                }
            } catch (t: Throwable) {
                if (!transferredToFrame) {
                    runCatching { i420.release() }
                }
                throw t
            }
        }.getOrDefault(false)
    }

    override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean {
        if (!isConnected || shouldThrottleVideoNow()) return false
        val canAttempt = synchronized(resourceLock) {
            val dc = eventsChannel ?: return false
            dc.state() == DataChannel.State.OPEN &&
                GeminiLiveWebRtcProtocol.shouldSendDataChannelVideo(dc.bufferedAmount(), jpegBytes.size)
        }
        if (!canAttempt) return false
        val payload = GeminiLiveInteractionsProtocol.buildVideoAppendJson(Base64.getEncoder().encodeToString(jpegBytes))
        return synchronized(resourceLock) {
            val dc = eventsChannel ?: return false
            if (!isConnected || dc.state() != DataChannel.State.OPEN) return false
            sendEventJson(dc, payload)
        }
    }

    private fun shouldThrottleVideoNow(): Boolean {
        if (!activeAntiClipEnabled) return false
        val now = System.currentTimeMillis()
        return GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(lastSpeechOnsetMs, now) ||
            GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(lastToolResponseMs, now)
    }

    override fun sendTextMessage(text: String): Boolean = false

    override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
        if (!isConnected || name.isBlank()) return false
        val payload = GeminiLiveInteractionsProtocol.buildFunctionResultJson(id, name, responseObj)
        val sent = synchronized(resourceLock) {
            val dc = eventsChannel ?: return false
            if (!isConnected || dc.state() != DataChannel.State.OPEN) return false
            sendEventJson(dc, payload)
        }
        if (sent) {
            lastToolResponseMs = System.currentTimeMillis()
        }
        return sent
    }

    override fun setMicMuted(muted: Boolean) {
        micMuted.set(muted)
        synchronized(resourceLock) {
            runCatching { localAudioTrack?.setEnabled(!muted) }
        }
    }

    override fun setOutputAudioMuted(muted: Boolean) {
        outputAudioMuted.set(muted)
        synchronized(resourceLock) {
            runCatching { remoteAudioTrack?.setVolume(if (muted) 0.0 else 1.0) }
        }
    }

    override fun setVideoTrackEnabled(enabled: Boolean) {
        videoEnabled.set(enabled)
        synchronized(resourceLock) {
            runCatching { localVideoTrack?.setEnabled(enabled) }
        }
    }

    override fun disconnect() {
        generationCounter.incrementAndGet()
        connectJob?.cancel()
        connectJob = null
        iceDisconnectJob?.cancel()
        iceDisconnectJob = null
        statsJob?.cancel()
        statsJob = null
        activeCallbacks = null
        val wasConnected = setupCompleteDispatched.getAndSet(false)
        remoteAnswerApplied.set(false)
        eventsChannelOpen.set(false)
        videoEnabled.set(false)
        activeApiKey = ""
        activeAuthToken = ""
        resetTelemetryCounters()
        LiveAudioTelemetry.reset()
        interactionsParser.reset()

        synchronized(resourceLock) {
            val activeDc = eventsChannel
            val localDc = localEventsChannel
            val remoteDc = remoteEventsChannel
            eventsChannel = null
            localEventsChannel = null
            remoteEventsChannel = null
            val allChannels = LinkedHashSet<DataChannel>().apply {
                if (activeDc != null) add(activeDc)
                if (localDc != null) add(localDc)
                if (remoteDc != null) add(remoteDc)
            }
            if (wasConnected && activeDc != null && runCatching { activeDc.state() == DataChannel.State.OPEN }.getOrDefault(false)) {
                runCatching { sendEventJson(activeDc, GeminiLiveInteractionsProtocol.buildInteractionCompleteJson()) }
            }
            for (dc in allChannels) {
                runCatching { dc.unregisterObserver() }
                runCatching { dc.close() }
                runCatching { dc.dispose() }
            }

            runCatching { peerConnection?.close() }
            runCatching { peerConnection?.dispose() }
            peerConnection = null
            audioRtpSender = null
            videoRtpSender = null

            runCatching { localAudioTrack?.dispose() }
            localAudioTrack = null
            remoteAudioTrack = null
            outputAudioMuted.set(false)
            runCatching { audioSource?.dispose() }
            audioSource = null

            runCatching { localVideoTrack?.dispose() }
            localVideoTrack = null
            runCatching { videoSource?.dispose() }
            videoSource = null

            runCatching { peerConnectionFactory?.dispose() }
            peerConnectionFactory = null
            runCatching { audioDeviceModule?.release() }
            audioDeviceModule = null
            runCatching { eglBase?.release() }
            eglBase = null
        }
        restoreAudioRouting()
    }

    private fun sendEventJson(dc: DataChannel, json: String): Boolean {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        return runCatching {
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        }.getOrDefault(false)
    }

    private fun configureAudioRouting(): AudioAttributes {
        val preferredUsage = if (activeAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE) {
            AudioAttributes.USAGE_MEDIA
        } else {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        val defaultAttrs = AudioAttributes.Builder()
            .setUsage(preferredUsage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val am = audioManager ?: run {
            routeLabel = if (activeAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE) "Media" else "Speaker"
            return defaultAttrs
        }
        return runCatching {
            if (previousAudioMode == null) previousAudioMode = am.mode
            @Suppress("DEPRECATION")
            if (previousSpeakerphone == null) previousSpeakerphone = am.isSpeakerphoneOn

            if (activeAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE) {
                usingCommunicationRoute = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                am.mode = AudioManager.MODE_NORMAL
                routeLabel = "Media"
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(defaultAttrs)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
                registerAudioDeviceCallback(am)
                return defaultAttrs
            }

            am.mode = AudioManager.MODE_IN_COMMUNICATION
            var communicationRouteOk = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = am.availableCommunicationDevices
                val headset = devices.firstOrNull { isExternalHeadsetType(it.type) }
                val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                val target = headset ?: speaker
                if (target != null) {
                    val ok = am.setCommunicationDevice(target)
                    communicationRouteOk = ok
                    routeLabel = when {
                        !ok -> "Media"
                        headset != null -> headsetLabelForType(headset.type)
                        else -> "Speaker"
                    }
                    if (!ok) {
                        am.mode = AudioManager.MODE_NORMAL
                    }
                } else {
                    communicationRouteOk = false
                    am.mode = AudioManager.MODE_NORMAL
                    routeLabel = "Media"
                }
            } else {
                val hasExternal = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .any { isExternalHeadsetType(it.type) }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = !hasExternal
                routeLabel = if (hasExternal) "Headset" else "Speaker"
            }

            val voiceCallVol = runCatching { am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(1)
            val resolvedUsage = resolveAudioUsage(communicationRouteOk, voiceCallVol, activeAudioMode)
            usingCommunicationRoute = resolvedUsage == AudioAttributes.USAGE_VOICE_COMMUNICATION
            if (resolvedUsage == AudioAttributes.USAGE_MEDIA && communicationRouteOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                am.mode = AudioManager.MODE_NORMAL
                routeLabel = "Media"
            }

            val attrs = AudioAttributes.Builder()
                .setUsage(resolvedUsage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .setWillPauseWhenDucked(false)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
            registerAudioDeviceCallback(am)
            attrs
        }.getOrElse {
            usingCommunicationRoute = false
            routeLabel = "Media"
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        }
    }

    private fun registerAudioDeviceCallback(am: AudioManager) {
        if (audioDeviceCallback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                reapplyCommunicationDeviceRoute(am)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                reapplyCommunicationDeviceRoute(am)
            }
        }
        runCatching {
            am.registerAudioDeviceCallback(cb, mainHandler)
            audioDeviceCallback = cb
        }
    }

    private fun configureAudioRtpSender(sender: RtpSender?) {
        if (sender == null) return
        runCatching {
            val params = sender.parameters ?: return
            val encs = params.encodings
            if (encs.isNullOrEmpty()) return
            for (enc in encs) {
                enc.networkPriority = AUDIO_NETWORK_PRIORITY
                enc.bitratePriority = AUDIO_BITRATE_PRIORITY
                enc.adaptiveAudioPacketTime = false
                enc.maxBitrateBps = AUDIO_MAX_BITRATE_BPS
            }
            sender.parameters = params
        }
    }

    private fun configureVideoRtpSender(sender: RtpSender?, quality: LiveNetworkQuality) {
        if (sender == null) return
        val budget = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(
            fps = activeScreenFps,
            maxEdgePx = activeScreenMaxEdgePx,
            quality = quality,
        )
        runCatching {
            val params = sender.parameters ?: return
            val encs = params.encodings
            if (encs.isNullOrEmpty()) return
            for (enc in encs) {
                enc.networkPriority = VIDEO_NETWORK_PRIORITY
                enc.bitratePriority = VIDEO_BITRATE_PRIORITY
                enc.maxBitrateBps = budget.maxBitrateBps
                enc.maxFramerate = budget.maxFramerate
            }
            sender.parameters = params
        }
    }

    private fun reapplyCommunicationDeviceRoute(am: AudioManager) {
        if (peerConnection == null && !setupCompleteDispatched.get()) return
        if (!usingCommunicationRoute) return
        runCatching {
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = am.availableCommunicationDevices
                val headset = devices.firstOrNull { isExternalHeadsetType(it.type) }
                val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                val target = headset ?: speaker ?: return
                val alreadyActive = am.communicationDevice?.id == target.id
                if (alreadyActive || am.setCommunicationDevice(target)) {
                    routeLabel = if (headset != null) headsetLabelForType(headset.type) else "Speaker"
                }
            } else {
                val hasExternal = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .any { isExternalHeadsetType(it.type) }
                val desiredSpeaker = !hasExternal
                @Suppress("DEPRECATION")
                if (am.isSpeakerphoneOn != desiredSpeaker) {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = desiredSpeaker
                }
                routeLabel = if (hasExternal) "Headset" else "Speaker"
            }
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
            previousAudioMode?.let { prevMode ->
                am.mode = prevMode
            }
            focusRequest?.let { req ->
                am.abandonAudioFocusRequest(req)
            }
        }
        usingCommunicationRoute = false
        focusRequest = null
        previousAudioMode = null
        previousSpeakerphone = null
        routeLabel = "Speaker"
    }

    private fun isCurrent(gen: Long): Boolean = generationCounter.get() == gen

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    companion object {
        private const val STREAM_ID = "adam_live_stream"
        private const val ICE_GATHER_TIMEOUT_MS = 3_000L
        private const val ICE_DISCONNECT_GRACE_MS = 4_000L
        private const val STATS_POLL_INTERVAL_MS = 350L
        private const val AUDIO_NETWORK_PRIORITY = 3 // High priority (RFC 8835 / DSCP)
        private const val AUDIO_BITRATE_PRIORITY = 4.0
        private const val AUDIO_MAX_BITRATE_BPS = 48_000
        private const val VIDEO_NETWORK_PRIORITY = 1 // Low priority (yields to voice RTP)
        private const val VIDEO_BITRATE_PRIORITY = 0.5

        private val webRtcInitialized = AtomicBoolean(false)

        private fun ensureWebRtcInitialized(appContext: Context) {
            if (webRtcInitialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
            }
        }

        internal fun buildAudioMediaConstraints(): MediaConstraints = MediaConstraints().apply {
            // Keep AEC/NS/HPF enabled, but disable AGC so speaker bleed during quiet pauses
            // is not amplified into false VAD interruptions / initial-word AEC clipping.
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }

        internal fun resolveAudioUsage(
            communicationRouteOk: Boolean,
            voiceCallStreamVolume: Int,
            audioMode: LiveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
        ): Int {
            return if (audioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE ||
                !communicationRouteOk ||
                voiceCallStreamVolume <= 0
            ) {
                AudioAttributes.USAGE_MEDIA
            } else {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
        }

        internal fun isExternalHeadsetType(type: Int): Boolean = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            -> true
            else -> false
        }

        internal fun headsetLabelForType(type: Int): String = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            -> "Bluetooth"
            else -> "Headset"
        }
    }
}
