package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Pure JSON & URL contract layer for Gemini Live Interactions API (`v1beta/interactions/live`),
 * required by `gemini-live-duplex-1` (which rejects `BidiGenerateContent`).
 * Kept free of Android framework dependencies so every payload and event is strictly unit-testable.
 */
object GeminiLiveInteractionsProtocol {
    private const val INTERACTIONS_LIVE_PATH = "/v1beta/interactions/live"
    const val INPUT_AUDIO_MIME = "audio/pcm;rate=${GeminiLiveProtocol.INPUT_AUDIO_SAMPLE_RATE}"

    fun buildWebSocketUrl(geminiBaseUrl: String): String {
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
        return "$wsBase$INTERACTIONS_LIVE_PATH"
    }

    fun buildInteractionCreateJson(config: LiveSessionConfig): String {
        val modelId = LiveModelCatalog.normalizeLiveModelId(config.modelId)
        val voiceName = LiveModelCatalog.normalizeVoiceName(config.voiceName)

        val generationConfig = JSONObject()
            .put(
                "speech_config",
                JSONArray().put(
                    JSONObject().put("voice", voiceName),
                ),
            )
            .put(
                "audio_config",
                JSONObject().put("input_stream", INPUT_AUDIO_MIME),
            )

        val root = JSONObject()
            .put("event_type", "interaction.create")
            .put("model", modelId)
            .put("store", false)
            .put("generation_config", generationConfig)

        val instruction = config.systemInstruction.trim()
        if (instruction.isNotEmpty()) {
            root.put("system_instruction", instruction)
        }

        if (config.enableDeviceControl) {
            root.put("tools", buildToolsJsonArray())
        }

        return root.toString()
    }

