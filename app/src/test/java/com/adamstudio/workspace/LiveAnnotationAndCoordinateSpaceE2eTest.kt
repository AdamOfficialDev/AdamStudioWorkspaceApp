package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveScreenShareBridge
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w1080dp-h2400dp-mdpi")
class LiveAnnotationAndCoordinateSpaceE2eTest {

    @Before
    fun setUp() {
        LiveDeviceControlBridge.clearCoordinateDebugLog()
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveDeviceControlBridge.updateCursorOverlayOrigin(0, 0)
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)
    }

    private fun portraitMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
        widthPx = 1080,
        heightPx = 2400,
        densityDpi = 420,
        rotationDegrees = 0,
        orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
    )

    private fun landscapeMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
        widthPx = 2400,
        heightPx = 1080,
        densityDpi = 420,
        rotationDegrees = 90,
        orientation = LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
    )

    private fun homeNode(
        index: Int,
        label: String,
        rect: Rect,
        screenW: Int = 1080,
        screenH: Int = 2400,
    ): IndexedScreenNode {
        val (nx, ny) = LiveDisplayGeometry.pixelToNormalizedRounded(rect.centerX(), rect.centerY(), screenW, screenH)
        return IndexedScreenNode(
            index = index,
            text = label,
            desc = label,
            hint = "",
            viewId = "icon_${label.lowercase()}",
            className = "android.widget.TextView",
            packageName = "com.miui.home",
            windowType = "app",
            rect = rect,
            xNorm = nx,
            yNorm = ny,
            observedScreenW = screenW,
            observedScreenH = screenH,
            clickable = true,
            longClickable = true,
            editable = false,
            scrollable = false,
            enabled = true,
        )
    }

    private fun makeFakeService(
        metricsProvider: () -> LiveDisplayGeometry.RealDisplayMetrics = ::portraitMetrics,
        frameDimsProvider: () -> Pair<Int, Int> = { 540 to 1200 },
        gestureResult: Boolean = true,
    ): LiveDeviceControlService {
        LiveDeviceControlBridge.fallbackAppContext = ApplicationProvider.getApplicationContext<Application>()
        return object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = metricsProvider()
            override fun activeFrameDimensions(): Pair<Int, Int> = frameDimsProvider()
            override fun getCurrentForegroundPackage(): String = "com.miui.home"
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean = gestureResult
        }
    }

    private fun makeOrchestrator(svc: LiveDeviceControlService): LiveHarnessOrchestrator {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { "com.miui.home" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
    }

    @Test
    fun `video repro - resolvePointToPixel honors coord_space normalized even when passed via px py`() {
        // Real icon centers (normalized 0..1000) observed in screen recording:
        // Roblox (220, 239), Krom/Chrome (357, 504), OpenBot (641, 504) on 1080x2400.
        val roblox = LiveGeometryGuard.resolvePointToPixel(
            px = 220.0,
            py = 239.0,
            coordSpaceRaw = "normalized",
            screenW = 1080,
            screenH = 2400,
        )
        assertNotNull(roblox)
        assertEquals(LiveGeometryGuard.CoordSpace.NORMALIZED, roblox!!.coordSpace)
        assertEquals(238, roblox.px)
        assertEquals(574, roblox.py)

        val krom = LiveGeometryGuard.resolvePointToPixel(
            px = 357.0,
            py = 504.0,
            coordSpaceRaw = "normalized",
            screenW = 1080,
            screenH = 2400,
        )
        assertNotNull(krom)
        assertEquals(LiveGeometryGuard.CoordSpace.NORMALIZED, krom!!.coordSpace)
        assertEquals(386, krom.px)
        assertEquals(1210, krom.py)

        val openBot = LiveGeometryGuard.resolvePointToPixel(
            px = 641.0,
            py = 504.0,
            coordSpaceRaw = "normalized",
            screenW = 1080,
            screenH = 2400,
        )
        assertNotNull(openBot)
        assertEquals(LiveGeometryGuard.CoordSpace.NORMALIZED, openBot!!.coordSpace)
        assertEquals(692, openBot.px)
        assertEquals(1210, openBot.py)

        // Landscape rotation (2400x1080): normalized px/py scales cleanly to landscape dimensions.
        val landscapeCenter = LiveGeometryGuard.resolvePointToPixel(
            px = 500.0,
            py = 500.0,
            coordSpaceRaw = "normalized",
            screenW = 2400,
            screenH = 1080,
        )
        assertNotNull(landscapeCenter)
        assertEquals(LiveGeometryGuard.CoordSpace.NORMALIZED, landscapeCenter!!.coordSpace)
        assertEquals(1200, landscapeCenter.px)
        assertEquals(540, landscapeCenter.py)
    }

    @Test
    fun `unlabeled px py in normalized-like top strip keeps pixel compat and emits coordSpaceWarning`() = runBlocking {
        val svc = makeFakeService()
        val ann = svc.showScreenAnnotation(
            style = "box",
            px = 220.0,
            py = 239.0,
            label = "Roblox",
        )
        assertTrue(ann.optBoolean("ok"))
        assertEquals("pixel", ann.optString("coordSpaceUsed"))
        assertEquals(220, ann.optInt("px"))
        assertEquals(239, ann.optInt("py"))
        assertTrue("Expected coordSpaceWarning on unlabeled normalized-like px/py", ann.optString("coordSpaceWarning").isNotBlank())

        val tap = svc.tapAt(px = 220.0, py = 239.0)
        assertTrue(tap.optBoolean("ok"))
        assertTrue("Expected coordSpaceWarning on unlabeled normalized-like tapAt", tap.optString("coordSpaceWarning").isNotBlank())

        // Explicit coord_space="pixel" does NOT emit spurious warning.
        val explicitAnn = svc.showScreenAnnotation(
            style = "box",
            px = 220.0,
            py = 239.0,
            coordSpace = "pixel",
            label = "Explicit",
        )
        assertTrue(explicitAnn.optBoolean("ok"))
        assertEquals("", explicitAnn.optString("coordSpaceWarning"))
    }

    @Test
    fun `highlight_screen_area resolves Roblox Krom OpenBot deterministically by target or index and records debug log`() = runBlocking {
        val svc = makeFakeService()
        LiveDeviceControlBridge.setService(svc)
        svc.cursorOverlayController?.windowOriginOverrideForTest = { 0 to 48 }
        svc.seedIndexedNodesForTest(
            listOf(
                homeNode(0, "Roblox", Rect(160, 490, 316, 658)),
                homeNode(1, "Krom", Rect(308, 1126, 464, 1294)),
                homeNode(2, "OpenBot", Rect(614, 1126, 770, 1294)),
            ),
        )
        val orch = makeOrchestrator(svc)

        val robloxRes = orch.executeStep(
            "highlight_screen_area",
            """{"style":"box","target":"Roblox"}""",
        ).result.responseJson
        assertTrue("Expected ok=true: $robloxRes", robloxRes.optBoolean("ok"))
        assertEquals("node_target", robloxRes.optString("coordSpaceUsed"))
        assertEquals("Roblox", robloxRes.optString("targetResolved"))
        assertEquals(238, robloxRes.optInt("px"))
        assertEquals(574, robloxRes.optInt("py"))
        assertEquals(188, robloxRes.optInt("widthPx"))
        assertEquals(200, robloxRes.optInt("heightPx"))
        assertEquals("0,48", robloxRes.optString("overlayOriginPx"))

        val openBotRes = orch.executeStep(
            "highlight_screen_area",
            """{"style":"circle","index":2}""",
        ).result.responseJson
        assertTrue("Expected ok=true: $openBotRes", openBotRes.optBoolean("ok"))
        assertEquals("node_index", openBotRes.optString("coordSpaceUsed"))
        assertEquals("OpenBot", openBotRes.optString("targetResolved"))
        assertEquals(692, openBotRes.optInt("px"))
        assertEquals(1210, openBotRes.optInt("py"))

        // Missing target without fallback coords fails honestly.
        val missingRes = orch.executeStep(
            "highlight_screen_area",
            """{"style":"box","target":"TidakAdaDiLayar"}""",
        ).result.responseJson
        assertFalse(missingRes.optBoolean("ok", true))

        // Verify coordinate debug log recorded BOTH successful annotations.
        val logs = LiveDeviceControlBridge.coordinateDebugLog.value
        assertEquals(2, logs.size)
        assertEquals("highlight_screen_area", logs[0].tool)
        assertEquals("node_index", logs[0].coordSpace)
        assertEquals("OpenBot", logs[0].tappedElement)
        assertEquals(48, logs[0].overlayOriginY)
        assertEquals("highlight_screen_area", logs[1].tool)
        assertEquals("node_target", logs[1].coordSpace)
        assertEquals("Roblox", logs[1].tappedElement)
    }

    @Test
    fun `showScreenAnnotation rejects stale orientation node index honestly`() {
        val svc = makeFakeService(metricsProvider = ::portraitMetrics)
        svc.seedIndexedNodesForTest(
            listOf(homeNode(0, "Roblox", Rect(100, 100, 260, 260), screenW = 2400, screenH = 1080)),
        )
        val res = svc.showScreenAnnotation(style = "box", index = 0)
        assertFalse(res.optBoolean("ok", true))
        assertTrue(res.optBoolean("orientationMismatch"))
    }

    @Test
    fun `showScreenAnnotation scales arrow endpoints and box dimensions across normalized frame_pixel and pixel`() {
        val svc = makeFakeService(
            metricsProvider = ::portraitMetrics,
            frameDimsProvider = { 540 to 1200 },
        )

        val normArrow = svc.showScreenAnnotation(
            style = "arrow",
            px = 200.0,
            py = 200.0,
            endPx = 600.0,
            endPy = 500.0,
            widthPx = 200.0,
            heightPx = 100.0,
            coordSpace = "normalized",
            label = "Geser",
        )
        assertTrue("Expected ok=true: $normArrow", normArrow.optBoolean("ok"))
        assertEquals("normalized", normArrow.optString("coordSpaceUsed"))
        assertEquals(216, normArrow.optInt("px"))
        assertEquals(480, normArrow.optInt("py"))
        assertEquals(648, normArrow.optInt("endPx"))
        assertEquals(1200, normArrow.optInt("endPy"))
        assertEquals(216, normArrow.optInt("widthPx"))
        assertEquals(240, normArrow.optInt("heightPx"))

        val frameBox = svc.showScreenAnnotation(
            style = "box",
            px = 270.0,
            py = 600.0,
            widthPx = 90.0,
            heightPx = 100.0,
            coordSpace = "frame_pixel",
            label = "Kotak Frame",
        )
        assertTrue(frameBox.optBoolean("ok"))
        assertEquals("frame_pixel", frameBox.optString("coordSpaceUsed"))
        assertEquals(540, frameBox.optInt("px"))
        assertEquals(1200, frameBox.optInt("py"))
        assertEquals(180, frameBox.optInt("widthPx"))
        assertEquals(200, frameBox.optInt("heightPx"))

        val pxBox = svc.showScreenAnnotation(
            style = "box",
            px = 540.0,
            py = 1200.0,
            widthPx = 180.0,
            heightPx = 140.0,
            coordSpace = "pixel",
        )
        assertTrue(pxBox.optBoolean("ok"))
        assertEquals(180, pxBox.optInt("widthPx"))
        assertEquals(140, pxBox.optInt("heightPx"))
    }

    @Test
    fun `frame_pixel without active frame dimensions fails honestly across all coordinate tools`() = runBlocking {
        val svc = makeFakeService(frameDimsProvider = { 0 to 0 })
        val orch = makeOrchestrator(svc)

        val resolvedPx = LiveGeometryGuard.resolvePointToPixel(
            px = 200.0,
            py = 400.0,
            coordSpaceRaw = "frame_pixel",
            screenW = 1080,
            screenH = 2400,
            frameW = 0,
            frameH = 0,
        )
        assertNotNull(resolvedPx)
        assertEquals(LiveGeometryGuard.CoordSpace.FRAME_PIXEL, resolvedPx!!.coordSpace)
        assertTrue(resolvedPx.frameDimensionsMissing)

        val resolvedXY = LiveGeometryGuard.resolvePointToPixel(
            x = 200.0,
            y = 400.0,
            coordSpaceRaw = "frame_pixel",
            screenW = 1080,
            screenH = 2400,
            frameW = 0,
            frameH = 0,
        )
        assertNotNull(resolvedXY)
        assertTrue(resolvedXY!!.frameDimensionsMissing)

        val annRes = svc.showScreenAnnotation(style = "circle", px = 200.0, py = 400.0, coordSpace = "frame_pixel")
        assertFalse(annRes.optBoolean("ok", true))
        assertTrue(annRes.optBoolean("frameDimensionsMissing"))

        val tapRes = orch.executeStep(
            "tap_screen",
            """{"px":200,"py":400,"coord_space":"frame_pixel"}""",
        ).result.responseJson
        assertFalse(tapRes.optBoolean("ok", true))
        assertTrue(tapRes.optBoolean("frameDimensionsMissing"))

        val dtRes = svc.doubleTapAt(px = 200.0, py = 400.0, coordSpace = "frame_pixel")
        assertFalse(dtRes.optBoolean("ok", true))
        assertTrue(dtRes.optBoolean("frameDimensionsMissing"))

        val dragRes = svc.dragGestureCalibrated(
            startPx = 100.0,
            startPy = 200.0,
            endPx = 300.0,
            endPy = 500.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(dragRes.optBoolean("ok", true))
        assertTrue(dragRes.optBoolean("frameDimensionsMissing"))

        // Also verify activeFrameDimensions does not leak stale screenshot dimensions while sharing is active with 0x0 bridge geometry.
        val sharingSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
        }
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 0, 0, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)
        val sharingAnnRes = sharingSvc.showScreenAnnotation(style = "circle", px = 200.0, py = 400.0, coordSpace = "frame_pixel")
        assertFalse(sharingAnnRes.optBoolean("ok", true))
        assertTrue(sharingAnnRes.optBoolean("frameDimensionsMissing"))
    }

    @Test
    fun `dragGestureCalibrated accepts mixed endpoints via orchestrator and records coordinate debug log`() = runBlocking {
        val svc = makeFakeService()
        LiveDeviceControlBridge.setService(svc)
        val orch = makeOrchestrator(svc)

        val res = orch.executeStep(
            "drag_swipe",
            """{"start_x":200,"start_y":500,"end_px":800,"end_py":1200}""",
        ).result.responseJson
        assertTrue("Expected ok=true for mixed drag_swipe: $res", res.optBoolean("ok"))

        val log = LiveDeviceControlBridge.coordinateDebugLog.value
        assertEquals(1, log.size)
        assertEquals("drag_swipe", log[0].tool)
        assertEquals("pixel", log[0].coordSpace)
        assertEquals(200, log[0].rawPx)
        assertEquals(500, log[0].rawPy)
        assertEquals(800, log[0].finalPx)
        assertEquals(1200, log[0].finalPy)
    }

    @Test
    fun `highlight_screen_area schema and prompts prioritize target index and normalized x y`() {
        val desc = LiveToolRegistry.resolve("highlight_screen_area")
        assertNotNull(desc)
        val paramNames = desc!!.params.map { it.name }
        assertTrue("Expected 'index' param in highlight_screen_area", paramNames.contains("index"))
        assertTrue("Expected target before px", paramNames.indexOf("target") < paramNames.indexOf("px"))
        assertTrue("Expected index before px", paramNames.indexOf("index") < paramNames.indexOf("px"))
        assertTrue("Expected x before px", paramNames.indexOf("x") < paramNames.indexOf("px"))
        assertTrue("Expected y before py", paramNames.indexOf("y") < paramNames.indexOf("py"))

        val prompt = LivePromptCatalog.buildSystemInstruction(personaStyle = LivePersonaStyle.CASUAL_ADAM)
        assertTrue(prompt.contains("highlight_screen_area"))
        assertTrue(prompt.contains("0..1000"))
        assertTrue(prompt.contains("coord_space=\"normalized\"") || prompt.contains("coord_space='normalized'"))
    }

    @Test
    fun `showScreenAnnotation rejects stale orientation node lookup by target label honestly`() {
        val svc = makeFakeService(metricsProvider = ::portraitMetrics)
        svc.seedIndexedNodesForTest(
            listOf(homeNode(0, "Roblox", Rect(200, 120, 360, 280), screenW = 2400, screenH = 1080)),
        )
        val res = svc.showScreenAnnotation(style = "box", target = "Roblox")
        assertFalse("Expected stale landscape target node to be rejected: $res", res.optBoolean("ok", true))
        assertTrue(res.optBoolean("orientationMismatch"))
    }

    @Test
    fun `showScreenAnnotation rejects frame_pixel width_px or height_px on target index and cursor when frame missing`() {
        val svc = makeFakeService(frameDimsProvider = { 0 to 0 })
        svc.seedIndexedNodesForTest(
            listOf(homeNode(0, "Roblox", Rect(160, 490, 316, 658))),
        )

        val cursorRes = svc.showScreenAnnotation(
            style = "circle",
            target = "cursor",
            widthPx = 120.0,
            heightPx = 120.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(cursorRes.optBoolean("ok", true))
        assertTrue(cursorRes.optBoolean("frameDimensionsMissing"))

        val indexRes = svc.showScreenAnnotation(
            style = "box",
            index = 0,
            widthPx = 140.0,
            heightPx = 140.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(indexRes.optBoolean("ok", true))
        assertTrue(indexRes.optBoolean("frameDimensionsMissing"))

        val targetRes = svc.showScreenAnnotation(
            style = "box",
            target = "Roblox",
            widthPx = 140.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(targetRes.optBoolean("ok", true))
        assertTrue(targetRes.optBoolean("frameDimensionsMissing"))
    }

    @Test
    fun `doubleTapAt and longPressAt emit coordSpaceWarning for unlabeled normalized-like px py and stay silent for explicit pixel`() = runBlocking {
        val svc = makeFakeService()

        val dtWarn = svc.doubleTapAt(px = 357.0, py = 504.0)
        assertTrue(dtWarn.optBoolean("ok"))
        assertEquals("pixel", dtWarn.optString("coordSpaceUsed"))
        assertTrue("Expected coordSpaceWarning on unlabeled doubleTapAt: $dtWarn", dtWarn.optString("coordSpaceWarning").isNotBlank())

        val dtExplicit = svc.doubleTapAt(px = 357.0, py = 504.0, coordSpace = "pixel")
        assertTrue(dtExplicit.optBoolean("ok"))
        assertEquals("", dtExplicit.optString("coordSpaceWarning"))

        val lpWarn = svc.longPressAt(px = 220.0, py = 239.0, durationMs = 700L)
        assertTrue(lpWarn.optBoolean("ok"))
        assertEquals(700L, lpWarn.optLong("durationMs"))
        assertTrue("Expected coordSpaceWarning on unlabeled longPressAt: $lpWarn", lpWarn.optString("coordSpaceWarning").isNotBlank())

        val lpExplicit = svc.longPressAt(px = 220.0, py = 239.0, coordSpace = "pixel", durationMs = 700L)
        assertTrue(lpExplicit.optBoolean("ok"))
        assertEquals("", lpExplicit.optString("coordSpaceWarning"))
    }

    @Test
    fun `dragGestureCalibrated keeps both endpoints in pixel space when coord_space omitted and all coords at most 1000`() = runBlocking {
        val svc = makeFakeService()
        val orch = makeOrchestrator(svc)

        val res = orch.executeStep(
            "drag_swipe",
            """{"start_x":200,"start_y":500,"end_px":800,"end_py":900}""",
        ).result.responseJson
        assertTrue("Expected ok=true: $res", res.optBoolean("ok"))
        assertEquals("pixel", res.optString("coordSpaceUsed"))
        val fromPx = res.getJSONArray("fromPx")
        val toPx = res.getJSONArray("toPx")
        assertEquals(200, fromPx.getInt(0))
        assertEquals(500, fromPx.getInt(1))
        assertEquals(800, toPx.getInt(0))
        assertEquals(900, toPx.getInt(1))

        val logs = LiveDeviceControlBridge.coordinateDebugLog.value
        assertEquals(1, logs.size)
        assertEquals("pixel", logs[0].coordSpace)
        assertEquals(200, logs[0].rawPx)
        assertEquals(500, logs[0].rawPy)
        assertEquals(800, logs[0].finalPx)
        assertEquals(900, logs[0].finalPy)
    }

    @Test
    fun `dragGestureCalibrated scales normalized px py endpoints cleanly when coord_space is normalized`() = runBlocking {
        val svc = makeFakeService()
        val orch = makeOrchestrator(svc)

        val res = orch.executeStep(
            "drag_swipe",
            """{"start_px":200,"start_py":250,"end_px":800,"end_py":750,"coord_space":"normalized"}""",
        ).result.responseJson
        assertTrue("Expected ok=true: $res", res.optBoolean("ok"))
        assertEquals("normalized", res.optString("coordSpaceUsed"))
        val fromPx = res.getJSONArray("fromPx")
        val toPx = res.getJSONArray("toPx")
        assertEquals(216, fromPx.getInt(0))
        assertEquals(600, fromPx.getInt(1))
        assertEquals(864, toPx.getInt(0))
        assertEquals(1800, toPx.getInt(1))
    }

    @Test
    fun `showScreenAnnotation falls back to normalized x y when target missing, rejects mismatched arrow orientation, and clears cleanly`() = runBlocking {
        val portraitSvc = makeFakeService(
            metricsProvider = ::portraitMetrics,
            frameDimsProvider = { 540 to 1200 },
        )
        portraitSvc.cursorOverlayController?.moveToAndAwait(300f, 900f, awaitArrival = false)

        val fallbackRes = portraitSvc.showScreenAnnotation(
            style = "box",
            target = "AplikasiTidakTerindeks",
            xNorm = 220.0,
            yNorm = 239.0,
            coordSpace = "normalized",
            label = "Roblox",
        )
        assertTrue("Expected fallback x/y ok=true: $fallbackRes", fallbackRes.optBoolean("ok"))
        assertEquals("normalized", fallbackRes.optString("coordSpaceUsed"))
        assertEquals(238, fallbackRes.optInt("px"))
        assertEquals(574, fallbackRes.optInt("py"))

        val cursorRes = portraitSvc.showScreenAnnotation(style = "circle", target = "cursor")
        assertTrue("Expected cursor highlight ok=true: $cursorRes", cursorRes.optBoolean("ok"))
        assertEquals("cursor", cursorRes.optString("coordSpaceUsed"))
        assertEquals("cursor", cursorRes.optString("targetResolved"))
        assertEquals(300, cursorRes.optInt("px"))
        assertEquals(900, cursorRes.optInt("py"))
        assertTrue((portraitSvc.cursorOverlayController?.activeAnnotationsForTest()?.size ?: 0) >= 2)

        val clearRes = portraitSvc.showScreenAnnotation(style = "clear")
        assertTrue(clearRes.optBoolean("ok"))
        assertTrue(clearRes.optBoolean("cleared"))
        assertEquals(0, portraitSvc.cursorOverlayController?.activeAnnotationsForTest()?.size ?: -1)

        // Landscape frame dimensions (1200x540) on portrait screen (1080x2400) must reject arrow endpoint honestly.
        val mismatchedSvc = makeFakeService(
            metricsProvider = ::portraitMetrics,
            frameDimsProvider = { 1200 to 540 },
        )
        val mismatchArrow = mismatchedSvc.showScreenAnnotation(
            style = "arrow",
            target = "cursor",
            endPx = 600.0,
            endPy = 300.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(mismatchArrow.optBoolean("ok", true))
        assertTrue(mismatchArrow.optBoolean("orientationMismatch"))
    }

    @Test
    fun `all coordinate prompt templates stay aligned on normalized x y and target index`() {
        val classLoader = LivePromptCatalog::class.java.classLoader!!
        val autonomousTpl = classLoader.getResourceAsStream("templates/live/autonomous_harness.tpl")!!.bufferedReader().use { it.readText() }
        val defaultSysTpl = classLoader.getResourceAsStream("templates/live/default_system_instruction.tpl")!!.bufferedReader().use { it.readText() }

        assertTrue("autonomous_harness.tpl must mention highlight_screen_area", autonomousTpl.contains("highlight_screen_area"))
        assertTrue("autonomous_harness.tpl must instruct normalized 0..1000", autonomousTpl.contains("normalized") && autonomousTpl.contains("0..1000"))
        assertTrue("default_system_instruction.tpl must mention highlight_screen_area", defaultSysTpl.contains("highlight_screen_area"))
        assertTrue("default_system_instruction.tpl must prioritize target='cursor' or label/index", defaultSysTpl.contains("cursor") && defaultSysTpl.contains("index"))
        assertTrue("default_system_instruction.tpl must warn against 0..1000 in px/py", defaultSysTpl.contains("px/py"))
    }
}
