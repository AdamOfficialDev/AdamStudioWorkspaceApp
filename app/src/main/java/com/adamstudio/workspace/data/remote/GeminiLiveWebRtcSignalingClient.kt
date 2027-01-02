package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveSessionConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class WebRtcSignalingError(
    override val message: String,
    val statusCode: Int? = null,
) : Exception(message)

/**
 * HTTP signaling client for Gemini Live Interactions WebRTC handshake:
 * 1. `POST /v1beta/interactions` (`store: false`) -> `interactionId`
 * 2. `POST /v1beta/interactions/{id}/auth_tokens` -> ephemeral `auth_token`
 * 3. `POST /v1beta/interactions/{id}:webrtc?auth_token=...` with `{ "offer_sdp": ... }` -> `answer_sdp`
 */
open class GeminiLiveWebRtcSignalingClient(
    private val okHttpClient: OkHttpClient,
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    open suspend fun createInteraction(
        geminiBaseUrl: String,
        apiKey: String,
        config: LiveSessionConfig,
    ): Result<String> = withContext(Dispatchers.IO) {
        val url = runCatching { GeminiLiveWebRtcProtocol.buildCreateInteractionUrl(geminiBaseUrl) }
            .getOrElse { return@withContext Result.failure(WebRtcSignalingError("URL API Gemini tidak valid.")) }
        val payload = GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(config)
        val payloadObj = runCatching { org.json.JSONObject(payload) }.getOrNull()
        val toolCount = payloadObj?.optJSONArray("tools")?.length() ?: 0
        val thinkingLevel = payloadObj?.optJSONObject("generation_config")?.optString("thinking_level").orEmpty()
        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
            event = "webrtc_create_config",
            message = "Membuat interaction WebRTC model=${config.modelId} tools=$toolCount deviceControl=${config.enableDeviceControl}",
            details = mapOf(
                "model" to config.modelId,
                "voice" to config.voiceName,
                "toolCount" to toolCount.toString(),
                "thinkingLevel" to thinkingLevel,
                "enableDeviceControl" to config.enableDeviceControl.toString(),
                "instructionChars" to config.systemInstruction.length.toString(),
            ),
        )
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey.trim())
            .tag(com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag::class.java, com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        executePost("create_interaction", request, apiKey, authToken = "") { body ->
            GeminiLiveWebRtcProtocol.parseInteractionId(body)
        }
    }

    open suspend fun mintAuthToken(
        geminiBaseUrl: String,
        apiKey: String,
        interactionId: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val url = runCatching { GeminiLiveWebRtcProtocol.buildMintAuthTokenUrl(geminiBaseUrl, interactionId) }
            .getOrElse { return@withContext Result.failure(WebRtcSignalingError(it.message ?: "URL auth_tokens tidak valid.")) }
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey.trim())
            .tag(com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag::class.java, com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag)
            .post("{}".toRequestBody(jsonMediaType))
            .build()

        executePost("mint_auth_token", request, apiKey, authToken = "") { body ->
            GeminiLiveWebRtcProtocol.parseAuthToken(body)
        }
    }

    open suspend fun exchangeSdpOffer(
        geminiBaseUrl: String,
        apiKey: String,
        interactionId: String,
        authToken: String,
        offerSdp: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val url = runCatching {
            GeminiLiveWebRtcProtocol.buildWebRtcOfferUrl(geminiBaseUrl, interactionId, authToken)
        }.getOrElse {
            return@withContext Result.failure(WebRtcSignalingError(it.message ?: "URL WebRTC tidak valid."))
        }
        val payload = runCatching { GeminiLiveWebRtcProtocol.buildOfferPayloadJson(offerSdp) }
            .getOrElse { return@withContext Result.failure(WebRtcSignalingError(it.message ?: "SDP offer kosong.")) }

        val request = Request.Builder()
            .url(url)
            .tag(com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag::class.java, com.adamstudio.workspace.data.local.UniversalTracker.SkipHttpErrorLogTag)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        executePost("exchange_sdp_offer", request, apiKey, authToken) { body ->
            GeminiLiveWebRtcProtocol.parseAnswerSdp(body)
        }
    }

    private fun executePost(
        stepName: String,
        request: Request,
        apiKey: String,
        authToken: String,
        parser: (String) -> Result<String>,
    ): Result<String> {
        val startMs = System.currentTimeMillis()
        return try {
            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                if (!response.isSuccessful) {
                    val rawMsg = GeminiLiveWebRtcProtocol.extractServerErrorMessage(
                        rawBody,
                        "HTTP ${response.code} ${response.message}".trim(),
                    )
                    val safeMsg = GeminiLiveWebRtcProtocol.redactSecrets(rawMsg, apiKey, authToken)
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                        event = "webrtc_${stepName}_fail",
                        message = "Signaling $stepName gagal (HTTP ${response.code}): $safeMsg",
                        durationMs = elapsed,
                        httpStatus = response.code,
                    )
                    return Result.failure(WebRtcSignalingError(safeMsg, response.code))
                }
                parser(rawBody).fold(
                    onSuccess = {
                        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
                            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                            event = "webrtc_${stepName}_ok",
                            message = "Signaling $stepName berhasil (${elapsed}ms).",
                            durationMs = elapsed,
                            httpStatus = response.code,
                        )
                        Result.success(it)
                    },
                    onFailure = { err ->
                        val safe = GeminiLiveWebRtcProtocol.redactSecrets(
                            err.message ?: "Respons signaling WebRTC tidak valid.",
                            apiKey,
                            authToken,
                        )
                        com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                            feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                            event = "webrtc_${stepName}_parse_fail",
                            message = "Parsing $stepName gagal: $safe",
                            durationMs = elapsed,
                            httpStatus = response.code,
                        )
                        Result.failure(WebRtcSignalingError(safe, response.code))
                    },
                )
            }
        } catch (err: Exception) {
            val safe = GeminiLiveWebRtcProtocol.redactSecrets(
                err.message ?: "Gagal menghubungi endpoint WebRTC Gemini Live.",
                apiKey,
                authToken,
            )
            com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                feature = com.adamstudio.workspace.data.model.TrackerFeature.LIVE,
                event = "webrtc_${stepName}_exception",
                message = "Exception $stepName: $safe",
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                throwable = err,
            )
            Result.failure(WebRtcSignalingError(safe, statusCode = null))
        }
    }
}
