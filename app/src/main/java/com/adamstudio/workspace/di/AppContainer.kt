package com.adamstudio.workspace.di

import android.app.Application
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.local.McpConnectorStore
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveWorkspaceDelegate
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.McpStreamableHttpClient
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.StreamSessionHandle
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Weakly attached UI/ViewModel hooks for process-scoped streaming sessions.
 * Cleared on [com.adamstudio.workspace.ui.viewmodel.StudioViewModel.onCleared] so destroyed
 * ViewModels/Activities are never retained while background streams continue running.
 */
internal interface StreamUiBridge {
    fun markUserChangedSession()
    fun syncActiveSessionUiState()
    fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState
    fun showToast(msg: String)
    fun openDialog(dialog: StudioDialog?)
    fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?)
    fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean)
    fun refreshKeyPoolStatus(probe: Boolean)
    fun updateSettings(next: AppSettings)
    fun cancelRecording()
    fun activeMcpConnectors(): List<McpConnectorConfig>
    suspend fun requestMcpToolApproval(request: McpPendingApproval): Boolean
    suspend fun onAutoSyncNeeded(targetConvId: String, triggerReason: String)
    suspend fun synthesizeOfflineTts(cacheDir: File, script: String): ByteArray?
}

/**
 * Lightweight manual dependency-injection container for Adam Studio.
 *
 * Shared infrastructure singletons (database, repository, encrypted settings store,
 * network clients, and Gemini engine) are lazily constructed once per process, while
 * ViewModel-scoped session helpers (audio controllers) are created via factory methods
 * so each ViewModel cleanly owns their lifecycle.
 */
class AppContainer(val application: Application) {

    init {
        com.adamstudio.workspace.data.local.LiveConfigRegistry.loadOverrideFromAppFilesDir(application)
        com.adamstudio.workspace.data.local.UniversalTracker.install(application)
    }

    val universalTracker: com.adamstudio.workspace.data.local.UniversalTracker
        get() = com.adamstudio.workspace.data.local.UniversalTracker.shared

    val database: StudioDatabase by lazy {
        StudioDatabase.getInstance(application)
    }

    val repository: StudioRepository by lazy {
        StudioRepository(database.conversationDao(), application.filesDir)
    }

    val settingsStore: SettingsStore by lazy {
        SettingsStore(application)
    }

    val mcpConnectorStore: McpConnectorStore by lazy {
        McpConnectorStore(application)
    }

    val jarvisMemoryStore: JarvisMemoryStore by lazy {
        JarvisMemoryStore(application)
    }

