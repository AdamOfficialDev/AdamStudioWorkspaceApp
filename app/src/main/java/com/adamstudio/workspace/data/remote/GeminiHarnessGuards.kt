package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.PersistedVisualBaseline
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
    private val readCallsByTarget = HashMap<String, Int>()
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
                reason = "HARNESS ANTI-DOOM-LOOP: Panggilan `$toolName` identik sudah diulang $nextConsecutive kali berturut-turut. Dilarang mengulang argumen yang sama persis—gunakan `code_trace_feature`, `workspace_read_files`, `sandbox_read_logs`, atau langsung lakukan perubahan kode.",
                repeatCount = nextConsecutive,
            )
        }

        // Catch alternating / sliding-window read thrashing (e.g. A -> B -> A -> B with shifting lines)
        if (toolName in READ_LOOP_GUARD_TOOLS) {
            val targetKey = extractReadLoopTargetKey(toolName, args)
            if (targetKey != null) {
                val nextTargetReads = (readCallsByTarget[targetKey] ?: 0) + 1
                readCallsByTarget[targetKey] = nextTargetReads
                if (nextTargetReads >= 8) {
                    return DoomLoopDecision(
                        action = DoomLoopAction.ABORT,
                        reason = "Eksekusi dihentikan oleh anti-read-loop: `$targetKey` dibaca/ditrace $nextTargetReads kali dalam satu sesi tanpa mutasi.",
                        repeatCount = nextTargetReads,
                    )
                }
                if (nextTargetReads >= 5) {
                    totalPivotWarnings += 1
                    return DoomLoopDecision(
                        action = DoomLoopAction.FORCE_PIVOT,
                        reason = "HARNESS ANTI-READ-LOOP: Kamu sudah membaca `$targetKey` sebanyak $nextTargetReads kali tanpa mengeditnya. Gunakan isi yang sudah dibaca di konteks, panggil `workspace_read_files(symbolName=...)` / `code_trace_feature` 1x, atau langsung terapkan perbaikan dengan `workspace_patch_files`.",
                        repeatCount = nextTargetReads,
                    )
                }
            }
        }

        return DoomLoopDecision(DoomLoopAction.ALLOW, repeatCount = nextConsecutive)
    }

    fun recordAfterExecution(toolName: String, args: JSONObject, ok: Boolean): DoomLoopDecision {
        val sig = canonicalSignature(toolName, args)
        if (ok) {
            consecutiveFailuresBySig.remove(sig)
            totalFailuresBySig.remove(sig)
            if (isActionAwareMutatingToolCall(toolName, args, mutatingTools)) {
                // Code state changed, so verify/check/e2e/edit failures & read counters from prior revision can reset cleanly
                val isGlobalVerifyOrCmdKey: (String) -> Boolean = { k ->
                    k.startsWith("workspace_verify_project::") ||
                        k.startsWith("sandbox_check_project::") ||
                        k.startsWith("sandbox_e2e_verify::") ||
                        k.startsWith("sandbox_run_command::") ||
                        k.startsWith("sandbox_server::")
                }
                val isFileEditKey: (String) -> Boolean = { k ->
                    k.startsWith("workspace_patch_file::") ||
                        k.startsWith("workspace_patch_files::") ||
                        k.startsWith("workspace_write_file::") ||
                        k.startsWith("workspace_write_files::")
                }
                val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(
                    toolName = toolName,
                    args = args,
                    result = AgentToolResult(true, JSONObject()),
                )
                val isResettableKey: (String) -> Boolean = { k -> isGlobalVerifyOrCmdKey(k) || isFileEditKey(k) }
                val isTotalResettableKey: (String) -> Boolean = { k ->
                    when {
                        isGlobalVerifyOrCmdKey(k) -> true
                        isFileEditKey(k) -> if (mutatedPaths == null) {
                            true
                        } else {
                            val normKey = k.replace("\\/", "/")
                            mutatedPaths.any { p ->
                                normKey.contains("\"$p\"") || normKey.contains("\"./$p\"") || normKey.contains("\"/$p\"")
                            }
                        }
                        else -> false
                    }
                }
                consecutiveFailuresBySig.keys.filter(isResettableKey).forEach { consecutiveFailuresBySig.remove(it) }
                totalFailuresBySig.keys.filter(isTotalResettableKey).forEach { totalFailuresBySig.remove(it) }
                readCallsByTarget.clear()
                totalPivotWarnings = (totalPivotWarnings - 1).coerceAtLeast(0)
                consecutiveSameCount = 1
            } else if (toolName in setOf("workspace_verify_project", "sandbox_check_project", "sandbox_e2e_verify")) {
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
                reason = "HARNESS ANTI-DOOM-LOOP: `$toolName` gagal $nextConsecFail kali berturut-turut dengan argumen yang sama. Hentikan percobaan berulang yang identik! Analisis akar masalah dulu (baca target via `workspace_read_files`, cek log server via `sandbox_read_logs`, atau ubah strategi patch/command).",
                repeatCount = nextConsecFail,
            )
        }
        return DoomLoopDecision(DoomLoopAction.ALLOW, repeatCount = nextConsecFail)
    }

    private fun extractReadLoopTargetKey(toolName: String, args: JSONObject): String? {
        return when (toolName) {
            "workspace_read_files" -> {
                val arr = args.optJSONArray("files")
                val singlePath = args.optString("path").trim()
                when {
                    arr != null && arr.length() == 1 -> {
                        val item = arr.optJSONObject(0)
                        val p = item?.optString("path")?.trim().orEmpty()
                        val sym = item?.optString("symbolName")?.ifBlank { item.optString("symbol") }?.trim().orEmpty()
                        val outline = item?.optBoolean("outlineOnly", false) == true
                        val rangeSuffix = if (item != null) extractLineRangeSuffix(item) else ""
                        when {
                            p.isBlank() -> null
                            sym.isNotBlank() -> "symbol:$p#$sym"
                            outline -> "outline:$p"
                            else -> "file:$p$rangeSuffix"
                        }
                    }
                    arr != null && arr.length() > 1 -> {
                        val entries = (0 until arr.length())
                            .mapNotNull { idx ->
                                val item = arr.optJSONObject(idx) ?: return@mapNotNull null
                                val p = item.optString("path").trim().takeIf { s -> s.isNotBlank() } ?: return@mapNotNull null
                                val sym = item.optString("symbolName").ifBlank { item.optString("symbol") }.trim()
                                val outline = item.optBoolean("outlineOnly", false)
                                val rangeSuffix = extractLineRangeSuffix(item)
                                when {
                                    sym.isNotBlank() -> "$p#$sym"
                                    outline -> "$p:outline"
                                    else -> "$p$rangeSuffix"
                                }
                            }
                            .sorted()
                        if (entries.isNotEmpty()) "batch:${entries.joinToString(",")}" else null
                    }
                    singlePath.isNotBlank() -> {
                        val sym = args.optString("symbolName").ifBlank { args.optString("symbol") }.trim()
                        val outline = args.optBoolean("outlineOnly", false)
                        val rangeSuffix = extractLineRangeSuffix(args)
                        when {
                            sym.isNotBlank() -> "symbol:$singlePath#$sym"
                            outline -> "outline:$singlePath"
                            else -> "file:$singlePath$rangeSuffix"
                        }
                    }
                    else -> null
                }
            }
            "workspace_read_file" -> {
                val p = args.optString("path").trim()
                if (p.isNotBlank()) "file:$p${extractLineRangeSuffix(args)}" else null
            }
            "code_read_lines", "github_read_file", "code_outline", "workspace_file_outline" -> {
                val p = args.optString("path").trim()
                if (p.isNotBlank()) "file:$p" else null
            }
            "code_read_symbol" -> {
                val p = args.optString("path").trim()
                val s = args.optString("symbolName").ifBlank { args.optString("symbol") }.trim()
                if (p.isNotBlank() && s.isNotBlank()) "symbol:$p#$s" else if (p.isNotBlank()) "file:$p" else null
            }
            "code_locate" -> {
                val kind = args.optString("kind", "all").trim().lowercase()
                val dir = args.optString("dir").ifBlank { args.optString("directory") }.trim()
                val q = args.optString("query").ifBlank { args.optString("pattern") }.trim().lowercase()
                if (q.isNotBlank() || kind == "tree" || dir.isNotBlank()) "locate:$kind:$dir:$q" else null
            }
            "workspace_search", "github_search_code" -> {
                val q = args.optString("query").ifBlank { args.optString("pattern") }.trim().lowercase()
                if (q.isNotBlank()) "query:$toolName:$q" else null
            }
            "code_trace_feature" -> {
                val q = args.optString("query").ifBlank { args.optString("featureQuery") }.trim().lowercase()
                val ep = args.optString("entryPath").trim()
                when {
                    q.isNotBlank() && ep.isNotBlank() -> "trace:$q@$ep"
                    q.isNotBlank() -> "trace:$q"
                    ep.isNotBlank() -> "trace:$ep"
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun extractLineRangeSuffix(obj: JSONObject): String {
        val start = obj.optInt("startLine", 0)
        val end = obj.optInt("endLine", 0)
        return if (start > 0 || end > 0) {
            val s = start.coerceAtLeast(1)
            val e = if (end > 0) end.toString() else "end"
            ":L$s-$e"
        } else {
            ""
        }
    }

    companion object {
        private val READ_LOOP_GUARD_TOOLS = setOf(
            "workspace_read_files",
            "code_read_lines",
            "workspace_read_file",
            "github_read_file",
            "code_outline",
            "workspace_file_outline",
            "code_read_symbol",
            "code_locate",
            "workspace_search",
            "github_search_code",
            "code_trace_feature",
        )

        private val DEFAULT_MUTATING_TOOLS = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
            "generate_web_asset", "generate_remotion_audio",
            "sandbox_clone_github", "sandbox_install_packages",
        )

        private val HIGH_IMPACT_FAILURE_TOOLS = setOf(
            "workspace_init_project",
            "workspace_patch_file",
            "workspace_patch_files",
            "workspace_write_file",
            "workspace_write_files",
            "workspace_verify_project",
            "sandbox_check_project",
            "sandbox_run_command",
            "sandbox_install_packages",
            "sandbox_server",
            "sandbox_git",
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

    private val SOURCE_READ_TOOLS = setOf(
        "code_read_lines",
        "workspace_read_file",
        "workspace_read_files",
        "code_read_symbol",
        "code_trace_feature",
        "github_read_file",
    )

    fun estimateRequestTokens(
        systemInstruction: String,
        workingContents: JSONArray,
        toolsSchemaChars: Int = 0,
    ): Int {
        var chars = systemInstruction.length + toolsSchemaChars.coerceAtLeast(0)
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
        keepRecentCodeReadRounds: Int = keepRecentToolRounds,
        maxContextTokensBudget: Int = 120_000,
        toolsSchemaChars: Int = 0,
    ): TokenCompactionStats {
        val beforeTokens = estimateRequestTokens(systemInstruction, workingContents, toolsSchemaChars)
        val effectiveCodeReadRounds = maxOf(keepRecentToolRounds, keepRecentCodeReadRounds)
        var compactedParts = compactRoundWindow(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            keepRecentToolRounds = keepRecentToolRounds,
            keepRecentInlineDataRounds = keepRecentInlineDataRounds,
            keepRecentCodeReadRounds = effectiveCodeReadRounds,
            maxResponseStringChars = 900,
            forceCompactCodeReads = false,
        )

        var currentTokens = estimateRequestTokens(systemInstruction, workingContents, toolsSchemaChars)
        if (currentTokens > maxContextTokensBudget && toolTurnIndexPairs.size > 1) {
            // Escalate compaction: keep only the latest 1 round uncompacted and shrink older response strings
            compactedParts += compactRoundWindow(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                keepRecentToolRounds = 1,
                keepRecentInlineDataRounds = 1,
                keepRecentCodeReadRounds = 1,
                maxResponseStringChars = 280,
                forceCompactCodeReads = true,
            )
            currentTokens = estimateRequestTokens(systemInstruction, workingContents, toolsSchemaChars)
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
                currentTokens = estimateRequestTokens(systemInstruction, workingContents, toolsSchemaChars)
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
        keepRecentCodeReadRounds: Int = keepRecentToolRounds,
        maxResponseStringChars: Int,
        forceCompactCodeReads: Boolean = false,
    ): Int {
        val argCutoff = (toolTurnIndexPairs.size - keepRecentToolRounds).coerceAtLeast(0)
        val inlineCutoff = (toolTurnIndexPairs.size - keepRecentInlineDataRounds.coerceAtLeast(1)).coerceAtLeast(0)
        val codeReadCutoff = (toolTurnIndexPairs.size - keepRecentCodeReadRounds).coerceAtLeast(0)
        val loopLimit = maxOf(argCutoff, inlineCutoff)
        if (loopLimit <= 0) return 0
        var compactedCount = 0

        // Track newest seen paths backwards so superseded reads of an already re-read or mutated file are deduplicated
        val supersededPathsAtRound = Array(toolTurnIndexPairs.size) { emptySet<String>() }
        val seenLaterPaths = HashSet<String>()
        for (i in toolTurnIndexPairs.indices.reversed()) {
            supersededPathsAtRound[i] = seenLaterPaths.toSet()
            val (mIdx, uIdx) = toolTurnIndexPairs[i]
            val mParts = workingContents.optJSONObject(mIdx)?.optJSONArray("parts")
            if (mParts != null) {
                for (pIdx in 0 until mParts.length()) {
                    val fc = mParts.optJSONObject(pIdx)?.optJSONObject("functionCall") ?: continue
                    val fnName = fc.optString("name")
                    val args = fc.optJSONObject("args") ?: continue
                    if (fnName in setOf("workspace_write_file", "workspace_patch_file", "workspace_delete_file", "code_read_lines", "workspace_read_file", "github_read_file", "code_read_symbol")) {
                        args.optString("path").trim().takeIf { it.isNotBlank() }?.let { seenLaterPaths.add(it) }
                    } else if (fnName in setOf("workspace_write_files", "workspace_patch_files", "workspace_read_files")) {
                        args.optString("path").trim().takeIf { it.isNotBlank() }?.let { seenLaterPaths.add(it) }
                        val arr = args.optJSONArray("files")
                        if (arr != null) {
                            for (fIdx in 0 until arr.length()) {
                                arr.optJSONObject(fIdx)?.optString("path")?.trim()?.takeIf { it.isNotBlank() }?.let { seenLaterPaths.add(it) }
                            }
                        }
                    }
                }
            }
            val uParts = workingContents.optJSONObject(uIdx)?.optJSONArray("parts")
            if (uParts != null) {
                for (pIdx in 0 until uParts.length()) {
                    val resultObj = uParts.optJSONObject(pIdx)?.optJSONObject("functionResponse")?.optJSONObject("response")?.optJSONObject("result") ?: continue
                    resultObj.optString("path").trim().takeIf { it.isNotBlank() }?.let { seenLaterPaths.add(it) }
                }
            }
        }

        for (i in 0 until loopLimit) {
            val (modelIdx, userIdx) = toolTurnIndexPairs[i]
            val supersededInLaterRound = supersededPathsAtRound[i]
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
                                args.put("content", "[pruned: $lines baris, ${content.length} kar. — baca ulang via workspace_read_files]")
                                compactedCount += 1
                            }
                        } else if (fnName == "workspace_write_files") {
                            val topContent = args.optString("content")
                            if (topContent.length > 300 && !topContent.startsWith("[pruned:")) {
                                val lines = topContent.count { it == '\n' } + 1
                                args.put("content", "[pruned: $lines baris, ${topContent.length} kar. — baca ulang via workspace_read_files]")
                                compactedCount += 1
                            }
                            val arr = args.optJSONArray("files")
                            if (arr != null) {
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
                                val fnName = fnResp?.optString("name").orEmpty()
                                val resultObj = fnResp?.optJSONObject("response")?.optJSONObject("result")
                                if (resultObj != null) {
                                    val isSourceRead = fnName in SOURCE_READ_TOOLS
                                    val respPath = resultObj.optString("path").trim()
                                    val isSuperseded = respPath.isNotBlank() && respPath in supersededInLaterRound
                                    val preserveCodeRead = isSourceRead && !forceCompactCodeReads && i >= codeReadCutoff && !isSuperseded
                                    if (!preserveCodeRead) {
                                        compactedCount += compactVerboseResultJson(
                                            resultObj = resultObj,
                                            maxChars = maxResponseStringChars,
                                            supersededPaths = if (isSourceRead && !forceCompactCodeReads && i >= codeReadCutoff) supersededInLaterRound else null,
                                        )
                                    }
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

    internal fun compactSemantically(raw: String, maxChars: Int): String {
        if (raw.length <= maxChars || raw.startsWith("[compacted:")) return raw
        val lines = raw.lineSequence().toList()
        val diagnosticRx = Regex(
            """(?i)(error|fail(?:ed|ure)?|ts\d{4}|exception|typeerror|syntaxerror|referenceerror|httpErrors|consoleErrors|wcag|blocked|at\s+\S+:\d+|\b(?:src|server|app|tests?)/[\w./-]+\.(?:tsx?|jsx?|py|css|json|mjs))""",
        )
        val importantLines = lines.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && diagnosticRx.containsMatchIn(it) }
            .distinct()
            .take(10)
            .toList()
        val importantBlock = importantLines.joinToString("\n")
        val remainingBudget = (maxChars - importantBlock.length - 48).coerceAtLeast(120)
        val head = raw.take((remainingBudget * 3) / 5)
        val tail = raw.takeLast((remainingBudget * 2) / 5)
        return buildString {
            append("[compacted: ${raw.length} kar. — semantic] ")
            if (importantBlock.isNotBlank()) {
                append("Key diagnostics:\n")
                append(importantBlock.take((maxChars * 2) / 3))
                append("\n---\n")
            }
            append(head)
            append(" … ")
            append(tail)
        }
    }

    private fun compactVerboseResultJson(
        resultObj: JSONObject,
        maxChars: Int,
        supersededPaths: Set<String>? = null,
    ): Int {
        var hits = 0
        for (key in VERBOSE_RESULT_KEYS) {
            if (!resultObj.has(key)) continue
            val valStr = resultObj.optString(key)
            if (valStr.length > maxChars && !valStr.startsWith("[compacted:")) {
                resultObj.put(key, compactSemantically(valStr, maxChars))
                hits += 1
            }
        }
        val filesArr = resultObj.optJSONArray("files")
        if (filesArr != null) {
            for (i in 0 until filesArr.length()) {
                val fObj = filesArr.optJSONObject(i) ?: continue
                val fPath = fObj.optString("path").trim()
                if (supersededPaths != null && fPath !in supersededPaths) continue
                val c = fObj.optString("content")
                if (c.length > 320 && !c.startsWith("[compacted:")) {
                    fObj.put("content", "[compacted: ${c.length} kar. — versi terbaru tersedia di giliran berikutnya]")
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
                    extraLogsObj.put(k, compactSemantically(v, extraCap))
                    hits += 1
                }
            }
        }
        return hits
    }
}

internal class AgentWorkingScratchpad {
    private val touchedFiles = LinkedHashMap<String, String>()
    private val inspectedFiles = LinkedHashMap<String, String>()
    private val affectedQaTargets = linkedSetOf<String>()
    private val verificationNotes = ArrayDeque<String>()
    private val steeringDirectives = mutableListOf<String>()
    private var lastSelfReviewScore: Int? = null
    private var latestVerificationError: String? = null
    private var latestBundleStats: String? = null
    private var latestBrowserQaSummary: String? = null
    private var scaffoldSummary: String? = null

    @Synchronized
    fun addSteeringDirective(directive: String) {
        val clean = directive.trim().replace(Regex("\\s+"), " ").take(240)
        if (clean.isNotBlank()) {
            steeringDirectives.add(clean)
            if (steeringDirectives.size > 6) steeringDirectives.removeAt(0)
        }
    }

    internal data class ScratchpadSnapshot(
        val touchedFiles: Map<String, String>,
        val inspectedFiles: Map<String, String>,
        val affectedQaTargets: List<String>,
        val verificationNotes: List<String>,
        val steeringDirectives: List<String>,
        val lastSelfReviewScore: Int?,
        val latestVerificationError: String?,
        val latestBundleStats: String?,
        val latestBrowserQaSummary: String?,
        val scaffoldSummary: String?,
    )

    @Synchronized
    fun exportSnapshot(): ScratchpadSnapshot = ScratchpadSnapshot(
        touchedFiles = touchedFiles.entries.toList().takeLast(80).associate { it.key to it.value },
        inspectedFiles = inspectedFiles.entries.toList().takeLast(80).associate { it.key to it.value },
        affectedQaTargets = affectedQaTargets.toList().take(16),
        verificationNotes = verificationNotes.toList().takeLast(6),
        steeringDirectives = steeringDirectives.toList().takeLast(6),
        lastSelfReviewScore = lastSelfReviewScore,
        latestVerificationError = latestVerificationError,
        latestBundleStats = latestBundleStats,
        latestBrowserQaSummary = latestBrowserQaSummary,
        scaffoldSummary = scaffoldSummary,
    )

    @Synchronized
    fun hydrateFromJournal(journal: PersistedAgentRunJournal) {
        touchedFiles.clear()
        journal.touchedFiles.entries.toList().takeLast(80).forEach { (k, v) -> touchedFiles[k] = v }
        inspectedFiles.clear()
        journal.inspectedFiles.entries.toList().takeLast(80).forEach { (k, v) -> inspectedFiles[k] = v }
        affectedQaTargets.clear()
        journal.affectedQaTargets.take(16).forEach { affectedQaTargets.add(it) }
        verificationNotes.clear()
        journal.verificationNotes.takeLast(6).forEach { verificationNotes.addLast(it) }
        steeringDirectives.clear()
        journal.steeringDirectives.takeLast(6).forEach { steeringDirectives.add(it) }
        lastSelfReviewScore = journal.lastSelfReviewScore
        latestVerificationError = journal.latestVerificationError
        latestBundleStats = journal.latestBundleStats
        latestBrowserQaSummary = journal.latestBrowserQaSummary
        scaffoldSummary = journal.scaffoldSummary
    }

    @Synchronized
    fun recordToolOutcome(
        toolName: String,
        args: JSONObject,
        result: AgentToolResult,
        workspaceAfter: com.adamstudio.workspace.data.model.VirtualWorkspace?,
    ) {
        if (result.ok) {
            result.json.optJSONArray("qaTargets")?.let { qaArr ->
                for (i in 0 until qaArr.length()) {
                    qaArr.optString(i).trim().takeIf { it.isNotBlank() }?.let {
                        if (affectedQaTargets.size < 16) affectedQaTargets.add(it)
                    }
                }
            }
        }
        when (toolName) {
            "code_read_lines", "workspace_read_file", "github_read_file" -> {
                if (result.ok) {
                    val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("path") },
                    )
                    if (p.isNotBlank()) {
                        val s = result.json.optInt("startLine", 1)
                        val e = result.json.optInt("endLine", s)
                        val total = result.json.optInt("totalLines", e)
                        val trunc = result.json.optBoolean("truncated", false)
                        inspectedFiles[p] = if (!trunc && s <= 1 && e >= total) "full(${total}L)" else "L$s-$e/${total}L"
                    }
                }
            }
            "code_read_symbol" -> {
                if (result.ok) {
                    val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("path") },
                    )
                    val sym = result.json.optString("symbol").ifBlank { args.optString("symbol") }
                    val s = result.json.optInt("startLine", 1)
                    val e = result.json.optInt("endLine", s)
                    if (p.isNotBlank()) inspectedFiles[p] = "$sym(L$s-$e)"
                }
            }
            "workspace_read_files" -> {
                if (result.ok) {
                    val arr = result.json.optJSONArray("files")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                            if (p.isNotBlank() && item.optBoolean("ok", true)) {
                                val total = item.optInt("totalLines", 0)
                                val sym = item.optString("symbol").trim()
                                val s = item.optInt("startLine", 1)
                                val e = item.optInt("endLine", s)
                                inspectedFiles[p] = when {
                                    item.optBoolean("outlineOnly", false) -> "outline(${total}L)"
                                    sym.isNotBlank() -> "$sym(L$s-$e)"
                                    s <= 1 && e >= total -> "full(${total}L)"
                                    else -> "L$s-$e/${total}L"
                                }
                            }
                        }
                    }
                }
            }
            "code_trace_feature" -> {
                if (result.ok) {
                    val arr = result.json.optJSONArray("nodes")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                            val total = item.optInt("totalLines", 0)
                            if (p.isNotBlank() && !inspectedFiles.containsKey(p)) {
                                inspectedFiles[p] = "traced(${total}L)"
                            }
                        }
                    }
                }
            }
            "workspace_write_file", "workspace_patch_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank() && result.ok) {
                    val lines = workspaceAfter?.files?.get(p)?.content?.let { it.count { ch -> ch == '\n' } + 1 } ?: 0
                    val warnFlag = if (!result.json.optBoolean("syntaxCheckOk", true)) " [WARN: cek sintaks]" else ""
                    touchedFiles[p] = "${if (toolName == "workspace_patch_file") "patched" else "written"} (${lines}L)$warnFlag"
                    inspectedFiles[p] = "edited(${lines}L)"
                }
            }
            "workspace_write_files", "workspace_patch_files" -> {
                if (result.ok) {
                    val writtenArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                    val tag = if (toolName == "workspace_patch_files") "patched" else "written"
                    if (writtenArr != null) {
                        for (i in 0 until writtenArr.length()) {
                            val item = writtenArr.optJSONObject(i) ?: continue
                            val p = item.optString("path")
                            val lines = item.optInt("lines", 0)
                            if (p.isNotBlank()) {
                                if (item.optBoolean("deleted", false)) {
                                    touchedFiles[p] = "deleted"
                                    inspectedFiles.remove(p)
                                } else {
                                    touchedFiles[p] = "$tag (${lines}L)"
                                    inspectedFiles[p] = "edited(${lines}L)"
                                }
                            }
                        }
                    }
                }
            }
            "workspace_delete_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank() && result.ok) {
                    touchedFiles[p] = "deleted"
                    inspectedFiles.remove(p)
                }
            }
            "workspace_init_project" -> {
                if (result.ok) {
                    val tpl = result.json.optString("template", args.optString("template"))
                    val mode = result.json.optString("mode", "daytona-cli")
                    scaffoldSummary = "$tpl ($mode)"
                    val arr = result.json.optJSONArray("files")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val p = arr.optString(i)
                            if (p.isNotBlank()) touchedFiles[p] = "scaffolded"
                        }
                    }
                }
            }
            "workspace_rollback", "workspace_snapshot" -> {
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
                val ct = args.optString("checkType", "all").trim().lowercase()
                if (toolName == "workspace_verify_project" && ct == "static") {
                    result.json.optInt("readinessScore", -1).takeIf { it >= 0 }?.let { lastSelfReviewScore = it }
                } else {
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
                        val browserRan = result.json.optBoolean("browserRan", true)
                        if (!browserRan) {
                            latestBrowserQaSummary = "E2E-API=${if (result.ok) "PASS" else "FAIL"}"
                        } else {
                            val ov = result.json.optInt("horizontalOverflowPx", 0)
                            val brk = result.json.optInt("brokenImageCount", 0)
                            val cls = result.json.optDouble("clsScore", 0.0)
                            latestBrowserQaSummary = "E2E=${if (result.ok) "PASS" else "FAIL"}, overflow=${ov}px, brokenImg=$brk, cls=${String.format(java.util.Locale.US, "%.2f", cls)}"
                        }
                    }
                }
            }
            "workspace_self_review" -> {
                result.json.optInt("readinessScore", -1).takeIf { it >= 0 }?.let { lastSelfReviewScore = it }
            }
            "generate_web_asset" -> {
                if (result.ok) {
                    val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("targetPath") },
                    )
                    val fmt = result.json.optString("format", "svg")
                    if (p.isNotBlank()) touchedFiles[p] = "asset ($fmt)"
                }
            }
            "generate_remotion_audio" -> {
                if (result.ok) {
                    val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("targetPath") },
                    )
                    val kind = result.json.optString("kind", args.optString("kind", "bgm"))
                    if (p.isNotBlank()) touchedFiles[p] = "audio ($kind)"
                    val capPath = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("captionsPath"),
                    )
                    if (capPath.isNotBlank()) touchedFiles[capPath] = "captions"
                }
            }
            "delegate_subagent" -> {
                if (result.ok) {
                    val role = result.json.optString("role", args.optString("role"))
                    val staged = result.json.optJSONArray("stagedFiles")
                    if (staged != null) {
                        for (i in 0 until staged.length()) {
                            val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(staged.optString(i))
                            if (p.isNotBlank()) touchedFiles[p] = "subagent[$role]"
                        }
                    }
                }
            }
            "sandbox_install_packages" -> {
                if (result.ok) {
                    val manifest = result.json.optString("manifestPath").trim()
                    if (manifest.isNotBlank()) touchedFiles[manifest] = "packages-installed"
                }
            }
            "sandbox_env" -> {
                if (result.ok && args.optString("action", "list").trim().lowercase() in setOf("set", "unset")) {
                    val target = result.json.optString("targetFile", ".env").ifBlank { ".env" }
                    touchedFiles[target] = "env-updated"
                }
            }
            "sandbox_sync_vm" -> {
                if (result.ok && args.optString("direction", "pull").trim().lowercase() == "pull") {
                    result.json.optJSONArray("pulledPaths")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
                            if (p.isNotBlank()) inspectedFiles[p] = "vm-pulled"
                        }
                    }
                }
            }
            "sandbox_render_remotion" -> {
                val rType = result.json.optString("renderType", args.optString("renderType", "video")).ifBlank { "video" }
                val sum = result.json.optString("summary").ifBlank { if (result.ok) "PASS" else "FAIL" }
                val note = "sandbox_render_remotion[$rType]: ${if (result.ok) "PASS" else "FAIL"} ($sum)".take(140)
                if (verificationNotes.size >= 6) verificationNotes.removeFirst()
                verificationNotes.addLast(note)
                latestVerificationError = if (result.ok) {
                    null
                } else {
                    result.json.optString("error").ifBlank { sum }.take(220)
                }
            }
        }
    }

    @Synchronized
    fun renderCompactBlock(checkpointSummary: String? = null): String {
        if (touchedFiles.isEmpty() && inspectedFiles.isEmpty() && verificationNotes.isEmpty() && steeringDirectives.isEmpty() && checkpointSummary.isNullOrBlank()) {
            return ""
        }
        return buildString {
            appendLine("[AGENT WORKING SCRATCHPAD — FAKTA TERVERIFIKASI SESI INI]")
            scaffoldSummary?.takeIf { it.isNotBlank() }?.let { sc ->
                appendLine("Scaffold proyek aktif: $sc")
            }
            if (inspectedFiles.isNotEmpty()) {
                val inspEntries = inspectedFiles.entries.toList()
                val shown = inspEntries.takeLast(16).joinToString(", ") { "${it.key} [${it.value}]" }
                val extra = if (inspEntries.size > 16) " (+${inspEntries.size - 16} file)" else ""
                appendLine("File sudah diinspeksi (jangan baca ulang tanpa perubahan): $shown$extra")
            }
            if (touchedFiles.isNotEmpty()) {
                val entries = touchedFiles.entries.toList()
                val shown = entries.takeLast(16).joinToString(", ") { "${it.key} [${it.value}]" }
                val extra = if (entries.size > 16) " (+${entries.size - 16} file lain)" else ""
                appendLine("File tersentuh (${entries.size}): $shown$extra")
            }
            if (affectedQaTargets.isNotEmpty()) {
                appendLine("Target QA terdampak (Diff-Aware): ${affectedQaTargets.take(10).joinToString(", ")}")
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

internal data class VisualCaptureIssueSnapshot(
    val wcagContrastIssueCount: Int = 0,
    val clippedElementCount: Int = 0,
    val placeholderTextCount: Int = 0,
    val unloadedFontCount: Int = 0,
    val deadControlCount: Int = 0,
    val emptySvgCount: Int = 0,
    val rawHtmlControlCount: Int = 0,
    val missingCustomScrollbarCount: Int = 0,
    val distortedImageCount: Int = 0,
    val smallTapTargetCount: Int = 0,
    val overlapIssueCount: Int = 0,
    val gradientCount: Int = 0,
    val garishGradientCount: Int = 0,
    val stuckHiddenCount: Int = 0,
    val captureCount: Int = 1,
)

internal class BehavioralVerificationTracker(
    private val allowGradients: Boolean = true,
    private val allowMultiStopGradients: Boolean = false,
    private val isReanimateMode: Boolean = false,
) {
    var wroteFilesInRun: Boolean = false
        private set
    var wroteUiFilesInRun: Boolean = false
        private set
    var minorNonLayoutUiOnlyInRun: Boolean = false
        private set
    var wroteInteractiveCodeInRun: Boolean = false
        private set
    var staticOrBuildVerified: Boolean = false
        private set
    var vmBuildPassedInRun: Boolean = false
        private set
    var selfReviewRunInRun: Boolean = false
        private set
    var hasSelfReviewBlockers: Boolean = false
        private set
    var testPassedInRun: Boolean = false
        private set
    var e2eFailedInRun: Boolean = false
        private set
    var e2ePassedInRun: Boolean = false
        private set
    var browserQaPassedInRun: Boolean = false
        private set
    var screenshotCapturedInRun: Boolean = false
        private set
    var visualIssuesPendingInRun: Boolean = false
        private set
    var hasCriticalVisualBlockerInRun: Boolean = false
        private set
    var customUiWriteBatchCount: Int = 0
        private set
    var touchedRemotionInRun: Boolean = false
        private set
    var remotionRenderedInRun: Boolean = false
        private set

    private var beforeVisualBaseline: VisualCaptureIssueSnapshot? = null
    private var requiresMandatoryVisualScreenshot: Boolean = false
    private val touchedUiPathsInRun = LinkedHashSet<String>()
    private val _softVisualPolishNotesInRun = mutableListOf<String>()
    val softVisualPolishNotesInRun: List<String> get() = _softVisualPolishNotesInRun.toList()

    fun hydrateFromJournal(journal: PersistedAgentRunJournal) {
        wroteFilesInRun = journal.wroteFilesInRun
        wroteUiFilesInRun = journal.wroteUiFilesInRun
        minorNonLayoutUiOnlyInRun = journal.minorNonLayoutUiOnlyInRun
        wroteInteractiveCodeInRun = journal.wroteInteractiveCodeInRun
        staticOrBuildVerified = journal.staticOrBuildVerified
        vmBuildPassedInRun = journal.vmBuildPassedInRun
        selfReviewRunInRun = journal.selfReviewRunInRun
        hasSelfReviewBlockers = journal.hasSelfReviewBlockers
        testPassedInRun = journal.testPassedInRun
        e2eFailedInRun = journal.e2eFailedInRun
        e2ePassedInRun = journal.e2ePassedInRun
        browserQaPassedInRun = journal.browserQaPassedInRun
        screenshotCapturedInRun = journal.screenshotCapturedInRun
        visualIssuesPendingInRun = journal.visualIssuesPendingInRun
        hasCriticalVisualBlockerInRun = journal.hasCriticalVisualBlockerInRun
        customUiWriteBatchCount = journal.customUiWriteBatchCount
        requiresMandatoryVisualScreenshot = journal.requiresMandatoryVisualScreenshot
        touchedRemotionInRun = journal.touchedRemotionInRun
        remotionRenderedInRun = journal.remotionRenderedInRun
        touchedUiPathsInRun.clear()
        touchedUiPathsInRun.addAll(journal.touchedUiPathsInRun.take(64))
        _softVisualPolishNotesInRun.clear()
        _softVisualPolishNotesInRun.addAll(journal.softVisualPolishNotesInRun.take(24))
        beforeVisualBaseline = journal.beforeVisualBaseline?.let { b ->
            VisualCaptureIssueSnapshot(
                wcagContrastIssueCount = b.wcagContrastIssueCount,
                clippedElementCount = b.clippedElementCount,
                placeholderTextCount = b.placeholderTextCount,
                unloadedFontCount = b.unloadedFontCount,
                deadControlCount = b.deadControlCount,
                emptySvgCount = b.emptySvgCount,
                rawHtmlControlCount = b.rawHtmlControlCount,
                missingCustomScrollbarCount = b.missingCustomScrollbarCount,
                distortedImageCount = b.distortedImageCount,
                smallTapTargetCount = b.smallTapTargetCount,
                overlapIssueCount = b.overlapIssueCount,
                gradientCount = b.gradientCount,
                garishGradientCount = b.garishGradientCount,
                stuckHiddenCount = b.stuckHiddenCount,
                captureCount = b.captureCount,
            )
        }
    }

    fun buildJournalSnapshot(
        lastCompletedRound: Int,
        verifyGateRetries: Int,
        lastVerifyFailureHint: String?,
        scratchpad: AgentWorkingScratchpad,
    ): PersistedAgentRunJournal {
        val sp = scratchpad.exportSnapshot()
        return PersistedAgentRunJournal(
            lastCompletedRound = lastCompletedRound,
            verifyGateRetries = verifyGateRetries,
            lastVerifyFailureHint = lastVerifyFailureHint,
            touchedFiles = sp.touchedFiles,
            inspectedFiles = sp.inspectedFiles,
            affectedQaTargets = sp.affectedQaTargets,
            verificationNotes = sp.verificationNotes,
            steeringDirectives = sp.steeringDirectives,
            lastSelfReviewScore = sp.lastSelfReviewScore,
            latestVerificationError = sp.latestVerificationError,
            latestBundleStats = sp.latestBundleStats,
            latestBrowserQaSummary = sp.latestBrowserQaSummary,
            scaffoldSummary = sp.scaffoldSummary,
            wroteFilesInRun = wroteFilesInRun,
            wroteUiFilesInRun = wroteUiFilesInRun,
            minorNonLayoutUiOnlyInRun = minorNonLayoutUiOnlyInRun,
            wroteInteractiveCodeInRun = wroteInteractiveCodeInRun,
            staticOrBuildVerified = staticOrBuildVerified,
            vmBuildPassedInRun = vmBuildPassedInRun,
            selfReviewRunInRun = selfReviewRunInRun,
            hasSelfReviewBlockers = hasSelfReviewBlockers,
            testPassedInRun = testPassedInRun,
            e2eFailedInRun = e2eFailedInRun,
            e2ePassedInRun = e2ePassedInRun,
            browserQaPassedInRun = browserQaPassedInRun,
            screenshotCapturedInRun = screenshotCapturedInRun,
            visualIssuesPendingInRun = visualIssuesPendingInRun,
            hasCriticalVisualBlockerInRun = hasCriticalVisualBlockerInRun,
            customUiWriteBatchCount = customUiWriteBatchCount,
            requiresMandatoryVisualScreenshot = requiresMandatoryVisualScreenshot,
            touchedRemotionInRun = touchedRemotionInRun,
            remotionRenderedInRun = remotionRenderedInRun,
            touchedUiPathsInRun = touchedUiPathsInRun.toList().take(64),
            softVisualPolishNotesInRun = _softVisualPolishNotesInRun.toList().take(24),
            beforeVisualBaseline = beforeVisualBaseline?.let { b ->
                PersistedVisualBaseline(
                    wcagContrastIssueCount = b.wcagContrastIssueCount,
                    clippedElementCount = b.clippedElementCount,
                    placeholderTextCount = b.placeholderTextCount,
                    unloadedFontCount = b.unloadedFontCount,
                    deadControlCount = b.deadControlCount,
                    emptySvgCount = b.emptySvgCount,
                    rawHtmlControlCount = b.rawHtmlControlCount,
                    missingCustomScrollbarCount = b.missingCustomScrollbarCount,
                    distortedImageCount = b.distortedImageCount,
                    smallTapTargetCount = b.smallTapTargetCount,
                    overlapIssueCount = b.overlapIssueCount,
                    gradientCount = b.gradientCount,
                    garishGradientCount = b.garishGradientCount,
                    stuckHiddenCount = b.stuckHiddenCount,
                    captureCount = b.captureCount,
                )
            },
            updatedAt = System.currentTimeMillis(),
        )
    }

    private val uiFileRegex = Regex("""\.(tsx|jsx|html|css|scss|vue|svelte)$""", RegexOption.IGNORE_CASE)

    private fun isRemotionScopedPath(rawPath: String): Boolean {
        val norm = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(rawPath)
        return norm.startsWith("src/remotion/", ignoreCase = true) ||
            norm.equals("remotion.config.ts", ignoreCase = true) ||
            norm.startsWith("public/audio/", ignoreCase = true)
    }

    private fun isWebUiPath(rawPath: String): Boolean {
        val norm = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (!uiFileRegex.containsMatchIn(norm)) return false
        if (isReanimateMode && isRemotionScopedPath(norm)) return false
        return true
    }
    private val structuralOrStyleUiPatchRegex = Regex(
        """(<[A-Za-z][^>]*>|</[A-Za-z]|/>|\bclassName\s*=|\bclass\s*=|\bstyle\s*=|\bsrc\s*=|\bhref\s*=|\bbackgroundImage\b|\burl\s*\(|\b(?:flex|grid|display|position|width|height|min-width|max-width|min-height|max-height|margin|padding|gap|overflow|z-index|font-size|background|color)\s*:|\b(?:flex|grid|block|inline|hidden|relative|absolute|fixed|sticky|w-|h-|min-w-|max-w-|min-h-|max-h-|p-|px-|py-|pt-|pb-|pl-|pr-|m-|mx-|my-|mt-|mb-|ml-|mr-|gap-|col-|row-|text-\[|bg-\[))""",
        RegexOption.IGNORE_CASE,
    )
    private val interactiveContentRegex = Regex(
        """(<form\b|onSubmit=|handleSubmit\b|useActionState\b|useMutation\b|trpc\b|createTRPC|axios\.|fetch\(|/api/|express\(|FastAPI\(|sqlite|prisma|drizzle|auth/|router\.(?:get|post|put|patch|delete)\b|app\.(?:get|post|put|patch|delete)\b|@app\.(?:get|post|put|patch|delete)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private fun isMinorNonLayoutUiPatch(
        toolName: String,
        args: JSONObject,
        touchedUiPaths: List<String>,
    ): Boolean {
        if (toolName != "workspace_patch_file" && toolName != "workspace_patch_files") return false
        val distinctPaths = touchedUiPaths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (distinctPaths.size != 1) return false
        val targetPath = distinctPaths.first()
        if (targetPath.endsWith(".css", ignoreCase = true) ||
            targetPath.endsWith(".scss", ignoreCase = true) ||
            targetPath.endsWith(".sass", ignoreCase = true) ||
            targetPath.endsWith(".less", ignoreCase = true) ||
            targetPath.endsWith(".html", ignoreCase = true) ||
            targetPath.endsWith(".htm", ignoreCase = true)
        ) {
            return false
        }

        val hunks = mutableListOf<Pair<String, String>>()
        fun collectPatchObject(obj: JSONObject) {
            val arr = obj.optJSONArray("patches")
            if (arr != null && arr.length() > 0) {
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    hunks.add(p.optString("search") to p.optString("replace"))
                }
            } else if (obj.has("search") || obj.has("replace")) {
                hunks.add(obj.optString("search") to obj.optString("replace"))
            }
        }

        if (toolName == "workspace_patch_file") {
            collectPatchObject(args)
        } else {
            val filesArr = args.optJSONArray("files")
            if (filesArr != null && filesArr.length() > 1) return false
            if (filesArr != null && filesArr.length() == 1) {
                filesArr.optJSONObject(0)?.let(::collectPatchObject)
            } else {
                collectPatchObject(args)
            }
        }

        if (hunks.isEmpty() || hunks.size > 2) return false
        return hunks.all { (search, replace) ->
            search.length <= 280 &&
                replace.length <= 280 &&
                search.lineSequence().count() <= 4 &&
                replace.lineSequence().count() <= 4 &&
                !structuralOrStyleUiPatchRegex.containsMatchIn(search) &&
                !structuralOrStyleUiPatchRegex.containsMatchIn(replace) &&
                !interactiveContentRegex.containsMatchIn(search) &&
                !interactiveContentRegex.containsMatchIn(replace)
        }
    }

    private fun extractSoftIssueSnapshot(captures: JSONArray): VisualCaptureIssueSnapshot {
        var wcag = 0
        var clipped = 0
        var placeholder = 0
        var unloadedFonts = 0
        var deadControls = 0
        var emptySvgs = 0
        var rawHtmlControls = 0
        var missingScrollbars = 0
        var distortedImages = 0
        var smallTaps = 0
        var overlaps = 0
        var gradients = 0
        var garishGradients = 0
        var stuckHidden = 0
        for (i in 0 until captures.length()) {
            val c = captures.optJSONObject(i) ?: continue
            wcag += c.optInt("wcagContrastIssueCount", 0)
            clipped += c.optInt("clippedElementCount", 0)
            placeholder += c.optInt("placeholderTextCount", 0)
            unloadedFonts += c.optInt("unloadedFontCount", 0)
            deadControls += c.optInt("deadControlCount", 0)
            emptySvgs += c.optInt("emptySvgCount", 0)
            rawHtmlControls += c.optInt("rawHtmlControlCount", 0)
            distortedImages += c.optInt("distortedImageCount", 0)
            smallTaps += c.optInt("smallTapTargetCount", 0)
            overlaps += c.optInt("overlapIssueCount", 0)
            gradients += c.optInt("gradientCount", 0)
            garishGradients += c.optInt("garishGradientCount", 0)
            stuckHidden += c.optInt("stuckHiddenCount", 0)
            if (c.has("hasCustomScrollbar") && !c.optBoolean("hasCustomScrollbar", true)) {
                missingScrollbars += 1
            }
        }
        return VisualCaptureIssueSnapshot(
            wcagContrastIssueCount = wcag,
            clippedElementCount = clipped,
            placeholderTextCount = placeholder,
            unloadedFontCount = unloadedFonts,
            deadControlCount = deadControls,
            emptySvgCount = emptySvgs,
            rawHtmlControlCount = rawHtmlControls,
            missingCustomScrollbarCount = missingScrollbars,
            distortedImageCount = distortedImages,
            smallTapTargetCount = smallTaps,
            overlapIssueCount = overlaps,
            gradientCount = gradients,
            garishGradientCount = garishGradients,
            stuckHiddenCount = stuckHidden,
            captureCount = captures.length().coerceAtLeast(1),
        )
    }

    private fun hasSevereCaptureIssue(captures: JSONArray): Boolean {
        for (i in 0 until captures.length()) {
            val c = captures.optJSONObject(i) ?: continue
            val consoleErrs = c.optJSONArray("consoleErrors")?.length() ?: 0
            val pageErrs = c.optJSONArray("pageErrors")?.length() ?: 0
            val httpErrs = c.optJSONArray("httpErrors")?.length() ?: 0
            val actErrs = c.optJSONArray("actionErrors")?.length() ?: 0
            val overflow = c.optInt("horizontalOverflowPx", 0)
            val rootLen = c.optInt("rootTextLength", 1)
            val brokenImg = c.optInt("brokenImageCount", 0)
            val overlap = c.optInt("overlapIssueCount", 0)
            val distorted = c.optInt("distortedImageCount", 0)
            val maxLongTaskMs = c.optInt("maxLongTaskMs", 0)
            val cls = c.optDouble("clsScore", 0.0)
            if (consoleErrs > 0 || pageErrs > 0 || httpErrs > 0 || actErrs > 0 ||
                overflow > 0 || rootLen == 0 || brokenImg > 0 || overlap > 0 || distorted > 0 ||
                maxLongTaskMs >= 250 || (!cls.isNaN() && cls > 0.25)
            ) {
                return true
            }
        }
        return false
    }

    private fun extractAllTouchedPaths(toolName: String, args: JSONObject, result: AgentToolResult): List<String> {
        return when (toolName) {
            "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) listOf(p) else emptyList()
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val collected = linkedSetOf<String>()
                val singleArg = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (singleArg.isNotBlank()) collected.add(singleArg)
                val filesArr = args.optJSONArray("files")
                if (filesArr != null) {
                    for (idx in 0 until filesArr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            filesArr.optJSONObject(idx)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) collected.add(p)
                    }
                }
                val writtenArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                if (writtenArr != null) {
                    for (idx in 0 until writtenArr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            writtenArr.optJSONObject(idx)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) collected.add(p)
                    }
                }
                collected.toList()
            }
            "delegate_subagent" -> {
                val stagedArr = result.json.optJSONArray("stagedFiles")
                buildList {
                    if (stagedArr != null) {
                        for (idx in 0 until stagedArr.length()) {
                            val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(stagedArr.optString(idx))
                            if (p.isNotBlank()) add(p)
                        }
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun extractTouchedUiPaths(toolName: String, args: JSONObject, result: AgentToolResult): List<String> {
        return when (toolName) {
            "workspace_init_project" -> {
                val tpl = args.optString("template", "vite-react-ts")
                val normTpl = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeTemplateId(tpl)
                if (normTpl != "remotion" && !com.adamstudio.workspace.domain.WorkspaceEngine.isBackendOnlyTemplate(tpl)) {
                    listOf("index.html")
                } else {
                    emptyList()
                }
            }
            "generate_web_asset" -> if (isReanimateMode) emptyList() else listOf("public/web-asset")
            "workspace_write_file", "workspace_patch_file" -> {
                val p = args.optString("path").trim()
                if (isWebUiPath(p)) listOf(p) else emptyList()
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val collected = linkedSetOf<String>()
                val singleArg = args.optString("path").trim()
                if (isWebUiPath(singleArg)) collected.add(singleArg)
                val filesArr = args.optJSONArray("files")
                if (filesArr != null) {
                    for (idx in 0 until filesArr.length()) {
                        val p = filesArr.optJSONObject(idx)?.optString("path").orEmpty().trim()
                        if (isWebUiPath(p)) collected.add(p)
                    }
                }
                val writtenArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                if (writtenArr != null) {
                    for (idx in 0 until writtenArr.length()) {
                        val p = writtenArr.optJSONObject(idx)?.optString("path").orEmpty().trim()
                        if (isWebUiPath(p)) collected.add(p)
                    }
                }
                collected.toList()
            }
            "workspace_rollback", "workspace_snapshot" -> {
                if (!result.json.optBoolean("changed", false)) {
                    emptyList()
                } else {
                    val restored = result.json.optJSONArray("restoredFiles")
                    buildList {
                        if (restored != null) {
                            for (idx in 0 until restored.length()) {
                                val p = restored.optString(idx).trim()
                                if (isWebUiPath(p)) add(p)
                            }
                        }
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun touchesUiFiles(toolName: String, args: JSONObject, result: AgentToolResult): Boolean {
        return extractTouchedUiPaths(toolName, args, result).isNotEmpty()
    }

    private fun touchesInteractiveFlow(toolName: String, args: JSONObject): Boolean {
        return when (toolName) {
            "workspace_write_file" -> interactiveContentRegex.containsMatchIn(args.optString("content"))
            "workspace_patch_file" -> interactiveContentRegex.containsMatchIn(args.optString("replace"))
            "workspace_write_files" -> {
                val arr = args.optJSONArray("files")
                val arrMatch = arr != null && (0 until arr.length()).any { i ->
                    interactiveContentRegex.containsMatchIn(arr.optJSONObject(i)?.optString("content").orEmpty())
                }
                arrMatch || interactiveContentRegex.containsMatchIn(args.optString("content"))
            }
            "workspace_patch_files" -> {
                val arr = args.optJSONArray("files")
                val arrMatch = arr != null && (0 until arr.length()).any { i ->
                    val item = arr.optJSONObject(i)
                    val direct = interactiveContentRegex.containsMatchIn(item?.optString("replace").orEmpty())
                    val patchesArr = item?.optJSONArray("patches")
                    val nested = patchesArr != null && (0 until patchesArr.length()).any { j ->
                        interactiveContentRegex.containsMatchIn(patchesArr.optJSONObject(j)?.optString("replace").orEmpty())
                    }
                    direct || nested
                }
                val topPatches = args.optJSONArray("patches")
                val topNested = topPatches != null && (0 until topPatches.length()).any { j ->
                    interactiveContentRegex.containsMatchIn(topPatches.optJSONObject(j)?.optString("replace").orEmpty())
                }
                arrMatch || topNested || interactiveContentRegex.containsMatchIn(args.optString("replace"))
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
        val stagedArr = result.json.optJSONArray("stagedFiles")
        val subAgentWroteFiles = ok && toolName == "delegate_subagent" && (
            (stagedArr?.length() ?: 0) > 0 || result.json.optBoolean("workspaceUpdated", false)
            )
        val isSnapshotRollback = toolName == "workspace_snapshot" && isWorkspaceSnapshotRollback(args)
        if (ok && (
                toolName in setOf(
                    "workspace_init_project",
                    "workspace_write_file",
                    "workspace_write_files",
                    "workspace_patch_file",
                    "workspace_patch_files",
                    "generate_web_asset",
                    "generate_remotion_audio",
                    "sandbox_install_packages",
                ) ||
                    ((toolName == "workspace_rollback" || isSnapshotRollback) && result.json.optBoolean("changed", false)) ||
                    (toolName == "sandbox_sync_vm" && args.optString("direction", "pull").trim().lowercase() == "pull" && result.json.optInt("pulledCount", 0) > 0) ||
                    subAgentWroteFiles
                )
        ) {
            wroteFilesInRun = true
        }
        val touchedAllPaths = if (ok) extractAllTouchedPaths(toolName, args, result) else emptyList()
        val initRemotionTemplate = ok &&
            toolName == "workspace_init_project" &&
            com.adamstudio.workspace.domain.WorkspaceEngine.normalizeTemplateId(
                args.optString("template", "vite-react-ts"),
            ) == "remotion"
        val touchedRemotionAssetOrCode = ok && (
            initRemotionTemplate ||
                toolName == "generate_remotion_audio" ||
                (isReanimateMode && toolName == "generate_web_asset") ||
                touchedAllPaths.any { isRemotionScopedPath(it) }
            )
        if (touchedRemotionAssetOrCode) {
            touchedRemotionInRun = true
        }
        val directUiPaths = if (ok) extractTouchedUiPaths(toolName, args, result) else emptyList()
        val subAgentUiPaths = if (subAgentWroteFiles && stagedArr != null) {
            (0 until stagedArr.length())
                .map { stagedArr.optString(it).trim() }
                .filter { isWebUiPath(it) }
        } else {
            emptyList()
        }
        val allTouchedUiPaths = directUiPaths + subAgentUiPaths
        val touchedUi = allTouchedUiPaths.isNotEmpty()
        if (touchedUi) {
            val wasUiWrittenBefore = wroteUiFilesInRun
            val singlePath = allTouchedUiPaths.distinct().singleOrNull()
            val allSameSinglePath = singlePath != null &&
                (touchedUiPathsInRun.isEmpty() || touchedUiPathsInRun.all { it == singlePath })
            val isMinorUiPatch = !wroteInteractiveCodeInRun &&
                !touchesInteractiveFlow(toolName, args) &&
                isMinorNonLayoutUiPatch(toolName, args, allTouchedUiPaths)
            val nextMinorOnly = if (!wasUiWrittenBefore) {
                isMinorUiPatch
            } else {
                minorNonLayoutUiOnlyInRun && isMinorUiPatch && allSameSinglePath
            }
            minorNonLayoutUiOnlyInRun = nextMinorOnly
            wroteUiFilesInRun = true
            if (!nextMinorOnly) {
                browserQaPassedInRun = false
                screenshotCapturedInRun = false
            }
            touchedUiPathsInRun.addAll(allTouchedUiPaths)
            if (toolName != "workspace_init_project") {
                customUiWriteBatchCount += 1
            }
            val touchedStyleOrHtml = allTouchedUiPaths.any { path ->
                path.endsWith(".css", ignoreCase = true) ||
                    path.endsWith(".scss", ignoreCase = true) ||
                    path.endsWith(".html", ignoreCase = true)
            }
            if (!nextMinorOnly && (
                    toolName == "workspace_init_project" ||
                        toolName == "generate_web_asset" ||
                        touchedStyleOrHtml ||
                        touchedUiPathsInRun.size >= 2
                    )
            ) {
                requiresMandatoryVisualScreenshot = true
            }
        }
        val remotionOnlyMutation = isReanimateMode &&
            touchedAllPaths.isNotEmpty() &&
            touchedAllPaths.all { isRemotionScopedPath(it) }
        if (ok && !remotionOnlyMutation && touchesInteractiveFlow(toolName, args)) {
            wroteInteractiveCodeInRun = true
        }
        staticOrBuildVerified = if (subAgentWroteFiles) {
            false
        } else {
            updateVerifiedStateAfterTool(
                currentVerified = staticOrBuildVerified,
                toolName = toolName,
                args = args,
                ok = ok,
                mutatingTools = mutatingTools,
            )
        }
        if (ok && (isActionAwareMutatingToolCall(toolName, args, mutatingTools) || subAgentWroteFiles)) {
            vmBuildPassedInRun = false
            testPassedInRun = false
            e2ePassedInRun = false
            remotionRenderedInRun = false
            hasSelfReviewBlockers = false
            // Visual issue from an earlier screenshot stays pending until re-verified or cleaned
        }
        when (toolName) {
            "workspace_self_review" -> {
                selfReviewRunInRun = true
                hasSelfReviewBlockers = (result.json.optJSONArray("blockers")?.length() ?: 0) > 0
            }
            "workspace_verify_project" -> {
                val ct = args.optString("checkType", "all").trim().lowercase()
                when (ct) {
                    "static" -> {
                        selfReviewRunInRun = true
                        hasSelfReviewBlockers = (result.json.optJSONArray("blockers")?.length() ?: 0) > 0
                    }
                    "test" -> {
                        testPassedInRun = ok
                    }
                    else -> {
                        vmBuildPassedInRun = ok && (result.json.optBoolean("vmBuildRan", false) || ct == "build")
                        val srObj = result.json.optJSONObject("selfReview")
                        if (srObj != null) {
                            selfReviewRunInRun = true
                            hasSelfReviewBlockers = (srObj.optJSONArray("blockers")?.length() ?: 0) > 0
                        }
                    }
                }
            }
            "sandbox_check_project" -> {
                val ct = args.optString("checkType", "all").trim().lowercase()
                if (ct == "test") {
                    testPassedInRun = ok
                } else if (ct in setOf("all", "build", "")) {
                    vmBuildPassedInRun = ok
                }
            }
            "sandbox_e2e_verify" -> {
                val browserRan = result.json.optBoolean("browserRan", true)
                if (ok) {
                    e2ePassedInRun = true
                    e2eFailedInRun = false
                    if (browserRan) {
                        val domClean = result.json.optInt("brokenImageCount", 0) == 0 &&
                            result.json.optInt("horizontalOverflowPx", 0) == 0 &&
                            result.json.optInt("clippedElementCount", 0) == 0 &&
                            result.json.optInt("wcagContrastIssueCount", 0) == 0 &&
                            result.json.optInt("placeholderTextCount", 0) == 0
                        if (domClean) {
                            browserQaPassedInRun = true
                        }
                    }
                } else {
                    e2eFailedInRun = true
                    e2ePassedInRun = false
                    if (browserRan) browserQaPassedInRun = false
                }
            }
            "sandbox_capture_screenshot" -> {
                if (ok) {
                    val phase = result.json.optString("phase", args.optString("phase", "check"))
                        .trim()
                        .lowercase()
                    val capturesArr = result.json.optJSONArray("captures")
                    if (phase == "before") {
                        if (capturesArr != null && capturesArr.length() > 0) {
                            beforeVisualBaseline = extractSoftIssueSnapshot(capturesArr)
                        }
                        visualIssuesPendingInRun = false
                        hasCriticalVisualBlockerInRun = false
                        _softVisualPolishNotesInRun.clear()
                        browserQaPassedInRun = false
                    } else {
                        _softVisualPolishNotesInRun.clear()
                        val (hasCritical, hasSoftPolish) = if (capturesArr != null && capturesArr.length() > 0) {
                            val severe = hasSevereCaptureIssue(capturesArr)
                            val snap = extractSoftIssueSnapshot(capturesArr)
                            val base = beforeVisualBaseline
                            val baseN = (base?.captureCount ?: 1).coerceAtLeast(1)
                            val snapN = snap.captureCount.coerceAtLeast(1)
                            fun exceededOrRegressed(cur: Int, prev: Int?, minAbsolute: Int = 1): Boolean =
                                if (prev == null) {
                                    cur >= minAbsolute
                                } else {
                                    cur.toLong() * baseN > prev.toLong() * snapN
                                }

                            val criticalRegressionOrNew =
                                exceededOrRegressed(snap.wcagContrastIssueCount, base?.wcagContrastIssueCount) ||
                                    exceededOrRegressed(snap.clippedElementCount, base?.clippedElementCount) ||
                                    exceededOrRegressed(snap.placeholderTextCount, base?.placeholderTextCount) ||
                                    exceededOrRegressed(snap.distortedImageCount, base?.distortedImageCount) ||
                                    exceededOrRegressed(snap.overlapIssueCount, base?.overlapIssueCount) ||
                                    exceededOrRegressed(snap.stuckHiddenCount, base?.stuckHiddenCount) ||
                                    (!allowGradients && exceededOrRegressed(snap.gradientCount, base?.gradientCount)) ||
                                    (!allowMultiStopGradients && exceededOrRegressed(snap.garishGradientCount, base?.garishGradientCount))

                            if (exceededOrRegressed(snap.rawHtmlControlCount, base?.rawHtmlControlCount)) {
                                _softVisualPolishNotesInRun.add("${snap.rawHtmlControlCount} kontrol HTML bawaan browser")
                            }
                            if (exceededOrRegressed(snap.missingCustomScrollbarCount, base?.missingCustomScrollbarCount)) {
                                _softVisualPolishNotesInRun.add("scrollbar default OS belum custom thin scrollbar")
                            }
                            if (exceededOrRegressed(snap.unloadedFontCount, base?.unloadedFontCount)) {
                                _softVisualPolishNotesInRun.add("${snap.unloadedFontCount} custom font belum termuat")
                            }
                            if (exceededOrRegressed(snap.deadControlCount, base?.deadControlCount, minAbsolute = 2)) {
                                _softVisualPolishNotesInRun.add("${snap.deadControlCount} kontrol/tautan placeholder (#)")
                            }
                            if (exceededOrRegressed(snap.emptySvgCount, base?.emptySvgCount, minAbsolute = 2)) {
                                _softVisualPolishNotesInRun.add("${snap.emptySvgCount} SVG kosong")
                            }
                            if (exceededOrRegressed(snap.smallTapTargetCount, base?.smallTapTargetCount, minAbsolute = 3)) {
                                _softVisualPolishNotesInRun.add("${snap.smallTapTargetCount} target sentuh mobile < 44px")
                            }
                            (severe || criticalRegressionOrNew) to _softVisualPolishNotesInRun.isNotEmpty()
                        } else {
                            val fallbackIssue = result.json.optBoolean("hasVisualOrRuntimeIssues", false)
                            fallbackIssue to false
                        }
                        val hasBlockingIssues = hasCritical || hasSoftPolish
                        hasCriticalVisualBlockerInRun = hasCritical
                        visualIssuesPendingInRun = hasBlockingIssues
                        browserQaPassedInRun = !hasBlockingIssues
                        screenshotCapturedInRun = !hasCritical
                    }
                }
            }
            "sandbox_render_remotion" -> {
                remotionRenderedInRun = ok
            }
        }
    }

    fun hasRealTestScript(workspace: com.adamstudio.workspace.data.model.VirtualWorkspace?): Boolean {
        val files = workspace?.files ?: return false
        return files.entries.any { (path, wf) ->
            if (path == "package.json" || path.endsWith("/package.json")) {
                runCatching {
                    val scripts = JSONObject(wf.content).optJSONObject("scripts") ?: return@runCatching false
                    val testScript = scripts.optString("test", "").trim()
                    testScript.isNotBlank() && !testScript.contains("no test specified", ignoreCase = true)
                }.getOrDefault(false)
            } else {
                false
            }
        }
    }

    fun missingGateRequirements(
        daytonaActive: Boolean,
        workspace: com.adamstudio.workspace.data.model.VirtualWorkspace?,
        allowSoftPolishSkip: Boolean = false,
    ): List<String> {
        if (!wroteFilesInRun) return emptyList()
        val missing = mutableListOf<String>()
        if (!staticOrBuildVerified) {
            missing.add("Jalankan `workspace_verify_project` hingga `ok=true` setelah perubahan kode terakhir")
        }
        if (selfReviewRunInRun && hasSelfReviewBlockers) {
            missing.add("Perbaiki temuan blocker dari `workspace_verify_project` (kontrak file/API/dependensi) lalu verifikasi ulang")
        }
        if (daytonaActive && hasRealTestScript(workspace) && !testPassedInRun) {
            missing.add("Jalankan `workspace_verify_project(checkType=\"test\")` karena proyek memiliki script `test` di `package.json`")
        }
        if (e2eFailedInRun && !e2ePassedInRun) {
            missing.add("Perbaiki kegagalan E2E/API dan jalankan ulang `sandbox_e2e_verify` hingga lolos")
        }
        if (daytonaActive && wroteInteractiveCodeInRun && !e2ePassedInRun && !e2eFailedInRun) {
            missing.add("Jalankan `sandbox_e2e_verify` untuk memverifikasi form/alur interaktif atau endpoint API yang baru ditulis")
        }
        if (daytonaActive && touchedRemotionInRun && !remotionRenderedInRun) {
            missing.add("Jalankan `sandbox_render_remotion(renderType=\"still\")` (atau `renderType=\"video\"`) untuk memverifikasi hasil render visual komposisi Remotion sebelum selesai")
        }
        val effectiveVisualPending = visualIssuesPendingInRun && !(allowSoftPolishSkip && !hasCriticalVisualBlockerInRun)
        val effectiveBrowserQaPassed = browserQaPassedInRun || (allowSoftPolishSkip && !hasCriticalVisualBlockerInRun && _softVisualPolishNotesInRun.isNotEmpty())
        if (effectiveVisualPending) {
            val softHint = if (!hasCriticalVisualBlockerInRun && _softVisualPolishNotesInRun.isNotEmpty()) {
                " (${_softVisualPolishNotesInRun.joinToString(", ")})"
            } else {
                ""
            }
            missing.add("Perbaiki temuan visual/console/DOM pada screenshot terakhir$softHint, verifikasi build, lalu ambil ulang `sandbox_capture_screenshot(..., phase=\"after\")`")
        }
        val requiresBrowserQa = wroteUiFilesInRun && (
            !minorNonLayoutUiOnlyInRun ||
                wroteInteractiveCodeInRun ||
                requiresMandatoryVisualScreenshot ||
                touchedUiPathsInRun.size >= 2
            )
        if (daytonaActive && requiresBrowserQa && !effectiveBrowserQaPassed && !effectiveVisualPending) {
            missing.add("Jalankan audit real-browser (`sandbox_capture_screenshot` atau `sandbox_e2e_verify`) untuk memverifikasi layout Desktop/Mobile, gambar, dan bebas error runtime")
        } else if (daytonaActive && requiresBrowserQa && requiresMandatoryVisualScreenshot && !screenshotCapturedInRun && !effectiveVisualPending) {
            missing.add("Ambil inspeksi visual multimodal wajib menggunakan `sandbox_capture_screenshot` (Desktop & Mobile) sebelum finalisasi UI")
        }
        return missing
    }
}

internal object GranularReadCacheHelper {
    private val globalWorkspaceReadTools = setOf(
        "code_locate",
        "code_trace_feature",
        "workspace_list_files",
        "workspace_search",
        "workspace_self_review",
        "workspace_verify_project",
        "workspace_snapshot",
        "workspace_diff",
        "project_memory",
        "project_memory_read",
    )

    private val pathScopedWorkspaceReadTools = setOf(
        "code_outline",
        "code_read_lines",
        "code_read_symbol",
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
            "generate_web_asset" -> {
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("path").ifBlank { args.optString("targetPath") },
                )
                if (p.isNotBlank()) setOf(p) else null
            }
            "generate_remotion_audio" -> {
                val out = linkedSetOf<String>()
                val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("path").ifBlank { args.optString("targetPath") },
                )
                if (p.isNotBlank()) out.add(p)
                val cap = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("captionsPath"),
                )
                if (cap.isNotBlank()) out.add(cap)
                if (out.isNotEmpty()) out else null
            }
            "delegate_subagent" -> {
                val out = linkedSetOf<String>()
                result.json.optJSONArray("stagedFiles")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                if (out.isEmpty() && result.json.optBoolean("workspaceUpdated", false)) {
                    null
                } else {
                    out
                }
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val out = linkedSetOf<String>()
                args.optString("path").trim().takeIf { it.isNotBlank() }?.let { raw ->
                    val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(raw)
                    if (p.isNotBlank()) out.add(p)
                }
                args.optJSONArray("files")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                val resultArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                resultArr?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                out.ifEmpty { null }
            }
            "sandbox_install_packages" -> {
                val manifest = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("manifestPath"),
                )
                if (manifest.isNotBlank()) setOf(manifest) else null
            }
            "workspace_snapshot" -> {
                if (isWorkspaceSnapshotRollback(args)) null else emptySet()
            }
            "project_memory" -> {
                val action = args.optString("action").trim().lowercase()
                if (action == "update" || args.optString("note").isNotBlank()) null else emptySet()
            }
            "sandbox_server" -> {
                val action = args.optString("action").trim().lowercase()
                if (action == "status") emptySet() else null
            }
            // Global mutators invalidate everything
            "workspace_init_project", "workspace_rollback", "sandbox_clone_github", "sandbox_run_command",
            "sandbox_sync_vm", "sandbox_git", "sandbox_env", "sandbox_e2e_verify",
            "sandbox_process_control", "sandbox_start_preview", "project_memory_update" -> null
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
