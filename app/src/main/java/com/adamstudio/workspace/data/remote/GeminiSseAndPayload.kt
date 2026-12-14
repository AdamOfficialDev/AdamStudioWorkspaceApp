package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.GroundingSource
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.UrlContextItem
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext

private sealed interface RoundOutcome {
    data class Finished(val result: SingleRoundResult) : RoundOutcome
    data object RetryNow : RoundOutcome
    data class RetryAfter(val delayMs: Long) : RoundOutcome
    data object StopModel : RoundOutcome
}

internal data class FunctionCallItem(val name: String, val args: JSONObject)

internal data class SingleRoundResult(
    val ok: Boolean,
    val usedModel: String,
    val finishReason: String? = null,
    val functionCalls: List<FunctionCallItem> = emptyList(),
    val modelPartsJson: JSONArray = JSONArray(),
    val errorMessage: String? = null,
    val retryable: Boolean = false,
)

internal suspend fun GeminiEngine.streamSingleRound(
    targetModel: String,
    apiKeys: List<String>,
    contents: JSONArray,
    systemInstruction: String,
    maxOutputTokens: Int,
    includeThoughts: Boolean,
    thinkingLevel: ThinkingLevel,
    functionDeclarations: JSONArray?,
    enableGoogleSearch: Boolean,
    enableUrlContext: Boolean,
    autoFallback: Boolean,
    fallbackModel: String,
    geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    allowToolStrippingOn400: Boolean = true,
    callbacks: GeminiStreamCallbacks,
): SingleRoundResult {
    val normalizedBaseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
    val modelsToTry = buildList {
        add(targetModel)
        if (autoFallback && fallbackModel.isNotBlank() && fallbackModel != targetModel) {
            add(fallbackModel)
        }
    }

    var lastError = "Semua API key sibuk atau gagal terhubung."
    var lastRetryable = true

    for ((mIdx, currentModel) in modelsToTry.withIndex()) {
        if (mIdx > 0) {
            callbacks.onStatus("Model utama penuh. Beralih otomatis ke $currentModel…")
        }

        val candidates = keyPoolManager.buildOrderedCandidates(apiKeys, targetModel = currentModel)
        val usable = candidates.take(maxOf(candidates.size, 1))
        val endpoint = "$normalizedBaseUrl/v1beta/models/${
            URLEncoder.encode(currentModel, "UTF-8")
        }:streamGenerateContent?alt=sse"

        var currentThinking = ModelCatalog.resolveValidThinkingLevel(currentModel, thinkingLevel)
        var wantsThinking = currentThinking != ThinkingLevel.OFF ||
            Regex("gemini-2\\.5|gemini-3|gemini-4", RegexOption.IGNORE_CASE).containsMatchIn(currentModel)
        var useTools = functionDeclarations != null && functionDeclarations.length() > 0
        var useSearch = enableGoogleSearch
        var useUrl = enableUrlContext
        var useToolConfig = true

        var keyIndex = 0
        var attempt = 0
        val maxAttempts = (usable.size * 2).coerceIn(2, 10)

        while (attempt < maxAttempts) {
            if (!coroutineContext.isActive) throw CancellationException()
            attempt += 1
            val cand = usable[keyIndex % usable.size]

            val payload = buildGeminiPayload(
                contents = contents,
                systemInstruction = systemInstruction,
                maxOutputTokens = maxOutputTokens,
                includeThoughts = includeThoughts && currentThinking != ThinkingLevel.OFF,
                thinkingLevel = currentThinking,
                withThinkingConfig = wantsThinking,
                functionDeclarations = if (useTools) functionDeclarations else null,
                withGoogleSearch = useSearch,
                withUrlContext = useUrl,
                withToolConfig = useToolConfig,
                responseImageOutput = currentModel.contains("image", ignoreCase = true),
            )

            val request = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", cand.key)
                .post(payload.toString().toRequestBody(mediaJson))
                .build()

            try {
                val outcome: RoundOutcome = streamClient.newCall(request).executeCancellable(activeCalls) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body ?: error("Response stream kosong")
                        val reader = BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8))
                        val functionCalls = mutableListOf<FunctionCallItem>()
                        val modelParts = JSONArray()
                        var finishReason: String? = null
                        val dataBuf = StringBuilder()

                        fun flushBlock() {
                            val rawJson = dataBuf.toString().trim()
                            dataBuf.clear()
                            if (rawJson.isEmpty() || rawJson == "[DONE]") return
                            val chunk = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
                            chunk.optJSONObject("error")?.let { errObj ->
                                error(errObj.optString("message", "Gemini stream error"))
                            }
                            chunk.optJSONObject("usageMetadata")?.let { u ->
                                callbacks.onUsage(
                                    TokenUsage(
                                        promptTokenCount = u.optInt("promptTokenCount").takeIf { u.has("promptTokenCount") },
                                        candidatesTokenCount = u.optInt("candidatesTokenCount").takeIf { u.has("candidatesTokenCount") },
                                        thoughtsTokenCount = u.optInt("thoughtsTokenCount").takeIf { u.has("thoughtsTokenCount") },
                                        totalTokenCount = u.optInt("totalTokenCount").takeIf { u.has("totalTokenCount") },
                                    )
                                )
                            }
                            val candidate = chunk.optJSONArray("candidates")?.optJSONObject(0) ?: return
                            candidate.optString("finishReason").takeIf { it.isNotBlank() }?.let {
                                finishReason = it
                            }
                            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val part = parts.optJSONObject(i) ?: continue
                                    val isThought = part.optBoolean("thought", false)
                                    val text = if (part.has("text")) part.optString("text") else ""
                                    val fc = part.optJSONObject("functionCall")
                                    val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                                    val inlineMime = inlineData?.optString("mimeType")
                                        ?.ifBlank { inlineData.optString("mime_type") }
                                        .orEmpty()
                                    val inlineB64 = inlineData?.optString("data").orEmpty()
                                    when {
                                        isThought && text.isNotEmpty() -> {
                                            modelParts.put(part)
                                            callbacks.onThought(text)
                                        }
                                        fc != null -> {
                                            modelParts.put(part)
                                            functionCalls.add(
                                                FunctionCallItem(
                                                    name = fc.optString("name"),
                                                    args = fc.optJSONObject("args") ?: JSONObject(),
                                                )
                                            )
                                        }
                                        !isThought && inlineMime.startsWith("image/", ignoreCase = true) && inlineB64.isNotBlank() -> {
                                            modelParts.put(part)
                                            callbacks.onGeneratedImage(inlineMime, inlineB64)
                                        }
                                        text.isNotEmpty() -> {
                                            modelParts.put(part)
                                            callbacks.onDelta(text)
                                        }
                                        part.has("thoughtSignature") || part.has("thought_signature") -> {
                                            modelParts.put(part)
                                        }
                                    }
                                }
                            }
                            extractGrounding(candidate)?.let { callbacks.onGrounding(it) }
                        }

                        while (coroutineContext.isActive) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) {
                                if (dataBuf.isNotEmpty()) flushBlock()
                            } else if (line.startsWith("data:")) {
                                dataBuf.append(line.removePrefix("data:").trimStart()).append('\n')
                            }
                        }
                        coroutineContext.ensureActive()
                        if (dataBuf.isNotEmpty()) flushBlock()

                        return@executeCancellable RoundOutcome.Finished(
                            SingleRoundResult(
                                ok = true,
                                usedModel = currentModel,
                                finishReason = finishReason,
                                functionCalls = functionCalls,
                                modelPartsJson = modelParts,
                            )
                        )
                    }

                    val errText = resp.body?.string().orEmpty()
                    val parsedMsg = extractGeminiErrorMessage(errText, resp.code)
                    lastError = parsedMsg

                    if (resp.code == 400) {
                        if (wantsThinking && errText.contains("thinking", ignoreCase = true)) {
                            when (currentThinking) {
                                ThinkingLevel.OFF -> currentThinking = ThinkingLevel.MINIMAL
                                ThinkingLevel.MINIMAL -> currentThinking = ThinkingLevel.LOW
                                else -> wantsThinking = false
                            }
                            return@executeCancellable RoundOutcome.RetryNow
                        }
                        if ((useSearch || useUrl) && Regex("url_?context|google_?search|tool|combination", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                            if (useTools) {
                                useSearch = false
                                useUrl = false
                            } else if (useUrl) {
                                useUrl = false
                            } else {
                                useSearch = false
                            }
                            return@executeCancellable RoundOutcome.RetryNow
                        }
                        if (useTools && useToolConfig && Regex("toolConfig|functionCallingConfig", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                            useToolConfig = false
                            return@executeCancellable RoundOutcome.RetryNow
                        }
                        if (allowToolStrippingOn400 && useTools && Regex("tool|function", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                            useTools = false
                            return@executeCancellable RoundOutcome.RetryNow
                        }
                    }

                    val isBadKey = resp.code == 401 || resp.code == 403 ||
                        (resp.code == 400 && Regex("api.?key|expired|invalid|quota", RegexOption.IGNORE_CASE).containsMatchIn(parsedMsg))
                    if (isBadKey || resp.code == 429 || resp.code in 500..599) {
                        val coolMs = when {
                            isBadKey -> 900_000L
                            resp.code == 429 -> 60_000L
                            else -> 15_000L
                        }
                        keyPoolManager.recordCooldown(
                            apiKey = cand.key,
                            durationMs = coolMs,
                            reason = if (isBadKey) "invalid_key" else if (resp.code == 429) "rate_limit" else "overload",
                            statusCode = resp.code,
                            model = currentModel,
                            message = parsedMsg,
                            scope = if (resp.code == 429) "model" else "global",
                        )
                        keyIndex += 1
                        if (usable.size > 1) {
                            callbacks.onStatus("${cand.label} (${resp.code}). Merotasi ke ${usable[keyIndex % usable.size].label}…")
                            return@executeCancellable RoundOutcome.RetryAfter(220L)
                        } else if (resp.code >= 500 || resp.code == 429) {
                            callbacks.onStatus("Server $currentModel sibuk (${resp.code}). Mencoba ulang…")
                            return@executeCancellable RoundOutcome.RetryAfter(1200L)
                        }
                    }
                    lastRetryable = resp.code == 429 || resp.code >= 500
                    RoundOutcome.StopModel
                }

                when (outcome) {
                    is RoundOutcome.Finished -> return outcome.result
                    RoundOutcome.RetryNow -> continue
                    is RoundOutcome.RetryAfter -> {
                        delay(outcome.delayMs)
                        continue
                    }
                    RoundOutcome.StopModel -> break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!coroutineContext.isActive) throw CancellationException("Stream cancelled", e)
                lastError = e.message ?: "Koneksi terputus"
                lastRetryable = true
                keyPoolManager.recordCooldown(cand.key, 15_000L, "network", 502, currentModel, lastError, "global")
                keyIndex += 1
                delay(450)
            }
        }
    }

    return SingleRoundResult(
        ok = false,
        usedModel = targetModel,
        errorMessage = lastError,
        retryable = lastRetryable,
    )
}

