package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.McpApprovalDecision
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.di.AppContainer
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.SidebarDateBucket
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.live.LiveToggleSnapshot
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.service.WorkspaceSyncWorker
import com.adamstudio.workspace.ui.viewmodel.coordinators.ChatStreamCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.DaytonaFleetCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.DaytonaHostingCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.DaytonaSessionStateHolder
import com.adamstudio.workspace.ui.viewmodel.coordinators.DaytonaWorkspaceCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.GitAndContextCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveWorkspaceBridge
import com.adamstudio.workspace.ui.viewmodel.coordinators.McpConnectorCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.MediaAttachmentCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import com.adamstudio.workspace.ui.viewmodel.coordinators.WorkspaceArtifactCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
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
import kotlin.math.max
import kotlin.math.min

class StudioViewModel(
    application: Application,
    private val container: AppContainer,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.getInstance(application))

    internal val repository = container.repository
    internal val settingsStore = container.settingsStore
    val keyPoolManager = container.keyPoolManager
    val gitHubClient = container.gitHubClient
    val daytonaClient = container.daytonaClient
    val mcpConnectorStore = container.mcpConnectorStore
    val mcpClient = container.mcpClient
    val geminiEngine = container.geminiEngine
    internal val jarvisMemoryStore = container.jarvisMemoryStore
    val isVaultEncryptionReady: Boolean
        get() = settingsStore.isEncryptionReady
    var pendingExportBytes: ByteArray? = null

    private val wavRecorder = container.createWavRecorder()
    private val speechHelper = container.createSpeechHelper()
    private val ttsController = container.createTtsController()
    private val liveAudioEngine = container.createLiveAudioEngine()
    private val liveOverlayController = container.createLiveOverlayController()
    private val liveActionExecutor = container.createLiveActionExecutor(
        memoryStore = jarvisMemoryStore,
        workspaceDelegateProvider = { liveWorkspaceBridge },
        harnessRuntimeProvider = { geminiEngine.runtime },
        settingsProvider = { settingsFlow.value },
        liveSettingsSnapshotProvider = {
            val s = settingsFlow.value
            LiveToggleSnapshot(
                memoryEnabled = s.liveMemoryEnabled,
                notificationAccessEnabled = s.liveNotificationAccessEnabled,
                proactiveNotifAlerts = s.liveProactiveNotifAlerts,
                confirmSensitiveActions = s.liveConfirmSensitiveActions,
                workspaceBridgeEnabled = s.liveWorkspaceBridgeEnabled,
                cameraLookEnabled = s.liveCameraLookEnabled,
                personalSensesEnabled = s.livePersonalSensesEnabled,
            )
        },
    )

    internal val sessionRegistry = container.sharedSessionRegistry
    internal val convMutationLocks = container.sharedConvMutationLocks
    internal val persistenceFallbackScope = container.persistenceFallbackScope
    @Volatile
    private var userChangedSessionSinceInit = false

    val settingsFlow: StateFlow<AppSettings> = container.settingsStateFlow
    val settings: StateFlow<AppSettings> get() = settingsFlow

    val conversations: StateFlow<List<Conversation>> = container.conversationsStateFlow

    val activeConversationId: StateFlow<String?> = sessionRegistry.activeConversationId.asStateFlow()

    val activeSessionKey: StateFlow<String> = combine(
        activeConversationId,
        sessionRegistry.activeNewSessionKey,
    ) { id, newKey -> id ?: newKey }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionRegistry.currentSessionKey())

    val activeModelId: StateFlow<String> = container.activeModelIdStateFlow

    val activeConversation: StateFlow<Conversation?> = container.activeConversationStateFlow

    val streamStatesByConv: StateFlow<Map<String, ActiveStreamState>> =
        sessionRegistry.streamStatesByConv.asStateFlow()

    val activeStreamingConvIds: StateFlow<Set<String>> = streamStatesByConv
        .map { map -> map.filterValues { it.isStreaming }.keys }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val streamState: StateFlow<ActiveStreamState> = combine(
        streamStatesByConv,
        activeConversationId,
    ) { map, activeId -> if (activeId == null) ActiveStreamState() else map[activeId] ?: ActiveStreamState() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ActiveStreamState())

    private val _keyPoolSummary = MutableStateFlow<KeyPoolStatusSummary?>(null)
    val keyPoolSummary: StateFlow<KeyPoolStatusSummary?> = _keyPoolSummary.asStateFlow()

    private val _builderModeDraft = MutableStateFlow(BuilderMode.CHAT)
    val builderModeDraft: StateFlow<BuilderMode> = _builderModeDraft.asStateFlow()

    private val _composerDraft = MutableStateFlow("")
    val composerDraft: StateFlow<String> = _composerDraft.asStateFlow()

    private val _previousDraftBeforeEnhance = MutableStateFlow<String?>(null)
    val previousDraftBeforeEnhance: StateFlow<String?> = _previousDraftBeforeEnhance.asStateFlow()

    private val _isEnhancingPrompt = MutableStateFlow(false)
    val isEnhancingPrompt: StateFlow<Boolean> = _isEnhancingPrompt.asStateFlow()

    private val _composerAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    val composerAttachments: StateFlow<List<Attachment>> = _composerAttachments.asStateFlow()

    private val _visualTarget = MutableStateFlow<VisualTarget?>(null)
    val visualTarget: StateFlow<VisualTarget?> = _visualTarget.asStateFlow()

    private val _zenMode = MutableStateFlow(false)
    val zenMode: StateFlow<Boolean> = _zenMode.asStateFlow()

    private val _sidebarSearch = MutableStateFlow("")
    val sidebarSearch: StateFlow<String> = _sidebarSearch.asStateFlow()

    private val _sidebarFilter = MutableStateFlow(SidebarFilter.ALL)
    val sidebarFilter: StateFlow<SidebarFilter> = _sidebarFilter.asStateFlow()

    @OptIn(FlowPreview::class)
    private val debouncedSidebarSearch = _sidebarSearch.debounce { q -> if (q.isBlank()) 0L else 110L }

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
                SidebarFilter.HARNESS -> StudioFormatUtils.convIsHarnessBuilder(conv)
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
        bucketOrder.mapNotNull { bucket -> grouped[bucket]?.takeIf { it.isNotEmpty() }?.let { SidebarGroup(bucket, it) } }
    }.flowOn(Dispatchers.Default)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private data class ContextTelemetryCacheEntry(
        val convId: String,
        val msgCount: Int,
        val modelId: String,
        val cfgKey: Int,
        val telemetry: ContextTelemetry,
    )

    @Volatile
    private var cachedContextTelemetry: ContextTelemetryCacheEntry? = null

    val contextTelemetry: StateFlow<ContextTelemetry> = combine(
        activeConversation,
        settingsFlow,
        activeModelId,
    ) { conv, cfg, modelId ->
        val modelInfo = ModelCatalog.getModelInfo(conv?.model ?: modelId)
        val resolved = ContextManagerEngine.resolveEffectiveContextConfig(cfg, conv)
        val isLargeActiveStream = conv != null &&
            conv.messages.lastOrNull()?.let { it.isStreaming && it.content.length >= 32_000 } == true
        val cfgKey = (resolved.contextMode.ordinal * 31 + resolved.recentMessages) * 31 + cfg.maxHistoryMessages
        val prev = cachedContextTelemetry
        if (
            isLargeActiveStream &&
            prev != null &&
            prev.convId == conv.id &&
            prev.msgCount == conv.messages.size &&
            prev.modelId == modelInfo.id &&
            prev.cfgKey == cfgKey
        ) {
            return@combine prev.telemetry
        }
        val est = if (conv != null) {
            val effective = ContextManagerEngine.buildEffectiveApiHistory(
                messages = conv.messages,
                compacted = conv.compactedContext,
                cfg = resolved,
                maxHistoryMessages = cfg.maxHistoryMessages,
            )
            StudioFormatUtils.estimateMessagesTokenTotal(effective) + (conv.githubProject?.pinnedFiles?.sumOf { it.tokens } ?: 0)
        } else {
            0
        }
        val pct = min(100, max(0, ((est.toDouble() / modelInfo.contextLimit) * 100.0).toInt()))
        val modeLabel = when (resolved.contextMode) {
            ContextMode.SMART_ROLLING -> "Smart Rolling (${resolved.recentMessages})"
            ContextMode.SLIDING_WINDOW -> "Sliding Window (${resolved.recentMessages})"
            ContextMode.FULL -> "Full History"
        }
        ContextTelemetry(est, modelInfo.contextLimit, pct, est > 250_000, modeLabel, conv?.compactedContext != null).also { result ->
            if (conv != null) {
                cachedContextTelemetry = ContextTelemetryCacheEntry(
                    convId = conv.id,
                    msgCount = conv.messages.size,
                    modelId = modelInfo.id,
                    cfgKey = cfgKey,
                    telemetry = result,
                )
            } else {
                cachedContextTelemetry = null
            }
        }
    }.flowOn(Dispatchers.Default)
        .catch { emit(ContextTelemetry()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ContextTelemetry())

    private data class ConvTelemetryCacheEntry(
        val updatedAt: Long,
        val msgCount: Int,
        val pinned: Boolean,
        val isEmergent: Boolean,
        val isReanimate: Boolean,
        val isHarnessBuilder: Boolean,
        val wasStreaming: Boolean,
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
            var harnessCount = 0
            var githubCount = 0
            var canvasCount = 0
            val activeIds = HashSet<String>(list.size * 2)

            list.forEach { conv ->
                activeIds.add(conv.id)
                val cached = convTelemetryCache[conv.id]
                val curIsEmergent = StudioFormatUtils.convIsEmergent(conv)
                val curIsReanimate = StudioFormatUtils.convIsReanimate(conv)
                val curIsHarnessBuilder = StudioFormatUtils.convIsHarnessBuilder(conv)
                val isTailStreaming = conv.messages.lastOrNull()?.isStreaming == true
                val canReuseStreamingEntry = isTailStreaming &&
                    cached != null &&
                    cached.wasStreaming &&
                    cached.msgCount == conv.messages.size &&
                    cached.pinned == conv.pinned &&
                    cached.isEmergent == curIsEmergent &&
                    cached.isReanimate == curIsReanimate &&
                    cached.isHarnessBuilder == curIsHarnessBuilder
                val entry = if (
                    canReuseStreamingEntry || (
                        cached != null &&
                            cached.updatedAt == conv.updatedAt &&
                            cached.msgCount == conv.messages.size &&
                            cached.pinned == conv.pinned &&
                            cached.isEmergent == curIsEmergent &&
                            cached.isReanimate == curIsReanimate &&
                            cached.isHarnessBuilder == curIsHarnessBuilder &&
                            cached.wasStreaming == isTailStreaming
                        )
                ) {
                    cached
                } else {
                    var convTok = 0
                    var convCost = 0.0
                    conv.messages.forEach { msg ->
                        val u = msg.usage
                        if (u != null) {
                            convTok += u.totalTokenCount ?: ((u.promptTokenCount ?: 0) + (u.candidatesTokenCount ?: 0) + (u.thoughtsTokenCount ?: 0))
                            convCost += ModelCatalog.estimateCostNumber(msg.model ?: conv.model, u)
                        } else {
                            convTok += StudioFormatUtils.estimateTokens(msg.content)
                        }
                    }
                    ConvTelemetryCacheEntry(
                        updatedAt = conv.updatedAt,
                        msgCount = conv.messages.size,
                        pinned = conv.pinned,
                        isEmergent = curIsEmergent,
                        isReanimate = curIsReanimate,
                        isHarnessBuilder = curIsHarnessBuilder,
                        wasStreaming = isTailStreaming,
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
                if (entry.isHarnessBuilder) harnessCount += 1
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
                harnessCount = harnessCount,
                githubCount = githubCount,
                canvasCount = canvasCount,
            )
        }.flowOn(Dispatchers.Default)
            .catch { emit(WorkspaceTelemetrySummary()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, WorkspaceTelemetrySummary())

    private data class ArtifactCacheEntry(
        val contentLen: Int,
        val contentHash: Int,
        val isStreaming: Boolean,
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
                    val cached = messageArtifactCache[msg.id]
                    val extracted = if (msg.isStreaming && len >= 24_000 && cached != null) {
                        cached.items
                    } else {
                        val hash = msg.content.hashCode()
                        if (cached != null && cached.contentLen == len && cached.contentHash == hash && cached.isStreaming == msg.isStreaming) {
                            cached.items
                        } else {
                            ArtifactEngine.extractArtifactsFromMarkdown(msg.id, msg.content).also { items ->
                                if (messageArtifactCache.size > 400) messageArtifactCache.clear()
                                messageArtifactCache[msg.id] = ArtifactCacheEntry(len, hash, msg.isStreaming, items)
                            }
                        }
                    }
                    out.addAll(extracted)
                }
            }
            out
        }.flowOn(Dispatchers.Default)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _activeDialog = MutableStateFlow<StudioDialog?>(null)
    val activeDialog: StateFlow<StudioDialog?> = _activeDialog.asStateFlow()

    private val _activeArtifact = MutableStateFlow<ArtifactItem?>(null)
    val activeArtifact: StateFlow<ArtifactItem?> = _activeArtifact.asStateFlow()

    private val _workspaceSheetOpen = MutableStateFlow(false)
    val workspaceSheetOpen: StateFlow<Boolean> = _workspaceSheetOpen.asStateFlow()

    private val _activeRunInspectorMessageId = MutableStateFlow<String?>(null)
    val activeRunInspectorMessageId: StateFlow<String?> = _activeRunInspectorMessageId.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _jumpToMessageId = MutableStateFlow<String?>(null)
    val jumpToMessageId: StateFlow<String?> = _jumpToMessageId.asStateFlow()

    private val _highlightedMessageId = MutableStateFlow<String?>(null)
    val highlightedMessageId: StateFlow<String?> = _highlightedMessageId.asStateFlow()

    private val coordinatorHost: StudioCoordinatorHost = object : StudioCoordinatorHost {
        override val application: Application get() = getApplication()
        override val scope: CoroutineScope get() = viewModelScope
        override val persistenceFallbackScope: CoroutineScope get() = this@StudioViewModel.persistenceFallbackScope
        override val repository get() = this@StudioViewModel.repository
        override val settingsStore get() = this@StudioViewModel.settingsStore
        override val sessionRegistry get() = this@StudioViewModel.sessionRegistry
        override val convMutationLocks get() = this@StudioViewModel.convMutationLocks
        override val settings: StateFlow<AppSettings> get() = settingsFlow
        override val conversations: StateFlow<List<Conversation>> get() = this@StudioViewModel.conversations
        override val activeConversation: StateFlow<Conversation?> get() = this@StudioViewModel.activeConversation
        override val activeConversationId: StateFlow<String?> get() = this@StudioViewModel.activeConversationId
        override val activeModelId: StateFlow<String> get() = this@StudioViewModel.activeModelId

        override fun currentSessionKey(): String = this@StudioViewModel.currentSessionKey()
        override fun markUserChangedSession() {
            userChangedSessionSinceInit = true
        }

        override fun syncActiveSessionUiState() = this@StudioViewModel.syncActiveSessionUiState()
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? =
            this@StudioViewModel.updateConversationById(convId, fallback, transform)

        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState =
            this@StudioViewModel.mutateComposerStateFor(sessionKey, transform)

        override fun showToast(msg: String) = this@StudioViewModel.showToast(msg)
        override fun openDialog(dialog: StudioDialog?) = this@StudioViewModel.openDialog(dialog)
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) = this@StudioViewModel.setActiveArtifactFor(sessionKey, artifact)
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) = this@StudioViewModel.setWorkspaceSheetOpenFor(sessionKey, open)
        override fun refreshKeyPoolStatus(probe: Boolean) = this@StudioViewModel.refreshKeyPoolStatus(probe)
        override fun updateSettings(next: AppSettings) = this@StudioViewModel.updateSettings(next)
        override fun cancelRecording(): Unit = this@StudioViewModel.cancelRecording()
        override fun activeMcpConnectors(): List<McpConnectorConfig> = mcpConnectorCoordinator.connectors.value
        override suspend fun requestMcpToolApproval(request: McpPendingApproval): Boolean =
            mcpConnectorCoordinator.requestApproval(request)
    }

    private val daytonaState: DaytonaSessionStateHolder = DaytonaSessionStateHolder(coordinatorHost)
    private val mediaCoordinator: MediaAttachmentCoordinator = MediaAttachmentCoordinator(coordinatorHost, geminiEngine, wavRecorder, speechHelper, ttsController)
    private val mcpConnectorCoordinator: McpConnectorCoordinator = McpConnectorCoordinator(coordinatorHost, mcpConnectorStore, mcpClient)
    private val liveWorkspaceBridge: LiveWorkspaceBridge by lazy {
        LiveWorkspaceBridge(
            host = coordinatorHost,
            isConversationStreaming = { convId -> chatStreamCoordinator.isConversationStreaming(convId) },
            onStartTaskInProject = { prompt, targetConversationId, overrideConversation ->
                chatStreamCoordinator.sendMessage(
                    overrideText = prompt,
                    targetConversationId = targetConversationId,
                    overrideConversation = overrideConversation,
                )
            },
            onSteerRunningProject = { directive, targetConversationId ->
                chatStreamCoordinator.steerActiveRun(directive, targetConversationId)
            },
        )
    }

    private val liveSessionCoordinator: LiveSessionCoordinator = LiveSessionCoordinator(
        host = coordinatorHost,
        keyPoolManager = keyPoolManager,
        liveClient = container.geminiLiveClient,
        audioEngine = liveAudioEngine,
        webRtcClient = container.geminiLiveWebRtcClient,
        overlayController = liveOverlayController,
        actionExecutor = liveActionExecutor,
        saveTranscriptConversation = { conv -> repository.saveConversation(conv) },
        jarvisMemoryStore = jarvisMemoryStore,
        workspaceTelemetryProvider = { liveWorkspaceBridge.buildLiveTelemetryContext() },
    )

    private lateinit var daytonaWorkspaceCoordinator: DaytonaWorkspaceCoordinator
    private lateinit var daytonaFleetCoordinator: DaytonaFleetCoordinator
    private lateinit var daytonaHostingCoordinator: DaytonaHostingCoordinator
    private lateinit var gitAndContextCoordinator: GitAndContextCoordinator
    private lateinit var chatStreamCoordinator: ChatStreamCoordinator
    private lateinit var workspaceArtifactCoordinator: WorkspaceArtifactCoordinator

    private val trackerErrorListener: (com.adamstudio.workspace.data.model.TrackerEvent) -> Unit = { ev ->
        showToast("Tracker: ${ev.feature.label}/${ev.event} — lihat log")
    }

    private val streamUiBridge = object : com.adamstudio.workspace.di.StreamUiBridge {
        override fun markUserChangedSession() {
            userChangedSessionSinceInit = true
        }

        override fun syncActiveSessionUiState() = this@StudioViewModel.syncActiveSessionUiState()

        override fun mutateComposerStateFor(
            sessionKey: String,
            transform: (SessionComposerState) -> SessionComposerState,
        ): SessionComposerState = this@StudioViewModel.mutateComposerStateFor(sessionKey, transform)

        override fun showToast(msg: String) = this@StudioViewModel.showToast(msg)

        override fun openDialog(dialog: StudioDialog?) = this@StudioViewModel.openDialog(dialog)

        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) =
            this@StudioViewModel.setActiveArtifactFor(sessionKey, artifact)

        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) =
            this@StudioViewModel.setWorkspaceSheetOpenFor(sessionKey, open)

        override fun refreshKeyPoolStatus(probe: Boolean) = this@StudioViewModel.refreshKeyPoolStatus(probe)

        override fun updateSettings(next: AppSettings) = this@StudioViewModel.updateSettings(next)

        override fun cancelRecording() = this@StudioViewModel.cancelRecording()

        override fun activeMcpConnectors(): List<McpConnectorConfig> = mcpConnectorCoordinator.connectors.value

        override suspend fun requestMcpToolApproval(request: McpPendingApproval): Boolean =
            mcpConnectorCoordinator.requestApproval(request)

        override suspend fun onAutoSyncNeeded(targetConvId: String, triggerReason: String) {
            daytonaWorkspaceCoordinator.autoSyncWorkspaceToDaytonaIfNeeded(targetConvId, triggerReason)
        }

        override suspend fun synthesizeOfflineTts(cacheDir: java.io.File, script: String): ByteArray? =
            ttsController.synthesizeToWavBytes(cacheDir, script)
    }

    init {
        chatStreamCoordinator = ChatStreamCoordinator(
            host = container.streamCoordinatorHost,
            geminiEngine = geminiEngine,
            daytonaClient = daytonaClient,
            gitHubClient = gitHubClient,
            ttsController = ttsController,
            onAutoSyncNeeded = { convId, reason ->
                container.activeStreamUiBridge?.onAutoSyncNeeded(convId, reason)
            },
            streamHandles = container.sharedStreamHandles,
            streamGeneration = container.sharedStreamGeneration,
            offlineTtsFallbackProvider = { dir, script ->
                container.activeStreamUiBridge?.synthesizeOfflineTts(dir, script)
            },
        )
        daytonaWorkspaceCoordinator = DaytonaWorkspaceCoordinator(
            host = coordinatorHost,
            stateHolder = daytonaState,
            daytonaClient = daytonaClient,
            geminiEngine = geminiEngine,
            ttsController = ttsController,
            isConversationStreaming = { convId -> chatStreamCoordinator.isConversationStreaming(convId) },
            inspectDaytonaVm = { silent, convId -> daytonaFleetCoordinator.inspectDaytonaVm(silent, convId) },
        )
        daytonaFleetCoordinator = DaytonaFleetCoordinator(
            host = coordinatorHost,
            stateHolder = daytonaState,
            daytonaClient = daytonaClient,
            pullFilesFromDaytonaSuspend = { convId -> daytonaWorkspaceCoordinator.pullFilesFromDaytonaSuspend(convId) },
            scheduleDebouncedVmSync = { convId, delayMs -> daytonaWorkspaceCoordinator.scheduleDebouncedVmSync(convId, delayMs) },
        )
        daytonaHostingCoordinator = DaytonaHostingCoordinator(
            host = coordinatorHost,
            stateHolder = daytonaState,
            daytonaClient = daytonaClient,
            inspectDaytonaVm = { silent, convId -> daytonaFleetCoordinator.inspectDaytonaVm(silent, convId) },
        )
        gitAndContextCoordinator = GitAndContextCoordinator(
            host = coordinatorHost,
            daytonaState = daytonaState,
            gitHubClient = gitHubClient,
            daytonaClient = daytonaClient,
            geminiEngine = geminiEngine,
            inspectDaytonaVm = { silent, convId -> daytonaFleetCoordinator.inspectDaytonaVm(silent, convId) },
        )
        workspaceArtifactCoordinator = WorkspaceArtifactCoordinator(
            host = coordinatorHost,
            sendMessage = { text, convId -> chatStreamCoordinator.sendMessage(overrideText = text, targetConversationId = convId) },
            scheduleDebouncedVmSync = { convId, delayMs -> daytonaWorkspaceCoordinator.scheduleDebouncedVmSync(convId, delayMs) },
        )

        container.activeStreamUiBridge = streamUiBridge
        AgentForegroundService.stopStreamHandler = container.stopAllStreamsNotificationHandler
        runCatching { WorkspaceSyncWorker.schedulePeriodicSync(getApplication()) }
        viewModelScope.launch {
            val savedId = runCatching { settingsStore.activeConversationIdFlow.first() }.getOrNull()
            if (!userChangedSessionSinceInit && savedId != null && sessionRegistry.activeConversationId.value == null) {
                sessionRegistry.selectConversation(savedId)
                syncActiveSessionUiState()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.migratePlaintextSecretsIfNeeded() }
            val recovered = runCatching { repository.recoverInterruptedStreams() }.getOrDefault(0)
            if (recovered > 0) showToast("Memulihkan $recovered sesi AI yang terhenti — ketuk Lanjut untuk meneruskan")
        }
        viewModelScope.launch {
            settingsFlow.collect { cfg ->
                if (cfg.apiKey.isNotBlank()) refreshKeyPoolStatus(probe = false) else _keyPoolSummary.value = null
            }
        }
        viewModelScope.launch {
            activeSessionKey.collect { syncActiveSessionUiState() }
        }
        container.universalTracker.onErrorNotified = trackerErrorListener
    }

    val isRecordingAudio: StateFlow<Boolean> get() = mediaCoordinator.isRecordingAudio
    val recordingSeconds: StateFlow<Int> get() = mediaCoordinator.recordingSeconds
    val isTranscribing: StateFlow<Boolean> get() = mediaCoordinator.isTranscribing
    val transcribeStatus: StateFlow<String> get() = mediaCoordinator.transcribeStatus
    val playingTtsMessageId: StateFlow<String?> get() = mediaCoordinator.playingTtsMessageId

    val terminalEntries: StateFlow<List<TerminalEntry>> get() = daytonaState.terminalEntries
    val terminalCwd: StateFlow<String> get() = daytonaState.terminalCwd
    val commandHistory: StateFlow<List<String>> get() = daytonaState.commandHistory
    val vmTelemetry: StateFlow<DaytonaVmTelemetry?> get() = daytonaState.vmTelemetry
    val vmTelemetryHistory: StateFlow<List<DaytonaVmTelemetry>> get() = daytonaState.vmTelemetryHistory
    val vmTelemetryLoading: StateFlow<Boolean> get() = daytonaState.vmTelemetryLoading
    val vmTelemetryError: StateFlow<String?> get() = daytonaState.vmTelemetryError
    val daytonaBusy: StateFlow<Boolean> get() = daytonaState.daytonaBusy
    val daytonaCommandLabel: StateFlow<String> get() = daytonaState.daytonaCommandLabel

    val contextCompacting: StateFlow<Boolean> get() = gitAndContextCoordinator.contextCompacting
    val contextCompactProgress: StateFlow<String> get() = gitAndContextCoordinator.contextCompactProgress

    val mcpConnectors: StateFlow<List<McpConnectorConfig>> get() = mcpConnectorCoordinator.connectors
    val mcpTestingConnectorId: StateFlow<String?> get() = mcpConnectorCoordinator.testingConnectorId
    val mcpPendingApproval: StateFlow<McpPendingApproval?> get() = mcpConnectorCoordinator.pendingApproval

    val liveSessionState: StateFlow<LiveSessionUiState> get() = liveSessionCoordinator.uiState
    val liveSessionSheetOpen: StateFlow<Boolean> get() = liveSessionCoordinator.sheetOpen

    internal fun currentSessionKey(): String = sessionRegistry.currentSessionKey()

    internal fun syncActiveSessionUiState() {
        val key = currentSessionKey()
        val composer = sessionRegistry.getComposerState(key)
        val convBuilderMode = if (key == activeConversationId.value) conversations.value.find { it.id == key }?.builderMode else null
        _builderModeDraft.value = convBuilderMode ?: composer.builderMode
        _composerDraft.value = composer.draft
        _previousDraftBeforeEnhance.value = composer.previousDraftBeforeEnhance
        _isEnhancingPrompt.value = composer.isEnhancingPrompt
        _composerAttachments.value = composer.attachments
        _visualTarget.value = composer.visualTarget

        _activeArtifact.value = sessionRegistry.getActiveArtifact(key)
        _workspaceSheetOpen.value = sessionRegistry.isWorkspaceSheetOpen(key)
        _activeRunInspectorMessageId.value = sessionRegistry.getActiveRunInspectorMessageId(key)

        mediaCoordinator.syncForActiveSession(key)
        daytonaState.syncForActiveSession(key)
        gitAndContextCoordinator.syncForActiveSession(key)
    }

    internal fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState {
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

    internal fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {
        sessionRegistry.setActiveArtifact(sessionKey, artifact)
        if (sessionKey == currentSessionKey()) _activeArtifact.value = artifact
    }

    internal fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {
        sessionRegistry.setWorkspaceSheetOpen(sessionKey, open)
        if (sessionKey == currentSessionKey()) _workspaceSheetOpen.value = open
    }

    internal fun setActiveRunInspectorMessageIdFor(sessionKey: String, messageId: String?) {
        sessionRegistry.setActiveRunInspectorMessageId(sessionKey, messageId)
        if (sessionKey == currentSessionKey()) _activeRunInspectorMessageId.value = messageId
    }

    internal suspend fun updateConversationById(convId: String, fallback: Conversation? = null, transform: (Conversation) -> Conversation): Conversation? {
        val lock = convMutationLocks.computeIfAbsent(convId) { Mutex() }
        return lock.withLock {
            val base = conversations.value.find { it.id == convId } ?: fallback ?: return@withLock null
            val next = transform(base)
            repository.saveConversation(next)
            next
        }
    }

    fun flushActiveStreamCheckpoint() = chatStreamCoordinator.flushActiveStreamCheckpoint()

    override fun onCleared() {
        super.onCleared()
        val activeStreams = container.activeStreamCount()
        container.universalTracker.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
            event = "vm_cleared",
            message = "StudioViewModel.onCleared (activeStreams=$activeStreams — stream tetap berjalan di background).",
            details = mapOf("activeStreams" to activeStreams.toString()),
        )
        flushActiveStreamCheckpoint()
        if (container.activeStreamUiBridge === streamUiBridge) {
            container.activeStreamUiBridge = null
        }
        if (activeStreams == 0 && AgentForegroundService.stopStreamHandler === container.stopAllStreamsNotificationHandler) {
            AgentForegroundService.stopStreamHandler = null
        }
        mcpConnectorCoordinator.cancelPendingApprovals()
        container.universalTracker.clearErrorListenerIfSame(trackerErrorListener)
        liveSessionCoordinator.release()
        mediaCoordinator.release()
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
        val suffix = if (explainMode) "\n\nJelaskan bagian di atas secara ringkas dan jelas beserta contoh konkret." else "\n\n"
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
        if (id != activeConversationId.value) cancelRecording()
        val cleanQuery = searchQuery.trim()
        val matchedId = if (id != null && cleanQuery.isNotEmpty()) {
            conversations.value.find { it.id == id }?.let { StudioFormatUtils.findMatchedMessageId(it, cleanQuery) }
        } else {
            null
        }
        _jumpToMessageId.value = matchedId
        _highlightedMessageId.value = matchedId
        sessionRegistry.selectConversation(id)
        syncActiveSessionUiState()
        viewModelScope.launch { settingsStore.saveActiveConversationId(id) }
    }

    fun newConversation() {
        userChangedSessionSinceInit = true
        cancelRecording()
        _jumpToMessageId.value = null
        _highlightedMessageId.value = null
        sessionRegistry.startFreshNewSession()
        syncActiveSessionUiState()
        viewModelScope.launch { settingsStore.saveActiveConversationId(null) }
    }

    fun switchBuilderMode(mode: BuilderMode) {
        val targetKey = currentSessionKey()
        mutateComposerStateFor(targetKey) { it.copy(builderMode = mode) }
        val current = activeConversation.value?.takeIf { it.id == targetKey } ?: return
        viewModelScope.launch {
            updateConversationById(current.id, fallback = current) { latest ->
                val updatedWs = if (mode.usesEmergentHarness && latest.workspace == null) WorkspaceEngine.createEmptyWorkspace() else latest.workspace
                latest.copy(builderMode = mode, workspace = updatedWs, updatedAt = System.currentTimeMillis())
            }
        }
    }

    fun selectModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        viewModelScope.launch {
            settingsStore.saveActiveModelId(clean)
            activeConversation.value?.let { repository.saveConversation(it.copy(model = clean, updatedAt = System.currentTimeMillis())) }
            val currentCfg = settingsFlow.value
            val isPreset = ModelCatalog.PRESET_MODELS.any { it.id.equals(clean, ignoreCase = true) }
            val updatedCustomModels = if (!isPreset) {
                (listOf(clean) + currentCfg.customSavedModels.filterNot { it.equals(clean, ignoreCase = true) }).take(12)
            } else {
                currentCfg.customSavedModels
            }
            val validLevel = ModelCatalog.resolveValidThinkingLevel(clean, currentCfg.thinkingLevel)
            if (validLevel != currentCfg.thinkingLevel || updatedCustomModels != currentCfg.customSavedModels) {
                settingsStore.saveSettings(currentCfg.copy(thinkingLevel = validLevel, customSavedModels = updatedCustomModels))
            }
        }
    }

    fun removeCustomModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId)
        if (clean.isBlank()) return
        viewModelScope.launch {
            val currentCfg = settingsFlow.value
            val next = currentCfg.customSavedModels.filterNot { it.equals(clean, ignoreCase = true) }
            if (next != currentCfg.customSavedModels) settingsStore.saveSettings(currentCfg.copy(customSavedModels = next))
        }
    }

    fun selectImageModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId).ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID }
        viewModelScope.launch {
            val currentCfg = settingsFlow.value
            val isPreset = ModelCatalog.PRESET_IMAGE_MODELS.any { it.id.equals(clean, ignoreCase = true) }
            val updatedCustom = if (!isPreset) {
                (listOf(clean) + currentCfg.customSavedImageModels.filterNot { it.equals(clean, ignoreCase = true) }).take(12)
            } else {
                currentCfg.customSavedImageModels
            }
            if (clean != currentCfg.imageModelId || updatedCustom != currentCfg.customSavedImageModels) {
                settingsStore.saveSettings(currentCfg.copy(imageModelId = clean, customSavedImageModels = updatedCustom))
            }
        }
        showToast("Model gambar diatur ke $clean")
    }

    fun removeCustomImageModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId)
        if (clean.isBlank()) return
        viewModelScope.launch {
            val currentCfg = settingsFlow.value
            val next = currentCfg.customSavedImageModels.filterNot { it.equals(clean, ignoreCase = true) }
            if (next != currentCfg.customSavedImageModels) settingsStore.saveSettings(currentCfg.copy(customSavedImageModels = next))
        }
    }

    fun selectTtsModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId).ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID }
        viewModelScope.launch {
            val currentCfg = settingsFlow.value
            val isPreset = ModelCatalog.PRESET_TTS_MODELS.any { it.id.equals(clean, ignoreCase = true) }
            val updatedCustom = if (!isPreset) {
                (listOf(clean) + currentCfg.customSavedTtsModels.filterNot { it.equals(clean, ignoreCase = true) }).take(12)
            } else {
                currentCfg.customSavedTtsModels
            }
            if (clean != currentCfg.ttsModelId || updatedCustom != currentCfg.customSavedTtsModels) {
                settingsStore.saveSettings(currentCfg.copy(ttsModelId = clean, customSavedTtsModels = updatedCustom))
            }
        }
        showToast("Model TTS diatur ke $clean")
    }

    fun removeCustomTtsModel(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId)
        if (clean.isBlank()) return
        viewModelScope.launch {
            val currentCfg = settingsFlow.value
            val next = currentCfg.customSavedTtsModels.filterNot { it.equals(clean, ignoreCase = true) }
            if (next != currentCfg.customSavedTtsModels) settingsStore.saveSettings(currentCfg.copy(customSavedTtsModels = next))
        }
    }

    fun selectPersona(personaId: String) {
        val preset = PersonaCatalog.PRESETS.find { it.id == personaId } ?: return
        viewModelScope.launch {
            val cur = settingsFlow.value
            val validLevel = ModelCatalog.resolveValidThinkingLevel(activeConversation.value?.model ?: activeModelId.value, preset.recommendedThinkingLevel)
            settingsStore.saveSettings(cur.copy(activePersonaId = preset.id, systemInstruction = preset.systemInstruction, thinkingLevel = validLevel))
        }
        showToast("Persona beralih ke ${preset.name}")
    }

    fun updateSettings(next: AppSettings) {
        viewModelScope.launch {
            try {
                settingsStore.saveSettings(next)
            } catch (e: com.adamstudio.workspace.data.local.SecretVaultUnavailableException) {
                showToast(e.message ?: "Enkripsi Keystore tidak tersedia; API key tidak disimpan.")
            }
        }
    }

    fun cycleThemeSkin() {
        val skins = ThemeSkin.entries
        val cur = settingsFlow.value.skin
        val next = skins[(skins.indexOf(cur) + 1) % skins.size]
        updateSettings(settingsFlow.value.copy(skin = next))
        showToast("Tema: ${next.label}")
    }

    fun togglePinConversation(id: String) {
        val target = conversations.value.find { it.id == id } ?: return
        viewModelScope.launch { repository.saveConversation(target.copy(pinned = !target.pinned)) }
    }

    fun renameConversation(id: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        val target = conversations.value.find { it.id == id } ?: return
        viewModelScope.launch { repository.saveConversation(target.copy(title = clean, updatedAt = System.currentTimeMillis())) }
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
            if (activeConversationId.value == null) settingsStore.saveActiveConversationId(null)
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
        val nextMsgs = conv.messages.map { m -> if (m.id == messageId) m.copy(starred = !m.starred) else m }
        viewModelScope.launch { repository.saveConversation(conv.copy(messages = nextMsgs)) }
    }

    fun refreshKeyPoolStatus(probe: Boolean) {
        viewModelScope.launch {
            val summary = keyPoolManager.getStatusSnapshot(
                rawKeys = settingsFlow.value.apiKey,
                targetModel = activeConversation.value?.model ?: activeModelId.value,
                probe = probe,
                geminiBaseUrl = settingsFlow.value.geminiBaseUrl,
            )
            _keyPoolSummary.value = summary
            if (probe) showToast("Key Pool Probe: ${summary.ready}/${summary.total} keys ready")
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
    fun enhanceDraftPrompt() = mediaCoordinator.enhanceDraftPrompt()
    fun undoEnhancedPrompt() {
        mutateComposerStateFor(currentSessionKey()) { cur ->
            val prev = cur.previousDraftBeforeEnhance ?: return@mutateComposerStateFor cur
            cur.copy(draft = prev, previousDraftBeforeEnhance = null)
        }
    }

    fun toggleSpeechRecording(): Unit = mediaCoordinator.toggleSpeechRecording()
    fun cancelRecording(): Unit = mediaCoordinator.cancelRecording()
    fun toggleSpeakMessage(messageId: String, markdown: String): Unit = mediaCoordinator.toggleSpeakMessage(messageId, markdown)
    fun removeAttachment(id: String) {
        mutateComposerStateFor(currentSessionKey()) { cur -> cur.copy(attachments = cur.attachments.filterNot { it.id == id }) }
    }

    fun addAttachmentsFromUris(uris: List<Uri>) = mediaCoordinator.addAttachmentsFromUris(uris)
    fun handleIncomingShareIntent(intent: Intent?) = mediaCoordinator.handleIncomingShareIntent(intent)

    // Core Chat Streaming & Emergent Loop
    fun sendMessage(overrideText: String? = null, targetConversationId: String? = null) =
        chatStreamCoordinator.sendMessage(overrideText, targetConversationId)

    fun steerActiveRun(directive: String, targetConversationId: String? = activeConversationId.value): Boolean =
        chatStreamCoordinator.steerActiveRun(directive, targetConversationId)

    fun submitEmergentClarification(messageId: String, summaryText: String, targetConversationId: String? = activeConversationId.value) =
        chatStreamCoordinator.submitEmergentClarification(messageId, summaryText, targetConversationId)

    fun continueFromMessage(messageId: String, targetConversationId: String? = activeConversationId.value) =
        chatStreamCoordinator.continueFromMessage(messageId, targetConversationId)

    fun editAndResendMessage(messageId: String, editedText: String, targetConversationId: String? = activeConversationId.value) =
        chatStreamCoordinator.editAndResendMessage(messageId, editedText, targetConversationId)

    fun regenerateFromAssistant(assistantMsgId: String, targetConversationId: String? = activeConversationId.value) =
        chatStreamCoordinator.regenerateFromAssistant(assistantMsgId, targetConversationId)

    fun fixErrorWithAi(errorMsg: String, contextTitle: String, targetConversationId: String? = activeConversationId.value) =
        chatStreamCoordinator.fixErrorWithAi(errorMsg, contextTitle, targetConversationId)

    fun stopStreaming(conversationId: String? = activeConversationId.value) = chatStreamCoordinator.stopStreaming(conversationId)
    fun stopAllStreaming() = chatStreamCoordinator.stopAllStreaming()

    // Artifacts & Emergent Workspace IDE Actions
    fun openArtifact(artifact: ArtifactItem, targetSessionKey: String? = null) = setActiveArtifactFor(targetSessionKey ?: currentSessionKey(), artifact)
    fun closeArtifact(targetSessionKey: String? = null) = setActiveArtifactFor(targetSessionKey ?: currentSessionKey(), null)
    fun openLatestArtifact() = workspaceArtifactCoordinator.openLatestArtifact()
    fun updateArtifactContent(artifact: ArtifactItem, newContent: String, targetConversationId: String? = activeConversationId.value) =
        workspaceArtifactCoordinator.updateArtifactContent(artifact, newContent, targetConversationId)

    fun iterateArtifactWithAi(artifact: ArtifactItem, instruction: String, targetConversationId: String? = activeConversationId.value) =
        workspaceArtifactCoordinator.iterateArtifactWithAi(artifact, instruction, targetConversationId)

    fun sendArtifactToWorkspace(artifact: ArtifactItem, targetConversationId: String? = activeConversationId.value) =
        workspaceArtifactCoordinator.sendArtifactToWorkspace(artifact, targetConversationId)

    fun setWorkspaceSheetOpen(open: Boolean, targetSessionKey: String? = null) = setWorkspaceSheetOpenFor(targetSessionKey ?: currentSessionKey(), open)
    fun openRunInspector(messageId: String, targetSessionKey: String? = null) = setActiveRunInspectorMessageIdFor(targetSessionKey ?: currentSessionKey(), messageId)
    fun closeRunInspector(targetSessionKey: String? = null) = setActiveRunInspectorMessageIdFor(targetSessionKey ?: currentSessionKey(), null)

    fun selectWorkspaceActiveFile(path: String) = workspaceArtifactCoordinator.selectWorkspaceActiveFile(path)
    fun updateWorkspaceFileContent(path: String, content: String) = workspaceArtifactCoordinator.updateWorkspaceFileContent(path, content)
    fun createWorkspaceFile(path: String) = workspaceArtifactCoordinator.createWorkspaceFile(path)
    fun deleteWorkspaceFile(path: String) = workspaceArtifactCoordinator.deleteWorkspaceFile(path)
    fun renameWorkspaceFile(oldPath: String, newRawPath: String) = workspaceArtifactCoordinator.renameWorkspaceFile(oldPath, newRawPath)
    fun askAiAboutWorkspaceFile(path: String) = workspaceArtifactCoordinator.askAiAboutWorkspaceFile(path)
    fun scaffoldWorkspaceConfigs() = workspaceArtifactCoordinator.scaffoldWorkspaceConfigs()
    fun buildWorkspaceZipBytes(): ByteArray? = workspaceArtifactCoordinator.buildWorkspaceZipBytes()
    fun saveImageAttachmentToWorkspaceAssets(attachment: Attachment, targetConversationId: String? = activeConversationId.value) =
        workspaceArtifactCoordinator.saveImageAttachmentToWorkspaceAssets(attachment, targetConversationId)

    // Daytona Cloud VM Workspace, Fleet & Hosting
    fun clearTerminal() = daytonaWorkspaceCoordinator.clearTerminal()
    fun runDaytonaCommand(command: String) = daytonaWorkspaceCoordinator.runDaytonaCommand(command)
    fun syncFilesToDaytona() = daytonaWorkspaceCoordinator.syncFilesToDaytona()
    fun pullFilesFromDaytona() = daytonaWorkspaceCoordinator.pullFilesFromDaytona()
    fun fetchDaytonaDevLogs() = daytonaWorkspaceCoordinator.fetchDaytonaDevLogs()
    fun selectWorkspacePort(port: Int) = daytonaWorkspaceCoordinator.selectWorkspacePort(port)
    fun deployDaytonaPreview(port: Int = 5173, preferBundle: Boolean = true) = daytonaWorkspaceCoordinator.deployDaytonaPreview(port, preferBundle)
    fun renderRemotionVideo(
        compositionId: String = "MainVideo",
        codec: String = "h264",
        renderType: String = "video",
        scale: Double = 1.0,
        muted: Boolean = false,
        frameRange: String? = null,
        propsJson: org.json.JSONObject? = null,
    ) = daytonaWorkspaceCoordinator.renderRemotionVideo(compositionId, codec, renderType, scale, muted, frameRange, propsJson)

    fun generateQuickRemotionAudio(
        kind: String,
        style: String,
        voiceText: String = "",
        voiceName: String = "Kore",
        durationSec: Double = 8.0,
        deliveryStyle: String = "",
    ) = daytonaWorkspaceCoordinator.generateQuickRemotionAudio(kind, style, voiceText, voiceName, durationSec, deliveryStyle)

    fun stopDaytonaSandbox() = daytonaFleetCoordinator.stopDaytonaSandbox()
    fun attachDaytonaSandbox(sandboxId: String, port: Int = 5173) = daytonaFleetCoordinator.attachDaytonaSandbox(sandboxId, port)
    suspend fun deleteDaytonaSandbox(sandboxId: String): Boolean = daytonaFleetCoordinator.deleteDaytonaSandbox(sandboxId)
    suspend fun listDaytonaSandboxes(): List<DaytonaSandboxSummary> = daytonaFleetCoordinator.listDaytonaSandboxes()
    suspend fun listDaytonaSandboxesResult(): Result<List<DaytonaSandboxSummary>> = daytonaFleetCoordinator.listDaytonaSandboxesResult()
    fun inspectDaytonaVm(silent: Boolean = false, targetConversationId: String? = activeConversationId.value) =
        daytonaFleetCoordinator.inspectDaytonaVm(silent, targetConversationId)

    suspend fun startDaytonaSandboxById(sandboxId: String): Boolean = daytonaFleetCoordinator.startDaytonaSandboxById(sandboxId)
    suspend fun stopDaytonaSandboxById(sandboxId: String): Boolean = daytonaFleetCoordinator.stopDaytonaSandboxById(sandboxId)
    suspend fun readDaytonaEnv(): Result<String> = daytonaFleetCoordinator.readDaytonaEnv()
    suspend fun saveDaytonaEnv(content: String): Result<Unit> = daytonaFleetCoordinator.saveDaytonaEnv(content)
    fun deployProductionHost(port: Int = 5173, alwaysOn: Boolean = true, makePublic: Boolean = true, startTunnel: Boolean = false) =
        daytonaHostingCoordinator.deployProductionHost(port, alwaysOn, makePublic, startTunnel)

    fun restartHostingService(port: Int = 5173) = daytonaHostingCoordinator.restartHostingService(port)
    fun stopHostingService(port: Int = 5173) = daytonaHostingCoordinator.stopHostingService(port)
    fun startQuickTunnel(port: Int = 5173) = daytonaHostingCoordinator.startQuickTunnel(port)
    fun stopQuickTunnel() = daytonaHostingCoordinator.stopQuickTunnel()
    suspend fun checkHostingHealth(port: Int = 5173): Result<DaytonaHostingHealth> = daytonaHostingCoordinator.checkHostingHealth(port)
    fun updateCloudflareTunnelConfig(token: String, customUrl: String, allowFallback: Boolean) =
        daytonaHostingCoordinator.updateCloudflareTunnelConfig(token, customUrl, allowFallback)

    fun updateSandboxAutoStop(intervalMinutes: Int) = daytonaHostingCoordinator.updateSandboxAutoStop(intervalMinutes)
    fun updateSandboxAutoArchive(intervalMinutes: Int) = daytonaHostingCoordinator.updateSandboxAutoArchive(intervalMinutes)
    fun updateSandboxAutoDelete(intervalMinutes: Int) = daytonaHostingCoordinator.updateSandboxAutoDelete(intervalMinutes)
    fun updateSandboxPublic(isPublic: Boolean) = daytonaHostingCoordinator.updateSandboxPublic(isPublic)
    fun startActiveSandbox() = daytonaFleetCoordinator.startActiveSandbox()
    fun restartActiveSandbox() = daytonaFleetCoordinator.restartActiveSandbox()
    fun archiveActiveSandbox() = daytonaFleetCoordinator.archiveActiveSandbox()
    fun detachDaytonaSandbox() = daytonaFleetCoordinator.detachDaytonaSandbox()
    suspend fun archiveDaytonaSandboxById(sandboxId: String): Boolean = daytonaFleetCoordinator.archiveDaytonaSandboxById(sandboxId)
    suspend fun stopIdleDaytonaSandboxes(sandboxIds: List<String>): Int = daytonaFleetCoordinator.stopIdleDaytonaSandboxes(sandboxIds)
    suspend fun createCustomDaytonaSandbox(request: DaytonaCreateSandboxRequest): Result<String> = daytonaFleetCoordinator.createCustomDaytonaSandbox(request)
    suspend fun generateSignedPreviewUrl(port: Int = 5173, expiresInSeconds: Int = 3600): Result<Pair<String, String?>> =
        daytonaFleetCoordinator.generateSignedPreviewUrl(port, expiresInSeconds)

    suspend fun resolveDaytonaPortUrl(port: Int): Result<String> = daytonaFleetCoordinator.resolveDaytonaPortUrl(port)

    // GitHub Connector & Smart Diff Push
    suspend fun listUserGitHubRepos(): Result<List<GitHubRepoSummary>> = gitHubClient.listRepos(settingsFlow.value.githubToken)
    suspend fun listGitHubRepoBranches(owner: String, repo: String): Result<List<String>> = gitHubClient.listBranches(settingsFlow.value.githubToken, owner, repo)
    suspend fun createUserGitHubRepo(name: String, isPrivate: Boolean, description: String? = null): Result<GitHubRepoSummary> =
        gitHubClient.createRepo(settingsFlow.value.githubToken, name, isPrivate, description)

    suspend fun connectGitHubRepo(owner: String, repo: String, branch: String?): Result<GitHubProjectContext> =
        gitAndContextCoordinator.connectGitHubRepo(owner, repo, branch)

    fun pinGitHubFilesToContext(paths: List<String>) = gitAndContextCoordinator.pinGitHubFilesToContext(paths)
    fun cloneGitHubRepoIntoEmergentWorkspace() = gitAndContextCoordinator.cloneGitHubRepoIntoEmergentWorkspace()
    fun disconnectGitHubRepo() = gitAndContextCoordinator.disconnectGitHubRepo()

    // MCP Connectors (Composio, Zapier MCP, Custom Remote Streamable HTTP)
    fun saveMcpConnector(draft: McpConnectorConfig, onSaved: (() -> Unit)? = null) =
        mcpConnectorCoordinator.saveConnector(draft, onSaved)

    fun deleteMcpConnector(connectorId: String) = mcpConnectorCoordinator.deleteConnector(connectorId)
    fun setMcpConnectorEnabled(connectorId: String, enabled: Boolean) =
        mcpConnectorCoordinator.setConnectorEnabled(connectorId, enabled)

    fun setMcpToolEnabled(connectorId: String, toolName: String, enabled: Boolean) =
        mcpConnectorCoordinator.setToolEnabled(connectorId, toolName, enabled)

    fun setMcpToolAlwaysAllowed(connectorId: String, toolName: String, alwaysAllow: Boolean) =
        mcpConnectorCoordinator.setToolAlwaysAllowed(connectorId, toolName, alwaysAllow)

    fun refreshMcpConnectorTools(connectorId: String) =
        mcpConnectorCoordinator.refreshConnectorTools(connectorId)

    suspend fun testAndDiscoverMcpConnector(
        draft: McpConnectorConfig,
        persistResultIfExists: Boolean,
    ): McpConnectorTestResult = mcpConnectorCoordinator.testAndDiscover(draft, persistResultIfExists)

    fun resolveMcpApproval(approvalId: String, decision: McpApprovalDecision) =
        mcpConnectorCoordinator.resolveApproval(approvalId, decision)

    // Gemini Live Real-Time Screen Share & Duplex Voice
    fun openLiveSessionSheet() = liveSessionCoordinator.openSheet()
    fun closeLiveSessionSheet() = liveSessionCoordinator.closeSheet()
    fun startLiveSession(micAvailable: Boolean = true) = liveSessionCoordinator.startLiveSession(micAvailable = micAvailable)
    fun onLiveMediaProjectionResult(resultCode: Int, data: Intent?, micAvailable: Boolean = true) =
        liveSessionCoordinator.onMediaProjectionResult(resultCode, data, micAvailable = micAvailable)
    fun stopLiveScreenSharingOnly() = liveSessionCoordinator.stopScreenSharingOnly()
    fun stopLiveSession() = liveSessionCoordinator.stopLiveSession()
    fun toggleLiveMicMute() = liveSessionCoordinator.toggleMicMute()
    fun sendLiveText(text: String): Boolean = liveSessionCoordinator.sendLiveText(text)
    fun selectLiveModel(modelId: String) = liveSessionCoordinator.selectLiveModel(modelId)
    fun selectLiveTransportMode(mode: LiveTransportMode) = liveSessionCoordinator.selectTransportMode(mode)
    fun selectLiveVoice(voiceName: String) = liveSessionCoordinator.selectLiveVoice(voiceName)
    fun selectLiveVoiceEffect(effect: com.adamstudio.workspace.data.model.LiveVoiceEffect) =
        liveSessionCoordinator.selectLiveVoiceEffect(effect)
    fun selectLivePersonaStyle(style: com.adamstudio.workspace.data.model.LivePersonaStyle) =
        liveSessionCoordinator.selectLivePersonaStyle(style)
    fun selectLiveInteractionMode(mode: com.adamstudio.workspace.data.model.LiveInteractionMode) =
        liveSessionCoordinator.selectLiveInteractionMode(mode)
    fun setLiveAutoOverlay(enabled: Boolean) = liveSessionCoordinator.setAutoOverlayEnabled(enabled)
    fun setLiveDeviceControlEnabled(enabled: Boolean) = liveSessionCoordinator.setDeviceControlEnabled(enabled)
    fun setLiveCursorEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveCursorEnabled(enabled)
    fun setLiveDebugCrosshairEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveDebugCrosshairEnabled(enabled)
    fun recalibrateLiveCursor() {
        val origin = liveSessionCoordinator.recalibrateLiveCursor()
        showToast("Kalibrasi ulang kursor selesai (origin=$origin)")
    }
    fun clearLiveCoordinateLog() = liveSessionCoordinator.clearLiveCoordinateLog()
    fun selectLiveFps(fps: Int) = liveSessionCoordinator.selectLiveFps(fps)
    fun selectLiveJpegQuality(quality: Int) = liveSessionCoordinator.selectLiveJpegQuality(quality)
    fun selectLiveMaxFrameEdgePx(edgePx: Int) = liveSessionCoordinator.selectLiveMaxFrameEdgePx(edgePx)
    fun updateLiveSystemInstruction(instruction: String) = liveSessionCoordinator.updateLiveSystemInstruction(instruction)
    fun updateLiveUiSubAgentModel(rawModel: String) = liveSessionCoordinator.updateLiveUiSubAgentModel(rawModel)
    fun selectLiveUiSubAgentThinkingLevel(level: com.adamstudio.workspace.data.model.ThinkingLevel) =
        liveSessionCoordinator.selectLiveUiSubAgentThinkingLevel(level)
    fun selectLiveDuplexThinkingLevel(level: com.adamstudio.workspace.data.model.LiveDuplexThinkingLevel) =
        liveSessionCoordinator.selectLiveDuplexThinkingLevel(level)
    fun selectLiveWebRtcAudioMode(mode: com.adamstudio.workspace.data.model.LiveWebRtcAudioMode) =
        liveSessionCoordinator.setWebRtcAudioMode(mode)
    fun setLiveWebRtcAntiClipEnabled(enabled: Boolean) =
        liveSessionCoordinator.setWebRtcAntiClipEnabled(enabled)
    fun switchLiveToWebSocketAndReconnect() =
        liveSessionCoordinator.switchToWebSocketAndReconnect()
    fun approveLivePendingAction() = liveSessionCoordinator.approvePendingAction()
    fun denyLivePendingAction() = liveSessionCoordinator.denyPendingAction()
    fun refreshLiveAccessibilityStatus(): Boolean = liveSessionCoordinator.refreshAccessibilityStatus()
    fun canDrawLiveOverlay(): Boolean = liveSessionCoordinator.canDrawOverlay()
    fun enterLiveOverlayHomeMode() = liveSessionCoordinator.enterOverlayHomeMode(delayMs = 0L)
    fun clearLiveTranscripts() = liveSessionCoordinator.clearTranscripts()
    fun setLiveMemoryEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveMemoryEnabled(enabled)
    fun setLiveNotificationAccessEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveNotificationAccessEnabled(enabled)
    fun setLiveProactiveNotifAlerts(enabled: Boolean) = liveSessionCoordinator.setLiveProactiveNotifAlerts(enabled)
    fun setLiveConfirmSensitiveActions(enabled: Boolean) = liveSessionCoordinator.setLiveConfirmSensitiveActions(enabled)
    fun setLiveWorkspaceBridgeEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveWorkspaceBridgeEnabled(enabled)
    fun setLiveCameraLookEnabled(enabled: Boolean) = liveSessionCoordinator.setLiveCameraLookEnabled(enabled)
    fun setLivePersonalSensesEnabled(enabled: Boolean) = liveSessionCoordinator.setLivePersonalSensesEnabled(enabled)
    fun refreshLiveCapabilitiesStatus() = liveSessionCoordinator.refreshLiveCapabilitiesStatus()
    fun clearJarvisMemories() = liveSessionCoordinator.clearJarvisMemories()

    suspend fun analyzeGitHubPushDiff(owner: String, repo: String, branch: String, includeWorkflows: Boolean, createBranch: Boolean): Result<GitHubDiffSummary> =
        gitAndContextCoordinator.analyzeGitHubPushDiff(owner, repo, branch, includeWorkflows, createBranch)

    suspend fun generateAiCommitMessage(diff: GitHubDiffSummary, detailMode: Boolean): Result<String> =
        gitAndContextCoordinator.generateAiCommitMessage(diff, detailMode)

    suspend fun executeGitHubPush(owner: String, repo: String, branch: String, commitMessage: String, includeWorkflows: Boolean, createBranch: Boolean): GitHubPushResult =
        gitAndContextCoordinator.executeGitHubPush(owner, repo, branch, commitMessage, includeWorkflows, createBranch)

    // Local Git Snapshot Engine (Eclipse JGit + java-diff-utils)
    suspend fun commitLocalWorkspaceSnapshot(message: String): Result<LocalGitCommitInfo> = gitAndContextCoordinator.commitLocalWorkspaceSnapshot(message)
    suspend fun loadLocalGitHistory(): List<LocalGitCommitInfo> = gitAndContextCoordinator.loadLocalGitHistory()
    suspend fun loadLocalGitCommitDiff(commitId: String): List<UnifiedFileDiff> = gitAndContextCoordinator.loadLocalGitCommitDiff(commitId)
    suspend fun restoreLocalGitCommit(commitId: String): Result<Int> = gitAndContextCoordinator.restoreLocalGitCommit(commitId)

    // Context Manager, Import & Export
    fun updateConversationContextConfig(config: ConversationContextConfig) = gitAndContextCoordinator.updateConversationContextConfig(config)
    fun compactActiveContextWithAi(keepRecentCount: Int) = gitAndContextCoordinator.compactActiveContextWithAi(keepRecentCount)
    fun resetCompactedContext() = gitAndContextCoordinator.resetCompactedContext()
    fun createImportedConversation(parsed: ParsedImportResult) = gitAndContextCoordinator.createImportedConversation(parsed)
    fun exportActiveConversationMarkdown(): String = gitAndContextCoordinator.exportActiveConversationMarkdown()
    fun exportActiveConversationJson(): String = gitAndContextCoordinator.exportActiveConversationJson()

    suspend fun exportFullBackupJson(includeSecrets: Boolean = false): String = repository.exportBackupJson(settingsFlow.value, includeSecrets = includeSecrets)
    suspend fun importFullBackupJson(rawJson: String): Result<Int> = gitAndContextCoordinator.importFullBackupJson(rawJson)

    val universalTrackerSnapshot: StateFlow<com.adamstudio.workspace.data.model.TrackerSnapshot>
        get() = container.universalTracker.snapshot
    fun markUniversalTrackerViewed() = container.universalTracker.markIssuesViewed()
    fun clearUniversalTrackerLogs() = container.universalTracker.clear()
    fun exportUniversalTrackerJson(): String = container.universalTracker.exportReportJson(getApplication())
    fun exportUniversalTrackerSummary(): String = container.universalTracker.exportSummaryText(getApplication())
    fun writeUniversalTrackerShareFile(): java.io.File? = runCatching {
        container.universalTracker.writeShareFile(getApplication())
    }.getOrNull()

    companion object {
        fun provideFactory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(StudioViewModel::class.java)) {
                    return StudioViewModel(container.application, container) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
