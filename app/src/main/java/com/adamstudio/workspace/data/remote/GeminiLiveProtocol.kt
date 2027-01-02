package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class LiveToolCall(
    val id: String,
    val name: String,
    val argsJson: String,
)

sealed interface LiveServerEvent {
    data object SetupComplete : LiveServerEvent
    data class AudioChunk(val base64Pcm: String, val sampleRateHz: Int) : LiveServerEvent
    data class TextPart(val text: String) : LiveServerEvent
    data class InputTranscription(val text: String, val finished: Boolean) : LiveServerEvent
    data class OutputTranscription(val text: String, val finished: Boolean) : LiveServerEvent
    data class ToolCall(val calls: List<LiveToolCall>) : LiveServerEvent
    data class ToolCallCancelled(val ids: List<String>) : LiveServerEvent
    data object Interrupted : LiveServerEvent
    data object TurnComplete : LiveServerEvent
    data class GoAway(val timeLeft: String?) : LiveServerEvent
    data class SessionResumptionUpdate(val newHandle: String?, val resumable: Boolean) : LiveServerEvent
    data class Error(
        val message: String,
        val kind: LiveFailureKind = LiveFailureKind.UNKNOWN,
    ) : LiveServerEvent
}

/**
 * Pure JSON & URL contract layer for Gemini Live API (`BidiGenerateContent` v1beta WebSocket).
 * Kept free of Android framework dependencies so every payload and server event is strictly unit-testable.
 */
object GeminiLiveProtocol {
    val INPUT_AUDIO_SAMPLE_RATE: Int get() = LiveConfigRegistry.networkConfig.inputAudioSampleRateHz
    val DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE: Int get() = LiveConfigRegistry.networkConfig.defaultOutputAudioSampleRateHz
    val DEFAULT_VAD_PREFIX_PADDING_MS: Int get() = LiveConfigRegistry.networkConfig.defaultVadPrefixPaddingMs
    val DEFAULT_VAD_SILENCE_DURATION_MS: Int get() = LiveConfigRegistry.networkConfig.defaultVadSilenceDurationMs
    private val BIDI_PATH: String get() = LiveConfigRegistry.networkConfig.bidiPath
    private val RATE_REGEX = Regex("""rate=(\d+)""", RegexOption.IGNORE_CASE)

