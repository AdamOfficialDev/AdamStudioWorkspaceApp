package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Pure JSON & URL contract layer for Gemini Live Interactions API (`v1beta/interactions/live`),
 * required by duplex Live Interactions models (which reject `BidiGenerateContent`).
 * Kept free of Android framework dependencies so every payload and event is strictly unit-testable.
 */
object GeminiLiveInteractionsProtocol {
    private val INTERACTIONS_LIVE_PATH: String get() = LiveConfigRegistry.networkConfig.interactionsLivePath
    val INPUT_AUDIO_MIME: String get() = "audio/pcm;rate=${GeminiLiveProtocol.INPUT_AUDIO_SAMPLE_RATE}"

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
        if (LiveModelCatalog.protocolForModel(modelId) == LiveProtocolMode.LIVE_INTERACTIONS) {
            generationConfig.put("thinking_level", config.duplexThinkingLevel.apiValue)
        }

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
                    .put("description", LiveToolRegistry.resolvedDescription(descriptor))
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

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> =
        InteractionsEventParser().parse(rawJson)

    /**
     * Stateful per-session parser for Live Interactions API streams.
     *
     * Accumulates streaming tool calls split across `step.start` -> `step.delta`
     * (`arguments` / `arguments_delta` / `partial_arguments`) -> `step.stop`, while
     * still handling one-shot `function_call` / `step.stop` / complete `step.delta` payloads.
     */
    class InteractionsEventParser {
        private data class PendingToolStep(
            val key: String,
            var id: String,
            var name: String,
            val argsChunks: StringBuilder = StringBuilder(),
            var completeArgsObj: JSONObject? = null,
        )

        private val lock = Any()
        private val pendingCalls = LinkedHashMap<String, PendingToolStep>()
        private val cancelledStepKeys = HashSet<String>()
        private val dispatchedStepKeys = HashSet<String>()

        fun reset() {
            synchronized(lock) {
                pendingCalls.clear()
                cancelledStepKeys.clear()
                dispatchedStepKeys.clear()
            }
        }

        fun parse(
            rawJson: String,
            onUnknownEventType: ((String) -> Unit)? = null,
        ): List<LiveServerEvent> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            val root = runCatching { JSONObject(trimmed) }.getOrElse { err ->
                return listOf(
                    LiveServerEvent.Error(
                        message = "Payload Interactions Live tidak valid: ${err.message ?: "JSON error"}",
                        kind = LiveFailureKind.INVALID_PAYLOAD,
                    ),
                )
            }

            val eventType = root.optString("event_type")
                .ifBlank { root.optString("event") }
                .ifBlank { root.optString("type") }
                .trim()
            val events = mutableListOf<LiveServerEvent>()

