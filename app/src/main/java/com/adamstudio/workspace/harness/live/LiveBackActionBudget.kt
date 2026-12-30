package com.adamstudio.workspace.harness.live

/**
 * Per-user-command execution budget for `global_action("back")`.
 *
 * Enforces the mandatory invariant:
 * - Every single user command gets **strictly `1` back press by default**.
 * - Higher budgets (`2..5`) are unlocked **only** when the user explicitly states a repeat count
 *   (e.g., `"kembali dua kali"`, `"back 2x"`, `"mundur 3 kali"`, `"go back twice"`).
 * - Because budget state is keyed by user command lifecycle (not model turn completion),
 *   a single `"kembali"` command can never fire 2x/3x across fast-path + cloud echo,
 *   same-batch duplicates, or multi-turn `observe -> back -> observe -> back` loops.
 */
class LiveBackActionBudget(
    private val defaultClock: () -> Long = { System.currentTimeMillis() },
) {
    data class BudgetDecision(
        val allowed: Boolean,
        val used: Int,
        val maxAllowed: Int,
        val commandId: Long,
    )

    private val lock = Any()
    private var commandId: Long = 0L
    private var activeCommandTranscriptId: String? = null
    private var activeCommandNorm: String = ""
    private var activeCommandStartedAtMs: Long = 0L
    private var allowedCount: Int = 1
    private var executedCount: Int = 0
    private var lastBackExecutedAtMs: Long = 0L

    /**
     * Registers a new user utterance boundary. Interim/final updates belonging to the same
     * transcript bubble or identical duplicate finalizations keep the current consumed count
     * intact so split-transcript races cannot reset the budget back to 0.
     */
    fun onUserUtterance(
        utterance: String,
        transcriptId: String? = null,
        isFinal: Boolean = true,
        nowMs: Long = defaultClock(),
    ): Long = synchronized(lock) {
        val norm = LiveFastCommandRouter.normalizeUtterance(utterance)
        if (norm.isEmpty()) return@synchronized commandId

        val parsedCount = parseRequestedBackCount(norm)
        val sameBubble = transcriptId != null && transcriptId == activeCommandTranscriptId
        val isIdenticalFinalization = !sameBubble &&
            activeCommandNorm.isNotEmpty() &&
            norm == activeCommandNorm &&
            (nowMs - activeCommandStartedAtMs) <= DUPLICATE_UTTERANCE_MERGE_WINDOW_MS &&
            isFinal &&
            !isExplicitRepeatFollowUp(norm)

        // When the same speech bubble extends from interim ("kembali") to final ("kembali dua kali"),
        // raise allowedCount only if the user explicitly specified a higher count — NEVER reset used.
        if (sameBubble || isIdenticalFinalization) {
            if (transcriptId != null) activeCommandTranscriptId = transcriptId
            activeCommandNorm = norm
            if (parsedCount > allowedCount) {
                allowedCount = parsedCount
            }
            return@synchronized commandId
        }

        commandId += 1L
        activeCommandTranscriptId = transcriptId
        activeCommandNorm = norm
        activeCommandStartedAtMs = nowMs
        allowedCount = parsedCount
        executedCount = 0
        commandId
    }

    /**
     * Attempts to consume 1 slot from the current command's back budget.
     * Call [releaseOnFailure] if the underlying Android `GLOBAL_ACTION_BACK` call returned `ok=false`.
     */
    fun tryConsume(nowMs: Long = defaultClock()): BudgetDecision = synchronized(lock) {
        if (executedCount >= allowedCount) {
            return@synchronized BudgetDecision(
                allowed = false,
                used = executedCount,
                maxAllowed = allowedCount,
                commandId = commandId,
            )
        }
        executedCount += 1
        lastBackExecutedAtMs = nowMs
        BudgetDecision(
            allowed = true,
            used = executedCount,
            maxAllowed = allowedCount,
            commandId = commandId,
        )
    }

    /**
     * Releases 1 consumed slot if the OS call failed before navigating back, so a legitimate
     * retry can still satisfy the user's single back command.
     */
    fun releaseOnFailure(forCommandId: Long? = null) = synchronized(lock) {
        if (forCommandId != null && forCommandId != commandId) return@synchronized
        if (executedCount > 0) {
            executedCount -= 1
        }
    }

    fun wasBackExecutedRecently(
        windowMs: Long = DEFAULT_RECENT_BACK_WINDOW_MS,
        nowMs: Long = defaultClock(),
    ): Boolean = synchronized(lock) {
        lastBackExecutedAtMs > 0L && (nowMs - lastBackExecutedAtMs) <= windowMs
    }

    fun snapshot(): BudgetDecision = synchronized(lock) {
        BudgetDecision(
            allowed = executedCount < allowedCount,
            used = executedCount,
            maxAllowed = allowedCount,
            commandId = commandId,
        )
    }

    fun reset() = synchronized(lock) {
        commandId = 0L
        activeCommandTranscriptId = null
        activeCommandNorm = ""
        activeCommandStartedAtMs = 0L
        allowedCount = 1
        executedCount = 0
        lastBackExecutedAtMs = 0L
    }

    companion object {
        const val MIN_BACK_COUNT = 1
        const val MAX_BACK_COUNT = 5
        const val DEFAULT_RECENT_BACK_WINDOW_MS = 2_000L
        private const val DUPLICATE_UTTERANCE_MERGE_WINDOW_MS = 4_000L

        private val NUMBER_WORDS_TO_INT = mapOf(
            "1" to 1, "satu" to 1, "se" to 1, "sekali" to 1, "once" to 1, "one" to 1,
            "2" to 2, "dua" to 2, "two" to 2, "twice" to 2,
            "3" to 3, "tiga" to 3, "three" to 3, "thrice" to 3,
            "4" to 4, "empat" to 4, "four" to 4,
            "5" to 5, "lima" to 5, "five" to 5,
        )

        private val BACK_CORE_TERMS = setOf("kembali", "back", "mundur", "balik")

        private val DIGIT_MULTIPLIER_REGEX = Regex(
            """\b([1-5])\s*(?:x|kali|times?)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val WORD_MULTIPLIER_REGEX = Regex(
            """\b(satu|dua|tiga|empat|lima|one|two|three|four|five)\s+(?:kali|x|times?)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val STANDALONE_REPEAT_REGEX = Regex(
            """\b(sekali|once|twice|thrice)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val BACK_FILLER_TOKENS = setOf(
            "kembali", "back", "mundur", "balik", "go", "ke", "belakang",
            "halaman", "sebelumnya", "layar", "menu", "previous", "page",
            "tolong", "coba", "dong", "deh", "ya", "yuk", "aja", "saja", "dulu",
            "pencet", "tekan", "klik", "ketuk", "tap", "press", "tombol", "button",
            "sekali", "once", "twice", "thrice", "kali", "x", "time", "times",
            "1", "2", "3", "4", "5", "satu", "dua", "tiga", "empat", "lima",
            "one", "two", "three", "four", "five",
            "1x", "2x", "3x", "4x", "5x", "di", "nya", "sini", "itu", "ini",
        )

        private val NON_SYSTEM_BACK_TARGETS = setOf(
            "home", "beranda", "atas", "bawah", "top", "bottom", "awal", "utama", "depan",
            "aplikasi", "app", "chrome", "browser", "whatsapp", "instagram", "youtube", "tiktok",
        )

        private fun isExplicitRepeatFollowUp(norm: String): Boolean {
            return norm.contains("lagi") || norm.contains("again")
        }

        /**
         * Parses an explicit back repeat count from a normalized/raw user utterance.
         * Returns `1` unless the user explicitly specified a count (`2x`, `dua kali`, `twice`, etc.)
         * paired with a back/navigation intent.
         */
        fun parseRequestedBackCount(rawUtterance: String): Int {
            val norm = LiveFastCommandRouter.normalizeUtterance(rawUtterance)
            if (norm.isEmpty()) return MIN_BACK_COUNT
            val words = norm.split(' ').filter { it.isNotBlank() }
            if (words.none { it in BACK_CORE_TERMS }) return MIN_BACK_COUNT

            // Support compact forms like "back 2x" or "kembali 3x" directly.
            val compactX = Regex("""\b([1-5])x\b""").find(norm)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (compactX != null) return compactX.coerceIn(MIN_BACK_COUNT, MAX_BACK_COUNT)

            val digitMul = DIGIT_MULTIPLIER_REGEX.find(norm)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (digitMul != null) return digitMul.coerceIn(MIN_BACK_COUNT, MAX_BACK_COUNT)

            val wordMul = WORD_MULTIPLIER_REGEX.find(norm)?.groupValues?.getOrNull(1)?.lowercase()
            if (wordMul != null) {
                NUMBER_WORDS_TO_INT[wordMul]?.let { return it.coerceIn(MIN_BACK_COUNT, MAX_BACK_COUNT) }
            }

            val standalone = STANDALONE_REPEAT_REGEX.find(norm)?.groupValues?.getOrNull(1)?.lowercase()
            if (standalone != null) {
                NUMBER_WORDS_TO_INT[standalone]?.let { return it.coerceIn(MIN_BACK_COUNT, MAX_BACK_COUNT) }
            }

            return MIN_BACK_COUNT
        }

        /**
         * Recognizes natural single-step back commands without forcing an exact 5-word dictionary match
         * (e.g., `"kembali dong"`, `"pencet tombol back"`, `"kembali sekali"`, `"kembali dulu"`),
         * while rejecting compound instructions (`"kembali lalu buka..."`) and non-back destinations
         * (`"kembali ke home"`, `"kembali ke atas"`).
         */
        fun isPureBackCommand(normalized: String): Boolean {
            val norm = normalized.trim().lowercase()
            if (norm.isEmpty()) return false
            if (LiveFastCommandRouter.isCompoundUtterance(norm)) return false
            val words = norm.split(' ').filter { it.isNotBlank() }
            if (words.isEmpty() || words.size > 7) return false
            if (words.none { it in BACK_CORE_TERMS }) return false
            if (words.any { it in NON_SYSTEM_BACK_TARGETS }) return false
            if (words.any { it !in BACK_FILLER_TOKENS }) return false
            return true
        }
    }
}