    val appScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    val persistenceFallbackScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO + NonCancellable)
    }

    internal val sharedSessionRegistry: StudioSessionRegistry by lazy { StudioSessionRegistry() }
    internal val sharedConvMutationLocks = ConcurrentHashMap<String, Mutex>()
    internal val sharedStreamHandles = ConcurrentHashMap<String, StreamSessionHandle>()
    internal val sharedStreamGeneration = AtomicLong(0L)

    @Volatile
    internal var activeStreamUiBridge: StreamUiBridge? = null

    val settingsStateFlow: StateFlow<AppSettings> by lazy {
        settingsStore.settingsFlow.stateIn(appScope, SharingStarted.Eagerly, AppSettings())
    }

    val conversationsStateFlow: StateFlow<List<Conversation>> by lazy {
        repository.conversationsFlow
            .catch { emit(emptyList()) }
            .stateIn(appScope, SharingStarted.Eagerly, emptyList())
    }

    val activeConversationStateFlow: StateFlow<Conversation?> by lazy {
        combine(conversationsStateFlow, sharedSessionRegistry.activeConversationId) { list, activeId ->
            if (activeId == null) null else list.find { it.id == activeId }
        }.stateIn(appScope, SharingStarted.Eagerly, null)
    }

    val activeModelIdStateFlow: StateFlow<String> by lazy {
        settingsStore.activeModelIdFlow
            .stateIn(appScope, SharingStarted.Eagerly, ModelCatalog.DEFAULT_MODEL_ID)
    }

    internal suspend fun updateConversationByIdShared(
        convId: String,
        fallback: Conversation? = null,
        transform: (Conversation) -> Conversation,
    ): Conversation? {
        val lock = sharedConvMutationLocks.computeIfAbsent(convId) { Mutex() }
        return lock.withLock {
            val base = conversationsStateFlow.value.find { it.id == convId } ?: fallback ?: return@withLock null
            val next = transform(base)
            repository.saveConversation(next)
            next
        }
    }

    internal val streamCoordinatorHost: StudioCoordinatorHost by lazy {
        object : StudioCoordinatorHost {
            override val application: Application get() = this@AppContainer.application
            override val scope: CoroutineScope get() = appScope
            override val streamScope: CoroutineScope get() = appScope
            override val persistenceFallbackScope: CoroutineScope get() = this@AppContainer.persistenceFallbackScope
            override val repository: StudioRepository get() = this@AppContainer.repository
            override val settingsStore: SettingsStore get() = this@AppContainer.settingsStore
            override val sessionRegistry: StudioSessionRegistry get() = sharedSessionRegistry
            override val convMutationLocks: ConcurrentHashMap<String, Mutex> get() = sharedConvMutationLocks
            override val settings: StateFlow<AppSettings> get() = settingsStateFlow
            override val conversations: StateFlow<List<Conversation>> get() = conversationsStateFlow
            override val activeConversation: StateFlow<Conversation?> get() = activeConversationStateFlow
            override val activeConversationId: StateFlow<String?> get() = sharedSessionRegistry.activeConversationId.asStateFlow()
            override val activeModelId: StateFlow<String> get() = activeModelIdStateFlow

            override fun currentSessionKey(): String = sharedSessionRegistry.currentSessionKey()
            override fun markUserChangedSession() {
                activeStreamUiBridge?.markUserChangedSession()
            }

            override fun syncActiveSessionUiState() {
                activeStreamUiBridge?.syncActiveSessionUiState()
            }

            override suspend fun updateConversationById(
                convId: String,
                fallback: Conversation?,
                transform: (Conversation) -> Conversation,
            ): Conversation? = updateConversationByIdShared(convId, fallback, transform)

            override fun mutateComposerStateFor(
                sessionKey: String,
                transform: (SessionComposerState) -> SessionComposerState,
            ): SessionComposerState =
                activeStreamUiBridge?.mutateComposerStateFor(sessionKey, transform)
                    ?: sharedSessionRegistry.mutateComposerState(sessionKey, transform)

            override fun showToast(msg: String) {
                activeStreamUiBridge?.showToast(msg)
            }

            override fun openDialog(dialog: StudioDialog?) {
                activeStreamUiBridge?.openDialog(dialog)
            }

            override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {
                sharedSessionRegistry.setActiveArtifact(sessionKey, artifact)
                activeStreamUiBridge?.setActiveArtifactFor(sessionKey, artifact)
            }

            override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {
                sharedSessionRegistry.setWorkspaceSheetOpen(sessionKey, open)
                activeStreamUiBridge?.setWorkspaceSheetOpenFor(sessionKey, open)
            }

            override fun refreshKeyPoolStatus(probe: Boolean) {
                activeStreamUiBridge?.refreshKeyPoolStatus(probe)
            }

            override fun updateSettings(next: AppSettings) {
                activeStreamUiBridge?.updateSettings(next)
            }

            override fun cancelRecording() {
                activeStreamUiBridge?.cancelRecording()
            }

            override fun activeMcpConnectors(): List<McpConnectorConfig> =
                activeStreamUiBridge?.activeMcpConnectors().orEmpty()

            override suspend fun requestMcpToolApproval(request: McpPendingApproval): Boolean =
                activeStreamUiBridge?.requestMcpToolApproval(request) ?: false
        }
    }

    internal val stopAllStreamsNotificationHandler: () -> Unit = {
        stopAllActiveStreams()
    }

    internal fun stopAllActiveStreams() {
        sharedStreamGeneration.incrementAndGet()
        val handles = sharedStreamHandles.values.toList()
        handles.forEach { handle ->
            sharedSessionRegistry.markStreamStopped(handle.conversationId)
            handle.stopImmediateHook?.invoke()
        }
        geminiEngine.cancelActiveRequests()
        daytonaClient.cancelActiveRequests()
        gitHubClient.cancelActiveRequests()
        handles.forEach { it.job?.cancel() }
        sharedStreamHandles.clear()
        StudioRepository.clearAllActiveStreaming()
        AgentForegroundService.stop(application)
    }

    private val hasShownLaunchSplash = AtomicBoolean(false)

    internal fun activeStreamCount(): Int = sharedStreamHandles.size

    internal fun consumeShouldShowLaunchSplash(isFreshActivityLaunch: Boolean): Boolean {
        if (!isFreshActivityLaunch) return false
        if (activeStreamCount() > 0) {
            hasShownLaunchSplash.set(true)
            return false
        }
        return hasShownLaunchSplash.compareAndSet(false, true)
    }

    internal fun resetLaunchSplashFlagForTesting() {
        hasShownLaunchSplash.set(false)
    }

    val keyPoolManager: KeyPoolCooldownManager by lazy {
        KeyPoolCooldownManager(
            settingsStore = settingsStore,
            httpClient = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.KEYPOOL))
                .build(),
        )
    }

    val gitHubClient: GitHubClient by lazy {
        GitHubClient(
            httpClient = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.GIT))
                .build(),
        )
    }

    val daytonaClient: DaytonaClient by lazy {
        DaytonaClient(
            httpClient = OkHttpClient.Builder()
                .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(260, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.DAYTONA))
                .build(),
        )
    }

    val mcpClient: McpStreamableHttpClient by lazy {
        McpStreamableHttpClient(
            httpClient = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.MCP))
                .build(),
        )
    }

    val geminiEngine: GeminiEngine by lazy {
        GeminiEngine(
            keyPoolManager = keyPoolManager,
            gitHubClient = gitHubClient,
            daytonaClient = daytonaClient,
            streamClient = OkHttpClient.Builder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.CHAT))
                .build(),
            quickClient = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.CHAT))
                .build(),
            mcpClient = mcpClient,
        )
    }

    val liveOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket stays open indefinitely
            .writeTimeout(25, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .addInterceptor(universalTracker.createHttpInterceptor(com.adamstudio.workspace.data.model.TrackerFeature.LIVE))
            .build()
    }

    val geminiLiveClient: GeminiLiveClient by lazy {
        GeminiLiveClient(liveOkHttpClient)
    }

    val liveWebRtcSignalingClient: GeminiLiveWebRtcSignalingClient by lazy {
        GeminiLiveWebRtcSignalingClient(liveOkHttpClient)
    }

    val geminiLiveWebRtcClient: GeminiLiveWebRtcClient by lazy {
        GeminiLiveWebRtcClient(application, liveWebRtcSignalingClient)
    }

    fun createWavRecorder(): WavAudioRecorder = WavAudioRecorder()

    fun createSpeechHelper(): AndroidSpeechHelper = AndroidSpeechHelper(application)

    fun createTtsController(): StudioTtsController = StudioTtsController(application)

    fun createLiveAudioEngine(): LiveDuplexAudioEngine = LiveDuplexAudioEngine(application)

    fun createLiveOverlayController(): com.adamstudio.workspace.service.LiveOverlayController =
        com.adamstudio.workspace.service.LiveOverlayController(application)

    internal fun createLiveActionExecutor(
        memoryStore: JarvisMemoryStore = jarvisMemoryStore,
        onMemoryStoreChanged: () -> Unit = {},
        workspaceDelegateProvider: (() -> LiveWorkspaceDelegate?)? = null,
        harnessRuntimeProvider: (() -> com.adamstudio.workspace.harness.core.HarnessRuntime?)? = null,
        settingsProvider: (() -> AppSettings)? = null,
        liveSettingsSnapshotProvider: (() -> com.adamstudio.workspace.harness.live.LiveToggleSnapshot)? = null,
    ): com.adamstudio.workspace.service.LiveDeviceActionExecutor =
        com.adamstudio.workspace.service.LiveDeviceActionExecutor(
            context = application,
            memoryStore = memoryStore,
            onMemoryStoreChanged = onMemoryStoreChanged,
            workspaceDelegateProvider = workspaceDelegateProvider,
            harnessRuntimeProvider = harnessRuntimeProvider,
            settingsProvider = settingsProvider,
            liveSettingsSnapshotProvider = liveSettingsSnapshotProvider,
            httpClient = liveOkHttpClient,
        )

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun getInstance(application: Application): AppContainer {
            return instance ?: synchronized(this) {
                instance ?: AppContainer(application.applicationContext as? Application ?: application).also {
                    instance = it
                }
            }
        }
    }
}