            when (eventType) {
                "interaction.created", "session.created" -> events.add(LiveServerEvent.SetupComplete)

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

                "input.transcript.start",
                "input.transcript.delta",
                "input.transcript.stop",
                "input.transcript",
                "input.transcription",
                -> {
                    val text = extractTranscriptText(root)
                    val finished = eventType.endsWith(".stop") ||
                        root.optBoolean("finished", false) ||
                        root.optString("transcription_type").equals("final", ignoreCase = true)
                    if (text.isNotEmpty() || finished) {
                        events.add(LiveServerEvent.InputTranscription(text, finished))
                    }
                }

                "output.transcript.start",
                "output.transcript.delta",
                "output.transcript.stop",
                "output.transcript",
                "output.transcription",
                -> {
                    val text = extractTranscriptText(root)
                    val finished = eventType.endsWith(".stop") ||
                        root.optBoolean("finished", false) ||
                        root.optString("transcription_type").equals("final", ignoreCase = true)
                    val source = root.optString("source").trim().lowercase(Locale.ROOT)
                    if (text.isNotEmpty() || finished) {
                        if (source == "user") {
                            events.add(LiveServerEvent.InputTranscription(text, finished))
                        } else {
                            events.add(LiveServerEvent.OutputTranscription(text, finished))
                        }
                    }
                }

                "output.interrupted" -> events.add(LiveServerEvent.Interrupted)

                "output.stop", "turn.completed" -> {
                    flushAllPendingCalls(events)
                    events.add(LiveServerEvent.TurnComplete)
                }

                "function_call", "output.function_call", "tool_call", "response.function_call" -> {
                    val directCalls = extractFunctionCallsFromContainer(root)
                    val freshCalls = synchronized(lock) {
                        directCalls.filter { call ->
                            if (call.id.isNotBlank() && dispatchedStepKeys.contains(call.id)) {
                                false
                            } else {
                                if (call.id.isNotBlank()) dispatchedStepKeys.add(call.id)
                                true
                            }
                        }
                    }
                    if (freshCalls.isNotEmpty()) {
                        events.add(LiveServerEvent.ToolCall(freshCalls))
                    }
                }

                "function_call.cancelled", "tool_call.cancelled", "step.cancelled" -> {
                    handleStepCancelled(root, events)
                }

                "step.start" -> handleStepStart(root, events)

                "step.delta" -> handleStepDelta(root, events)

                "step.stop" -> handleStepStop(root, events)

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

                "interaction.connected",
                "output.audio.start",
                "output.audio.stop",
                -> {
                    // Official Live Interactions lifecycle/media markers (no action required).
                }

                "interaction.status_update" -> {
                    root.optJSONObject("error")?.let { errObj ->
                        val msg = errObj.optString("message").ifBlank {
                            "Error Gemini Live Interactions (${errObj.optInt("code", -1)})"
                        }
                        events.add(LiveServerEvent.Error(msg))
                    }
                }

                "interaction.completed" -> {
                    flushAllPendingCalls(events)
                }

                else -> {
                    // Defensively parse raw error objects or direct function calls even if event_type differs.
                    root.optJSONObject("error")?.let { errObj ->
                        val msg = errObj.optString("message").ifBlank {
                            "Error Gemini Live Interactions (${errObj.optInt("code", -1)})"
                        }
                        events.add(LiveServerEvent.Error(msg))
                    }
                    val directCalls = extractFunctionCallsFromContainer(root)
                    val freshCalls = synchronized(lock) {
                        directCalls.filter { call ->
                            if (call.id.isNotBlank() && dispatchedStepKeys.contains(call.id)) {
                                false
                            } else {
                                if (call.id.isNotBlank()) dispatchedStepKeys.add(call.id)
                                true
                            }
                        }
                    }
                    if (freshCalls.isNotEmpty()) {
                        events.add(LiveServerEvent.ToolCall(freshCalls))
                    }
                    if (events.isEmpty() && eventType.isNotBlank()) {
                        onUnknownEventType?.invoke(eventType)
                    }
                }
            }

            return events
        }

        private fun handleStepStart(root: JSONObject, out: MutableList<LiveServerEvent>) {
            val candidate = root.optJSONObject("step") ?: root.optJSONObject("delta") ?: return
            val stepType = candidate.optString("type").trim().lowercase(Locale.ROOT)
            if (isFunctionCallType(stepType)) {
                val fnObj = unwrapFunctionCallCandidate(candidate)
                val name = fnObj.optString("name").trim()
                val id = extractCallId(fnObj).ifBlank { extractCallId(candidate) }.ifBlank { extractCallId(root) }
                val key = resolveStepKey(root, candidate, id)
                val eagerCall: LiveToolCall? = synchronized(lock) {
                    cancelledStepKeys.remove(key)
                    dispatchedStepKeys.remove(key)
                    if (id.isNotBlank()) dispatchedStepKeys.remove(id)
                    val pending = PendingToolStep(key = key, id = id, name = name)
                    seedInitialArguments(fnObj, pending)
                    val eager = if (hasCompleteEagerArguments(pending)) buildFinalizedToolCall(pending) else null
                    if (eager != null) {
                        dispatchedStepKeys.add(key)
                        if (id.isNotBlank()) dispatchedStepKeys.add(id)
                        eager
                    } else {
                        pendingCalls[key] = pending
                        null
                    }
                }
                if (eagerCall != null) {
                    out.add(LiveServerEvent.ToolCall(listOf(eagerCall)))
                }
                return
            }
            parseNonToolStepPayload(candidate, out)
        }

