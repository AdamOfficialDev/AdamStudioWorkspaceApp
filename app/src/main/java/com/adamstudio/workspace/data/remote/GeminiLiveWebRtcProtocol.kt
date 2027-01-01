package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveIceServerSpec
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveProtocolMode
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
    private val INTERACTIONS_PATH: String get() = LiveConfigRegistry.networkConfig.interactionsPath
    val EVENTS_DATA_CHANNEL_LABEL: String get() = LiveConfigRegistry.networkConfig.eventsDataChannelLabel

    val MAX_DATA_CHANNEL_JPEG_BYTES: Int get() = LiveConfigRegistry.networkConfig.maxDataChannelJpegBytes
    val MAX_DATA_CHANNEL_BUFFERED_BYTES: Long get() = LiveConfigRegistry.networkConfig.maxDataChannelBufferedBytes

    val DEFAULT_ICE_SERVERS: List<LiveIceServerSpec>
        get() = LiveConfigRegistry.networkConfig.iceServers

    val DEFAULT_STUN_SERVERS: List<String>
        get() = DEFAULT_ICE_SERVERS.flatMap { it.urls }.filter { it.isNotBlank() }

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
        if (LiveModelCatalog.protocolForModel(modelId) == LiveProtocolMode.LIVE_INTERACTIONS) {
            generationConfig.put("thinking_level", config.duplexThinkingLevel.apiValue)
        }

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

    val REMOTE_AUDIO_JITTER_MIN_DELAY_SEC: Double get() = LiveConfigRegistry.networkConfig.remoteAudioJitterMinDelaySec
    val REMOTE_SPEAKING_AUDIO_LEVEL_THRESHOLD: Double get() = LiveConfigRegistry.networkConfig.remoteSpeakingAudioLevelThreshold
    val PLAYOUT_DELAY_URI: String get() = LiveConfigRegistry.networkConfig.playoutDelayUri
    val DEFAULT_PLAYOUT_DELAY_MIN_MS: Int get() = LiveConfigRegistry.networkConfig.defaultPlayoutDelayMinMs
    val DEFAULT_PLAYOUT_DELAY_MAX_MS: Int get() = LiveConfigRegistry.networkConfig.defaultPlayoutDelayMaxMs
    val SPEECH_ONSET_VIDEO_THROTTLE_MS: Long get() = LiveConfigRegistry.networkConfig.speechOnsetVideoThrottleMs

    fun isRemoteAudioSpeaking(audioLevel: Double?, energyDelta: Double = 0.0): Boolean =
        (audioLevel != null && audioLevel >= REMOTE_SPEAKING_AUDIO_LEVEL_THRESHOLD) ||
            energyDelta > 0.0005

    fun computePacketDelta(previousCount: Long, currentCount: Long): Int {
        if (previousCount < 0L || currentCount <= previousCount) return 0
        return (currentCount - previousCount).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun computeLongDelta(previousCount: Long, currentCount: Long): Long {
        if (previousCount < 0L || currentCount <= previousCount) return 0L
        return currentCount - previousCount
    }

    fun computeActiveConcealedDelta(
        previousTotalConcealed: Long,
        currentTotalConcealed: Long,
        previousSilentConcealed: Long,
        currentSilentConcealed: Long,
        hasSilentField: Boolean,
    ): Long {
        val totalDelta = computeLongDelta(previousTotalConcealed, currentTotalConcealed)
        if (!hasSilentField || totalDelta == 0L) return totalDelta
        val silentDelta = computeLongDelta(previousSilentConcealed, currentSilentConcealed)
        return (totalDelta - silentDelta).coerceAtLeast(0L)
    }

    data class VideoRtpBudget(
        val maxBitrateBps: Int,
        val maxFramerate: Int,
    )

    /**
     * Caps WebRTC screen-share video bandwidth and framerate strictly below voice priority so
     * bursty screen keyframes cannot crowd out audio RTP packets on Wi-Fi or degraded UDP links.
     * Never switches transport mode.
     */
    fun computeVideoRtpBudget(
        fps: Int,
        maxEdgePx: Int,
        quality: LiveNetworkQuality = LiveNetworkQuality.GOOD,
    ): VideoRtpBudget {
        val ladder = LiveConfigRegistry.networkConfig.videoRtpLadder
        val clampedFps = fps.coerceIn(1, LiveModelCatalog.MAX_FPS)
        val tierBaseBps = when {
            maxEdgePx <= ladder.smallEdgeThresholdPx -> ladder.smallBaseBps
            maxEdgePx <= ladder.mediumEdgeThresholdPx -> ladder.mediumBaseBps
            else -> ladder.largeBaseBps
        }
        val tierStepBps = when {
            maxEdgePx <= ladder.smallEdgeThresholdPx -> ladder.smallStepBps
            maxEdgePx <= ladder.mediumEdgeThresholdPx -> ladder.mediumStepBps
            else -> ladder.largeStepBps
        }
        val maxHighFpsExtraBps = when {
            maxEdgePx <= ladder.smallEdgeThresholdPx -> ladder.smallHighFpsExtraBps
            maxEdgePx <= ladder.mediumEdgeThresholdPx -> ladder.mediumHighFpsExtraBps
            else -> ladder.largeHighFpsExtraBps
        }
        fun baseBpsForFps(targetFps: Int): Int {
            val safe = targetFps.coerceIn(1, LiveModelCatalog.MAX_FPS)
            return if (safe <= 5) {
                tierBaseBps + (safe - 1) * tierStepBps
            } else {
                val fps5Bps = tierBaseBps + 4 * tierStepBps
                val extraRatio = ((safe - 5).toDouble() / 25.0).coerceIn(0.0, 1.0)
                fps5Bps + (maxHighFpsExtraBps * kotlin.math.sqrt(extraRatio)).toInt()
            }
        }
        return when (quality) {
            LiveNetworkQuality.POOR -> {
                val cappedFps = clampedFps.coerceAtMost(ladder.poorMaxFps)
                val cappedBaseBps = baseBpsForFps(cappedFps)
                VideoRtpBudget(
                    maxBitrateBps = (cappedBaseBps * ladder.poorMultiplier).toInt().coerceAtLeast(ladder.poorMinBps),
                    maxFramerate = cappedFps,
                )
            }
            LiveNetworkQuality.DEGRADED -> {
                val cappedFps = clampedFps.coerceAtMost(ladder.degradedMaxFps)
                val cappedBaseBps = baseBpsForFps(cappedFps)
                VideoRtpBudget(
                    maxBitrateBps = (cappedBaseBps * ladder.degradedMultiplier).toInt().coerceAtLeast(ladder.degradedMinBps),
                    maxFramerate = cappedFps,
                )
            }
            LiveNetworkQuality.UNKNOWN,
            LiveNetworkQuality.GOOD,
            -> VideoRtpBudget(
                maxBitrateBps = baseBpsForFps(clampedFps),
                maxFramerate = clampedFps,
            )
        }
    }

    fun classifyNetworkQuality(
        packetsLostDelta: Int,
        packetsRecvDelta: Int,
        jitterMs: Int,
        concealedSamplesDelta: Long = 0L,
        acceleratedSamplesDelta: Long = 0L,
    ): LiveNetworkQuality {
        val thresholds = LiveConfigRegistry.networkConfig.networkQualityThresholds
        val safeRecv = packetsRecvDelta.coerceAtLeast(0)
        val safeLost = packetsLostDelta.coerceAtLeast(0)
        val total = safeRecv + safeLost
        if (total == 0 && jitterMs <= 0 && concealedSamplesDelta <= 0L && acceleratedSamplesDelta <= 0L) {
            return LiveNetworkQuality.UNKNOWN
        }
        val lossRatio = if (total > 0) safeLost.toDouble() / total.toDouble() else 0.0
        return when {
            lossRatio >= thresholds.poorLossRatio ||
                jitterMs >= thresholds.poorJitterMs ||
                concealedSamplesDelta >= thresholds.poorConcealedSamples ||
                acceleratedSamplesDelta >= thresholds.poorAcceleratedSamples ->
                LiveNetworkQuality.POOR
            lossRatio >= thresholds.degradedLossRatio ||
                jitterMs >= thresholds.degradedJitterMs ||
                concealedSamplesDelta >= thresholds.degradedConcealedSamples ||
                acceleratedSamplesDelta >= thresholds.degradedAcceleratedSamples ->
                LiveNetworkQuality.DEGRADED
            else -> LiveNetworkQuality.GOOD
        }
    }

    fun shouldThrottleVideoForSpeechOnset(
        lastSpeechOnsetMs: Long,
        nowMs: Long,
        windowMs: Long = SPEECH_ONSET_VIDEO_THROTTLE_MS,
    ): Boolean {
        if (lastSpeechOnsetMs <= 0L || nowMs < lastSpeechOnsetMs || windowMs <= 0L) return false
        return (nowMs - lastSpeechOnsetMs) < windowMs
    }

    /**
     * Tunes ONLY the `m=audio` section of an SDP offer to prevent clipped opening syllables:
     * - Disables Opus DTX (`usedtx=0`), enables in-band FEC (`useinbandfec=1`), sets `minptime=10`.
     * - Negotiates the WebRTC `playout-delay` RTP header extension with a safe jitter floor
     *   (default 180ms–600ms) so initial talkspurt packets aren't discarded/accelerated by NetEq.
     */
    fun tuneAudioSdp(
        rawSdp: String,
        antiClipEnabled: Boolean = true,
        minPlayoutDelayMs: Int = DEFAULT_PLAYOUT_DELAY_MIN_MS,
        maxPlayoutDelayMs: Int = DEFAULT_PLAYOUT_DELAY_MAX_MS,
    ): String {
        val normalized = normalizeSdp(rawSdp)
        if (!normalized.startsWith("v=0") || !antiClipEnabled) return normalized

        val lines = normalized.trimEnd('\r', '\n').split("\r\n").toMutableList()
        val audioStart = lines.indexOfFirst { it.startsWith("m=audio ") }
        if (audioStart < 0) return normalized
        val audioEndExclusive = ((audioStart + 1) until lines.size)
            .firstOrNull { lines[it].startsWith("m=") }
            ?: lines.size

        val audioLines = lines.subList(audioStart, audioEndExclusive).toMutableList()

        // 1. Find Opus payload type(s) strictly inside m=audio.
        val opusRtpmapRegex = Regex("^a=rtpmap:(\\d+)\\s+opus/\\d+", RegexOption.IGNORE_CASE)
        val opusPayloadTypes = audioLines.mapNotNull { line ->
            opusRtpmapRegex.find(line)?.groupValues?.getOrNull(1)
        }.distinct()

        val desiredOpusParams = linkedMapOf(
            "minptime" to "10",
            "usedtx" to "0",
            "useinbandfec" to "1",
        )
        for (pt in opusPayloadTypes) {
            val fmtpPrefix = "a=fmtp:$pt "
            val fmtpIdx = audioLines.indexOfFirst { it.startsWith(fmtpPrefix) }
            if (fmtpIdx >= 0) {
                val existingParamsRaw = audioLines[fmtpIdx].removePrefix(fmtpPrefix).trim()
                val merged = mergeSdpFmtpParams(existingParamsRaw, desiredOpusParams)
                audioLines[fmtpIdx] = "$fmtpPrefix$merged"
            } else {
                val rtpmapIdx = audioLines.indexOfFirst { it.startsWith("a=rtpmap:$pt ") }
                val insertAt = if (rtpmapIdx >= 0) rtpmapIdx + 1 else audioLines.size
                val merged = desiredOpusParams.entries.joinToString(";") { "${it.key}=${it.value}" }
                audioLines.add(insertAt, "$fmtpPrefix$merged")
            }
        }

        // 2. Ensure playout-delay RTP header extension + safe floor/ceiling.
        val safeMin = minPlayoutDelayMs.coerceIn(0, 1000)
        val safeMax = maxPlayoutDelayMs.coerceIn(safeMin, 3000)
        val extmapRegex = Regex("^a=extmap:(\\d+)(?:/\\S+)?\\s+(\\S+)")
        val hasPlayoutExt = audioLines.any { line ->
            extmapRegex.find(line)?.groupValues?.getOrNull(2).equals(PLAYOUT_DELAY_URI, ignoreCase = true)
        }
        if (!hasPlayoutExt) {
            val usedIds = lines.mapNotNull { line ->
                extmapRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
            }.toSet()
            val freeId = (1..14).firstOrNull { it !in usedIds }
            if (freeId != null) {
                val lastExtIdx = audioLines.indexOfLast { it.startsWith("a=extmap:") }
                val insertIdx = if (lastExtIdx >= 0) lastExtIdx + 1 else 1
                audioLines.add(insertIdx, "a=extmap:$freeId $PLAYOUT_DELAY_URI")
            }
        }
        val playoutLine = "a=playout-delay:min=$safeMin,max=$safeMax"
        val existingPlayoutIdx = audioLines.indexOfFirst {
            it.startsWith("a=playout-delay:", ignoreCase = true)
        }
        if (existingPlayoutIdx >= 0) {
            audioLines[existingPlayoutIdx] = playoutLine
        } else {
            audioLines.add(playoutLine)
        }

        val resultLines = ArrayList<String>(lines.size + 4)
        resultLines.addAll(lines.subList(0, audioStart))
        resultLines.addAll(audioLines)
        resultLines.addAll(lines.subList(audioEndExclusive, lines.size))
        return resultLines.joinToString(separator = "\r\n", postfix = "\r\n")
    }

    /**
     * Tunes the server's SDP answer strictly inside `m=audio` (`a=fmtp` for Opus) without injecting
     * non-standard SDP lines or modifying `extmap`, ensuring Android's local Opus encoder disables
     * DTX (`usedtx=0`) and enables FEC (`useinbandfec=1`) even if the server omits them.
     */
    fun tuneRemoteAudioAnswerSdp(
        rawSdp: String,
        antiClipEnabled: Boolean = true,
    ): String {
        val normalized = normalizeSdp(rawSdp)
        if (!normalized.startsWith("v=0") || !antiClipEnabled) return normalized

        val lines = normalized.trimEnd('\r', '\n').split("\r\n").toMutableList()
        val audioStart = lines.indexOfFirst { it.startsWith("m=audio ") }
        if (audioStart < 0) return normalized
        val audioEndExclusive = ((audioStart + 1) until lines.size)
            .firstOrNull { lines[it].startsWith("m=") }
            ?: lines.size

        val audioLines = lines.subList(audioStart, audioEndExclusive).toMutableList()
        val opusRtpmapRegex = Regex("^a=rtpmap:(\\d+)\\s+opus/\\d+", RegexOption.IGNORE_CASE)
        val opusPayloadTypes = audioLines.mapNotNull { line ->
            opusRtpmapRegex.find(line)?.groupValues?.getOrNull(1)
        }.distinct()
        if (opusPayloadTypes.isEmpty()) return normalized

        val desiredOpusParams = linkedMapOf(
            "minptime" to "10",
            "usedtx" to "0",
            "useinbandfec" to "1",
        )
        for (pt in opusPayloadTypes) {
            val fmtpPrefix = "a=fmtp:$pt "
            val fmtpIdx = audioLines.indexOfFirst { it.startsWith(fmtpPrefix) }
            if (fmtpIdx >= 0) {
                val existingParamsRaw = audioLines[fmtpIdx].removePrefix(fmtpPrefix).trim()
                val merged = mergeSdpFmtpParams(existingParamsRaw, desiredOpusParams)
                audioLines[fmtpIdx] = "$fmtpPrefix$merged"
            } else {
                val rtpmapIdx = audioLines.indexOfFirst { it.startsWith("a=rtpmap:$pt ") }
                val insertAt = if (rtpmapIdx >= 0) rtpmapIdx + 1 else audioLines.size
                val merged = desiredOpusParams.entries.joinToString(";") { "${it.key}=${it.value}" }
                audioLines.add(insertAt, "$fmtpPrefix$merged")
            }
        }

        val resultLines = ArrayList<String>(lines.size + opusPayloadTypes.size)
        resultLines.addAll(lines.subList(0, audioStart))
        resultLines.addAll(audioLines)
        resultLines.addAll(lines.subList(audioEndExclusive, lines.size))
        return resultLines.joinToString(separator = "\r\n", postfix = "\r\n")
    }

    private fun mergeSdpFmtpParams(
        existingRaw: String,
        overrides: Map<String, String>,
    ): String {
        val params = LinkedHashMap<String, String>()
        if (existingRaw.isNotBlank()) {
            for (entry in existingRaw.split(';')) {
                val clean = entry.trim()
                if (clean.isEmpty()) continue
                val eq = clean.indexOf('=')
                if (eq > 0) {
                    val key = clean.substring(0, eq).trim().lowercase()
                    val value = clean.substring(eq + 1).trim()
                    params[key] = value
                } else {
                    params[clean.lowercase()] = ""
                }
            }
        }
        for ((k, v) in overrides) {
            params[k.lowercase()] = v
        }
        return params.entries.joinToString(";") { (k, v) ->
            if (v.isEmpty()) k else "$k=$v"
        }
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
