package com.adamstudio.workspace.harness.transport

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.GroundingSource
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.UrlContextItem
import org.json.JSONArray
import org.json.JSONObject

internal fun addTokenUsage(a: TokenUsage?, b: TokenUsage?): TokenUsage? {
    if (a == null) return b
    if (b == null) return a
    fun sumOpt(x: Int?, y: Int?): Int? = when {
        x == null -> y
        y == null -> x
        else -> x + y
    }
    return TokenUsage(
        promptTokenCount = sumOpt(a.promptTokenCount, b.promptTokenCount),
        candidatesTokenCount = sumOpt(a.candidatesTokenCount, b.candidatesTokenCount),
        thoughtsTokenCount = sumOpt(a.thoughtsTokenCount, b.thoughtsTokenCount),
        totalTokenCount = sumOpt(a.totalTokenCount, b.totalTokenCount),
        cachedContentTokenCount = sumOpt(a.cachedContentTokenCount, b.cachedContentTokenCount),
    )
}

internal fun buildGeminiContents(
    messages: List<ChatMessage>,
    continueFrom: String?,
    skipRawVideoUploadForVmClipper: Boolean = false,
): JSONArray {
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
                    val localFile = att.previewUri
                        ?.takeIf { it.startsWith("/") }
                        ?.let { java.io.File(it) }
                        ?.takeIf { it.exists() && it.isFile }
                    val isVideoAttachment = att.kind.equals("video", ignoreCase = true) ||
                        att.mimeType.startsWith("video/", ignoreCase = true)
                    val needsFilesApi = att.data.isNullOrBlank() &&
                        localFile != null &&
                        (att.size > INLINE_ATTACHMENT_MAX_BYTES || localFile.length() > INLINE_ATTACHMENT_MAX_BYTES)
                    if (needsFilesApi && skipRawVideoUploadForVmClipper && isVideoAttachment) {
                        val sizeBytes = maxOf(att.size, localFile?.length() ?: 0L)
                        val sizeLabel = if (sizeBytes > 0L) "${maxOf(1L, sizeBytes / (1024L * 1024L))} MB" else "ukuran tidak diketahui"
                        val durLabel = att.durationSec?.takeIf { it > 0 }?.let { ", ~${it}s" }.orEmpty()
                        parts.put(
                            JSONObject().put(
                                "text",
                                "\n\n[Video Mentah Terlampir: ${att.name} (${att.mimeType}, $sizeLabel$durLabel, attachmentId=`${att.id}`) — diproses langsung di Daytona VM via tool `sandbox_video_clipper` (`upload_attachment` -> `probe` -> `transcribe` -> `cut_clip`), tidak diunggah ganda ke Gemini Files API]",
                            ),
                        )
                    } else if (needsFilesApi) {
                        parts.put(
                            GeminiFilesClient.buildPendingUploadMarker(
                                localPath = localFile!!.absolutePath,
                                mimeType = att.mimeType,
                                displayName = att.name,
                                attachmentId = att.id,
                            ),
                        )
                    } else {
                        val b64 = att.data?.takeIf { it.isNotBlank() } ?: StudioRepository.readAttachmentBase64(att)
                        if (!b64.isNullOrBlank()) {
                            parts.put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject().put("mimeType", att.mimeType).put("data", b64),
                                ),
                            )
                        }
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
                        ),
                    )
                }
            }
        }
        if (parts.length() == 0) parts.put(JSONObject().put("text", " "))
        arr.put(
            JSONObject()
                .put("role", if (m.role == "assistant") "model" else "user")
                .put("parts", parts),
        )
    }
    if (!continueFrom.isNullOrBlank()) {
        arr.put(
            JSONObject().put("role", "model").put(
                "parts",
                JSONArray().put(JSONObject().put("text", continueFrom.takeLast(8000))),
            ),
        )
        arr.put(
            JSONObject().put("role", "user").put(
                "parts",
                JSONArray().put(
                    JSONObject().put(
                        "text",
                        "Sesi sebelumnya sempat terhenti/disimpan ke memori lokal. File workspace, Emergent Build Plan, & progres di atas sudah tersimpan. Lanjutkan tepat dari task/tahap terakhir yang belum selesai hingga tuntas memakai `emergent_plan` (`action='update_task'`) tanpa membuat ulang `emergent_plan` (`action='set'`) dari nol dan tanpa mengulang langkah atau teks yang sudah selesai.",
                    ),
                ),
            ),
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
