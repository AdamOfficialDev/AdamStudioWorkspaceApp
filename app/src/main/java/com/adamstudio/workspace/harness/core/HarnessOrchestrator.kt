package com.adamstudio.workspace.harness.core

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.harness.tools.McpSchemaAdapter
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.automation.PlanReconciler
import com.adamstudio.workspace.harness.automation.PreTurnVmBootstrapper
import com.adamstudio.workspace.harness.automation.buildActivePlanSystemSection
import com.adamstudio.workspace.harness.automation.isContinuationUserText
import com.adamstudio.workspace.harness.automation.isExplicitPlanResetText
import com.adamstudio.workspace.harness.guards.AgentDoomLoopTracker
import com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.GeminiContextCompactor
import com.adamstudio.workspace.harness.guards.injectEphemeralScratchpadIntoContents
import com.adamstudio.workspace.harness.prompt.AgentSkillDomain
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.prompt.buildMissingRawVideoGateHint
import com.adamstudio.workspace.harness.prompt.buildPreFlightCodeHints
import com.adamstudio.workspace.harness.prompt.buildRawVideoAttachmentsHint
import com.adamstudio.workspace.harness.prompt.collectMediaAttachments
import com.adamstudio.workspace.harness.prompt.collectTextAttachmentsMap
import com.adamstudio.workspace.harness.prompt.resolveEmergentToolExposure
import com.adamstudio.workspace.harness.singleturn.runDemoSseStream
import com.adamstudio.workspace.harness.transport.DaytonaFilesRelayConfig
import com.adamstudio.workspace.harness.transport.FilesUploadRunTracker
import com.adamstudio.workspace.harness.transport.GeminiFilesClient
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import com.adamstudio.workspace.harness.transport.MAX_ROUNDS_WITH_RAW_MEDIA_REF
import com.adamstudio.workspace.harness.transport.addTokenUsage
import com.adamstudio.workspace.harness.transport.buildGeminiContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext

internal object HarnessOrchestrator {

