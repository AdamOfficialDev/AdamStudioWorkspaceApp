package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveSessionConfig
import org.json.JSONObject

/**
 * Shared contract across Gemini Live transports ([GeminiLiveClient] WebSocket and [GeminiLiveWebRtcClient] WebRTC).
 */
interface LiveSessionTransport {
    val isConnected: Boolean
    val supportsTextInput: Boolean
    val ownsAudioPipeline: Boolean get() = false
    val supportsRawVideoTrack: Boolean get() = false

    fun connect(
        geminiBaseUrl: String,
        apiKey: String,
        config: LiveSessionConfig,
        callbacks: GeminiLiveCallbacks,
    )

    fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean
    fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean
    fun sendScreenFrameArgb(argbPixels: IntArray, width: Int, height: Int, timestampNs: Long): Boolean = false
    fun sendTextMessage(text: String): Boolean
    fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean
    fun setMicMuted(muted: Boolean) {}
    fun setOutputAudioMuted(muted: Boolean) {}
    fun setVideoTrackEnabled(enabled: Boolean) {}
    fun currentRouteLabel(): String = "Speaker"
    fun disconnect()
}
