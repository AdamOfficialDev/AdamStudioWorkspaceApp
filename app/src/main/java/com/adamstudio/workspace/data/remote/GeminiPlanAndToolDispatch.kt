package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

internal fun buildVmNpmSyncSnippet(): String = """
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_update_notifier=false npm_config_progress=false CI=true
if [ -f package.json ]; then
  NEW_HASH="$(sha256sum package.json 2>/dev/null | awk '{print $1}')"
  OLD_HASH="$(cat .adam-pkg-hash 2>/dev/null || echo '')"
  NEED_INSTALL=0
  if [ ! -d node_modules ] || [ ! -d node_modules/.bin ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    NEED_INSTALL=1
  elif grep -q '"vite"' package.json 2>/dev/null && [ ! -f node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then
    NEED_INSTALL=1
  elif grep -q '"typescript"' package.json 2>/dev/null && [ ! -d node_modules/typescript ] && [ ! -d ../node_modules/typescript ]; then
    NEED_INSTALL=1
  fi
  if [ -d node_modules/.bin ]; then
    for _bin in node_modules/.bin/*; do
      if [ -e "${'$'}_bin" ] && [ ! -L "${'$'}_bin" ] && grep -qE "\.\./(dist|lib|bin|cli|src|build)/" "${'$'}_bin" 2>/dev/null; then
        rm -rf node_modules/.bin
        NEED_INSTALL=1
        break
      fi
    done
  fi
  if [ "${'$'}NEED_INSTALL" = "1" ]; then
    (NODE_ENV=development npm install --include=dev --no-audit --no-fund --no-progress --prefer-offline >/dev/null 2>&1 || NODE_ENV=development npm install --include=dev --no-audit --no-fund --no-progress --legacy-peer-deps 2>&1) || exit 1
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  fi
fi
""".trimIndent()

internal fun buildVmBundleStatsSnippet(): String {
    val js = "const fs=require('fs'),p=require('path');" +
        "const dirs=['dist','.next/static/chunks','build','out'].filter(d=>fs.existsSync(d));" +
        "if(!dirs.length){console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:false})+'__ADAM_BUNDLE_STATS_END__');process.exit(0);}" +
        "let totalJs=0,totalCss=0,maxJs=0,maxName='',assets=0,heavy=[];" +
        "const walk=(d,dep)=>{if(dep>4)return;for(const e of fs.readdirSync(d,{withFileTypes:true})){const fp=p.join(d,e.name);if(e.isDirectory())walk(fp,dep+1);else{const sz=fs.statSync(fp).size;const n=e.name.toLowerCase();assets++;if(n.endsWith('.js')||n.endsWith('.mjs')){totalJs+=sz;if(sz>maxJs){maxJs=sz;maxName=e.name;}}else if(n.endsWith('.css')){totalCss+=sz;}else if(['.png','.jpg','.jpeg','.webp','.gif','.svg','.woff','.woff2','.avif','.mp4'].some(x=>n.endsWith(x))&&sz>512000){heavy.push(e.name+'('+(sz/1024).toFixed(0)+'KB)');}}};};" +
        "walk(dirs[0],0);" +
        "console.log('__ADAM_BUNDLE_STATS__'+JSON.stringify({available:true,totalJsKb:+(totalJs/1024).toFixed(1),largestJsChunk:maxName,largestJsKb:+(maxJs/1024).toFixed(1),totalCssKb:+(totalCss/1024).toFixed(1),assetCount:assets,heavyAssets:heavy.slice(0,8)})+'__ADAM_BUNDLE_STATS_END__');"
    return "node -e \"$js\" 2>/dev/null || true"
}

internal fun sanitizeVmSubdir(raw: String): String? {
    val clean = raw.trim().replace('\\', '/').trim('/')
    if (clean.isEmpty() || clean == ".") return "."
    if (clean.split('/').any { it == ".." || it.isBlank() }) return null
    if (!Regex("""^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$""").matches(clean)) return null
    return clean
}

