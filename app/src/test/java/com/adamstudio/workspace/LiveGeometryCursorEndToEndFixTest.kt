package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.app.Application
import android.graphics.PathMeasure
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.service.LiveScreenShareService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicReference

/**
 * Comprehensive end-to-end Robolectric verification for all cursor/geometry/frame/dock/dedup fixes:
 * 1. `resolvePointToPixel` honors `coord_space="frame_pixel"` even when `px`/`py` are supplied.
 * 2. `LiveScreenFrameEncoder.readJpegDimensions` parses real JPEG SOF headers accurately.
 * 3. `LiveDeviceControlService.activeFrameDimensions()` honors mission frame override over bridge geometry.
 * 4. `LiveScreenShareService.snapshotLatestFrameJpeg()` preserves WebRTC `activeGeometry` (never clobbers to 768px).
 * 5. `LiveSubAgentEngine.runUiNavigatorMission` syncs `IMAGE_FRAME` & `frame_pixel` scaling to attached high-res JPEG.
 * 6. `FastPathDeduplicator` blocks short/partial substring collisions (`ok` vs `toko`, `ya` vs `saya`).
 * 7. Home Screen horizontal swipes skip thin bottom app dock/hotseat strips while preserving mid-screen carousels.
 * 8. `observe_screen` + `compactSnapshot` report exact `cursorPx`/`cursorPy`/`cursorX`/`cursorY` and
 *    `highlight_screen_area(target="cursor")` marks the exact cursor coordinate without VLM guessing.
 * 9. `highlight_screen_area(style="arrow", coord_space="frame_pixel")` scales BOTH start and end coordinates.
 * 10. Coroutine cancellation mid-gesture still cleans up `holdProgress` and `isDragPressing` via `try/finally`.
 * 11. Portrait <-> landscape rotation clamps `getCurrentCursorPositionPx()`, clears stale overrides, and rejects mismatched frames.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveGeometryCursorEndToEndFixTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveBalGuard.canDrawOverlaysOverride = { true }
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.setUiMissionActive(false)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.updateCaptureGeometry(0, 0, 0, 0, 0, "")
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    // -------------------------------------------------------------------------
    // 1. resolvePointToPixel honors coord_space="frame_pixel" on px/py
    // -------------------------------------------------------------------------

    @Test
    fun `resolvePointToPixel scales px py when coord_space is frame_pixel and rejects orientation mismatch`() {
        // Portrait frame 461x1024 -> real display 1080x2400.
        val scaled = LiveGeometryGuard.resolvePointToPixel(
            px = 230.5,
            py = 512.0,
            coordSpaceRaw = "frame_pixel",
            screenW = 1080,
            screenH = 2400,
            frameW = 461,
            frameH = 1024,
        )
        assertNotNull(scaled)
        assertEquals(LiveGeometryGuard.CoordSpace.FRAME_PIXEL, scaled!!.coordSpace)
        assertFalse(scaled.frameOrientationMismatch)
        assertEquals(540, scaled.px)
        assertEquals(1200, scaled.py)

        // Landscape frame 1024x461 on landscape screen 2400x1080.
        val landscapeScaled = LiveGeometryGuard.resolvePointToPixel(
            px = 512.0,
            py = 230.5,
            coordSpaceRaw = "frame_pixel",
            screenW = 2400,
            screenH = 1080,
            frameW = 1024,
            frameH = 461,
        )
        assertNotNull(landscapeScaled)
        assertEquals(LiveGeometryGuard.CoordSpace.FRAME_PIXEL, landscapeScaled!!.coordSpace)
        assertFalse(landscapeScaled.frameOrientationMismatch)
        assertEquals(1200, landscapeScaled.px)
        assertEquals(540, landscapeScaled.py)

        // Stale landscape frame on portrait screen -> orientationMismatch=true.
        val mismatched = LiveGeometryGuard.resolvePointToPixel(
            px = 512.0,
            py = 230.0,
            coordSpaceRaw = "frame_pixel",
            screenW = 1080,
            screenH = 2400,
            frameW = 1024,
            frameH = 461,
        )
        assertNotNull(mismatched)
        assertEquals(LiveGeometryGuard.CoordSpace.FRAME_PIXEL, mismatched!!.coordSpace)
        assertTrue(mismatched.frameOrientationMismatch)

        // Omitted coord_space or explicit "pixel" keeps px/py as raw physical display pixels.
        val rawDefault = LiveGeometryGuard.resolvePointToPixel(
            px = 230.0,
            py = 512.0,
            coordSpaceRaw = null,
            screenW = 1080,
            screenH = 2400,
            frameW = 461,
            frameH = 1024,
        )
        assertNotNull(rawDefault)
        assertEquals(LiveGeometryGuard.CoordSpace.PIXEL, rawDefault!!.coordSpace)
        assertEquals(230, rawDefault.px)
        assertEquals(512, rawDefault.py)
        assertFalse(rawDefault.frameOrientationMismatch)

        val rawExplicit = LiveGeometryGuard.resolvePointToPixel(
            px = 230.0,
            py = 512.0,
            coordSpaceRaw = "pixel",
            screenW = 1080,
            screenH = 2400,
            frameW = 461,
            frameH = 1024,
        )
        assertNotNull(rawExplicit)
        assertEquals(LiveGeometryGuard.CoordSpace.PIXEL, rawExplicit!!.coordSpace)
        assertEquals(230, rawExplicit.px)
        assertEquals(512, rawExplicit.py)
    }

    // -------------------------------------------------------------------------
    // 2. LiveScreenFrameEncoder.readJpegDimensions parses real JPEGs
    // -------------------------------------------------------------------------

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `readJpegDimensions decodes real portrait landscape and square JPEGs and rejects invalid bytes`() {
        val portrait = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(461 * 1024) { 0xFF336699.toInt() }, 461, 1024),
            jpegQuality = 65,
            maxEdgePx = 1024,
        )
        assertNotNull(portrait)
        assertEquals(461 to 1024, LiveScreenFrameEncoder.readJpegDimensions(portrait))

        val landscape = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(1024 * 461) { 0xFF996633.toInt() }, 1024, 461),
            jpegQuality = 65,
            maxEdgePx = 1024,
        )
        assertNotNull(landscape)
        assertEquals(1024 to 461, LiveScreenFrameEncoder.readJpegDimensions(landscape))

        val square = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(512 * 512) { 0xFF11AA55.toInt() }, 512, 512),
            jpegQuality = 65,
            maxEdgePx = 512,
        )
        assertNotNull(square)
        assertEquals(512 to 512, LiveScreenFrameEncoder.readJpegDimensions(square))

        assertNull(LiveScreenFrameEncoder.readJpegDimensions(null))
        assertNull(LiveScreenFrameEncoder.readJpegDimensions(ByteArray(0)))
        assertNull(LiveScreenFrameEncoder.readJpegDimensions(byteArrayOf(0x01, 0x02, 0x03, 0x04)))
        assertNull(LiveScreenFrameEncoder.readJpegDimensions(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte())))
    }

    // -------------------------------------------------------------------------
    // 3. Mission frame override priority & cleanup
    // -------------------------------------------------------------------------

    @Test
    fun `mission frame override takes precedence over active screen share geometry and clears on recalibrate`() {
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            fun readActiveFrame(): Pair<Int, Int> = activeFrameDimensions()
        }
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 346, 768, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)
        assertEquals(346 to 768, svc.readActiveFrame())

        svc.setMissionFrameDimensionsOverride(461, 1024)
        assertEquals(461 to 1024, svc.readActiveFrame())

        svc.clearMissionFrameDimensionsOverride()
        assertEquals(346 to 768, svc.readActiveFrame())

        // Recalibrate must also clear any lingering mission override.
        svc.setMissionFrameDimensionsOverride(461, 1024)
        assertEquals(461 to 1024, svc.readActiveFrame())
        svc.recalibrateDisplayAndClearCache()
        assertEquals(346 to 768, svc.readActiveFrame())
    }

    // -------------------------------------------------------------------------
    // 4. snapshotLatestFrameJpeg never clobbers activeGeometry to 768px
    // -------------------------------------------------------------------------

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `snapshotLatestFrameJpeg preserves activeGeometry and uses stream frame dimensions`() {
        val shareSvc = LiveScreenShareService()
        val streamFrame = LiveScreenFrameEncoder.ArgbFrame(
            pixels = IntArray(576 * 1280) { 0xFF224466.toInt() },
            width = 576,
            height = 1280,
        )
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 576, 1280, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)

        LiveScreenShareService::class.java.getDeclaredField("lastEncodedJpeg").apply {
            isAccessible = true
            set(shareSvc, null)
        }
        LiveScreenShareService::class.java.getDeclaredField("lastArgbFrame").apply {
            isAccessible = true
            set(shareSvc, streamFrame)
        }
        val method = LiveScreenShareService::class.java.getDeclaredMethod("snapshotLatestFrameJpeg").apply {
            isAccessible = true
        }

        val jpeg = method.invoke(shareSvc) as? ByteArray
        assertNotNull(jpeg)
        val decodedDims = LiveScreenFrameEncoder.readJpegDimensions(jpeg)
        assertEquals(576 to 1280, decodedDims)

        val geo = LiveScreenShareBridge.getActiveCaptureGeometry()
        assertEquals(576, geo.frameWidthPx)
        assertEquals(1280, geo.frameHeightPx)
        assertEquals(1080, geo.displayWidthPx)
        assertEquals(2400, geo.displayHeightPx)
    }

    // -------------------------------------------------------------------------
    // 5. LiveSubAgentEngine binds attached JPEG dimensions to planner & tap_screen
    // -------------------------------------------------------------------------

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `ui navigator uses attached high-res retry JPEG dimensions for IMAGE_FRAME and frame_pixel scaling`() = runBlocking {
        LiveScreenShareBridge.setSharingActive(true)
        LiveScreenShareBridge.updateCaptureGeometry(1080, 2400, 346, 768, 0, LiveDisplayGeometry.ORIENTATION_PORTRAIT)

        val lowResFrame = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(346 * 768) { 0xFF102030.toInt() }, 346, 768),
            jpegQuality = 60,
            maxEdgePx = 768,
        )!!
        val highResRetryFrame = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(IntArray(461 * 1024) { 0xFF405060.toInt() }, 461, 1024),
            jpegQuality = 65,
            maxEdgePx = 1024,
        )!!

        val capturedPrompts = mutableListOf<String>()
        val dispatchedTapPx = mutableListOf<Pair<Int, Int>>()
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            override fun getCurrentForegroundPackage(): String = "com.example.demo"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example.demo")
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("frameWidthPx", 346)
                .put("frameHeightPx", 768)
                .put("elementCount", 0)
                .put("elements", org.json.JSONArray())

            override fun extractScreenDigest(maxItems: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example.demo")
                .put("items", org.json.JSONArray())

            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean = true

            fun readActiveFrame(): Pair<Int, Int> = activeFrameDimensions()
        }
        LiveDeviceControlBridge.setService(fakeSvc)

        var plannerTurn = 0
        val runtime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { fakeSvc },
            settleDelayFn = { _ -> },
            requestImmediateFrame = {},
            foregroundPackageProvider = { "com.example.demo" },
            latestFrameJpegProvider = { lowResFrame },
            retryHighResFrameProvider = { highResRetryFrame },
            uiPlannerWithImage = { prompt, _ ->
                capturedPrompts.add(prompt)
                plannerTurn += 1
                val reply = when (plannerTurn) {
                    1 -> """{"done":false,"tool":"tap_screen","args":{"px":173,"py":384,"coord_space":"frame_pixel"}}"""
                    2 -> """{"done":false,"tool":"tap_screen","args":{"px":230,"py":512,"coord_space":"frame_pixel"}}"""
                    else -> """{"done":true,"verification":"Target diklik di layar demo","summary":"Selesai"}"""
                }
                Result.success(reply)
            },
        )

        var stepCallCount = 0
        val res = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Klik tengah kanvas",
            maxStepsRaw = 5,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { toolName, argsJson ->
                stepCallCount += 1
                val args = JSONObject(argsJson)
                assertEquals("tap_screen", toolName)
                val tapRes = fakeSvc.tapAt(
                    x = Double.NaN,
                    y = Double.NaN,
                    px = args.getDouble("px"),
                    py = args.getDouble("py"),
                    coordSpace = args.optString("coord_space"),
                )
                dispatchedTapPx.add(tapRes.optInt("px") to tapRes.optInt("py"))
                if (stepCallCount == 1) {
                    // Force high-res retry on step 2.
                    LiveActionExecutionResult("tap_fail", JSONObject().put("ok", false).put("error", "miss"))
                } else {
                    LiveActionExecutionResult("tap_ok", tapRes.put("ok", true))
                }
            },
        )

        assertTrue("Expected mission success: ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertTrue(capturedPrompts[0].contains("IMAGE_FRAME: 346x768px"))
        assertTrue(capturedPrompts[1].contains("IMAGE_FRAME: 461x1024px"))

        // Step 1 scaled from 346x768: (173/346)*1080=540, (384/768)*2400=1200.
        assertEquals(540 to 1200, dispatchedTapPx[0])
        // Step 2 scaled from attached high-res 461x1024 (NOT 346x768!): (230/461)*1080=539, (512/1024)*2400=1200.
        assertEquals(539 to 1200, dispatchedTapPx[1])

        // After mission finishes, override MUST be cleared back to bridge geometry 346x768.
        assertEquals(346 to 768, fakeSvc.readActiveFrame())
    }

    // -------------------------------------------------------------------------
    // 6. FastPathDeduplicator avoids partial substring collisions
    // -------------------------------------------------------------------------

    @Test
    fun `fastPathDeduplicator rejects short or partial substring collisions on tap_element`() {
        val dedup = LiveFastCommandRouter.FastPathDeduplicator(windowMs = 5_000L)
        val t0 = 10_000L

        dedup.recordExecution(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, "ok", nowMs = t0)
        assertTrue(
            dedup.shouldDeduplicate(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, JSONObject().put("text", "ok"), nowMs = t0 + 300),
        )
        assertFalse(
            dedup.shouldDeduplicate(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, JSONObject().put("text", "toko"), nowMs = t0 + 300),
        )

        dedup.recordExecution(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, "ya", nowMs = t0 + 500)
        assertFalse(
            dedup.shouldDeduplicate(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, JSONObject().put("text", "saya"), nowMs = t0 + 700),
        )

        dedup.recordExecution(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, "on", nowMs = t0 + 800)
        assertFalse(
            dedup.shouldDeduplicate(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, JSONObject().put("text", "kontak"), nowMs = t0 + 900),
        )

        // Whole-phrase match >= 4 chars still deduplicates cleanly.
        dedup.recordExecution(
            LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
            "pengaturan",
            nowMs = t0 + 1_000,
        )
        assertTrue(
            dedup.shouldDeduplicate(
                LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
                JSONObject().put("text", "buka pengaturan"),
                nowMs = t0 + 1_200,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 7. Home Screen dock swipe guard (never drops into bottom dock strip)
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `horizontal swipe skips thin bottom dock strip prefers workspace pager and keeps mid-screen carousels`() = runBlocking {
        // Case A: ONLY a scrollable bottom dock strip -> dock skipped -> full-screen center swipe (~1200).
        val dockOnlyRoot = buildNode(Rect(0, 0, 1080, 2400), scrollable = false).also { parent ->
            val dock = buildNode(
                Rect(0, 2100, 1080, 2360),
                scrollable = true,
                className = "android.widget.HorizontalScrollView",
                actions = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id),
            )
            shadowOf(parent).addChild(dock)
        }
        val (resA, startYA) = runSwipeCapturingGestureY(dockOnlyRoot, direction = "right")
        assertTrue(resA.optBoolean("ok"))
        assertFalse("Dock strip must NOT be selected as container", resA.optBoolean("containerScoped"))
        assertTrue("Expected center-band swipe Y (~1200), got $startYA", startYA in 950f..1450f)

        // Case B: Full-screen workspace pager (legacy/empty axis) + horizontal bottom dock -> pager wins (~1090).
        val homeWithDockRoot = buildNode(Rect(0, 0, 1080, 2400), scrollable = false).also { parent ->
            val workspacePager = buildNode(
                Rect(0, 120, 1080, 2060),
                scrollable = true,
                className = "com.android.launcher3.Workspace",
                actions = listOf(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id,
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id,
                ),
            )
            val dock = buildNode(
                Rect(0, 2100, 1080, 2360),
                scrollable = true,
                className = "android.widget.HorizontalScrollView",
                actions = listOf(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
                ),
            )
            shadowOf(parent).addChild(workspacePager)
            shadowOf(parent).addChild(dock)
        }
        val (resB, startYB) = runSwipeCapturingGestureY(homeWithDockRoot, direction = "left")
        assertTrue(resB.optBoolean("ok"))
        assertTrue("Workspace pager should be scoped", resB.optBoolean("containerScoped"))
        assertTrue("Expected workspace midY (~1090), got $startYB", startYB in 850f..1350f)

        // Case C: Tall vertical RecyclerView + mid-screen horizontal carousel -> carousel still wins (~610).
        val feedWithCarouselRoot = buildNode(Rect(0, 0, 1080, 2400), scrollable = false).also { parent ->
            val feed = buildNode(
                Rect(0, 120, 1080, 2360),
                scrollable = true,
                className = "androidx.recyclerview.widget.RecyclerView",
                actions = listOf(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
                ),
            )
            val carousel = buildNode(
                Rect(0, 400, 1080, 820),
                scrollable = true,
                className = "android.widget.HorizontalScrollView",
                actions = listOf(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
                ),
            )
            shadowOf(parent).addChild(feed)
            shadowOf(parent).addChild(carousel)
        }
        val (resC, startYC) = runSwipeCapturingGestureY(feedWithCarouselRoot, direction = "right")
        assertTrue(resC.optBoolean("ok"))
        assertTrue("Carousel should remain scoped", resC.optBoolean("containerScoped"))
        assertTrue("Expected carousel midY (~610), got $startYC", startYC in 420f..800f)
    }

    // -------------------------------------------------------------------------
    // 8. Deterministic cursor coordinates & highlight_screen_area(target="cursor")
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `observe_screen compactSnapshot and highlight_screen_area target cursor share exact deterministic coords`() = runBlocking {
        val sampleRoot = buildNode(Rect(0, 0, 1080, 2400), scrollable = false).also { parent ->
            val btn = buildNode(Rect(100, 300, 400, 420), scrollable = false, className = "android.widget.Button").apply {
                text = "Simpan"
                isClickable = true
            }
            shadowOf(parent).addChild(btn)
        }
        val fakeSvc = createServiceWithAttachedCursor(portraitMetrics(), rootNode = sampleRoot)
        val controller = fakeSvc.cursorOverlayController!!
        controller.moveToAndAwait(px = 237f, py = 1689f, awaitArrival = true, actionLabel = "Tes")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(237 to 1689, controller.getCurrentCursorPositionPx())

        val dump = fakeSvc.dumpScreenElements(maxElements = 20)
        assertTrue("Expected ok=true dump: $dump", dump.optBoolean("ok"))
        assertEquals(237, dump.optInt("cursorPx"))
        assertEquals(1689, dump.optInt("cursorPy"))
        val (expectedXNorm, expectedYNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(237, 1689, 1080, 2400)
        assertEquals(expectedXNorm, dump.optInt("cursorX"))
        assertEquals(expectedYNorm, dump.optInt("cursorY"))

        val compact = LiveHarnessOrchestrator.compactSnapshot(dump)
        assertEquals(237, compact.optInt("cursorPx"))
        assertEquals(1689, compact.optInt("cursorPy"))
        assertEquals(expectedXNorm, compact.optInt("cursorX"))
        assertEquals(expectedYNorm, compact.optInt("cursorY"))

        LiveDeviceControlBridge.setService(fakeSvc)
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = { _ -> },
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // Even if caller omits px/py or supplies bad guesses, target="cursor" MUST lock to exact (237, 1689).
        val outcome = orchestrator.executeStep(
            name = "highlight_screen_area",
            argsJson = JSONObject()
                .put("style", "box")
                .put("target", "cursor")
                .put("px", 900)
                .put("py", 100)
                .put("label", "Kursor")
                .toString(),
        )
        assertTrue("Expected ok=true: ${outcome.result.responseJson}", outcome.result.responseJson.optBoolean("ok"))
        assertEquals("cursor", outcome.result.responseJson.optString("targetResolved"))
        assertEquals(237, outcome.result.responseJson.optInt("px"))
        assertEquals(1689, outcome.result.responseJson.optInt("py"))
    }

    // -------------------------------------------------------------------------
    // 9. highlight_screen_area arrow scales BOTH start & end in frame_pixel
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `showScreenAnnotation arrow scales both start and end coordinates when coord_space is frame_pixel`() {
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            override fun activeFrameDimensions(): Pair<Int, Int> = 540 to 1200
        }
        val res = fakeSvc.showScreenAnnotation(
            style = "arrow",
            px = 100.0,
            py = 200.0,
            endPx = 300.0,
            endPy = 500.0,
            coordSpace = "frame_pixel",
            label = "Geser sini",
        )
        assertTrue("Expected ok=true: $res", res.optBoolean("ok"))
        assertEquals(200, res.optInt("px"))
        assertEquals(400, res.optInt("py"))
        assertEquals(600, res.optInt("endPx"))
        assertEquals(1000, res.optInt("endPy"))
    }

    // -------------------------------------------------------------------------
    // 10. Cancellation mid-gesture cleans up long-press halo & drag state
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `cancelling longPress drag and swipe mid-gesture cleans up cursor halo and drag state`() = runBlocking {
        val capturedView = AtomicReference<View?>()
        val gestureStarted = AtomicReference<CompletableDeferred<Unit>>()
        val neverFinishes = CompletableDeferred<Boolean>()
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
                gestureStarted.get()?.complete(Unit)
                return neverFinishes.await()
            }
            override suspend fun dispatchHumanScrollGesture(
                coords: FloatArray,
                timing: LiveGeometryGuard.ScrollGestureTiming,
                useSingleStroke: Boolean,
                chainedTimeoutOverrideMs: Long?,
            ): Boolean {
                gestureStarted.get()?.complete(Unit)
                return neverFinishes.await()
            }
        }
        val controller = fakeSvc.cursorOverlayController!!
        controller.addViewOverrideForTest = { _, v, _ -> capturedView.set(v) }
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        val view = capturedView.get()!!

        // A. Long-press cancellation clears holdProgress to -1f.
        val longPressStarted = CompletableDeferred<Unit>()
        gestureStarted.set(longPressStarted)
        val lpJob = async { fakeSvc.tapPixel(px = 500, py = 900, durationMs = 800L) }
        repeat(5) {
            delay(20L)
            shadowOf(Looper.getMainLooper()).idle()
            if (longPressStarted.isCompleted) return@repeat
        }
        assertTrue("Expected long-press gesture to start", longPressStarted.isCompleted)
        lpJob.cancel()
        runCatching { lpJob.await() }
        shadowOf(Looper.getMainLooper()).idle()
        val holdProgress = readViewField(view, "holdProgress") as Float
        assertTrue("Expected holdProgress reset to -1f after cancel, got $holdProgress", holdProgress < 0f)

        // B. Drag cancellation clears isDragPressing to false.
        val dragStarted = CompletableDeferred<Unit>()
        gestureStarted.set(dragStarted)
        val dragJob = async {
            fakeSvc.dragGestureCalibrated(
                startX = 200.0,
                startY = 800.0,
                endX = 800.0,
                endY = 800.0,
                coordSpace = "pixel",
                durationMs = 400L,
            )
        }
        repeat(5) {
            delay(20L)
            shadowOf(Looper.getMainLooper()).idle()
            if (dragStarted.isCompleted) return@repeat
        }
        assertTrue("Expected drag gesture to start", dragStarted.isCompleted)
        dragJob.cancel()
        runCatching { dragJob.await() }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Expected isDragPressing=false after drag cancel", readViewField(view, "isDragPressing") as Boolean)

        // C. Adaptive swipe cancellation clears isDragPressing to false.
        val swipeStarted = CompletableDeferred<Unit>()
        gestureStarted.set(swipeStarted)
        val swipeJob = async { fakeSvc.swipeDirectionAdaptive("up", "medium", escalationLevel = 0) }
        repeat(80) {
            delay(20L)
            shadowOf(Looper.getMainLooper()).idle()
            if (swipeStarted.isCompleted) return@repeat
        }
        assertTrue("Expected swipe gesture to start", swipeStarted.isCompleted)
        swipeJob.cancel()
        runCatching { swipeJob.await() }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Expected isDragPressing=false after swipe cancel", readViewField(view, "isDragPressing") as Boolean)
    }

    // -------------------------------------------------------------------------
    // 11. Portrait <-> landscape rotation clamps cursor & rejects stale frames
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `rotating portrait to landscape clamps cursor clears override and rejects stale portrait frame_pixel`() = runBlocking {
        var currentMetrics = portraitMetrics()
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = currentMetrics
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
                error("Gesture must NOT be dispatched with stale portrait frame in landscape!")
            }
        }
        val controller = fakeSvc.cursorOverlayController!!
        controller.moveToAndAwait(px = 540f, py = 2200f, awaitArrival = true, actionLabel = "Bawah")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(540 to 2200, controller.getCurrentCursorPositionPx())

        // Rotate display config to landscape 2400x1080 via Robolectric qualifiers so WindowMetrics updates.
        currentMetrics = landscapeMetrics()
        RuntimeEnvironment.setQualifiers("w2400dp-h1080dp-land-mdpi")

        fakeSvc.setMissionFrameDimensionsOverride(461, 1024) // stale portrait frame
        val tapRes = fakeSvc.tapAt(x = Double.NaN, y = Double.NaN, px = 230.0, py = 512.0, coordSpace = "frame_pixel")
        assertFalse(tapRes.optBoolean("ok"))
        assertTrue(tapRes.optBoolean("orientationMismatch"))

        // Recalibrate clears stale override and clamps cursor cleanly within landscape display.
        fakeSvc.recalibrateDisplayAndClearCache()
        shadowOf(Looper.getMainLooper()).idle()
        val (clampedX, clampedY) = controller.getCurrentCursorPositionPx()
        assertTrue("Expected clampedX in 0..2399, got $clampedX", clampedX in 0..2399)
        assertTrue("Expected clampedY in 0..1079, got $clampedY", clampedY in 0..1079)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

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

    private fun createServiceWithAttachedCursor(
        metrics: LiveDisplayGeometry.RealDisplayMetrics,
        rootNode: AccessibilityNodeInfo? = null,
    ): LiveDeviceControlService {
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = metrics
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                if (rootNode != null) listOf(rootNode to "app") else emptyList()
        }
        val controller = svc.cursorOverlayController!!
        controller.addViewOverrideForTest = { _, _, _ -> }
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        return svc
    }

    private suspend fun runSwipeCapturingGestureY(
        rootNode: AccessibilityNodeInfo,
        direction: String,
    ): Pair<JSONObject, Float> {
        var firstGestureStartY = Float.NaN
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = portraitMetrics()
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(rootNode to "app")
            override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
                if (firstGestureStartY.isNaN() && gesture.strokeCount > 0) {
                    val pos = FloatArray(2)
                    val pm = PathMeasure(gesture.getStroke(0).path, false)
                    if (pm.length > 0f && pm.getPosTan(0f, pos, null)) {
                        firstGestureStartY = pos[1]
                    }
                }
                return true
            }
        }
        val res = svc.swipeDirection(direction = direction, amount = "medium")
        val finalY = if (firstGestureStartY.isNaN()) {
            svc.cursorOverlayController?.getCurrentCursorPositionPx()?.second?.toFloat() ?: Float.NaN
        } else {
            firstGestureStartY
        }
        return res to finalY
    }

    private fun buildNode(
        bounds: Rect,
        scrollable: Boolean,
        className: String = "android.view.ViewGroup",
        actions: List<Int> = emptyList(),
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain()
        node.className = className
        node.packageName = "com.example.launcher"
        node.isScrollable = scrollable
        node.isVisibleToUser = true
        node.setBoundsInScreen(bounds)
        for (id in actions) {
            node.addAction(AccessibilityNodeInfo.AccessibilityAction(id, null))
        }
        return node
    }

    private fun readViewField(target: Any, name: String): Any? {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }
}
