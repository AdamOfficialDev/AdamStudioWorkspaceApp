package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry

/**
 * Per-user-command navigation brain & execution budget for `global_action("back")`.
 *
 * Separates three distinct user intents across EVERY Android app (zero app hardcoding):
 * 1. [BackIntentMode.SINGLE_STEP] — Default (`"kembali"`, `"back"`, `"mundur"`): strictly `1` back press
 *    so the model can never blindly fire 2x/3x when asked to go back once.
 * 2. [BackIntentMode.EXPLICIT_COUNT] — User explicitly asked for a repeat count (`"kembali dua kali"`,
 *    `"back 3x"`, `"go back twice"`): allows strictly `N` (`1..MAX_BACK_COUNT`) presses.
 * 3. [BackIntentMode.RETURN_TO_APP_ROOT] — User explicitly asked to return to the current app's root/main/chat
 *    screen (e.g., `"kembali ke halaman awal TikTok"`, `"balik ke halaman chat WhatsApp"`,
 *    `"kembali ke menu utama"`): unlocks a safe bounded loop (`backRootReturnMaxSteps`) guarded by live
 *    state verification (root detection, package equality, exit-dialog stop, stuck detection).
 *
 * Follow-ups containing `"lagi"` / `"sekali lagi"` / `"again"` always start a fresh command boundary
 * so they are never swallowed by the duplicate-utterance merge window.
 */
