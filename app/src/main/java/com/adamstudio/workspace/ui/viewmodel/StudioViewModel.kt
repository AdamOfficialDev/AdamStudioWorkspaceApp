package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.SoundChimePlayer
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
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GitHubProjectFile
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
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
import com.adamstudio.workspace.domain.UniversalChatImporter
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.service.WorkspaceSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val db = StudioDatabase.getInstance(application)
    private val repository = StudioRepository(db.conversationDao(), application.filesDir)
    private val settingsStore = SettingsStore(application)
    val keyPoolManager = KeyPoolCooldownManager(settingsStore)
    val gitHubClient = GitHubClient()
    val daytonaClient = DaytonaClient()
    val geminiEngine = GeminiEngine(keyPoolManager, gitHubClient, daytonaClient)
    val isVaultEncryptionReady: Boolean
        get() = settingsStore.isEncryptionReady

    private val wavRecorder = WavAudioRecorder()
    private val speechHelper = AndroidSpeechHelper(application)
    private val ttsController = StudioTtsController(application)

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

    private val _streamState = MutableStateFlow(ActiveStreamState())
    val streamState: StateFlow<ActiveStreamState> = _streamState.asStateFlow()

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

    private val _activeDialog = MutableStateFlow<StudioDialog?>(null)
    val activeDialog: StateFlow<StudioDialog?> = _activeDialog.asStateFlow()

    private val _activeArtifact = MutableStateFlow<ArtifactItem?>(null)
    val activeArtifact: StateFlow<ArtifactItem?> = _activeArtifact.asStateFlow()

    private val _workspaceSheetOpen = MutableStateFlow(false)
    val workspaceSheetOpen: StateFlow<Boolean> = _workspaceSheetOpen.asStateFlow()

    private val _isRecordingAudio = MutableStateFlow(false)
    val isRecordingAudio: StateFlow<Boolean> = _isRecordingAudio.asStateFlow()

    private val _recordingSeconds = MutableStateFlow(0)
    val recordingSeconds: StateFlow<Int> = _recordingSeconds.asStateFlow()

    private val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    private val _transcribeStatus = MutableStateFlow("")
    val transcribeStatus: StateFlow<String> = _transcribeStatus.asStateFlow()

    private val _playingTtsMessageId = MutableStateFlow<String?>(null)
    val playingTtsMessageId: StateFlow<String?> = _playingTtsMessageId.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _terminalEntries = MutableStateFlow(
        listOf(
            TerminalEntry(
                id = "welcome",
                kind = "system",
                output = "Daytona Cloud Terminal siap. Ketik 'help' untuk daftar perintah lokal, gunakan ↑/↓ untuk riwayat, atau tekan Deploy untuk menjalankan preview.",
                cwd = "~/adam-app",
            )
        )
    )
    val terminalEntries: StateFlow<List<TerminalEntry>> = _terminalEntries.asStateFlow()

    private val _terminalCwd = MutableStateFlow("~/adam-app")
    val terminalCwd: StateFlow<String> = _terminalCwd.asStateFlow()

    private val _commandHistory = MutableStateFlow<List<String>>(emptyList())
    val commandHistory: StateFlow<List<String>> = _commandHistory.asStateFlow()

    private val _vmTelemetry = MutableStateFlow<DaytonaVmTelemetry?>(null)
    val vmTelemetry: StateFlow<DaytonaVmTelemetry?> = _vmTelemetry.asStateFlow()

    private val _vmTelemetryHistory = MutableStateFlow<List<DaytonaVmTelemetry>>(emptyList())
    val vmTelemetryHistory: StateFlow<List<DaytonaVmTelemetry>> = _vmTelemetryHistory.asStateFlow()

    private val _vmTelemetryLoading = MutableStateFlow(false)
    val vmTelemetryLoading: StateFlow<Boolean> = _vmTelemetryLoading.asStateFlow()

    private val _vmTelemetryError = MutableStateFlow<String?>(null)
    val vmTelemetryError: StateFlow<String?> = _vmTelemetryError.asStateFlow()

    private val _daytonaBusy = MutableStateFlow(false)
    val daytonaBusy: StateFlow<Boolean> = _daytonaBusy.asStateFlow()

    private val _daytonaCommandLabel = MutableStateFlow("")
    val daytonaCommandLabel: StateFlow<String> = _daytonaCommandLabel.asStateFlow()

    private val _contextCompacting = MutableStateFlow(false)
    val contextCompacting: StateFlow<Boolean> = _contextCompacting.asStateFlow()

    private val _contextCompactProgress = MutableStateFlow("")
    val contextCompactProgress: StateFlow<String> = _contextCompactProgress.asStateFlow()

    private val _jumpToMessageId = MutableStateFlow<String?>(null)
    val jumpToMessageId: StateFlow<String?> = _jumpToMessageId.asStateFlow()

    private val _highlightedMessageId = MutableStateFlow<String?>(null)
    val highlightedMessageId: StateFlow<String?> = _highlightedMessageId.asStateFlow()

    private var streamJob: Job? = null
    private var recordingTimerJob: Job? = null
    private var usingAndroidRecognizer = false
    @Volatile
    private var activeCheckpointFlusher: (suspend () -> Unit)? = null
    private val persistenceFallbackScope = CoroutineScope(Dispatchers.IO + NonCancellable)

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
        viewModelScope.launch {
            repository.deleteConversation(id)
            if (activeConversationId.value == id) {
                settingsStore.saveActiveConversationId(null)
            }
        }
    }

    fun clearAllConversations() {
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

    // =========================================================================
    // Prompt Enhancement & Voice / TTS
    // =========================================================================

    fun enhanceDraftPrompt() {
        if (_isEnhancingPrompt.value) return
        val raw = _composerDraft.value.trim()
        if (raw.length < 3) {
            showToast("Tulis minimal beberapa kata sebelum Enhance")
            return
        }
        _previousDraftBeforeEnhance.value = _composerDraft.value
        _isEnhancingPrompt.value = true
        viewModelScope.launch {
            val res = geminiEngine.enhancePrompt(
                draft = raw,
                rawApiKeys = settings.value.apiKey,
                model = activeConversation.value?.model ?: activeModelId.value,
                demoMode = settings.value.demoMode,
            )
            _isEnhancingPrompt.value = false
            res.onSuccess { enhanced ->
                _composerDraft.value = enhanced
                showToast("Prompt disempurnakan oleh AI")
            }.onFailure { err ->
                showToast(err.message ?: "Gagal menyempurnakan prompt")
            }
        }
    }

    fun undoEnhancedPrompt() {
        _previousDraftBeforeEnhance.value?.let { prev ->
            _composerDraft.value = prev
            _previousDraftBeforeEnhance.value = null
        }
    }

    fun toggleSpeechRecording() {
        if (_isRecordingAudio.value) {
            stopAndProcessRecording()
            return
        }
        if (_isTranscribing.value) return
        val useAi = settings.value.sttMode == SttMode.AI && settings.value.apiKey.isNotBlank()
        if (useAi) {
            val ok = wavRecorder.start()
            if (!ok) {
                showToast("Gagal mengakses mikrofon perangkat")
                return
            }
            usingAndroidRecognizer = false
            _isRecordingAudio.value = true
            startRecordingTimer()
        } else {
            if (!speechHelper.isAvailable()) {
                showToast("SpeechRecognizer tidak tersedia. Gunakan mode Gemini AI Audio di Settings.")
                return
            }
            usingAndroidRecognizer = true
            _isRecordingAudio.value = true
            startRecordingTimer()
            speechHelper.startListening(
                onResult = { text ->
                    _isRecordingAudio.value = false
                    recordingTimerJob?.cancel()
                    _composerDraft.value = if (_composerDraft.value.isBlank()) text else "${_composerDraft.value.trimEnd()} $text"
                },
                onError = { err ->
                    _isRecordingAudio.value = false
                    recordingTimerJob?.cancel()
                    showToast(err)
                },
            )
        }
    }

    fun cancelRecording() {
        recordingTimerJob?.cancel()
        _isRecordingAudio.value = false
        _recordingSeconds.value = 0
        if (usingAndroidRecognizer) {
            speechHelper.stop()
        } else {
            wavRecorder.cancel()
        }
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        _recordingSeconds.value = 0
        recordingTimerJob = viewModelScope.launch {
            while (_isRecordingAudio.value) {
                delay(1000)
                _recordingSeconds.value += 1
            }
        }
    }

    private fun stopAndProcessRecording() {
        recordingTimerJob?.cancel()
        _isRecordingAudio.value = false
        if (usingAndroidRecognizer) {
            speechHelper.stop()
            return
        }
        val wavBytes = wavRecorder.stopAndEncodeWav()
        if (wavBytes.size < 1200) {
            showToast("Rekaman suara terlalu singkat")
            return
        }
        _isTranscribing.value = true
        _transcribeStatus.value = "Mentranskrip WAV via Gemini AI…"
        viewModelScope.launch {
            val res = geminiEngine.transcribeWavAudio(
                wavBytes = wavBytes,
                rawApiKeys = settings.value.apiKey,
                model = activeModelId.value,
            )
            _isTranscribing.value = false
            _transcribeStatus.value = ""
            res.onSuccess { text ->
                _composerDraft.value = if (_composerDraft.value.isBlank()) text else "${_composerDraft.value.trimEnd()} $text"
            }.onFailure { err ->
                showToast(err.message ?: "Transkripsi AI Audio gagal")
            }
        }
    }

    fun toggleSpeakMessage(messageId: String, markdown: String) {
        ttsController.speakMessage(messageId, markdown)
    }

    // =========================================================================
    // Attachments Ingestion (Photo Picker & SAF)
    // =========================================================================

    fun removeAttachment(id: String) {
        _composerAttachments.value = _composerAttachments.value.filterNot { it.id == id }
    }

    fun addAttachmentsFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                uris.take(6).mapNotNull { readAttachmentFromUri(it) }
            }
            if (loaded.isEmpty()) {
                showToast("File tidak dapat dibaca atau melewati batas ukuran aman")
                return@launch
            }
            _composerAttachments.value = (_composerAttachments.value + loaded).take(8)
            val webpCount = loaded.count { it.mimeType.equals("image/webp", ignoreCase = true) }
            val toastText = when {
                webpCount == loaded.size -> "$webpCount gambar dikonversi otomatis ke WebP"
                webpCount > 0 -> "${loaded.size} lampiran ditambahkan ($webpCount dioptimalkan ke WebP)"
                else -> "${loaded.size} lampiran ditambahkan"
            }
            showToast(toastText)
            if (!settings.value.demoMode && settings.value.apiKey.isNotBlank()) {
                loaded.forEach { att ->
                    launch {
                        val exact = geminiEngine.countAttachmentTokensExact(
                            model = activeConversation.value?.model ?: activeModelId.value,
                            attachment = att,
                            rawApiKeys = settings.value.apiKey,
                        )
                        if (exact != null) {
                            _composerAttachments.value = _composerAttachments.value.map { cur ->
                                if (cur.id == att.id) cur.copy(tokenCount = exact, tokenExact = true) else cur
                            }
                        }
                    }
                }
            }
        }
    }

    fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val combinedText = listOf(subject, sharedText)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n\n")

        val uris = linkedSetOf<Uri>()
        if (action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uri ->
                if (uri.scheme in setOf("content", "android.resource")) {
                    uris.add(uri)
                }
            }
        } else {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                .orEmpty()
                .forEach { uri ->
                    if (uri.scheme in setOf("content", "android.resource")) {
                        uris.add(uri)
                    }
                }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                val clipUri = clip.getItemAt(i).uri
                if (clipUri != null && clipUri.scheme in setOf("content", "android.resource")) {
                    uris.add(clipUri)
                }
            }
        }

        if (combinedText.isNotBlank()) {
            val prev = _composerDraft.value.trimEnd()
            _composerDraft.value = if (prev.isNotEmpty()) "$prev\n\n$combinedText" else combinedText
        }
        if (uris.isNotEmpty()) {
            addAttachmentsFromUris(uris.toList())
        } else if (combinedText.isNotBlank()) {
            showToast("Konten dibagikan dimasukkan ke Composer")
        }
        intent.action = Intent.ACTION_MAIN
    }

    private fun readAttachmentFromUri(uri: Uri): Attachment? {
        val cr = getApplication<Application>().contentResolver
        var fileName = "attachment"
        var size = 0L
        runCatching {
            cr.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val rawBytes = runCatching {
            cr.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        if (size == 0L) size = rawBytes.size.toLong()

        val textExts = setOf("txt", "md", "ts", "tsx", "js", "jsx", "json", "py", "css", "html", "sql", "yaml", "yml", "sh", "csv", "xml", "kt", "java")
        return when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif") -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                var sampleSize = 1
                val longestBounds = max(bounds.outWidth, bounds.outHeight)
                if (longestBounds > 1600) {
                    while ((longestBounds / (sampleSize * 2)) >= 1200) {
                        sampleSize *= 2
                    }
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                val (finalBytes, finalMime, finalName, w, h) = if (decoded != null) {
                    val maxDim = max(decoded.width, decoded.height)
                    val bmp = if (maxDim > 1600) {
                        val scale = 1600f / maxDim
                        Bitmap.createScaledBitmap(
                            decoded,
                            max(1, (decoded.width * scale).toInt()),
                            max(1, (decoded.height * scale).toInt()),
                            true,
                        )
                    } else {
                        decoded
                    }
                    val webpFormat = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    var encodedWebp = ByteArray(0)
                    for (quality in intArrayOf(82, 68, 54)) {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(webpFormat, quality, baos)
                        encodedWebp = baos.toByteArray()
                        if (encodedWebp.size <= 900_000) break
                    }
                    val outWidth = bmp.width
                    val outHeight = bmp.height
                    if (bmp !== decoded) bmp.recycle()
                    decoded.recycle()

                    val baseName = fileName.substringBeforeLast('.').ifBlank { "image" }
                    if (encodedWebp.isNotEmpty() && (encodedWebp.size <= rawBytes.size || !mime.equals("image/webp", ignoreCase = true))) {
                        FiveTuple(encodedWebp, "image/webp", "$baseName.webp", outWidth, outHeight)
                    } else {
                        FiveTuple(rawBytes, if (mime.startsWith("image/")) mime else "image/webp", fileName, outWidth, outHeight)
                    }
                } else {
                    FiveTuple(rawBytes, mime, fileName, 0, 0)
                }
                if (finalBytes.size > 3_500_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "image",
                    name = finalName,
                    mimeType = finalMime,
                    size = finalBytes.size.toLong(),
                    data = Base64.encodeToString(finalBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("image", finalBytes.size.toLong(), width = w, height = h),
                )
            }
            mime.startsWith("video/") || ext in setOf("mp4", "webm", "mov") -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "video",
                    name = fileName,
                    mimeType = if (mime.startsWith("video/")) mime else "video/mp4",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("video", rawBytes.size.toLong()),
                )
            }
            mime.startsWith("audio/") || ext in setOf("mp3", "wav", "ogg", "m4a") -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "audio",
                    name = fileName,
                    mimeType = if (mime.startsWith("audio/")) mime else "audio/mpeg",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("audio", rawBytes.size.toLong()),
                )
            }
            mime == "application/pdf" || ext == "pdf" -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "pdf",
                    name = fileName,
                    mimeType = "application/pdf",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("pdf", rawBytes.size.toLong()),
                )
            }
            mime.startsWith("text/") || ext in textExts -> {
                val txt = String(rawBytes, StandardCharsets.UTF_8).take(120_000)
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "text",
                    name = fileName,
                    mimeType = if (mime.startsWith("text/")) mime else "text/plain",
                    size = txt.length.toLong(),
                    textContent = txt,
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("text", txt.length.toLong(), textContent = txt),
                )
            }
            else -> null
        }
    }

    private data class FiveTuple<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E,
    )

    // =========================================================================
    // Core Chat Streaming & Emergent Loop
    // =========================================================================

    private fun isContinuationPromptText(raw: String): Boolean {
        val cleaned = raw.trim().lowercase().trimEnd('.', '!', '?', ',')
        if (cleaned.isEmpty()) return false
        return cleaned in setOf(
            "continue", "please continue", "continue please", "go on", "keep going", "resume",
            "lanjut", "lanjutkan", "lanjutin", "teruskan", "silakan lanjut", "tolong lanjutkan",
            "gas lanjut", "lanjutkan saja", "lanjut dari terakhir", "continue building",
        ) || Regex("^(continue|lanjut|lanjutkan|resume)(\\s+(tahap|step|task|bagian|fase)\\s*\\d+.*)?$").matches(cleaned)
    }

    fun sendMessage(overrideText: String? = null) {
        if (_streamState.value.isStreaming) return
        val text = (overrideText ?: _composerDraft.value).trim()
        val atts = if (overrideText == null) _composerAttachments.value else emptyList()
        val vTarget = if (overrideText == null) _visualTarget.value else null
        if (text.isBlank() && atts.isEmpty()) return

        if (overrideText == null) {
            _composerDraft.value = ""
            _previousDraftBeforeEnhance.value = null
            _composerAttachments.value = emptyList()
            _visualTarget.value = null
        }

        val existingConv = activeConversation.value
        if (existingConv != null && atts.isEmpty() && vTarget == null && isContinuationPromptText(text)) {
            val lastAssistant = existingConv.messages.lastOrNull { it.role == "assistant" }
            val activePlan = lastAssistant?.plan ?: existingConv.workspace?.plan
            val hasIncompletePlan = activePlan != null && activePlan.tasks.any { it.status != "completed" }
            val wasInterrupted = lastAssistant != null && (lastAssistant.stopped || !lastAssistant.error.isNullOrBlank())
            if (lastAssistant != null && (wasInterrupted || hasIncompletePlan)) {
                val syncedTarget = if (lastAssistant.plan == null && activePlan != null) {
                    lastAssistant.copy(plan = activePlan)
                } else {
                    lastAssistant
                }
                val syncedConv = if (syncedTarget !== lastAssistant) {
                    existingConv.copy(
                        messages = existingConv.messages.map { if (it.id == syncedTarget.id) syncedTarget else it },
                    )
                } else {
                    existingConv
                }
                startAssistantGeneration(syncedConv, continueFromMsg = syncedTarget)
                return
            }
        }

        val currentCfg = settings.value
        val now = System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = StudioFormatUtils.generateId(),
            role = "user",
            content = text.ifBlank { "[Lampiran]" },
            attachments = atts.ifEmpty { null },
            visualTarget = vTarget,
            createdAt = now,
        )

        val targetConv = existingConv ?: Conversation(
            id = StudioFormatUtils.generateId(),
            title = text.take(44).ifBlank { "Percakapan Baru" },
            model = activeModelId.value,
            personaId = currentCfg.activePersonaId,
            builderMode = _builderModeDraft.value,
            workspace = if (_builderModeDraft.value == BuilderMode.EMERGENT) WorkspaceEngine.createEmptyWorkspace() else null,
            createdAt = now,
            updatedAt = now,
        )

        val withUser = targetConv.copy(
            messages = targetConv.messages + userMsg,
            updatedAt = now,
        )
        startAssistantGeneration(withUser, continueFromMsg = null)
    }

    fun submitEmergentClarification(messageId: String, summaryText: String) {
        val conv = activeConversation.value ?: return
        val updatedMsgs = conv.messages.map { msg ->
            if (msg.id == messageId && msg.clarification != null) {
                msg.copy(
                    clarification = msg.clarification.copy(
                        submitted = true,
                        submittedSummary = summaryText,
                    )
                )
            } else {
                msg
            }
        }
        viewModelScope.launch {
            repository.saveConversation(conv.copy(messages = updatedMsgs))
            sendMessage(overrideText = summaryText)
        }
    }

    fun continueFromMessage(messageId: String) {
        if (_streamState.value.isStreaming) return
        val conv = activeConversation.value ?: return
        val target = conv.messages.find { it.id == messageId && it.role == "assistant" } ?: return
        startAssistantGeneration(conv, continueFromMsg = target)
    }

    fun editAndResendMessage(messageId: String, editedText: String) {
        if (_streamState.value.isStreaming) return
        val conv = activeConversation.value ?: return
        val idx = conv.messages.indexOfFirst { it.id == messageId }
        if (idx < 0) return
        val oldMsg = conv.messages[idx]
        val nextMsgs = conv.messages.take(idx) + oldMsg.copy(content = editedText.trim(), createdAt = System.currentTimeMillis())
        startAssistantGeneration(conv.copy(messages = nextMsgs, updatedAt = System.currentTimeMillis()), continueFromMsg = null)
    }

    fun regenerateFromAssistant(assistantMsgId: String) {
        if (_streamState.value.isStreaming) return
        val conv = activeConversation.value ?: return
        val idx = conv.messages.indexOfFirst { it.id == assistantMsgId }
        if (idx <= 0) return
        val trimmed = conv.messages.take(idx)
        startAssistantGeneration(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()), continueFromMsg = null)
    }

    fun fixErrorWithAi(errorMsg: String, contextTitle: String) {
        _activeArtifact.value = null
        val prompt = "Terjadi runtime/build error pada `$contextTitle`:\n```\n${errorMsg.take(2500)}\n```\nTolong analisis penyebabnya dan berikan perbaikan lengkap."
        sendMessage(overrideText = prompt)
    }

    fun stopStreaming() {
        streamJob?.cancel()
    }

    private fun startAssistantGeneration(baseConv: Conversation, continueFromMsg: ChatMessage?) {
        streamJob?.cancel()
        val currentCfg = settings.value
        val assistantMsgId = continueFromMsg?.id ?: StudioFormatUtils.generateId()
        val placeholderAssistant = continueFromMsg?.copy(isStreaming = true, stopped = false, error = null)
            ?: ChatMessage(
                id = assistantMsgId,
                role = "assistant",
                content = "",
                model = baseConv.model,
                isStreaming = true,
                createdAt = System.currentTimeMillis(),
            )

        val savedMessages = if (continueFromMsg != null) {
            baseConv.messages.map { if (it.id == assistantMsgId) placeholderAssistant else it }
        } else {
            baseConv.messages + placeholderAssistant
        }
        val initialConv = baseConv.copy(messages = savedMessages, updatedAt = System.currentTimeMillis())

        streamJob = viewModelScope.launch {
            settingsStore.saveActiveConversationId(initialConv.id)
            repository.saveConversation(initialConv)

            // Auto Smart-Rolling Compaction if needed
            var workingConv = initialConv
            val resolvedCtx = ContextManagerEngine.resolveEffectiveContextConfig(currentCfg, workingConv)
            val assistantIndex = workingConv.messages.indexOfFirst { it.id == assistantMsgId }
            val historyMsgs = if (assistantIndex >= 0) {
                workingConv.messages.take(assistantIndex)
            } else {
                workingConv.messages.dropLast(1)
            }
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
                        onProgress = { p ->
                            _streamState.value = _streamState.value.copy(
                                conversationId = workingConv.id,
                                messageId = assistantMsgId,
                                isStreaming = true,
                                statusText = p,
                            )
                        },
                    ).onSuccess { mergedSummary ->
                        val nextCompacted = CompactedContextState(
                            mode = "ai-summary",
                            summaryPrefix = mergedSummary,
                            keepRecentCount = resolvedCtx.recentMessages,
                            archivedCount = windowStart,
                            estimatedTokens = StudioFormatUtils.estimateTokens(mergedSummary),
                        )
                        workingConv = workingConv.copy(compactedContext = nextCompacted)
                        repository.saveConversation(workingConv)
                    }
                }
            }

            val startMs = System.currentTimeMillis()
            var firstTokenAt: Long? = null
            val streamLock = Any()
            val checkpointMutex = Mutex()
            val contentBuf = StringBuilder(continueFromMsg?.content.orEmpty())
            val thoughtBuf = StringBuilder(continueFromMsg?.thought.orEmpty())
            var toolEvents = continueFromMsg?.toolEvents.orEmpty()
            var generatedAttachments = continueFromMsg?.attachments.orEmpty()
            var clarification: EmergentClarification? = continueFromMsg?.clarification
            var plan: EmergentPlan? = continueFromMsg?.plan
                ?: workingConv.workspace?.plan?.takeIf { continueFromMsg != null }
            var grounding: GroundingMetadataInfo? = continueFromMsg?.grounding
            var usage: TokenUsage? = continueFromMsg?.usage
            var latestWs: VirtualWorkspace? = workingConv.workspace
            var latestStatusText = ""
            var usedModel = workingConv.model
            var finishedWithError: String? = null
            var incompleteReason: String? = null
            var lastEmitAtMs = 0L
            var pendingEmitJob: Job? = null
            var lastCheckpointAtMs = System.currentTimeMillis()
            var pendingCheckpointJob: Job? = null
            var stateVersion = 1L
            var savedVersion = 0L

            _streamState.value = ActiveStreamState(
                conversationId = workingConv.id,
                messageId = assistantMsgId,
                isStreaming = true,
                content = contentBuf.toString(),
                thought = thoughtBuf.toString(),
                toolEvents = toolEvents,
                attachments = generatedAttachments,
                clarification = clarification,
                plan = plan,
                grounding = grounding,
                usage = usage,
                workspace = latestWs,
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
                val outTokens = (finalContent.length + (finalThought?.length ?: 0) + 3) / 4
                val snapshotMsg = ChatMessage(
                    id = assistantMsgId,
                    role = "assistant",
                    content = finalContent,
                    thought = finalThought,
                    statusText = latestStatusText.ifBlank { null },
                    toolEvents = toolEvents.ifEmpty { null },
                    attachments = generatedAttachments.ifEmpty { null },
                    clarification = clarification,
                    plan = plan,
                    grounding = grounding,
                    createdAt = placeholderAssistant.createdAt,
                    model = usedModel,
                    usage = usage,
                    metrics = com.adamstudio.workspace.data.model.StreamMetrics(
                        ttftMs = firstTokenAt?.let { it - startMs },
                        durationMs = elapsed,
                        tokensPerSec = (outTokens * 1000.0) / elapsed,
                    ),
                    isStreaming = isStreamingFlag,
                    stopped = stoppedFlag,
                    error = errorMsg,
                    isDemo = currentCfg.demoMode,
                )
                val liveMeta = conversations.value.find { it.id == workingConv.id }
                return workingConv.copy(
                    title = liveMeta?.title ?: workingConv.title,
                    pinned = liveMeta?.pinned ?: workingConv.pinned,
                    githubProject = liveMeta?.githubProject ?: workingConv.githubProject,
                    workspace = latestWs,
                    messages = workingConv.messages.map { if (it.id == assistantMsgId) snapshotMsg else it },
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
                        val (ver, convToSave) = synchronized(streamLock) {
                            if (!force && stateVersion == savedVersion) {
                                return@withLock
                            }
                            lastCheckpointAtMs = System.currentTimeMillis()
                            stateVersion to buildConvSnapshotLocked(isStreamingFlag, stoppedFlag, errorMsg)
                        }
                        repository.saveConversation(convToSave)
                        synchronized(streamLock) {
                            if (ver > savedVersion) savedVersion = ver
                        }
                    }
                }
            }

            fun scheduleCheckpointSave(urgent: Boolean) {
                val minCheckpointIntervalMs = 750L
                synchronized(streamLock) {
                    if (urgent) {
                        pendingCheckpointJob?.cancel()
                        pendingCheckpointJob = null
                        persistenceFallbackScope.launch {
                            runCatching { persistCheckpointNow(isStreamingFlag = true, force = true) }
                        }
                    } else if (pendingCheckpointJob == null) {
                        val nowMs = System.currentTimeMillis()
                        val waitMs = (minCheckpointIntervalMs - (nowMs - lastCheckpointAtMs)).coerceIn(80L, minCheckpointIntervalMs)
                        pendingCheckpointJob = viewModelScope.launch(Dispatchers.IO) {
                            delay(waitMs)
                            synchronized(streamLock) { pendingCheckpointJob = null }
                            runCatching { persistCheckpointNow(isStreamingFlag = true) }
                        }
                    }
                }
            }

            activeCheckpointFlusher = {
                persistCheckpointNow(isStreamingFlag = true, force = true)
            }

            fun pushSnapshotLocked() {
                val nowMs = System.currentTimeMillis()
                val elapsed = max(1L, nowMs - startMs)
                val approxOutTokens = (contentBuf.length + thoughtBuf.length + 3) / 4
                val tps = (approxOutTokens * 1000.0) / elapsed
                lastEmitAtMs = nowMs
                _streamState.value = ActiveStreamState(
                    conversationId = workingConv.id,
                    messageId = assistantMsgId,
                    isStreaming = true,
                    content = contentBuf.toString(),
                    thought = thoughtBuf.toString(),
                    statusText = latestStatusText,
                    toolEvents = toolEvents,
                    attachments = generatedAttachments,
                    clarification = clarification,
                    plan = plan,
                    grounding = grounding,
                    usage = usage,
                    metrics = com.adamstudio.workspace.data.model.StreamMetrics(
                        ttftMs = firstTokenAt?.let { it - startMs },
                        durationMs = elapsed,
                        tokensPerSec = tps,
                    ),
                    workspace = latestWs,
                )
            }

            fun requestSnapshotEmit(immediate: Boolean = false, status: String? = null) {
                val minIntervalMs = 55L
                synchronized(streamLock) {
                    if (status != null) {
                        latestStatusText = status
                    }
                    val nowMs = System.currentTimeMillis()
                    if (immediate || (nowMs - lastEmitAtMs >= minIntervalMs)) {
                        pendingEmitJob?.cancel()
                        pendingEmitJob = null
                        pushSnapshotLocked()
                    } else if (pendingEmitJob == null) {
                        val waitMs = (minIntervalMs - (nowMs - lastEmitAtMs)).coerceAtLeast(16L)
                        pendingEmitJob = viewModelScope.launch(Dispatchers.Default) {
                            delay(waitMs)
                            synchronized(streamLock) {
                                pendingEmitJob = null
                                pushSnapshotLocked()
                            }
                        }
                    }
                }
            }

            fun buildContinueContextLocked(currentAttempt: Int): String? {
                val hasPrevProgress = currentAttempt > 1 || continueFromMsg != null
                if (!hasPrevProgress) return null
                val rawContent = contentBuf.toString()
                val activePlan = plan ?: latestWs?.plan
                if (toolEvents.isEmpty() && rawContent.isBlank() && activePlan == null) return null

                return buildString {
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
            var lastNotifUpdateAt = 0L
            fun updateAgentNotification(detail: String, forceNotif: Boolean = false) {
                val nowMs = System.currentTimeMillis()
                if (!forceNotif && nowMs - lastNotifUpdateAt < 1800L) return
                lastNotifUpdateAt = nowMs
                val modeTitle = if (workingConv.builderMode == BuilderMode.EMERGENT) {
                    "Emergent Agent • ${workingConv.title.take(28)}"
                } else {
                    "Adam Studio AI • ${workingConv.title.take(28)}"
                }
                AgentForegroundService.startOrUpdate(getApplication(), modeTitle, detail)
            }

            updateAgentNotification("Menghubungkan ke ${ModelCatalog.getModelInfo(workingConv.model).name}…", forceNotif = true)

            try {
                while (attempt < maxAttemptRetries) {
                    attempt += 1
                    finishedWithError = null
                    incompleteReason = null
                    var retryRequested = false
                    val continueTextSnapshot = synchronized(streamLock) {
                        buildContinueContextLocked(attempt)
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
                        callbacks = object : GeminiStreamCallbacks {
                            override fun onDelta(text: String) {
                                val chars = synchronized(streamLock) {
                                    if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                    contentBuf.append(text)
                                    stateVersion += 1
                                    contentBuf.length
                                }
                                requestSnapshotEmit(immediate = false)
                                scheduleCheckpointSave(urgent = false)
                                updateAgentNotification("Mengalirkan respons ($chars kar.) • Tersimpan lokal")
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
                            }

                            override fun onToolEvent(event: ToolTraceItem) {
                                synchronized(streamLock) {
                                    val existingIdx = toolEvents.indexOfFirst { it.id == event.id }
                                    toolEvents = if (existingIdx >= 0) {
                                        toolEvents.toMutableList().apply { set(existingIdx, event) }
                                    } else {
                                        toolEvents + event
                                    }
                                    stateVersion += 1
                                }
                                requestSnapshotEmit(immediate = true)
                                scheduleCheckpointSave(urgent = true)
                                val toolLabel = if (event.status == "running") "Menjalankan ${event.name}" else "Selesai ${event.name}"
                                updateAgentNotification("$toolLabel (${event.argsSummary.take(40)})", forceNotif = true)
                            }

                            override fun onClarification(c: EmergentClarification) {
                                synchronized(streamLock) {
                                    clarification = c
                                    stateVersion += 1
                                }
                                requestSnapshotEmit(immediate = true)
                                scheduleCheckpointSave(urgent = true)
                            }

                            override fun onPlan(p: EmergentPlan) {
                                synchronized(streamLock) {
                                    plan = p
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

                            override fun onGrounding(g: GroundingMetadataInfo) {
                                synchronized(streamLock) {
                                    grounding = g
                                    stateVersion += 1
                                }
                                requestSnapshotEmit(immediate = true)
                                scheduleCheckpointSave(urgent = true)
                            }

                            override fun onUsage(u: TokenUsage) {
                                synchronized(streamLock) {
                                    usage = u
                                    stateVersion += 1
                                }
                                requestSnapshotEmit(immediate = false)
                                scheduleCheckpointSave(urgent = false)
                            }

                            override fun onGeneratedImage(mimeType: String, base64Data: String) {
                                val savedAtt = repository.saveGeneratedImageAttachment(
                                    mimeType = mimeType,
                                    base64Data = base64Data,
                                    namePrefix = "gemini_asset",
                                ) ?: return
                                synchronized(streamLock) {
                                    if (firstTokenAt == null) firstTokenAt = System.currentTimeMillis()
                                    generatedAttachments = generatedAttachments + savedAtt
                                    stateVersion += 1
                                }
                                requestSnapshotEmit(immediate = true, status = "Gambar AI diterima")
                                scheduleCheckpointSave(urgent = true)
                            }

                            override fun onIncomplete(reason: String, retryable: Boolean) {
                                synchronized(streamLock) {
                                    latestStatusText = reason
                                    stateVersion += 1
                                }
                                incompleteReason = reason
                                if (retryable && attempt < maxAttemptRetries) {
                                    retryRequested = true
                                }
                            }

                            override fun onFinish(m: String, finishReason: String?) {
                                synchronized(streamLock) {
                                    usedModel = m
                                    stateVersion += 1
                                }
                            }

                            override fun onError(message: String, retryable: Boolean) {
                                finishedWithError = message
                                if (retryable && attempt < maxAttemptRetries) {
                                    retryRequested = true
                                }
                            }
                        },
                    )

                    if (!retryRequested) break
                    requestSnapshotEmit(immediate = true, status = "Auto-Continue ($attempt/$maxAttemptRetries)…")
                    scheduleCheckpointSave(urgent = true)
                    delay(1200)
                }

                synchronized(streamLock) {
                    pendingEmitJob?.cancel()
                    pendingEmitJob = null
                    pendingCheckpointJob?.cancel()
                    pendingCheckpointJob = null
                    stateVersion += 1
                }
                val isInterruptedIncomplete = finishedWithError != null || incompleteReason != null
                persistCheckpointNow(
                    isStreamingFlag = false,
                    stoppedFlag = isInterruptedIncomplete,
                    errorMsg = finishedWithError,
                    force = true,
                )
                refreshKeyPoolStatus(probe = false)

                val finalSnapshotContent = synchronized(streamLock) { contentBuf.toString() }
                if (!isInterruptedIncomplete && currentCfg.soundChime) {
                    SoundChimePlayer.playCompletionChime()
                }
                if (finishedWithError == null && currentCfg.autoOpenArtifacts) {
                    val arts = withContext(Dispatchers.Default) {
                        ArtifactEngine.extractArtifactsFromMarkdown(assistantMsgId, finalSnapshotContent)
                    }
                    if (arts.isNotEmpty()) _activeArtifact.value = arts.first()
                }
            } catch (_: CancellationException) {
                synchronized(streamLock) {
                    pendingEmitJob?.cancel()
                    pendingEmitJob = null
                    pendingCheckpointJob?.cancel()
                    pendingCheckpointJob = null
                    val fixedTools = toolEvents.map { ev ->
                        if (ev.status == "running") {
                            ev.copy(status = "error", resultSummary = ev.resultSummary ?: "Dihentikan — progres tersimpan")
                        } else {
                            ev
                        }
                    }
                    toolEvents = fixedTools
                    stateVersion += 1
                }
                persistCheckpointNow(
                    isStreamingFlag = false,
                    stoppedFlag = true,
                    errorMsg = null,
                    force = true,
                )
            } catch (t: Throwable) {
                synchronized(streamLock) {
                    pendingEmitJob?.cancel()
                    pendingEmitJob = null
                    pendingCheckpointJob?.cancel()
                    pendingCheckpointJob = null
                    val fixedTools = toolEvents.map { ev ->
                        if (ev.status == "running") {
                            ev.copy(status = "error", resultSummary = ev.resultSummary ?: "Terhenti — progres tersimpan")
                        } else {
                            ev
                        }
                    }
                    toolEvents = fixedTools
                    stateVersion += 1
                }
                val errMsg = t.message?.takeIf { it.isNotBlank() }
                    ?: "Proses AI terhenti tak terduga (${t.javaClass.simpleName}). Progres sudah tersimpan lokal."
                runCatching {
                    persistCheckpointNow(
                        isStreamingFlag = false,
                        stoppedFlag = true,
                        errorMsg = errMsg,
                        force = true,
                    )
                }
            } finally {
                activeCheckpointFlusher = null
                pendingEmitJob?.cancel()
                pendingCheckpointJob?.cancel()
                AgentForegroundService.stop(getApplication())
                _streamState.value = ActiveStreamState()
            }
        }
    }

    private data class FinalStreamSnapshot(
        val content: String,
        val thought: String?,
        val tools: List<ToolTraceItem>?,
        val clarification: EmergentClarification?,
        val plan: EmergentPlan?,
        val grounding: GroundingMetadataInfo?,
        val usage: TokenUsage?,
        val workspace: VirtualWorkspace?,
    )

    // =========================================================================
    // Artifacts & Emergent Workspace IDE Actions
    // =========================================================================

    fun openArtifact(artifact: ArtifactItem) {
        _activeArtifact.value = artifact
    }

    fun closeArtifact() {
        _activeArtifact.value = null
    }

    fun openLatestArtifact() {
        val conv = activeConversation.value ?: return
        val all = conv.messages.filter { it.role == "assistant" }
            .flatMap { ArtifactEngine.extractArtifactsFromMarkdown(it.id, it.content) }
        if (all.isNotEmpty()) _activeArtifact.value = all.last()
    }

    fun getAllArtifactsInActiveConversation(): List<ArtifactItem> {
        val conv = activeConversation.value ?: return emptyList()
        return conv.messages.filter { it.role == "assistant" }
            .flatMap { ArtifactEngine.extractArtifactsFromMarkdown(it.id, it.content) }
    }

    fun updateArtifactContent(artifact: ArtifactItem, newContent: String) {
        val conv = activeConversation.value ?: return
        val msgId = artifact.id.substringBefore("-artifact-", "")
        if (msgId.isBlank()) return
        val targetMsg = conv.messages.find { it.id == msgId } ?: return
        val oldTrimmed = artifact.content.trimEnd()
        val regex = Regex("""```([\w-]*)\n([\s\S]*?)```""")
        var updatedMarkdown = targetMsg.content
        var replaced = false
        for (match in regex.findAll(targetMsg.content)) {
            val body = match.groupValues[2].removeSuffix("\n")
            if (body == artifact.content || body.trimEnd() == oldTrimmed) {
                val langTag = match.groupValues[1]
                val replacement = "```$langTag\n$newContent\n```"
                updatedMarkdown = targetMsg.content.replaceRange(match.range, replacement)
                replaced = true
                break
            }
        }
        if (!replaced) {
            showToast("Bundle HTML gabung tidak dapat disave langsung ke satu blok; edit blok HTML/CSS/JS individual atau kirim ke Workspace")
            return
        }
        val nextArtifact = artifact.copy(content = newContent)
        _activeArtifact.value = nextArtifact
        viewModelScope.launch {
            repository.saveConversation(
                conv.copy(
                    messages = conv.messages.map { m ->
                        if (m.id == msgId) m.copy(content = updatedMarkdown) else m
                    },
                    updatedAt = System.currentTimeMillis(),
                )
            )
            showToast("Perubahan kode artifact disimpan")
        }
    }

    fun iterateArtifactWithAi(artifact: ArtifactItem, instruction: String) {
        val clean = instruction.trim()
        if (clean.isEmpty()) return
        _activeArtifact.value = null
        val lang = artifact.language.ifBlank { "text" }
        val prompt = """Perbarui artifact `${artifact.title}` sesuai instruksi berikut:
$clean

Kode saat ini:
```$lang
${artifact.content.take(12_000)}
```"""
        sendMessage(overrideText = prompt)
    }

    fun sendArtifactToWorkspace(artifact: ArtifactItem) {
        val conv = activeConversation.value ?: return
        val ext = ArtifactEngine.getExtensionForLanguage(artifact.language)
        val targetPath = when (ext) {
            "html", "htm" -> "index.html"
            "tsx" -> if (conv.workspace?.files?.containsKey("src/App.tsx") == false) "src/App.tsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.tsx"
            "jsx" -> if (conv.workspace?.files?.containsKey("src/App.jsx") == false) "src/App.jsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.jsx"
            "css" -> "src/index.css"
            "js" -> "app.js"
            else -> "${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "artifact" }}.$ext"
        }
        val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, targetPath, artifact.content)
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
            _activeArtifact.value = null
            _workspaceSheetOpen.value = true
            showToast("Dikirim ke Workspace: $targetPath")
        }
    }

    fun setWorkspaceSheetOpen(open: Boolean) {
        _workspaceSheetOpen.value = open
    }

    fun selectWorkspaceActiveFile(path: String) {
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (!ws.files.containsKey(path)) return
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = ws.copy(activePath = path)))
        }
    }

    fun updateWorkspaceFileContent(path: String, content: String) {
        val conv = activeConversation.value ?: return
        val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, path, content)
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        }
    }

    fun createWorkspaceFile(path: String) {
        val conv = activeConversation.value ?: return
        val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, path, "")
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        }
    }

    fun deleteWorkspaceFile(path: String) {
        val conv = activeConversation.value ?: return
        val nextWs = WorkspaceEngine.removeWorkspaceFile(conv.workspace, path)
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        }
    }

    fun renameWorkspaceFile(oldPath: String, newRawPath: String) {
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        val cleanNew = WorkspaceEngine.normalizeWorkspacePath(newRawPath)
        if (cleanNew.isBlank() || cleanNew == oldPath) return
        val oldFile = ws.files[oldPath] ?: return
        var nextWs = WorkspaceEngine.removeWorkspaceFile(ws, oldPath)
        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, cleanNew, oldFile.content)
        if (ws.activePath == oldPath) {
            nextWs = nextWs.copy(activePath = cleanNew)
        }
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
            showToast("Dipindahkan ke $cleanNew")
        }
    }

    fun askAiAboutWorkspaceFile(path: String) {
        val ws = activeConversation.value?.workspace ?: return
        val file = ws.files[path] ?: return
        val preview = file.content.lineSequence().take(45).joinToString("\n")
        _composerDraft.value = "Tolong tinjau dan tingkatkan file `$path` (${file.language}, ${file.content.lines().size} baris) pada workspace:\n```${file.language}\n$preview\n```"
        _workspaceSheetOpen.value = false
    }

    fun scaffoldWorkspaceConfigs() {
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty()) {
            showToast("Buat minimal satu file aplikasi terlebih dahulu")
            return
        }
        val entries = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        var nextWs = ws
        var addedCount = 0
        for ((path, content) in entries) {
            if (!ws.files.containsKey(path)) {
                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, path, content)
                addedCount++
            }
        }
        if (addedCount == 0) {
            showToast("Konfigurasi runnable (Vite/TS/Tailwind) sudah lengkap")
            return
        }
        viewModelScope.launch {
            repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
            showToast("$addedCount file konfigurasi proyek ditambahkan")
        }
    }

    fun buildWorkspaceZipBytes(): ByteArray? {
        val ws = activeConversation.value?.workspace ?: return null
        if (ws.files.isEmpty()) return null
        return WorkspaceEngine.buildProjectZipBytes(ws.files, ws.plan?.title)
    }

    fun saveImageAttachmentToWorkspaceAssets(attachment: Attachment) {
        val conv = activeConversation.value ?: run {
            showToast("Buka sesi percakapan terlebih dahulu")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val rawB64 = attachment.data?.takeIf { it.isNotBlank() }
                ?: StudioRepository.readAttachmentBase64(attachment)
            if (rawB64.isNullOrBlank()) {
                showToast("Data gambar tidak ditemukan")
                return@launch
            }
            val cleanName = attachment.name
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('_')
                .ifBlank { "asset_${System.currentTimeMillis()}.png" }
            val ext = cleanName.substringAfterLast('.', "").lowercase()
            val safeExt = when {
                ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> ext
                attachment.mimeType.contains("webp", ignoreCase = true) -> "webp"
                attachment.mimeType.contains("jpeg", ignoreCase = true) || attachment.mimeType.contains("jpg", ignoreCase = true) -> "jpg"
                else -> "png"
            }
            val fileName = if (cleanName.contains('.')) cleanName else "$cleanName.$safeExt"
            val targetPath = WorkspaceEngine.normalizeWorkspacePath("public/assets/$fileName")
            val safeMime = attachment.mimeType.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/$safeExt"
            val dataUri = "data:$safeMime;base64,${rawB64.replace(Regex("\\s+"), "")}"

            val baseConv = activeConversation.value ?: conv
            var nextWs = WorkspaceEngine.upsertWorkspaceFile(
                baseConv.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                targetPath,
                dataUri,
            )
            nextWs = nextWs.copy(activePath = targetPath)
            repository.saveConversation(
                baseConv.copy(
                    builderMode = BuilderMode.EMERGENT,
                    workspace = nextWs,
                    updatedAt = System.currentTimeMillis(),
                )
            )
            showToast("Disimpan ke $targetPath")
        }
    }

    // =========================================================================
    // Daytona Cloud VM Terminal & Live Preview
    // =========================================================================

    fun clearTerminal() {
        _terminalEntries.value = listOf(
            TerminalEntry(
                id = StudioFormatUtils.generateId(),
                kind = "system",
                output = "Terminal dibersihkan. Direktori kerja aktif: ${_terminalCwd.value}",
                cwd = _terminalCwd.value,
            )
        )
    }

    private fun appendTerminalEntry(entry: TerminalEntry) {
        _terminalEntries.value = (_terminalEntries.value + entry).takeLast(150)
    }

    fun runDaytonaCommand(command: String) {
        val clean = command.trim()
        if (clean.isEmpty() || _daytonaBusy.value) return
        val activeCwd = _terminalCwd.value

        if (clean == "clear" || clean == "cls") {
            clearTerminal()
            return
        }

        // Record command history
        _commandHistory.value = (_commandHistory.value.filterNot { it == clean } + clean).takeLast(50)

        if (clean == "help" || clean == ":help") {
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "info",
                    command = clean,
                    cwd = activeCwd,
                    output = """
Adam Studio Cloud Shell — Perintah Lokal & VM:
  clear / cls         Bersihkan output terminal
  history             Tampilkan riwayat perintah sesi ini
  cd <folder>         Pindah direktori kerja persisten di VM
  npm run dev|build   Jalankan script package.json di VM
  ss -tlnp            Lihat port yang aktif di Daytona VM
  df -h && free -m    Cek penggunaan disk & RAM VM
  git status          Status repositori di workspace VM
""".trimIndent(),
                    exitCode = 0,
                )
            )
            return
        }

        if (clean == "history") {
            val histOut = _commandHistory.value
                .mapIndexed { idx, cmd -> "${(idx + 1).toString().padStart(3, ' ')}  $cmd" }
                .joinToString("\n")
                .ifBlank { "(riwayat masih kosong)" }
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "info",
                    command = clean,
                    cwd = activeCwd,
                    output = histOut,
                    exitCode = 0,
                )
            )
            return
        }

        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: WorkspaceEngine.createEmptyWorkspace()

        _daytonaBusy.value = true
        _daytonaCommandLabel.value = clean
        val entryId = StudioFormatUtils.generateId()
        appendTerminalEntry(
            TerminalEntry(
                id = entryId,
                kind = "running",
                command = clean,
                output = "Menghubungkan ke Daytona VM…",
                cwd = activeCwd,
            )
        )
        fun updateEntry(transform: (TerminalEntry) -> TerminalEntry) {
            _terminalEntries.value = _terminalEntries.value.map { entry ->
                if (entry.id == entryId) transform(entry) else entry
            }
        }
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val outRes = runCatching {
                val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                val runnableFiles = if (ws.files.isNotEmpty()) {
                    WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
                } else {
                    emptyList()
                }
                if (runnableFiles.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
                    updateEntry { it.copy(output = "Menyinkronkan file workspace ke VM…") }
                    tb = daytonaClient.syncFiles(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        files = runnableFiles,
                        deletedPaths = ws.deletedPaths,
                        allowEmpty = ws.deletedPaths.isNotEmpty(),
                        projectId = ws.projectId.orEmpty(),
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                }
                updateEntry { it.copy(output = "Menjalankan perintah di VM…") }
                val (exec, nextCwd) = daytonaClient.execShellWithCwdStreaming(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    command = clean,
                    currentCwd = activeCwd,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                    onProgressOutput = { partial ->
                        updateEntry { entry ->
                            entry.copy(
                                output = partial.ifBlank { "Menjalankan perintah di VM…" },
                                durationMs = System.currentTimeMillis() - started,
                            )
                        }
                    },
                )
                _terminalCwd.value = nextCwd
                val latestConv = activeConversation.value ?: conv
                val latestWs = latestConv.workspace ?: ws
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                        )
                    )
                )
                Triple(exec, activeCwd, nextCwd)
            }
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            val duration = System.currentTimeMillis() - started
            outRes.onSuccess { (exec, usedCwd, nextCwd) ->
                val outBody = when {
                    exec.output.isNotBlank() -> exec.output
                    usedCwd != nextCwd -> "Direktori kerja berpindah ke $nextCwd"
                    else -> "(selesai, exit ${exec.exitCode})"
                }
                updateEntry { entry ->
                    entry.copy(
                        kind = if (exec.exitCode == 0) "success" else "error",
                        output = outBody,
                        durationMs = duration,
                        exitCode = exec.exitCode,
                        cwd = usedCwd,
                    )
                }
            }.onFailure { err ->
                updateEntry { entry ->
                    entry.copy(
                        kind = "error",
                        output = err.message ?: "Daytona command error",
                        durationMs = duration,
                        exitCode = 1,
                        cwd = activeCwd,
                    )
                }
            }
        }
    }

    fun syncFilesToDaytona() {
        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
            showToast("Workspace masih kosong")
            return
        }
        if (_daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Sinkronisasi ${ws.files.size} file ke Daytona VM"
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val res = runCatching {
                val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
                daytonaClient.syncFiles(
                    sandboxId = sbId,
                    files = files,
                    deletedPaths = ws.deletedPaths,
                    allowEmpty = ws.deletedPaths.isNotEmpty(),
                    projectId = ws.projectId.orEmpty(),
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                )
                val latestConv = activeConversation.value ?: conv
                val latestWs = latestConv.workspace ?: ws
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                        )
                    )
                )
                files.size
            }
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            val duration = System.currentTimeMillis() - started
            res.onSuccess { count ->
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "success",
                        command = "sync-files",
                        output = "Berhasil sinkronisasi $count file (+ konfigurasi runnable) ke Daytona VM.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                )
                showToast("$count file disinkronkan ke Daytona VM")
            }.onFailure { err ->
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "error",
                        command = "sync-files",
                        output = err.message ?: "Gagal sinkronisasi file",
                        durationMs = duration,
                        exitCode = 1,
                    )
                )
                showToast(err.message ?: "Gagal sinkronisasi ke Daytona")
            }
        }
    }

    fun pullFilesFromDaytona() {
        val cfg = settings.value
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
            return
        }
        if (_daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Mengambil file dari Daytona VM"
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val res = daytonaClient.pullWorkspaceFiles(
                sandboxId = sbId,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            val duration = System.currentTimeMillis() - started
            res.onSuccess { pulled ->
                val latestConv = activeConversation.value ?: conv
                var updatedWs = latestConv.workspace ?: ws
                pulled.forEach { (p, content) ->
                    updatedWs = WorkspaceEngine.upsertWorkspaceFile(updatedWs, p, content)
                }
                updatedWs = updatedWs.copy(
                    vmBacked = true,
                    vmFileTree = pulled.map { it.first }.sorted(),
                    vmTotalFiles = pulled.size,
                )
                repository.saveConversation(latestConv.copy(workspace = updatedWs, updatedAt = System.currentTimeMillis()))
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "success",
                        command = "pull-from-vm",
                        output = "Berhasil menarik ${pulled.size} file dari Daytona VM ke IDE lokal.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                )
                showToast("${pulled.size} file ditarik dari Daytona VM")
            }.onFailure { err ->
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "error",
                        command = "pull-from-vm",
                        output = err.message ?: "Gagal mengambil file dari VM",
                        durationMs = duration,
                        exitCode = 1,
                    )
                )
                showToast(err.message ?: "Gagal pull dari VM")
            }
        }
    }

    fun fetchDaytonaDevLogs() {
        val cfg = settings.value
        val conv = activeConversation.value ?: return
        val sbId = conv.workspace?.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            showToast("Daytona VM belum aktif")
            return
        }
        if (_daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Membaca /tmp/adam-dev.log"
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val res = runCatching { daytonaClient.readDevLogs(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            val duration = System.currentTimeMillis() - started
            res.onSuccess { exec ->
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "info",
                        command = "tail -n 80 /tmp/adam-dev.log",
                        output = exec.output.ifBlank { "(log kosong)" },
                        durationMs = duration,
                        exitCode = exec.exitCode,
                    )
                )
            }.onFailure { err ->
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "error",
                        command = "tail -n 80 /tmp/adam-dev.log",
                        output = err.message ?: "Gagal membaca log dev server",
                        durationMs = duration,
                        exitCode = 1,
                    )
                )
            }
        }
    }

    fun deployDaytonaPreview(port: Int = 5173) {
        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty()) {
            showToast("Workspace masih kosong")
            return
        }
        if (_daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Deploy & Start Preview :$port"
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val res = daytonaClient.deployAndPreview(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port),
                deletedPaths = ws.deletedPaths,
                port = port,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            val duration = System.currentTimeMillis() - started
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = if (res.ok) "success" else "error",
                    command = "deploy-preview :$port",
                    output = res.output?.ifBlank { res.message } ?: res.message.orEmpty(),
                    durationMs = duration,
                    exitCode = if (res.ok) 0 else 1,
                )
            )

            val latestConv = activeConversation.value ?: conv
            val latestWs = latestConv.workspace ?: ws
            if (res.ok) {
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = res.sandboxId,
                            daytonaPreviewUrl = res.previewUrl,
                            daytonaPreviewToken = res.previewToken,
                            selectedPort = port,
                            deployNonce = latestWs.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                        )
                    )
                )
                showToast("Daytona Preview aktif di :$port!")
                inspectDaytonaVm(silent = true)
            } else {
                if (!res.sandboxId.isNullOrBlank()) {
                    repository.saveConversation(
                        latestConv.copy(
                            workspace = latestWs.copy(daytonaSandboxId = res.sandboxId, selectedPort = port, vmBacked = true)
                        )
                    )
                }
                showToast(res.message ?: "Gagal start Daytona Preview")
            }
        }
    }

    fun stopDaytonaSandbox() {
        val cfg = settings.value
        val conv = activeConversation.value ?: return
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (_daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Menghentikan Daytona VM"
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val ok = runCatching {
                daytonaClient.stopSandbox(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            }.getOrDefault(false)
            val duration = System.currentTimeMillis() - started
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            if (ok) {
                val latestConv = activeConversation.value ?: conv
                val latestWs = latestConv.workspace ?: return@launch
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(daytonaPreviewUrl = null, daytonaPreviewToken = null)
                    )
                )
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "info",
                        command = "daytona stop $sbId",
                        output = "Sandbox VM dihentikan untuk menghemat kredit.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                )
                showToast("Daytona VM dihentikan (hemat kredit)")
                _vmTelemetry.value = null
                _vmTelemetryError.value = null
            } else {
                showToast("Gagal menghentikan Daytona VM")
            }
        }
    }

    fun attachDaytonaSandbox(sandboxId: String, port: Int = 5173) {
        val cfg = settings.value
        val conv = activeConversation.value ?: return
        if (cfg.daytonaApiKey.isBlank() || _daytonaBusy.value) return
        _daytonaBusy.value = true
        _daytonaCommandLabel.value = "Menghubungkan VM $sandboxId"
        viewModelScope.launch {
            val res = runCatching {
                val activeId = daytonaClient.ensureSandbox(sandboxId, conv.workspace?.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                val preview = runCatching { daytonaClient.getPreviewUrl(activeId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
                activeId to preview
            }
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""
            res.onSuccess { (activeId, preview) ->
                val latestConv = activeConversation.value ?: conv
                val latestWs = latestConv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = activeId,
                            daytonaPreviewUrl = preview?.first,
                            daytonaPreviewToken = preview?.second,
                            vmBacked = true,
                        )
                    )
                )
                showToast("Terhubung ke VM $activeId")
                inspectDaytonaVm(silent = true)
            }.onFailure { err ->
                showToast(err.message ?: "Gagal menghubungkan VM")
            }
        }
    }

    suspend fun deleteDaytonaSandbox(sandboxId: String): Boolean {
        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) return false
        val ok = runCatching { daytonaClient.deleteSandbox(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrDefault(false)
        if (ok) {
            val conv = activeConversation.value
            val ws = conv?.workspace
            if (conv != null && ws != null && ws.daytonaSandboxId == sandboxId) {
                repository.saveConversation(
                    conv.copy(
                        workspace = ws.copy(
                            daytonaSandboxId = null,
                            daytonaPreviewUrl = null,
                            daytonaPreviewToken = null,
                            vmBacked = false,
                        )
                    )
                )
            }
            showToast("Sandbox $sandboxId dihapus")
        }
        return ok
    }

    suspend fun listDaytonaSandboxes(): List<DaytonaSandboxSummary> {
        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) return emptyList()
        return daytonaClient.listSandboxes(cfg.daytonaApiKey, cfg.daytonaApiUrl)
    }

    fun inspectDaytonaVm(silent: Boolean = false) {
        val cfg = settings.value
        val ws = activeConversation.value?.workspace
        val sbId = ws?.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            if (!silent) showToast("Daytona VM belum terhubung")
            return
        }
        if (_vmTelemetryLoading.value) return
        _vmTelemetryLoading.value = true
        _vmTelemetryError.value = null
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val res = daytonaClient.inspectVmTelemetry(
                sandboxId = sbId,
                currentCwd = _terminalCwd.value,
                targetPort = ws.selectedPort,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            _vmTelemetryLoading.value = false
            val duration = System.currentTimeMillis() - started
            res.onSuccess { tele ->
                _vmTelemetry.value = tele
                val sameSandboxHistory = _vmTelemetryHistory.value.filter { it.sandboxId == tele.sandboxId }
                _vmTelemetryHistory.value = (sameSandboxHistory + tele).takeLast(18)
                _vmTelemetryError.value = null
                if (!silent) {
                    val portsLabel = if (tele.listeningPorts.isEmpty()) "tidak ada" else tele.listeningPorts.joinToString(", ") { ":$it" }
                    appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "info",
                            command = "daytona inspect $sbId",
                            cwd = _terminalCwd.value,
                            durationMs = duration,
                            exitCode = 0,
                            output = buildString {
                                appendLine("Sandbox : ${tele.sandboxId} (${tele.state.uppercase()})")
                                appendLine("Runtime : Node ${tele.nodeVersion} • npm ${tele.npmVersion} • Python ${tele.pythonVersion} • Git ${tele.gitVersion}")
                                appendLine("Resource: Load ${tele.cpuLoad} • RAM ${tele.memoryUsedMb}/${tele.memoryTotalMb} MB • Disk ${tele.diskSummary} (${tele.diskUsedPct}%)")
                                appendLine("Server  : ${if (tele.devServerRunning) (tele.devServerPid?.let { "RUNNING PID $it" } ?: "RUNNING :${ws.selectedPort}") else "STOPPED"} • Ports: $portsLabel")
                                append("Files   : ${tele.workspaceFileCount} file di ~/adam-app")
                            },
                        )
                    )
                }
            }.onFailure { err ->
                val msg = err.message ?: "Gagal memeriksa telemetri VM"
                _vmTelemetryError.value = msg
                if (!silent) showToast(msg)
            }
        }
    }

    suspend fun startDaytonaSandboxById(sandboxId: String): Boolean {
        val cfg = settings.value
        if (cfg.daytonaApiKey.isBlank()) return false
        val ok = runCatching { daytonaClient.startSandbox(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrDefault(false)
        if (ok) showToast("Memulai sandbox $sandboxId…")
        return ok
    }

    suspend fun readDaytonaEnv(): Result<String> {
        val cfg = settings.value
        val sbId = activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        return daytonaClient.readEnvFile(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    }

    suspend fun saveDaytonaEnv(content: String): Result<Unit> {
        val cfg = settings.value
        val sbId = activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        val res = daytonaClient.writeEnvFile(sbId, content, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        res.onSuccess {
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "success",
                    command = "write ~/.adam-app/.env",
                    cwd = "~/adam-app",
                    output = "Environment variables (.env) disimpan ke Daytona VM (${content.lines().count { it.contains('=') && !it.trimStart().startsWith('#') }} key).",
                    exitCode = 0,
                )
            )
            showToast(".env disimpan ke Daytona VM")
        }
        return res
    }

    // =========================================================================
    // GitHub Connector & Smart Diff Push
    // =========================================================================

    suspend fun listUserGitHubRepos(): Result<List<GitHubRepoSummary>> =
        gitHubClient.listRepos(settings.value.githubToken)

    suspend fun connectGitHubRepo(owner: String, repo: String, branch: String?): Result<GitHubProjectContext> {
        val res = gitHubClient.getRepoTree(owner, repo, branch, settings.value.githubToken)
        res.onSuccess { ctx ->
            val current = activeConversation.value ?: Conversation(
                id = StudioFormatUtils.generateId(),
                title = "${ctx.owner}/${ctx.repo}",
                model = activeModelId.value,
                personaId = settings.value.activePersonaId,
                builderMode = _builderModeDraft.value,
            )
            repository.saveConversation(current.copy(githubProject = ctx, updatedAt = System.currentTimeMillis()))
            settingsStore.saveActiveConversationId(current.id)
        }
        return res
    }

    fun pinGitHubFilesToContext(paths: List<String>) {
        val conv = activeConversation.value ?: return
        val gh = conv.githubProject ?: return
        viewModelScope.launch {
            val fetched = gitHubClient.readFiles(gh.owner, gh.repo, gh.branch, paths, settings.value.githubToken)
            val merged = (gh.pinnedFiles.filterNot { existing -> fetched.any { it.path == existing.path } } + fetched).take(16)
            repository.saveConversation(conv.copy(githubProject = gh.copy(pinnedFiles = merged)))
            showToast("${fetched.size} file disematkan ke konteks AI")
        }
    }

    fun cloneGitHubRepoIntoEmergentWorkspace() {
        val conv = activeConversation.value ?: return
        val gh = conv.githubProject ?: return
        viewModelScope.launch {
            showToast("Mengklon ${gh.owner}/${gh.repo} ke Workspace…")
            val res = gitHubClient.cloneRepoFiles(gh.owner, gh.repo, gh.branch, settings.value.githubToken)
            res.onSuccess { files ->
                var ws = conv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
                files.forEach { (p, c) ->
                    ws = WorkspaceEngine.upsertWorkspaceFile(ws, p, c)
                }
                repository.saveConversation(
                    conv.copy(
                        builderMode = BuilderMode.EMERGENT,
                        workspace = ws,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                _workspaceSheetOpen.value = true
                showToast("${files.size} file siap di Emergent IDE")
            }.onFailure { err ->
                showToast(err.message ?: "Gagal klon repo")
            }
        }
    }

    fun disconnectGitHubRepo() {
        val conv = activeConversation.value ?: return
        viewModelScope.launch {
            repository.saveConversation(conv.copy(githubProject = null))
            showToast("Repository GitHub dilepas dari sesi ini")
        }
    }

    suspend fun analyzeGitHubPushDiff(
        owner: String,
        repo: String,
        branch: String,
        includeWorkflows: Boolean,
        createBranch: Boolean,
    ): Result<GitHubDiffSummary> {
        val ws = activeConversation.value?.workspace ?: return Result.failure(IllegalStateException("Workspace kosong"))
        val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        return gitHubClient.analyzeWorkspaceDiff(
            token = settings.value.githubToken,
            owner = owner,
            repo = repo,
            branch = branch,
            files = files,
            deletedPaths = ws.deletedPaths,
            includeWorkflows = includeWorkflows,
            createBranch = createBranch,
        )
    }

    suspend fun generateAiCommitMessage(diff: GitHubDiffSummary, detailMode: Boolean): Result<String> {
        return geminiEngine.generateCommitMessage(
            owner = diff.owner,
            repo = diff.repo,
            branch = diff.targetBranch,
            addedPaths = diff.addedPaths,
            modifiedPaths = diff.modifiedPaths,
            deletedPaths = diff.deletedPaths,
            detailMode = detailMode,
            rawApiKeys = settings.value.apiKey,
            model = activeConversation.value?.model ?: activeModelId.value,
        )
    }

    suspend fun executeGitHubPush(
        owner: String,
        repo: String,
        branch: String,
        commitMessage: String,
        includeWorkflows: Boolean,
        createBranch: Boolean,
    ): GitHubPushResult {
        val ws = activeConversation.value?.workspace ?: return GitHubPushResult(false, "Workspace kosong")
        val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        return gitHubClient.pushWorkspace(
            token = settings.value.githubToken,
            owner = owner,
            repo = repo,
            branch = branch,
            commitMessage = commitMessage,
            files = files,
            deletedPaths = ws.deletedPaths,
            includeWorkflows = includeWorkflows,
            createBranch = createBranch,
        )
    }

    // =========================================================================
    // Local Git Snapshot Engine (Eclipse JGit + java-diff-utils)
    // =========================================================================

    suspend fun commitLocalWorkspaceSnapshot(message: String): Result<LocalGitCommitInfo> {
        val conv = activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
        val ws = conv.workspace ?: return Result.failure(IllegalStateException("Workspace masih kosong"))
        return WorkspaceGitEngine.commitWorkspaceSnapshot(
            filesDir = getApplication<Application>().filesDir,
            conversationId = conv.id,
            files = ws.files,
            commitMessage = message,
        )
    }

    suspend fun loadLocalGitHistory(): List<LocalGitCommitInfo> {
        val convId = activeConversationId.value ?: return emptyList()
        return WorkspaceGitEngine.getCommitHistory(
            filesDir = getApplication<Application>().filesDir,
            conversationId = convId,
        )
    }

    suspend fun loadLocalGitCommitDiff(commitId: String): List<UnifiedFileDiff> {
        val convId = activeConversationId.value ?: return emptyList()
        return WorkspaceGitEngine.getCommitUnifiedDiffs(
            filesDir = getApplication<Application>().filesDir,
            conversationId = convId,
            commitId = commitId,
        )
    }

    suspend fun restoreLocalGitCommit(commitId: String): Result<Int> {
        val conv = activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
        val res = WorkspaceGitEngine.loadFilesAtCommit(
            filesDir = getApplication<Application>().filesDir,
            conversationId = conv.id,
            commitId = commitId,
        )
        return res.mapCatching { filesMap ->
            if (filesMap.isEmpty()) error("Snapshot commit kosong")
            var ws = WorkspaceEngine.createEmptyWorkspace()
            ws = ws.copy(
                projectId = conv.workspace?.projectId ?: ws.projectId,
                plan = conv.workspace?.plan,
                daytonaSandboxId = conv.workspace?.daytonaSandboxId,
                daytonaPreviewUrl = conv.workspace?.daytonaPreviewUrl,
                selectedPort = conv.workspace?.selectedPort ?: 5173,
            )
            filesMap.forEach { (p, content) ->
                ws = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
            }
            repository.saveConversation(conv.copy(workspace = ws, updatedAt = System.currentTimeMillis()))
            showToast("Workspace dipulihkan ke snapshot ${commitId.take(7)} (${filesMap.size} file)")
            filesMap.size
        }
    }

    // =========================================================================
    // Context Manager, Import & Export
    // =========================================================================

    fun updateConversationContextConfig(config: ConversationContextConfig) {
        val conv = activeConversation.value ?: return
        viewModelScope.launch {
            repository.saveConversation(conv.copy(contextConfig = config))
            showToast("Konfigurasi memori sesi disimpan")
        }
    }

    fun compactActiveContextWithAi(keepRecentCount: Int) {
        val conv = activeConversation.value ?: return
        if (_contextCompacting.value) return
        val splitIdx = max(0, conv.messages.size - keepRecentCount)
        if (splitIdx <= 0) {
            showToast("Belum cukup pesan lama untuk dirangkum")
            return
        }
        _contextCompacting.value = true
        viewModelScope.launch {
            val res = geminiEngine.compactContextIncremental(
                messagesToCompact = conv.messages.take(splitIdx),
                existingSummary = conv.compactedContext?.summaryPrefix,
                model = conv.model,
                rawApiKeys = settings.value.apiKey,
                onProgress = { _contextCompactProgress.value = it },
            )
            _contextCompacting.value = false
            _contextCompactProgress.value = ""
            res.onSuccess { summary ->
                repository.saveConversation(
                    conv.copy(
                        compactedContext = CompactedContextState(
                            mode = "ai-summary",
                            summaryPrefix = summary,
                            keepRecentCount = keepRecentCount,
                            archivedCount = splitIdx,
                            estimatedTokens = StudioFormatUtils.estimateTokens(summary),
                        )
                    )
                )
                showToast("Konteks berhasil dipadatkan")
            }.onFailure { err ->
                showToast(err.message ?: "Gagal meringkas konteks")
            }
        }
    }

    fun resetCompactedContext() {
        val conv = activeConversation.value ?: return
        viewModelScope.launch {
            repository.saveConversation(conv.copy(compactedContext = null))
            showToast("Ringkasan memori dihapus (mode riwayat penuh)")
        }
    }

    fun createImportedConversation(parsed: ParsedImportResult) {
        if (!parsed.ok || parsed.messages.isEmpty()) return
        val now = System.currentTimeMillis()
        val conv = Conversation(
            id = StudioFormatUtils.generateId(),
            title = parsed.title ?: "Imported Session",
            model = parsed.model ?: activeModelId.value,
            importedSource = parsed.sourceLabel,
            sessionSystemInstruction = parsed.sessionSystemInstruction,
            messages = parsed.messages,
            createdAt = now,
            updatedAt = now,
        )
        viewModelScope.launch {
            repository.saveConversation(conv)
            settingsStore.saveActiveConversationId(conv.id)
            showToast("Sesi diimpor (${parsed.messages.size} pesan)")
        }
    }

    fun exportActiveConversationMarkdown(): String {
        val conv = activeConversation.value ?: return ""
        return buildString {
            appendLine("# ${conv.title}")
            appendLine("Model: ${conv.model}")
            appendLine()
            conv.messages.forEach { m ->
                appendLine(if (m.role == "user") "## User" else "## Assistant")
                appendLine(m.content)
                appendLine()
            }
        }
    }

    fun exportActiveConversationJson(): String {
        val conv = activeConversation.value ?: return "{}"
        return repository.json.encodeToString(conv)
    }

    suspend fun exportFullBackupJson(includeSecrets: Boolean = false): String =
        repository.exportBackupJson(settings.value, includeSecrets = includeSecrets)

    suspend fun importFullBackupJson(rawJson: String): Result<Int> {
        return runCatching {
            val (convs, restoredSettings) = repository.importBackupJson(rawJson)
            if (restoredSettings != null) {
                settingsStore.saveSettings(restoredSettings)
            }
            convs.size
        }
    }
}