internal fun buildGeminiContents(messages: List<ChatMessage>, continueFrom: String?): JSONArray {
    val arr = JSONArray()
    val lastUserMsgIdx = messages.indexOfLast { it.role == "user" }
    messages.forEachIndexed { idx, m ->
        val isLatestUserTurn = m.role != "assistant" && idx == lastUserMsgIdx
        val parts = JSONArray()
        if (m.content.isNotBlank()) parts.put(JSONObject().put("text", m.content))
        m.visualTarget?.let { vt ->
            parts.put(JSONObject().put("text", "\n\n[Target Elemen UI: ${vt.selector}]\n```html\n${vt.outerHtml}\n```"))
        }
        m.attachments.orEmpty().forEach { att ->
            if (att.kind == "text" && !att.textContent.isNullOrBlank()) {
                val textBody = if (isLatestUserTurn || att.textContent.length <= 1600) {
                    att.textContent
                } else {
                    "${att.textContent.take(600)}\n...[lampiran ${att.name} (${att.textContent.length} kar.) dari giliran sebelumnya diringkas]"
                }
                parts.put(JSONObject().put("text", "\n\n[Attached File: ${att.name}]\n```\n$textBody\n```"))
            } else if (att.mimeType.isNotBlank()) {
                if (isLatestUserTurn) {
                    val b64 = att.data?.takeIf { it.isNotBlank() } ?: StudioRepository.readAttachmentBase64(att)
                    if (!b64.isNullOrBlank()) {
                        parts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject().put("mimeType", att.mimeType).put("data", b64),
                            )
                        )
                    }
                } else {
                    val kbLabel = if (att.size > 0L) "${maxOf(1L, att.size / 1024L)} KB" else "tersimpan"
                    val metaBits = listOfNotNull(
                        att.badgeLabel?.takeIf { it.isNotBlank() },
                        att.viewport?.takeIf { it.isNotBlank() },
                        att.qaTarget?.takeIf { it.isNotBlank() },
                        att.mimeType,
                        kbLabel,
                    ).joinToString(", ")
                    parts.put(
                        JSONObject().put(
                            "text",
                            "\n\n[Riwayat Media: ${att.name} ($metaBits) — sudah dievaluasi pada giliran sebelumnya]",
                        )
                    )
                }
            }
        }
        if (parts.length() == 0) parts.put(JSONObject().put("text", " "))
        arr.put(
            JSONObject()
                .put("role", if (m.role == "assistant") "model" else "user")
                .put("parts", parts)
        )
    }
    if (!continueFrom.isNullOrBlank()) {
        arr.put(
            JSONObject().put("role", "model").put(
                "parts",
                JSONArray().put(JSONObject().put("text", continueFrom.takeLast(8000))),
            )
        )
        arr.put(
            JSONObject().put("role", "user").put(
                "parts",
                JSONArray().put(
                    JSONObject().put(
                        "text",
                        "Sesi sebelumnya sempat terhenti/disimpan ke memori lokal. File workspace, Emergent Build Plan, & progres di atas sudah tersimpan. Lanjutkan tepat dari task/tahap terakhir yang belum selesai hingga tuntas memakai `emergent_update_task` tanpa membuat ulang `emergent_set_plan` dari nol dan tanpa mengulang langkah atau teks yang sudah selesai.",
                    )
                ),
            )
        )
    }
    return arr
}

