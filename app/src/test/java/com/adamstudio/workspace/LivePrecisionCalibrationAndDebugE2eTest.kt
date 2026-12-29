package com.adamstudio.workspace

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveCoordinateLogEntry
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LivePrecisionCalibrationAndDebugE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveDeviceControlBridge.setDebugCrosshairEnabled(false)
        LiveDeviceControlBridge.updateCursorOverlayOrigin(0, 0)
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    @Test
    fun `buildOverlayParams sets FLAG_LAYOUT_NO_LIMITS and fitInsetsTypes zero on API 30 plus`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = LiveCursorOverlayController(app, isAccessibilityServiceContext = false)

        val params = controller.buildOverlayParamsForTest(
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            alphaValue = 1.0f,
        )
        assertTrue(
            "Expected FLAG_LAYOUT_NO_LIMITS",
            (params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0,
        )
        assertTrue(
            "Expected FLAG_LAYOUT_IN_SCREEN",
            (params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0,
        )
        assertEquals(0, params.fitInsetsTypes)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            params.layoutInDisplayCutoutMode,
        )
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `overlay origin compensation translates canvas by negative status bar offset and emits recalibration`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        LiveBalGuard.canDrawOverlaysOverride = { true }
        val controller = LiveCursorOverlayController(app, isAccessibilityServiceContext = false)
        var simulatedOrigin = 0 to 88
        val observedOrigins = mutableListOf<Pair<Int, Int>>()
        controller.addViewOverrideForTest = { _, _, _ -> }
        controller.windowOriginOverrideForTest = { simulatedOrigin }
        controller.onOverlayOriginChanged = { ox, oy -> observedOrigins.add(ox to oy) }
        controller.debugCrosshairEnabled = true
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Expected fallback overlay to attach", controller.isOverlayAttached())

        // Render onto a real Canvas/Bitmap and verify exact translation offset is applied & restored.
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        controller.showTargetDebugOverlay(px = 540f, py = 600f, targetRect = Rect(500, 560, 580, 640), label = "540,600")
        shadowOf(Looper.getMainLooper()).idle()
        controller.renderOverlayToCanvasForTest(canvas, 1080, 2400)

        assertEquals(0 to 88, controller.getLastCanvasOriginForTest())
        assertTrue(observedOrigins.contains(0 to 88))

        // Verify crosshair red dot or arrow pixel lands at canvas-local y = 600 - 88 = 512 (NOT 600).
        val compensatedPixel = bmp.getPixel(540, 512)
        val uncompensatedPixel = bmp.getPixel(540, 600)
        assertTrue("Expected drawn pixel at compensated y=512", compensatedPixel != 0)
        assertEquals("Expected nothing at raw y=600 when originY=88", 0, uncompensatedPixel)

        // Recalibrate after simulated orientation/cutout change.
        simulatedOrigin = 44 to 0
        val recalibrated = controller.recalibrate()
        assertEquals(44 to 0, recalibrated)
        assertEquals(44 to 0, controller.getLastCanvasOriginForTest())
        bmp.recycle()
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `showScreenAnnotation scales frame_pixel with activeFrameDimensions and rejects orientation mismatch`() = runBlocking {
        LiveDeviceControlBridge.fallbackAppContext = ApplicationProvider.getApplicationContext<Application>()
        var fakeFrameW = 540
        var fakeFrameH = 1200
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )

            override fun activeFrameDimensions(): Pair<Int, Int> = fakeFrameW to fakeFrameH
        }

        // Frame 540x1200 scaled to real display 1080x2400 => (270, 600) -> (540, 1200).
        val okRes = fakeSvc.showScreenAnnotation(
            style = "circle",
            xNorm = 270.0,
            yNorm = 600.0,
            coordSpace = "frame_pixel",
            label = "Tombol Kirim",
        )
        assertTrue("Expected ok=true for matching portrait frame: $okRes", okRes.optBoolean("ok"))
        assertEquals(540, okRes.optInt("px"))
        assertEquals(1200, okRes.optInt("py"))

        // Rotate frame to landscape (1200x540) while display is still portrait (1080x2400) -> must reject!
        fakeFrameW = 1200
        fakeFrameH = 540
        val mismatchRes = fakeSvc.showScreenAnnotation(
            style = "box",
            xNorm = 600.0,
            yNorm = 270.0,
            coordSpace = "frame_pixel",
            label = "Salah Orientasi",
        )
        assertFalse(mismatchRes.optBoolean("ok"))
        assertTrue(mismatchRes.optBoolean("orientationMismatch"))
    }

    @Test
    fun `tapAt doubleTapAt and dragGestureCalibrated reject frameOrientationMismatch honestly`() = runBlocking {
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )

            override fun activeFrameDimensions(): Pair<Int, Int> = 1200 to 540 // landscape vs portrait
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                error("Gesture must NOT be dispatched on orientation mismatch!")
            }
        }

        val tapRes = fakeSvc.tapAt(x = 600.0, y = 270.0, coordSpace = "frame_pixel")
        assertFalse(tapRes.optBoolean("ok"))
        assertTrue(tapRes.optBoolean("orientationMismatch"))

        val dtRes = fakeSvc.doubleTapAt(x = 600.0, y = 270.0, coordSpace = "frame_pixel")
        assertFalse(dtRes.optBoolean("ok"))
        assertTrue(dtRes.optBoolean("orientationMismatch"))

        val dragRes = fakeSvc.dragGestureCalibrated(
            startX = 200.0,
            startY = 200.0,
            endX = 900.0,
            endY = 200.0,
            coordSpace = "frame_pixel",
        )
        assertFalse(dragRes.optBoolean("ok"))
        assertTrue(dragRes.optBoolean("orientationMismatch"))
    }

    @Test
    fun `snapPointToNearbyClickable snaps off-by-18px visual taps and skips full-screen containers and ambiguous ties`() {
        val screenW = 1080
        val screenH = 2400
        val sendBtn = LiveGeometryGuard.ClickableCandidate(Rect(400, 1000, 600, 1100), "Kirim")
        val fullBg = LiveGeometryGuard.ClickableCandidate(Rect(0, 0, 1080, 2400), "RootBG")

        // 18px below button bottom edge (1100 -> 1118): snaps cleanly to center (500, 1050).
        val snapped = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 500,
            py = 1118,
            candidates = listOf(fullBg, sendBtn),
            screenW = screenW,
            screenH = screenH,
            maxSnapRadiusPx = 32,
        )
        assertTrue(snapped.snapped)
        assertEquals(500, snapped.px)
        assertEquals(1050, snapped.py)
        assertEquals(0, snapped.dx)
        assertEquals(-68, snapped.dy)
        assertEquals("Kirim", snapped.label)

        // Already inside button: preserve exact pixel coords, do NOT yank.
        val inside = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 420,
            py = 1020,
            candidates = listOf(sendBtn),
            screenW = screenW,
            screenH = screenH,
            maxSnapRadiusPx = 32,
        )
        assertFalse(inside.snapped)
        assertEquals(420, inside.px)
        assertEquals(1020, inside.py)
        assertEquals("Kirim", inside.label)

        // Ambiguous tie: two buttons equidistant (10px away on left and right) -> MUST NOT snap!
        val leftBtn = LiveGeometryGuard.ClickableCandidate(Rect(200, 1000, 400, 1100), "Batal")
        val rightBtn = LiveGeometryGuard.ClickableCandidate(Rect(420, 1000, 620, 1100), "OK")
        val tied = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 410,
            py = 1050,
            candidates = listOf(leftBtn, rightBtn),
            screenW = screenW,
            screenH = screenH,
            maxSnapRadiusPx = 32,
        )
        assertFalse(tied.snapped)
        assertEquals(410, tied.px)
        assertEquals(1050, tied.py)
    }

    @Test
    fun `tapAt snaps off-by-16px via seeded nodes records coordinate debug log and recalibrate clears cache`() = runBlocking {
        val dispatched = mutableListOf<Pair<Float, Float>>()
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )

            override fun activeFrameDimensions(): Pair<Int, Int> = 540 to 1200
            override fun getCurrentForegroundPackage(): String = "com.example.chat"
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                val path = gesture.getStroke(0).path
                val shadowPoints = shadowOf(path).points
                if (shadowPoints.isNotEmpty()) {
                    val pt = shadowPoints.first()
                    dispatched.add(pt.x to pt.y)
                } else {
                    val p = android.graphics.PathMeasure(path, false)
                    val pos = FloatArray(2)
                    p.getPosTan(0f, pos, null)
                    dispatched.add(pos[0] to pos[1])
                }
                return true
            }
        }
        LiveDeviceControlBridge.setService(fakeSvc)
        LiveDeviceControlBridge.updateCursorOverlayOrigin(0, 64)
        fakeSvc.seedIndexedNodesForTest(
            listOf(
                IndexedScreenNode(
                    index = 0,
                    text = "Kirim Pesan",
                    desc = "",
                    hint = "",
                    viewId = "btn_send",
                    className = "android.widget.Button",
                    packageName = "com.example.chat",
                    windowType = "app",
                    rect = Rect(800, 2000, 1000, 2120),
                    xNorm = 833,
                    yNorm = 858,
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

        // Tap 16px above the button (x=900, y=1984) -> snaps to center (900, 2060).
        val res = fakeSvc.tapAt(x = 900.0, y = 1984.0, coordSpace = "pixel")
        assertTrue(res.optBoolean("ok"))
        assertTrue(res.optBoolean("snapped"))
        assertEquals(900, res.optInt("px"))
        assertEquals(2060, res.optInt("py"))
        assertEquals(1, dispatched.size)
        assertEquals(900f, dispatched[0].first, 1f)
        assertEquals(2060f, dispatched[0].second, 1f)

        val log = LiveDeviceControlBridge.coordinateDebugLog.value
        assertEquals(1, log.size)
        assertEquals("tap_screen", log[0].tool)
        assertTrue(log[0].snapped)
        assertEquals(0, log[0].dx)
        assertEquals(76, log[0].dy)
        assertEquals("Kirim Pesan", log[0].tappedElement)

        // Recalibrate clears stale indexed node cache so next tap won't snap to stale button.
        fakeSvc.recalibrateDisplayAndClearCache()
        val afterClearRes = fakeSvc.tapAt(x = 900.0, y = 1984.0, coordSpace = "pixel")
        assertFalse(afterClearRes.optBoolean("snapped"))
        assertEquals(1984, afterClearRes.optInt("py"))
    }

    @Test
    fun `LiveHarnessOrchestrator emits needsReobserve when UI mutation has no effect and LiveSubAgentEngine triggers 1024px retry`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val unchangedNodes = listOf(
            IndexedScreenNode(
                index = 0,
                text = "Tombol Diam",
                desc = "",
                hint = "",
                viewId = "btn_idle",
                className = "android.widget.Button",
                packageName = "com.example.app",
                windowType = "app",
                rect = Rect(100, 100, 300, 200),
                xNorm = 185,
                yNorm = 63,
                observedScreenW = 1080,
                observedScreenH = 2400,
                clickable = true,
                longClickable = false,
                editable = false,
                scrollable = false,
                enabled = true,
            ),
        )
        val unchangedDump = JSONObject()
            .put("ok", true)
            .put("package", "com.example.app")
            .put("orientation", "portrait")
            .put("elementCount", 1)
            .put(
                "elements",
                JSONArray().put(
                    JSONObject().put("index", 0).put("text", "Tombol Diam").put("px", 200).put("py", 150),
                ),
            )
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.app"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = unchangedNodes
            override fun dumpScreenElements(maxElements: Int): JSONObject = unchangedDump
            override suspend fun tapAt(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
                durationMs: Long,
            ): JSONObject = JSONObject().put("ok", true).put("px", 200).put("py", 150).put("orientation", "portrait")
        }

        // 1. Orchestrator marks needsReobserve=true when actionEffectDetected==false.
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                snapshotProvider = { unchangedDump },
                foregroundPackageProvider = { "com.example.app" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val outcome = orchestrator.executeStep("tap_screen", """{"px":200,"py":150,"coord_space":"pixel"}""")
        assertFalse(outcome.result.responseJson.optBoolean("actionEffectDetected", true))
        assertTrue(outcome.result.responseJson.optBoolean("needsReobserve", false))

        // 2. LiveSubAgentEngine calls regular frame on step 1 and 1024px high-res retry on step 2 after ineffective tap!
        var regularCalls = 0
        val highResEdges = mutableListOf<Int>()
        var plannerTurn = 0
        val subAgentRuntime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { fakeSvc },
            settleDelayFn = {},
            requestImmediateFrame = {},
            foregroundPackageProvider = { "com.example.app" },
            latestFrameJpegProvider = {
                regularCalls += 1
                byteArrayOf(1, 2, 3, 4)
            },
            retryHighResFrameProvider = { maxEdgePx ->
                highResEdges.add(maxEdgePx)
                byteArrayOf(9, 8, 7, 6, 5)
            },
            uiPlannerWithImage = { _, _ ->
                plannerTurn += 1
                val reply = when (plannerTurn) {
                    1 -> """{"tool":"tap_screen","args":{"px":200,"py":150,"coord_space":"pixel"},"thought":"coba ketuk"}"""
                    else -> """{"done":true,"verified":true,"summary":"selesai setelah retry 1024px"}"""
                }
                Result.success(reply)
            },
        )
        val missionRes = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "Ketuk tombol diam lalu selesai",
            maxStepsRaw = 4,
            startAppRaw = "",
            runtime = subAgentRuntime,
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, _ ->
                LiveActionExecutionResult(
                    summaryLabel = "Ketuk tanpa efek",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("actionEffectDetected", false)
                        .put("needsReobserve", true),
                )
            },
        )
        assertTrue("Expected mission ok=true, got $missionRes", missionRes.responseJson.optBoolean("ok"))
        assertTrue("Expected regular frame on step 1", regularCalls >= 1)
        assertTrue("Expected 1024px high-res retry on step 2, got $highResEdges", highResEdges.contains(1_024))
    }

    @Test
    fun `AppSettings legacy JSON without liveDebugCrosshairEnabled defaults to false safely`() {
        val json = Json { ignoreUnknownKeys = true }
        val encoded = json.encodeToString(AppSettings(liveDebugCrosshairEnabled = true))
        val decodedNew = json.decodeFromString<AppSettings>(encoded)
        assertTrue(decodedNew.liveDebugCrosshairEnabled)

        // Strip field to simulate legacy persisted JSON.
        val obj = JSONObject(encoded).apply { remove("liveDebugCrosshairEnabled") }
        val decodedLegacy = json.decodeFromString<AppSettings>(obj.toString())
        assertFalse(decodedLegacy.liveDebugCrosshairEnabled)
    }

    @Test
    fun `LiveSessionSettingsPanel shows fallback warning crosshair switch recalibrate and expandable coord log`() {
        var crosshairToggled: Boolean? = null
        var recalibrated = false
        var clearedLog = false
        val sampleLog = listOf(
            LiveCoordinateLogEntry(
                timestampMs = 1_000L,
                tool = "tap_screen",
                coordSpace = "pixel",
                rawPx = 500,
                rawPy = 1118,
                finalPx = 500,
                finalPy = 1050,
                snapped = true,
                dx = 0,
                dy = -68,
                tappedElement = "Kirim",
                overlayMode = LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK,
                overlayOriginX = 0,
                overlayOriginY = 88,
                orientation = "portrait",
                frameW = 540,
                frameH = 1200,
            ),
        )

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        cursorEnabled = true,
                        debugCrosshairEnabled = false,
                        isCursorOverlayAttached = true,
                        cursorOverlayMode = LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK,
                        cursorOverlayOriginPx = "0,88",
                        coordinateDebugLog = sampleLog,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 2,
                        streamJpegQuality = 60,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onToggleDebugCrosshairEnabled = { crosshairToggled = it },
                    onRecalibrateCursor = { recalibrated = true },
                    onClearCoordinateLog = { clearedLog = true },
                    onRequestAccessibilityPermission = {},
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                )
            }
        }

        // Scroll to fallback warning & calibration controls inside LazyColumn.
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_cursor_fallback_warning"))
        composeRule.onNodeWithTag("live_cursor_fallback_warning").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Mode overlay cadangan aktif (origin=0,88). Aktifkan Overlay Aksesibilitas agar posisi kursor bebas offset status bar/notch.",
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_debug_crosshair_switch"))
        composeRule.onNodeWithTag("live_debug_crosshair_switch").performClick()
        assertEquals(true, crosshairToggled)

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_recalibrate_cursor_button"))
        composeRule.onNodeWithTag("live_recalibrate_cursor_button").performClick()
        assertTrue(recalibrated)

        // Log panel initially hidden, then expands showing snapped coordinates & origin.
        composeRule.onNodeWithTag("live_coord_log_panel").assertIsNotDisplayed()
        composeRule.onNodeWithTag("live_coord_log_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_coord_log_panel"))
        composeRule.onNodeWithTag("live_coord_log_panel").assertIsDisplayed()
        composeRule.onNodeWithText("tap_screen [pixel] (500,1050) snap(0,-68) · \"Kirim\" · origin(0,88)")
            .assertIsDisplayed()

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_coord_log_clear_button"))
        composeRule.onNodeWithTag("live_coord_log_clear_button").performClick()
        assertTrue(clearedLog)
    }
}
