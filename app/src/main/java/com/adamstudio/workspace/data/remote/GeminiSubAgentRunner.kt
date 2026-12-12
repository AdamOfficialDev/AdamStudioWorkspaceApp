package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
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
        "project_memory_read",
        "workspace_self_review",
        "github_list_files",
        "github_read_file",
        "github_search_code",
        "sandbox_read_logs",
        "web_search_docs",
        "web_fetch_url",
    )

    fun buildSubAgentAllowedDeclarations(
        hasGitHubTools: Boolean,
        hasDaytonaLogs: Boolean,
    ): JSONArray {
        val allowedDecls = buildList {
            addAll(buildCodeIntelDeclarations())
            addAll(buildWorkspaceDeclarations())
            addAll(buildWebResearchDeclarations())
            if (hasGitHubTools) addAll(buildGitHubDeclarations())
            if (hasDaytonaLogs) addAll(buildDaytonaDeclarations())
        }.filter { decl ->
            decl.optString("name") in SUBAGENT_ALLOWED_TOOLS
        }
        return JSONArray().apply {
            allowedDecls.forEach { put(it) }
        }
    }

    internal fun buildRoleSystemPrompt(role: String): String {
        val roleDirective = when (role) {
            "code_explorer" ->
                "Kamu adalah Sub-Agent Specialist: CODE EXPLORER. Fokus memetakan arsitektur, entry point, definisi simbol (file:baris), serta alur data antar modul secara cepat dan presisi."
            "security_auditor" ->
                "Kamu adalah Sub-Agent Specialist: SECURITY AUDITOR. Audit ketat terhadap secret hardcoded, SSRF/URL injection, XSS/HTML injection, path traversal, autentikasi/otorisasi terlewati, dan validasi input."
            "architect_planner" ->
                "Kamu adalah Sub-Agent Specialist: ARCHITECT PLANNER. Evaluasi struktur modul, kontrak tipe/API, ketergantungan antar file, dan rancang daftar langkah refactoring/implementasi yang bersih."
            else ->
                "Kamu adalah Sub-Agent Specialist: QA REVIEWER. Periksa celah edge-case, konsistensi kontrak (workspace_self_review), modul orphan, error/loading state UI, serta usulkan langkah uji E2E yang konkret."
        }
        return listOf(
            roleDirective,
            "BATASAN KETAT SUB-AGENT:",
            "- Kamu berjalan di konteks terisolasi READ-ONLY. Dilarang mengubah file, dilarang mengarang isi kode atau nomor baris yang belum kamu baca.",
            "- Gunakan tool inspeksi secara efisien (maksimal 2-5 putaran), lalu berikan laporan terstruktur ringkas dengan rujukan `path:Lstart-Lend`, temuan prioritas (Critical/Warning/Info), dan rekomendasi aksi konkret untuk agent utama.",
        ).joinToString("\n")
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

    val isolatedWs = workspace.copy()
    val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
    val hasDaytonaLogs = settings.daytonaApiKey.isNotBlank() && !isolatedWs.daytonaSandboxId.isNullOrBlank()
    val declarations = GeminiSubAgentRunner.buildSubAgentAllowedDeclarations(
        hasGitHubTools = hasGitHubTools,
        hasDaytonaLogs = hasDaytonaLogs,
    )

    val boundedMaxRounds = maxRounds.coerceIn(2, 8)
    val cleanScope = scopePaths
        .map { WorkspaceEngine.normalizeWorkspacePath(it) }
        .filter { it.isNotBlank() && !it.split('/').contains("..") }
        .distinct()
        .take(15)

    val workspaceInventory = (isolatedWs.files.keys + isolatedWs.vmFileTree)
        .distinct()
        .sorted()
        .take(80)
        .joinToString(", ")

    val subSystemPrompt = buildString {
        appendLine(GeminiSubAgentRunner.buildRoleSystemPrompt(normRole))
        if (workspaceInventory.isNotBlank()) {
            appendLine("\nFile Workspace (${isolatedWs.files.size} tersimpan): $workspaceInventory")
        }
        isolatedWs.plan?.let { p ->
            appendLine("\nPlan Aktif: ${p.title} (${p.status})")
            if (p.filesContract.isNotEmpty()) {
                appendLine("Files Contract: ${p.filesContract.joinToString(", ")}")
            }
            p.apiContract?.takeIf { it.isNotBlank() }?.let { appendLine("API Contract: ${it.take(500)}") }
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
    val doomLoopTracker = AgentDoomLoopTracker(mutatingTools = emptySet())
    val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>()
    val reportBuffer = StringBuilder()
    val roundDeltaBuffer = StringBuilder()
    var lastCleanRoundReport = ""
    var activeModel = preferredModel.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
    var roundsUsed = 0
    var lastError: String? = null
    val desiredRoleThinking = when (normRole) {
        "security_auditor", "architect_planner" -> ThinkingLevel.MEDIUM
        else -> ThinkingLevel.LOW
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

    onStatus("Menjalankan sub-agent spesialis `$normRole` (maks $boundedMaxRounds putaran)…")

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
            maxOutputTokens = minOf(settings.maxOutputTokens, 8192),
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
            val blocked = fc.name !in GeminiSubAgentRunner.SUBAGENT_ALLOWED_TOOLS
            if (!blocked) collectCitedPathsFromArgs(fc.args, citedFiles)
            val preDoom = if (blocked) null else doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
            val cacheKey = "${fc.name}::${fc.args}"
            Triple(fc, preDoom, cacheKey)
        }

        val batchResults = coroutineScope {
            batchPreps.map { (fc, preDoom, cacheKey) ->
                async(Dispatchers.IO) {
                    when {
                        preDoom == null -> {
                            AgentToolResult(
                                false,
                                JSONObject().put("ok", false).put("error", "Sub-agent bersifat read-only: tool '${fc.name}' diblokir."),
                            )
                        }
                        preDoom.action == DoomLoopAction.ABORT || preDoom.action == DoomLoopAction.FORCE_PIVOT -> {
                            AgentToolResult(false, JSONObject().put("ok", false).put("error", preDoom.reason))
                        }
                        readCache.containsKey(cacheKey) -> {
                            AgentToolResult(true, readCache[cacheKey]!!)
                        }
                        else -> {
                            executeAgentTool(
                                name = fc.name,
                                args = fc.args,
                                workspace = isolatedWs,
                                githubProject = githubProject,
                                attachmentFiles = attachmentFiles,
                                settings = settings,
                                latestUserPrompt = latestUserPrompt,
                                isResumeTurn = false,
                                explicitResetRequested = false,
                                preferredModel = activeModel,
                                checkpointStore = null,
                                onUsage = onUsage,
                                onWorkspaceUpdate = { /* Sub-agent is strictly isolated read-only */ },
                                onClarification = { /* Sub-agent never emits clarifications */ },
                                onPlan = { /* Sub-agent never mutates plan */ },
                                onStatus = { msg -> onStatus("Sub-agent [$normRole]: $msg") },
                            )
                        }
                    }
                }
            }.awaitAll()
        }

        batchPreps.forEachIndexed { idx, (fc, preDoom, cacheKey) ->
            val execOut = batchResults[idx]
            if (preDoom?.action == DoomLoopAction.ABORT) {
                abortedByDoomLoop = true
            } else if (preDoom?.action == DoomLoopAction.ALLOW) {
                val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOut.ok)
                if (postDoom.action == DoomLoopAction.ABORT) {
                    abortedByDoomLoop = true
                }
                if (execOut.ok) {
                    readCache[cacheKey] = execOut.json
                    collectCitedPathsFromResult(execOut.json, citedFiles)
                    val sum = execOut.json.optString("summary").take(140)
                    if (sum.isNotBlank() && toolFindings.size < 14) {
                        toolFindings.add("${fc.name}: $sum")
                    }
                }
            }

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

    val rawReportText = lastCleanRoundReport.ifBlank { reportBuffer.toString().trim() }
    val synthesizedFallback = if (rawReportText.isBlank() && (citedFiles.isNotEmpty() || toolFindings.isNotEmpty())) {
        buildString {
            appendLine("## Ringkasan Otomatis Sub-Agent [$normRole]")
            appendLine("Sub-agent mencapai batas $roundsUsed putaran sebelum menyusun narasi penuh. Berikut temuan terverifikasi dari tool inspeksi:")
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
    val ok = reportText.isNotBlank()
    val citedList = citedFiles.take(30)
    val respJson = JSONObject()
        .put("ok", ok)
        .put("role", normRole)
        .put("roundsUsed", roundsUsed)
        .put("citedFiles", JSONArray(citedList))
        .put("report", reportText)
        .apply {
            if (!lastError.isNullOrBlank()) put("error", lastError)
            if (synthesizedFallback.isNotBlank()) put("fallbackSynthesized", true)
        }
        .put(
            "summary",
            if (ok) {
                "Sub-agent [$normRole] selesai ($roundsUsed putaran, ${citedList.size} file dirujuk)"
            } else {
                lastError ?: "Sub-agent [$normRole] tidak menghasilkan laporan"
            },
        )
    return AgentToolResult(ok, respJson)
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