internal fun buildGeminiPayload(
    contents: JSONArray,
    systemInstruction: String,
    maxOutputTokens: Int,
    includeThoughts: Boolean,
    thinkingLevel: ThinkingLevel,
    withThinkingConfig: Boolean,
    functionDeclarations: JSONArray?,
    withGoogleSearch: Boolean,
    withUrlContext: Boolean,
    withToolConfig: Boolean,
    responseImageOutput: Boolean = false,
): JSONObject {
    val genConfig = JSONObject().put("maxOutputTokens", maxOutputTokens)
    if (responseImageOutput) {
        genConfig.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
    }
    if (withThinkingConfig) {
        val apiLevel = ModelCatalog.THINKING_LEVEL_META[thinkingLevel]?.apiValue ?: "MEDIUM"
        genConfig.put(
            "thinkingConfig",
            JSONObject()
                .put("includeThoughts", includeThoughts && thinkingLevel != ThinkingLevel.OFF)
                .put("thinkingLevel", apiLevel),
        )
    }
    val payload = JSONObject()
        .put("contents", contents)
        .put("generationConfig", genConfig)

    if (systemInstruction.isNotBlank()) {
        payload.put(
            "systemInstruction",
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction.trim()))),
        )
    }

    val tools = JSONArray()
    val hasFn = functionDeclarations != null && functionDeclarations.length() > 0
    if (hasFn) tools.put(JSONObject().put("functionDeclarations", functionDeclarations))
    if (withGoogleSearch) tools.put(JSONObject().put("googleSearch", JSONObject()))
    if (withUrlContext) tools.put(JSONObject().put("urlContext", JSONObject()))
    if (tools.length() > 0) {
        payload.put("tools", tools)
        if (hasFn && withToolConfig && !withGoogleSearch && !withUrlContext) {
            payload.put(
                "toolConfig",
                JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")),
            )
        }
    }
    return payload
}

