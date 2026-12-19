package com.adamstudio.workspace.harness.transport

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.classifyGeminiKeyFailure
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.FunctionCallItem
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.SingleRoundResult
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

internal const val MAX_FILES_UPLOAD_KEY_ATTEMPTS = 2

private sealed interface RoundOutcome {
    data class Finished(val result: SingleRoundResult) : RoundOutcome
    data object RetryNow : RoundOutcome
    data class RetryAfter(val delayMs: Long) : RoundOutcome
    data object StopModel : RoundOutcome
}

internal suspend fun GeminiSseClientStreamSingleRound(
    runtime: HarnessRuntime,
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
    autoFallback: Boolean = false,
    fallbackModel: String = "",
    geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    allowToolStrippingOn400: Boolean = true,
    callbacks: GeminiStreamCallbacks,
    filesUploadTracker: FilesUploadRunTracker? = null,
): SingleRoundResult {
    val normalizedBaseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
    val cleanFallback = fallbackModel.trim()
    val modelsToTry = if (autoFallback && cleanFallback.isNotBlank() && cleanFallback != targetModel) {
        listOf(targetModel, cleanFallback)
    } else {
        listOf(targetModel)
    }

    var lastAttemptedModel = targetModel
    var lastError = "Semua API key sibuk atau gagal terhubung."
    var lastRetryable = true

    for ((mIdx, currentModel) in modelsToTry.withIndex()) {
        lastAttemptedModel = currentModel
        if (mIdx > 0) {
            callbacks.onStatus("Model utama penuh. Beralih otomatis ke $currentModel…")
        }

        val candidates = runtime.keyPoolManager.buildOrderedCandidates(apiKeys, targetModel = currentModel)
        val usable = candidates.take(maxOf(candidates.size, 1))
        val endpoint = "$normalizedBaseUrl/v1beta/models/${
            URLEncoder.encode(currentModel, "UTF-8")
        }:streamGenerateContent?alt=sse"

        val currentThinking = ModelCatalog.resolveValidThinkingLevel(currentModel, thinkingLevel)
        val wantsThinking = currentThinking != ThinkingLevel.OFF ||
            Regex("gemini-2\\.5|gemini-3|gemini-4", RegexOption.IGNORE_CASE).containsMatchIn(currentModel)
        var useTools = functionDeclarations != null && functionDeclarations.length() > 0
        var useSearch = enableGoogleSearch
        var useUrl = enableUrlContext
        var useToolConfig = true

        var keyIndex = 0
        var attempt = 0
        val triedKeys = HashSet<String>()
        val tracker = filesUploadTracker ?: FilesUploadRunTracker()
        val hasPendingFileUpload = GeminiFilesClient.containsPendingFileUpload(contents)
        val maxAttempts = if (usable.size <= 1) 2 else minOf(usable.size, 150)

        while (attempt < maxAttempts) {
            if (!coroutineContext.isActive) throw CancellationException()
            attempt += 1
            val cand = usable[keyIndex % usable.size]
            triedKeys.add(cand.key)

            val roundContents = if (hasPendingFileUpload) {
                val alreadyCachedActive = GeminiFilesClient.areAllPendingUploadsCachedActive(
                    contents = contents,
                    apiKey = cand.key,
                    geminiBaseUrl = normalizedBaseUrl,
                )
                val maxKeysCap = tracker.activeKeyCap()
                val alreadyAttempted = tracker.attemptedKeys.contains(cand.key)
                val alreadyDeliveredEarlier = tracker.deliveredMediaRounds.get() >= 1
                val shouldSkipDirectReupload = alreadyDeliveredEarlier &&
                    !alreadyCachedActive &&
                    !tracker.isRelayCurrentlyAvailable()
                val wouldExceedCap = !alreadyCachedActive &&
                    !alreadyAttempted &&
                    tracker.attemptedKeys.size >= maxKeysCap

                if (shouldSkipDirectReupload || (wouldExceedCap && alreadyDeliveredEarlier)) {
                    val stripped = JSONArray(contents.toString())
                    GeminiFilesClient.replacePendingFileUploadMarkersWithSummary(
                        stripped,
                        tracker.stagedRemotePathsByLocalPath,
                    )
                    stripped
                } else if (wouldExceedCap) {
                    lastError = "Gagal memproses lampiran besar setelah mencoba ${tracker.attemptedKeys.size} API key. Berhenti agar tidak mengulang upload terus-menerus."
                    lastRetryable = false
                    tracker.exhausted.set(true)
                    break
                } else {
                    if (!alreadyCachedActive) {
                        tracker.attemptedKeys.add(cand.key)
                    }
                    val resolved = GeminiFilesClient.resolvePendingFileUploadParts(
                        runtime = runtime,
                        contents = contents,
                        apiKey = cand.key,
                        geminiBaseUrl = normalizedBaseUrl,
                        onStatus = callbacks::onStatus,
                        runTracker = tracker,
                    )
                    resolved.getOrElse { err ->
                        if (err is CancellationException) throw err
                        val errMsg = err.message ?: "Gagal mengunggah lampiran via Gemini Files API."
                        lastError = errMsg
                        if (err is GeminiFileProcessingException) {
                            // Server-side media processing failed/timed out after upload completed:
                            // do NOT cool down the key or re-upload the full file to another key.
                            lastRetryable = false
                            tracker.exhausted.set(true)
                            break
                        }
                        val isPermanent = errMsg.contains("tidak ditemukan", ignoreCase = true) ||
                            errMsg.contains("melebihi batas", ignoreCase = true) ||
                            errMsg.contains("File kosong", ignoreCase = true) ||
                            errMsg.contains("belum mendukung endpoint /upload/v1beta/files", ignoreCase = true)
                        if (isPermanent) {
                            lastRetryable = false
                            tracker.exhausted.set(true)
                            break
                        }
                        val uploadCode = Regex("""\((\d{3})\)""").find(errMsg)?.groupValues?.getOrNull(1)?.toIntOrNull()
                            ?: if (Regex("""api[_ ]?key""", RegexOption.IGNORE_CASE).containsMatchIn(errMsg)) 403 else 502
                        val uploadPolicy = classifyGeminiKeyFailure(
                            statusCode = uploadCode,
                            message = errMsg,
                            rawBody = errMsg,
                        )
                        runtime.keyPoolManager.recordCooldown(
                            apiKey = cand.key,
                            durationMs = uploadPolicy?.durationMs ?: 15_000L,
                            reason = uploadPolicy?.reason ?: "files_upload_error",
                            statusCode = uploadPolicy?.statusCode ?: 502,
                            model = currentModel,
                            message = errMsg,
                            scope = uploadPolicy?.scope ?: "global",
                        )
                        keyIndex += 1
                        val updatedCap = tracker.activeKeyCap()
                        val hitMultiKeyCap = usable.size > 1 && tracker.attemptedKeys.size >= updatedCap
                        if (hitMultiKeyCap) {
                            lastError = "Gagal mengunggah lampiran besar setelah mencoba ${tracker.attemptedKeys.size} API key. Berhenti agar tidak mengulang upload terus-menerus. ($errMsg)"
                            lastRetryable = false
                            tracker.exhausted.set(true)
                            break
                        }
                        if (usable.size > 1 && attempt < maxAttempts) {
                            val quickSwitch = uploadPolicy?.reason == "billing_limit" || uploadPolicy?.reason == "quota_exhausted"
                            callbacks.onStatus("${cand.label} gagal upload lampiran. Pindah ke ${usable[keyIndex % usable.size].label}…")
                            lastRetryable = true
                            delay(if (quickSwitch) 50L else 300L)
                            continue
                        } else if (usable.size == 1 && attempt < maxAttempts) {
                            lastRetryable = true
                            delay(800L)
                            continue
                        }
                        lastRetryable = false
                        tracker.exhausted.set(true)
                        break
                    }
                }
            } else {
                contents
            }

            val payload = buildGeminiPayload(
                contents = roundContents,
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
                .post(payload.toString().toRequestBody(runtime.mediaJson))
                .build()

            try {
                val outcome: RoundOutcome = runtime.streamClient.newCall(request).executeCancellable(runtime.activeCalls) { resp ->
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
                                        cachedContentTokenCount = u.optInt("cachedContentTokenCount").takeIf { u.has("cachedContentTokenCount") },
                                    ),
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
                                                ),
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
                        runtime.keyPoolManager.markKeyHealthy(cand.key)

                        return@executeCancellable RoundOutcome.Finished(
                            SingleRoundResult(
                                ok = true,
                                usedModel = currentModel,
                                finishReason = finishReason,
                                functionCalls = functionCalls,
                                modelPartsJson = modelParts,
                            ),
                        )
                    }

                    val errText = resp.body?.string().orEmpty()
                    val parsedMsg = extractGeminiErrorMessage(errText, resp.code)
                    lastError = parsedMsg

                    if (resp.code == 400) {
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

                    val retryAfterSec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                    val failurePolicy = classifyGeminiKeyFailure(
                        statusCode = resp.code,
                        message = parsedMsg,
                        rawBody = errText,
                        retryAfterHeaderSec = retryAfterSec,
                    )
                    if (failurePolicy != null) {
                        runtime.keyPoolManager.recordCooldown(
                            apiKey = cand.key,
                            durationMs = failurePolicy.durationMs,
                            reason = failurePolicy.reason,
                            statusCode = resp.code,
                            model = currentModel,
                            message = parsedMsg,
                            scope = failurePolicy.scope,
                        )
                        keyIndex += 1
                        val isHardCap = failurePolicy.reason == "billing_limit" || failurePolicy.reason == "quota_exhausted"
                        if (usable.size > 1 && triedKeys.size < usable.size) {
                            val nextLabel = usable[keyIndex % usable.size].label
                            val statusReason = when (failurePolicy.reason) {
                                "billing_limit" -> "limit billing"
                                "quota_exhausted" -> "kuota habis"
                                else -> "${resp.code}"
                            }
                            callbacks.onStatus("${cand.label} ($statusReason). Pindah ke $nextLabel…")
                            return@executeCancellable RoundOutcome.RetryAfter(if (isHardCap) 40L else 220L)
                        } else if (usable.size == 1 && (resp.code >= 500 || (resp.code == 429 && !isHardCap))) {
                            callbacks.onStatus("Server $currentModel sibuk (${resp.code}). Mencoba ulang…")
                            return@executeCancellable RoundOutcome.RetryAfter(1200L)
                        }
                    }
                    lastRetryable = (resp.code == 429 || resp.code >= 500 ||
                        failurePolicy?.reason == "billing_limit" || failurePolicy?.reason == "quota_exhausted") &&
                        !(hasPendingFileUpload && tracker.deliveredMediaRounds.get() == 0 && tracker.attemptedKeys.size >= tracker.activeKeyCap())
                    if (!lastRetryable && hasPendingFileUpload && tracker.attemptedKeys.size >= tracker.activeKeyCap()) {
                        tracker.exhausted.set(true)
                    }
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
                lastRetryable = !(hasPendingFileUpload && tracker.deliveredMediaRounds.get() == 0 && tracker.attemptedKeys.size >= tracker.activeKeyCap())
                if (!lastRetryable && hasPendingFileUpload && tracker.deliveredMediaRounds.get() == 0) {
                    tracker.exhausted.set(true)
                }
                runtime.keyPoolManager.recordCooldown(cand.key, 15_000L, "network", 502, currentModel, lastError, "global")
                keyIndex += 1
                delay(450)
            }
        }
    }

    val effectiveRetryable = lastRetryable && !(filesUploadTracker?.exhausted?.get() == true)
    return SingleRoundResult(
        ok = false,
        usedModel = lastAttemptedModel,
        errorMessage = lastError,
        retryable = effectiveRetryable,
    )
}