    fun buildToolsJsonArray(): JSONArray {
        val arr = JSONArray()
        for (descriptor in LiveToolRegistry.DESCRIPTORS) {
            val props = JSONObject()
            val requiredArr = JSONArray()
            for (param in descriptor.params) {
                props.put(
                    param.name,
                    JSONObject()
                        .put("type", param.type.lowercase(Locale.ROOT))
                        .put("description", param.description),
                )
                if (param.required) requiredArr.put(param.name)
            }
            val parametersObj = JSONObject()
                .put("type", "object")
                .put("properties", props)
            if (requiredArr.length() > 0) {
                parametersObj.put("required", requiredArr)
            }
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put("name", descriptor.name)
                    .put("description", descriptor.description)
                    .put("parameters", parametersObj),
            )
        }
        return arr
    }

    fun buildAudioAppendJson(base64Pcm16k: String): String {
        return JSONObject()
            .put("event_type", "input.audio.append")
            .put("data", base64Pcm16k)
            .toString()
    }

    fun buildVideoAppendJson(base64Jpeg: String): String {
        return JSONObject()
            .put("event_type", "input.video.append")
            .put("mime_type", "image/jpeg")
            .put("data", base64Jpeg)
            .toString()
    }

    fun buildFunctionResultJson(callId: String, name: String, responseObj: JSONObject): String {
        return JSONObject()
            .put("event_type", "function_result")
            .put("call_id", callId)
            .put("name", name)
            .put("is_error", !responseObj.optBoolean("ok", true))
            .put("result", responseObj)
            .toString()
    }

    fun buildInteractionCompleteJson(): String {
        return JSONObject()
            .put("event_type", "interaction.complete")
            .toString()
    }

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val root = runCatching { JSONObject(trimmed) }.getOrElse { err ->
            return listOf(LiveServerEvent.Error("Payload Interactions Live tidak valid: ${err.message ?: "JSON error"}"))
        }

        val eventType = root.optString("event_type").trim()
        val events = mutableListOf<LiveServerEvent>()

        when (eventType) {
            "interaction.created" -> events.add(LiveServerEvent.SetupComplete)

            "output.audio.append" -> {
                val data = root.optString("data")
                    .ifBlank { root.optJSONObject("delta")?.optString("data").orEmpty() }
                val mime = root.optString("mime_type")
                    .ifBlank { root.optString("mimeType") }
                    .ifBlank { root.optJSONObject("delta")?.optString("mime_type").orEmpty() }
                if (data.isNotEmpty()) {
                    events.add(
                        LiveServerEvent.AudioChunk(
                            base64Pcm = data,
                            sampleRateHz = GeminiLiveProtocol.parseSampleRateFromMime(mime),
                        ),
                    )
                }
            }

            "input.transcript.delta", "input.transcript.stop" -> {
                val text = extractTranscriptText(root)
                val finished = eventType.endsWith(".stop") || root.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events.add(LiveServerEvent.InputTranscription(text, finished))
                }
            }

            "output.transcript.delta", "output.transcript.stop" -> {
                val text = extractTranscriptText(root)
                val finished = eventType.endsWith(".stop") || root.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    events.add(LiveServerEvent.OutputTranscription(text, finished))
                }
            }

            "output.interrupted" -> events.add(LiveServerEvent.Interrupted)

            "output.stop", "turn.completed" -> events.add(LiveServerEvent.TurnComplete)

            "function_call" -> {
                parseFunctionCallObject(root)?.let { events.add(LiveServerEvent.ToolCall(listOf(it))) }
            }

            "step.start", "step.delta" -> {
                parseWrappedStepPayload(root, events)
            }

            "interaction.requires_reconnection" -> {
                val timeLeft = root.optString("time_left")
                    .ifBlank { root.optString("timeLeft") }
                    .takeIf { it.isNotBlank() }
                events.add(LiveServerEvent.GoAway(timeLeft))
            }

            "error" -> {
                val errObj = root.optJSONObject("error")
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: root.optString("message").takeIf { it.isNotBlank() }
                    ?: "Error Gemini Live Interactions (${errObj?.optInt("code", -1) ?: -1})"
                events.add(LiveServerEvent.Error(msg))
            }

            "interaction.completed" -> {
                // Lifecycle end acknowledgement; socket close handles teardown.
            }

            else -> {
                // Defensively parse raw error objects even if event_type is omitted.
                root.optJSONObject("error")?.let { errObj ->
                    val msg = errObj.optString("message").ifBlank {
                        "Error Gemini Live Interactions (${errObj.optInt("code", -1)})"
                    }
                    events.add(LiveServerEvent.Error(msg))
                }
            }
        }

        return events
    }

    private fun parseWrappedStepPayload(root: JSONObject, out: MutableList<LiveServerEvent>) {
        val candidate = root.optJSONObject("delta")
            ?: root.optJSONObject("step")
            ?: return
        when (candidate.optString("type").trim().lowercase(Locale.ROOT)) {
            "function_call" -> parseFunctionCallObject(candidate)?.let {
                out.add(LiveServerEvent.ToolCall(listOf(it)))
            }
            "audio", "output_audio" -> {
                val data = candidate.optString("data")
                val mime = candidate.optString("mime_type").ifBlank { candidate.optString("mimeType") }
                if (data.isNotEmpty()) {
                    out.add(
                        LiveServerEvent.AudioChunk(
                            base64Pcm = data,
                            sampleRateHz = GeminiLiveProtocol.parseSampleRateFromMime(mime),
                        ),
                    )
                }
            }
            "transcript", "output_transcript" -> {
                val text = extractTranscriptText(candidate)
                val finished = candidate.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    out.add(LiveServerEvent.OutputTranscription(text, finished))
                }
            }
            "input_transcript" -> {
                val text = extractTranscriptText(candidate)
                val finished = candidate.optBoolean("finished", false)
                if (text.isNotEmpty() || finished) {
                    out.add(LiveServerEvent.InputTranscription(text, finished))
                }
            }
            "text" -> {
                val text = candidate.optString("text")
                if (text.isNotEmpty()) {
                    out.add(LiveServerEvent.TextPart(text))
                }
            }
        }
    }

    private fun extractTranscriptText(obj: JSONObject): String {
        val direct = obj.optString("text")
        if (direct.isNotEmpty()) return direct
        val deltaStr = obj.opt("delta")
        if (deltaStr is String && deltaStr.isNotEmpty()) return deltaStr
        if (deltaStr is JSONObject) {
            val nested = deltaStr.optString("text")
            if (nested.isNotEmpty()) return nested
        }
        return obj.optString("transcript")
    }

    private fun parseFunctionCallObject(obj: JSONObject): LiveToolCall? {
        val name = obj.optString("name").trim()
        if (name.isEmpty()) return null
        val id = obj.optString("call_id").ifBlank { obj.optString("id") }
        val argsRaw = when {
            obj.has("arguments") -> normalizeArgsToJsonString(obj.opt("arguments"))
            obj.has("args") -> normalizeArgsToJsonString(obj.opt("args"))
            else -> "{}"
        }
        return LiveToolCall(id = id, name = name, argsJson = argsRaw)
    }

    private fun normalizeArgsToJsonString(value: Any?): String = when (value) {
        is JSONObject -> value.toString()
        is String -> value.trim().ifBlank { "{}" }
        else -> "{}"
    }
}
