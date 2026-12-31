package com.adamstudio.workspace

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.WindowManager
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
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end Robolectric verification for all 5 Category A cursor-stuck root causes:
 * 1. Animation timeout cancellation, pointer snapping, ripple sync, and superseded-move safety.
 * 2. Overlay attach-state listener order and unconditional detach cleanup + re-attach recovery.
 * 3. Bounded chained scroll gesture timeout (no silent hang / no duplicate stroke) and blocking tool preemption.
 * 4. Clearing stale `lastCompletedUserUtterance` across turns while preserving in-turn utterance.
 * 5. Sensitive action approval timeout releasing `toolExecutionMutex` cleanly (plus approve/deny paths).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveCursorStuckCategoryAFixesE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
    }

    // -------------------------------------------------------------------------
    // Bug #1: Animator timeout cancels stale animator, snaps pointer, syncs ripple,
    // and superseded Move B does not flash back to Move A's coordinates.
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `bug1 moveToAndAwait timeout cancels stale animator snaps cursor view and keeps ripple in sync`() = runBlocking {
        val statusEvents = CopyOnWriteArrayList<Triple<Boolean, String, String?>>()
        val capturedView = AtomicReference<View?>()
        val controller = object : LiveCursorOverlayController(
            context = app,
            isAccessibilityServiceContext = true,
        ) {
            override fun canDrawFallbackOverlay(): Boolean = false
        }.also {
            it.onOverlayStatusChanged = { attached, mode, err -> statusEvents.add(Triple(attached, mode, err)) }
        }
        controller.allowBlockingAwaitOnRobolectricForTest = true
        controller.addViewOverrideForTest = { _, view, _ ->
            capturedView.set(view)
        }

        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.isOverlayAttached())
        val view = capturedView.get()
        assertNotNull(view)

        // Start a move without idling the main looper so ValueAnimator never ticks -> forces real timeout path.
        withTimeout(1_500L) {
            controller.moveToAndAwait(px = 640f, py = 1320f, awaitArrival = true, actionLabel = "Ketuk")
        }
        shadowOf(Looper.getMainLooper()).idle()

        // After timeout + main drain, both stored coords and rendered view pointer must snap to target (not stuck at old pos).
        val pos = controller.currentPosition()
        assertNotNull(pos)
        assertEquals(640f, pos!!.first, 1f)
        assertEquals(1320f, pos.second, 1f)
        assertEquals(640f, readFloatField(view!!, "pointerX"), 1f)
        assertEquals(1320f, readFloatField(view, "pointerY"), 1f)
        assertEquals(false, readBooleanField(view, "isMovingGlow"))

        // Trigger tap ripple at a new coordinate with no running moveAnimator -> pointer must snap to match ripple.
        controller.triggerTapRipple(px = 280f, py = 920f, doubleTap = false, actionLabel = "Ketuk")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(280f, readFloatField(view, "pointerX"), 1f)
        assertEquals(920f, readFloatField(view, "pointerY"), 1f)
        assertEquals(280f, readFloatField(view, "rippleX"), 1f)
        assertEquals(920f, readFloatField(view, "rippleY"), 1f)

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `bug1 superseded moveA never snaps back over moveB on cancel or end`() = runBlocking {
        val capturedView = AtomicReference<View?>()
        val controller = object : LiveCursorOverlayController(
            context = app,
            isAccessibilityServiceContext = true,
        ) {
            override fun canDrawFallbackOverlay(): Boolean = false
        }
        controller.allowBlockingAwaitOnRobolectricForTest = true
        controller.addViewOverrideForTest = { _, view, _ ->
            capturedView.set(view)
        }

        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        val view = capturedView.get()!!

        // Start Move A on background coroutine (blocks until main looper ticks or Move B preempts it).
        val moveA = async(Dispatchers.IO) {
            controller.moveToAndAwait(px = 180f, py = 400f, awaitArrival = true, actionLabel = "A")
        }
        delay(25L)
        // Supersede with Move B on main thread before Move A finishes.
        controller.moveToAndAwait(px = 860f, py = 1840f, awaitArrival = false, actionLabel = "B")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(150L))
        moveA.await()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50L))

        // Move B's coordinates must win without Move A's onAnimationCancel/onAnimationEnd/timeout clobbering them.
        val pos = controller.currentPosition()!!
        assertEquals(860f, pos.first, 1f)
        assertEquals(1840f, pos.second, 1f)
        assertEquals(860f, readFloatField(view, "pointerX"), 1f)
        assertEquals(1840f, readFloatField(view, "pointerY"), 1f)

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // -------------------------------------------------------------------------
    // Bug #2: Attach listener registered BEFORE addView; detach before
    // onViewAttachedToWindow resets isAttached=false, wakes pending move, and re-attaches.
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `bug2 listener registered before addView and detach before attach-callback resets state and recovers`() = runBlocking {
        val statusEvents = CopyOnWriteArrayList<Triple<Boolean, String, String?>>()
        val attachedViews = CopyOnWriteArrayList<View>()
        val listenerCountAtAddView = AtomicInteger(-1)
        val controller = object : LiveCursorOverlayController(
            context = app,
            isAccessibilityServiceContext = true,
        ) {
            override fun canDrawFallbackOverlay(): Boolean = false
        }.also {
            it.onOverlayStatusChanged = { attached, mode, err -> statusEvents.add(Triple(attached, mode, err)) }
        }
        controller.allowBlockingAwaitOnRobolectricForTest = true
        controller.addViewOverrideForTest = { _, view, _ ->
            // Verify attach state listener is already installed at addView time (no missed detach race).
            listenerCountAtAddView.set(countAttachListeners(view))
            attachedViews.add(view)
        }

        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.isOverlayAttached())
        assertTrue("AttachStateChangeListener must be registered BEFORE addView", listenerCountAtAddView.get() >= 1)
        val firstView = attachedViews.first()

        // Launch a suspended move coroutine so we also verify detach resumes activeMoveContinuation promptly.
        val pendingMove = async(Dispatchers.IO) {
            controller.moveToAndAwait(px = 500f, py = 1000f, awaitArrival = true, actionLabel = "Menunggu")
        }
        delay(20L)

        // Simulate OS detaching the view BEFORE onViewAttachedToWindow ever fired.
        dispatchDetachedFromWindow(firstView)
        shadowOf(Looper.getMainLooper()).idle()

        withTimeout(1_000L) {
            pendingMove.await()
        }
        assertFalse("Unexpected detach before attach callback must reset isAttached=false", controller.isOverlayAttached())
        assertEquals(LiveCursorOverlayController.MODE_NONE, controller.overlayMode())
        assertTrue(statusEvents.any { !it.first && it.third?.contains("dilepas", ignoreCase = true) == true })

        // Subsequent wake/setState MUST re-attach a fresh view cleanly.
        controller.pulseActionWake(liveSessionActive = true, actionLabel = "Bangun")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Controller must re-attach cleanly after unexpected detach", controller.isOverlayAttached())
        assertEquals(2, attachedViews.size)
        assertEquals(LiveCursorOverlayController.MODE_ACCESSIBILITY, controller.overlayMode())

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `bug2 fallback overlay path also registers listener before addView and cleans up on addView failure`() {
        val listenerCountAtFallbackAdd = AtomicInteger(-1)
        val failFallback = AtomicBoolean(false)
        val capturedFallbackView = AtomicReference<View?>()

        val controller = object : LiveCursorOverlayController(
            context = app,
            isAccessibilityServiceContext = false,
        ) {
            override fun canDrawFallbackOverlay(): Boolean = true
        }
        controller.addViewOverrideForTest = { _, view, _ ->
            listenerCountAtFallbackAdd.set(countAttachListeners(view))
            capturedFallbackView.set(view)
            if (failFallback.get()) {
                throw WindowManager.BadTokenException("simulated token failure")
            }
        }

        // Failure case: listener must be removed cleanly and state stays unattached.
        failFallback.set(true)
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.isOverlayAttached())
        assertEquals(0, countAttachListeners(capturedFallbackView.get()!!))

        // Success case: listener present before addView and detach resets overlay cleanly.
        failFallback.set(false)
        controller.setState(enabled = true, liveSessionActive = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.isOverlayAttached())
        assertEquals(LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK, controller.overlayMode())
        assertTrue(listenerCountAtFallbackAdd.get() >= 1)

        dispatchDetachedFromWindow(capturedFallbackView.get()!!)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.isOverlayAttached())
    }

    // -------------------------------------------------------------------------
    // Bug #3: dispatchHumanScrollGesture timeout (no hang, no duplicate stroke),
    // and coordinator preemption of stuck blocking tools without cancelling siblings.
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `bug3 dispatchHumanScrollGesture times out cleanly when OS drops callback and skips duplicate stroke`() = runBlocking {
        val dispatchCount = AtomicInteger(0)
        val spySvc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 160)
        }
        // Robolectric ShadowAccessibilityService captures gestures without invoking GestureResultCallback unless we trigger it.
        val shadowSvc = shadowOf(spySvc as AccessibilityService)
        val timing = LiveGeometryGuard.ScrollGestureTiming(
            moveDurationMs = 200L,
            endHoldMs = 120L,
        )
        val startMs = System.currentTimeMillis()
        val ok = withTimeout(1_500L) {
            spySvc.dispatchHumanScrollGesture(
                coords = floatArrayOf(540f, 1800f, 540f, 700f),
                timing = timing,
                useSingleStroke = false,
                chainedTimeoutOverrideMs = 150L,
            )
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        dispatchCount.set(shadowSvc.gesturesDispatched.size)

        assertFalse("Timed-out chained scroll must return false honestly", ok)
        assertTrue("Timeout must return quickly, took ${elapsedMs}ms", elapsedMs < 1_000L)
        assertEquals(
            "Timeout must NOT fire a duplicate fallback gesture stroke after a hung move stroke",
            1,
            dispatchCount.get(),
        )
    }

    @Test
    fun `bug3 fresh command preempts stuck blocking scroll tool while keeping batched siblings alive`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyPreemptBlockingTool12345",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                    liveDeviceControlEnabled = true,
                    liveInteractionMode = LiveInteractionMode.KENDALI,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val swipeCancelled = AtomicBoolean(false)
            val executedNames = CopyOnWriteArrayList<String>()
            val swipeStarted = AtomicBoolean(false)

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    executedNames.add(name)
                    if (name == "swipe_scroll") {
                        swipeStarted.set(true)
                        try {
                            delay(30_000L)
                        } catch (e: CancellationException) {
                            swipeCancelled.set(true)
                            throw e
                        }
                    }
                    return LiveActionExecutionResult(
                        summaryLabel = "OK $name",
                        responseJson = JSONObject().put("ok", true).put("tool", name),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeWs.connectCount == 1 }
            val cb = fakeWs.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1. Start a hung swipe_scroll holding toolExecutionMutex.
            cb.onToolCalls(listOf(LiveToolCall(id = "stuck-scroll-1", name = "swipe_scroll", argsJson = """{"direction":"down"}""")))
            awaitCondition { swipeStarted.get() }

            // 2. Fresh batched command arrives: must preempt stuck-scroll-1 ONCE before launching batch
            //    so BOTH batch siblings (tap_screen + global_action) execute cleanly without cancelling each other!
            cb.onToolCalls(
                listOf(
                    LiveToolCall(id = "batch-1", name = "tap_screen", argsJson = """{"px":540,"py":1000,"coord_space":"pixel"}"""),
                    LiveToolCall(id = "batch-2", name = "global_action", argsJson = """{"action":"home"}"""),
                ),
            )
            awaitCondition { swipeCancelled.get() }
            awaitCondition {
                fakeWs.toolResponses.any { it.first == "stuck-scroll-1" } &&
                    fakeWs.toolResponses.any { it.first == "batch-1" } &&
                    fakeWs.toolResponses.any { it.first == "batch-2" }
            }
            assertTrue("Stuck swipe_scroll must be cancelled when new command arrives", swipeCancelled.get())
            val cancelResp = fakeWs.toolResponses.firstOrNull { it.first == "stuck-scroll-1" }
            assertNotNull("Cancelled scroll must send honest cancelledByUser response", cancelResp)
            assertTrue(cancelResp!!.third.optBoolean("cancelledByUser", false))
            assertTrue(fakeWs.toolResponses.first { it.first == "batch-1" }.third.optBoolean("ok", false))
            assertTrue(fakeWs.toolResponses.first { it.first == "batch-2" }.third.optBoolean("ok", false))

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Bug #4: onTurnComplete & clearTranscripts clear stale lastCompletedUserUtterance
    // while keeping active utterance intact for multiple calls within the same turn.
    // -------------------------------------------------------------------------

    @Test
    fun `bug4 onTurnComplete and clearTranscripts clear stale utterance without breaking in-turn calls`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyStaleUtteranceFix12345",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                    liveDeviceControlEnabled = true,
                    liveInteractionMode = LiveInteractionMode.KENDALI,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val observedUtterances = CopyOnWriteArrayList<Pair<String, String>>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    observedUtterances.add(name to activeUserUtterance)
                    return LiveActionExecutionResult(
                        summaryLabel = "Done $name",
                        responseJson = JSONObject().put("ok", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeWs.connectCount == 1 }
            val cb = fakeWs.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Turn 1: user gives utterance -> two sequential tool calls in the SAME turn both see it.
            cb.onInputTranscription("klik gambar dari Pak Sadewa", finished = true)
            cb.onToolCalls(listOf(LiveToolCall(id = "t1-obs", name = "observe_screen", argsJson = "{}")))
            awaitCondition { observedUtterances.size == 1 }
            cb.onToolCalls(listOf(LiveToolCall(id = "t1-tap", name = "tap_screen", argsJson = """{"px":520,"py":900,"coord_space":"pixel"}""")))
            awaitCondition { observedUtterances.size == 2 }
            assertEquals("klik gambar dari Pak Sadewa", observedUtterances[0].second)
            assertEquals("klik gambar dari Pak Sadewa", observedUtterances[1].second)

            // Turn 1 ends -> stale utterance MUST be cleared.
            cb.onTurnComplete()
            assertEquals("", fakeExecutor.activeUserUtterance)

            // Turn 2: tool call arrives before fresh inputTranscription -> MUST see "" (no Turn 1 leak!).
            cb.onToolCalls(listOf(LiveToolCall(id = "t2-home", name = "global_action", argsJson = """{"action":"home"}""")))
            awaitCondition { observedUtterances.size == 3 }
            assertEquals("", observedUtterances[2].second)

            // clearTranscripts also clears stale utterance cleanly.
            cb.onInputTranscription("buka pengaturan", finished = true)
            assertEquals("buka pengaturan", fakeExecutor.activeUserUtterance)
            coordinator.clearTranscripts()
            assertEquals("", fakeExecutor.activeUserUtterance)

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Bug #5: pendingApprovalDeferred timeout releases toolExecutionMutex cleanly,
    // clears pendingActionApproval UI state, and keeps approve/deny happy paths working.
    // -------------------------------------------------------------------------

    @Test
    fun `bug5 approval timeout clears UI emits honest error and releases mutex for next command`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyApprovalTimeoutE2e12345",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                    liveDeviceControlEnabled = true,
                    liveConfirmSensitiveActions = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val executedTools = CopyOnWriteArrayList<String>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    executedTools.add(name)
                    return LiveActionExecutionResult(
                        summaryLabel = "Executed $name",
                        responseJson = JSONObject().put("ok", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                approvalTimeoutMs = 150L,
            )

            coordinator.startLiveSession()
            awaitCondition { fakeWs.connectCount == 1 }
            val cb = fakeWs.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            var currentPkg = "com.bca.mobile"
            val fakeSvc = object : LiveDeviceControlService() {
                override fun getCurrentForegroundPackage(): String = currentPkg
            }
            LiveDeviceControlBridge.setService(fakeSvc)

            // 1. Trigger a sensitive action (tap_screen inside banking app com.bca.mobile).
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "sensitive-timeout-1",
                        name = "tap_screen",
                        argsJson = """{"px":540,"py":1200,"coord_space":"pixel"}""",
                    ),
                ),
            )
            awaitCondition(timeoutMs = 1_500L) {
                fakeWs.toolResponses.any { it.first == "sensitive-timeout-1" }
            }
            val timeoutResp = fakeWs.toolResponses.first { it.first == "sensitive-timeout-1" }.third
            assertFalse("Timed-out approval must return ok=false", timeoutResp.optBoolean("ok", true))
            assertTrue("Must mark timedOut=true", timeoutResp.optBoolean("timedOut", false))
            assertTrue("Must mark approvalTimedOut=true", timeoutResp.optBoolean("approvalTimedOut", false))
            assertNull("Pending approval UI must clear on timeout", coordinator.uiState.value.pendingActionApproval)
            assertTrue(
                "Transcript must record honest approval timeout",
                coordinator.uiState.value.transcripts.any { it.role == "action" && it.text.contains("Waktu konfirmasi habis") },
            )
            assertTrue("Timed-out sensitive action must NOT execute", executedTools.isEmpty())

            // 2. Very next non-sensitive tool MUST run immediately (proves toolExecutionMutex is unlocked!).
            currentPkg = "com.android.settings"
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "after-timeout-1",
                        name = "global_action",
                        argsJson = """{"action":"home"}""",
                    ),
                ),
            )
            awaitCondition(timeoutMs = 1_500L) {
                fakeWs.toolResponses.any { it.first == "after-timeout-1" }
            }
            assertTrue(fakeWs.toolResponses.first { it.first == "after-timeout-1" }.third.optBoolean("ok", false))
            assertEquals(listOf("global_action"), executedTools.toList())

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `bug5 approval approve and deny happy paths remain intact with timeout configured`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyApprovalPathsE2e12345",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                    liveDeviceControlEnabled = true,
                    liveConfirmSensitiveActions = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val executedIds = CopyOnWriteArrayList<String>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    executedIds.add("$name:$argsJson")
                    return LiveActionExecutionResult(
                        summaryLabel = "Executed $name",
                        responseJson = JSONObject().put("ok", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                approvalTimeoutMs = 5_000L,
            )

            coordinator.startLiveSession()
            awaitCondition { fakeWs.connectCount == 1 }
            val cb = fakeWs.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            val fakeSvc = object : LiveDeviceControlService() {
                override fun getCurrentForegroundPackage(): String = "com.bca.mobile"
            }
            LiveDeviceControlBridge.setService(fakeSvc)

            // Deny path
            cb.onToolCalls(listOf(LiveToolCall(id = "deny-1", name = "tap_screen", argsJson = """{"px":100,"py":200,"coord_space":"pixel"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "deny-1" }
            coordinator.denyPendingAction()
            awaitCondition { fakeWs.toolResponses.any { it.first == "deny-1" } }
            val denyResp = fakeWs.toolResponses.first { it.first == "deny-1" }.third
            assertFalse(denyResp.optBoolean("ok", true))
            assertTrue(denyResp.optBoolean("deniedByUser", false))
            assertFalse(denyResp.optBoolean("approvalTimedOut", false))
            assertTrue(executedIds.isEmpty())

            // Approve path
            cb.onToolCalls(listOf(LiveToolCall(id = "approve-1", name = "tap_screen", argsJson = """{"px":300,"py":400,"coord_space":"pixel"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "approve-1" }
            coordinator.approvePendingAction()
            awaitCondition { fakeWs.toolResponses.any { it.first == "approve-1" } }
            assertTrue(fakeWs.toolResponses.first { it.first == "approve-1" }.third.optBoolean("ok", false))
            assertEquals(1, executedIds.size)

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun readFloatField(target: Any, name: String): Float {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.getFloat(target)
    }

    private fun readBooleanField(target: Any, name: String): Boolean {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.getBoolean(target)
    }

    private fun countAttachListeners(view: View): Int {
        val getListenerInfo = View::class.java.getDeclaredMethod("getListenerInfo")
        getListenerInfo.isAccessible = true
        val info = getListenerInfo.invoke(view) ?: return 0
        val field = info.javaClass.getDeclaredField("mOnAttachStateChangeListeners")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val list = field.get(info) as? java.util.List<View.OnAttachStateChangeListener>
        return list?.size ?: 0
    }

    private fun dispatchDetachedFromWindow(view: View) {
        val method = View::class.java.getDeclaredMethod("dispatchDetachedFromWindow")
        method.isAccessible = true
        method.invoke(view)
    }

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeLiveTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsTextInput: Boolean,
        override val supportsRawVideoTrack: Boolean,
    ) : GeminiLiveClient(OkHttpClient()) {
        val callbacks = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        @Volatile var connectCount: Int = 0
        private var connectedFlag = false

        override val isConnected: Boolean
            get() = connectedFlag

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCount += 1
            this.callbacks.add(callbacks)
            connectedFlag = true
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return true
        }

        override fun disconnect() {
            connectedFlag = false
        }

        override fun currentRouteLabel(): String = "Test"
    }

    private class FakeAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun stop() {}
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        private val settingsFlow: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: java.util.concurrent.ConcurrentHashMap<String, Mutex> = java.util.concurrent.ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "conv-cursor-stuck"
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
