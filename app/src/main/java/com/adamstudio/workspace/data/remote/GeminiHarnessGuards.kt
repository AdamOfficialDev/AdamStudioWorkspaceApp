package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

internal enum class DoomLoopAction {
    ALLOW,
    FORCE_PIVOT,
    ABORT,
}

internal data class DoomLoopDecision(
    val action: DoomLoopAction,
    val reason: String = "",
    val repeatCount: Int = 0,
)

internal class AgentDoomLoopTracker(
    private val mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
) {
    private var lastSignature: String? = null
    private var consecutiveSameCount: Int = 0
    private val consecutiveFailuresBySig = HashMap<String, Int>()
    private val totalFailuresBySig = HashMap<String, Int>()
    private var totalPivotWarnings: Int = 0

    fun checkBeforeExecution(toolName: String, args: JSONObject): DoomLoopDecision {
        val sig = canonicalSignature(toolName, args)
        val sameAsLast = sig == lastSignature
        val nextConsecutive = if (sameAsLast) consecutiveSameCount + 1 else 1
        lastSignature = sig
        consecutiveSameCount = nextConsecutive

        if (nextConsecutive >= 5) {
            return DoomLoopDecision(
                action = DoomLoopAction.ABORT,
                reason = "Eksekusi dihentikan oleh anti-doom-loop: agent mengulang panggilan identik `$toolName` sebanyak $nextConsecutive kali berturut-turut tanpa perubahan.",
                repeatCount = nextConsecutive,
            )
        }
        if (nextConsecutive >= 3) {
            totalPivotWarnings += 1
            return DoomLoopDecision(
                action = DoomLoopAction.FORCE_PIVOT,
                reason = "HARNESS ANTI-DOOM-LOOP: Panggilan `$toolName` identik sudah diulang $nextConsecutive kali berturut-turut. Dilarang mengulang argumen yang sama persis—gunakan tool inspeksi (`code_read_lines`, `sandbox_read_logs`, `code_locate`) atau ubah pendekatan.",
                repeatCount = nextConsecutive,
            )
        }
        return DoomLoopDecision(DoomLoopAction.ALLOW, repeatCount = nextConsecutive)
    }

    fun recordAfterExecution(toolName: String, args: JSONObject, ok: Boolean): DoomLoopDecision {
        val sig = canonicalSignature(toolName, args)
        if (ok) {
            consecutiveFailuresBySig.remove(sig)
            totalFailuresBySig.remove(sig)
            if (toolName in mutatingTools) {
                // Code state changed, so verify/check/e2e/edit failures from prior revision can be retried cleanly
                val keysToClear = consecutiveFailuresBySig.keys.filter { k ->
                    k.startsWith("workspace_verify_project::") ||
                        k.startsWith("sandbox_check_project::") ||
                        k.startsWith("sandbox_e2e_verify::") ||
                        k.startsWith("sandbox_run_command::") ||
                        k.startsWith("workspace_patch_file::") ||
                        k.startsWith("workspace_write_file::") ||
                        k.startsWith("workspace_write_files::")
                }
                keysToClear.forEach { consecutiveFailuresBySig.remove(it) }
                totalPivotWarnings = (totalPivotWarnings - 1).coerceAtLeast(0)
                consecutiveSameCount = 1
            } else if (toolName in setOf("workspace_verify_project", "sandbox_e2e_verify")) {
                totalPivotWarnings = (totalPivotWarnings - 2).coerceAtLeast(0)
            }
            return DoomLoopDecision(DoomLoopAction.ALLOW)
        }

        val nextConsecFail = (consecutiveFailuresBySig[sig] ?: 0) + 1
        val nextTotalFail = (totalFailuresBySig[sig] ?: 0) + 1
        consecutiveFailuresBySig[sig] = nextConsecFail
        totalFailuresBySig[sig] = nextTotalFail

        val isHighImpactFailure = toolName in HIGH_IMPACT_FAILURE_TOOLS
        val pivotThreshold = if (isHighImpactFailure) 2 else 3

        if (nextConsecFail >= 4 || nextTotalFail >= 5 || totalPivotWarnings >= 5) {
            return DoomLoopDecision(
                action = DoomLoopAction.ABORT,
                reason = "Eksekusi dihentikan oleh anti-doom-loop karena `$toolName` gagal berulang ($nextConsecFail kali berturut-turut / $nextTotalFail total) dengan parameter sama.",
                repeatCount = nextConsecFail,
            )
        }

        if (nextConsecFail >= pivotThreshold) {
            totalPivotWarnings += 1
            return DoomLoopDecision(
                action = DoomLoopAction.FORCE_PIVOT,
                reason = "HARNESS ANTI-DOOM-LOOP: `$toolName` gagal $nextConsecFail kali berturut-turut dengan argumen yang sama. Hentikan percobaan berulang yang identik! Analisis akar masalah dulu (baca file target via `code_read_lines`, cek log server via `sandbox_read_logs`, atau ubah strategi patch/command).",
                repeatCount = nextConsecFail,
            )
        }
        return DoomLoopDecision(DoomLoopAction.ALLOW, repeatCount = nextConsecFail)
    }

    companion object {
        private val DEFAULT_MUTATING_TOOLS = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_delete_file", "workspace_rollback",
            "sandbox_clone_github", "sandbox_run_command",
        )

        private val HIGH_IMPACT_FAILURE_TOOLS = setOf(
            "workspace_patch_file",
            "workspace_write_file",
            "workspace_write_files",
            "workspace_verify_project",
            "sandbox_check_project",
            "sandbox_run_command",
            "sandbox_e2e_verify",
        )

        fun canonicalSignature(toolName: String, args: JSONObject): String =
            "$toolName::${canonicalJsonObject(args)}"

        private fun canonicalJsonObject(obj: JSONObject): String {
            val sortedKeys = buildList {
                val it = obj.keys()
                while (it.hasNext()) add(it.next())
            }.sorted()
            val sb = StringBuilder("{")
            sortedKeys.forEachIndexed { idx, key ->
                if (idx > 0) sb.append(',')
                sb.append(JSONObject.quote(key)).append(':').append(canonicalValue(obj.opt(key)))
            }
            sb.append('}')
            return sb.toString()
        }

        private fun canonicalJsonArray(arr: JSONArray): String {
            val sb = StringBuilder("[")
            for (i in 0 until arr.length()) {
                if (i > 0) sb.append(',')
                sb.append(canonicalValue(arr.opt(i)))
            }
            sb.append(']')
            return sb.toString()
        }

        private fun canonicalValue(v: Any?): String = when (v) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> canonicalJsonObject(v)
            is JSONArray -> canonicalJsonArray(v)
            is String -> JSONObject.quote(v.trim())
            is Boolean, is Number -> v.toString()
            else -> JSONObject.quote(v.toString())
        }
    }
}

