package com.adamstudio.workspace.harness.automation

import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.AgentToolResult
import org.json.JSONArray
import org.json.JSONObject

internal fun normalizeTaskStatus(raw: String): String = when (raw.trim().lowercase()) {
    "completed", "complete", "done", "finished", "success", "passed", "selesai" -> "completed"
    "in_progress", "in-progress", "inprogress", "active", "running", "working", "doing", "started" -> "in_progress"
    "failed", "fail", "error", "err", "gagal" -> "failed"
    else -> "pending"
}

internal fun normalizePlanStatus(raw: String): String = when (raw.trim().lowercase()) {
    "ready", "done", "completed", "complete", "finished", "success" -> "ready"
    "verifying", "verify", "testing", "validation" -> "verifying"
    "building", "build", "in_progress", "in-progress", "active", "working" -> "building"
    "error", "failed", "fail" -> "error"
    else -> "planning"
}

internal fun matchesTaskId(task: EmergentPlanTask, index: Int, rawTaskId: String): Boolean {
    val needle = rawTaskId.trim()
    if (needle.isEmpty()) return false
    if (task.id.equals(needle, ignoreCase = true)) return true
    val normTask = task.id.lowercase().replace(Regex("^(task|step|t|s)[_-]?"), "")
    val normNeedle = needle.lowercase().replace(Regex("^(task|step|t|s)[_-]?"), "")
    if (normTask.isNotEmpty() && normTask == normNeedle) return true
    val asOneBased = needle.toIntOrNull()
    if (asOneBased != null && asOneBased == index + 1) return true
    if (task.title.equals(needle, ignoreCase = true)) return true
    return false
}

internal fun isContinuationUserText(raw: String): Boolean {
    val cleaned = raw.trim().lowercase().trimEnd('.', '!', '?', ',')
    if (cleaned.isEmpty()) return false
    return cleaned in setOf(
        "continue", "please continue", "continue please", "go on", "keep going", "resume",
        "lanjut", "lanjutkan", "lanjutin", "teruskan", "silakan lanjut", "tolong lanjutkan",
        "gas lanjut", "lanjutkan saja", "lanjut dari terakhir", "continue building",
    ) || Regex("^(continue|lanjut|lanjutkan|resume)(\\s+(tahap|step|task|bagian|fase)\\s*\\d+.*)?$").matches(cleaned)
}