internal fun extractGrounding(candidate: JSONObject): GroundingMetadataInfo? {
    val gm = candidate.optJSONObject("groundingMetadata")
    val ucm = candidate.optJSONObject("urlContextMetadata")
    val queries = mutableListOf<String>()
    gm?.optJSONArray("webSearchQueries")?.let { arr ->
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { queries.add(it) }
    }
    val sources = LinkedHashMap<String, GroundingSource>()
    gm?.optJSONArray("groundingChunks")?.let { chunks ->
        for (i in 0 until chunks.length()) {
            val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
            val uri = web.optString("uri").takeIf { it.isNotBlank() } ?: continue
            sources[uri] = GroundingSource(title = web.optString("title").ifBlank { null }, uri = uri)
        }
    }
    val urls = LinkedHashMap<String, UrlContextItem>()
    val metaArr = ucm?.optJSONArray("urlMetadata") ?: ucm?.optJSONArray("url_metadata")
    metaArr?.let { arr ->
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val url = item.optString("retrievedUrl").ifBlank { item.optString("retrieved_url") }
            if (url.isNotBlank()) {
                val st = item.optString("urlRetrievalStatus").ifBlank { item.optString("url_retrieval_status") }.ifBlank { null }
                urls[url] = UrlContextItem(url = url, status = st)
            }
        }
    }
    if (queries.isEmpty() && sources.isEmpty() && urls.isEmpty()) return null
    return GroundingMetadataInfo(queries, sources.values.toList(), urls.values.toList())
}

internal fun extractGeminiErrorMessage(raw: String, code: Int): String {
    runCatching {
        val msg = JSONObject(raw).optJSONObject("error")?.optString("message")
        if (!msg.isNullOrBlank()) return msg
    }
    return raw.ifBlank { "Gemini API error ($code)" }
}
