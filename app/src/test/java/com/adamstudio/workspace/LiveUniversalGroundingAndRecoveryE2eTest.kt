package com.adamstudio.workspace

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LiveSetOfMarkAnnotator
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Comprehensive universal P0–P2 end-to-end verification for Live visual grounding,
 * smart routing, auto-recovery, anti-empty-promise execution, and dynamic calibration.
 * Zero hardcoded app-specific logic — tests run against arbitrary synthetic packages/apps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveUniversalGroundingAndRecoveryE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.telemetry.reset()
        LiveBalGuard.canDrawOverlaysOverride = { true }
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.telemetry.reset()
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    // -------------------------------------------------------------------------
    // P0: Universal Set-of-Mark (SoM) planning, reading order, & JPEG rendering
    // -------------------------------------------------------------------------

    @Test
    fun somAnnotator_detectsDuplicateGenericLabels_ordersHumanReadingOrder_andDrawsBoxes() {
        // Deliberately supply nodes out of order across a 2x2 visual card grid with duplicate "Item" labels.
        val nodes = listOf(
            makeNode(index = 4, text = "Item", rect = Rect(560, 1100, 1020, 1800), pkg = "com.example.gallery", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 2, text = "Item", rect = Rect(560, 320, 1020, 1020), pkg = "com.example.gallery", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 3, text = "Item", rect = Rect(60, 1100, 520, 1800), pkg = "com.example.gallery", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 1, text = "Item", rect = Rect(60, 320, 520, 1020), pkg = "com.example.gallery", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val plan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "buka gambar yang pegang botol biru",
            nodes = nodes,
            screenW = 1080,
            screenH = 2400,
            isBrowserWithWebContent = true,
            hasVisualImage = true,
        )
        assertTrue("Expected SoM active for duplicate visual cards", plan.active)
        assertTrue("Expected duplicate labels flagged", plan.hasDuplicateLabels)
        assertTrue("Expected deep visual reasoning promotion", plan.needsDeepVisualReasoning)
        assertEquals(4, plan.marks.size)
        // Human reading order: top-left(1), top-right(2), bottom-left(3), bottom-right(4)
        assertEquals(listOf(1, 2, 3, 4), plan.marks.map { it.nodeIndex })
        assertEquals(listOf(1, 2, 3, 4), plan.marks.map { it.markId })
        assertTrue(plan.formatPromptBlock().contains("tap_mark"))
        assertTrue(plan.formatPromptBlock().contains("[DUP]"))

        val rawJpeg = makeSolidJpeg(540, 1200, Color.WHITE)
        val annotated = LiveSetOfMarkAnnotator.annotateJpeg(rawJpeg, plan)
        assertNotNull("Expected annotated JPEG bytes", annotated)
        assertFalse("Annotated JPEG should visually differ from blank raw JPEG", rawJpeg.contentEquals(annotated!!))

        // Orientation mismatch (landscape image vs portrait plan) must refuse drawing misaligned marks.
        val landscapeJpeg = makeSolidJpeg(1200, 540, Color.WHITE)
        val skipped = LiveSetOfMarkAnnotator.annotateJpeg(landscapeJpeg, plan)
        assertTrue("Mismatched orientation should return original bytes safely", landscapeJpeg.contentEquals(skipped))
    }

    @Test
    fun somAnnotator_remainsInactiveOnSimpleUnambiguousTextScreen() {
        val nodes = listOf(
            makeNode(index = 1, text = "Wi-Fi", rect = Rect(40, 300, 1040, 440), pkg = "com.example.prefs"),
            makeNode(index = 2, text = "Bluetooth", rect = Rect(40, 460, 1040, 600), pkg = "com.example.prefs"),
            makeNode(index = 3, text = "Display", rect = Rect(40, 620, 1040, 760), pkg = "com.example.prefs"),
        )
        val plan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "buka bluetooth",
            nodes = nodes,
            screenW = 1080,
            screenH = 2400,
            isBrowserWithWebContent = false,
            hasVisualImage = true,
        )
        assertFalse("Unambiguous text list should stay fast with SoM inactive", plan.active)
        assertFalse(plan.needsDeepVisualReasoning)
    }

    // -------------------------------------------------------------------------
    // P0: LiveSubAgentEngine tap_mark resolution + fresh frame barrier
    // -------------------------------------------------------------------------

    @Test
    fun subAgent_tapMarkResolvesDeterministically_andRequestsFreshFrameForVisualGoals() = runBlocking {
        val nodes = listOf(
            makeNode(index = 10, text = "Card", rect = Rect(40, 320, 500, 1000), pkg = "com.example.shop", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 20, text = "Card", rect = Rect(580, 320, 1040, 1000), pkg = "com.example.shop", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val svc = FakeUniversalA11yService("com.example.shop", nodes)
        val rawJpeg = makeSolidJpeg(540, 1200, Color.LTGRAY)
        val freshFrameCalls = AtomicInteger(0)
        val executedSteps = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        val capturedPrompts = CopyOnWriteArrayList<String>()
        val capturedImages = CopyOnWriteArrayList<ByteArray?>()
        val plannerStep = AtomicInteger(0)
        val frameSeq = AtomicLong(7L)

        val runtime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { svc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            snapshotProvider = { svc.dumpScreenElements(it) },
            foregroundPackageProvider = { svc.currentPkg },
            settingsProvider = {
                AppSettings(liveUiSubAgentThinkingLevel = ThinkingLevel.OFF)
            },
            freshFrameProvider = { afterSeq, _, _, quality ->
                freshFrameCalls.incrementAndGet()
                assertEquals(7L, afterSeq)
                assertTrue("Expected sharp JPEG quality >= 80, got $quality", quality >= 80)
                rawJpeg
            },
            frameSeqProvider = { frameSeq.get() },
            uiPlannerWithImage = { prompt, img ->
                capturedPrompts.add(prompt)
                capturedImages.add(img)
                when (plannerStep.incrementAndGet()) {
                    1 -> Result.success("""{"done":false,"tool":"tap_mark","args":{"id":99},"reason":"bad mark"}""")
                    2 -> Result.success("""{"done":false,"tool":"tap_mark","args":{"id":2},"reason":"second visual card"}""")
                    else -> Result.success("""{"done":true,"summary":"Kartu kedua dibuka."}""")
                }
            },
        )

        val res = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "buka gambar kartu kedua di kanan",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson ->
                val obj = JSONObject(argsJson)
                executedSteps.add(tool to obj)
                // Simulate screen change after valid tap so verifier allows done=true.
                svc.currentNodes = listOf(
                    makeNode(index = 30, text = "Detail Kartu Kanan", rect = Rect(40, 200, 1000, 400), pkg = "com.example.shop"),
                )
                LiveActionExecutionResult("Tap", JSONObject().put("ok", true).put("matched", "Card"))
            },
        )

        assertTrue("Expected mission completed cleanly: ${res.responseJson}", res.responseJson.optBoolean("completed", false))
        assertTrue("Expected freshFrameProvider used on visual goal", freshFrameCalls.get() >= 1)
        assertTrue("Expected SOM_MARKS prompt block", capturedPrompts.first().contains("SOM_MARKS"))
        assertTrue("Expected annotated image sent to vision planner", capturedImages.first() != null && !capturedImages.first()!!.contentEquals(rawJpeg))
        assertEquals("Only valid mark [2] should execute", 1, executedSteps.size)
        assertEquals("tap_node", executedSteps.first().first)
        assertEquals(20, executedSteps.first().second.optInt("index"))
    }

    // -------------------------------------------------------------------------
    // P1: Universal guards — settings redirect, home block, menu opener, dynamic chrome, SoM redirect
    // -------------------------------------------------------------------------

    @Test
    fun orchestrator_blocksAmbiguousSubSettingsInsideThirdPartyApp_andBlocksHomeForAppRoot() = runBlocking {
        val svc = FakeUniversalA11yService(
            currentPkg = "com.example.messenger",
            currentNodes = listOf(
                makeNode(index = 1, text = "More options", rect = Rect(930, 110, 1050, 210), pkg = "com.example.messenger", zone = LiveGeometryGuard.ZONE_TOP_BAR),
                makeNode(index = 2, text = "Home", rect = Rect(40, 2220, 280, 2360), pkg = "com.example.messenger", zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            ),
        )
        val navMemory = LiveNavigationMemory()
        var activeUtterance = "buka setting privacy"
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { svc.currentPkg },
                launcherPackagesProvider = { setOf("com.android.launcher3") },
                activeUserUtteranceProvider = { activeUtterance },
                navigationMemory = navMemory,
            ),
            openAppHandler = { target ->
                LiveActionExecutionResult(
                    "open",
                    JSONObject().put("ok", true).put("package", "com.android.settings").put("verified", true),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // All universal sub-settings pages stay inside active third-party app unless explicit OS intent.
        for (page in listOf("privacy", "security", "notifications", "account", "storage", "language", "theme", "sound")) {
            val blocked = orchestrator.executeStep("open_settings", JSONObject().put("page", page).toString())
            assertFalse("Expected $page blocked inside third-party app", blocked.result.responseJson.optBoolean("ok", true))
            assertTrue("Expected blockedByContext=true for $page", blocked.result.responseJson.optBoolean("blockedByContext", false))
        }

        // Explicit OS qualifier unlocks system settings AND records origin app for auto-recovery.
        activeUtterance = "buka pengaturan hp android privacy"
        val allowedSystem = orchestrator.executeStep(
            "open_settings",
            JSONObject().put("page", "privacy").put("is_system_explicit", true).toString(),
        )
        assertTrue("Expected explicit OS settings allowed: ${allowedSystem.result.responseJson}", allowedSystem.result.responseJson.optBoolean("ok", false))
        assertEquals("com.example.messenger", navMemory.lastOriginAppBeforeJump()?.packageName)

        // Returning to an app's own start screen must NEVER trigger global_action("home").
        activeUtterance = "kembali ke halaman awal aplikasi"
        val blockedHome = orchestrator.executeStep("global_action", JSONObject().put("action", "home").toString())
        assertFalse(blockedHome.result.responseJson.optBoolean("ok", true))
        assertEquals("home_blocked_for_app_root", blockedHome.result.responseJson.optString("category"))

        // Explicit OS home screen request IS allowed.
        activeUtterance = "keluar ke home screen hp"
        val allowedHome = orchestrator.executeStep("global_action", JSONObject().put("action", "home").toString())
        assertTrue(allowedHome.result.responseJson.optBoolean("ok", false))
    }

    @Test
    fun intentGuard_dynamicChromeHeader_menuOpenerSynonym_andVisualAmbiguitySomRedirect() {
        val browserNodes = listOf(
            makeNode(index = 1, text = "example.com/feed", rect = Rect(120, 80, 960, 200), pkg = "com.android.chrome", zone = LiveGeometryGuard.ZONE_OMNIBOX),
            // Card starts at y=280 (< old hardcoded 22% = 528px, but > real chrome bottom 200px!).
            makeNode(index = 2, text = "Photo Sunset", rect = Rect(40, 280, 500, 900), pkg = "com.android.chrome", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val allowBelowRealChrome = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Photo Sunset",
            userIntent = "buka gambar sunset",
            screenNodes = browserNodes,
            isCoordinateTap = true,
            hitIndex = 2,
            tapPx = 270,
            tapPy = 420,
            screenW = 1080,
            screenH = 2400,
            hitZone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            hitInWebView = true,
            allowRawVisualCoordinateTap = true,
        )
        assertFalse("WebView card below actual chrome bottom must NOT be false-blocked: $allowBelowRealChrome", allowBelowRealChrome.blocked)

        val blockActualOmnibox = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "example.com/feed",
            userIntent = "buka gambar sunset",
            screenNodes = browserNodes,
            isCoordinateTap = true,
            hitIndex = 1,
            tapPx = 500,
            tapPy = 140,
            screenW = 1080,
            screenH = 2400,
            hitZone = LiveGeometryGuard.ZONE_OMNIBOX,
            hitInWebView = false,
        )
        assertTrue(blockActualOmnibox.blocked)
        assertEquals("media_target_header_mismatch", blockActualOmnibox.category)

        // Duplicate generic visual labels redirect raw voice tap_screen to delegate_ui_mission (SoM).
        val dupNodes = listOf(
            makeNode(index = 1, text = "Pin", rect = Rect(40, 320, 500, 980), pkg = "com.example.board", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 2, text = "Pin", rect = Rect(560, 320, 1020, 980), pkg = "com.example.board", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val somRedirect = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Pin",
            userIntent = "buka gambar yang pegang produk",
            screenNodes = dupNodes,
            isCoordinateTap = true,
            hitIndex = 1,
            tapPx = 270,
            tapPy = 650,
            screenW = 1080,
            screenH = 2400,
            hitZone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            hitInWebView = true,
            allowRawVisualCoordinateTap = false,
        )
        assertTrue("Expected raw voice tap blocked on ambiguous visual grid", somRedirect.blocked)
        assertTrue("Expected requiresVisualSubAgent=true", somRedirect.requiresVisualSubAgent)
        assertEquals("visual_ambiguity_use_som", somRedirect.category)

        // Sub-agent call (after SoM resolves) IS allowed.
        val subAgentAllowed = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Pin",
            userIntent = "buka gambar yang pegang produk",
            screenNodes = dupNodes,
            isCoordinateTap = true,
            hitIndex = 1,
            tapPx = 270,
            tapPy = 650,
            screenW = 1080,
            screenH = 2400,
            hitZone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            hitInWebView = true,
            allowRawVisualCoordinateTap = true,
        )
        assertFalse(subAgentAllowed.blocked)

        // Universal settings -> overflow/menu opener redirect when tapping wrong list/chat row.
        val chatListNodes = listOf(
            makeNode(index = 1, text = "More options", rect = Rect(930, 100, 1060, 200), pkg = "com.example.chatapp", zone = LiveGeometryGuard.ZONE_TOP_BAR),
            makeNode(index = 2, text = "Andi Wijaya", rect = Rect(40, 320, 1040, 480), pkg = "com.example.chatapp"),
        )
        val wrongRowForSettings = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Andi Wijaya",
            userIntent = "buka setting",
            screenNodes = chatListNodes,
            isCoordinateTap = true,
            hitIndex = 2,
            tapPx = 500,
            tapPy = 400,
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Expected unrelated chat row blocked when asking for settings", wrongRowForSettings.blocked)
        assertEquals("settings_menu_opener_mismatch", wrongRowForSettings.category)
        assertEquals(1, wrongRowForSettings.suggestedNodeIndex)
    }

    // -------------------------------------------------------------------------
    // P1: App matching token ranking (Google Chrome vs Google, universal names)
    // -------------------------------------------------------------------------

    @Test
    fun findBestAppMatch_ranksMultiWordAndAliasQueriesAccurately() {
        val apps = listOf(
            LaunchableAppInfo("Google", "com.google.android.googlequicksearchbox"),
            LaunchableAppInfo("Google Chrome", "com.android.chrome"),
            LaunchableAppInfo("Google Drive", "com.google.android.apps.docs"),
            LaunchableAppInfo("Music Player Pro", "com.example.musicpro"),
            LaunchableAppInfo("Music", "com.example.music"),
        )
        assertEquals("com.android.chrome", LiveDeviceActionExecutor.findBestAppMatch("google chrome", apps)?.packageName)
        assertEquals("com.android.chrome", LiveDeviceActionExecutor.findBestAppMatch("chrome", apps)?.packageName)
        assertEquals("com.google.android.googlequicksearchbox", LiveDeviceActionExecutor.findBestAppMatch("google", apps)?.packageName)
        assertEquals("com.example.music", LiveDeviceActionExecutor.findBestAppMatch("music", apps)?.packageName)
        assertEquals("com.example.musicpro", LiveDeviceActionExecutor.findBestAppMatch("music pro", apps)?.packageName)

        // When launcher labels browser simply "Chrome", alias group still resolves "google chrome".
        val shortLabelApps = listOf(
            LaunchableAppInfo("Google", "com.google.android.googlequicksearchbox"),
            LaunchableAppInfo("Chrome", "com.android.chrome"),
        )
        assertEquals("com.android.chrome", LiveDeviceActionExecutor.findBestAppMatch("google chrome", shortLabelApps)?.packageName)
    }

    // -------------------------------------------------------------------------
    // P1/P2: Coordinator auto-recovery, empty-promise nudge, dynamic calibration
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_autoRecoversToOriginApp_sendsSingleEmptyPromiseNudge_andUpdatesCalibration() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = RecordingUniversalLiveClient()
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "test-key",
                liveModelId = "gemini-live-1",
                liveDeviceControlEnabled = true,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
            ),
        )
        val svc = FakeUniversalA11yService(currentPkg = "com.android.settings", currentNodes = emptyList())
        LiveDeviceControlBridge.setService(svc)
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 540, 1200, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val coordinator = LiveSessionCoordinator(
            host = FakeTestHost(app, scope, settingsFlow),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = client,
            webRtcClient = null,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = executor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            val cbs = requireNotNull(client.lastCallbacks)
            cbs.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1. Dynamic calibration update fires when orientation/frame geometry changes mid-session.
            LiveScreenShareBridge.updateCaptureGeometry(2400, 1080, 1200, 540, 90, LiveDisplayGeometry.ORIENTATION_LANDSCAPE)
            assertTrue(coordinator.maybePushDynamicCalibrationUpdate())
            assertTrue(client.sentTextMessages.any { it.contains("[DISPLAY_CALIBRATION_UPDATE]") && it.contains("1200x540px") })
            val countAfterFirstCal = client.sentTextMessages.count { it.contains("[DISPLAY_CALIBRATION_UPDATE]") }
            // Repeating with identical geometry must NOT spam updates.
            assertFalse(coordinator.maybePushDynamicCalibrationUpdate())
            assertEquals(countAfterFirstCal, client.sentTextMessages.count { it.contains("[DISPLAY_CALIBRATION_UPDATE]") })

            // 2. Origin-app auto-recovery directive fires on user correction when currently in wrong app.
            executor.navigationMemory.recordAppTransition(
                fromPackage = "com.example.social",
                toPackage = "com.android.settings",
                reason = "open_settings:privacy",
            )
            client.sentTextMessages.clear()
            cbs.onInputTranscription("salah bukan di situ, maksudnya di aplikasi tadi", finished = true)
            assertTrue(
                "Expected [AUTO-RECOVERY] pointing back to com.example.social, got: ${client.sentTextMessages}",
                client.sentTextMessages.any { it.contains("[AUTO-RECOVERY]") && it.contains("com.example.social") },
            )

            // 3. Anti-empty-promise guard sends EXACTLY 1 execution nudge when model replies with promise/question & zero tool calls.
            client.sentTextMessages.clear()
            cbs.onOutputTranscription("Oke sebentar ya, saya akan buka sekarang.", finished = true)
            cbs.onTurnComplete()
            val nudgeCount = client.sentTextMessages.count { it.contains("[EXECUTION_REQUIRED]") }
            assertEquals("Expected 1 bounded empty-promise nudge, got ${client.sentTextMessages}", 1, nudgeCount)

            // Repeating turn without tool call for same utterance must NOT loop nudges.
            cbs.onInputTranscription("salah bukan di situ, maksudnya di aplikasi tadi", finished = true)
            cbs.onOutputTranscription("Mau saya buka sekarang?", finished = true)
            cbs.onTurnComplete()
            assertEquals(1, client.sentTextMessages.count { it.contains("[EXECUTION_REQUIRED]") })

            // Pure chit-chat without action intent must NEVER trigger an empty-promise nudge.
            assertFalse(
                coordinator.shouldSendEmptyPromiseNudge(
                    userUtterance = "halo apa kabar hari ini",
                    assistantText = "Halo! Aku baik, mau ngobrol apa?",
                    hadToolCall = false,
                ),
            )
            // Turn that DID execute a tool must NEVER trigger an empty-promise nudge.
            assertFalse(
                coordinator.shouldSendEmptyPromiseNudge(
                    userUtterance = "buka pengaturan",
                    assistantText = "Oke saya buka sekarang.",
                    hadToolCall = true,
                ),
            )
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun defaultSystemInstructionTemplate_isLeanAndPreservesUniversalRules() {
        val raw = javaClass.classLoader!!.getResourceAsStream("templates/live/default_system_instruction.tpl")!!
            .bufferedReader().use { it.readText() }
        val byteLen = raw.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected lean default_system_instruction.tpl (< 6000 bytes), got $byteLen", byteLen < 6_000)
        assertTrue(raw.contains("Set-of-Mark"))
        assertTrue(raw.contains("delegate_ui_mission"))
        assertTrue(raw.contains("global_action('home')"))
        assertTrue(raw.contains("coord_space='normalized'"))
        assertFalse("Should not contain app-specific hardcoding", raw.contains("Pinterest", ignoreCase = true))
        assertFalse("Should not contain app-specific hardcoding", raw.contains("WhatsApp", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        rect: Rect,
        pkg: String,
        screenW: Int = 1080,
        screenH: Int = 2400,
        zone: String = LiveGeometryGuard.ZONE_CONTENT,
        inWebView: Boolean = false,
        className: String = "android.widget.Button",
        clickable: Boolean = true,
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = "",
        className = className,
        packageName = pkg,
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX() / screenW.toFloat()) * 1000).toInt(),
        yNorm = ((rect.centerY() / screenH.toFloat()) * 1000).toInt(),
        observedScreenW = screenW,
        observedScreenH = screenH,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        px = rect.centerX(),
        py = rect.centerY(),
        zone = zone,
        inWebView = inWebView,
    )

    private fun makeSolidJpeg(w: Int, h: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private class FakeUniversalA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
    ) : LiveDeviceControlService() {
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override suspend fun executeGlobalActionSuspend(action: String): JSONObject =
            JSONObject().put("ok", true).put("action", action)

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
                        .put("py", n.py)
                        .put("inWebView", n.inWebView),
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
    }

    private class RecordingUniversalLiveClient : GeminiLiveClient(OkHttpClient()) {
        @Volatile
        var lastCallbacks: GeminiLiveCallbacks? = null
        val sentTextMessages = CopyOnWriteArrayList<String>()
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
        override fun sendTextMessage(text: String): Boolean {
            if (!connected) return false
            sentTextMessages.add(text)
            return true
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = connected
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

    private class FakeTestHost(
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
