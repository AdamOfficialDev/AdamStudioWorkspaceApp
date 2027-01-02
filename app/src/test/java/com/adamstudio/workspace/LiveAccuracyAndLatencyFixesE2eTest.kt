package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveSetOfMarkAnnotator
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.service.LiveScreenShareService
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveAccuracyAndLatencyFixesE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveScreenShareBridge.setSharingActive(false)
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
    }

    @Suppress("DEPRECATION")
    private fun makeA11yNode(
        pkg: String = "com.example.app",
        className: String = "android.widget.Button",
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
        rect: Rect = Rect(0, 0, 1080, 2400),
        clickable: Boolean = false,
        editable: Boolean = false,
        visible: Boolean = true,
        children: List<AccessibilityNodeInfo> = emptyList(),
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            this.className = className
            this.text = text
            contentDescription = desc
            viewIdResourceName = viewId
            isClickable = clickable
            isEditable = editable
            isVisibleToUser = visible
            setBoundsInScreen(Rect(rect))
        }
        val shadow = Shadows.shadowOf(node)
        children.forEach { shadow.addChild(it) }
        return node
    }

    private fun testMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
        widthPx = 1080,
        heightPx = 2400,
        densityDpi = 420,
        rotationDegrees = 0,
        orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
    )

    @Test
    fun `stage 1 - strong exact match outside drawer beats weak partial match inside drawer and popup winType is respected`() {
        val weakDrawerItem = makeA11yNode(
            className = "android.widget.TextView",
            text = "Simpan ke arsip koleksi nanti saja",
            rect = Rect(20, 400, 620, 500),
            clickable = true,
        )
        val drawer = makeA11yNode(
            className = "androidx.drawerlayout.widget.DrawerLayout",
            viewId = "com.example.app:id/nav_drawer",
            rect = Rect(0, 200, 700, 2200),
            children = listOf(weakDrawerItem),
        )
        val exactOutside = makeA11yNode(
            className = "android.widget.Button",
            text = "Simpan",
            rect = Rect(760, 1600, 1020, 1740),
            clickable = true,
        )
        val root = makeA11yNode(
            className = "android.widget.FrameLayout",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(drawer, exactOutside),
        )

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(root to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx() = 0
        }

        val winner = svc.findBestMatchingNodeAcrossWindows("Simpan", scope = "auto")
        assertNotNull(winner)
        val winnerBounds = Rect().also { winner!!.getBoundsInScreen(it) }
        assertEquals("Exact outside button must beat weak partial drawer match", Rect(760, 1600, 1020, 1740), winnerBounds)

        // When winType == "popup", matching popup item must beat duplicate behind it.
        val bgBtn = makeA11yNode(text = "Hapus", rect = Rect(100, 1000, 400, 1120), clickable = true)
        val bgRoot = makeA11yNode(rect = Rect(0, 0, 1080, 2400), children = listOf(bgBtn))
        val popupBtn = makeA11yNode(text = "Hapus", rect = Rect(200, 900, 880, 1040), clickable = true)
        val popupRoot = makeA11yNode(rect = Rect(120, 700, 960, 1300), children = listOf(popupBtn))
        val popupSvc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(popupRoot to "popup", bgRoot to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx() = 0
        }
        val popupWinner = popupSvc.findBestMatchingNodeAcrossWindows("Hapus", scope = "auto")
        assertNotNull(popupWinner)
        assertEquals(Rect(200, 900, 880, 1040), Rect().also { popupWinner!!.getBoundsInScreen(it) })

        // Duplicate identical matches in DOM must pick the FIRST occurrence (-domOrder), not blindly the last.
        val firstDup = makeA11yNode(text = "Lanjut", rect = Rect(100, 500, 400, 620), clickable = true)
        val secondDup = makeA11yNode(text = "Lanjut", rect = Rect(100, 1500, 400, 1620), clickable = true)
        val dupRoot = makeA11yNode(rect = Rect(0, 0, 1080, 2400), children = listOf(firstDup, secondDup))
        val dupSvc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(dupRoot to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx() = 0
        }
        val dupWinner = dupSvc.findBestMatchingNodeAcrossWindows("Lanjut", scope = "auto")
        assertNotNull(dupWinner)
        assertEquals(Rect(100, 500, 400, 620), Rect().also { dupWinner!!.getBoundsInScreen(it) })
    }

    @Test
    fun `stage 1 - findLiveNodeMatching rejects wrong package and occluded background node`() {
        val targetSnap = IndexedScreenNode(
            index = 0,
            text = "Kirim",
            desc = "",
            hint = "",
            viewId = "btn_send",
            className = "android.widget.Button",
            packageName = "com.whatsapp",
            windowType = "app",
            rect = Rect(400, 1000, 680, 1120),
            xNorm = 500,
            yNorm = 442,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )

        // Different app displaying same label/bounds must NOT match.
        val otherAppBtn = makeA11yNode(
            pkg = "org.telegram.messenger",
            viewId = "org.telegram.messenger:id/btn_send",
            text = "Kirim",
            rect = Rect(400, 1000, 680, 1120),
            clickable = true,
        )
        val otherRoot = makeA11yNode(pkg = "org.telegram.messenger", rect = Rect(0, 0, 1080, 2400), children = listOf(otherAppBtn))
        val wrongPkgSvc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(otherRoot to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
        }
        assertEquals(null, wrongPkgSvc.findLiveNodeMatching(targetSnap))

        // Occluded WhatsApp button behind a popup window must NOT match.
        val waBtn = makeA11yNode(
            pkg = "com.whatsapp",
            viewId = "com.whatsapp:id/btn_send",
            text = "Kirim",
            rect = Rect(400, 1000, 680, 1120),
            clickable = true,
        )
        val waRoot = makeA11yNode(pkg = "com.whatsapp", rect = Rect(0, 0, 1080, 2400), children = listOf(waBtn))
        val popupRoot = makeA11yNode(pkg = "com.whatsapp", rect = Rect(120, 700, 960, 1400))
        val occludedSvc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(popupRoot to "popup", waRoot to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
        }
        assertEquals(null, occludedSvc.findLiveNodeMatching(targetSnap))
    }

    @Test
    fun `stage 1 - ancestor climb keeps matched child rect for WebView physical tap and shifts around partial occluder`() = runBlocking {
        // Large parent card hosting child label on the left + another clickable icon on the right.
        val childLabel = makeA11yNode(
            pkg = "com.android.chrome",
            className = "android.widget.TextView",
            text = "Status Baru",
            rect = Rect(60, 1000, 300, 1080),
            clickable = false,
        )
        val otherChildIcon = makeA11yNode(
            pkg = "com.android.chrome",
            className = "android.widget.ImageButton",
            desc = "Opsi",
            rect = Rect(900, 980, 1020, 1100),
            clickable = true,
        )
        val bigCardParent = makeA11yNode(
            pkg = "com.android.chrome",
            className = "android.widget.LinearLayout",
            rect = Rect(0, 900, 1080, 1200),
            clickable = true,
            children = listOf(childLabel, otherChildIcon),
        )
        val webView = makeA11yNode(
            pkg = "com.android.chrome",
            className = "android.webkit.WebView",
            rect = Rect(0, 200, 1080, 2300),
            children = listOf(bigCardParent),
        )
        // Partial modal overlay covering left half of "Status Baru" (60..170).
        val partialOverlay = makeA11yNode(
            pkg = "com.android.chrome",
            className = "com.google.android.material.bottomsheet.BottomSheetFrameLayout",
            viewId = "com.android.chrome:id/bottom_sheet_overlay",
            rect = Rect(0, 900, 170, 1500),
        )
        val root = makeA11yNode(
            pkg = "com.android.chrome",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(webView, partialOverlay),
        )

        var gestureDispatched = false
        val sigCalls = AtomicInteger(0)
        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(root to "app")

            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx() = 0
            override fun captureQuickScreenSignature(): String = "sig_${sigCalls.incrementAndGet()}"
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
                gestureDispatched = true
                return true
            }
        }
        val childSnap = IndexedScreenNode(
            index = 0,
            text = "Status Baru",
            desc = "",
            hint = "",
            viewId = "",
            className = "android.widget.TextView",
            packageName = "com.android.chrome",
            windowType = "app",
            rect = Rect(60, 1000, 300, 1080),
            xNorm = 167,
            yNorm = 433,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = false,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
            inWebView = true,
        )
        svc.seedIndexedNodesForTest(listOf(childSnap))

        val res = svc.tapNodeByIndex(0)
        assertTrue(res.getBoolean("ok"))
        assertTrue("Expected physical gesture to be dispatched", gestureDispatched)
        assertEquals("webview_gesture_tap_exact", res.getString("method"))
        val dispatchedX = res.getInt("px")
        val dispatchedY = res.getInt("py")
        // Must stay inside the matched child rect's VISIBLE right half (170..300), NOT parent center (540) or occluded left half (60..170)!
        assertTrue("Expected tap X in visible child area (171..300), got $dispatchedX", dispatchedX in 171..300)
        assertTrue("Expected tap Y in child bounds (1000..1080), got $dispatchedY", dispatchedY in 1000..1080)
        // Must call captureQuickScreenSignature only TWICE (before + after), reusing beforeSig inside dispatchTapWithSingleRetry!
        assertEquals("WebView tap must not triple-scan screen signature", 2, sigCalls.get())
    }

    @Test
    fun `stage 1 - SoM rounds normalized center coords and tapAtWithOptions warns on ambiguous frame_pixel range`() = runBlocking {
        // 1px..1079px rounding check: 300 / 1080 * 1000 = 277.77 -> MUST round to 278 (not truncate to 277)
        val node = IndexedScreenNode(
            index = 0,
            text = "Item",
            desc = "",
            hint = "",
            viewId = "",
            className = "android.widget.Button",
            packageName = "com.example.app",
            windowType = "app",
            rect = Rect(200, 1100, 400, 1200), // center = (300, 1150) -> y = 1150/2400*1000 = 479.16 -> 479
            xNorm = 278,
            yNorm = 479,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        val plan = LiveSetOfMarkAnnotator.buildPlan(
            goal = "klik item itu",
            nodes = listOf(node),
            screenW = 1080,
            screenH = 2400,
            forceActive = true,
            hasVisualImage = true,
        )
        assertTrue(plan.active)
        assertEquals(278, plan.marks.first().centerXNorm)
        assertEquals(479, plan.marks.first().centerYNorm)

        // Ambiguous x/y without coord_space when frame height is near 1024px must emit coordSpaceWarning.
        assertTrue(LiveGeometryGuard.isAmbiguousFramePixelRange(400.0, 600.0, 460, 1024, 1080, 2400))
        assertFalse(LiveGeometryGuard.isAmbiguousFramePixelRange(400.0, 600.0, 1080, 2400, 1080, 2400))
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun activeFrameDimensions(): Pair<Int, Int> = 460 to 1024
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean = true
        }
        val warnRes = svc.tapAtWithOptions(x = 400.0, y = 600.0, coordSpace = null, snapToNode = false)
        assertTrue(warnRes.getBoolean("ok"))
        assertTrue(warnRes.optString("coordSpaceWarning").contains("ambigu"))
    }

    @Test
    fun `stage 2 - orchestrator tap_screen snaps only once and settle loop uses lightweight signature before full dump`() = runBlocking {
        val candidateCollects = AtomicInteger(0)
        val lightSigCalls = AtomicInteger(0)
        val dumpCalls = AtomicInteger(0)
        val btn = makeA11yNode(
            pkg = "com.example.app",
            text = "Kirim",
            rect = Rect(400, 1000, 680, 1120),
            clickable = true,
        )
        val root = makeA11yNode(pkg = "com.example.app", rect = Rect(0, 0, 1080, 2400), children = listOf(btn))

        // Deliberately do NOT override tapAt so orchestrator executes the real single-snap reuse path.
        val realFlowSvc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun getCurrentForegroundPackage(): String = "com.example.app"
            override fun collectClickableCandidates(screenW: Int, screenH: Int): List<LiveGeometryGuard.ClickableCandidate> {
                candidateCollects.incrementAndGet()
                return super.collectClickableCandidates(screenW, screenH)
            }
            override fun captureLightUiSignature(): String {
                lightSigCalls.incrementAndGet()
                return "unchanged_sig"
            }
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                dumpCalls.incrementAndGet()
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.example.app")
                    .put("elementCount", 1)
                    .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "Kirim")))
            }
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean = true
        }

        realFlowSvc.seedIndexedNodesForTest(
            listOf(
                IndexedScreenNode(
                    index = 0,
                    text = "Kirim",
                    desc = "",
                    hint = "",
                    viewId = "",
                    className = "android.widget.Button",
                    packageName = "com.example.app",
                    windowType = "app",
                    rect = Rect(400, 1000, 680, 1120),
                    xNorm = 500,
                    yNorm = 442,
                    observedScreenW = 1080,
                    observedScreenH = 2400,
                    clickable = true,
                    longClickable = false,
                    editable = false,
                    scrollable = false,
                    enabled = true,
                ),
            ),
        )

        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { realFlowSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "klik kirim" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val outcome = orch.executeStep("tap_screen", """{"px":540,"py":1060,"coord_space":"pixel"}""")
        assertTrue(outcome.result.responseJson.optBoolean("ok"))
        assertEquals("collectClickableCandidates must run only ONCE during tap_screen (no double-snap)", 1, candidateCollects.get())
        assertTrue("Settle loop must poll lightweight signature on unchanged ticks", lightSigCalls.get() >= 2)
        // Only the single final post-settle dump runs (NOT repeated every 30ms!).
        assertEquals("Expected exactly 1 full dump after unchanged settle ticks", 1, dumpCalls.get())
    }

    @Test
    fun `stage 2 - ScreenShareService caches encoded JPEG per WebRTC frame and SubAgent skips JPEG poll and duplicate open_app poll`() = runBlocking {
        // 1. Verify JPEG cache reuse in LiveScreenShareService for identical WebRTC ARGB frame.
        val shareSvc = LiveScreenShareService()
        val pixels = IntArray(64 * 64) { 0xFF336699.toInt() }
        val argbFrame = LiveScreenFrameEncoder.ArgbFrame(pixels, 64, 64)
        val field = LiveScreenShareService::class.java.getDeclaredField("lastArgbFrame").apply { isAccessible = true }
        field.set(shareSvc, argbFrame)
        val snapMethod = LiveScreenShareService::class.java.getDeclaredMethod("snapshotLatestFrameJpeg").apply { isAccessible = true }
        val firstBytes = snapMethod.invoke(shareSvc) as ByteArray?
        val secondBytes = snapMethod.invoke(shareSvc) as ByteArray?
        assertNotNull(firstBytes)
        assertTrue(firstBytes!!.isNotEmpty())
        assertSame("Repeated snapshotLatestFrameJpeg on unchanged WebRTC frame must reuse cached ByteArray", firstBytes, secondBytes)

        // 2. Verify SubAgent skips redundant 1.8s open_app poll when verified=true AND uses frameChangeToken without calling latestFrameJpegProvider during settle poll.
        val delays = mutableListOf<Long>()
        val jpegCalls = AtomicInteger(0)
        var token = 100L
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.whatsapp"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.whatsapp")
                .put("elementCount", 1)
                .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "Status")))
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "WhatsApp")
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean = true
        }
        var plannerStep = 0
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                foregroundPackageProvider = { "com.whatsapp" },
                settleDelayFn = { ms ->
                    delays.add(ms)
                    token = 101L // simulates WebRTC frame change on first poll slice
                },
                requestImmediateFrame = {},
                latestFrameJpegProvider = {
                    jpegCalls.incrementAndGet()
                    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)
                },
                frameChangeTokenProvider = { token },
                uiPlannerWithImage = { _, _ ->
                    plannerStep += 1
                    if (plannerStep == 1) {
                        Result.success("""{"done":false,"verification":"tap status","summary":"tap","tool":"tap_screen","args":{"x":500,"y":500,"coord_space":"normalized"}}""")
                    } else {
                        Result.success("""{"done":true,"verification":"done","summary":"selesai"}""")
                    }
                },
            ),
            openAppHandler = {
                LiveActionExecutionResult(
                    "Membuka WhatsApp",
                    JSONObject().put("ok", true).put("verified", true).put("packageName", "com.whatsapp"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val res = orch.executeStep("delegate_ui_mission", """{"goal":"Buka status","start_app":"WhatsApp","max_steps":4}""")
        assertTrue(res.result.responseJson.optBoolean("ok"))
        assertFalse("Verified open_app must NOT sleep 120ms launch poll chunks", delays.any { it == 120L })
        // Only 2 planner steps may fetch a JPEG (step 1 + step 2); settle poll must NOT call latestFrameJpegProvider!
        assertEquals("Settle polling must use lightweight frameChangeToken instead of re-encoding JPEG", 2, jpegCalls.get())
    }

    @Test
    fun `stage 2 - screenshot executor runs off main thread and shuts down cleanly on destroy`() {
        val svc = object : LiveDeviceControlService() {}
        val exec = svc.getScreenshotExecutor()
        var workerIsMain = true
        exec.submit {
            workerIsMain = (Thread.currentThread() === Looper.getMainLooper().thread)
        }.get()
        assertFalse("Screenshot worker must run off the main UI thread", workerIsMain)
        svc.onDestroy()
        assertTrue("Screenshot executor must shut down on onDestroy()", exec.isShutdown)
    }
}
