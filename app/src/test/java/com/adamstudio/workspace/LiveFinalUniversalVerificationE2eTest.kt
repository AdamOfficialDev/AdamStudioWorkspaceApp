package com.adamstudio.workspace

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LivePromptCatalog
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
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

/**
 * Final comprehensive verification suite covering full HTTP vertical slices,
 * edge cases, stale-state transitions, false-positive guards, and session-restart
 * cleanup for all universal P0–P2 Live grounding & recovery upgrades.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveFinalUniversalVerificationE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.telemetry.reset()
        LiveBalGuard.canDrawOverlaysOverride = { true }
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.telemetry.reset()
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    // -------------------------------------------------------------------------
    // 1. Real HTTP vertical slice: adaptive thinking promotion & clean demotion
    // -------------------------------------------------------------------------

    @Test
    fun httpVerticalSlice_promotesThinkingAndTokensOnAmbiguousVisualGrid_thenDemotesOnSimpleScreen() = runBlocking {
        val rawJpeg = makeSolidJpeg(540, 1200, Color.WHITE)
        val capturedPayloads = CopyOnWriteArrayList<JSONObject>()
        val stepCounter = AtomicInteger(0)

        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
                val reply = when (stepCounter.incrementAndGet()) {
                    1 -> """{"done":false,"tool":"tap_mark","args":{"id":2},"reason":"holding red box"}"""
                    else -> """{"done":true,"verification":"Detail page visible","summary":"Kartu terpilih."}"""
                }
                val body = JSONObject()
                    .put(
                        "candidates",
                        JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", reply))),
                            ),
                        ),
                    ).toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val harnessRt = HarnessRuntime(
            quickClient = okHttp,
            streamClient = okHttp,
            gitHubClient = GitHubClient(okHttp),
            daytonaClient = DaytonaClient(okHttp),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )

        val visualGridNodes = listOf(
            makeNode(index = 1, text = "Card", rect = Rect(40, 320, 500, 1000), pkg = "com.example.visual", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 2, text = "Card", rect = Rect(580, 320, 1040, 1000), pkg = "com.example.visual", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val detailPageNodes = listOf(
            makeNode(index = 10, text = "Detail Produk", rect = Rect(40, 260, 1000, 420), pkg = "com.example.visual"),
            makeNode(index = 11, text = "Bagikan", rect = Rect(40, 520, 500, 660), pkg = "com.example.visual"),
        )
        val svc = FakeA11yService("com.example.visual", visualGridNodes)

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                foregroundPackageProvider = { svc.currentPkg },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { rawJpeg },
                freshFrameProvider = { _, _, _, _ -> rawJpeg },
                harnessRuntimeProvider = { harnessRt },
                settingsProvider = {
                    AppSettings(
                        apiKey = "AIzaFinalTestKey",
                        liveUiSubAgentThinkingLevel = ThinkingLevel.OFF,
                    )
                },
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        val result = orchestrator.executeStep(
            "delegate_ui_mission",
            JSONObject().put("goal", "buka gambar yang pegang kotak merah").put("max_steps", 4).toString(),
        ).result.responseJson

        assertTrue("Expected completed mission: $result", result.optBoolean("completed", false))
        assertEquals("Expected 2 HTTP planner calls (grid + detail)", 2, capturedPayloads.size)

        // Step 1 (ambiguous duplicate visual grid): promoted to LOW + 768 tokens + annotated SoM JPEG bytes.
        val step1Gen = capturedPayloads[0].getJSONObject("generationConfig")
        assertEquals(768, step1Gen.getInt("maxOutputTokens"))
        assertEquals("LOW", step1Gen.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        val step1Parts = capturedPayloads[0].getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        val step1Prompt = step1Parts.getJSONObject(0).getString("text")
        assertTrue(step1Prompt.contains("SOM_MARKS"))
        val sentImgBytes = Base64.decode(
            step1Parts.getJSONObject(1).getJSONObject("inlineData").getString("data"),
            Base64.DEFAULT,
        )
        assertFalse("HTTP payload image must contain drawn SoM boxes (differ from blank raw)", rawJpeg.contentEquals(sentImgBytes))

        // Step 2 (unambiguous text detail screen): cleanly demoted back to default 384 / OFF (zero stale promotion leak!).
        // Update: note svc switched inside openApp/tap; assert step 2 happened cleanly with valid payload.
        assertEquals(2, capturedPayloads.size)
        val step2Gen = capturedPayloads[1].getJSONObject("generationConfig")
        assertEquals(384, step2Gen.getInt("maxOutputTokens"))
        assertEquals("OFF", step2Gen.getJSONObject("thinkingConfig").getString("thinkingLevel"))
    }

    // -------------------------------------------------------------------------
    // 2. SoM edge cases: unlabeled images, landscape, 42-mark cap, corrupt JPEG, synthetic fallback
    // -------------------------------------------------------------------------

    @Test
    fun somAnnotator_handlesUnlabeledImages_landscapeOrder_maxCap_andCorruptJpegGracefully() = runBlocking {
        // Unlabeled interactive image cards trigger deep visual reasoning and <image> prompt tag.
        val unlabeledNodes = listOf(
            makeNode(index = 1, text = "", rect = Rect(60, 320, 500, 960), pkg = "com.example.media", className = "android.widget.ImageView"),
            makeNode(index = 2, text = "", rect = Rect(560, 320, 1000, 960), pkg = "com.example.media", className = "android.widget.ImageView"),
        )
        val unlabeledPlan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "pilih foto pertama di kiri",
            nodes = unlabeledNodes,
            screenW = 1080,
            screenH = 2400,
            hasVisualImage = true,
        )
        assertTrue(unlabeledPlan.active)
        assertTrue(unlabeledPlan.needsDeepVisualReasoning)
        assertTrue(unlabeledPlan.unlabeledCount >= 2)
        assertTrue(unlabeledPlan.formatPromptBlock().contains("<image>"))

        // Landscape 2400x1080 reading order (row 0 left→right, then row 1 left→right).
        val landscapeNodes = listOf(
            makeNode(index = 4, text = "Pin", rect = Rect(1280, 580, 2280, 980), pkg = "com.example.land", screenW = 2400, screenH = 1080, inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 2, text = "Pin", rect = Rect(1280, 140, 2280, 520), pkg = "com.example.land", screenW = 2400, screenH = 1080, inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 3, text = "Pin", rect = Rect(120, 580, 1120, 980), pkg = "com.example.land", screenW = 2400, screenH = 1080, inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(index = 1, text = "Pin", rect = Rect(120, 140, 1120, 520), pkg = "com.example.land", screenW = 2400, screenH = 1080, inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
        )
        val landscapePlan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "klik gambar kanan atas",
            nodes = landscapeNodes,
            screenW = 2400,
            screenH = 1080,
            hasVisualImage = true,
        )
        assertEquals(listOf(1, 2, 3, 4), landscapePlan.marks.map { it.nodeIndex })
        assertTrue(landscapePlan.marks[1].centerXNorm > 500 && landscapePlan.marks[1].centerYNorm < 500)

        // Cap strictly at DEFAULT_MAX_MARKS (42) even with 65 distinct visual cards.
        val manyNodes = (0 until 65).map { i ->
            val col = i % 5
            val row = i / 5
            makeNode(
                index = i,
                text = "Card",
                rect = Rect(col * 210 + 10, row * 170 + 100, col * 210 + 195, row * 170 + 250),
                pkg = "com.example.grid",
                inWebView = true,
                zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
                className = "android.widget.ImageView",
            )
        }
        val cappedPlan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "pilih kartu biru",
            nodes = manyNodes,
            screenW = 1080,
            screenH = 2400,
            hasVisualImage = true,
        )
        assertEquals(LiveSetOfMarkAnnotator.DEFAULT_MAX_MARKS, cappedPlan.marks.size)

        // Corrupted / empty JPEG never crashes annotateJpeg.
        val garbage = byteArrayOf(0x01, 0x02, 0x03)
        assertTrue(garbage.contentEquals(LiveSetOfMarkAnnotator.annotateJpeg(garbage, landscapePlan)))
        val empty = byteArrayOf()
        assertTrue(empty.contentEquals(LiveSetOfMarkAnnotator.annotateJpeg(empty, landscapePlan)))

        // Inactive plan returns exact raw reference without touching bytes.
        val validRaw = makeSolidJpeg(200, 400, Color.CYAN)
        assertTrue(validRaw.contentEquals(LiveSetOfMarkAnnotator.annotateJpeg(validRaw, LiveSetOfMarkAnnotator.SomAnnotationPlan.INACTIVE)))

        // Synthetic unindexed mark resolution returns normalized 0..1000 fallback coordinate contract.
        val syntheticMark = LiveSetOfMarkAnnotator.SomMark(
            markId = 1,
            nodeIndex = -1,
            label = "",
            rect = Rect(100, 200, 500, 600),
            centerXNorm = 278,
            centerYNorm = 167,
            centerPx = 300,
            centerPy = 400,
            row = 0,
            col = 0,
            positionHint = "row1-col1",
            isDuplicateLabel = false,
            isUnlabeled = true,
            inWebView = true,
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            isImageLike = true,
        )
        assertEquals(-1, syntheticMark.nodeIndex)
        assertEquals(278, syntheticMark.centerXNorm)
        assertEquals(167, syntheticMark.centerYNorm)
        assertTrue(syntheticMark.toPromptLine().contains("norm=(278,167)"))
    }

    // -------------------------------------------------------------------------
    // 3. Fresh frame barrier, timeout fallback, quality >= 84, and privacy pause
    // -------------------------------------------------------------------------

    @Test
    fun screenShareBridge_awaitFreshFrameJpeg_waitsForNewerSeq_handlesTimeout_andRespectsPrivacy() = runBlocking {
        val sharpFrame = makeSolidJpeg(320, 640, Color.GREEN)
        var requestedQuality = -1
        var requestedMaxEdge = -1
        LiveScreenShareBridge.setSharingActive(true, "540×1200")
        LiveScreenShareBridge.sharpFrameJpegProvider = { maxEdge, quality ->
            requestedMaxEdge = maxEdge
            requestedQuality = quality
            sharpFrame
        }

        val initialSeq = LiveScreenShareBridge.telemetry.currentFrameSeq()
        val producer = launch(Dispatchers.Default) {
            delay(35L)
            LiveScreenShareBridge.telemetry.recordFrameCapture(captureMs = 2L, encodeMs = 3L, sent = true)
        }
        val fresh = LiveScreenShareBridge.awaitFreshFrameJpeg(
            afterSeq = initialSeq,
            timeoutMs = 500L,
            maxEdgePx = 1024,
            jpegQuality = 84,
        )
        producer.join()
        assertNotNull(fresh)
        assertEquals(1024, requestedMaxEdge)
        assertEquals(84, requestedQuality)
        assertTrue(LiveScreenShareBridge.telemetry.currentFrameSeq() > initialSeq)

        // Timeout fallback returns latest sharp frame cleanly instead of hanging forever.
        val afterTimeout = LiveScreenShareBridge.awaitFreshFrameJpeg(
            afterSeq = LiveScreenShareBridge.telemetry.currentFrameSeq() + 99L,
            timeoutMs = 60L,
            maxEdgePx = 1024,
            jpegQuality = 84,
        )
        assertNotNull(afterTimeout)

        // Privacy pause immediately blocks both sharp and fresh frame capture.
        LiveScreenShareBridge.setPrivacyPaused(true)
        assertNull(LiveScreenShareBridge.captureSharpFrameJpeg())
        assertNull(LiveScreenShareBridge.awaitFreshFrameJpeg(afterSeq = 0L, timeoutMs = 50L))
    }

    // -------------------------------------------------------------------------
    // 4. LiveNavigationMemory origin-app lifecycle, TTL expiry & privacy shield
    // -------------------------------------------------------------------------

    @Test
    fun navigationMemory_enforcesPrivacyShield_samePkgSkip_ttlExpiry_andSelfOriginFilter() {
        val mem = LiveNavigationMemory()
        // Sensitive banking package must NEVER be stored as origin app.
        mem.recordAppTransition(fromPackage = "com.bca.mobile", toPackage = "com.android.settings", reason = "test", nowMs = 1_000L)
        assertNull(mem.lastOriginAppBeforeJump(nowMs = 1_100L))

        // Same-package transition must be ignored.
        mem.recordAppTransition(fromPackage = "com.example.notes", toPackage = "com.example.notes", reason = "noop", nowMs = 1_000L)
        assertNull(mem.lastOriginAppBeforeJump(nowMs = 1_100L))

        // Valid third-party origin persists within TTL and surfaces ONLY when viewing a different app.
        mem.recordAppTransition(fromPackage = "com.example.notes", toPackage = "com.android.settings", reason = "open_settings:privacy", nowMs = 1_000L)
        assertEquals("com.example.notes", mem.lastOriginAppBeforeJump(maxAgeMs = 10_000L, nowMs = 5_000L)?.packageName)
        mem.recordScreen("com.android.settings", listOf(makeNode(1, "Privacy", rect = Rect(40, 300, 1000, 420), pkg = "com.android.settings")), nowMs = 5_000L)
        assertTrue(mem.buildContextSummary("com.android.settings").contains("originApp=com.example.notes"))

        mem.recordScreen("com.example.notes", listOf(makeNode(1, "Catatan", rect = Rect(40, 300, 1000, 420), pkg = "com.example.notes")), nowMs = 5_000L)
        assertFalse(mem.buildContextSummary("com.example.notes").contains("originApp="))

        // After TTL expires, stale origin clears automatically.
        assertNull(mem.lastOriginAppBeforeJump(maxAgeMs = 10_000L, nowMs = 20_000L))

        // clearPackage and reset wipe origin cleanly.
        mem.recordAppTransition(fromPackage = "com.example.alpha", toPackage = "com.android.settings", reason = "jump", nowMs = 30_000L)
        mem.clearPackage("com.example.alpha")
        assertNull(mem.lastOriginAppBeforeJump(nowMs = 30_500L))

        mem.recordAppTransition(fromPackage = "com.example.beta", toPackage = "com.android.settings", reason = "jump", nowMs = 31_000L)
        mem.reset()
        assertNull(mem.lastOriginAppBeforeJump(nowMs = 31_500L))
    }

    // -------------------------------------------------------------------------
    // 5. Coordinator stale-state cleanup across session restart & tool-call turn reset
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_resetsRecoveryNudgeAndCalibrationStateCleanlyAcrossSessionRestart() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val client = RecordingClient()
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "test-key",
                liveModelId = "gemini-live-1",
                liveDeviceControlEnabled = true,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
            ),
        )
        val svc = FakeA11yService("com.android.settings", emptyList())
        LiveDeviceControlBridge.setService(svc)
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 540, 1200, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settingsFlow),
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
            // Session 1
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            var cbs = requireNotNull(client.lastCallbacks)
            cbs.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Turn WITH tool call must NOT emit empty-promise nudge, and resets flag for next turn.
            cbs.onInputTranscription("buka pengaturan", finished = true)
            cbs.onToolCalls(listOf(LiveToolCall("c1", "observe_screen", "{}")))
            cbs.onOutputTranscription("Oke saya cek dulu.", finished = true)
            cbs.onTurnComplete()
            assertEquals(0, client.sentTextMessages.count { it.contains("[EXECUTION_REQUIRED]") })

            // Next turn WITHOUT tool call MUST emit 1 nudge.
            cbs.onInputTranscription("buka menu profil sekarang", finished = true)
            cbs.onOutputTranscription("Oke sebentar saya buka.", finished = true)
            cbs.onTurnComplete()
            assertEquals(1, client.sentTextMessages.count { it.contains("[EXECUTION_REQUIRED]") })

            // Push landscape calibration update.
            LiveScreenShareBridge.updateCaptureGeometry(2400, 1080, 1200, 540, 90, LiveDisplayGeometry.ORIENTATION_LANDSCAPE)
            assertTrue(coordinator.maybePushDynamicCalibrationUpdate())

            // Stop & start Session 2 -> ALL per-session dedupe keys must be wiped cleanly.
            coordinator.stopLiveSession()
            client.sentTextMessages.clear()
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            cbs = requireNotNull(client.lastCallbacks)
            cbs.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            cbs.onInputTranscription("buka menu profil sekarang", finished = true)
            cbs.onOutputTranscription("Mau saya buka?", finished = true)
            cbs.onTurnComplete()
            assertEquals("Session 2 must treat utterance freshly after stopLiveSession reset", 1, client.sentTextMessages.count { it.contains("[EXECUTION_REQUIRED]") })
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 6. False-positive guards, failed open_app origin hygiene, & app-ranking edge cases
    // -------------------------------------------------------------------------

    @Test
    fun guardsAndAppMatcher_avoidFalsePositives_andHandleFailureAndEdgeCasesCleanly() = runBlocking {
        // Explicit distinct non-generic button ("Follow") inside duplicate-Pin screen must NOT be blocked by SoM redirect.
        val mixedNodes = listOf(
            makeNode(1, "Pin", rect = Rect(40, 320, 500, 980), pkg = "com.example.board", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(2, "Pin", rect = Rect(560, 320, 1020, 980), pkg = "com.example.board", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, className = "android.widget.ImageView"),
            makeNode(3, "Follow", rect = Rect(700, 1100, 980, 1220), pkg = "com.example.board", inWebView = true, zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT),
        )
        val followClick = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Follow",
            userIntent = "klik tombol follow",
            screenNodes = mixedNodes,
            isCoordinateTap = true,
            hitIndex = 3,
            tapPx = 840,
            tapPy = 1160,
            screenW = 1080,
            screenH = 2400,
            hitZone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            hitInWebView = true,
            allowRawVisualCoordinateTap = false,
        )
        assertFalse("Distinct button label must not false-trigger visual ambiguity redirect: $followClick", followClick.blocked)

        // Compound command ("buka profil lalu cari sepatu") must NOT be false-blocked by menu-opener guard.
        val chatNodes = listOf(
            makeNode(1, "More options", rect = Rect(930, 100, 1060, 200), pkg = "com.example.chat", zone = LiveGeometryGuard.ZONE_TOP_BAR),
            makeNode(2, "Budi", rect = Rect(40, 320, 1040, 460), pkg = "com.example.chat"),
        )
        val compoundAllow = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Budi",
            userIntent = "buka setting lalu cari budi",
            screenNodes = chatNodes,
            isCoordinateTap = true,
            hitIndex = 2,
            tapPx = 500,
            tapPy = 390,
            screenW = 1080,
            screenH = 2400,
        )
        assertFalse("Compound commands must bypass single-step menu-opener guard", compoundAllow.blocked)

        // Failed open_app MUST NOT pollute lastOriginAppBeforeJump.
        val mem = LiveNavigationMemory()
        val svc = FakeA11yService("com.example.current", emptyList())
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                foregroundPackageProvider = { svc.currentPkg },
                settleDelayFn = {},
                requestImmediateFrame = {},
                navigationMemory = mem,
                activeUserUtteranceProvider = { "buka aplikasi yang tidak ada" },
            ),
            openAppHandler = {
                LiveActionExecutionResult("gagal", JSONObject().put("ok", false).put("error", "Not installed"))
            },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )
        val failedOpen = orch.executeStep("open_app", JSONObject().put("app_name", "GhostApp").toString())
        assertFalse(failedOpen.result.responseJson.optBoolean("ok", true))
        assertNull("Failed open_app must never pollute origin memory", mem.lastOriginAppBeforeJump())

        // findBestAppMatch edge cases: empty query, empty list, punctuation, prefix tie.
        assertNull(LiveDeviceActionExecutor.findBestAppMatch("", emptyList()))
        assertNull(LiveDeviceActionExecutor.findBestAppMatch("chrome", emptyList()))
        val apps = listOf(
            LaunchableAppInfo("Notes-Pro Max", "com.example.notespromax"),
            LaunchableAppInfo("Notes", "com.example.notes"),
            LaunchableAppInfo("Note Pad", "com.example.notepad"),
        )
        assertEquals("com.example.notes", LiveDeviceActionExecutor.findBestAppMatch("  NOTES  ", apps)?.packageName)
        assertEquals("com.example.notespromax", LiveDeviceActionExecutor.findBestAppMatch("notes pro", apps)?.packageName)
    }

    // -------------------------------------------------------------------------
    // 7. Prompt template hygiene & universal parity audit
    // -------------------------------------------------------------------------

    @Test
    fun promptTemplates_stayLeanWithZeroLeakedPlaceholdersAndZeroAppHardcoding() {
        val cl = LivePromptCatalog::class.java.classLoader!!
        val defaultTpl = cl.getResourceAsStream("templates/live/default_system_instruction.tpl")!!.bufferedReader().use { it.readText() }
        val autonomousTpl = cl.getResourceAsStream("templates/live/autonomous_harness.tpl")!!.bufferedReader().use { it.readText() }
        assertTrue("default_system_instruction.tpl must be < 6000 bytes", defaultTpl.toByteArray(Charsets.UTF_8).size < 6_000)
        assertTrue("autonomous_harness.tpl must be < 6500 bytes", autonomousTpl.toByteArray(Charsets.UTF_8).size < 6_500)

        assertFalse(
            "Unresolved placeholder in DEFAULT_SYSTEM_INSTRUCTION",
            Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION),
        )
        LivePersonaStyle.entries.forEach { style ->
            val builtDefault = LivePromptCatalog.buildSystemInstruction(personaStyle = style)
            assertFalse(
                "Unresolved placeholder in built default prompt for $style",
                Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(builtDefault),
            )
        }
        assertTrue(defaultTpl.contains("Set-of-Mark"))
        assertTrue(defaultTpl.contains("tap_node(index)"))
        assertTrue(defaultTpl.contains("px/py"))
        assertTrue(defaultTpl.contains("global_action('home')"))
        assertFalse(defaultTpl.contains("Pinterest", ignoreCase = true))
        assertFalse(defaultTpl.contains("WhatsApp", ignoreCase = true))
        assertFalse(defaultTpl.contains("TikTok", ignoreCase = true))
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

    private class FakeA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
    ) : LiveDeviceControlService() {
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            currentNodes = listOf(
                IndexedScreenNode(
                    index = 10,
                    text = "Detail Produk",
                    desc = "",
                    hint = "",
                    viewId = "",
                    className = "android.widget.TextView",
                    packageName = currentPkg,
                    windowType = "app",
                    rect = Rect(40, 260, 1000, 420),
                    xNorm = 481,
                    yNorm = 141,
                    observedScreenW = 1080,
                    observedScreenH = 2400,
                    clickable = false,
                    longClickable = false,
                    editable = false,
                    scrollable = false,
                    enabled = true,
                    px = 520,
                    py = 340,
                    zone = LiveGeometryGuard.ZONE_CONTENT,
                    inWebView = false,
                ),
            )
            return JSONObject().put("ok", true).put("matched", "Card")
        }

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

        override fun extractScreenDigest(maxItems: Int): JSONObject =
            JSONObject().put("ok", true).put("digestText", currentNodes.joinToString(" | ") { it.bestLabel })
    }

    private class RecordingClient : GeminiLiveClient(OkHttpClient()) {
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
