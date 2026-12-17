package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

interface GeminiStreamCallbacks {
    fun onDelta(text: String)
    fun onThought(text: String)
    fun onStatus(message: String)
    fun onToolEvent(event: ToolTraceItem)
    fun onClarification(clarification: EmergentClarification)
    fun onPlan(plan: EmergentPlan)
    fun onWorkspaceChanged(workspace: VirtualWorkspace)
    fun onGrounding(grounding: GroundingMetadataInfo)
    fun onUsage(usage: TokenUsage)
    fun onGeneratedImage(
        mimeType: String,
        base64Data: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoute: String? = null,
        qaTarget: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ) {}
    fun onGeneratedMediaFile(
        mimeType: String,
        filePath: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ): String? = null
    fun onIncomplete(reason: String, retryable: Boolean) {}
    fun onRoundStarted(roundIndex: Int) {}
    fun onRoundCommitted(
        roundIndex: Int,
        roundText: String,
        isIntermediate: Boolean,
        reason: String? = null,
    ) {}
    fun onRunJournalUpdated(journal: PersistedAgentRunJournal) {}
    fun onFinish(usedModel: String, finishReason: String?)
    fun onError(message: String, retryable: Boolean)
}

class GeminiEngine(
    internal val keyPoolManager: KeyPoolCooldownManager,
    internal val gitHubClient: GitHubClient,
    internal val daytonaClient: DaytonaClient,
    internal val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
    internal val quickClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
) {

    internal val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    internal val mediaJson = "application/json; charset=utf-8".toMediaType()

    suspend fun runChatStream(
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
        steeringMessageDrain: (() -> List<String>)? = null,
        initialRunJournal: PersistedAgentRunJournal? = null,
        remotionRenderCacheDir: java.io.File? = null,
        offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    ) = withContext(Dispatchers.IO) {
        if (settings.demoMode) {
            runDemoSseStream(
                model = model,
                messages = messages,
                settings = settings,
                builderMode = builderMode,
                workspaceInitial = workspaceInitial,
                callbacks = callbacks,
            )
            return@withContext
        }

        val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
        if (apiKeys.isEmpty()) {
            callbacks.onError("Gemini API Key belum diisi. Tambahkan di Settings atau aktifkan Demo Mode.", false)
            return@withContext
        }

        val isReanimate = builderMode == BuilderMode.REANIMATE
        val isEmergent = builderMode.usesEmergentHarness
        val daytonaActive = !settings.daytonaApiKey.isBlank()
        if (isEmergent && !daytonaActive) {
            callbacks.onError(
                if (isReanimate) {
                    "Mode Reanimate (Remotion Studio) menggunakan Emergent VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu."
                } else {
                    "Mode Emergent E1 berjalan eksklusif di Daytona Cloud VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu."
                },
                false,
            )
            return@withContext
        }
        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
        val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
        val attachmentFiles = collectTextAttachmentsMap(messages)
        val hasLargeAttachment = attachmentFiles.values.any { text ->
            text.length > 3500 || text.count { it == '\n' } > 80
        }
        val hasWorkspaceContext = currentWorkspace != null && (
            currentWorkspace.files.isNotEmpty() ||
                currentWorkspace.vmFileTree.isNotEmpty() ||
                !currentWorkspace.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelToolsInitial = isEmergent || hasGitHubTools || hasWorkspaceContext || hasLargeAttachment

        val latestUserMsg = messages.lastOrNull { it.role == "user" }
        val latestUserPrompt = latestUserMsg?.content.orEmpty()
        val hasVisualTarget = latestUserMsg?.visualTarget != null
        val hasImageReference = latestUserMsg?.attachments?.any {
            it.kind == "image" || it.mimeType.startsWith("image/", ignoreCase = true)
        } == true
        val isResumeTurn = !continueFrom.isNullOrBlank() || isContinuationUserText(latestUserPrompt)
        val explicitResetRequested = isExplicitPlanResetText(latestUserPrompt)

        val checkpointStore = WorkspaceCheckpointStore().apply {
            currentWorkspace?.let { ws ->
                hydrateFrom(ws.persistedCheckpoints)
                ensureBaseline(ws)
            }
        }
        fun syncCheckpointsToWorkspace(ws: VirtualWorkspace?): VirtualWorkspace? {
            if (ws == null) return null
            val persisted = checkpointStore.toPersistedList()
            return if (ws.persistedCheckpoints != persisted) {
                ws.copy(persistedCheckpoints = persisted)
            } else {
                ws
            }
        }

        // Emergent.sh VM-First pre-turn setup:
        // 1) If GitHub repo is connected & local workspace is empty -> auto-clone directly inside Daytona VM before Round 0.
        // 2) If building from scratch (non-pure-question) & VM sandbox isn't attached yet -> auto-provision sandbox upfront.
        // 3) If local workspace has unsynced files -> sync them to VM upfront so VM & IDE start 100% aligned.
        val isPureQuestionOnlyTurn = !hasVisualTarget &&
            Regex("""^(apa\s+itu|jelaskan|bagaimana\s+cara|kenapa|mengapa|what\s+is|how\s+does|explain|audit\s+saja|review\s+saja)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim()) &&
            !Regex("""\b(buat|buatkan|ubah|edit|perbaiki|fix|bangun|tambah|refactor|clone|klon)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim())

        var preTurnVmSetupFailureReason: String? = null
        if (isEmergent && daytonaActive && currentWorkspace != null) {
            val wsNow = currentWorkspace
            if (githubProject != null && wsNow.files.isEmpty()) {
                val traceId = StudioFormatUtils.generateId()
                val startedAt = System.currentTimeMillis()
                callbacks.onStatus("Menyiapkan VM & meng-clone ${githubProject.owner}/${githubProject.repo}…")
                callbacks.onToolEvent(
                    ToolTraceItem(
                        id = traceId,
                        name = "sandbox_clone_github",
                        argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                        status = "running",
                        startedAt = startedAt,
                    ),
                )
                val cloneOut = daytonaClient.cloneGitHubIntoSandbox(
                    sandboxId = wsNow.daytonaSandboxId,
                    projectId = wsNow.projectId.orEmpty(),
                    owner = githubProject.owner,
                    repo = githubProject.repo,
                    branch = githubProject.branch,
                    githubToken = settings.githubToken,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                val duration = System.currentTimeMillis() - startedAt
                if (cloneOut.ok) {
                    val baseWs = wsNow.copy(
                        daytonaSandboxId = cloneOut.sandboxId,
                        vmBacked = true,
                        vmTotalFiles = cloneOut.totalFiles,
                    )
                    val clonedWs = WorkspaceEngine.mergeWorkspaceFiles(
                        workspace = baseWs,
                        entries = cloneOut.files,
                        clearDeletedPaths = true,
                        replaceProjectFiles = true,
                    ).copy(vmFileTree = cloneOut.allPaths)
                    checkpointStore.saveCheckpoint("github-clone", clonedWs, autoCreated = true)
                    val syncedCloned = syncCheckpointsToWorkspace(clonedWs) ?: clonedWs
                    currentWorkspace = syncedCloned
                    callbacks.onWorkspaceChanged(syncedCloned)
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = traceId,
                            name = "sandbox_clone_github",
                            argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                            status = "done",
                            resultSummary = "VM Clone ${cloneOut.files.size}/${cloneOut.totalFiles} file",
                            durationMs = duration,
                        ),
                    )
                } else {
                    val failMsg = (cloneOut.message ?: "Clone VM gagal").take(180)
                    preTurnVmSetupFailureReason = "Clone repo GitHub ke Daytona VM gagal ($failMsg)"
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = traceId,
                            name = "sandbox_clone_github",
                            argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                            status = "error",
                            resultSummary = failMsg.take(140),
                            durationMs = duration,
                        ),
                    )
                }
            } else if (!isPureQuestionOnlyTurn || wsNow.files.isNotEmpty() || wsNow.deletedPaths.isNotEmpty()) {
                if (wsNow.daytonaSandboxId.isNullOrBlank()) {
                    callbacks.onStatus("Menyiapkan Daytona VM (daytona-large)…")
                    daytonaClient.ensureSandbox(
                        sandboxId = null,
                        projectId = wsNow.projectId.orEmpty(),
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { sbId ->
                        var provisionedWs = wsNow.copy(daytonaSandboxId = sbId)
                        if (provisionedWs.files.isNotEmpty() || provisionedWs.deletedPaths.isNotEmpty()) {
                            val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                                ws = provisionedWs.copy(vmBacked = false),
                                settings = settings,
                                onStatus = { callbacks.onStatus(it) },
                                forceFull = true,
                            )
                            if (!vmWarn.isNullOrBlank()) {
                                preTurnVmSetupFailureReason = "Sinkronisasi awal file ke VM gagal ($vmWarn)"
                                callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                            }
                            provisionedWs = syncedWs
                        }
                        val syncedCp = syncCheckpointsToWorkspace(provisionedWs) ?: provisionedWs
                        currentWorkspace = syncedCp
                        callbacks.onWorkspaceChanged(syncedCp)
                    }.onFailure { err ->
                        val failDetail = err.message?.take(160) ?: "error"
                        preTurnVmSetupFailureReason = "Gagal menyiapkan Daytona VM pra-putaran ($failDetail)"
                        callbacks.onStatus("Gagal menyiapkan Daytona VM: ${failDetail.take(120)}")
                    }
                } else if (!wsNow.vmBacked && (wsNow.files.isNotEmpty() || wsNow.deletedPaths.isNotEmpty())) {
                    val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                        ws = wsNow,
                        settings = settings,
                        onStatus = { callbacks.onStatus(it) },
                        forceFull = true,
                    )
                    if (!vmWarn.isNullOrBlank()) {
                        preTurnVmSetupFailureReason = "Sinkronisasi awal file ke VM gagal ($vmWarn)"
                        callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                    }
                    val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
                    currentWorkspace = syncedCp
                    callbacks.onWorkspaceChanged(syncedCp)
                }
            }
        }

        val skillRouting = AgentSkillRouter.route(
            builderMode = builderMode,
            latestUserPrompt = latestUserPrompt,
            workspace = currentWorkspace,
            githubProject = githubProject,
            hasVisualTarget = hasVisualTarget,
            hasImageReference = hasImageReference,
        )

        val wsAfterSetup = currentWorkspace
        val hasWorkspaceAfterSetup = wsAfterSetup != null && (
            wsAfterSetup.files.isNotEmpty() ||
                wsAfterSetup.vmFileTree.isNotEmpty() ||
                !wsAfterSetup.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelTools = isEmergent || hasGitHubTools || hasWorkspaceAfterSetup || hasLargeAttachment
        val (isRepoAlreadyClonedInVm, _) = resolveEmergentToolExposure(
            isEmergent = isEmergent,
            daytonaActive = daytonaActive,
            hasGitHubProject = githubProject != null,
            hasGitHubTools = hasGitHubTools,
            workspace = currentWorkspace,
        )

        val isPureBackendTask = AgentSkillDomain.BACKEND_SECURITY in skillRouting.activeDomains &&
            AgentSkillDomain.UI_DESIGN !in skillRouting.activeDomains &&
            !hasVisualTarget && !hasImageReference
        val includeUiPrompts = !isPureBackendTask && (
            !isEmergent ||
                AgentSkillDomain.UI_DESIGN in skillRouting.activeDomains ||
                AgentSkillDomain.FRONTEND_MODULAR in skillRouting.activeDomains ||
                hasVisualTarget ||
                hasImageReference
            )
        val daytonaHint = GeminiSystemPrompts.buildDaytonaHint(
            isEmergent = isEmergent,
            includeUiFeatures = includeUiPrompts,
            isReanimate = isReanimate,
        )
        val codeIntelHint = GeminiSystemPrompts.buildCodeIntelHint(hasCodeIntelTools)
        val preTurnVmFailureHint = GeminiSystemPrompts.buildPreTurnVmSetupFailureHint(preTurnVmSetupFailureReason)
        fun computeActiveDeclarations(extraPromptHint: String = ""): JSONArray =
            GeminiSystemPrompts.computeActiveDeclarations(
                wsNow = currentWorkspace,
                isEmergent = isEmergent,
                daytonaActive = daytonaActive,
                githubProject = githubProject,
                hasGitHubTools = hasGitHubTools,
                hasLargeAttachment = hasLargeAttachment,
                isPureBackendTask = isPureBackendTask,
                latestUserPrompt = latestUserPrompt,
                extraPromptHint = extraPromptHint,
                isReanimate = isReanimate,
            )
        val initialDeclarations = computeActiveDeclarations()

        val activePlanHint = if (isEmergent) {
            buildActivePlanSystemSection(
                plan = currentWorkspace?.plan,
                workspace = currentWorkspace,
                isResumeTurn = isResumeTurn,
            )
        } else {
            ""
        }

        val preFlightHints = if (hasCodeIntelTools && latestUserPrompt.isNotBlank() && !isResumeTurn) {
            buildPreFlightCodeHints(
                prompt = latestUserPrompt,
                workspace = currentWorkspace,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
            )
        } else {
            ""
        }

        val projectMemorySection = ProjectMemoryEngine.buildMemorySystemSection(currentWorkspace, githubProject)

        val emergentGithubCloneHint = GeminiSystemPrompts.buildEmergentGithubCloneHint(
            isEmergent = isEmergent,
            daytonaActive = daytonaActive,
            githubProject = githubProject,
            currentWorkspace = currentWorkspace,
            isRepoAlreadyClonedInVm = isRepoAlreadyClonedInVm,
        )

        val primaryModeSkills = GeminiSystemPrompts.buildModePrimarySkills(
            isEmergent = isEmergent,
            isReanimate = isReanimate,
            includeUiPrompts = includeUiPrompts,
            isPureQuestionOnlyTurn = isPureQuestionOnlyTurn,
        )
        val sysPrompt = (
            primaryModeSkills + listOfNotNull(
                skillRouting.systemSection.ifBlank { null },
                projectMemorySection.ifBlank { null },
                activePlanHint.ifBlank { null },
                codeIntelHint.ifBlank { null },
                daytonaHint.ifBlank { null },
                emergentGithubCloneHint.ifBlank { null },
                preTurnVmFailureHint.ifBlank { null },
                sessionSystemInstruction?.takeIf { it.isNotBlank() } ?: settings.systemInstruction.takeIf { it.isNotBlank() },
                gitHubClient.buildProjectSystemSection(githubProject).ifBlank { null },
                preFlightHints.ifBlank { null },
            )
            ).joinToString("\n\n")

        val workingContents = buildGeminiContents(messages, continueFrom)
        val declarationsEnabled = initialDeclarations.length() > 0

        val mutatingTools = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
            "generate_web_asset", "generate_remotion_audio",
            "sandbox_clone_github", "sandbox_install_packages",
        )
        val deferrableVmSyncTools = setOf(
            "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files",
            "workspace_delete_file", "generate_web_asset", "generate_remotion_audio",
            "project_memory", "project_memory_update",
        )
        val readCache = HashMap<String, JSONObject>()
        val doomLoopTracker = AgentDoomLoopTracker(mutatingTools)
        val scratchpad = AgentWorkingScratchpad()
        val forbidGradients = com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
        val allowMultiStopGradients = !forbidGradients &&
            com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)
        val verificationTracker = BehavioralVerificationTracker(
            allowGradients = !forbidGradients,
            allowMultiStopGradients = allowMultiStopGradients,
            isReanimateMode = isReanimate,
        )
        var clarificationEmitted = false
        var verifyGateRetries = 0
        var lastVerifyFailureHint: String? = null
        val activeModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false
        var hitDoomLoopAbort: String? = null
        var qaPairSeq = 0
        var qaCheckSeq = 0
        val runTag = (System.currentTimeMillis() % 100_000L).toString()
        val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>() // (modelTurnIdx, userToolRespTurnIdx)
        val seenSteeringHints = StringBuilder()
        if (initialRunJournal != null) {
            scratchpad.hydrateFromJournal(initialRunJournal)
            verificationTracker.hydrateFromJournal(initialRunJournal)
            lastVerifyFailureHint = initialRunJournal.lastVerifyFailureHint
            initialRunJournal.steeringDirectives.forEach { dir ->
                if (seenSteeringHints.isNotEmpty()) seenSteeringHints.append('\n')
                seenSteeringHints.append(dir)
            }
        }
        fun emitRunJournal(roundIdx: Int) {
            callbacks.onRunJournalUpdated(
                verificationTracker.buildJournalSnapshot(
                    lastCompletedRound = roundIdx,
                    verifyGateRetries = verifyGateRetries,
                    lastVerifyFailureHint = lastVerifyFailureHint,
                    scratchpad = scratchpad,
                ),
            )
        }
        val usageLock = Any()
        var committedUsage: TokenUsage? = null
        var activeRoundUsage: TokenUsage? = null
        fun recordFinalizedSubUsage(u: TokenUsage) {
            val combined = synchronized(usageLock) {
                committedUsage = addTokenUsage(committedUsage, u)
                addTokenUsage(committedUsage, activeRoundUsage)
            }
            if (combined != null) callbacks.onUsage(combined)
        }
        fun drainAndInjectSteering(appendModelParts: JSONArray? = null): Boolean {
            val drainedSteering = steeringMessageDrain?.invoke().orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (drainedSteering.isEmpty()) return false
            drainedSteering.forEach { dir ->
                scratchpad.addSteeringDirective(dir)
                if (seenSteeringHints.isNotEmpty()) seenSteeringHints.append('\n')
                seenSteeringHints.append(dir)
            }
            callbacks.onStatus("Menerapkan ${drainedSteering.size} arahan Live Steering dari user…")
            val steeringText = buildString {
                appendLine("[LIVE USER STEERING — PRIORITAS TINGGI]")
                appendLine("User mengirimkan arahan tambahan saat kamu sedang berjalan. Wajib prioritaskan penyesuaian ini di langkah berikutnya:")
                drainedSteering.forEachIndexed { idx, dir ->
                    appendLine("${idx + 1}. $dir")
                }
            }.trim()
            if (appendModelParts != null) {
                val safeModelParts = if (appendModelParts.length() > 0) {
                    appendModelParts
                } else {
                    JSONArray().put(JSONObject().put("text", "Menyiapkan ringkasan akhir."))
                }
                workingContents.put(
                    JSONObject()
                        .put("role", "model")
                        .put("parts", safeModelParts),
                )
            }
            val lastIdx = workingContents.length() - 1
            val lastTurn = if (lastIdx >= 0) workingContents.optJSONObject(lastIdx) else null
            if (lastTurn != null && lastTurn.optString("role") == "user") {
                val parts = lastTurn.optJSONArray("parts") ?: JSONArray().also { lastTurn.put("parts", it) }
                parts.put(JSONObject().put("text", steeringText))
            } else {
                workingContents.put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", steeringText))),
                )
            }
            return true
        }

        for (round in 0 until maxRounds) {
            if (!coroutineContext.isActive) throw CancellationException()

            drainAndInjectSteering()

            val cpList = checkpointStore.listCheckpoints()
            val cpSummary = if (cpList.size > 1) {
                val hasGreen = checkpointStore.hasVerifiedGreenCheckpoint()
                val latest = cpList.last()
                "${cpList.size} snapshot (terakhir: ${latest.id} '${latest.label}'${if (hasGreen) ", tersedia rollback 'last_verified_green'" else ""})"
            } else {
                null
            }
            val scratchpadBlock = scratchpad.renderCompactBlock(cpSummary)

            val roundTools = if (clarificationEmitted || !declarationsEnabled) {
                null
            } else {
                computeActiveDeclarations(seenSteeringHints.toString()).takeIf { it.length() > 0 }
            }
            val roundToolsSchemaChars = roundTools?.toString()?.length ?: 0

            compactOlderToolTurnsInPlace(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                keepRecentToolRounds = 4,
                keepRecentInlineDataRounds = 3,
                keepRecentCodeReadRounds = 8,
                systemInstruction = sysPrompt,
                toolsSchemaChars = roundToolsSchemaChars,
                maxContextTokensBudget = 240_000,
            )
            val roundContents = injectEphemeralScratchpadIntoContents(workingContents, scratchpadBlock)

            val userCapThinking = settings.thinkingLevel
            val roundThinking = if (userCapThinking == ThinkingLevel.OFF) {
                ThinkingLevel.OFF
            } else {
                ModelCatalog.resolveValidThinkingLevel(activeModel, userCapThinking)
            }

            callbacks.onRoundStarted(round)
            val roundTextBuf = StringBuilder()
            val roundCallbacks = object : GeminiStreamCallbacks by callbacks {
                override fun onDelta(text: String) {
                    roundTextBuf.append(text)
                    callbacks.onDelta(text)
                }

                override fun onUsage(usage: TokenUsage) {
                    val combined = synchronized(usageLock) {
                        activeRoundUsage = usage
                        addTokenUsage(committedUsage, activeRoundUsage)
                    }
                    if (combined != null) callbacks.onUsage(combined)
                }
            }

            val result = streamSingleRound(
                targetModel = activeModel,
                apiKeys = apiKeys,
                contents = roundContents,
                systemInstruction = sysPrompt,
                maxOutputTokens = settings.maxOutputTokens,
                includeThoughts = settings.includeThoughts,
                thinkingLevel = roundThinking,
                functionDeclarations = roundTools,
                enableGoogleSearch = settings.enableGoogleSearch && roundTools == null,
                enableUrlContext = settings.enableUrlContext && roundTools == null,
                autoFallback = false,
                fallbackModel = "",
                geminiBaseUrl = settings.geminiBaseUrl,
                allowToolStrippingOn400 = !isEmergent,
                callbacks = roundCallbacks,
            )

            synchronized(usageLock) {
                if (activeRoundUsage != null) {
                    committedUsage = addTokenUsage(committedUsage, activeRoundUsage)
                    activeRoundUsage = null
                }
            }

            if (!result.ok) {
                emitRunJournal(round)
                if (roundTextBuf.isNotEmpty()) {
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = result.errorMessage ?: "error",
                    )
                }
                callbacks.onError(result.errorMessage ?: "Stream Gemini gagal.", result.retryable)
                return@withContext
            }

            finalFinishReason = result.finishReason

            if (result.functionCalls.isEmpty()) {
                val maxVerifyGateRetries = if (daytonaActive) 3 else 2
                val missingReqs = verificationTracker.missingGateRequirements(daytonaActive, currentWorkspace)
                val shouldEnforceVerifyGate = isEmergent &&
                    !clarificationEmitted &&
                    missingReqs.isNotEmpty() &&
                    !finalFinishReason.equals("MAX_TOKENS", ignoreCase = true) &&
                    verifyGateRetries < maxVerifyGateRetries &&
                    round < maxRounds - 1
                if (shouldEnforceVerifyGate) {
                    verifyGateRetries += 1
                    callbacks.onStatus("Gerbang verifikasi otomatis aktif — memeriksa build & QA sebelum selesai ($verifyGateRetries/$maxVerifyGateRetries)…")
                    val modelTurnParts = if (result.modelPartsJson.length() > 0) {
                        result.modelPartsJson
                    } else {
                        JSONArray().put(JSONObject().put("text", "Menyiapkan ringkasan akhir."))
                    }
                    workingContents.put(
                        JSONObject()
                            .put("role", "model")
                            .put("parts", modelTurnParts),
                    )
                    val lastErrHint = currentWorkspace?.lastBuildError?.takeIf { it.isNotBlank() }
                        ?.let { " Error build terakhir: $it." }
                        ?: lastVerifyFailureHint?.let { " Kegagalan verifikasi terakhir: $it." }
                        ?: ""
                    val gateInstruction = buildString {
                        append("[HARNESS VERIFICATION GATE — PERCOBAAN $verifyGateRetries/$maxVerifyGateRetries] ")
                        append("Kamu baru saja mengubah kode workspace tetapi belum memenuhi syarat verifikasi akhir:")
                        missingReqs.forEachIndexed { idx, req ->
                            append(" (${idx + 1}) $req;")
                        }
                        if (lastErrHint.isNotBlank()) append(lastErrHint)
                        append(" DILARANG mengakhiri respons sebelum verifikasi (`workspace_verify_project`")
                        if (daytonaActive) {
                            if (isReanimate) {
                                append(" serta `sandbox_render_remotion` untuk memastikan render komposisi Remotion berhasil")
                            } else {
                                append(" serta check test/E2E/visual QA terkait")
                            }
                        }
                        append(") mengembalikan hasil lolos.")
                    }
                    workingContents.put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", gateInstruction))),
                    )
                    val emittedVisibleText = (0 until result.modelPartsJson.length()).any { idx ->
                        val p = result.modelPartsJson.optJSONObject(idx)
                        p != null && !p.optBoolean("thought", false) && p.optString("text").isNotEmpty()
                    }
                    if (emittedVisibleText) {
                        callbacks.onDelta("\n\n")
                    }
                    emitRunJournal(round)
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = "verify_gate:$verifyGateRetries",
                    )
                    continue
                }
                if (!clarificationEmitted && round < maxRounds - 1 && drainAndInjectSteering(appendModelParts = result.modelPartsJson)) {
                    val emittedVisibleText = (0 until result.modelPartsJson.length()).any { idx ->
                        val p = result.modelPartsJson.optJSONObject(idx)
                        p != null && !p.optBoolean("thought", false) && p.optString("text").isNotEmpty()
                    }
                    if (emittedVisibleText) {
                        callbacks.onDelta("\n\n")
                    }
                    emitRunJournal(round)
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = "live_steering",
                    )
                    continue
                }
                emitRunJournal(round)
                callbacks.onRoundCommitted(
                    roundIndex = round,
                    roundText = roundTextBuf.toString(),
                    isIntermediate = false,
                    reason = null,
                )
                break
            }

            // Append model turn containing functionCall parts
            val modelTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "model")
                    .put("parts", result.modelPartsJson),
            )

            val responseParts = JSONArray()
            var pendingVmSync = false
            var pendingSyncWarning: String? = null

            suspend fun flushPendingVmSyncIfNeeded(): String? {
                if (!pendingVmSync || !isEmergent || !daytonaActive) return null
                val wsNow = currentWorkspace ?: return null
                pendingVmSync = false
                callbacks.onStatus("Menyinkronkan perubahan ke Daytona VM…")
                val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                    ws = wsNow,
                    settings = settings,
                    onStatus = { callbacks.onStatus(it) },
                )
                val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
                currentWorkspace = syncedCp
                callbacks.onWorkspaceChanged(syncedCp)
                if (!vmWarn.isNullOrBlank()) {
                    callbacks.onStatus("Peringatan sync VM tertunda: $vmWarn")
                    pendingSyncWarning = vmWarn
                }
                return vmWarn
            }

            fun buildResultJsonWithPendingSyncWarn(raw: JSONObject, isCachedInstance: Boolean): JSONObject {
                val warn = pendingSyncWarning ?: return raw
                pendingSyncWarning = null
                val target = if (isCachedInstance) JSONObject(raw.toString()) else raw
                if (!target.has("vmSyncWarning")) {
                    target.put("vmSyncWarning", warn)
                }
                return target
            }

            fun appendSkippedClarificationCalls(calls: List<FunctionCallItem>) {
                for (fc in calls) {
                    val skippedJson = JSONObject()
                        .put("ok", false)
                        .put("skipped", true)
                        .put("summary", "Dilewati karena klarifikasi sudah dikirim")
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = StudioFormatUtils.generateId(),
                            name = fc.name,
                            argsSummary = summarizeToolArgs(fc.name, fc.args),
                            status = "done",
                            resultSummary = "Dilewati setelah klarifikasi",
                            durationMs = 0L,
                        ),
                    )
                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fc.name)
                                .put("response", JSONObject().put("result", skippedJson)),
                        ),
                    )
                }
            }

            // Partition functionCalls into contiguous segments:
            // - READ_PARALLEL: >=2 contiguous parallelizable read-only / inspection calls
            // - WORKER_PARALLEL: >=2 contiguous worker_implementer calls with mutually disjoint scopePaths
            // - SEQUENTIAL: everything else (ordered state transitions)
            val segments = mutableListOf<Pair<SegmentKind, List<FunctionCallItem>>>()
            for (fc in result.functionCalls) {
                val isWorkerDelegate = fc.name == "delegate_subagent" &&
                    fc.args.optString("role").equals("worker_implementer", ignoreCase = true)
                val isParallelRead = isParallelizableReadOnlyToolCall(fc.name, fc.args) && !isWorkerDelegate
                val lastSeg = segments.lastOrNull()
                when {
                    isParallelRead && lastSeg != null && lastSeg.first == SegmentKind.READ_PARALLEL -> {
                        segments[segments.lastIndex] = SegmentKind.READ_PARALLEL to (lastSeg.second + fc)
                    }
                    isParallelRead -> {
                        segments.add(SegmentKind.READ_PARALLEL to listOf(fc))
                    }
                    isWorkerDelegate && lastSeg != null && lastSeg.first == SegmentKind.WORKER_PARALLEL -> {
                        val candidateScope = extractWorkerScopePaths(fc.args)
                        val overlapsExisting = lastSeg.second.any { prevFc ->
                            workerScopesOverlap(extractWorkerScopePaths(prevFc.args), candidateScope)
                        }
                        if (!overlapsExisting) {
                            segments[segments.lastIndex] = SegmentKind.WORKER_PARALLEL to (lastSeg.second + fc)
                        } else {
                            segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                        }
                    }
                    isWorkerDelegate -> {
                        segments.add(SegmentKind.WORKER_PARALLEL to listOf(fc))
                    }
                    else -> {
                        segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                    }
                }
            }

            for ((segKind, segCalls) in segments) {
                coroutineContext.ensureActive()
                if (clarificationEmitted) {
                    appendSkippedClarificationCalls(segCalls)
                    continue
                }
                if (segKind == SegmentKind.READ_PARALLEL && segCalls.size >= 2) {
                    if (segCalls.any { requiresFreshVmBeforeExecution(it.name, it.args) }) {
                        flushPendingVmSyncIfNeeded()
                    }
                    val wsSnapshot = currentWorkspace
                    val prepItems = segCalls.map { fc ->
                        val toolId = StudioFormatUtils.generateId()
                        val startedAt = System.currentTimeMillis()
                        val initialTrace = ToolTraceItem(
                            id = toolId,
                            name = fc.name,
                            argsSummary = summarizeToolArgs(fc.name, fc.args),
                            status = "running",
                            startedAt = startedAt,
                        )
                        callbacks.onToolEvent(initialTrace)
                        val priorAbort = hitDoomLoopAbort
                        val preDoom = if (priorAbort != null) {
                            DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                        } else {
                            doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                        }
                        val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                        val cachedJson = if (preDoom.action == DoomLoopAction.ALLOW && isCacheableReadOnlyTool(fc.name, fc.args)) {
                            readCache[cacheKey]
                        } else {
                            null
                        }
                        QuadPrep(fc, initialTrace, startedAt, preDoom, cacheKey, cachedJson)
                    }

                    val batchOutputs: List<AgentToolResult> = coroutineScope {
                        prepItems.map { item ->
                            async(Dispatchers.IO) {
                                when (item.preDoom.action) {
                                    DoomLoopAction.ABORT -> {
                                        AgentToolResult(
                                            false,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("doomLoopAborted", true)
                                                .put("error", item.preDoom.reason)
                                                .put("summary", "Doom-loop dihentikan"),
                                        )
                                    }
                                    DoomLoopAction.FORCE_PIVOT -> {
                                        callbacks.onStatus("Mencegah pengulangan identik pada `${item.fc.name}`…")
                                        AgentToolResult(
                                            false,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("doomLoopBlocked", true)
                                                .put("error", item.preDoom.reason)
                                                .put("summary", "Wajib ubah pendekatan"),
                                        )
                                    }
                                    DoomLoopAction.ALLOW -> {
                                        if (item.cachedJson != null) {
                                            AgentToolResult(true, item.cachedJson)
                                        } else {
                                            executeAgentTool(
                                                name = item.fc.name,
                                                args = item.fc.args,
                                                workspace = wsSnapshot,
                                                githubProject = githubProject,
                                                attachmentFiles = attachmentFiles,
                                                settings = settings,
                                                latestUserPrompt = latestUserPrompt,
                                                isResumeTurn = isResumeTurn,
                                                explicitResetRequested = explicitResetRequested,
                                                qaComparisonGroupOverride = null,
                                                preferredModel = activeModel,
                                                checkpointStore = checkpointStore,
                                                vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                                builderMode = builderMode,
                                                onUsage = ::recordFinalizedSubUsage,
                                                onWorkspaceUpdate = { /* Read-only batch never mutates workspace */ },
                                                onClarification = {},
                                                onPlan = {},
                                                onStatus = { msg -> callbacks.onStatus(msg) },
                                                onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                            )
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    coroutineContext.ensureActive()

                    prepItems.forEachIndexed { idx, item ->
                        val fc = item.fc
                        val execOutput = batchOutputs[idx]
                        if (item.preDoom.action == DoomLoopAction.ABORT && hitDoomLoopAbort == null) {
                            hitDoomLoopAbort = item.preDoom.reason
                        } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                            val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                            if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                            } else if (postDoom.action == DoomLoopAction.ABORT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                hitDoomLoopAbort = postDoom.reason
                            }
                        }

                        if (isCacheableReadOnlyTool(fc.name, fc.args) && execOutput.ok) {
                            readCache[item.cacheKey] = execOutput.json
                        }
                        scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, currentWorkspace)
                        verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, mutatingTools)
                        emitRunJournal(round)

                        val duration = System.currentTimeMillis() - item.startedAt
                        val summaryText = execOutput.json.optString("summary")
                            .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                        callbacks.onToolEvent(
                            item.trace.copy(
                                status = if (execOutput.ok) "done" else "error",
                                resultSummary = summaryText.take(140),
                                durationMs = duration,
                            ),
                        )

                        val resultForModel = buildResultJsonWithPendingSyncWarn(
                            raw = execOutput.json,
                            isCachedInstance = item.cachedJson != null,
                        )
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", fc.name)
                                    .put("response", JSONObject().put("result", resultForModel)),
                            ),
                        )
                    }
                    continue
                }

                if (segKind == SegmentKind.WORKER_PARALLEL && segCalls.size >= 2) {
                    flushPendingVmSyncIfNeeded()
                    val wsSnapshot = currentWorkspace
                    val prepItems = segCalls.map { fc ->
                        val toolId = StudioFormatUtils.generateId()
                        val startedAt = System.currentTimeMillis()
                        val initialTrace = ToolTraceItem(
                            id = toolId,
                            name = fc.name,
                            argsSummary = summarizeToolArgs(fc.name, fc.args),
                            status = "running",
                            startedAt = startedAt,
                        )
                        callbacks.onToolEvent(initialTrace)
                        val priorAbort = hitDoomLoopAbort
                        val preDoom = if (priorAbort != null) {
                            DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                        } else {
                            doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                        }
                        val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                        QuadPrep(fc, initialTrace, startedAt, preDoom, cacheKey, null)
                    }

                    val workerWsOutputs = arrayOfNulls<VirtualWorkspace>(prepItems.size)
                    val batchOutputs: List<AgentToolResult> = coroutineScope {
                        prepItems.mapIndexed { idx, item ->
                            async(Dispatchers.IO) {
                                when (item.preDoom.action) {
                                    DoomLoopAction.ABORT -> AgentToolResult(
                                        false,
                                        JSONObject()
                                            .put("ok", false)
                                            .put("doomLoopAborted", true)
                                            .put("error", item.preDoom.reason)
                                            .put("summary", "Doom-loop dihentikan"),
                                    )
                                    DoomLoopAction.FORCE_PIVOT -> {
                                        callbacks.onStatus("Mencegah pengulangan identik pada `${item.fc.name}`…")
                                        AgentToolResult(
                                            false,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("doomLoopBlocked", true)
                                                .put("error", item.preDoom.reason)
                                                .put("summary", "Wajib ubah pendekatan"),
                                        )
                                    }
                                    DoomLoopAction.ALLOW -> executeAgentTool(
                                        name = item.fc.name,
                                        args = item.fc.args,
                                        workspace = wsSnapshot,
                                        githubProject = githubProject,
                                        attachmentFiles = attachmentFiles,
                                        settings = settings,
                                        latestUserPrompt = latestUserPrompt,
                                        isResumeTurn = isResumeTurn,
                                        explicitResetRequested = explicitResetRequested,
                                        qaComparisonGroupOverride = null,
                                        preferredModel = activeModel,
                                        checkpointStore = checkpointStore,
                                        vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                        isParallelWorker = true,
                                        builderMode = builderMode,
                                        onUsage = ::recordFinalizedSubUsage,
                                        onWorkspaceUpdate = { nextWs -> workerWsOutputs[idx] = nextWs },
                                        onClarification = {},
                                        onPlan = {},
                                        onStatus = { msg -> callbacks.onStatus(msg) },
                                        onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                    coroutineContext.ensureActive()

                    var mergedWs = currentWorkspace
                    var anyWorkerMutated = false
                    var anyWorkerRevertedOnVm = false
                    prepItems.forEachIndexed { idx, item ->
                        val fc = item.fc
                        val execOutput = batchOutputs[idx]
                        val wWs = workerWsOutputs[idx]
                        if (execOutput.ok && wWs != null && mergedWs != null) {
                            val stagedArr = execOutput.json.optJSONArray("stagedFiles")
                            if (stagedArr != null && stagedArr.length() > 0) {
                                for (sIdx in 0 until stagedArr.length()) {
                                    val p = WorkspaceEngine.normalizeWorkspacePath(stagedArr.optString(sIdx))
                                    if (p.isBlank()) continue
                                    val updatedFile = wWs.files[p]
                                    if (updatedFile != null) {
                                        mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, updatedFile.content)
                                        anyWorkerMutated = true
                                    } else if (p in wWs.deletedPaths) {
                                        mergedWs = WorkspaceEngine.removeWorkspaceFile(mergedWs!!, p)
                                        anyWorkerMutated = true
                                    }
                                }
                            } else if (execOutput.json.optBoolean("workspaceUpdated", false)) {
                                val scopePaths = extractWorkerScopePaths(fc.args)
                                wWs.files.forEach { (p, wf) ->
                                    if (scopePaths.isEmpty() || GeminiSubAgentRunner.isPathWithinScope(p, scopePaths)) {
                                        if (mergedWs?.files?.get(p)?.content != wf.content) {
                                            mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, wf.content)
                                            anyWorkerMutated = true
                                        }
                                    }
                                }
                            }
                        }

                        if (item.preDoom.action == DoomLoopAction.ABORT && hitDoomLoopAbort == null) {
                            hitDoomLoopAbort = item.preDoom.reason
                        } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                            val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                            if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                            } else if (postDoom.action == DoomLoopAction.ABORT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                hitDoomLoopAbort = postDoom.reason
                            }
                        }

                        if (execOutput.ok && (execOutput.json.optInt("stagedFileCount", 0) > 0 || execOutput.json.optBoolean("workspaceUpdated", false))) {
                            val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                            GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
                        }

                        scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, mergedWs)
                        verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, mutatingTools)
                        emitRunJournal(round)

                        val duration = System.currentTimeMillis() - item.startedAt
                        val summaryText = execOutput.json.optString("summary")
                            .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                        callbacks.onToolEvent(
                            item.trace.copy(
                                status = if (execOutput.ok) "done" else "error",
                                resultSummary = summaryText.take(140),
                                durationMs = duration,
                            ),
                        )

                        if (execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)) {
                            anyWorkerRevertedOnVm = true
                        }
                        val resultForModel = buildResultJsonWithPendingSyncWarn(
                            raw = execOutput.json,
                            isCachedInstance = false,
                        )
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", fc.name)
                                    .put("response", JSONObject().put("result", resultForModel)),
                            ),
                        )
                    }
                    if (anyWorkerRevertedOnVm && mergedWs != null) {
                        mergedWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { daytonaClient.syncedFileHashes.remove(it) }
                        mergedWs = mergedWs.copy(vmBacked = false)
                    }
                    if ((anyWorkerMutated || anyWorkerRevertedOnVm) && mergedWs != null) {
                        val syncedCp = syncCheckpointsToWorkspace(mergedWs) ?: mergedWs
                        currentWorkspace = syncedCp
                        callbacks.onWorkspaceChanged(syncedCp!!)
                        pendingVmSync = true
                    }
                    continue
                }

                for (fc in segCalls) {
                    coroutineContext.ensureActive()
                    if (clarificationEmitted) {
                        appendSkippedClarificationCalls(listOf(fc))
                        continue
                    }
                    if (requiresFreshVmBeforeExecution(fc.name, fc.args)) {
                        flushPendingVmSyncIfNeeded()
                    }
                    val toolId = StudioFormatUtils.generateId()
                    val argsSummary = summarizeToolArgs(fc.name, fc.args)
                    var trace = ToolTraceItem(
                        id = toolId,
                        name = fc.name,
                        argsSummary = argsSummary,
                        status = "running",
                        startedAt = System.currentTimeMillis(),
                    )
                    callbacks.onToolEvent(trace)

                    val prevFilesSnapshot = when (fc.name) {
                        "workspace_write_file", "workspace_patch_file" -> {
                            val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                            if (singlePath.isNotBlank()) mapOf(singlePath to currentWorkspace?.files?.get(singlePath)?.content) else emptyMap()
                        }
                        "workspace_write_files", "workspace_patch_files" -> {
                            val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                            val arr = fc.args.optJSONArray("files")
                            buildMap {
                                if (singlePath.isNotBlank()) {
                                    put(singlePath, currentWorkspace?.files?.get(singlePath)?.content)
                                }
                                if (arr != null) {
                                    for (i in 0 until minOf(arr.length(), 16)) {
                                        val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                                        if (p.isNotBlank()) put(p, currentWorkspace?.files?.get(p)?.content)
                                    }
                                }
                            }
                        }
                        else -> emptyMap()
                    }

                    val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                    val startedAt = System.currentTimeMillis()
                    val qaGroupOverride = if (fc.name == "sandbox_capture_screenshot" && fc.args.optString("comparisonGroup").isBlank()) {
                        val phase = fc.args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
                        val proj = currentWorkspace?.projectId?.takeIf { it.isNotBlank() } ?: "app"
                        when (phase) {
                            "before" -> {
                                qaPairSeq += 1
                                "qa-$proj-$runTag-r$qaPairSeq"
                            }
                            "after" -> {
                                val roundNo = qaPairSeq.coerceAtLeast(1)
                                "qa-$proj-$runTag-r$roundNo"
                            }
                            else -> {
                                qaCheckSeq += 1
                                "qa-$proj-$runTag-chk$qaCheckSeq"
                            }
                        }
                    } else {
                        null
                    }
                    val priorAbort = hitDoomLoopAbort
                    val preDoom = if (priorAbort != null) {
                        DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                    } else {
                        doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                    }
                    val isCacheableRead = isCacheableReadOnlyTool(fc.name, fc.args)
                    val shouldDeferVmSync = isEmergent && daytonaActive && (
                        fc.name in deferrableVmSyncTools && (
                            fc.name != "project_memory" ||
                                fc.args.optString("action").trim().lowercase() == "update" ||
                                fc.args.optString("note").isNotBlank()
                            )
                        )
                    val execOutput: AgentToolResult = when (preDoom.action) {
                        DoomLoopAction.ABORT -> {
                            if (hitDoomLoopAbort == null) hitDoomLoopAbort = preDoom.reason
                            AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopAborted", true)
                                    .put("error", preDoom.reason)
                                    .put("summary", "Doom-loop dihentikan"),
                            )
                        }
                        DoomLoopAction.FORCE_PIVOT -> {
                            callbacks.onStatus("Mencegah pengulangan identik pada `${fc.name}`…")
                            AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopBlocked", true)
                                    .put("error", preDoom.reason)
                                    .put("summary", "Wajib ubah pendekatan"),
                            )
                        }
                        DoomLoopAction.ALLOW -> {
                            if (isCacheableRead && readCache.containsKey(cacheKey)) {
                                AgentToolResult(true, readCache[cacheKey]!!)
                            } else {
                                executeAgentTool(
                                    name = fc.name,
                                    args = fc.args,
                                    workspace = currentWorkspace,
                                    githubProject = githubProject,
                                    attachmentFiles = attachmentFiles,
                                    settings = settings,
                                    latestUserPrompt = latestUserPrompt,
                                    isResumeTurn = isResumeTurn,
                                    explicitResetRequested = explicitResetRequested,
                                    qaComparisonGroupOverride = qaGroupOverride,
                                    preferredModel = activeModel,
                                    checkpointStore = checkpointStore,
                                    vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                    deferVmSync = shouldDeferVmSync,
                                    builderMode = builderMode,
                                    renderCacheDir = remotionRenderCacheDir,
                                    offlineTtsFallback = offlineTtsFallback,
                                    onMediaFileGenerated = { mime, filePath, fileName, badge, viewport, group, qaRoundLabel, qaMetricsSummary ->
                                        callbacks.onGeneratedMediaFile(
                                            mimeType = mime,
                                            filePath = filePath,
                                            fileName = fileName,
                                            badgeLabel = badge,
                                            viewport = viewport,
                                            comparisonGroup = group,
                                            qaRoundLabel = qaRoundLabel,
                                            qaMetricsSummary = qaMetricsSummary,
                                        )
                                    },
                                    onUsage = ::recordFinalizedSubUsage,
                                    onWorkspaceUpdate = { nextWs ->
                                        val synced = syncCheckpointsToWorkspace(nextWs) ?: nextWs
                                        currentWorkspace = synced
                                        callbacks.onWorkspaceChanged(synced)
                                    },
                                    onClarification = { clar ->
                                        clarificationEmitted = true
                                        callbacks.onClarification(clar)
                                    },
                                    onPlan = { plan ->
                                        callbacks.onPlan(plan)
                                    },
                                    onScreenshotCaptured = { mime, b64, fileName, badge, viewport, group ->
                                        callbacks.onGeneratedImage(
                                            mimeType = mime,
                                            base64Data = b64,
                                            fileName = fileName,
                                            badgeLabel = badge,
                                            viewport = viewport,
                                            comparisonGroup = group,
                                        )
                                    },
                                    onScreenshotCapturedWithMeta = { mime, b64, fileName, badge, viewport, group, qaRoute, qaTarget, qaRoundLabel, qaMetricsSummary ->
                                        callbacks.onGeneratedImage(
                                            mimeType = mime,
                                            base64Data = b64,
                                            fileName = fileName,
                                            badgeLabel = badge,
                                            viewport = viewport,
                                            comparisonGroup = group,
                                            qaRoute = qaRoute,
                                            qaTarget = qaTarget,
                                            qaRoundLabel = qaRoundLabel,
                                            qaMetricsSummary = qaMetricsSummary,
                                        )
                                    },
                                    onStatus = { msg -> callbacks.onStatus(msg) },
                                    onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                )
                            }
                        }
                    }
                    coroutineContext.ensureActive()

                    if (execOutput.json.optBoolean("vmSyncDeferred", false) ||
                        execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)
                    ) {
                        pendingVmSync = true
                    }

                    if (fc.name in setOf("workspace_snapshot", "workspace_checkpoint", "workspace_verify_project", "workspace_rollback", "workspace_init_project", "sandbox_clone_github")) {
                        val synced = syncCheckpointsToWorkspace(currentWorkspace)
                        if (synced != null && synced != currentWorkspace) {
                            currentWorkspace = synced
                            callbacks.onWorkspaceChanged(synced)
                        }
                    }

                    if (preDoom.action == DoomLoopAction.ALLOW) {
                        val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                        if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                            execOutput.json.put("harnessWarning", postDoom.reason)
                            callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                        } else if (postDoom.action == DoomLoopAction.ABORT) {
                            execOutput.json.put("harnessWarning", postDoom.reason)
                            hitDoomLoopAbort = postDoom.reason
                        }
                    }

                    scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, currentWorkspace)
                    verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, mutatingTools)
                    emitRunJournal(round)

                    if (fc.name in setOf("workspace_verify_project", "sandbox_check_project", "sandbox_e2e_verify")) {
                        val ct = fc.args.optString("checkType", "all").trim().lowercase()
                        if (fc.name != "workspace_verify_project" || ct != "static") {
                            lastVerifyFailureHint = if (execOutput.ok) {
                                null
                            } else {
                                execOutput.json.optString("summary")
                                    .ifBlank { execOutput.json.optString("error") }
                                    .take(200)
                                    .takeIf { it.isNotBlank() }
                            }
                        }
                    }

                    if (isCacheableRead && execOutput.ok) {
                        readCache[cacheKey] = execOutput.json
                    }
                    val subAgentStaged = fc.name == "delegate_subagent" && (
                        execOutput.json.optInt("stagedFileCount", 0) > 0 ||
                            execOutput.json.optBoolean("workspaceUpdated", false)
                        )
                    val isDynamicMutating = isActionAwareMutatingToolCall(fc.name, fc.args, mutatingTools)
                    if (isDynamicMutating || fc.name in setOf("project_memory", "project_memory_update", "generate_web_asset", "generate_remotion_audio", "sandbox_e2e_verify", "sandbox_server", "sandbox_process_control", "sandbox_start_preview") || subAgentStaged) {
                        val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                        GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
                    }

                    var diffLinesAgg: List<String>? = null
                    var diffAddedAgg = 0
                    var diffRemovedAgg = 0
                    if (execOutput.ok && prevFilesSnapshot.isNotEmpty()) {
                        val combinedDiff = mutableListOf<String>()
                        for ((p, prevContent) in prevFilesSnapshot) {
                            val nextContent = currentWorkspace?.files?.get(p)?.content
                            if (nextContent != null && nextContent != prevContent) {
                                val d = WorkspaceGitEngine.generateUnifiedFileDiff(
                                    path = p,
                                    originalText = prevContent.orEmpty(),
                                    modifiedText = nextContent,
                                    status = if (prevContent == null) "added" else "modified",
                                    maxDisplayLines = if (prevFilesSnapshot.size > 1) 24 else 70,
                                )
                                diffAddedAgg += d.addedLines
                                diffRemovedAgg += d.removedLines
                                if (combinedDiff.size < 72 && d.diffLines.isNotEmpty()) {
                                    combinedDiff.addAll(d.diffLines.take(72 - combinedDiff.size))
                                }
                            }
                        }
                        if (combinedDiff.isNotEmpty()) diffLinesAgg = combinedDiff
                    }

                    val duration = System.currentTimeMillis() - startedAt
                    val summaryText = execOutput.json.optString("summary")
                        .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                    trace = trace.copy(
                        status = if (execOutput.ok) "done" else "error",
                        resultSummary = summaryText.take(140),
                        durationMs = duration,
                        diffLines = diffLinesAgg,
                        diffAdded = diffAddedAgg,
                        diffRemoved = diffRemovedAgg,
                    )
                    callbacks.onToolEvent(trace)

                    val usedCacheHit = preDoom.action == DoomLoopAction.ALLOW && isCacheableRead && readCache.containsKey(cacheKey)
                    val resultForModel = buildResultJsonWithPendingSyncWarn(
                        raw = execOutput.json,
                        isCachedInstance = usedCacheHit,
                    )
                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fc.name)
                                .put("response", JSONObject().put("result", resultForModel)),
                        ),
                    )
                    execOutput.multimodalImages.forEach { img ->
                        responseParts.put(JSONObject().put("text", img.caption))
                        responseParts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", img.mimeType)
                                    .put("data", img.base64Data),
                            ),
                        )
                    }
                }
            }

            val endFlushWarn = flushPendingVmSyncIfNeeded() ?: pendingSyncWarning
            pendingSyncWarning = null
            if (!endFlushWarn.isNullOrBlank()) {
                var attached = false
                for (i in responseParts.length() - 1 downTo 0) {
                    val resObj = responseParts.optJSONObject(i)
                        ?.optJSONObject("functionResponse")
                        ?.optJSONObject("response")
                        ?.optJSONObject("result")
                    if (resObj != null && !resObj.has("vmSyncWarning")) {
                        val copy = JSONObject(resObj.toString()).put("vmSyncWarning", endFlushWarn)
                        responseParts.optJSONObject(i)
                            ?.optJSONObject("functionResponse")
                            ?.optJSONObject("response")
                            ?.put("result", copy)
                        attached = true
                        break
                    }
                }
                if (!attached) {
                    responseParts.put(
                        JSONObject().put(
                            "text",
                            "[HARNESS WARNING] Sinkronisasi file tertunda ke Daytona VM gagal: $endFlushWarn. File di VM mungkin belum terbaru.",
                        ),
                    )
                }
            }

            val userToolTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", responseParts),
            )
            toolTurnIndexPairs.add(modelTurnIdx to userToolTurnIdx)

            emitRunJournal(round)
            callbacks.onRoundCommitted(
                roundIndex = round,
                roundText = roundTextBuf.toString(),
                isIntermediate = true,
                reason = "tools:${result.functionCalls.size}",
            )

            if (hitDoomLoopAbort != null) {
                break
            }
            if (clarificationEmitted) {
                // One more round with tools disabled to let model emit a concise intro
                continue
            }
            if (round == maxRounds - 1) {
                hitMaxRounds = true
            }
        }

        val finalSyncedWs = syncCheckpointsToWorkspace(currentWorkspace)
        if (finalSyncedWs != null && finalSyncedWs != currentWorkspace) {
            currentWorkspace = finalSyncedWs
            callbacks.onWorkspaceChanged(finalSyncedWs)
        }

        val currentWsSnapshot = currentWorkspace
        val currentPlanSnapshot = currentWsSnapshot?.plan
        val wroteFilesInRun = verificationTracker.wroteFilesInRun
        val verifiedSuccessfullyInRun = verificationTracker.staticOrBuildVerified
        val maxVerifyGateRetriesForRun = if (daytonaActive) 3 else 2
        val allowSoftVisualPolishSkip = verifyGateRetries >= maxVerifyGateRetriesForRun &&
            verificationTracker.staticOrBuildVerified &&
            !verificationTracker.hasCriticalVisualBlockerInRun
        val missingFinalReqs = verificationTracker.missingGateRequirements(
            daytonaActive = daytonaActive,
            workspace = currentWsSnapshot,
            allowSoftPolishSkip = allowSoftVisualPolishSkip,
        )
        val verificationRequiredButMissing = missingFinalReqs.isNotEmpty()
        if (!clarificationEmitted && currentPlanSnapshot != null && currentPlanSnapshot.tasks.isNotEmpty()) {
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
                val updatedWs = syncCheckpointsToWorkspace(WorkspaceEngine.updateWorkspacePlan(currentWsSnapshot, reconciledPlan))
                    ?: WorkspaceEngine.updateWorkspacePlan(currentWsSnapshot, reconciledPlan)
                currentWorkspace = updatedWs
                callbacks.onPlan(reconciledPlan)
                callbacks.onWorkspaceChanged(updatedWs)
            }
        }

        val hasGreenHint = if (checkpointStore.hasVerifiedGreenCheckpoint()) {
            " (tersedia pemulihan cepat via checkpoint 'last_verified_green')"
        } else {
            ""
        }
        val finalPlan = currentWorkspace?.plan
        val incompleteTaskCount = finalPlan?.tasks?.count { it.status == "pending" || it.status == "in_progress" } ?: 0
        val doneTaskCount = finalPlan?.tasks?.count { it.status == "completed" } ?: 0
        val totalTaskCount = finalPlan?.tasks?.size ?: 0
        val incompleteInfo: Pair<String, Boolean>? = when {
            clarificationEmitted -> null
            hitDoomLoopAbort != null -> "$hitDoomLoopAbort — silakan koreksi instruksi atau lanjutkan$hasGreenHint." to true
            hitMaxRounds -> {
                val progressHint = if (totalTaskCount > 0) " (progres $doneTaskCount/$totalTaskCount tahap)" else ""
                "Batas $maxRounds langkah agent tercapai$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason.equals("MAX_TOKENS", ignoreCase = true) -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Respons mencapai batas panjang token$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason == null -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Stream berhenti sebelum selesai$progressHint — siap dilanjutkan." to true
            }
            isEmergent && verificationRequiredButMissing -> {
                val detailMsg = if (!verifiedSuccessfullyInRun) {
                    "Perubahan kode belum lolos verifikasi akhir (`workspace_verify_project`)$hasGreenHint — siap dilanjutkan untuk verifikasi & perbaikan."
                } else {
                    "Verifikasi lanjutan belum selesai (${missingFinalReqs.firstOrNull().orEmpty()})$hasGreenHint — siap dilanjutkan."
                }
                detailMsg to false
            }
            isEmergent && totalTaskCount > 0 && incompleteTaskCount > 0 -> {
                "Eksekusi berhenti pada $doneTaskCount/$totalTaskCount tahap Emergent Build Plan — siap dilanjutkan." to false
            }
            else -> null
        }

        if (incompleteInfo != null) {
            callbacks.onIncomplete(incompleteInfo.first, incompleteInfo.second)
        }
        callbacks.onFinish(activeModel, finalFinishReason)
    }

    internal fun compactOlderToolTurnsInPlace(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        keepRecentToolRounds: Int = 2,
        keepRecentInlineDataRounds: Int = keepRecentToolRounds,
        keepRecentCodeReadRounds: Int = keepRecentToolRounds,
        systemInstruction: String = "",
        toolsSchemaChars: Int = 0,
        maxContextTokensBudget: Int = 240_000,
    ) {
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            systemInstruction = systemInstruction,
            keepRecentToolRounds = keepRecentToolRounds,
            keepRecentInlineDataRounds = keepRecentInlineDataRounds,
            keepRecentCodeReadRounds = keepRecentCodeReadRounds,
            maxContextTokensBudget = maxContextTokensBudget,
            toolsSchemaChars = toolsSchemaChars,
        )
    }

    // =========================================================================
    // Supporting Single-Shot Gemini Helpers
    // =========================================================================

    suspend fun countAttachmentTokensExact(
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Int? = countAttachmentTokensExactImpl(model, attachment, rawApiKeys, geminiBaseUrl)

    suspend fun generateSingleTurnText(
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateSingleTurnTextImpl(prompt, preferredModel, rawApiKeys, maxTokens, geminiBaseUrl)

    suspend fun enhancePrompt(
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = enhancePromptImpl(draft, rawApiKeys, model, demoMode, geminiBaseUrl)

    suspend fun generateCommitMessage(
        owner: String,
        repo: String,
        branch: String,
        addedPaths: List<String>,
        modifiedPaths: List<String>,
        deletedPaths: List<String>,
        detailMode: Boolean,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateCommitMessageImpl(
        owner, repo, branch, addedPaths, modifiedPaths, deletedPaths, detailMode, rawApiKeys, model, geminiBaseUrl
    )

    suspend fun transcribeWavAudio(
        wavBytes: ByteArray,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = transcribeWavAudioImpl(wavBytes, rawApiKeys, model, geminiBaseUrl)

    suspend fun generateVoiceoverWav(
        scriptText: String,
        voiceName: String = "Kore",
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<Pair<ByteArray, String>> = generateVoiceoverWavImpl(scriptText, voiceName, rawApiKeys, geminiBaseUrl)

    suspend fun compactContextIncremental(
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onProgress: (String) -> Unit,
    ): Result<String> = compactContextIncrementalImpl(messagesToCompact, existingSummary, model, rawApiKeys, geminiBaseUrl, onProgress)
}

private enum class SegmentKind {
    READ_PARALLEL,
    WORKER_PARALLEL,
    SEQUENTIAL,
}

private data class QuadPrep(
    val fc: FunctionCallItem,
    val trace: ToolTraceItem,
    val startedAt: Long,
    val preDoom: DoomLoopDecision,
    val cacheKey: String,
    val cachedJson: JSONObject?,
)

private fun extractWorkerScopePaths(args: JSONObject): List<String> {
    val arr = args.optJSONArray("scopePaths") ?: return emptyList()
    return (0 until arr.length()).mapNotNull {
        WorkspaceEngine.normalizeWorkspacePath(arr.optString(it)).takeIf { p -> p.isNotBlank() }
    }
}

private fun workerScopesOverlap(a: List<String>, b: List<String>): Boolean {
    if (a.isEmpty() || b.isEmpty()) return true
    return a.any { sa ->
        b.any { sb ->
            val na = sa.trimEnd('/')
            val nb = sb.trimEnd('/')
            na == nb || na.startsWith("$nb/") || nb.startsWith("$na/")
        }
    }
}

internal fun addTokenUsage(a: TokenUsage?, b: TokenUsage?): TokenUsage? {
    if (a == null) return b
    if (b == null) return a
    fun sumOpt(x: Int?, y: Int?): Int? = when {
        x == null -> y
        y == null -> x
        else -> x + y
    }
    return TokenUsage(
        promptTokenCount = sumOpt(a.promptTokenCount, b.promptTokenCount),
        candidatesTokenCount = sumOpt(a.candidatesTokenCount, b.candidatesTokenCount),
        thoughtsTokenCount = sumOpt(a.thoughtsTokenCount, b.thoughtsTokenCount),
        totalTokenCount = sumOpt(a.totalTokenCount, b.totalTokenCount),
    )
}

internal fun isWorkspaceSnapshotRollback(args: JSONObject): Boolean {
    val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
    if (act == "rollback") return true
    if (act.isNotEmpty()) return false
    val hasCpId = args.has("checkpointId") && !args.isNull("checkpointId") && args.optString("checkpointId").isNotBlank()
    val hasTarget = args.has("target") && !args.isNull("target") && args.optString("target").isNotBlank()
    return hasCpId || hasTarget
}

internal fun isCacheableReadOnlyTool(toolName: String, args: JSONObject): Boolean = when (toolName) {
    "code_locate", "code_outline", "code_read_lines", "code_read_symbol", "code_trace_feature",
    "workspace_list_files", "workspace_search", "workspace_read_file", "workspace_read_files", "workspace_file_outline",
    "github_list_files", "github_search_code", "github_read_file",
    "project_memory_read", "workspace_self_review", "workspace_diff" -> true
    "project_memory" -> args.optString("action").trim().lowercase() != "update" && args.optString("note").isBlank()
    "workspace_snapshot" -> {
        val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
        val hasLabel = args.has("label") && !args.isNull("label") && args.optString("label").isNotBlank()
        act == "diff" || (act.isBlank() && !hasLabel && !isWorkspaceSnapshotRollback(args))
    }
    "workspace_verify_project" -> args.optString("checkType").trim().lowercase() == "static"
    else -> false
}

internal fun isReadOnlyToolCall(toolName: String, args: JSONObject): Boolean =
    isCacheableReadOnlyTool(toolName, args) || when (toolName) {
        "web_research", "web_search_docs", "web_fetch_url",
        "sandbox_db_inspect", "sandbox_read_logs" -> true
        "sandbox_server" -> args.optString("action").trim().lowercase() == "status"
        else -> false
    }

internal fun isParallelizableReadOnlyToolCall(toolName: String, args: JSONObject): Boolean =
    isReadOnlyToolCall(toolName, args) || (
        toolName == "delegate_subagent" &&
            !args.optString("role").equals("worker_implementer", ignoreCase = true)
        )

private fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = when {
    toolName == "sandbox_clone_github" -> false
    toolName.startsWith("sandbox_") -> true
    toolName == "workspace_init_project" || toolName == "workspace_rollback" -> true
    toolName == "workspace_snapshot" -> isWorkspaceSnapshotRollback(args)
    toolName == "workspace_verify_project" -> args.optString("checkType", "all").trim().lowercase() != "static"
    toolName == "delegate_subagent" -> args.optString("role").trim().lowercase() in setOf(
        "worker_implementer", "qa_reviewer", "architect_planner",
    )
    else -> false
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

internal fun isActionAwareMutatingToolCall(
    toolName: String,
    args: JSONObject,
    mutatingTools: Set<String> = setOf(
        "workspace_init_project", "workspace_write_file", "workspace_write_files",
        "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
        "generate_web_asset", "generate_remotion_audio",
        "sandbox_clone_github", "sandbox_install_packages",
    ),
): Boolean {
    if (toolName == "sandbox_run_command") {
        val cmd = args.optString("command", "")
        return cmd.isNotBlank() && !isReadOnlySandboxCommand(cmd)
    }
    if (toolName in mutatingTools) return true
    return when (toolName) {
        "workspace_snapshot" -> isWorkspaceSnapshotRollback(args)
        "sandbox_sync_vm" -> args.optString("direction", "pull").trim().lowercase() == "pull"
        "sandbox_env" -> args.optString("action", "list").trim().lowercase() in setOf("set", "unset")
        "sandbox_git" -> args.optString("action", "status").trim().lowercase() == "checkout"
        else -> false
    }
}

internal fun updateVerifiedStateAfterTool(
    currentVerified: Boolean,
    toolName: String,
    args: JSONObject,
    ok: Boolean,
    mutatingTools: Set<String> = setOf(
        "workspace_init_project", "workspace_write_file", "workspace_write_files",
        "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
        "generate_web_asset", "generate_remotion_audio",
        "sandbox_clone_github", "sandbox_install_packages",
    ),
): Boolean {
    if (ok && isActionAwareMutatingToolCall(toolName, args, mutatingTools)) {
        return false
    }
    return when (toolName) {
        "workspace_verify_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                checkType == "static" -> currentVerified
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
        "sandbox_e2e_verify" -> if (!ok) false else currentVerified
        "sandbox_check_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
        else -> currentVerified
    }
}

internal fun resolveEmergentToolExposure(
    isEmergent: Boolean,
    daytonaActive: Boolean,
    hasGitHubProject: Boolean,
    hasGitHubTools: Boolean,
    workspace: VirtualWorkspace?,
): Pair<Boolean, Boolean> {
    val isRepoAlreadyClonedInVm = hasGitHubProject &&
        workspace?.vmBacked == true &&
        (workspace.files.isNotEmpty() || workspace.vmFileTree.isNotEmpty())
    val exposeGitHubApiTools = hasGitHubTools && !(isEmergent && daytonaActive)
    return isRepoAlreadyClonedInVm to exposeGitHubApiTools
}
