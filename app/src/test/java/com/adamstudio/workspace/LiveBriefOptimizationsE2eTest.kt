package com.adamstudio.workspace

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveWorkspaceBridge
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveBriefOptimizationsE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `audio buffer tuning and reconnect backoff helpers enforce low latency and bounds`() {
        assertEquals(640, LiveDuplexAudioEngine.computePcmChunkSizeBytes(16_000, 20))
        assertEquals(960, LiveDuplexAudioEngine.computePcmChunkSizeBytes(16_000, 30))
        assertEquals(960, LiveDuplexAudioEngine.computePcmChunkSizeBytes(24_000, 20))
        assertEquals(3200, LiveDuplexAudioEngine.computePlaybackBufferBytes(0, 16_000))
        assertEquals(8192, LiveDuplexAudioEngine.computePlaybackBufferBytes(4096, 24_000))

        assertEquals(500L, GeminiLiveClient.computeBackoffDelayMs(0))
        assertEquals(1_000L, GeminiLiveClient.computeBackoffDelayMs(1))
        assertEquals(2_000L, GeminiLiveClient.computeBackoffDelayMs(2))
        assertEquals(4_000L, GeminiLiveClient.computeBackoffDelayMs(3))
        assertEquals(8_000L, GeminiLiveClient.computeBackoffDelayMs(4))
        assertEquals(8_000L, GeminiLiveClient.computeBackoffDelayMs(10))

        assertTrue(GeminiLiveClient.isTransientFailure(429, "quota exceeded"))
        assertTrue(GeminiLiveClient.isTransientFailure(503, "overloaded"))
        assertTrue(GeminiLiveClient.isTransientFailure(408, "request timeout"))
        assertTrue(GeminiLiveClient.isTransientFailure(null, "Koneksi WebSocket terputus"))
        assertTrue(GeminiLiveClient.isTransientFailure(null, "Socket reset by peer"))
        assertFalse(GeminiLiveClient.isTransientFailure(400, "malformed request"))
        assertFalse(GeminiLiveClient.isTransientFailure(401, "invalid api key"))
        assertFalse(GeminiLiveClient.isTransientFailure(403, "permission denied"))
        assertFalse(GeminiLiveClient.isTransientFailure(null, "Invalid API key provided"))
        assertFalse(GeminiLiveClient.isTransientFailure(null, "billing disabled"))
    }

    @Test
    fun `adaptive screen share intervals relax on static screens and low bandwidth networks`() {
        val active = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = 500L,
            baseKeepaliveMs = 900L,
            consecutiveStaticFrames = 0,
            isLowBandwidth = false,
        )
        assertEquals(500L, active.minIntervalMs)
        assertEquals(900L, active.keepaliveMs)

        val staticWarm = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = 500L,
            baseKeepaliveMs = 900L,
            consecutiveStaticFrames = 3,
            isLowBandwidth = false,
        )
        assertEquals(500L, staticWarm.minIntervalMs)
        assertEquals(1_500L, staticWarm.keepaliveMs)

        val staticDeep = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = 500L,
            baseKeepaliveMs = 900L,
            consecutiveStaticFrames = 6,
            isLowBandwidth = false,
        )
        assertEquals(2_200L, staticDeep.keepaliveMs)

        val lowBw = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = 500L,
            baseKeepaliveMs = 900L,
            consecutiveStaticFrames = 6,
            isLowBandwidth = true,
        )
        assertEquals(1_000L, lowBw.minIntervalMs)
        assertEquals(4_000L, lowBw.keepaliveMs)
    }

    @Test
    fun `workspace telemetry injects compact active project summary only when workspace bridge is enabled`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val ws = VirtualWorkspace(
                projectId = "proj-live-1",
                entryPath = "src/App.tsx",
                activePath = "src/pages/Home.tsx",
                files = mapOf(
                    "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App() {}", "tsx"),
                    "src/pages/Home.tsx" to WorkspaceFile("src/pages/Home.tsx", "export const Home = () => null", "tsx"),
                ),
                lastBuildError = "TS2304: Cannot find name 'foo'",
            )
            val conv = Conversation(
                id = "conv-live-1",
                title = "Portal Analitik Adam",
                model = "gemini-3.8-flash",
                builderMode = BuilderMode.EMERGENT,
                workspace = ws,
            )
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyOne123456",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                    liveWorkspaceBridgeEnabled = true,
                ),
            )
            val host = FakeHost(app, scope, settingsFlow, activeConv = conv)
            val bridge = LiveWorkspaceBridge(
                host = host,
                isConversationStreaming = { true },
                onStartTaskInProject = { _, _, _ -> },
                onSteerRunningProject = { _, _ -> false },
            )
            val telemetry = bridge.buildLiveTelemetryContext()
            assertTrue(telemetry.contains("Portal Analitik Adam"))
            assertTrue(telemetry.contains("src/pages/Home.tsx"))
            assertTrue(telemetry.contains("TS2304"))
            assertTrue(telemetry.contains("streaming=ACTIVE"))

            val fakeWs = FakeLiveClient()
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = TrackingAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                workspaceTelemetryProvider = { bridge.buildLiveTelemetryContext() },
                reconnectDelayProvider = { 0L },
            )

            coordinator.startLiveSession()
            awaitTrue { fakeWs.connectCount == 1 }
            assertTrue(fakeWs.configs.last().systemInstruction.contains("ACTIVE ADAM STUDIO WORKSPACE TELEMETRY:"))
            assertTrue(fakeWs.configs.last().systemInstruction.contains("src/pages/Home.tsx"))
            coordinator.stopLiveSession()

            // When workspace bridge is disabled, telemetry must NOT be injected.
            settingsFlow.value = settingsFlow.value.copy(liveWorkspaceBridgeEnabled = false)
            coordinator.startLiveSession()
            awaitTrue { fakeWs.connectCount == 2 }
            assertFalse(fakeWs.configs.last().systemInstruction.contains("ACTIVE ADAM STUDIO WORKSPACE TELEMETRY:"))

            val promptWithTelemetry = LivePromptCatalog.buildSystemInstruction(
                personaStyle = LivePersonaStyle.JARVIS_ADAM,
                workspaceTelemetryContext = telemetry,
            )
            assertTrue(promptWithTelemetry.contains("TS2304"))
            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `coordinator auto-reconnects transient drops, rotates key on mid-session 429, adapts bandwidth, and syncs barge-in`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyAlpha111111, AIzaKeyBeta222222",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                ),
            )
            val host = FakeHost(app, scope, settingsFlow)
            val fakeWs = FakeLiveClient()
            val fakeAudio = TrackingAudioEngine(app)
            val recordedBackoffAttempts = mutableListOf<Int>()
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = fakeAudio,
                overlayController = NoOpOverlay(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                reconnectDelayProvider = { attempt ->
                    recordedBackoffAttempts.add(attempt)
                    0L
                },
            )

            coordinator.startLiveSession()
            awaitTrue { fakeWs.connectCount == 1 }
            fakeWs.callbacksHistory.last().onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1. Telemetry speaking -> interrupted resets speaking & interrupts audio playback cleanly.
            fakeWs.callbacksHistory.last().onTelemetry(micSentDelta = 1, speakerReceivedDelta = 2, isModelSpeaking = true)
            assertTrue(coordinator.uiState.value.isModelSpeaking)
            assertTrue(coordinator.uiState.value.statusMessage.contains("berbicara"))
            fakeWs.callbacksHistory.last().onInterrupted()
            assertFalse(coordinator.uiState.value.isModelSpeaking)
            assertTrue(fakeAudio.interruptCount >= 1)
            assertTrue(coordinator.uiState.value.statusMessage.contains("Mendengarkan"))

            // 2. WebRTC quality updates drive LiveScreenShareBridge.isLowBandwidthMode cleanly.
            fakeWs.callbacksHistory.last().onWebRtcQuality(LiveWebRtcQualityStats(quality = LiveNetworkQuality.POOR))
            assertTrue(LiveScreenShareBridge.isLowBandwidthMode.value)
            fakeWs.callbacksHistory.last().onWebRtcQuality(LiveWebRtcQualityStats(quality = LiveNetworkQuality.GOOD))
            assertFalse(LiveScreenShareBridge.isLowBandwidthMode.value)

            // 3. Unexpected non-1000 close mid-session triggers backoff reconnect & keeps session alive.
            fakeWs.callbacksHistory.last().onClosed(1006, "network drop")
            awaitTrue { fakeWs.connectCount == 2 }
            assertEquals(listOf(0), recordedBackoffAttempts)
            fakeWs.callbacksHistory.last().onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 4. Mid-session 429 rotates away from Alpha to Beta and recovers.
            val keyBefore429 = fakeWs.apiKeys.last()
            fakeWs.callbacksHistory.last().onFailure("quota exceeded", 429)
            awaitTrue { fakeWs.connectCount == 3 }
            assertTrue(keyBefore429 != fakeWs.apiKeys.last())
            fakeWs.callbacksHistory.last().onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 5. Repeated transient drops eventually exhaust retries and expose honest ERROR state.
            repeat(GeminiLiveClient.MAX_TRANSIENT_RETRIES) {
                val expectedNext = fakeWs.connectCount + 1
                fakeWs.callbacksHistory.last().onFailure("connection reset", 503)
                awaitTrue { fakeWs.connectCount == expectedNext }
                // Mark setup complete only after testing retry exhaustion sequence without resetting counter.
            }
            // One final failure without setup succeeds -> ERROR state.
            fakeWs.callbacksHistory.last().onFailure("connection reset", 503)
            assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
            assertTrue(coordinator.uiState.value.errorMessage.orEmpty().contains("503"))
            assertFalse(LiveScreenShareBridge.isLowBandwidthMode.value)

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `LiveSessionSheet renders retry banner on error, hides it when key missing, and syncs BICARA badge`() {
        var retryClicks = 0
        val errorState = MutableStateFlow(
            LiveSessionUiState(
                connectionState = LiveConnectionState.ERROR,
                errorMessage = "Koneksi media terputus (HTTP 503)",
            ),
        )
        val hasKey = MutableStateFlow(true)

        composeRule.setContent {
            val state by errorState.collectAsState()
            val keyAvailable by hasKey.collectAsState()
            AdamStudioTheme {
                LiveSessionSheet(
                    state = state,
                    hasApiKey = keyAvailable,
                    onMinimize = {},
                    onStartLive = { retryClicks += 1 },
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_error_retry_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("live_retry_session_button").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)

        // When AI is speaking during LIVE, status badge syncs to BICARA.
        composeRule.runOnIdle {
            errorState.value = LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isModelSpeaking = true,
                statusMessage = "LIVE · AI sedang berbicara…",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("BICARA · 0:00").assertIsDisplayed()

        // When API key is missing, missing-key banner shows instead of error retry banner.
        composeRule.runOnIdle {
            hasKey.value = false
            errorState.value = LiveSessionUiState(
                connectionState = LiveConnectionState.ERROR,
                errorMessage = "Tambahkan Gemini API Key di Pengaturan terlebih dahulu.",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_missing_key_banner").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("live_error_retry_banner").fetchSemanticsNodes().size)
    }

    private fun awaitTrue(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    private class FakeLiveClient : GeminiLiveClient(OkHttpClient()) {
        var connectCount = 0
        val apiKeys = mutableListOf<String>()
        val configs = mutableListOf<LiveSessionConfig>()
        val callbacksHistory = mutableListOf<GeminiLiveCallbacks>()
        private var connected = false

        override val isConnected: Boolean get() = connected

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCount += 1
            connected = true
            apiKeys.add(apiKey)
            configs.add(config)
            callbacksHistory.add(callbacks)
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = connected
        override fun disconnect() {
            connected = false
        }
    }

    private class TrackingAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        var interruptCount = 0
        override fun currentRouteLabel(): String = "Speaker"
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun interruptPlayback() {
            interruptCount += 1
        }
        override fun stop() {}
    }

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        override val settings: MutableStateFlow<AppSettings>,
        activeConv: Conversation? = null,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: com.adamstudio.workspace.data.local.StudioRepository get() = error("unused")
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks = ConcurrentHashMap<String, Mutex>()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(listOfNotNull(activeConv))
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(activeConv)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(activeConv?.id)
        override val activeModelId: StateFlow<String> = MutableStateFlow("gemini-3.8-flash")
        override fun currentSessionKey(): String = activeConversationId.value ?: "new"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(
            convId: String,
            fallback: Conversation?,
            transform: (Conversation) -> Conversation,
        ): Conversation? = null
        override fun mutateComposerStateFor(
            sessionKey: String,
            transform: (SessionComposerState) -> SessionComposerState,
        ): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) {
            settings.value = next
        }
        override fun cancelRecording() {}
    }
}
