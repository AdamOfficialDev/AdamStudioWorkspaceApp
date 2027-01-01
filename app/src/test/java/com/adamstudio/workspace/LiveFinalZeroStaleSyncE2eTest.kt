package com.adamstudio.workspace

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Rect
import android.util.DisplayMetrics
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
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
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class LiveFinalZeroStaleSyncE2eTest {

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

    @Test
    fun webrtcBitrateMatrix_scalesMonotonicallyAndProtectsVoiceAcrossAllTiersAndFpsOptions() {
        val tiers = listOf(512, 768, 1024)
        val fpsList = LiveModelCatalog.FPS_OPTIONS.sorted()
        assertEquals(listOf(1, 2, 3, 5, 10, 15, 24, 30), fpsList)

        for (edge in tiers) {
            var prevGoodBps = 0
            val expectedPoor = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(1, edge, LiveNetworkQuality.POOR)
            val expectedDegraded = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(2, edge, LiveNetworkQuality.DEGRADED)

            for (fps in fpsList) {
                val good = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps, edge, LiveNetworkQuality.GOOD)
                assertEquals(fps, good.maxFramerate)
                assertTrue(
                    "GOOD bitrate must grow monotonically for edge=$edge fps=$fps (${good.maxBitrateBps} <= $prevGoodBps)",
                    good.maxBitrateBps > prevGoodBps,
                )
                prevGoodBps = good.maxBitrateBps

                val poor = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps, edge, LiveNetworkQuality.POOR)
                assertEquals(1, poor.maxFramerate)
                assertEquals(
                    "POOR bitrate at edge=$edge fps=$fps must match capped 1 FPS budget",
                    expectedPoor.maxBitrateBps,
                    poor.maxBitrateBps,
                )
                assertTrue("POOR bitrate must be well below 300 kbps", poor.maxBitrateBps <= 300_000)

                val degraded = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps, edge, LiveNetworkQuality.DEGRADED)
                assertEquals(minOf(fps, 2), degraded.maxFramerate)
                if (fps >= 2) {
                    assertEquals(expectedDegraded.maxBitrateBps, degraded.maxBitrateBps)
                }
            }
        }
    }

    @Test
    fun navigationMemory_handlesLandscapeRootExitDialogMatrixAndWindowTypeHash() {
        val pkg = "com.example.media"
        // Landscape 2400x1080 bottom nav detection without hardcoded 1080x2400 assumptions.
        val landscapeRoot = listOf(
            makeNode(0, text = "Beranda", rect = Rect(100, 910, 500, 1050), pkg = pkg, screenW = 2400, screenH = 1080, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(1, text = "Cari", rect = Rect(900, 910, 1300, 1050), pkg = pkg, screenW = 2400, screenH = 1080, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(2, text = "Profil", rect = Rect(1700, 910, 2100, 1050), pkg = pkg, screenW = 2400, screenH = 1080, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        assertTrue(LiveNavigationMemory.analyzeScreen(pkg, landscapeRoot).looksLikeRoot)

        // Toast "Press back again to exit" on a screen with <=24 nodes -> true.
        val toastNodes = (0..18).map { i ->
            makeNode(i, text = "Row $i", rect = Rect(40, 200 + i * 90, 1000, 270 + i * 90), pkg = pkg)
        } + makeNode(19, text = "Press back again to exit", rect = Rect(200, 2050, 880, 2140), pkg = pkg, clickable = false)
        assertTrue(LiveNavigationMemory.isExitConfirmDialog(toastNodes))

        // Long prose feed mentioning "exit app", "keluar", and "batal" inside long paragraphs -> false.
        val proseChat = listOf(
            makeNode(0, text = "Artikel Panjang mengenai alur exit app dan bagaimana pengguna membatalkan keluar aplikasi saat membaca berita panjang hari ini.", rect = Rect(40, 260, 1000, 480), pkg = pkg, clickable = false),
            makeNode(1, text = "Catatan tambahan kedua yang menjelaskan mengapa pesan seperti yakin ingin keluar atau tekan batal tidak boleh dianggap dialog sistem.", rect = Rect(40, 520, 1000, 760), pkg = pkg, clickable = false),
            makeNode(2, text = "Mau keluar?", rect = Rect(40, 820, 600, 900), pkg = pkg, clickable = false),
        )
        assertFalse(LiveNavigationMemory.isExitConfirmDialog(proseChat))

        // Confirm+Cancel button pair in app window -> true.
        val buttonPairModal = (0..18).map { i ->
            makeNode(i, text = "Background $i", rect = Rect(40, 100 + i * 90, 1000, 170 + i * 90), pkg = pkg, clickable = false)
        } + listOf(
            makeNode(19, text = "Yakin ingin keluar?", rect = Rect(140, 1000, 940, 1120), pkg = pkg, clickable = false),
            makeNode(20, text = "Tidak", rect = Rect(180, 1180, 480, 1300), pkg = pkg),
            makeNode(21, text = "Keluar", rect = Rect(560, 1180, 860, 1300), pkg = pkg),
        )
        assertTrue(LiveNavigationMemory.isExitConfirmDialog(buttonPairModal))

        // Same nodes with windowType="app" vs "dialog" must produce distinct structural hashes.
        val appWinHash = LiveNavigationMemory.analyzeScreen(
            pkg,
            listOf(makeNode(0, text = "OK", rect = Rect(100, 500, 400, 620), pkg = pkg, windowType = "app")),
        ).screenHash
        val dialogWinHash = LiveNavigationMemory.analyzeScreen(
            pkg,
            listOf(makeNode(0, text = "OK", rect = Rect(100, 500, 400, 620), pkg = pkg, windowType = "dialog")),
        ).screenHash
        assertNotEquals(appWinHash, dialogWinHash)
    }

    @Test
    fun orchestrator_densityAware24dpProximityRadiusBlocksHighDpiJitter() = runTest {
        val baseApp = ApplicationProvider.getApplicationContext<Application>()
        val highDpiContext = densityContext(baseApp, density = 3.5f) // 24dp * 3.5 = 84px (old hardcoded 48px would miss 70px jitter!)
        val pkg = "com.example.highdpi"
        val nodes = listOf(
            makeNode(0, text = "Account", rect = Rect(100, 300, 600, 520), pkg = pkg),
        )
        val svc = FakeFinalSyncA11yService(currentPkg = pkg, currentNodes = nodes)
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = highDpiContext,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "klik akun" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val tap1 = orch.executeStepFast("tap_screen", """{"px":250,"py":400,"coord_space":"pixel"}""").result.responseJson
        assertTrue(tap1.optBoolean("ok", false))
        // 70px shift exceeds old hardcoded 48px, but is inside density-scaled 24dp (84px) on 3.5x flagship displays.
        val tap2 = orch.executeStepFast("tap_screen", """{"px":320,"py":400,"coord_space":"pixel"}""").result.responseJson
        assertFalse(tap2.optBoolean("ok", true))
        assertTrue(tap2.optBoolean("duplicateTapBlocked", false))
        // 150px shift exceeds 84px radius -> NOT blocked by proximity.
        val tap3 = orch.executeStepFast("tap_screen", """{"px":400,"py":400,"coord_space":"pixel"}""").result.responseJson
        assertFalse(tap3.optBoolean("duplicateTapBlocked", false))
        assertTrue(tap3.optBoolean("ok", false))
    }

    @Test
    fun deviceControlService_preCheckSkipsSensitivePackageBeforeScanningTree() {
        val bankPkg = "com.bca.mobile"
        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = bankPkg
        }
        val (pkg, nodes) = svc.collectWatcherSnapshot()
        assertEquals(bankPkg, pkg)
        assertTrue("Sensitive banking package must return empty nodes without scraping", nodes.isEmpty())
        val snap = LiveScreenShareBridge.telemetry.snapshot()
        assertEquals(1L, snap.a11ySkippedSensitive)
        assertEquals(0L, snap.a11yScans)
    }

    @Test
    fun coordinator_updatesNavContextForOpenSettingsAndSwipeScrollAndRecordsTelemetry() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false))
        val client = RecordingFinalClient()
        val pkg = "com.example.settings"
        val rootNodes = listOf(
            makeNode(0, text = "Beranda", rect = Rect(10, 2180, 260, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(1, text = "Cari", rect = Rect(360, 2180, 660, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(2, text = "Profil", rect = Rect(720, 2180, 1020, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        val svc = FakeFinalSyncA11yService(currentPkg = pkg, currentNodes = rootNodes)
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

            LiveScreenShareBridge.telemetry.recordFrameCapture(captureMs = 3L, encodeMs = 5L, sent = true)
            assertTrue(coordinator.sendLiveText("scroll ke bawah"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("sw1", "swipe_scroll", """{"direction":"down"}""")))
            awaitTrue { client.toolResponses.any { it.first == "sw1" } }
            val swResp = client.toolResponses.first { it.first == "sw1" }.third
            assertTrue(swResp.optBoolean("ok", false))
            assertTrue("Expected navContext after swipe_scroll: $swResp", swResp.optString("navContext").contains("pkg=$pkg"))
            assertEquals(1L, swResp.optLong("frameSeq", -1L))

            val tel = coordinator.telemetrySnapshot()
            assertTrue(tel.toolsExecuted >= 1L)
            assertEquals(1L, tel.frameSeq)
            assertTrue(tel.toCompactSummary().contains("tools="))

            LiveScreenShareBridge.telemetry.reset()
            assertEquals(0L, coordinator.telemetrySnapshot().frameSeq)
            assertEquals(0L, coordinator.telemetrySnapshot().toolsExecuted)
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun allPersonaPrompts_remainLeanWithZeroLeakedPlaceholdersAndConsistentRules() {
        val rawTpl = javaClass.classLoader!!.getResourceAsStream("templates/live/autonomous_harness.tpl")!!
            .bufferedReader().use { it.readText() }
        assertTrue("Expected lean template (< 6500 bytes), got ${rawTpl.toByteArray().size}", rawTpl.toByteArray().size < 6_500)
        for (style in LivePersonaStyle.entries) {
            val built = LivePromptCatalog.buildSystemInstruction(personaStyle = style)
            assertFalse("Unresolved placeholder in $style", built.contains("{{USER_NAME}}"))
            assertFalse("Unresolved placeholder in $style", built.contains("{{ASSISTANT_NAME}}"))
            assertFalse("Unresolved placeholder in $style", built.contains("{{APP_NAME}}"))
            assertFalse("Unresolved placeholder in $style", built.contains("{{TOOL_COUNT}}"))
            assertTrue(built.contains("SMART 3-MODE `back` NAVIGATION"))
            assertTrue(built.contains("EXECUTION HONESTY"))
            assertTrue(built.contains("NEVER claim an action succeeded"))
            assertTrue(built.contains("leave the cursor resting at the last clicked coordinate"))
        }

        // Smoke verify double-buffer + back-budget integration constants stay aligned.
        val scratch = LiveScreenFrameEncoder.FrameScratch()
        try {
            val a = scratch.ensureCropPixels(8)
            assertTrue(scratch.swapCaptureToCache(2, 4) != null)
            val b = scratch.ensureCropPixels(8)
            assertTrue(b !== a)
            assertTrue(scratch.swapCaptureToCache(2, 4) != null)
            assertTrue(scratch.ensureCropPixels(8) === a)
        } finally {
            scratch.release()
        }
        assertEquals(LiveBackActionBudget.BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali ke chat Budi").mode)
        assertEquals(LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT, LiveBackActionBudget.parseBackIntent("kembali ke halaman awal aplikasi").mode)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun densityContext(base: Context, density: Float): Context {
        val dm = DisplayMetrics().apply {
            this.density = density
            this.densityDpi = (density * 160).toInt()
        }
        val fakeRes = object : Resources(base.assets, dm, base.resources.configuration) {
            override fun getDisplayMetrics(): DisplayMetrics = dm
        }
        return object : ContextWrapper(base) {
            override fun getResources(): Resources = fakeRes
        }
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        pkg: String,
        screenW: Int = 1080,
        screenH: Int = 2400,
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

    private class FakeFinalSyncA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
    ) : LiveDeviceControlService() {
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override fun collectWatcherSnapshot(maxElements: Int): Pair<String, List<IndexedScreenNode>> = currentPkg to currentNodes
        override suspend fun tapNodeByIndex(index: Int): JSONObject =
            JSONObject().put("ok", true).put("matched", currentNodes.firstOrNull { it.index == index }?.bestLabel.orEmpty())

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject = JSONObject().put("ok", true).put("px", (px ?: x ?: 0.0).toInt()).put("py", (py ?: y ?: 0.0).toInt())

        override fun peekTapTarget(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
        ): TapTargetPeek {
            val tx = (px ?: 0.0).toInt()
            val ty = (py ?: 0.0).toInt()
            val hit = currentNodes.firstOrNull { it.rect.contains(tx, ty) }
            return TapTargetPeek(
                resolved = true,
                px = tx,
                py = ty,
                hitLabel = hit?.bestLabel.orEmpty(),
                coordSpaceUsed = "pixel",
                screenW = 1080,
                screenH = 2400,
                zone = hit?.zone.orEmpty(),
                inWebView = false,
            )
        }

        override suspend fun swipeDirection(direction: String, amount: String): JSONObject =
            JSONObject().put("ok", true).put("direction", direction).put("amount", amount)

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

    private class RecordingFinalClient : GeminiLiveClient(OkHttpClient()) {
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
