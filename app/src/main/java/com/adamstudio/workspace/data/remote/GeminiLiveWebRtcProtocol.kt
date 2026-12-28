package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.domain.StudioFormatUtils
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Pure URL, JSON, SDP, secret-redaction, and ARGB→I420 conversion layer for
 * Google's Gemini Live Interactions WebRTC API (`/v1beta/interactions/{id}:webrtc`).
 * Kept free of Android framework dependencies so every contract rule is unit-testable.
 */
object GeminiLiveWebRtcProtocol {
    private const val INTERACTIONS_PATH = "/v1beta/interactions"
    const val EVENTS_DATA_CHANNEL_LABEL = "events"

    const val MAX_DATA_CHANNEL_JPEG_BYTES = 46 * 1024
    const val MAX_DATA_CHANNEL_BUFFERED_BYTES = 64L * 1024L

    val DEFAULT_STUN_SERVERS: List<String> = listOf(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
    )

    private fun normalizeHttpBase(geminiBaseUrl: String): String {
        val trimmed = geminiBaseUrl.trim()
        val withHttpScheme = when {
            trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
            trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
            else -> trimmed
        }
        return StudioFormatUtils.normalizeGeminiBaseUrl(withHttpScheme).trimEnd('/')
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name())

    fun buildCreateInteractionUrl(geminiBaseUrl: String): String =
        "${normalizeHttpBase(geminiBaseUrl)}$INTERACTIONS_PATH"

    fun buildMintAuthTokenUrl(geminiBaseUrl: String, interactionId: String): String {
        val cleanId = interactionId.trim()
        require(cleanId.isNotEmpty()) { "interactionId tidak boleh kosong." }
        return "${normalizeHttpBase(geminiBaseUrl)}$INTERACTIONS_PATH/${encodeSegment(cleanId)}/auth_tokens"
    }

    fun buildWebRtcOfferUrl(
        geminiBaseUrl: String,
        interactionId: String,
        authToken: String,
    ): String {
        val cleanId = interactionId.trim()
        val cleanToken = authToken.trim()
        require(cleanId.isNotEmpty()) { "interactionId tidak boleh kosong." }
        require(cleanToken.isNotEmpty()) { "authToken tidak boleh kosong." }
        return "${normalizeHttpBase(geminiBaseUrl)}$INTERACTIONS_PATH/${encodeSegment(cleanId)}:webrtc" +
            "?auth_token=${encodeSegment(cleanToken)}"
    }

    fun buildCreateInteractionPayloadJson(config: LiveSessionConfig): String {
        val modelId = LiveModelCatalog.normalizeLiveModelId(config.modelId)
        val voiceName = LiveModelCatalog.normalizeVoiceName(config.voiceName)

        val generationConfig = JSONObject()
            .put(
                "speech_config",
                JSONArray().put(JSONObject().put("voice", voiceName)),
            )

        val root = JSONObject()
            .put("model", modelId)
            .put("store", false)
            .put("generation_config", generationConfig)

        val instruction = config.systemInstruction.trim()
        if (instruction.isNotEmpty()) {
            root.put("system_instruction", instruction)
        }
        if (config.enableDeviceControl) {
            root.put("tools", GeminiLiveInteractionsProtocol.buildToolsJsonArray())
        }
        return root.toString()
    }

    fun parseInteractionId(rawJson: String): Result<String> {
        val root = runCatching { JSONObject(rawJson.trim()) }.getOrElse { err ->
            return Result.failure(IllegalStateException("Respons create interaction tidak valid: ${err.message}"))
        }
        root.optJSONObject("error")?.let { errObj ->
            val msg = errObj.optString("message").ifBlank { "Gagal membuat sesi interaction." }
            return Result.failure(IllegalStateException(msg))
        }
        val id = root.optString("id").trim()
        return if (id.isNotEmpty()) {
            Result.success(id)
        } else {
            Result.failure(IllegalStateException("Server tidak mengembalikan interaction id."))
        }
    }

    fun parseAuthToken(rawJson: String): Result<String> {
        val root = runCatching { JSONObject(rawJson.trim()) }.getOrElse { err ->
            return Result.failure(IllegalStateException("Respons auth_tokens tidak valid: ${err.message}"))
        }
        root.optJSONObject("error")?.let { errObj ->
            val msg = errObj.optString("message").ifBlank { "Gagal membuat ephemeral auth token." }
            return Result.failure(IllegalStateException(msg))
        }
        val token = root.optString("auth_token").trim()
        return if (token.isNotEmpty()) {
            Result.success(token)
        } else {
            Result.failure(IllegalStateException("Server tidak mengembalikan auth_token."))
        }
    }

    fun normalizeSdp(rawSdp: String): String {
        val trimmed = rawSdp.trim()
        if (trimmed.isEmpty()) return ""
        val unescaped = if (!trimmed.contains('\n') && trimmed.contains("\\n")) {
            trimmed
                .replace("\\r\\n", "\n")
                .replace("\\n", "\n")
                .replace("\\r", "\n")
        } else {
            trimmed
        }
        val lines = unescaped
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trimEnd() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        return lines.joinToString(separator = "\r\n", postfix = "\r\n")
    }