internal fun isExplicitPlanResetText(raw: String): Boolean {
    return Regex(
        "\\b(reset\\s+plan|buat\\s+ulang\\s+dari\\s+(awal|nol)|mulai\\s+dari\\s+(awal|nol)|start\\s+over|ulang\\s+dari\\s+awal)\\b",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(raw)
}

internal fun buildActivePlanSystemSection(
    plan: EmergentPlan?,
    workspace: VirtualWorkspace?,
    isResumeTurn: Boolean,
): String {
    if (plan == null) return ""
    val doneCount = plan.tasks.count { it.status == "completed" }
    val totalCount = plan.tasks.size
    val hasRemaining = plan.tasks.any { it.status != "completed" }
    val fileList = workspace?.files?.keys?.sorted().orEmpty()
    return buildString {
        if (hasRemaining) {
            appendLine("[ACTIVE EMERGENT BUILD PLAN — WAJIB DILANJUTKAN, DILARANG BUAT ULANG DARI NOL]")
        } else {
            appendLine("[EXISTING EMERGENT BUILD PLAN — SELESAI ($doneCount/$totalCount)]")
        }
        appendLine("Judul: ${plan.title}")
        appendLine("Status Plan: ${plan.status} | Progres: $doneCount/$totalCount tugas selesai")
        if (plan.stack.isNotEmpty()) {
            appendLine("Stack: ${plan.stack.joinToString(", ")}")
        }
        if (plan.filesContract.isNotEmpty()) {
            appendLine("Kontrak File Target (${plan.filesContract.size}): ${plan.filesContract.joinToString(", ")}")
        }
        plan.architectureNotes?.takeIf { it.isNotBlank() }?.let { notes ->
            appendLine("Kontrak Arsitektur: $notes")
        }
        plan.designContract?.takeIf { it.isNotBlank() }?.let { design ->
            appendLine("Kontrak Desain (WAJIB KONSISTEN): $design")
        }
        plan.apiContract?.takeIf { it.isNotBlank() }?.let { api ->
            appendLine("Kontrak API & Data (WAJIB KONSISTEN): $api")
        }
        appendLine("Daftar Task (pakai `taskId` persis di bawah saat memanggil `emergent_plan(action=\"update_task\", ...)`):")
        plan.tasks.forEachIndexed { idx, t ->
            val detailSuffix = t.detail?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            appendLine("${idx + 1}. [${t.status}] taskId=\"${t.id}\" | ${t.title}$detailSuffix")
        }
        if (fileList.isNotEmpty()) {
            appendLine("File Workspace Saat Ini (${fileList.size}): ${fileList.take(40).joinToString(", ")}")
        }
        if (hasRemaining) {
            appendLine("ATURAN LANJUTAN WAJIB:")
            appendLine("- Tahap yang sudah `[completed]` SUDAH SELESAI dan tersimpan di workspace. JANGAN mengulang atau me-reset task yang sudah `[completed]`.")
            appendLine("- DILARANG memanggil `emergent_plan(action=\"set\", ...)` untuk membuat blueprint baru dari awal selama task di atas masih berjalan.")
            if (isResumeTurn) {
                appendLine("- User sedang meminta MELANJUTKAN sesi sebelumnya: langsung kerjakan task `[in_progress]` atau `[pending]` berikutnya dan update via `emergent_plan(action=\"update_task\", taskId=\"...\", status=\"...\")`.")
            }
        } else {
            appendLine("- Jika user meminta modifikasi/fitur tambahan di proyek ini, kamu boleh memanggil `emergent_plan(action=\"set\", mode=\"merge\", ...)` agar riwayat tahap sebelumnya tetap terjaga.")
        }
    }.trim()
}

internal fun mergePlanPreservingProgress(
    prevPlan: EmergentPlan,
    incomingTitle: String,
    incomingSummary: String,
    incomingStack: List<String>,
    incomingFilesContract: List<String> = emptyList(),
    incomingArchitectureNotes: String? = null,
    incomingDesignContract: String? = null,
    incomingApiContract: String? = null,
    incomingTasks: List<EmergentPlanTask>,
    explicitPlanStatus: String,
    isResumeTurn: Boolean,
): EmergentPlan {
    fun normTitle(s: String): String = s.trim().lowercase().replace(Regex("\\s+"), " ")
    val prevById = prevPlan.tasks.associateBy { it.id.lowercase() }
    val prevByTitle = prevPlan.tasks.associateBy { normTitle(it.title) }
    val prevHasIncomplete = prevPlan.tasks.any { it.status != "completed" }

    val matchedPrevIds = mutableSetOf<String>()
    val mergedFromIncoming = incomingTasks.map { inc ->
        val prevMatch = prevById[inc.id.lowercase()] ?: prevByTitle[normTitle(inc.title)]
        if (prevMatch != null) {
            matchedPrevIds.add(prevMatch.id)
            if (prevMatch.status == "completed") {
                prevMatch.copy(
                    detail = inc.detail?.takeIf { it.isNotBlank() } ?: prevMatch.detail,
                )
            } else {
                inc.copy(
                    id = prevMatch.id,
                    detail = inc.detail?.takeIf { it.isNotBlank() } ?: prevMatch.detail,
                )
            }
        } else {
            inc
        }
    }

    val unmappedCompletedPrev = prevPlan.tasks.filter { it.status == "completed" && it.id !in matchedPrevIds }
    val finalTasks = when {
        isResumeTurn && prevHasIncomplete && matchedPrevIds.isEmpty() -> {
            val existingIds = prevPlan.tasks.map { it.id.lowercase() }.toSet()
            val existingTitles = prevPlan.tasks.map { normTitle(it.title) }.toSet()
            val extraNew = incomingTasks.filter {
                it.id.lowercase() !in existingIds && normTitle(it.title) !in existingTitles
            }
            if (incomingTasks.size <= prevPlan.tasks.count { it.status != "completed" }) {
                unmappedCompletedPrev + mergedFromIncoming
            } else {
                prevPlan.tasks + extraNew
            }
        }
        unmappedCompletedPrev.isNotEmpty() -> unmappedCompletedPrev + mergedFromIncoming
        else -> mergedFromIncoming
    }

    val computedStatus = when {
        finalTasks.isNotEmpty() && finalTasks.all { it.status == "completed" } -> "ready"
        finalTasks.any { it.status == "in_progress" } -> "building"
        finalTasks.any { it.status == "failed" } && finalTasks.none { it.status == "in_progress" } -> "error"
        else -> explicitPlanStatus
    }

    return EmergentPlan(
        title = prevPlan.title.ifBlank { incomingTitle },
        summary = incomingSummary.ifBlank { prevPlan.summary },
        stack = if (incomingStack.isNotEmpty()) incomingStack else prevPlan.stack,
        filesContract = (prevPlan.filesContract + incomingFilesContract).distinct(),
        architectureNotes = incomingArchitectureNotes?.takeIf { it.isNotBlank() } ?: prevPlan.architectureNotes,
        designContract = incomingDesignContract?.takeIf { it.isNotBlank() } ?: prevPlan.designContract,
        apiContract = incomingApiContract?.takeIf { it.isNotBlank() } ?: prevPlan.apiContract,
        tasks = finalTasks,
        status = computedStatus,
        updatedAt = System.currentTimeMillis(),
    )
}

internal object PlanReconciler {

    fun handleEmergentSetPlan(
        args: JSONObject,
        ws: VirtualWorkspace,
        isResumeTurn: Boolean,
        explicitResetRequested: Boolean,
        onPlan: (EmergentPlan) -> Unit,
        onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    ): AgentToolResult {
        val stackArr = args.optJSONArray("stack") ?: JSONArray()
        val stack = (0 until stackArr.length()).mapNotNull { stackArr.optString(it).takeIf { s -> s.isNotBlank() } }
        val contractArr = args.optJSONArray("filesContract") ?: JSONArray()
        val filesContract = (0 until contractArr.length())
            .mapNotNull { WorkspaceEngine.normalizeWorkspacePath(contractArr.optString(it)).takeIf { s -> s.isNotBlank() } }
            .distinct()
        val archNotes = args.optString("architectureNotes").trim().ifBlank { null }
        val designContract = args.optString("designContract").trim().ifBlank { null }
        val apiContract = args.optString("apiContract").trim().ifBlank { null }
        val tArr = args.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until tArr.length()).mapNotNull { i ->
            val t = tArr.optJSONObject(i) ?: return@mapNotNull null
            EmergentPlanTask(
                id = t.optString("id", "task-${i + 1}").ifBlank { "task-${i + 1}" },
                title = t.optString("title", "Step ${i + 1}"),
                status = normalizeTaskStatus(t.optString("status", "pending")),
                detail = t.optString("detail").ifBlank { null },
            )
        }
        val incomingTitle = args.optString("title", "Emergent Build Plan")
        val incomingSummary = args.optString("summary", "")
        val explicitPlanStatus = args.optString("status", "building").let(::normalizePlanStatus)
        val modeArg = args.optString("mode").trim().lowercase()
        val prevPlan = ws.plan
        val prevHasCompleted = prevPlan != null && prevPlan.tasks.any { it.status == "completed" }
        val prevHasIncomplete = prevPlan != null && prevPlan.tasks.any { it.status != "completed" }
        val shouldMergePreserve = prevPlan != null &&
            !explicitResetRequested &&
            modeArg != "replace" &&
            (modeArg == "merge" || (prevHasCompleted && (isResumeTurn || prevHasIncomplete)))

        val plan = if (shouldMergePreserve) {
            mergePlanPreservingProgress(
                prevPlan = prevPlan,
                incomingTitle = incomingTitle,
                incomingSummary = incomingSummary,
                incomingStack = stack,
                incomingFilesContract = filesContract,
                incomingArchitectureNotes = archNotes,
                incomingDesignContract = designContract,
                incomingApiContract = apiContract,
                incomingTasks = tasks,
                explicitPlanStatus = explicitPlanStatus,
                isResumeTurn = isResumeTurn,
            )
        } else {
            val computedStatus = if (tasks.isNotEmpty() && tasks.all { it.status == "completed" }) "ready" else explicitPlanStatus
            EmergentPlan(
                title = incomingTitle,
                summary = incomingSummary,
                stack = if (stack.isNotEmpty()) stack else listOf("React", "Tailwind CSS"),
                filesContract = filesContract,
                architectureNotes = archNotes,
                designContract = designContract,
                apiContract = apiContract,
                tasks = tasks,
                status = computedStatus,
                updatedAt = System.currentTimeMillis(),
            )
        }
        onPlan(plan)
        onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, plan))
        val respObj = JSONObject()
            .put("ok", true)
            .put("summary", if (shouldMergePreserve) "Plan dilanjutkan: ${plan.title}" else "Plan: ${plan.title}")
        if (shouldMergePreserve) {
            respObj.put("mergedWithExistingPlan", true)
            respObj.put(
                "note",
                "Progres task yang sudah completed tetap dipertahankan. Gunakan emergent_plan(action=\"update_task\", ...) dengan taskId aktif berikut: ${
                    plan.tasks.joinToString(", ") { "${it.id}(${it.status})" }
                }",
            )
        }
        return AgentToolResult(true, respObj)
    }

    fun handleEmergentUpdateTask(
        args: JSONObject,
        ws: VirtualWorkspace,
        onPlan: (EmergentPlan) -> Unit,
        onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    ): AgentToolResult {
        val curPlan = ws.plan ?: return AgentToolResult(false, JSONObject().put("error", "Belum ada plan aktif."))
        val taskId = args.optString("taskId")
        val status = normalizeTaskStatus(args.optString("status", "completed"))
        val detail = args.optString("detail").ifBlank { null }
        var matchedCount = 0
        val nextTasks = curPlan.tasks.mapIndexed { idx, t ->
            if (matchesTaskId(t, idx, taskId)) {
                matchedCount += 1
                t.copy(status = status, detail = detail ?: t.detail)
            } else {
                t
            }
        }
        if (matchedCount == 0) {
            val availableIds = curPlan.tasks.joinToString(", ") { "${it.id} (${it.title})" }
            return AgentToolResult(
                false,
                JSONObject()
                    .put("error", "Task '$taskId' tidak cocok dengan daftar task aktif: $availableIds")
                    .put("summary", "Task '$taskId' tidak ditemukan"),
            )
        }
        val rawPlanStatus = args.optString("planStatus").trim()
        val nextPlanStatus = when {
            rawPlanStatus.isNotBlank() -> normalizePlanStatus(rawPlanStatus)
            nextTasks.all { it.status == "completed" } -> "ready"
            nextTasks.any { it.status == "in_progress" } -> "building"
            nextTasks.any { it.status == "failed" } -> "error"
            else -> curPlan.status
        }
        val nextPlan = curPlan.copy(
            tasks = nextTasks,
            status = nextPlanStatus,
            updatedAt = System.currentTimeMillis(),
        )
        onPlan(nextPlan)
        onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, nextPlan))
        return AgentToolResult(
            true,
            JSONObject().put("ok", true).put("planStatus", nextPlanStatus).put("summary", "$taskId -> $status"),
        )
    }

    fun reconcileFinalPlan(
        workspace: VirtualWorkspace?,
        clarificationEmitted: Boolean,
        wroteFilesInRun: Boolean,
        verificationRequiredButMissing: Boolean,
        hitMaxRounds: Boolean,
        finalFinishReason: String?,
        syncCheckpoints: (VirtualWorkspace?) -> VirtualWorkspace?,
        onPlan: (EmergentPlan) -> Unit,
        onWorkspaceChanged: (VirtualWorkspace) -> Unit,
    ): VirtualWorkspace? {
        val currentPlanSnapshot = workspace?.plan
        if (workspace == null || clarificationEmitted || currentPlanSnapshot == null || currentPlanSnapshot.tasks.isEmpty()) {
            return workspace
        }
        val allCompleted = currentPlanSnapshot.tasks.all { it.status == "completed" }
        val reconciledTasks = if (!allCompleted && wroteFilesInRun && !verificationRequiredButMissing && !hitMaxRounds && finalFinishReason == "STOP") {
            val activeOnlyOneOrLast = currentPlanSnapshot.tasks.count { it.status == "in_progress" } == 1 &&
                currentPlanSnapshot.tasks.none { it.status == "pending" }
            if (activeOnlyOneOrLast) {
                currentPlanSnapshot.tasks.map { t ->
                    if (t.status == "in_progress") t.copy(status = "completed") else t
                }
            } else {
                currentPlanSnapshot.tasks
            }
        } else {
            currentPlanSnapshot.tasks
        }
        val nowDone = reconciledTasks.all { it.status == "completed" }
        val targetPlanStatus = when {
            verificationRequiredButMissing -> "verifying"
            nowDone -> "ready"
            reconciledTasks.any { it.status == "failed" } && reconciledTasks.none { it.status == "in_progress" } -> "error"
            else -> currentPlanSnapshot.status
        }
        if (reconciledTasks != currentPlanSnapshot.tasks || targetPlanStatus != currentPlanSnapshot.status) {
            val reconciledPlan = currentPlanSnapshot.copy(
                tasks = reconciledTasks,
                status = targetPlanStatus,
                updatedAt = System.currentTimeMillis(),
            )
            val updatedWs = syncCheckpoints(WorkspaceEngine.updateWorkspacePlan(workspace, reconciledPlan))
                ?: WorkspaceEngine.updateWorkspacePlan(workspace, reconciledPlan)
            onPlan(reconciledPlan)
            onWorkspaceChanged(updatedWs)
            return updatedWs
        }
        return workspace
    }
}
