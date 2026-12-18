package com.adamstudio.workspace.harness.guards

import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.DEFAULT_MUTATING_TOOLS
import org.json.JSONArray
import org.json.JSONObject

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