internal data class TokenCompactionStats(
    val tokensBefore: Int,
    val tokensAfter: Int,
    val compactedParts: Int,
)

internal object GeminiContextCompactor {

    private val VERBOSE_RESULT_KEYS = listOf(
        "output",
        "vmBuildOutput",
        "content",
        "rawOutput",
        "devLogTail",
        "text",
        "answer",
        "pageTextPreview",
    )

    fun estimateRequestTokens(systemInstruction: String, workingContents: JSONArray): Int {
        var chars = systemInstruction.length
        var imageCount = 0
        for (i in 0 until workingContents.length()) {
            val turn = workingContents.optJSONObject(i) ?: continue
            val parts = turn.optJSONArray("parts")
            if (parts == null) {
                chars += turn.toString().length
                continue
            }
            for (p in 0 until parts.length()) {
                val part = parts.optJSONObject(p) ?: continue
                if (part.has("inlineData")) {
                    imageCount += 1
                } else {
                    chars += part.toString().length
                }
            }
        }
        return ceil(chars / 3.5).toInt() + (imageCount * 258)
    }

    fun compactToolTurnsWithBudget(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        systemInstruction: String = "",
        keepRecentToolRounds: Int = 2,
        keepRecentInlineDataRounds: Int = keepRecentToolRounds,
        maxContextTokensBudget: Int = 120_000,
    ): TokenCompactionStats {
        val beforeTokens = estimateRequestTokens(systemInstruction, workingContents)
        var compactedParts = compactRoundWindow(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            keepRecentToolRounds = keepRecentToolRounds,
            keepRecentInlineDataRounds = keepRecentInlineDataRounds,
            maxResponseStringChars = 900,
        )

        var currentTokens = estimateRequestTokens(systemInstruction, workingContents)
        if (currentTokens > maxContextTokensBudget && toolTurnIndexPairs.size > 1) {
            // Escalate compaction: keep only the latest 1 round uncompacted and shrink older response strings
            compactedParts += compactRoundWindow(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                keepRecentToolRounds = 1,
                keepRecentInlineDataRounds = 1,
                maxResponseStringChars = 280,
            )
            currentTokens = estimateRequestTokens(systemInstruction, workingContents)
        }

        // If still above budget due to a long multi-turn conversation history, summarize oldest non-tool messages safely
        // while keeping the active latest non-tool user prompt turn intact so the task spec is never lost.
        if (currentTokens > maxContextTokensBudget && workingContents.length() > 4) {
            val toolIndices = toolTurnIndexPairs.flatMap { listOf(it.first, it.second) }.toSet()
            val latestRealUserIdx = (0 until workingContents.length()).lastOrNull { idx ->
                idx !in toolIndices && workingContents.optJSONObject(idx)?.optString("role") == "user"
            } ?: -1
            val protectedTailStart = (workingContents.length() - 3).coerceAtLeast(1)
            for (idx in 0 until protectedTailStart) {
                if (currentTokens <= maxContextTokensBudget) break
                if (idx in toolIndices || idx == latestRealUserIdx) continue
                val turn = workingContents.optJSONObject(idx) ?: continue
                val parts = turn.optJSONArray("parts") ?: continue
                for (pIdx in 0 until parts.length()) {
                    val part = parts.optJSONObject(pIdx) ?: continue
                    if (part.has("inlineData")) {
                        part.remove("inlineData")
                        part.put("text", "[Lampiran media lama diringkas demi menghemat konteks]")
                        compactedParts += 1
                    } else if (part.has("text")) {
                        val rawText = part.optString("text")
                        if (rawText.length > 500 && !rawText.startsWith("[compacted-turn:")) {
                            part.put(
                                "text",
                                "[compacted-turn: ${rawText.length} kar.] ${rawText.take(220)}…",
                            )
                            compactedParts += 1
                        }
                    }
                }
                currentTokens = estimateRequestTokens(systemInstruction, workingContents)
            }
        }

        return TokenCompactionStats(
            tokensBefore = beforeTokens,
            tokensAfter = currentTokens,
            compactedParts = compactedParts,
        )
    }

