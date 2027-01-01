package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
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
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.sync.Mutex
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFinalScopeAndBackBudgetVerificationE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    @Test
    fun coordinatorE2E_singleBackVoiceCommand_locksStrictlyOnceAcrossCloudTurnsAndDismissKeyboard() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(
            AppSettings(apiKey = "AIzaTestKey", liveAutoOverlay = false, liveCursorEnabled = true),
        )
        val client = RecordingLiveClient()
        val backExecCount = AtomicInteger(0)
        val svc = FakeBrowserA11yService(
            currentNodes = chromePinterestNodes(),
            onGlobalBack = {
                backExecCount.incrementAndGet()
                JSONObject().put("ok", true).put("action", "back")
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Interim then final on the same spoken command ("kembali") -> budget stays 1 total!
            client.lastCallbacks?.onInputTranscription("kembali", finished = false)
            awaitTrue { backExecCount.get() >= 1 || svc.globalBackCalls.get() >= 1 }
            client.lastCallbacks?.onInputTranscription("kembali", finished = true)

            // Wait briefly for any fast-path back to settle cleanly.
            awaitTrue { backExecCount.get() == 1 }

            // Model tries to execute back a 2nd time, 3rd time, dismiss_keyboard, then 4th time AFTER onTurnComplete().
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("b2", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "b2" } }
            val r2 = client.toolResponses.first { it.first == "b2" }.third
            assertTrue(
                "2nd back must be blocked by fast-path dedup or back budget",
                r2.optBoolean("backBudgetExhausted", false) || r2.optBoolean("deduplicatedByFastPath", false),
            )
            if (r2.optBoolean("backBudgetExhausted", false)) {
                assertFalse("Honest back-budget block must never fake ok=true", r2.optBoolean("ok", true))
                assertFalse(r2.optBoolean("executed", true))
                assertFalse(r2.optBoolean("verified", true))
                assertEquals("BLOCKED_BY_BACK_BUDGET", r2.optString("taskState"))
            } else {
                assertTrue(r2.optBoolean("ok", false))
            }
            assertEquals("SILENT_MODE_NO_AUDIO", r2.optString("speechPolicy"))
            assertTrue(r2.optBoolean("skipReply", false))

            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("b3", "press_key", """{"key":"dismiss_keyboard"}""")))
            awaitTrue { client.toolResponses.any { it.first == "b3" } }
            val r3 = client.toolResponses.first { it.first == "b3" }.third
            assertTrue(r3.optBoolean("ok", false))
            assertTrue(r3.optBoolean("skippedExtraBack", false))

            client.lastCallbacks?.onTurnComplete()
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("b4", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "b4" } }
            val r4 = client.toolResponses.first { it.first == "b4" }.third
            assertTrue(
                "4th back after onTurnComplete must be blocked by back budget or fast-path dedup",
                r4.optBoolean("backBudgetExhausted", false) || r4.optBoolean("deduplicatedByFastPath", false),
            )

            assertEquals("Single 'kembali' command must execute back EXACTLY ONCE across all paths", 1, backExecCount.get())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun coordinatorE2E_explicitDoubleBack_allowsExactlyTwoAndBlocksThird() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(
            AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true),
        )
        val client = RecordingLiveClient()
        val backExecCount = AtomicInteger(0)
        val svc = FakeBrowserA11yService(
            currentNodes = chromePinterestNodes(),
            onGlobalBack = {
                backExecCount.incrementAndGet()
                JSONObject().put("ok", true).put("action", "back")
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            assertTrue(coordinator.sendLiveText("kembali dua kali"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("d1", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "d1" } }
            assertFalse(client.toolResponses.first { it.first == "d1" }.third.optBoolean("backBudgetExhausted", false))

            client.lastCallbacks?.onTurnComplete()
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("d2", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "d2" } }
            assertFalse(client.toolResponses.first { it.first == "d2" }.third.optBoolean("backBudgetExhausted", false))

            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("d3", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "d3" } }
            val r3 = client.toolResponses.first { it.first == "d3" }.third
            assertTrue(r3.optBoolean("backBudgetExhausted", false))
            assertEquals(2, r3.optInt("backUsed", -1))
            assertEquals(2, r3.optInt("backMax", -1))

            assertEquals(2, backExecCount.get())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun coordinatorE2E_failedBackReleasesBudgetForOneRetryThenLocksAndResetsOnNewSession() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(
            AppSettings(apiKey = "AIzaTestKey", liveAutoOverlay = false, liveCursorEnabled = true),
        )
        val client = RecordingLiveClient()
        val attempt = AtomicInteger(0)
        val successCount = AtomicInteger(0)
        val svc = FakeBrowserA11yService(
            currentNodes = chromePinterestNodes(),
            onGlobalBack = {
                val n = attempt.incrementAndGet()
                if (n == 1) {
                    JSONObject().put("ok", false).put("error", "Transient OS failure")
                } else {
                    successCount.incrementAndGet()
                    JSONObject().put("ok", true).put("action", "back")
                }
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // User sends "kembali sekarang" (non-fast-path or routed with cloud) — handle both safely:
            coordinator.sendLiveText("kembali sekarang")
            // Ensure first attempt (which fails) happened before testing retry.
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("f1", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "f1" } }
            awaitTrue { attempt.get() >= 1 }

            // Retry once -> MUST succeed once total!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("f2", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "f2" } }
            assertEquals("Failed first back must allow exactly one successful retry", 1, successCount.get())

            // Third call -> MUST be blocked!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("f3", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "f3" } }
            assertTrue(client.toolResponses.first { it.first == "f3" }.third.optBoolean("backBudgetExhausted", false))
            assertEquals(1, successCount.get())

            // Stopping and restarting a fresh session resets back budget cleanly!
            val prevCallbacks = client.lastCallbacks
            coordinator.stopLiveSession()
            awaitTrue { !client.isConnected }
            coordinator.startLiveSession()
            awaitTrue { client.isConnected && client.lastCallbacks !== prevCallbacks && client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            coordinator.sendLiveText("kembali sekarang")
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("s2b1", "global_action", """{"action":"back"}""")))
            awaitTrue { client.toolResponses.any { it.first == "s2b1" } }
            assertFalse(client.toolResponses.first { it.first == "s2b1" }.third.optBoolean("backBudgetExhausted", false))
            assertEquals(2, successCount.get())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun coordinatorE2E_chromePinterestDuplicateIcons_blocksChromeAndRoutesToWebViewUnlessExplicit() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(
            AppSettings(apiKey = "AIzaTestKey", liveAutoOverlay = false, liveCursorEnabled = true),
        )
        val client = RecordingLiveClient()
        val svc = FakeBrowserA11yService(currentNodes = chromePinterestNodes())
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // User speaks intent inside Chrome showing Pinterest.
            client.lastCallbacks?.onInputTranscription("klik titik tiga untuk download gambar", finished = true)
            awaitTrue { coordinator.uiState.value.transcripts.any { it.text.contains("titik tiga") } }

            // 1) Wrong tap_node(3) = Chrome toolbar ⋮ -> BLOCKED & redirects to #6 (Pinterest ...).
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("p1", "tap_node", """{"index":3}""")))
            awaitTrue { client.toolResponses.any { it.first == "p1" } }
            val p1 = client.toolResponses.first { it.first == "p1" }.third
            assertFalse(p1.optBoolean("ok", true))
            assertTrue(p1.optBoolean("wrongTargetBlocked", false))
            assertEquals(6, p1.optInt("suggestedNodeIndex", -1))
            assertTrue(svc.tappedNodeIndices.isEmpty())

            // 2) Wrong raw tap_screen(1007, 175) = Chrome toolbar ⋮ -> BLOCKED by exact (px, py) hit-test!
            client.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("p2", "tap_screen", """{"px":1007,"py":175,"coord_space":"pixel"}""")),
            )
            awaitTrue { client.toolResponses.any { it.first == "p2" } }
            val p2 = client.toolResponses.first { it.first == "p2" }.third
            assertFalse(p2.optBoolean("ok", true))
            assertTrue(p2.optBoolean("wrongTargetBlocked", false))
            assertEquals(6, p2.optInt("suggestedNodeIndex", -1))
            assertTrue(svc.tappedCoords.isEmpty())

            // 3) Correct tap_node(6) = Pinterest ... -> ALLOWED!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("p3", "tap_node", """{"index":6}""")))
            awaitTrue { client.toolResponses.any { it.first == "p3" } }
            assertTrue(client.toolResponses.first { it.first == "p3" }.third.optBoolean("ok", false))
            assertEquals(listOf(6), svc.tappedNodeIndices.toList())

            // 4) User explicitly asks for browser settings -> Chrome toolbar ⋮ (#3) is ALLOWED!
            client.lastCallbacks?.onInputTranscription("buka setting browser chrome", finished = true)
            awaitTrue { coordinator.uiState.value.transcripts.any { it.text.contains("setting browser") } }
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("p4", "tap_node", """{"index":3}""")))
            awaitTrue { client.toolResponses.any { it.first == "p4" } }
            assertTrue(client.toolResponses.first { it.first == "p4" }.third.optBoolean("ok", false))
            assertEquals(listOf(6, 3), svc.tappedNodeIndices.toList())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun realPeekTapTarget_classifiesChromeWebViewAndPopupOverlayZonesAccurately() {
        val root = createMockNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1220, 2712))
        val omnibox = createMockNode(
            className = "android.widget.EditText",
            viewId = "com.android.chrome:id/url_bar",
            text = "id.pinterest.com/pin/777",
            rect = Rect(150, 120, 920, 240),
            clickable = true,
            editable = true,
        )
        val chromeMore = createMockNode(
            className = "android.widget.ImageButton",
            viewId = "com.android.chrome:id/menu_button",
            desc = "More options",
            rect = Rect(1070, 120, 1190, 240),
            clickable = true,
        )
        val webView = createMockNode(
            className = "android.webkit.WebView",
            rect = Rect(0, 260, 1220, 2500),
        )
        val pinMore = createMockNode(
            className = "android.widget.Button",
            desc = "More options",
            rect = Rect(640, 1850, 760, 1970),
            clickable = true,
        )
        val popupRoot = createMockNode(
            className = "android.widget.ListView",
            rect = Rect(350, 1200, 1050, 1650),
        )
        val popupItem = createMockNode(
            className = "android.widget.TextView",
            text = "Unduh gambar",
            rect = Rect(380, 1300, 1020, 1440),
            clickable = true,
        )
        addChildren(webView, pinMore)
        addChildren(root, omnibox, chromeMore, webView)
        addChildren(popupRoot, popupItem)

        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1220, heightPx = 2712, densityDpi = 480)

            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(popupRoot to "popup", root to "app")
        }

        val chromeHit = svc.peekTapTarget(px = 1130.0, py = 180.0, coordSpace = "pixel")
        assertTrue(chromeHit.resolved)
        assertEquals("More options", chromeHit.hitLabel)
        assertEquals(LiveGeometryGuard.ZONE_BROWSER_CHROME, chromeHit.zone)
        assertFalse(chromeHit.inWebView)
        assertEquals(1220, chromeHit.screenW)
        assertEquals(2712, chromeHit.screenH)

        val webHit = svc.peekTapTarget(px = 700.0, py = 1910.0, coordSpace = "pixel")
        assertTrue(webHit.resolved)
        assertEquals("More options", webHit.hitLabel)
        assertEquals(LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, webHit.zone)
        assertTrue(webHit.inWebView)

        val popupHit = svc.peekTapTarget(px = 700.0, py = 1370.0, coordSpace = "pixel")
        assertTrue(popupHit.resolved)
        assertEquals("Unduh gambar", popupHit.hitLabel)
        assertEquals(LiveGeometryGuard.ZONE_MENU_POPUP, popupHit.zone)
        assertFalse(popupHit.inWebView)
    }

    @Test
    fun orchestratorE2E_tapElementRoutesUnseenDuplicateLabelsWithDynamicScreenDimensions() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val w = 1220
        val h = 2712
        val nodes = listOf(
            makeNode(0, text = "id.example.org/item", viewId = "url_bar", rect = Rect(150, 120, 920, 240), zone = LiveGeometryGuard.ZONE_OMNIBOX, editable = true, w = w, h = h),
            makeNode(1, desc = "Quantum Action", viewId = "toolbar_qa", rect = Rect(1070, 120, 1190, 240), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false, w = w, h = h),
            makeNode(2, desc = "Quantum Action", viewId = "web_qa", rect = Rect(640, 1850, 760, 1970), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true, w = w, h = h),
        )
        val recordedScopes = CopyOnWriteArrayList<String>()
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(widthPx = w, heightPx = h, densityDpi = 480)
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes
            override fun peekBestMatchingNodeInfo(query: String, scope: String, userIntent: String): MatchedNodePeek? {
                val chosen = if (scope.equals("chrome", ignoreCase = true)) nodes[1] else nodes[2]
                return MatchedNodePeek(
                    label = chosen.bestLabel,
                    zone = chosen.zone,
                    inWebView = chosen.inWebView,
                    rect = Rect(chosen.rect),
                    screenW = w,
                    screenH = h,
                )
            }
            override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject {
                recordedScopes.add(scope)
                val chosen = if (scope.equals("chrome", ignoreCase = true)) nodes[1] else nodes[2]
                return JSONObject()
                    .put("ok", true)
                    .put("matched", chosen.bestLabel)
                    .put("px", chosen.px)
                    .put("py", chosen.py)
            }
        }
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "klik quantum action" },
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        val autoRes = orch.executeStepFast("tap_element", JSONObject().put("text", "Quantum Action").toString()).result.responseJson
        assertTrue(autoRes.optBoolean("ok", false))
        assertEquals(700, autoRes.optInt("px"))
        assertEquals(1910, autoRes.optInt("py"))

        val chromeRes = orch.executeStepFast(
            "tap_element",
            JSONObject().put("text", "Quantum Action").put("scope", "chrome").toString(),
        ).result.responseJson
        assertTrue(chromeRes.optBoolean("ok", false))
        assertEquals(1130, chromeRes.optInt("px"))
        assertEquals(180, chromeRes.optInt("py"))
        assertEquals(listOf("auto", "chrome"), recordedScopes.toList())
    }

    private fun chromePinterestNodes(): List<IndexedScreenNode> = listOf(
        makeNode(0, desc = "Back", rect = Rect(20, 120, 130, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false),
        makeNode(1, text = "id.pinterest.com/pin/123", viewId = "url_bar", rect = Rect(140, 120, 800, 230), zone = LiveGeometryGuard.ZONE_OMNIBOX, editable = true, inWebView = false),
        makeNode(2, desc = "Share", rect = Rect(810, 120, 930, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false),
        makeNode(3, desc = "More options", rect = Rect(950, 120, 1065, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false),
        makeNode(4, desc = "Back", rect = Rect(35, 280, 155, 400), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true),
        makeNode(5, desc = "Share", rect = Rect(430, 1685, 540, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true),
        makeNode(6, desc = "More options", rect = Rect(560, 1685, 670, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true),
        makeNode(7, text = "Simpan", rect = Rect(810, 1685, 1050, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true),
    )

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        zone: String,
        editable: Boolean = false,
        inWebView: Boolean = false,
        w: Int = 1080,
        h: Int = 2400,
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = viewId,
        className = if (editable) "android.widget.EditText" else "android.widget.Button",
        packageName = "com.android.chrome",
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX() / w.toFloat()) * 1000).toInt(),
        yNorm = ((rect.centerY() / h.toFloat()) * 1000).toInt(),
        observedScreenW = w,
        observedScreenH = h,
        clickable = true,
        longClickable = false,
        editable = editable,
        scrollable = false,
        enabled = true,
        px = rect.centerX(),
        py = rect.centerY(),
        zone = zone,
        inWebView = inWebView,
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

    private fun createMockNode(
        className: String,
        viewId: String = "",
        text: String = "",
        desc: String = "",
        rect: Rect,
        clickable: Boolean = false,
        editable: Boolean = false,
    ): AccessibilityNodeInfo {
        @Suppress("DEPRECATION")
        val node = AccessibilityNodeInfo.obtain()
        node.className = className
        if (viewId.isNotEmpty()) node.viewIdResourceName = viewId
        if (text.isNotEmpty()) node.text = text
        if (desc.isNotEmpty()) node.contentDescription = desc
        node.setBoundsInScreen(rect)
        node.isClickable = clickable
        node.isEditable = editable
        node.isEnabled = true
        node.isVisibleToUser = true
        return node
    }

    private fun addChildren(parent: AccessibilityNodeInfo, vararg children: AccessibilityNodeInfo) {
        val shadowParent = Shadows.shadowOf(parent)
        children.forEach { shadowParent.addChild(it) }
    }

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeBrowserA11yService(
        var currentNodes: List<IndexedScreenNode>,
        val onGlobalBack: () -> JSONObject = { JSONObject().put("ok", true).put("action", "back") },
    ) : LiveDeviceControlService() {
        val tappedNodeIndices = CopyOnWriteArrayList<Int>()
        val tappedCoords = CopyOnWriteArrayList<Pair<Int, Int>>()
        val globalBackCalls = AtomicInteger(0)

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = "com.android.chrome"

        override fun getSnapshotNode(index: Int): IndexedScreenNode? =
            currentNodes.firstOrNull { it.index == index }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val arr = JSONArray()
            currentNodes.forEach { n ->
                arr.put(
                    JSONObject()
                        .put("index", n.index)
                        .put("text", n.text)
                        .put("desc", n.desc)
                        .put("zone", n.zone)
                        .put("inWebView", n.inWebView)
                        .put("px", n.px)
                        .put("py", n.py),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("package", "com.android.chrome")
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("elementCount", currentNodes.size)
                .put("elements", arr)
        }

        override fun executeGlobalAction(action: String): JSONObject {
            if (action.equals("back", ignoreCase = true)) {
                globalBackCalls.incrementAndGet()
                return onGlobalBack()
            }
            return JSONObject().put("ok", true).put("action", action)
        }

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
                inWebView = hit?.inWebView == true,
                hitRect = hit?.rect,
            )
        }

        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            tappedNodeIndices.add(index)
            val node = getSnapshotNode(index)
            return JSONObject()
                .put("ok", node != null)
                .put("index", index)
                .put("matched", node?.bestLabel.orEmpty())
                .put("px", node?.px ?: 0)
                .put("py", node?.py ?: 0)
        }

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject {
            val rx = (px ?: x ?: 0.0).toInt()
            val ry = (py ?: y ?: 0.0).toInt()
            tappedCoords.add(rx to ry)
            return JSONObject().put("ok", true).put("px", rx).put("py", ry)
        }
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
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

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }

        override fun disconnect() {
            connected = false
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