class LiveBackActionBudget(
    private val defaultClock: () -> Long = { System.currentTimeMillis() },
) {
    enum class BackIntentMode {
        SINGLE_STEP,
        EXPLICIT_COUNT,
        RETURN_TO_APP_ROOT,
    }

    data class BackIntent(
        val mode: BackIntentMode,
        val maxAllowed: Int,
        val targetHint: String = "",
    )

    data class BudgetDecision(
        val allowed: Boolean,
        val used: Int,
        val maxAllowed: Int,
        val commandId: Long,
        val mode: BackIntentMode = BackIntentMode.SINGLE_STEP,
        val targetHint: String = "",
    )

    private val lock = Any()
    private var commandId: Long = 0L
    private var activeCommandTranscriptId: String? = null
    private var activeCommandNorm: String = ""
    private var activeCommandStartedAtMs: Long = 0L
    private var activeMode: BackIntentMode = BackIntentMode.SINGLE_STEP
    private var activeTargetHint: String = ""
    private var allowedCount: Int = 1
    private var executedCount: Int = 0
    private var lastBackExecutedAtMs: Long = 0L
    private var rootReachedForCommand: Boolean = false

    /**
     * Registers a new user utterance boundary. Interim/final updates belonging to the same
     * transcript bubble or identical non-repeat duplicate finalizations keep the current consumed count
     * intact so split-transcript races cannot reset the budget back to 0.
     *
     * Explicit repeat follow-ups (e.g. `"back lagi"`, `"sekali lagi"`, `"go back again"`) on a
     * new bubble or after a short gap ALWAYS start a fresh command boundary.
     */
    fun onUserUtterance(
        utterance: String,
        transcriptId: String? = null,
        isFinal: Boolean = true,
        nowMs: Long = defaultClock(),
    ): Long = synchronized(lock) {
        val norm = LiveFastCommandRouter.normalizeUtterance(utterance)
        if (norm.isEmpty()) return@synchronized commandId

        val intent = parseBackIntent(norm)
        val sameBubble = transcriptId != null && transcriptId == activeCommandTranscriptId
        val isRepeatFollowUp = isExplicitRepeatFollowUp(norm)
        val isForceOrUnstuck = isExplicitForceBackOrUnstuckPhrase(norm)
        val isIdenticalFinalization = !sameBubble &&
            !isRepeatFollowUp &&
            !isForceOrUnstuck &&
            activeCommandNorm.isNotEmpty() &&
            norm == activeCommandNorm &&
            (nowMs - activeCommandStartedAtMs) <= DUPLICATE_UTTERANCE_MERGE_WINDOW_MS &&
            isFinal

        // Same speech bubble extending from interim ("kembali") to final ("kembali dua kali" or
        // "kembali ke halaman awal..."): upgrade budget/mode only if higher — NEVER reset used.
        if (sameBubble || isIdenticalFinalization) {
            if (transcriptId != null) activeCommandTranscriptId = transcriptId
            activeCommandNorm = norm
            if (intent.maxAllowed > allowedCount) {
                allowedCount = intent.maxAllowed
                activeMode = intent.mode
                activeTargetHint = intent.targetHint
                rootReachedForCommand = false
            } else if (intent.mode == BackIntentMode.RETURN_TO_APP_ROOT && activeMode != BackIntentMode.RETURN_TO_APP_ROOT) {
                activeMode = intent.mode
                activeTargetHint = intent.targetHint
                allowedCount = maxOf(allowedCount, intent.maxAllowed)
                rootReachedForCommand = false
            }
            return@synchronized commandId
        }

        val shouldPreserveActiveRootReturn = activeMode == BackIntentMode.RETURN_TO_APP_ROOT &&
            intent.mode == BackIntentMode.SINGLE_STEP &&
            shouldPreserveRootReturnOnFollowUp(norm)
        if (shouldPreserveActiveRootReturn) {
            commandId += 1L
            activeCommandTranscriptId = transcriptId
            activeCommandNorm = norm
            activeCommandStartedAtMs = nowMs
            allowedCount = maxOf(allowedCount, ROOT_RETURN_MAX_STEPS)
            if (isForceOrUnstuck) {
                executedCount = 0
                rootReachedForCommand = false
            }
            return@synchronized commandId
        }

        commandId += 1L
        activeCommandTranscriptId = transcriptId
        activeCommandNorm = norm
        activeCommandStartedAtMs = nowMs
        if (isForceOrUnstuck && intent.mode == BackIntentMode.SINGLE_STEP && activeMode == BackIntentMode.RETURN_TO_APP_ROOT) {
            activeMode = BackIntentMode.RETURN_TO_APP_ROOT
            allowedCount = maxOf(allowedCount, ROOT_RETURN_MAX_STEPS)
        } else {
            activeMode = intent.mode
            activeTargetHint = intent.targetHint
            allowedCount = intent.maxAllowed
        }
        executedCount = 0
        rootReachedForCommand = false
        commandId
    }

    /**
     * Attempts to consume 1 slot from the current command's back budget.
     * Call [releaseOnFailure] if the underlying Android `GLOBAL_ACTION_BACK` call returned `ok=false`.
     */
    fun tryConsume(nowMs: Long = defaultClock()): BudgetDecision = synchronized(lock) {
        if (rootReachedForCommand || executedCount >= allowedCount) {
            return@synchronized BudgetDecision(
                allowed = false,
                used = executedCount,
                maxAllowed = allowedCount,
                commandId = commandId,
                mode = activeMode,
                targetHint = activeTargetHint,
            )
        }
        executedCount += 1
        lastBackExecutedAtMs = nowMs
        BudgetDecision(
            allowed = true,
            used = executedCount,
            maxAllowed = allowedCount,
            commandId = commandId,
            mode = activeMode,
            targetHint = activeTargetHint,
        )
    }

    /**
     * Closes the active [BackIntentMode.RETURN_TO_APP_ROOT] command immediately once the root
     * screen has been verified so no extra back press can escape the app.
     */
    fun markRootReached(forCommandId: Long? = null) = synchronized(lock) {
        if (forCommandId != null && forCommandId != commandId) return@synchronized
        rootReachedForCommand = true
    }

    fun isRootReturnActive(): Boolean = synchronized(lock) {
        activeMode == BackIntentMode.RETURN_TO_APP_ROOT && !rootReachedForCommand
    }

    fun activeMode(): BackIntentMode = synchronized(lock) { activeMode }

    /**
     * Releases 1 consumed slot if the OS call failed before navigating back, so a legitimate
     * retry can still satisfy the user's back command.
     */
    fun releaseOnFailure(forCommandId: Long? = null) = synchronized(lock) {
        if (forCommandId != null && forCommandId != commandId) return@synchronized
        if (executedCount > 0) {
            executedCount -= 1
        }
    }

    /**
     * Explicitly unlocks the back budget when the user corrects a wrong turn, forces a retry,
     * or asks to keep going back to the app's home screen after a premature stop.
     */
    fun reopenForUserCorrection(
        promoteToRootReturn: Boolean = false,
        targetHint: String = "",
        nowMs: Long = defaultClock(),
    ): Long = synchronized(lock) {
        commandId += 1L
        activeCommandStartedAtMs = nowMs
        rootReachedForCommand = false
        executedCount = 0
        if (promoteToRootReturn) {
            activeMode = BackIntentMode.RETURN_TO_APP_ROOT
            allowedCount = maxOf(ROOT_RETURN_MAX_STEPS, minOf(8, MAX_BACK_COUNT))
            if (targetHint.isNotBlank()) activeTargetHint = targetHint
        } else {
            allowedCount = maxOf(allowedCount, MIN_BACK_COUNT)
        }
        commandId
    }

    fun wasBackExecutedRecently(
        windowMs: Long = DEFAULT_RECENT_BACK_WINDOW_MS,
        nowMs: Long = defaultClock(),
    ): Boolean = synchronized(lock) {
        lastBackExecutedAtMs > 0L && (nowMs - lastBackExecutedAtMs) <= windowMs
    }

    fun snapshot(): BudgetDecision = synchronized(lock) {
        BudgetDecision(
            allowed = !rootReachedForCommand && executedCount < allowedCount,
            used = executedCount,
            maxAllowed = allowedCount,
            commandId = commandId,
            mode = activeMode,
            targetHint = activeTargetHint,
        )
    }

    fun reset() = synchronized(lock) {
        commandId = 0L
        activeCommandTranscriptId = null
        activeCommandNorm = ""
        activeCommandStartedAtMs = 0L
        activeMode = BackIntentMode.SINGLE_STEP
        activeTargetHint = ""
        allowedCount = 1
        executedCount = 0
        lastBackExecutedAtMs = 0L
        rootReachedForCommand = false
    }

    companion object {
        val MIN_BACK_COUNT: Int get() = LiveConfigRegistry.tuning.backMinCount
        val MAX_BACK_COUNT: Int get() = LiveConfigRegistry.tuning.backMaxCount
        val ROOT_RETURN_MAX_STEPS: Int get() = LiveConfigRegistry.tuning.backRootReturnMaxSteps.coerceIn(2, MAX_BACK_COUNT)
        val DEFAULT_RECENT_BACK_WINDOW_MS: Long get() = LiveConfigRegistry.tuning.backRecentWindowMs
        private val DUPLICATE_UTTERANCE_MERGE_WINDOW_MS: Long get() = LiveConfigRegistry.tuning.backDuplicateMergeWindowMs

        private val NUMBER_WORDS_TO_INT: Map<String, Int>
            get() = LiveConfigRegistry.lexiconConfig.backNumberWords

        private val BACK_CORE_TERMS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.backCoreTerms.toSet()

        private val DIGIT_MULTIPLIER_REGEX = Regex(
            """\b(10|[1-9])\s*(?:x|kali|times?)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val WORD_MULTIPLIER_REGEX = Regex(
            """\b(satu|dua|tiga|empat|lima|enam|tujuh|delapan|sembilan|sepuluh|one|two|three|four|five|six|seven|eight|nine|ten)\s+(?:kali|x|times?)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val STANDALONE_REPEAT_REGEX = Regex(
            """\b(sekali|once|twice|thrice)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val BACK_FILLER_TOKENS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.backFillerTokens.toSet()

        private val NON_SYSTEM_BACK_TARGETS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.nonSystemBackTargets.toSet()

        private val DEFAULT_ROOT_RETURN_TOKENS = setOf(
            "awal", "utama", "beranda", "depan", "root", "main", "home", "feed", "fyp",
            "chat", "chats", "obrolan", "daftar chat", "halaman utama", "halaman awal",
            "layar utama", "menu utama", "tab utama", "first page", "start page", "main page",
            "main screen", "home screen", "top level",
        )

        private val ROOT_RETURN_TARGET_TOKENS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.backRootReturnTargetTokens
                .takeIf { it.isNotEmpty() }
                ?.toSet()
                ?: DEFAULT_ROOT_RETURN_TOKENS

        private val DEFAULT_REPEAT_FOLLOW_UP_TERMS = setOf(
            "lagi", "again", "once more", "one more", "sekali lagi", "terus",
        )

        private val REPEAT_FOLLOW_UP_TERMS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.backRepeatFollowUpTerms
                .takeIf { it.isNotEmpty() }
                ?.toSet()
                ?: DEFAULT_REPEAT_FOLLOW_UP_TERMS

        private val OS_HOME_QUALIFIERS = setOf(
            "hp", "ponsel", "android", "launcher", "desktop", "phone", "device",
        )

        private val SCROLL_TOP_EXCLUSIONS = listOf(
            "ke atas", "paling atas", "ke bawah", "paling bawah", "top of", "scroll", "gulir",
        )

        private val REPEAT_NEGATION_OR_CONDITIONAL_TERMS = setOf(
            "jangan", "kalau", "jika", "bila", "tidak", "gak", "nggak", "ndak",
            "don't", "dont", "never", "if", "when", "kecuali", "unless",
        )

        private val SPECIFIC_ITEM_TARGET_TOKENS = setOf(
            "chat", "chats", "obrolan", "pesan", "profil", "profile", "dm", "inbox",
        )

        private val GENERIC_ROOT_TRAILING_QUALIFIERS = setOf(
            "aplikasi", "app", "ini", "itu", "nya", "dong", "ya", "deh", "lah", "nih",
            "aja", "saja", "dulu", "sekarang", "cepat", "cepet", "please", "now", "lagi",
            "whatsapp", "wa", "tiktok", "instagram", "ig", "youtube", "yt", "telegram",
            "tg", "facebook", "fb", "twitter", "x", "threads", "shopee", "tokopedia",
            "gojek", "grab", "chrome", "browser", "awal", "utama", "depan", "home",
            "page", "screen", "halaman", "layar", "menu", "tab", "list", "daftar",
        )

        private val FORCE_BACK_UNSTUCK_PHRASES = listOf(
            "kok belum kembali", "kok belum balik", "masih belum kembali", "masih belum balik",
            "belum kembali", "belum balik", "paksa kembali", "paksa back", "tetap kembali",
            "ulangi kembali", "ulang kembali", "kembaliin lagi", "balikin lagi",
            "not back yet", "force back", "go back anyway", "keep going back",
        )

        private val NEGATED_OS_HOME_PREFIXES = setOf("bukan", "jangan", "tidak", "gak", "nggak", "not", "no", "don't", "dont")

        private val SECOND_ACTION_CLAUSE_VERBS = setOf(
            "buka", "bukain", "klik", "ketuk", "tap", "pencet", "tekan", "cari", "search",
            "scroll", "geser", "kirim", "send", "hapus", "tutup", "open", "click", "type", "ketik",
        )

        private val ROOT_PRESERVE_FOLLOW_UP_PHRASES = listOf(
            "kok diam", "kok diem", "kok belum", "masih belum", "belum jalan", "belum gerak",
            "salah", "bukan itu", "bukan di situ", "bukan disitu", "lanjut", "lanjutin",
            "terus", "ulangi", "ulang", "coba lagi", "gas", "paksa", "jangan nanya",
            "gak usah nanya", "tidak usah nanya", "langsung aja", "why silent", "continue",
            "keep going", "try again", "retry", "wrong", "not there", "go on",
        )

        private val NEW_NON_BACK_COMMAND_VERBS = setOf(
            "buka", "bukain", "open", "klik", "ketuk", "tap", "pencet", "tekan", "click",
            "scroll", "geser", "gulir", "cari", "search", "ketik", "tulis", "type",
            "tutup", "close", "kirim", "send", "hapus", "delete", "nyalain", "matikan",
            "aktifkan", "nonaktifkan", "turn", "alarm", "timer", "volume", "senter",
        )

        fun shouldPreserveRootReturnOnFollowUp(norm: String): Boolean {
            if (norm.isEmpty()) return false
            if (isExplicitForceBackOrUnstuckPhrase(norm)) return true
            val words = norm.split(' ').filter { it.isNotBlank() }
            val hasBackCore = words.any { it in BACK_CORE_TERMS }
            if (hasBackCore) return false
            if (words.any { it in NEW_NON_BACK_COMMAND_VERBS }) return false
            if (words.size <= 3 && words.any { it == "lagi" || it == "again" }) return true
            return ROOT_PRESERVE_FOLLOW_UP_PHRASES.any { norm.contains(it) }
        }

        fun isExplicitForceBackOrUnstuckPhrase(norm: String): Boolean {
            if (norm.isEmpty()) return false
            return FORCE_BACK_UNSTUCK_PHRASES.any { norm.contains(it) }
        }

        private fun hasUnnegatedOsHomeQualifier(words: List<String>): Boolean {
            for (i in words.indices) {
                if (words[i] !in OS_HOME_QUALIFIERS) continue
                val start = (i - 5).coerceAtLeast(0)
                val negatedBefore = (start until i).any { words[it] in NEGATED_OS_HOME_PREFIXES }
                if (!negatedBefore) return true
            }
            return false
        }

        private fun hasSecondActionClause(norm: String): Boolean {
            if (!LiveFastCommandRouter.isCompoundUtterance(norm)) return false
            val words = norm.split(' ').filter { it.isNotBlank() }
            val compoundMarkers = listOf("lalu", "kemudian", "habis", "setelah", "terus", "then", "after", "and")
            val markerIdx = words.indexOfFirst { it in compoundMarkers }
            if (markerIdx < 0) return true
            val after = words.drop(markerIdx + 1)
            if (after.isEmpty()) return false
            // Allow "kembali terus ke halaman awal" / "kembali ke halaman awal terus" without downgrading.
            return after.any { it in SECOND_ACTION_CLAUSE_VERBS }
        }

        fun isExplicitRepeatFollowUp(norm: String): Boolean {
            if (norm.isEmpty()) return false
            val words = norm.split(' ').filter { it.isNotBlank() }
            if (words.isEmpty()) return false
            // Never treat conditional/negated sentences ("kalau salah balik lagi", "jangan keluar lagi")
            // as fresh repeat back commands.
            if (words.any { it in REPEAT_NEGATION_OR_CONDITIONAL_TERMS }) return false
            val matchesTerm = REPEAT_FOLLOW_UP_TERMS.any { term ->
                LiveElementMatcher.containsWholePhrase(norm, term)
            }
            if (!matchesTerm) return false
            val hasBackCore = words.any { it in BACK_CORE_TERMS }
            return hasBackCore || words.size <= 4
        }

        /**
         * Classifies a user utterance into [BackIntentMode.SINGLE_STEP], [BackIntentMode.EXPLICIT_COUNT],
         * or [BackIntentMode.RETURN_TO_APP_ROOT] without hardcoding any app names.
         */
        fun parseBackIntent(rawUtterance: String): BackIntent {
            val norm = LiveFastCommandRouter.normalizeUtterance(rawUtterance)
            if (norm.isEmpty()) return BackIntent(BackIntentMode.SINGLE_STEP, MIN_BACK_COUNT)
            val words = norm.split(' ').filter { it.isNotBlank() }
            val hasBackCore = words.any { it in BACK_CORE_TERMS } || words.any { it == "pulang" }
            if (!hasBackCore) {
                return BackIntent(BackIntentMode.SINGLE_STEP, MIN_BACK_COUNT)
            }

            // 1) Explicit repeat count always takes top priority ("kembali dua kali", "back 3x", "mundur 6 kali").
            val explicitCount = parseExplicitRepeatCountOrNull(norm)
            if (explicitCount != null) {
                return if (explicitCount > 1) {
                    BackIntent(BackIntentMode.EXPLICIT_COUNT, explicitCount)
                } else {
                    BackIntent(BackIntentMode.SINGLE_STEP, MIN_BACK_COUNT)
                }
            }

            // 2) Universal in-app root return ("kembali ke halaman awal ...", "balik ke halaman chat ...",
            //    "bukan ke home hp, kembali ke halaman awal aplikasi", "kembali ke menu utama").
            //    Exclude genuine second-action compound commands, scroll-to-top, and unnegated OS launcher requests.
            if (!hasSecondActionClause(norm) &&
                SCROLL_TOP_EXCLUSIONS.none { norm.contains(it) } &&
                !hasUnnegatedOsHomeQualifier(words)
            ) {
                val matchedTarget = matchRootReturnTarget(norm, words)
                if (matchedTarget != null) {
                    return BackIntent(
                        mode = BackIntentMode.RETURN_TO_APP_ROOT,
                        maxAllowed = ROOT_RETURN_MAX_STEPS,
                        targetHint = matchedTarget,
                    )
                }
            }

            return BackIntent(BackIntentMode.SINGLE_STEP, MIN_BACK_COUNT)
        }

        private fun matchRootReturnTarget(norm: String, words: List<String>): String? {
            val hasExplicitPagePhrase = words.any { it in setOf("halaman", "layar", "menu", "tab", "page", "screen", "daftar") }
            // Check multi-word phrases first for accurate targetHint extraction.
            val phrases = ROOT_RETURN_TARGET_TOKENS.filter { it.contains(' ') }
            for (phrase in phrases) {
                if (LiveElementMatcher.containsWholePhrase(norm, phrase)) {
                    return phrase
                }
            }
            // Single-word targets require a return cue ("ke ..." / "to ..." / "halaman ..." / "tab ..." / "menu ...").
            val hasDestinationCue = hasExplicitPagePhrase || words.any { it in setOf("ke", "to") }
            if (!hasDestinationCue) return null
            val singleTargets = ROOT_RETURN_TARGET_TOKENS.filterNot { it.contains(' ') }
            val hitIdx = words.indexOfFirst { it in singleTargets }
            if (hitIdx < 0) return null
            val hit = words[hitIdx]
            // Guard: "kembali ke chat Budi" / "balik ke profil Andi" targets a specific item/person,
            // NOT the app's root screen — unless preceded by an explicit root page word ("halaman chat ...").
            if (hit in SPECIFIC_ITEM_TARGET_TOKENS && !hasExplicitPagePhrase && hitIdx + 1 < words.size) {
                val next = words[hitIdx + 1]
                if (next !in GENERIC_ROOT_TRAILING_QUALIFIERS && next !in BACK_FILLER_TOKENS) {
                    return null
                }
            }
            return hit
        }

        private fun parseExplicitRepeatCountOrNull(norm: String): Int? {
            val compactX = Regex("""\b(10|[1-9])x\b""").find(norm)?.groupValues?.getOrNull(1)?.toIntOrNull()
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
            return null
        }

        /**
         * Parses the effective back allowance from a normalized/raw user utterance:
         * - `1` for default single back (`"kembali"`, `"back sekali"`)
         * - `2..MAX_BACK_COUNT` for explicit repeat counts (`"2x"`, `"dua kali"`, `"twice"`)
         * - [ROOT_RETURN_MAX_STEPS] for universal in-app root return requests (`"kembali ke halaman awal ..."`)
         */
        fun parseRequestedBackCount(rawUtterance: String): Int = parseBackIntent(rawUtterance).maxAllowed

        /**
         * Recognizes natural single-step back commands without forcing an exact 5-word dictionary match
         * (e.g., `"kembali dong"`, `"pencet tombol back"`, `"kembali sekali"`, `"kembali dulu"`),
         * while rejecting compound instructions (`"kembali lalu buka..."`) and destination targets
         * (`"kembali ke home"`, `"kembali ke halaman awal"`, `"kembali ke atas"`).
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