    private fun compactRoundWindow(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        keepRecentToolRounds: Int,
        keepRecentInlineDataRounds: Int = keepRecentToolRounds,
        maxResponseStringChars: Int,
    ): Int {
        val argCutoff = (toolTurnIndexPairs.size - keepRecentToolRounds).coerceAtLeast(0)
        val inlineCutoff = (toolTurnIndexPairs.size - keepRecentInlineDataRounds.coerceAtLeast(1)).coerceAtLeast(0)
        val loopLimit = maxOf(argCutoff, inlineCutoff)
        if (loopLimit <= 0) return 0
        var compactedCount = 0

        for (i in 0 until loopLimit) {
            val (modelIdx, userIdx) = toolTurnIndexPairs[i]
            if (i < argCutoff) {
                val modelTurn = workingContents.optJSONObject(modelIdx)
                val modelParts = modelTurn?.optJSONArray("parts")
                if (modelParts != null) {
                    for (pIdx in 0 until modelParts.length()) {
                        val fc = modelParts.optJSONObject(pIdx)?.optJSONObject("functionCall") ?: continue
                        val fnName = fc.optString("name")
                        val args = fc.optJSONObject("args") ?: continue
                        if (fnName == "workspace_write_file" && args.has("content")) {
                            val content = args.optString("content")
                            if (content.length > 300 && !content.startsWith("[pruned:")) {
                                val lines = content.count { it == '\n' } + 1
                                args.put("content", "[pruned: $lines baris, ${content.length} kar. — baca ulang via code_read_lines]")
                                compactedCount += 1
                            }
                        } else if (fnName == "workspace_write_files") {
                            val arr = args.optJSONArray("files") ?: continue
                            for (fIdx in 0 until arr.length()) {
                                val item = arr.optJSONObject(fIdx) ?: continue
                                val content = item.optString("content")
                                if (content.length > 300 && !content.startsWith("[pruned:")) {
                                    val lines = content.count { it == '\n' } + 1
                                    item.put("content", "[pruned: $lines baris, ${content.length} kar.]")
                                    compactedCount += 1
                                }
                            }
                        }
                    }
                }
            }

            if (i < toolTurnIndexPairs.size - 1) {
                val userTurn = workingContents.optJSONObject(userIdx)
                val userParts = userTurn?.optJSONArray("parts")
                if (userParts != null) {
                    val keptParts = JSONArray()
                    for (pIdx in 0 until userParts.length()) {
                        val part = userParts.optJSONObject(pIdx) ?: continue
                        if (part.has("inlineData")) {
                            if (i < inlineCutoff) {
                                keptParts.put(JSONObject().put("text", "[Gambar screenshot telah dievaluasi pada putaran sebelumnya]"))
                                compactedCount += 1
                            } else {
                                keptParts.put(part)
                            }
                        } else {
                            if (i < argCutoff) {
                                val fnResp = part.optJSONObject("functionResponse")
                                val resultObj = fnResp?.optJSONObject("response")?.optJSONObject("result")
                                if (resultObj != null) {
                                    compactedCount += compactVerboseResultJson(resultObj, maxResponseStringChars)
                                }
                            }
                            keptParts.put(part)
                        }
                    }
                    userTurn.put("parts", keptParts)
                }
            }
        }
        return compactedCount
    }