        private fun handleStepDelta(root: JSONObject, out: MutableList<LiveServerEvent>) {
            val candidate = root.optJSONObject("delta") ?: root.optJSONObject("step") ?: return
            val deltaType = candidate.optString("type").trim().lowercase(Locale.ROOT)
            val id = extractCallId(candidate).ifBlank { extractCallId(root) }
            val key = resolveStepKey(root, candidate, id)

            if (isArgumentsDeltaType(deltaType) ||
                (deltaType.isEmpty() && hasArgumentsDeltaField(candidate) && hasPendingStep(key, id))
            ) {
                val eagerCall: LiveToolCall? = synchronized(lock) {
                    if (dispatchedStepKeys.contains(key) || (id.isNotBlank() && dispatchedStepKeys.contains(id))) {
                        return@synchronized null
                    }
                    val pending = findPendingStepLocked(key, id)
                    if (pending != null) {
                        appendDeltaArguments(candidate, pending)
                        if (hasCompleteEagerArguments(pending)) {
                            removePendingStepLocked(key, id)
                            dispatchedStepKeys.add(pending.key)
                            if (pending.id.isNotBlank()) dispatchedStepKeys.add(pending.id)
                            buildFinalizedToolCall(pending)
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
                if (eagerCall != null) {
                    out.add(LiveServerEvent.ToolCall(listOf(eagerCall)))
                }
                return
            }

            if (isFunctionCallType(deltaType)) {
                val fnObj = unwrapFunctionCallCandidate(candidate)
                val callId = extractCallId(fnObj).ifBlank { id }
                val callName = fnObj.optString("name").trim()
                val hasArgs = hasAnyArgumentsField(fnObj)
                val alreadyDispatched = synchronized(lock) {
                    dispatchedStepKeys.contains(key) || (callId.isNotBlank() && dispatchedStepKeys.contains(callId))
                }
                if (alreadyDispatched) return
                val eagerFromPending: LiveToolCall? = synchronized(lock) {
                    val existing = findPendingStepLocked(key, callId)
                    if (existing != null) {
                        if (callId.isNotBlank() && existing.id.isBlank()) existing.id = callId
                        if (callName.isNotBlank() && existing.name.isBlank()) existing.name = callName
                        appendDeltaArguments(fnObj, existing)
                        if (hasCompleteEagerArguments(existing)) {
                            removePendingStepLocked(key, callId)
                            dispatchedStepKeys.add(existing.key)
                            if (existing.id.isNotBlank()) dispatchedStepKeys.add(existing.id)
                            return@synchronized buildFinalizedToolCall(existing)
                        }
                        return
                    }
                    null
                }
                if (eagerFromPending != null) {
                    out.add(LiveServerEvent.ToolCall(listOf(eagerFromPending)))
                    return
                }
                if (hasArgs) {
                    parseFunctionCallObject(fnObj, fallbackId = callId)?.let { parsed ->
                        val parsedArgsTrim = parsed.argsJson.trim()
                        if (isCompleteJsonObjectString(parsedArgsTrim)) {
                            synchronized(lock) {
                                dispatchedStepKeys.add(key)
                                if (callId.isNotBlank()) dispatchedStepKeys.add(callId)
                            }
                            out.add(LiveServerEvent.ToolCall(listOf(parsed)))
                        } else {
                            synchronized(lock) {
                                val p = PendingToolStep(key = key, id = callId, name = callName)
                                seedInitialArguments(fnObj, p)
                                pendingCalls[key] = p
                            }
                        }
                    }
                } else if (callName.isNotBlank()) {
                    synchronized(lock) {
                        pendingCalls[key] = PendingToolStep(key = key, id = callId, name = callName)
                    }
                }
                return
            }

            parseNonToolStepPayload(candidate, out)
        }

        private fun handleStepStop(root: JSONObject, out: MutableList<LiveServerEvent>) {
            val stepObj = root.optJSONObject("step") ?: root.optJSONObject("delta")
            val id = stepObj?.let { extractCallId(it) }.orEmpty().ifBlank { extractCallId(root) }
            val key = resolveStepKey(root, stepObj, id)

            val finalizedCall: LiveToolCall? = synchronized(lock) {
                if (cancelledStepKeys.remove(key) || (id.isNotBlank() && cancelledStepKeys.remove(id))) {
                    pendingCalls.remove(key)
                    dispatchedStepKeys.remove(key)
                    if (id.isNotBlank()) dispatchedStepKeys.remove(id)
                    return@synchronized null
                }
                if (dispatchedStepKeys.remove(key) || (id.isNotBlank() && dispatchedStepKeys.remove(id))) {
                    removePendingStepLocked(key, id)
                    return@synchronized null
                }
                val pending = removePendingStepLocked(key, id)
                if (pending != null) {
                    if (stepObj != null) {
                        val fnObj = unwrapFunctionCallCandidate(stepObj)
                        val stepName = fnObj.optString("name").trim()
                        val stepId = extractCallId(fnObj).ifBlank { id }
                        if (pending.name.isBlank() && stepName.isNotBlank()) pending.name = stepName
                        if (pending.id.isBlank() && stepId.isNotBlank()) pending.id = stepId
                        if (pending.completeArgsObj == null && pending.argsChunks.isEmpty()) {
                            seedInitialArguments(fnObj, pending)
                        }
                    }
                    buildFinalizedToolCall(pending)
                } else if (stepObj != null && isFunctionCallType(stepObj.optString("type").trim().lowercase(Locale.ROOT))) {
                    val fnObj = unwrapFunctionCallCandidate(stepObj)
                    parseFunctionCallObject(fnObj, fallbackId = id)
                } else {
                    null
                }
            }

            if (finalizedCall != null) {
                out.add(LiveServerEvent.ToolCall(listOf(finalizedCall)))
                return
            }

            if (stepObj != null) {
                val stepType = stepObj.optString("type").trim().lowercase(Locale.ROOT)
                if (stepType == "output_transcript" || stepType == "transcript") {
                    val text = extractTranscriptText(stepObj)
                    out.add(LiveServerEvent.OutputTranscription(text, finished = true))
                } else if (stepType == "input_transcript") {
                    val text = extractTranscriptText(stepObj)
                    out.add(LiveServerEvent.InputTranscription(text, finished = true))
                }
            }
        }

        private fun handleStepCancelled(root: JSONObject, out: MutableList<LiveServerEvent>) {
            val stepObj = root.optJSONObject("step") ?: root.optJSONObject("delta")
            val id = stepObj?.let { extractCallId(it) }.orEmpty().ifBlank { extractCallId(root) }
            val key = resolveStepKey(root, stepObj, id)
            val cancelledIds = mutableListOf<String>()
            synchronized(lock) {
                cancelledStepKeys.add(key)
                if (id.isNotBlank()) cancelledStepKeys.add(id)
                val removed = removePendingStepLocked(key, id)
                val resolvedId = removed?.id?.takeIf { it.isNotBlank() } ?: id
                if (resolvedId.isNotBlank()) cancelledIds.add(resolvedId)
            }
            if (cancelledIds.isNotEmpty()) {
                out.add(LiveServerEvent.ToolCallCancelled(cancelledIds))
            }
        }

        private fun flushAllPendingCalls(out: MutableList<LiveServerEvent>) {
            val ready = synchronized(lock) {
                if (pendingCalls.isEmpty()) {
                    dispatchedStepKeys.clear()
                    cancelledStepKeys.clear()
                    return@synchronized emptyList()
                }
                val items = pendingCalls.values
                    .filterNot { step ->
                        dispatchedStepKeys.contains(step.key) || (step.id.isNotBlank() && dispatchedStepKeys.contains(step.id))
                    }
                    .mapNotNull { buildFinalizedToolCall(it) }
                pendingCalls.clear()
                cancelledStepKeys.clear()
                dispatchedStepKeys.clear()
                items
            }
            if (ready.isNotEmpty()) {
                out.add(LiveServerEvent.ToolCall(ready))
            }
        }

        private fun canUseSinglePendingFallbackLocked(key: String, id: String): Boolean =
            key == "default" && id.isBlank() && pendingCalls.size == 1

        private fun hasPendingStep(key: String, id: String): Boolean = synchronized(lock) {
            pendingCalls.containsKey(key) ||
                (id.isNotBlank() && pendingCalls.values.any { it.id == id }) ||
                canUseSinglePendingFallbackLocked(key, id)
        }

        private fun findPendingStepLocked(key: String, id: String): PendingToolStep? {
            pendingCalls[key]?.let { return it }
            if (id.isNotBlank()) {
                pendingCalls.values.firstOrNull { it.id == id }?.let { return it }
            }
            return if (canUseSinglePendingFallbackLocked(key, id)) pendingCalls.values.first() else null
        }

        private fun removePendingStepLocked(key: String, id: String): PendingToolStep? {
            pendingCalls.remove(key)?.let { return it }
            if (id.isNotBlank()) {
                val matchKey = pendingCalls.entries.firstOrNull { it.value.id == id }?.key
                if (matchKey != null) return pendingCalls.remove(matchKey)
            }
            if (canUseSinglePendingFallbackLocked(key, id)) {
                val onlyKey = pendingCalls.keys.first()
                return pendingCalls.remove(onlyKey)
            }
            return null
        }

        private fun resolveStepKey(root: JSONObject, child: JSONObject?, callId: String): String {
            if (root.has("index") && !root.isNull("index")) {
                return "idx:${root.optInt("index")}"
            }
            if (root.has("step_index") && !root.isNull("step_index")) {
                return "idx:${root.optInt("step_index")}"
            }
            val stepId = root.optString("step_id").trim()
                .ifBlank { child?.optString("step_id")?.trim().orEmpty() }
            if (stepId.isNotEmpty()) return "step:$stepId"
            if (callId.isNotBlank()) return "id:$callId"
            return "default"
        }

        private fun seedInitialArguments(obj: JSONObject, pending: PendingToolStep) {
            val raw = when {
                obj.has("arguments") && !obj.isNull("arguments") -> obj.opt("arguments")
                obj.has("args") && !obj.isNull("args") -> obj.opt("args")
                obj.has("partial_arguments") && !obj.isNull("partial_arguments") -> obj.opt("partial_arguments")
                obj.has("arguments_delta") && !obj.isNull("arguments_delta") -> obj.opt("arguments_delta")
                else -> null
            } ?: return
            when (raw) {
                is JSONObject -> if (raw.length() > 0) pending.completeArgsObj = raw
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty() && trimmed != "{}") {
                        pending.argsChunks.append(raw)
                    }
                }
            }
        }

        private fun appendDeltaArguments(obj: JSONObject, pending: PendingToolStep) {
            val raw = when {
                obj.has("partial_arguments") && !obj.isNull("partial_arguments") -> obj.opt("partial_arguments")
                obj.has("arguments_delta") && !obj.isNull("arguments_delta") -> obj.opt("arguments_delta")
                obj.has("arguments") && !obj.isNull("arguments") -> obj.opt("arguments")
                obj.has("args") && !obj.isNull("args") -> obj.opt("args")
                obj.has("delta") && !obj.isNull("delta") -> obj.opt("delta")
                else -> null
            } ?: return
            when (raw) {
                is JSONObject -> {
                    if (raw.length() > 0 || pending.argsChunks.isEmpty()) {
                        pending.completeArgsObj = raw
                    }
                }
                is String -> pending.argsChunks.append(raw)
            }
        }

        private fun hasCompleteEagerArguments(pending: PendingToolStep): Boolean {
            if (pending.name.isBlank()) return false
            val obj = pending.completeArgsObj
            if (obj != null && obj.length() > 0) return true
            val streamed = pending.argsChunks.toString().trim()
            if (streamed.isEmpty() || streamed == "{}") return false
            return isCompleteJsonObjectString(streamed)
        }

        private fun isCompleteJsonObjectString(trimmed: String): Boolean {
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false
            return runCatching { JSONObject(trimmed).length() > 0 }.getOrDefault(false)
        }

        private fun buildFinalizedToolCall(pending: PendingToolStep): LiveToolCall? {
            val cleanName = pending.name.trim()
            if (cleanName.isEmpty()) return null
            val streamed = pending.argsChunks.toString().trim()
            val argsJson = when {
                streamed.isNotEmpty() -> streamed
                pending.completeArgsObj != null -> pending.completeArgsObj.toString()
                else -> "{}"
            }
            return LiveToolCall(
                id = pending.id,
                name = cleanName,
                argsJson = argsJson,
            )
        }
    }

