package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.max
import kotlin.math.min

data class ResolvedContextConfig(
    val contextMode: ContextMode,
    val recentMessages: Int,
    val autoSummarize: Boolean,
    val compactBatchSize: Int,
    val dedupeOldCode: Boolean,
    val keepCodeBlocks: Int,
    val smartRecall: Boolean,
)

data class ParsedImportResult(
    val ok: Boolean,
    val sourceLabel: String? = null,
    val title: String? = null,
    val model: String? = null,
    val sessionSystemInstruction: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val estimatedTokens: Int = 0,
    val error: String? = null,
)

object ContextManagerEngine {
    private val recallStopwords = setOf(
        "yang", "untuk", "dengan", "atau", "dari", "pada", "dalam", "bisa", "akan", "juga",
        "sudah", "belum", "kalau", "karena", "agar", "supaya", "seperti", "ini", "itu",
        "saya", "kamu", "kita", "mereka", "tolong", "buat", "buatin", "kasih", "ubah",
        "ganti", "coba", "lihat", "baca", "tulis", "kirim", "pakai", "pake", "sama",
        "what", "when", "where", "which", "with", "from", "that", "this", "have", "will",
        "your", "please", "make", "create", "update", "change", "check", "file", "code",
    )

    fun resolveEffectiveContextConfig(
        settings: AppSettings,
        conversation: Conversation?,
    ): ResolvedContextConfig {
        val ov = conversation?.contextConfig
        return ResolvedContextConfig(
            contextMode = ov?.contextMode ?: settings.contextMode,
            recentMessages = (ov?.recentMessages ?: settings.contextRecentMessages).coerceIn(1, 500),
            autoSummarize = ov?.autoSummarize ?: settings.contextAutoSummarize,
            compactBatchSize = (ov?.compactBatchSize ?: settings.contextCompactBatchSize).coerceIn(2, 100),
            dedupeOldCode = ov?.dedupeOldCode ?: settings.contextDedupeOldCode,
            keepCodeBlocks = (ov?.keepCodeBlocks ?: settings.contextKeepCodeBlocks).coerceIn(0, 20),
            smartRecall = ov?.smartRecall ?: settings.contextSmartRecall,
        )
    }

    private val codeFenceRegex = Regex("""```([\w-]*)\n([\s\S]*?)```""")

    private fun countLinesFast(text: String): Int {
        if (text.isEmpty()) return 1
        var lines = 1
        var idx = text.indexOf('\n')
        while (idx >= 0) {
            lines += 1
            idx = text.indexOf('\n', idx + 1)
        }
        return lines
    }

    fun applyKeepLatestCodeToMessages(
        messages: List<ChatMessage>,
        keepLatestBlocks: Int = 2,
    ): List<ChatMessage> {
        val codeBlockLocations = mutableListOf<Pair<Int, Int>>()

        messages.forEachIndexed { msgIdx, msg ->
            val firstFence = msg.content.indexOf("```")
            if (firstFence < 0 || msg.content.indexOf("```", firstFence + 3) < 0) return@forEachIndexed
            for (m in codeFenceRegex.findAll(msg.content)) {
                if (countLinesFast(m.value) > 25) {
                    codeBlockLocations.add(msgIdx to m.range.first)
                }
            }
        }

        if (codeBlockLocations.size <= keepLatestBlocks) return messages
        val preserveSet = codeBlockLocations
            .takeLast(keepLatestBlocks)
            .map { "${it.first}:${it.second}" }
            .toSet()

        return messages.mapIndexed { msgIdx, msg ->
            val firstFence = msg.content.indexOf("```")
            if (firstFence < 0 || msg.content.indexOf("```", firstFence + 3) < 0) return@mapIndexed msg
            var replaced = false
            val nextContent = codeFenceRegex.replace(msg.content) { m ->
                val lang = m.groupValues[1].ifBlank { "text" }
                val lineCount = countLinesFast(m.groupValues[2])
                if (lineCount <= 25 || preserveSet.contains("$msgIdx:${m.range.first}")) {
                    m.value
                } else {
                    replaced = true
                    "[Versi kode $lang lama ($lineCount baris) sudah diperbarui pada versi terbaru di akhir percakapan]"
                }
            }
            if (replaced) msg.copy(content = nextContent) else msg
        }
    }

