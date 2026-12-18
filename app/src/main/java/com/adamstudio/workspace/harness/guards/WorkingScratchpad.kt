package com.adamstudio.workspace.harness.guards

import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.AgentToolResult
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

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
        workspaceAfter: VirtualWorkspace?,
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
                    val p = WorkspaceEngine.normalizeWorkspacePath(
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
                    val p = WorkspaceEngine.normalizeWorkspacePath(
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
                            val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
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
                            val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                            val total = item.optInt("totalLines", 0)
                            if (p.isNotBlank() && !inspectedFiles.containsKey(p)) {
                                inspectedFiles[p] = "traced(${total}L)"
                            }
                        }
                    }
                }
            }
            "workspace_write_file", "workspace_patch_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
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
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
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
                            latestBrowserQaSummary = "E2E=${if (result.ok) "PASS" else "FAIL"}, overflow=${ov}px, brokenImg=$brk, cls=${String.format(Locale.US, "%.2f", cls)}"
                        }
                    }
                }
            }
            "workspace_self_review" -> {
                result.json.optInt("readinessScore", -1).takeIf { it >= 0 }?.let { lastSelfReviewScore = it }
            }
            "generate_web_asset" -> {
                if (result.ok) {
                    val p = WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("targetPath") },
                    )
                    val fmt = result.json.optString("format", "svg")
                    if (p.isNotBlank()) touchedFiles[p] = "asset ($fmt)"
                }
            }
            "generate_remotion_audio" -> {
                if (result.ok) {
                    val p = WorkspaceEngine.normalizeWorkspacePath(
                        result.json.optString("path").ifBlank { args.optString("targetPath") },
                    )
                    val kind = result.json.optString("kind", args.optString("kind", "bgm"))
                    if (p.isNotBlank()) touchedFiles[p] = "audio ($kind)"
                    val capPath = WorkspaceEngine.normalizeWorkspacePath(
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
                            val p = WorkspaceEngine.normalizeWorkspacePath(staged.optString(i))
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
                            val p = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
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
            "sandbox_video_clipper" -> {
                val act = args.optString("action", result.json.optString("action")).trim().lowercase()
                if (result.ok) {
                    when (act) {
                        "upload_attachment" -> {
                            val rp = result.json.optString("remotePath").trim()
                            if (rp.isNotBlank()) inspectedFiles[rp] = "raw-video"
                        }
                        "cut_clip" -> {
                            val outPath = WorkspaceEngine.normalizeWorkspacePath(result.json.optString("outputRelPath"))
                            if (outPath.isNotBlank()) touchedFiles[outPath] = "video-clip"
                            val proxyPath = WorkspaceEngine.normalizeWorkspacePath(result.json.optString("proxyRelPath"))
                            if (proxyPath.isNotBlank()) touchedFiles[proxyPath] = "video-proxy"
                        }
                        "transcribe" -> {
                            val capPath = WorkspaceEngine.normalizeWorkspacePath(result.json.optString("captionsPath"))
                            if (capPath.isNotBlank()) touchedFiles[capPath] = "whisper-captions"
                        }
                    }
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

internal fun injectEphemeralScratchpadIntoContents(
    workingContents: JSONArray,
    scratchpadBlock: String,
): JSONArray {
    if (scratchpadBlock.isBlank()) return workingContents
    val copy = JSONArray()
    val len = workingContents.length()
    for (i in 0 until len) {
        val turn = workingContents.optJSONObject(i) ?: continue
        if (i == len - 1 && turn.optString("role") == "user") {
            val origParts = turn.optJSONArray("parts") ?: JSONArray()
            val nextParts = JSONArray()
            for (pIdx in 0 until origParts.length()) {
                nextParts.put(origParts.opt(pIdx))
            }
            nextParts.put(JSONObject().put("text", scratchpadBlock))
            val clonedTurn = JSONObject()
                .put("role", "user")
                .put("parts", nextParts)
            copy.put(clonedTurn)
        } else {
            copy.put(turn)
        }
    }
    val lastTurn = if (len > 0) workingContents.optJSONObject(len - 1) else null
    if (lastTurn == null || lastTurn.optString("role") != "user") {
        copy.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", scratchpadBlock))),
        )
    }
    return copy
}
