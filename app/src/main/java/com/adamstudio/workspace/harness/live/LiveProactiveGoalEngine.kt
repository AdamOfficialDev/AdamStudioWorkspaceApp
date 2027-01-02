package com.adamstudio.workspace.harness.live

import java.util.Locale

/**
 * Pure Kotlin client-driven proactive goal continuation engine for Gemini Live (`gemini-live-1`).
 *
 * Tracks genuine multi-step / compound user goals across screen transitions and premature
 * `turnComplete` pauses so the model finishes the full task without Duplex-style chatter
 * or risking unsupported `v1beta` setup payload fields.
 *
 * Single-step commands, pure questions, sensitive apps, pending approvals, and explicit
 * stop/cancel phrases never trigger proactive nudges.
 */
class LiveProactiveGoalEngine(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxNudges: Int = DEFAULT_MAX_NUDGES,
    private val screenPulseCooldownMs: Long = SCREEN_PULSE_COOLDOWN_MS,
    private val turnCompleteCooldownMs: Long = TURN_COMPLETE_COOLDOWN_MS,
    private val minInitialSettleMs: Long = MIN_INITIAL_SET_MS,
) {
    enum class GoalStatus {
        IDLE,
        ACTIVE,
        WAITING_SCREEN_CHANGE,
        COMPLETED,
        CANCELLED,
        MAX_NUDGES_REACHED,
        EXPIRED,
    }

    data class GoalSnapshot(
        val goalId: Long = 0L,
        val rawUtterance: String = "",
        val status: GoalStatus = GoalStatus.IDLE,
        val stepsExecuted: Int = 0,
        val nudgeCount: Int = 0,
        val lastPackage: String = "",
    ) {
        val isRunning: Boolean
            get() = status == GoalStatus.ACTIVE || status == GoalStatus.WAITING_SCREEN_CHANGE
    }

    sealed interface ProactiveAction {
        data object None : ProactiveAction
        data class SendContinuationDirective(
            val directive: String,
            val reason: String,
            val nudgeNumber: Int,
        ) : ProactiveAction
    }

    private data class ActiveGoal(
        val goalId: Long,
        val rawUtterance: String,
        val normalizedUtterance: String,
        var status: GoalStatus,
        var stepsExecuted: Int = 0,
        var nudgeCount: Int = 0,
        var startedAtMs: Long,
        var lastProgressAtMs: Long,
        var lastNudgeAtMs: Long = 0L,
        var lastPackage: String = "",
        var lastScreenSignature: Long = 0L,
        var lastToolName: String = "",
    )

    private val lock = Any()
    private var nextGoalId: Long = 1L
    private var activeGoal: ActiveGoal? = null

    fun registerUserUtterance(
        utterance: String,
        currentPackage: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): GoalSnapshot = synchronized(lock) {
        val trimmed = utterance.trim()
        if (trimmed.isEmpty()) return@synchronized snapshotLocked()

        if (isStopOrCancelUtterance(trimmed)) {
            activeGoal?.let { it.status = GoalStatus.CANCELLED }
            return@synchronized snapshotLocked()
        }

        if (isMultiStepGoal(trimmed)) {
            val goal = ActiveGoal(
                goalId = nextGoalId++,
                rawUtterance = trimmed,
                normalizedUtterance = LiveFastCommandRouter.normalizeUtterance(trimmed),
                status = GoalStatus.ACTIVE,
                startedAtMs = nowMs,
                lastProgressAtMs = nowMs,
                lastPackage = currentPackage.trim(),
            )
            activeGoal = goal
            return@synchronized snapshotLocked()
        }

        // A new single-step command or unrelated utterance replaces any stale multi-step goal.
        activeGoal = null
        snapshotLocked()
    }

    fun onToolExecuted(
        canonicalTool: String,
        ok: Boolean,
        verified: Boolean,
        taskState: String,
        postPackage: String = "",
        screenSignature: Long = 0L,
        isSensitive: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) = synchronized(lock) {
        val goal = activeGoal ?: return@synchronized
        if (!isRunningStatus(goal.status)) return@synchronized
        if (isExpired(goal, nowMs)) {
            goal.status = GoalStatus.EXPIRED
            return@synchronized
        }
        if (isSensitive) {
            goal.status = GoalStatus.CANCELLED
            return@synchronized
        }

        val normTool = canonicalTool.trim().lowercase(Locale.ROOT)
        val normState = taskState.trim().uppercase(Locale.ROOT)
        if (normTool == "delegate_ui_mission") {
            if (ok && (verified || normState == "COMPLETED")) {
                goal.stepsExecuted += 1
                goal.lastProgressAtMs = nowMs
                goal.status = GoalStatus.COMPLETED
                return@synchronized
            }
            if (normState == "ABORTED" || normState == "CANCELLED") {
                goal.status = GoalStatus.CANCELLED
                return@synchronized
            }
        }

        if (ok) {
            goal.stepsExecuted += 1
            goal.lastToolName = normTool
            goal.lastProgressAtMs = nowMs
            if (postPackage.isNotBlank()) goal.lastPackage = postPackage.trim()
            if (screenSignature != 0L) goal.lastScreenSignature = screenSignature
            goal.status = if (normState == "LAUNCH_SENT" || (normTool == "open_app" && !verified)) {
                GoalStatus.WAITING_SCREEN_CHANGE
            } else {
                GoalStatus.ACTIVE
            }
        }
    }

    fun evaluateScreenChangePulse(
        currentPackage: String,
        screenSignature: Long,
        hasPendingApproval: Boolean,
        isExecutingTool: Boolean,
        isSensitive: Boolean,
        isModelSpeaking: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): ProactiveAction = synchronized(lock) {
        val goal = activeGoal ?: return@synchronized ProactiveAction.None
        if (!isRunningStatus(goal.status)) return@synchronized ProactiveAction.None
        if (isSensitive) {
            goal.status = GoalStatus.CANCELLED
            return@synchronized ProactiveAction.None
        }
        if (isExpired(goal, nowMs)) {
            goal.status = GoalStatus.EXPIRED
            return@synchronized ProactiveAction.None
        }
        if (hasPendingApproval || isExecutingTool || isModelSpeaking) {
            return@synchronized ProactiveAction.None
        }
        if (goal.nudgeCount >= maxNudges) {
            goal.status = GoalStatus.MAX_NUDGES_REACHED
            return@synchronized ProactiveAction.None
        }
        if (nowMs - goal.startedAtMs < minInitialSettleMs) {
            return@synchronized ProactiveAction.None
        }

        val cleanPkg = currentPackage.trim()
        val packageChanged = cleanPkg.isNotBlank() && cleanPkg != goal.lastPackage
        val signatureChanged = screenSignature != 0L &&
            goal.lastScreenSignature != 0L &&
            screenSignature != goal.lastScreenSignature
        if (!packageChanged && !signatureChanged) {
            return@synchronized ProactiveAction.None
        }

        val eligibleForScreenNudge = goal.status == GoalStatus.WAITING_SCREEN_CHANGE ||
            (goal.status == GoalStatus.ACTIVE && goal.stepsExecuted > 0)
        if (!eligibleForScreenNudge) {
            return@synchronized ProactiveAction.None
        }

        if (goal.lastNudgeAtMs > 0L && nowMs - goal.lastNudgeAtMs < screenPulseCooldownMs) {
            return@synchronized ProactiveAction.None
        }

        goal.lastPackage = cleanPkg.ifBlank { goal.lastPackage }
        if (screenSignature != 0L) goal.lastScreenSignature = screenSignature
        goal.status = GoalStatus.ACTIVE
        goal.nudgeCount += 1
        goal.lastNudgeAtMs = nowMs

        val pkgLabel = cleanPkg.ifBlank { "layar baru" }
        val directive = "[PROACTIVE_GOAL_CONTINUE] Layar sekarang berubah ke $pkgLabel. " +
            "Kamu baru menyelesaikan ${goal.stepsExecuted} langkah untuk tujuan: " +
            "\"${goal.rawUtterance}\". JANGAN berhenti, diam, atau bertanya konfirmasi ulang — " +
            "lanjutkan langkah berikutnya sekarang (termasuk klik tombol konfirmasi in-app seperti Hapus/Delete/Ya/OK/Confirm/Kirim/Send atau terus cari/scroll/ganti palet warna jika belum ketemu) sampai seluruh tujuan selesai, lalu laporkan singkat."
        ProactiveAction.SendContinuationDirective(
            directive = directive,
            reason = if (packageChanged) "app_changed:$pkgLabel" else "screen_changed",
            nudgeNumber = goal.nudgeCount,
        )
    }

    fun evaluateTurnComplete(
        hadToolCallInTurn: Boolean,
        assistantText: String,
        currentPackage: String,
        hasPendingApproval: Boolean,
        isExecutingTool: Boolean,
        isSensitive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): ProactiveAction = synchronized(lock) {
        val goal = activeGoal ?: return@synchronized ProactiveAction.None
        if (!isRunningStatus(goal.status)) return@synchronized ProactiveAction.None
        if (isSensitive) {
            goal.status = GoalStatus.CANCELLED
            return@synchronized ProactiveAction.None
        }
        if (isExpired(goal, nowMs)) {
            goal.status = GoalStatus.EXPIRED
            return@synchronized ProactiveAction.None
        }
        if (hasPendingApproval || isExecutingTool) {
            return@synchronized ProactiveAction.None
        }
        if (goal.stepsExecuted >= 2 && looksLikeFinalCompletion(assistantText)) {
            goal.status = GoalStatus.COMPLETED
            return@synchronized ProactiveAction.None
        }
        if (goal.nudgeCount >= maxNudges) {
            goal.status = GoalStatus.MAX_NUDGES_REACHED
            return@synchronized ProactiveAction.None
        }
        if (goal.lastNudgeAtMs > 0L && nowMs - goal.lastNudgeAtMs < turnCompleteCooldownMs) {
            return@synchronized ProactiveAction.None
        }
        if (!hadToolCallInTurn && goal.stepsExecuted == 0) {
            // Let empty-promise nudger handle 0-tool turns first without double-nudging.
            return@synchronized ProactiveAction.None
        }

        goal.nudgeCount += 1
        goal.lastNudgeAtMs = nowMs
        if (currentPackage.isNotBlank()) goal.lastPackage = currentPackage.trim()
        val pkgNote = goal.lastPackage.takeIf { it.isNotBlank() }?.let { " di $it" }.orEmpty()
        val directive = "[PROACTIVE_GOAL_CONTINUE] Tujuan \"${goal.rawUtterance}\" belum selesai " +
            "(baru ${goal.stepsExecuted} langkah selesai$pkgNote). Jangan berhenti di tengah jalan, diam, atau bertanya konfirmasi ulang — " +
            "eksekusi langkah berikutnya langsung (klik konfirmasi in-app bila muncul, atau lanjut scroll/cari/ganti warna bila belum ketemu) sampai tuntas."
        ProactiveAction.SendContinuationDirective(
            directive = directive,
            reason = "turn_complete_incomplete",
            nudgeNumber = goal.nudgeCount,
        )
    }

    fun cancelActiveGoal() = synchronized(lock) {
        activeGoal?.let { goal ->
            if (isRunningStatus(goal.status)) {
                goal.status = GoalStatus.CANCELLED
            }
        }
    }

    fun reset() = synchronized(lock) {
        activeGoal = null
    }

    fun snapshot(): GoalSnapshot = synchronized(lock) {
        snapshotLocked()
    }

    private fun snapshotLocked(): GoalSnapshot {
        val g = activeGoal ?: return GoalSnapshot()
        return GoalSnapshot(
            goalId = g.goalId,
            rawUtterance = g.rawUtterance,
            status = g.status,
            stepsExecuted = g.stepsExecuted,
            nudgeCount = g.nudgeCount,
            lastPackage = g.lastPackage,
        )
    }

    private fun isExpired(goal: ActiveGoal, nowMs: Long): Boolean =
        nowMs - goal.startedAtMs > ttlMs

    private fun isRunningStatus(status: GoalStatus): Boolean =
        status == GoalStatus.ACTIVE || status == GoalStatus.WAITING_SCREEN_CHANGE

    companion object {
        const val DEFAULT_TTL_MS: Long = 90_000L
        const val DEFAULT_MAX_NUDGES: Int = 8
        const val SCREEN_PULSE_COOLDOWN_MS: Long = 1_500L
        const val TURN_COMPLETE_COOLDOWN_MS: Long = 1_200L
        const val MIN_INITIAL_SET_MS: Long = 450L

        const val SCHEDULING_SILENT = "SILENT"
        const val SCHEDULING_WHEN_IDLE = "WHEN_IDLE"
        const val SCHEDULING_INTERRUPT = "INTERRUPT"

        private val EXPLICIT_CONNECTOR_REGEX = Regex(
            """\b(lalu|terus|trus|kemudian|habis\s+itu|abis\s+itu|setelah\s+itu|lantas|then|and\s+then|after\s+that|dan\s+(cari|ketik|tulis|klik|ketuk|tap|pilih|nyalain|nyalakan|matikan|aktifkan|nonaktifkan|scroll|geser|putar|play|buka|kirim|balas|bales|simpan|hapus|ganti|ubah|buat|bikin|posting|post|upload|unggah)|and\s+(search|type|click|tap|select|turn\s+on|turn\s+off|scroll|play|open|send|reply|save|delete|change|post|upload))\b""",
            RegexOption.IGNORE_CASE,
        )

        private val IMPLICIT_APP_ACTION_REGEX = Regex(
            """\b(buka|bukain|masuk|open|launch)\s+[a-z0-9._-]{2,24}\s+(cari|carikan|ketik|tulis|putar|play|nyalain|nyalakan|matikan|aktifkan|nonaktifkan|scroll|geser|kirim|balas|bales|hapus|delete|buat|bikin|ganti|ubah|posting|post|upload|unggah|lihat|cek\s+pesan|search|find|type|turn\s+on|turn\s+off)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val FOLLOW_THROUGH_MUTATION_REGEX = Regex(
            """\b(hapus|delete|buang|copot|uninstall|kirim|kirimkan|posting|post|upload|unggah|publish|publikasikan|buat\s+status|bikin\s+status|tulis\s+status|status\s+baru|ganti\s+status|ganti\s+warna|ubah\s+warna|pilih\s+warna|palet|warna\s+latar|ganti\s+tema|ubah\s+tema|ganti\s+background|ubah\s+background|change\s+color|change\s+theme|delete\s+status|send\s+status)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val EXHAUSTIVE_SEARCH_REGEX = Regex(
            """\b(sampai\s+ketemu|sampe\s+ketemu|hingga\s+ketemu|sampai\s+nemu|sampe\s+nemu|sampai\s+dapat|sampe\s+dapat|sampai\s+selesai|sampe\s+selesai|cari\s+terus|terus\s+cari|scroll\s+terus|gulir\s+terus|geser\s+terus|terus\s+scroll|until\s+found|keep\s+scrolling|keep\s+looking|keep\s+searching|find\s+until)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val STOP_OR_CANCEL_REGEX = Regex(
            """^(stop|berhenti|batal|batalkan|cancel|udah|sudah|cukup|stop\s+dulu|berhenti\s+dulu|jangan\s+lanjut|gak\s+usah|ga\s+usah|tidak\s+usah|batalin|berhenti\s+aja|cukup\s+dulu|enough|nevermind|never\s+mind)$""",
            RegexOption.IGNORE_CASE,
        )

        private val PURE_QUESTION_START_REGEX = Regex(
            """^(apa|apakah|kenapa|mengapa|siapa|berapa|bagaimana|gimana|kapan|dimana|di\s+mana|what|why|who|how|when|where)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val COMPLETION_PHRASE_REGEX = Regex(
            """\b(sudah\s+selesai|udah\s+selesai|selesai|sudah\s+diputar|udah\s+diputar|sudah\s+dinyalakan|udah\s+nyala|sudah\s+dimatikan|udah\s+mati|sudah\s+ketemu|sudah\s+terkirim|sudah\s+dihapus|udah\s+dihapus|berhasil\s+dihapus|berhasil\s+dikirim|sudah\s+diganti|udah\s+diganti|sudah\s+dibuka\s+dan|berhasil\s+mencari|berhasil\s+memutar|berhasil\s+mengaktifkan|berhasil\s+menonaktifkan|done|completed|all\s+set|finished)\b""",
            RegexOption.IGNORE_CASE,
        )

        fun isStopOrCancelUtterance(utterance: String): Boolean {
            val norm = LiveFastCommandRouter.normalizeUtterance(utterance)
            if (norm.isEmpty()) return false
            return STOP_OR_CANCEL_REGEX.matches(norm)
        }

        /**
         * Returns true for goals that commonly span an in-app confirmation dialog, multi-step
         * creation/submission flow, visual color/palette cycling, or exhaustive scroll search,
         * so the single-step tap lock never swallows their follow-through tap.
         */
        fun isFollowThroughOrExhaustiveGoal(utterance: String): Boolean {
            val norm = LiveFastCommandRouter.normalizeUtterance(utterance)
            if (norm.isEmpty()) return false
            if (isStopOrCancelUtterance(norm)) return false
            return FOLLOW_THROUGH_MUTATION_REGEX.containsMatchIn(norm) ||
                EXHAUSTIVE_SEARCH_REGEX.containsMatchIn(norm)
        }

        fun isMultiStepGoal(utterance: String): Boolean {
            val trimmed = utterance.trim()
            if (trimmed.isEmpty()) return false
            if (isStopOrCancelUtterance(trimmed)) return false
            val norm = LiveFastCommandRouter.normalizeUtterance(trimmed)
            if (norm.isEmpty()) return false
            if (trimmed.endsWith('?') && !EXPLICIT_CONNECTOR_REGEX.containsMatchIn(norm)) return false
            if (PURE_QUESTION_START_REGEX.containsMatchIn(norm) && !EXPLICIT_CONNECTOR_REGEX.containsMatchIn(norm)) {
                return false
            }
            if (LiveFastCommandRouter.isCompoundUtterance(trimmed)) return true
            if (EXPLICIT_CONNECTOR_REGEX.containsMatchIn(norm)) return true
            if (IMPLICIT_APP_ACTION_REGEX.containsMatchIn(norm)) return true
            if (FOLLOW_THROUGH_MUTATION_REGEX.containsMatchIn(norm)) return true
            if (EXHAUSTIVE_SEARCH_REGEX.containsMatchIn(norm)) return true
            return false
        }

        fun looksLikeFinalCompletion(assistantText: String): Boolean {
            val norm = LiveFastCommandRouter.normalizeUtterance(assistantText)
            if (norm.isEmpty()) return false
            if (assistantText.contains('?')) return false
            return COMPLETION_PHRASE_REGEX.containsMatchIn(norm)
        }

        /**
         * Resolves top-level `FunctionResponse.scheduling` value for `NON_BLOCKING` Live tool calls.
         * Never attach blindly to `BLOCKING` `v1beta` declarations — callers decide when to serialize.
         */
        fun resolveToolResponseScheduling(
            ok: Boolean,
            taskState: String,
            hasActiveMultiStepGoal: Boolean,
            allowSpeech: Boolean,
        ): String {
            if (!ok || taskState.equals("ABORTED", ignoreCase = true)) {
                return SCHEDULING_INTERRUPT
            }
            if (!allowSpeech) {
                return SCHEDULING_SILENT
            }
            if (hasActiveMultiStepGoal || taskState.equals("LAUNCH_SENT", ignoreCase = true)) {
                return SCHEDULING_WHEN_IDLE
            }
            return SCHEDULING_WHEN_IDLE
        }
    }
}