    fun buildOfferPayloadJson(offerSdp: String): String {
        val clean = normalizeSdp(offerSdp)
        require(clean.isNotEmpty()) { "SDP offer tidak boleh kosong." }
        return JSONObject().put("offer_sdp", clean).toString()
    }

    fun parseAnswerSdp(rawBody: String): Result<String> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalStateException("Server mengembalikan SDP answer kosong."))
        }
        if (trimmed.startsWith("v=0")) {
            return Result.success(normalizeSdp(trimmed))
        }
        val root = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            return Result.failure(IllegalStateException("Respons WebRTC SDP tidak valid: ${err.message}"))
        }
        root.optJSONObject("error")?.let { errObj ->
            val msg = errObj.optString("message").ifBlank { "Negosiasi SDP WebRTC ditolak server." }
            return Result.failure(IllegalStateException(msg))
        }
        val rawSdp = root.optString("answer_sdp")
            .ifBlank { root.optString("sdp") }
            .ifBlank { root.optJSONObject("answer")?.optString("sdp").orEmpty() }
        val normalized = normalizeSdp(rawSdp)
        return if (normalized.startsWith("v=0")) {
            Result.success(normalized)
        } else {
            Result.failure(IllegalStateException("Server tidak mengembalikan answer_sdp yang valid."))
        }
    }

    fun extractServerErrorMessage(rawBody: String, fallback: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return fallback
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return trimmed.take(240)
        return obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message").takeIf { it.isNotBlank() }
            ?: fallback
    }

    fun redactSecrets(rawText: String, apiKey: String, authToken: String = ""): String {
        var result = GeminiLiveProtocol.redactApiKey(rawText, apiKey)
        val cleanToken = authToken.trim()
        if (cleanToken.isNotEmpty()) {
            val encodedToken = encodeSegment(cleanToken)
            result = result
                .replace(cleanToken, "***")
                .replace(encodedToken, "***")
        }
        result = result.replace(Regex("([?&]auth_token=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1***")
        return result
    }

    fun shouldSendDataChannelVideo(bufferedAmountBytes: Long, jpegSizeBytes: Int): Boolean =
        bufferedAmountBytes <= MAX_DATA_CHANNEL_BUFFERED_BYTES &&
            jpegSizeBytes in 1..MAX_DATA_CHANNEL_JPEG_BYTES

    const val REMOTE_AUDIO_JITTER_MIN_DELAY_SEC = 0.18
    const val REMOTE_SPEAKING_AUDIO_LEVEL_THRESHOLD = 0.015

    fun isRemoteAudioSpeaking(audioLevel: Double?, energyDelta: Double = 0.0): Boolean =
        (audioLevel != null && audioLevel >= REMOTE_SPEAKING_AUDIO_LEVEL_THRESHOLD) ||
            energyDelta > 0.0005

    fun computePacketDelta(previousCount: Long, currentCount: Long): Int {
        if (previousCount < 0L || currentCount <= previousCount) return 0
        return (currentCount - previousCount).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun fillI420Planes(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        yPlane: ByteBuffer,
        yStride: Int,
        uPlane: ByteBuffer,
        uStride: Int,
        vPlane: ByteBuffer,
        vStride: Int,
    ) {
        require(width > 0 && height > 0) { "Dimensi frame harus positif." }
        require(argbPixels.size >= width * height) { "Buffer piksel ARGB terlalu kecil." }

        val uvHeight = (height + 1) / 2
        val uvWidth = (width + 1) / 2

        for (y in 0 until height) {
            val srcRow = y * width
            val dstYRow = y * yStride
            val isEvenRow = (y and 1) == 0

            for (x in 0 until width) {
                val pixel = argbPixels[srcRow + x]
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF

                val yVal = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yPlane.put(dstYRow + x, yVal.coerceIn(0, 255).toByte())
            }

            if (isEvenRow) {
                val uvRowIdx = y shr 1
                if (uvRowIdx < uvHeight) {
                    val dstURow = uvRowIdx * uStride
                    val dstVRow = uvRowIdx * vStride
                    var uvCol = 0
                    var x = 0
                    while (x < width && uvCol < uvWidth) {
                        val pixel = argbPixels[srcRow + x]
                        val r = (pixel ushr 16) and 0xFF
                        val g = (pixel ushr 8) and 0xFF
                        val b = pixel and 0xFF
                        val uVal = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                        val vVal = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                        uPlane.put(dstURow + uvCol, uVal.coerceIn(0, 255).toByte())
                        vPlane.put(dstVRow + uvCol, vVal.coerceIn(0, 255).toByte())
                        x += 2
                        uvCol += 1
                    }
                }
            }
        }
    }
}
