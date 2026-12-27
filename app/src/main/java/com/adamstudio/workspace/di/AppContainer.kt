package com.adamstudio.workspace.di

import android.app.Application
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
import com.adamstudio.workspace.data.local.McpConnectorStore
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.McpStreamableHttpClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Lightweight manual dependency-injection container for Adam Studio.
 *
 * Shared infrastructure singletons (database, repository, encrypted settings store,
 * network clients, and Gemini engine) are lazily constructed once per process, while
 * ViewModel-scoped session helpers (audio controllers) are created via factory methods
 * so each ViewModel cleanly owns their lifecycle.
 */
class AppContainer(val application: Application) {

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

    val keyPoolManager: KeyPoolCooldownManager by lazy {
        KeyPoolCooldownManager(settingsStore)
    }

    val gitHubClient: GitHubClient by lazy {
        GitHubClient()
    }

    val daytonaClient: DaytonaClient by lazy {
        DaytonaClient()
    }

    val mcpClient: McpStreamableHttpClient by lazy {
        McpStreamableHttpClient()
    }

    val geminiEngine: GeminiEngine by lazy {
        GeminiEngine(keyPoolManager, gitHubClient, daytonaClient, mcpClient = mcpClient)
    }

    val liveOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket stays open indefinitely
            .writeTimeout(25, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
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

    fun createLiveActionExecutor(): com.adamstudio.workspace.service.LiveDeviceActionExecutor =
        com.adamstudio.workspace.service.LiveDeviceActionExecutor(application)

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
