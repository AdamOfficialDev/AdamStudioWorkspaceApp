package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveInteractionModePolicy
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveCursorMotionMath
import com.adamstudio.workspace.service.LiveCursorOverlayController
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
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveCursorArrivalAndMediaGuardE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        rect: Rect = Rect(100, 1000, 980, 1300),
        zone: String = LiveGeometryGuard.ZONE_CONTENT,
        pkg: String = "org.telegram.messenger",
        screenW: Int = 1080,
        screenH: Int = 2400,
        clickable: Boolean = true,
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = "",
        className = "android.widget.TextView",
        packageName = pkg,
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX().toFloat() / screenW) * 1000f).toInt(),
        yNorm = ((rect.centerY().toFloat() / screenH) * 1000f).toInt(),
        observedScreenW = screenW,
        observedScreenH = screenH,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        zone = zone,
    )

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `cursor glide stays under 100ms across all distances and hits target strictly before tap ripple`() = runBlocking {
        assertEquals(30L, LiveCursorMotionMath.MIN_GLIDE_DURATION_MS)
        assertEquals(70L, LiveCursorMotionMath.MAX_GLIDE_DURATION_MS)
        assertEquals(0L, LiveCursorMotionMath.computeGlideDurationMs(500f, 500f, 501f, 501f))

        val shortMove = LiveCursorMotionMath.computeGlideDurationMs(400f, 600f, 550f, 700f)
        val midMove = LiveCursorMotionMath.computeGlideDurationMs(540f, 200f, 540f, 1100f)
        val maxDiagonal = LiveCursorMotionMath.computeGlideDurationMs(0f, 0f, 1080f, 2400f)
        assertTrue("Short move should be >= 30ms and <= 50ms, was $shortMove", shortMove in 30L..50L)
        assertTrue("Half-screen move should stay <= 50ms, was $midMove", midMove in 30L..50L)
        assertTrue("Full-diagonal move must stay < 100ms, was $maxDiagonal", maxDiagonal in 55L..70L)

        val controller = LiveCursorOverlayController(app, isAccessibilityServiceContext = false)
        controller.moveToAndAwait(px = 120f, py = 200f, awaitArrival = true, actionLabel = "Siap")
        controller.moveToAndAwait(px = 520f, py = 1200f, awaitArrival = true, actionLabel = "Ketuk")
        controller.triggerTapRipple(px = 520f, py = 1200f, doubleTap = false, actionLabel = "Ketuk")

        val events = controller.recentMotionEvents()
        val moveIdx = events.indexOfLast { it.kind == "MOVE_TO" && it.toX == 520f && it.toY == 1200f }
        val rippleIdx = events.indexOfLast { it.kind == "TAP_RIPPLE" && it.toX == 520f && it.toY == 1200f }
        assertTrue("Expected MOVE_TO event before TAP_RIPPLE", moveIdx >= 0 && rippleIdx > moveIdx)
        assertTrue("Move duration must be snappy (< 100ms)", events[moveIdx].durationMs in 30L..70L)
        val pos = controller.currentPosition()
        assertNotNull(pos)
        assertEquals(520f, pos!!.first, 0.5f)
        assertEquals(1200f, pos.second, 0.5f)
    }

    @Test
    fun `fast path never fuzzy matches visual media requests onto Telegram header or text bubbles`() {
        val now = 50_000L
        val discussHeader = makeNode(
            index = 1,
            text = "Discuss",
            rect = Rect(160, 120, 900, 310),
            zone = LiveGeometryGuard.ZONE_TOP_BAR,
        )
        val replyTextBubble = makeNode(
            index = 2,
            text = "senin pak maklum hari pertama kerja",
            rect = Rect(60, 460, 920, 620),
            zone = LiveGeometryGuard.ZONE_CONTENT,
        )
        val sadewaHeaderSub = makeNode(
            index = 3,
            text = "Pak Sadewa",
            rect = Rect(60, 860, 420, 920),
            zone = LiveGeometryGuard.ZONE_CONTENT,
            clickable = true,
        )
        val snapshot = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "org.telegram.messenger",
            nodes = listOf(discussHeader, replyTextBubble, sadewaHeaderSub),
            capturedAtMs = now - 200L,
        )

        // Visual media commands MUST NOT hijack header or unrelated text bubbles via fuzzy matching.
        assertNull(
            LiveFastCommandRouter.match(
                "klik gambar dari Pak Sadewa",
                snapshot,
                nowMs = now,
                isInterim = false,
            ),
        )
        assertNull(
            LiveFastCommandRouter.match(
                "klik foto chart itu",
                snapshot,
                nowMs = now,
                isInterim = false,
            ),
        )

        // Explicit literal button named "Foto" (e.g. picker button) still matches cleanly.
        val exactFotoButton = makeNode(
            index = 4,
            text = "Foto",
            rect = Rect(80, 1900, 300, 2060),
            zone = LiveGeometryGuard.ZONE_BOTTOM_BAR,
        )
        val pickerSnap = snapshot.copy(nodes = snapshot.nodes + exactFotoButton)
        val exactMatch = LiveFastCommandRouter.match("klik foto", pickerSnap, nowMs = now, isInterim = false)
        assertNotNull(exactMatch)
        assertEquals(exactFotoButton, exactMatch?.directStandbyNode)

        // Explicit tap on the header itself still works.
        val headerMatch = LiveFastCommandRouter.match("klik discuss", snapshot, nowMs = now, isInterim = false)
        assertNotNull(headerMatch)
        assertEquals(discussHeader, headerMatch?.directStandbyNode)
    }

    @Test
    fun `harness orchestrator blocks tap_screen on top header for image request and allows content area tap`() = runBlocking {
        val discussHeader = makeNode(
            index = 1,
            text = "Discuss",
            rect = Rect(160, 120, 900, 310),
            zone = LiveGeometryGuard.ZONE_TOP_BAR,
        )
        val replyBubble = makeNode(
            index = 2,
            text = "senin pak maklum hari pertama kerja",
            rect = Rect(60, 460, 920, 620),
            zone = LiveGeometryGuard.ZONE_CONTENT,
        )
        val nodes = listOf(discussHeader, replyBubble)
        val dispatchedTaps = mutableListOf<Pair<Double?, Double?>>()

        val spyService = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes
            override fun peekTapTarget(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
            ): TapTargetPeek {
                val resolvedY = py?.toInt() ?: 0
                val hit = if (resolvedY <= 340) "Discuss" else ""
                return TapTargetPeek(
                    resolved = true,
                    px = px?.toInt() ?: 0,
                    py = resolvedY,
                    hitLabel = hit,
                    coordSpaceUsed = "pixel",
                    screenH = 2400,
                )
            }

            override suspend fun tapAt(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
                durationMs: Long,
            ): JSONObject {
                dispatchedTaps.add(px to py)
                return JSONObject().put("ok", true).put("px", px).put("py", py)
            }
        }

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { spyService },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "Gua minta lu klik gambar dari Pak Sadewa itu" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1. Tapping Telegram "Discuss" header (y = 288 / 2400 = 12%) MUST be blocked.
        val blockedHeader = orchestrator.executeStep(
            "tap_screen",
            """{"px":520,"py":288,"coord_space":"pixel"}""",
        )
        assertFalse(blockedHeader.result.responseJson.optBoolean("ok", true))
        assertTrue(blockedHeader.result.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals("media_target_header_mismatch", blockedHeader.result.responseJson.optString("category"))
        assertTrue("Header tap must never dispatch", dispatchedTaps.isEmpty())

        // 2. Unlabeled top-bar area (blank hitLabel, y = 260 / 2400) MUST also be blocked.
        val blankHeaderSvc = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes
            override fun peekTapTarget(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
            ): TapTargetPeek = TapTargetPeek(
                resolved = true,
                px = px?.toInt() ?: 0,
                py = py?.toInt() ?: 0,
                hitLabel = "",
                coordSpaceUsed = "pixel",
                screenH = 2400,
            )

            override suspend fun tapAt(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
                durationMs: Long,
            ): JSONObject {
                dispatchedTaps.add(px to py)
                return JSONObject().put("ok", true)
            }
        }
        val blankHeaderOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { blankHeaderSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "klik foto chart dari Pak Sadewa" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val blockedBlankHeader = blankHeaderOrch.executeStep(
            "tap_screen",
            """{"px":520,"py":260,"coord_space":"pixel"}""",
        )
        assertFalse(blockedBlankHeader.result.responseJson.optBoolean("ok", true))
        assertEquals("media_target_header_mismatch", blockedBlankHeader.result.responseJson.optString("category"))
        assertTrue(dispatchedTaps.isEmpty())

        // 3. Tapping the actual chart photo region in the middle of the chat (y = 1200 / 2400 = 50%) IS allowed.
        val allowedImageTap = orchestrator.executeStep(
            "tap_screen",
            """{"px":520,"py":1200,"coord_space":"pixel"}""",
        )
        assertTrue(allowedImageTap.result.responseJson.optBoolean("ok", false))
        assertEquals(listOf(520.0 to 1200.0), dispatchedTaps)

        // 4. Explicit header/group-info request is NOT blocked.
        val headerDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Discuss",
            userIntent = "buka info grup Discuss",
            screenNodes = nodes,
            isCoordinateTap = true,
            tapPy = 288,
            screenH = 2400,
        )
        assertFalse(headerDecision.blocked)

        // 5. Compound multi-step request is NOT falsely blocked.
        val compoundDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Discuss",
            userIntent = "buka profil terus lihat gambar",
            screenNodes = nodes,
            isCoordinateTap = true,
            tapPy = 288,
            screenH = 2400,
        )
        assertFalse(compoundDecision.blocked)
    }

    @Test
    fun `mode kendali immediately skips AI audio and replies on commands while preserving questions`() {
        // Pure policy checks
        assertTrue(LiveInteractionModePolicy.isPureDeviceCommand("klik gambar dari Pak Sadewa"))
        assertTrue(LiveInteractionModePolicy.isPureDeviceCommand("simpan video ini"))
        assertTrue(LiveInteractionModePolicy.isPureDeviceCommand("bukain whatsapp"))
        assertFalse(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "klik gambar dari Pak Sadewa"))
        assertFalse(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "simpan video ini"))
        assertTrue(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "apa isi gambar dari Pak Sadewa?"))
        assertTrue(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "jam berapa sekarang?"))

        val kendaliPrompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.KENDALI)
        val obrolanPrompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.OBROLAN)
        assertTrue(kendaliPrompt.contains("SILENT_MODE_NO_AUDIO"))
        assertTrue(kendaliPrompt.contains("skipReply=true"))
        assertFalse(obrolanPrompt.contains("skipReply=true"))

        // Full LiveSessionCoordinator E2E
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeySilentCommandE2e123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                    liveInteractionMode = LiveInteractionMode.KENDALI,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult =
                    LiveActionExecutionResult(
                        summaryLabel = "Mode Jangan Ganggu",
                        responseJson = JSONObject().put("ok", true).put("fastPath", true),
                    )
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult =
                    LiveActionExecutionResult(
                        summaryLabel = "Scroll bawah",
                        responseJson = JSONObject().put("ok", true),
                    )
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

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1. Interim pure command immediately mutes output audio and suppresses unsolicited AI chatter.
            cb.onInputTranscription("aktifkan mode dnd", finished = false)
            awaitCondition { fakeRtc.muteHistory.lastOrNull() == true }
            cb.onOutputTranscription("Baik bos sudah saya aktifkan", finished = true)
            assertTrue(
                "Assistant narration must be skipped for pure command in Mode Kendali",
                coordinator.uiState.value.transcripts.none { it.role == "assistant" && it.text.contains("Baik bos") },
            )

            // 2. Tool response for silent command carries skipReply=true & speechPolicy=SILENT_MODE_NO_AUDIO.
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "silent-tool-1",
                        name = "swipe_scroll",
                        argsJson = JSONObject().put("direction", "down").put("amount", "medium").toString(),
                    ),
                ),
            )
            awaitCondition { fakeRtc.toolResponses.isNotEmpty() }
            val respJson = fakeRtc.toolResponses.last().third
            assertEquals("SILENT_MODE_NO_AUDIO", respJson.optString("speechPolicy"))
            assertTrue(respJson.optBoolean("skipReply", false))

            // 3. Explicit question unmutes output audio and displays AI answer normally.
            cb.onTurnComplete()
            cb.onInputTranscription("apa isi gambar ini?", finished = true)
            awaitCondition { fakeRtc.muteHistory.lastOrNull() == false }
            cb.onOutputTranscription("Itu grafik kenaikan harga.", finished = true)
            awaitCondition {
                coordinator.uiState.value.transcripts.any { it.role == "assistant" && it.text.contains("grafik") }
            }

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `final e2e tapPixel glides cursor under 100ms before ripple and OS gesture dispatch`() = runBlocking {
        val timeline = mutableListOf<String>()
        var capturedGestureEventsCount = -1
        val spySvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 160)

            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
                val eventsNow = cursorOverlayController?.recentMotionEvents().orEmpty()
                capturedGestureEventsCount = eventsNow.size
                eventsNow.forEach { ev ->
                    if (ev.kind == "MOVE_TO" || ev.kind == "TAP_RIPPLE") {
                        timeline.add("${ev.kind}@${ev.toX.toInt()},${ev.toY.toInt()}:${ev.durationMs}")
                    }
                }
                timeline.add("DISPATCH_GESTURE")
                return true
            }
        }

        // Seed initial cursor position at top-left so the next tap travels visibly across the screen.
        spySvc.cursorOverlayController?.moveToAndAwait(px = 120f, py = 220f, awaitArrival = true, actionLabel = "Siap")
        val res = spySvc.tapPixel(520, 1200)
        assertTrue(res.optBoolean("ok", false))
        assertEquals(520, res.optInt("px"))
        assertEquals(1200, res.optInt("py"))
        assertTrue("Expected MOVE_TO + TAP_RIPPLE recorded before dispatch", capturedGestureEventsCount >= 2)

        val movePos = timeline.indexOfFirst { it.startsWith("MOVE_TO@520,1200:") }
        val ripplePos = timeline.indexOfFirst { it.startsWith("TAP_RIPPLE@520,1200:") }
        val dispatchPos = timeline.indexOfLast { it == "DISPATCH_GESTURE" }
        assertTrue("Expected MOVE_TO before TAP_RIPPLE before DISPATCH_GESTURE, timeline=$timeline", movePos in 0 until ripplePos && ripplePos < dispatchPos)

        val glideDurationMs = timeline[movePos].substringAfter(':').toLong()
        assertTrue("Cursor glide must stay snappy (< 100ms), got ${glideDurationMs}ms", glideDurationMs in 30L..70L)
    }

    @Test
    fun `final e2e multi-turn mode kendali resets silence cleanly, unmutes honest errors, and never auto-switches transport`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFinalE2eVerification123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                    liveInteractionMode = LiveInteractionMode.KENDALI,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            var returnErrorTool = false

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult =
                    LiveActionExecutionResult(
                        summaryLabel = "Scroll bawah",
                        responseJson = JSONObject().put("ok", true).put("fastPath", true),
                    )
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult =
                    if (returnErrorTool) {
                        LiveActionExecutionResult(
                            summaryLabel = "Diblokir header",
                            responseJson = JSONObject()
                                .put("ok", false)
                                .put("wrongTargetBlocked", true)
                                .put("error", "WRONG_TARGET_BLOCKED"),
                        )
                    } else {
                        LiveActionExecutionResult(
                            summaryLabel = "Tap chart",
                            responseJson = JSONObject().put("ok", true),
                        )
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

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Turn 1: pure command interim -> mutes AND blocks both onOutputTranscription and onTextPart.
            cb.onInputTranscription("scroll bawah", finished = false)
            awaitCondition { fakeRtc.muteHistory.lastOrNull() == true }
            cb.onTextPart("Siap bos")
            cb.onOutputTranscription("Sudah saya scroll", finished = true)
            assertTrue(coordinator.uiState.value.transcripts.none { it.role == "assistant" })

            // Turn 2: explicit question -> unmutes cleanly with zero stale suppression leak.
            cb.onTurnComplete()
            cb.onInputTranscription("apa isi gambar ini?", finished = true)
            awaitCondition { fakeRtc.muteHistory.lastOrNull() == false }
            cb.onOutputTranscription("Itu grafik IHSG.", finished = true)
            awaitCondition {
                coordinator.uiState.value.transcripts.any { it.role == "assistant" && it.text.contains("IHSG") }
            }

            // Turn 3: media command interim -> re-mutes immediately, skips AI chatter.
            cb.onTurnComplete()
            cb.onInputTranscription("klik gambar dari Pak Sadewa", finished = false)
            awaitCondition { fakeRtc.muteHistory.lastOrNull() == true }
            cb.onOutputTranscription("Oke saya klik ya", finished = true)
            assertTrue(
                coordinator.uiState.value.transcripts.none { it.role == "assistant" && it.text.contains("Oke saya klik") },
            )

            // Turn 4: honest failure tool response MUST unmute & MUST NOT attach skipReply/SILENT_MODE_NO_AUDIO.
            returnErrorTool = true
            cb.onInputTranscription("klik gambar dari Pak Sadewa", finished = true)
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "blocked-header-1",
                        name = "tap_screen",
                        argsJson = """{"px":520,"py":288,"coord_space":"pixel"}""",
                    ),
                ),
            )
            awaitCondition { fakeRtc.toolResponses.isNotEmpty() }
            val errorResp = fakeRtc.toolResponses.last().third
            assertFalse(errorResp.optBoolean("ok", true))
            assertFalse(errorResp.optBoolean("skipReply", false))
            assertFalse(errorResp.optString("speechPolicy") == "SILENT_MODE_NO_AUDIO")
            assertEquals("Failed tool response must unmute so user hears honest report", false, fakeRtc.muteHistory.lastOrNull())

            // Zero WebRTC -> WebSocket auto-switch throughout.
            assertEquals("WebSocket fallback must never auto-connect when user chose WebRTC", 0, fakeWs.connectCount)

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeLiveTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsTextInput: Boolean,
        override val supportsRawVideoTrack: Boolean,
    ) : GeminiLiveClient(OkHttpClient()) {
        val callbacks = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        val muteHistory = CopyOnWriteArrayList<Boolean>()
        @Volatile var connectCount: Int = 0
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

        override fun setOutputAudioMuted(muted: Boolean) {
            muteHistory.add(muted)
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return true
        }

        override fun disconnect() {
            connectedFlag = false
        }

        override fun currentRouteLabel(): String = "WebRTC"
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

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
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
        override val convMutationLocks: java.util.concurrent.ConcurrentHashMap<String, Mutex> = java.util.concurrent.ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "conv-silent"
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