    private fun compactVerboseResultJson(resultObj: JSONObject, maxChars: Int): Int {
        var hits = 0
        for (key in VERBOSE_RESULT_KEYS) {
            if (!resultObj.has(key)) continue
            val valStr = resultObj.optString(key)
            if (valStr.length > maxChars && !valStr.startsWith("[compacted:")) {
                val head = valStr.take((maxChars / 2).coerceAtLeast(100))
                val tail = valStr.takeLast((maxChars / 3).coerceAtLeast(80))
                resultObj.put(key, "[compacted: ${valStr.length} kar.] $head … $tail")
                hits += 1
            }
        }
        val filesArr = resultObj.optJSONArray("files")
        if (filesArr != null) {
            for (i in 0 until filesArr.length()) {
                val fObj = filesArr.optJSONObject(i) ?: continue
                val c = fObj.optString("content")
                if (c.length > 320 && !c.startsWith("[compacted:")) {
                    fObj.put("content", "[compacted: ${c.length} kar. — gunakan code_read_lines jika perlu baca ulang]")
                    hits += 1
                }
            }
        }
        val extraLogsObj = resultObj.optJSONObject("extraLogs")
        if (extraLogsObj != null) {
            val extraCap = (maxChars / 2).coerceAtLeast(180)
            val keys = buildList {
                val it = extraLogsObj.keys()
                while (it.hasNext()) add(it.next())
            }
            for (k in keys) {
                val v = extraLogsObj.optString(k)
                if (v.length > extraCap && !v.startsWith("[compacted:")) {
                    extraLogsObj.put(k, "[compacted: ${v.length} kar.] … ${v.takeLast(extraCap)}")
                    hits += 1
                }
            }
        }
        return hits
    }
}

internal class AgentWorkingScratchpad {
    private val touchedFiles = LinkedHashMap<String, String>()
    private val verificationNotes = ArrayDeque<String>()
    private val steeringDirectives = mutableListOf<String>()
    private var lastSelfReviewScore: Int? = null
    private var latestVerificationError: String? = null
    private var latestBundleStats: String? = null
    private var latestBrowserQaSummary: String? = null

    @Synchronized
    fun addSteeringDirective(directive: String) {
        val clean = directive.trim().replace(Regex("\\s+"), " ").take(240)
        if (clean.isNotBlank()) {
            steeringDirectives.add(clean)
            if (steeringDirectives.size > 6) steeringDirectives.removeAt(0)
        }
    }

