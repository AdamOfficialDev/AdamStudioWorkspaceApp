package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.service.LiveScreenShareBridge
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

interface GeminiLiveCallbacks {
    fun onSocketOpened()
    fun onSetupComplete()
    fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int)
    fun onTextPart(text: String)
    fun onInputTranscription(text: String, finished: Boolean)
    fun onOutputTranscription(text: String, finished: Boolean)
    fun onToolCalls(calls: List<LiveToolCall>) {}
    fun onToolCallsCancelled(ids: List<String>) {}
    fun onInterrupted()
    fun onTurnComplete()
    fun onGoAway(timeLeft: String?)
    fun onSessionResumptionUpdate(newHandle: String?, resumable: Boolean) {}
    fun onClosed(code: Int, reason: String)
    fun onFailure(message: String, statusCode: Int? = null)
    fun onTelemetry(micSentDelta: Int, speakerReceivedDelta: Int, isModelSpeaking: Boolean) {}
    fun onWebRtcQuality(stats: LiveWebRtcQualityStats) {}
    fun onConnectionReconnecting(reason: String) {}
}

/**
 * Reusable OkHttp WebSocket client for Gemini Live:
 * - `BidiGenerateContent` (`gemini-live-1`)
 * - Live Interactions API (`gemini-live-duplex-1` on `/v1beta/interactions/live`)
 *
 * Guards stale callbacks via monotonically increasing session generation IDs
 * so closing/reconnecting never leaks events from an older socket.
 * Drops stale video frames when WebSocket egress queue backs up on slow connections
 * without ever dropping microphone audio or tool responses.
 */
