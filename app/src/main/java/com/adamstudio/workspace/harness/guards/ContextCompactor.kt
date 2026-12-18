package com.adamstudio.workspace.harness.guards

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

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