    @Synchronized
    fun recordToolOutcome(
        toolName: String,
        args: JSONObject,
        result: AgentToolResult,
        workspaceAfter: com.adamstudio.workspace.data.model.VirtualWorkspace?,
    ) {
        when (toolName) {
            "workspace_write_file", "workspace_patch_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank() && result.ok) {
                    val lines = workspaceAfter?.files?.get(p)?.content?.let { it.count { ch -> ch == '\n' } + 1 } ?: 0
                    val warnFlag = if (!result.json.optBoolean("syntaxCheckOk", true)) " [WARN: cek sintaks]" else ""
                    touchedFiles[p] = "${if (toolName == "workspace_patch_file") "patched" else "written"} (${lines}L)$warnFlag"
                }
            }
            "workspace_write_files" -> {
                if (result.ok) {
                    val writtenArr = result.json.optJSONArray("written")
                    if (writtenArr != null) {
                        for (i in 0 until writtenArr.length()) {
                            val item = writtenArr.optJSONObject(i) ?: continue
                            val p = item.optString("path")
                            val lines = item.optInt("lines", 0)
                            if (p.isNotBlank()) touchedFiles[p] = "written (${lines}L)"
                        }
                    }
                }
            }
            "workspace_delete_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank() && result.ok) touchedFiles[p] = "deleted"
            }
            "workspace_init_project" -> {
                if (result.ok) {
                    val arr = result.json.optJSONArray("files")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val p = arr.optString(i)
                            if (p.isNotBlank()) touchedFiles[p] = "scaffolded"
                        }
                    }
                }
            }
            "workspace_rollback" -> {
                if (result.ok && result.json.optBoolean("changed", false)) {
                    result.json.optJSONArray("restoredFiles")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let { touchedFiles[it] = "rolled_back" }
                        }
                    }
                    result.json.optJSONArray("removedFiles")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let { touchedFiles[it] = "removed_by_rollback" }
                        }
                    }
                }
            }
            "workspace_verify_project", "sandbox_check_project", "sandbox_e2e_verify", "sandbox_capture_screenshot" -> {
                val sum = result.json.optString("summary").ifBlank { if (result.ok) "PASS" else "FAIL" }
                val note = "$toolName: ${if (result.ok) "PASS" else "FAIL"} ($sum)".take(140)
                if (verificationNotes.size >= 6) verificationNotes.removeFirst()
                verificationNotes.addLast(note)
                latestVerificationError = if (result.ok) {
                    null
                } else {
                    result.json.optString("error").ifBlank { sum }.take(220)
                }
                if (toolName == "workspace_verify_project") {
                    result.json.optJSONObject("selfReview")?.optInt("readinessScore", -1)?.takeIf { it >= 0 }?.let {
                        lastSelfReviewScore = it
                    }
                }
                if (toolName == "workspace_verify_project" || toolName == "sandbox_check_project") {
                    result.json.optString("bundleStatsSummary", "").takeIf { it.isNotBlank() }?.let {
                        latestBundleStats = it
                    }
                }
                if (toolName == "sandbox_capture_screenshot") {
                    result.json.optString("qaAuditHeadline", "").takeIf { it.isNotBlank() }?.let {
                        latestBrowserQaSummary = it
                    }
                } else if (toolName == "sandbox_e2e_verify") {
                    val ov = result.json.optInt("horizontalOverflowPx", 0)
                    val brk = result.json.optInt("brokenImageCount", 0)
                    val cls = result.json.optDouble("clsScore", 0.0)
                    latestBrowserQaSummary = "E2E=${if (result.ok) "PASS" else "FAIL"}, overflow=${ov}px, brokenImg=$brk, cls=${String.format(java.util.Locale.US, "%.2f", cls)}"
                }
            }
            "workspace_self_review" -> {
                result.json.optInt("readinessScore", -1).takeIf { it >= 0 }?.let { lastSelfReviewScore = it }
            }
        }
    }

    @Synchronized
    fun renderCompactBlock(checkpointSummary: String? = null): String {
        if (touchedFiles.isEmpty() && verificationNotes.isEmpty() && steeringDirectives.isEmpty() && checkpointSummary.isNullOrBlank()) {
            return ""
        }
        return buildString {
            appendLine("[AGENT WORKING SCRATCHPAD — FAKTA TERVERIFIKASI SESI INI]")
            if (touchedFiles.isNotEmpty()) {
                val entries = touchedFiles.entries.toList()
                val shown = entries.takeLast(14).joinToString(", ") { "${it.key} [${it.value}]" }
                val extra = if (entries.size > 14) " (+${entries.size - 14} file lain)" else ""
                appendLine("File tersentuh (${entries.size}): $shown$extra")
            }
            if (verificationNotes.isNotEmpty()) {
                appendLine("Riwayat verifikasi: ${verificationNotes.joinToString(" | ")}")
            }
            lastSelfReviewScore?.let { sc ->
                appendLine("Skor Self-Review terakhir: $sc/100")
            }
            latestBundleStats?.takeIf { it.isNotBlank() }?.let { bs ->
                appendLine("Bundle produksi terakhir: $bs")
            }
            latestBrowserQaSummary?.takeIf { it.isNotBlank() }?.let { qa ->
                appendLine("Audit Browser QA terakhir: $qa")
            }
            latestVerificationError?.takeIf { it.isNotBlank() }?.let { err ->
                appendLine("Error verifikasi aktif: $err")
            }
            checkpointSummary?.takeIf { it.isNotBlank() }?.let { cp ->
                appendLine("Checkpoint tersedia: $cp")
            }
            if (steeringDirectives.isNotEmpty()) {
                appendLine("Arahan Live Steering user: ${steeringDirectives.joinToString(" ; ")}")
            }
        }.trim()
    }
}

