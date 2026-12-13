package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentClarificationOption
import com.adamstudio.workspace.data.model.EmergentClarificationQuestion
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentMultimodalImage(
    val mimeType: String,
    val base64Data: String,
    val caption: String,
)

internal data class AgentToolResult(
    val ok: Boolean,
    val json: JSONObject,
    val multimodalImages: List<AgentMultimodalImage> = emptyList(),
)

private fun buildVmNpmSyncSnippet(): String = """
if [ -f package.json ]; then
  NEW_HASH="$(sha256sum package.json 2>/dev/null | awk '{print $1}')"
  OLD_HASH="$(cat .adam-pkg-hash 2>/dev/null || echo '')"
  if [ ! -d node_modules ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    (npm install --no-audit --no-fund --prefer-offline >/dev/null 2>&1 || npm install --no-audit --no-fund --legacy-peer-deps 2>&1) || exit 1
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  fi
fi
""".trimIndent()

private fun buildVmBundleStatsSnippet(): String {
    val js = "const fs=require('fs'),p=require('path');" +
        "const dirs=['dist','.next/static/chunks','build','out'].filter(d=>fs.existsSync(d));" +
        "if(!dirs.length){console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:false})+'__ADAM_BUNDLE_STATS_END__');process.exit(0);}" +
        "let totalJs=0,totalCss=0,maxJs=0,maxName='',assets=0,heavy=[];" +
        "const walk=(d,dep)=>{if(dep>4)return;for(const e of fs.readdirSync(d,{withFileTypes:true})){const fp=p.join(d,e.name);if(e.isDirectory())walk(fp,dep+1);else{const sz=fs.statSync(fp).size;const n=e.name.toLowerCase();assets++;if(n.endsWith('.js')||n.endsWith('.mjs')){totalJs+=sz;if(sz>maxJs){maxJs=sz;maxName=e.name;}}else if(n.endsWith('.css')){totalCss+=sz;}else if(['.png','.jpg','.jpeg','.webp','.gif','.svg','.woff','.woff2','.avif','.mp4'].some(x=>n.endsWith(x))&&sz>512000){heavy.push(e.name+'('+(sz/1024).toFixed(0)+'KB)');}}};};" +
        "walk(dirs[0],0);" +
        "console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:true,totalJsKb:+(totalJs/1024).toFixed(1),largestJsChunk:maxName,largestJsKb:+(maxJs/1024).toFixed(1),totalCssKb:+(totalCss/1024).toFixed(1),assetCount:assets,heavyAssets:heavy.slice(0,8)})+'__ADAM_BUNDLE_STATS_END__');"
    return "node -e \"$js\" 2>/dev/null || true"
}

private fun WorkspaceToolHelpers.ProductionBundleReport.toJson(): JSONObject = JSONObject()
    .put("available", available)
    .put("totalJsKb", totalJsKb)
    .put("largestJsChunk", largestJsChunk)
    .put("largestJsKb", largestJsKb)
    .put("totalCssKb", totalCssKb)
    .put("assetCount", assetCount)
    .put("budgetExceeded", budgetExceeded)
    .put("heavyAssets", JSONArray(heavyAssets))
    .put("warnings", JSONArray(warnings))

