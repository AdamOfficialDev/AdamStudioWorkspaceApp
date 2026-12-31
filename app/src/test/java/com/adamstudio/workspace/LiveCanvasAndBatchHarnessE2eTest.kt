package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.app.Application
import android.graphics.PathMeasure
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.harness.live.LiveToolNames
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive unit + Robolectric end-to-end verification for the general, non-hardcoded
 * Live Canvas & Batch Action Harness:
 * - `tap_screen(snap_to_node = true|false)` precision control
 * - `execute_action_batch` (mixed sequences, limits, privacy/app-switch/orientation/cancel aborts)
 * - `draw_strokes` (target_region clamping, continuous stroke chunking, smooth & sharp paths, aborts)
 * - Non-hardcoded surface hint classification (`RICH_ACCESSIBILITY_TREE`, `WEB_CONTENT`, `SPARSE_CUSTOM_SURFACE`)
 * - Cross-layer wiring: `LiveToolRegistry`, `GeminiLiveProtocol`, `LivePromptCatalog`, `LiveHarnessOrchestrator`, `LiveSubAgentEngine`
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveCanvasAndBatchHarnessE2eTest {

    private class FakeControlService(
        var metrics: LiveDisplayGeometry.RealDisplayMetrics = LiveDisplayGeometry.RealDisplayMetrics(
            widthPx = 1080,
            heightPx = 2400,
            densityDpi = 420,
            rotationDegrees = 0,
            orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
        ),
        var frameDims: Pair<Int, Int> = 720 to 1600,
        var foregroundPkg: String = "com.example.genericboard",
        var clickableCandidates: List<LiveGeometryGuard.ClickableCandidate> = emptyList(),
        var gestureHandler: (index: Int, gesture: GestureDescription) -> Boolean = { _, _ -> true },
        var onBeforeGesture: ((index: Int) -> Unit)? = null,
    ) : LiveDeviceControlService() {

        val dispatchedGestures = mutableListOf<GestureDescription>()
        val recordedTapPixels = mutableListOf<Pair<Float, Float>>()

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics = metrics

        override fun activeFrameDimensions(): Pair<Int, Int> = frameDims

        override fun getCurrentForegroundPackage(): String = foregroundPkg

        override fun collectClickableCandidates(
            screenW: Int,
            screenH: Int,
        ): List<LiveGeometryGuard.ClickableCandidate> = clickableCandidates

        override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
            val idx = dispatchedGestures.size
            onBeforeGesture?.invoke(idx)
            dispatchedGestures.add(gesture)
            if (gesture.strokeCount > 0) {
                val shadowPts = Shadows.shadowOf(gesture.getStroke(0).path).points
                if (shadowPts.isNotEmpty()) {
                    val first = shadowPts[0]
                    recordedTapPixels.add(first.x to first.y)
                }
            }
            return gestureHandler(idx, gesture)
        }
    }

    @Before
    fun setUp() {
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
    }

    // -------------------------------------------------------------------------
    // 1. Registry, Protocol, and Prompt Contract
    // -------------------------------------------------------------------------

    @Test
    fun `registry exports 53 tools with snap_to_node, execute_action_batch, and draw_strokes`() {
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS)
        assertNotNull(LiveToolRegistry.resolve(LiveToolNames.EXECUTE_ACTION_BATCH))
        assertNotNull(LiveToolRegistry.resolve(LiveToolNames.DRAW_STROKES))

        val tapScreen = LiveToolRegistry.resolve(LiveToolNames.TAP_SCREEN)!!
        assertTrue(tapScreen.params.any { it.name == "snap_to_node" && it.type == "BOOLEAN" })

        val batch = LiveToolRegistry.resolve(LiveToolNames.EXECUTE_ACTION_BATCH)!!
        assertTrue(batch.params.any { it.name == "actions_json" && it.required })
        assertTrue(batch.params.any { it.name == "snap_to_node" })

        val draw = LiveToolRegistry.resolve(LiveToolNames.DRAW_STROKES)!!
        assertTrue(draw.params.any { it.name == "strokes_json" && it.required })
        assertTrue(draw.params.any { it.name == "target_region_json" })
        assertTrue(draw.params.any { it.name == "smooth" })

        val protocolTools = GeminiLiveProtocol.buildDeviceControlToolsJson().toString()
        assertTrue(protocolTools.contains("\"execute_action_batch\""))
        assertTrue(protocolTools.contains("\"draw_strokes\""))
        assertTrue(protocolTools.contains("\"snap_to_node\""))

        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            interactionMode = LiveInteractionMode.OBROLAN,
        )
        assertTrue(prompt.contains("53 TOOLS"))
        assertTrue(prompt.contains("DYNAMIC STRATEGY ROUTING"))
        assertTrue(prompt.contains("execute_action_batch"))
        assertTrue(prompt.contains("draw_strokes"))
        assertTrue(prompt.contains("snap_to_node=false"))
    }

    // -------------------------------------------------------------------------
    // 2. Pure Planner / Parser / Region Mapper / Chunker / Surface Classifier
    // -------------------------------------------------------------------------

    @Test
    fun `parseBatchActions handles mixed valid types, aliases, defaults, and clamps`() {
        val arr = JSONArray()
            .put(JSONObject().put("type", "tap").put("x", 100).put("y", 200))
            .put(JSONObject().put("action", "click").put("px", 400).put("py", 500).put("snap_to_node", true))
            .put(JSONObject().put("type", "double_tap").put("x", 500).put("y", 500))
            .put(JSONObject().put("type", "long_press").put("x", 250).put("y", 350).put("duration_ms", 9999))
            .put(JSONObject().put("type", "drag").put("start_x", 100).put("start_y", 500).put("end_x", 900).put("end_y", 500))
            .put(JSONObject().put("type", "wait").put("ms", 99999))

        val res = LiveCanvasAndBatchPlanner.parseBatchActions(
            actionsRaw = arr,
            defaultCoordSpace = "normalized",
            defaultDelayMs = 5000L,
            defaultSnapToNode = false,
        )
        assertTrue(res is LiveCanvasAndBatchPlanner.BatchParseResult.Valid)
        val actions = (res as LiveCanvasAndBatchPlanner.BatchParseResult.Valid).actions
        assertEquals(6, actions.size)
        assertEquals(LiveCanvasAndBatchPlanner.BatchActionType.TAP, actions[0].type)
        assertFalse(actions[0].snapToNode)
        assertEquals(LiveCanvasAndBatchPlanner.MAX_BATCH_DELAY_MS, actions[0].delayAfterMs)
        assertTrue(actions[1].snapToNode)
        assertEquals(LiveCanvasAndBatchPlanner.BatchActionType.DOUBLE_TAP, actions[2].type)
        assertEquals(2_500L, actions[3].durationMs)
        assertEquals(LiveCanvasAndBatchPlanner.BatchActionType.DRAG, actions[4].type)
        assertFalse(actions[4].snapToNode)
        assertEquals(LiveCanvasAndBatchPlanner.MAX_WAIT_PER_ACTION_MS, actions[5].waitMs)
    }

    @Test
    fun `parseBatchActions rejects empty, oversized, unknown type, and missing coords`() {
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(null)
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(JSONArray())
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
        val tooMany = JSONArray()
        repeat(LiveCanvasAndBatchPlanner.MAX_BATCH_ACTIONS + 1) {
            tooMany.put(JSONObject().put("type", "tap").put("x", 100).put("y", 100))
        }
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(tooMany)
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(JSONArray().put(JSONObject().put("type", "teleport").put("x", 1).put("y", 1)))
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(JSONArray().put(JSONObject().put("type", "tap").put("x", 100)))
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
        assertTrue(
            LiveCanvasAndBatchPlanner.parseBatchActions(JSONArray().put(JSONObject().put("type", "drag").put("start_x", 10).put("start_y", 20)))
                is LiveCanvasAndBatchPlanner.BatchParseResult.Invalid,
        )
    }

    @Test
    fun `parseTargetRegion and resolveTargetRegionToPx validate all schemas and clamp`() {
        val absent = LiveCanvasAndBatchPlanner.parseTargetRegion(null)
        assertTrue(absent is LiveCanvasAndBatchPlanner.RegionParseResult.Absent)

        val lrtb = LiveCanvasAndBatchPlanner.parseTargetRegion(
            JSONObject().put("left", 100).put("top", 200).put("right", 900).put("bottom", 800),
        ) as LiveCanvasAndBatchPlanner.RegionParseResult.Valid
        val (px, err) = LiveCanvasAndBatchPlanner.resolveTargetRegionToPx(lrtb.region, 1000, 2000, 500, 1000)
        assertNull(err)
        assertNotNull(px)
        assertEquals(100f, px!!.leftPx, 1f)
        assertEquals(400f, px.topPx, 1f)
        assertEquals(900f, px.rightPx, 1f)
        assertEquals(1600f, px.bottomPx, 1f)

        val xywh = LiveCanvasAndBatchPlanner.parseTargetRegion(
            JSONObject().put("x", 50).put("y", 100).put("width", 400).put("height", 300),
        ) as LiveCanvasAndBatchPlanner.RegionParseResult.Valid
        assertEquals(450.0, xywh.region.right, 0.01)
        assertEquals(400.0, xywh.region.bottom, 0.01)

        // Inverted bounds rejected
        assertTrue(
            LiveCanvasAndBatchPlanner.parseTargetRegion(
                JSONObject().put("left", 500).put("top", 200).put("right", 100).put("bottom", 800),
            ) is LiveCanvasAndBatchPlanner.RegionParseResult.Invalid,
        )

        // Out-of-bounds stroke point clamped strictly inside region box (prevents toolbar spills!)
        val clamped = LiveCanvasAndBatchPlanner.resolveStrokePointToPixel(
            point = LiveCanvasAndBatchPlanner.StrokePoint(-250.0, 1400.0),
            regionPx = px,
            coordSpaceRaw = null,
            screenW = 1000,
            screenH = 2000,
            frameW = 500,
            frameH = 1000,
        )
        assertTrue(clamped.ok)
        assertEquals(px.leftPx, clamped.px, 0.01f)
        assertEquals(px.bottomPx, clamped.py, 0.01f)

        // Missing frame dimensions rejected cleanly for frame_pixel
        val missingFrame = LiveCanvasAndBatchPlanner.resolveTargetRegionToPx(
            region = LiveCanvasAndBatchPlanner.TargetRegion(10.0, 20.0, 200.0, 300.0, "frame_pixel"),
            screenW = 1080,
            screenH = 2400,
            frameW = 0,
            frameH = 0,
        )
        assertNull(missingFrame.first)
        assertNotNull(missingFrame.second)
    }

    @Test
    fun `parseStrokes accepts compact arrays and object forms while rejecting invalid payloads`() {
        val strokes = JSONArray()
            .put(JSONArray().put(JSONArray().put(0).put(0)).put(JSONArray().put(500).put(500)))
            .put(
                JSONObject()
                    .put("duration_ms", 900)
                    .put(
                        "points",
                        JSONArray()
                            .put(JSONObject().put("x", 100).put("y", 200))
                            .put(JSONObject().put("x", 300).put("y", 400)),
                    ),
            )
            .put(JSONArray().put(JSONArray().put(250).put(250))) // 1-point dot stroke

        val res = LiveCanvasAndBatchPlanner.parseStrokes(strokes) as LiveCanvasAndBatchPlanner.StrokeParseResult.Valid
        assertEquals(3, res.strokes.size)
        assertEquals(900L, res.strokes[1].durationMs)
        assertEquals(1, res.strokes[2].points.size)

        assertTrue(LiveCanvasAndBatchPlanner.parseStrokes(JSONArray()) is LiveCanvasAndBatchPlanner.StrokeParseResult.Invalid)
        assertTrue(
            LiveCanvasAndBatchPlanner.parseStrokes(JSONArray().put(JSONArray()))
                is LiveCanvasAndBatchPlanner.StrokeParseResult.Invalid,
        )
        val tooManyStrokes = JSONArray()
        repeat(LiveCanvasAndBatchPlanner.MAX_STROKES_PER_CALL + 1) {
            tooManyStrokes.put(JSONArray().put(JSONArray().put(0).put(0)))
        }
        assertTrue(LiveCanvasAndBatchPlanner.parseStrokes(tooManyStrokes) is LiveCanvasAndBatchPlanner.StrokeParseResult.Invalid)

        val tooManyPts = JSONArray()
        repeat(LiveCanvasAndBatchPlanner.MAX_POINTS_PER_STROKE + 1) { i ->
            tooManyPts.put(JSONArray().put(i).put(i))
        }
        assertTrue(
            LiveCanvasAndBatchPlanner.parseStrokes(JSONArray().put(tooManyPts))
                is LiveCanvasAndBatchPlanner.StrokeParseResult.Invalid,
        )
    }

    @Test
    fun `chunkStrokePixels preserves seamless continuity, handles dots and zero-length points`() {
        // 1-point dot stroke
        val dotChunks = LiveCanvasAndBatchPlanner.chunkStrokePixels(listOf(200f to 300f), 100L, strokeIndex = 0)
        assertEquals(1, dotChunks.size)
        assertFalse(dotChunks[0].willContinue)
        assertEquals(2, dotChunks[0].pointsPx.size)

        // Long 70-point stroke spanning 3,000 ms -> multiple chunks with overlapping join points
        val longPts = (0 until 70).map { i -> (100f + i * 10f) to (200f + i * 5f) }
        val chunks = LiveCanvasAndBatchPlanner.chunkStrokePixels(longPts, 3_000L, strokeIndex = 2)
        assertTrue("Expected >= 3 chunks for 70-point/3000ms stroke, got ${chunks.size}", chunks.size >= 3)
        for (i in 0 until chunks.size - 1) {
            assertTrue("Intermediate chunk $i must have willContinue=true", chunks[i].willContinue)
            assertEquals("Chunks must share join vertex", chunks[i].pointsPx.last(), chunks[i + 1].pointsPx.first())
            assertTrue(chunks[i].durationMs <= LiveCanvasAndBatchPlanner.ANDROID_STROKE_CHUNK_MAX_MS)
            assertTrue(chunks[i].pointsPx.size <= LiveCanvasAndBatchPlanner.ANDROID_STROKE_CHUNK_MAX_POINTS)
        }
        assertFalse("Final chunk must have willContinue=false", chunks.last().willContinue)

        // Zero-length repeated points must not yield NaN or crash
        val flatPts = List(5) { 400f to 400f }
        val flatChunks = LiveCanvasAndBatchPlanner.chunkStrokePixels(flatPts, 200L, strokeIndex = 1)
        assertEquals(1, flatChunks.size)
        assertTrue(flatChunks[0].durationMs >= 40L)

        // buildGesturePath works cleanly for both smooth and sharp modes
        val smoothPath = LiveCanvasAndBatchPlanner.buildGesturePath(longPts.take(10), smooth = true)
        val sharpPath = LiveCanvasAndBatchPlanner.buildGesturePath(longPts.take(10), smooth = false)
        assertTrue(PathMeasure(smoothPath, false).length > 0f)
        assertTrue(PathMeasure(sharpPath, false).length > 0f)
    }

    @Test
    fun `classifyDisplaySurfaceHint is package-agnostic and classifies strictly from structure`() {
        val sparse = JSONObject()
            .put("packageName", "com.random.unknownapp")
            .put("elements", JSONArray().put(JSONObject().put("clickable", true)).put(JSONObject().put("clickable", false)))
        val sparseHint = LiveCanvasAndBatchPlanner.classifyDisplaySurfaceHint(sparse)
        assertEquals(LiveCanvasAndBatchPlanner.SurfaceKind.SPARSE_CUSTOM_SURFACE, sparseHint.kind)
        assertTrue(sparseHint.promptLine.contains("draw_strokes"))
        assertTrue(sparseHint.promptLine.contains("execute_action_batch"))

        val richElements = JSONArray()
        repeat(20) { richElements.put(JSONObject().put("clickable", true)) }
        val rich = JSONObject().put("packageName", "com.random.unknownapp").put("elements", richElements)
        assertEquals(
            LiveCanvasAndBatchPlanner.SurfaceKind.RICH_ACCESSIBILITY_TREE,
            LiveCanvasAndBatchPlanner.classifyDisplaySurfaceHint(rich).kind,
        )

        val web = JSONObject()
            .put("packageName", "com.random.unknownapp")
            .put("hasWebContent", true)
            .put("elements", JSONArray())
        assertEquals(
            LiveCanvasAndBatchPlanner.SurfaceKind.WEB_CONTENT,
            LiveCanvasAndBatchPlanner.classifyDisplaySurfaceHint(web).kind,
        )
    }

    // -------------------------------------------------------------------------
    // 3. Real LiveDeviceControlService Behavior: snap_to_node, Batch & Strokes
    // -------------------------------------------------------------------------

    @Test
    fun `tapAt preserves snapping when snapToNode=true and hits exact coordinate when snapToNode=false`() = runBlocking {
        // Clickable button is Rect(460, 460, 540, 540), center (500, 500).
        // User tap at (452, 500) is 8px outside left edge (~3dp, well within 12dp snap radius).
        val svc = FakeControlService(
            clickableCandidates = listOf(
                LiveGeometryGuard.ClickableCandidate(
                    rect = Rect(460, 460, 540, 540),
                    label = "ToolbarBtn",
                ),
            ),
        )
        val snappedRes = svc.tapAtWithOptions(px = 452.0, py = 500.0, coordSpace = "pixel", snapToNode = true)
        assertTrue(snappedRes.optBoolean("ok"))
        assertTrue(snappedRes.optBoolean("snapToNode"))
        assertTrue("Expected tap to snap when snapToNode=true", snappedRes.optBoolean("snapped"))
        assertEquals(500f, svc.recordedTapPixels.last().first, 1f)
        assertEquals(500f, svc.recordedTapPixels.last().second, 1f)

        val rawRes = svc.tapAtWithOptions(px = 452.0, py = 500.0, coordSpace = "pixel", snapToNode = false)
        assertTrue(rawRes.optBoolean("ok"))
        assertFalse(rawRes.optBoolean("snapToNode"))
        assertFalse("Expected tap NOT to snap when snapToNode=false", rawRes.optBoolean("snapped"))
        assertEquals(452f, svc.recordedTapPixels.last().first, 1f)
        assertEquals(500f, svc.recordedTapPixels.last().second, 1f)
    }

    @Test
    fun `executeActionBatch executes mixed actions cleanly without node snapping by default`() = runBlocking {
        val svc = FakeControlService(
            clickableCandidates = listOf(
                LiveGeometryGuard.ClickableCandidate(
                    rect = Rect(180, 180, 260, 260),
                    label = "NearbyControl",
                ),
            ),
        )
        val actions = JSONArray()
            .put(JSONObject().put("type", "tap").put("px", 200).put("py", 200))
            .put(JSONObject().put("type", "wait").put("ms", 10))
            .put(JSONObject().put("type", "double_tap").put("px", 400).put("py", 400))
            .put(JSONObject().put("type", "long_press").put("px", 600).put("py", 600).put("duration_ms", 500))
            .put(JSONObject().put("type", "drag").put("start_px", 100).put("start_py", 800).put("end_px", 900).put("end_py", 800))

        val delays = mutableListOf<Long>()
        val res = svc.executeActionBatch(
            actionsRaw = actions,
            defaultCoordSpace = "pixel",
            defaultDelayMs = 25L,
            delayFn = { delays.add(it) },
        )
        assertTrue(res.optBoolean("ok"))
        assertEquals(5, res.optInt("executedCount"))
        assertEquals(5, res.optInt("totalCount"))
        assertFalse(res.optBoolean("partial"))
        assertEquals(4, svc.dispatchedGestures.size) // tap, double_tap, long_press, drag (wait emits no gesture)
        // First tap landed exactly at (200, 200) instead of snapping to (220, 220)
        assertEquals(200f, svc.recordedTapPixels[0].first, 1f)
        assertEquals(200f, svc.recordedTapPixels[0].second, 1f)
        assertTrue(delays.contains(10L))
    }

    @Test
    fun `executeActionBatch aborts cleanly on sensitive app, app switch, orientation change, gesture failure, and cancel`() = runBlocking {
        val fiveTaps = JSONArray().apply {
            repeat(5) { i -> put(JSONObject().put("type", "tap").put("x", 100 + i * 100).put("y", 500)) }
        }

        // A) Sensitive app BEFORE start
        val preSensitiveSvc = FakeControlService(foregroundPkg = "com.bca.mobile")
        val preSensitiveRes = preSensitiveSvc.executeActionBatch(fiveTaps, delayFn = {})
        assertFalse(preSensitiveRes.optBoolean("ok"))
        assertTrue(preSensitiveRes.optBoolean("abortedBySensitiveScreen"))
        assertEquals(0, preSensitiveRes.optInt("executedCount"))
        assertEquals(0, preSensitiveRes.optInt("stoppedAtIndex"))

        // B) User switches to another app mid-batch (after 2 taps)
        val switchSvc = FakeControlService()
        switchSvc.onBeforeGesture = { idx ->
            if (idx == 1) switchSvc.foregroundPkg = "com.other.launcher"
        }
        val switchRes = switchSvc.executeActionBatch(fiveTaps, delayFn = {})
        assertFalse(switchRes.optBoolean("ok"))
        assertTrue(switchRes.optBoolean("abortedByUserAppSwitch"))
        assertTrue(switchRes.optBoolean("partial"))
        assertEquals(2, switchRes.optInt("executedCount"))
        assertEquals(2, switchRes.optInt("stoppedAtIndex"))

        // C) Display rotates mid-batch (portrait -> landscape)
        val rotateSvc = FakeControlService()
        rotateSvc.onBeforeGesture = { idx ->
            if (idx == 0) {
                rotateSvc.metrics = LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 2400,
                    heightPx = 1080,
                    densityDpi = 420,
                    rotationDegrees = 90,
                    orientation = LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
                )
            }
        }
        val rotateRes = rotateSvc.executeActionBatch(fiveTaps, delayFn = {})
        assertFalse(rotateRes.optBoolean("ok"))
        assertTrue(rotateRes.optBoolean("orientationMismatch"))
        assertEquals(1, rotateRes.optInt("executedCount"))
        assertEquals(1, rotateRes.optInt("stoppedAtIndex"))

        // D) OS persistently rejects gesture starting at index 2 (blocks both initial attempt & single retry)
        val rejectSvc = FakeControlService(gestureHandler = { idx, _ -> idx < 2 })
        val rejectRes = rejectSvc.executeActionBatch(fiveTaps, delayFn = {})
        assertFalse(rejectRes.optBoolean("ok"))
        assertTrue(rejectRes.optBoolean("partial"))
        assertEquals(2, rejectRes.optInt("executedCount"))
        assertEquals(2, rejectRes.optInt("stoppedAtIndex"))
        assertTrue(rejectRes.getJSONArray("stepErrors").length() == 1)

        // E) Sensitive screen appears mid-batch
        val midSensSvc = FakeControlService()
        midSensSvc.onBeforeGesture = { idx ->
            if (idx == 0) midSensSvc.foregroundPkg = "com.mandiri.bankapp"
        }
        val midSensRes = midSensSvc.executeActionBatch(fiveTaps, delayFn = {})
        assertFalse(midSensRes.optBoolean("ok"))
        assertTrue(midSensRes.optBoolean("abortedBySensitiveScreen"))
        assertEquals(1, midSensRes.optInt("executedCount"))

        // F) Coroutine cancellation stops batch promptly
        val cancelSvc = FakeControlService()
        val counter = AtomicInteger(0)
        var cancelledCaught = false
        val job = launch {
            try {
                cancelSvc.executeActionBatch(
                    actionsRaw = fiveTaps,
                    delayFn = {
                        if (counter.incrementAndGet() >= 2) throw CancellationException("User cancelled")
                    },
                )
            } catch (_: CancellationException) {
                cancelledCaught = true
            }
        }
        job.join()
        assertTrue(cancelledCaught)
        assertTrue(cancelSvc.dispatchedGestures.size <= 2)
    }

    @Test
    fun `drawStrokes clamps inside target_region, chunks long strokes continuously, and handles smooth vs sharp`() = runBlocking {
        val svc = FakeControlService(
            metrics = LiveDisplayGeometry.RealDisplayMetrics(1000, 2000, 400),
            frameDims = 500 to 1000,
        )
        val longPoints = JSONArray()
        for (i in 0 until 50) {
            // Intentionally include out-of-range coordinates (-100, 1200) to prove region clamping
            val x = if (i == 0) -100 else if (i == 49) 1200 else (i * 20)
            val y = if (i == 0) -50 else if (i == 49) 1300 else (200 + (i % 10) * 50)
            longPoints.put(JSONArray().put(x).put(y))
        }
        val strokes = JSONArray()
            .put(JSONObject().put("points", longPoints).put("duration_ms", 2_600))
            .put(JSONArray().put(JSONArray().put(500).put(500))) // dot stroke

        val region = JSONObject()
            .put("left", 100)
            .put("top", 200)
            .put("right", 900)
            .put("bottom", 700)
            .put("coord_space", "normalized")

        val res = svc.drawStrokes(
            strokesRaw = strokes,
            targetRegionObj = region,
            smooth = true,
            delayFn = {},
        )
        assertTrue(res.optBoolean("ok"))
        assertEquals(2, res.optInt("strokesCompleted"))
        assertEquals(2, res.optInt("totalStrokes"))
        assertFalse(res.optBoolean("snapped"))
        assertTrue("Long stroke should produce multiple chunks", res.optInt("chunksDispatched") >= 4)

        // Every dispatched gesture point must stay strictly inside region px (100..900, 400..1400)
        val regionPx = res.getJSONObject("targetRegionPx")
        assertEquals(100, regionPx.getInt("left"))
        assertEquals(400, regionPx.getInt("top"))
        assertEquals(900, regionPx.getInt("right"))
        assertEquals(1400, regionPx.getInt("bottom"))
        for (g in svc.dispatchedGestures) {
            val st = g.getStroke(0)
            val pts = Shadows.shadowOf(st.path).points
            assertTrue("Expected non-empty path points", pts.isNotEmpty())
            for (pt in pts) {
                assertTrue("X=${pt.x} outside region", pt.x in 99f..902f)
                assertTrue("Y=${pt.y} outside region", pt.y in 399f..1402f)
            }
        }
        // First chunk must chain via willContinue=true; last chunk of stroke 0 must close with false.
        assertTrue(svc.dispatchedGestures[0].getStroke(0).willContinue())
        assertFalse(svc.dispatchedGestures.last().getStroke(0).willContinue())
    }

    @Test
    fun `drawStrokes aborts safely on sensitive screen, app switch, orientation change, gesture cancel, and invalid region`() = runBlocking {
        val twoStrokes = JSONArray()
            .put(JSONArray().put(JSONArray().put(100).put(100)).put(JSONArray().put(800).put(100)))
            .put(JSONArray().put(JSONArray().put(100).put(300)).put(JSONArray().put(800).put(300)))

        // Invalid region
        val invSvc = FakeControlService()
        val invRes = invSvc.drawStrokes(
            twoStrokes,
            targetRegionObj = JSONObject().put("left", 500).put("top", 200).put("right", 200).put("bottom", 600),
            delayFn = {},
        )
        assertFalse(invRes.optBoolean("ok"))
        assertEquals(0, invSvc.dispatchedGestures.size)

        // Missing frame dimensions for frame_pixel
        val missingFrameSvc = FakeControlService(frameDims = 0 to 0)
        val missingFrameRes = missingFrameSvc.drawStrokes(twoStrokes, coordSpace = "frame_pixel", delayFn = {})
        assertFalse(missingFrameRes.optBoolean("ok"))
        assertTrue(missingFrameRes.optBoolean("frameDimensionsMissing"))

        // Sensitive app before start
        val sensSvc = FakeControlService(foregroundPkg = "com.wallet.passwordmanager")
        val sensRes = sensSvc.drawStrokes(twoStrokes, delayFn = {})
        assertFalse(sensRes.optBoolean("ok"))
        assertTrue(sensRes.optBoolean("abortedBySensitiveScreen"))
        assertEquals(0, sensRes.optInt("strokesCompleted"))

        // App switch before second stroke
        val switchSvc = FakeControlService()
        switchSvc.onBeforeGesture = { idx ->
            if (idx == 0) switchSvc.foregroundPkg = "com.user.switched"
        }
        val switchRes = switchSvc.drawStrokes(twoStrokes, delayFn = {})
        assertFalse(switchRes.optBoolean("ok"))
        assertTrue(switchRes.optBoolean("abortedByUserAppSwitch"))
        assertTrue(switchRes.optBoolean("partial"))
        assertEquals(1, switchRes.optInt("strokesCompleted"))
        assertEquals(1, switchRes.optInt("stoppedAtStrokeIndex"))

        // Orientation change before second stroke
        val rotSvc = FakeControlService()
        rotSvc.onBeforeGesture = { idx ->
            if (idx == 0) {
                rotSvc.metrics = LiveDisplayGeometry.RealDisplayMetrics(
                    2400, 1080, 420, 90, LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
                )
            }
        }
        val rotRes = rotSvc.drawStrokes(twoStrokes, delayFn = {})
        assertFalse(rotRes.optBoolean("ok"))
        assertTrue(rotRes.optBoolean("orientationMismatch"))
        assertEquals(1, rotRes.optInt("strokesCompleted"))

        // OS rejects gesture on stroke 1
        val cancelSvc = FakeControlService(gestureHandler = { idx, _ -> idx == 0 })
        val cancelRes = cancelSvc.drawStrokes(twoStrokes, delayFn = {})
        assertFalse(cancelRes.optBoolean("ok"))
        assertTrue(cancelRes.optBoolean("partial"))
        assertEquals(1, cancelRes.optInt("strokesCompleted"))
        assertEquals(1, cancelRes.optInt("stoppedAtStrokeIndex"))
        assertEquals(0, cancelRes.optInt("stoppedAtChunkIndex"))
    }

    // -------------------------------------------------------------------------
    // 4. Orchestrator Dispatch (Both JSONArray/Object & *_json String Wire Forms)
    // -------------------------------------------------------------------------

    @Test
    fun `LiveHarnessOrchestrator dispatches tap_screen snap_to_node, execute_action_batch, and draw_strokes`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val svc = FakeControlService(
            clickableCandidates = listOf(
                LiveGeometryGuard.ClickableCandidate(rect = Rect(480, 480, 520, 520), label = "Btn"),
            ),
        )
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true).put("apps", JSONArray())) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1) tap_screen with snap_to_node=false hits exact pixel (490, 490)
        val tapRes = orchestrator.executeStep(
            name = LiveToolNames.TAP_SCREEN,
            argsJson = JSONObject()
                .put("px", 490)
                .put("py", 490)
                .put("coord_space", "pixel")
                .put("snap_to_node", false)
                .toString(),
        )
        assertTrue(tapRes.result.responseJson.optBoolean("ok"))
        assertFalse(tapRes.result.responseJson.optBoolean("snapped"))
        assertFalse(tapRes.result.responseJson.optBoolean("snapToNode"))

        // 2) execute_action_batch via actions_json STRING (Gemini Live protocol wire format)
        val batchStrRes = orchestrator.executeStep(
            name = LiveToolNames.EXECUTE_ACTION_BATCH,
            argsJson = JSONObject()
                .put(
                    "actions_json",
                    JSONArray()
                        .put(JSONObject().put("type", "tap").put("x", 200).put("y", 300))
                        .put(JSONObject().put("type", "tap").put("x", 400).put("y", 300))
                        .toString(),
                )
                .put("default_delay_ms", 0)
                .toString(),
        )
        assertTrue(batchStrRes.result.responseJson.optBoolean("ok"))
        assertEquals(2, batchStrRes.result.responseJson.optInt("executedCount"))

        // 3) execute_action_batch with malformed JSON returns honest ok=false
        val badBatchRes = orchestrator.executeStep(
            name = LiveToolNames.EXECUTE_ACTION_BATCH,
            argsJson = JSONObject().put("actions_json", "{not-an-array").toString(),
        )
        assertFalse(badBatchRes.result.responseJson.optBoolean("ok"))

        // 4) draw_strokes via strokes_json + target_region_json STRINGs
        val drawStrRes = orchestrator.executeStep(
            name = LiveToolNames.DRAW_STROKES,
            argsJson = JSONObject()
                .put(
                    "strokes_json",
                    JSONArray()
                        .put(JSONArray().put(JSONArray().put(100).put(100)).put(JSONArray().put(900).put(900)))
                        .toString(),
                )
                .put(
                    "target_region_json",
                    JSONObject().put("left", 100).put("top", 200).put("right", 900).put("bottom", 800).toString(),
                )
                .put("pause_between_strokes_ms", 0)
                .put("smooth", false)
                .toString(),
        )
        assertTrue(drawStrRes.result.responseJson.optBoolean("ok"))
        assertEquals(1, drawStrRes.result.responseJson.optInt("strokesCompleted"))

        // 5) draw_strokes with malformed target_region_json fails honestly instead of silently dropping region
        val badRegionRes = orchestrator.executeStep(
            name = LiveToolNames.DRAW_STROKES,
            argsJson = JSONObject()
                .put("strokes_json", "[[[100,100],[200,200]]]")
                .put("target_region_json", "INVALID_JSON")
                .toString(),
        )
        assertFalse(badRegionRes.result.responseJson.optBoolean("ok"))
        assertTrue(badRegionRes.result.responseJson.optString("error").contains("target_region_json"))

        // 6) draw_strokes with native JSONArray/JSONObject (UI Navigator planner format)
        val drawObjRes = orchestrator.executeStep(
            name = LiveToolNames.DRAW_STROKES,
            argsJson = JSONObject()
                .put(
                    "strokes",
                    JSONArray().put(
                        JSONArray().put(JSONArray().put(200).put(200)).put(JSONArray().put(800).put(200)),
                    ),
                )
                .put(
                    "target_region",
                    JSONObject().put("left", 50).put("top", 150).put("right", 950).put("bottom", 850),
                )
                .toString(),
        )
        assertTrue(drawObjRes.result.responseJson.optBoolean("ok"))
        assertEquals(1, drawObjRes.result.responseJson.optInt("strokesCompleted"))
    }

    // -------------------------------------------------------------------------
    // 5. End-to-End Closed-Loop Sub-Agent Missions (Batch & Freeform Canvas)
    // -------------------------------------------------------------------------

    @Test
    fun `LiveSubAgentEngine emits SPARSE_CUSTOM_SURFACE hint and runs batch and canvas missions in 1 action step`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val svc = FakeControlService(foregroundPkg = "com.example.canvasboard")
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true).put("apps", JSONArray())) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val promptsSeen = mutableListOf<String>()
        var plannerTurn = 0
        val sparseSnapshot = JSONObject()
            .put("ok", true)
            .put("packageName", "com.example.canvasboard")
            .put("screenWidthPx", 1080)
            .put("screenHeightPx", 2400)
            .put("orientation", "portrait")
            .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "Undo").put("clickable", true)))

        val batchRuntime = LiveHarnessRuntime(
            context = ctx,
            accessibilityProvider = { svc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            snapshotProvider = { sparseSnapshot },
            foregroundPackageProvider = { svc.foregroundPkg },
            uiPlanner = { prompt ->
                promptsSeen.add(prompt)
                plannerTurn += 1
                Result.success(
                    when (plannerTurn) {
                        1 -> JSONObject()
                            .put("done", false)
                            .put("tool", "execute_action_batch")
                            .put(
                                "args",
                                JSONObject()
                                    .put("default_delay_ms", 0)
                                    .put(
                                        "actions",
                                        JSONArray()
                                            .put(JSONObject().put("type", "tap").put("x", 200).put("y", 400))
                                            .put(JSONObject().put("type", "tap").put("x", 300).put("y", 400))
                                            .put(JSONObject().put("type", "tap").put("x", 400).put("y", 400)),
                                    ),
                            )
                            .toString()
                        else -> JSONObject()
                            .put("done", true)
                            .put("verification", "3 cell taps executed")
                            .put("summary", "Batch selesai")
                            .toString()
                    },
                )
            },
        )
        val batchMission = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Isi tiga sel pada papan",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = batchRuntime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson -> orchestrator.executeStep(tool, argsJson).result },
        )
        assertTrue(batchMission.responseJson.optBoolean("ok"))
        assertTrue(batchMission.responseJson.optBoolean("completed"))
        assertEquals(1, batchMission.responseJson.optInt("stepsExecuted"))
        assertEquals(3, svc.dispatchedGestures.size)
        assertTrue(promptsSeen[0].contains("SURFACE_HINT: SPARSE_CUSTOM_SURFACE"))
        assertTrue(promptsSeen[0].contains("DYNAMIC STRATEGY ROUTING"))
        assertTrue(promptsSeen[0].contains("execute_action_batch"))
        assertTrue(promptsSeen[0].contains("draw_strokes"))

        // Second mission: FREEFORM_CANVAS draw_strokes in 1 step
        svc.dispatchedGestures.clear()
        var drawTurn = 0
        val drawRuntime = batchRuntime.copy(
            uiPlanner = {
                drawTurn += 1
                Result.success(
                    when (drawTurn) {
                        1 -> JSONObject()
                            .put("done", false)
                            .put("tool", "draw_strokes")
                            .put(
                                "args",
                                JSONObject()
                                    .put("pause_between_strokes_ms", 0)
                                    .put("smooth", false)
                                    .put(
                                        "target_region",
                                        JSONObject().put("left", 100).put("top", 250).put("right", 900).put("bottom", 750),
                                    )
                                    .put(
                                        "strokes",
                                        JSONArray()
                                            .put(
                                                JSONArray()
                                                    .put(JSONArray().put(200).put(800))
                                                    .put(JSONArray().put(500).put(200))
                                                    .put(JSONArray().put(800).put(800)),
                                            )
                                            .put(
                                                JSONArray()
                                                    .put(JSONArray().put(300).put(600))
                                                    .put(JSONArray().put(700).put(600)),
                                            ),
                                    ),
                            )
                            .toString()
                        else -> JSONObject()
                            .put("done", true)
                            .put("verification", "2 stroke bentuk selesai digambar")
                            .put("summary", "Gambar selesai")
                            .toString()
                    },
                )
            },
        )
        val drawMission = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Gambar huruf A sederhana di tengah kanvas",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = drawRuntime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson -> orchestrator.executeStep(tool, argsJson).result },
        )
        assertTrue(drawMission.responseJson.optBoolean("ok"))
        assertTrue(drawMission.responseJson.optBoolean("completed"))
        assertEquals(1, drawMission.responseJson.optInt("stepsExecuted"))
        assertEquals(2, svc.dispatchedGestures.size)
    }
}
