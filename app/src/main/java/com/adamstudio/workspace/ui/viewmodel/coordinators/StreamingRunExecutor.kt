package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.SoundChimePlayer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.AgentAttemptLog
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.StreamMetrics
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.addTokenUsage
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.ui.viewmodel.mergeStreamingWorkspaceSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Executes a single multi-round / multi-attempt Gemini streaming run inside a coroutine,
 * handling live UI snapshot throttling, Room checkpoint persistence, local git snapshots,
 * audio/TTS synthesis callbacks, and post-stream Daytona VM auto-sync.
 */
internal class StreamingRunExecutor(
    private val host: StudioCoordinatorHost,
    private val geminiEngine: GeminiEngine,
    private val ttsController: StudioTtsController,
    private val streamHandles: ConcurrentHashMap<String, StreamSessionHandle>,
    private val refreshNotification: (detailHint: String?, force: Boolean) -> Unit,
    private val onAutoSyncNeeded: suspend (targetConvId: String, triggerReason: String) -> Unit,
) {

    suspend fun execute(
        handle: StreamSessionHandle,
        baseConv: Conversation,
        continueFromMsg: ChatMessage?,
        isNewConversation: Boolean,
        assistantMsgId: String,
        placeholderAssistant: ChatMessage,
        initialConv: Conversation,
    ) {
        val targetConvId = baseConv.id
        val currentCfg = host.settings.value
        val startMs = System.currentTimeMillis()
        var firstTokenAt: Long? = null
        val streamLock = Any()
        val checkpointMutex = Mutex()
        val isBackgroundRunMode = baseConv.builderMode.usesEmergentHarness
        val resumeHasPriorContent = continueFromMsg != null && continueFromMsg.content.isNotBlank()
        val seededAttemptLogs = buildList {
            addAll(continueFromMsg?.attemptLogs.orEmpty())
            if (isBackgroundRunMode && continueFromMsg != null && !continueFromMsg.isBackgroundRun && resumeHasPriorContent) {
                add(
                    AgentAttemptLog(
                        id = StudioFormatUtils.generateId(),
                        attempt = 0,
                        round = 0,
                        phase = "stopped",
                        narrative = continueFromMsg.content.trim(),
                        statusText = continueFromMsg.statusText ?: "Sesi sebelumnya",
                        toolCount = continueFromMsg.toolEvents?.size ?: 0,
                        timestamp = continueFromMsg.createdAt,
                    ),
                )
            }
        }
        val preserveResumedFinalContent = if (!isBackgroundRunMode) {
            continueFromMsg?.content.orEmpty()
        } else if (continueFromMsg != null && continueFromMsg.isBackgroundRun && !continueFromMsg.stopped && continueFromMsg.error.isNullOrBlank()) {
            continueFromMsg.content
        } else {
            ""
        }

        val contentBuf = StringBuilder(preserveResumedFinalContent)
        val liveRoundBuf = StringBuilder()
        val attemptLogs = seededAttemptLogs.toMutableList()
        val attemptOffset = attemptLogs.maxOfOrNull { it.attempt }?.coerceAtLeast(0) ?: 0
        var currentAttemptNum = (attemptOffset + 1).coerceAtLeast(1)
        var currentRoundNum = 1
        var roundStartedAtMs = startMs
        var roundToolStartIdx = continueFromMsg?.toolEvents?.size ?: 0
        var lastRoundError: String? = null
        val thoughtBuf = StringBuilder(continueFromMsg?.thought.orEmpty())
        var toolEvents = continueFromMsg?.toolEvents.orEmpty()
        var generatedAttachments = continueFromMsg?.attachments.orEmpty()
        var latestClarification: EmergentClarification? = continueFromMsg?.clarification
        var latestPlan: EmergentPlan? = continueFromMsg?.plan
            ?: baseConv.workspace?.plan?.takeIf { continueFromMsg != null }
        var latestGrounding: GroundingMetadataInfo? = continueFromMsg?.grounding
        var latestUsage: TokenUsage? = continueFromMsg?.usage
        var attemptBaseUsage: TokenUsage? = continueFromMsg?.usage
        var latestWs: VirtualWorkspace? = baseConv.workspace
        var latestStatusText = ""
        var resolvedModel = baseConv.model
        var finishedWithError: String? = null
        var incompleteReason: String? = null
        var lastEmitAtMs = 0L
        var pendingEmitJob: Job? = null
        var lastCheckpointAtMs = System.currentTimeMillis()
        var pendingCheckpointJob: Job? = null
        var stateVersion = 1L
        var savedVersion = 0L
        var stopRequested = false
        var latestRunJournal: PersistedAgentRunJournal? = continueFromMsg?.runJournal
        var workingConv = initialConv

        fun isStillCurrentHandle(): Boolean = streamHandles[targetConvId]?.generation == handle.generation

        handle.stopImmediateHook = {
            synchronized(streamLock) {
                stopRequested = true
                pendingEmitJob?.cancel()
                pendingEmitJob = null
                pendingCheckpointJob?.cancel()
                pendingCheckpointJob = null
            }
        }

        host.sessionRegistry.updateStreamState(
            targetConvId,
            ActiveStreamState(
                conversationId = targetConvId,
                messageId = assistantMsgId,
                isStreaming = true,
                content = contentBuf.toString(),
                thought = thoughtBuf.toString(),
                toolEvents = toolEvents,
                attachments = generatedAttachments,
                clarification = latestClarification,
                plan = latestPlan,
                grounding = latestGrounding,
                usage = latestUsage,
                workspace = latestWs,
                isBackgroundRun = isBackgroundRunMode,
                currentAttempt = currentAttemptNum,
                currentRound = currentRoundNum,
                liveRoundDraft = "",
                attemptLogs = attemptLogs.toList(),
                startedAtMs = startMs,
            ),
        )

        fun buildConvSnapshotLocked(
            isStreamingFlag: Boolean,
            stoppedFlag: Boolean,
            errorMsg: String?,
        ): Conversation {
            val nowMs = System.currentTimeMillis()
            val elapsed = max(1L, nowMs - startMs)
            val finalContent = contentBuf.toString()
            val finalThought = thoughtBuf.toString().ifBlank { null }
            val draftLen = liveRoundBuf.length + attemptLogs.sumOf { it.narrative.length }
            val outTokens = (finalContent.length + draftLen + (finalThought?.length ?: 0) + 3) / 4
            val snapshotMsg = ChatMessage(
                id = assistantMsgId,
                role = "assistant",
                content = finalContent,
                thought = finalThought,
                statusText = latestStatusText.ifBlank { null },
                toolEvents = toolEvents.ifEmpty { null },
                attachments = generatedAttachments.ifEmpty { null },
                clarification = latestClarification,
                plan = latestPlan,
                grounding = latestGrounding,
                createdAt = placeholderAssistant.createdAt,
                model = resolvedModel,
                usage = latestUsage,
                metrics = StreamMetrics(
                    ttftMs = firstTokenAt?.let { it - startMs },
                    durationMs = elapsed,
                    tokensPerSec = (outTokens * 1000.0) / elapsed,
                ),
                isStreaming = isStreamingFlag,
                stopped = stoppedFlag,
                error = errorMsg,
                isDemo = currentCfg.demoMode,
                isBackgroundRun = isBackgroundRunMode,
                attemptLogs = attemptLogs.takeIf { it.isNotEmpty() }?.toList(),
                backgroundDurationMs = if (isBackgroundRunMode) elapsed else null,
                runJournal = if (isStreamingFlag || stoppedFlag || !errorMsg.isNullOrBlank()) latestRunJournal else null,
            )
            val liveMeta = host.conversations.value.find { it.id == workingConv.id }
            val submittedClarByMsgId = liveMeta?.messages
                ?.mapNotNull { m -> m.clarification?.takeIf { it.submitted }?.let { m.id to it } }
                ?.toMap()
                .orEmpty()
            val mergedWs = mergeStreamingWorkspaceSnapshot(latestWs, liveMeta?.workspace)
            return workingConv.copy(
                title = liveMeta?.title ?: workingConv.title,
                pinned = liveMeta?.pinned ?: workingConv.pinned,
                githubProject = liveMeta?.githubProject ?: workingConv.githubProject,
                contextConfig = liveMeta?.contextConfig ?: workingConv.contextConfig,
                compactedContext = workingConv.compactedContext ?: liveMeta?.compactedContext,
                workspace = mergedWs,
                messages = workingConv.messages.map { m ->
                    val base = if (m.id == assistantMsgId) snapshotMsg else m
                    val persistedClar = submittedClarByMsgId[base.id]
                    if (persistedClar != null && base.clarification?.submitted != true) {
                        base.copy(clarification = persistedClar)
                    } else {
                        base
                    }
                },
                updatedAt = nowMs,
            )
        }

        suspend fun persistCheckpointNow(
            isStreamingFlag: Boolean = true,
            stoppedFlag: Boolean = false,
            errorMsg: String? = null,
            force: Boolean = false,
        ) {
            withContext(NonCancellable) {
                checkpointMutex.withLock {
                    val convLock = host.convMutationLocks.computeIfAbsent(targetConvId) { Mutex() }
                    convLock.withLock {
                        val (ver, convToSave) = synchronized(streamLock) {
                            if (!force && stateVersion == savedVersion) return@withLock
                            lastCheckpointAtMs = System.currentTimeMillis()
                            stateVersion to buildConvSnapshotLocked(isStreamingFlag, stoppedFlag, errorMsg)
                        }
                        host.repository.saveConversation(convToSave)
                        synchronized(streamLock) {
                            if (ver > savedVersion) savedVersion = ver
                        }
                    }
                }
            }
        }

        fun scheduleCheckpointSave(urgent: Boolean) {
            val minCheckpointIntervalMs = 750L
            synchronized(streamLock) {
                if (urgent) {
                    pendingCheckpointJob?.cancel()
                    pendingCheckpointJob = host.persistenceFallbackScope.launch {
                        delay(160L)
                        synchronized(streamLock) { pendingCheckpointJob = null }
                        runCatching { persistCheckpointNow(isStreamingFlag = true, force = true) }
                    }
                } else if (pendingCheckpointJob == null) {
                    val nowMs = System.currentTimeMillis()
                    val waitMs = (minCheckpointIntervalMs - (nowMs - lastCheckpointAtMs)).coerceIn(80L, minCheckpointIntervalMs)
                    pendingCheckpointJob = host.scope.launch(Dispatchers.IO) {
                        delay(waitMs)
                        synchronized(streamLock) { pendingCheckpointJob = null }
                        runCatching { persistCheckpointNow(isStreamingFlag = true) }
                    }
                }
            }
        }

        handle.checkpointFlusher = { persistCheckpointNow(isStreamingFlag = true, force = true) }

        fun pushSnapshotLocked() {
            if (stopRequested || !isStillCurrentHandle()) return
            val nowMs = System.currentTimeMillis()
            val elapsed = max(1L, nowMs - startMs)
            val draftLen = liveRoundBuf.length + attemptLogs.sumOf { it.narrative.length }
            val approxOutTokens = (contentBuf.length + draftLen + thoughtBuf.length + 3) / 4
            lastEmitAtMs = nowMs
            host.sessionRegistry.updateStreamState(
                targetConvId,
                ActiveStreamState(
                    conversationId = targetConvId,
                    messageId = assistantMsgId,
                    isStreaming = true,
                    content = contentBuf.toString(),
                    thought = thoughtBuf.toString(),
                    statusText = latestStatusText,
                    toolEvents = toolEvents,
                    attachments = generatedAttachments,
                    clarification = latestClarification,
                    plan = latestPlan,
                    grounding = latestGrounding,
                    usage = latestUsage,
                    metrics = StreamMetrics(
                        ttftMs = firstTokenAt?.let { it - startMs },
                        durationMs = elapsed,
                        tokensPerSec = (approxOutTokens * 1000.0) / elapsed,
                    ),
                    workspace = latestWs,
                    isBackgroundRun = isBackgroundRunMode,
                    currentAttempt = currentAttemptNum,
                    currentRound = currentRoundNum,
                    liveRoundDraft = liveRoundBuf.toString(),
                    attemptLogs = attemptLogs.toList(),
                    startedAtMs = startMs,
                ),
            )
        }

        fun requestSnapshotEmit(immediate: Boolean = false, status: String? = null) {
            val minIntervalMs = 55L
            synchronized(streamLock) {
                if (stopRequested || !isStillCurrentHandle()) return
                if (status != null) latestStatusText = status
                val nowMs = System.currentTimeMillis()
                if (immediate || (nowMs - lastEmitAtMs >= minIntervalMs)) {
                    pendingEmitJob?.cancel()
                    pendingEmitJob = null
                    pushSnapshotLocked()
                } else if (pendingEmitJob == null) {
                    val waitMs = (minIntervalMs - (nowMs - lastEmitAtMs)).coerceAtLeast(16L)
                    pendingEmitJob = host.scope.launch(Dispatchers.Default) {
                        delay(waitMs)
                        synchronized(streamLock) {
                            pendingEmitJob = null
                            pushSnapshotLocked()
                        }
                    }
                }
            }
        }

        handle.markClarificationSubmittedHook = { clarMsgId, summary ->
            synchronized(streamLock) {
                if (assistantMsgId == clarMsgId && latestClarification != null) {
                    latestClarification = latestClarification!!.copy(submitted = true, submittedSummary = summary)
                }
                workingConv = workingConv.copy(
                    messages = workingConv.messages.map { m ->
                        if (m.id == clarMsgId && m.clarification != null) {
                            m.copy(clarification = m.clarification.copy(submitted = true, submittedSummary = summary))
                        } else {
                            m
                        }
                    },
                )
                stateVersion += 1
            }
            requestSnapshotEmit(immediate = true)
        }

        fun flushActiveRoundIntoAttemptLogLocked(phase: String, errorText: String? = null) {
            if (!isBackgroundRunMode) return
            val cleanNarrative = liveRoundBuf.toString().trim()
            val toolsUsed = (toolEvents.size - roundToolStartIdx).coerceAtLeast(0)
            val effectiveErr = errorText?.takeIf { it.isNotBlank() } ?: lastRoundError
            if (cleanNarrative.isBlank() && toolsUsed == 0 && effectiveErr.isNullOrBlank()) {
                liveRoundBuf.clear()
                return
            }
            val nowMs = System.currentTimeMillis()
            attemptLogs.add(
                AgentAttemptLog(
                    id = StudioFormatUtils.generateId(),
                    attempt = currentAttemptNum,
                    round = currentRoundNum,
                    phase = phase,
                    narrative = cleanNarrative,
                    statusText = latestStatusText,
                    errorSummary = effectiveErr,
                    toolCount = toolsUsed,
                    durationMs = max(1L, nowMs - roundStartedAtMs),
                    timestamp = nowMs,
                ),
            )
            liveRoundBuf.clear()
            lastRoundError = null
            roundToolStartIdx = toolEvents.size
            stateVersion += 1
        }

        fun buildContinueContextLocked(currentAttempt: Int): String? {
            if (currentAttempt <= 1 && continueFromMsg == null) return null
            val rawContent = contentBuf.toString().ifBlank {
                liveRoundBuf.toString().ifBlank { attemptLogs.lastOrNull { it.narrative.isNotBlank() }?.narrative.orEmpty() }
            }
            val activePlan = latestPlan ?: latestWs?.plan
            val journal = latestRunJournal
            if (toolEvents.isEmpty() && rawContent.isBlank() && activePlan == null && journal == null) return null

            return buildString {
                if (journal != null) {
                    appendLine("[RESUMED RUN JOURNAL — PUTARAN TERAKHIR ${journal.lastCompletedRound + 1}]")
                    appendLine(
                        "Status verifikasi sesi: wroteFiles=${journal.wroteFilesInRun}, buildOrStaticOk=${journal.staticOrBuildVerified}, " +
                            "vmBuildOk=${journal.vmBuildPassedInRun}, e2eOk=${journal.e2ePassedInRun}, browserQaOk=${journal.browserQaPassedInRun}, screenshotOk=${journal.screenshotCapturedInRun}",
                    )
                    if (journal.inspectedFiles.isNotEmpty()) {
                        appendLine("File sudah diinspeksi (${journal.inspectedFiles.size}): ${journal.inspectedFiles.keys.take(15).joinToString(", ")}")
                    }
                    if (journal.touchedFiles.isNotEmpty()) {
                        appendLine("File sudah dimodifikasi (${journal.touchedFiles.size}): ${journal.touchedFiles.keys.take(15).joinToString(", ")}")
                    }
                    journal.lastVerifyFailureHint?.takeIf { it.isNotBlank() }?.let { err ->
                        appendLine("Catatan kegagalan verifikasi terakhir: $err")
                    }
                    appendLine()
                }
                if (activePlan != null) {
                    val doneCnt = activePlan.tasks.count { it.status == "completed" }
                    appendLine("[EMERGENT BUILD PLAN AKTIF: ${activePlan.title} ($doneCnt/${activePlan.tasks.size} selesai, status=${activePlan.status})]")
                    activePlan.tasks.forEach { t ->
                        val det = t.detail?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                        appendLine("- [${t.status}] taskId=\"${t.id}\": ${t.title}$det")
                    }
                    appendLine()
                }
                if (toolEvents.isNotEmpty()) {
                    appendLine("[PROGRES TOOL & TRACING YANG SUDAH TERSIMPAN DI MEMORI LOKAL]")
                    toolEvents.takeLast(25).forEach { ev ->
                        val res = ev.resultSummary?.takeIf { it.isNotBlank() }?.let { " -> $it" }.orEmpty()
                        appendLine("- [${ev.status}] ${ev.name}(${ev.argsSummary})$res")
                    }
                }
                val wsFiles = latestWs?.files?.keys?.sorted().orEmpty()
                if (wsFiles.isNotEmpty()) {
                    appendLine("File workspace saat ini (${wsFiles.size}): ${wsFiles.take(35).joinToString(", ")}")
                }
                if (rawContent.isNotBlank()) {
                    appendLine("\n[TEKS PARSIAL SEBELUMNYA]")
                    append(rawContent.takeLast(5500))
                }
            }.trim()
        }

        fun updateAgentNotification(detail: String, forceNotif: Boolean = false) {
            if (stopRequested || !isStillCurrentHandle()) return
            refreshNotification(detail, forceNotif)
        }

        var shouldAutoSyncToVmAfterStream = false
        try {
            if (isNewConversation && host.activeConversationId.value == targetConvId) {
                host.settingsStore.saveActiveConversationId(targetConvId)
            }
            host.convMutationLocks.computeIfAbsent(targetConvId) { Mutex() }.withLock {
                host.repository.saveConversation(initialConv)
            }

            val initialWsFiles = baseConv.workspace?.files.orEmpty()
            if (workingConv.builderMode.usesEmergentHarness && initialWsFiles.isNotEmpty()) {
                val promptPreview = workingConv.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
                    .replace('\n', ' ').trim().take(42)
                runCatching {
                    WorkspaceGitEngine.commitWorkspaceSnapshot(
                        filesDir = host.application.filesDir,
                        conversationId = workingConv.id,
                        files = initialWsFiles,
                        commitMessage = "auto(pre-agent): sebelum ${promptPreview.ifBlank { "build" }}",
                    )
                }
            }

            val resolvedCtx = ContextManagerEngine.resolveEffectiveContextConfig(currentCfg, workingConv)
            val assistantIndex = workingConv.messages.indexOfFirst { it.id == assistantMsgId }
            val historyMsgs = if (assistantIndex >= 0) workingConv.messages.take(assistantIndex) else workingConv.messages.dropLast(1)
            if (resolvedCtx.contextMode == ContextMode.SMART_ROLLING && resolvedCtx.autoSummarize) {
                val windowStart = max(0, historyMsgs.size - resolvedCtx.recentMessages)
                val archived = workingConv.compactedContext?.archivedCount ?: 0
                if (windowStart - archived >= resolvedCtx.compactBatchSize) {
                    val sliceToArchive = historyMsgs.subList(archived, windowStart)
                    geminiEngine.compactContextIncremental(
                        messagesToCompact = sliceToArchive,
                        existingSummary = workingConv.compactedContext?.summaryPrefix,
                        model = workingConv.model,
                        rawApiKeys = currentCfg.apiKey,
                        geminiBaseUrl = currentCfg.geminiBaseUrl,
                        onProgress = { p -> requestSnapshotEmit(immediate = true, status = p) },
                    ).onSuccess { mergedSummary ->
                        val nextCompacted = CompactedContextState(
                            mode = "ai-summary",
                            summaryPrefix = mergedSummary,
                            keepRecentCount = resolvedCtx.recentMessages,
                            archivedCount = windowStart,
                            estimatedTokens = StudioFormatUtils.estimateTokens(mergedSummary),
                        )
                        workingConv = workingConv.copy(compactedContext = nextCompacted)
                        host.repository.saveConversation(workingConv)
                    }
                }
            }

            val latestPrompt = historyMsgs.lastOrNull()?.content.orEmpty()
            val apiHistory = withContext(Dispatchers.Default) {
                ContextManagerEngine.buildEffectiveApiHistory(
                    messages = historyMsgs,
                    compacted = workingConv.compactedContext,
                    cfg = resolvedCtx,
                    latestUserPrompt = latestPrompt,
                    maxHistoryMessages = currentCfg.maxHistoryMessages,
                )
            }

            val maxAttemptRetries = if (currentCfg.autoContinueOnError) currentCfg.autoContinueMaxRetries else 1
            var attempt = 0
            updateAgentNotification("Menghubungkan ke ${ModelCatalog.getModelInfo(workingConv.model).name}…", forceNotif = true)

            while (attempt < maxAttemptRetries) {
                attempt += 1
                finishedWithError = null
                incompleteReason = null
                var retryRequested = false
                synchronized(streamLock) {
                    currentAttemptNum = attemptOffset + attempt
                    if (attempt > 1) attemptBaseUsage = latestUsage
                    liveRoundBuf.clear()
                    lastRoundError = null
                    roundStartedAtMs = System.currentTimeMillis()
                    roundToolStartIdx = toolEvents.size
                    stateVersion += 1
                }
                val (continueTextSnapshot, initialJournalSnapshot) = synchronized(streamLock) {
                    buildContinueContextLocked(attempt) to latestRunJournal
                }

                geminiEngine.runChatStream(
                    model = workingConv.model,
                    messages = apiHistory,
                    settings = currentCfg,
                    builderMode = workingConv.builderMode,
                    workspaceInitial = latestWs,
                    githubProject = workingConv.githubProject,
                    sessionSystemInstruction = workingConv.sessionSystemInstruction,
                    continueFrom = continueTextSnapshot,
                    remotionRenderCacheDir = File(host.application.cacheDir, "remotion_renders"),
                    offlineTtsFallback = { script ->
                        val ttsCacheDir = File(host.application.cacheDir, "remotion_tts").apply { mkdirs() }
                        ttsController.synthesizeToWavBytes(ttsCacheDir, script)
                    },
                    callbacks = object : GeminiStreamCallbacks {
                        override fun onRoundStarted(roundIndex: Int) {
                            synchronized(streamLock) {
                                currentRoundNum = roundIndex + 1
                                roundStartedAtMs = System.currentTimeMillis()
                                roundToolStartIdx = toolEvents.size
                                liveRoundBuf.clear()
                                lastRoundError = null
                                stateVersion += 1
                            }
                            if (isBackgroundRunMode) requestSnapshotEmit(immediate = false)
                            if (roundIndex > 0) updateAgentNotification("Putaran ${roundIndex + 1}: Memproses dengan AI…", forceNotif = true)
                        }

                        override fun onDelta(text: String) {
                            val chars = synchronized(streamLock) {
                                if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                if (isBackgroundRunMode) {
                                    liveRoundBuf.append(text)
                                    stateVersion += 1
                                    liveRoundBuf.length
                                } else {
                                    contentBuf.append(text)
                                    stateVersion += 1
                                    contentBuf.length
                                }
                            }
                            requestSnapshotEmit(immediate = false)
                            scheduleCheckpointSave(urgent = false)
                            val notifLabel = if (isBackgroundRunMode) {
                                "Agen latar belakang • Putaran $currentRoundNum ($chars kar.)"
                            } else {
                                "Mengalirkan respons ($chars kar.) • Tersimpan lokal"
                            }
                            updateAgentNotification(notifLabel)
                        }

                        override fun onThought(text: String) {
                            synchronized(streamLock) {
                                if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                thoughtBuf.append(text)
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = false)
                            scheduleCheckpointSave(urgent = false)
                        }

                        override fun onStatus(message: String) {
                            requestSnapshotEmit(immediate = true, status = message)
                            updateAgentNotification(message)
                        }

                        override fun onToolEvent(event: ToolTraceItem) {
                            synchronized(streamLock) {
                                val existingIdx = toolEvents.indexOfFirst { it.id == event.id }
                                toolEvents = if (existingIdx >= 0) {
                                    toolEvents.toMutableList().apply { set(existingIdx, event) }
                                } else {
                                    toolEvents + event
                                }
                                if (event.status == "error" && !event.resultSummary.isNullOrBlank()) {
                                    lastRoundError = event.resultSummary
                                }
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                            val toolLabel = if (event.status == "running") "Menjalankan ${event.name}" else "Selesai ${event.name}"
                            updateAgentNotification("$toolLabel (${event.argsSummary.take(40)})", forceNotif = true)
                        }

                        override fun onClarification(clarification: EmergentClarification) {
                            synchronized(streamLock) {
                                latestClarification = clarification
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onPlan(plan: EmergentPlan) {
                            synchronized(streamLock) {
                                latestPlan = plan
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {
                            synchronized(streamLock) {
                                latestWs = workspace
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onGrounding(grounding: GroundingMetadataInfo) {
                            synchronized(streamLock) {
                                latestGrounding = grounding
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onUsage(usage: TokenUsage) {
                            synchronized(streamLock) {
                                latestUsage = addTokenUsage(attemptBaseUsage, usage)
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = false)
                            scheduleCheckpointSave(urgent = false)
                        }

                        override fun onGeneratedImage(
                            mimeType: String,
                            base64Data: String,
                            fileName: String?,
                            badgeLabel: String?,
                            viewport: String?,
                            comparisonGroup: String?,
                            qaRoute: String?,
                            qaTarget: String?,
                            qaRoundLabel: String?,
                            qaMetricsSummary: String?,
                        ) {
                            val savedAtt = host.repository.saveGeneratedImageAttachment(
                                mimeType = mimeType,
                                base64Data = base64Data,
                                namePrefix = if (badgeLabel != null) "visual_qa" else "gemini_asset",
                                explicitFileName = fileName,
                                badgeLabel = badgeLabel,
                                viewport = viewport,
                                comparisonGroup = comparisonGroup,
                                qaRoute = qaRoute,
                                qaTarget = qaTarget,
                                qaRoundLabel = qaRoundLabel,
                                qaMetricsSummary = qaMetricsSummary,
                            ) ?: return
                            synchronized(streamLock) {
                                if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                generatedAttachments = generatedAttachments + savedAtt
                                stateVersion += 1
                            }
                            val imgStatus = if (!badgeLabel.isNullOrBlank()) "Screenshot Visual QA ($badgeLabel) diterima" else "Gambar AI diterima"
                            requestSnapshotEmit(immediate = true, status = imgStatus)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onGeneratedMediaFile(
                            mimeType: String,
                            filePath: String,
                            fileName: String?,
                            badgeLabel: String?,
                            viewport: String?,
                            comparisonGroup: String?,
                            qaRoundLabel: String?,
                            qaMetricsSummary: String?,
                        ): String? {
                            val srcFile = File(filePath)
                            val savedAtt = host.repository.saveGeneratedFileAttachment(
                                sourceFile = srcFile,
                                mimeType = mimeType,
                                explicitFileName = fileName,
                                badgeLabel = badgeLabel,
                                viewport = viewport,
                                comparisonGroup = comparisonGroup,
                                qaRoundLabel = qaRoundLabel,
                                qaMetricsSummary = qaMetricsSummary,
                            ) ?: return null
                            if (savedAtt.previewUri != srcFile.absolutePath) runCatching { srcFile.delete() }
                            synchronized(streamLock) {
                                if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                generatedAttachments = generatedAttachments + savedAtt
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true, status = "Video ${savedAtt.name} siap diputar & diunduh")
                            scheduleCheckpointSave(urgent = true)
                            return savedAtt.previewUri
                        }

                        override fun onIncomplete(reason: String, retryable: Boolean) {
                            synchronized(streamLock) {
                                latestStatusText = reason
                                stateVersion += 1
                            }
                            incompleteReason = reason
                            if (retryable && attempt < maxAttemptRetries) retryRequested = true
                        }

                        override fun onRoundCommitted(roundIndex: Int, roundText: String, isIntermediate: Boolean, reason: String?) {
                            if (!isBackgroundRunMode) return
                            val cleanRound = roundText.trim()
                            val nowMs = System.currentTimeMillis()
                            synchronized(streamLock) {
                                val roundToolsUsed = (toolEvents.size - roundToolStartIdx).coerceAtLeast(0)
                                val phaseTag = when {
                                    reason?.startsWith("verify_gate") == true -> "verifying"
                                    !isIntermediate -> "completed"
                                    latestPlan?.status?.equals("verifying", ignoreCase = true) == true -> "verifying"
                                    latestPlan?.status?.equals("planning", ignoreCase = true) == true && roundIndex == 0 -> "planning"
                                    else -> "building"
                                }
                                if (isIntermediate) {
                                    val errHint = lastRoundError ?: reason?.takeIf { it.startsWith("verify_gate") }?.let {
                                        "Belum lolos gerbang verifikasi otomatis"
                                    }
                                    if (cleanRound.isNotBlank() || roundToolsUsed > 0 || !errHint.isNullOrBlank()) {
                                        attemptLogs.add(
                                            AgentAttemptLog(
                                                id = StudioFormatUtils.generateId(),
                                                attempt = currentAttemptNum,
                                                round = roundIndex + 1,
                                                phase = phaseTag,
                                                narrative = cleanRound,
                                                statusText = latestStatusText,
                                                errorSummary = errHint,
                                                toolCount = roundToolsUsed,
                                                durationMs = max(1L, nowMs - roundStartedAtMs),
                                                timestamp = nowMs,
                                            ),
                                        )
                                    }
                                    liveRoundBuf.clear()
                                    lastRoundError = null
                                    roundToolStartIdx = toolEvents.size
                                } else {
                                    val finalText = cleanRound.ifBlank { liveRoundBuf.toString().trim() }
                                    if (finalText.isNotBlank()) {
                                        contentBuf.clear()
                                        contentBuf.append(finalText)
                                    }
                                    liveRoundBuf.clear()
                                    lastRoundError = null
                                }
                                stateVersion += 1
                            }
                            requestSnapshotEmit(immediate = true)
                            scheduleCheckpointSave(urgent = true)
                        }

                        override fun onFinish(usedModel: String, finishReason: String?) {
                            synchronized(streamLock) {
                                resolvedModel = usedModel
                                if (isBackgroundRunMode &&
                                    contentBuf.isBlank() &&
                                    liveRoundBuf.isNotBlank() &&
                                    finishedWithError == null &&
                                    incompleteReason == null
                                ) {
                                    contentBuf.append(liveRoundBuf.toString().trim())
                                    liveRoundBuf.clear()
                                }
                                stateVersion += 1
                            }
                        }

                        override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) {
                            synchronized(streamLock) {
                                latestRunJournal = journal
                                stateVersion += 1
                            }
                        }

                        override fun onError(message: String, retryable: Boolean) {
                            finishedWithError = message
                            if (retryable && attempt < maxAttemptRetries) retryRequested = true
                            if (isBackgroundRunMode) {
                                synchronized(streamLock) {
                                    lastRoundError = message
                                    if (retryRequested) flushActiveRoundIntoAttemptLogLocked(phase = "retrying", errorText = message)
                                }
                            }
                        }
                    },
                    steeringMessageDrain = {
                        buildList {
                            while (true) {
                                val next = handle.pendingSteeringQueue.poll() ?: break
                                add(next)
                            }
                        }
                    },
                    initialRunJournal = initialJournalSnapshot,
                )

                if (!retryRequested) break
                requestSnapshotEmit(immediate = true, status = "Auto-Continue ($attempt/$maxAttemptRetries)…")
                scheduleCheckpointSave(urgent = true)
                delay(1200)
            }

            val isInterruptedIncomplete = finishedWithError != null || incompleteReason != null
            synchronized(streamLock) {
                pendingEmitJob?.cancel()
                pendingEmitJob = null
                pendingCheckpointJob?.cancel()
                pendingCheckpointJob = null
                if (isBackgroundRunMode && isInterruptedIncomplete && liveRoundBuf.isNotBlank()) {
                    flushActiveRoundIntoAttemptLogLocked(
                        phase = if (finishedWithError != null) "error" else "stopped",
                        errorText = finishedWithError ?: incompleteReason,
                    )
                }
                stateVersion += 1
            }
            persistCheckpointNow(isStreamingFlag = false, stoppedFlag = isInterruptedIncomplete, errorMsg = finishedWithError, force = true)
            val postWsSnapshot = synchronized(streamLock) { latestWs }
            val postWsFiles = postWsSnapshot?.files.orEmpty()
            val needsPostTurnVmSync = postWsSnapshot != null && (
                postWsSnapshot.daytonaSandboxId.isNullOrBlank() ||
                    !postWsSnapshot.vmBacked ||
                    postWsSnapshot.deletedPaths.isNotEmpty() ||
                    (isInterruptedIncomplete && postWsFiles != baseConv.workspace?.files)
                )
            if (workingConv.builderMode.usesEmergentHarness && postWsFiles.isNotEmpty() && postWsFiles != baseConv.workspace?.files) {
                val planTitle = synchronized(streamLock) { (latestPlan ?: latestWs?.plan)?.title }
                val snapLabel = if (isInterruptedIncomplete) {
                    "auto(checkpoint): ${planTitle?.take(38) ?: "progress"}"
                } else {
                    "auto(emergent): ${planTitle?.take(40) ?: workingConv.title.take(40)}"
                }
                withContext(NonCancellable) {
                    runCatching {
                        WorkspaceGitEngine.commitWorkspaceSnapshot(host.application.filesDir, workingConv.id, postWsFiles, snapLabel)
                    }
                }
            }
            shouldAutoSyncToVmAfterStream = workingConv.builderMode.usesEmergentHarness &&
                currentCfg.daytonaApiKey.isNotBlank() &&
                postWsFiles.isNotEmpty() &&
                needsPostTurnVmSync
            host.refreshKeyPoolStatus(false)

            val finalSnapshotContent = synchronized(streamLock) { contentBuf.toString() }
            if (!isInterruptedIncomplete && host.settings.value.soundChime) {
                host.scope.launch { SoundChimePlayer.playCompletionChime() }
            }
            if (finishedWithError == null && host.settings.value.autoOpenArtifacts && host.activeConversationId.value == targetConvId) {
                val arts = withContext(Dispatchers.Default) {
                    ArtifactEngine.extractArtifactsFromMarkdown(assistantMsgId, finalSnapshotContent)
                }
                if (arts.isNotEmpty()) host.setActiveArtifactFor(targetConvId, arts.first())
            }
        } catch (_: CancellationException) {
            synchronized(streamLock) {
                pendingEmitJob?.cancel()
                pendingEmitJob = null
                pendingCheckpointJob?.cancel()
                pendingCheckpointJob = null
                toolEvents = toolEvents.map { ev ->
                    if (ev.status == "running") ev.copy(status = "error", resultSummary = ev.resultSummary ?: "Dihentikan — progres tersimpan") else ev
                }
                if (isBackgroundRunMode) flushActiveRoundIntoAttemptLogLocked(phase = "stopped", errorText = "Dihentikan oleh pengguna")
                stateVersion += 1
            }
            persistCheckpointNow(isStreamingFlag = false, stoppedFlag = true, errorMsg = null, force = true)
        } catch (t: Throwable) {
            synchronized(streamLock) {
                pendingEmitJob?.cancel()
                pendingEmitJob = null
                pendingCheckpointJob?.cancel()
                pendingCheckpointJob = null
                toolEvents = toolEvents.map { ev ->
                    if (ev.status == "running") ev.copy(status = "error", resultSummary = ev.resultSummary ?: "Terhenti — progres tersimpan") else ev
                }
                if (isBackgroundRunMode) {
                    flushActiveRoundIntoAttemptLogLocked(
                        phase = "error",
                        errorText = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
                    )
                }
                stateVersion += 1
            }
            val errMsg = t.message?.takeIf { it.isNotBlank() }
                ?: "Proses AI terhenti tak terduga (${t.javaClass.simpleName}). Progres sudah tersimpan lokal."
            runCatching {
                persistCheckpointNow(isStreamingFlag = false, stoppedFlag = true, errorMsg = errMsg, force = true)
            }
        } finally {
            pendingEmitJob?.cancel()
            pendingCheckpointJob?.cancel()
            handle.checkpointFlusher = null
            handle.stopImmediateHook = null
            handle.markClarificationSubmittedHook = null
            val removedThis = streamHandles.remove(targetConvId, handle)
            if (removedThis) {
                StudioRepository.markConversationStreaming(targetConvId, false)
                host.sessionRegistry.clearStreamStateIfMatches(targetConvId, assistantMsgId)
            }
            refreshNotification(null, true)
            if (shouldAutoSyncToVmAfterStream) {
                host.scope.launch {
                    onAutoSyncNeeded(targetConvId, "emergent-turn")
                }
            }
        }
    }
}
