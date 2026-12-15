package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

internal object GeminiSubAgentRunner {

    val VALID_ROLES = setOf(
        "code_explorer",
        "security_auditor",
        "architect_planner",
        "qa_reviewer",
        "worker_implementer",
    )

    val SUBAGENT_ALLOWED_TOOLS = setOf(
        "code_locate",
        "code_outline",
        "code_read_lines",
        "code_read_symbol",
        "code_trace_feature",
        "workspace_list_files",
        "workspace_search",
        "workspace_read_file",
        "workspace_read_files",
        "workspace_file_outline",
        "project_memory",
        "project_memory_read",
        "workspace_verify_project",
        "workspace_self_review",
        "github_list_files",
        "github_read_file",
        "github_search_code",
        "sandbox_read_logs",
        "web_research",
        "web_search_docs",
        "web_fetch_url",
    )

    val QA_VERIFY_TOOLS = setOf("workspace_verify_project", "sandbox_check_project")
    val WORKER_WRITE_TOOLS = setOf(
        "workspace_write_file",
        "workspace_write_files",
        "workspace_patch_file",
        "workspace_patch_files",
        "workspace_delete_file",
        "workspace_verify_project",
    )

    fun allowedToolsForRole(role: String, daytonaActive: Boolean = false): Set<String> = when (role.trim().lowercase()) {
        "qa_reviewer", "architect_planner" ->
            SUBAGENT_ALLOWED_TOOLS + if (daytonaActive) setOf("sandbox_check_project") else emptySet()
        "worker_implementer" ->
            SUBAGENT_ALLOWED_TOOLS + WORKER_WRITE_TOOLS + if (daytonaActive) {
                setOf("sandbox_check_project", "sandbox_run_command", "sandbox_install_packages")
            } else {
                emptySet()
            }
        else -> SUBAGENT_ALLOWED_TOOLS
    }

    fun buildSubAgentAllowedDeclarations(
        hasGitHubTools: Boolean,
        hasDaytonaLogs: Boolean,
    ): JSONArray = buildSubAgentAllowedDeclarationsForRole(
        role = "code_explorer",
        hasGitHubTools = hasGitHubTools,
        hasDaytonaLogs = hasDaytonaLogs,
        daytonaActive = hasDaytonaLogs,
    )

    fun buildSubAgentAllowedDeclarationsForRole(
        role: String,
        hasGitHubTools: Boolean,
        hasDaytonaLogs: Boolean,
        daytonaActive: Boolean = hasDaytonaLogs,
    ): JSONArray {
        val allowedSet = allowedToolsForRole(role, daytonaActive)
        val exposeGitHub = hasGitHubTools && !daytonaActive
        val allowedDecls = buildList {
            addAll(buildCodeIntelDeclarations())
            addAll(buildWorkspaceDeclarations())
            addAll(buildWebResearchDeclarations())
            if (exposeGitHub) addAll(buildGitHubDeclarations())
            if (hasDaytonaLogs || daytonaActive) addAll(buildDaytonaDeclarations())
        }.filter { decl ->
            decl.optString("name") in allowedSet
        }
        return JSONArray().apply {
            allowedDecls.forEach { put(it) }
        }
    }

