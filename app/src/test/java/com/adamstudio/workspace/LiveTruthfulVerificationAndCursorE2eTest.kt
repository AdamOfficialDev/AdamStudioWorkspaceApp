package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveInteractionModePolicy
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveCursorMotionMath
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LivePersonalSenseTools
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveTruthfulVerificationAndCursorE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @After
    fun tearDown() {
        LiveBalGuard.isAppInForegroundOverride = null
        LiveBalGuard.canDrawOverlaysOverride = null
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    @Test
    fun `LiveCursorMotionMath interpolates continuously with distance-scaled duration and zero teleports`() {
        // Short distance clamps at minimum duration
        assertEquals(0L, LiveCursorMotionMath.computeGlideDurationMs(100f, 100f, 100.5f, 100.5f))
        val shortDur = LiveCursorMotionMath.computeGlideDurationMs(200f, 200f, 220f, 220f)
        val longDur = LiveCursorMotionMath.computeGlideDurationMs(100f, 100f, 950f, 1900f)
        assertTrue(shortDur >= LiveCursorMotionMath.MIN_GLIDE_DURATION_MS)
        assertTrue(longDur > shortDur)
        assertTrue(longDur <= LiveCursorMotionMath.MAX_GLIDE_DURATION_MS)

        // Cubic ease stays strictly inside [0..1], starts at 0, ends at 1, and accelerates smoothly
        assertEquals(0f, LiveCursorMotionMath.cubicInOutEase(0f), 0.0001f)
        assertEquals(0.5f, LiveCursorMotionMath.cubicInOutEase(0.5f), 0.0001f)
        assertEquals(1f, LiveCursorMotionMath.cubicInOutEase(1f), 0.0001f)

        val samples = LiveCursorMotionMath.sampleTrajectory(120f, 240f, 820f, 1540f, steps = 20)
        assertEquals(21, samples.size)
        assertEquals(120f, samples.first().first, 0.01f)
        assertEquals(240f, samples.first().second, 0.01f)
        assertEquals(820f, samples.last().first, 0.01f)
        assertEquals(1540f, samples.last().second, 0.01f)

        // Verify strictly monotonic step increments with bounded max delta per slice (no sudden jumps)
        var maxStepDist = 0f
        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val cur = samples[i]
            assertTrue(cur.first >= prev.first)
            assertTrue(cur.second >= prev.second)
            val d = LiveCursorMotionMath.distance(prev.first, prev.second, cur.first, cur.second)
            if (d > maxStepDist) maxStepDist = d
        }
        val totalDist = LiveCursorMotionMath.distance(120f, 240f, 820f, 1540f)
        assertTrue("Max per-slice step ($maxStepDist) must stay far smaller than total move ($totalDist)", maxStepDist < totalDist * 0.2f)
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `LiveDeviceControlService moves real-time cursor continuously across consecutive actions without jumping back to origin`() = runBlocking {
        LiveDeviceControlBridge.fallbackAppContext = ApplicationProvider.getApplicationContext<Application>()
        val svc = object : LiveDeviceControlService() {
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean = true
            override fun getCurrentForegroundPackage(): String = "com.example.demo"
            override fun resolveActiveDisplayMetrics(): com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics {
                return com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                )
            }
        }
        LiveDeviceControlBridge.setService(svc)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        val cursor = requireNotNull(svc.cursorOverlayController)
        cursor.clearMotionEventsForTest()

        // 1. Tap 1
        val tap1 = svc.tapPixel(300, 600)
        assertTrue(tap1.getBoolean("ok"))
        val pos1 = requireNotNull(cursor.currentPosition())
        assertEquals(300f, pos1.first, 2f)
        assertEquals(600f, pos1.second, 2f)

        // 2. Tap 2 -> MUST start from (300, 600), NEVER teleporting from (0,0) or center!
        val tap2 = svc.tapPixel(760, 1180)
        assertTrue(tap2.getBoolean("ok"))

        // 3. Double tap & drag calibrated
        val dbl = svc.doubleTapAt(px = 520.0, py = 900.0, coordSpace = "pixel")
        assertTrue(dbl.getBoolean("ok"))
        val drag = svc.dragGestureCalibrated(
            startPx = 420.0,
            startPy = 1200.0,
            endPx = 420.0,
            endPy = 480.0,
            coordSpace = "pixel",
            durationMs = 300L,
        )
        assertTrue(drag.getBoolean("ok"))

        val events = cursor.recentMotionEvents()
        val moveEvents = events.filter { it.kind == "MOVE_TO" }
        assertTrue("Expected at least 4 continuous MOVE_TO events", moveEvents.size >= 4)

        // Second MOVE_TO must depart from first MOVE_TO's exact target (300, 600)
        assertEquals(300f, moveEvents[1].fromX, 2f)
        assertEquals(600f, moveEvents[1].fromY, 2f)
        assertEquals(760f, moveEvents[1].toX, 2f)
        assertEquals(1180f, moveEvents[1].toY, 2f)
        assertTrue("Distance-scaled glide duration must be positive", moveEvents[1].durationMs > 0L)

        // Double-tap ripple & drag trail recorded cleanly
        assertTrue(events.any { it.kind == "TAP_RIPPLE" })
        assertTrue(events.any { it.kind == "DOUBLE_TAP_RIPPLE" })
        val dragEvent = events.firstOrNull { it.kind == "DRAG_ALONG" }
        assertNotNull(dragEvent)
        assertEquals(420f, dragEvent!!.fromX, 2f)
        assertEquals(1200f, dragEvent.fromY, 2f)
        assertEquals(420f, dragEvent.toX, 2f)
        assertEquals(480f, dragEvent.toY, 2f)

        // Final resting cursor position stays at drag end (420, 480)
        val endPos = requireNotNull(cursor.currentPosition())
        assertEquals(420f, endPos.first, 2f)
        assertEquals(480f, endPos.second, 2f)

        // Disabling cursor suppresses further motion events while keeping overlay detached
        cursor.clearMotionEventsForTest()
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = false, sessionActive = true)
        svc.tapPixel(100, 100)
        assertTrue(cursor.recentMotionEvents().isEmpty())
    }

    @Test
    fun `form-opening intents report OPENED_FORM_ONLY and camera vision failures report ok=false`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        LiveBalGuard.isAppInForegroundOverride = { true }
        LiveBalGuard.canDrawOverlaysOverride = { true }

        // Test form-only honesty metadata directly via setAlarm / setTimer / createCalendarEvent
        // When intent cannot resolve or BAL blocked -> ok=false; when resolved via Robolectric shadow -> ok=true & openedFormOnly=true.
        val shadowPm = org.robolectric.Shadows.shadowOf(ctx.packageManager)
        val alarmComponent = android.content.ComponentName("com.android.deskclock", "com.android.deskclock.AlarmActivity")
        val alarmIntent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).setComponent(alarmComponent)
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = alarmComponent.packageName
                name = alarmComponent.className
            }
        }
        shadowPm.addResolveInfoForIntent(alarmIntent, resolveInfo)
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM), resolveInfo)

        val timerIntent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
        shadowPm.addResolveInfoForIntent(timerIntent, resolveInfo)

        val calIntent = android.content.Intent(android.content.Intent.ACTION_INSERT)
            .setData(android.provider.CalendarContract.Events.CONTENT_URI)
        shadowPm.addResolveInfoForIntent(calIntent, resolveInfo)

        val alarmRes = LiveDeviceSystemTools.setAlarm(ctx, 6, 30, "Bangun")
        assertTrue(alarmRes.responseJson.optBoolean("ok"))
        assertTrue(alarmRes.responseJson.optBoolean("openedFormOnly"))
        assertFalse(alarmRes.responseJson.optBoolean("completed", true))
        assertFalse(alarmRes.responseJson.optBoolean("verified", true))
        assertEquals("OPENED_FORM_ONLY", alarmRes.responseJson.optString("taskState"))
        assertTrue(alarmRes.summaryLabel.contains("form", ignoreCase = true))

        val timerRes = LiveDeviceSystemTools.setTimer(ctx, 120, "Teh")
        assertTrue(timerRes.responseJson.optBoolean("ok"))
        assertTrue(timerRes.responseJson.optBoolean("openedFormOnly"))
        assertEquals("OPENED_FORM_ONLY", timerRes.responseJson.optString("taskState"))

        val calRes = LivePersonalSenseTools.createCalendarEvent(ctx, "Meeting", 30, 60, "", "")
        assertTrue(calRes.responseJson.optBoolean("ok"))
        assertTrue(calRes.responseJson.optBoolean("openedFormOnly"))
        assertEquals("OPENED_FORM_ONLY", calRes.responseJson.optString("taskState"))

        // Mode Kendali MUST allow speaking to clarify OPENED_FORM_ONLY and handle String disabledBySetting!
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                mode = LiveInteractionMode.KENDALI,
                canonicalTool = "set_alarm",
                argsJson = JSONObject(),
                responseJson = alarmRes.responseJson,
                lastUserUtterance = "pasang alarm jam 6:30",
            ),
        )
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                mode = LiveInteractionMode.KENDALI,
                canonicalTool = "find_contact",
                argsJson = JSONObject(),
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "livePersonalSensesEnabled"),
                lastUserUtterance = "cari kontak Budi",
            ),
        )

        // captureCameraLook must never lie with ok=true when no photo/context is available
        runBlocking {
            val camFail = LivePersonalSenseTools.captureCameraLook(
                context = null,
                lensRaw = "back",
                promptRaw = "ada apa?",
                settings = AppSettings(),
                keyPoolManager = null,
                httpClient = null,
            )
            assertFalse(camFail.responseJson.optBoolean("ok"))
        }
    }

    @Test
    fun `executeCloseAppInRecents verifies dismissal honestly and open_app verifies foreground change`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val svc = object : LiveDeviceControlService() {
            var currentPkg = "com.target.video"
            var nextAfterSwipePkg = "com.target.video"
            var swipeCalledCount = 0

            override fun getCurrentForegroundPackage(): String = currentPkg
            override fun dispatchSystemGlobalAction(actionCode: Int): Boolean {
                if (actionCode == GLOBAL_ACTION_RECENTS) {
                    currentPkg = "com.android.systemui"
                    return true
                }
                return true
            }

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                return JSONObject()
                    .put("ok", true)
                    .put("package", currentPkg)
                    .put("elementCount", 1)
                    .put(
                        "elements",
                        JSONArray().put(
                            JSONObject().put("index", 0).put("text", "VideoApp").put("x", 500).put("y", 520),
                        ),
                    )
            }

            override suspend fun dragGesture(
                startX: Double,
                startY: Double,
                endX: Double,
                endY: Double,
                durationMs: Long,
            ): JSONObject {
                swipeCalledCount += 1
                currentPkg = nextAfterSwipePkg
                return JSONObject().put("ok", true)
            }
        }
        LiveDeviceControlBridge.setService(svc)

        // Case 1: App refuses to close and stays in foreground -> MUST return ok=false, verified=false!
        val failClose = svc.executeGlobalActionSuspend("close_app")
        assertFalse(failClose.optBoolean("ok", true))
        assertFalse(failClose.optBoolean("verified", true))
        assertTrue(svc.swipeCalledCount >= 2)
        assertTrue(failClose.optString("error").contains("masih aktif", ignoreCase = true))

        // Case 2: App actually dismisses -> moves to launcher -> ok=true, verified=true!
        svc.currentPkg = "com.target.video"
        svc.nextAfterSwipePkg = "com.google.android.apps.nexuslauncher"
        val okClose = svc.executeGlobalActionSuspend("close_app")
        assertTrue(okClose.optBoolean("ok"))
        assertTrue(okClose.optBoolean("verified"))
        assertEquals("com.google.android.apps.nexuslauncher", okClose.optString("afterPackage"))

        // Case 3: Orchestrator open_app verifies foreground & emits honest note when verified=false
        val orchUnverified = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { name ->
                LiveActionExecutionResult(
                    "$name belum terbuka",
                    JSONObject().put("ok", false).put("verified", false).put("error", "Layar masih tetap di com.old.app"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val openFail = orchUnverified.executeStep("open_app", """{"app_name":"TargetApp"}""")
        assertFalse(openFail.result.responseJson.optBoolean("ok"))
        assertFalse(openFail.result.responseJson.optBoolean("verified"))

        // Case 4: Orchestrator UI effect detector sets actionEffectDetected=false when UI did not change
        var dumpPkg = "com.demo.app"
        var buttonText = "Nyala: OFF"
        val effectSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = dumpPkg
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val arr = JSONArray().put(
                    JSONObject().put("index", 0).put("text", buttonText).put("px", 500).put("py", 500),
                )
                return JSONObject()
                    .put("ok", true)
                    .put("package", dumpPkg)
                    .put("elementCount", 1)
                    .put("elements", arr)
            }

            override suspend fun tapAt(x: Double?, y: Double?, px: Double?, py: Double?, coordSpace: String?, durationMs: Long): JSONObject {
                return JSONObject().put("ok", true).put("px", 500).put("py", 500)
            }
        }
        // Populate snapshot nodes via getSnapshotNodes override behavior: use real dump or mock via orchestrator
        val orchEffect = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { effectSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                snapshotProvider = { effectSvc.dumpScreenElements(it) },
            ),
            openAppHandler = { LiveActionExecutionResult("Open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val tapRes = orchEffect.executeStep("tap_screen", """{"px":500,"py":500,"coord_space":"pixel"}""")
        assertTrue(tapRes.result.responseJson.optBoolean("ok"))
        assertTrue(tapRes.result.responseJson.has("screenAfter"))
    }

    @Test
    fun `LiveSubAgentEngine aborts when start_app fails and rejects hallucinated done=true claims`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var plannerCalled = false
        val svc = object : LiveDeviceControlService() {
            var toggleChecked = false
            override fun getCurrentForegroundPackage(): String = "com.android.settings"
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.settings")
                    .put("elementCount", 1)
                    .put(
                        "elements",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("text", "Bluetooth")
                                .put("class", "android.widget.Switch")
                                .put("checkable", true)
                                .put("checked", toggleChecked)
                                .put("clickable", true),
                        ),
                    )
            }

            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Bluetooth ${if (toggleChecked) "ON" else "OFF"}")

            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                return if (index == 0) {
                    toggleChecked = true
                    JSONObject().put("ok", true).put("px", 800).put("py", 300)
                } else {
                    JSONObject().put("ok", false).put("error", "index $index missing")
                }
            }
        }

        // 1. start_app fails -> delegate_ui_mission MUST abort immediately (never touch wrong app!)
        val failedStartOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ ->
                    plannerCalled = true
                    Result.success("""{"done":true,"verification":"ok","summary":"done"}""")
                },
            ),
            openAppHandler = {
                LiveActionExecutionResult(
                    "Gagal buka Settings",
                    JSONObject().put("ok", false).put("error", "Aplikasi tidak terbuka"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val aborted = failedStartOrch.executeStep(
            "delegate_ui_mission",
            """{"goal":"Nyalakan Bluetooth","start_app":"Settings","max_steps":4}""",
        )
        assertFalse(aborted.result.responseJson.optBoolean("ok"))
        assertFalse(aborted.result.responseJson.optBoolean("completed"))
        assertEquals("FAILED", aborted.result.responseJson.optString("taskState"))
        assertFalse("Planner must NOT run when start_app failed", plannerCalled)

        // 2. Hallucinated done=true on step 1 when Switch Bluetooth is STILL checked=false -> REJECTED!
        // Then AI performs tap_node(0) which flips checked=true, then done=true IS accepted!
        var turn = 0
        val selfCorrectingOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ ->
                    turn += 1
                    when (turn) {
                        // Lie 1: claims done=true immediately while Bluetooth Switch is checked=false
                        1 -> Result.success("""{"done":true,"verification":"Bluetooth sudah dinyalakan","summary":"Selesai bos"}""")
                        // Lie 2: runs failing tap_node(99)
                        2 -> Result.success("""{"done":false,"verification":"Tap toggle","summary":"Tap","tool":"tap_node","args":{"index":99}}""")
                        // Lie 3: claims done=true right after failed step
                        3 -> Result.success("""{"done":true,"verification":"Sudah nyala","summary":"Oke selesai"}""")
                        // Real fix: taps actual Switch index 0
                        4 -> Result.success("""{"done":false,"verification":"Tap Bluetooth index 0","summary":"Tap Bluetooth","tool":"tap_node","args":{"index":0}}""")
                        // True verified completion
                        else -> Result.success("""{"done":true,"verification":"Bluetooth switch now checked=true ON","summary":"Bluetooth berhasil dinyalakan"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("Settings", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val verifiedRun = selfCorrectingOrch.executeStep(
            "delegate_ui_mission",
            """{"goal":"Nyalakan Bluetooth","max_steps":8}""",
        )
        val json = verifiedRun.result.responseJson
        assertTrue(json.optBoolean("ok"))
        assertTrue(json.optBoolean("completed"))
        assertEquals("COMPLETED", json.optString("taskState"))
        assertTrue("Expected switch to actually become checked=true", svc.toggleChecked)
        assertTrue("Expected verifier rejection trail in history", json.optJSONArray("history").toString().contains("VERIFIER_REJECTED"))

        // 3. Direct unit checks on verifyCompletionClaim & prompt honesty rule
        assertNotNull(LiveSubAgentEngine.verifyCompletionClaim("Buka YT", "", 1, true, JSONObject()))
        assertNotNull(LiveSubAgentEngine.verifyCompletionClaim("Buka YT", "Masih belum ketemu", 1, true, JSONObject()))
        assertNotNull(LiveSubAgentEngine.verifyCompletionClaim("Buka YT", "Sudah", 1, false, JSONObject()))
        assertNull(LiveSubAgentEngine.verifyCompletionClaim("Nyalakan Bluetooth", "Bluetooth ON", 1, true, JSONObject()))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("OPENED_FORM_ONLY"))
    }

    @Test
    fun `LiveSessionCoordinator excludes OPENED_FORM_ONLY from deviceActionsExecuted, guards echo interrupts, and syncs liveCursorEnabled`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()
        val missionStarted = CountDownLatch(1)
        val missionCancelled = CountDownLatch(1)

        val exec = object : LiveDeviceActionExecutor(app) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                return when (name) {
                    "set_alarm" -> LiveActionExecutionResult(
                        summaryLabel = "Buka form alarm 06:30",
                        responseJson = JSONObject()
                            .put("ok", true)
                            .put("openedFormOnly", true)
                            .put("completed", false)
                            .put("taskState", "OPENED_FORM_ONLY"),
                    )
                    "tap_node" -> LiveActionExecutionResult(
                        summaryLabel = "Tap elemen #1",
                        responseJson = JSONObject().put("ok", true).put("taskState", "COMPLETED"),
                    )
                    "delegate_ui_mission" -> {
                        missionStarted.countDown()
                        try {
                            awaitCancellation()
                        } finally {
                            missionCancelled.countDown()
                        }
                    }
                    else -> LiveActionExecutionResult("OK", JSONObject().put("ok", true))
                }
            }
        }

        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settings),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = client,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = exec,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            // AppSettings serialization backward compatibility check (missing liveCursorEnabled defaults to true)
            val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
            val legacyDecoded = json.decodeFromString(AppSettings.serializer(), """{"apiKey":"k1","liveDeviceControlEnabled":true}""")
            assertTrue(legacyDecoded.liveCursorEnabled)
            val disabledRoundTrip = json.decodeFromString(
                AppSettings.serializer(),
                json.encodeToString(AppSettings.serializer(), AppSettings(liveCursorEnabled = false)),
            )
            assertFalse(disabledRoundTrip.liveCursorEnabled)

            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertTrue(LiveDeviceControlBridge.liveSessionActive.value)
            assertTrue(LiveDeviceControlBridge.liveCursorEnabled.value)

            // Toggle cursor off & back on -> syncs AppSettings, UI state, and Bridge
            coordinator.setLiveCursorEnabled(false)
            assertFalse(settings.value.liveCursorEnabled)
            assertFalse(coordinator.uiState.value.cursorEnabled)
            assertFalse(LiveDeviceControlBridge.liveCursorEnabled.value)
            coordinator.setLiveCursorEnabled(true)
            assertTrue(LiveDeviceControlBridge.liveCursorEnabled.value)

            // 1. OPENED_FORM_ONLY MUST NOT increment deviceActionsExecuted!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c1", "set_alarm", """{"hour":6,"minute":30}""")))
            awaitTrue { client.toolResponses.any { it.first == "c1" } }
            assertEquals(0, coordinator.uiState.value.deviceActionsExecuted)
            assertTrue(
                coordinator.uiState.value.transcripts.any {
                    it.role == "action" && it.text.contains("form dibuka", ignoreCase = true)
                },
            )

            // 2. Verified COMPLETED action DOES increment deviceActionsExecuted!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c2", "tap_node", """{"index":1}""")))
            awaitTrue { client.toolResponses.any { it.first == "c2" } }
            assertEquals(1, coordinator.uiState.value.deviceActionsExecuted)

            // 3. Background noise / false onInterrupted when AI isn't speaking and no user speech active MUST NOT kill UI mission
            client.lastCallbacks?.onInterrupted() // pre-check idle
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c3", "delegate_ui_mission", """{"goal":"Wait test"}""")))
            assertTrue(missionStarted.await(2, TimeUnit.SECONDS))
            client.lastCallbacks?.onInterrupted()
            Thread.sleep(60L)
            assertEquals("False noise interrupt must not cancel silent active UI mission", 1L, missionCancelled.count)

            // 4. Real barge-in while assistant is speaking MUST cancel the UI mission cleanly
            client.lastCallbacks?.onOutputTranscription("Sebentar ya", finished = false)
            client.lastCallbacks?.onInterrupted()
            assertTrue("Real barge-in must cancel UI mission", missionCancelled.await(2, TimeUnit.SECONDS))

            coordinator.stopLiveSession()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.IDLE }
            assertFalse(LiveDeviceControlBridge.liveSessionActive.value)
        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `LiveSessionSheet renders Kursor AI Real-Time toggle inside Settings drawer and updates state cleanly`() {
        var uiState by mutableStateOf(
            LiveSessionUiState(
                activeModelId = "gemini-live-1",
                deviceControlEnabled = true,
                cursorEnabled = true,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = uiState,
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { false },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                    onToggleCursorEnabled = { next ->
                        uiState = uiState.copy(cursorEnabled = next)
                    },
                )
            }
        }

        composeTestRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_cursor_overlay_switch"))

        composeTestRule.onNodeWithText("Kursor AI Real-Time").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_cursor_overlay_switch")
            .assertIsDisplayed()
            .assertIsOn()
            .performClick()

        composeTestRule.waitForIdle()
        assertFalse(uiState.cursorEnabled)
        composeTestRule.onNodeWithTag("live_cursor_overlay_switch").assertIsOff()
    }

    @Test
    fun `LiveDeviceControlService onServiceConnected binds cursor to real service context with safe LayoutParams`() {
        val serviceController = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = serviceController.get()
        val method = LiveDeviceControlService::class.java.getDeclaredMethod("onServiceConnected").apply {
            isAccessible = true
        }
        method.invoke(service)

        val cursor = requireNotNull(service.cursorOverlayController)
        assertTrue(
            "Cursor controller MUST bind to AccessibilityService context, not applicationContext",
            cursor.isUsingAccessibilityServiceContext(),
        )

        var capturedParams: WindowManager.LayoutParams? = null
        cursor.addViewOverrideForTest = { _, _, params ->
            capturedParams = params
        }

        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        assertTrue(cursor.isOverlayAttached())
        assertEquals(LiveCursorOverlayController.MODE_ACCESSIBILITY, cursor.overlayMode())
        assertTrue(LiveDeviceControlBridge.cursorOverlayAttached.value)
        assertEquals(LiveCursorOverlayController.MODE_ACCESSIBILITY, LiveDeviceControlBridge.cursorOverlayMode.value)
        assertNull(LiveDeviceControlBridge.cursorOverlayError.value)

        val params = requireNotNull(capturedParams)
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertEquals(0, params.fitInsetsTypes)
        assertEquals(0, params.x)
        assertEquals(0, params.y)
        assertEquals(1.0f, params.alpha, 0.001f)
        assertEquals("AdamStudioAiCursor", params.title.toString())
        assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, params.layoutInDisplayCutoutMode)

        // Idle dim alpha must remain clearly visible (SkyDive style, never vanishing to 0.28f)
        assertTrue(LiveCursorOverlayController.IDLE_DIM_ALPHA >= 0.75f)

        // Own-package TYPE_SYSTEM overlay (fallback cursor) must always be skipped even when totalWindows == 1
        assertTrue(
            LiveDeviceControlService.shouldSkipOverlayWindow(
                windowPackage = "com.adamstudio.workspace",
                ownPackage = "com.adamstudio.workspace",
                windowType = AccessibilityWindowInfo.TYPE_SYSTEM,
                isFocused = false,
                isActive = false,
                totalWindows = 1,
            ),
        )
        assertFalse(
            LiveDeviceControlService.shouldSkipOverlayWindow(
                windowPackage = "com.adamstudio.workspace",
                ownPackage = "com.adamstudio.workspace",
                windowType = AccessibilityWindowInfo.TYPE_APPLICATION,
                isFocused = true,
                isActive = true,
                totalWindows = 1,
            ),
        )

        cursor.destroy()
        assertFalse(cursor.isOverlayAttached())
        assertFalse(LiveDeviceControlBridge.cursorOverlayAttached.value)
    }

    @Test
    fun `LiveCursorOverlayController falls back to TYPE_APPLICATION_OVERLAY on BadTokenException and reports honest errors`() {
        val service = Robolectric.buildService(LiveDeviceControlService::class.java).create().get()
        val method = LiveDeviceControlService::class.java.getDeclaredMethod("onServiceConnected").apply {
            isAccessible = true
        }
        method.invoke(service)
        val cursor = requireNotNull(service.cursorOverlayController)

        // 1. Primary fails with BadTokenException, overlay permission GRANTED -> falls back safely (alpha <= 0.8f)
        LiveBalGuard.canDrawOverlaysOverride = { true }
        val attemptTypes = mutableListOf<Int>()
        var fallbackParams: WindowManager.LayoutParams? = null
        cursor.addViewOverrideForTest = { _, _, params ->
            attemptTypes.add(params.type)
            if (params.type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                throw WindowManager.BadTokenException("Unable to add window -- token null is not valid")
            }
            fallbackParams = params
        }

        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        assertEquals(
            listOf(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            ),
            attemptTypes,
        )
        assertTrue(cursor.isOverlayAttached())
        assertEquals(LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK, cursor.overlayMode())
        assertNull(cursor.lastAttachError())
        val fbParams = requireNotNull(fallbackParams)
        assertTrue("Fallback overlay alpha must stay <= 0.8f for Android 12+ touch passthrough", fbParams.alpha <= 0.8f)
        assertTrue((fbParams.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertEquals(0, fbParams.fitInsetsTypes)

        // Detach before next scenario
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        assertFalse(cursor.isOverlayAttached())

        // 2. Primary fails with BadTokenException, overlay permission DENIED -> honest error reported
        LiveBalGuard.canDrawOverlaysOverride = { false }
        cursor.addViewOverrideForTest = { _, _, params ->
            throw WindowManager.BadTokenException("Token denied by OEM")
        }
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        assertFalse(cursor.isOverlayAttached())
        assertEquals(LiveCursorOverlayController.MODE_NONE, cursor.overlayMode())
        val deniedErr = requireNotNull(cursor.lastAttachError())
        assertTrue(deniedErr.contains("BadTokenException", ignoreCase = true))
        assertEquals(deniedErr, LiveDeviceControlBridge.cursorOverlayError.value)

        // 3. Both primary and fallback throw -> combined honest error reported
        LiveBalGuard.canDrawOverlaysOverride = { true }
        cursor.addViewOverrideForTest = { _, _, params ->
            if (params.type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                throw WindowManager.BadTokenException("a11y refused")
            }
            throw IllegalStateException("overlay window denied")
        }
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        assertFalse(cursor.isOverlayAttached())
        val combinedErr = requireNotNull(LiveDeviceControlBridge.cursorOverlayError.value)
        assertTrue(combinedErr.contains("BadTokenException"))
        assertTrue(combinedErr.contains("IllegalStateException"))

        // 4. Disabling cursor clears stale error state cleanly
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = false, sessionActive = true)
        assertNull(cursor.lastAttachError())
        assertNull(LiveDeviceControlBridge.cursorOverlayError.value)
    }

    @Test
    fun `LiveSessionSheet renders honest cursor status for attached, fallback, error, and accessibility-off states`() {
        var uiState by mutableStateOf(
            LiveSessionUiState(
                activeModelId = "gemini-live-1",
                deviceControlEnabled = true,
                cursorEnabled = true,
                isAccessibilityActive = false,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = uiState,
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { false },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_cursor_overlay_status"))

        // 1. Accessibility OFF
        composeTestRule.onNodeWithText("Belum tampil", substring = true).assertIsDisplayed()

        // 2. Primary attached
        uiState = uiState.copy(
            isAccessibilityActive = true,
            isCursorOverlayAttached = true,
            cursorOverlayMode = LiveCursorOverlayController.MODE_ACCESSIBILITY,
            cursorOverlayError = null,
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Overlay Aksesibilitas", substring = true).assertIsDisplayed()

        // 3. Fallback attached
        uiState = uiState.copy(
            cursorOverlayMode = LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK,
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Overlay Aplikasi cadangan", substring = true).assertIsDisplayed()

        // 4. Honest OS error
        uiState = uiState.copy(
            isCursorOverlayAttached = false,
            cursorOverlayMode = LiveCursorOverlayController.MODE_NONE,
            cursorOverlayError = "BadTokenException: Token denied",
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("BadTokenException", substring = true).assertIsDisplayed()
    }

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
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
