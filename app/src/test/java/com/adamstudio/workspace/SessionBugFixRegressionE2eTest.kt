package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePendingActionApproval
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class SessionBugFixRegressionE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val overlaysToHide = mutableListOf<LiveOverlayController>()

    @After
    fun tearDown() {
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        overlaysToHide.forEach { it.hide() }
        overlaysToHide.clear()
        looper.idle()
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.onProjectionStoppedBySystem = null
        LiveScreenShareBridge.onStopRequestedFromNotification = null
        LiveScreenShareBridge.onCaptureError = null
    }

    @Test
    fun `GeminiLiveWebRtcClient guards communication route fallback and disconnected sends safely`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val am = app.getSystemService(AudioManager::class.java)!!
        val client = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))

        // Disconnected send guards must return false without throwing
        assertFalse(client.sendScreenFrameArgb(IntArray(4), 2, 2, 1L))
        assertFalse(client.sendScreenFrameJpeg(ByteArray(32)))
        assertFalse(client.sendToolResponse("call_1", "open_app", JSONObject().put("ok", true)))

        // Verify fallback to USAGE_MEDIA (voice call volume 0) keeps usingCommunicationRoute = false
        // so reapplyCommunicationDeviceRoute() cannot clobber AudioManager.mode back to MODE_IN_COMMUNICATION.
        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 0, 0)
        am.mode = AudioManager.MODE_NORMAL

        val activeAudioModeField = GeminiLiveWebRtcClient::class.java.getDeclaredField("activeAudioMode").apply { isAccessible = true }
        val usingCommField = GeminiLiveWebRtcClient::class.java.getDeclaredField("usingCommunicationRoute").apply { isAccessible = true }
        val configAudioMethod = GeminiLiveWebRtcClient::class.java.getDeclaredMethod("configureAudioRouting").apply { isAccessible = true }
        val reapplyMethod = GeminiLiveWebRtcClient::class.java.getDeclaredMethod("reapplyCommunicationDeviceRoute", AudioManager::class.java).apply { isAccessible = true }

        activeAudioModeField.set(client, LiveWebRtcAudioMode.COMMUNICATION)
        configAudioMethod.invoke(client)
        assertFalse("Fallback to USAGE_MEDIA must keep usingCommunicationRoute=false", usingCommField.getBoolean(client))

        am.mode = AudioManager.MODE_NORMAL
        reapplyMethod.invoke(client, am)
        assertEquals(AudioManager.MODE_NORMAL, am.mode)

        // MEDIA_ANTI_GATE also keeps usingCommunicationRoute=false
        activeAudioModeField.set(client, LiveWebRtcAudioMode.MEDIA_ANTI_GATE)
        configAudioMethod.invoke(client)
        assertFalse(usingCommField.getBoolean(client))
        assertEquals("Media", client.currentRouteLabel())

        // Disconnect resets routing flag and label cleanly
        client.disconnect()
        assertFalse(usingCommField.getBoolean(client))
        assertEquals("Speaker", client.currentRouteLabel())
    }

    @Test
    fun `GeminiLiveWebRtcClient speech onset and tool response video throttle respects antiClip toggle`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val client = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))

        val antiClipField = GeminiLiveWebRtcClient::class.java.getDeclaredField("activeAntiClipEnabled").apply { isAccessible = true }
        val speechOnsetField = GeminiLiveWebRtcClient::class.java.getDeclaredField("lastSpeechOnsetMs").apply { isAccessible = true }
        val toolRespField = GeminiLiveWebRtcClient::class.java.getDeclaredField("lastToolResponseMs").apply { isAccessible = true }
        val shouldThrottleMethod = GeminiLiveWebRtcClient::class.java.getDeclaredMethod("shouldThrottleVideoNow").apply { isAccessible = true }

        val now = System.currentTimeMillis()
        antiClipField.setBoolean(client, true)
        speechOnsetField.setLong(client, now)
        toolRespField.setLong(client, 0L)
        assertTrue(shouldThrottleMethod.invoke(client) as Boolean)

        speechOnsetField.setLong(client, 0L)
        toolRespField.setLong(client, now)
        assertTrue(shouldThrottleMethod.invoke(client) as Boolean)

        // Disabled anti-clip must not throttle frames
        antiClipField.setBoolean(client, false)
        assertFalse(shouldThrottleMethod.invoke(client) as Boolean)

        // Expired window must not throttle frames even when anti-clip is enabled
        antiClipField.setBoolean(client, true)
        toolRespField.setLong(client, now - 10_000L)
        assertFalse(shouldThrottleMethod.invoke(client) as Boolean)
    }

    @Test
    fun `LiveOverlayController handles approval text variants auto-expand lifecycle and screen button label`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = true
        }
        overlaysToHide += controller
        val looper = Shadows.shadowOf(Looper.getMainLooper())

        fun attachedViews(): List<View> {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViews = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            return (mViews.get(instance) as List<View>).toList()
        }

        fun findTextView(root: View, text: String): TextView? {
            if (root is TextView && root.text?.toString() == text) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    findTextView(root.getChildAt(i), text)?.let { return it }
                }
            }
            return null
        }

        // Initial non-sharing state starts collapsed and shows "Layar" label
        controller.showOrUpdate(LiveSessionUiState(connectionState = LiveConnectionState.LIVE, isScreenSharing = false))
        looper.idle()
        assertFalse(controller.isExpandedForTest())
        assertTrue(attachedViews().any { findTextView(it, "Layar") != null })

        // Approval 1 with both summary & reason auto-expands and formats "Summary: Reason"
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isScreenSharing = true,
                pendingActionApproval = LivePendingActionApproval("a1", "tap_node", "Kirim", "Konfirmasi kirim?"),
            ),
        )
        looper.idle()
        assertTrue(controller.isExpandedForTest())
        assertTrue(attachedViews().any { findTextView(it, "Kirim: Konfirmasi kirim?") != null })
        assertTrue(attachedViews().any { findTextView(it, "Jeda") != null })

        // Approval 2 with blank reason shows only summary (no trailing ": ")
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isScreenSharing = true,
                pendingActionApproval = LivePendingActionApproval("a2", "tap_node", "Hapus item", "   "),
            ),
        )
        looper.idle()
        assertTrue(attachedViews().any { findTextView(it, "Hapus item") != null })

        // Approval 3 with blank summary shows only reason (no leading ": ")
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isScreenSharing = true,
                pendingActionApproval = LivePendingActionApproval("a3", "tap_node", "", "Hanya alasan"),
            ),
        )
        looper.idle()
        assertTrue(attachedViews().any { findTextView(it, "Hanya alasan") != null })

        // Clearing approval auto-collapses because expansion was triggered by approval
        controller.showOrUpdate(LiveSessionUiState(connectionState = LiveConnectionState.LIVE, isScreenSharing = true))
        looper.idle()
        assertFalse(controller.isExpandedForTest())
    }

    @Test
    fun `LiveSessionSheet handles Back while settings open new transcript arrival and degraded WebRTC banner switch`() {
        val stateHolder = mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBRTC,
                webRtcQuality = LiveNetworkQuality.POOR,
                webRtcPacketsLost = 9,
                webRtcJitterMs = 74,
            ),
        )
        var minimizeCalls = 0
        var switchedToWs = 0
        var backDispatcher: OnBackPressedDispatcher? = null

        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AdamStudioTheme {
                LiveSessionSheet(
                    state = stateHolder.value,
                    hasApiKey = true,
                    onMinimize = { minimizeCalls += 1 },
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { false },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onSwitchToWebSocket = { switchedToWs += 1 },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        // Degraded WebRTC banner tap triggers switch callback
        composeRule.onNodeWithTag("live_webrtc_quality_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("live_switch_to_websocket_banner_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, switchedToWs)

        // Open settings panel, emit new transcript while settings panel is open (must not crash unattached LazyColumn), then press Back
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            stateHolder.value = stateHolder.value.copy(
                transcripts = listOf(LiveTranscriptEntry("t1", "assistant", "Halo saat pengaturan terbuka")),
            )
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertEquals(0, minimizeCalls)
        composeRule.onNodeWithText("Halo saat pengaturan terbuka").assertIsDisplayed()

        // Second Back from main Live sheet invokes onMinimize
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertEquals(1, minimizeCalls)
    }

    @Test
    fun `coordinator supports ERROR state WebRTC edits RECONNECTING switch to WebSocket and ignores stale close`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .allowMainThreadQueries()
            .build()
        try {
            val host = TestCoordinatorHost(
                application = app,
                scope = scope,
                db = db,
                initialSettings = AppSettings(
                    apiKey = "AIzaTestKey",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                    liveWebRtcAntiClipEnabled = true,
                ),
            )
            val webRtcTransport = FakeTransport(ownsAudioPipeline = true, supportsRawVideoTrack = true, supportsTextInput = false)
            val wsTransport = FakeTransport(ownsAudioPipeline = false, supportsRawVideoTrack = false, supportsTextInput = true)
            val liveClient = object : GeminiLiveClient(OkHttpClient()) {
                override val isConnected: Boolean get() = wsTransport.isConnected
                override val supportsTextInput: Boolean get() = true
                override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) =
                    wsTransport.connect(geminiBaseUrl, apiKey, config, callbacks)
                override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
                override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
                override fun sendTextMessage(text: String): Boolean = true
                override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
                override fun disconnect() = wsTransport.disconnect()
            }
            val overlay = object : LiveOverlayController(app) {
                override fun canDrawOverlays(): Boolean = false
            }
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
                liveClient = liveClient,
                audioEngine = NoOpAudioEngine(app),
                webRtcClient = webRtcTransport,
                overlayController = overlay,
                actionExecutor = NoOpActionExecutor(app),
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            // 1. Missing API key puts coordinator in ERROR; WebRTC settings must still update immediately in ERROR
            host.updateSettings(host.settings.value.copy(apiKey = ""))
            coordinator.startLiveSession(projectionResult = -1 to Intent())
            assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
            coordinator.setWebRtcAudioMode(LiveWebRtcAudioMode.MEDIA_ANTI_GATE)
            coordinator.setWebRtcAntiClipEnabled(false)
            assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, coordinator.uiState.value.webRtcAudioMode)
            assertFalse(coordinator.uiState.value.webRtcAntiClipEnabled)

            // 2. Restore key, start WebRTC, transition to RECONNECTING with POOR quality, then switch to WebSocket
            host.updateSettings(host.settings.value.copy(apiKey = "AIzaTestKey"))
            coordinator.startLiveSession()
            val webRtcDeadline = System.currentTimeMillis() + 3_000L
            while (webRtcTransport.lastCallbacks == null && System.currentTimeMillis() < webRtcDeadline) {
                runCurrent()
                Thread.sleep(10)
            }
            val staleWebRtcCb = webRtcTransport.lastCallbacks!!
            staleWebRtcCb.onSetupComplete()
            staleWebRtcCb.onWebRtcQuality(LiveWebRtcQualityStats(packetsLost = 15, jitterMs = 95, quality = LiveNetworkQuality.POOR))
            staleWebRtcCb.onConnectionReconnecting("Jaringan tidak stabil")
            runCurrent()
            assertEquals(LiveConnectionState.RECONNECTING, coordinator.uiState.value.connectionState)
            assertEquals(LiveNetworkQuality.POOR, coordinator.uiState.value.webRtcQuality)

            coordinator.switchToWebSocketAndReconnect()
            // Stale onClosed(1000) from old WebRTC transport must NOT kill the WebSocket reconnect
            staleWebRtcCb.onClosed(1000, "old_webrtc_closed")
            advanceTimeBy(450L)
            val wsDeadline = System.currentTimeMillis() + 3_000L
            while (wsTransport.lastCallbacks == null && System.currentTimeMillis() < wsDeadline) {
                runCurrent()
                Thread.sleep(10)
            }
            assertNotNull(wsTransport.lastCallbacks)
            assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveNetworkQuality.UNKNOWN, coordinator.uiState.value.webRtcQuality)
            assertEquals(0, coordinator.uiState.value.webRtcPacketsLost)

            wsTransport.lastCallbacks!!.onSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            coordinator.release()
            assertNull(overlay.onStopScreenShare)
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class FakeTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsRawVideoTrack: Boolean,
        override val supportsTextInput: Boolean,
    ) : LiveSessionTransport {
        override var isConnected: Boolean = false
        var lastCallbacks: GeminiLiveCallbacks? = null
        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            isConnected = true
            lastCallbacks = callbacks
        }
        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsTextInput
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
        override fun disconnect() { isConnected = false }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
        override fun stop() {}
        override fun interruptPlayback() {}
        override fun setMicMuted(muted: Boolean) {}
    }

    private class NoOpActionExecutor(app: Application) : LiveDeviceActionExecutor(app) {
        override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult =
            LiveActionExecutionResult("OK", JSONObject().put("ok", true))
    }

    private class TestCoordinatorHost(
        override val application: Application,
        override val scope: CoroutineScope,
        db: StudioDatabase,
        initialSettings: AppSettings,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val repository: StudioRepository = StudioRepository(db.conversationDao())
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        private val _settings = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings> = _settings.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)
        override fun currentSessionKey(): String = "test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = SessionComposerState()
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { _settings.value = next }
        override fun cancelRecording() {}
    }
}
