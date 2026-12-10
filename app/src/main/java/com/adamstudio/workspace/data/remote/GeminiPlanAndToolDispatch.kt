package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentClarificationOption
import com.adamstudio.workspace.data.model.EmergentClarificationQuestion
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.CancellationException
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
        appendLine("Daftar Task (pakai `taskId` persis di bawah saat memanggil `emergent_update_task`):")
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
            appendLine("- DILARANG memanggil `emergent_set_plan` untuk membuat blueprint baru dari awal selama task di atas masih berjalan.")
            if (isResumeTurn) {
                appendLine("- User sedang meminta MELANJUTKAN sesi sebelumnya: langsung kerjakan task `[in_progress]` atau `[pending]` berikutnya dan update via `emergent_update_task(taskId=\"...\", status=\"...\")`.")
            }
        } else {
            appendLine("- Jika user meminta modifikasi/fitur tambahan di proyek ini, kamu boleh memanggil `emergent_set_plan` dengan `mode=\"merge\"` agar riwayat tahap sebelumnya tetap terjaga.")
        }
    }.trim()
}

internal fun mergePlanPreservingProgress(
    prevPlan: EmergentPlan,
    incomingTitle: String,
    incomingSummary: String,
    incomingStack: List<String>,
    incomingTasks: List<EmergentPlanTask>,
    explicitPlanStatus: String,
    isResumeTurn: Boolean,
): EmergentPlan {
    fun normTitle(s: String): String = s.trim().lowercase().replace(Regex("\\s+"), " ")
    val prevById = prevPlan.tasks.associateBy { it.id.lowercase() }
    val prevByTitle = prevPlan.tasks.associateBy { normTitle(it.title) }
    val prevHasIncomplete = prevPlan.tasks.any { it.status != "completed" }

    // Match incoming tasks with existing tasks so completed stages can never be downgraded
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

    // If AI rewrote remaining steps or emitted unaligned tasks while resuming an incomplete plan,
    // keep all existing completed tasks (and unfinished previous tasks if zero overlap on resume).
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
        tasks = finalTasks,
        status = computedStatus,
        updatedAt = System.currentTimeMillis(),
    )
}

