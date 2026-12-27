package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveSessionConfig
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
    fun onClosed(code: Int, reason: String)
    fun onFailure(message: String, statusCode: Int? = null)
}

/**
 * Reusable OkHttp WebSocket client for Gemini Live (`BidiGenerateContent`).
 * Guards stale callbacks via monotonically increasing session generation IDs
 * so closing/reconnecting never leaks events from an older socket.
 */
open class GeminiLiveClient(
    private val okHttpClient: OkHttpClient,
) {
    private val generationCounter = AtomicLong(0L)
    private val setupReady = AtomicBoolean(false)
    @Volatile
    private var activeWebSocket: WebSocket? = null
    @Volatile
    private var activeApiKey: String = ""

    open val isConnected: Boolean
        get() = activeWebSocket != null && setupReady.get()

    open fun connect(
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

        val url = runCatching {
            GeminiLiveProtocol.buildWebSocketUrl(geminiBaseUrl, cleanKey)
        }.getOrElse { err ->
            callbacks.onFailure(err.message ?: "URL WebSocket Gemini Live tidak valid.")
            return
        }

        val myGen = generationCounter.incrementAndGet()
        activeApiKey = cleanKey
        setupReady.set(false)

        val request = Request.Builder().url(url).build()
        val ws = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (generationCounter.get() != myGen) {
                        webSocket.close(1000, "stale")
                        return
                    }
                    callbacks.onSocketOpened()
                    val setupPayload = GeminiLiveProtocol.buildSetupJson(config)
                    val sent = webSocket.send(setupPayload)
                    if (!sent) {
                        callbacks.onFailure("Gagal mengirim konfigurasi setup Gemini Live.")
                        webSocket.close(1001, "setup_send_failed")
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (generationCounter.get() != myGen) return
                    handleRawPayload(text, callbacks)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (generationCounter.get() != myGen) return
                    val decoded = bytes.string(StandardCharsets.UTF_8)
                    handleRawPayload(decoded, callbacks)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (generationCounter.get() != myGen) return
                    setupReady.set(false)
                    activeWebSocket = null
                    val safeReason = GeminiLiveProtocol.redactApiKey(reason, activeApiKey)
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
                    callbacks.onFailure(safeMsg, httpCode)
                }
            },
        )
        activeWebSocket = ws
    }

    private fun handleRawPayload(rawJson: String, callbacks: GeminiLiveCallbacks) {
        val events = GeminiLiveProtocol.parseServerMessage(rawJson)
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
                is LiveServerEvent.InputTranscription -> callbacks.onInputTranscription(event.text, event.finished)
                is LiveServerEvent.OutputTranscription -> callbacks.onOutputTranscription(event.text, event.finished)
                is LiveServerEvent.ToolCall -> callbacks.onToolCalls(event.calls)
                is LiveServerEvent.ToolCallCancelled -> callbacks.onToolCallsCancelled(event.ids)
                LiveServerEvent.Interrupted -> callbacks.onInterrupted()
                LiveServerEvent.TurnComplete -> callbacks.onTurnComplete()
                is LiveServerEvent.GoAway -> callbacks.onGoAway(event.timeLeft)
                is LiveServerEvent.Error -> callbacks.onFailure(
                    GeminiLiveProtocol.redactApiKey(event.message, activeApiKey),
                )
            }
        }
    }

    open fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || pcm16kBytes.isEmpty()) return false
        val base64 = Base64.getEncoder().encodeToString(pcm16kBytes)
        return ws.send(GeminiLiveProtocol.buildRealtimeAudioJson(base64))
    }

    open fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || jpegBytes.isEmpty()) return false
        val base64 = Base64.getEncoder().encodeToString(jpegBytes)
        return ws.send(GeminiLiveProtocol.buildRealtimeImageJson(base64))
    }

    open fun sendTextMessage(text: String): Boolean {
        val ws = activeWebSocket ?: return false
        val clean = text.trim()
        if (!setupReady.get() || clean.isEmpty()) return false
        return ws.send(GeminiLiveProtocol.buildRealtimeTextJson(clean))
    }

    open fun sendToolResponse(id: String, name: String, responseObj: org.json.JSONObject): Boolean {
        val ws = activeWebSocket ?: return false
        if (!setupReady.get() || name.isBlank()) return false
        return ws.send(GeminiLiveProtocol.buildToolResponseJson(id, name, responseObj))
    }

    open fun disconnect() {
        generationCounter.incrementAndGet()
        setupReady.set(false)
        val ws = activeWebSocket
        activeWebSocket = null
        activeApiKey = ""
        if (ws != null) {
            runCatching { ws.close(1000, "client_disconnect") }
        }
    }
}
