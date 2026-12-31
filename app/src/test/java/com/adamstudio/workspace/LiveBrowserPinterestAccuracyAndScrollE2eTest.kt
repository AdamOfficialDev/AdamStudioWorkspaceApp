package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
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
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveBrowserPinterestAccuracyAndScrollE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
    }

    @Test
    fun `E2E 1 - browser media guard blocks Pinterest search bar and Chrome omnibox while allowing real photo tap`() = runBlocking {
        val omniboxNode = makeNode(
            index = 0,
            text = "id.pinterest.com/search/pins/?q=rok",
            viewId = "url_bar",
            rect = Rect(120, 120, 960, 240),
            zone = LiveGeometryGuard.ZONE_OMNIBOX,
            clickable = true,
            editable = true,
            pkg = "com.android.chrome",
        )
        val searchBarNode = makeNode(
            index = 1,
            text = "Pin",
            viewId = "search_input",
            rect = Rect(80, 380, 1000, 510),
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            clickable = true,
            editable = true,
            inWebView = true,
            pkg = "com.android.chrome",
        )
        val scoutPhotoNode = makeNode(
            index = 2,
            text = "Tiga siswi pramuka",
            rect = Rect(30, 820, 520, 1340),
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            clickable = true,
            inWebView = true,
            pkg = "com.android.chrome",
        )
        val nodes = listOf(omniboxNode, searchBarNode, scoutPhotoNode)
        val dispatchedTaps = mutableListOf<Pair<Double, Double>>()

        val spyService = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes
            override fun getCurrentForegroundPackage(): String = "com.android.chrome"
            override fun peekTapTarget(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
            ): TapTargetPeek {
                val resolved = LiveGeometryGuard.resolvePointToPixel(
                    x = x,
                    y = y,
                    px = px,
                    py = py,
                    coordSpaceRaw = coordSpace,
                    screenW = 1080,
                    screenH = 2400,
                ) ?: return TapTargetPeek(
                    resolved = false,
                    px = 0,
                    py = 0,
                    hitLabel = "",
                    coordSpaceUsed = "",
                    screenH = 2400,
                )
                val label = when {
                    omniboxNode.rect.contains(resolved.px, resolved.py) -> omniboxNode.bestLabel
                    searchBarNode.rect.contains(resolved.px, resolved.py) -> searchBarNode.bestLabel
                    scoutPhotoNode.rect.contains(resolved.px, resolved.py) -> scoutPhotoNode.bestLabel
                    else -> ""
                }
                return TapTargetPeek(
                    resolved = true,
                    px = resolved.px,
                    py = resolved.py,
                    hitLabel = label,
                    coordSpaceUsed = resolved.coordSpace.wireName,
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
                val resolved = LiveGeometryGuard.resolvePointToPixel(
                    x = x,
                    y = y,
                    px = px,
                    py = py,
                    coordSpaceRaw = coordSpace,
                    screenW = 1080,
                    screenH = 2400,
                )!!
                dispatchedTaps.add(resolved.px.toDouble() to resolved.py.toDouble())
                return JSONObject()
                    .put("ok", true)
                    .put("px", resolved.px)
                    .put("py", resolved.py)
                    .put("x", resolved.xNorm)
                    .put("y", resolved.yNorm)
            }

            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.android.chrome")
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("elementCount", nodes.size)
                .put("elements", JSONArray())
        }
        LiveDeviceControlBridge.setService(spyService)

        val app = ApplicationProvider.getApplicationContext<Application>()
        var activeUtterance = "klik foto yang bertiga tuh yang pramuka tuh"
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { spyService },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { activeUtterance },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1. Video 01:47 repro: raw px/py=(275,449) hits Pinterest search bar at 18.7% -> MUST BE BLOCKED!
        val blockedSearch = orchestrator.executeStep(
            "tap_screen",
            """{"px":275,"py":449,"coord_space":"pixel"}""",
        )
        assertFalse(blockedSearch.result.responseJson.optBoolean("ok", true))
        assertTrue(blockedSearch.result.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals("media_target_header_mismatch", blockedSearch.result.responseJson.optString("category"))
        assertTrue(dispatchedTaps.isEmpty())

        // 2. Video 02:55 repro: follow-up utterance retaining photo intent still blocks Chrome omnibox (684,180)
        activeUtterance = "gambarnya ada cewek bertiga | klik klik klik"
        val blockedOmnibox = orchestrator.executeStep(
            "tap_screen",
            """{"px":684,"py":180,"coord_space":"pixel"}""",
        )
        assertFalse(blockedOmnibox.result.responseJson.optBoolean("ok", true))
        assertTrue(blockedOmnibox.result.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals("media_target_header_mismatch", blockedOmnibox.result.responseJson.optString("category"))
        assertTrue(dispatchedTaps.isEmpty())

        // 3. Normalized coord tap (x=255, y=450 -> px=275, py=1080) on actual scout photo SUCCEEDS!
        val allowedPhoto = orchestrator.executeStep(
            "tap_screen",
            """{"x":255,"y":450,"coord_space":"normalized"}""",
        )
        assertTrue(allowedPhoto.result.responseJson.optBoolean("ok", false))
        assertEquals(1, dispatchedTaps.size)
        assertEquals(275.0, dispatchedTaps.first().first, 2.0)
        assertEquals(1080.0, dispatchedTaps.first().second, 2.0)

        // 4. Explicit address bar request is NOT falsely blocked.
        val explicitUrlDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = omniboxNode.bestLabel,
            userIntent = "buka address bar ganti url",
            screenNodes = nodes,
            isCoordinateTap = true,
            tapPy = 180,
            screenH = 2400,
        )
        assertFalse(explicitUrlDecision.blocked)

        // 5. Non-browser screen keeps 0.16f threshold so y=449 (18.7%) is NOT wrongly blocked outside browsers.
        val nonBrowserNodes = listOf(
            makeNode(
                index = 0,
                text = "Judul",
                rect = Rect(0, 60, 1080, 220),
                zone = LiveGeometryGuard.ZONE_TOP_BAR,
                pkg = "com.example.gallery",
            ),
        )
        val nonBrowserDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "",
            userIntent = "klik foto yang itu",
            screenNodes = nonBrowserNodes,
            isCoordinateTap = true,
            tapPy = 449,
            screenH = 2400,
        )
        assertFalse(nonBrowserDecision.blocked)
    }

    @Test
    fun `E2E 2 - in-page Simpan action blocks omnibox mismatch and detects likely normalized-as-pixel coords`() {
        val omniboxNode = makeNode(
            index = 0,
            text = "id.pinterest.com/pin/123",
            viewId = "url_bar",
            rect = Rect(120, 120, 960, 240),
            zone = LiveGeometryGuard.ZONE_OMNIBOX,
            pkg = "com.android.chrome",
        )
        val simpanNode = makeNode(
            index = 1,
            text = "Simpan",
            rect = Rect(760, 1380, 1000, 1500),
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            inWebView = true,
            pkg = "com.android.chrome",
        )
        val nodes = listOf(omniboxNode, simpanNode)

        val blocked = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = omniboxNode.bestLabel,
            userIntent = "klik simpan ini",
            screenNodes = nodes,
            isCoordinateTap = true,
            tapPy = 180,
            screenH = 2400,
        )
        assertTrue(blocked.blocked)
        assertEquals("inpage_action_omnibox_mismatch", blocked.category)

        val blockedWithImageWord = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = omniboxNode.bestLabel,
            userIntent = "klik simpan gambar ini",
            screenNodes = nodes,
            isCoordinateTap = true,
            tapPy = 180,
            screenH = 2400,
        )
        assertTrue(blockedWithImageWord.blocked)
        assertEquals("media_target_header_mismatch", blockedWithImageWord.category)

        val allowed = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Simpan",
            userIntent = "klik simpan gambar ini",
            screenNodes = nodes,
            isCoordinateTap = false,
            hitIndex = 1,
            tapPy = 1440,
            screenH = 2400,
        )
        assertFalse(allowed.blocked)

        assertTrue(LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(275, 449, 1080, 2400))
        assertFalse(LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(275, 1080, 1080, 2400))
        assertFalse(LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(275, 120, 800, 1000))
    }

    @Test
    fun `E2E 3 - WebView navigation landmark does not falsely occlude Simpan button`() {
        assertFalse(
            LiveGeometryGuard.isModalOrDrawerContainer(
                className = "android.view.View",
                viewId = "site-nav",
                roleHint = "navigation",
            ),
        )
        assertTrue(
            LiveGeometryGuard.isModalOrDrawerContainer(
                className = "androidx.drawerlayout.widget.DrawerLayout",
                viewId = "main_drawer",
                roleHint = "navigation drawer",
            ),
        )
        assertTrue(
            LiveGeometryGuard.isModalOrDrawerContainer(
                className = "android.app.Dialog",
                viewId = "confirm_dialog",
                roleHint = "dialog",
            ),
        )
        assertTrue(
            LiveGeometryGuard.isModalOrDrawerContainer(
                className = "android.view.ViewGroup",
                viewId = "bottom_sheet",
                roleHint = "",
            ),
        )
    }

    @Test
    fun `E2E 4 - compactSnapshotSafe and scanScreenTree preserve Simpan button on dense Pinterest DOM`() {
        val denseElements = JSONArray()
        repeat(24) { i ->
            denseElements.put(
                JSONObject()
                    .put("index", i)
                    .put("text", "Inspirasi outfit rok SMK span pramuka aesthetic foto ke-$i dengan deskripsi sangat panjang")
                    .put("px", 300)
                    .put("py", 420 + (i % 6) * 280)
                    .put("inWebView", true),
            )
        }
        denseElements.put(
            JSONObject()
                .put("index", 24)
                .put("text", "Simpan")
                .put("px", 880)
                .put("py", 1420)
                .put("clickable", true)
                .put("inWebView", true),
        )
        val denseDump = JSONObject()
            .put("package", "com.android.chrome")
            .put("isBrowser", true)
            .put("hasWebContent", true)
            .put("elementCount", denseElements.length())
            .put("elements", denseElements)

        val compact = LiveHarnessOrchestrator.compactSnapshotSafe(denseDump, maxChars = 1100)
        val reparsed = JSONObject(compact.toString())
        assertTrue(reparsed.optBoolean("elementsTruncated", false))
        val survived = reparsed.getJSONArray("elements")
        val labels = (0 until survived.length()).map { survived.getJSONObject(it).optString("text") }
        assertTrue("Expected Simpan button to survive compactSnapshotSafe truncation, got: $labels", labels.contains("Simpan"))

        // Real LiveDeviceControlService tree scan with 25 long pin texts + 1 navigation landmark + 1 Simpan CTA at the end
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        try {
            @Suppress("DEPRECATION")
            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            @Suppress("DEPRECATION")
            val navLandmark = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.webkit.WebView"
                isVisibleToUser = true
                extras.putCharSequence("AccessibilityNodeInfo.roleDescription", "navigation")
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            val shadowRoot = Shadows.shadowOf(root)
            val shadowNav = Shadows.shadowOf(navLandmark)
            repeat(25) { i ->
                @Suppress("DEPRECATION")
                val pinDesc = AccessibilityNodeInfo.obtain().apply {
                    packageName = "com.android.chrome"
                    className = "android.widget.TextView"
                    text = "Pin deskripsi panjang nomor $i tentang seragam sekolah dan inspirasi foto"
                    isVisibleToUser = true
                    isClickable = false
                    setBoundsInScreen(Rect(20, 400 + (i % 6) * 260, 520, 620 + (i % 6) * 260))
                }
                shadowNav.addChild(pinDesc)
            }
            @Suppress("DEPRECATION")
            val simpanBtn = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.widget.Button"
                text = "Simpan"
                isVisibleToUser = true
                isClickable = true
                setBoundsInScreen(Rect(760, 1380, 1000, 1480))
            }
            shadowNav.addChild(simpanBtn)
            shadowRoot.addChild(navLandmark)

            val spy = object : LiveDeviceControlService() {
                override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
                override fun resolveActiveDisplayMetrics() = com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                    rotationDegrees = 0,
                    orientation = com.adamstudio.workspace.service.LiveDisplayGeometry.ORIENTATION_PORTRAIT,
                )
            }
            val dump = spy.dumpScreenElements(maxElements = 10)
            val els = dump.getJSONArray("elements")
            val foundLabels = (0 until els.length()).map { els.getJSONObject(it).optString("text") }
            assertTrue("scanScreenTree must keep Simpan inside capped maxElements=10, got: $foundLabels", foundLabels.contains("Simpan"))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `E2E 5 - WebView scroll container uses gentle LIST drag instead of VERTICAL_PAGER flick`() = runTest {
        assertFalse(
            LiveGeometryGuard.isVerticalPagerContainer(
                className = "androidx.core.widget.NestedScrollView",
                viewId = "feed_scroller",
                rect = Rect(0, 200, 1080, 2320),
                screenW = 1080,
                screenH = 2400,
                scrollAxis = LiveGeometryGuard.SCROLL_AXIS_VERTICAL,
                hasDominantChild = true,
                inWebView = true,
            ),
        )
        assertTrue(
            LiveGeometryGuard.isVerticalPagerContainer(
                className = "androidx.recyclerview.widget.RecyclerView",
                viewId = "shorts_feed",
                rect = Rect(0, 0, 1080, 2320),
                screenW = 1080,
                screenH = 2400,
                scrollAxis = LiveGeometryGuard.SCROLL_AXIS_VERTICAL,
                hasDominantChild = true,
                inWebView = false,
            ),
        )
        assertTrue(
            LiveGeometryGuard.isVerticalPagerContainer(
                className = "androidx.viewpager2.widget.ViewPager2",
                viewId = "pager",
                rect = Rect(0, 0, 1080, 2320),
                screenW = 1080,
                screenH = 2400,
                scrollAxis = LiveGeometryGuard.SCROLL_AXIS_VERTICAL,
                inWebView = true,
            ),
        )

        val listSmall = LiveGeometryGuard.computeAdaptiveScrollProfile("small", LiveGeometryGuard.ScrollContainerKind.LIST, 0)
        assertEquals(0.18f, listSmall.travelFraction, 0.001f)
        assertTrue(listSmall.timing.endHoldMs > 0L)
        assertFalse(listSmall.useSingleStroke)

        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())
        try {
            @Suppress("DEPRECATION")
            val outerScroller = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.widget.ScrollView"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                setBoundsInScreen(Rect(0, 240, 1080, 2300))
            }
            @Suppress("DEPRECATION")
            val webViewChild = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.webkit.WebView"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 240, 1080, 2300))
            }
            Shadows.shadowOf(outerScroller).addChild(webViewChild)

            var capturedCoords: FloatArray? = null
            var capturedTiming: LiveGeometryGuard.ScrollGestureTiming? = null
            var capturedSingleStroke: Boolean? = null
            val spy = object : LiveDeviceControlService() {
                override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(outerScroller to "app")
                override fun resolveActiveDisplayMetrics() = com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                    rotationDegrees = 0,
                    orientation = com.adamstudio.workspace.service.LiveDisplayGeometry.ORIENTATION_PORTRAIT,
                )
                override suspend fun dispatchHumanScrollGesture(
                    coords: FloatArray,
                    timing: LiveGeometryGuard.ScrollGestureTiming,
                    useSingleStroke: Boolean,
                    chainedTimeoutOverrideMs: Long?,
                ): Boolean {
                    capturedCoords = coords.copyOf()
                    capturedTiming = timing
                    capturedSingleStroke = useSingleStroke
                    return true
                }
            }
            val resultDeferred = runBlocking {
                mainLooperShadow.idle()
                spy.swipeDirectionAdaptive(direction = "down", amount = "small")
            }
            assertTrue(resultDeferred.optBoolean("ok", false))
            assertEquals("list", resultDeferred.optString("containerKind"))
            assertEquals("human_gesture_scroll", resultDeferred.optString("method"))
            assertNotNull(capturedTiming)
            assertNotNull(capturedCoords)
            assertEquals(false, capturedSingleStroke)
            assertTrue("LIST small scroll must keep non-zero endHoldMs", capturedTiming!!.endHoldMs > 0L)
            val travelPx = kotlin.math.abs(capturedCoords!![3] - capturedCoords!![1])
            val travelRatio = travelPx / (2300f - 240f)
            assertTrue("Expected gentle small scroll (~0.18f of container), got $travelRatio", travelRatio in 0.14f..0.24f)
        } finally {
            controller.destroy()
            service.onDestroy()
        }
    }

    @Test
    fun `E2E 6 - LiveFastCommandRouter parses small scroll modifiers and simpan gambar aliases`() {
        val now = 100_000L
        val simpanNode = makeNode(
            index = 5,
            text = "Simpan",
            rect = Rect(760, 1380, 1000, 1480),
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            clickable = true,
            inWebView = true,
            pkg = "com.android.chrome",
        )
        val snap = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.android.chrome",
            nodes = listOf(simpanNode),
            capturedAtMs = now - 100L,
        )

        val smallUp = LiveFastCommandRouter.match("gulir ke atas sedikit", snap, nowMs = now, isInterim = false)
        assertNotNull(smallUp)
        assertEquals(LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL, smallUp!!.toolName)
        assertEquals("up", JSONObject(smallUp.argsJson).getString("direction"))
        assertEquals("small", JSONObject(smallUp.argsJson).getString("amount"))

        val smallDown = LiveFastCommandRouter.match("scroll bawah dikit aja", snap, nowMs = now, isInterim = false)
        assertNotNull(smallDown)
        assertEquals("down", JSONObject(smallDown!!.argsJson).getString("direction"))
        assertEquals("small", JSONObject(smallDown.argsJson).getString("amount"))

        val slightlyDown = LiveFastCommandRouter.match("scroll down slightly", snap, nowMs = now, isInterim = false)
        assertNotNull(slightlyDown)
        assertEquals("small", JSONObject(slightlyDown!!.argsJson).getString("amount"))

        val largeDown = LiveFastCommandRouter.match("scroll ke bawah jauh", snap, nowMs = now, isInterim = false)
        assertNotNull(largeDown)
        assertEquals("large", JSONObject(largeDown!!.argsJson).getString("amount"))

        val mediumDown = LiveFastCommandRouter.match("scroll ke bawah", snap, nowMs = now, isInterim = false)
        assertNotNull(mediumDown)
        assertEquals("medium", JSONObject(mediumDown!!.argsJson).getString("amount"))

        for (phrase in listOf("simpan gambar", "klik simpan gambar", "save image", "simpan pin", "save pin", "simpan foto")) {
            val match = LiveFastCommandRouter.match(phrase, snap, nowMs = now, isInterim = false)
            assertNotNull("Expected fast-path match for '$phrase'", match)
            assertEquals(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, match!!.toolName)
            assertEquals(simpanNode, match.directStandbyNode)
        }
    }

    @Test
    fun `E2E 7 - LiveSessionCoordinator retains media intent across onTurnComplete, calibrates display, and allows retry after blocked tap`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val host = TestCoordinatorHost(
            app,
            scope,
            AppSettings(
                apiKey = "AIzaPinterestFixKey",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveAutoOverlay = false,
                livePersonaStyle = LivePersonaStyle.CASUAL_ADAM,
            ),
        )
        val wsClient = TestWsClient()
        val omniboxNode = makeNode(
            index = 0,
            text = "id.pinterest.com/search/pins",
            viewId = "url_bar",
            rect = Rect(120, 120, 960, 240),
            zone = LiveGeometryGuard.ZONE_OMNIBOX,
            pkg = "com.android.chrome",
        )
        val scoutPhotoNode = makeNode(
            index = 1,
            text = "Tiga siswi pramuka",
            rect = Rect(30, 820, 520, 1340),
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            inWebView = true,
            pkg = "com.android.chrome",
        )
        val executedTaps = mutableListOf<Pair<Int, Int>>()
        val spyService = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(omniboxNode, scoutPhotoNode)
            override fun getCurrentForegroundPackage(): String = "com.android.chrome"
            override fun peekTapTarget(x: Double?, y: Double?, px: Double?, py: Double?, coordSpace: String?): TapTargetPeek {
                val resolved = LiveGeometryGuard.resolvePointToPixel(x, y, px, py, coordSpace, 1080, 2400)
                    ?: return TapTargetPeek(
                        resolved = false,
                        px = 0,
                        py = 0,
                        hitLabel = "",
                        coordSpaceUsed = "",
                        screenH = 2400,
                    )
                val lbl = when {
                    omniboxNode.rect.contains(resolved.px, resolved.py) -> omniboxNode.bestLabel
                    scoutPhotoNode.rect.contains(resolved.px, resolved.py) -> scoutPhotoNode.bestLabel
                    else -> ""
                }
                return TapTargetPeek(
                    resolved = true,
                    px = resolved.px,
                    py = resolved.py,
                    hitLabel = lbl,
                    coordSpaceUsed = resolved.coordSpace.wireName,
                    screenH = 2400,
                )
            }

            override suspend fun tapAt(x: Double?, y: Double?, px: Double?, py: Double?, coordSpace: String?, durationMs: Long): JSONObject {
                val resolved = LiveGeometryGuard.resolvePointToPixel(x, y, px, py, coordSpace, 1080, 2400)!!
                executedTaps.add(resolved.px to resolved.py)
                return JSONObject().put("ok", true).put("px", resolved.px).put("py", resolved.py)
            }

            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true).put("package", "com.android.chrome")
                .put("screenWidthPx", 1080).put("screenHeightPx", 2400)
                .put("elements", JSONArray())
        }
        LiveDeviceControlBridge.setService(spyService)

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = TestAudioEngine(),
            webRtcClient = TestRtcTransport(),
            overlayController = TestOverlayController(app),
            actionExecutor = LiveDeviceActionExecutor(app, settleDelayFn = {}, onRequestImmediateFrame = {}),
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            // Display calibration & persona strictness
            val displayCtx = coordinator.buildDisplayCalibrationContext(1024)
            assertTrue(displayCtx.contains("maxFrameEdgePx=1024") || displayCtx.contains("maxEdge=1024px"))
            assertTrue(displayCtx.contains("0..1000"))
            val prompt = LivePromptCatalog.buildSystemInstruction(
                personaStyle = LivePersonaStyle.CASUAL_ADAM,
                displayContext = displayCtx,
            )
            assertTrue(prompt.contains("ACTIVE DISPLAY & COORDINATE CALIBRATION"))
            assertTrue(prompt.contains("tenang aja"))
            assertTrue(prompt.contains("tarik napas"))

            // Referential follow-up detection & TTL retention
            assertTrue(coordinator.isReferentialFollowUpPhrase("klik klik klik"))
            assertTrue(coordinator.isReferentialFollowUpPhrase("coba lagi"))
            assertFalse(coordinator.isReferentialFollowUpPhrase("klik simpan gambar"))
            assertEquals(
                "gambarnya ada cewek bertiga | klik klik klik",
                coordinator.resolveEffectiveUtteranceForGuard(
                    activeTranscriptText = "klik klik klik",
                    completedUtterance = "",
                    retainedUtterance = "gambarnya ada cewek bertiga",
                    retainedAtMs = 1_000L,
                    nowMs = 5_000L,
                ),
            )
            assertEquals(
                "",
                coordinator.resolveEffectiveUtteranceForGuard(
                    activeTranscriptText = "",
                    completedUtterance = "",
                    retainedUtterance = "gambarnya ada cewek bertiga",
                    retainedAtMs = 1_000L,
                    nowMs = 1_000L + LiveSessionCoordinator.RETAINED_UTTERANCE_TTL_MS + 100L,
                ),
            )

            // Full session flow: connect -> user speaks media intent -> onTurnComplete -> delayed omnibox tap BLOCKED -> valid retry SUCCEEDS
            coordinator.startLiveSession()
            awaitUntil { wsClient.lastConfig != null && wsClient.lastCallbacks != null }
            wsClient.markReady()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertTrue(wsClient.lastConfig!!.systemInstruction.contains("ACTIVE DISPLAY & COORDINATE CALIBRATION"))

            wsClient.lastCallbacks?.onInputTranscription("gambarnya ada cewek bertiga", finished = true)
            wsClient.lastCallbacks?.onTurnComplete()
            runCurrent()

            wsClient.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("bad-tap", "tap_screen", """{"px":684,"py":180,"coord_space":"pixel"}""")),
            )
            awaitUntil { wsClient.toolResponses.any { it.first == "bad-tap" } }
            val badResp = wsClient.toolResponses.first { it.first == "bad-tap" }.third
            assertFalse("Omnibox tap after onTurnComplete must be BLOCKED", badResp.optBoolean("ok", true))
            assertTrue(badResp.optBoolean("wrongTargetBlocked", false))
            assertTrue(executedTaps.isEmpty())

            // Valid retry must NOT be swallowed by stoppedAfterSingleStep latch
            wsClient.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("good-tap", "tap_screen", """{"x":255,"y":450,"coord_space":"normalized"}""")),
            )
            awaitUntil { wsClient.toolResponses.any { it.first == "good-tap" } }
            val goodResp = wsClient.toolResponses.first { it.first == "good-tap" }.third
            assertTrue("Valid retry tap must succeed, got: $goodResp", goodResp.optBoolean("ok", false))
            assertFalse(goodResp.optBoolean("stoppedAfterSingleStep", false))
            assertEquals(1, executedTaps.size)
            assertEquals(1080, executedTaps.first().second)
        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `E2E 8 - sharper stream defaults keep valid WebRTC budgets across network qualities`() {
        assertEquals(1024, LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX)
        assertEquals(75, LiveModelCatalog.DEFAULT_JPEG_QUALITY)
        val goodBudget = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(
            fps = LiveModelCatalog.DEFAULT_FPS,
            maxEdgePx = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
            quality = LiveNetworkQuality.GOOD,
        )
        val poorBudget = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(
            fps = LiveModelCatalog.DEFAULT_FPS,
            maxEdgePx = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
            quality = LiveNetworkQuality.POOR,
        )
        assertTrue(goodBudget.maxBitrateBps >= 500_000)
        assertTrue(poorBudget.maxBitrateBps < goodBudget.maxBitrateBps)
        assertEquals(1, poorBudget.maxFramerate)
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    private fun makeNode(
        index: Int,
        text: String,
        rect: Rect,
        zone: String = LiveGeometryGuard.ZONE_CONTENT,
        viewId: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        inWebView: Boolean = false,
        pkg: String = "com.android.chrome",
    ): IndexedScreenNode {
        val (nx, ny) = com.adamstudio.workspace.service.LiveDisplayGeometry.pixelToNormalizedRounded(
            rect.centerX(),
            rect.centerY(),
            1080,
            2400,
        )
        return IndexedScreenNode(
            index = index,
            text = text,
            desc = "",
            hint = "",
            viewId = viewId,
            className = if (editable) "EditText" else "Button",
            packageName = pkg,
            windowType = "app",
            rect = rect,
            xNorm = nx,
            yNorm = ny,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = clickable,
            longClickable = false,
            editable = editable,
            scrollable = false,
            enabled = true,
            px = rect.centerX(),
            py = rect.centerY(),
            zone = zone,
            inWebView = inWebView,
        )
    }

    private class TestWsClient : GeminiLiveClient(OkHttpClient()) {
        val toolResponses = mutableListOf<Triple<String, String, JSONObject>>()
        var lastCallbacks: GeminiLiveCallbacks? = null
        var lastConfig: LiveSessionConfig? = null
        private var connected = false
        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean get() = true
        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            lastConfig = config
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

    private class TestRtcTransport : LiveSessionTransport {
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

    private class TestAudioEngine : LiveDuplexAudioEngine() {
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
        override fun enqueueOutputPcm(pcmBytes: ByteArray, sampleRateHz: Int) {}
        override fun interruptPlayback() {}
        override fun stop() {}
    }

    private class TestOverlayController(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun isVisible(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class TestCoordinatorHost(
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
        override fun currentSessionKey(): String = "pinterest_fix_e2e"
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