internal suspend fun GeminiEngine.executeAgentTool(
    name: String,
    args: JSONObject,
    workspace: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String> = emptyMap(),
    settings: AppSettings,
    latestUserPrompt: String,
    isResumeTurn: Boolean,
    explicitResetRequested: Boolean,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onClarification: (EmergentClarification) -> Unit,
    onPlan: (EmergentPlan) -> Unit,
    onStatus: (String) -> Unit,
): Pair<Boolean, JSONObject> {
    val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
    return try {
        when (name) {
        "code_locate" -> {
            val query = args.optString("query")
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val kind = args.optString("kind", "all").ifBlank { "all" }
            val isRegex = args.optBoolean("isRegex", false)
            val includeSnippet = args.optBoolean("includeSnippet", true)
            locateCodeUnified(
                query = query,
                dir = dir,
                kind = kind,
                isRegex = isRegex,
                includeSnippet = includeSnippet,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }

        "code_outline" -> {
            val rawPath = args.optString("path")
            val query = args.optString("query")
            outlineFileUnified(
                rawPath = rawPath,
                query = query,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }

        "code_read_lines" -> {
            val rawPath = args.optString("path")
            val startLine = if (args.has("startLine")) args.optInt("startLine") else null
            val endLine = if (args.has("endLine")) args.optInt("endLine") else null
            readLinesUnified(
                rawPath = rawPath,
                startLine = startLine,
                endLine = endLine,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }
        "emergent_ask_clarification" -> {
            val qArr = args.optJSONArray("questions") ?: JSONArray()
            val questions = (0 until minOf(qArr.length(), 5)).mapNotNull { qi ->
                val qObj = qArr.optJSONObject(qi) ?: return@mapNotNull null
                val qType = qObj.optString("type", "single").let { if (it == "multiple" || it == "input") it else "single" }
                val oArr = qObj.optJSONArray("options") ?: JSONArray()
                val opts = (0 until minOf(oArr.length(), 8)).mapNotNull { oi ->
                    val o = oArr.optJSONObject(oi) ?: return@mapNotNull null
                    EmergentClarificationOption(
                        id = o.optString("id", "opt-${qi + 1}-${oi + 1}"),
                        label = o.optString("label", "Opsi"),
                        description = o.optString("description").ifBlank { null },
                        recommended = o.optBoolean("recommended", false),
                    )
                }
                EmergentClarificationQuestion(
                    id = qObj.optString("id", "q-${qi + 1}"),
                    question = qObj.optString("question", "Preferensi Anda?"),
                    type = qType,
                    placeholder = qObj.optString("placeholder").ifBlank { null },
                    allowCustomInput = qObj.optBoolean("allowCustomInput", qType != "input"),
                    options = opts,
                )
            }
            val clar = EmergentClarification(
                id = "clarify-${System.currentTimeMillis()}",
                title = args.optString("title", "Klarifikasi & Rekomendasi Fitur"),
                subtitle = args.optString("subtitle").ifBlank { null },
                recommendation = args.optString("recommendation").ifBlank { null },
                questions = questions,
            )
            onClarification(clar)
            true to JSONObject()
                .put("ok", true)
                .put("awaitingUserInput", true)
                .put("summary", "Menanyakan ${questions.size} klarifikasi interaktif")
        }

        "emergent_set_plan" -> {
            val stackArr = args.optJSONArray("stack") ?: JSONArray()
            val stack = (0 until stackArr.length()).mapNotNull { stackArr.optString(it).takeIf { s -> s.isNotBlank() } }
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

            val plan = if (shouldMergePreserve && prevPlan != null) {
                mergePlanPreservingProgress(
                    prevPlan = prevPlan,
                    incomingTitle = incomingTitle,
                    incomingSummary = incomingSummary,
                    incomingStack = stack,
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
                    "Progres task yang sudah completed tetap dipertahankan. Gunakan emergent_update_task dengan taskId aktif berikut: ${
                        plan.tasks.joinToString(", ") { "${it.id}(${it.status})" }
                    }",
                )
            }
            true to respObj
        }

        "emergent_update_task" -> {
            val curPlan = ws.plan ?: return false to JSONObject().put("error", "Belum ada plan aktif.")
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
                return false to JSONObject()
                    .put("error", "Task '$taskId' tidak cocok dengan daftar task aktif: $availableIds")
                    .put("summary", "Task '$taskId' tidak ditemukan")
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
            true to JSONObject().put("ok", true).put("planStatus", nextPlanStatus).put("summary", "$taskId -> $status")
        }

        "workspace_list_files" -> {
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val query = args.optString("query").trim().lowercase()
            val baseList = (ws.vmFileTree + ws.files.keys).distinct().sorted()
            val filtered = baseList.filter { p ->
                (dir.isEmpty() || p.startsWith(dir)) && (query.isEmpty() || p.lowercase().contains(query))
            }.take(300)
            true to JSONObject().put("files", JSONArray(filtered)).put("total", filtered.size).put("summary", "${filtered.size} file")
        }

        "workspace_file_outline" -> {
            outlineFileUnified(
                rawPath = args.optString("path"),
                query = args.optString("query"),
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }

        "workspace_read_file" -> {
            val startLine = if (args.has("startLine")) args.optInt("startLine") else null
            val endLine = if (args.has("endLine")) args.optInt("endLine") else null
            readLinesUnified(
                rawPath = args.optString("path"),
                startLine = startLine,
                endLine = endLine,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }

        "workspace_read_files" -> {
            val reqArr = args.optJSONArray("files") ?: JSONArray()
            val outArr = JSONArray()
            for (i in 0 until minOf(reqArr.length(), 6)) {
                val item = reqArr.optJSONObject(i) ?: continue
                val rawP = item.optString("path")
                val startLine = if (item.has("startLine")) item.optInt("startLine") else null
                val endLine = if (item.has("endLine")) item.optInt("endLine") else null
                val (ok, obj) = readLinesUnified(
                    rawPath = rawP,
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                    maxChars = 14_000,
                    maxDefaultLines = 180,
                )
                if (ok) outArr.put(obj)
            }
            true to JSONObject().put("files", outArr).put("summary", "Dibaca ${outArr.length()} file")
        }

        "workspace_init_project" -> {
            val template = args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
            val projectTitle = args.optString("projectTitle").ifBlank { ws.plan?.title }
            val depsArr = args.optJSONArray("extraDependencies")
            val extraDeps = if (depsArr != null) {
                (0 until depsArr.length()).mapNotNull { depsArr.optString(it).takeIf { s -> s.isNotBlank() } }
            } else {
                emptyList()
            }
            val installDeps = args.optBoolean("installDeps", true)
            val overwrite = args.optBoolean("overwrite", false)

            if (settings.daytonaApiKey.isNotBlank() && template.lowercase() !in setOf("static-html", "html", "vanilla")) {
                onStatus("Scaffolding $template via CLI & npm di Daytona VM…")
                val cliOut = daytonaClient.initTemplateInSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    template = template,
                    projectTitle = projectTitle,
                    port = ws.selectedPort,
                    extraDependencies = extraDeps,
                    installDeps = installDeps,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (cliOut.ok && cliOut.files.isNotEmpty()) {
                    var nextWs = ws.copy(
                        daytonaSandboxId = cliOut.sandboxId,
                        vmBacked = true,
                        vmFileTree = cliOut.allPaths,
                        vmTotalFiles = cliOut.totalFiles,
                    )
                    val syncedPaths = mutableListOf<String>()
                    cliOut.files.forEach { (p, content) ->
                        val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                        if (clean.isNotBlank() && (overwrite || !nextWs.files.containsKey(clean))) {
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                            syncedPaths.add(clean)
                        }
                    }
                    onWorkspaceUpdate(nextWs)
                    return true to JSONObject()
                        .put("ok", true)
                        .put("mode", "daytona-cli")
                        .put("template", template)
                        .put("files", JSONArray(syncedPaths))
                        .put("totalVmFiles", cliOut.totalFiles)
                        .put("summary", cliOut.message ?: "Scaffolded $template (${syncedPaths.size} file)")
                }
            }

            val (nextWs, addedPaths) = WorkspaceEngine.initProjectTemplate(
                ws = ws,
                template = template,
                projectTitle = projectTitle,
                port = ws.selectedPort,
                extraDependencies = extraDeps,
                overwrite = overwrite,
            )
            onWorkspaceUpdate(nextWs)
            true to JSONObject()
                .put("ok", true)
                .put("mode", "instant-template")
                .put("template", template)
                .put("files", JSONArray(addedPaths))
                .put("summary", "Init $template (${addedPaths.size} file)")
        }

        "workspace_write_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val content = args.optString("content")
            if (p.isBlank()) return false to JSONObject().put("error", "Path file wajib diisi.")
            val nextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
            onWorkspaceUpdate(nextWs)
            true to JSONObject().put("ok", true).put("path", p).put("bytes", content.length).put("summary", "Write $p")
        }

        "workspace_patch_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val existing = ws.files[p]?.content ?: return false to JSONObject().put("error", "File $p tidak ditemukan di workspace.")
            val res = WorkspaceToolHelpers.applyPatch(
                original = existing,
                startLine = if (args.has("startLine")) args.optInt("startLine") else null,
                endLine = if (args.has("endLine")) args.optInt("endLine") else null,
                search = if (args.has("search")) args.optString("search") else null,
                replace = args.optString("replace"),
            )
            res.fold(
                onSuccess = { nextContent ->
                    onWorkspaceUpdate(WorkspaceEngine.upsertWorkspaceFile(ws, p, nextContent))
                    true to JSONObject().put("ok", true).put("path", p).put("summary", "Patched $p")
                },
                onFailure = { err ->
                    false to JSONObject().put("error", err.message ?: "Patch gagal")
                },
            )
        }

        "workspace_delete_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            onWorkspaceUpdate(WorkspaceEngine.removeWorkspaceFile(ws, p))
            true to JSONObject().put("ok", true).put("path", p).put("summary", "Deleted $p")
        }

        "workspace_verify_project" -> {
            val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
            ws.plan?.let { curPlan ->
                val updatedTasks = if (ok) {
                    curPlan.tasks.map { t -> if (t.status == "in_progress") t.copy(status = "completed") else t }
                } else {
                    curPlan.tasks
                }
                val nextStatus = if (ok && updatedTasks.all { it.status == "completed" }) "ready" else if (ok) "verifying" else curPlan.status
                val nextPlan = curPlan.copy(
                    tasks = updatedTasks,
                    status = nextStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                onPlan(nextPlan)
                onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, nextPlan))
            }
            ok to JSONObject(report).put("summary", if (ok) "Verifikasi lolos" else "Ada catatan verifikasi")
        }

        "workspace_search" -> {
            val pattern = args.optString("pattern")
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val isRegex = args.optBoolean("isRegex", false)
            locateCodeUnified(
                query = pattern,
                dir = dir,
                kind = "all",
                isRegex = isRegex,
                includeSnippet = true,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
            )
        }

        "github_list_files" -> {
            val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
            val prefix = args.optString("prefix").trim().lowercase()
            val list = proj.treePaths.filter { prefix.isEmpty() || it.lowercase().contains(prefix) }.take(200)
            true to JSONObject().put("files", JSONArray(list)).put("summary", "${list.size} file repo")
        }

        "github_read_file" -> {
            val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
            val p = args.optString("path")
            val content = gitHubClient.fetchRawFile(proj.owner, proj.repo, proj.branch, p, settings.githubToken)
                ?: return false to JSONObject().put("error", "File tidak ditemukan di GitHub: $p")
            val startLine = if (args.has("startLine")) args.optInt("startLine") else null
            val endLine = if (args.has("endLine")) args.optInt("endLine") else null
            val slice = WorkspaceToolHelpers.formatLineNumberedSlice(content, startLine, endLine)
            val out = JSONObject()
                .put("path", p)
                .put("startLine", slice.startLine)
                .put("endLine", slice.endLine)
                .put("totalLines", slice.totalLines)
                .put("truncated", slice.truncated)
                .put("content", slice.content)
                .put("summary", "$p (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
            if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
            true to out
        }

        "github_search_code" -> {
            val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
            val results = gitHubClient.searchCode(proj, args.optString("query"), settings.githubToken)
            true to JSONObject().put("results", JSONArray(results)).put("summary", "${results.size} hasil")
        }

        "sandbox_clone_github" -> {
            if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
            val owner = args.optString("owner").ifBlank { githubProject?.owner.orEmpty() }
            val repo = args.optString("repo").ifBlank { githubProject?.repo.orEmpty() }
            val branch = args.optString("branch").ifBlank { githubProject?.branch ?: "main" }
            onStatus("Meng-clone $owner/$repo ke Daytona VM…")
            val out = daytonaClient.cloneGitHubIntoSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                owner = owner,
                repo = repo,
                branch = branch,
                githubToken = settings.githubToken,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (out.ok) {
                var nextWs = ws.copy(
                    daytonaSandboxId = out.sandboxId,
                    vmBacked = true,
                    vmFileTree = out.allPaths,
                    vmTotalFiles = out.totalFiles,
                )
                out.files.forEach { (p, content) ->
                    nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                }
                onWorkspaceUpdate(nextWs)
            }
            out.ok to JSONObject().put("ok", out.ok).put("sandboxId", out.sandboxId).put("totalFiles", out.totalFiles).put("summary", out.message ?: "Clone selesai")
        }

        "sandbox_run_command" -> {
            if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
            val cmd = args.optString("command")
            onStatus("Menjalankan di Daytona VM: ${cmd.take(50)}…")
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
            } else {
                emptyList()
            }
            val tb = if (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
                daytonaClient.syncFiles(
                    sandboxId = sbId,
                    files = filesToSync,
                    deletedPaths = ws.deletedPaths,
                    allowEmpty = ws.deletedPaths.isNotEmpty(),
                    projectId = ws.projectId.orEmpty(),
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
            } else {
                daytonaClient.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
            }
            val exec = daytonaClient.execCommand(sbId, tb, cmd, cwd = "\$HOME/adam-app", apiKey = settings.daytonaApiKey, apiUrl = settings.daytonaApiUrl)
            var nextWs = ws.copy(daytonaSandboxId = sbId, vmBacked = true)
            var pulledCount = 0
            if (exec.exitCode == 0) {
                daytonaClient.pullTreeAndFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = exec.toolboxBaseUrl,
                    maxFiles = 500,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).onSuccess { (allPaths, pulledFiles) ->
                    nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                    for ((p, content) in pulledFiles) {
                        val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                        if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                            pulledCount += 1
                        }
                    }
                }
            }
            onWorkspaceUpdate(nextWs)
            (exec.exitCode == 0) to JSONObject()
                .put("exitCode", exec.exitCode)
                .put("syncedFromVm", pulledCount)
                .put("output", exec.output.takeLast(6000))
                .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}")
        }

        "sandbox_start_preview" -> {
            if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            onStatus("Menjalankan Daytona Live Preview port $port…")
            val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            val out = daytonaClient.deployAndPreview(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = filesToDeploy,
                deletedPaths = ws.deletedPaths,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (out.ok && !out.previewUrl.isNullOrBlank()) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = out.sandboxId,
                        daytonaPreviewUrl = out.previewUrl,
                        daytonaPreviewToken = out.previewToken,
                        selectedPort = port,
                        deployNonce = ws.deployNonce + 1,
                        vmBacked = true,
                    )
                )
            }
            out.ok to JSONObject().put("ok", out.ok).put("previewUrl", out.previewUrl).put("output", out.output?.takeLast(4000)).put("summary", out.message ?: "Preview")
        }

            else -> false to JSONObject().put("error", "Tool tidak dikenal: $name")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message?.take(220) ?: "Error eksekusi tool $name"
        false to JSONObject().put("error", msg).put("summary", "Error: ${msg.take(70)}")
    }
}
