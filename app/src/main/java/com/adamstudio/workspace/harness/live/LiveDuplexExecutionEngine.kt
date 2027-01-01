package com.adamstudio.workspace.harness.live

import java.util.concurrent.ConcurrentHashMap

/**
 * Pure Kotlin real-time supervision engine for full-duplex Gemini Live (`gemini-live-duplex-1`).
 *
 * Provides three cohesive guarantees modeled after low-latency action-first desktop agents:
 * 1. [LiveDuplexOutputGuard]: collapses repeated phrases/narration loops in streaming assistant
 *    transcripts and fires a loop-break signal before the model can ramble indefinitely.
 * 2. [LiveDuplexActionLedger]: stores truthful execution receipts (`LAUNCH_SENT` vs `COMPLETED`
 *    vs `FAILED`) so fast-path deduplication never falsely tells the model an app is verified open.
 * 3. [LiveDuplexIntentSupervisor]: extracts grounded, high-confidence app-launch intents from
 *    user commands (including leading steps of compound commands) and assistant stall narration,
 *    ensuring device execution never waits passively on a stalled or looping duplex turn.
 */
object LiveDuplexExecutionEngine {
    val PUNCT_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    val MULTI_SPACE_REGEX = Regex("""\s+""")
    val CLAUSE_SPLIT_REGEX = Regex("""(?<=[.!?…])\s+|(?:\.{3,}\s*)""")
}

/**
 * Tracks assistant output transcript chunks in the current turn to:
 * - Strip adjacent repeated clauses/sentences before rendering to UI.
 * - Detect runaway repetition loops (e.g., the same phrase emitted 3+ times).
 */