private fun WorkspaceToolHelpers.ProductionBundleReport.toCompactSummary(): String =
    if (!available) "" else "JS ${totalJsKb}KB (max ${largestJsChunk.ifBlank { "chunk" }} ${largestJsKb}KB), CSS ${totalCssKb}KB" +
        if (budgetExceeded) " [OVER BUDGET]" else ""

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
        filesContract = (prevPlan.filesContract + incomingFilesContract).distinct(),
        architectureNotes = incomingArchitectureNotes?.takeIf { it.isNotBlank() } ?: prevPlan.architectureNotes,
        designContract = incomingDesignContract?.takeIf { it.isNotBlank() } ?: prevPlan.designContract,
        apiContract = incomingApiContract?.takeIf { it.isNotBlank() } ?: prevPlan.apiContract,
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
    qaComparisonGroupOverride: String? = null,
    preferredModel: String = "gemini-2.5-flash",
    checkpointStore: WorkspaceCheckpointStore? = null,
    onUsage: (TokenUsage) -> Unit = {},
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onClarification: (EmergentClarification) -> Unit,
    onPlan: (EmergentPlan) -> Unit,
    onScreenshotCaptured: (
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
    ) -> Unit = { _, _, _, _, _, _ -> },
    onScreenshotCapturedWithMeta: ((
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
        qaRoute: String?,
        qaTarget: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> Unit)? = null,
    onStatus: (String) -> Unit,
): AgentToolResult {
    val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
    fun okRes(obj: JSONObject) = AgentToolResult(true, obj)
    fun pairRes(p: Pair<Boolean, JSONObject>) = AgentToolResult(p.first, p.second)
    return try {
        when (name) {
        "code_locate" -> {
            val query = args.optString("query")
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val kind = args.optString("kind", "all").ifBlank { "all" }
            val isRegex = args.optBoolean("isRegex", false)
            val includeSnippet = args.optBoolean("includeSnippet", true)
            pairRes(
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
            )
        }

        "code_outline" -> {
            val rawPath = args.optString("path")
            val query = args.optString("query")
            pairRes(
                outlineFileUnified(
                    rawPath = rawPath,
                    query = query,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            )
        }

        "code_trace_feature" -> {
            val query = args.optString("query")
            val entryPath = if (args.has("entryPath") && !args.isNull("entryPath")) args.optString("entryPath") else null
            val depth = if (args.has("depth")) args.optInt("depth", 2) else 2
            val includeCode = args.optBoolean("includeCode", true)
            pairRes(
                traceFeatureUnified(
                    query = query,
                    entryPath = entryPath,
                    depth = depth,
                    includeCode = includeCode,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            )
        }

        "code_read_symbol" -> {
            val rawPath = args.optString("path")
            val symbolName = args.optString("symbolName")
            val contextLines = if (args.has("contextLines")) args.optInt("contextLines", 6) else 6
            pairRes(
                readSymbolUnified(
                    rawPath = rawPath,
                    symbolName = symbolName,
                    contextLines = contextLines,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            )
        }

        "code_read_lines" -> {
            val rawPath = args.optString("path")
            val startLine = if (args.has("startLine")) args.optInt("startLine") else null
            val endLine = if (args.has("endLine")) args.optInt("endLine") else null
            pairRes(
                readLinesUnified(
                    rawPath = rawPath,
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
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
            okRes(
                JSONObject()
                    .put("ok", true)
                    .put("awaitingUserInput", true)
                    .put("summary", "Menanyakan ${questions.size} klarifikasi interaktif"),
            )
        }

        "emergent_set_plan" -> {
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
                    "Progres task yang sudah completed tetap dipertahankan. Gunakan emergent_update_task dengan taskId aktif berikut: ${
                        plan.tasks.joinToString(", ") { "${it.id}(${it.status})" }
                    }",
                )
            }
            okRes(respObj)
        }

        "emergent_update_task" -> {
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
            okRes(JSONObject().put("ok", true).put("planStatus", nextPlanStatus).put("summary", "$taskId -> $status"))
        }

        "workspace_list_files" -> {
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val query = args.optString("query").trim().lowercase()
            val baseList = (ws.vmFileTree + ws.files.keys).distinct().sorted()
            val filtered = baseList.filter { p ->
                (dir.isEmpty() || p.startsWith(dir)) && (query.isEmpty() || p.lowercase().contains(query))
            }.take(300)
            okRes(JSONObject().put("files", JSONArray(filtered)).put("total", filtered.size).put("summary", "${filtered.size} file"))
        }

        "workspace_file_outline" -> {
            pairRes(
                outlineFileUnified(
                    rawPath = args.optString("path"),
                    query = args.optString("query"),
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            )
        }

        "workspace_read_file" -> {
            val startLine = if (args.has("startLine")) args.optInt("startLine") else null
            val endLine = if (args.has("endLine")) args.optInt("endLine") else null
            pairRes(
                readLinesUnified(
                    rawPath = args.optString("path"),
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            )
        }

        "workspace_read_files" -> {
            val reqArr = args.optJSONArray("files") ?: JSONArray()
            val outArr = JSONArray()
            val maxReadBatch = 16
            val maxTotalBatchChars = 180_000
            var totalCharsRead = 0
            val skippedPaths = mutableListOf<String>()
            for (i in 0 until reqArr.length()) {
                val item = reqArr.optJSONObject(i) ?: continue
                val rawP = item.optString("path")
                if (i >= maxReadBatch || (totalCharsRead >= maxTotalBatchChars && outArr.length() > 0)) {
                    if (rawP.isNotBlank()) skippedPaths.add(WorkspaceEngine.normalizeWorkspacePath(rawP).ifBlank { rawP })
                    continue
                }
                val startLine = if (item.has("startLine")) item.optInt("startLine") else null
                val endLine = if (item.has("endLine")) item.optInt("endLine") else null
                val remainingChars = (maxTotalBatchChars - totalCharsRead).coerceIn(8_000, 48_000)
                val (ok, obj) = readLinesUnified(
                    rawPath = rawP,
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                    maxChars = remainingChars,
                    maxDefaultLines = 1200,
                )
                if (ok) {
                    totalCharsRead += obj.optString("content").length
                    outArr.put(obj)
                }
            }
            val resp = JSONObject()
                .put("files", outArr)
                .put("summary", if (skippedPaths.isEmpty()) "Dibaca ${outArr.length()} file" else "Dibaca ${outArr.length()} file (${skippedPaths.size} dilewati: batas batch $maxReadBatch)")
            if (skippedPaths.isNotEmpty()) {
                resp.put("truncated", true)
                resp.put("skippedPaths", JSONArray(skippedPaths))
                resp.put("warning", "Maksimal $maxReadBatch file / ~180k kar. per pemanggilan `workspace_read_files`. Panggil lagi untuk ${skippedPaths.size} file tersisa: ${skippedPaths.joinToString(", ")}")
            }
            okRes(resp)
        }

        "workspace_init_project" -> {
            val rawTemplate = args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
            val template = WorkspaceEngine.normalizeTemplateId(rawTemplate)
            val projectTitle = args.optString("projectTitle").ifBlank { ws.plan?.title }
            val depsArr = args.optJSONArray("extraDependencies")
            val extraDeps = if (depsArr != null) {
                (0 until depsArr.length()).mapNotNull { depsArr.optString(it).trim().takeIf { s -> s.isNotBlank() } }
            } else {
                emptyList()
            }
            val depPattern = Regex("^[a-zA-Z0-9@/._^~>=<!-]+$")
            val invalidDeps = extraDeps.filterNot { depPattern.matches(it) }
            if (invalidDeps.isNotEmpty()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Format extraDependencies tidak valid: ${invalidDeps.joinToString(", ")}")
                        .put("summary", "extraDependencies tidak valid"),
                )
            }
            val installDeps = args.optBoolean("installDeps", true)
            val overwrite = args.optBoolean("overwrite", false)
            val alreadyInitialized = ws.files.containsKey("package.json") || ws.files.containsKey("requirements.txt")
            val daytonaActive = settings.daytonaApiKey.isNotBlank()

            var daytonaFailureMsg: String? = null
            if (daytonaActive && template != "static-html") {
                onStatus("Scaffolding $template via CLI & package manager di Daytona VM…")
                val cliOut = daytonaClient.initTemplateInSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    template = template,
                    projectTitle = projectTitle,
                    port = ws.selectedPort,
                    extraDependencies = extraDeps,
                    installDeps = installDeps,
                    overwrite = overwrite,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (cliOut.ok && cliOut.files.isNotEmpty()) {
                    val baseFiles = if (overwrite) {
                        ws.files.filterKeys { k -> k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules" }
                    } else {
                        ws.files
                    }
                    var nextWs = ws.copy(
                        daytonaSandboxId = cliOut.sandboxId,
                        vmBacked = true,
                        vmFileTree = cliOut.allPaths,
                        vmTotalFiles = cliOut.totalFiles,
                        files = baseFiles,
                        deletedPaths = if (overwrite) emptyList() else ws.deletedPaths,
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
                    checkpointStore?.saveCheckpoint("init-$template", nextWs, autoCreated = true)
                    val resp = JSONObject()
                        .put("ok", true)
                        .put("mode", "daytona-cli")
                        .put("template", template)
                        .put("installDeps", installDeps)
                        .put("overwrite", overwrite)
                        .put("files", JSONArray(syncedPaths))
                        .put("totalVmFiles", cliOut.totalFiles)
                        .put("summary", cliOut.message ?: "Scaffolded $template (${syncedPaths.size} file)")
                    if (!overwrite && alreadyInitialized) {
                        resp.put("alreadyInitialized", true)
                        resp.put("hint", "Workspace sudah berisi proyek; hanya file yang belum ada yang ditambahkan (gunakan overwrite=true untuk reset).")
                    }
                    return okRes(resp)
                }
                val errOutput = cliOut.output.orEmpty()
                val errMsg = cliOut.message ?: "Scaffolding CLI di Daytona gagal"
                val isPackageSpecFailure = extraDeps.isNotEmpty() && Regex(
                    """(E404|ETARGET|ERESOLVE|404 Not Found|No matching distribution|Could not find a version)""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(errOutput + "\n" + errMsg)
                if (isPackageSpecFailure) {
                    return AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("mode", "daytona-cli")
                            .put("template", template)
                            .put("error", "Gagal memasang paket saat scaffolding: $errMsg")
                            .put("output", errOutput.takeLast(1800))
                            .put("summary", "Paket extraDependencies gagal dipasang"),
                    )
                }
                daytonaFailureMsg = errMsg
            }

            val baseWs = if (overwrite) {
                ws.copy(
                    files = ws.files.filterKeys { k -> k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules" },
                    deletedPaths = emptyList(),
                )
            } else {
                ws
            }
            val (nextWs, addedPaths) = WorkspaceEngine.initProjectTemplate(
                ws = baseWs,
                template = template,
                projectTitle = projectTitle,
                port = ws.selectedPort,
                extraDependencies = extraDeps,
                overwrite = overwrite,
            )
            onWorkspaceUpdate(nextWs)
            checkpointStore?.saveCheckpoint("init-$template", nextWs, autoCreated = true)
            val resp = JSONObject()
                .put("ok", true)
                .put("mode", "instant-template")
                .put("template", template)
                .put("installDeps", false)
                .put("overwrite", overwrite)
                .put("files", JSONArray(addedPaths))
                .put("summary", "Init $template (${addedPaths.size} file)")
            if (!overwrite && alreadyInitialized) {
                resp.put("alreadyInitialized", true)
            }
            if (daytonaFailureMsg != null) {
                resp.put("fallbackFromDaytona", true)
                resp.put("daytonaError", daytonaFailureMsg)
                resp.put("warning", "Daytona CLI gagal ($daytonaFailureMsg); fallback ke instant-template lokal.")
            } else if (!daytonaActive && template in setOf("nextjs-app", "fullstack-vite-express", "node-express-api", "python-fastapi")) {
                resp.put("warning", "Daytona VM belum aktif — template '$template' membutuhkan Daytona VM atau ekspor proyek untuk dijalankan penuh (WebView lokal hanya menjalankan React SPA/HTML statis).")
            }
            okRes(resp)
        }

        "workspace_write_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val content = args.optString("content")
            if (p.isBlank()) return AgentToolResult(false, JSONObject().put("error", "Path file wajib diisi."))
            val isManualConfigBeforeInit = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt") &&
                p in setOf("package.json", "vite.config.ts", "vite.config.js", "tsconfig.json", "tailwind.config.js", "postcss.config.js")
            val nextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
            onWorkspaceUpdate(nextWs)
            val impacted = WorkspaceToolHelpers.findFileDependents(nextWs.files, listOf(p))[p].orEmpty()
            val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, listOf(p))
            val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(listOf(p), nextWs.files)
            val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content)
            val resp = JSONObject()
                .put("ok", true)
                .put("path", p)
                .put("bytes", content.length)
                .put("syntaxCheckOk", inlineIssues.isEmpty())
                .put("summary", if (inlineIssues.isEmpty()) "Write $p" else "Write $p (${inlineIssues.size} catatan sintaks/keamanan)")
            if (impacted.isNotEmpty()) resp.put("impactedFiles", JSONArray(impacted))
            if (callerRefs.isNotEmpty()) resp.put("callerUsages", JSONArray(callerRefs))
            if (qaTargets.isNotEmpty()) resp.put("qaTargets", JSONArray(qaTargets))
            if (inlineIssues.isNotEmpty()) resp.put("inlineWarnings", JSONArray(inlineIssues))
            if (isManualConfigBeforeInit) {
                resp.put("scaffoldHint", "Untuk proyek baru, gunakan `workspace_init_project` sekali di awal agar seluruh konfigurasi & dependensi tersinkron otomatis.")
            }
            okRes(resp)
        }

        "workspace_write_files" -> {
            val arr = args.optJSONArray("files") ?: JSONArray()
            if (arr.length() == 0) {
                return AgentToolResult(false, JSONObject().put("error", "Parameter 'files' tidak boleh kosong."))
            }
            val wasUninitialized = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt")
            var nextWs = ws
            val writtenPaths = mutableListOf<String>()
            val skippedPaths = mutableListOf<String>()
            val inlineWarnings = mutableListOf<String>()
            val detailsArr = JSONArray()
            val maxWriteBatch = 16
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                if (p.isBlank()) continue
                if (writtenPaths.size >= maxWriteBatch) {
                    skippedPaths.add(p)
                    continue
                }
                val content = item.optString("content")
                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                writtenPaths.add(p)
                inlineWarnings.addAll(WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content))
                detailsArr.put(
                    JSONObject()
                        .put("path", p)
                        .put("bytes", content.length)
                        .put("lines", content.count { it == '\n' } + 1),
                )
            }
            if (writtenPaths.isEmpty()) {
                return AgentToolResult(false, JSONObject().put("error", "Tidak ada path file yang valid di 'files'."))
            }
            onWorkspaceUpdate(nextWs)
            val impactedMap = WorkspaceToolHelpers.findFileDependents(nextWs.files, writtenPaths)
            val allImpacted = impactedMap.values.flatten().filterNot { it in writtenPaths }.distinct()
            val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, writtenPaths)
            val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(writtenPaths, nextWs.files)
            val resp = JSONObject()
                .put("ok", true)
                .put("written", detailsArr)
                .put("count", writtenPaths.size)
                .put("syntaxCheckOk", inlineWarnings.isEmpty())
                .put(
                    "summary",
                    if (skippedPaths.isEmpty()) {
                        "Batch write ${writtenPaths.size} file (${writtenPaths.joinToString(", ").take(70)})"
                    } else {
                        "Batch write ${writtenPaths.size} file (${skippedPaths.size} file dilewati >$maxWriteBatch)"
                    },
                )
            if (allImpacted.isNotEmpty()) resp.put("impactedFiles", JSONArray(allImpacted))
            if (callerRefs.isNotEmpty()) resp.put("callerUsages", JSONArray(callerRefs))
            if (qaTargets.isNotEmpty()) resp.put("qaTargets", JSONArray(qaTargets))
            if (inlineWarnings.isNotEmpty()) {
                resp.put("inlineWarnings", JSONArray(inlineWarnings.distinct().take(12)))
            }
            if (wasUninitialized && writtenPaths.any { it in setOf("package.json", "vite.config.ts", "vite.config.js", "tsconfig.json", "tailwind.config.js", "postcss.config.js") }) {
                resp.put("scaffoldHint", "Untuk proyek baru, gunakan `workspace_init_project` sekali di awal agar seluruh konfigurasi & dependensi tersinkron otomatis.")
            }
            if (skippedPaths.isNotEmpty()) {
                resp.put("truncated", true)
                resp.put("skippedPaths", JSONArray(skippedPaths))
                resp.put("warning", "Hanya $maxWriteBatch file pertama yang ditulis. WAJIB panggil `workspace_write_files` lagi untuk file tersisa: ${skippedPaths.joinToString(", ")}")
            }
            okRes(resp)
        }

        "workspace_patch_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val existing = ws.files[p]?.content ?: return AgentToolResult(false, JSONObject().put("error", "File $p tidak ditemukan di workspace."))
            val patchesArr = args.optJSONArray("patches")
            val res = if (patchesArr != null && patchesArr.length() > 0) {
                val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                    val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                    WorkspaceToolHelpers.PatchHunk(
                        startLine = if (h.has("startLine")) h.optInt("startLine") else null,
                        endLine = if (h.has("endLine")) h.optInt("endLine") else null,
                        search = if (h.has("search")) h.optString("search") else null,
                        replace = h.optString("replace"),
                    )
                }
                WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
            } else {
                WorkspaceToolHelpers.applyPatch(
                    original = existing,
                    startLine = if (args.has("startLine")) args.optInt("startLine") else null,
                    endLine = if (args.has("endLine")) args.optInt("endLine") else null,
                    search = if (args.has("search")) args.optString("search") else null,
                    replace = args.optString("replace"),
                )
            }
            res.fold(
                onSuccess = { nextContent ->
                    val nextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, nextContent)
                    onWorkspaceUpdate(nextWs)
                    val impacted = WorkspaceToolHelpers.findFileDependents(nextWs.files, listOf(p))[p].orEmpty()
                    val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, listOf(p))
                    val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(listOf(p), nextWs.files)
                    val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, nextContent)
                    val hunkLabel = if (patchesArr != null && patchesArr.length() > 1) " (${patchesArr.length()} hunks)" else ""
                    val resp = JSONObject()
                        .put("ok", true)
                        .put("path", p)
                        .put("syntaxCheckOk", inlineIssues.isEmpty())
                        .put("summary", if (inlineIssues.isEmpty()) "Patched $p$hunkLabel" else "Patched $p$hunkLabel (${inlineIssues.size} catatan sintaks)")
                    if (impacted.isNotEmpty()) resp.put("impactedFiles", JSONArray(impacted))
                    if (callerRefs.isNotEmpty()) resp.put("callerUsages", JSONArray(callerRefs))
                    if (qaTargets.isNotEmpty()) resp.put("qaTargets", JSONArray(qaTargets))
                    if (inlineIssues.isNotEmpty()) resp.put("inlineWarnings", JSONArray(inlineIssues))
                    okRes(resp)
                },
                onFailure = { err ->
                    AgentToolResult(false, JSONObject().put("error", err.message ?: "Patch gagal"))
                },
            )
        }

        "workspace_patch_files" -> {
            val arr = args.optJSONArray("files") ?: JSONArray()
            if (arr.length() == 0) {
                return AgentToolResult(false, JSONObject().put("error", "Parameter 'files' tidak boleh kosong."))
            }
            val maxPatchBatch = 16
            val stagedEntries = mutableListOf<Pair<String, String>>()
            val skippedPaths = mutableListOf<String>()
            val patchFailures = mutableListOf<String>()
            val inlineWarnings = mutableListOf<String>()
            val detailsArr = JSONArray()

            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                if (p.isBlank()) continue
                if (stagedEntries.size >= maxPatchBatch) {
                    skippedPaths.add(p)
                    continue
                }
                val existing = stagedEntries.lastOrNull { it.first == p }?.second ?: ws.files[p]?.content
                if (existing == null) {
                    patchFailures.add("$p: file tidak ditemukan di workspace")
                    continue
                }
                val patchesArr = item.optJSONArray("patches")
                val res = if (patchesArr != null && patchesArr.length() > 0) {
                    val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                        val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                        WorkspaceToolHelpers.PatchHunk(
                            startLine = if (h.has("startLine")) h.optInt("startLine") else null,
                            endLine = if (h.has("endLine")) h.optInt("endLine") else null,
                            search = if (h.has("search")) h.optString("search") else null,
                            replace = h.optString("replace"),
                        )
                    }
                    WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
                } else {
                    WorkspaceToolHelpers.applyPatch(
                        original = existing,
                        startLine = if (item.has("startLine")) item.optInt("startLine") else null,
                        endLine = if (item.has("endLine")) item.optInt("endLine") else null,
                        search = if (item.has("search")) item.optString("search") else null,
                        replace = item.optString("replace"),
                    )
                }
                res.fold(
                    onSuccess = { nextContent ->
                        stagedEntries.add(p to nextContent)
                        inlineWarnings.addAll(WorkspaceToolHelpers.checkSingleFileInlineSanity(p, nextContent))
                        detailsArr.put(
                            JSONObject()
                                .put("path", p)
                                .put("lines", nextContent.count { it == '\n' } + 1)
                                .put("hunks", maxOf(1, patchesArr?.length() ?: 1)),
                        )
                    },
                    onFailure = { err ->
                        patchFailures.add("$p -> ${err.message ?: "Patch gagal"}")
                    },
                )
            }

            if (patchFailures.isNotEmpty()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Batch patch dibatalkan (atomik — 0 file berubah) karena ${patchFailures.size} file gagal:\n${patchFailures.joinToString("\n")}")
                        .put("failedFiles", JSONArray(patchFailures))
                        .put("summary", "Batch patch gagal pada ${patchFailures.size} file"),
                )
            }
            if (stagedEntries.isEmpty()) {
                return AgentToolResult(false, JSONObject().put("error", "Tidak ada patch valid untuk diterapkan."))
            }

            val nextWs = WorkspaceEngine.mergeWorkspaceFiles(ws, stagedEntries)
            onWorkspaceUpdate(nextWs)
            val patchedPaths = stagedEntries.map { it.first }.distinct()
            val impactedMap = WorkspaceToolHelpers.findFileDependents(nextWs.files, patchedPaths)
            val allImpacted = impactedMap.values.flatten().filterNot { it in patchedPaths }.distinct()
            val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, patchedPaths)
            val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(patchedPaths, nextWs.files)
            val resp = JSONObject()
                .put("ok", true)
                .put("patched", detailsArr)
                .put("count", patchedPaths.size)
                .put("syntaxCheckOk", inlineWarnings.isEmpty())
                .put(
                    "summary",
                    if (skippedPaths.isEmpty()) {
                        "Batch patch ${patchedPaths.size} file (${patchedPaths.joinToString(", ").take(70)})"
                    } else {
                        "Batch patch ${patchedPaths.size} file (${skippedPaths.size} dilewati >$maxPatchBatch)"
                    },
                )
            if (allImpacted.isNotEmpty()) resp.put("impactedFiles", JSONArray(allImpacted))
            if (callerRefs.isNotEmpty()) resp.put("callerUsages", JSONArray(callerRefs))
            if (qaTargets.isNotEmpty()) resp.put("qaTargets", JSONArray(qaTargets))
            if (inlineWarnings.isNotEmpty()) resp.put("inlineWarnings", JSONArray(inlineWarnings.distinct().take(12)))
            if (skippedPaths.isNotEmpty()) {
                resp.put("truncated", true)
                resp.put("skippedPaths", JSONArray(skippedPaths))
                resp.put("warning", "Maksimal $maxPatchBatch file per pemanggilan `workspace_patch_files`. Panggil lagi untuk: ${skippedPaths.joinToString(", ")}")
            }
            okRes(resp)
        }

        "workspace_delete_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val impactedBeforeDelete = WorkspaceToolHelpers.findFileDependents(ws.files, listOf(p))[p].orEmpty()
            onWorkspaceUpdate(WorkspaceEngine.removeWorkspaceFile(ws, p))
            val resp = JSONObject().put("ok", true).put("path", p).put("summary", "Deleted $p")
            if (impactedBeforeDelete.isNotEmpty()) resp.put("impactedFiles", JSONArray(impactedBeforeDelete))
            okRes(resp)
        }

        "workspace_verify_project" -> {
            val daytonaActive = settings.daytonaApiKey.isNotBlank()
            var workingWs = ws
            val (staticOk, reportMap) = WorkspaceToolHelpers.verifyWorkspaceProject(workingWs.files, daytonaActive = daytonaActive)
            val reportJson = JSONObject(reportMap)
            val combinedIssues = mutableListOf<String>()
            reportJson.optJSONArray("issues")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { combinedIssues.add(it) }
            }
            var warningCount = reportJson.optJSONArray("warnings")?.length() ?: 0

            var buildCheckPassed = true
            var vmBuildOutput = ""
            var bundleReport = WorkspaceToolHelpers.ProductionBundleReport()
            val hasPkgOrReq = workingWs.files.containsKey("package.json") || workingWs.files.containsKey("requirements.txt")
            if (staticOk && daytonaActive && hasPkgOrReq) {
                onStatus("Menjalankan verifikasi typecheck, lint & build di Daytona VM…")
                val runBuildRes = runCatching {
                    val sbId = daytonaClient.ensureSandbox(workingWs.daytonaSandboxId, workingWs.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
                    val filesToSync = WorkspaceEngine.scaffoldRunnableProjectFiles(workingWs.files, workingWs.plan?.title, port = workingWs.selectedPort)
                    val tb = daytonaClient.syncFiles(
                        sandboxId = sbId,
                        files = filesToSync,
                        deletedPaths = workingWs.deletedPaths,
                        allowEmpty = workingWs.deletedPaths.isNotEmpty(),
                        projectId = workingWs.projectId.orEmpty(),
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    val pathBootstrap = "export PATH=\"/usr/local/bin:\${'$'}HOME/.local/bin:\${'$'}PATH\"; " +
                        "if ! command -v node >/dev/null 2>&1 && [ -s \"\${'$'}HOME/.nvm/nvm.sh\" ]; then . \"\${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"
                    val verifyCmd = if (!workingWs.files.containsKey("package.json") && workingWs.files.containsKey("requirements.txt")) {
                        """
$pathBootstrap
cd ${'$'}HOME/adam-app
if command -v python3 >/dev/null 2>&1; then
  python3 -m compileall -q . 2>&1 || exit 2
fi
echo "__ADAM_VERIFY_BUILD_OK__"
""".trimIndent()
                    } else {
                        """
$pathBootstrap
cd ${'$'}HOME/adam-app
${buildVmNpmSyncSnippet()}
if [ -f tsconfig.app.json ] && [ -x ./node_modules/.bin/tsc ]; then
  ./node_modules/.bin/tsc -p tsconfig.app.json --noEmit 2>&1 || exit 2
  if [ -f tsconfig.node.json ]; then
    ./node_modules/.bin/tsc -p tsconfig.node.json --noEmit 2>&1 || exit 2
  fi
elif [ -f tsconfig.json ] && [ -x ./node_modules/.bin/tsc ]; then
  ./node_modules/.bin/tsc --noEmit 2>&1 || exit 2
fi
if [ -x ./node_modules/.bin/eslint ] && ls eslint.config.* .eslintrc* >/dev/null 2>&1; then
  ./node_modules/.bin/eslint . --quiet --format unix 2>&1 || exit 4
elif node -e "const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.lint?0:1)" 2>/dev/null; then
  npm run lint 2>&1 || exit 4
fi
if node -e "const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.build?0:1)" 2>/dev/null; then
  npm run build 2>&1 || exit 3
  ${buildVmBundleStatsSnippet()}
fi
echo "__ADAM_VERIFY_BUILD_OK__"
""".trimIndent()
                    }
                    val exec = daytonaClient.execCommand(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        command = verifyCmd,
                        cwd = "\$HOME/adam-app",
                        timeoutSec = 180,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    if (!workingWs.vmBacked || workingWs.daytonaSandboxId != sbId) {
                        workingWs = workingWs.copy(daytonaSandboxId = sbId, vmBacked = true)
                    }
                    exec
                }
                runBuildRes.onSuccess { exec ->
                    vmBuildOutput = exec.output.takeLast(3500)
                    bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
                    if (bundleReport.available) {
                        reportJson.put("bundleStats", bundleReport.toJson())
                        val bundleSummary = bundleReport.toCompactSummary()
                        if (bundleSummary.isNotBlank()) {
                            reportJson.put("bundleStatsSummary", bundleSummary)
                        }
                        if (bundleReport.warnings.isNotEmpty()) {
                            val warnArr = reportJson.optJSONArray("warnings") ?: JSONArray().also { reportJson.put("warnings", it) }
                            bundleReport.warnings.forEach { warnArr.put(it) }
                            warningCount = warnArr.length()
                        }
                    }
                    val diags = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
                    if (diags.isNotEmpty()) {
                        val dArr = JSONArray().apply {
                            diags.forEach { d ->
                                put(
                                    JSONObject()
                                        .put("file", d.file)
                                        .put("line", d.line)
                                        .put("column", d.column)
                                        .put("code", d.code ?: "")
                                        .put("severity", d.severity)
                                        .put("message", d.message)
                                )
                            }
                        }
                        reportJson.put("diagnostics", dArr)
                    }
                    if (exec.exitCode != 0 || !exec.output.contains("__ADAM_VERIFY_BUILD_OK__")) {
                        buildCheckPassed = false
                        val label = if (exec.exitCode == 4) "ESLint" else "tsc/build"
                        combinedIssues.add("Daytona VM $label gagal (exit ${exec.exitCode}): ${vmBuildOutput.takeLast(500)}")
                    }
                }.onFailure { err ->
                    buildCheckPassed = false
                    combinedIssues.add("Gagal menjalankan verifikasi build di Daytona VM: ${err.message ?: "error"}")
                }
            }

            val finalOk = staticOk && buildCheckPassed
            reportJson.put("ok", finalOk)
            reportJson.put("issues", JSONArray(combinedIssues))
            if (vmBuildOutput.isNotBlank()) {
                reportJson.put("vmBuildOutput", vmBuildOutput)
            }

            val nextBuildError = if (finalOk) null else combinedIssues.firstOrNull()?.take(450)
            workingWs = workingWs.copy(lastBuildError = nextBuildError)
            workingWs.plan?.let { curPlan ->
                val updatedTasks = if (finalOk) {
                    curPlan.tasks.map { t -> if (t.status == "in_progress") t.copy(status = "completed") else t }
                } else {
                    curPlan.tasks
                }
                val nextStatus = when {
                    finalOk && updatedTasks.all { it.status == "completed" } -> "ready"
                    else -> "verifying"
                }
                val nextPlan = curPlan.copy(
                    tasks = updatedTasks,
                    status = nextStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                onPlan(nextPlan)
                workingWs = WorkspaceEngine.updateWorkspacePlan(workingWs, nextPlan)
            }
            if (workingWs != ws) {
                onWorkspaceUpdate(workingWs)
            }
            val selfReview = WorkspaceSelfReviewEngine.analyze(workingWs, daytonaActive = daytonaActive)
            reportJson.put("selfReview", selfReview.toJson())
            if (finalOk && selfReview.ok) {
                checkpointStore?.saveCheckpoint("verified-green", workingWs, autoCreated = true)
            }
            val warnSuffix = if (warningCount > 0) " ($warningCount catatan kualitas)" else ""
            val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
            val summary = if (finalOk) {
                if (daytonaActive && workingWs.files.containsKey("package.json")) {
                    "Verifikasi statis & build VM lolos$warnSuffix$bundleSuffix"
                } else {
                    "Verifikasi statis lolos$warnSuffix"
                }
            } else {
                "Verifikasi menemukan ${combinedIssues.size} masalah"
            }
            AgentToolResult(finalOk, reportJson.put("summary", summary))
        }

        "workspace_search" -> {
            val pattern = args.optString("pattern")
            val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
            val isRegex = args.optBoolean("isRegex", false)
            pairRes(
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
            )
        }

        "github_list_files" -> {
            val proj = githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
            val prefix = args.optString("prefix").trim().lowercase()
            val list = proj.treePaths.filter { prefix.isEmpty() || it.lowercase().contains(prefix) }.take(200)
            okRes(JSONObject().put("files", JSONArray(list)).put("summary", "${list.size} file repo"))
        }

        "github_read_file" -> {
            val proj = githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
            val p = args.optString("path")
            val content = gitHubClient.fetchRawFile(proj.owner, proj.repo, proj.branch, p, settings.githubToken)
                ?: return AgentToolResult(false, JSONObject().put("error", "File tidak ditemukan di GitHub: $p"))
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
            okRes(out)
        }

        "github_search_code" -> {
            val proj = githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
            val results = gitHubClient.searchCode(proj, args.optString("query"), settings.githubToken)
            okRes(JSONObject().put("results", JSONArray(results)).put("summary", "${results.size} hasil"))
        }

        "sandbox_clone_github" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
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
                val baseWs = ws.copy(
                    daytonaSandboxId = out.sandboxId,
                    vmBacked = true,
                    vmFileTree = out.allPaths,
                    vmTotalFiles = out.totalFiles,
                )
                val nextWs = WorkspaceEngine.mergeWorkspaceFiles(baseWs, out.files, clearDeletedPaths = true)
                onWorkspaceUpdate(nextWs)
                checkpointStore?.saveCheckpoint("github-clone", nextWs, autoCreated = true)
            }
            AgentToolResult(
                out.ok,
                JSONObject().put("ok", out.ok).put("sandboxId", out.sandboxId).put("totalFiles", out.totalFiles).put("summary", out.message ?: "Clone selesai"),
            )
        }

        "sandbox_run_command" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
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
            if (exec.exitCode == 0 && !isReadOnlySandboxCommand(cmd)) {
                val knownHashes = nextWs.files.entries.associate { (path, file) ->
                    WorkspaceEngine.normalizeWorkspacePath(path) to daytonaClient.contentSha256Hex(file.content)
                }
                daytonaClient.pullTreeAndFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = exec.toolboxBaseUrl,
                    maxFiles = 500,
                    knownFileHashes = knownHashes,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).onSuccess { (allPaths, pulledFiles) ->
                    nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                    for ((p, content) in pulledFiles) {
                        val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                        if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                            daytonaClient.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), clean, content)
                            pulledCount += 1
                        }
                    }
                }
            }
            onWorkspaceUpdate(nextWs)
            AgentToolResult(
                exec.exitCode == 0,
                JSONObject()
                    .put("exitCode", exec.exitCode)
                    .put("syncedFromVm", pulledCount)
                    .put("output", exec.output.takeLast(6000))
                    .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}"),
            )
        }

        "sandbox_start_preview" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val mode = args.optString("mode", "dev").trim().lowercase().ifBlank { "dev" }
            val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            if (mode == "production") {
                val alwaysOn = args.optBoolean("alwaysOn", true)
                val makePublic = args.optBoolean("makePublic", true)
                val startTunnel = args.optBoolean("startTunnel", false)
                onStatus("Menjalankan Direct Production Hosting Daytona port $port…")
                val status = daytonaClient.deployProductionHost(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    files = filesToDeploy,
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    alwaysOn = alwaysOn,
                    makePublic = makePublic,
                    startTunnel = startTunnel,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (status.ok && !status.hostingUrl.isNullOrBlank()) {
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = status.sandboxId,
                            daytonaPreviewUrl = status.hostingUrl,
                            daytonaPreviewToken = status.previewToken,
                            selectedPort = port,
                            deployNonce = ws.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                            hostingMode = "production",
                            hostingAlwaysOn = alwaysOn,
                            hostingPublic = makePublic,
                            hostingTunnelUrl = status.tunnelUrl ?: ws.hostingTunnelUrl,
                        )
                    )
                }
                AgentToolResult(
                    status.ok,
                    JSONObject()
                        .put("ok", status.ok)
                        .put("mode", "production")
                        .put("previewUrl", status.hostingUrl)
                        .put("hostingUrl", status.hostingUrl)
                        .put("tunnelUrl", status.tunnelUrl)
                        .put("supervisorAlive", status.supervisorAlive)
                        .put("alwaysOn", status.alwaysOnEnabled)
                        .put("isPublic", status.isPublic)
                        .put("stackSummary", status.stackSummary)
                        .put("output", status.output?.takeLast(4000))
                        .put("summary", status.message ?: "Production Host"),
                )
            } else {
                onStatus("Menjalankan Daytona Live Preview port $port…")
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
                            deletedPaths = emptyList(),
                            hostingMode = "dev",
                        )
                    )
                }
                AgentToolResult(
                    out.ok,
                    JSONObject()
                        .put("ok", out.ok)
                        .put("mode", "dev")
                        .put("previewUrl", out.previewUrl)
                        .put("output", out.output?.takeLast(4000))
                        .put("summary", out.message ?: "Preview"),
                )
            }
        }

        "sandbox_check_project" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
            val customCmd = args.optString("command").trim()
            onStatus("Menjalankan check ($checkType) di Daytona VM…")
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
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
            val pathBootstrap = "export PATH=\"/usr/local/bin:\${'$'}HOME/.local/bin:\${'$'}PATH\"; " +
                "if ! command -v node >/dev/null 2>&1 && [ -s \"\${'$'}HOME/.nvm/nvm.sh\" ]; then . \"\${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"
            val checkCmd = if (customCmd.isNotBlank()) {
                "$pathBootstrap\ncd ${'$'}HOME/adam-app\n$customCmd 2>&1"
            } else {
                val runTsc = checkType == "all" || checkType == "typecheck"
                val runLint = checkType == "all" || checkType == "lint"
                val runBuild = checkType == "all" || checkType == "build"
                val runTest = checkType == "test"
                buildString {
                    appendLine(pathBootstrap)
                    appendLine("cd ${'$'}HOME/adam-app")
                    appendLine(
                        "if [ ! -f package.json ] && [ -f requirements.txt ]; then " +
                            "PY_BIN=\"\${'$'}([ -x .venv/bin/python ] && echo .venv/bin/python || command -v python3 || command -v python)\"; " +
                            (if (runTsc || runLint || runBuild) "\"${'$'}PY_BIN\" -m compileall -q . 2>&1 || exit 2; " else "") +
                            (if (runTest) "if [ -x .venv/bin/pytest ] || command -v pytest >/dev/null 2>&1; then ( .venv/bin/pytest -q 2>&1 || pytest -q 2>&1 ) || exit 4; else echo 'NO_PYTEST'; fi; " else "") +
                            "echo \"__ADAM_CHECK_OK__\"; exit 0; fi"
                    )
                    appendLine(buildVmNpmSyncSnippet())
                    if (runTsc) {
                        appendLine("if [ -f tsconfig.app.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc -p tsconfig.app.json --noEmit 2>&1 || exit 2; if [ -f tsconfig.node.json ]; then ./node_modules/.bin/tsc -p tsconfig.node.json --noEmit 2>&1 || exit 2; fi; elif [ -f tsconfig.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc --noEmit 2>&1 || exit 2; fi")
                    }
                    if (runLint) {
                        appendLine("if [ -x ./node_modules/.bin/eslint ] && ls eslint.config.* .eslintrc* >/dev/null 2>&1; then ./node_modules/.bin/eslint . --quiet --format unix 2>&1 || exit 5; elif node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.lint?0:1)\" 2>/dev/null; then npm run lint 2>&1 || exit 5; fi")
                    }
                    if (runBuild) {
                        appendLine("if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.build?0:1)\" 2>/dev/null; then npm run build 2>&1 || exit 3; ${buildVmBundleStatsSnippet()}; fi")
                    }
                    if (runTest) {
                        appendLine("if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.test?0:1)\" 2>/dev/null; then CI=true npm test -- --watchAll=false --run 2>&1 || CI=true npm test 2>&1 || exit 4; else echo 'NO_TEST_SCRIPT'; fi")
                    }
                    appendLine("echo \"__ADAM_CHECK_OK__\"")
                }.trimIndent()
            }
            val exec = daytonaClient.execCommand(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                command = checkCmd,
                cwd = "\$HOME/adam-app",
                timeoutSec = 180,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val parsedDiagnostics = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
            val bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
            val passed = exec.exitCode == 0 && (customCmd.isNotBlank() || exec.output.contains("__ADAM_CHECK_OK__"))
            val nextBuildError = if (passed) {
                null
            } else {
                parsedDiagnostics.firstOrNull()?.let { "${it.file}:${it.line}: ${it.message}" }
                    ?: exec.output.takeLast(400).ifBlank { "Check $checkType gagal (exit ${exec.exitCode})" }
            }
            if (!ws.vmBacked || ws.daytonaSandboxId != sbId || ws.lastBuildError != nextBuildError) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId, vmBacked = true, lastBuildError = nextBuildError))
            }
            val diagArr = JSONArray().apply {
                parsedDiagnostics.forEach { d ->
                    put(
                        JSONObject()
                            .put("file", d.file)
                            .put("line", d.line)
                            .put("column", d.column)
                            .put("code", d.code ?: "")
                            .put("severity", d.severity)
                            .put("message", d.message)
                    )
                }
            }
            val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
            val summary = if (passed) {
                "Check $checkType lolos$bundleSuffix"
            } else if (parsedDiagnostics.isNotEmpty()) {
                "Check $checkType gagal (${parsedDiagnostics.size} diagnostik)"
            } else {
                "Check $checkType gagal (exit ${exec.exitCode})"
            }
            val resultJson = JSONObject()
                .put("ok", passed)
                .put("checkType", checkType)
                .put("exitCode", exec.exitCode)
                .put("diagnosticCount", parsedDiagnostics.size)
                .put("diagnostics", diagArr)
                .put("output", exec.output.takeLast(5000))
                .put("summary", summary)
            if (bundleReport.available) {
                resultJson.put("bundleStats", bundleReport.toJson())
                bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let {
                    resultJson.put("bundleStatsSummary", it)
                }
            }
            AgentToolResult(passed, resultJson)
        }

        "sandbox_capture_screenshot" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Fitur screenshot Chromium VM membutuhkan Daytona VM aktif."),
                )
            }
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val route = args.optString("route", "/").ifBlank { "/" }
            val phase = args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
            val compGroup = args.optString("comparisonGroup").trim().ifBlank {
                qaComparisonGroupOverride?.takeIf { it.isNotBlank() } ?: "qa-${ws.projectId ?: "app"}"
            }
            val fullPage = args.optBoolean("fullPage", false)
            val selector = args.optString("selector", "").trim().takeIf { it.isNotBlank() }
            val textTarget = args.optString("textTarget", "").trim().takeIf { it.isNotBlank() }
            val scrollPercent = if (args.has("scrollPercent")) args.optInt("scrollPercent", -1).takeIf { it in 0..100 } else null
            val captureScope = args.optString("captureScope", "auto").trim().lowercase().ifBlank { "auto" }
            val actionsList = args.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val type = obj.optString("type", "").trim().lowercase()
                    if (type.isBlank()) return@mapNotNull null
                    DaytonaScreenshotAction(
                        type = type,
                        selector = obj.optString("selector", "").trim().takeIf { it.isNotBlank() },
                        text = obj.optString("text", "").trim().takeIf { it.isNotBlank() },
                        value = if (obj.has("value")) obj.optString("value", "") else null,
                        ms = if (obj.has("ms")) obj.optInt("ms", 500) else null,
                    )
                }
            }.orEmpty()

            val vpArr = args.optJSONArray("viewports")
            val viewports = if (vpArr != null && vpArr.length() > 0) {
                (0 until vpArr.length()).mapNotNull { vpArr.optString(it).takeIf { s -> s.isNotBlank() } }
            } else {
                listOf("desktop", "mobile")
            }

            val targetHint = selector ?: textTarget ?: scrollPercent?.let { "scroll $it%" }
            onStatus(
                buildString {
                    append("Mengambil screenshot ${viewports.joinToString("+")} ($phase)")
                    if (targetHint != null) append(" • target: $targetHint")
                    append(" di Daytona VM…")
                },
            )
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            } else {
                emptyList()
            }
            val res = daytonaClient.capturePreviewScreenshots(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                port = port,
                route = route,
                viewports = viewports,
                fullPage = fullPage,
                selector = selector,
                textTarget = textTarget,
                scrollPercent = scrollPercent,
                captureScope = captureScope,
                actions = actionsList,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }
            if (!res.ok || res.captures.isEmpty()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", res.message ?: "Gagal menangkap screenshot.")
                        .put("output", res.output?.takeLast(1200).orEmpty())
                        .put("summary", res.message?.take(70) ?: "Screenshot gagal"),
                )
            }

            val phaseBadge = when (phase) {
                "before" -> "Before"
                "after" -> "After"
                else -> "Preview"
            }
            val metricsArr = JSONArray()
            val multimodalList = mutableListOf<AgentMultimodalImage>()
            var totalBytes = 0L

            for (cap in res.captures) {
                val webp = runCatching {
                    StudioImageCompressor.compressBase64ImageToWebp(
                        base64Data = cap.base64Data,
                        sourceMime = cap.mimeType,
                        maxLongestSidePx = 1600,
                        maxTargetBytes = 750_000,
                    )
                }.getOrNull()
                val finalMime = webp?.mimeType ?: cap.mimeType
                val finalB64 = webp?.base64 ?: cap.base64Data
                val finalSize = webp?.bytes?.size?.toLong() ?: ((cap.base64Data.length * 3L) / 4L)
                totalBytes += finalSize
                val ext = if (finalMime.equals("image/webp", ignoreCase = true)) "webp" else "jpg"
                val vpLabel = "${cap.viewport.replaceFirstChar { it.uppercase() }} ${cap.width}x${cap.height}"
                val fileName = "vm_${cap.viewport}_${phase}_${cap.width}x${cap.height}.$ext"
                val qaTargetLabel = cap.matchedTarget
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.replace(Regex("""\s+"""), " ")
                    ?.take(56)
                    ?: selector?.take(48)
                    ?: textTarget?.take(48)
                    ?: scrollPercent?.let { "Scroll $it%" }
                    ?: actionsList.lastOrNull()?.let { act -> act.text ?: act.selector }?.take(48)
                val qaRoundLabel = when (phase) {
                    "before" -> "Before Edit"
                    "after" -> "After Fix"
                    else -> if (qaTargetLabel != null) "Audit UI" else "Preview UI"
                }

                val qaMetricsBadge = buildString {
                    val issueBadges = mutableListOf<String>()
                    if (cap.horizontalOverflowPx > 0) issueBadges.add("Overflow ${cap.horizontalOverflowPx}px")
                    if (cap.brokenImageCount > 0) issueBadges.add("Img rusak ${cap.brokenImageCount}")
                    if (cap.clippedElementCount > 0) issueBadges.add("Clip ${cap.clippedElementCount}")
                    if (cap.unloadedFontCount > 0) issueBadges.add("Font err ${cap.unloadedFontCount}")
                    if (cap.consoleErrors.isNotEmpty() || cap.pageErrors.isNotEmpty()) {
                        issueBadges.add("Err ${cap.consoleErrors.size + cap.pageErrors.size}")
                    }
                    if (issueBadges.isEmpty()) {
                        append("Overflow 0px • Img OK • Clip 0")
                    } else {
                        append(issueBadges.joinToString(" • "))
                    }
                    append(" • CLS ${String.format(java.util.Locale.US, "%.2f", cap.clsScore)}")
                    if (cap.loadTimeMs > 0L) append(" • ${cap.loadTimeMs}ms")
                }

                if (onScreenshotCapturedWithMeta != null) {
                    onScreenshotCapturedWithMeta.invoke(
                        finalMime,
                        finalB64,
                        fileName,
                        phaseBadge,
                        vpLabel,
                        "$compGroup:${cap.viewport}",
                        route,
                        qaTargetLabel,
                        qaRoundLabel,
                        qaMetricsBadge,
                    )
                } else {
                    onScreenshotCaptured(
                        finalMime,
                        finalB64,
                        fileName,
                        phaseBadge,
                        vpLabel,
                        "$compGroup:${cap.viewport}",
                    )
                }

                val targetDesc = cap.matchedTarget?.let { " | target=$it" }.orEmpty()
                val caption = "[Screenshot $phaseBadge • $vpLabel ($finalMime, ${finalSize / 1024} KB) | route=$route | mode=${cap.captureMode}$targetDesc | scrollY=${cap.scrollY}/${cap.documentHeight} | overflowPx=${cap.horizontalOverflowPx} | brokenImg=${cap.brokenImageCount} | clipped=${cap.clippedElementCount} | cls=${cap.clsScore} | loadMs=${cap.loadTimeMs} | consoleErrors=${cap.consoleErrors.size} | pageErrors=${cap.pageErrors.size} | httpErrors=${cap.httpErrors.size}]"
                multimodalList.add(
                    AgentMultimodalImage(
                        mimeType = finalMime,
                        base64Data = finalB64,
                        caption = caption,
                    )
                )

                metricsArr.put(
                    JSONObject()
                        .put("viewport", cap.viewport)
                        .put("width", cap.width)
                        .put("height", cap.height)
                        .put("mimeType", finalMime)
                        .put("sizeBytes", finalSize)
                        .put("documentTitle", cap.documentTitle)
                        .put("captureMode", cap.captureMode)
                        .put("matchedTarget", cap.matchedTarget ?: "")
                        .put("scrollY", cap.scrollY)
                        .put("documentHeight", cap.documentHeight)
                        .put("horizontalOverflowPx", cap.horizontalOverflowPx)
                        .put("rootTextLength", cap.rootTextLength)
                        .put("brokenImageCount", cap.brokenImageCount)
                        .put("brokenImageUrls", JSONArray(cap.brokenImageUrls))
                        .put("emptySvgCount", cap.emptySvgCount)
                        .put("clippedElementCount", cap.clippedElementCount)
                        .put("clippedDetails", JSONArray(cap.clippedDetails))
                        .put("deadControlCount", cap.deadControlCount)
                        .put("missingLabelCount", cap.missingLabelCount)
                        .put("unloadedFontCount", cap.unloadedFontCount)
                        .put("clsScore", cap.clsScore)
                        .put("loadTimeMs", cap.loadTimeMs)
                        .put("domNodeCount", cap.domNodeCount)
                        .put("heavyAssetCount", cap.heavyAssetCount)
                        .put("interactiveProbeNote", cap.interactiveProbeNote ?: "")
                        .put("domAuditWarnings", JSONArray(cap.domAuditWarnings))
                        .put("qaMetricsSummary", qaMetricsBadge)
                        .put("consoleErrors", JSONArray(cap.consoleErrors))
                        .put("pageErrors", JSONArray(cap.pageErrors))
                        .put("httpErrors", JSONArray(cap.httpErrors))
                        .put("actionErrors", JSONArray(cap.actionErrors))
                        .put("discoveredSections", JSONArray(cap.discoveredSections)),
                )
            }

            val hasIssues = res.captures.any {
                it.horizontalOverflowPx > 0 ||
                    it.consoleErrors.isNotEmpty() ||
                    it.pageErrors.isNotEmpty() ||
                    it.httpErrors.isNotEmpty() ||
                    it.actionErrors.isNotEmpty() ||
                    it.rootTextLength == 0 ||
                    it.brokenImageCount > 0 ||
                    it.clippedElementCount > 0 ||
                    it.unloadedFontCount > 0 ||
                    it.clsScore > 0.25
            }
            val firstSections = res.captures.firstOrNull { it.discoveredSections.isNotEmpty() }?.discoveredSections.orEmpty()
            val matchedSummary = res.captures.firstOrNull { !it.matchedTarget.isNullOrBlank() }?.matchedTarget
            val maxOverflow = res.captures.maxOfOrNull { it.horizontalOverflowPx } ?: 0
            val maxBrokenImg = res.captures.maxOfOrNull { it.brokenImageCount } ?: 0
            val maxCls = res.captures.maxOfOrNull { it.clsScore } ?: 0.0
            val avgLoadMs = res.captures.map { it.loadTimeMs }.filter { it > 0L }.average().takeIf { !it.isNaN() }?.toLong() ?: 0L
            val qaAuditHeadline = "overflow=${maxOverflow}px, brokenImg=$maxBrokenImg, cls=${String.format(java.util.Locale.US, "%.2f", maxCls)}" +
                if (avgLoadMs > 0L) ", load=${avgLoadMs}ms" else ""
            val resultJson = JSONObject()
                .put("ok", true)
                .put("phase", phase)
                .put("route", route)
                .put("comparisonGroup", compGroup)
                .put("matchedTarget", matchedSummary ?: "")
                .put("discoveredSections", JSONArray(firstSections))
                .put("hasVisualOrRuntimeIssues", hasIssues)
                .put("qaAuditHeadline", qaAuditHeadline)
                .put("captures", metricsArr)
                .put("summary", "$phaseBadge ${res.captures.size} viewport WebP (${totalBytes / 1024} KB) • $qaAuditHeadline${matchedSummary?.let { " • $it" }.orEmpty()}")
            AgentToolResult(true, resultJson, multimodalList)
        }

        "sandbox_read_logs" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Pembacaan log server membutuhkan Daytona VM aktif."),
                )
            }
            val lines = args.optInt("lines", 120).coerceIn(10, 400)
            val source = args.optString("source", "all").trim().lowercase().ifBlank { "all" }
            onStatus("Membaca log server ($source, $lines baris terakhir) di Daytona VM…")
            val res = daytonaClient.readServerLogs(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                lines = lines,
                source = source,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }
            val extraObj = JSONObject().apply {
                res.extraLogs.forEach { (k, v) -> put(k, v) }
            }
            AgentToolResult(
                res.ok,
                JSONObject()
                    .put("ok", res.ok)
                    .put("serverAlive", res.serverAlive)
                    .put("activePids", JSONArray(res.activePids))
                    .put("listeningPorts", JSONArray(res.listeningPorts))
                    .put("devLogTail", res.devLogTail)
                    .put("extraLogs", extraObj)
                    .put("summary", res.message ?: "Log VM dibaca"),
            )
        }

        "sandbox_e2e_verify" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Verifikasi E2E browser & API lokal membutuhkan Daytona VM aktif."),
                )
            }
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val apiPort = if (args.has("apiPort")) args.optInt("apiPort", port).coerceIn(1024, 65535) else null
            val route = args.optString("route", "/").ifBlank { "/" }
            val mode = args.optString("mode", "auto").trim().lowercase().ifBlank { "auto" }
            val viewports = buildList {
                args.optJSONArray("viewports")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
                if (isEmpty() && args.has("viewport")) {
                    args.optString("viewport", "").trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
                }
                if (isEmpty()) add("desktop")
            }
            val failOnBrowserErrors = args.optBoolean("failOnBrowserErrors", true)
            val failOnDomIssues = args.optBoolean("failOnDomIssues", true)
            fun JSONObject.optCleanStr(key: String): String? =
                if (has(key) && !isNull(key)) optString(key, "").trim().takeIf { it.isNotBlank() } else null

            val steps = args.optJSONArray("steps")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val t = o.optCleanStr("type")?.lowercase() ?: return@mapNotNull null
                    DaytonaE2eStep(
                        type = t,
                        selector = o.optCleanStr("selector"),
                        text = o.optCleanStr("text"),
                        value = if (o.has("value") && !o.isNull("value")) o.optString("value", "") else null,
                        ms = if (o.has("ms") && !o.isNull("ms")) o.optInt("ms", 500) else null,
                    )
                }
            }.orEmpty()
            val assertions = args.optJSONArray("assertions")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val t = o.optCleanStr("type") ?: return@mapNotNull null
                    DaytonaE2eAssertion(
                        type = t,
                        selector = o.optCleanStr("selector"),
                        text = o.optCleanStr("text"),
                        expected = if (o.has("expected") && !o.isNull("expected")) o.optString("expected", "") else null,
                    )
                }
            }.orEmpty()
            val apiChecks = args.optJSONArray("apiChecks")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val p = o.optCleanStr("path") ?: return@mapNotNull null
                    val hdrMap = buildMap {
                        val hObj = o.optJSONObject("headers")
                        if (hObj != null) {
                            val keys = hObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                put(k, hObj.optString(k, ""))
                            }
                        }
                    }
                    val hasKeysList = o.optJSONArray("jsonHasKeys")?.let { kArr ->
                        (0 until kArr.length()).mapNotNull { kIdx -> kArr.optString(kIdx).trim().takeIf { it.isNotBlank() } }
                    }.orEmpty()
                    val jsonContainsRaw = when (val jc = o.opt("jsonContains")) {
                        is JSONObject -> jc.toString()
                        is String -> jc.trim().takeIf { it.isNotBlank() }
                        else -> null
                    }
                    val extractMap = buildMap {
                        val eObj = o.optJSONObject("extract")
                        if (eObj != null) {
                            val keys = eObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = eObj.optString(k, "").trim()
                                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                            }
                        }
                    }
                    DaytonaE2eApiCheck(
                        method = o.optCleanStr("method")?.uppercase() ?: "GET",
                        path = p,
                        expectedStatus = if (o.has("expectedStatus") && !o.isNull("expectedStatus")) o.optInt("expectedStatus", 200) else 200,
                        bodyContains = o.optCleanStr("bodyContains"),
                        jsonBody = o.optCleanStr("jsonBody"),
                        headers = hdrMap,
                        jsonHasKeys = hasKeysList,
                        jsonContains = jsonContainsRaw,
                        extract = extractMap,
                    )
                }
            }.orEmpty()

            onStatus("Menjalankan verifikasi E2E & API ($route) di Daytona VM…")
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            } else {
                emptyList()
            }
            val res = daytonaClient.verifyE2eInSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                port = port,
                apiPort = apiPort,
                route = route,
                mode = mode,
                viewports = viewports,
                steps = steps,
                assertions = assertions,
                apiChecks = apiChecks,
                failOnBrowserErrors = failOnBrowserErrors,
                failOnDomIssues = failOnDomIssues,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }

            var autoServerLogTail: String? = null
            var autoListeningPorts: List<Int> = emptyList()
            val isPreFlightValidationFailure = res.message?.contains("tidak valid", ignoreCase = true) == true &&
                res.httpErrors.isEmpty() && res.pageErrors.isEmpty()
            val shouldPullFailureLogs = !res.ok && !isPreFlightValidationFailure && !res.sandboxId.isNullOrBlank() && (
                res.failedApiChecks > 0 ||
                    res.httpErrors.any { it.contains(" 5") || it.startsWith("5") } ||
                    res.pageErrors.isNotEmpty() ||
                    res.message?.contains("Dev server gagal", ignoreCase = true) == true
                )
            if (shouldPullFailureLogs) {
                val logsRes = runCatching {
                    daytonaClient.readServerLogs(
                        sandboxId = res.sandboxId,
                        projectId = ws.projectId.orEmpty(),
                        lines = 50,
                        source = "all",
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                }.getOrNull()
                if (logsRes != null && logsRes.ok) {
                    autoListeningPorts = logsRes.listeningPorts
                    val combinedLogs = buildString {
                        if (logsRes.devLogTail.isNotBlank()) appendLine(logsRes.devLogTail.takeLast(1800))
                        logsRes.extraLogs.entries.take(2).forEach { (k, v) ->
                            appendLine("--- $k ---")
                            appendLine(v.takeLast(1000))
                        }
                    }.trim()
                    if (combinedLogs.isNotBlank()) autoServerLogTail = combinedLogs.takeLast(2600)
                }
            }

            val resArr = JSONArray().apply {
                res.results.forEach { item ->
                    put(
                        JSONObject()
                            .put("kind", item.kind)
                            .put("target", item.target)
                            .put("passed", item.passed)
                            .put("detail", item.detail),
                    )
                }
            }
            val respJson = JSONObject()
                .put("ok", res.ok)
                .put("url", res.url)
                .put("browserRan", res.browserRan)
                .put("viewportsTested", JSONArray(res.viewportsTested))
                .put("passedAssertions", res.passedAssertions)
                .put("failedAssertions", res.failedAssertions)
                .put("passedApiChecks", res.passedApiChecks)
                .put("failedApiChecks", res.failedApiChecks)
                .put("results", resArr)
                .put("consoleErrors", JSONArray(res.consoleErrors))
                .put("pageErrors", JSONArray(res.pageErrors))
                .put("httpErrors", JSONArray(res.httpErrors))
                .put("actionErrors", JSONArray(res.actionErrors))
                .put("pageTextPreview", res.pageTextPreview)
                .put("brokenImageCount", res.brokenImageCount)
                .put("clippedElementCount", res.clippedElementCount)
                .put("horizontalOverflowPx", res.horizontalOverflowPx)
                .put("clsScore", res.clsScore)
                .put("loadTimeMs", res.loadTimeMs)
                .put("domAuditWarnings", JSONArray(res.domAuditWarnings))
                .put("output", res.output?.takeLast(1200).orEmpty())
                .put("summary", res.message ?: if (res.ok) "E2E lolos" else "E2E gagal")
            if (!autoServerLogTail.isNullOrBlank()) {
                respJson.put("serverLogTail", autoServerLogTail)
            }
            if (autoListeningPorts.isNotEmpty()) {
                respJson.put("listeningPorts", JSONArray(autoListeningPorts))
            }
            AgentToolResult(res.ok, respJson)
        }

        "web_search_docs" -> {
            val query = args.optString("query").trim()
            onStatus("Mencari dokumentasi live: ${query.take(45)}…")
            GeminiWebResearchTools.searchDocsWithGrounding(
                query = query,
                preferredModel = preferredModel,
                settings = settings,
                keyPoolManager = keyPoolManager,
                httpClient = quickClient,
                activeCalls = activeCalls,
            )
        }

        "web_fetch_url" -> {
            val rawUrl = args.optString("url").trim()
            val maxChars = args.optInt("maxChars", 10_000)
            val offsetChars = args.optInt("offsetChars", 0)
            onStatus("Membaca halaman dokumentasi: ${rawUrl.take(48)}…")
            GeminiWebResearchTools.fetchUrlCleanText(
                rawUrl = rawUrl,
                maxChars = maxChars,
                offsetChars = offsetChars,
                httpClient = quickClient,
                activeCalls = activeCalls,
            )
        }

            else -> executeWave2HarnessTool(
                name = name,
                args = args,
                ws = ws,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
                latestUserPrompt = latestUserPrompt,
                preferredModel = preferredModel,
                checkpointStore = checkpointStore,
                onWorkspaceUpdate = onWorkspaceUpdate,
                onUsage = onUsage,
                onStatus = onStatus,
            ) ?: AgentToolResult(false, JSONObject().put("error", "Tool tidak dikenal: $name"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message?.take(220) ?: "Error eksekusi tool $name"
        AgentToolResult(false, JSONObject().put("error", msg).put("summary", "Error: ${msg.take(70)}"))
    }
}
