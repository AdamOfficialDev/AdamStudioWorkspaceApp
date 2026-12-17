package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
import com.adamstudio.workspace.data.local.SecretVaultUnavailableException
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.SidebarDateBucket
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.service.WorkspaceSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val db = StudioDatabase.getInstance(application)
    internal val repository = StudioRepository(db.conversationDao(), application.filesDir)
    internal val settingsStore = SettingsStore(application)
    val keyPoolManager = KeyPoolCooldownManager(settingsStore)
    val gitHubClient = GitHubClient()
    val daytonaClient = DaytonaClient()
    val geminiEngine = GeminiEngine(keyPoolManager, gitHubClient, daytonaClient)
    val isVaultEncryptionReady: Boolean
        get() = settingsStore.isEncryptionReady
    var pendingExportBytes: ByteArray? = null

    internal val wavRecorder = WavAudioRecorder()
    internal val speechHelper = AndroidSpeechHelper(application)
    internal val ttsController = StudioTtsController(application)

    internal val sessionRegistry = StudioSessionRegistry()

    val settings: StateFlow<AppSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val conversations: StateFlow<List<Conversation>> = repository.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeConversationId: StateFlow<String?> = sessionRegistry.activeConversationId.asStateFlow()

    val activeSessionKey: StateFlow<String> = combine(
        activeConversationId,
        sessionRegistry.activeNewSessionKey,
    ) { id, newKey ->
        id ?: newKey
    }.stateIn(viewModelScope, SharingStarted.Eagerly, sessionRegistry.currentSessionKey())

    val activeModelId: StateFlow<String> = settingsStore.activeModelIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, ModelCatalog.DEFAULT_MODEL_ID)

    val activeConversation: StateFlow<Conversation?> = combine(
        conversations,
        activeConversationId,
    ) { list, activeId ->
        if (activeId == null) null else list.find { it.id == activeId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val streamStatesByConv: StateFlow<Map<String, ActiveStreamState>> =
        sessionRegistry.streamStatesByConv.asStateFlow()

    val activeStreamingConvIds: StateFlow<Set<String>> = streamStatesByConv
        .map { map -> map.filterValues { it.isStreaming }.keys }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val streamState: StateFlow<ActiveStreamState> = combine(
        streamStatesByConv,
        activeConversationId,
    ) { map, activeId ->
        if (activeId == null) ActiveStreamState() else map[activeId] ?: ActiveStreamState()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ActiveStreamState())

    internal val _keyPoolSummary = MutableStateFlow<KeyPoolStatusSummary?>(null)
    val keyPoolSummary: StateFlow<KeyPoolStatusSummary?> = _keyPoolSummary.asStateFlow()

    internal val _builderModeDraft = MutableStateFlow(BuilderMode.CHAT)
    val builderModeDraft: StateFlow<BuilderMode> = _builderModeDraft.asStateFlow()

    internal val _composerDraft = MutableStateFlow("")
    val composerDraft: StateFlow<String> = _composerDraft.asStateFlow()

    internal val _previousDraftBeforeEnhance = MutableStateFlow<String?>(null)
    val previousDraftBeforeEnhance: StateFlow<String?> = _previousDraftBeforeEnhance.asStateFlow()

    internal val _isEnhancingPrompt = MutableStateFlow(false)
    val isEnhancingPrompt: StateFlow<Boolean> = _isEnhancingPrompt.asStateFlow()

    internal val _composerAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    val composerAttachments: StateFlow<List<Attachment>> = _composerAttachments.asStateFlow()

    internal val _visualTarget = MutableStateFlow<VisualTarget?>(null)
    val visualTarget: StateFlow<VisualTarget?> = _visualTarget.asStateFlow()

    internal val _zenMode = MutableStateFlow(false)
    val zenMode: StateFlow<Boolean> = _zenMode.asStateFlow()

    internal val _sidebarSearch = MutableStateFlow("")
    val sidebarSearch: StateFlow<String> = _sidebarSearch.asStateFlow()

    internal val _sidebarFilter = MutableStateFlow(SidebarFilter.ALL)
    val sidebarFilter: StateFlow<SidebarFilter> = _sidebarFilter.asStateFlow()

    @OptIn(FlowPreview::class)
    private val debouncedSidebarSearch = _sidebarSearch.debounce { q ->
        if (q.isBlank()) 0L else 110L
    }

    val sidebarGroups: StateFlow<List<SidebarGroup>> = combine(
        conversations,
        debouncedSidebarSearch,
        _sidebarFilter,
    ) { list, query, filter ->
        val q = query.trim().lowercase()
        val filtered = list.filter { conv ->
            val passFilter = when (filter) {
                SidebarFilter.ALL -> true
                SidebarFilter.PINNED -> conv.pinned
                SidebarFilter.EMERGENT -> StudioFormatUtils.convIsEmergent(conv)
                SidebarFilter.REANIMATE -> StudioFormatUtils.convIsReanimate(conv)
                SidebarFilter.GITHUB -> StudioFormatUtils.convHasGitHub(conv)
                SidebarFilter.CANVAS -> StudioFormatUtils.convHasCanvas(conv)
            }
            if (!passFilter) return@filter false
            if (q.isEmpty()) return@filter true
            conv.title.lowercase().contains(q) ||
                conv.githubProject?.let { "${it.owner}/${it.repo}".lowercase().contains(q) } == true ||
                conv.messages.any { it.content.lowercase().contains(q) }
        }
        val bucketOrder = listOf(
            SidebarDateBucket.TODAY,
            SidebarDateBucket.YESTERDAY,
            SidebarDateBucket.LAST_7_DAYS,
            SidebarDateBucket.THIS_MONTH,
            SidebarDateBucket.OLDER,
        )
        val grouped = filtered.groupBy { StudioFormatUtils.getDateBucket(it.updatedAt) }
        bucketOrder.mapNotNull { bucket ->
            grouped[bucket]?.takeIf { it.isNotEmpty() }?.let { SidebarGroup(bucket, it) }
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val contextTelemetry: StateFlow<ContextTelemetry> = combine(
        activeConversation,
        settings,
        activeModelId,
    ) { conv, cfg, modelId ->
        val modelInfo = ModelCatalog.getModelInfo(conv?.model ?: modelId)
        val resolved = ContextManagerEngine.resolveEffectiveContextConfig(cfg, conv)
        val est = if (conv != null) {
            val effective = ContextManagerEngine.buildEffectiveApiHistory(
                messages = conv.messages,
                compacted = conv.compactedContext,
                cfg = resolved,
                maxHistoryMessages = cfg.maxHistoryMessages,
            )
            StudioFormatUtils.estimateMessagesTokenTotal(effective) +
                (conv.githubProject?.pinnedFiles?.sumOf { it.tokens } ?: 0)
        } else {
            0
        }
        val pct = min(100, max(0, ((est.toDouble() / modelInfo.contextLimit) * 100.0).toInt()))
        val modeLabel = when (resolved.contextMode) {
            ContextMode.SMART_ROLLING -> "Smart Rolling (${resolved.recentMessages})"
            ContextMode.SLIDING_WINDOW -> "Sliding Window (${resolved.recentMessages})"
            ContextMode.FULL -> "Full History"
        }
        ContextTelemetry(
            tokenEstimate = est,
            contextLimit = modelInfo.contextLimit,
            usagePct = pct,
            isOverFreeTier = est > 250_000,
            modeLabel = modeLabel,
            isCompacted = conv?.compactedContext != null,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ContextTelemetry())

    private data class ConvTelemetryCacheEntry(
        val updatedAt: Long,
        val msgCount: Int,
        val pinned: Boolean,
        val isEmergent: Boolean,
        val isReanimate: Boolean,
        val hasGithub: Boolean,
        val hasCanvas: Boolean,
        val tokens: Int,
        val costUsd: Double,
    )

    private val convTelemetryCache = ConcurrentHashMap<String, ConvTelemetryCacheEntry>()

    val workspaceTelemetrySummary: StateFlow<WorkspaceTelemetrySummary> = conversations
        .map { list ->
            var totalMessages = 0
            var totalTokens = 0
            var totalCost = 0.0
            var pinnedCount = 0
            var emergentCount = 0
            var reanimateCount = 0
            var githubCount = 0
            var canvasCount = 0
            val activeIds = HashSet<String>(list.size * 2)

            list.forEach { conv ->
                activeIds.add(conv.id)
                val cached = convTelemetryCache[conv.id]
                val entry = if (cached != null &&
                    cached.updatedAt == conv.updatedAt &&
                    cached.msgCount == conv.messages.size &&
                    cached.pinned == conv.pinned
                ) {
                    cached
                } else {
                    var convTok = 0
                    var convCost = 0.0
                    conv.messages.forEach { msg ->
                        val u = msg.usage
                        if (u != null) {
                            val msgTok = u.totalTokenCount ?: ((u.promptTokenCount ?: 0) + (u.candidatesTokenCount ?: 0) + (u.thoughtsTokenCount ?: 0))
                            convTok += msgTok
                            convCost += ModelCatalog.estimateCostNumber(msg.model ?: conv.model, u)
                        } else {
                            convTok += StudioFormatUtils.estimateTokens(msg.content)
                        }
                    }
                    ConvTelemetryCacheEntry(
                        updatedAt = conv.updatedAt,
                        msgCount = conv.messages.size,
                        pinned = conv.pinned,
                        isEmergent = StudioFormatUtils.convIsEmergent(conv),
                        isReanimate = StudioFormatUtils.convIsReanimate(conv),
                        hasGithub = StudioFormatUtils.convHasGitHub(conv),
                        hasCanvas = StudioFormatUtils.convHasCanvas(conv),
                        tokens = convTok,
                        costUsd = convCost,
                    ).also { convTelemetryCache[conv.id] = it }
                }

                totalMessages += entry.msgCount
                totalTokens += entry.tokens
                totalCost += entry.costUsd
                if (entry.pinned) pinnedCount += 1
                if (entry.isEmergent) emergentCount += 1
                if (entry.isReanimate) reanimateCount += 1
                if (entry.hasGithub) githubCount += 1
                if (entry.hasCanvas) canvasCount += 1
            }
            convTelemetryCache.keys.retainAll(activeIds)

            WorkspaceTelemetrySummary(
                totalSessions = list.size,
                totalMessages = totalMessages,
                totalTokens = totalTokens,
                totalCostUsd = totalCost,
                pinnedCount = pinnedCount,
                emergentCount = emergentCount,
                reanimateCount = reanimateCount,
                githubCount = githubCount,
                canvasCount = canvasCount,
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, WorkspaceTelemetrySummary())

    private data class ArtifactCacheEntry(
        val contentLen: Int,
        val contentHash: Int,
        val items: List<ArtifactItem>,
    )

    private val messageArtifactCache = ConcurrentHashMap<String, ArtifactCacheEntry>()

    val activeArtifacts: StateFlow<List<ArtifactItem>> = activeConversation
        .map { conv ->
            val msgs = conv?.messages ?: return@map emptyList()
            val out = mutableListOf<ArtifactItem>()
            msgs.forEach { msg ->
                if (msg.role == "assistant" && msg.content.contains("```")) {
                    val len = msg.content.length
                    val hash = msg.content.hashCode()
                    val cached = messageArtifactCache[msg.id]
                    val extracted = if (cached != null && cached.contentLen == len && cached.contentHash == hash) {
                        cached.items
                    } else {
                        ArtifactEngine.extractArtifactsFromMarkdown(msg.id, msg.content).also { items ->
                            if (messageArtifactCache.size > 400) messageArtifactCache.clear()
                            messageArtifactCache[msg.id] = ArtifactCacheEntry(len, hash, items)
                        }
                    }
                    out.addAll(extracted)
                }
            }
            out
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    internal val _activeDialog = MutableStateFlow<StudioDialog?>(null)
    val activeDialog: StateFlow<StudioDialog?> = _activeDialog.asStateFlow()

    internal val _activeArtifact = MutableStateFlow<ArtifactItem?>(null)
    val activeArtifact: StateFlow<ArtifactItem?> = _activeArtifact.asStateFlow()

    internal val _workspaceSheetOpen = MutableStateFlow(false)
    val workspaceSheetOpen: StateFlow<Boolean> = _workspaceSheetOpen.asStateFlow()

    internal val _activeRunInspectorMessageId = MutableStateFlow<String?>(null)
    val activeRunInspectorMessageId: StateFlow<String?> = _activeRunInspectorMessageId.asStateFlow()

    internal val _isRecordingAudio = MutableStateFlow(false)
    val isRecordingAudio: StateFlow<Boolean> = _isRecordingAudio.asStateFlow()

    internal val _recordingSeconds = MutableStateFlow(0)
    val recordingSeconds: StateFlow<Int> = _recordingSeconds.asStateFlow()

    internal val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    internal val _transcribeStatus = MutableStateFlow("")
    val transcribeStatus: StateFlow<String> = _transcribeStatus.asStateFlow()

    internal val _playingTtsMessageId = MutableStateFlow<String?>(null)
    val playingTtsMessageId: StateFlow<String?> = _playingTtsMessageId.asStateFlow()

    internal val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    internal fun defaultTerminalWelcomeEntries(cwd: String = "~/adam-app"): List<TerminalEntry> = listOf(
        TerminalEntry(
            id = "welcome",
            kind = "system",
            output = "Daytona Cloud Terminal siap. Ketik 'help' untuk daftar perintah lokal, gunakan ↑/↓ untuk riwayat, atau tekan Deploy untuk menjalankan preview.",
            cwd = cwd,
        )
    )

    internal val terminalEntriesByConv: ConcurrentHashMap<String, List<TerminalEntry>>
        get() = sessionRegistry.terminalEntriesByConv
    internal val terminalCwdByConv: ConcurrentHashMap<String, String>
        get() = sessionRegistry.terminalCwdByConv
    internal val commandHistoryByConv: ConcurrentHashMap<String, List<String>>
        get() = sessionRegistry.commandHistoryByConv
    internal val vmTelemetryByConv: ConcurrentHashMap<String, DaytonaVmTelemetry>
        get() = sessionRegistry.vmTelemetryByConv
    internal val vmTelemetryHistoryByConv: ConcurrentHashMap<String, List<DaytonaVmTelemetry>>
        get() = sessionRegistry.vmTelemetryHistoryByConv
    internal val vmTelemetryErrorByConv: ConcurrentHashMap<String, String>
        get() = sessionRegistry.vmTelemetryErrorByConv
    internal val debouncedVmSyncJobs = ConcurrentHashMap<String, Job>()

    internal val _terminalEntries = MutableStateFlow(defaultTerminalWelcomeEntries())
    val terminalEntries: StateFlow<List<TerminalEntry>> = _terminalEntries.asStateFlow()

    internal val _terminalCwd = MutableStateFlow("~/adam-app")
    val terminalCwd: StateFlow<String> = _terminalCwd.asStateFlow()

    internal val _commandHistory = MutableStateFlow<List<String>>(emptyList())
    val commandHistory: StateFlow<List<String>> = _commandHistory.asStateFlow()

    internal val _vmTelemetry = MutableStateFlow<DaytonaVmTelemetry?>(null)
    val vmTelemetry: StateFlow<DaytonaVmTelemetry?> = _vmTelemetry.asStateFlow()

    internal val _vmTelemetryHistory = MutableStateFlow<List<DaytonaVmTelemetry>>(emptyList())
    val vmTelemetryHistory: StateFlow<List<DaytonaVmTelemetry>> = _vmTelemetryHistory.asStateFlow()

    internal val _vmTelemetryLoading = MutableStateFlow(false)
    val vmTelemetryLoading: StateFlow<Boolean> = _vmTelemetryLoading.asStateFlow()

    internal val _vmTelemetryError = MutableStateFlow<String?>(null)
    val vmTelemetryError: StateFlow<String?> = _vmTelemetryError.asStateFlow()

    internal val _daytonaBusy = MutableStateFlow(false)
    val daytonaBusy: StateFlow<Boolean> = _daytonaBusy.asStateFlow()

    internal val _daytonaCommandLabel = MutableStateFlow("")
    val daytonaCommandLabel: StateFlow<String> = _daytonaCommandLabel.asStateFlow()

    internal val _contextCompacting = MutableStateFlow(false)
    val contextCompacting: StateFlow<Boolean> = _contextCompacting.asStateFlow()

    internal val _contextCompactProgress = MutableStateFlow("")
    val contextCompactProgress: StateFlow<String> = _contextCompactProgress.asStateFlow()

    internal val _jumpToMessageId = MutableStateFlow<String?>(null)
    val jumpToMessageId: StateFlow<String?> = _jumpToMessageId.asStateFlow()

    internal val _highlightedMessageId = MutableStateFlow<String?>(null)
    val highlightedMessageId: StateFlow<String?> = _highlightedMessageId.asStateFlow()

    internal class StreamSessionHandle(
        val conversationId: String,
        val generation: Long,
        @Volatile var activeMessageId: String? = null,
        @Volatile var job: Job? = null,
        @Volatile var stopImmediateHook: (() -> Unit)? = null,
        @Volatile var checkpointFlusher: (suspend () -> Unit)? = null,
        @Volatile var markClarificationSubmittedHook: ((String, String) -> Unit)? = null,
        val pendingSteeringQueue: ConcurrentLinkedQueue<String> = ConcurrentLinkedQueue(),
    )

    internal val streamHandles = ConcurrentHashMap<String, StreamSessionHandle>()
    internal val streamGeneration = AtomicLong(0L)
    internal val convMutationLocks = ConcurrentHashMap<String, Mutex>()
    @Volatile
    internal var userChangedSessionSinceInit = false

    internal var recordingTimerJob: Job? = null
    internal var usingAndroidRecognizer = false
    @Volatile
    internal var recordingOriginSessionKey: String? = null
    internal val sttGeneration = AtomicLong(0L)
    internal val persistenceFallbackScope = CoroutineScope(Dispatchers.IO + NonCancellable)
    @Volatile
    internal var lastGlobalNotifUpdateAt = 0L

    init {
        ttsController.setStateListener { playingId ->
            _playingTtsMessageId.value = playingId
        }
        AgentForegroundService.stopStreamHandler = { stopAllStreaming() }
        runCatching { WorkspaceSyncWorker.schedulePeriodicSync(getApplication()) }
        viewModelScope.launch {
            val savedId = runCatching { settingsStore.activeConversationIdFlow.first() }.getOrNull()
            if (!userChangedSessionSinceInit && savedId != null) {
                sessionRegistry.selectConversation(savedId)
                syncActiveSessionUiState()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.migratePlaintextSecretsIfNeeded() }
            val recovered = runCatching { repository.recoverInterruptedStreams() }.getOrDefault(0)
            if (recovered > 0) {
                showToast("Memulihkan $recovered sesi AI yang terhenti — ketuk Lanjut untuk meneruskan")
            }
        }
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { cfg ->
                if (cfg.apiKey.isNotBlank()) {
                    refreshKeyPoolStatus(probe = false)
                } else {
                    _keyPoolSummary.value = null
                }
            }
        }
        viewModelScope.launch {
            activeSessionKey.collect {
                syncActiveSessionUiState()
            }
        }
    }

    internal fun currentSessionKey(): String = sessionRegistry.currentSessionKey()

    internal fun syncActiveSessionUiState() {
        val key = currentSessionKey()
        val composer = sessionRegistry.getComposerState(key)
        val convBuilderMode = if (key == activeConversationId.value) {
            conversations.value.find { it.id == key }?.builderMode
        } else {
            null
        }
        _builderModeDraft.value = convBuilderMode ?: composer.builderMode
        _composerDraft.value = composer.draft
        _previousDraftBeforeEnhance.value = composer.previousDraftBeforeEnhance
        _isEnhancingPrompt.value = composer.isEnhancingPrompt
        _composerAttachments.value = composer.attachments
        _visualTarget.value = composer.visualTarget

        val transcribingStatus = sessionRegistry.transcribingStatusBySession[key]
        _isTranscribing.value = transcribingStatus != null
        _transcribeStatus.value = transcribingStatus.orEmpty()

        _activeArtifact.value = sessionRegistry.getActiveArtifact(key)
        _workspaceSheetOpen.value = sessionRegistry.isWorkspaceSheetOpen(key)
        _activeRunInspectorMessageId.value = sessionRegistry.getActiveRunInspectorMessageId(key)

        val cwd = terminalCwdByConv[key] ?: "~/adam-app"
        _terminalCwd.value = cwd
        _terminalEntries.value = terminalEntriesByConv[key] ?: defaultTerminalWelcomeEntries(cwd)
        _commandHistory.value = commandHistoryByConv[key].orEmpty()
        _vmTelemetry.value = vmTelemetryByConv[key]
        _vmTelemetryHistory.value = vmTelemetryHistoryByConv[key].orEmpty()
        _vmTelemetryError.value = vmTelemetryErrorByConv[key]
        _vmTelemetryLoading.value = sessionRegistry.isVmTelemetryLoading(key)

        val daytonaLabel = sessionRegistry.daytonaBusyLabelByConv[key]
        _daytonaBusy.value = daytonaLabel != null
        _daytonaCommandLabel.value = daytonaLabel.orEmpty()

        val compactProgress = sessionRegistry.contextCompactProgressByConv[key]
        _contextCompacting.value = compactProgress != null
        _contextCompactProgress.value = compactProgress.orEmpty()
    }

    internal fun mutateComposerStateFor(
        sessionKey: String,
        transform: (SessionComposerState) -> SessionComposerState,
    ): SessionComposerState {
        val updated = sessionRegistry.mutateComposerState(sessionKey, transform)
        if (sessionKey == currentSessionKey()) {
            _builderModeDraft.value = updated.builderMode
            _composerDraft.value = updated.draft
            _previousDraftBeforeEnhance.value = updated.previousDraftBeforeEnhance
            _isEnhancingPrompt.value = updated.isEnhancingPrompt
            _composerAttachments.value = updated.attachments
            _visualTarget.value = updated.visualTarget
        }
        return updated
    }

    internal fun setTranscribingFor(sessionKey: String, active: Boolean, status: String = "") {
        if (active) {
            sessionRegistry.transcribingStatusBySession[sessionKey] = status
        } else {
            sessionRegistry.transcribingStatusBySession.remove(sessionKey)
        }
        if (sessionKey == currentSessionKey()) {
            _isTranscribing.value = active
            _transcribeStatus.value = if (active) status else ""
        }
    }

    internal fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {
        sessionRegistry.setActiveArtifact(sessionKey, artifact)
        if (sessionKey == currentSessionKey()) {
            _activeArtifact.value = artifact
        }
    }

    internal fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {
        sessionRegistry.setWorkspaceSheetOpen(sessionKey, open)
        if (sessionKey == currentSessionKey()) {
            _workspaceSheetOpen.value = open
        }
    }

    internal fun setActiveRunInspectorMessageIdFor(sessionKey: String, messageId: String?) {
        sessionRegistry.setActiveRunInspectorMessageId(sessionKey, messageId)
        if (sessionKey == currentSessionKey()) {
            _activeRunInspectorMessageId.value = messageId
        }
    }

    internal fun setDaytonaBusyFor(sessionKey: String, busy: Boolean, label: String = "") {
        sessionRegistry.setDaytonaBusy(sessionKey, busy, label)
        if (sessionKey == currentSessionKey()) {
            _daytonaBusy.value = busy
            _daytonaCommandLabel.value = if (busy) label else ""
        }
    }

    internal fun setVmTelemetryLoadingFor(sessionKey: String, loading: Boolean) {
        sessionRegistry.setVmTelemetryLoading(sessionKey, loading)
        if (sessionKey == currentSessionKey()) {
            _vmTelemetryLoading.value = loading
        }
    }

    internal fun setContextCompactingFor(sessionKey: String, compacting: Boolean, progress: String = "") {
        sessionRegistry.setContextCompacting(sessionKey, compacting, progress)
        if (sessionKey == currentSessionKey()) {
            _contextCompacting.value = compacting
            _contextCompactProgress.value = if (compacting) progress else ""
        }
    }

    internal suspend fun updateConversationById(
        convId: String,
        fallback: Conversation? = null,
        transform: (Conversation) -> Conversation,
    ): Conversation? {
        val lock = convMutationLocks.computeIfAbsent(convId) { Mutex() }
        return lock.withLock {
            val base = conversations.value.find { it.id == convId } ?: fallback ?: return@withLock null
            val next = transform(base)
            repository.saveConversation(next)
            next
        }
    }

    internal fun refreshForegroundServiceNotification(
        detailHint: String? = null,
        force: Boolean = false,
    ) {
        val activeStreams = sessionRegistry.streamStatesByConv.value.values.filter { it.isStreaming }
        if (activeStreams.isEmpty() && streamHandles.isEmpty()) {
            AgentForegroundService.stop(getApplication())
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastGlobalNotifUpdateAt < 1600L) return
        lastGlobalNotifUpdateAt = nowMs

        val count = max(activeStreams.size, streamHandles.size)
        if (count <= 1) {
            val single = activeStreams.firstOrNull()
            val conv = single?.let { s -> conversations.value.find { it.id == s.conversationId } }
            val title = when (conv?.builderMode) {
                BuilderMode.EMERGENT -> "Emergent Agent • ${conv.title.take(28)}"
                BuilderMode.REANIMATE -> "Reanimate Studio • ${conv.title.take(28)}"
                else -> "Adam Studio AI • ${(conv?.title ?: "Sesi Aktif").take(28)}"
            }
            val detail = detailHint ?: single?.statusText?.takeIf { it.isNotBlank() }
                ?: "Menyinkronkan respons & file workspace ke database lokal…"
            AgentForegroundService.startOrUpdate(getApplication(), title, detail)
        } else {
            val names = activeStreams.mapNotNull { s ->
                conversations.value.find { it.id == s.conversationId }?.title?.take(16)
            }.distinct().take(3).joinToString(", ")
            val detail = detailHint ?: if (names.isNotBlank()) "Aktif: $names" else "Menyinkronkan beberapa sesi secara paralel…"
            AgentForegroundService.startOrUpdate(getApplication(), "$count sesi AI berjalan paralel", detail)
        }
    }

    fun flushActiveStreamCheckpoint() {
        val flushers = streamHandles.values.toList().mapNotNull { it.checkpointFlusher }
        if (flushers.isEmpty()) return
        persistenceFallbackScope.launch {
            flushers.forEach { flusher ->
                runCatching { flusher() }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        flushActiveStreamCheckpoint()
        AgentForegroundService.stopStreamHandler = null
        stopAllStreaming()
        wavRecorder.cancel()
        speechHelper.stop()
        ttsController.shutdown()
    }

    fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun openDialog(dialog: StudioDialog?) {
        _activeDialog.value = dialog
    }

    fun toggleZenMode() {
        _zenMode.value = !_zenMode.value
    }

    fun updateSidebarSearch(q: String) {
        _sidebarSearch.value = q
    }

    fun updateSidebarFilter(filter: SidebarFilter) {
        _sidebarFilter.value = filter
    }

    fun updateComposerDraft(text: String) {
        mutateComposerStateFor(currentSessionKey()) { it.copy(draft = text) }
    }

    fun clearVisualTarget() {
        mutateComposerStateFor(currentSessionKey()) { it.copy(visualTarget = null) }
    }

    fun attachVisualTarget(target: VisualTarget, targetSessionKey: String? = null) {
        val key = targetSessionKey ?: currentSessionKey()
        mutateComposerStateFor(key) { it.copy(visualTarget = target) }
        setActiveArtifactFor(key, null)
        setWorkspaceSheetOpenFor(key, false)
        showToast("Elemen <${target.selector}> ditandai ke Composer")
    }

    fun quoteTextIntoComposer(rawQuote: String, explainMode: Boolean = false) {
        val clean = rawQuote.trim()
        if (clean.isEmpty()) return
        val quoted = clean.lines().joinToString("\n") { "> $it" }
        val suffix = if (explainMode) {
            "\n\nJelaskan bagian di atas secara ringkas dan jelas beserta contoh konkret."
        } else {
            "\n\n"
        }
        mutateComposerStateFor(currentSessionKey()) { cur ->
            val prev = cur.draft.trimEnd()
            cur.copy(draft = if (prev.isNotEmpty()) "$prev\n\n$quoted$suffix" else "$quoted$suffix")
        }
        showToast(if (explainMode) "Dimasukkan ke Composer untuk dijelaskan" else "Kutipan disisipkan ke Composer")
    }

    fun setComposerDraftFromTemplate(template: String) {
        mutateComposerStateFor(currentSessionKey()) { it.copy(draft = template) }
    }

    fun clearPendingJumpMessage() {
        _jumpToMessageId.value = null
    }

    fun clearHighlightedMessage() {
        _highlightedMessageId.value = null
    }

    fun selectConversation(id: String?, searchQuery: String = "") {
        userChangedSessionSinceInit = true
        val previousId = activeConversationId.value
        if (id != previousId) {
            cancelRecording()
        }
        val cleanQuery = searchQuery.trim()
        val matchedId = if (id != null && cleanQuery.isNotEmpty()) {
            conversations.value.find { it.id == id }?.let { conv ->
                StudioFormatUtils.findMatchedMessageId(conv, cleanQuery)
            }
        } else {
            null
        }
        _jumpToMessageId.value = matchedId
        _highlightedMessageId.value = matchedId
        sessionRegistry.selectConversation(id)
        syncActiveSessionUiState()
        viewModelScope.launch {
            settingsStore.saveActiveConversationId(id)
        }
    }

    fun newConversation() {
        userChangedSessionSinceInit = true
        cancelRecording()
        _jumpToMessageId.value = null
        _highlightedMessageId.value = null
        sessionRegistry.startFreshNewSession()
        syncActiveSessionUiState()
        viewModelScope.launch {
            settingsStore.saveActiveConversationId(null)
        }
    }

    fun switchBuilderMode(mode: BuilderMode) {
        val targetKey = currentSessionKey()
        mutateComposerStateFor(targetKey) { it.copy(builderMode = mode) }
        val current = activeConversation.value?.takeIf { it.id == targetKey } ?: return
        viewModelScope.launch {
            updateConversationById(current.id, fallback = current) { latest ->
                val updatedWs = if (mode.usesEmergentHarness && latest.workspace == null) {
                    WorkspaceEngine.createEmptyWorkspace()
                } else {
                    latest.workspace
                }
                latest.copy(
                    builderMode = mode,
                    workspace = updatedWs,
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    fun selectModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        viewModelScope.launch {
            settingsStore.saveActiveModelId(clean)
            activeConversation.value?.let { conv ->
                repository.saveConversation(conv.copy(model = clean, updatedAt = System.currentTimeMillis()))
            }
            val currentCfg = settings.value
            val isPreset = ModelCatalog.PRESET_MODELS.any { it.id.equals(clean, ignoreCase = true) }
            val updatedCustomModels = if (!isPreset) {
                (listOf(clean) + currentCfg.customSavedModels.filterNot { it.equals(clean, ignoreCase = true) }).take(12)
            } else {
                currentCfg.customSavedModels
            }
            val validLevel = ModelCatalog.resolveValidThinkingLevel(clean, currentCfg.thinkingLevel)
            if (validLevel != currentCfg.thinkingLevel || updatedCustomModels != currentCfg.customSavedModels) {
                settingsStore.saveSettings(
                    currentCfg.copy(
                        thinkingLevel = validLevel,
                        customSavedModels = updatedCustomModels,
                    ),
                )
            }
        }
    }

    fun removeCustomModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId)
        if (clean.isBlank()) return
        viewModelScope.launch {
            val currentCfg = settings.value
            val next = currentCfg.customSavedModels.filterNot { it.equals(clean, ignoreCase = true) }
            if (next != currentCfg.customSavedModels) {
                settingsStore.saveSettings(currentCfg.copy(customSavedModels = next))
            }
        }
    }

    fun selectPersona(personaId: String) {
        val preset = PersonaCatalog.PRESETS.find { it.id == personaId } ?: return
        viewModelScope.launch {
            val cur = settings.value
            val validLevel = ModelCatalog.resolveValidThinkingLevel(
                activeConversation.value?.model ?: activeModelId.value,
                preset.recommendedThinkingLevel,
            )
            settingsStore.saveSettings(
                cur.copy(
                    activePersonaId = preset.id,
                    systemInstruction = preset.systemInstruction,
                    thinkingLevel = validLevel,
                )
            )
        }
        showToast("Persona beralih ke ${preset.name}")
    }

    fun updateSettings(next: AppSettings) {
        viewModelScope.launch {
            try {
                settingsStore.saveSettings(next)
            } catch (e: SecretVaultUnavailableException) {
                showToast(e.message ?: "Enkripsi Keystore tidak tersedia; API key tidak disimpan.")
            }
        }
    }

    fun cycleThemeSkin() {
        val skins = ThemeSkin.entries
        val cur = settings.value.skin
        val next = skins[(skins.indexOf(cur) + 1) % skins.size]
        updateSettings(settings.value.copy(skin = next))
        showToast("Tema: ${next.label}")
    }

    fun togglePinConversation(id: String) {
        val target = conversations.value.find { it.id == id } ?: return
        viewModelScope.launch {
            repository.saveConversation(target.copy(pinned = !target.pinned))
        }
    }

    fun renameConversation(id: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        val target = conversations.value.find { it.id == id } ?: return
        viewModelScope.launch {
            repository.saveConversation(target.copy(title = clean, updatedAt = System.currentTimeMillis()))
        }
    }

    fun deleteConversation(id: String) {
        stopStreaming(id)
        sessionRegistry.removeSession(id)
        convMutationLocks.remove(id)
        if (activeConversationId.value == id) {
            userChangedSessionSinceInit = true
            sessionRegistry.startFreshNewSession()
        }
        syncActiveSessionUiState()
        viewModelScope.launch {
            repository.deleteConversation(id)
            if (activeConversationId.value == null) {
                settingsStore.saveActiveConversationId(null)
            }
        }
    }

    fun clearAllConversations() {
        userChangedSessionSinceInit = true
        cancelRecording()
        stopAllStreaming()
        sessionRegistry.clearAll()
        convMutationLocks.clear()
        syncActiveSessionUiState()
        viewModelScope.launch {
            repository.clearAllConversations()
            settingsStore.saveActiveConversationId(null)
            showToast("Semua riwayat percakapan dihapus")
        }
    }

    fun toggleStarMessage(conversationId: String, messageId: String) {
        val conv = conversations.value.find { it.id == conversationId } ?: return
        val nextMsgs = conv.messages.map { m ->
            if (m.id == messageId) m.copy(starred = !m.starred) else m
        }
        viewModelScope.launch {
            repository.saveConversation(conv.copy(messages = nextMsgs))
        }
    }

    fun refreshKeyPoolStatus(probe: Boolean) {
        viewModelScope.launch {
            val summary = keyPoolManager.getStatusSnapshot(
                rawKeys = settings.value.apiKey,
                targetModel = activeConversation.value?.model ?: activeModelId.value,
                probe = probe,
                geminiBaseUrl = settings.value.geminiBaseUrl,
            )
            _keyPoolSummary.value = summary
            if (probe) {
                showToast("Key Pool Probe: ${summary.ready}/${summary.total} keys ready")
            }
        }
    }

    fun clearAllKeyCooldowns() {
        viewModelScope.launch {
            keyPoolManager.clearAllCooldowns()
            refreshKeyPoolStatus(probe = false)
            showToast("Semua cooldown API key di-reset")
        }
    }

    // Prompt Enhancement, Voice / TTS & Attachments
    fun enhanceDraftPrompt() = enhanceDraftPromptImpl()

    fun undoEnhancedPrompt() {
        mutateComposerStateFor(currentSessionKey()) { cur ->
            val prev = cur.previousDraftBeforeEnhance ?: return@mutateComposerStateFor cur
            cur.copy(draft = prev, previousDraftBeforeEnhance = null)
        }
    }

    fun toggleSpeechRecording() = toggleSpeechRecordingImpl()
    fun cancelRecording() = cancelRecordingImpl()

    fun toggleSpeakMessage(messageId: String, markdown: String) {
        ttsController.speakMessage(messageId, markdown)
    }

    fun removeAttachment(id: String) {
        mutateComposerStateFor(currentSessionKey()) { cur ->
            cur.copy(attachments = cur.attachments.filterNot { it.id == id })
        }
    }

    fun addAttachmentsFromUris(uris: List<Uri>) = addAttachmentsFromUrisImpl(uris)
    fun handleIncomingShareIntent(intent: Intent?) = handleIncomingShareIntentImpl(intent)

    // Core Chat Streaming & Emergent Loop
    fun sendMessage(overrideText: String? = null, targetConversationId: String? = null) =
        sendMessageImpl(overrideText, targetConversationId)

    fun steerActiveRun(directive: String, targetConversationId: String? = activeConversationId.value): Boolean {
        val clean = directive.trim()
        val convId = targetConversationId ?: return false
        if (clean.isBlank()) return false
        val handle = streamHandles[convId] ?: return false
        if (!sessionRegistry.isStreaming(convId) && !streamHandles.containsKey(convId)) return false
        handle.pendingSteeringQueue.offer(clean)
        showToast("Arahan live steering dikirim (${handle.pendingSteeringQueue.size})")
        return true
    }

    fun submitEmergentClarification(
        messageId: String,
        summaryText: String,
        targetConversationId: String? = activeConversationId.value,
    ) = submitEmergentClarificationImpl(messageId, summaryText, targetConversationId)
    fun continueFromMessage(
        messageId: String,
        targetConversationId: String? = activeConversationId.value,
    ) = continueFromMessageImpl(messageId, targetConversationId)
    fun editAndResendMessage(
        messageId: String,
        editedText: String,
        targetConversationId: String? = activeConversationId.value,
    ) = editAndResendMessageImpl(messageId, editedText, targetConversationId)
    fun regenerateFromAssistant(
        assistantMsgId: String,
        targetConversationId: String? = activeConversationId.value,
    ) = regenerateFromAssistantImpl(assistantMsgId, targetConversationId)
    fun fixErrorWithAi(
        errorMsg: String,
        contextTitle: String,
        targetConversationId: String? = activeConversationId.value,
    ) = fixErrorWithAiImpl(errorMsg, contextTitle, targetConversationId)

    fun stopStreaming(conversationId: String? = activeConversationId.value) {
        val targetId = conversationId ?: return
        val handle = streamHandles[targetId] ?: return
        sessionRegistry.markStreamStopped(targetId)
        handle.stopImmediateHook?.invoke()
        handle.job?.cancel()
        refreshForegroundServiceNotification(force = true)
    }

    fun stopAllStreaming() {
        streamGeneration.incrementAndGet()
        val handles = streamHandles.values.toList()
        handles.forEach { handle ->
            sessionRegistry.markStreamStopped(handle.conversationId)
            handle.stopImmediateHook?.invoke()
        }
        geminiEngine.cancelActiveRequests()
        daytonaClient.cancelActiveRequests()
        gitHubClient.cancelActiveRequests()
        handles.forEach { it.job?.cancel() }
        streamHandles.clear()
        StudioRepository.clearAllActiveStreaming()
        AgentForegroundService.stop(getApplication())
    }

    // Artifacts & Emergent Workspace IDE Actions
    fun openArtifact(artifact: ArtifactItem, targetSessionKey: String? = null) {
        setActiveArtifactFor(targetSessionKey ?: currentSessionKey(), artifact)
    }

    fun closeArtifact(targetSessionKey: String? = null) {
        setActiveArtifactFor(targetSessionKey ?: currentSessionKey(), null)
    }

    fun openLatestArtifact() = openLatestArtifactImpl()
    fun updateArtifactContent(
        artifact: ArtifactItem,
        newContent: String,
        targetConversationId: String? = activeConversationId.value,
    ) = updateArtifactContentImpl(artifact, newContent, targetConversationId)
    fun iterateArtifactWithAi(
        artifact: ArtifactItem,
        instruction: String,
        targetConversationId: String? = activeConversationId.value,
    ) = iterateArtifactWithAiImpl(artifact, instruction, targetConversationId)
    fun sendArtifactToWorkspace(
        artifact: ArtifactItem,
        targetConversationId: String? = activeConversationId.value,
    ) = sendArtifactToWorkspaceImpl(artifact, targetConversationId)

    fun setWorkspaceSheetOpen(open: Boolean, targetSessionKey: String? = null) {
        setWorkspaceSheetOpenFor(targetSessionKey ?: currentSessionKey(), open)
    }

    fun openRunInspector(messageId: String, targetSessionKey: String? = null) {
        setActiveRunInspectorMessageIdFor(targetSessionKey ?: currentSessionKey(), messageId)
    }

    fun closeRunInspector(targetSessionKey: String? = null) {
        setActiveRunInspectorMessageIdFor(targetSessionKey ?: currentSessionKey(), null)
    }

    fun selectWorkspaceActiveFile(path: String) = selectWorkspaceActiveFileImpl(path)
    fun updateWorkspaceFileContent(path: String, content: String) =
        updateWorkspaceFileContentImpl(path, content)
    fun createWorkspaceFile(path: String) = createWorkspaceFileImpl(path)
    fun deleteWorkspaceFile(path: String) = deleteWorkspaceFileImpl(path)
    fun renameWorkspaceFile(oldPath: String, newRawPath: String) =
        renameWorkspaceFileImpl(oldPath, newRawPath)
    fun askAiAboutWorkspaceFile(path: String) = askAiAboutWorkspaceFileImpl(path)
    fun scaffoldWorkspaceConfigs() = scaffoldWorkspaceConfigsImpl()
    fun buildWorkspaceZipBytes(): ByteArray? = buildWorkspaceZipBytesImpl()
    fun saveImageAttachmentToWorkspaceAssets(
        attachment: Attachment,
        targetConversationId: String? = activeConversationId.value,
    ) = saveImageAttachmentToWorkspaceAssetsImpl(attachment, targetConversationId)

    // Daytona Cloud VM Terminal & Live Preview
    fun clearTerminal() = clearTerminalImpl()
    fun runDaytonaCommand(command: String) = runDaytonaCommandImpl(command)
    fun syncFilesToDaytona() = syncFilesToDaytonaImpl()
    fun pullFilesFromDaytona() = pullFilesFromDaytonaImpl()
    fun fetchDaytonaDevLogs() = fetchDaytonaDevLogsImpl()
    fun selectWorkspacePort(port: Int) = selectWorkspacePortImpl(port)
    fun deployDaytonaPreview(port: Int = 5173, preferBundle: Boolean = true) = deployDaytonaPreviewImpl(port, preferBundle)
    fun renderRemotionVideo(
        compositionId: String = "MainVideo",
        codec: String = "h264",
        renderType: String = "video",
        scale: Double = 1.0,
        muted: Boolean = false,
        frameRange: String? = null,
        propsJson: org.json.JSONObject? = null,
    ) = renderRemotionVideoImpl(compositionId, codec, renderType, scale, muted, frameRange, propsJson)
    fun generateQuickRemotionAudio(
        kind: String,
        style: String,
        voiceText: String = "",
        voiceName: String = "Kore",
        durationSec: Double = 8.0,
    ) = generateQuickRemotionAudioImpl(kind, style, voiceText, voiceName, durationSec)
    fun stopDaytonaSandbox() = stopDaytonaSandboxImpl()
    fun attachDaytonaSandbox(sandboxId: String, port: Int = 5173) = attachDaytonaSandboxImpl(sandboxId, port)
    suspend fun deleteDaytonaSandbox(sandboxId: String): Boolean = deleteDaytonaSandboxImpl(sandboxId)
    suspend fun listDaytonaSandboxes(): List<DaytonaSandboxSummary> = listDaytonaSandboxesImpl()
    suspend fun listDaytonaSandboxesResult(): Result<List<DaytonaSandboxSummary>> = listDaytonaSandboxesResultImpl()
    fun inspectDaytonaVm(
        silent: Boolean = false,
        targetConversationId: String? = activeConversationId.value,
    ) = inspectDaytonaVmImpl(silent, targetConversationId)
    suspend fun startDaytonaSandboxById(sandboxId: String): Boolean = startDaytonaSandboxByIdImpl(sandboxId)
    suspend fun stopDaytonaSandboxById(sandboxId: String): Boolean = stopDaytonaSandboxByIdImpl(sandboxId)
    suspend fun readDaytonaEnv(): Result<String> = readDaytonaEnvImpl()
    suspend fun saveDaytonaEnv(content: String): Result<Unit> = saveDaytonaEnvImpl(content)
    fun deployProductionHost(
        port: Int = 5173,
        alwaysOn: Boolean = true,
        makePublic: Boolean = true,
        startTunnel: Boolean = false,
    ) = deployProductionHostImpl(port, alwaysOn, makePublic, startTunnel)
    fun restartHostingService(port: Int = 5173) = restartHostingServiceImpl(port)
    fun stopHostingService(port: Int = 5173) = stopHostingServiceImpl(port)
    fun startQuickTunnel(port: Int = 5173) = startQuickTunnelImpl(port)
    fun stopQuickTunnel() = stopQuickTunnelImpl()
    suspend fun checkHostingHealth(port: Int = 5173): Result<DaytonaHostingHealth> = checkHostingHealthImpl(port)
    fun updateCloudflareTunnelConfig(token: String, customUrl: String, allowFallback: Boolean) =
        updateCloudflareTunnelConfigImpl(token, customUrl, allowFallback)
    fun updateSandboxAutoStop(intervalMinutes: Int) = updateSandboxAutoStopImpl(intervalMinutes)
    fun updateSandboxAutoArchive(intervalMinutes: Int) = updateSandboxAutoArchiveImpl(intervalMinutes)
    fun updateSandboxAutoDelete(intervalMinutes: Int) = updateSandboxAutoDeleteImpl(intervalMinutes)
    fun updateSandboxPublic(isPublic: Boolean) = updateSandboxPublicImpl(isPublic)
    fun startActiveSandbox() = startActiveSandboxImpl()
    fun restartActiveSandbox() = restartActiveSandboxImpl()
    fun archiveActiveSandbox() = archiveActiveSandboxImpl()
    fun detachDaytonaSandbox() = detachDaytonaSandboxImpl()
    suspend fun archiveDaytonaSandboxById(sandboxId: String): Boolean = archiveDaytonaSandboxByIdImpl(sandboxId)
    suspend fun stopIdleDaytonaSandboxes(sandboxIds: List<String>): Int = stopIdleDaytonaSandboxesImpl(sandboxIds)
    suspend fun createCustomDaytonaSandbox(request: DaytonaCreateSandboxRequest): Result<String> =
        createCustomDaytonaSandboxImpl(request)
    suspend fun generateSignedPreviewUrl(
        port: Int = 5173,
        expiresInSeconds: Int = 3600,
    ): Result<Pair<String, String?>> = generateSignedPreviewUrlImpl(port, expiresInSeconds)
    suspend fun resolveDaytonaPortUrl(port: Int): Result<String> = resolveDaytonaPortUrlImpl(port)

    // GitHub Connector & Smart Diff Push
    suspend fun listUserGitHubRepos(): Result<List<GitHubRepoSummary>> =
        gitHubClient.listRepos(settings.value.githubToken)

    suspend fun listGitHubRepoBranches(owner: String, repo: String): Result<List<String>> =
        gitHubClient.listBranches(settings.value.githubToken, owner, repo)

    suspend fun createUserGitHubRepo(
        name: String,
        isPrivate: Boolean,
        description: String? = null,
    ): Result<GitHubRepoSummary> =
        gitHubClient.createRepo(settings.value.githubToken, name, isPrivate, description)

    suspend fun connectGitHubRepo(owner: String, repo: String, branch: String?): Result<GitHubProjectContext> =
        connectGitHubRepoImpl(owner, repo, branch)

    fun pinGitHubFilesToContext(paths: List<String>) = pinGitHubFilesToContextImpl(paths)
    fun cloneGitHubRepoIntoEmergentWorkspace() = cloneGitHubRepoIntoEmergentWorkspaceImpl()
    fun disconnectGitHubRepo() = disconnectGitHubRepoImpl()

    suspend fun analyzeGitHubPushDiff(
        owner: String,
        repo: String,
        branch: String,
        includeWorkflows: Boolean,
        createBranch: Boolean,
    ): Result<GitHubDiffSummary> =
        analyzeGitHubPushDiffImpl(owner, repo, branch, includeWorkflows, createBranch)

    suspend fun generateAiCommitMessage(diff: GitHubDiffSummary, detailMode: Boolean): Result<String> =
        generateAiCommitMessageImpl(diff, detailMode)

    suspend fun executeGitHubPush(
        owner: String,
        repo: String,
        branch: String,
        commitMessage: String,
        includeWorkflows: Boolean,
        createBranch: Boolean,
    ): GitHubPushResult =
        executeGitHubPushImpl(owner, repo, branch, commitMessage, includeWorkflows, createBranch)

    // Local Git Snapshot Engine (Eclipse JGit + java-diff-utils)
    suspend fun commitLocalWorkspaceSnapshot(message: String): Result<LocalGitCommitInfo> =
        commitLocalWorkspaceSnapshotImpl(message)
    suspend fun loadLocalGitHistory(): List<LocalGitCommitInfo> = loadLocalGitHistoryImpl()
    suspend fun loadLocalGitCommitDiff(commitId: String): List<UnifiedFileDiff> =
        loadLocalGitCommitDiffImpl(commitId)
    suspend fun restoreLocalGitCommit(commitId: String): Result<Int> =
        restoreLocalGitCommitImpl(commitId)

    // Context Manager, Import & Export
    fun updateConversationContextConfig(config: ConversationContextConfig) =
        updateConversationContextConfigImpl(config)
    fun compactActiveContextWithAi(keepRecentCount: Int) = compactActiveContextWithAiImpl(keepRecentCount)
    fun resetCompactedContext() = resetCompactedContextImpl()
    fun createImportedConversation(parsed: ParsedImportResult) = createImportedConversationImpl(parsed)
    fun exportActiveConversationMarkdown(): String = exportActiveConversationMarkdownImpl()
    fun exportActiveConversationJson(): String = exportActiveConversationJsonImpl()

    suspend fun exportFullBackupJson(includeSecrets: Boolean = false): String =
        repository.exportBackupJson(settings.value, includeSecrets = includeSecrets)

    suspend fun importFullBackupJson(rawJson: String): Result<Int> = importFullBackupJsonImpl(rawJson)
}