internal fun buildPolyglotVmCheckCommand(
    nodeRoots: List<String>,
    pythonRoots: List<String>,
    checkType: String = "all",
    subdirFilter: String? = null,
    customCmd: String = "",
    okMarker: String = "__ADAM_CHECK_OK__",
): String {
    val pathBootstrap = "export PATH=\"/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH\"; " +
        "if ! command -v node >/dev/null 2>&1 && [ -s \"${'$'}HOME/.nvm/nvm.sh\" ]; then . \"${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"
    if (customCmd.isNotBlank()) {
        val cdSuffix = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") "/$subdirFilter" else ""
        return "$pathBootstrap\ncd \"${'$'}HOME/adam-app$cdSuffix\" && { $customCmd; } 2>&1"
    }

    val runTsc = checkType == "all" || checkType == "typecheck"
    val runLint = checkType == "all" || checkType == "lint"
    val runBuild = checkType == "all" || checkType == "build"
    val runTest = checkType == "test"

    val effNodeRoots = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") {
        val exact = nodeRoots.filter { it == subdirFilter }
        if (exact.isNotEmpty()) exact else if (pythonRoots.none { it == subdirFilter }) listOf(subdirFilter) else emptyList()
    } else {
        nodeRoots
    }
    val effPyRoots = if (!subdirFilter.isNullOrBlank() && subdirFilter != ".") {
        pythonRoots.filter { it == subdirFilter }
    } else {
        pythonRoots
    }

    return buildString {
        appendLine(pathBootstrap)
        effNodeRoots.forEach { rootDir ->
            val targetExpr = if (rootDir == ".") "\"${'$'}HOME/adam-app\"" else "\"${'$'}HOME/adam-app/$rootDir\""
            appendLine("if [ -f $targetExpr/package.json ]; then (")
            appendLine("  echo \"=== NODE CHECK [$rootDir] ===\"")
            appendLine("  cd $targetExpr || exit 1")
            appendLine(buildVmNpmSyncSnippet())
            if (runTsc) {
                appendLine("  if [ -f tsconfig.app.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc -p tsconfig.app.json --noEmit 2>&1 || exit 2; if [ -f tsconfig.node.json ]; then ./node_modules/.bin/tsc -p tsconfig.node.json --noEmit 2>&1 || exit 2; fi; elif [ -f tsconfig.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc --noEmit 2>&1 || exit 2; fi")
            }
            if (runLint) {
                appendLine("  if [ -x ./node_modules/.bin/eslint ] && ls eslint.config.* .eslintrc* >/dev/null 2>&1; then ./node_modules/.bin/eslint . --quiet --format unix 2>&1 || exit 4; elif node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.lint?0:1)\" 2>/dev/null; then npm run lint 2>&1 || exit 4; fi")
            }
            if (runBuild) {
                if (runTsc) {
                    appendLine("  BUILD_TAIL=\"${'$'}(node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));const b=(p.scripts&&p.scripts.build)||'';if(!b)process.exit(1);const m=b.match(/^\\\\s*tsc(?:\\\\s+[^&;]+)?\\\\s*&&\\\\s*(.+)${'$'}/);if(m)console.log(m[1]);\" 2>/dev/null)\"; if [ ${'$'}? -eq 0 ]; then if [ -n \"${'$'}BUILD_TAIL\" ]; then PATH=\"./node_modules/.bin:${'$'}PATH\" eval \"${'$'}BUILD_TAIL\" 2>&1 || exit 3; else npm run build 2>&1 || exit 3; fi; ${buildVmBundleStatsSnippet()}; fi")
                } else {
                    appendLine("  if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.build?0:1)\" 2>/dev/null; then npm run build 2>&1 || exit 3; ${buildVmBundleStatsSnippet()}; fi")
                }
            }
            if (runTest) {
                appendLine("  TEST_SCRIPT=\"${'$'}(node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));console.log((p.scripts&&p.scripts.test)||'')\" 2>/dev/null)\"; if [ -n \"${'$'}TEST_SCRIPT\" ]; then case \"${'$'}TEST_SCRIPT\" in *vitest*) CI=true npm test -- --run 2>&1 || exit 5 ;; *jest*|*react-scripts*) CI=true npm test -- --watchAll=false 2>&1 || exit 5 ;; *) CI=true npm test 2>&1 || exit 5 ;; esac; else echo 'NO_TEST_SCRIPT'; fi")
            }
            appendLine(") || exit ${'$'}?; fi")
        }
        effPyRoots.forEach { pyDir ->
            val targetExpr = if (pyDir == ".") "\"${'$'}HOME/adam-app\"" else "\"${'$'}HOME/adam-app/$pyDir\""
            appendLine("if [ -f $targetExpr/requirements.txt ] || [ -f $targetExpr/pyproject.toml ]; then (")
            appendLine("  echo \"=== PYTHON CHECK [$pyDir] ===\"")
            appendLine("  cd $targetExpr || exit 1")
            appendLine("  PY_BIN=\"${'$'}([ -x .venv/bin/python ] && echo .venv/bin/python || command -v python3 || command -v python)\"")
            if (runTsc || runLint || runBuild) {
                appendLine("  if [ -n \"${'$'}PY_BIN\" ]; then \"${'$'}PY_BIN\" -m compileall -q -x '(^|/)(\\.venv|venv|env|node_modules|__pycache__|\\.git)(/|$)' . 2>&1 || exit 2; fi")
            }
            if (runTest) {
                appendLine("  if [ -x .venv/bin/pytest ]; then .venv/bin/pytest -q 2>&1 || exit 5; elif command -v pytest >/dev/null 2>&1; then pytest -q 2>&1 || exit 5; else echo 'NO_PYTEST'; fi")
            }
            appendLine(") || exit ${'$'}?; fi")
        }
        appendLine("echo \"$okMarker\"")
    }.trimIndent()
}

internal fun WorkspaceToolHelpers.ProductionBundleReport.toJson(): JSONObject = JSONObject()
    .put("available", available)
    .put("totalJsKb", totalJsKb)
    .put("largestJsChunk", largestJsChunk)
    .put("largestJsKb", largestJsKb)
    .put("totalCssKb", totalCssKb)
    .put("assetCount", assetCount)
    .put("budgetExceeded", budgetExceeded)
    .put("heavyAssets", JSONArray(heavyAssets))
    .put("warnings", JSONArray(warnings))

