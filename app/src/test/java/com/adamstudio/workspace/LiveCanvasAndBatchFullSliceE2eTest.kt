package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.harness.live.LiveToolNames
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

/**
 * End-to-end confirmation suite validating full vertical slices, cross-protocol schema parity,
 * partial-failure recovery & stale-state cleanup, landscape orientation handling, legacy
 * `tapAt()` compatibility, and zero-hardcoding invariants for the Live Canvas & Batch Harness.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveCanvasAndBatchFullSliceE2eTest {

    private class VerticalSliceControlService(
        var metrics: LiveDisplayGeometry.RealDisplayMetrics = LiveDisplayGeometry.RealDisplayMetrics(
            widthPx = 1080,
            heightPx = 2400,
            densityDpi = 420,
            rotationDegrees = 0,
            orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
        ),
        var frameDims: Pair<Int, Int> = 720 to 1600,
        var foregroundPkg: String = "com.example.anygridgame",
        var clickableCandidates: List<LiveGeometryGuard.ClickableCandidate> = emptyList(),
        var gestureHandler: (attemptIndex: Int, gesture: GestureDescription) -> Boolean = { _, _ -> true },
    ) : LiveDeviceControlService() {

        val gestures = mutableListOf<GestureDescription>()
        val legacyTapAtCalls = mutableListOf<Pair<Double?, Double?>>()
        val tapWithOptionsCalls = mutableListOf<Boolean>()

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics = metrics

        override fun activeFrameDimensions(): Pair<Int, Int> = frameDims

        override fun getCurrentForegroundPackage(): String = foregroundPkg

        override fun collectClickableCandidates(
            screenW: Int,
            screenH: Int,
        ): List<LiveGeometryGuard.ClickableCandidate> = clickableCandidates

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject {
            legacyTapAtCalls.add(px to py)
            return super.tapAt(x, y, px, py, coordSpace, durationMs)
        }

        override suspend fun tapAtWithOptions(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
            snapToNode: Boolean,
        ): JSONObject {
            tapWithOptionsCalls.add(snapToNode)
            return super.tapAtWithOptions(x, y, px, py, coordSpace, durationMs, snapToNode)
        }

        override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
            val idx = gestures.size
            gestures.add(gesture)
            return gestureHandler(idx, gesture)
        }
    }

    private fun buildOrchestrator(svc: LiveDeviceControlService): LiveHarnessOrchestrator {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        return LiveHarnessOrchestrator(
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
    }

    @Before
    fun setUp() {
        LiveDeviceControlBridge.fallbackAppContext = null
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.fallbackAppContext = null
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
    }

    @Test
    fun `Interactions API and Live WebSocket protocols expose identical 53-tool schema including new primitives`() {
        val wsDecls = GeminiLiveProtocol.buildDeviceControlToolsJson()
            .getJSONObject(0)
            .getJSONArray("functionDeclarations")
        val interTools = GeminiLiveInteractionsProtocol.buildToolsJsonArray()

        assertEquals(53, wsDecls.length())
        assertEquals(53, interTools.length())

        val wsNames = (0 until wsDecls.length()).map { wsDecls.getJSONObject(it).getString("name") }.toSet()
        val interNames = (0 until interTools.length()).map { interTools.getJSONObject(it).getString("name") }.toSet()
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, wsNames)
        assertEquals(wsNames, interNames)

        val interByName = (0 until interTools.length()).associate {
            val obj = interTools.getJSONObject(it)
            obj.getString("name") to obj
        }
        val tapProps = interByName.getValue("tap_screen").getJSONObject("parameters").getJSONObject("properties")
        assertEquals("boolean", tapProps.getJSONObject("snap_to_node").getString("type"))

        val batchTool = interByName.getValue("execute_action_batch")
        assertEquals("function", batchTool.getString("type"))
        val batchParams = batchTool.getJSONObject("parameters")
        assertEquals("object", batchParams.getString("type"))
        assertTrue(batchParams.getJSONObject("properties").has("actions_json"))
        assertTrue(batchParams.getJSONArray("required").toString().contains("actions_json"))

        val drawTool = interByName.getValue("draw_strokes")
        val drawParams = drawTool.getJSONObject("parameters")
        assertEquals("object", drawParams.getString("type"))
        assertTrue(drawParams.getJSONObject("properties").has("strokes_json"))
        assertTrue(drawParams.getJSONObject("properties").has("target_region_json"))
        assertTrue(drawParams.getJSONObject("properties").has("smooth"))
        assertTrue(drawParams.getJSONArray("required").toString().contains("strokes_json"))
    }

    @Test
    fun `E2E grid sequence executes 18 unsnapped cell and keypad taps in 1 planning step`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        // Place a distractor clickable button just 6px away from cell 0 to confirm zero snapping in batch mode.
        val svc = VerticalSliceControlService(
            foregroundPkg = "com.example.anygridgame",
            clickableCandidates = listOf(
                LiveGeometryGuard.ClickableCandidate(rect = Rect(148, 490, 210, 560), label = "HintIcon"),
            ),
        )
        val orchestrator = buildOrchestrator(svc)
        val sparseSnapshot = JSONObject()
            .put("ok", true)
            .put("packageName", "com.example.anygridgame")
            .put("screenWidthPx", 1080)
            .put("screenHeightPx", 2400)
            .put("orientation", "portrait")
            .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "Hint").put("clickable", true)))

        val expectedActions = JSONArray()
        for (i in 0 until 9) {
            // Select board cell i, then press keypad digit i+1
            expectedActions.put(JSONObject().put("type", "tap").put("x", 130 + i * 90).put("y", 260 + (i % 3) * 80))
            expectedActions.put(JSONObject().put("type", "tap").put("x", 100 + i * 100).put("y", 820))
        }

        var turn = 0
        val capturedPrompts = mutableListOf<String>()
        val runtime = LiveHarnessRuntime(
            context = ctx,
            accessibilityProvider = { svc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            snapshotProvider = { sparseSnapshot },
            foregroundPackageProvider = { svc.foregroundPkg },
            uiPlanner = { prompt ->
                capturedPrompts.add(prompt)
                turn += 1
                Result.success(
                    when (turn) {
                        1 -> JSONObject()
                            .put("done", false)
                            .put("tool", "execute_action_batch")
                            .put(
                                "args",
                                JSONObject()
                                    .put("coord_space", "normalized")
                                    .put("default_delay_ms", 0)
                                    .put("snap_to_node", false)
                                    .put("actions", expectedActions),
                            )
                            .toString()
                        else -> JSONObject()
                            .put("done", true)
                            .put("verification", "9 pairs of cell+digit taps visible on board")
                            .put("summary", "18 tap papan selesai")
                            .toString()
                    },
                )
            },
        )

        val result = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Isi 9 sel berurutan pada papan permainan",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson -> orchestrator.executeStep(tool, argsJson).result },
        )

        assertTrue(result.responseJson.optBoolean("ok"))
        assertTrue(result.responseJson.optBoolean("completed"))
        assertEquals(1, result.responseJson.optInt("stepsExecuted"))
        assertEquals(18, svc.gestures.size)
        assertTrue(capturedPrompts[0].contains("SURFACE_HINT: SPARSE_CUSTOM_SURFACE"))
        // Verify first tap hit exact normalized (130, 260) on 1080x2400 -> (140, 624), unsnapped.
        val firstPt = Shadows.shadowOf(svc.gestures[0].getStroke(0).path).points[0]
        assertEquals(140f, firstPt.x, 1.5f)
        assertEquals(624f, firstPt.y, 1.5f)
    }

    @Test
    fun `E2E multi-stroke house sketch stays strictly inside drawable canvas region excluding toolbar and palette`() = runBlocking {
        val svc = VerticalSliceControlService(
            metrics = LiveDisplayGeometry.RealDisplayMetrics(1000, 2000, 400),
            frameDims = 500 to 1000,
            foregroundPkg = "com.example.anydrawapp",
        )
        val orchestrator = buildOrchestrator(svc)
        // Toolbar occupies y=0..180 (0..360px), palette occupies y=860..1000 (1720..2000px).
        val targetRegion = JSONObject()
            .put("left", 50)
            .put("top", 180)
            .put("right", 950)
            .put("bottom", 860)
            .put("coord_space", "normalized")

        // Intentionally push a roof apex slightly above 0 (-120) and floor below 1000 (1150) to verify clamping.
        val houseStrokes = JSONArray()
            .put(JSONArray().put(JSONArray().put(200).put(500)).put(JSONArray().put(800).put(500)).put(JSONArray().put(800).put(1150)).put(JSONArray().put(200).put(1150)).put(JSONArray().put(200).put(500))) // walls
            .put(JSONArray().put(JSONArray().put(150).put(500)).put(JSONArray().put(500).put(-120)).put(JSONArray().put(850).put(500))) // roof
            .put(JSONArray().put(JSONArray().put(430).put(1000)).put(JSONArray().put(430).put(700)).put(JSONArray().put(570).put(700)).put(JSONArray().put(570).put(1000))) // door
            .put(JSONArray().put(JSONArray().put(260).put(620)).put(JSONArray().put(360).put(620)).put(JSONArray().put(360).put(720)).put(JSONArray().put(260).put(720)).put(JSONArray().put(260).put(620))) // window
            .put(JSONArray().put(JSONArray().put(540).put(860))) // doorknob dot

        val out = orchestrator.executeStep(
            name = LiveToolNames.DRAW_STROKES,
            argsJson = JSONObject()
                .put("strokes_json", houseStrokes.toString())
                .put("target_region_json", targetRegion.toString())
                .put("pause_between_strokes_ms", 0)
                .put("smooth", false)
                .toString(),
        ).result.responseJson

        assertTrue(out.optBoolean("ok"))
        assertEquals(5, out.optInt("strokesCompleted"))
        assertEquals(5, out.optInt("totalStrokes"))
        assertFalse(out.optBoolean("snapped"))
        assertEquals(5, svc.gestures.size)

        // Check every vertex across all 5 strokes stays strictly within [50..950] x [360..1720] px.
        for ((sIdx, g) in svc.gestures.withIndex()) {
            val pts = Shadows.shadowOf(g.getStroke(0).path).points
            assertTrue("Stroke $sIdx must emit points", pts.isNotEmpty())
            for (pt in pts) {
                assertTrue("Stroke $sIdx x=${pt.x} spilled outside canvas width", pt.x in 49f..952f)
                assertTrue("Stroke $sIdx y=${pt.y} spilled onto toolbar/palette", pt.y in 359f..1722f)
            }
        }
    }

    @Test
    fun `E2E partial failure recovery records exact stoppedAtIndex and leaves zero stale error state on next run`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var failGestureAt = true
        val svc = VerticalSliceControlService(
            foregroundPkg = "com.example.puzzleapp",
            gestureHandler = { attemptIdx, _ ->
                // Fail tap #2 (both attempt #2 and its single retry #3) only during the first batch call.
                if (failGestureAt && (attemptIdx == 2 || attemptIdx == 3)) false else true
            },
        )
        val orchestrator = buildOrchestrator(svc)
        val batch1 = JSONArray()
            .put(JSONObject().put("type", "tap").put("x", 100).put("y", 200))
            .put(JSONObject().put("type", "tap").put("x", 200).put("y", 200))
            .put(JSONObject().put("type", "tap").put("x", 300).put("y", 200))
            .put(JSONObject().put("type", "tap").put("x", 400).put("y", 200))
        val batch2Remaining = JSONArray()
            .put(JSONObject().put("type", "tap").put("x", 300).put("y", 200))
            .put(JSONObject().put("type", "tap").put("x", 400).put("y", 200))

        var turn = 0
        val runtime = LiveHarnessRuntime(
            context = ctx,
            accessibilityProvider = { svc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            snapshotProvider = {
                JSONObject()
                    .put("ok", true)
                    .put("packageName", "com.example.puzzleapp")
                    .put("screenWidthPx", 1080)
                    .put("screenHeightPx", 2400)
                    .put("elements", JSONArray())
            },
            foregroundPackageProvider = { svc.foregroundPkg },
            uiPlanner = {
                turn += 1
                if (turn == 2) failGestureAt = false
                Result.success(
                    when (turn) {
                        1 -> JSONObject().put("done", false).put("tool", "execute_action_batch")
                            .put("args", JSONObject().put("default_delay_ms", 0).put("actions", batch1)).toString()
                        2 -> JSONObject().put("done", false).put("tool", "execute_action_batch")
                            .put("args", JSONObject().put("default_delay_ms", 0).put("actions", batch2Remaining)).toString()
                        else -> JSONObject().put("done", true).put("verification", "All 4 taps completed").put("summary", "Selesai").toString()
                    },
                )
            },
        )

        val mission = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Ketuk 4 sel secara berurutan",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson -> orchestrator.executeStep(tool, argsJson).result },
        )
        assertTrue(mission.responseJson.optBoolean("ok"))
        assertTrue(mission.responseJson.optBoolean("completed"))

        val history = mission.responseJson.getJSONArray("history")
        assertEquals(2, history.length())
        // First batch honestly reports partial failure at index 2
        val h0 = history.getJSONObject(0)
        assertFalse(h0.optBoolean("ok"))
        assertEquals(2, h0.optInt("executedCount"))
        assertEquals(4, h0.optInt("totalCount"))
        assertEquals(2, h0.optInt("stoppedAtIndex"))
        // Second batch succeeds cleanly with no stale stoppedAtIndex / error leaked
        val h1 = history.getJSONObject(1)
        assertTrue(h1.optBoolean("ok"))
        assertEquals(2, h1.optInt("executedCount"))
        assertEquals(2, h1.optInt("totalCount"))
        assertFalse(h1.has("stoppedAtIndex"))
        assertFalse(h1.has("error"))

        // Subsequent direct draw_strokes call must also return clean flags without stale state
        val cleanDraw = svc.drawStrokes(
            strokesRaw = JSONArray().put(JSONArray().put(JSONArray().put(100).put(100)).put(JSONArray().put(300).put(300))),
            delayFn = {},
        )
        assertTrue(cleanDraw.optBoolean("ok"))
        assertFalse(cleanDraw.optBoolean("partial"))
        assertFalse(cleanDraw.optBoolean("abortedBySensitiveScreen"))
        assertFalse(cleanDraw.optBoolean("abortedByUserAppSwitch"))
        assertFalse(cleanDraw.optBoolean("orientationMismatch"))
        assertFalse(cleanDraw.has("stoppedAtStrokeIndex"))
        assertFalse(cleanDraw.has("error"))
    }

    @Test
    fun `E2E landscape orientation maps coordinates cleanly and rejects mismatched portrait frame_pixel`() = runBlocking {
        val svc = VerticalSliceControlService(
            metrics = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 2400,
                heightPx = 1080,
                densityDpi = 420,
                rotationDegrees = 90,
                orientation = LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
            ),
            frameDims = 1600 to 720,
        )
        val okRes = svc.drawStrokes(
            strokesRaw = JSONArray().put(
                JSONArray().put(JSONArray().put(0).put(0)).put(JSONArray().put(1000).put(1000)),
            ),
            targetRegionObj = JSONObject().put("left", 100).put("top", 100).put("right", 900).put("bottom", 900),
            delayFn = {},
        )
        assertTrue(okRes.optBoolean("ok"))
        assertEquals("landscape", okRes.optString("orientation"))
        val regionPx = okRes.getJSONObject("targetRegionPx")
        assertEquals(240, regionPx.getInt("left"))
        assertEquals(2160, regionPx.getInt("right"))
        assertEquals(108, regionPx.getInt("top"))
        assertEquals(972, regionPx.getInt("bottom"))

        // Switch frame dimensions to portrait while device is landscape -> must refuse frame_pixel cleanly
        svc.frameDims = 720 to 1600
        val mismatchRes = svc.drawStrokes(
            strokesRaw = JSONArray().put(
                JSONArray().put(JSONArray().put(100).put(100)).put(JSONArray().put(500).put(500)),
            ),
            coordSpace = "frame_pixel",
            delayFn = {},
        )
        assertFalse(mismatchRes.optBoolean("ok"))
        assertTrue(mismatchRes.optBoolean("orientationMismatch"))
        assertEquals(0, mismatchRes.optInt("strokesCompleted"))
    }

    @Test
    fun `orchestrator keeps legacy tapAt path when snap_to_node is omitted and routes tapAtWithOptions when false`() = runBlocking {
        val svc = VerticalSliceControlService()
        val orchestrator = buildOrchestrator(svc)

        val omittedRes = orchestrator.executeStep(
            name = LiveToolNames.TAP_SCREEN,
            argsJson = JSONObject().put("px", 300).put("py", 500).put("coord_space", "pixel").toString(),
        )
        assertTrue(omittedRes.result.responseJson.optBoolean("ok"))
        assertEquals(1, svc.legacyTapAtCalls.size)

        val explicitFalseRes = orchestrator.executeStep(
            name = LiveToolNames.TAP_SCREEN,
            argsJson = JSONObject()
                .put("px", 310)
                .put("py", 510)
                .put("coord_space", "pixel")
                .put("snap_to_node", false)
                .toString(),
        )
        assertTrue(explicitFalseRes.result.responseJson.optBoolean("ok"))
        assertEquals(1, svc.legacyTapAtCalls.size) // unchanged!
        assertTrue(svc.tapWithOptionsCalls.contains(false))
    }

    @Test
    fun `empty accessibility tree uses visual fallback and requests fresh frame after batch and draw actions`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                    rotationDegrees = 0,
                    orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
                )

            override fun getCurrentForegroundPackage(): String = "com.example.customgpuapp"

            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", false)
                .put("elementCount", 0)
                .put("elements", JSONArray())
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("orientation", LiveDisplayGeometry.ORIENTATION_PORTRAIT)
                .put("rotationDegrees", 0)
                .put("error", "Pohon Aksesibilitas kosong (0 node); gunakan tangkapan layar visual.")
        }

        val fakeFrame = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val freshFrameCalls = mutableListOf<Long>()
        val capturedPrompts = mutableListOf<String>()
        var frameSeq = 10L
        var planStep = 0

        val runtime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { svc },
            foregroundPackageProvider = { "com.example.customgpuapp" },
            latestFrameJpegProvider = { fakeFrame },
            requestImmediateFrame = {},
            frameSeqProvider = { frameSeq },
            freshFrameProvider = { afterSeq, _, _, _ ->
                freshFrameCalls.add(afterSeq)
                frameSeq += 1
                fakeFrame
            },
            settleDelayFn = {},
            uiPlannerWithImage = { prompt, img ->
                capturedPrompts.add(prompt)
                assertTrue("Expected visual frame even when dump.ok=false", img != null && img.isNotEmpty())
                planStep += 1
                when (planStep) {
                    1 -> Result.success(
                        JSONObject()
                            .put("done", false)
                            .put("summary", "Batch fill board")
                            .put("tool", "execute_action_batch")
                            .put(
                                "args",
                                JSONObject()
                                    .put("coord_space", "normalized")
                                    .put("snap_to_node", false)
                                    .put(
                                        "actions_json",
                                        JSONArray()
                                            .put(JSONObject().put("type", "tap").put("x", 300).put("y", 400))
                                            .toString(),
                                    ),
                            )
                            .toString(),
                    )
                    2 -> Result.success(
                        JSONObject()
                            .put("done", false)
                            .put("summary", "Draw sketch")
                            .put("tool", "draw_strokes")
                            .put(
                                "args",
                                JSONObject()
                                    .put("coord_space", "normalized")
                                    .put(
                                        "strokes_json",
                                        JSONArray()
                                            .put(JSONArray().put(JSONArray(listOf(200, 200))).put(JSONArray(listOf(600, 600))))
                                            .toString(),
                                    ),
                            )
                            .toString(),
                    )
                    else -> Result.success(
                        JSONObject()
                            .put("done", true)
                            .put("verification", "Batch dan goresan terlihat selesai di layar")
                            .put("summary", "Selesai")
                            .toString(),
                    )
                }
            },
        )

        val result = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Selesaikan papan dan gambar garis",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = runtime,
            openAppHandler = { error("Should not open app") },
            executeStepFn = { toolName, argsJson ->
                val args = JSONObject(argsJson)
                when (toolName) {
                    "execute_action_batch" -> LiveActionExecutionResult(
                        summaryLabel = "Batch 1/1",
                        responseJson = JSONObject()
                            .put("ok", true)
                            .put("executedCount", 1)
                            .put("totalCount", 1),
                    )
                    "draw_strokes" -> LiveActionExecutionResult(
                        summaryLabel = "Draw 1/1",
                        responseJson = JSONObject()
                            .put("ok", true)
                            .put("strokesCompleted", 1)
                            .put("totalStrokes", 1)
                            .put("argsSeen", args.optString("coord_space")),
                    )
                    else -> LiveActionExecutionResult(
                        summaryLabel = "Unexpected $toolName",
                        responseJson = JSONObject().put("ok", false),
                    )
                }
            },
        )

        assertTrue("Mission should complete cleanly on empty accessibility tree", result.responseJson.optBoolean("completed"))
        assertEquals(3, capturedPrompts.size)
        assertTrue(capturedPrompts[0].contains("VISUAL_ONLY_FALLBACK"))
        assertTrue(capturedPrompts[0].contains("SURFACE_HINT: SPARSE_CUSTOM_SURFACE"))
        assertTrue(capturedPrompts[0].contains("AUTHORIZED USER-REQUESTED EXECUTION"))
        assertTrue(
            "Expected freshFrameProvider to be requested after BOTH execute_action_batch and draw_strokes, got $freshFrameCalls",
            freshFrameCalls.size >= 2,
        )
        assertTrue(LiveSubAgentEngine.BATCH_OR_CANVAS_MAX_TOKENS >= 2_048)
    }

    @Test
    fun `zero-hardcode invariant holds across LiveCanvasAndBatchPlanner and autonomous_harness template`() {
        val forbiddenTerms = listOf("sudoku", "unity", "ibispaint", "sketchbook", "procreate", "chess", "2048")
        val plannerFile = File("src/main/java/com/adamstudio/workspace/harness/live/LiveCanvasAndBatchPlanner.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/harness/live/LiveCanvasAndBatchPlanner.kt")
        val autonomousFile = File("src/main/resources/templates/live/autonomous_harness.tpl")
            .takeIf { it.exists() }
            ?: File("app/src/main/resources/templates/live/autonomous_harness.tpl")
        val defaultSysFile = File("src/main/resources/templates/live/default_system_instruction.tpl")
            .takeIf { it.exists() }
            ?: File("app/src/main/resources/templates/live/default_system_instruction.tpl")

        assertTrue("Planner file missing", plannerFile.exists())
        assertTrue("Autonomous harness template missing", autonomousFile.exists())
        assertTrue("Default system instruction template missing", defaultSysFile.exists())

        val autonomousText = autonomousFile.readText()
        val defaultSysText = defaultSysFile.readText()

        assertTrue("default_system_instruction.tpl must mention execute_action_batch", defaultSysText.contains("execute_action_batch"))
        assertTrue("default_system_instruction.tpl must mention draw_strokes", defaultSysText.contains("draw_strokes"))
        assertTrue("default_system_instruction.tpl must mention snap_to_node=false", defaultSysText.contains("snap_to_node=false"))
        assertTrue("default_system_instruction.tpl must forbid refusing benign games/puzzles", defaultSysText.contains("DILARANG menolak"))
        assertTrue("autonomous_harness.tpl must include benign task non-refusal rule", autonomousText.contains("NO LECTURING OR FALSE REFUSALS"))

        val combined = (plannerFile.readText() + "\n" + autonomousText + "\n" + defaultSysText).lowercase()
        for (term in forbiddenTerms) {
            assertFalse("Found hardcoded app/game/engine term '$term' in harness files", combined.contains(term))
        }
    }
}
