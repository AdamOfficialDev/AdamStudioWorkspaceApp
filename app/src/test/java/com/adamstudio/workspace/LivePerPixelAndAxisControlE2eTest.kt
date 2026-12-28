package com.adamstudio.workspace

import android.app.Application
import android.graphics.Path
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveScreenShareBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LivePerPixelAndAxisControlE2eTest {

    @Test
    fun `per-pixel resolver calibrates Portrait, Landscape, frame_pixel scaling, and raw pixels above 1000 cleanly`() {
        // 1. Portrait 1080x2400 exact 1:1 pixels + auto-promotion when y > 1000
        val portraitExact = LiveGeometryGuard.resolvePointToPixel(
            px = 543.0,
            py = 1877.0,
            coordSpaceRaw = "pixel",
            screenW = 1080,
            screenH = 2400,
        )!!
        assertEquals(543, portraitExact.px)
        assertEquals(1877, portraitExact.py)
        assertEquals(LiveGeometryGuard.CoordSpace.PIXEL, portraitExact.coordSpace)

        val portraitAutoRaw = LiveGeometryGuard.resolvePointToPixel(
            x = 543.0,
            y = 1877.0,
            coordSpaceRaw = null,
            screenW = 1080,
            screenH = 2400,
        )!!
        assertEquals(543, portraitAutoRaw.px)
        assertEquals(1877, portraitAutoRaw.py)
        assertEquals(LiveGeometryGuard.CoordSpace.PIXEL, portraitAutoRaw.coordSpace)

        // 2. Landscape 2400x1080 exact 1:1 pixels + frame_pixel scaling from 768x346 frame
        val landscapeExact = LiveGeometryGuard.resolvePointToPixel(
            px = 2137.0,
            py = 541.0,
            coordSpaceRaw = "pixel",
            screenW = 2400,
            screenH = 1080,
        )!!
        assertEquals(2137, landscapeExact.px)
        assertEquals(541, landscapeExact.py)

        val landscapeAutoRaw = LiveGeometryGuard.resolvePointToPixel(
            x = 2137.0,
            y = 541.0,
            screenW = 2400,
            screenH = 1080,
        )!!
        assertEquals(2137, landscapeAutoRaw.px)
        assertEquals(541, landscapeAutoRaw.py)

        val frameScaled = LiveGeometryGuard.resolvePointToPixel(
            x = 640.0,
            y = 173.0,
            coordSpaceRaw = "frame_pixel",
            screenW = 2400,
            screenH = 1080,
            frameW = 768,
            frameH = 346,
        )!!
        assertTrue("Expected x near 2000px, got ${frameScaled.px}", abs(frameScaled.px - 2000) <= 2)
        assertTrue("Expected y near 540px, got ${frameScaled.py}", abs(frameScaled.py - 540) <= 2)
        assertEquals(LiveGeometryGuard.CoordSpace.FRAME_PIXEL, frameScaled.coordSpace)

        // 3. Normalized [0..1000] remains untouched
        val normScaled = LiveGeometryGuard.resolvePointToPixel(
            x = 500.0,
            y = 500.0,
            coordSpaceRaw = "normalized",
            screenW = 2400,
            screenH = 1080,
        )!!
        assertEquals(1200, normScaled.px)
        assertEquals(540, normScaled.py)
        assertEquals(LiveGeometryGuard.CoordSpace.NORMALIZED, normScaled.coordSpace)

        // 4. Compact horizontal carousel strip (height 140px on 2400px screen) stays strictly centered inside strip Y bounds
        val stripRect = Rect(0, 200, 1080, 340)
        val stripSwipe = LiveGeometryGuard.computeSwipeCoordsInBounds("left", "medium", stripRect, 1080, 2400)!!
        assertTrue("Swipe start Y (${stripSwipe[1]}) must stay inside strip [200..340]", stripSwipe[1] in 200f..340f)
        assertTrue("Swipe end Y (${stripSwipe[3]}) must stay inside strip [200..340]", stripSwipe[3] in 200f..340f)
        assertTrue("Expected left drag (startX > endX)", stripSwipe[0] > stripSwipe[2])
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-xxhdpi")
    fun `real LiveDeviceControlService in Landscape 2400x1080 emits per-pixel bounds, orientation, and dispatches 1px gestures`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = Shadows.shadowOf(service)
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())

        try {
            LiveDeviceControlBridge.setService(service)
            LiveScreenShareBridge.setSharingActive(true, "768×346")
            LiveScreenShareBridge.updateCaptureGeometry(
                displayWidthPx = 2400,
                displayHeightPx = 1080,
                frameWidthPx = 768,
                frameHeightPx = 346,
                rotationDegrees = 90,
                orientation = LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
            )

            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.landscapeapp"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 2400, 1080))
            }
            val rightPanelBtn = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.landscapeapp"
                className = "android.widget.Button"
                text = "Simpan"
                isClickable = true
                isVisibleToUser = true
                setBoundsInScreen(Rect(2040, 820, 2320, 940))
            }
            Shadows.shadowOf(root).addChild(rightPanelBtn)
            shadowSvc.setRootInActiveWindow(root)

            val executor = LiveDeviceActionExecutor(
                context = app,
                settleDelayFn = {},
                onRequestImmediateFrame = {},
            )

            val obs = executor.execute("observe_screen", "{}").responseJson
            assertTrue(obs.getBoolean("ok"))
            assertEquals(2400, obs.getInt("screenWidthPx"))
            assertEquals(1080, obs.getInt("screenHeightPx"))
            assertEquals("landscape", obs.getString("orientation"))
            assertEquals(768, obs.getInt("frameWidthPx"))
            assertEquals(346, obs.getInt("frameHeightPx"))

            val elements = obs.getJSONArray("elements")
            val saveEl = (0 until elements.length())
                .map { elements.getJSONObject(it) }
                .firstOrNull { it.optString("text") == "Simpan" }
            assertNotNull(saveEl)
            assertEquals(2180, saveEl!!.getInt("px"))
            assertEquals(880, saveEl.getInt("py"))
            val pBounds = saveEl.getJSONArray("pixelBounds")
            assertEquals(2040, pBounds.getInt(0))
            assertEquals(820, pBounds.getInt(1))
            assertEquals(2320, pBounds.getInt(2))
            assertEquals(940, pBounds.getInt(3))

            suspend fun runGesture(block: suspend () -> LiveActionExecutionResult): LiveActionExecutionResult {
                val initial = shadowSvc.gesturesDispatched.size
                val deferred = CompletableDeferred<LiveActionExecutionResult>()
                val job = CoroutineScope(dispatcher).launch {
                    deferred.complete(block())
                }
                dispatcher.scheduler.runCurrent()
                mainLooperShadow.idle()
                dispatcher.scheduler.runCurrent()
                if (shadowSvc.gesturesDispatched.size > initial) {
                    val last = shadowSvc.gesturesDispatched.last()
                    last.callback().onCompleted(last.description())
                    mainLooperShadow.idle()
                    dispatcher.scheduler.runCurrent()
                }
                job.join()
                return deferred.await()
            }

            // Per-pixel tap at (2181, 883) in 2400x1080 landscape
            val tapRes = runGesture {
                executor.execute("tap_screen", """{"px":2181,"py":883,"coord_space":"pixel"}""")
            }.responseJson
            assertTrue(tapRes.getBoolean("ok"))
            assertEquals(2181, tapRes.getInt("px"))
            assertEquals(883, tapRes.getInt("py"))
            assertEquals("landscape", tapRes.getString("orientation"))
            assertEquals("pixel", tapRes.getString("coordSpaceUsed"))
            assertEquals("landscape", tapRes.getJSONObject("screenAfter").getString("orientation"))
            assertEquals(2400, tapRes.getJSONObject("screenAfter").getInt("screenWidthPx"))

            // Frame-pixel double_tap from 768x346 frame at (384, 173) -> (1200, 540)
            val dblRes = runGesture {
                executor.execute("double_tap", """{"x":384,"y":173,"coord_space":"frame_pixel"}""")
            }.responseJson
            assertTrue(dblRes.getBoolean("ok"))
            assertEquals(1200, dblRes.getInt("px"))
            assertEquals(540, dblRes.getInt("py"))
            assertEquals("frame_pixel", dblRes.getString("coordSpaceUsed"))

            // Per-pixel drag_swipe across landscape width
            val dragRes = runGesture {
                executor.execute(
                    "drag_swipe",
                    """{"start_px":1900,"start_py":720,"end_px":1900,"end_py":420,"coord_space":"pixel","duration_ms":300}""",
                )
            }.responseJson
            assertTrue(dragRes.getBoolean("ok"))
            assertEquals(1900, dragRes.getJSONArray("fromPx").getInt(0))
            assertEquals(720, dragRes.getJSONArray("fromPx").getInt(1))
            assertEquals(1900, dragRes.getJSONArray("toPx").getInt(0))
            assertEquals(420, dragRes.getJSONArray("toPx").getInt(1))

            // Asymmetric raw-pixel drag where start_x <= 1000 and end_x > 1000 without coord_space
            val asymDragRes = runGesture {
                executor.execute(
                    "drag_swipe",
                    """{"start_x":500,"start_y":900,"end_x":1500,"end_y":900,"duration_ms":280}""",
                )
            }.responseJson
            assertTrue(asymDragRes.getBoolean("ok"))
            assertEquals("pixel", asymDragRes.getString("coordSpaceUsed"))
            assertEquals(500, asymDragRes.getJSONArray("fromPx").getInt(0))
            assertEquals(900, asymDragRes.getJSONArray("fromPx").getInt(1))
            assertEquals(1500, asymDragRes.getJSONArray("toPx").getInt(0))
            assertEquals(900, asymDragRes.getJSONArray("toPx").getInt(1))
        } finally {
            LiveScreenShareBridge.setSharingActive(false)
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `Android scrollAxis distinguishes horizontal vs vertical containers and routes swipe_scroll accurately`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = Shadows.shadowOf(service)
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())

        try {
            LiveDeviceControlBridge.setService(service)

            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.shop"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            val horizontalCarousel = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.shop"
                className = "androidx.viewpager2.widget.ViewPager2"
                viewIdResourceName = "com.example.shop:id/promo_pager"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
                setBoundsInScreen(Rect(0, 160, 1080, 560))
            }
            val verticalList = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.shop"
                className = "androidx.recyclerview.widget.RecyclerView"
                viewIdResourceName = "com.example.shop:id/feed_list"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                setBoundsInScreen(Rect(0, 620, 1080, 2240))
            }
            Shadows.shadowOf(root).addChild(horizontalCarousel)
            Shadows.shadowOf(root).addChild(verticalList)
            shadowSvc.setRootInActiveWindow(root)

            val dump = service.dumpScreenElements(60)
            assertTrue(dump.getBoolean("ok"))
            assertEquals("portrait", dump.getString("orientation"))
            assertEquals(1080, dump.getInt("screenWidthPx"))
            assertEquals(2400, dump.getInt("screenHeightPx"))

            val containers = dump.getJSONArray("scrollContainers")
            assertEquals(2, containers.length())
            val axesByViewId = (0 until containers.length()).associate { i ->
                val obj = containers.getJSONObject(i)
                obj.optString("viewId") to obj.optString("axis")
            }
            assertEquals("horizontal", axesByViewId["promo_pager"])
            assertEquals("vertical", axesByViewId["feed_list"])

            val compact = LiveHarnessOrchestrator.compactSnapshot(dump)
            assertTrue(compact.has("scrollContainers"))
            assertEquals("portrait", compact.getString("orientation"))

            suspend fun runSwipe(dir: String): Pair<JSONObject, List<Float>> {
                val initial = shadowSvc.gesturesDispatched.size
                val deferred = CompletableDeferred<JSONObject>()
                val job = CoroutineScope(dispatcher).launch {
                    deferred.complete(service.swipeDirection(dir, "small"))
                }
                dispatcher.scheduler.runCurrent()
                mainLooperShadow.idle()
                dispatcher.scheduler.runCurrent()
                // Complete chained move + end-hold strokes
                var guard = 0
                while (shadowSvc.gesturesDispatched.size > initial && !job.isCompleted && guard < 4) {
                    val last = shadowSvc.gesturesDispatched.last()
                    last.callback().onCompleted(last.description())
                    mainLooperShadow.idle()
                    dispatcher.scheduler.runCurrent()
                    guard += 1
                }
                job.join()
                val res = deferred.await()
                val moveStroke = shadowSvc.gesturesDispatched[initial].description().getStroke(0)
                val endYProbe = measureStrokeYCenter(moveStroke.path)
                return res to endYProbe
            }

            // Horizontal swipe right picks horizontal promo_pager in top Y band [160..560]
            val (rightRes, rightYRange) = runSwipe("right")
            assertTrue(rightRes.getBoolean("ok"))
            assertTrue(rightRes.getBoolean("containerScoped"))
            assertEquals("horizontal", rightRes.getString("detectedContainerAxis"))
            assertTrue("Horizontal swipe must stay inside top pager Y [160..560], got $rightYRange", rightYRange.all { it in 160f..560f })

            // Vertical swipe down picks vertical feed_list in lower Y band [620..2240]
            val (downRes, downYRange) = runSwipe("down")
            assertTrue(downRes.getBoolean("ok"))
            assertTrue(downRes.getBoolean("containerScoped"))
            assertEquals("vertical", downRes.getString("detectedContainerAxis"))
            assertTrue("Vertical swipe must stay inside feed list Y [620..2240], got $downYRange", downYRange.all { it in 620f..2240f })

            // When ONLY horizontal container is present and user asks swipe "down", emit clear axisWarning
            val horizOnlyRoot = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.shop"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            val horizOnly = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.shop"
                className = "android.widget.HorizontalScrollView"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
                setBoundsInScreen(Rect(0, 400, 1080, 1400))
            }
            Shadows.shadowOf(horizOnlyRoot).addChild(horizOnly)
            shadowSvc.setRootInActiveWindow(horizOnlyRoot)

            val (mismatchRes, _) = runSwipe("down")
            assertTrue(mismatchRes.getBoolean("ok"))
            assertEquals("horizontal", mismatchRes.getString("detectedContainerAxis"))
            assertTrue(mismatchRes.optString("axisWarning").contains("horizontal"))
        } finally {
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
        }
    }

    @Test
    fun `alarm 10_00 AM scrollUntilFound and UI Navigator stop immediately when target 10_00 is reached with zero overshoot`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1. scrollUntilFound must stop IMMEDIATELY at 10:00 (step 3) and NEVER reach 11:00
        val alarmSvc = object : LiveDeviceControlService() {
            var currentHour = 7
            var scrollsAfterTarget = 0
            private var nodes: List<IndexedScreenNode> = emptyList()

            override fun getCurrentForegroundPackage(): String = "com.google.android.deskclock"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val label = String.format("%02d:00", currentHour)
                val node = IndexedScreenNode(
                    index = 0,
                    text = label,
                    desc = label,
                    hint = "",
                    viewId = "hour_slot",
                    className = "android.widget.TextView",
                    packageName = "com.google.android.deskclock",
                    windowType = "app",
                    rect = Rect(260, 1120, 460, 1280),
                    xNorm = 333,
                    yNorm = 500,
                    observedScreenW = 1080,
                    observedScreenH = 2400,
                    clickable = true,
                    longClickable = false,
                    editable = false,
                    scrollable = false,
                    enabled = true,
                    px = 360,
                    py = 1200,
                )
                nodes = listOf(node)
                val arr = JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put("text", label)
                        .put("x", 333)
                        .put("y", 500)
                        .put("px", 360)
                        .put("py", 1200)
                        .put("pixelBounds", JSONArray().put(260).put(1120).put(460).put(1280))
                        .put("clickable", true),
                )
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.google.android.deskclock")
                    .put("orientation", "portrait")
                    .put("screenWidthPx", 1080)
                    .put("screenHeightPx", 2400)
                    .put("elementCount", 1)
                    .put("elements", arr)
            }

            override suspend fun swipeDirection(direction: String, amount: String): JSONObject {
                if (currentHour == 10) scrollsAfterTarget += 1
                if (direction == "down") currentHour += 1 else currentHour -= 1
                return JSONObject().put("ok", true).put("direction", direction).put("amount", amount)
            }

            override suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject {
                return JSONObject().put("ok", true).put("method", "test_tap")
            }
        }

        val scrollRes = alarmSvc.scrollUntilFound(
            query = "10:00",
            direction = "down",
            amount = "small",
            maxScrolls = 12,
            tapIfFound = true,
        )
        assertTrue(scrollRes.getBoolean("ok"))
        assertTrue(scrollRes.getBoolean("found"))
        assertTrue(scrollRes.getBoolean("stoppedAtTarget"))
        assertEquals(10, alarmSvc.currentHour)
        assertEquals(0, alarmSvc.scrollsAfterTarget)
        assertEquals(3, scrollRes.getInt("scrollsPerformed"))
        assertEquals("10:00", scrollRes.getString("matchedText"))
        assertEquals(360, scrollRes.getInt("foundPixelX"))
        assertEquals(1200, scrollRes.getInt("foundPixelY"))

        // 2. delegate_ui_mission Alarm Wheel E2E in Landscape (2400x1080):
        //    Verifies prompt receives DISPLAY 2400x1080px landscape + frame 768x346 + SCROLL_CONTAINERS + STOP-AT-TARGET RULE,
        //    drags hour column 08 -> 09 -> 10 via px/py, STOPS immediately on 10, taps Save, and confirms done=true!
        var wheelHour = 8
        var savedAlarm = false
        var savedHourAtTap = -1
        val capturedPrompts = mutableListOf<String>()

        val missionSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.alarm.app"

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val arr = JSONArray()
                    .put(
                        JSONObject()
                            .put("index", 0)
                            .put("text", String.format("%02d", wheelHour))
                            .put("px", 820)
                            .put("py", 540)
                            .put("pixelBounds", JSONArray().put(720).put(320).put(920).put(760))
                            .put("scrollable", true)
                            .put("scrollAxis", "vertical"),
                    )
                    .put(
                        JSONObject()
                            .put("index", 1)
                            .put("text", "00")
                            .put("px", 1080)
                            .put("py", 540)
                            .put("pixelBounds", JSONArray().put(980).put(320).put(1180).put(760))
                            .put("scrollable", true)
                            .put("scrollAxis", "vertical"),
                    )
                    .put(
                        JSONObject()
                            .put("index", 2)
                            .put("text", "AM")
                            .put("px", 1320)
                            .put("py", 540)
                            .put("clickable", true),
                    )
                    .put(
                        JSONObject()
                            .put("index", 3)
                            .put("text", "Save")
                            .put("px", 1820)
                            .put("py", 920)
                            .put("clickable", true),
                    )
                val scrollContainers = JSONArray()
                    .put(
                        JSONObject()
                            .put("index", 0)
                            .put("axis", "vertical")
                            .put("pixelBounds", JSONArray().put(720).put(320).put(920).put(760)),
                    )
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.alarm.app")
                    .put("keyboardOpen", false)
                    .put("coordinateSpace", "real_display_0_1000")
                    .put("pixelCoordinatesSupported", true)
                    .put("screenWidthPx", 2400)
                    .put("screenHeightPx", 1080)
                    .put("orientation", "landscape")
                    .put("rotationDegrees", 90)
                    .put("frameWidthPx", 768)
                    .put("frameHeightPx", 346)
                    .put("scrollContainers", scrollContainers)
                    .put("elementCount", arr.length())
                    .put("elements", arr)
            }

            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Alarm ${String.format("%02d", wheelHour)}:00 AM | saved=$savedAlarm")

            override suspend fun dragGestureCalibrated(
                startX: Double?,
                startY: Double?,
                endX: Double?,
                endY: Double?,
                startPx: Double?,
                startPy: Double?,
                endPx: Double?,
                endPy: Double?,
                coordSpace: String?,
                durationMs: Long,
            ): JSONObject {
                if (startPx != null && startPx in 720.0..920.0 && startPy != null && endPy != null && startPy > endPy) {
                    wheelHour += 1
                }
                return JSONObject()
                    .put("ok", true)
                    .put("fromPx", JSONArray().put(startPx ?: 0.0).put(startPy ?: 0.0))
                    .put("toPx", JSONArray().put(endPx ?: 0.0).put(endPy ?: 0.0))
            }

            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                if (index == 3) {
                    savedHourAtTap = wheelHour
                    savedAlarm = true
                }
                return JSONObject().put("ok", true)
            }
        }

        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { missionSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), wheelHour.toByte()) },
                uiPlannerWithImage = { prompt, _ ->
                    capturedPrompts.add(prompt)
                    when {
                        wheelHour < 10 -> Result.success(
                            """{"done":false,"verification":"Hour currently ${String.format("%02d", wheelHour)}","summary":"Drag hour wheel up toward 10","tool":"drag_swipe","args":{"start_px":820,"start_py":640,"end_px":820,"end_py":440,"coord_space":"pixel","duration_ms":300}}""",
                        )
                        !savedAlarm -> Result.success(
                            """{"done":false,"verification":"Hour reached 10:00 AM — stop scrolling immediately and tap Save","summary":"Save 10:00 AM alarm","tool":"tap_node","args":{"index":3}}""",
                        )
                        else -> Result.success(
                            """{"done":true,"verification":"Alarm 10:00 AM saved and confirmed","summary":"Alarm jam 10:00 pagi berhasil disetel"}""",
                        )
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val outcome = orch.executeStep(
            "delegate_ui_mission",
            """{"goal":"Set alarm jam 10:00 pagi","max_steps":8}""",
        ).result.responseJson

        assertTrue(outcome.getBoolean("ok"))
        assertTrue(outcome.getBoolean("completed"))
        assertTrue(savedAlarm)
        assertEquals(10, wheelHour)
        assertEquals(10, savedHourAtTap)
        assertTrue(capturedPrompts.first().contains("DISPLAY: 2400x1080px | ORIENTATION: landscape (90deg) | IMAGE_FRAME: 768x346px"))
        assertTrue(capturedPrompts.first().contains("SCROLL_CONTAINERS:"))
        assertTrue(capturedPrompts.first().contains("STOP-AT-TARGET RULE"))
        assertTrue(capturedPrompts.first().contains("SCROLL AXIS INTELLIGENCE (HORIZONTAL vs VERTICAL)"))
    }

    private fun measureStrokeYCenter(path: Path): List<Float> {
        val points = Shadows.shadowOf(path).points
        assertTrue("Expected at least 2 points in gesture path, got ${points.size}", points.size >= 2)
        return points.map { it.y }
    }
}