    internal fun collectWriteTargetPaths(toolName: String, args: JSONObject): List<String> = when (toolName) {
        "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            if (p.isNotBlank()) listOf(p) else emptyList()
        }
        "workspace_write_files", "workspace_patch_files" -> {
            val arr = args.optJSONArray("files")
            val fromArr = if (arr != null) {
                buildList {
                    for (i in 0 until arr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                        if (p.isNotBlank()) add(p)
                    }
                }
            } else {
                emptyList()
            }
            if (fromArr.isNotEmpty()) {
                fromArr
            } else {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) listOf(p) else emptyList()
            }
        }
        else -> emptyList()
    }

    internal fun isPathWithinScope(rawPath: String, cleanScope: List<String>): Boolean {
        if (cleanScope.isEmpty()) return false
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (norm.isBlank() || norm.split('/').contains("..")) return false
        return cleanScope.any { scope ->
            val sc = scope.trimEnd('/')
            sc.isNotBlank() && (norm == sc || norm.startsWith("$sc/"))
        }
    }

    internal fun buildRoleSystemPrompt(role: String, cleanScope: List<String> = emptyList()): String {
        val isWorker = role == "worker_implementer"
        val isQaOrArch = role == "qa_reviewer" || role == "architect_planner"
        val roleDirective = when (role) {
            "code_explorer" ->
                "Kamu adalah Sub-Agent Specialist: CODE EXPLORER. Fokus memetakan arsitektur, entry point, definisi simbol (file:baris), serta alur data antar modul secara cepat dan presisi."
            "security_auditor" ->
                "Kamu adalah Sub-Agent Specialist: SECURITY AUDITOR. Audit ketat terhadap secret hardcoded, SSRF/URL injection, XSS/HTML injection, path traversal, autentikasi/otorisasi terlewati, dan validasi input."
            "architect_planner" ->
                "Kamu adalah Sub-Agent Specialist: ARCHITECT PLANNER. Evaluasi struktur modul, kontrak tipe/API, ketergantungan antar file, dan rancang daftar langkah refactoring/implementasi yang bersih."
            "worker_implementer" ->
                "Kamu adalah Sub-Agent Specialist: WORKER IMPLEMENTER. Implementasikan perubahan kode secara tuntas dan bersih HANYA di dalam `scopePaths` yang diberikan (${cleanScope.joinToString(", ")}), lalu verifikasi dengan `workspace_verify_project`."
            else ->
                "Kamu adalah Sub-Agent Specialist: QA REVIEWER. Periksa celah edge-case, konsistensi kontrak (`workspace_verify_project` dengan `checkType=\"static\"` maupun `\"all\"`), modul orphan, error/loading state UI, serta usulkan langkah uji E2E yang konkret."
        }
        val boundaryLines = if (isWorker) {
            listOf(
                "- Kamu hanya diizinkan menulis/mem-patch file di dalam `scopePaths`: ${cleanScope.joinToString(", ")}.",
                "- Dilarang memanggil `delegate_subagent` atau mengarang isi kode/baris yang belum dibaca.",
                "- Khusus modul UI/frontend: patuhi Design Contract, ciptakan UI/UX flagship modern kontemporer yang anti-template (bukan kartu polos generik) dengan warna solid bersih (DILARANG memakai warna gradasi/gradient kecuali diminta user), DILARANG memakai HTML bawaan/mentah browser untuk komponen UI apa pun—SEMUA komponen wajib menggunakan custom component ter-styling penuh (seperti custom popover/listbox) atau UI library modern (DIHARUSKAN memasang library terbaik APA SAJA tanpa whitelist/blacklist via `sandbox_install_packages` bila tersedia, seperti `motion`, `@radix-ui/*`, `recharts`, `sonner`, `cmdk`, `vaul`, dll.), tambahkan custom thin scrollbar + micro-interaction GPU-friendly (`transform`/`opacity`), responsif 360px–1440px tanpa overflow horizontal, serta 4 state UI (Loading, Empty, Error, Success) dengan code-splitting (`React.lazy` bila berat).",
                "- Selesaikan perubahan seefisien mungkin, verifikasi, lalu rangkum file yang diubah beserta hasil verifikasi.",
            )
        } else {
            val uiAuditLine = if (isQaOrArch) {
                listOf(
                    "- Untuk file UI/CSS, audit secara kritis apakah tampilan masih terasa generik/template atau kurang depth & micro-interaction, apakah ada komponen UI yang masih memakai HTML bawaan browser (semua komponen wajib custom component ter-styling penuh atau library UI), apakah ada warna gradasi/gradient yang tidak diminta user (wajib solid colors), apakah scrollbar OS default belum memakai custom thin scrollbar, animasi layout non-GPU, atau overflow horizontal, pastikan 4 state UI (Loading, Empty, Error, Success) tersedia, serta WAJIB rekomendasikan library UI/motion/chart/tabel terbaik apa pun tanpa batasan whitelist/blacklist (`motion`, `@radix-ui/*`, `recharts`, `sonner`, `cmdk`, `vaul`, `@tanstack/react-table`, dll.) jika masih terasa standar.",
                )
            } else {
                emptyList()
            }
            listOf(
                if (isQaOrArch) {
                    "- Kamu berjalan di konteks terisolasi READ-ONLY (boleh menjalankan `workspace_verify_project`, dilarang mengubah file atau memperbarui `project_memory`). Dilarang mengarang isi kode atau nomor baris yang belum dibaca."
                } else {
                    "- Kamu berjalan di konteks terisolasi READ-ONLY (hanya boleh `workspace_verify_project(checkType=\"static\")` dan `project_memory(action=\"read\")`, dilarang mengubah file). Dilarang mengarang isi kode atau nomor baris yang belum kamu baca."
                },
            ) + uiAuditLine + listOf(
                "- Gunakan tool inspeksi secara efisien (maksimal 2-5 putaran), lalu berikan laporan terstruktur ringkas dengan rujukan `path:Lstart-Lend`, temuan prioritas (Critical/Warning/Info), dan rekomendasi aksi konkret untuk agent utama.",
            )
        }
        return (listOf(roleDirective, "BATASAN KETAT SUB-AGENT:") + boundaryLines).joinToString("\n")
    }
}