internal class BehavioralVerificationTracker {
    var wroteFilesInRun: Boolean = false
        private set
    var wroteUiFilesInRun: Boolean = false
        private set
    var staticOrBuildVerified: Boolean = false
        private set
    var testPassedInRun: Boolean = false
        private set
    var e2eFailedInRun: Boolean = false
        private set
    var e2ePassedInRun: Boolean = false
        private set
    var browserQaPassedInRun: Boolean = false
        private set
    var visualIssuesPendingInRun: Boolean = false
        private set

    private val uiFileRegex = Regex("""\.(tsx|jsx|html|css|scss|vue|svelte)$""", RegexOption.IGNORE_CASE)

    private fun touchesUiFiles(toolName: String, args: JSONObject, result: AgentToolResult): Boolean {
        return when (toolName) {
            "workspace_init_project" -> true
            "workspace_write_file", "workspace_patch_file" -> {
                uiFileRegex.containsMatchIn(args.optString("path"))
            }
            "workspace_write_files" -> {
                val filesArr = args.optJSONArray("files")
                val argsMatch = filesArr != null && (0 until filesArr.length()).any { idx ->
                    uiFileRegex.containsMatchIn(filesArr.optJSONObject(idx)?.optString("path").orEmpty())
                }
                val writtenArr = result.json.optJSONArray("written")
                val resMatch = writtenArr != null && (0 until writtenArr.length()).any { idx ->
                    uiFileRegex.containsMatchIn(writtenArr.optJSONObject(idx)?.optString("path").orEmpty())
                }
                argsMatch || resMatch
            }
            "workspace_rollback" -> {
                if (!result.json.optBoolean("changed", false)) {
                    false
                } else {
                    val restored = result.json.optJSONArray("restoredFiles")
                    restored != null && (0 until restored.length()).any { idx ->
                        uiFileRegex.containsMatchIn(restored.optString(idx))
                    }
                }
            }
            else -> false
        }
    }

    fun recordToolOutcome(
        toolName: String,
        args: JSONObject,
        result: AgentToolResult,
        mutatingTools: Set<String>,
    ) {
        val ok = result.ok
        if (ok && (
                toolName in setOf("workspace_init_project", "workspace_write_file", "workspace_write_files", "workspace_patch_file") ||
                    (toolName == "workspace_rollback" && result.json.optBoolean("changed", false))
                )
        ) {
            wroteFilesInRun = true
        }
        val touchedUi = ok && touchesUiFiles(toolName, args, result)
        if (touchedUi) {
            wroteUiFilesInRun = true
            browserQaPassedInRun = false
        }
        staticOrBuildVerified = updateVerifiedStateAfterTool(
            currentVerified = staticOrBuildVerified,
            toolName = toolName,
            args = args,
            ok = ok,
            mutatingTools = mutatingTools,
        )
        if (ok && toolName in mutatingTools) {
            testPassedInRun = false
            e2ePassedInRun = false
            // Visual issue from an earlier screenshot stays pending until re-verified or cleaned
        }
        when (toolName) {
            "sandbox_check_project" -> {
                val ct = args.optString("checkType", "all").trim().lowercase()
                if (ct == "test") {
                    testPassedInRun = ok
                }
            }
            "sandbox_e2e_verify" -> {
                if (ok) {
                    e2ePassedInRun = true
                    e2eFailedInRun = false
                    visualIssuesPendingInRun = false
                    val domClean = result.json.optInt("brokenImageCount", 0) == 0 &&
                        result.json.optInt("horizontalOverflowPx", 0) == 0 &&
                        result.json.optInt("clippedElementCount", 0) == 0
                    if (domClean) {
                        browserQaPassedInRun = true
                    }
                } else {
                    e2eFailedInRun = true
                    e2ePassedInRun = false
                    browserQaPassedInRun = false
                }
            }
            "sandbox_capture_screenshot" -> {
                if (ok) {
                    val hasIssues = result.json.optBoolean("hasVisualOrRuntimeIssues", false)
                    visualIssuesPendingInRun = hasIssues
                    browserQaPassedInRun = !hasIssues
                }
            }
        }
    }