    fun buildWebSocketUrl(geminiBaseUrl: String, apiKey: String): String {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotEmpty()) { "Gemini API Key kosong" }
        val normalizedHttp = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val wsBase = when {
            normalizedHttp.startsWith("https://", ignoreCase = true) ->
                "wss://" + normalizedHttp.substring(8)
            normalizedHttp.startsWith("http://", ignoreCase = true) ->
                "ws://" + normalizedHttp.substring(7)
            normalizedHttp.startsWith("wss://", ignoreCase = true) ||
                normalizedHttp.startsWith("ws://", ignoreCase = true) ->
                normalizedHttp
            else -> "wss://$normalizedHttp"
        }.trimEnd('/')
        val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
        return "$wsBase$BIDI_PATH?key=$encodedKey"
    }

    /**
     * Masks any `?key=...` query parameter or `x-goog-api-key` header before surfacing URLs or diagnostics to users.
     */
    fun redactApiKey(text: String, apiKey: String = ""): String {
        var out = text
            .replace(Regex("""([?&](?:key|access_token)=)[^&\s"']+""", RegexOption.IGNORE_CASE), "$1***")
            .replace(Regex("""(x-goog-api-key["']?\s*[:=]\s*["']?)[^\s"',}]+""", RegexOption.IGNORE_CASE), "$1***")
        val cleanKey = apiKey.trim()
        if (cleanKey.length >= 6) {
            out = out.replace(cleanKey, "***")
        }
        return out
    }

    /**
     * Builds the mandatory first `BidiGenerateContentSetup` frame.
     * Note: `speechConfig` MUST live inside `generationConfig` (placing it at root `setup` triggers WS 1007),
     * while `inputAudioTranscription` & `outputAudioTranscription` MUST sit directly under `setup`.
     */
    fun buildSetupJson(config: LiveSessionConfig): String {
        val modelId = LiveModelCatalog.normalizeLiveModelId(config.modelId)
        val voiceName = LiveModelCatalog.normalizeVoiceName(config.voiceName)

        val speechConfig = JSONObject().put(
            "voiceConfig",
            JSONObject().put(
                "prebuiltVoiceConfig",
                JSONObject().put("voiceName", voiceName),
            ),
        )

        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", speechConfig)

        val realtimeInputConfig = JSONObject()
            .put(
                "automaticActivityDetection",
                JSONObject()
                    .put("disabled", false)
                    .put("prefixPaddingMs", DEFAULT_VAD_PREFIX_PADDING_MS)
                    .put("silenceDurationMs", DEFAULT_VAD_SILENCE_DURATION_MS),
            )
            .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")

        val setup = JSONObject()
            .put("model", "models/$modelId")
            .put("generationConfig", generationConfig)
            .put("realtimeInputConfig", realtimeInputConfig)
            .put(
                "inputAudioTranscription",
                JSONObject().put(
                    "languageCodes",
                    JSONArray().apply {
                        LiveConfigRegistry.resolveLanguageCodes(explicitCodes = config.languageCodes).forEach { put(it) }
                    },
                ),
            )
            .put("outputAudioTranscription", JSONObject())

        val instruction = config.systemInstruction.trim()
        if (instruction.isNotEmpty()) {
            setup.put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", instruction)),
                ),
            )
        }

        if (config.enableDeviceControl) {
            setup.put("tools", buildDeviceControlToolsJson())
        }

        val resumptionObj = JSONObject()
        val handle = config.sessionResumptionHandle?.trim().orEmpty()
        if (handle.isNotEmpty()) {
            resumptionObj.put("handle", handle)
        }
        setup.put("sessionResumption", resumptionObj)

        return JSONObject().put("setup", setup).toString()
    }

    fun buildDeviceControlToolsJson(): JSONArray {
        return JSONArray().put(
            JSONObject().put("functionDeclarations", LiveToolRegistry.toFunctionDeclarationsJsonArray()),
        )
    }

    fun buildToolResponseJson(
        id: String,
        name: String,
        responseObj: JSONObject,
        scheduling: String? = null,
    ): String {
        val fnResp = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("response", responseObj)
        val cleanScheduling = scheduling?.trim()?.uppercase()
        if (cleanScheduling == "SILENT" || cleanScheduling == "WHEN_IDLE" || cleanScheduling == "INTERRUPT") {
            fnResp.put("scheduling", cleanScheduling)
        }
        return JSONObject().put(
            "toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(fnResp)),
        ).toString()
    }

    fun buildRealtimeAudioJson(base64Pcm16k: String): String {
        val chunk = JSONObject()
            .put("mimeType", "audio/pcm;rate=$INPUT_AUDIO_SAMPLE_RATE")
            .put("data", base64Pcm16k)
        return JSONObject().put(
            "realtimeInput",
            JSONObject().put("audio", chunk),
        ).toString()
    }

    fun buildRealtimeImageJson(base64Jpeg: String): String {
        val chunk = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", base64Jpeg)
        return JSONObject().put(
            "realtimeInput",
            JSONObject().put("video", chunk),
        ).toString()
    }

    fun buildRealtimeTextJson(text: String): String {
        return JSONObject().put(
            "realtimeInput",
            JSONObject().put("text", text),
        ).toString()
    }

    fun parseSampleRateFromMime(mimeType: String?): Int {
        if (mimeType.isNullOrBlank()) return DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE
        val match = RATE_REGEX.find(mimeType) ?: return DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE
        return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it in 8_000..48_000 }
            ?: DEFAULT_OUTPUT_AUDIO_SAMPLE_RATE
    }

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val root = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            return listOf(
                LiveServerEvent.Error(
                    message = "Payload Live tidak valid: ${err.message ?: "JSON error"}",
                    kind = LiveFailureKind.INVALID_PAYLOAD,
                ),
            )
        }

        val events = mutableListOf<LiveServerEvent>()

        root.optJSONObject("error")?.let { errObj ->
            val msg = errObj.optString("message").ifBlank {
                "Error Gemini Live (${errObj.optInt("code", -1)})"
            }
            events.add(LiveServerEvent.Error(msg))
        }

        if (root.has("setupComplete")) {
            events.add(LiveServerEvent.SetupComplete)
        }

        root.optJSONObject("goAway")?.let { goAwayObj ->
            val timeLeft = goAwayObj.optString("timeLeft").takeIf { it.isNotBlank() }
            events.add(LiveServerEvent.GoAway(timeLeft))
        }

        root.optJSONObject("sessionResumptionUpdate")?.let { srObj ->
            val newHandle = srObj.optString("newHandle").takeIf { it.isNotBlank() }
            val resumable = srObj.optBoolean("resumable", false)
            events.add(LiveServerEvent.SessionResumptionUpdate(newHandle = newHandle, resumable = resumable))
        }

        root.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted", false)) {
                events.add(LiveServerEvent.Interrupted)
            }

            sc.optJSONObject("inputTranscription")?.let { trans ->
                val text = trans.optString("text")
                val finished = trans.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events.add(LiveServerEvent.InputTranscription(text, finished))
                }
            }

            sc.optJSONObject("outputTranscription")?.let { trans ->
                val text = trans.optString("text")
                val finished = trans.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events.add(LiveServerEvent.OutputTranscription(text, finished))
                }
            }

            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                    if (inlineData != null) {
                        val mime = inlineData.optString("mimeType").ifBlank {
                            inlineData.optString("mime_type")
                        }
                        val data = inlineData.optString("data")
                        if (mime.startsWith("audio/", ignoreCase = true) && data.isNotEmpty()) {
                            events.add(
                                LiveServerEvent.AudioChunk(
                                    base64Pcm = data,
                                    sampleRateHz = parseSampleRateFromMime(mime),
                                ),
                            )
                        }
                    } else if (part.has("text")) {
                        val text = part.optString("text")
                        if (text.isNotEmpty() && !part.optBoolean("thought", false)) {
                            events.add(LiveServerEvent.TextPart(text))
                        }
                    }
                }
            }

            if (sc.optBoolean("turnComplete", false)) {
                events.add(LiveServerEvent.TurnComplete)
            }
        }

        root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { arr ->
            val calls = mutableListOf<LiveToolCall>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val name = obj.optString("name")
                if (name.isNotBlank()) {
                    val argsStr = obj.optJSONObject("args")?.toString() ?: "{}"
                    calls.add(LiveToolCall(id = id, name = name, argsJson = argsStr))
                }
            }
            if (calls.isNotEmpty()) {
                events.add(LiveServerEvent.ToolCall(calls))
            }
        }

        root.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { idsArr ->
            val ids = mutableListOf<String>()
            for (i in 0 until idsArr.length()) {
                val id = idsArr.optString(i)
                if (id.isNotBlank()) ids.add(id)
            }
            if (ids.isNotEmpty()) {
                events.add(LiveServerEvent.ToolCallCancelled(ids))
            }
        }

        return events
    }
}