    fun findSmartRecallSnippets(
        olderMessages: List<ChatMessage>,
        latestUserPrompt: String,
        maxSnippets: Int = 3,
    ): String {
        val query = latestUserPrompt.trim().lowercase()
        if (query.isEmpty() || olderMessages.isEmpty()) return ""

        val tokens = query
            .split(Regex("[^a-z0-9_./-]+", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.length >= 4 && !recallStopwords.contains(it) }
            .distinct()
            .take(14)

        if (tokens.isEmpty()) return ""

        data class ScoredMsg(val idx: Int, val score: Int, val msg: ChatMessage)
        val scored = mutableListOf<ScoredMsg>()
        olderMessages.forEachIndexed { idx, msg ->
            if (msg.content.isNotBlank()) {
                val hay = msg.content.lowercase()
                var score = 0
                for (kw in tokens) {
                    if (hay.contains(kw)) {
                        score += if (kw.contains('.') || kw.contains('_') || kw.contains('/')) 3 else 1
                    }
                }
                if (score >= 2 || (tokens.size == 1 && score >= 1)) {
                    scored.add(ScoredMsg(idx, score, msg))
                }
            }
        }
        if (scored.isEmpty()) return ""

        val picked = scored
            .sortedWith(compareByDescending<ScoredMsg> { it.score }.thenByDescending { it.idx })
            .take(maxSnippets)
            .sortedBy { it.idx }

        var totalChars = 0
        val blocks = mutableListOf<String>()
        for (item in picked) {
            val speaker = if (item.msg.role == "user") "USER" else "ASSISTANT"
            val raw = item.msg.content.trim()
            val snippet = if (raw.length > 1500) "${raw.take(1500)}\n...[dipotong]" else raw
            if (totalChars + snippet.length > 4200 && blocks.isNotEmpty()) break
            totalChars += snippet.length
            blocks.add("[Pesan Arsip #${item.idx + 1} - $speaker]\n$snippet")
        }
        return blocks.joinToString("\n\n")
    }

    fun buildEffectiveApiHistory(
        messages: List<ChatMessage>,
        compacted: CompactedContextState?,
        cfg: ResolvedContextConfig?,
        latestUserPrompt: String = "",
        maxHistoryMessages: Int = 0,
    ): List<ChatMessage> {
        fun applyHardCap(list: List<ChatMessage>): List<ChatMessage> {
            if (maxHistoryMessages <= 0 || list.size <= maxHistoryMessages) return list
            val syntheticPrefix = list.takeWhile {
                it.id.startsWith("rolling-memory-") || it.id.startsWith("compacted-history-")
            }
            val remainder = list.drop(syntheticPrefix.size)
            val kept = remainder.takeLast(maxHistoryMessages)
            return syntheticPrefix + kept
        }

        if (cfg != null && (cfg.contextMode == ContextMode.SMART_ROLLING || cfg.contextMode == ContextMode.SLIDING_WINDOW)) {
            val recentCount = max(1, cfg.recentMessages)
            val total = messages.size
            val windowStart = max(0, total - recentCount)

            var sliceStart = windowStart
            val archivedCount = if (cfg.contextMode == ContextMode.SMART_ROLLING) {
                min(compacted?.archivedCount ?: 0, total)
            } else {
                0
            }

            if (cfg.contextMode == ContextMode.SMART_ROLLING && cfg.autoSummarize) {
                val unarchivedGap = max(0, windowStart - archivedCount)
                if (unarchivedGap > 0 && unarchivedGap <= cfg.compactBatchSize * 2) {
                    sliceStart = archivedCount
                } else if (archivedCount in 1..windowStart) {
                    sliceStart = windowStart
                }
            }

            val recentRaw = messages.drop(sliceStart)
            val recentClean = if (cfg.dedupeOldCode) {
                applyKeepLatestCodeToMessages(recentRaw, cfg.keepCodeBlocks)
            } else {
                recentRaw
            }

            val olderMessages = if (sliceStart > 0) messages.take(sliceStart) else emptyList()
            val recallText = if (cfg.smartRecall && olderMessages.isNotEmpty() && latestUserPrompt.isNotBlank()) {
                findSmartRecallSnippets(olderMessages, latestUserPrompt)
            } else {
                ""
            }

            val summaryPrefix = compacted?.summaryPrefix?.trim()?.takeIf { it.isNotEmpty() }
            val effectiveSummary = if (cfg.contextMode == ContextMode.SMART_ROLLING) summaryPrefix else null
            if (effectiveSummary == null && recallText.isBlank()) return applyHardCap(recentClean)

            val memorySections = mutableListOf<String>()
            if (effectiveSummary != null) {
                val rangeLabel = if (archivedCount > 0) "Pesan #1–#$archivedCount" else "Percakapan Terdahulu"
                memorySections.add("[Memori Inti Rolling ($rangeLabel — Tersimpan Otomatis di Lokal)]\n\n$effectiveSummary")
            }
            if (recallText.isNotBlank()) {
                memorySections.add("[Smart Recall — Cuplikan Relevan dari Riwayat Lama]\n\n$recallText")
            }

            val ts = messages.firstOrNull()?.createdAt ?: System.currentTimeMillis()
            val prefixMessages = listOf(
                ChatMessage(
                    id = "rolling-memory-user",
                    role = "user",
                    content = memorySections.joinToString("\n\n---\n\n"),
                    createdAt = ts,
                ),
                ChatMessage(
                    id = "rolling-memory-assistant",
                    role = "assistant",
                    content = "Memori inti dan konteks relevan di atas sudah saya muat. Saya lanjutkan dari jendela percakapan terbaru di bawah.",
                    createdAt = ts,
                ),
            )
            return applyHardCap(prefixMessages + recentClean)
        }

        if (compacted == null) {
            val base = if (cfg?.dedupeOldCode == true && messages.size > 6) {
                applyKeepLatestCodeToMessages(messages, cfg.keepCodeBlocks)
            } else {
                messages
            }
            return applyHardCap(base)
        }
        if (compacted.mode == "keep-latest-code") {
            return applyHardCap(applyKeepLatestCodeToMessages(messages, cfg?.keepCodeBlocks ?: 2))
        }
        val keepCount = max(2, compacted.keepRecentCount)
        val recentRaw = messages.takeLast(keepCount)
        val recentClean = applyKeepLatestCodeToMessages(recentRaw, cfg?.keepCodeBlocks ?: 2)
        val summary = compacted.summaryPrefix ?: return applyHardCap(recentClean)

        val ts = messages.firstOrNull()?.createdAt ?: System.currentTimeMillis()
        val prefix = listOf(
            ChatMessage(
                id = "compacted-history-user",
                role = "user",
                content = "[Ringkasan Konteks Historis Lengkap dari Sesi Sebelumnya]\n\n$summary",
                createdAt = ts,
            ),
            ChatMessage(
                id = "compacted-history-assistant",
                role = "assistant",
                content = "Konteks historis lengkap dan spesifikasi proyek di atas sudah saya pahami sepenuhnya. Saya siap melanjutkan dari percakapan terbaru di bawah.",
                createdAt = ts,
            ),
        )
        return applyHardCap(prefix + recentClean)
    }

    fun buildCompactionChunks(messages: List<ChatMessage>, maxChunkTokens: Int = 95_000): List<String> {
        val deduped = applyKeepLatestCodeToMessages(messages, 1)
        val chunks = mutableListOf<String>()
        var currentText = StringBuilder()
        var currentTokens = 0

        fun pushEntry(entry: String) {
            val entryTokens = StudioFormatUtils.estimateTokens(entry)
            if (entryTokens > maxChunkTokens) {
                if (currentText.isNotBlank()) {
                    chunks.add(currentText.toString().trim())
                    currentText = StringBuilder()
                    currentTokens = 0
                }
                val step = max(12_000, maxChunkTokens * 3)
                var pos = 0
                while (pos < entry.length) {
                    chunks.add(entry.substring(pos, min(entry.length, pos + step)).trim())
                    pos += step
                }
                return
            }
            if (currentTokens + entryTokens > maxChunkTokens && currentText.isNotEmpty()) {
                chunks.add(currentText.toString().trim())
                currentText = StringBuilder(entry)
                currentTokens = entryTokens
            } else {
                currentText.append(entry)
                currentTokens += entryTokens
            }
        }

        deduped.forEachIndexed { idx, m ->
            val speaker = if (m.role == "user") "USER" else "ASSISTANT"
            val attNotes = if (!m.attachments.isNullOrEmpty()) {
                "\n[Lampiran: ${m.attachments.joinToString(", ") { "${it.name} (${it.mimeType})" }}]"
            } else {
                ""
            }
            pushEntry("[Turn #${idx + 1} - $speaker]\n${m.content}$attNotes\n\n")
        }

        if (currentText.isNotBlank()) chunks.add(currentText.toString().trim())
        return chunks
    }
}

object UniversalChatImporter {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }

