package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFinalVerificationComprehensiveE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
    }

    @Test
    fun `final 1 - collectClickableCandidates filters system status bar and occluded background nodes while keeping foreground modal buttons`() {
        @Suppress("DEPRECATION")
        val statusRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.systemui"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            isClickable = true
            contentDescription = "Jam 22.59"
            setBoundsInScreen(Rect(0, 0, 1080, 90))
        }
        @Suppress("DEPRECATION")
        val appRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
        }
        @Suppress("DEPRECATION")
        val hiddenBgBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.Button"
            text = "Tab Belakang"
            isVisibleToUser = true
            isClickable = true
            setBoundsInScreen(Rect(200, 1000, 880, 1200))
        }
        @Suppress("DEPRECATION")
        val modalContainer = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.FrameLayout"
            viewIdResourceName = "com.android.chrome:id/bottom_sheet"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 800, 1080, 2200))
        }
        @Suppress("DEPRECATION")
        val modalSaveBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.Button"
            text = "Simpan"
            isVisibleToUser = true
            isClickable = true
            setBoundsInScreen(Rect(200, 1000, 880, 1200))
        }
        Shadows.shadowOf(modalContainer).addChild(modalSaveBtn)
        Shadows.shadowOf(appRoot).addChild(hiddenBgBtn)
        Shadows.shadowOf(appRoot).addChild(modalContainer)

        val spy = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(appRoot to "app", statusRoot to "system")

            override fun resolveActiveDisplayMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )

            fun exposeClickableCandidates(): List<LiveGeometryGuard.ClickableCandidate> =
                collectClickableCandidates(1080, 2400)
        }

        val candidates = spy.exposeClickableCandidates()
        val labels = candidates.map { it.label }
        assertFalse("Status bar node must be filtered out, got $labels", labels.any { it.contains("Jam") })
        assertFalse("Occluded background node behind bottom_sheet must be filtered out, got $labels", labels.contains("Tab Belakang"))
        assertTrue("Foreground modal Simpan button must remain clickable candidate, got $labels", labels.contains("Simpan"))
    }

    @Test
    fun `final 2 - findBestMatchingNodeAcrossWindows avoids browser chrome and keeps WebView Simpan unoccluded with navigation landmark and tiny overlay`() {
        @Suppress("DEPRECATION")
        val tinyOverlayRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            // ~0.4% screen area (100x100 on 1080x2400) -> MUST NOT act as click-blocking popup backdrop
            setBoundsInScreen(Rect(840, 1380, 940, 1480))
        }
        @Suppress("DEPRECATION")
        val appRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
        }
        @Suppress("DEPRECATION")
        val omnibox = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.EditText"
            viewIdResourceName = "com.android.chrome:id/url_bar"
            text = "https://id.pinterest.com/pin/123"
            isVisibleToUser = true
            isClickable = true
            isEditable = true
            setBoundsInScreen(Rect(120, 100, 960, 220))
        }
        @Suppress("DEPRECATION")
        val chromeSimpan = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.ImageButton"
            viewIdResourceName = "com.android.chrome:id/toolbar_save"
            contentDescription = "Simpan"
            isVisibleToUser = true
            isClickable = true
            setBoundsInScreen(Rect(880, 100, 1040, 220))
        }
        @Suppress("DEPRECATION")
        val webView = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.webkit.WebView"
            isVisibleToUser = true
            extras.putCharSequence("AccessibilityNodeInfo.roleDescription", "navigation")
            setBoundsInScreen(Rect(0, 240, 1080, 2320))
        }
        @Suppress("DEPRECATION")
        val webSimpan = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.chrome"
            className = "android.widget.Button"
            text = "Simpan"
            isVisibleToUser = true
            isClickable = true
            setBoundsInScreen(Rect(760, 1360, 1000, 1490))
        }
        Shadows.shadowOf(webView).addChild(webSimpan)
        val shadowApp = Shadows.shadowOf(appRoot)
        shadowApp.addChild(omnibox)
        shadowApp.addChild(chromeSimpan)
        shadowApp.addChild(webView)

        val spy = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(tinyOverlayRoot to "app", appRoot to "app")

            override fun resolveActiveDisplayMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )
        }

        val matched = spy.findBestMatchingNodeAcrossWindows("simpan")
        assertNotNull("WebView Simpan button must be found", matched)
        val matchedBounds = Rect().also { matched!!.getBoundsInScreen(it) }
        assertTrue(
            "Expected WebView Simpan (centerY ~ 1425) instead of browser chrome Simpan (centerY ~ 160), got $matchedBounds",
            matchedBounds.centerY() > 1000,
        )
    }

    @Test
    fun `final 3 - LiveFastCommandRouter small scroll still deduplicates delayed cloud swipe_scroll and handles Indonesian variants`() {
        val dedup = LiveFastCommandRouter.FastPathDeduplicator()
        val matchSmall = LiveFastCommandRouter.match(
            rawTranscript = "scroll bawah dikit aja",
            standbySnapshot = null,
            nowMs = 1_000L,
            isInterim = false,
        )
        assertNotNull(matchSmall)
        assertEquals("down", matchSmall!!.targetKey)
        assertEquals("small", JSONObject(matchSmall.argsJson).getString("amount"))

        dedup.recordExecution(
            canonicalTool = matchSmall.toolName,
            targetKey = matchSmall.targetKey,
            nowMs = 1_000L,
            utterance = "scroll bawah dikit aja",
        )
        assertTrue(
            "Delayed cloud swipe_scroll(direction=down) must be deduplicated cleanly",
            dedup.shouldDeduplicate(
                canonicalTool = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                argsJson = JSONObject().put("direction", "down").put("amount", "small"),
                nowMs = 1_800L,
                activeUtterance = "scroll bawah dikit aja",
            ),
        )
        assertFalse(
            "Opposite direction swipe_scroll(direction=up) must NOT be deduplicated",
            dedup.shouldDeduplicate(
                canonicalTool = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                argsJson = JSONObject().put("direction", "up").put("amount", "small"),
                nowMs = 1_800L,
                activeUtterance = "gulir ke atas sedikit",
            ),
        )

        // Physical thumb gesture: "geser ke atas" (swipe finger up) scrolls content down.
        val slowSwipeUp = LiveFastCommandRouter.match("geser ke atas pelan", null, nowMs = 2_000L, isInterim = false)
        assertNotNull(slowSwipeUp)
        assertEquals("down", JSONObject(slowSwipeUp!!.argsJson).getString("direction"))
        assertEquals("small", JSONObject(slowSwipeUp.argsJson).getString("amount"))

        val slowScrollUp = LiveFastCommandRouter.match("scroll ke atas sedikit", null, nowMs = 2_100L, isInterim = false)
        assertNotNull(slowScrollUp)
        assertEquals("up", JSONObject(slowScrollUp!!.argsJson).getString("direction"))
        assertEquals("small", JSONObject(slowScrollUp.argsJson).getString("amount"))
    }

    @Test
    fun `final 4 - coordinator keeps Turn 2 non-tap isolation, protects delayed tap_screen with retained intent, and releases single-step latch when actionEffectDetected is false`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val host = FinalVerifHost(
            app,
            scope,
            AppSettings(
                apiKey = "AIzaFinalVerifyKey",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveAutoOverlay = false,
                livePersonaStyle = LivePersonaStyle.CASUAL_ADAM,
            ),
        )
        val wsClient = FinalVerifWsClient()
        val observedUtterances = mutableListOf<Pair<String, String>>()
        var tapEffectFlag = false

        val fakeExecutor = object : LiveDeviceActionExecutor(app, settleDelayFn = {}, onRequestImmediateFrame = {}) {
            override suspend fun execute(toolName: String, rawArgsJson: String): com.adamstudio.workspace.service.LiveActionExecutionResult {
                observedUtterances.add(toolName to activeUserUtterance)
                val json = if (toolName == "tap_screen") {
                    JSONObject().put("ok", true).put("actionEffectDetected", tapEffectFlag).put("matched", "Item")
                } else {
                    JSONObject().put("ok", true)
                }
                return com.adamstudio.workspace.service.LiveActionExecutionResult(toolName, json)
            }
        }

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = FinalVerifAudioEngine(),
            webRtcClient = FinalVerifRtcTransport(),
            overlayController = FinalVerifOverlayController(app),
            actionExecutor = fakeExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            coordinator.startLiveSession()
            runCurrent()
            wsClient.markReady()
            runCurrent()

            // Turn 1: user gives image intent -> onTurnComplete clears executor.activeUserUtterance
            wsClient.lastCallbacks?.onInputTranscription("tolong klik fotonya yang itu", finished = true)
            wsClient.lastCallbacks?.onTurnComplete()
            runCurrent()
            assertEquals("", fakeExecutor.activeUserUtterance)

            // Non-tap tool in Turn 2 gets clean "" (zero leak!)
            wsClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("nav-1", "global_action", """{"action":"home"}""")))
            awaitUntil { wsClient.toolResponses.any { it.first == "nav-1" } }
            assertEquals("", observedUtterances.first { it.first == "global_action" }.second)

            // Delayed tap_screen in Turn 2 still receives retained media intent for guard protection
            wsClient.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("tap-no-effect", "tap_screen", """{"x":250,"y":450,"coord_space":"normalized"}""")),
            )
            awaitUntil { wsClient.toolResponses.any { it.first == "tap-no-effect" } }
            assertEquals("tolong klik fotonya yang itu", observedUtterances.first { it.first == "tap_screen" }.second)

            // Because actionEffectDetected=false, the 8-second single-step latch MUST NOT block the follow-up tap!
            tapEffectFlag = true
            wsClient.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("tap-retry", "tap_screen", """{"x":260,"y":460,"coord_space":"normalized"}""")),
            )
            awaitUntil { wsClient.toolResponses.any { it.first == "tap-retry" } }
            val retryResp = wsClient.toolResponses.first { it.first == "tap-retry" }.third
            assertTrue(retryResp.optBoolean("ok", false))
            assertFalse("Retry after actionEffectDetected=false must NOT be swallowed by stoppedAfterSingleStep", retryResp.optBoolean("stoppedAfterSingleStep", false))
        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `final 5 - LivePromptCatalog enforces coordinate discipline and bans lecturing phrases across personas`() {
        for (persona in listOf(LivePersonaStyle.CASUAL_ADAM, LivePersonaStyle.JARVIS_ADAM, LivePersonaStyle.STANDARD)) {
            val prompt = LivePromptCatalog.buildSystemInstruction(
                personaStyle = persona,
                displayContext = "Physical display resolution: 1080x2400px (orientation=portrait, rotation=0°). maxFrameEdgePx=1024px.",
            )
            assertTrue(prompt.contains("ACTIVE DISPLAY & COORDINATE CALIBRATION"))
            assertTrue(prompt.contains("1080x2400px"))
            assertTrue(prompt.contains("COORDINATE SPACE DISCIPLINE"))
            assertTrue(prompt.contains("tarik napas"))
            assertTrue(prompt.contains("tenang aja"))
            assertTrue(prompt.contains("sabar bro"))
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    private class FinalVerifWsClient : GeminiLiveClient(OkHttpClient()) {
        val toolResponses = mutableListOf<Triple<String, String, JSONObject>>()
        var lastCallbacks: GeminiLiveCallbacks? = null
        private var connected = false
        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean get() = true
        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            lastCallbacks = callbacks
            connected = true
        }
        fun markReady() { lastCallbacks?.onSetupComplete() }
        override fun setOutputAudioMuted(muted: Boolean) {}
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }
        override fun sendTextMessage(text: String): Boolean = true
        override fun disconnect() { connected = false }
    }

    private class FinalVerifRtcTransport : LiveSessionTransport {
        override val ownsAudioPipeline: Boolean = true
        override val supportsTextInput: Boolean = false
        override val isConnected: Boolean = false
        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {}
        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = false
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = false
        override fun sendTextMessage(text: String): Boolean = false
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = false
        override fun disconnect() {}
    }

    private class FinalVerifAudioEngine : LiveDuplexAudioEngine() {
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
        override fun enqueueOutputPcm(pcmBytes: ByteArray, sampleRateHz: Int) {}
        override fun interruptPlayback() {}
        override fun stop() {}
    }

    private class FinalVerifOverlayController(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun isVisible(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FinalVerifHost(
        override val application: Application,
        override val scope: CoroutineScope,
        initialSettings: AppSettings,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        val settingsFlow = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings> = settingsFlow
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)
        override fun currentSessionKey(): String = "final_verif_e2e"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
        override fun cancelRecording() {}
    }
}