open class GeminiLiveClient(
    private val okHttpClient: OkHttpClient,
) : LiveSessionTransport {
    private val generationCounter = AtomicLong(0L)
    private val setupReady = AtomicBoolean(false)
    @Volatile
    private var activeWebSocket: WebSocket? = null
    @Volatile
    private var activeApiKey: String = ""
    @Volatile
    private var activeProtocol: LiveProtocolMode = LiveProtocolMode.BIDI_GENERATE_CONTENT
    private val interactionsParser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

    override val isConnected: Boolean
        get() = activeWebSocket != null && setupReady.get()

    override val supportsTextInput: Boolean
        get() = activeProtocol == LiveProtocolMode.BIDI_GENERATE_CONTENT

    open fun currentProtocol(): LiveProtocolMode = activeProtocol

    override fun connect(
        geminiBaseUrl: String,
        apiKey: String,
        config: LiveSessionConfig,
        callbacks: GeminiLiveCallbacks,
    ) {
        disconnect()
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            callbacks.onFailure("Tambahkan Gemini API Key di Pengaturan terlebih dahulu.")
            return
        }

        val protocol = LiveModelCatalog.protocolForModel(config.modelId)
        val url = runCatching {
            when (protocol) {
                LiveProtocolMode.LIVE_INTERACTIONS ->
                    GeminiLiveInteractionsProtocol.buildWebSocketUrl(geminiBaseUrl)
                LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                    GeminiLiveProtocol.buildWebSocketUrl(geminiBaseUrl, cleanKey)
            }
        }.getOrElse { err ->
            callbacks.onFailure(err.message ?: "URL WebSocket Gemini Live tidak valid.")
            return
        }

        val myGen = generationCounter.incrementAndGet()
        activeApiKey = cleanKey
        activeProtocol = protocol
        setupReady.set(false)
        interactionsParser.reset()

        val reqBuilder = Request.Builder().url(url)
        if (protocol == LiveProtocolMode.LIVE_INTERACTIONS) {
            reqBuilder.addHeader("x-goog-api-key", cleanKey)
        }
        val request = reqBuilder.build()

        val ws = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (generationCounter.get() != myGen) {
                        webSocket.close(1000, "stale")
                        return
                    }
                    callbacks.onSocketOpened()
                    val setupPayload = when (protocol) {
                        LiveProtocolMode.LIVE_INTERACTIONS ->
                            GeminiLiveInteractionsProtocol.buildInteractionCreateJson(config)
                        LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                            GeminiLiveProtocol.buildSetupJson(config)
                    }
                    val sent = webSocket.send(setupPayload)
                    if (!sent) {
                        callbacks.onFailure("Gagal mengirim konfigurasi setup Gemini Live.")
                        webSocket.close(1001, "setup_send_failed")
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (generationCounter.get() != myGen) return
                    handleRawPayload(text, protocol, callbacks)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (generationCounter.get() != myGen) return
                    val decoded = bytes.string(StandardCharsets.UTF_8)
                    handleRawPayload(decoded, protocol, callbacks)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (generationCounter.get() != myGen) return
                    setupReady.set(false)
                    activeWebSocket = null
                    val safeReason = GeminiLiveProtocol.redactApiKey(reason, activeApiKey)
                    if (code != 1000) {
                        com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                            event = "ws_closed_$code",
                            message = "WebSocket Live tertutup (code=$code): $safeReason",
                        )
                    }
                    callbacks.onClosed(code, safeReason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (generationCounter.get() != myGen) return
                    setupReady.set(false)
                    activeWebSocket = null
                    val httpCode = response?.code
                    val rawMsg = t.message?.takeIf { it.isNotBlank() }
                        ?: response?.message?.takeIf { it.isNotBlank() }
                        ?: "Koneksi WebSocket terputus"
                    val safeMsg = GeminiLiveProtocol.redactApiKey(rawMsg, activeApiKey)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "ws_failure",
                        message = safeMsg,
                        httpStatus = httpCode,
                        throwable = t,
                    )
                    callbacks.onFailure(safeMsg, httpCode)
                }
            },
        )
        activeWebSocket = ws
    }

    internal fun handleRawPayload(
        rawJson: String,
        protocol: LiveProtocolMode,
        callbacks: GeminiLiveCallbacks,
    ) {
        val events = when (protocol) {
            LiveProtocolMode.LIVE_INTERACTIONS ->
                interactionsParser.parse(
                    rawJson = rawJson,
                    onUnknownEventType = { unknownType ->
                        LiveScreenShareBridge.telemetry.recordUnknownProtocolEvent(unknownType)
                        com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                            event = "unk_ws_event",
                            message = "Event WS tidak dikenal: $unknownType",
                            details = mapOf("eventType" to unknownType),
                            rawPreview = com.adamstudio.workspace.data.local.UniversalTrackerRedactor.redactExternalSecrets(
                                rawJson,
                                listOf(activeApiKey),
                                maxChars = 500,
                            ),
                        )
                    },
                )
            LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                GeminiLiveProtocol.parseServerMessage(rawJson)
        }
        for (event in events) {
            when (event) {
                LiveServerEvent.SetupComplete -> {
                    setupReady.set(true)
                    callbacks.onSetupComplete()
                }
                is LiveServerEvent.AudioChunk -> {
                    val decoded = runCatching { Base64.getMimeDecoder().decode(event.base64Pcm) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        callbacks.onAudioChunk(decoded, event.sampleRateHz)
                    }
                }
                is LiveServerEvent.TextPart -> callbacks.onTextPart(event.text)
                is LiveServerEvent.InputTranscription -> {
                    LiveScreenShareBridge.telemetry.recordInputTranscriptEvent()
                    callbacks.onInputTranscription(event.text, event.finished)
                }
                is LiveServerEvent.OutputTranscription -> {
                    LiveScreenShareBridge.telemetry.recordOutputTranscriptEvent()
                    callbacks.onOutputTranscription(event.text, event.finished)
                }
                is LiveServerEvent.ToolCall -> {
                    val lastName = event.calls.lastOrNull()?.name.orEmpty()
                    LiveScreenShareBridge.telemetry.recordToolCallReceived(lastName, event.calls.size)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "ws_tool_call_rx",
                        message = "Tool call WS diterima: ${event.calls.joinToString(",") { it.name }}",
                        details = mapOf("count" to event.calls.size.toString(), "lastTool" to lastName),
                    )
                    callbacks.onToolCalls(event.calls)
                }
                is LiveServerEvent.ToolCallCancelled -> callbacks.onToolCallsCancelled(event.ids)
                LiveServerEvent.Interrupted -> callbacks.onInterrupted()
                LiveServerEvent.TurnComplete -> callbacks.onTurnComplete()
                is LiveServerEvent.GoAway -> {
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "ws_go_away",
                        message = "Server WS mengirim GoAway (sisa=${event.timeLeft}).",
                    )
                    callbacks.onGoAway(event.timeLeft)
                }
                is LiveServerEvent.SessionResumptionUpdate -> {
                    callbacks.onSessionResumptionUpdate(event.newHandle, event.resumable)
                }
                is LiveServerEvent.Error -> {
                    val safeMsg = GeminiLiveProtocol.redactApiKey(event.message, activeApiKey)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "ws_server_error",
                        message = safeMsg,
                    )
                    callbacks.onFailure(safeMsg)
                }
            }
        }
    }

    override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || pcm16kBytes.isEmpty()) return false
        val base64 = Base64.getEncoder().encodeToString(pcm16kBytes)
        val payload = when (activeProtocol) {
            LiveProtocolMode.LIVE_INTERACTIONS ->
                GeminiLiveInteractionsProtocol.buildAudioAppendJson(base64)
            LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                GeminiLiveProtocol.buildRealtimeAudioJson(base64)
        }
        return ws.send(payload)
    }

    override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || jpegBytes.isEmpty()) return false
        if (!shouldEnqueueVideoFrame(ws.queueSize(), MAX_VIDEO_QUEUE_BYTES)) return false
        val base64 = Base64.getEncoder().encodeToString(jpegBytes)
        val payload = when (activeProtocol) {
            LiveProtocolMode.LIVE_INTERACTIONS ->
                GeminiLiveInteractionsProtocol.buildVideoAppendJson(base64)
            LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                GeminiLiveProtocol.buildRealtimeImageJson(base64)
        }
        return ws.send(payload)
    }

    override fun sendTextMessage(text: String): Boolean {
        val ws = activeWebSocket ?: return false
        val clean = text.trim()
        if (!setupReady.get() || clean.isEmpty()) return false
        if (activeProtocol == LiveProtocolMode.LIVE_INTERACTIONS) return false
        return ws.send(GeminiLiveProtocol.buildRealtimeTextJson(clean))
    }

    override fun sendToolResponse(id: String, name: String, responseObj: org.json.JSONObject): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || name.isBlank()) return false
        val payload = when (activeProtocol) {
            LiveProtocolMode.LIVE_INTERACTIONS ->
                GeminiLiveInteractionsProtocol.buildFunctionResultJson(id, name, responseObj)
            LiveProtocolMode.BIDI_GENERATE_CONTENT ->
                GeminiLiveProtocol.buildToolResponseJson(id, name, responseObj)
        }
        return ws.send(payload)
    }

    override fun disconnect() {
        generationCounter.incrementAndGet()
        val wasReady = setupReady.getAndSet(false)
        val ws = activeWebSocket
        val protocol = activeProtocol
        activeWebSocket = null
        activeApiKey = ""
        interactionsParser.reset()
        if (ws != null) {
            if (wasReady && protocol == LiveProtocolMode.LIVE_INTERACTIONS) {
                runCatching { ws.send(GeminiLiveInteractionsProtocol.buildInteractionCompleteJson()) }
            }
            runCatching { ws.close(1000, "client_disconnect") }
        }
    }

    companion object {
        const val MAX_VIDEO_QUEUE_BYTES = 64L * 1024L
        const val MAX_TRANSIENT_RETRIES = 3
        const val BASE_RECONNECT_DELAY_MS = 500L
        const val MAX_RECONNECT_DELAY_MS = 8_000L

        internal fun shouldEnqueueVideoFrame(
            queuedBytes: Long,
            maxQueuedBytes: Long = MAX_VIDEO_QUEUE_BYTES,
        ): Boolean = queuedBytes <= maxQueuedBytes

        internal fun computeBackoffDelayMs(
            attemptIndex: Int,
            baseDelayMs: Long = BASE_RECONNECT_DELAY_MS,
            maxDelayMs: Long = MAX_RECONNECT_DELAY_MS,
        ): Long {
            val shift = attemptIndex.coerceIn(0, 6)
            return (baseDelayMs shl shift).coerceAtMost(maxDelayMs)
        }

        internal fun classifyFailureKind(statusCode: Int?, message: String, serverKind: LiveFailureKind = LiveFailureKind.UNKNOWN): LiveFailureKind {
            if (serverKind != LiveFailureKind.UNKNOWN && serverKind != LiveFailureKind.NONE) return serverKind
            if (statusCode == 401 || statusCode == 403) return LiveFailureKind.INVALID_API_KEY
            if (statusCode == 408 || statusCode == 504) return LiveFailureKind.TIMEOUT
            val lower = message.lowercase()
            return when {
                lower.contains("api key") || lower.contains("unauthenticated") || lower.contains("permission denied") ||
                    (lower.contains("invalid") && lower.contains("key")) -> LiveFailureKind.INVALID_API_KEY
                lower.contains("timeout") || lower.contains("timed out") -> LiveFailureKind.TIMEOUT
                lower.contains("tidak valid") || lower.contains("invalid payload") -> LiveFailureKind.INVALID_PAYLOAD
                lower.contains("reset") || lower.contains("terputus") || lower.contains("broken pipe") ||
                    lower.contains("eof") || lower.contains("network") || lower.contains("unable to resolve") ||
                    lower.contains("connection") || lower.contains("unavailable") || lower.contains("socket") ->
                    LiveFailureKind.DISCONNECTED
                else -> LiveFailureKind.UNKNOWN
            }
        }

        internal fun isTransientFailure(
            statusCode: Int?,
            message: String,
            failureKind: LiveFailureKind = LiveFailureKind.UNKNOWN,
        ): Boolean {
            if (statusCode != null) {
                return statusCode == 429 || statusCode == 408 || statusCode in 500..599
            }
            val resolved = classifyFailureKind(statusCode, message, failureKind)
            return when (resolved) {
                LiveFailureKind.INVALID_API_KEY,
                LiveFailureKind.INVALID_PAYLOAD,
                LiveFailureKind.PERMISSION_MISSING,
                LiveFailureKind.DISABLED_BY_SETTING,
                LiveFailureKind.USER_DENIED,
                -> false
                LiveFailureKind.DISCONNECTED,
                LiveFailureKind.TIMEOUT,
                -> true
                else -> {
                    val lower = message.lowercase()
                    if (lower.contains("billing") || lower.contains("not supported")) {
                        false
                    } else {
                        lower.contains("overloaded")
                    }
                }
            }
        }
    }
}
