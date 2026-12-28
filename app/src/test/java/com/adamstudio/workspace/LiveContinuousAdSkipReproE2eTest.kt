package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.harness.live.LiveWatchRuleEngine
import com.adamstudio.workspace.harness.live.LiveWatchRuleType
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveContinuousAdSkipReproE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.onAccessibilityScreenPulse = null
        LiveScreenShareBridge.onImmediateFrameRequested = null
        LiveScreenShareBridge.setSharingActive(false)
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        pkg: String = "com.google.android.youtube",
        rect: Rect = Rect(800, 1800, 1040, 1900),
        clickable: Boolean = true,
        enabled: Boolean = true,
    ) = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = viewId,
        className = "android.widget.TextView",
        packageName = pkg,
        windowType = "application",
        rect = rect,
        xNorm = ((rect.centerX() * 1000f) / 1080).toInt(),
        yNorm = ((rect.centerY() * 1000f) / 2400).toInt(),
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = enabled,
    )

    private class FakeAdAccessibilityService : LiveDeviceControlService() {
        @Volatile
        var currentPkg: String = "com.google.android.youtube"

        @Volatile
        var currentNodes: List<IndexedScreenNode> = emptyList()

        val tapCount = AtomicInteger(0)
        val tappedLabels = mutableListOf<String>()

        override fun getCurrentForegroundPackage(): String = currentPkg

        override fun collectWatcherSnapshot(maxElements: Int): Pair<String, List<IndexedScreenNode>> {
            return currentPkg to currentNodes
        }

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            return JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("elementCount", currentNodes.size)
        }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes

        override suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject {
            tapCount.incrementAndGet()
            synchronized(tappedLabels) { tappedLabels.add(snapshot.bestLabel) }
            return JSONObject()
                .put("ok", true)
                .put("matched", snapshot.bestLabel)
                .put("method", "action_click")
        }

        override suspend fun waitAndTap(
            query: String,
            timeoutMs: Long,
            pollIntervalMs: Long,
        ): JSONObject {
            val match = LiveWatchRuleEngine.findActionableSkipAdNode(currentNodes)
            return if (match != null) {
                tapScreenNode(match)
            } else {
                JSONObject()
                    .put("ok", false)
                    .put("timedOut", true)
                    .put("query", query)
                    .put("waitedMs", timeoutMs)
                    .put("error", "Elemen \"$query\" belum muncul/aktif.")
            }
        }
    }

    @Test
    fun `modern YouTube Skip button variants match while Indonesian and short countdowns are rejected`() {
        val engine = LiveWatchRuleEngine()
        engine.addOrUpdateRule(type = LiveWatchRuleType.AUTO_SKIP_ADS, oneShot = false)

        val countdownNodes = listOf(
            makeNode(0, text = "Skip in 5", viewId = "modern_skip_ad_text", clickable = false),
            makeNode(1, text = "Lewati iklan dlm 3", clickable = true),
            makeNode(2, text = "Iklan 1 dari 2", clickable = false),
            makeNode(3, text = "Skip 3", clickable = true),
            makeNode(4, text = "Lewati 2", clickable = true),
            makeNode(5, text = "5s", viewId = "skip_button_container", clickable = true),
        )
        assertNull(engine.evaluate("com.google.android.youtube", countdownNodes))

        // Trailing chevron glyph + non-clickable child TextView under YouTube container
        val chevronSkip = listOf(makeNode(0, text = "Skip ›", clickable = false))
        assertNotNull(engine.evaluate("com.google.android.youtube", chevronSkip))

        val idSkip = listOf(makeNode(0, text = "Lewati ▸", viewId = "com.google.android.youtube:id/modern_skip_ad_text", clickable = false))
        assertNotNull(engine.evaluate("com.google.android.youtube", idSkip))

        // Verbose accessibility description on non-clickable inner label
        val verboseDescSkip = listOf(
            makeNode(0, text = "Skip ad", desc = "Skip ad button on player", clickable = false),
        )
        assertNotNull(engine.evaluate("com.google.android.youtube", verboseDescSkip))

        // Voice intent detection: positive matches vs negated/unrelated rejections
        assertTrue(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("kalau nanti ada iklan di YouTube tolong skip"))
        assertTrue(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("jika ada iklan lewati otomatis ya"))
        assertTrue(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("skip ads automatically"))
        assertFalse(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("jangan skip iklan yang ini"))
        assertFalse(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("stop auto skip iklan"))
        assertFalse(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("matikan skip iklan"))
        assertFalse(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("tolong buka video kucing di YouTube"))
        assertFalse(LiveWatchRuleEngine.shouldAutoInstallSkipAdsRule("suara iklan terlalu kencang"))
    }

    @Test
    fun `wait_and_tap on skip ad installs persistent AUTO_SKIP_ADS rule even when countdown times out`() = runTest {
        val fakeSvc = FakeAdAccessibilityService().apply {
            currentNodes = listOf(makeNode(0, text = "Skip in 4", viewId = "skip_ad_button", clickable = false))
        }
        var ruleChanged = 0
        val engine = LiveWatchRuleEngine()
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                watchRuleEngine = engine,
                onWatchRulesChanged = { ruleChanged += 1 },
            ),
            openAppHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
        )

        // Timed out while countdown is still running -> honest ok=false, YET persistent rule stays armed!
        val timeoutRes = orchestrator.executeStep("wait_and_tap", """{"query":"skip ad","timeout_ms":1000}""").result
        assertFalse(timeoutRes.responseJson.getBoolean("ok"))
        assertTrue(timeoutRes.responseJson.getBoolean("timedOut"))
        assertTrue(timeoutRes.responseJson.getBoolean("autoWatchInstalled"))
        assertTrue(timeoutRes.responseJson.getBoolean("watchingContinuously"))
        assertEquals(1, engine.activeRules().size)
        assertEquals(LiveWatchRuleType.AUTO_SKIP_ADS, engine.activeRules().first().type)
        assertFalse(engine.activeRules().first().oneShot)
        assertTrue(ruleChanged >= 1)

        // When actionable skip button is present immediately -> taps AND keeps persistent rule alive
        fakeSvc.currentNodes = listOf(makeNode(0, text = "Skip ›", viewId = "skip_ad_button", clickable = true))
        val hitRes = orchestrator.executeStep("wait_and_tap", """{"query":"skip ad"}""").result
        assertTrue(hitRes.responseJson.getBoolean("ok"))
        assertTrue(hitRes.responseJson.getBoolean("watchingContinuously"))
        assertEquals(1, fakeSvc.tapCount.get())
        assertEquals(1, engine.activeRules().size)
        assertEquals(1, engine.activeRules().first().triggerCount)
    }

    @Test
    fun `overlay pill shows persistent Pantau Skip indicator and prompts forbid wait_ms for ads`() {
        val snap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isScreenSharing = true,
                activeWatchRulesCount = 1,
                activeWatchSummary = "Auto-Skip Iklan",
            ),
        )
        assertEquals("Pantau · Skip", snap.pillText)
        assertTrue(snap.metaLine.contains("Auto-Skip Iklan"))

        val waitDesc = LiveToolRegistry.resolve("wait_ms")?.description.orEmpty()
        assertTrue(waitDesc.contains("watch_screen_rule"))

        val prompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM)
        assertTrue(prompt.contains("NEVER use `wait_ms` to wait for ads"))
        assertTrue(prompt.contains("across ALL apps"))

        val standbySnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isScreenSharing = true,
                isScreenMonitoringActive = true,
            ),
        )
        assertEquals("Live · Pantau", standbySnap.pillText)
        assertEquals("Gemini Live · Pantau Layar", standbySnap.expandedTitle)
    }

    @Test
    fun `always-on monitor stays active across all apps with zero rules, respects privacy, and cleans up on stop`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var capturedCallbacks: GeminiLiveCallbacks? = null

        val fakeClient = object : GeminiLiveClient(OkHttpClient()) {
            override fun connect(
                geminiBaseUrl: String,
                apiKey: String,
                config: LiveSessionConfig,
                callbacks: GeminiLiveCallbacks,
            ) {
                capturedCallbacks = callbacks
            }
        }

        val fakeSvc = FakeAdAccessibilityService().apply {
            currentPkg = "com.whatsapp"
            currentNodes = listOf(makeNode(0, text = "Chat Budi", pkg = "com.whatsapp"))
        }
        LiveDeviceControlBridge.setService(fakeSvc)
        val frameRequests = AtomicInteger(0)
        LiveScreenShareBridge.onImmediateFrameRequested = { frameRequests.incrementAndGet() }

        val host = TestHost(
            application = app,
            scope = scope,
            db = db,
            initialSettings = AppSettings(
                apiKey = "AIzaTestKey12345",
                liveDeviceControlEnabled = true,
                liveAutoOverlay = false,
            ),
        )

        try {
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(host.settingsStore),
                liveClient = fakeClient,
                audioEngine = LiveDuplexAudioEngine(app),
                overlayController = LiveOverlayController(app),
                actionExecutor = LiveDeviceActionExecutor(context = app, settleDelayFn = {}),
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession(projectionResult = null, micAvailable = false)
            val setupDeadline = System.currentTimeMillis() + 5_000L
            while (capturedCallbacks == null && System.currentTimeMillis() < setupDeadline) {
                dispatcher.scheduler.runCurrent()
                Thread.sleep(15L)
            }
            assertNotNull(capturedCallbacks)
            capturedCallbacks?.onSetupComplete()
            LiveScreenShareBridge.setSharingActive(true, "720x1600")
            dispatcher.scheduler.runCurrent()

            // With ZERO watch rules installed, continuous monitoring MUST already be running!
            assertEquals(0, coordinator.uiState.value.activeWatchRulesCount)
            assertTrue(coordinator.uiState.value.isScreenMonitoringActive)
            assertNotNull(LiveDeviceControlBridge.onAccessibilityScreenPulse)

            // 1. WhatsApp detected automatically without speaking or firing accessibility pulse
            val waDeadline = System.currentTimeMillis() + 2_500L
            while ((coordinator.uiState.value.foregroundPackage != "com.whatsapp" || frameRequests.get() < 1) &&
                System.currentTimeMillis() < waDeadline
            ) {
                dispatcher.scheduler.runCurrent()
                Thread.sleep(25L)
            }
            assertEquals("com.whatsapp", coordinator.uiState.value.foregroundPackage)
            assertEquals("com.whatsapp", fakeSvc.getStandbySnapshot()?.packageName)
            assertEquals("Chat Budi", fakeSvc.getStandbySnapshot()?.nodes?.firstOrNull()?.text)
            val framesAfterWa = frameRequests.get()
            assertTrue("Expected immediate frame push on WhatsApp standby scan", framesAfterWa >= 1)

            // 2. Switch to TikTok -> standby snapshot updates automatically & pushes a fresh frame
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Komentar 12K", pkg = "com.zhiliaoapp.musically"))
            fakeSvc.currentPkg = "com.zhiliaoapp.musically"
            val ttDeadline = System.currentTimeMillis() + 2_500L
            while ((coordinator.uiState.value.foregroundPackage != "com.zhiliaoapp.musically" ||
                    fakeSvc.getStandbySnapshot()?.nodes?.firstOrNull()?.text != "Komentar 12K" ||
                    frameRequests.get() <= framesAfterWa) &&
                System.currentTimeMillis() < ttDeadline
            ) {
                Thread.sleep(25L)
            }
            assertEquals("com.zhiliaoapp.musically", coordinator.uiState.value.foregroundPackage)
            assertEquals("Komentar 12K", fakeSvc.getStandbySnapshot()?.nodes?.firstOrNull()?.text)
            assertTrue("Expected new frame push after switching to TikTok", frameRequests.get() > framesAfterWa)
            val framesAfterTt = frameRequests.get()

            // 3. Switch to sensitive banking app -> standby snapshot MUST clear immediately & NO frame pushed
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Saldo Rahasia", pkg = "com.bca.mobile"))
            fakeSvc.currentPkg = "com.bca.mobile"
            val bankDeadline = System.currentTimeMillis() + 2_500L
            while (fakeSvc.getStandbySnapshot() != null && System.currentTimeMillis() < bankDeadline) {
                Thread.sleep(25L)
            }
            assertNull(fakeSvc.getStandbySnapshot())
            assertFalse(coordinator.uiState.value.foregroundPackage == "com.bca.mobile")
            assertEquals("No immediate frame push allowed in sensitive banking app", framesAfterTt, frameRequests.get())

            // 4. Leave banking app into Chrome -> monitoring resumes automatically & pushes fresh frame
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Search or type URL", pkg = "com.android.chrome"))
            fakeSvc.currentPkg = "com.android.chrome"
            val chromeDeadline = System.currentTimeMillis() + 2_500L
            while ((coordinator.uiState.value.foregroundPackage != "com.android.chrome" ||
                    fakeSvc.getStandbySnapshot()?.packageName != "com.android.chrome" ||
                    frameRequests.get() <= framesAfterTt) &&
                System.currentTimeMillis() < chromeDeadline
            ) {
                Thread.sleep(25L)
            }
            assertEquals("com.android.chrome", coordinator.uiState.value.foregroundPackage)
            assertEquals("com.android.chrome", fakeSvc.getStandbySnapshot()?.packageName)
            assertTrue("Expected frame push on resuming into Chrome", frameRequests.get() > framesAfterTt)

            // Stop session -> monitoring stops and standby cache clears cleanly
            coordinator.stopLiveSession()
            runCurrent()
            assertFalse(coordinator.uiState.value.isScreenMonitoringActive)
            assertNull(LiveDeviceControlBridge.onAccessibilityScreenPulse)
            assertNull(fakeSvc.getStandbySnapshot())
            coordinator.release()
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    @Test
    fun `coordinator auto-arms persistent watcher from voice speech and taps two consecutive ads without accessibility pulse`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var capturedCallbacks: GeminiLiveCallbacks? = null

        val fakeClient = object : GeminiLiveClient(OkHttpClient()) {
            override fun connect(
                geminiBaseUrl: String,
                apiKey: String,
                config: LiveSessionConfig,
                callbacks: GeminiLiveCallbacks,
            ) {
                capturedCallbacks = callbacks
            }

            override fun sendTextMessage(text: String): Boolean = true
        }

        val fakeSvc = FakeAdAccessibilityService()
        LiveDeviceControlBridge.setService(fakeSvc)
        val nowRef = java.util.concurrent.atomic.AtomicLong(1_000L)
        val engine = LiveWatchRuleEngine(clockMs = { nowRef.get() })
        val executor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
            watchRuleEngine = engine,
        )

        val host = TestHost(
            application = app,
            scope = scope,
            db = db,
            initialSettings = AppSettings(
                apiKey = "AIzaTestKey12345",
                liveDeviceControlEnabled = true,
                liveAutoOverlay = false,
            ),
        )

        try {
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(host.settingsStore),
                liveClient = fakeClient,
                audioEngine = LiveDuplexAudioEngine(app),
                overlayController = LiveOverlayController(app),
                actionExecutor = executor,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession(projectionResult = null, micAvailable = false)
            val setupDeadline = System.currentTimeMillis() + 5_000L
            while (capturedCallbacks == null && System.currentTimeMillis() < setupDeadline) {
                dispatcher.scheduler.runCurrent()
                Thread.sleep(15L)
            }
            assertNotNull(capturedCallbacks)
            capturedCallbacks!!.onSetupComplete()
            dispatcher.scheduler.runCurrent()

            // Negated speech MUST NOT arm auto-skip
            capturedCallbacks!!.onInputTranscription("jangan ", finished = false)
            capturedCallbacks!!.onInputTranscription("skip iklan ini", finished = true)
            dispatcher.scheduler.runCurrent()
            assertEquals(0, coordinator.uiState.value.activeWatchRulesCount)
            capturedCallbacks!!.onTurnComplete()

            // Positive chunked speech WITHOUT AI calling watch_screen_rule MUST auto-arm persistent watcher
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Skip in 5", viewId = "skip_ad_button", clickable = false))
            capturedCallbacks!!.onInputTranscription("kalau nanti ada iklan di YouTube ", finished = false)
            capturedCallbacks!!.onInputTranscription("tolong skip ya", finished = true)
            dispatcher.scheduler.runCurrent()
            assertEquals(1, coordinator.uiState.value.activeWatchRulesCount)
            assertEquals("Auto-Skip Iklan", coordinator.uiState.value.activeWatchSummary)

            // Wait past initial poll cycles while still on countdown -> zero taps fired
            Thread.sleep(500L)
            assertEquals(0, fakeSvc.tapCount.get())

            // Flip to Ad 1 actionable button WITHOUT firing onAccessibilityScreenPulse -> watcher auto-taps!
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Skip ›", viewId = "skip_ad_button", clickable = true))
            val ad1Deadline = System.currentTimeMillis() + 3_000L
            while ((fakeSvc.tapCount.get() < 1 || coordinator.uiState.value.deviceActionsExecuted < 1) &&
                System.currentTimeMillis() < ad1Deadline
            ) {
                Thread.sleep(25L)
            }
            assertEquals(1, fakeSvc.tapCount.get())
            assertEquals(1, coordinator.uiState.value.activeWatchRulesCount)

            // Advance past cooldown and flip to Ad 2 -> watcher MUST still be alive and auto-tap again!
            nowRef.addAndGet(3_000L)
            fakeSvc.currentNodes = listOf(makeNode(0, text = "Lewati iklan", viewId = "modern_skip_ad_text", clickable = true))
            val ad2Deadline = System.currentTimeMillis() + 3_000L
            while (fakeSvc.tapCount.get() < 2 && System.currentTimeMillis() < ad2Deadline) {
                Thread.sleep(25L)
            }
            val ad2State = coordinator.uiState.value
            val ruleDiag = engine.activeRules().joinToString {
                "id=${it.id},type=${it.type},oneShot=${it.oneShot},last=${it.lastTriggeredAtMs},count=${it.triggerCount},cd=${it.cooldownMs}"
            }
            assertEquals(
                "Ad2 missed (now=${nowRef.get()}, monitor=${ad2State.isScreenMonitoringActive}, conn=${ad2State.connectionState}, exec=${ad2State.isExecutingAction}, fg=${ad2State.foregroundPackage}, taps=${fakeSvc.tappedLabels}, rules=[$ruleDiag])",
                2,
                fakeSvc.tapCount.get(),
            )
            assertTrue(coordinator.uiState.value.deviceActionsExecuted >= 2)
            assertEquals(1, coordinator.uiState.value.activeWatchRulesCount)

            coordinator.stopLiveSession()
            runCurrent()
            assertEquals(0, coordinator.uiState.value.activeWatchRulesCount)
            coordinator.release()
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class TestHost(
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
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState =
            SessionComposerState()
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { _settings.value = next }
        override fun cancelRecording() {}
    }
}
