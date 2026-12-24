package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

enum class SidebarFilter(val id: String, val label: String) {
    ALL("all", "Semua"),
    PINNED("pinned", "Pin"),
    EMERGENT("emergent", "Emergent"),
    REANIMATE("reanimate", "Reanimate"),
    HARNESS("harness", "Harness"),
    GITHUB("github", "GitHub"),
    CANVAS("canvas", "Canvas"),
}

enum class SidebarDateBucket(val label: String) {
    TODAY("Hari Ini"),
    YESTERDAY("Kemarin"),
    LAST_7_DAYS("7 Hari Terakhir"),
    THIS_MONTH("Bulan Ini"),
    OLDER("Lebih Lama"),
}

data class SearchSnippetMatch(
    val role: String, // user | assistant | repo
    val before: String,
    val match: String,
    val after: String,
)

data class DiffLine(
    val type: String, // same | add | remove
    val line: String,
    val oldLineNum: Int? = null,
    val newLineNum: Int? = null,
)

object StudioFormatUtils {
    fun generateId(): String = UUID.randomUUID().toString()

    fun parseUniqueApiKeys(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        raw.split(Regex("[\\r\\n,;]+")).forEach { part ->
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) seen.add(trimmed)
        }
        return seen.toList()
    }

    fun countApiKeys(raw: String): Int = parseUniqueApiKeys(raw).size

    fun normalizeGeminiBaseUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty().trimEnd('/')
        if (trimmed.isEmpty()) return com.adamstudio.workspace.data.model.AppSettings.DEFAULT_GEMINI_BASE_URL
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val withoutVersionSuffix = withScheme
            .replace(Regex("/v1(?:beta)?$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        return if (withoutVersionSuffix.equals("http:/", ignoreCase = true) ||
            withoutVersionSuffix.equals("https:/", ignoreCase = true) ||
            withoutVersionSuffix.isBlank()
        ) {
            com.adamstudio.workspace.data.model.AppSettings.DEFAULT_GEMINI_BASE_URL
        } else {
            withoutVersionSuffix
        }
    }

    fun estimateTokens(text: String?): Int {
        if (text.isNullOrEmpty()) return 0
        return max(1, ceil(text.length / 4.0).toInt())
    }

    fun estimateImageTokens(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 258
        if (width <= 384 && height <= 384) return 258
        val cols = ceil(width / 768.0).toInt()
        val rows = ceil(height / 768.0).toInt()
        return max(258, cols * rows * 258)
    }

    fun estimateAttachmentTokensLocal(
        kind: String,
        sizeBytes: Long,
        textContent: String? = null,
        width: Int = 0,
        height: Int = 0,
        durationSec: Int? = null,
    ): Int {
        return when (kind) {
            "text" -> max(1, ceil((textContent?.length ?: sizeBytes.toInt()) / 4.0).toInt())
            "image" -> estimateImageTokens(width, height)
            "video" -> max(263, ((durationSec ?: 5) * 263))
            "audio" -> max(32, ((durationSec ?: 5) * 32))
            else -> max(258, (sizeBytes / 1400.0).roundToInt())
        }
    }

    fun estimateMessagesTokenTotal(messages: List<ChatMessage>): Int {
        return messages.sumOf { msg ->
            val attTokens = msg.attachments.orEmpty().sumOf { it.tokenCount ?: 0 }
            val vtTokens = msg.visualTarget?.let { estimateTokens(it.outerHtml) } ?: 0
            estimateTokens(msg.content) + attTokens + vtTokens
        }
    }

    fun getDateBucket(timestamp: Long): SidebarDateBucket {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfToday = cal.timeInMillis
        val startOfYesterday = startOfToday - 86_400_000L
        val startOf7Days = startOfToday - 6L * 86_400_000L
        val monthCal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfMonth = monthCal.timeInMillis

        return when {
            timestamp >= startOfToday -> SidebarDateBucket.TODAY
            timestamp >= startOfYesterday -> SidebarDateBucket.YESTERDAY
            timestamp >= startOf7Days -> SidebarDateBucket.LAST_7_DAYS
            timestamp >= startOfMonth -> SidebarDateBucket.THIS_MONTH
            else -> SidebarDateBucket.OLDER
        }
    }

    fun formatRelativeShort(ts: Long): String {
        val diffMin = ((System.currentTimeMillis() - ts) / 60_000L).toInt()
        if (diffMin < 1) return "baru"
        if (diffMin < 60) return "${diffMin}m"
        val diffHr = diffMin / 60
        if (diffHr < 24) return "${diffHr}j"
        val diffDay = diffHr / 24
        if (diffDay < 7) return "${diffDay}h"
        return SimpleDateFormat("d MMM", Locale.forLanguageTag("id-ID")).format(Date(ts))
    }

    fun shortModelTag(modelId: String): String = when (modelId) {
        "gemini-helium" -> "He"
        "gemini-4-hydrogen" -> "H4"
        "gemini-3.8-flash" -> "3.8F"
        else -> modelId
            .replace(Regex("^models/", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^gemini-", RegexOption.IGNORE_CASE), "")
            .take(8)
    }

    fun formatCompactTokens(tokens: Int): String = when {
        tokens >= 1_000_000 -> "${"%.1f".format(tokens / 1_000_000.0)}M"
        tokens >= 1_000 -> "${"%.1f".format(tokens / 1_000.0)}k"
        else -> tokens.toString()
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1_048_576L -> "${"%.1f".format(bytes / 1_048_576.0)} MB"
        bytes >= 1_024L -> "${"%.1f".format(bytes / 1_024.0)} KB"
        else -> "$bytes B"
    }

    fun formatDuration(seconds: Int?): String {
        if (seconds == null || seconds <= 0) return ""
        val mins = seconds / 60
        val secs = seconds % 60
        return "$mins:${secs.toString().padStart(2, '0')}"
    }

    fun formatCooldownRemaining(seconds: Int): String = when {
        seconds <= 0 -> ""
        seconds >= 3_600 -> "${seconds / 3_600}j${((seconds % 3_600) / 60).takeIf { it > 0 }?.let { " ${it}m" }.orEmpty()}"
        seconds >= 60 -> "${seconds / 60}m"
        else -> "${seconds}s"
    }

    private val CONV_HAS_CANVAS_REGEX = Regex(
        "```(?:html|htm|svg|mermaid|reanimate|remotion|[a-z]+\\n[\\s\\S]{150,})",
        RegexOption.IGNORE_CASE,
    )

    fun convHasCanvas(conv: Conversation): Boolean {
        return conv.messages.any {
            it.role == "assistant" && it.content.contains("```") && CONV_HAS_CANVAS_REGEX.containsMatchIn(it.content)
        }
    }

    fun convIsEmergent(conv: Conversation): Boolean {
        return conv.builderMode == BuilderMode.EMERGENT ||
            (conv.builderMode != BuilderMode.HARNESS_BUILDER && conv.workspace?.files?.isNotEmpty() == true)
    }

    fun convIsReanimate(conv: Conversation): Boolean = conv.builderMode == BuilderMode.REANIMATE

    fun convIsHarnessBuilder(conv: Conversation): Boolean = conv.builderMode == BuilderMode.HARNESS_BUILDER

    fun convHasGitHub(conv: Conversation): Boolean = conv.githubProject != null

    fun extractSearchSnippet(conv: Conversation, rawQuery: String): SearchSnippetMatch? {
        val q = rawQuery.trim()
        if (q.isEmpty()) return null
        val qLower = q.lowercase()

        for (i in conv.messages.indices.reversed()) {
            val msg = conv.messages[i]
            if (msg.content.isBlank()) continue
            val clean = msg.content.replace(Regex("\\s+"), " ").trim()
            val idx = clean.lowercase().indexOf(qLower)
            if (idx >= 0) {
                val start = max(0, idx - 26)
                val end = minOf(clean.length, idx + q.length + 44)
                val before = (if (start > 0) "…" else "") + clean.substring(start, idx)
                val match = clean.substring(idx, idx + q.length)
                val after = clean.substring(idx + q.length, end) + (if (end < clean.length) "…" else "")
                return SearchSnippetMatch(role = msg.role, before = before, match = match, after = after)
            }
        }

        conv.githubProject?.let { gh ->
            val repoLabel = "${gh.owner}/${gh.repo}"
            val idx = repoLabel.lowercase().indexOf(qLower)
            if (idx >= 0) {
                return SearchSnippetMatch(
                    role = "repo",
                    before = repoLabel.substring(0, idx),
                    match = repoLabel.substring(idx, idx + q.length),
                    after = repoLabel.substring(idx + q.length),
                )
            }
        }
        return null
    }

    fun findMatchedMessageId(conv: Conversation, rawQuery: String): String? {
        val qLower = rawQuery.trim().lowercase()
        if (qLower.isEmpty()) return null
        for (i in conv.messages.indices.reversed()) {
            val msg = conv.messages[i]
            if (msg.content.contains(qLower, ignoreCase = true) ||
                msg.thought?.contains(qLower, ignoreCase = true) == true
            ) {
                return msg.id
            }
        }
        return null
    }

    fun computeLineDiff(oldText: String, newText: String): List<DiffLine> {
        val oldLines = oldText.split('\n')
        val newLines = newText.split('\n')

        if (oldLines.size.toLong() * newLines.size.toLong() > 450_000L) {
            val result = mutableListOf<DiffLine>()
            val maxLen = max(oldLines.size, newLines.size)
            for (i in 0 until maxLen) {
                when {
                    i < oldLines.size && i < newLines.size -> {
                        if (oldLines[i] == newLines[i]) {
                            result.add(DiffLine("same", newLines[i], i + 1, i + 1))
                        } else {
                            result.add(DiffLine("remove", oldLines[i], oldLineNum = i + 1))
                            result.add(DiffLine("add", newLines[i], newLineNum = i + 1))
                        }
                    }
                    i < oldLines.size -> result.add(DiffLine("remove", oldLines[i], oldLineNum = i + 1))
                    i < newLines.size -> result.add(DiffLine("add", newLines[i], newLineNum = i + 1))
                }
            }
            return result
        }

        val m = oldLines.size
        val n = newLines.size
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val diff = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                oldLines[i] == newLines[j] -> {
                    diff.add(DiffLine("same", oldLines[i], i + 1, j + 1))
                    i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    diff.add(DiffLine("remove", oldLines[i], oldLineNum = i + 1))
                    i++
                }
                else -> {
                    diff.add(DiffLine("add", newLines[j], newLineNum = j + 1))
                    j++
                }
            }
        }
        while (i < m) {
            diff.add(DiffLine("remove", oldLines[i], oldLineNum = i + 1))
            i++
        }
        while (j < n) {
            diff.add(DiffLine("add", newLines[j], newLineNum = j + 1))
            j++
        }
        return diff
    }
}
