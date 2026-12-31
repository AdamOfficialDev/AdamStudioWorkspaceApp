package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LivePendingActionApproval
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
import com.adamstudio.workspace.service.LivePersonalSenseTools
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSkyDiveMaximizationE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
        LiveDeviceControlBridge.onUserManualTakeover = null
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.fallbackAppContext = app
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
        LiveDeviceControlBridge.onUserManualTakeover = null
        LiveDeviceControlBridge.setService(null)
    }

    @Test
    fun `detectSwitchStateContradiction fixes buka false-negative and avoids false-positive on inspection goals`() {
        val wifiOnDump = JSONObject()
            .put("ok", true)
            .put(
                "elements",
                JSONArray().put(
                    JSONObject()
                        .put("text", "Wi-Fi")
                        .put("desc", "Toggle Wi-Fi")
                        .put("class", "android.widget.Switch")
                        .put("checkable", true)
                        .put("checked", true),
                ),
            )
        // Previously FAILED silently because "buka " triggered wantsOn == wantsOff.
        val rejectOff = LiveSubAgentEngine.verifyCompletionClaim(
            goal = "buka pengaturan wifi lalu matikan wifi",
            verification = "Wi-Fi sudah dimatikan",
            stepsExecuted = 2,
            lastStepOk = true,
            screenDump = wifiOnDump,
        )
        assertNotNull("Harus menolak klaim selesai ketika Wi-Fi masih checked=true", rejectOff)
        assertTrue(rejectOff!!.contains("checked=true"))

        // When Wi-Fi really IS checked=false, verification must pass.
        val wifiOffDump = JSONObject()
            .put("ok", true)
            .put(
                "elements",
                JSONArray().put(
                    JSONObject()
                        .put("text", "Wi-Fi")
                        .put("class", "android.widget.Switch")
                        .put("checkable", true)
                        .put("checked", false),
                ),
            )
        assertNull(
            LiveSubAgentEngine.verifyCompletionClaim(
                goal = "buka pengaturan wifi lalu matikan wifi",
                verification = "Wi-Fi sekarang checked=false",
                stepsExecuted = 2,
                lastStepOk = true,
                screenDump = wifiOffDump,
            ),
        )

        // Inspection-only goal containing "buka " MUST NOT falsely demand checked=true.
        val btOffDump = JSONObject()
            .put("ok", true)
            .put(
                "elements",
                JSONArray().put(
                    JSONObject()
                        .put("text", "Bluetooth")
                        .put("class", "android.widget.Switch")
                        .put("checkable", true)
                        .put("checked", false),
                ),
            )
        assertNull(
            LiveSubAgentEngine.verifyCompletionClaim(
                goal = "buka notifikasi dan cek toggle bluetooth",
                verification = "Status Bluetooth saat ini nonaktif",
                stepsExecuted = 1,
                lastStepOk = true,
                screenDump = btOffDump,
            ),
        )

        // Explicit ON goal still rejects checked=false.
        val airplaneOffDump = JSONObject()
            .put("ok", true)
            .put(
                "elements",
                JSONArray().put(
                    JSONObject()
                        .put("text", "Mode pesawat")
                        .put("class", "android.widget.Switch")
                        .put("checkable", true)
                        .put("checked", false),
                ),
            )
        val rejectOn = LiveSubAgentEngine.verifyCompletionClaim(
            goal = "nyalakan mode pesawat",
            verification = "Sudah aktif",
            stepsExecuted = 1,
            lastStepOk = true,
            screenDump = airplaneOffDump,
        )
        assertNotNull(rejectOn)
        assertTrue(rejectOn!!.contains("checked=false"))
    }

    @Test
    fun `handleOpenApp breaks immediately on target match instead of continuing repeat loop`() = runBlocking {
        val targetPkg = "com.example.targetapp"
        val pm = shadowOf(app.packageManager)
        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = targetPkg
                name = "com.example.targetapp.MainActivity"
                applicationInfo = ApplicationInfo().apply {
                    packageName = targetPkg
                }
            }
        }
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.addResolveInfoForIntent(launcherIntent, resolveInfo)
        val launchIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(targetPkg)
        }
        pm.addResolveInfoForIntent(launchIntent, resolveInfo)

        val pollCount = AtomicInteger(0)
        // Sequence: beforePkg = launcher, attempt 0 = splash/old, attempt 1 = targetPkg (MATCH -> must break!),
        // attempts 2..4 = transient flicker back to wrong pkg (must NOT be polled!).
        val sequence = listOf("com.android.launcher", "com.android.launcher", targetPkg, "com.android.systemui", "com.android.systemui", "com.android.systemui")
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String {
                val idx = pollCount.getAndIncrement()
                return sequence.getOrElse(idx) { "com.android.systemui" }
            }
        }
        LiveDeviceControlBridge.setService(fakeSvc)

        val executor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
        )
        val res = executor.execute("open_app", JSONObject().put("app_name", targetPkg).toString())

        assertTrue("Expected ok=true, got ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertTrue("Expected verified=true, got ${res.responseJson}", res.responseJson.optBoolean("verified"))
        assertEquals("COMPLETED", res.responseJson.optString("taskState"))
        assertEquals(targetPkg, res.responseJson.optString("foregroundPackage"))
        // 1 call for beforePkg + 2 polling attempts (index 1 mismatch, index 2 targetPkg) = 3 total.
        assertEquals("handleOpenApp must break immediately on first match", 3, pollCount.get())
    }

    @Test
    fun `LiveOverlayController clears cancelActionContainer on detach, shows 1-tap pill stop button, and reports attach errors`() {
        val controller = LiveOverlayController(app)
        var cancelled = 0
        controller.onCancelAction = { cancelled += 1 }
        val statusEvents = mutableListOf<Pair<Boolean, String?>>()
        controller.onOverlayStatusChanged = { visible, err -> statusEvents.add(visible to err) }

        controller.attachOverlayForTest()
        assertTrue(controller.isVisible())
        assertNull(controller.lastAttachError())
        assertNotNull(controller.cancelActionContainerForTest())
        assertNotNull(controller.pillCancelButtonForTest())
        assertEquals(View.GONE, controller.pillCancelButtonForTest()?.visibility)

        val baseState = LiveSessionUiState(
            connectionState = LiveConnectionState.LIVE,
            isScreenSharing = true,
            isExecutingAction = true,
            lastDeviceAction = "Mengetuk Pengaturan",
        )
        controller.bindSnapshotForTest(LiveOverlayFormatter.buildSnapshot(baseState))
        assertEquals(View.VISIBLE, controller.cancelActionContainerForTest()?.visibility)
        assertEquals(View.VISIBLE, controller.pillCancelButtonForTest()?.visibility)

        controller.pillCancelButtonForTest()?.performClick()
        assertEquals(1, cancelled)

        // When sensitive approval is pending, cancel buttons hide to avoid conflicting CTAs.
        controller.bindSnapshotForTest(
            LiveOverlayFormatter.buildSnapshot(
                baseState.copy(
                    pendingActionApproval = LivePendingActionApproval(
                        callId = "call_1",
                        toolName = "reply_notification",
                        summary = "Balas notif",
                        reason = "Konfirmasi",
                    ),
                ),
            ),
        )
        assertEquals(View.GONE, controller.cancelActionContainerForTest()?.visibility)
        assertEquals(View.GONE, controller.pillCancelButtonForTest()?.visibility)

        controller.removeOverlayForTest()
        assertNull("cancelActionContainer must be cleared on detach", controller.cancelActionContainerForTest())
        assertNull("pillCancelButton must be cleared on detach", controller.pillCancelButtonForTest())
        assertFalse(controller.isVisible())
        assertTrue(statusEvents.any { it.first && it.second == null })
        assertTrue(statusEvents.any { !it.first && it.second == null })

        // Verify attach error is honestly logged & surfaced via callback when WindowManager throws.
        val throwingWm = Proxy.newProxyInstance(
            WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java),
        ) { _, method, _ ->
            if (method.name == "addView") {
                throw SecurityException("overlay token denied")
            }
            null
        } as WindowManager
        val failingController = LiveOverlayController(app)
        val field = LiveOverlayController::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
        field.set(failingController, throwingWm)
        val failEvents = mutableListOf<Pair<Boolean, String?>>()
        failingController.onOverlayStatusChanged = { visible, err -> failEvents.add(visible to err) }

        failingController.attachOverlayForTest()
        assertFalse(failingController.isVisible())
        assertNotNull(failingController.lastAttachError())
        assertTrue(failingController.lastAttachError()!!.contains("SecurityException"))
        assertEquals(1, failEvents.size)
        assertFalse(failEvents[0].first)
        assertTrue(failEvents[0].second!!.contains("overlay token denied"))
    }

    @Test
    fun `LivePersonalSenseTools capture callback fails fast on failure and sequence abort`() {
        var failedCount = 0
        val cb = LivePersonalSenseTools.createFailFastCaptureCallback { failedCount += 1 }
        val declared = cb.javaClass.declaredMethods.map { it.name }.toSet()
        assertTrue(declared.contains("onCaptureFailed"))
        assertTrue(declared.contains("onCaptureSequenceAborted"))

        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        val req = unsafe.allocateInstance(CaptureRequest::class.java) as CaptureRequest
        val failure = unsafe.allocateInstance(CaptureFailure::class.java) as CaptureFailure
        val dummySession = object : CameraCaptureSession() {
            override fun getDevice(): android.hardware.camera2.CameraDevice = throw UnsupportedOperationException()
            override fun prepare(surface: android.view.Surface) = Unit
            override fun finalizeOutputConfigurations(outputConfigs: MutableList<android.hardware.camera2.params.OutputConfiguration>) = Unit
            override fun capture(request: CaptureRequest, listener: CaptureCallback?, handler: android.os.Handler?): Int = 0
            override fun captureBurst(requests: MutableList<CaptureRequest>, listener: CaptureCallback?, handler: android.os.Handler?): Int = 0
            override fun setRepeatingRequest(request: CaptureRequest, listener: CaptureCallback?, handler: android.os.Handler?): Int = 0
            override fun setRepeatingBurst(requests: MutableList<CaptureRequest>, listener: CaptureCallback?, handler: android.os.Handler?): Int = 0
            override fun stopRepeating() = Unit
            override fun abortCaptures() = Unit
            override fun isReprocessable(): Boolean = false
            override fun getInputSurface(): android.view.Surface? = null
            override fun close() = Unit
        }

        cb.onCaptureFailed(dummySession, req, failure)
        assertEquals(1, failedCount)

        cb.onCaptureSequenceAborted(dummySession, 7)
        assertEquals(2, failedCount)
    }

    @Test
    fun `LiveToolRegistry and LivePromptCatalog stay aligned at 53 tools with max_steps 16 and highlight_screen_area`() {
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS)
        val openAppDesc = LiveToolRegistry.resolve("open_app")!!.description
        val setAlarmDesc = LiveToolRegistry.resolve("set_alarm")!!.description
        assertTrue(openAppDesc.contains("max_steps=16"))
        assertFalse(openAppDesc.contains("max_steps=12"))
        assertTrue(setAlarmDesc.contains("max_steps=16"))
        assertFalse(setAlarmDesc.contains("max_steps=12"))

        val highlightDesc = LiveToolRegistry.resolve("highlight_screen_area")
        val aliasDesc = LiveToolRegistry.resolve("annotate_screen")
        assertNotNull(highlightDesc)
        assertEquals(highlightDesc?.name, aliasDesc?.name)

        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            interactionMode = LiveInteractionMode.OBROLAN,
        )
        assertTrue(prompt.contains("53 TOOLS"))
        assertTrue(prompt.contains("highlight_screen_area"))
    }

    @Test
    fun `SkyDive screen annotations clamp, cap, draw safely on Canvas, clear, and dispatch via orchestrator`() = runTest {
        val controller = LiveCursorOverlayController(app, isAccessibilityServiceContext = false)
        controller.setState(enabled = true, liveSessionActive = true)

        val circle = controller.showAnnotation(
            styleRaw = "circle",
            px = 540f,
            py = 960f,
            widthPx = 200f,
            heightPx = 200f,
            label = "Tombol Simpan yang sangat panjang sekali melebihi batas",
            colorKey = "emerald",
            durationMs = 4_000L,
        )
        assertNotNull(circle)
        assertEquals("circle", circle!!.style)
        assertEquals("emerald", circle.colorKey)
        assertTrue(circle.label.length <= 32)

        val box = controller.showAnnotation(
            styleRaw = "box",
            px = 200f,
            py = 300f,
            widthPx = 240f,
            heightPx = 100f,
            label = "Kolom Cari",
            colorKey = "amber",
        )
        assertNotNull(box)
        val arrow = controller.showAnnotation(
            styleRaw = "arrow",
            px = 900f,
            py = 1800f,
            endPx = 650f,
            endPy = 1500f,
            label = "Ketuk di sini",
            colorKey = "red",
        )
        assertNotNull(arrow)
        assertEquals(3, controller.activeAnnotationsForTest().size)

        // Render safely to an offscreen Android Bitmap/Canvas to confirm zero drawing crashes.
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        controller.drawOverlayForTest(canvas, 1080, 2400)
        bmp.recycle()

        // Cap active annotations at 6.
        repeat(8) { idx ->
            controller.showAnnotation("circle", px = 100f + idx * 40f, py = 500f, label = "A$idx")
        }
        assertEquals(6, controller.activeAnnotationsForTest().size)

        // Invalid style returns null.
        assertNull(controller.showAnnotation("triangle", px = 100f, py = 100f))

        // Clear removes all active annotations.
        controller.showAnnotation("clear", px = 0f, py = 0f)
        assertTrue(controller.activeAnnotationsForTest().isEmpty())

        // Dispatch via LiveHarnessOrchestrator using alias annotate_screen and canonical clear.
        val fakeSvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = com.adamstudio.workspace.service.LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )
        }
        val svcField = LiveDeviceControlService::class.java.getDeclaredField("_cursorOverlayController").apply { isAccessible = true }
        svcField.set(fakeSvc, controller)

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                requestImmediateFrame = {},
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        val drawRes = orchestrator.executeStep(
            "annotate_screen",
            JSONObject()
                .put("style", "box")
                .put("x", 500)
                .put("y", 500)
                .put("coord_space", "normalized")
                .put("label", "Target")
                .toString(),
        ).result
        assertTrue(drawRes.responseJson.optBoolean("ok"))
        assertEquals("box", drawRes.responseJson.optString("style"))
        assertEquals(1, controller.activeAnnotationsForTest().size)

        val badRes = orchestrator.executeStep(
            "highlight_screen_area",
            JSONObject().put("style", "star").put("px", 100).put("py", 100).toString(),
        ).result
        assertFalse(badRes.responseJson.optBoolean("ok"))

        val clearRes = orchestrator.executeStep(
            "highlight_screen_area",
            JSONObject().put("style", "clear").toString(),
        ).result
        assertTrue(clearRes.responseJson.optBoolean("ok"))
        assertTrue(clearRes.responseJson.optBoolean("cleared"))
        assertTrue(controller.activeAnnotationsForTest().isEmpty())

        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `instant manual takeover triggers only on human interaction outside AI gesture grace window`() {
        val ownPkg = "com.adamstudio.workspace"
        val userApp = "com.whatsapp"
        val bankApp = "id.co.bri.brimo"

        assertTrue(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = true,
                eventType = AccessibilityEvent.TYPE_VIEW_CLICKED,
                eventPackage = userApp,
                ownPackage = ownPkg,
                isSensitivePackage = false,
                isWithinAiWindow = false,
            ),
        )
        assertTrue(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = true,
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED,
                eventPackage = userApp,
                ownPackage = ownPkg,
                isSensitivePackage = false,
                isWithinAiWindow = false,
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertTrue(
                LiveDeviceControlBridge.shouldTriggerManualTakeover(
                    missionActive = true,
                    eventType = AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
                    eventPackage = userApp,
                    ownPackage = ownPkg,
                    isSensitivePackage = false,
                    isWithinAiWindow = false,
                ),
            )
        }

        // Guarded false-positive cases:
        assertFalse(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = false,
                eventType = AccessibilityEvent.TYPE_VIEW_CLICKED,
                eventPackage = userApp,
                ownPackage = ownPkg,
                isSensitivePackage = false,
                isWithinAiWindow = false,
            ),
        )
        assertFalse(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = true,
                eventType = AccessibilityEvent.TYPE_VIEW_CLICKED,
                eventPackage = userApp,
                ownPackage = ownPkg,
                isSensitivePackage = false,
                isWithinAiWindow = true,
            ),
        )
        assertFalse(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = true,
                eventType = AccessibilityEvent.TYPE_VIEW_CLICKED,
                eventPackage = ownPkg,
                ownPackage = ownPkg,
                isSensitivePackage = false,
                isWithinAiWindow = false,
            ),
        )
        assertFalse(
            LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = true,
                eventType = AccessibilityEvent.TYPE_VIEW_CLICKED,
                eventPackage = bankApp,
                ownPackage = ownPkg,
                isSensitivePackage = true,
                isWithinAiWindow = false,
            ),
        )

        // End-to-end hook via LiveDeviceControlService.onAccessibilityEvent
        var triggeredCount = 0
        var lastPkg = ""
        LiveDeviceControlBridge.onUserManualTakeover = { pkg ->
            triggeredCount += 1
            lastPkg = pkg
        }
        LiveDeviceControlBridge.setUiMissionActive(true)
        val svc = object : LiveDeviceControlService() {}

        val clickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
            packageName = userApp
        }
        svc.onAccessibilityEvent(clickEvent)
        clickEvent.recycle()
        assertEquals(1, triggeredCount)
        assertEquals(userApp, lastPkg)

        // During AI gesture grace window, echoed click MUST NOT trigger takeover.
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
        LiveDeviceControlBridge.setUiMissionActive(true)
        LiveDeviceControlBridge.markAiGestureDispatch(graceWindowMs = 800L)
        val aiEchoEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
            packageName = userApp
        }
        svc.onAccessibilityEvent(aiEchoEvent)
        aiEchoEvent.recycle()
        assertEquals(1, triggeredCount)
    }

    @Test
    fun `runUiNavigatorMission captures concurrently, polls start_app adaptively, and resets uiMissionActive on cancel`() = runBlocking {
        val activeDuringPlanner = AtomicBoolean(false)
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val bothArrived = CompletableDeferred<Unit>()
        val launchPolls = AtomicInteger(0)
        var totalSettleDelayMs = 0L

        val fakeSvc = object : LiveDeviceControlService() {
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                if (cur >= 2 && !bothArrived.isCompleted) bothArrived.complete(Unit)
                Thread.sleep(60L)
                inFlight.decrementAndGet()
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.settings")
                    .put("elementCount", 1)
                    .put(
                        "elements",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("text", "Wi-Fi")
                                .put("px", 500)
                                .put("py", 600)
                                .put("checked", true),
                        ),
                    )
            }

            override fun extractScreenDigest(maxItems: Int): JSONObject {
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                if (cur >= 2 && !bothArrived.isCompleted) bothArrived.complete(Unit)
                Thread.sleep(60L)
                inFlight.decrementAndGet()
                return JSONObject().put("ok", true).put("digestText", "Wi-Fi aktif")
            }
        }

        val runtime = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { fakeSvc },
            requestImmediateFrame = {},
            foregroundPackageProvider = {
                val n = launchPolls.getAndIncrement()
                if (n == 0) "com.android.launcher" else "com.android.settings"
            },
            settleDelayFn = { ms -> totalSettleDelayMs += ms },
            latestFrameJpegProvider = { byteArrayOf(1, 2, 3, 4) },
            uiPlannerWithImage = { _, _ ->
                activeDuringPlanner.set(LiveDeviceControlBridge.isUiMissionActive())
                Result.success("""{"done":true,"verification":"Wi-Fi aktif di layar","summary":"Selesai"}""")
            },
        )

        val res = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "buka pengaturan wifi",
            maxStepsRaw = 6,
            startAppRaw = "Pengaturan",
            runtime = runtime,
            openAppHandler = {
                LiveActionExecutionResult(
                    summaryLabel = "Membuka Pengaturan",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("packageName", "com.android.settings"),
                )
            },
            executeStepFn = { _, _ ->
                LiveActionExecutionResult("ok", JSONObject().put("ok", true))
            },
        )

        assertTrue(res.responseJson.optBoolean("ok"))
        assertTrue("uiMissionActive must be true while mission runs", activeDuringPlanner.get())
        assertFalse("uiMissionActive must reset to false after mission completes", LiveDeviceControlBridge.isUiMissionActive())
        assertTrue("Pre-step capture should execute concurrently (maxConcurrent=${maxConcurrent.get()})", maxConcurrent.get() >= 2)
        assertEquals("Adaptive start_app polling should exit immediately once target package appears", 0L, totalSettleDelayMs)

        // Verify uiMissionActive resets even when cancelled mid-mission.
        val started = CompletableDeferred<Unit>()
        val job = launch {
            LiveSubAgentEngine.runUiNavigatorMission(
                goalRaw = "tunggu terus",
                maxStepsRaw = 4,
                startAppRaw = "",
                runtime = runtime.copy(
                    uiPlannerWithImage = { _, _ ->
                        started.complete(Unit)
                        delay(5_000L)
                        Result.success("""{"done":true,"verification":"done"}""")
                    },
                ),
                openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
                executeStepFn = { _, _ -> LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            )
        }
        started.await()
        assertTrue(LiveDeviceControlBridge.isUiMissionActive())
        job.cancel(CancellationException("user cancelled"))
        job.join()
        assertFalse("uiMissionActive must reset on CancellationException", LiveDeviceControlBridge.isUiMissionActive())
    }

    @Test
    fun `LiveSessionSheet shows WebRTC voice-only notice pill with 1-tap switch to WebSocket`() {
        var switchedToWs = false
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                    ),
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
                    onSwitchToWebSocket = { switchedToWs = true },
                )
            }
        }

        composeRule.onNodeWithTag("live_duplex_voice_only_note").assertIsDisplayed()
        composeRule.onNodeWithTag("live_webrtc_switch_ws_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(switchedToWs)
    }
}