internal suspend fun GeminiEngine.runIsolatedSubAgent(
    role: String,
    goal: String,
    scopePaths: List<String>,
    maxRounds: Int,
    preferredModel: String,
    workspace: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit = {},
    onToolEvent: (ToolTraceItem) -> Unit = {},
): AgentToolResult {
    val normRole = role.trim().lowercase()
    if (normRole !in GeminiSubAgentRunner.VALID_ROLES) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Role sub-agent '$role' tidak dikenal. Gunakan salah satu: ${GeminiSubAgentRunner.VALID_ROLES.sorted().joinToString(", ")}",
                )
                .put("summary", "Role sub-agent tidak valid"),
        )
    }

    val cleanGoal = goal.trim()
    if (cleanGoal.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Parameter 'goal' sub-agent wajib diisi.")
                .put("summary", "Goal sub-agent kosong"),
        )
    }

    val cleanScope = scopePaths
        .map { WorkspaceEngine.normalizeWorkspacePath(it) }
        .filter { it.isNotBlank() && !it.split('/').contains("..") }
        .distinct()
        .take(15)

    if (normRole == "worker_implementer" && cleanScope.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Sub-agent role 'worker_implementer' wajib menyertakan 'scopePaths' agar modifikasi file tetap terisolasi aman.")
                .put("summary", "scopePaths wajib untuk worker_implementer"),
        )
    }

    val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
    if (apiKeys.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Gemini API key diperlukan untuk menjalankan `delegate_subagent`.")
                .put("summary", "API key kosong"),
        )
    }

    var subWorkingWs = workspace.copy()
    val stagedFiles = linkedSetOf<String>()
    val isWorkerRole = normRole == "worker_implementer"
    val daytonaActive = settings.daytonaApiKey.isNotBlank()
    val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled && !daytonaActive
    val hasDaytonaLogs = daytonaActive && !subWorkingWs.daytonaSandboxId.isNullOrBlank()
    val allowedToolSet = GeminiSubAgentRunner.allowedToolsForRole(normRole, daytonaActive = daytonaActive)
    val declarations = GeminiSubAgentRunner.buildSubAgentAllowedDeclarationsForRole(
        role = normRole,
        hasGitHubTools = hasGitHubTools,
        hasDaytonaLogs = hasDaytonaLogs,
        daytonaActive = daytonaActive,
    )

    val boundedMaxRounds = maxRounds.coerceIn(2, 8)
    val workspaceInventory = (subWorkingWs.files.keys + subWorkingWs.vmFileTree)
        .distinct()
        .sorted()
        .take(80)
        .joinToString(", ")

    val subSystemPrompt = buildString {
        appendLine(GeminiSubAgentRunner.buildRoleSystemPrompt(normRole, cleanScope))
        if (workspaceInventory.isNotBlank()) {
            appendLine("\nFile Workspace (${subWorkingWs.files.size} tersimpan): $workspaceInventory")
        }
        subWorkingWs.plan?.let { p ->
            appendLine("\nPlan Aktif: ${p.title} (${p.status})")
            if (p.filesContract.isNotEmpty()) {
                appendLine("Files Contract: ${p.filesContract.joinToString(", ")}")
            }
            p.designContract?.takeIf { it.isNotBlank() }?.let { appendLine("Design Contract: ${it.take(500)}") }
            p.apiContract?.takeIf { it.isNotBlank() }?.let { appendLine("API Contract: ${it.take(500)}") }
        }
        val touchesUi = cleanScope.any { AgentSkillRouter.isFrontendScopePath(it) } ||
            !subWorkingWs.plan?.designContract.isNullOrBlank() ||
            AgentSkillDomain.UI_DESIGN in AgentSkillRouter.route(
                builderMode = BuilderMode.EMERGENT,
                latestUserPrompt = "$latestUserPrompt\n$cleanGoal",
                workspace = subWorkingWs,
                githubProject = githubProject,
            ).activeDomains
        if (touchesUi && normRole in setOf("worker_implementer", "qa_reviewer", "architect_planner")) {
            appendLine("\n${AgentSkillRouter.buildSubAgentUiGuidance()}")
        }
        if (githubProject != null) {
            appendLine("\nGitHub Terhubung: ${githubProject.owner}/${githubProject.repo} (${githubProject.branch})")
        }
    }.trim()

    val userTaskPrompt = buildString {
        appendLine("TUGAS DARI AGENT UTAMA:")
        appendLine(cleanGoal)
        if (cleanScope.isNotEmpty()) {
            appendLine("\nFokus Scope Path: ${cleanScope.joinToString(", ")}")
        }
    }.trim()

    val workingContents = JSONArray().put(
        JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userTaskPrompt))),
    )

    val citedFiles = linkedSetOf<String>()
    val toolFindings = mutableListOf<String>()
    val readCache = HashMap<String, JSONObject>()
    val subMutatingTools = if (isWorkerRole) {
        setOf(
            "workspace_write_file",
            "workspace_write_files",
            "workspace_patch_file",
            "workspace_patch_files",
            "workspace_delete_file",
        ) + if (daytonaActive) setOf("sandbox_run_command", "sandbox_install_packages") else emptySet()
    } else {
        emptySet()
    }
    val doomLoopTracker = AgentDoomLoopTracker(mutatingTools = subMutatingTools)
    val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>()
    val reportBuffer = StringBuilder()
    val roundDeltaBuffer = StringBuilder()
    var lastCleanRoundReport = ""
    val routingTask = if (normRole == "code_explorer") {
        ModelCatalog.HarnessModelTask.SUBAGENT_EXPLORATION
    } else {
        ModelCatalog.HarnessModelTask.SUBAGENT_REVIEW
    }
    var activeModel = ModelCatalog.resolveTieredModel(
        primaryModel = preferredModel.ifBlank { ModelCatalog.DEFAULT_MODEL_ID },
        task = routingTask,
        geminiBaseUrl = settings.geminiBaseUrl,
        enableTieredRouting = settings.enableTieredModelRouting,
        fastModelOverride = settings.tieredFastModel,
        reviewModelOverride = settings.tieredWorkerModel,
        fallbackModel = settings.fallbackModel,
    )
    var roundsUsed = 0
    var lastError: String? = null
    val userThinking = settings.thinkingLevel
    val desiredRoleThinking = when {
        userThinking == ThinkingLevel.OFF ||
            userThinking == ThinkingLevel.MINIMAL ||
            userThinking == ThinkingLevel.LOW -> userThinking
        normRole in setOf("worker_implementer", "architect_planner", "security_auditor", "qa_reviewer") ->
            userThinking
        settings.enableTieredModelRouting -> ThinkingLevel.MEDIUM
        else -> userThinking
    }

    val silentCallbacks = object : GeminiStreamCallbacks {
        override fun onDelta(text: String) {
            reportBuffer.append(text)
            roundDeltaBuffer.append(text)
        }
        override fun onThought(text: String) {}
        override fun onStatus(message: String) {
            onStatus("Sub-agent [$normRole]: $message")
        }
        override fun onToolEvent(event: ToolTraceItem) {}
        override fun onClarification(clarification: EmergentClarification) {}
        override fun onPlan(plan: EmergentPlan) {}
        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
        override fun onGrounding(grounding: GroundingMetadataInfo) {}
        override fun onUsage(usage: TokenUsage) {
            onUsage(usage)
        }
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) {
            lastError = message
        }
    }

    onStatus("Menjalankan sub-agent spesialis `$normRole` (model: $activeModel, maks $boundedMaxRounds putaran)…")

    val totalLoopLimit = boundedMaxRounds + 1 // +1 final synthesis turn without tools if needed
    for (round in 0 until totalLoopLimit) {
        if (!coroutineContext.isActive) throw CancellationException()
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            systemInstruction = subSystemPrompt,
            keepRecentToolRounds = 4,
            keepRecentCodeReadRounds = 6,
            maxContextTokensBudget = 120_000,
        )

        val allowToolsThisRound = round < boundedMaxRounds && declarations.length() > 0
        if (round == boundedMaxRounds && reportBuffer.isBlank()) {
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "text",
                                "Batas inspeksi tercapai. Jangan memanggil tool lagi—langsung rangkum temuan terverifikasi dan rekomendasi final secara terstruktur.",
                            ),
                        ),
                    ),
            )
        }

        roundsUsed += 1
        roundDeltaBuffer.clear()
        val effectiveThinking = ModelCatalog.resolveValidThinkingLevel(activeModel, desiredRoleThinking)
        val result = streamSingleRound(
            targetModel = activeModel,
            apiKeys = apiKeys,
            contents = workingContents,
            systemInstruction = subSystemPrompt,
            maxOutputTokens = minOf(settings.maxOutputTokens, 16384),
            includeThoughts = false,
            thinkingLevel = effectiveThinking,
            functionDeclarations = if (allowToolsThisRound) declarations else null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = settings.autoFallbackOnOverload,
            fallbackModel = settings.fallbackModel,
            geminiBaseUrl = settings.geminiBaseUrl,
            callbacks = silentCallbacks,
        )

        if (!result.ok) {
            lastError = result.errorMessage ?: "Sub-agent stream gagal"
            break
        }
        activeModel = result.usedModel

        if (result.functionCalls.isEmpty() || !allowToolsThisRound) {
            lastCleanRoundReport = roundDeltaBuffer.toString().trim()
            break
        }

        val modelTurnIdx = workingContents.length()
        workingContents.put(
            JSONObject()
                .put("role", "model")
                .put("parts", result.modelPartsJson),
        )

        val responseParts = JSONArray()
        var abortedByDoomLoop = false

        val batchPreps = result.functionCalls.map { fc ->
            coroutineContext.ensureActive()
            val actionBlockedReason: String? = when (fc.name) {
                "project_memory" -> {
                    val act = fc.args.optString("action").trim().lowercase()
                    if (act == "update" || fc.args.optString("note").isNotBlank()) {
                        "Sub-agent [$normRole] tidak diizinkan mengubah `project_memory` (action `update` diblokir; gunakan `read`)."
                    } else {
                        null
                    }
                }
                "workspace_verify_project" -> {
                    val ct = fc.args.optString("checkType", "all").trim().lowercase()
                    if (normRole in setOf("code_explorer", "security_auditor") && ct != "static") {
                        "Sub-agent [$normRole] hanya diizinkan menjalankan `workspace_verify_project(checkType=\"static\")`."
                    } else {
                        null
                    }
                }
                else -> null
            }
            val blockedByRole = fc.name !in allowedToolSet || actionBlockedReason != null
            val scopeError: String? = actionBlockedReason ?: if (!blockedByRole && isWorkerRole && fc.name in setOf(
                    "workspace_write_file",
                    "workspace_write_files",
                    "workspace_patch_file",
                    "workspace_patch_files",
                    "workspace_delete_file",
                )
            ) {
                val targetPaths = GeminiSubAgentRunner.collectWriteTargetPaths(fc.name, fc.args)
                val outside = targetPaths.firstOrNull { !GeminiSubAgentRunner.isPathWithinScope(it, cleanScope) }
                if (targetPaths.isEmpty()) {
                    "Sub-agent worker_implementer diblokir: tidak ada target path valid pada `${fc.name}`."
                } else if (outside != null) {
                    "Sub-agent worker_implementer diblokir: path '$outside' berada di luar scopePaths (${cleanScope.joinToString(", ")})."
                } else {
                    null
                }
            } else {
                null
            }
            val blocked = blockedByRole || scopeError != null
            val preDoom = if (blocked) null else doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
            val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
            val startedAt = System.currentTimeMillis()
            val trace = ToolTraceItem(
                id = "sub-$normRole-${StudioFormatUtils.generateId()}",
                name = "[$normRole] ${fc.name}",
                argsSummary = summarizeToolArgs(fc.name, fc.args),
                status = "running",
                startedAt = startedAt,
            )
            onToolEvent(trace)
            SubBatchPrep(fc, preDoom, cacheKey, scopeError, trace, startedAt)
        }

        val wsSnapshotForTurn = subWorkingWs
        val batchResults = if (isWorkerRole) {
            // Execute worker calls sequentially so writes mutate subWorkingWs deterministically
            batchPreps.map { prep ->
                executeSubAgentCall(
                    prep = prep,
                    normRole = normRole,
                    isWorkerRole = true,
                    cleanScope = cleanScope,
                    stagedFiles = stagedFiles,
                    readCache = readCache,
                    activeModel = activeModel,
                    currentSubWsProvider = { subWorkingWs },
                    updateSubWs = { next -> subWorkingWs = next },
                    githubProject = githubProject,
                    attachmentFiles = attachmentFiles,
                    settings = settings,
                    latestUserPrompt = latestUserPrompt,
                    onUsage = onUsage,
                    onStatus = onStatus,
                )
            }
        } else {
            coroutineScope {
                batchPreps.map { prep ->
                    async(Dispatchers.IO) {
                        executeSubAgentCall(
                            prep = prep,
                            normRole = normRole,
                            isWorkerRole = false,
                            cleanScope = cleanScope,
                            stagedFiles = stagedFiles,
                            readCache = readCache,
                            activeModel = activeModel,
                            currentSubWsProvider = { wsSnapshotForTurn },
                            updateSubWs = {},
                            githubProject = githubProject,
                            attachmentFiles = attachmentFiles,
                            settings = settings,
                            latestUserPrompt = latestUserPrompt,
                            onUsage = onUsage,
                            onStatus = onStatus,
                        )
                    }
                }.awaitAll()
            }
        }

        batchPreps.forEachIndexed { idx, prep ->
            val fc = prep.fc
            val preDoom = prep.preDoom
            val execOut = batchResults[idx]
            if (preDoom?.action == DoomLoopAction.ABORT) {
                abortedByDoomLoop = true
            } else if (preDoom?.action == DoomLoopAction.ALLOW) {
                val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOut.ok)
                if (postDoom.action == DoomLoopAction.ABORT) {
                    abortedByDoomLoop = true
                }
                if (execOut.ok) {
                    if (fc.name !in subMutatingTools) {
                        readCache[prep.cacheKey] = execOut.json
                    }
                    collectCitedPathsFromArgs(fc.args, citedFiles)
                    collectCitedPathsFromResult(execOut.json, citedFiles)
                    val sum = execOut.json.optString("summary").take(140)
                    if (sum.isNotBlank() && toolFindings.size < 14) {
                        toolFindings.add("${fc.name}: $sum")
                    }
                }
            }

            onToolEvent(
                prep.trace.copy(
                    status = if (execOut.ok) "done" else "error",
                    resultSummary = execOut.json.optString("summary")
                        .ifBlank { if (execOut.ok) "Selesai" else execOut.json.optString("error", "Diblokir/Gagal") }
                        .take(140),
                    durationMs = System.currentTimeMillis() - prep.startedAt,
                ),
            )

            responseParts.put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", fc.name)
                        .put("response", JSONObject().put("result", execOut.json)),
                ),
            )
        }

        val userTurnIdx = workingContents.length()
        workingContents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", responseParts),
        )
        toolTurnIndexPairs.add(modelTurnIdx to userTurnIdx)

        if (abortedByDoomLoop) break
    }

    val wsUpdated = isWorkerRole && (stagedFiles.isNotEmpty() || subWorkingWs != workspace)
    if (wsUpdated) {
        onWorkspaceUpdate(subWorkingWs)
    }

    val rawReportText = lastCleanRoundReport.ifBlank { reportBuffer.toString().trim() }
    val synthesizedFallback = if (rawReportText.isBlank() && (citedFiles.isNotEmpty() || toolFindings.isNotEmpty() || stagedFiles.isNotEmpty())) {
        buildString {
            appendLine("## Ringkasan Otomatis Sub-Agent [$normRole]")
            appendLine("Sub-agent mencapai batas $roundsUsed putaran sebelum menyusun narasi penuh. Berikut temuan terverifikasi dari tool:")
            if (stagedFiles.isNotEmpty()) {
                appendLine("\n### File Diubah (Scope-Protected)")
                stagedFiles.forEach { appendLine("- `$it`") }
            }
            if (citedFiles.isNotEmpty()) {
                appendLine("\n### File Dirujuk")
                citedFiles.take(15).forEach { appendLine("- `$it`") }
            }
            if (toolFindings.isNotEmpty()) {
                appendLine("\n### Jejak Inspeksi")
                toolFindings.takeLast(8).forEach { appendLine("- $it") }
            }
            if (!lastError.isNullOrBlank()) {
                appendLine("\nCatatan kendala: $lastError")
            }
        }.trim()
    } else {
        ""
    }
    val reportText = rawReportText.ifBlank { synthesizedFallback }
    val ok = reportText.isNotBlank() || (isWorkerRole && stagedFiles.isNotEmpty())
    val citedList = citedFiles.take(30)
    val stagedList = stagedFiles.toList()
    val respJson = JSONObject()
        .put("ok", ok)
        .put("role", normRole)
        .put("usedModel", activeModel)
        .put("roundsUsed", roundsUsed)
        .put("citedFiles", JSONArray(citedList))
        .put("stagedFiles", JSONArray(stagedList))
        .put("stagedFileCount", stagedList.size)
        .put("workspaceUpdated", wsUpdated)
        .put("report", reportText)
        .apply {
            if (!lastError.isNullOrBlank()) put("error", lastError)
            if (synthesizedFallback.isNotBlank()) put("fallbackSynthesized", true)
        }
        .put(
            "summary",
            if (ok) {
                if (stagedList.isNotEmpty()) {
                    "Sub-agent [$normRole] selesai ($roundsUsed putaran, ${stagedList.size} file ditulis)"
                } else {
                    "Sub-agent [$normRole] selesai ($roundsUsed putaran, ${citedList.size} file dirujuk)"
                }
            } else {
                lastError ?: "Sub-agent [$normRole] tidak menghasilkan laporan"
            },
        )
    return AgentToolResult(ok, respJson)
}