    private fun isFunctionCallType(type: String): Boolean =
        type == "function_call" || type == "tool_call" || type == "tool_use"

    private fun isArgumentsDeltaType(type: String): Boolean =
        type == "arguments" ||
            type == "arguments_delta" ||
            type == "function_call_arguments" ||
            type == "partial_arguments"

    private fun hasArgumentsDeltaField(obj: JSONObject): Boolean =
        obj.has("partial_arguments") ||
            obj.has("arguments_delta") ||
            (obj.has("arguments") && !obj.has("name")) ||
            (obj.has("delta") && obj.opt("delta") is String)

    private fun hasAnyArgumentsField(obj: JSONObject): Boolean =
        obj.has("arguments") || obj.has("args") || obj.has("partial_arguments") || obj.has("arguments_delta")

    private fun unwrapFunctionCallCandidate(obj: JSONObject): JSONObject =
        obj.optJSONObject("function_call")
            ?: obj.optJSONObject("call")
            ?: obj

    private fun extractCallId(obj: JSONObject): String =
        obj.optString("call_id").trim()
            .ifBlank { obj.optString("id").trim() }

    private fun extractFunctionCallsFromContainer(root: JSONObject): List<LiveToolCall> {
        val calls = mutableListOf<LiveToolCall>()
        root.optJSONArray("function_calls")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                parseFunctionCallObject(unwrapFunctionCallCandidate(item))?.let { calls.add(it) }
            }
        }
        root.optJSONArray("outputs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (isFunctionCallType(item.optString("type").trim().lowercase(Locale.ROOT))) {
                    parseFunctionCallObject(unwrapFunctionCallCandidate(item))?.let { calls.add(it) }
                }
            }
        }
        if (calls.isEmpty()) {
            val singleCandidate = root.optJSONObject("function_call")
                ?: root.optJSONObject("call")
                ?: root
            parseFunctionCallObject(singleCandidate)?.let { calls.add(it) }
        }
        return calls
    }

    private fun parseNonToolStepPayload(candidate: JSONObject, out: MutableList<LiveServerEvent>) {
        when (candidate.optString("type").trim().lowercase(Locale.ROOT)) {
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

    private fun parseFunctionCallObject(obj: JSONObject, fallbackId: String = ""): LiveToolCall? {
        val name = obj.optString("name").trim()
        if (name.isEmpty()) return null
        val id = extractCallId(obj).ifBlank { fallbackId.trim() }
        val argsRaw = when {
            obj.has("arguments") -> normalizeArgsToJsonString(obj.opt("arguments"))
            obj.has("args") -> normalizeArgsToJsonString(obj.opt("args"))
            obj.has("partial_arguments") -> normalizeArgsToJsonString(obj.opt("partial_arguments"))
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
