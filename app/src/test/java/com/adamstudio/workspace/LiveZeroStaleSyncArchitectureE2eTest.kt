package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveVideoRtpLadderConfig
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LivePipelineTelemetry
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveZeroStaleSyncArchitectureE2eTest {

    @Before
    fun setUp() {
        LiveScreenShareBridge.telemetry.reset()
        LiveDeviceControlBridge.setService(null)
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.telemetry.reset()
    }

    // -------------------------------------------------------------------------
    // Phase 1: Zero-copy double buffer, early signature gating & WebRTC ladder
    // -------------------------------------------------------------------------

    @Test
    fun frameEncoder_doubleBufferReusesTwoArraysWithoutAllocatingOnSteadyState() {
        val scratch = LiveScreenFrameEncoder.FrameScratch()
        try {
            val buf1 = scratch.ensureCropPixels(16)
            buf1[0] = 0x111111
            val f1 = scratch.swapCaptureToCache(4, 4)!!
            assertSame(buf1, f1.pixels)

            val buf2 = scratch.ensureCropPixels(16)
            buf2[0] = 0x222222
            assertTrue("Second slot must be distinct from cached slot", buf2 !== buf1)
            val f2 = scratch.swapCaptureToCache(4, 4)!!
            assertSame(buf2, f2.pixels)

            val buf3 = scratch.ensureCropPixels(16)
            assertSame("Third frame must reuse first array with zero allocation", buf1, buf3)
        } finally {
            scratch.release()
        }
    }

    @Test
    fun frameEncoder_shouldCheckSignatureSkipsPrematurePixelScans() {
        assertTrue(LiveScreenFrameEncoder.shouldCheckSignature(100L, 0L, 33L, 700L, forced = false))
        assertTrue(LiveScreenFrameEncoder.shouldCheckSignature(110L, 100L, 33L, 700L, forced = true))
        assertFalse(LiveScreenFrameEncoder.shouldCheckSignature(120L, 100L, 33L, 700L, forced = false))
        assertTrue(LiveScreenFrameEncoder.shouldCheckSignature(133L, 100L, 33L, 700L, forced = false))
        assertTrue(LiveScreenFrameEncoder.shouldCheckSignature(800L, 100L, 1_500L, 700L, forced = false))
    }

    @Test
    fun webrtcBitrate_loadsConfigCapsAndScalesPoorDegradedFromCappedFps() {
        val ladder = LiveConfigRegistry.networkConfig.videoRtpLadder
        assertEquals(680_000, ladder.smallHighFpsExtraBps)
        assertEquals(1_060_000, ladder.mediumHighFpsExtraBps)
        assertEquals(1_520_000, ladder.largeHighFpsExtraBps)

        val legacy = Json { ignoreUnknownKeys = true }.decodeFromString(
            LiveVideoRtpLadderConfig.serializer(),
            """{"largeBaseBps":460000,"poorMultiplier":0.45,"poorMaxFps":1}""",
        )
        assertEquals(1_520_000, legacy.largeHighFpsExtraBps)

        val good30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 1024, LiveNetworkQuality.GOOD)
        val poor30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 1024, LiveNetworkQuality.POOR)
        val poor1 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(1, 1024, LiveNetworkQuality.POOR)
        val degraded30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 1024, LiveNetworkQuality.DEGRADED)
        val degraded2 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(2, 1024, LiveNetworkQuality.DEGRADED)

        assertEquals(30, good30.maxFramerate)
        assertEquals(1, poor30.maxFramerate)
        assertEquals("POOR 30fps must cap bitrate proportionally to 1 FPS, not 30 FPS", poor1.maxBitrateBps, poor30.maxBitrateBps)
        assertTrue("POOR 1fps must stay well below 300 kbps", poor30.maxBitrateBps <= 300_000)
        assertEquals(2, degraded30.maxFramerate)
        assertEquals(degraded2.maxBitrateBps, degraded30.maxBitrateBps)
    }

    // -------------------------------------------------------------------------
    // Phase 2: Structural exit-dialog guard, icon-only tabs, hash spread & back budget
    // -------------------------------------------------------------------------

    @Test
    fun navigationMemory_rejectsChatTextFalsePositivesAndRecognizesRealModalsAndIconTabs() {
        val pkg = "com.example.chat"
        val chatFeedWithExitWords = listOf(
            makeNode(0, text = "Budi", rect = Rect(180, 100, 700, 190), pkg = pkg, clickable = false),
            makeNode(
                1,
                text = "Halo bro, nanti kabarin ya kalau sudah selesai rapat, soalnya gua mau keluar dari aplikasi ini atau ketemu di kafe depan stasiun.",
                rect = Rect(40, 300, 980, 520),
                pkg = pkg,
                clickable = false,
            ),
            makeNode(
                2,
                text = "Iya santai aja, jangan lupa cek catatan panjang yang kemarin gua kirim tentang rencana liburan akhir tahun kita bersama keluarga besar.",
                rect = Rect(40, 560, 980, 780),
                pkg = pkg,
                clickable = false,
            ),
            makeNode(3, text = "Yakin ingin keluar?", rect = Rect(40, 820, 700, 900), pkg = pkg, clickable = false),
        )
        assertFalse(
            "Chat message feed containing exit words must NOT trigger exit-confirm dialog",
            LiveNavigationMemory.isExitConfirmDialog(chatFeedWithExitWords),
        )

        val realAlertDialog = listOf(
            makeNode(0, text = "Yakin ingin keluar dari aplikasi?", rect = Rect(140, 1000, 940, 1140), pkg = pkg, windowType = "dialog", clickable = false),
            makeNode(1, text = "Batal", rect = Rect(200, 1200, 500, 1320), pkg = pkg, windowType = "dialog"),
            makeNode(2, text = "Keluar", rect = Rect(580, 1200, 880, 1320), pkg = pkg, windowType = "dialog"),
        )
        assertTrue(LiveNavigationMemory.isExitConfirmDialog(realAlertDialog))

        // Icon-only bottom navigation bar (blank text & desc, semantic viewId).
        val iconOnlyRoot = listOf(
            makeNode(0, text = "", desc = "", viewId = "$pkg:id/tab_home", rect = Rect(20, 2180, 260, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(1, text = "", desc = "", viewId = "$pkg:id/tab_chat", rect = Rect(360, 2180, 620, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(2, text = "", desc = "", viewId = "$pkg:id/tab_profile", rect = Rect(720, 2180, 980, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        assertTrue(LiveNavigationMemory.analyzeScreen(pkg, iconOnlyRoot).looksLikeRoot)

        // Distributed 24-node hash separates screens sharing top 12 nodes but differing lower down.
        val top12 = (0..11).map { i ->
            makeNode(i, text = "Header item $i", rect = Rect(40, 200 + i * 70, 980, 260 + i * 70), pkg = pkg)
        }
        val pageA = top12 + (12..18).map { i ->
            makeNode(i, text = "Alpha row $i", rect = Rect(40, 1100 + (i - 12) * 80, 980, 1170 + (i - 12) * 80), pkg = pkg)
        }
        val pageB = top12 + (12..18).map { i ->
            makeNode(i, text = "Beta row $i", rect = Rect(40, 1100 + (i - 12) * 80, 980, 1170 + (i - 12) * 80), pkg = pkg)
        }
        val hashA = LiveNavigationMemory.analyzeScreen(pkg, pageA).screenHash
        val hashB = LiveNavigationMemory.analyzeScreen(pkg, pageB).screenHash
        assertNotEquals("Pages differing below node 12 must have distinct structural hashes", hashA, hashB)
    }

    @Test
    fun backBudget_distinguishesSpecificChatTargetAndBlocksConditionalRepeatResets() {
        // Specific sub-screen targets must NOT unlock RETURN_TO_APP_ROOT.
        assertEquals(
            LiveBackActionBudget.BackIntentMode.SINGLE_STEP,
            LiveBackActionBudget.parseBackIntent("kembali ke chat Budi").mode,
        )
        assertEquals(
            LiveBackActionBudget.BackIntentMode.SINGLE_STEP,
            LiveBackActionBudget.parseBackIntent("balik ke profil Andi").mode,
        )
        // Explicit app root page requests DO unlock RETURN_TO_APP_ROOT.
        assertEquals(
            LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT,
            LiveBackActionBudget.parseBackIntent("kembali ke halaman chat WhatsApp").mode,
        )
        assertEquals(
            LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT,
            LiveBackActionBudget.parseBackIntent("balik ke chat").mode,
        )

        // Negated/conditional sentences must NOT reset back budget via repeat follow-up detection.
        assertFalse(LiveBackActionBudget.isExplicitRepeatFollowUp("kalau salah balik lagi"))
        assertFalse(LiveBackActionBudget.isExplicitRepeatFollowUp("jangan keluar lagi"))
        assertFalse(LiveBackActionBudget.isExplicitRepeatFollowUp("if failed go back again"))

        // Real short repeat follow-ups DO trigger fresh command boundary.
        assertTrue(LiveBackActionBudget.isExplicitRepeatFollowUp("back lagi"))
        assertTrue(LiveBackActionBudget.isExplicitRepeatFollowUp("sekali lagi"))
        assertTrue(LiveBackActionBudget.isExplicitRepeatFollowUp("kembali lagi"))
        assertTrue(LiveBackActionBudget.isExplicitRepeatFollowUp("again"))

        val budget = LiveBackActionBudget()
        budget.onUserUtterance("kembali", transcriptId = "t1", isFinal = true, nowMs = 1_000L)
        assertTrue(budget.tryConsume(nowMs = 1_050L).allowed)
        // Conditional phrase must NOT accidentally grant a second back for the same intent.
        assertFalse(budget.tryConsume(nowMs = 1_100L).allowed)
    }

    @Test
    fun orchestrator_tapGuardScopesByPackageAndScreenHashAndAttachesFrameFreshness() = runTest {
        LiveScreenShareBridge.telemetry.recordFrameCapture(captureMs = 4L, encodeMs = 6L, sent = true, nowMs = System.currentTimeMillis())
        val pkgA = "com.example.app.a"
        val pkgB = "com.example.app.b"
        val nodesA1 = listOf(makeNode(0, text = "Settings", rect = Rect(100, 300, 400, 420), pkg = pkgA))
        val nodesA2 = listOf(
            makeNode(0, text = "Settings", rect = Rect(100, 300, 400, 420), pkg = pkgA),
            makeNode(1, text = "Advanced Page", rect = Rect(100, 600, 600, 720), pkg = pkgA),
        )
        val nodesB = listOf(makeNode(0, text = "Settings", rect = Rect(100, 300, 400, 420), pkg = pkgB))

        val svc = FakeSyncA11yService(currentPkg = pkgA, currentNodes = nodesA1)
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "buka setting" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val first = orch.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertTrue(first.optBoolean("ok", false))
        assertEquals(1L, first.optLong("frameSeq", -1L))
        assertTrue(first.optLong("frameAgeMs", -1L) >= 0L)

        // Same pkg + same screenHash + same label -> blocked!
        val dupSameScreen = orch.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertFalse(dupSameScreen.optBoolean("ok", true))
        assertTrue(dupSameScreen.optBoolean("duplicateTapBlocked", false))

        // Different screenHash inside same package -> allowed!
        svc.currentNodes = nodesA2
        val newScreen = orch.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertTrue(newScreen.optBoolean("ok", false))

        // Different package with identical label & coordinates -> allowed!
        svc.currentPkg = pkgB
        svc.currentNodes = nodesB
        val otherApp = orch.executeStepFast("tap_node", """{"index":0}""").result.responseJson
        assertTrue(otherApp.optBoolean("ok", false))
    }

    // -------------------------------------------------------------------------
    // Phase 3: Telemetry ring-buffer, Coordinator nav tracking & Dieted Prompt
    // -------------------------------------------------------------------------

    @Test
    fun telemetryAndCoordinator_trackRealLatenciesAndUpdateNavMemoryOnMutatingTap() {
        var clock = 1_000L
        val tel = LivePipelineTelemetry(sampleWindowSize = 8, clockFn = { clock })
        tel.recordFrameCapture(captureMs = 6L, encodeMs = 10L, sent = true, nowMs = 1_000L)
        clock = 1_040L
        tel.recordFrameCapture(captureMs = 8L, encodeMs = 0L, sent = false, nowMs = 1_040L)
        tel.recordA11yScan(ipcMs = 12L, skippedSensitive = false)
        tel.recordA11yScan(ipcMs = 0L, skippedSensitive = true)
        tel.recordToolExecution(toolName = "tap_node", latencyMs = 25L, ok = false, blockedReason = "DUPLICATE_SINGLE_TAP")

        val snap = tel.snapshot(nowMs = 1_050L)
        assertEquals(1L, snap.frameSeq)
        assertEquals(1L, snap.framesSent)
        assertEquals(1L, snap.framesDropped)
        assertEquals(50L, snap.lastFrameAgeMs)
        assertEquals(7.0, snap.avgCaptureMs, 0.01)
        assertEquals(10.0, snap.avgEncodeMs, 0.01)
        assertEquals(1L, snap.a11yScans)
        assertEquals(1L, snap.a11ySkippedSensitive)
        assertEquals(1L, snap.guardBlocks)
        assertEquals("DUPLICATE_SINGLE_TAP", snap.lastGuardBlockReason)
        assertTrue(snap.toCompactSummary().contains("frameSeq=1"))
        assertTrue(snap.toCompactSummary().contains("privSkip=1"))

        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false))
        val client = RecordingSyncClient()
        val pkg = "com.example.shop"
        val rootNodes = listOf(
            makeNode(0, text = "Settings", rect = Rect(100, 300, 900, 420), pkg = pkg),
            makeNode(1, text = "Beranda", rect = Rect(10, 2180, 260, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(2, text = "Keranjang", rect = Rect(360, 2180, 660, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(3, text = "Profil", rect = Rect(720, 2180, 1020, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        val subNodes = listOf(
            makeNode(0, desc = "Navigate up", viewId = "$pkg:id/btn_back", rect = Rect(16, 100, 140, 220), pkg = pkg),
            makeNode(1, text = "Settings", rect = Rect(180, 110, 760, 210), pkg = pkg, clickable = false),
        )
        lateinit var svc: FakeSyncA11yService
        svc = FakeSyncA11yService(
            currentPkg = pkg,
            currentNodes = rootNodes,
            onTapNode = {
                svc.currentNodes = subNodes
                JSONObject().put("ok", true).put("matched", "Settings")
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = LiveSessionCoordinator(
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
        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            assertTrue(coordinator.sendLiveText("buka setting"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("m1", "tap_node", """{"index":0}""")))
            awaitTrue { client.toolResponses.any { it.first == "m1" } }
            val resp = client.toolResponses.first { it.first == "m1" }.third
            assertTrue(resp.optBoolean("ok", false))
            assertTrue("Expected navContext after mutating tap_node: $resp", resp.optString("navContext").contains("pkg=$pkg"))
            assertTrue("Expected telemetry to record tool execution", coordinator.telemetrySnapshot().toolsExecuted >= 1L)
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun autonomousHarnessTemplate_isLeanAndPreservesAllCriticalContracts() {
        val raw = javaClass.classLoader!!.getResourceAsStream("templates/live/autonomous_harness.tpl")!!
            .bufferedReader().use { it.readText() }
        assertTrue(
            "Expected lean prompt template (< 6500 bytes), got ${raw.toByteArray().size} bytes",
            raw.toByteArray().size < 6_500,
        )
        val built = LivePromptCatalog.buildSystemInstruction(personaStyle = LivePersonaStyle.STANDARD)
        assertTrue(built.contains("SMART 3-MODE `back` NAVIGATION"))
        assertTrue(built.contains("STRICT TRUTHFUL COMPLETION RULE"))
        assertTrue(built.contains("COORDINATE SPACE DISCIPLINE"))
        assertTrue(built.contains("leave the cursor resting at the last clicked coordinate"))
        assertTrue(built.contains("backBudgetExhausted=true"))
        assertTrue(built.contains("double_tap"))
        assertTrue(built.contains("highlight_screen_area"))
        assertFalse(built.contains("{{TOOL_COUNT}}"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        pkg: String,
        windowType: String = "app",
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
        windowType = windowType,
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

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeSyncA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
        val onTapNode: (Int) -> JSONObject = { idx ->
            JSONObject().put("ok", true).put("matched", currentNodes.firstOrNull { it.index == idx }?.bestLabel.orEmpty())
        },
    ) : LiveDeviceControlService() {
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override fun collectWatcherSnapshot(maxElements: Int): Pair<String, List<IndexedScreenNode>> = currentPkg to currentNodes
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
    }

    private class RecordingSyncClient : GeminiLiveClient(OkHttpClient()) {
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