    suspend fun runChatStream(
        runtime: HarnessRuntime,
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
        remotionRenderCacheDir: File? = null,
        offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
        filesUploadTracker: FilesUploadRunTracker? = null,
        mcpConnectors: List<McpConnectorConfig> = emptyList(),
        onRequestMcpApproval: (suspend (McpPendingApproval) -> Boolean)? = null,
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
        val isHarnessBuilder = builderMode == BuilderMode.HARNESS_BUILDER
        val isEmergent = builderMode.usesEmergentHarness
        val daytonaActive = settings.daytonaApiKey.isNotBlank()
        if (isEmergent && !daytonaActive) {
            callbacks.onError(
                when {
                    isReanimate ->
                        "Mode Reanimate (Remotion Studio) menggunakan Emergent VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu."
                    isHarnessBuilder ->
                        "Mode Harness Builder menjalankan validasi & dry-run di Daytona Cloud VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu."
                    else ->
                        "Mode Emergent E1 berjalan eksklusif di Daytona Cloud VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu."
                },
                false,
            )
            return@withContext
        }

        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
        val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
        val attachmentFiles = collectTextAttachmentsMap(messages)
        val mediaAttachments = collectMediaAttachments(messages)
        val hasLargeAttachment = attachmentFiles.values.any { text ->
            text.length > 3500 || text.count { it == '\n' } > 80
        }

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

        val isPureQuestionOnlyTurn = !hasVisualTarget &&
            Regex("""^(apa\s+itu|jelaskan|bagaimana\s+cara|kenapa|mengapa|what\s+is|how\s+does|explain|audit\s+saja|review\s+saja)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim()) &&
            !Regex("""\b(buat|buatkan|bikinkan|bikin|ubah|edit|perbaiki|fix|bangun|tambah|rapikan|rapihin|modif|modifikasi|migrasi|refactor|clone|klon)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim())
        val allowReanimateShellOverride = isReanimate && isReanimateShellOverrideRequested(latestUserPrompt)

        val vmBootstrap = PreTurnVmBootstrapper.preparePreTurnSandboxAndClone(
            runtime = runtime,
            isEmergent = isEmergent,
            daytonaActive = daytonaActive,
            isPureQuestionOnlyTurn = isPureQuestionOnlyTurn,
            currentWorkspace = currentWorkspace,
            githubProject = githubProject,
            settings = settings,
            checkpointStore = checkpointStore,
            syncCheckpoints = ::syncCheckpointsToWorkspace,
            callbacks = callbacks,
        )
        currentWorkspace = vmBootstrap.workspace
        val preTurnVmSetupFailureReason = vmBootstrap.failureReason

        val skillRouting = AgentSkillRouter.route(
            builderMode = builderMode,
            latestUserPrompt = latestUserPrompt,
            workspace = currentWorkspace,
            githubProject = githubProject,
            hasVisualTarget = hasVisualTarget,
            hasImageReference = hasImageReference,
            deduplicatePrimaryWorkflow = true,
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

        val harnessHasWebUi = isHarnessBuilder && (
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = currentWorkspace?.files.orEmpty(),
                vmFileTree = currentWorkspace?.vmFileTree.orEmpty(),
                userPrompt = latestUserPrompt,
            ) || hasVisualTarget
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
            isHarnessBuilder = isHarnessBuilder,
        )
        val codeIntelHint = GeminiSystemPrompts.buildCodeIntelHint(hasCodeIntelTools)
        val preTurnVmFailureHint = GeminiSystemPrompts.buildPreTurnVmSetupFailureHint(preTurnVmSetupFailureReason)
        val verificationTracker = BehavioralVerificationTracker(
            allowGradients = !WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt) &&
                (!isReanimate || WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)),
            allowMultiStopGradients = !WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt) &&
                WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt),
            isReanimateMode = isReanimate,
            isHarnessBuilderMode = isHarnessBuilder,
            harnessHasWebUi = harnessHasWebUi,
        )
        val mcpToolBindings = McpSchemaAdapter.buildBindings(mcpConnectors)
        val mcpPromptSection = McpSchemaAdapter.buildPromptSection(mcpConnectors, mcpToolBindings)

        fun computeActiveDeclarations(wsNow: VirtualWorkspace?, extraPromptHint: String = ""): JSONArray =
            GeminiSystemPrompts.computeActiveDeclarations(
                wsNow = wsNow,
                isEmergent = isEmergent,
                daytonaActive = daytonaActive,
                githubProject = githubProject,
                hasGitHubTools = hasGitHubTools,
                hasLargeAttachment = hasLargeAttachment,
                isPureBackendTask = isPureBackendTask,
                latestUserPrompt = latestUserPrompt,
                extraPromptHint = extraPromptHint,
                isReanimate = isReanimate,
                isHarnessBuilder = isHarnessBuilder,
                harnessHasWebUi = isHarnessBuilder && HarnessSpecAuditGuard.hasDetectedWebUi(
                    files = wsNow?.files.orEmpty(),
                    vmFileTree = wsNow?.vmFileTree.orEmpty(),
                    userPrompt = latestUserPrompt,
                ),
                allowReanimateShellOverride = allowReanimateShellOverride,
                touchedNonRemotionWebUi = verificationTracker.touchedNonRemotionWebUiInRun,
                mcpConnectors = mcpConnectors,
                mcpToolBindings = mcpToolBindings,
            )

        val initialDeclarations = computeActiveDeclarations(currentWorkspace)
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
                runtime = runtime,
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
            isHarnessBuilder = isHarnessBuilder,
            harnessHasWebUi = harnessHasWebUi,
        )
        val allUserMessagesText = messages.filter { it.role == "user" }.joinToString("\n") { it.content }
        val rawVideoHint = if (isReanimate) {
            if (mediaAttachments.isNotEmpty()) {
                buildRawVideoAttachmentsHint(mediaAttachments)
            } else {
                buildMissingRawVideoGateHint(allUserMessagesText, mediaAttachments)
            }
        } else {
            ""
        }
        val extraSysSections = listOfNotNull(
            skillRouting.systemSection.ifBlank { null },
            projectMemorySection.ifBlank { null },
            activePlanHint.ifBlank { null },
            codeIntelHint.ifBlank { null },
            daytonaHint.ifBlank { null },
            rawVideoHint.ifBlank { null },
            emergentGithubCloneHint.ifBlank { null },
            preTurnVmFailureHint.ifBlank { null },
            sessionSystemInstruction?.takeIf { it.isNotBlank() } ?: settings.systemInstruction.takeIf { it.isNotBlank() },
            runtime.gitHubClient.buildProjectSystemSection(githubProject).ifBlank { null },
            mcpPromptSection.ifBlank { null },
            preFlightHints.ifBlank { null },
        )
        fun buildRoundSystemPrompt(currentHarnessHasWebUi: Boolean): String {
            val modeSkills = GeminiSystemPrompts.buildModePrimarySkills(
                isEmergent = isEmergent,
                isReanimate = isReanimate,
                includeUiPrompts = includeUiPrompts,
                isPureQuestionOnlyTurn = isPureQuestionOnlyTurn,
                isHarnessBuilder = isHarnessBuilder,
                harnessHasWebUi = currentHarnessHasWebUi,
            )
            return (modeSkills + extraSysSections).joinToString("\n\n")
        }
        val sysPrompt = buildRoundSystemPrompt(harnessHasWebUi)

        val workingContents = buildGeminiContents(
            messages = messages,
            continueFrom = continueFrom,
            skipRawVideoUploadForVmClipper = false,
        )
        val declarationsEnabled = initialDeclarations.length() > 0

        val readCache = HashMap<String, JSONObject>()
        val doomLoopTracker = AgentDoomLoopTracker(DEFAULT_MUTATING_TOOLS)
        val scratchpad = AgentWorkingScratchpad()
        val execState = RoundToolExecutionState(currentWorkspace = currentWorkspace)
        val canUseDaytonaRelay = daytonaActive &&
            (isEmergent || !execState.currentWorkspace?.daytonaSandboxId.isNullOrBlank())
        val relayConfig = if (canUseDaytonaRelay) {
            DaytonaFilesRelayConfig(
                sandboxIdProvider = {
                    val existing = execState.currentWorkspace?.daytonaSandboxId?.takeIf { it.isNotBlank() }
                    if (existing != null) {
                        existing
                    } else if (isEmergent) {
                        val baseWs = execState.currentWorkspace ?: WorkspaceEngine.createEmptyWorkspace()
                        callbacks.onStatus("Menyiapkan Daytona VM untuk menerima file media…")
                        runtime.daytonaClient.ensureSandbox(
                            sandboxId = null,
                            projectId = baseWs.projectId.orEmpty(),
                            apiKey = settings.daytonaApiKey,
                            apiUrl = settings.daytonaApiUrl,
                        ).getOrNull()?.also { sbId ->
                            val updatedWs = baseWs.copy(daytonaSandboxId = sbId)
                            val syncedWs = syncCheckpointsToWorkspace(updatedWs) ?: updatedWs
                            execState.currentWorkspace = syncedWs
                            callbacks.onWorkspaceChanged(syncedWs)
                        }
                    } else {
                        null
                    }
                },
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
        } else {
            null
        }
        val uploadTracker = (filesUploadTracker ?: FilesUploadRunTracker()).withRelayConfig(relayConfig)
        if (!continueFrom.isNullOrBlank() &&
            uploadTracker.deliveredMediaRounds.get() >= MAX_ROUNDS_WITH_RAW_MEDIA_REF &&
            GeminiFilesClient.containsPendingFileUpload(workingContents)
        ) {
            GeminiFilesClient.replacePendingFileUploadMarkersWithSummary(
                workingContents,
                uploadTracker.stagedRemotePathsByLocalPath,
            )
        }
        val maxVerifyGateRetries = if (daytonaActive) 3 else 2
        var verifyGateRetries = 0
        val activeModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isReanimate) 36 else if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false
        val runTag = (System.currentTimeMillis() % 100_000L).toString()
        val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>()
        val seenSteeringHints = StringBuilder()

        if (initialRunJournal != null) {
            scratchpad.hydrateFromJournal(initialRunJournal)
            verificationTracker.hydrateFromJournal(initialRunJournal)
            verifyGateRetries = initialRunJournal.verifyGateRetries.coerceIn(0, maxVerifyGateRetries)
            execState.lastVerifyFailureHint = initialRunJournal.lastVerifyFailureHint
            initialRunJournal.steeringDirectives.forEach { dir ->
                if (seenSteeringHints.isNotEmpty()) seenSteeringHints.append('\n')
                seenSteeringHints.append(dir)
            }
        }
        if (isHarnessBuilder) {
            verificationTracker.refreshHarnessWebUi(
                HarnessSpecAuditGuard.hasDetectedWebUi(
                    files = execState.currentWorkspace?.files.orEmpty(),
                    vmFileTree = execState.currentWorkspace?.vmFileTree.orEmpty(),
                    userPrompt = latestUserPrompt,
                ),
            )
        }

        fun emitRunJournal(roundIdx: Int) {
            callbacks.onRunJournalUpdated(
                verificationTracker.buildJournalSnapshot(
                    lastCompletedRound = roundIdx,
                    verifyGateRetries = verifyGateRetries,
                    lastVerifyFailureHint = execState.lastVerifyFailureHint,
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

            val wsForRound = execState.currentWorkspace
            if (isHarnessBuilder) {
                verificationTracker.refreshHarnessWebUi(
                    HarnessSpecAuditGuard.hasDetectedWebUi(
                        files = wsForRound?.files.orEmpty(),
                        vmFileTree = wsForRound?.vmFileTree.orEmpty(),
                        userPrompt = latestUserPrompt,
                    ),
                )
            }
            val roundSysPrompt = if (isHarnessBuilder && verificationTracker.harnessHasWebUi != harnessHasWebUi) {
                buildRoundSystemPrompt(verificationTracker.harnessHasWebUi)
            } else {
                sysPrompt
            }
            val roundTools = if (execState.clarificationEmitted || !declarationsEnabled) {
                null
            } else {
                computeActiveDeclarations(wsForRound, seenSteeringHints.toString()).takeIf { it.length() > 0 }
            }
            val roundToolsSchemaChars = roundTools?.toString()?.length ?: 0

            GeminiContextCompactor.compactToolTurnsWithBudget(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                systemInstruction = roundSysPrompt,
                keepRecentToolRounds = 4,
                keepRecentInlineDataRounds = 3,
                keepRecentCodeReadRounds = 8,
                maxContextTokensBudget = 240_000,
                toolsSchemaChars = roundToolsSchemaChars,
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

            val hadPendingFileUploadThisRound = GeminiFilesClient.containsPendingFileUpload(roundContents)
            val result = GeminiSseClientStreamSingleRound(
                runtime = runtime,
                targetModel = activeModel,
                apiKeys = apiKeys,
                contents = roundContents,
                systemInstruction = roundSysPrompt,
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
                filesUploadTracker = uploadTracker,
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

            if (hadPendingFileUploadThisRound) {
                val deliveredCount = uploadTracker.deliveredMediaRounds.incrementAndGet()
                if (deliveredCount >= MAX_ROUNDS_WITH_RAW_MEDIA_REF) {
                    GeminiFilesClient.replacePendingFileUploadMarkersWithSummary(
                        workingContents,
                        uploadTracker.stagedRemotePathsByLocalPath,
                    )
                }
            }

            finalFinishReason = result.finishReason

            if (result.functionCalls.isEmpty()) {
                val missingReqs = verificationTracker.missingGateRequirements(daytonaActive, execState.currentWorkspace)
                val shouldEnforceVerifyGate = isEmergent &&
                    !execState.clarificationEmitted &&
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
                    val lastErrHint = execState.lastVerifyFailureHint?.takeIf { it.isNotBlank() }
                        ?.let { " Kegagalan verifikasi terakhir: $it." }
                        ?: execState.currentWorkspace?.lastBuildError?.takeIf { it.isNotBlank() }
                            ?.let { " Error build terakhir: $it." }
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
                            val gateWs = execState.currentWorkspace
                            val hasRunnableHarnessRoots = gateWs != null && (
                                WorkspaceEngine.detectAllNodeRootDirs(gateWs.files, gateWs.vmFileTree).isNotEmpty() ||
                                    WorkspaceEngine.detectAllPythonRootDirs(gateWs.files, gateWs.vmFileTree).isNotEmpty()
                                )
                            when {
                                isReanimate ->
                                    append(" serta `sandbox_render_remotion` untuk memastikan render komposisi Remotion berhasil")
                                isHarnessBuilder && !verificationTracker.harnessHasWebUi && hasRunnableHarnessRoots ->
                                    append(" serta dry-run/test harness (`workspace_verify_project(checkType=\"test\")`) hingga lolos")
                                isHarnessBuilder && !verificationTracker.harnessHasWebUi ->
                                    append(" dengan `checkType=\"all\"` / `workspace_self_review` untuk memastikan `harnessAudit` lolos")
                                else ->
                                    append(" serta check test/E2E/visual QA terkait")
                            }
                        }
                        append(") mengembalikan hasil lolos.")
                        val advisory = verificationTracker.advisoryVisualNotesInRun
                        if (advisory.isNotEmpty()) {
                            append(" [Catatan audit non-blocker: ${advisory.joinToString(", ")}]")
                        }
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
                if (!execState.clarificationEmitted && round < maxRounds - 1 && drainAndInjectSteering(appendModelParts = result.modelPartsJson)) {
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

            val modelTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "model")
                    .put("parts", result.modelPartsJson),
            )

            val responseParts = executeSegmentedToolCalls(
                runtime = runtime,
                round = round,
                runTag = runTag,
                calls = result.functionCalls,
                state = execState,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                mediaAttachments = mediaAttachments,
                settings = settings,
                builderMode = builderMode,
                isEmergent = isEmergent,
                daytonaActive = daytonaActive,
                activeModel = activeModel,
                latestUserPrompt = latestUserPrompt,
                isResumeTurn = isResumeTurn,
                explicitResetRequested = explicitResetRequested,
                checkpointStore = checkpointStore,
                syncCheckpointsToWorkspace = ::syncCheckpointsToWorkspace,
                readCache = readCache,
                doomLoopTracker = doomLoopTracker,
                scratchpad = scratchpad,
                verificationTracker = verificationTracker,
                emitRunJournal = ::emitRunJournal,
                recordFinalizedSubUsage = ::recordFinalizedSubUsage,
                remotionRenderCacheDir = remotionRenderCacheDir,
                offlineTtsFallback = offlineTtsFallback,
                callbacks = callbacks,
                mcpConnectors = mcpConnectors,
                mcpToolBindings = mcpToolBindings,
                onRequestMcpApproval = onRequestMcpApproval,
            )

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

            if (execState.hitDoomLoopAbort != null) {
                break
            }
            if (execState.clarificationEmitted) {
                continue
            }
            if (round == maxRounds - 1) {
                hitMaxRounds = true
            }
        }

        val finalSyncedWs = syncCheckpointsToWorkspace(execState.currentWorkspace)
        if (finalSyncedWs != null && finalSyncedWs != execState.currentWorkspace) {
            execState.currentWorkspace = finalSyncedWs
            callbacks.onWorkspaceChanged(finalSyncedWs)
        }

        val currentWsSnapshot = execState.currentWorkspace
        val wroteFilesInRun = verificationTracker.wroteFilesInRun
        val verifiedSuccessfullyInRun = verificationTracker.staticOrBuildVerified
        val allowSoftVisualPolishSkip = verifyGateRetries >= maxVerifyGateRetries &&
            verificationTracker.staticOrBuildVerified &&
            !verificationTracker.hasCriticalVisualBlockerInRun
        val missingFinalReqs = verificationTracker.missingGateRequirements(
            daytonaActive = daytonaActive,
            workspace = currentWsSnapshot,
            allowSoftPolishSkip = allowSoftVisualPolishSkip,
        )
        val verificationRequiredButMissing = missingFinalReqs.isNotEmpty()

        execState.currentWorkspace = PlanReconciler.reconcileFinalPlan(
            workspace = currentWsSnapshot,
            clarificationEmitted = execState.clarificationEmitted,
            wroteFilesInRun = wroteFilesInRun,
            verificationRequiredButMissing = verificationRequiredButMissing,
            hitMaxRounds = hitMaxRounds,
            finalFinishReason = finalFinishReason,
            syncCheckpoints = ::syncCheckpointsToWorkspace,
            onPlan = callbacks::onPlan,
            onWorkspaceChanged = callbacks::onWorkspaceChanged,
        )

        val hasGreenHint = if (checkpointStore.hasVerifiedGreenCheckpoint()) {
            " (tersedia pemulihan cepat via checkpoint 'last_verified_green')"
        } else {
            ""
        }
        val finalPlan = execState.currentWorkspace?.plan
        val incompleteTaskCount = finalPlan?.tasks?.count { it.status == "pending" || it.status == "in_progress" } ?: 0
        val doneTaskCount = finalPlan?.tasks?.count { it.status == "completed" } ?: 0
        val totalTaskCount = finalPlan?.tasks?.size ?: 0
        val incompleteInfo: Pair<String, Boolean>? = when {
            execState.clarificationEmitted -> null
            execState.hitDoomLoopAbort != null -> "${execState.hitDoomLoopAbort} — silakan koreksi instruksi atau lanjutkan$hasGreenHint." to false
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
}
