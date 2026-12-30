package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end Robolectric verification for:
 * 1. Scroll double/triple-firing fixes (`DEFAULT_DEDUP_WINDOW_MS`, cross-tool scroll dedup,
 *    `onTurnComplete` cooldown preservation, delayed cloud `swipe_scroll`/`drag_swipe` dedup).
 * 2. Extra unrequested clicks fixes (Telegram `"buka setting"` single-step hard-stop,
 *    drawer opener -> Settings -> stop sequence, new-utterance unlock, YouTube fast-path
 *    `"klik kualitas"` -> delayed cloud `tap_node`/`tap_screen` dedup).
 * 3. YouTube video regression guards (`"klik pengaturan"` / `"icon gerigi"` never hitting
 *    `Pause` or `Cast`, interim settings never tapping `More options`, `LiveActionIntentGuard`
 *    blocking media/ad misclicks for Settings/Quality commands, `"Pengaturan akun"` not treated
 *    as an intermediate menu opener).
 * 4. Category A minor gaps (`frame_pixel` advertised in `LiveSubAgentEngine`, `endPx`/`endPy`
 *    scaled on `target="cursor"` arrow annotations, cursor coords attached on empty `scanScreenTree`).
 * 5. Category C & VAD padding (`prefixPaddingMs = 250`, `inputAudioTranscription.languageCodes`).
 * 6. Glued command-verb chunk merging safety (`"scroll"` + `"ke kanan"` vs `"mem"` + `"buka"`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveScrollStopAndVideoFixesE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveBalGuard.canDrawOverlaysOverride = { true }
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    // -------------------------------------------------------------------------
    // 1. FastPathDeduplicator: 6.5s window + cross-tool scroll & tap dedup
    // -------------------------------------------------------------------------

    @Test
    fun `deduplicator covers 6_5s window and blocks cross-tool scroll and tap duplicates`() {
        assertTrue(LiveFastCommandRouter.DEFAULT_DEDUP_WINDOW_MS >= 6_000L)
        val dedup = LiveFastCommandRouter.FastPathDeduplicator()
        val t0 = 10_000L

        // Fast-path swipe_scroll("right") blocks delayed swipe_scroll, scroll_until_found, and drag_swipe right.
        dedup.recordExecution("swipe_scroll", "right", nowMs = t0, utterance = "scroll ke kanan")
        assertTrue(
            dedup.shouldDeduplicate("swipe_scroll", JSONObject().put("direction", "right"), nowMs = t0 + 4_500L),
        )
        assertTrue(
            dedup.shouldDeduplicate("scroll_until_found", JSONObject().put("query", "x").put("direction", "right"), nowMs = t0 + 4_500L),
        )
        assertTrue(
            dedup.shouldDeduplicate(
                "drag_swipe",
                JSONObject().put("start_px", 200).put("start_py", 1200).put("end_px", 880).put("end_py", 1200),
                nowMs = t0 + 4_500L,
            ),
        )
        // Opposite direction is NOT deduplicated.
        assertFalse(
            dedup.shouldDeduplicate("swipe_scroll", JSONObject().put("direction", "left"), nowMs = t0 + 4_500L),
        )
        assertFalse(
            dedup.shouldDeduplicate(
                "drag_swipe",
                JSONObject().put("start_px", 880).put("start_py", 1200).put("end_px", 200).put("end_py", 1200),
                nowMs = t0 + 4_500L,
            ),
        )
        // Expired after 6.5s.
        assertFalse(
            dedup.shouldDeduplicate("swipe_scroll", JSONObject().put("direction", "right"), nowMs = t0 + 7_000L),
        )

        // Fast-path tap_element("Quality") blocks delayed tap_node / tap_screen on same or cleared turn utterance,
        // while allowing a genuinely NEW user utterance.
        val t1 = 20_000L
        dedup.recordExecution("tap_element", "Quality", nowMs = t1, utterance = "klik kualitas")
        assertTrue(
            dedup.shouldDeduplicate("tap_node", JSONObject().put("index", 4), nowMs = t1 + 3_000L, activeUtterance = "klik kualitas"),
        )
        assertTrue(
            dedup.shouldDeduplicate("tap_screen", JSONObject().put("px", 540).put("py", 1800), nowMs = t1 + 3_000L, activeUtterance = ""),
        )
        assertFalse(
            dedup.shouldDeduplicate("tap_node", JSONObject().put("index", 3), nowMs = t1 + 3_000L, activeUtterance = "klik advanced"),
        )
        // Intermediate menu opener ("Open navigation drawer") must NOT block the follow-up Settings tap.
        val t2 = 30_000L
        dedup.recordExecution("tap_element", "Open navigation drawer", nowMs = t2, utterance = "buka setting")
        assertFalse(
            dedup.shouldDeduplicate("tap_node", JSONObject().put("index", 5), nowMs = t2 + 1_000L, activeUtterance = "buka setting"),
        )
    }

    // -------------------------------------------------------------------------
    // 2. Coordinator E2E: Single "scroll ke kanan" fires ONCE (no 2x-3x scroll)
    // -------------------------------------------------------------------------

    @Test
    fun `coordinator executes scroll ke kanan exactly once across turn complete and delayed cloud tools`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var coordinatorRef: LiveSessionCoordinator? = null
        try {
            val fastExecCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val standardExecCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val harness = createCoordinatorHarness(scope, fastExecCalls, standardExecCalls) { _, _ ->
                LiveActionExecutionResult("Geser kanan", JSONObject().put("ok", true).put("direction", "right"))
            }
            coordinatorRef = harness.coordinator
            val cb = harness.connectAndGoLive()

            // Interim + final + turnComplete + trailing duplicate transcript bubble.
            cb.onInputTranscription("scroll", finished = false)
            cb.onInputTranscription("ke kanan", finished = true)
            awaitCondition { fastExecCalls.size == 1 }
            // Ensure glued command chunk without spaces merges cleanly into "scroll ke kanan".
            assertTrue(
                "Expected merged utterance with space, got: ${harness.coordinator.uiState.value.transcripts.map { it.text }}",
                harness.coordinator.uiState.value.transcripts.any { it.role == "user" && it.text.contains("scroll ke kanan", ignoreCase = true) },
            )
            assertEquals("swipe_scroll", fastExecCalls[0].first)
            assertEquals("right", JSONObject(fastExecCalls[0].second).optString("direction"))

            // onTurnComplete followed by trailing duplicate "scroll ke kanan" within 2.8s cooldown.
            cb.onTurnComplete()
            cb.onInputTranscription("scroll ke kanan", finished = true)
            Thread.sleep(60L)
            assertEquals("Trailing duplicate transcript must NOT re-fire scroll", 1, fastExecCalls.size)

            // Delayed cloud ToolCalls (swipe_scroll + matching drag_swipe) must be deduplicated silently.
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "cloud-scroll-right",
                        name = "swipe_scroll",
                        argsJson = JSONObject().put("direction", "right").put("amount", "medium").toString(),
                    ),
                    LiveToolCall(
                        id = "cloud-drag-right",
                        name = "drag_swipe",
                        argsJson = JSONObject().put("start_px", 180).put("start_py", 1200).put("end_px", 900).put("end_py", 1200).toString(),
                    ),
                ),
            )
            awaitCondition { harness.rtc.toolResponses.size == 2 }
            assertEquals("Cloud follow-up scrolls must NOT execute", 0, standardExecCalls.size)
            harness.rtc.toolResponses.forEach { (_, _, resp) ->
                assertTrue(resp.optBoolean("deduplicatedByFastPath", false))
                assertEquals("SILENT_MODE_NO_AUDIO", resp.optString("speechPolicy"))
            }
            // Subword chunk merging must NOT inject a space inside "mem" + "buka" -> "membuka".
            cb.onTurnComplete()
            cb.onInputTranscription("mem", finished = false)
            cb.onInputTranscription("buka", finished = true)
            awaitCondition {
                harness.coordinator.uiState.value.transcripts.any {
                    it.role == "user" && it.text.contains("membuka", ignoreCase = true)
                }
            }
        } finally {
            runCatching { coordinatorRef?.stopLiveSession() }
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Coordinator E2E: Telegram "buka setting" hard-stop & drawer-then-settings
    // -------------------------------------------------------------------------

    @Test
    fun `coordinator stops extra taps after Telegram Settings opens while allowing drawer opener first`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var coordinatorRef: LiveSessionCoordinator? = null
        try {
            val fastExecCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val standardExecCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val harness = createCoordinatorHarness(scope, fastExecCalls, standardExecCalls) { name, argsJson ->
                val args = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
                val matched = when {
                    name == "tap_node" && args.optInt("index") == 0 -> "Open navigation drawer"
                    name == "tap_node" && args.optInt("index") == 5 -> "Settings"
                    name == "tap_node" && args.optInt("index") == 8 -> "Privacy and Security"
                    name == "tap_node" && args.optInt("index") == 9 -> "Notifications"
                    else -> "Unknown"
                }
                LiveActionExecutionResult(
                    summaryLabel = "Tap \"$matched\"",
                    responseJson = JSONObject().put("ok", true).put("matched", matched).put("screenChanged", true),
                )
            }
            coordinatorRef = harness.coordinator
            val cb = harness.connectAndGoLive()

            // Turn 1: User in Telegram says "buka setting".
            cb.onInputTranscription("buka setting", finished = true)
            // Step 1: drawer opener ("Open navigation drawer") MUST be allowed to proceed.
            cb.onToolCalls(
                listOf(LiveToolCall("tg-drawer", "tap_node", JSONObject().put("index", 0).toString())),
            )
            awaitCondition { harness.rtc.toolResponses.size == 1 }
            assertEquals(1, standardExecCalls.size)

            // Step 2: Settings tap succeeds AND locks; Step 3: extra click in same batch MUST be hard-stopped!
            cb.onToolCalls(
                listOf(
                    LiveToolCall("tg-settings", "tap_node", JSONObject().put("index", 5).toString()),
                    LiveToolCall("tg-extra-batch", "tap_node", JSONObject().put("index", 9).toString()),
                ),
            )
            awaitCondition { harness.rtc.toolResponses.size == 3 }
            assertEquals("Only drawer + Settings should execute", 2, standardExecCalls.size)
            val batchBlockedResp = harness.rtc.toolResponses.first { it.first == "tg-extra-batch" }.third
            assertTrue(batchBlockedResp.optBoolean("stoppedAfterSingleStep", false))
            assertEquals("SILENT_MODE_NO_AUDIO", batchBlockedResp.optString("speechPolicy"))

            // Step 4: Separate follow-up cloud call in the same utterance MUST also be hard-stopped!
            cb.onToolCalls(
                listOf(LiveToolCall("tg-extra-follow", "tap_node", JSONObject().put("index", 8).toString())),
            )
            awaitCondition { harness.rtc.toolResponses.size == 4 }
            assertEquals(2, standardExecCalls.size)
            assertTrue(harness.rtc.toolResponses.last().third.optBoolean("stoppedAfterSingleStep", false))

            // Turn 2: User explicitly gives a NEW command "klik privasi" -> MUST be allowed!
            cb.onTurnComplete()
            cb.onInputTranscription("klik privasi", finished = true)
            cb.onToolCalls(
                listOf(LiveToolCall("tg-new-cmd", "tap_node", JSONObject().put("index", 8).toString())),
            )
            awaitCondition { harness.rtc.toolResponses.size == 5 }
            assertEquals("New explicit command must execute", 3, standardExecCalls.size)
            assertFalse(harness.rtc.toolResponses.last().third.optBoolean("stoppedAfterSingleStep", false))
        } finally {
            runCatching { coordinatorRef?.stopLiveSession() }
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Video YouTube regressions: Settings/Gerigi/Quality routing & wrong-tap guard
    // -------------------------------------------------------------------------

    @Test
    fun `youtube video regressions reject Pause Cast and Ad taps for settings or quality commands`() {
        val nowMs = 50_000L
        val pauseNode = makeNode(0, desc = "Pause video", rect = Rect(440, 260, 640, 460))
        val castNode = makeNode(1, desc = "Cast. Disconnected", rect = Rect(740, 120, 840, 220))
        val settingsNode = makeNode(2, desc = "Video settings", rect = Rect(950, 120, 1050, 220))
        val moreNode = makeNode(3, desc = "More options", rect = Rect(950, 120, 1050, 220))
        val qualityNode = makeNode(4, text = "Quality", rect = Rect(40, 1400, 1040, 1520))
        val adWatchNode = makeNode(5, text = "Watch", rect = Rect(40, 2100, 500, 2240))

        // 4a. "klik pengaturan" hits Video settings, NEVER Pause/Cast.
        val snapWithSettings = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.google.android.youtube",
            nodes = listOf(pauseNode, castNode, settingsNode),
            capturedAtMs = nowMs,
        )
        val matchedSettings = LiveFastCommandRouter.match(
            rawTranscript = "klik pengaturan",
            standbySnapshot = snapWithSettings,
            nowMs = nowMs,
            isInterim = false,
        )
        assertNotNull(matchedSettings)
        assertEquals("Video settings", matchedSettings!!.summaryLabel)

        // 4b. On interim transcript without direct Settings node, MUST NOT tap More options.
        val snapWithoutSettings = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.google.android.youtube",
            nodes = listOf(pauseNode, castNode, moreNode),
            capturedAtMs = nowMs,
        )
        assertNull(
            LiveFastCommandRouter.match(
                rawTranscript = "buka pengaturan",
                standbySnapshot = snapWithoutSettings,
                nowMs = nowMs,
                isInterim = true,
            ),
        )

        // 4c. LiveActionIntentGuard blocks tap_node/tap_element hitting Pause/Cast for "icon gerigi" / "pengaturan".
        val screenWithSettings = listOf(pauseNode, castNode, settingsNode)
        val pauseBlock = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Pause video",
            userIntent = "klik pengaturan itu yang icon gerigi",
            screenNodes = screenWithSettings,
            isCoordinateTap = false,
            hitIndex = 0,
        )
        assertTrue(pauseBlock.blocked)
        assertEquals("settings_target_mismatch", pauseBlock.category)
        assertEquals(2, pauseBlock.suggestedNodeIndex)

        val castBlock = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Select a device",
            userIntent = "itu yang icon gerigi",
            screenNodes = screenWithSettings,
            isCoordinateTap = false,
            hitIndex = 1,
        )
        assertTrue(castBlock.blocked)
        assertEquals("settings_target_mismatch", castBlock.category)

        // 4d. LiveActionIntentGuard blocks tapping ad CTA ("Watch") when user asked for "kualitas".
        val qualityBlock = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Watch",
            userIntent = "klik kualitas",
            screenNodes = listOf(qualityNode, adWatchNode),
            isCoordinateTap = false,
            hitIndex = 5,
        )
        assertTrue(qualityBlock.blocked)
        assertEquals("quality_target_mismatch", qualityBlock.category)
        assertEquals(4, qualityBlock.suggestedNodeIndex)

        // 4e. Bilingual synonyms & intermediate-opener boundary checks.
        assertTrue(LiveElementMatcher.expandQueryTerms("gerigi").contains("settings"))
        assertTrue(LiveElementMatcher.expandQueryTerms("kualitas").contains("quality"))
        assertFalse(LiveFastCommandRouter.isIntermediateMenuOpenerLabel("Pengaturan akun"))
        assertFalse(LiveFastCommandRouter.isIntermediateMenuOpenerLabel("Video settings"))
        assertTrue(LiveFastCommandRouter.isIntermediateMenuOpenerLabel("Open navigation drawer"))
        assertTrue(LiveFastCommandRouter.isIntermediateMenuOpenerLabel("More options"))
    }

    // -------------------------------------------------------------------------
    // 5. Category A minor gaps + GeminiLiveProtocol VAD/languageCodes
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `sub-agent prompt exposes frame_pixel and protocol configures 250ms padding with id-ID and en-US`() = runBlocking {
        // 5a. Sub-agent prompt includes frame_pixel when IMAGE_FRAME is attached.
        val sampleFrame = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(540 * 1200) { 0xFF203040.toInt() }, 540, 1200),
            jpegQuality = 60,
            maxEdgePx = 1200,
        )!!
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            override fun activeFrameDimensions(): Pair<Int, Int> = 540 to 1200
            override fun getCurrentForegroundPackage(): String = "com.example"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example")
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("frameWidthPx", 540)
                .put("frameHeightPx", 1200)
                .put("elementCount", 0)
                .put("elements", org.json.JSONArray())
            override fun extractScreenDigest(maxItems: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example")
                .put("items", org.json.JSONArray())
        }
        LiveDeviceControlBridge.setService(fakeSvc)
        val capturedPrompt = AtomicReference("")
        val runtime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { fakeSvc },
            settleDelayFn = { _ -> },
            requestImmediateFrame = {},
            foregroundPackageProvider = { "com.example" },
            latestFrameJpegProvider = { sampleFrame },
            uiPlannerWithImage = { prompt, _ ->
                capturedPrompt.set(prompt)
                Result.success("""{"done":true,"verification":"ok","summary":"done"}""")
            },
        )
        LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Test frame pixel prompt",
            maxStepsRaw = 2,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, _ -> error("should finish") },
        )
        val prompt = capturedPrompt.get()
        assertTrue("Expected IMAGE_FRAME in prompt: $prompt", prompt.contains("IMAGE_FRAME: 540x1200px"))
        assertTrue("Expected coord_space='frame_pixel' in rule 4: $prompt", prompt.contains("'frame_pixel'"))

        // 5b. GeminiLiveProtocol config verification.
        val setup = JSONObject(
            GeminiLiveProtocol.buildSetupJson(
                LiveSessionConfig(modelId = "models/gemini-live-1", voiceName = "Puck"),
            ),
        ).getJSONObject("setup")
        assertEquals(
            250,
            setup.getJSONObject("realtimeInputConfig")
                .getJSONObject("automaticActivityDetection")
                .getInt("prefixPaddingMs"),
        )
        val langs = setup.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes")
        assertEquals(listOf("id-ID", "en-US"), listOf(langs.getString(0), langs.getString(1)))
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `target cursor arrow scales frame_pixel endPx endPy and preserves cursor coords on empty dump`() = runBlocking {
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(
            frameWidthPx = 540,
            frameHeightPx = 1200,
            displayWidthPx = 1080,
            displayHeightPx = 2400,
            rotationDegrees = 0,
            orientation = "portrait",
        )
        val svc = createServiceWithAttachedCursor(portraitMetrics(), rootNode = null, frameDims = 540 to 1200)
        val controller = svc.cursorOverlayController!!
        controller.moveToAndAwait(px = 300f, py = 600f, awaitArrival = true, actionLabel = "Tes")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(300 to 600, controller.getCurrentCursorPositionPx())

        val arrowRes = svc.showScreenAnnotation(
            style = "arrow",
            coordSpace = "frame_pixel",
            endPx = 270.0,
            endPy = 600.0,
            target = "cursor",
        )
        assertTrue("Expected ok=true: $arrowRes", arrowRes.optBoolean("ok", false))
        assertEquals("cursor", arrowRes.optString("targetResolved"))
        assertEquals(300, arrowRes.optInt("px"))
        assertEquals(600, arrowRes.optInt("py"))
        // 270/540 * 1080 = 540, 600/1200 * 2400 = 1200 (scaled from frame_pixel -> display px!).
        assertEquals(540, arrowRes.optInt("endPx"))
        assertEquals(1200, arrowRes.optInt("endPy"))

        // Empty Accessibility dump still includes cursor coordinates.
        val emptyDump = svc.dumpScreenElements(maxElements = 20)
        assertFalse(emptyDump.optBoolean("ok", true))
        assertEquals(300, emptyDump.optInt("cursorPx"))
        assertEquals(600, emptyDump.optInt("cursorPy"))
        assertTrue(emptyDump.has("cursorX"))
        assertTrue(emptyDump.has("cursorY"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private data class CoordinatorHarness(
        val coordinator: LiveSessionCoordinator,
        val rtc: FakeLiveTransport,
    ) {
        fun connectAndGoLive(): GeminiLiveCallbacks {
            coordinator.startLiveSession()
            awaitCondition { rtc.connectCount == 1 }
            val cb = rtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            return cb
        }
    }

    private fun createCoordinatorHarness(
        scope: CoroutineScope,
        fastExecCalls: CopyOnWriteArrayList<Pair<String, String>>,
        standardExecCalls: CopyOnWriteArrayList<Pair<String, String>>,
        standardExecHandler: (String, String) -> LiveActionExecutionResult,
    ): CoordinatorHarness {
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaKeyVideoFixTest123456",
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveDeviceControlEnabled = true,
            ),
        )
        val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
        val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
        val fakeExecutor = object : LiveDeviceActionExecutor(app) {
            override fun prewarmAppCache(force: Boolean) {}
            override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                fastExecCalls.add(name to argsJson)
                return LiveActionExecutionResult(
                    summaryLabel = "Fast $name",
                    responseJson = JSONObject().put("ok", true).put("fastPath", true),
                )
            }
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                standardExecCalls.add(name to argsJson)
                return standardExecHandler(name, argsJson)
            }
        }
        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settingsFlow),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            liveClient = fakeWs,
            audioEngine = FakeAudioEngine(app),
            webRtcClient = fakeRtc,
            overlayController = NoOpOverlay(app),
            actionExecutor = fakeExecutor,
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )
        return CoordinatorHarness(coordinator, fakeRtc)
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        rect: Rect = Rect(100, 100, 200, 200),
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = "",
        className = "android.widget.Button",
        packageName = "com.google.android.youtube",
        windowType = "app",
        rect = rect,
        xNorm = 500,
        yNorm = 500,
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = true,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        checked = false,
        checkable = false,
        zone = LiveGeometryGuard.ZONE_CONTENT,
    )

    private fun portraitMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
        widthPx = 1080,
        heightPx = 2400,
        densityDpi = 420,
        rotationDegrees = 0,
        orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
    )

    private fun createServiceWithAttachedCursor(
        metrics: LiveDisplayGeometry.RealDisplayMetrics,
        rootNode: AccessibilityNodeInfo? = null,
        frameDims: Pair<Int, Int>? = null,
    ): LiveDeviceControlService {
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = metrics
            override fun activeFrameDimensions(): Pair<Int, Int> = frameDims ?: super.activeFrameDimensions()
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                if (rootNode != null) listOf(rootNode to "app") else emptyList()
        }
        val controller = svc.cursorOverlayController!!
        controller.addViewOverrideForTest = { _, _, _ -> }
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        return svc
    }

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        private val settingsFlow: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "live_video_fix_test"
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

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun stop() {}
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeLiveTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsTextInput: Boolean,
        override val supportsRawVideoTrack: Boolean,
    ) : GeminiLiveClient(OkHttpClient()) {
        @Volatile var connectCount: Int = 0
        val callbacks = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connectedFlag = false

        override val isConnected: Boolean
            get() = connectedFlag

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCount += 1
            this.callbacks.add(callbacks)
            connectedFlag = true
        }
        override fun disconnect() {
            connectedFlag = false
        }
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }
        override fun currentRouteLabel(): String = "WebRTC"
    }

    companion object {
        private fun awaitCondition(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (predicate()) return
                Thread.sleep(10L)
            }
            assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
        }
    }
}