internal fun WorkspaceToolHelpers.ProductionBundleReport.toCompactSummary(): String =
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
    preferredModel: String = com.adamstudio.workspace.data.model.ModelCatalog.DEFAULT_MODEL_ID,
    checkpointStore: WorkspaceCheckpointStore? = null,
    vmBuildPassed: Boolean = false,
    deferVmSync: Boolean = false,
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    renderCacheDir: java.io.File? = null,
    offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    onMediaFileGenerated: ((
        mimeType: String,
        filePath: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> String?)? = null,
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
    onToolEvent: (com.adamstudio.workspace.data.model.ToolTraceItem) -> Unit = {},
): AgentToolResult {
    val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
    fun okRes(obj: JSONObject) = AgentToolResult(true, obj)
    fun pairRes(p: Pair<Boolean, JSONObject>) = AgentToolResult(p.first, p.second)
    fun handleEmergentSetPlan(): AgentToolResult {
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
        return okRes(respObj)
    }

    fun handleEmergentUpdateTask(): AgentToolResult {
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
        return okRes(JSONObject().put("ok", true).put("planStatus", nextPlanStatus).put("summary", "$taskId -> $status"))
    }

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
            val primaryQuery = if (args.has("query") && !args.isNull("query")) args.optString("query") else ""
            val query = primaryQuery.ifBlank {
                if (args.has("featureQuery") && !args.isNull("featureQuery")) args.optString("featureQuery") else ""
            }
            val entryPath = if (args.has("entryPath") && !args.isNull("entryPath")) args.optString("entryPath") else null
            val depth = if (args.has("depth") && !args.isNull("depth")) args.optInt("depth", 2) else 2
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

        "emergent_plan" -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("taskId").isNotBlank()) "update_task" else "set"
            }
            when (act) {
                "update_task" -> handleEmergentUpdateTask()
                "set" -> handleEmergentSetPlan()
                else -> AgentToolResult(false, JSONObject().put("error", "Action emergent_plan tidak dikenal: '$act'. Gunakan 'set' atau 'update_task'."))
            }
        }

        "emergent_set_plan" -> handleEmergentSetPlan()

        "emergent_update_task" -> handleEmergentUpdateTask()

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
            val reqArr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
                if (args.optString("path").isNotBlank()) put(args)
            }
            val maxReadBatch = 16
            val maxTotalBatchChars = 180_000
            val validItems = mutableListOf<JSONObject>()
            val skippedPaths = mutableListOf<String>()
            for (i in 0 until reqArr.length()) {
                val item = reqArr.optJSONObject(i) ?: continue
                val rawP = item.optString("path")
                if (rawP.isBlank()) continue
                if (validItems.size >= maxReadBatch) {
                    skippedPaths.add(WorkspaceEngine.normalizeWorkspacePath(rawP).ifBlank { rawP })
                } else {
                    validItems.add(item)
                }
            }
            val perItemCharCap = if (validItems.size <= 1) 72_000 else (maxTotalBatchChars / validItems.size.coerceAtLeast(1)).coerceIn(12_000, 48_000)
            val rawResults = coroutineScope {
                validItems.map { item ->
                    async(Dispatchers.IO) {
                        val rawP = item.optString("path")
                        val outlineOnly = item.optBoolean("outlineOnly", false)
                        val sym = item.optString("symbolName").trim()
                        when {
                            outlineOnly -> outlineFileUnified(
                                rawPath = rawP,
                                query = item.optString("query"),
                                ws = ws,
                                attachmentFiles = attachmentFiles,
                                githubProject = githubProject,
                                settings = settings,
                            )
                            sym.isNotBlank() -> readSymbolUnified(
                                rawPath = rawP,
                                symbolName = sym,
                                contextLines = if (item.has("contextLines") && !item.isNull("contextLines")) item.optInt("contextLines", 6) else 6,
                                ws = ws,
                                attachmentFiles = attachmentFiles,
                                githubProject = githubProject,
                                settings = settings,
                            )
                            else -> readLinesUnified(
                                rawPath = rawP,
                                startLine = if (item.has("startLine") && !item.isNull("startLine")) item.optInt("startLine") else null,
                                endLine = if (item.has("endLine") && !item.isNull("endLine")) item.optInt("endLine") else null,
                                ws = ws,
                                attachmentFiles = attachmentFiles,
                                githubProject = githubProject,
                                settings = settings,
                                maxChars = perItemCharCap,
                                maxDefaultLines = 1500,
                            )
                        }
                    }
                }.awaitAll()
            }
            if (validItems.size == 1 && rawResults.isNotEmpty() && !rawResults[0].first) {
                return pairRes(rawResults[0])
            }
            val outArr = JSONArray()
            val errorArr = JSONArray()
            var totalCharsRead = 0
            rawResults.forEachIndexed { idx, (ok, obj) ->
                val rawP = validItems[idx].optString("path")
                val normP = WorkspaceEngine.normalizeWorkspacePath(rawP).ifBlank { rawP }
                if (ok) {
                    val contentLen = obj.optString("content").length
                    if (totalCharsRead >= maxTotalBatchChars && outArr.length() > 0) {
                        skippedPaths.add(normP)
                    } else {
                        totalCharsRead += contentLen
                        outArr.put(obj)
                    }
                } else {
                    errorArr.put(JSONObject().put("path", normP).put("error", obj.optString("error", "Gagal membaca $normP")))
                }
            }
            val resp = JSONObject()
                .put("files", outArr)
                .put(
                    "summary",
                    when {
                        skippedPaths.isNotEmpty() -> "Dibaca ${outArr.length()} file (${skippedPaths.size} dilewati: batas batch)"
                        errorArr.length() > 0 && outArr.length() == 0 -> "Gagal membaca ${errorArr.length()} file"
                        else -> "Dibaca ${outArr.length()} file"
                    },
                )
            if (errorArr.length() > 0) resp.put("errors", errorArr)
            if (skippedPaths.isNotEmpty()) {
                resp.put("truncated", true)
                resp.put("skippedPaths", JSONArray(skippedPaths))
                resp.put("warning", "Maksimal $maxReadBatch file / ~180k kar. per pemanggilan `workspace_read_files`. Panggil lagi untuk ${skippedPaths.size} file tersisa: ${skippedPaths.joinToString(", ")}")
            }
            AgentToolResult(outArr.length() > 0 || validItems.isEmpty(), resp)
        }

        "workspace_init_project" -> {
            val rawTemplate = args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
            val template = WorkspaceEngine.normalizeTemplateId(rawTemplate)
            val projectTitle = args.optString("projectTitle").ifBlank { ws.plan?.title }
            val designArchetype = args.optString("designArchetype", "neutral").ifBlank { "neutral" }
            val htmlLang = com.adamstudio.workspace.domain.resolveHtmlLang(args.optString("lang", ""), latestUserPrompt)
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
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("template", template)
                        .put("error", "DAYTONA_API_KEY wajib diisi di Settings > Koneksi untuk menjalankan Mode Emergent E1 (Daytona Only).")
                        .put("summary", "DAYTONA_API_KEY belum diisi"),
                )
            }

            if (template != "static-html") {
                onStatus("Scaffolding $template ($designArchetype) via CLI & package manager di Daytona VM…")
                val cliOut = daytonaClient.initTemplateInSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    template = template,
                    projectTitle = projectTitle,
                    port = ws.selectedPort,
                    extraDependencies = extraDeps,
                    installDeps = installDeps,
                    overwrite = overwrite,
                    designArchetype = designArchetype,
                    htmlLang = htmlLang,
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
                        .put("designArchetype", designArchetype)
                        .put("installDeps", installDeps)
                        .put("overwrite", overwrite)
                        .put("vmSynced", true)
                        .put("files", JSONArray(syncedPaths))
                        .put("totalVmFiles", cliOut.totalFiles)
                        .put("summary", cliOut.message ?: "Scaffolded $template (${syncedPaths.size} file)")
                    if (!overwrite && alreadyInitialized) {
                        resp.put("alreadyInitialized", true)
                        resp.put("hint", "Workspace sudah berisi proyek; hanya file yang belum ada yang ditambahkan (gunakan overwrite=true untuk reset).")
                    }
                    return okRes(resp)
                }
                val errOutput = cliOut.output.orEmpty().ifBlank { cliOut.message.orEmpty() }
                val errMsg = cliOut.message ?: "Scaffolding CLI di Daytona gagal"
                val isPackageSpecFailure = extraDeps.isNotEmpty() && Regex(
                    """(E404|ETARGET|ERESOLVE|404 Not Found|No matching distribution|Could not find a version)""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(errOutput + "\n" + errMsg)
                val shortReason = errMsg.replace(Regex("""\s+"""), " ").trim().take(90)
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("mode", "daytona-cli")
                        .put("template", template)
                        .put(
                            "error",
                            if (isPackageSpecFailure) {
                                "Gagal memasang paket saat scaffolding: $errMsg"
                            } else {
                                "Scaffolding proyek di Daytona VM gagal: $errMsg"
                            },
                        )
                        .put("output", errOutput.takeLast(1800))
                        .put(
                            "summary",
                            if (isPackageSpecFailure) {
                                "Paket extraDependencies gagal dipasang: $shortReason"
                            } else {
                                "Scaffolding Daytona VM gagal: $shortReason"
                            },
                        ),
                )
            }

            // static-html: scaffold minimal files and sync directly to Daytona VM
            val baseWs = if (overwrite) {
                ws.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { sbId ->
                    daytonaClient.syncedFileHashes.remove(sbId)
                }
                ws.copy(
                    files = ws.files.filterKeys { k -> k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules" },
                    deletedPaths = emptyList(),
                    vmBacked = false,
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
                designArchetype = designArchetype,
                htmlLang = htmlLang,
            )
            val (syncedInitWs, initSyncWarn) = syncWorkspaceWriteThroughToVm(
                ws = nextWs,
                settings = settings,
                onStatus = onStatus,
                forceFull = overwrite || !baseWs.vmBacked,
            )
            if (initSyncWarn != null || !syncedInitWs.vmBacked) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("mode", "daytona-vm-sync")
                        .put("template", template)
                        .put("error", "Gagal menyinkronkan template static-html ke Daytona VM: ${initSyncWarn ?: "VM tidak aktif"}")
                        .put("summary", "Sinkronisasi static-html ke Daytona VM gagal"),
                )
            }
            onWorkspaceUpdate(syncedInitWs)
            checkpointStore?.saveCheckpoint("init-$template", syncedInitWs, autoCreated = true)
            val resp = JSONObject()
                .put("ok", true)
                .put("mode", "daytona-vm-sync")
                .put("template", template)
                .put("installDeps", false)
                .put("overwrite", overwrite)
                .put("vmSynced", true)
                .put("files", JSONArray(addedPaths))
                .put("summary", "Init $template di Daytona VM (${addedPaths.size} file)")
            if (!overwrite && alreadyInitialized) {
                resp.put("alreadyInitialized", true)
            }
            okRes(resp)
        }

        "workspace_write_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            val content = args.optString("content")
            if (p.isBlank()) return AgentToolResult(false, JSONObject().put("error", "Path file wajib diisi dan tidak boleh memakai segmen `..` atau `.git`."))
            val isManualConfigBeforeInit = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt") &&
                p in setOf("package.json", "vite.config.ts", "vite.config.js", "tsconfig.json", "tailwind.config.js", "postcss.config.js")
            val rawNextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
            val (nextWs, vmSyncWarn) = if (deferVmSync) {
                rawNextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(rawNextWs, settings, onStatus)
            }
            onWorkspaceUpdate(nextWs)
            val impacted = WorkspaceToolHelpers.findFileDependents(nextWs.files, listOf(p))[p].orEmpty()
            val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, listOf(p))
            val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(listOf(p), nextWs.files)
            val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content)
            val resp = JSONObject()
                .put("ok", true)
                .put("path", p)
                .put("bytes", content.length)
                .put("vmSynced", if (deferVmSync) false else nextWs.vmBacked)
                .put("syntaxCheckOk", inlineIssues.isEmpty())
                .put("summary", if (inlineIssues.isEmpty()) "Write $p" else "Write $p (${inlineIssues.size} catatan sintaks/keamanan)")
            if (deferVmSync) resp.put("vmSyncDeferred", true)
            if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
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
            val arr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
                if (args.optString("path").isNotBlank()) put(args)
            }
            if (arr.length() == 0) {
                return AgentToolResult(false, JSONObject().put("error", "Parameter 'files' tidak boleh kosong."))
            }
            val wasUninitialized = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt")
            var nextWs = ws
            val writtenPaths = mutableListOf<String>()
            val deletedPathsList = mutableListOf<String>()
            val touchedPaths = mutableListOf<String>()
            val skippedPaths = mutableListOf<String>()
            val inlineWarnings = mutableListOf<String>()
            val impactedBeforeDelete = linkedSetOf<String>()
            val detailsArr = JSONArray()
            val maxWriteBatch = 16
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                if (p.isBlank()) continue
                if (touchedPaths.size >= maxWriteBatch) {
                    skippedPaths.add(p)
                    continue
                }
                val isDelete = item.optBoolean("delete", false)
                if (isDelete) {
                    impactedBeforeDelete.addAll(WorkspaceToolHelpers.findFileDependents(nextWs.files, listOf(p))[p].orEmpty())
                    nextWs = WorkspaceEngine.removeWorkspaceFile(nextWs, p)
                    deletedPathsList.add(p)
                    touchedPaths.add(p)
                    detailsArr.put(
                        JSONObject()
                            .put("path", p)
                            .put("deleted", true),
                    )
                } else {
                    if (!item.has("content") || item.isNull("content")) {
                        return AgentToolResult(
                            false,
                            JSONObject()
                                .put("ok", false)
                                .put("error", "Parameter 'content' wajib diisi untuk menulis '$p' (atau setel delete=true jika ingin menghapus). Tidak ada file yang diubah.")
                                .put("summary", "content kosong/hilang pada $p"),
                        )
                    }
                    val content = item.optString("content")
                    nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                    writtenPaths.add(p)
                    touchedPaths.add(p)
                    inlineWarnings.addAll(WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content))
                    detailsArr.put(
                        JSONObject()
                            .put("path", p)
                            .put("bytes", content.length)
                            .put("lines", content.count { it == '\n' } + 1),
                    )
                }
            }
            if (touchedPaths.isEmpty()) {
                return AgentToolResult(false, JSONObject().put("error", "Tidak ada path file yang valid di 'files'."))
            }
            val (syncedBatchWs, vmSyncWarn) = if (deferVmSync) {
                nextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(nextWs, settings, onStatus)
            }
            nextWs = syncedBatchWs
            onWorkspaceUpdate(nextWs)
            val impactedMap = if (writtenPaths.isNotEmpty()) WorkspaceToolHelpers.findFileDependents(nextWs.files, writtenPaths) else emptyMap()
            val allImpacted = (impactedMap.values.flatten() + impactedBeforeDelete).filterNot { it in touchedPaths }.distinct()
            val callerRefs = if (writtenPaths.isNotEmpty()) WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, writtenPaths) else emptyList()
            val qaTargets = if (writtenPaths.isNotEmpty()) WorkspaceToolHelpers.deriveDiffAwareQaTargets(writtenPaths, nextWs.files) else emptyList()
            val batchDesc = when {
                writtenPaths.isNotEmpty() && deletedPathsList.isNotEmpty() ->
                    "Batch write ${writtenPaths.size} + delete ${deletedPathsList.size} file"
                deletedPathsList.isNotEmpty() ->
                    "Deleted ${deletedPathsList.size} file (${deletedPathsList.joinToString(", ").take(70)})"
                else ->
                    "Batch write ${writtenPaths.size} file (${writtenPaths.joinToString(", ").take(70)})"
            }
            val resp = JSONObject()
                .put("ok", true)
                .put("written", detailsArr)
                .put("count", touchedPaths.size)
                .put("vmSynced", if (deferVmSync) false else nextWs.vmBacked)
                .put("syntaxCheckOk", inlineWarnings.isEmpty())
                .put(
                    "summary",
                    if (skippedPaths.isEmpty()) batchDesc else "$batchDesc (${skippedPaths.size} dilewati >$maxWriteBatch)",
                )
            if (deletedPathsList.isNotEmpty()) resp.put("deletedPaths", JSONArray(deletedPathsList))
            if (deferVmSync) resp.put("vmSyncDeferred", true)
            if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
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
                resp.put("warning", "Hanya $maxWriteBatch file pertama yang diproses. WAJIB panggil `workspace_write_files` lagi untuk file tersisa: ${skippedPaths.joinToString(", ")}")
            }
            okRes(resp)
        }

        "workspace_patch_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            var existing = ws.files[p]?.content
            if (existing == null && settings.daytonaApiKey.isNotBlank() && !ws.daytonaSandboxId.isNullOrBlank()) {
                existing = daytonaClient.readFile(
                    sandboxId = ws.daytonaSandboxId,
                    filePath = p,
                    startLine = 1,
                    endLine = null,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).getOrNull()?.first
            }
            if (existing == null) {
                return AgentToolResult(false, JSONObject().put("error", "File $p tidak ditemukan di workspace maupun Daytona VM."))
            }
            val patchesArr = args.optJSONArray("patches")
            val res = if (patchesArr != null && patchesArr.length() > 0) {
                val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                    val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                    WorkspaceToolHelpers.PatchHunk(
                        startLine = if (h.has("startLine") && !h.isNull("startLine")) h.optInt("startLine") else null,
                        endLine = if (h.has("endLine") && !h.isNull("endLine")) h.optInt("endLine") else null,
                        search = if (h.has("search") && !h.isNull("search")) h.optString("search") else null,
                        replace = h.optString("replace"),
                    )
                }
                WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
            } else {
                WorkspaceToolHelpers.applyPatch(
                    original = existing,
                    startLine = if (args.has("startLine") && !args.isNull("startLine")) args.optInt("startLine") else null,
                    endLine = if (args.has("endLine") && !args.isNull("endLine")) args.optInt("endLine") else null,
                    search = if (args.has("search") && !args.isNull("search")) args.optString("search") else null,
                    replace = args.optString("replace"),
                )
            }
            res.fold(
                onSuccess = { nextContent ->
                    val rawNextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, nextContent)
                    val (nextWs, vmSyncWarn) = if (deferVmSync) {
                        rawNextWs to null
                    } else {
                        syncWorkspaceWriteThroughToVm(rawNextWs, settings, onStatus)
                    }
                    onWorkspaceUpdate(nextWs)
                    val impacted = WorkspaceToolHelpers.findFileDependents(nextWs.files, listOf(p))[p].orEmpty()
                    val callerRefs = WorkspaceToolHelpers.findDependentUsageLines(nextWs.files, listOf(p))
                    val qaTargets = WorkspaceToolHelpers.deriveDiffAwareQaTargets(listOf(p), nextWs.files)
                    val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, nextContent)
                    val hunkLabel = if (patchesArr != null && patchesArr.length() > 1) " (${patchesArr.length()} hunks)" else ""
                    val resp = JSONObject()
                        .put("ok", true)
                        .put("path", p)
                        .put("vmSynced", if (deferVmSync) false else nextWs.vmBacked)
                        .put("syntaxCheckOk", inlineIssues.isEmpty())
                        .put("summary", if (inlineIssues.isEmpty()) "Patched $p$hunkLabel" else "Patched $p$hunkLabel (${inlineIssues.size} catatan sintaks)")
                    if (deferVmSync) resp.put("vmSyncDeferred", true)
                    if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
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
            val arr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
                if (args.optString("path").isNotBlank()) put(args)
            }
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
                var existing = stagedEntries.lastOrNull { it.first == p }?.second ?: ws.files[p]?.content
                if (existing == null && settings.daytonaApiKey.isNotBlank() && !ws.daytonaSandboxId.isNullOrBlank()) {
                    existing = daytonaClient.readFile(
                        sandboxId = ws.daytonaSandboxId,
                        filePath = p,
                        startLine = 1,
                        endLine = null,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).getOrNull()?.first
                }
                if (existing == null) {
                    patchFailures.add("$p: file tidak ditemukan di workspace maupun Daytona VM")
                    continue
                }
                val patchesArr = item.optJSONArray("patches")
                val res = if (patchesArr != null && patchesArr.length() > 0) {
                    val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                        val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                        WorkspaceToolHelpers.PatchHunk(
                            startLine = if (h.has("startLine") && !h.isNull("startLine")) h.optInt("startLine") else null,
                            endLine = if (h.has("endLine") && !h.isNull("endLine")) h.optInt("endLine") else null,
                            search = if (h.has("search") && !h.isNull("search")) h.optString("search") else null,
                            replace = h.optString("replace"),
                        )
                    }
                    WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
                } else {
                    WorkspaceToolHelpers.applyPatch(
                        original = existing,
                        startLine = if (item.has("startLine") && !item.isNull("startLine")) item.optInt("startLine") else null,
                        endLine = if (item.has("endLine") && !item.isNull("endLine")) item.optInt("endLine") else null,
                        search = if (item.has("search") && !item.isNull("search")) item.optString("search") else null,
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

            val rawNextWs = WorkspaceEngine.mergeWorkspaceFiles(ws, stagedEntries)
            val (nextWs, vmSyncWarn) = if (deferVmSync) {
                rawNextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(rawNextWs, settings, onStatus)
            }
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
                .put("vmSynced", if (deferVmSync) false else nextWs.vmBacked)
                .put("syntaxCheckOk", inlineWarnings.isEmpty())
                .put(
                    "summary",
                    if (skippedPaths.isEmpty()) {
                        "Batch patch ${patchedPaths.size} file (${patchedPaths.joinToString(", ").take(70)})"
                    } else {
                        "Batch patch ${patchedPaths.size} file (${skippedPaths.size} dilewati >$maxPatchBatch)"
                    },
                )
            if (deferVmSync) resp.put("vmSyncDeferred", true)
            if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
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
            val rawNextWs = WorkspaceEngine.removeWorkspaceFile(ws, p)
            val (nextWs, vmSyncWarn) = if (deferVmSync) {
                rawNextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(rawNextWs, settings, onStatus)
            }
            onWorkspaceUpdate(nextWs)
            val resp = JSONObject()
                .put("ok", true)
                .put("path", p)
                .put("vmSynced", if (deferVmSync) false else nextWs.vmBacked)
                .put("summary", "Deleted $p")
            if (deferVmSync) resp.put("vmSyncDeferred", true)
            if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
            if (impactedBeforeDelete.isNotEmpty()) resp.put("impactedFiles", JSONArray(impactedBeforeDelete))
            okRes(resp)
        }

        "workspace_verify_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
            val rawSubdir = args.optString("subdir", "").trim()
            val customCmd = args.optString("command", "").trim()
            val forbidGradients = WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
            val allowMultiStopGradients = !forbidGradients &&
                WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)
            val allowGradients = !forbidGradients || allowMultiStopGradients
            if (checkType == "static") {
                val report = WorkspaceSelfReviewEngine.analyze(
                    ws = ws,
                    vmBuildPassed = vmBuildPassed,
                    allowGradients = allowGradients,
                    forbidGradients = forbidGradients,
                )
                return AgentToolResult(report.ok, report.toJson())
            }
            if (checkType in setOf("typecheck", "lint", "build", "test") || rawSubdir.isNotBlank() || customCmd.isNotBlank()) {
                var latestWs = ws
                val checkRes = runSandboxCheckProject(
                    args = args,
                    ws = ws,
                    settings = settings,
                    onWorkspaceUpdate = { next ->
                        latestWs = next
                        onWorkspaceUpdate(next)
                    },
                    onStatus = onStatus,
                )
                if (checkType == "all" && checkRes.json.has("exitCode")) {
                    val selfReview = WorkspaceSelfReviewEngine.analyze(
                        ws = latestWs,
                        vmBuildPassed = checkRes.ok,
                        allowGradients = allowGradients,
                        forbidGradients = forbidGradients,
                    )
                    checkRes.json.put("selfReview", selfReview.toJson())
                }
                return checkRes
            }
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "DAYTONA_API_KEY wajib diisi di Settings > Koneksi untuk verifikasi workspace di Daytona VM.")
                        .put("summary", "DAYTONA_API_KEY belum diisi"),
                )
            }
            var workingWs = ws
            val (staticOk, reportMap) = WorkspaceToolHelpers.verifyWorkspaceProject(
                files = workingWs.files,
                extraKnownPaths = workingWs.vmFileTree,
                allowGradients = allowGradients,
                forbidGradients = forbidGradients,
            )
            val reportJson = JSONObject(reportMap)
            val rawStaticIssues = mutableListOf<String>()
            reportJson.optJSONArray("issues")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { rawStaticIssues.add(it) }
            }
            val softVmImportOrPkgIssues = mutableListOf<String>()
            val hardStaticBlockers = mutableListOf<String>()
            rawStaticIssues.forEach { msg ->
                val isSoftImportMiss = msg.contains("yang tidak ada di workspace.", ignoreCase = true)
                if (isSoftImportMiss) {
                    softVmImportOrPkgIssues.add(msg)
                } else {
                    hardStaticBlockers.add(msg)
                }
            }
            var warningCount = reportJson.optJSONArray("warnings")?.length() ?: 0

            var buildCheckPassed = true
            var vmBuildRan = false
            var vmBuildOutput = ""
            var bundleReport = WorkspaceToolHelpers.ProductionBundleReport()
            val nodeRoots = WorkspaceEngine.detectAllNodeRootDirs(workingWs.files, workingWs.vmFileTree)
            val pythonRoots = WorkspaceEngine.detectAllPythonRootDirs(workingWs.files, workingWs.vmFileTree)
            val hasPkgOrReq = nodeRoots.isNotEmpty() || pythonRoots.isNotEmpty()
            if (hardStaticBlockers.isEmpty() && hasPkgOrReq) {
                vmBuildRan = true
                onStatus("Menjalankan verifikasi poliglot typecheck, lint & build di Daytona VM…")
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
                    val verifyCmd = buildPolyglotVmCheckCommand(
                        nodeRoots = nodeRoots,
                        pythonRoots = pythonRoots,
                        checkType = "all",
                        okMarker = "__ADAM_VERIFY_BUILD_OK__",
                    )
                    val exec = daytonaClient.execCommandResilient(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        command = verifyCmd,
                        cwd = "\$HOME/adam-app",
                        timeoutSec = 240,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    if (!workingWs.vmBacked || workingWs.daytonaSandboxId != sbId || workingWs.deletedPaths.isNotEmpty()) {
                        workingWs = workingWs.copy(daytonaSandboxId = sbId, vmBacked = true, deletedPaths = emptyList())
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
                        hardStaticBlockers.add("Daytona VM $label gagal (exit ${exec.exitCode}): ${vmBuildOutput.takeLast(500)}")
                    }
                }.onFailure { err ->
                    buildCheckPassed = false
                    hardStaticBlockers.add("Gagal menjalankan verifikasi build di Daytona VM: ${err.message ?: "error"}")
                }
            }

            val combinedIssues = mutableListOf<String>().apply { addAll(hardStaticBlockers) }
            if (softVmImportOrPkgIssues.isNotEmpty()) {
                if (vmBuildRan && buildCheckPassed) {
                    val warnArr = reportJson.optJSONArray("warnings") ?: JSONArray().also { reportJson.put("warnings", it) }
                    softVmImportOrPkgIssues.forEach { msg ->
                        warnArr.put("$msg (terverifikasi lolos compiler VM)")
                    }
                    warningCount = warnArr.length()
                } else {
                    combinedIssues.addAll(softVmImportOrPkgIssues)
                }
            }

            val finalOk = combinedIssues.isEmpty() && buildCheckPassed
            reportJson.put("ok", finalOk)
            reportJson.put("vmBuildRan", vmBuildRan)
            reportJson.put("issues", JSONArray(combinedIssues))
            reportJson.put("nodeRootsChecked", JSONArray(nodeRoots))
            reportJson.put("pythonRootsChecked", JSONArray(pythonRoots))
            if (vmBuildOutput.isNotBlank()) {
                reportJson.put("vmBuildOutput", vmBuildOutput)
            }

            val selfReview = WorkspaceSelfReviewEngine.analyze(
                ws = workingWs,
                vmBuildPassed = vmBuildRan && buildCheckPassed,
                allowGradients = allowGradients,
                forbidGradients = forbidGradients,
                precomputedStaticVerify = staticOk to reportMap,
            )
            val fullyVerified = finalOk && selfReview.ok
            val nextBuildError = if (finalOk) null else combinedIssues.firstOrNull()?.take(450)
            workingWs = workingWs.copy(lastBuildError = nextBuildError)
            workingWs.plan?.let { curPlan ->
                val updatedTasks = if (fullyVerified) {
                    curPlan.tasks.map { t -> if (t.status == "in_progress") t.copy(status = "completed") else t }
                } else {
                    curPlan.tasks
                }
                val nextStatus = when {
                    fullyVerified && updatedTasks.all { it.status == "completed" } -> "ready"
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
            reportJson.put("selfReview", selfReview.toJson())
            if (fullyVerified) {
                checkpointStore?.saveCheckpoint("verified-green", workingWs, autoCreated = true)
            }
            val warnSuffix = if (warningCount > 0) " ($warningCount catatan kualitas)" else ""
            val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
            val summary = if (finalOk) {
                if (vmBuildRan) {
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

        "web_research" -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("url").isNotBlank()) "fetch" else "search"
            }
            when (act) {
                "fetch" -> {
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
                "search" -> {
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
                else -> AgentToolResult(false, JSONObject().put("error", "Action web_research tidak dikenal: '$act'. Gunakan 'search' atau 'fetch'."))
            }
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

            else -> run {
                val forbidGradients = WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
                val allowMultiStopGradients = !forbidGradients &&
                    WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)
                executeDaytonaAgentTool(
                    name = name,
                    args = args,
                    ws = ws,
                    githubProject = githubProject,
                    settings = settings,
                    qaComparisonGroupOverride = qaComparisonGroupOverride,
                    checkpointStore = checkpointStore,
                    allowGradients = !forbidGradients,
                    allowMultiStopGradients = allowMultiStopGradients,
                    renderCacheDir = renderCacheDir,
                    onWorkspaceUpdate = onWorkspaceUpdate,
                    onScreenshotCaptured = onScreenshotCaptured,
                    onScreenshotCapturedWithMeta = onScreenshotCapturedWithMeta,
                    onMediaFileGenerated = onMediaFileGenerated,
                    onStatus = onStatus,
                )
            } ?: executeWave2HarnessTool(
                name = name,
                args = args,
                ws = ws,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
                latestUserPrompt = latestUserPrompt,
                preferredModel = preferredModel,
                checkpointStore = checkpointStore,
                vmBuildPassed = vmBuildPassed,
                deferVmSync = deferVmSync,
                isParallelWorker = isParallelWorker,
                builderMode = builderMode,
                offlineTtsFallback = offlineTtsFallback,
                onWorkspaceUpdate = onWorkspaceUpdate,
                onUsage = onUsage,
                onStatus = onStatus,
                onToolEvent = onToolEvent,
            ) ?: AgentToolResult(false, JSONObject().put("error", "Tool tidak dikenal: $name"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message?.take(220) ?: "Error eksekusi tool $name"
        AgentToolResult(false, JSONObject().put("error", msg).put("summary", "Error: ${msg.take(70)}"))
    }
}

internal suspend fun GeminiEngine.syncWorkspaceWriteThroughToVm(
    ws: VirtualWorkspace,
    settings: AppSettings,
    onStatus: (String) -> Unit = {},
    forceFull: Boolean = false,
): Pair<VirtualWorkspace, String?> {
    if (settings.daytonaApiKey.isBlank()) {
        return ws.copy(vmBacked = false) to "DAYTONA_API_KEY belum diisi di Settings"
    }
    if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
        return ws to null
    }
    var resolvedSbId: String? = ws.daytonaSandboxId
    return try {
        val sbId = daytonaClient.ensureSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).getOrThrow().also { resolvedSbId = it }

        val hasRunnableManifest = WorkspaceEngine.detectPrimaryNodeRootDir(ws.files) != null ||
            WorkspaceEngine.detectPrimaryPythonRootDir(ws.files) != null
        val filesToSync = when {
            ws.files.isEmpty() -> emptyList()
            hasRunnableManifest -> WorkspaceEngine.scaffoldRunnableProjectFiles(
                rawFiles = ws.files,
                projectTitle = ws.plan?.title,
                port = ws.selectedPort,
            )
            else -> ws.files.values.map { it.path to it.content }
        }
        val needFull = forceFull || !ws.vmBacked || ws.daytonaSandboxId != sbId
        if (ws.daytonaSandboxId.isNullOrBlank()) {
            onStatus("Menyambungkan sandbox Daytona ($sbId) & menyinkronkan file…")
        }
        daytonaClient.syncFiles(
            sandboxId = sbId,
            files = filesToSync,
            deletedPaths = ws.deletedPaths,
            allowEmpty = ws.deletedPaths.isNotEmpty(),
            projectId = ws.projectId.orEmpty(),
            forceFull = needFull,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        val syncedPathSet = filesToSync.map { WorkspaceEngine.normalizeWorkspacePath(it.first) }.filter { it.isNotBlank() }
        val delSet = ws.deletedPaths.map { WorkspaceEngine.normalizeWorkspacePath(it) }.toSet()
        val updatedTree = ((ws.vmFileTree - delSet) + syncedPathSet).distinct().sorted()
        ws.copy(
            daytonaSandboxId = sbId,
            vmBacked = true,
            deletedPaths = emptyList(),
            vmFileTree = updatedTree,
            vmTotalFiles = maxOf(updatedTree.size, ws.vmTotalFiles),
        ) to null
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        resolvedSbId?.takeIf { it.isNotBlank() }?.let { daytonaClient.syncedFileHashes.remove(it) }
        ws.copy(
            daytonaSandboxId = resolvedSbId ?: ws.daytonaSandboxId,
            vmBacked = false,
        ) to (t.message?.take(180) ?: "Gagal write-through sync ke Daytona VM")
    }
}