class LiveDuplexOutputGuard(
    private val breakRepeatThreshold: Int = 3,
    private val minTrackedPhraseChars: Int = 10,
) {
    enum class LoopDecision {
        NORMAL,
        SUPPRESS_DUPLICATE,
        BREAK_LOOP,
    }

    data class GuardResult(
        val sanitizedChunk: String,
        val decision: LoopDecision,
        val repeatedPhrase: String = "",
        val repeatCount: Int = 0,
    )

    private val lock = Any()
    private val phraseCounts = LinkedHashMap<String, Int>()
    private val fullTurnBuffer = StringBuilder()
    private var lastNormalizedClause: String = ""
    private var loopBreakFiredForTurn: Boolean = false

    fun processChunk(rawChunk: String): GuardResult = synchronized(lock) {
        if (rawChunk.isEmpty()) {
            return GuardResult("", LoopDecision.NORMAL)
        }
        val rawUnits = splitIntoCandidateClauses(rawChunk)
        if (rawUnits.isEmpty()) {
            fullTurnBuffer.append(rawChunk)
            return GuardResult(rawChunk, LoopDecision.NORMAL)
        }

        val kept = StringBuilder()
        var highestDecision = LoopDecision.NORMAL
        var highestPhrase = ""
        var highestCount = 0

        for (unit in rawUnits) {
            val trimmed = unit.trim()
            if (trimmed.isEmpty()) continue
            val norm = normalizePhrase(trimmed)
            val trackable = norm.length >= minTrackedPhraseChars && norm.contains(' ')
            if (!trackable) {
                // Only keep short fragments if we haven't already broken the loop for this turn.
                if (!loopBreakFiredForTurn) {
                    if (kept.isNotEmpty() && !kept.last().isWhitespace()) kept.append(' ')
                    kept.append(unit)
                }
                continue
            }

            val count = (phraseCounts[norm] ?: 0) + 1
            phraseCounts[norm] = count
            val isImmediateRepeat = norm == lastNormalizedClause
            lastNormalizedClause = norm

            when {
                count >= breakRepeatThreshold -> {
                    val decision = if (!loopBreakFiredForTurn) {
                        loopBreakFiredForTurn = true
                        LoopDecision.BREAK_LOOP
                    } else {
                        LoopDecision.SUPPRESS_DUPLICATE
                    }
                    if (decision.ordinal > highestDecision.ordinal) {
                        highestDecision = decision
                        highestPhrase = trimmed
                        highestCount = count
                    }
                }
                count >= 2 || isImmediateRepeat -> {
                    if (LoopDecision.SUPPRESS_DUPLICATE.ordinal > highestDecision.ordinal) {
                        highestDecision = LoopDecision.SUPPRESS_DUPLICATE
                        highestPhrase = trimmed
                        highestCount = count
                    }
                }
                else -> {
                    if (!loopBreakFiredForTurn) {
                        if (kept.isNotEmpty() && !kept.last().isWhitespace()) kept.append(' ')
                        kept.append(unit)
                    }
                }
            }
        }

        // Also catch loops formed across partial streaming chunks that lacked punctuation yet
        // (e.g. chunk1="Memastikan tidak ada kendala ", chunk2="saat membuka beranda Sudoku... ").
        val currentCombined = fullTurnBuffer.toString() + rawChunk
        if (currentCombined.length >= minTrackedPhraseChars * 2) {
            val tailWindow = currentCombined.takeLast(900)
            val tailNorm = normalizePhrase(tailWindow)
            val repeatedSpan = findRepeatedSpanPhrase(tailNorm, minPhraseChars = 16, minRepeats = breakRepeatThreshold)
            if (repeatedSpan != null) {
                val prevCount = repeatedSpan.second
                if (!loopBreakFiredForTurn) {
                    loopBreakFiredForTurn = true
                    highestDecision = LoopDecision.BREAK_LOOP
                    highestPhrase = repeatedSpan.first
                    highestCount = prevCount
                    // Suppress echoing another full repeat into the bubble.
                    kept.clear()
                } else if (highestDecision == LoopDecision.NORMAL) {
                    highestDecision = LoopDecision.SUPPRESS_DUPLICATE
                    highestPhrase = repeatedSpan.first
                    highestCount = prevCount
                    kept.clear()
                }
            }
        }

        if (fullTurnBuffer.length < 1800) {
            fullTurnBuffer.append(rawChunk.take(1800 - fullTurnBuffer.length))
        }
        val finalSanitized = if (kept.isNotEmpty() && highestDecision == LoopDecision.NORMAL) {
            rawChunk
        } else {
            val lead = if (rawChunk.firstOrNull()?.isWhitespace() == true && kept.isNotEmpty()) " " else ""
            val trail = if (rawChunk.lastOrNull()?.isWhitespace() == true && kept.isNotEmpty()) " " else ""
            "$lead${kept}$trail"
        }
        return GuardResult(
            sanitizedChunk = finalSanitized,
            decision = highestDecision,
            repeatedPhrase = highestPhrase,
            repeatCount = highestCount,
        )
    }

    /**
     * Collapses repeated identical sentences/clauses inside a full transcript string (e.g. when
     * an interim replacement arrives from the server already containing repeated filler).
     */
    fun collapseFullText(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        val units = splitIntoCandidateClauses(trimmed)
        if (units.size <= 1) return trimmed
        val seen = HashSet<String>()
        val result = ArrayList<String>(units.size)
        for (unit in units) {
            val clean = unit.trim()
            if (clean.isEmpty()) continue
            val norm = normalizePhrase(clean)
            if (norm.length >= minTrackedPhraseChars && norm.contains(' ')) {
                if (!seen.add(norm)) continue
            }
            result.add(clean)
        }
        return result.joinToString(" ").trim()
    }

    fun isLoopBroken(): Boolean = synchronized(lock) { loopBreakFiredForTurn }

    fun reset() = synchronized(lock) {
        phraseCounts.clear()
        fullTurnBuffer.clear()
        lastNormalizedClause = ""
        loopBreakFiredForTurn = false
    }

    private fun splitIntoCandidateClauses(raw: String): List<String> {
        val parts = raw.split(Regex("""(?<=[.!?…])\s+|(?<=\.\.\.)\s*"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.isNotEmpty()) parts else listOf(raw.trim())
    }

    private fun findRepeatedSpanPhrase(
        normalizedText: String,
        minPhraseChars: Int,
        minRepeats: Int,
    ): Pair<String, Int>? {
        val words = normalizedText.split(' ').filter { it.isNotEmpty() }
        if (words.size < minRepeats * 3) return null
        val counts = LinkedHashMap<String, Int>()
        val windowSizes = listOf(6, 5, 4, 3)
        for (win in windowSizes) {
            if (words.size < win * minRepeats) continue
            counts.clear()
            for (i in 0..(words.size - win)) {
                val gram = words.subList(i, i + win).joinToString(" ")
                if (gram.length < minPhraseChars) continue
                val next = (counts[gram] ?: 0) + 1
                counts[gram] = next
                if (next >= minRepeats) {
                    return gram to next
                }
            }
        }
        return null
    }

    companion object {
        fun normalizePhrase(raw: String): String {
            return LiveDuplexExecutionEngine.MULTI_SPACE_REGEX.replace(
                LiveDuplexExecutionEngine.PUNCT_REGEX.replace(raw.trim().lowercase(), " "),
                " ",
            ).trim()
        }
    }
}

/**
 * Truthful receipt ledger for fast-path and supervisor-dispatched actions.
 *
 * Ensures that if `open_app` only sent the launch intent (`LAUNCH_SENT`, `verified=false`),
 * a subsequent cloud `open_app` call verifies the real foreground app instead of lying `verified=true`.
 */
class LiveDuplexActionLedger(
    private val ttlMs: Long = 10_000L,
) {
    data class ActionReceipt(
        val canonicalTool: String,
        val targetKey: String,
        val executedAtMs: Long,
        val ok: Boolean,
        val verified: Boolean,
        val taskState: String,
        val packageName: String = "",
        val summaryLabel: String = "",
        val error: String = "",
    )

    private val receiptsByKey = ConcurrentHashMap<String, ActionReceipt>()

    fun record(receipt: ActionReceipt) {
        val key = keyFor(receipt.canonicalTool, receipt.targetKey)
        receiptsByKey[key] = receipt
    }

    fun updateVerification(
        canonicalTool: String,
        targetKey: String,
        verified: Boolean,
        ok: Boolean,
        taskState: String,
        packageName: String = "",
        error: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val key = keyFor(canonicalTool, targetKey)
        val prev = receiptsByKey[key]
        receiptsByKey[key] = ActionReceipt(
            canonicalTool = canonicalTool,
            targetKey = LiveFastCommandRouter.normalizeTargetKey(targetKey),
            executedAtMs = prev?.executedAtMs ?: nowMs,
            ok = ok,
            verified = verified,
            taskState = taskState,
            packageName = packageName.ifBlank { prev?.packageName.orEmpty() },
            summaryLabel = prev?.summaryLabel.orEmpty(),
            error = error,
        )
    }

    fun findRecent(
        canonicalTool: String,
        targetKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ActionReceipt? {
        val normTarget = LiveFastCommandRouter.normalizeTargetKey(targetKey)
        val exactKey = keyFor(canonicalTool, normTarget)
        val exact = receiptsByKey[exactKey]
        if (exact != null) {
            if (nowMs - exact.executedAtMs <= ttlMs) return exact
            receiptsByKey.remove(exactKey, exact)
        }
        // Fuzzy lookup for open_app where user said "sudoku" and model called "Sudoku Classic" (or packageName).
        val prefix = "$canonicalTool:"
        for ((k, receipt) in receiptsByKey) {
            if (!k.startsWith(prefix)) continue
            if (nowMs - receipt.executedAtMs > ttlMs) {
                receiptsByKey.remove(k, receipt)
                continue
            }
            if (canonicalTool == "open_app" && normTarget.isNotEmpty() && receipt.targetKey.isNotEmpty()) {
                val pkgLow = receipt.packageName.lowercase()
                val pkgNorm = LiveFastCommandRouter.normalizeTargetKey(receipt.packageName)
                val targetLow = targetKey.trim().lowercase()
                if (receipt.targetKey.contains(normTarget) ||
                    normTarget.contains(receipt.targetKey) ||
                    (pkgLow.isNotEmpty() && (pkgLow == targetLow || pkgLow.contains(targetLow) || pkgNorm == normTarget || pkgNorm.contains(normTarget)))
                ) {
                    return receipt
                }
            }
        }
        return null
    }

    fun clearTool(canonicalTool: String, targetKey: String = "") {
        if (targetKey.isNotBlank()) {
            receiptsByKey.remove(keyFor(canonicalTool, targetKey))
        } else {
            val prefix = "$canonicalTool:"
            receiptsByKey.keys.removeIf { it.startsWith(prefix) }
        }
    }

    fun clear() {
        receiptsByKey.clear()
    }

    private fun keyFor(canonicalTool: String, targetKey: String): String =
        "$canonicalTool:${LiveFastCommandRouter.normalizeTargetKey(targetKey)}"
}

/**
 * Grounded real-time intent supervisor for Duplex sessions.
 *
 * Extracts unambiguous app-launch targets when:
 * - A compound user command begins with an app launch (`"buka game Sudoku lalu pilih expert"`).
 * - Duplex narrates an action promise/status (`"Memastikan tidak ada kendala saat membuka beranda Sudoku..."`)
 *   while failing to emit the corresponding `function_call`.
 *
 * Safety guarantee: Assistant-text extraction is strictly **grounded** — it only triggers an
 * app launch when the user's own utterance also requested that action/app or explicitly targets it,
 * preventing blind hallucinated actions from unrelated model chatter.
 */
class LiveDuplexIntentSupervisor {
    data class GroundedLaunchTarget(
        val appQuery: String,
        val reason: String,
    )

    private val dispatchedTurnTargets = ConcurrentHashMap.newKeySet<String>()

    private val assistantLaunchVerbRegex = Regex(
        """\b(?:membuka|memastikan[^.!?]{0,45}membuka|buka|menjalankan|meluncurkan|opening|launching)\s+(?:aplikasi\s+game\s+|aplikasi\s+|game\s+|app\s+|apk\s+|beranda\s+|halaman\s+utama\s+|halaman\s+|layar\s+)?([a-z0-9][a-z0-9 ._-]{1,30})""",
        RegexOption.IGNORE_CASE,
    )

    private val leadingLaunchPrefixRegex = Regex(
        """^(?:tolong\s+|coba\s+|yuk\s+|oke\s+|ok\s+|silakan\s+|langsung\s+)?(?:buka\s+aplikasi\s+game|bukakan\s+aplikasi\s+game|buka\s+aplikasi|bukakan\s+aplikasi|buka\s+app|buka\s+game|bukain\s+game|mainkan\s+game|main\s+game|buka\s+apk|bukain\s+apk|open\s+app|open\s+game|buka|bukain|open|jalankan|launch)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val compoundSplitRegex = Regex(
        """\s+(?:lalu|terus|kemudian|habis\s+itu|setelah\s+itu|dan|sambil|then|and|after\s+that|,)\s+""",
        RegexOption.IGNORE_CASE,
    )

    private val trailingNoiseTokens = setOf(
        "dulu", "sekarang", "aja", "saja", "ya", "yah", "dong", "deh", "nih",
        "bro", "bos", "cepat", "cepet", "untuk", "di", "ke", "agar", "supaya",
        "mulai", "pilih", "main", "bermain", "dan", "lalu", "terus", "yaa",
        "beranda", "halaman", "aplikasi", "app", "game", "sebentar", "ya",
    )

    private val forbiddenGenericTargets = setOf(
        "setelan", "pengaturan", "setting", "settingan", "settings",
        "komentar", "comment", "profil", "profile", "menu", "link", "url",
        "layar", "kamera", "notifikasi", "pesan", "chat", "tab", "window",
        "aplikasi", "game", "beranda", "halaman", "it", "itu", "ini", "sana",
    )

    /**
     * Extracts the leading app launch from a compound user command such as
     * `"buka game Sudoku lalu pilih expert"` -> `"sudoku"`.
     */
    fun extractLeadingLaunchFromUserUtterance(rawUserUtterance: String): String? {
        val norm = LiveFastCommandRouter.normalizeUtterance(rawUserUtterance)
        if (norm.isEmpty()) return null
        if (LiveInteractionModePolicy.isExplicitQuestionOrSpeechRequest(rawUserUtterance)) return null
        val firstClause = norm.split(compoundSplitRegex).firstOrNull()?.trim().orEmpty()
        if (firstClause.isEmpty()) return null
        val m = leadingLaunchPrefixRegex.find(firstClause) ?: return null
        return cleanAppCandidate(m.groupValues.getOrNull(1).orEmpty())
    }

    /**
     * Extracts a grounded `open_app` target when Duplex keeps narrating opening an app
     * without emitting a tool call. Requires the candidate app name to ALSO appear in the
     * user's own utterance (so random model chatter can never launch unintended apps).
     */
    fun extractGroundedLaunchFromStalledAssistant(
        userUtterance: String,
        assistantText: String,
        resolveInstalledApp: (String) -> String?,
    ): GroundedLaunchTarget? {
        val normUser = LiveFastCommandRouter.normalizeUtterance(userUtterance)
        val normAssistant = LiveDuplexOutputGuard.normalizePhrase(assistantText)
        if (normUser.isEmpty() || normAssistant.isEmpty()) return null
        if (LiveInteractionModePolicy.isExplicitQuestionOrSpeechRequest(userUtterance)) return null

        val candidates = LinkedHashSet<String>()
        extractLeadingLaunchFromUserUtterance(userUtterance)?.let { candidates.add(it) }

        for (match in assistantLaunchVerbRegex.findAll(normAssistant)) {
            val raw = match.groupValues.getOrNull(1).orEmpty()
            cleanAppCandidate(raw)?.let { cleaned ->
                // Verify the user utterance actually references this app (token containment).
                val tokens = cleaned.split(' ').filter { it.length >= 3 }
                if (tokens.isNotEmpty() && tokens.all { normUser.contains(it) }) {
                    candidates.add(cleaned)
                }
            }
        }

        for (candidate in candidates) {
            val resolvedLabel = resolveInstalledApp(candidate) ?: continue
            val dedupKey = "open_app:${LiveFastCommandRouter.normalizeTargetKey(resolvedLabel)}"
            if (!dispatchedTurnTargets.contains(dedupKey)) {
                return GroundedLaunchTarget(
                    appQuery = candidate,
                    reason = "duplex_stall_grounded:$candidate->$resolvedLabel",
                )
            }
        }
        return null
    }

    fun markDispatchedInTurn(canonicalTool: String, resolvedTarget: String) {
        dispatchedTurnTargets.add("$canonicalTool:${LiveFastCommandRouter.normalizeTargetKey(resolvedTarget)}")
    }

    fun wasDispatchedInTurn(canonicalTool: String, resolvedTarget: String): Boolean =
        dispatchedTurnTargets.contains("$canonicalTool:${LiveFastCommandRouter.normalizeTargetKey(resolvedTarget)}")

    fun resetTurn() {
        dispatchedTurnTargets.clear()
    }

    private fun cleanAppCandidate(raw: String): String? {
        val tokens = raw.trim().lowercase()
            .replace(LiveDuplexExecutionEngine.PUNCT_REGEX, " ")
            .replace(LiveDuplexExecutionEngine.MULTI_SPACE_REGEX, " ")
            .trim()
            .split(' ')
            .filter { it.isNotBlank() }
            .toMutableList()
        while (tokens.isNotEmpty() && tokens.last() in trailingNoiseTokens) {
            tokens.removeAt(tokens.lastIndex)
        }
        while (tokens.isNotEmpty() && tokens.first() in setOf("game", "aplikasi", "app", "apk", "beranda", "halaman", "utama")) {
            tokens.removeAt(0)
        }
        if (tokens.isEmpty() || tokens.size > 4) return null
        val cleaned = tokens.joinToString(" ").trim()
        if (cleaned.length < 3 || cleaned.length > 32) return null
        if (cleaned in forbiddenGenericTargets) return null
        if (cleaned.contains("http") || cleaned.contains(" di ") || cleaned.contains(" in ")) return null
        return cleaned
    }
}