    private fun cleanModelName(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        return t.replace(Regex("^models/", RegexOption.IGNORE_CASE), "")
    }

    private fun extractTextFromParts(parts: JsonArray?): Pair<String, String> {
        if (parts == null) return "" to ""
        val textSb = StringBuilder()
        val thoughtSb = StringBuilder()
        for (el in parts) {
            val obj = el as? JsonObject ?: continue
            val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: continue
            val isThought = obj["thought"]?.jsonPrimitive?.booleanOrNull == true ||
                obj["isThought"]?.jsonPrimitive?.booleanOrNull == true
            if (isThought) thoughtSb.append(text) else textSb.append(text)
        }
        return textSb.toString() to thoughtSb.toString()
    }

    private fun parseGoogleAiStudioJson(obj: JsonObject, fallbackTitle: String): ParsedImportResult? {
        val chunks = (obj["chunkedPrompt"] as? JsonObject)?.get("chunks") as? JsonArray ?: return null
        val messages = mutableListOf<ChatMessage>()
        val pendingThought = StringBuilder()
        val now = System.currentTimeMillis()

        chunks.forEachIndexed { i, raw ->
            val c = raw as? JsonObject ?: return@forEachIndexed
            val roleRaw = c["role"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "user"
            val role = if (roleRaw == "model" || roleRaw == "assistant") "assistant" else "user"
            var text = c["text"]?.jsonPrimitive?.contentOrNull ?: ""
            var thought = ""
            val parts = c["parts"] as? JsonArray
            if (parts != null) {
                val (pText, pThought) = extractTextFromParts(parts)
                if (text.isEmpty()) text = pText
                thought = pThought
            }
            val isThoughtChunk = c["isThought"]?.jsonPrimitive?.booleanOrNull == true
            if (isThoughtChunk && role == "assistant") {
                if (pendingThought.isNotEmpty()) pendingThought.append('\n')
                pendingThought.append(text)
                return@forEachIndexed
            }

            val combinedThought = listOf(pendingThought.toString(), thought).filter { it.isNotBlank() }.joinToString("\n").trim()
            pendingThought.clear()

            if (text.isBlank() && combinedThought.isBlank()) return@forEachIndexed
            val prev = messages.lastOrNull()
            if (prev != null && prev.role == role && role == "assistant" && prev.content.isEmpty() && combinedThought.isNotEmpty()) {
                messages[messages.lastIndex] = prev.copy(
                    content = text,
                    thought = listOfNotNull(prev.thought, combinedThought).joinToString("\n"),
                )
                return@forEachIndexed
            }

            messages.add(
                ChatMessage(
                    id = StudioFormatUtils.generateId(),
                    role = role,
                    content = text.trim(),
                    thought = combinedThought.ifBlank { null },
                    createdAt = now + i,
                )
            )
        }

        if (pendingThought.isNotEmpty() && messages.lastOrNull()?.role == "assistant") {
            val last = messages.last()
            messages[messages.lastIndex] = last.copy(
                thought = listOfNotNull(last.thought, pendingThought.toString()).joinToString("\n")
            )
        }
        if (messages.isEmpty()) return null

        val runSettings = obj["runSettings"] as? JsonObject
        val sysObj = obj["systemInstruction"] as? JsonObject
        var sysText = sysObj?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
        if (sysText.isBlank()) {
            sysText = extractTextFromParts(sysObj?.get("parts") as? JsonArray).first
        }
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackTitle
        return ParsedImportResult(
            ok = true,
            sourceLabel = "Google AI Studio Drive JSON",
            title = title,
            model = cleanModelName(runSettings?.get("model")?.jsonPrimitive?.contentOrNull),
            sessionSystemInstruction = sysText.trim().ifBlank { null },
            messages = messages,
            estimatedTokens = StudioFormatUtils.estimateMessagesTokenTotal(messages),
        )
    }

    private fun parseChatGptMappingJson(obj: JsonObject, fallbackTitle: String): ParsedImportResult? {
        val mapping = obj["mapping"] as? JsonObject ?: return null
        val nodes = mapping.values.mapNotNull { it as? JsonObject }.sortedBy { node ->
            (node["message"] as? JsonObject)?.get("create_time")?.jsonPrimitive?.doubleOrNull ?: 0.0
        }
        val messages = mutableListOf<ChatMessage>()
        for (node in nodes) {
            val msg = node["message"] as? JsonObject ?: continue
            val authorRole = (msg["author"] as? JsonObject)?.get("role")?.jsonPrimitive?.contentOrNull
            if (authorRole != "user" && authorRole != "assistant") continue
            val parts = (msg["content"] as? JsonObject)?.get("parts") as? JsonArray ?: continue
            val text = parts.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                .joinToString("\n").trim()
            if (text.isEmpty()) continue
            val createTime = msg["create_time"]?.jsonPrimitive?.doubleOrNull
            messages.add(
                ChatMessage(
                    id = StudioFormatUtils.generateId(),
                    role = authorRole,
                    content = text,
                    createdAt = if (createTime != null) (createTime * 1000).toLong() else System.currentTimeMillis(),
                )
            )
        }
        if (messages.isEmpty()) return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackTitle
        return ParsedImportResult(
            ok = true,
            sourceLabel = "ChatGPT Export JSON",
            title = title,
            messages = messages,
            estimatedTokens = StudioFormatUtils.estimateMessagesTokenTotal(messages),
        )
    }

    private fun parseGenericMessagesArray(
        arr: JsonArray,
        sourceLabel: String,
        title: String,
        model: String? = null,
        sessionSystemInstruction: String? = null,
    ): ParsedImportResult? {
        val messages = mutableListOf<ChatMessage>()
        val now = System.currentTimeMillis()
        arr.forEachIndexed { idx, el ->
            val m = el as? JsonObject ?: return@forEachIndexed
            val roleRaw = m["role"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            if (roleRaw == "system") return@forEachIndexed
            val role = if (roleRaw == "assistant" || roleRaw == "model" || roleRaw == "ai") "assistant" else "user"
            var content = m["content"]?.jsonPrimitive?.contentOrNull
                ?: m["text"]?.jsonPrimitive?.contentOrNull
                ?: ""
            var thought = m["thought"]?.jsonPrimitive?.contentOrNull ?: ""
            val parts = m["parts"] as? JsonArray
            if (parts != null) {
                val (pText, pThought) = extractTextFromParts(parts)
                if (content.isBlank()) content = pText
                if (thought.isBlank()) thought = pThought
            }
            if (content.isBlank() && thought.isBlank()) return@forEachIndexed
            messages.add(
                ChatMessage(
                    id = StudioFormatUtils.generateId(),
                    role = role,
                    content = content.trim(),
                    thought = thought.trim().ifBlank { null },
                    model = cleanModelName(m["model"]?.jsonPrimitive?.contentOrNull),
                    createdAt = now + idx,
                )
            )
        }
        if (messages.isEmpty()) return null
        return ParsedImportResult(
            ok = true,
            sourceLabel = sourceLabel,
            title = title,
            model = model,
            sessionSystemInstruction = sessionSystemInstruction,
            messages = messages,
            estimatedTokens = StudioFormatUtils.estimateMessagesTokenTotal(messages),
        )
    }

    private fun parseMarkdownChat(raw: String, fallbackTitle: String): ParsedImportResult {
        val text = raw.replace("\r\n", "\n").trim()
        val titleMatch = Regex("^#\\s+(.+)$", RegexOption.MULTILINE).find(text)
        val extractedTitle = titleMatch?.groupValues?.get(1)?.trim() ?: fallbackTitle
        val roleHeaderRegex = Regex(
            """^(?:#{1,4}\s*|\*\*)(User|Pengguna|You|Assistant|Model|AI|Gemini|Claude)(?:\*\*)?:?\s*$""",
            setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE),
        )
        val matches = roleHeaderRegex.findAll(text).toList()
        val messages = mutableListOf<ChatMessage>()
        val now = System.currentTimeMillis()

        if (matches.isNotEmpty()) {
            for (i in matches.indices) {
                val curr = matches[i]
                val next = matches.getOrNull(i + 1)
                val start = curr.range.last + 1
                val end = next?.range?.first ?: text.length
                val body = text.substring(start, end).trim()
                if (body.isEmpty()) continue
                val label = curr.groupValues[1].lowercase()
                val role = if (label == "user" || label == "pengguna" || label == "you") "user" else "assistant"
                messages.add(
                    ChatMessage(
                        id = StudioFormatUtils.generateId(),
                        role = role,
                        content = body,
                        createdAt = now + i,
                    )
                )
            }
        }

        if (messages.isEmpty()) {
            messages.add(
                ChatMessage(
                    id = StudioFormatUtils.generateId(),
                    role = "user",
                    content = "[Konteks Referensi dari Dokumen Markdown]\n\n$text",
                    createdAt = now,
                )
            )
            messages.add(
                ChatMessage(
                    id = StudioFormatUtils.generateId(),
                    role = "assistant",
                    content = "Siap! Konteks dokumen di atas sudah saya pahami untuk sesi ini. Silakan lanjutkan pertanyaan atau instruksi berikutnya.",
                    createdAt = now + 1,
                )
            )
        }

        return ParsedImportResult(
            ok = true,
            sourceLabel = if (matches.isNotEmpty()) "Markdown Chat (.md)" else "Markdown Context (.md)",
            title = extractedTitle.take(64),
            messages = messages,
            estimatedTokens = StudioFormatUtils.estimateMessagesTokenTotal(messages),
        )
    }

    fun parseImportedChatContent(rawText: String, fileName: String = "Imported Chat"): ParsedImportResult {
        val trimmed = rawText.trim()
        val baseTitle = fileName.replace(Regex("\\.(json|md|txt)$", RegexOption.IGNORE_CASE), "").ifBlank { "Imported Chat" }
        if (trimmed.isEmpty()) {
            return ParsedImportResult(ok = false, error = "Konten masih kosong.")
        }

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return try {
                val parsed: JsonElement = json.parseToJsonElement(trimmed)
                when (parsed) {
                    is JsonArray -> parseGenericMessagesArray(parsed, "Gemini / Chat Array JSON", baseTitle)
                        ?: ParsedImportResult(ok = false, error = "Array JSON kosong atau tidak dikenali.")
                    is JsonObject -> {
                        parseGoogleAiStudioJson(parsed, baseTitle)
                            ?: (parsed["messages"] as? JsonArray)?.let { arr ->
                                parseGenericMessagesArray(
                                    arr,
                                    "Adam Studio / Chat JSON",
                                    parsed["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: baseTitle,
                                    cleanModelName(parsed["model"]?.jsonPrimitive?.contentOrNull),
                                    parsed["sessionSystemInstruction"]?.jsonPrimitive?.contentOrNull,
                                )
                            }
                            ?: (parsed["contents"] as? JsonArray)?.let { arr ->
                                parseGenericMessagesArray(
                                    arr,
                                    "Gemini API Contents JSON",
                                    baseTitle,
                                    cleanModelName(parsed["model"]?.jsonPrimitive?.contentOrNull),
                                )
                            }
                            ?: parseChatGptMappingJson(parsed, baseTitle)
                            ?: ParsedImportResult(
                                ok = false,
                                error = "Struktur JSON tidak dikenali. Pastikan berasal dari Google AI Studio, Adam Studio Export, ChatGPT, atau array { role, content }.",
                            )
                    }
                    else -> ParsedImportResult(ok = false, error = "Struktur JSON tidak dikenali.")
                }
            } catch (e: Exception) {
                ParsedImportResult(ok = false, error = "JSON tidak valid: ${e.message ?: "Syntax error"}")
            }
        }

        return parseMarkdownChat(trimmed, baseTitle)
    }
}
