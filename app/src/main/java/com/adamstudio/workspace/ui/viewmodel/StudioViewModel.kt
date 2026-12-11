package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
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

    internal val wavRecorder = WavAudioRecorder()
    internal val speechHelper = AndroidSpeechHelper(application)
    internal val ttsController = StudioTtsController(application)

    val settings: StateFlow<AppSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val conversations: StateFlow<List<Conversation>> = repository.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeConversationId: StateFlow<String?> = settingsStore.activeConversationIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val activeModelId: StateFlow<String> = settingsStore.activeModelIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, ModelCatalog.DEFAULT_MODEL_ID)

    val activeConversation: StateFlow<Conversation?> = combine(
        conversations,
        activeConversationId,
    ) { list, activeId ->
        if (activeId == null) null else list.find { it.id == activeId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal val _streamState = MutableStateFlow(ActiveStreamState())
    val streamState: StateFlow<ActiveStreamState> = _streamState.asStateFlow()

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

    internal val terminalEntriesByConv = ConcurrentHashMap<String, List<TerminalEntry>>()
    internal val terminalCwdByConv = ConcurrentHashMap<String, String>()
    internal val commandHistoryByConv = ConcurrentHashMap<String, List<String>>()
    internal val vmTelemetryByConv = ConcurrentHashMap<String, DaytonaVmTelemetry?>()
    internal val vmTelemetryHistoryByConv = ConcurrentHashMap<String, List<DaytonaVmTelemetry>>()
    internal val vmTelemetryErrorByConv = ConcurrentHashMap<String, String?>()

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

    internal var streamJob: Job? = null
    internal val streamGeneration = AtomicLong(0L)
    @Volatile
    internal var activeStopImmediateHook: (() -> Unit)? = null
    internal var recordingTimerJob: Job? = null
    internal var usingAndroidRecognizer = false
    @Volatile
    internal var activeCheckpointFlusher: (suspend () -> Unit)? = null
    internal val persistenceFallbackScope = CoroutineScope(Dispatchers.IO + NonCancellable)

    init {
        ttsController.setStateListener { playingId ->
            _playingTtsMessageId.value = playingId
        }
        AgentForegroundService.stopStreamHandler = { stopStreaming() }
        runCatching { WorkspaceSyncWorker.schedulePeriodicSync(getApplication()) }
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
            activeConversationId.collect { convId ->
                syncActiveConversationShellState(convId)
            }
        }
    }

    internal fun syncActiveConversationShellState(convId: String?) {
        val key = convId ?: "__new__"
        val cwd = terminalCwdByConv[key] ?: "~/adam-app"
        _terminalCwd.value = cwd
        _terminalEntries.value = terminalEntriesByConv[key] ?: defaultTerminalWelcomeEntries(cwd)
        _commandHistory.value = commandHistoryByConv[key].orEmpty()
        _vmTelemetry.value = vmTelemetryByConv[key]
        _vmTelemetryHistory.value = vmTelemetryHistoryByConv[key].orEmpty()
        _vmTelemetryError.value = vmTelemetryErrorByConv[key]
    }

    fun flushActiveStreamCheckpoint() {
        val flusher = activeCheckpointFlusher ?: return
        persistenceFallbackScope.launch {
            runCatching { flusher() }
        }
    }

    override fun onCleared() {
        super.onCleared()
        flushActiveStreamCheckpoint()
        AgentForegroundService.stopStreamHandler = null
        AgentForegroundService.stop(getApplication())
        geminiEngine.cancelActiveRequests()
        daytonaClient.cancelActiveRequests()
        gitHubClient.cancelActiveRequests()
        streamJob?.cancel()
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
        _composerDraft.value = text
    }

    fun clearVisualTarget() {
        _visualTarget.value = null
    }

    fun attachVisualTarget(target: VisualTarget) {
        _visualTarget.value = target
        _activeArtifact.value = null
        _workspaceSheetOpen.value = false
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
        val prev = _composerDraft.value.trimEnd()
        _composerDraft.value = if (prev.isNotEmpty()) "$prev\n\n$quoted$suffix" else "$quoted$suffix"
        showToast(if (explainMode) "Dimasukkan ke Composer untuk dijelaskan" else "Kutipan disisipkan ke Composer")
    }

    fun setComposerDraftFromTemplate(template: String) {
        _composerDraft.value = template
    }

    fun clearPendingJumpMessage() {
        _jumpToMessageId.value = null
    }

    fun clearHighlightedMessage() {
        _highlightedMessageId.value = null
    }

    fun selectConversation(id: String?, searchQuery: String = "") {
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
        viewModelScope.launch {
            settingsStore.saveActiveConversationId(id)
        }
        _activeArtifact.value = null
        _workspaceSheetOpen.value = false
    }

    fun newConversation() {
        _jumpToMessageId.value = null
        _highlightedMessageId.value = null
        viewModelScope.launch {
            settingsStore.saveActiveConversationId(null)
        }
        _activeArtifact.value = null
        _workspaceSheetOpen.value = false
        _visualTarget.value = null
    }

    fun switchBuilderMode(mode: BuilderMode) {
        _builderModeDraft.value = mode
        val current = activeConversation.value ?: return
        val updatedWs = if (mode == BuilderMode.EMERGENT && current.workspace == null) {
            WorkspaceEngine.createEmptyWorkspace()
        } else {
            current.workspace
        }
        viewModelScope.launch {
            repository.saveConversation(
                current.copy(
                    builderMode = mode,
                    workspace = updatedWs,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    fun selectModel(modelId: String) {
        val clean = modelId.trim().ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        viewModelScope.launch {
            settingsStore.saveActiveModelId(clean)
            activeConversation.value?.let { conv ->
                repository.saveConversation(conv.copy(model = clean, updatedAt = System.currentTimeMillis()))
            }
            val currentCfg = settings.value
            val validLevel = ModelCatalog.resolveValidThinkingLevel(clean, currentCfg.thinkingLevel)
            if (validLevel != currentCfg.thinkingLevel) {
                settingsStore.saveSettings(currentCfg.copy(thinkingLevel = validLevel))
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
            settingsStore.saveSettings(next)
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
        terminalEntriesByConv.remove(id)
        terminalCwdByConv.remove(id)
        commandHistoryByConv.remove(id)
        vmTelemetryByConv.remove(id)
        vmTelemetryHistoryByConv.remove(id)
        vmTelemetryErrorByConv.remove(id)
        viewModelScope.launch {
            repository.deleteConversation(id)
            if (activeConversationId.value == id) {
                settingsStore.saveActiveConversationId(null)
            }
        }
    }

    fun clearAllConversations() {
        terminalEntriesByConv.clear()
        terminalCwdByConv.clear()
        commandHistoryByConv.clear()
        vmTelemetryByConv.clear()
        vmTelemetryHistoryByConv.clear()
        vmTelemetryErrorByConv.clear()
        syncActiveConversationShellState(null)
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
        _previousDraftBeforeEnhance.value?.let { prev ->
            _composerDraft.value = prev
            _previousDraftBeforeEnhance.value = null
        }
    }

    fun toggleSpeechRecording() = toggleSpeechRecordingImpl()
    fun cancelRecording() = cancelRecordingImpl()

    fun toggleSpeakMessage(messageId: String, markdown: String) {
        ttsController.speakMessage(messageId, markdown)
    }

    fun removeAttachment(id: String) {
        _composerAttachments.value = _composerAttachments.value.filterNot { it.id == id }
    }

    fun addAttachmentsFromUris(uris: List<Uri>) = addAttachmentsFromUrisImpl(uris)
    fun handleIncomingShareIntent(intent: Intent?) = handleIncomingShareIntentImpl(intent)

    // Core Chat Streaming & Emergent Loop
    fun sendMessage(overrideText: String? = null) = sendMessageImpl(overrideText)
    fun submitEmergentClarification(messageId: String, summaryText: String) =
        submitEmergentClarificationImpl(messageId, summaryText)
    fun continueFromMessage(messageId: String) = continueFromMessageImpl(messageId)
    fun editAndResendMessage(messageId: String, editedText: String) =
        editAndResendMessageImpl(messageId, editedText)
    fun regenerateFromAssistant(assistantMsgId: String) = regenerateFromAssistantImpl(assistantMsgId)
    fun fixErrorWithAi(errorMsg: String, contextTitle: String) = fixErrorWithAiImpl(errorMsg, contextTitle)

    fun stopStreaming() {
        streamGeneration.incrementAndGet()
        val cur = _streamState.value
        if (cur.isStreaming) {
            _streamState.value = cur.copy(isStreaming = false, statusText = "Dihentikan")
        }
        activeStopImmediateHook?.invoke()
        geminiEngine.cancelActiveRequests()
        daytonaClient.cancelActiveRequests()
        gitHubClient.cancelActiveRequests()
        streamJob?.cancel()
        AgentForegroundService.stop(getApplication())
    }

    // Artifacts & Emergent Workspace IDE Actions
    fun openArtifact(artifact: ArtifactItem) {
        _activeArtifact.value = artifact
    }

    fun closeArtifact() {
        _activeArtifact.value = null
    }

    fun openLatestArtifact() = openLatestArtifactImpl()
    fun updateArtifactContent(artifact: ArtifactItem, newContent: String) =
        updateArtifactContentImpl(artifact, newContent)
    fun iterateArtifactWithAi(artifact: ArtifactItem, instruction: String) =
        iterateArtifactWithAiImpl(artifact, instruction)
    fun sendArtifactToWorkspace(artifact: ArtifactItem) = sendArtifactToWorkspaceImpl(artifact)

    fun setWorkspaceSheetOpen(open: Boolean) {
        _workspaceSheetOpen.value = open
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
    fun saveImageAttachmentToWorkspaceAssets(attachment: Attachment) =
        saveImageAttachmentToWorkspaceAssetsImpl(attachment)

    // Daytona Cloud VM Terminal & Live Preview
    fun clearTerminal() = clearTerminalImpl()
    fun runDaytonaCommand(command: String) = runDaytonaCommandImpl(command)
    fun syncFilesToDaytona() = syncFilesToDaytonaImpl()
    fun pullFilesFromDaytona() = pullFilesFromDaytonaImpl()
    fun fetchDaytonaDevLogs() = fetchDaytonaDevLogsImpl()
    fun deployDaytonaPreview(port: Int = 5173, preferBundle: Boolean = true) = deployDaytonaPreviewImpl(port, preferBundle)
    fun stopDaytonaSandbox() = stopDaytonaSandboxImpl()
    fun attachDaytonaSandbox(sandboxId: String, port: Int = 5173) = attachDaytonaSandboxImpl(sandboxId, port)
    suspend fun deleteDaytonaSandbox(sandboxId: String): Boolean = deleteDaytonaSandboxImpl(sandboxId)
    suspend fun listDaytonaSandboxes(): List<DaytonaSandboxSummary> = listDaytonaSandboxesImpl()
    fun inspectDaytonaVm(silent: Boolean = false) = inspectDaytonaVmImpl(silent)
    suspend fun startDaytonaSandboxById(sandboxId: String): Boolean = startDaytonaSandboxByIdImpl(sandboxId)
    suspend fun readDaytonaEnv(): Result<String> = readDaytonaEnvImpl()
    suspend fun saveDaytonaEnv(content: String): Result<Unit> = saveDaytonaEnvImpl(content)

    // GitHub Connector & Smart Diff Push
    suspend fun listUserGitHubRepos(): Result<List<GitHubRepoSummary>> =
        gitHubClient.listRepos(settings.value.githubToken)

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