private data class SubBatchPrep(
    val fc: FunctionCallItem,
    val preDoom: DoomLoopDecision?,
    val cacheKey: String,
    val scopeError: String?,
    val trace: ToolTraceItem,
    val startedAt: Long,
)

private suspend fun GeminiEngine.executeSubAgentCall(
    prep: SubBatchPrep,
    normRole: String,
    isWorkerRole: Boolean,
    cleanScope: List<String> = emptyList(),
    stagedFiles: MutableSet<String>,
    readCache: HashMap<String, JSONObject>,
    activeModel: String,
    currentSubWsProvider: () -> VirtualWorkspace,
    updateSubWs: (VirtualWorkspace) -> Unit,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    val fc = prep.fc
    val preDoom = prep.preDoom
    return when {
        prep.scopeError != null -> {
            AgentToolResult(false, JSONObject().put("ok", false).put("error", prep.scopeError))
        }
        preDoom == null -> {
            AgentToolResult(
                false,
                JSONObject().put("ok", false).put("error", "Sub-agent bersifat read-only: tool '${fc.name}' diblokir."),
            )
        }
        preDoom.action == DoomLoopAction.ABORT || preDoom.action == DoomLoopAction.FORCE_PIVOT -> {
            AgentToolResult(false, JSONObject().put("ok", false).put("error", preDoom.reason))
        }
        readCache.containsKey(prep.cacheKey) -> {
            AgentToolResult(true, readCache[prep.cacheKey]!!)
        }
        else -> {
            val wsBefore = currentSubWsProvider()
            val revertedOutOfScopePaths = linkedSetOf<String>()
            val inScopePulledPaths = linkedSetOf<String>()
            val shouldDeferWorkerVmSync = isWorkerRole && fc.name in setOf(
                "workspace_write_file",
                "workspace_write_files",
                "workspace_patch_file",
                "workspace_patch_files",
                "workspace_delete_file",
            )
            val res = executeAgentTool(
                name = fc.name,
                args = fc.args,
                workspace = wsBefore,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
                latestUserPrompt = latestUserPrompt,
                isResumeTurn = false,
                explicitResetRequested = false,
                preferredModel = activeModel,
                checkpointStore = null,
                deferVmSync = shouldDeferWorkerVmSync,
                onUsage = onUsage,
                onWorkspaceUpdate = { nextWs ->
                    if (isWorkerRole) {
                        if (fc.name == "sandbox_run_command" && cleanScope.isNotEmpty()) {
                            val filteredFiles = LinkedHashMap(nextWs.files)
                            val allKeys = (wsBefore.files.keys + nextWs.files.keys).distinct()
                            for (p in allKeys) {
                                val prevFile = wsBefore.files[p]
                                val curFile = nextWs.files[p]
                                if (prevFile?.content != curFile?.content) {
                                    if (GeminiSubAgentRunner.isPathWithinScope(p, cleanScope)) {
                                        if (curFile != null) inScopePulledPaths.add(p)
                                    } else {
                                        revertedOutOfScopePaths.add(p)
                                        if (prevFile != null) {
                                            filteredFiles[p] = prevFile
                                        } else {
                                            filteredFiles.remove(p)
                                        }
                                    }
                                }
                            }
                            updateSubWs(nextWs.copy(files = filteredFiles))
                        } else {
                            updateSubWs(nextWs)
                        }
                    }
                },
                onClarification = { /* Sub-agent never emits clarifications */ },
                onPlan = { /* Sub-agent never mutates plan */ },
                onStatus = { msg -> onStatus("Sub-agent [$normRole]: $msg") },
            )
            if (isWorkerRole && res.ok) {
                when (fc.name) {
                    "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                        val p = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                        if (p.isNotBlank()) {
                            stagedFiles.add(p)
                            readCache.clear()
                        }
                    }
                    "workspace_write_files", "workspace_patch_files" -> {
                        val paths = GeminiSubAgentRunner.collectWriteTargetPaths(fc.name, fc.args)
                        if (paths.isNotEmpty()) {
                            stagedFiles.addAll(paths)
                            readCache.clear()
                        }
                    }
                    "sandbox_install_packages" -> {
                        val m = WorkspaceEngine.normalizeWorkspacePath(res.json.optString("manifestPath"))
                        if (m.isNotBlank()) stagedFiles.add(m)
                        readCache.clear()
                    }
                    "sandbox_run_command" -> {
                        if (inScopePulledPaths.isNotEmpty()) {
                            stagedFiles.addAll(inScopePulledPaths)
                        }
                        if (revertedOutOfScopePaths.isNotEmpty()) {
                            res.json.put(
                                "scopeNotice",
                                "File di luar scopePaths dibatalkan dari workspace lokal: ${revertedOutOfScopePaths.joinToString(", ")}",
                            )
                        }
                        if (res.json.optInt("syncedFromVm", 0) > 0) readCache.clear()
                    }
                }
            }
            res
        }
    }
}

private fun collectCitedPathsFromArgs(args: JSONObject, out: MutableSet<String>) {
    val single = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
    if (single.isNotBlank()) out.add(single)
    val filesArr = args.optJSONArray("files")
    if (filesArr != null) {
        for (i in 0 until filesArr.length()) {
            val p = WorkspaceEngine.normalizeWorkspacePath(filesArr.optJSONObject(i)?.optString("path").orEmpty())
            if (p.isNotBlank()) out.add(p)
        }
    }
}

private fun collectCitedPathsFromResult(res: JSONObject, out: MutableSet<String>) {
    val p = WorkspaceEngine.normalizeWorkspacePath(res.optString("path"))
    if (p.isNotBlank()) out.add(p)
    res.optJSONArray("files")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val itemPath = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (itemPath.isNotBlank()) out.add(itemPath)
        }
    }
    res.optJSONArray("fileHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
            if (f.isNotBlank()) out.add(f)
        }
    }
    res.optJSONArray("symbolHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (f.isNotBlank()) out.add(f)
        }
    }
    res.optJSONArray("lineHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (f.isNotBlank()) out.add(f)
        }
    }
}