    fun hasRealTestScript(workspace: com.adamstudio.workspace.data.model.VirtualWorkspace?): Boolean {
        val pkgRaw = workspace?.files?.get("package.json")?.content ?: return false
        return runCatching {
            val scripts = JSONObject(pkgRaw).optJSONObject("scripts") ?: return@runCatching false
            val testScript = scripts.optString("test", "").trim()
            testScript.isNotBlank() && !testScript.contains("no test specified", ignoreCase = true)
        }.getOrDefault(false)
    }

    fun missingGateRequirements(
        daytonaActive: Boolean,
        workspace: com.adamstudio.workspace.data.model.VirtualWorkspace?,
    ): List<String> {
        if (!wroteFilesInRun) return emptyList()
        val missing = mutableListOf<String>()
        if (!staticOrBuildVerified) {
            missing.add("Jalankan `workspace_verify_project` hingga `ok=true` setelah perubahan kode terakhir")
        }
        if (daytonaActive && hasRealTestScript(workspace) && !testPassedInRun) {
            missing.add("Jalankan `sandbox_check_project(checkType=\"test\")` karena proyek memiliki script `test` di `package.json`")
        }
        if (e2eFailedInRun && !e2ePassedInRun) {
            missing.add("Perbaiki kegagalan E2E/API dan jalankan ulang `sandbox_e2e_verify` hingga lolos")
        }
        if (visualIssuesPendingInRun) {
            missing.add("Perbaiki temuan visual/console/DOM pada screenshot terakhir, verifikasi build, lalu ambil ulang `sandbox_capture_screenshot(..., phase=\"after\")`")
        }
        if (daytonaActive && wroteUiFilesInRun && !browserQaPassedInRun && !visualIssuesPendingInRun) {
            missing.add("Jalankan audit real-browser (`sandbox_capture_screenshot` atau `sandbox_e2e_verify`) untuk memverifikasi layout Desktop/Mobile, gambar, dan bebas error runtime")
        }
        return missing
    }
}

internal object GranularReadCacheHelper {
    private val globalWorkspaceReadTools = setOf(
        "code_locate",
        "workspace_list_files",
        "workspace_search",
        "workspace_self_review",
        "workspace_diff",
        "project_memory_read",
    )

    private val pathScopedWorkspaceReadTools = setOf(
        "code_outline",
        "code_read_lines",
        "workspace_file_outline",
        "workspace_read_file",
        "workspace_read_files",
    )

    fun extractMutatedPaths(toolName: String, args: JSONObject, result: AgentToolResult): Set<String>? {
        return when (toolName) {
            "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) setOf(p) else null
            }
            "workspace_write_files" -> {
                val out = linkedSetOf<String>()
                args.optJSONArray("files")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                result.json.optJSONArray("written")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                out.ifEmpty { null }
            }
            // Global mutators invalidate everything
            "workspace_init_project", "workspace_rollback", "sandbox_clone_github", "sandbox_run_command", "project_memory_update" -> null
            else -> emptySet()
        }
    }

    fun invalidate(
        readCache: MutableMap<String, JSONObject>,
        mutatedPaths: Set<String>?,
    ) {
        if (mutatedPaths == null) {
            readCache.clear()
            return
        }
        if (mutatedPaths.isEmpty()) return
        val keysToRemove = readCache.keys.filter { cacheKey ->
            val toolName = cacheKey.substringBefore("::")
            when (toolName) {
                in globalWorkspaceReadTools -> true
                in pathScopedWorkspaceReadTools -> {
                    val argsRaw = cacheKey.substringAfter("::", "")
                    mutatedPaths.any { p -> argsRaw.contains(p) }
                }
                else -> false
            }
        }
        keysToRemove.forEach { readCache.remove(it) }
    }
}
