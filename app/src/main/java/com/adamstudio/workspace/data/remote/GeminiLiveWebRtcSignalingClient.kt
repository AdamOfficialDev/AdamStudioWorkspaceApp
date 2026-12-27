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
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey.trim())
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        executePost(request, apiKey, authToken = "") { body ->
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
            .post("{}".toRequestBody(jsonMediaType))
            .build()

        executePost(request, apiKey, authToken = "") { body ->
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
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        executePost(request, apiKey, authToken) { body ->
            GeminiLiveWebRtcProtocol.parseAnswerSdp(body)
        }
    }

    private fun executePost(
        request: Request,
        apiKey: String,
        authToken: String,
        parser: (String) -> Result<String>,
    ): Result<String> {
        return try {
            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val rawMsg = GeminiLiveWebRtcProtocol.extractServerErrorMessage(
                        rawBody,
                        "HTTP ${response.code} ${response.message}".trim(),
                    )
                    val safeMsg = GeminiLiveWebRtcProtocol.redactSecrets(rawMsg, apiKey, authToken)
                    return Result.failure(WebRtcSignalingError(safeMsg, response.code))
                }
                parser(rawBody).fold(
                    onSuccess = { Result.success(it) },
                    onFailure = { err ->
                        val safe = GeminiLiveWebRtcProtocol.redactSecrets(
                            err.message ?: "Respons signaling WebRTC tidak valid.",
                            apiKey,
                            authToken,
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
            Result.failure(WebRtcSignalingError(safe, statusCode = null))
        }
    }
}
