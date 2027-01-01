package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveLexiconConfig
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveModelsConfig
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveTuningConfig
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveBackActionBudget.BackIntentMode
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONArray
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
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveSmartNavAnd30FpsE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    // -------------------------------------------------------------------------
    // 1. 30 FPS & <= 100ms Sync + Settings UI + Legacy JSON Backward Compat
    // -------------------------------------------------------------------------

    @Test
    fun configAndEncoder_supports30FpsAndSub100msIntervalsWithLegacyJsonCompat() {
        assertEquals(30, LiveConfigRegistry.modelsConfig.maxFps)
        assertTrue(LiveModelCatalog.FPS_OPTIONS.contains(30))
        assertTrue(
            "Expected event-driven idle heartbeat in 1000..2000ms, got ${LiveConfigRegistry.tuning.watcherPollIntervalMs}",
            LiveConfigRegistry.tuning.watcherPollIntervalMs in 1_000L..2_000L,
        )
        assertEquals(8, LiveConfigRegistry.tuning.backRootReturnMaxSteps)

        val intervals = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = 33L,
            baseKeepaliveMs = 700L,
            consecutiveStaticFrames = 0,
            isLowBandwidth = false,
        )
        assertEquals(33L, intervals.minIntervalMs)
        assertEquals(700L, intervals.keepaliveMs)

        // WebRTC RTP budget scales smoothly for 10, 15, 24, 30 FPS under healthy conditions.
        val b10 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(10, 768, LiveNetworkQuality.GOOD)
        val b15 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(15, 768, LiveNetworkQuality.GOOD)
        val b24 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(24, 768, LiveNetworkQuality.GOOD)
        val b30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 768, LiveNetworkQuality.GOOD)
        assertTrue("15fps budget must exceed 10fps", b15.maxBitrateBps > b10.maxBitrateBps)
        assertTrue("24fps budget must exceed 15fps", b24.maxBitrateBps > b15.maxBitrateBps)
        assertTrue("30fps budget must exceed 24fps", b30.maxBitrateBps > b24.maxBitrateBps)

        val b30Poor = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 768, LiveNetworkQuality.POOR)
        assertTrue("POOR network tier must cap bitrate below GOOD", b30Poor.maxBitrateBps < b30.maxBitrateBps)

        // Legacy JSON missing newly added optional fields must deserialize cleanly with sensible defaults.
        val json = Json { ignoreUnknownKeys = true }
        val legacyTuning = json.decodeFromString(LiveTuningConfig.serializer(), """{"backMaxCount":5}""")
        assertEquals(8, legacyTuning.backRootReturnMaxSteps)
        val legacyCatalog = json.decodeFromString(LiveModelsConfig.serializer(), """{}""")
        assertEquals(30, legacyCatalog.maxFps)
        assertTrue(legacyCatalog.fpsOptions.contains(30))
        val legacyLexicon = json.decodeFromString(LiveLexiconConfig.serializer(), """{}""")
        assertTrue(legacyLexicon.backRootReturnTargetTokens.isEmpty())
    }

    @Test
    fun composeUI_settingsPanelRenders30FpsChipAndRealTimeBadge() {
        var selectedFps = 30
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
                        autoOverlayEnabled = false,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = selectedFps,
                        streamJpegQuality = 60,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onRequestAccessibilityPermission = {},
                    onSelectFps = { selectedFps = it },
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_fps_option_30"))
        composeRule.onNodeWithTag("live_fps_option_30").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(30, selectedFps)
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(androidx.compose.ui.test.hasText("Real-Time", substring = false))
        composeRule.onNodeWithText("Real-Time", substring = false).assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 2. Universal LiveNavigationMemory (zero hardcoded app names)
    // -------------------------------------------------------------------------

    @Test
    fun navigationMemory_tracksDepthCyclePopShortcutsExitDialogAndSensitiveApps() {
        val mem = LiveNavigationMemory()
        val shopPkg = "com.example.shop"
        val shopRoot = rootBottomNavNodes(shopPkg, listOf("Home", "Explore", "Cart", "Profile"))
        val shopDetail = subPageNodes(shopPkg, "Product Detail", upLabel = "Navigate up")
        val shopFilter = subPageNodes(shopPkg, "Filter Options", upLabel = "Back")

        mem.recordScreen(shopPkg, shopRoot, nowMs = 1_000L)
        assertEquals(0, mem.currentDepth(shopPkg))
        assertTrue(mem.isAtLikelyRoot(shopPkg, shopRoot))

        mem.recordScreen(shopPkg, shopDetail, nowMs = 2_000L)
        assertEquals(1, mem.currentDepth(shopPkg))
        assertFalse(mem.isAtLikelyRoot(shopPkg, shopDetail))

        mem.recordScreen(shopPkg, shopFilter, nowMs = 3_000L)
        assertEquals(2, mem.currentDepth(shopPkg))

        // Returning to detail unwinds cycle depth back to 1.
        mem.recordScreen(shopPkg, shopDetail, nowMs = 4_000L)
        assertEquals(1, mem.currentDepth(shopPkg))

        // Returning to root collapses back to 0.
        mem.recordScreen(shopPkg, shopRoot, nowMs = 5_000L)
        assertEquals(0, mem.currentDepth(shopPkg))
        assertTrue(mem.buildContextSummary(shopPkg).contains("atRoot=true"))

        // Shortcut lookup works universally across Indonesian & English labels.
        val ttNodes = rootBottomNavNodes("com.zhiliaoapp.musically", listOf("Beranda", "Teman", "Kotak Masuk", "Profil"))
        assertEquals("Beranda", LiveNavigationMemory.findRootShortcutNode(ttNodes, "awal")?.bestLabel)
        val waNodes = rootBottomNavNodes("com.whatsapp", listOf("Chats", "Updates", "Communities", "Calls"))
        assertEquals("Chats", LiveNavigationMemory.findRootShortcutNode(waNodes, "chat")?.bestLabel)

        // Exit-confirm dialog detector (Indonesian & English).
        assertTrue(LiveNavigationMemory.isExitConfirmDialog(exitDialogNodes(shopPkg, "Tekan kembali lagi untuk keluar")))
        assertTrue(LiveNavigationMemory.isExitConfirmDialog(exitDialogNodes(shopPkg, "Press back again to exit")))
        assertFalse(LiveNavigationMemory.isExitConfirmDialog(shopDetail))

        // Sensitive banking package is ignored and cleared.
        val bankPkg = "com.bca.mobile"
        mem.recordScreen(bankPkg, shopRoot, nowMs = 6_000L)
        assertEquals(-1, mem.currentDepth(bankPkg))
    }

    // -------------------------------------------------------------------------
    // 3. 3-Mode LiveBackActionBudget & FastPathDeduplicator Follow-up Safety
    // -------------------------------------------------------------------------

    @Test
    fun backBudget_supportsThreeModesRepeatFollowUpsAndExclusions() {
        var now = 1_000L
        val budget = LiveBackActionBudget(defaultClock = { now })

        // Single-step default.
        val singleIntent = LiveBackActionBudget.parseBackIntent("kembali")
        assertEquals(BackIntentMode.SINGLE_STEP, singleIntent.mode)
        assertEquals(1, singleIntent.maxAllowed)

        // Explicit count up to 10.
        assertEquals(2, LiveBackActionBudget.parseBackIntent("kembali dua kali").maxAllowed)
        assertEquals(3, LiveBackActionBudget.parseBackIntent("back 3x").maxAllowed)
        val seven = LiveBackActionBudget.parseBackIntent("kembali 7 kali")
        assertEquals(BackIntentMode.EXPLICIT_COUNT, seven.mode)
        assertEquals(7, seven.maxAllowed)

        // Universal root-return mode across arbitrary apps.
        val ttRoot = LiveBackActionBudget.parseBackIntent("kembali ke halaman awal TikTok")
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, ttRoot.mode)
        assertEquals(LiveBackActionBudget.ROOT_RETURN_MAX_STEPS, ttRoot.maxAllowed)
        val waRoot = LiveBackActionBudget.parseBackIntent("balik ke halaman chat WhatsApp")
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, waRoot.mode)
        assertEquals(LiveBackActionBudget.ROOT_RETURN_MAX_STEPS, waRoot.maxAllowed)
        val genericRoot = LiveBackActionBudget.parseBackIntent("kembali ke menu utama")
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, genericRoot.mode)

        // Exclusions: scroll-to-top, OS launcher home, and compound utterances stay out of root return.
        assertEquals(BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali ke atas").mode)
        assertEquals(BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali ke beranda hp").mode)
        assertEquals(BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali lalu buka youtube").mode)

        // Follow-up inside <4s opens fresh boundary; same-bubble interim->final preserves consumed count!
        budget.onUserUtterance("kembali", transcriptId = "t1", isFinal = true, nowMs = now)
        assertTrue(budget.tryConsume(now).allowed)
        assertFalse(budget.tryConsume(now).allowed)

        now += 1_200L
        budget.onUserUtterance("back lagi", transcriptId = "t2", isFinal = false, nowMs = now)
        assertTrue("Follow-up 'back lagi' must open fresh budget", budget.tryConsume(now).allowed)
        // Same bubble extending interim -> final must NOT reset used count!
        budget.onUserUtterance("back lagi sekali lagi", transcriptId = "t2", isFinal = true, nowMs = now + 200L)
        assertFalse("Same bubble finalization must keep budget consumed", budget.tryConsume(now + 200L).allowed)

        // Root-return closes immediately on markRootReached().
        now += 1_000L
        val cmdId = budget.onUserUtterance("kembali ke halaman awal aplikasi", transcriptId = "t3", isFinal = true, nowMs = now)
        assertTrue(budget.isRootReturnActive())
        assertTrue(budget.tryConsume(now).allowed)
        assertTrue(budget.tryConsume(now).allowed)
        budget.markRootReached(cmdId)
        assertFalse(budget.isRootReturnActive())
        assertFalse(budget.tryConsume(now).allowed)

        // FastPathDeduplicator lets distinct follow-up & root-return back through while deduping same command.
        val dedup = LiveFastCommandRouter.FastPathDeduplicator(windowMs = 4_000L)
        val backArgs = JSONObject().put("action", "back")
        dedup.recordExecution("global_action", "back", nowMs = now, utterance = "kembali")
        assertTrue(dedup.shouldDeduplicate("global_action", backArgs, nowMs = now + 500L, activeUtterance = "kembali"))
        assertFalse(dedup.shouldDeduplicate("global_action", backArgs, nowMs = now + 500L, activeUtterance = "back lagi"))
        assertFalse(dedup.shouldDeduplicate("global_action", backArgs, nowMs = now + 500L, activeUtterance = "kembali ke halaman awal aplikasi"))
    }

    // -------------------------------------------------------------------------
    // 4. Honest LiveSessionCoordinator Back Budget, Follow-up & Root Return E2E
    // -------------------------------------------------------------------------

    @Test
    fun coordinatorE2E_backFollowUpAllowedAndRootReturnStopsAtRootWithHonestRejection() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()

        val shopPkg = "com.example.shop"
        val screenRoot = rootBottomNavNodes(shopPkg, listOf("Home", "Browse", "Cart", "Profile"))
        val screenDetail = subPageNodes(shopPkg, "Detail", upLabel = "Navigate up")
        val screenFilter = subPageNodes(shopPkg, "Filter", upLabel = "Back")
        val backCount = AtomicInteger(0)
        val svc = FakeNavA11yService(
            currentPkg = shopPkg,
            currentNodes = screenFilter,
            onGlobalBack = {
                val n = backCount.incrementAndGet()
                // Back 1: Filter -> Detail; Back 2: Detail -> Root.
                if (n == 1) screenDetail else screenRoot
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1) Root return mission via coordinator cloud back calls stops strictly at root.
            assertTrue(coordinator.sendLiveText("kembali ke halaman awal aplikasi"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("r1", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "r1" } }
            val r1 = client.toolResponses.first { it.first == "r1" }.third
            assertTrue(r1.optBoolean("ok", false))
            assertFalse(r1.optBoolean("reachedAppRoot", false))

            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("r2", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "r2" } }
            val r2 = client.toolResponses.first { it.first == "r2" }.third
            assertTrue(r2.optBoolean("ok", false))
            assertTrue("2nd back reached app root", r2.optBoolean("reachedAppRoot", false))

            // 3rd back beyond verified root MUST return honest ok=false!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("r3", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "r3" } }
            val r3 = client.toolResponses.first { it.first == "r3" }.third
            assertFalse("Must never fake ok=true when back budget is blocked", r3.optBoolean("ok", true))
            assertFalse(r3.optBoolean("executed", true))
            assertFalse(r3.optBoolean("verified", true))
            assertTrue(r3.optBoolean("backBudgetExhausted", false))
            assertEquals("BLOCKED_BY_BACK_BUDGET", r3.optString("taskState"))
            assertEquals(2, backCount.get())

            // 2) Single back followed immediately (<4s) by "back lagi" executes cleanly!
            svc.currentNodes = screenFilter
            client.lastCallbacks?.onInputTranscription("kembali", finished = true)
            awaitTrue { backCount.get() >= 3 }

            client.lastCallbacks?.onInputTranscription("back lagi", finished = true)
            awaitTrue { backCount.get() >= 4 }
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun coordinatorE2E_rootReturnStopsOnExitConfirmDialog() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()
        val pkg = "com.example.reader"
        val backCount = AtomicInteger(0)
        val svc = FakeNavA11yService(
            currentPkg = pkg,
            currentNodes = subPageNodes(pkg, "Chapter 4", upLabel = "Back"),
            onGlobalBack = {
                backCount.incrementAndGet()
                exitDialogNodes(pkg, "Yakin ingin keluar dari aplikasi?")
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            assertTrue(coordinator.sendLiveText("kembali ke menu utama"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("e1", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "e1" } }
            assertTrue(client.toolResponses.first { it.first == "e1" }.third.optBoolean("exitDialogDetected", false))

            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("e2", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "e2" } }
            val e2 = client.toolResponses.first { it.first == "e2" }.third
            assertFalse(e2.optBoolean("ok", true))
            assertTrue(e2.optBoolean("backBudgetExhausted", false))
            assertEquals(1, backCount.get())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Universal LiveSubAgentEngine Closed-Loop Root Return E2E
    // -------------------------------------------------------------------------

    @Test
    fun subAgentE2E_rootReturnLoopsBackUntilRootThenStopsAndRespectsExitDialog() = runTest {
        val shopPkg = "com.example.shop"
        val rootNodes = rootBottomNavNodes(shopPkg, listOf("Home", "Explore", "Cart", "Profile"))
        val detailNodes = subPageNodes(shopPkg, "Item Detail", upLabel = "Navigate up")
        val filterNodes = subPageNodes(shopPkg, "Filter", upLabel = "Back")
        val backCount = AtomicInteger(0)
        val observedNavStates = mutableListOf<String>()

        val svc = FakeNavA11yService(
            currentPkg = shopPkg,
            currentNodes = filterNodes,
            onGlobalBack = {
                val n = backCount.incrementAndGet()
                if (n == 1) detailNodes else rootNodes
            },
        )
        val mem = LiveNavigationMemory()
        val runtime = LiveHarnessRuntime(
            context = null,
            accessibilityProvider = { svc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            foregroundPackageProvider = { svc.currentPkg },
            navigationMemory = mem,
            uiPlanner = { prompt ->
                val navStateLine = prompt.lines().firstOrNull { it.startsWith("NAV_STATE:") }.orEmpty()
                observedNavStates += navStateLine
                if (navStateLine.contains("atLikelyRoot=true")) {
                    Result.success("""{"done":true,"verification":"Tab Home/Explore/Cart terlihat di halaman awal","summary":"Kembali ke halaman awal"}""")
                } else {
                    Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"}}""")
                }
            },
        )

        val res = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman awal aplikasi",
            maxStepsRaw = 8,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, args ->
                if (tool == "global_action") {
                    LiveActionExecutionResult("back", svc.executeGlobalAction(JSONObject(args).optString("action")))
                } else {
                    LiveActionExecutionResult(tool, JSONObject().put("ok", true))
                }
            },
        )
        assertTrue(res.responseJson.optBoolean("ok", false))
        assertTrue(res.responseJson.optBoolean("completed", false))
        assertEquals(2, backCount.get())
        assertTrue(observedNavStates.any { it.contains("mode=RETURN_TO_APP_ROOT") })
        assertTrue(observedNavStates.any { it.contains("atLikelyRoot=true") })

        // Exit-confirm dialog aborts immediately without pressing back.
        val exitSvc = FakeNavA11yService(currentPkg = shopPkg, currentNodes = exitDialogNodes(shopPkg, "Press back again to exit"))
        val exitBackCalls = AtomicInteger(0)
        val exitRes = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman awal aplikasi",
            maxStepsRaw = 5,
            startAppRaw = "",
            runtime = runtime.copy(accessibilityProvider = { exitSvc }, foregroundPackageProvider = { exitSvc.currentPkg }),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, _ ->
                exitBackCalls.incrementAndGet()
                LiveActionExecutionResult("back", JSONObject().put("ok", true))
            },
        )
        assertFalse(exitRes.responseJson.optBoolean("ok", true))
        assertEquals(0, exitBackCalls.get())
        assertTrue(exitRes.responseJson.optString("summary").contains("keluar aplikasi", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // 6. Strict No-Extra-Clicks, Double-Tap & Duplicate Single-Tap Guards
    // -------------------------------------------------------------------------

    @Test
    fun intentGuardAndOrchestrator_blockUnsolicitedDoubleTapAndDuplicateSingleTap() = runTest {
        // Explicit double-tap intent requires tap/click verb (bare 2x / scroll 2 kali / zoom must NOT pass).
        assertFalse(LiveActionIntentGuard.hasExplicitDoubleTapIntent("kembali 2x"))
        assertFalse(LiveActionIntentGuard.hasExplicitDoubleTapIntent("scroll 2 kali"))
        assertFalse(LiveActionIntentGuard.hasExplicitDoubleTapIntent("buka setting"))
        assertFalse(LiveActionIntentGuard.hasExplicitDoubleTapIntent("jangan double tap"))
        assertFalse(LiveActionIntentGuard.hasExplicitDoubleTapIntent("zoom"))
        assertTrue(LiveActionIntentGuard.hasExplicitDoubleTapIntent("double tap tombol ini"))
        assertTrue(LiveActionIntentGuard.hasExplicitDoubleTapIntent("ketuk dua kali gambar"))
        assertTrue(LiveActionIntentGuard.hasExplicitDoubleTapIntent("tap 2x like"))
        assertTrue(LiveActionIntentGuard.hasExplicitDoubleTapIntent("zoom in"))

        val settingNode = makeNode(0, text = "Settings", rect = Rect(100, 300, 900, 420), pkg = "com.example.app")
        val tapCount = AtomicInteger(0)
        val svc = FakeNavA11yService(
            currentPkg = "com.example.app",
            currentNodes = listOf(settingNode),
            onTapNode = {
                tapCount.incrementAndGet()
                JSONObject().put("ok", true).put("matched", "Settings")
            },
        )
        var currentUtterance = "kembali 2x"
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { currentUtterance },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1) double_tap blocked on "kembali 2x".
        val dtBlocked = orchestrator.executeStepFast("double_tap", """{"x":500,"y":500}""").result.responseJson
        assertFalse(dtBlocked.optBoolean("ok", true))
        assertTrue(dtBlocked.optBoolean("blockedByIntentGuard", false))

        // 2) Duplicate single tap on same target inside same non-double-tap utterance is blocked.
        currentUtterance = "buka setting"
        val t1 = orchestrator.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertTrue(t1.optBoolean("ok", false))
        val t2 = orchestrator.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertFalse("Rapid duplicate single tap must be blocked", t2.optBoolean("ok", true))
        assertTrue(t2.optBoolean("blockedByIntentGuard", false))
        assertTrue(t2.optBoolean("duplicateTapBlocked", false))
        assertEquals(1, tapCount.get())

        // 3) Explicit retry utterance bypasses duplicate single-tap block cleanly.
        currentUtterance = "ulangi tap setting"
        val t3 = orchestrator.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertTrue(t3.optBoolean("ok", false))
        assertEquals(2, tapCount.get())
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun rootBottomNavNodes(pkg: String, tabs: List<String>): List<IndexedScreenNode> {
        val step = 1080 / tabs.size.coerceAtLeast(1)
        return tabs.mapIndexed { idx, label ->
            makeNode(
                index = idx,
                text = label,
                rect = Rect(idx * step + 10, 2180, (idx + 1) * step - 10, 2360),
                pkg = pkg,
                zone = LiveGeometryGuard.ZONE_BOTTOM_BAR,
            )
        }
    }

    private fun subPageNodes(pkg: String, title: String, upLabel: String): List<IndexedScreenNode> = listOf(
        makeNode(
            index = 0,
            desc = upLabel,
            viewId = "$pkg:id/btn_back",
            rect = Rect(16, 100, 140, 220),
            pkg = pkg,
        ),
        makeNode(
            index = 1,
            text = title,
            rect = Rect(180, 110, 760, 210),
            pkg = pkg,
            clickable = false,
        ),
        makeNode(
            index = 2,
            text = "Row item $title",
            rect = Rect(60, 340, 1000, 480),
            pkg = pkg,
        ),
    )

    private fun exitDialogNodes(pkg: String, prompt: String): List<IndexedScreenNode> = listOf(
        makeNode(
            index = 0,
            text = prompt,
            rect = Rect(120, 980, 960, 1120),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_DIALOG,
            clickable = false,
        ),
        makeNode(
            index = 1,
            text = "Batal",
            rect = Rect(180, 1180, 480, 1300),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_DIALOG,
        ),
        makeNode(
            index = 2,
            text = "Keluar",
            rect = Rect(560, 1180, 880, 1300),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_DIALOG,
        ),
    )

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        pkg: String,
        zone: String = LiveGeometryGuard.ZONE_CONTENT,
        clickable: Boolean = true,
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = viewId,
        className = "android.widget.Button",
        packageName = pkg,
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX() / 1080f) * 1000).toInt(),
        yNorm = ((rect.centerY() / 2400f) * 1000).toInt(),
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        px = rect.centerX(),
        py = rect.centerY(),
        zone = zone,
        inWebView = false,
    )

    private fun buildCoordinator(
        app: Application,
        scope: CoroutineScope,
        settings: MutableStateFlow<AppSettings>,
        client: RecordingLiveClient,
    ): LiveSessionCoordinator = LiveSessionCoordinator(
        host = FakeHost(app, scope, settings),
        keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
        liveClient = client,
        audioEngine = NoOpAudioEngine(app),
        overlayController = NoOpOverlay(app),
        actionExecutor = LiveDeviceActionExecutor(context = app, settleDelayFn = {}),
        navigateToHome = {},
        startServiceVoiceOnly = {},
        startServiceScreenShare = { _, _, _ -> },
        stopServiceProjectionOnly = {},
        stopServiceAll = {},
    )

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeNavA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
        val onGlobalBack: () -> List<IndexedScreenNode> = { currentNodes },
        val onTapNode: (Int) -> JSONObject = { idx ->
            JSONObject().put("ok", true).put("matched", currentNodes.firstOrNull { it.index == idx }?.bestLabel.orEmpty())
        },
        pkg: String = currentPkg,
        nodes: List<IndexedScreenNode> = currentNodes,
    ) : LiveDeviceControlService() {
        init {
            currentPkg = pkg
            currentNodes = nodes
        }

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg

        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes

        override suspend fun tapNodeByIndex(index: Int): JSONObject = onTapNode(index)

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val arr = JSONArray()
            currentNodes.forEach { n ->
                arr.put(
                    JSONObject()
                        .put("index", n.index)
                        .put("text", n.text)
                        .put("desc", n.desc)
                        .put("zone", n.zone)
                        .put("clickable", n.clickable)
                        .put("px", n.px)
                        .put("py", n.py),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("elementCount", currentNodes.size)
                .put("elements", arr)
        }

        override fun executeGlobalAction(action: String): JSONObject {
            if (action.equals("back", ignoreCase = true)) {
                currentNodes = onGlobalBack()
                return JSONObject().put("ok", true).put("action", "back")
            }
            return JSONObject().put("ok", true).put("action", action)
        }
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
        @Volatile
        var lastCallbacks: GeminiLiveCallbacks? = null
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connected = false

        override val isConnected: Boolean get() = connected

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            lastCallbacks = callbacks
            connected = true
        }

        override fun disconnect() {
            connected = false
            lastCallbacks = null
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses += Triple(id, name, JSONObject(responseObj.toString()))
            return true
        }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun currentRouteLabel(): String = "Speaker"
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true

        override fun stop() {}
        override fun interruptPlayback() {}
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
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository get() = error("unused")
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks = ConcurrentHashMap<String, Mutex>()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow("gemini-3.8-flash")
        override fun currentSessionKey(): String = "new"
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
        override fun updateSettings(next: AppSettings) { settings.value = next }
        override fun cancelRecording() {}
    }
}
