package com.adamstudio.workspace

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.harness.live.LiveProactiveGoalEngine
import com.adamstudio.workspace.harness.live.LiveProactiveGoalEngine.GoalStatus
import com.adamstudio.workspace.harness.live.LiveProactiveGoalEngine.ProactiveAction
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class LiveAuditCategoryAAndProactiveE2eTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    // ── Category A Bug Fixes ────────────────────────────────────────────────

    @Test
    fun backupRules_excludeJarvisMemoryDataStore() {
        val dataExtractionXml = File("src/main/res/xml/data_extraction_rules.xml").readText()
        val fullBackupXml = File("src/main/res/xml/full_backup_content.xml").readText()

        val expectedRule = """<exclude domain="file" path="datastore/jarvis_memory_prefs.preferences_pb" />"""
        // Must appear in BOTH cloud-backup and device-transfer blocks in data_extraction_rules.xml
        val occurrences = Regex(Regex.escape(expectedRule)).findAll(dataExtractionXml).count()
        assertEquals("data_extraction_rules.xml must exclude jarvis memory in cloud-backup and device-transfer", 2, occurrences)
        assertTrue("full_backup_content.xml must exclude jarvis memory datastore", fullBackupXml.contains(expectedRule))
    }

    @Test
    fun privacyPause_staysPausedWhenTransientOverlayOpensOverSensitiveApp() {
        // Sensitive app event always pauses.
        assertTrue(
            LiveDeviceControlService.resolveEffectivePrivacyPause(
                eventPackage = "com.bca",
                eventIsSensitive = true,
                primaryAppPackage = "com.bca",
                primaryAppIsSensitive = true,
                ownPackage = "com.adamstudio.workspace",
                currentlyPaused = false,
            ),
        )
        // Non-sensitive SystemUI shade over sensitive app MUST stay paused.
        assertTrue(
            LiveDeviceControlService.resolveEffectivePrivacyPause(
                eventPackage = "com.android.systemui",
                eventIsSensitive = false,
                primaryAppPackage = "com.bca",
                primaryAppIsSensitive = true,
                ownPackage = "com.adamstudio.workspace",
                currentlyPaused = true,
            ),
        )
        // Transient IME / own-app overlay while primary package unknown and already paused stays paused.
        assertTrue(
            LiveDeviceControlService.resolveEffectivePrivacyPause(
                eventPackage = "com.google.android.inputmethod.latin",
                eventIsSensitive = false,
                primaryAppPackage = "",
                primaryAppIsSensitive = false,
                ownPackage = "com.adamstudio.workspace",
                currentlyPaused = true,
            ),
        )
        // Real switch to a non-sensitive primary app cleanly unpauses.
        assertFalse(
            LiveDeviceControlService.resolveEffectivePrivacyPause(
                eventPackage = "com.google.android.youtube",
                eventIsSensitive = false,
                primaryAppPackage = "com.google.android.youtube",
                primaryAppIsSensitive = false,
                ownPackage = "com.adamstudio.workspace",
                currentlyPaused = true,
            ),
        )
    }

    @Test
    fun frameScratch_copyCachedArgbFrame_isIsolatedUnderConcurrentSwaps() {
        val scratch = LiveScreenFrameEncoder.FrameScratch()
        val width = 8
        val height = 8
        val total = width * height
        val running = AtomicBoolean(true)
        val tornReadDetected = AtomicBoolean(false)
        val writerStarted = CountDownLatch(1)
        val snapshotCount = AtomicInteger(0)

        val writer = Thread {
            var colorIndex = 1
            while (running.get()) {
                val color = (0xFF shl 24) or (colorIndex * 0x010101 and 0x00FFFFFF)
                val buf = scratch.ensureCropPixels(total)
                buf.fill(color)
                scratch.swapCaptureToCache(width, height)
                if (colorIndex == 1) writerStarted.countDown()
                colorIndex = (colorIndex % 200) + 1
            }
        }
        writer.start()
        assertTrue(writerStarted.await(2, TimeUnit.SECONDS))

        repeat(400) {
            val copy = scratch.copyCachedArgbFrame()
            if (copy != null) {
                val first = copy.pixels[0]
                if (copy.pixels.any { it != first }) {
                    tornReadDetected.set(true)
                }
                snapshotCount.incrementAndGet()
            }
        }
        running.set(false)
        writer.join(2_000L)
        scratch.release()

        assertTrue("Expected at least one snapshot read", snapshotCount.get() > 0)
        assertFalse("copyCachedArgbFrame returned a torn frame during concurrent swaps", tornReadDetected.get())
        assertNull(scratch.copyCachedArgbFrame())
    }

    @Test
    fun interactionsParser_mismatchedExplicitIdOrKey_doesNotCollideWithSinglePendingCall() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()
        // Seed one pending call with id="call_A", index=0 and NO eager arguments so it stays in pendingCalls.
        val startEvents = parser.parse(
            """
            {
              "event_type": "step.start",
              "index": 0,
              "step": {
                "type": "function_call",
                "id": "call_A",
                "name": "open_app"
              }
            }
            """.trimIndent(),
        )
        assertTrue(startEvents.isEmpty())

        // A delta with an EXPLICIT different id/index must NOT mutate or cancel call_A.
        val mismatchedDelta = parser.parse(
            """
            {
              "event_type": "step.delta",
              "index": 1,
              "delta": {
                "type": "function_call_arguments",
                "id": "call_B",
                "arguments_delta": "{\"app_name\":\"BROKEN\"}"
              }
            }
            """.trimIndent(),
        )
        assertTrue(mismatchedDelta.isEmpty())

        val mismatchedCancel = parser.parse(
            """
            {
              "event_type": "step.cancelled",
              "index": 1,
              "step": {"id": "call_B"}
            }
            """.trimIndent(),
        )
        // call_A must still be intact; mismatchedCancel only cancels call_B (not call_A).
        assertTrue(
            mismatchedCancel.none { ev ->
                ev is LiveServerEvent.ToolCallCancelled && ev.ids.contains("call_A")
            },
        )

        // Matching delta for call_A populates the real argument.
        val matchingDelta = parser.parse(
            """
            {
              "event_type": "step.delta",
              "index": 0,
              "delta": {
                "type": "function_call_arguments",
                "id": "call_A",
                "arguments_delta": "{\"app_name\":\"You"
              }
            }
            """.trimIndent(),
        )
        assertTrue(matchingDelta.isEmpty())

        // Completing index=0 must yield the untouched call_A with app_name="YouTube".
        parser.parse(
            """
            {
              "event_type": "step.delta",
              "index": 0,
              "delta": {
                "type": "function_call_arguments",
                "id": "call_A",
                "arguments_delta": "Tube\"}"
              }
            }
            """.trimIndent(),
        ).let { evs ->
            val toolEv = evs.filterIsInstance<LiveServerEvent.ToolCall>().single()
            assertEquals(1, toolEv.calls.size)
            assertEquals("call_A", toolEv.calls[0].id)
            assertEquals("YouTube", JSONObject(toolEv.calls[0].argsJson).getString("app_name"))
        }
    }

    @Test
    fun interactionsParser_blankIdAndDefaultKey_stillMatchesSinglePendingCall() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()
        parser.parse(
            """
            {
              "event_type": "step.start",
              "step": {
                "type": "function_call",
                "name": "open_settings"
              }
            }
            """.trimIndent(),
        )
        val completeEvents = parser.parse(
            """
            {
              "event_type": "step.stop"
            }
            """.trimIndent(),
        )
        val toolEv = completeEvents.filterIsInstance<LiveServerEvent.ToolCall>().single()
        assertEquals("open_settings", toolEv.calls[0].name)
    }

    @Test
    fun cameraTimeoutRace_webRtcClose_andCursorHaloGuards_presentInSources() {
        val cameraSrc = File("src/main/java/com/adamstudio/workspace/service/LivePersonalSenseTools.kt").readText()
        assertTrue("onOpened must check closed under cameraLock", cameraSrc.contains("if (closed) {\n                                runCatching { cam.close() }\n                                return\n                            }"))

        val webrtcSrc = File("src/main/java/com/adamstudio/workspace/data/remote/GeminiLiveWebRtcClient.kt").readText()
        assertTrue("lastModelSpeaking must be @Volatile", webrtcSrc.contains("@Volatile\n    private var lastModelSpeaking: Boolean = false"))
        assertTrue("replaced DataChannel must close and dispose", webrtcSrc.contains("runCatching { old.close() }") && webrtcSrc.contains("runCatching { old.dispose() }"))

        val cursorSrc = File("src/main/java/com/adamstudio/workspace/service/LiveCursorOverlayController.kt").readText()
        val guardCount = Regex(Regex.escape("if (holdAnimator !== animation) return")).findAll(cursorSrc).count()
        assertEquals("Both onAnimationEnd and onAnimationCancel must check holdAnimator identity", 2, guardCount)
    }

    // ── GeminiLiveProtocol optional scheduling ──────────────────────────────

    @Test
    fun buildToolResponseJson_omitsSchedulingByDefault_andSerializesTopLevelWhenProvided() {
        val defaultJson = JSONObject(
            GeminiLiveProtocol.buildToolResponseJson("c1", "open_app", JSONObject().put("ok", true)),
        )
        val defaultFn = defaultJson.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertFalse("Default v1beta toolResponse must omit scheduling", defaultFn.has("scheduling"))

        val scheduledJson = JSONObject(
            GeminiLiveProtocol.buildToolResponseJson(
                id = "c2",
                name = "open_app",
                responseObj = JSONObject().put("ok", true),
                scheduling = "when_idle",
            ),
        )
        val scheduledFn = scheduledJson.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("WHEN_IDLE", scheduledFn.getString("scheduling"))
        assertFalse("scheduling must be top-level, not nested inside response", scheduledFn.getJSONObject("response").has("scheduling"))

        val invalidJson = JSONObject(
            GeminiLiveProtocol.buildToolResponseJson(
                id = "c3",
                name = "open_app",
                responseObj = JSONObject().put("ok", true),
                scheduling = "INVALID_VALUE",
            ),
        )
        val invalidFn = invalidJson.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertFalse("Invalid scheduling must be ignored", invalidFn.has("scheduling"))
    }

    // ── LiveProactiveGoalEngine Full State Machine ──────────────────────────

    @Test
    fun proactiveEngine_classifiesMultiStepVsSingleStepAndQuestions() {
        assertTrue(LiveProactiveGoalEngine.isMultiStepGoal("buka YouTube lalu cari lagu Coldplay"))
        assertTrue(LiveProactiveGoalEngine.isMultiStepGoal("masuk pengaturan terus nyalain wifi"))
        assertTrue(LiveProactiveGoalEngine.isMultiStepGoal("buka Chrome cari resep nasi goreng"))
        assertTrue(LiveProactiveGoalEngine.isMultiStepGoal("open settings and turn on bluetooth"))
        assertTrue(LiveProactiveGoalEngine.isMultiStepGoal("buka catatan habis itu tulis belanja"))

        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("buka YouTube"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("scroll ke bawah"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("kembali"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("buka setting"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("jam berapa sekarang?"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("apa itu Kotlin?"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("stop"))
        assertFalse(LiveProactiveGoalEngine.isMultiStepGoal("berhenti"))
    }

    @Test
    fun proactiveEngine_tracksOpenAppLaunchSent_screenChange_andTurnComplete_withGuards() {
        val engine = LiveProactiveGoalEngine(
            ttlMs = 30_000L,
            maxNudges = 2,
            screenPulseCooldownMs = 1_000L,
            turnCompleteCooldownMs = 1_000L,
            minInitialSettleMs = 200L,
        )
        val t0 = 10_000L

        // Register compound goal.
        val snap0 = engine.registerUserUtterance("buka YouTube lalu cari lagu Coldplay", "com.adamstudio.workspace", nowMs = t0)
        assertEquals(GoalStatus.ACTIVE, snap0.status)
        assertTrue(snap0.isRunning)

        // Step 1: open_app returns LAUNCH_SENT -> waits for screen change.
        engine.onToolExecuted(
            canonicalTool = "open_app",
            ok = true,
            verified = false,
            taskState = "LAUNCH_SENT",
            postPackage = "com.adamstudio.workspace",
            nowMs = t0 + 100L,
        )
        assertEquals(GoalStatus.WAITING_SCREEN_CHANGE, engine.snapshot().status)

        // Screen change suppressed while model is speaking or tool executing or approval pending.
        assertEquals(
            ProactiveAction.None,
            engine.evaluateScreenChangePulse(
                currentPackage = "com.google.android.youtube",
                screenSignature = 111L,
                hasPendingApproval = false,
                isExecutingTool = false,
                isSensitive = false,
                isModelSpeaking = true,
                nowMs = t0 + 500L,
            ),
        )
        assertEquals(
            ProactiveAction.None,
            engine.evaluateScreenChangePulse(
                currentPackage = "com.google.android.youtube",
                screenSignature = 111L,
                hasPendingApproval = true,
                isExecutingTool = false,
                isSensitive = false,
                isModelSpeaking = false,
                nowMs = t0 + 500L,
            ),
        )

        // Screen actually switches to YouTube -> emits continuation directive #1!
        val pulse1 = engine.evaluateScreenChangePulse(
            currentPackage = "com.google.android.youtube",
            screenSignature = 111L,
            hasPendingApproval = false,
            isExecutingTool = false,
            isSensitive = false,
            isModelSpeaking = false,
            nowMs = t0 + 500L,
        )
        assertTrue(pulse1 is ProactiveAction.SendContinuationDirective)
        val dir1 = pulse1 as ProactiveAction.SendContinuationDirective
        assertEquals(1, dir1.nudgeNumber)
        assertTrue(dir1.directive.contains("[PROACTIVE_GOAL_CONTINUE]"))
        assertTrue(dir1.directive.contains("com.google.android.youtube"))

        // Cooldown suppresses immediate repeat nudge.
        assertEquals(
            ProactiveAction.None,
            engine.evaluateTurnComplete(
                hadToolCallInTurn = true,
                assistantText = "Oke aku buka YouTube",
                currentPackage = "com.google.android.youtube",
                hasPendingApproval = false,
                isExecutingTool = false,
                isSensitive = false,
                nowMs = t0 + 800L,
            ),
        )

        // After cooldown, premature turnComplete after only 1 step emits nudge #2!
        val turn2 = engine.evaluateTurnComplete(
            hadToolCallInTurn = true,
            assistantText = "YouTube sudah terbuka.",
            currentPackage = "com.google.android.youtube",
            hasPendingApproval = false,
            isExecutingTool = false,
            isSensitive = false,
            nowMs = t0 + 2_000L,
        )
        assertTrue(turn2 is ProactiveAction.SendContinuationDirective)
        assertEquals(2, (turn2 as ProactiveAction.SendContinuationDirective).nudgeNumber)

        // Max nudges reached -> stops nagging.
        assertEquals(
            ProactiveAction.None,
            engine.evaluateTurnComplete(
                hadToolCallInTurn = true,
                assistantText = "Masih berhenti",
                currentPackage = "com.google.android.youtube",
                hasPendingApproval = false,
                isExecutingTool = false,
                isSensitive = false,
                nowMs = t0 + 5_000L,
            ),
        )
        assertEquals(GoalStatus.MAX_NUDGES_REACHED, engine.snapshot().status)
    }

    @Test
    fun proactiveEngine_completionCancelSensitiveAndTtlGuardsWork() {
        val engine = LiveProactiveGoalEngine(ttlMs = 5_000L, maxNudges = 4, turnCompleteCooldownMs = 0L)
        val t0 = 1_000L

        // delegate_ui_mission completed=true closes goal immediately.
        engine.registerUserUtterance("buka pengaturan lalu nyalain wifi", nowMs = t0)
        engine.onToolExecuted("delegate_ui_mission", ok = true, verified = true, taskState = "COMPLETED", nowMs = t0 + 100L)
        assertEquals(GoalStatus.COMPLETED, engine.snapshot().status)

        // Explicit stop phrase cancels active goal.
        engine.registerUserUtterance("buka chrome lalu cari cuaca", nowMs = t0 + 200L)
        assertTrue(engine.snapshot().isRunning)
        engine.registerUserUtterance("stop", nowMs = t0 + 300L)
        assertEquals(GoalStatus.CANCELLED, engine.snapshot().status)

        // Sensitive screen cancels immediately.
        engine.registerUserUtterance("buka chrome lalu cari saldo", nowMs = t0 + 400L)
        val sensAction = engine.evaluateScreenChangePulse(
            currentPackage = "com.bca",
            screenSignature = 222L,
            hasPendingApproval = false,
            isExecutingTool = false,
            isSensitive = true,
            isModelSpeaking = false,
            nowMs = t0 + 1_000L,
        )
        assertEquals(ProactiveAction.None, sensAction)
        assertEquals(GoalStatus.CANCELLED, engine.snapshot().status)

        // 2+ steps plus completion statement marks COMPLETED.
        engine.registerUserUtterance("buka spotify lalu putar lagu", nowMs = t0 + 1_100L)
        engine.onToolExecuted("open_app", ok = true, verified = true, taskState = "COMPLETED", postPackage = "com.spotify.music", nowMs = t0 + 1_200L)
        engine.onToolExecuted("tap_element", ok = true, verified = true, taskState = "COMPLETED", postPackage = "com.spotify.music", nowMs = t0 + 1_400L)
        assertEquals(
            ProactiveAction.None,
            engine.evaluateTurnComplete(
                hadToolCallInTurn = true,
                assistantText = "Lagu sudah diputar, selesai.",
                currentPackage = "com.spotify.music",
                hasPendingApproval = false,
                isExecutingTool = false,
                isSensitive = false,
                nowMs = t0 + 1_500L,
            ),
        )
        assertEquals(GoalStatus.COMPLETED, engine.snapshot().status)

        // TTL expiration.
        engine.registerUserUtterance("buka maps lalu cari pom bensin", nowMs = t0 + 2_000L)
        assertEquals(
            ProactiveAction.None,
            engine.evaluateTurnComplete(
                hadToolCallInTurn = true,
                assistantText = "Maps terbuka",
                currentPackage = "com.google.android.apps.maps",
                hasPendingApproval = false,
                isExecutingTool = false,
                isSensitive = false,
                nowMs = t0 + 10_000L,
            ),
        )
        assertEquals(GoalStatus.EXPIRED, engine.snapshot().status)

        // New single-step command clears stale multi-step goal.
        engine.registerUserUtterance("buka youtube lalu cari video", nowMs = t0 + 11_000L)
        assertTrue(engine.snapshot().isRunning)
        engine.registerUserUtterance("kembali", nowMs = t0 + 11_100L)
        assertEquals(GoalStatus.IDLE, engine.snapshot().status)

        // Scheduling helper checks.
        assertEquals(
            LiveProactiveGoalEngine.SCHEDULING_INTERRUPT,
            LiveProactiveGoalEngine.resolveToolResponseScheduling(ok = false, taskState = "FAILED", hasActiveMultiStepGoal = true, allowSpeech = true),
        )
        assertEquals(
            LiveProactiveGoalEngine.SCHEDULING_SILENT,
            LiveProactiveGoalEngine.resolveToolResponseScheduling(ok = true, taskState = "COMPLETED", hasActiveMultiStepGoal = true, allowSpeech = false),
        )
        assertEquals(
            LiveProactiveGoalEngine.SCHEDULING_WHEN_IDLE,
            LiveProactiveGoalEngine.resolveToolResponseScheduling(ok = true, taskState = "LAUNCH_SENT", hasActiveMultiStepGoal = true, allowSpeech = true),
        )
    }

    @Test
    fun autonomousHarnessPrompt_includesProactiveContinuationRule() {
        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            interactionMode = LiveInteractionMode.OBROLAN,
        )
        assertTrue("System prompt must instruct proactive multi-step continuation", prompt.contains("PROACTIVE MULTI-STEP CONTINUATION"))
        assertTrue("System prompt must document [PROACTIVE_GOAL_CONTINUE]", prompt.contains("[PROACTIVE_GOAL_CONTINUE]"))
    }

    // ── LiveSessionCoordinator Integration Test ─────────────────────────────

    @Test
    fun liveSessionCoordinator_proactiveContinuationOnPrematureTurnComplete_andResetOnStop() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fakeWs = RecordingLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = RecordingLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val executor = object : LiveDeviceActionExecutor(context = app) {
            override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult =
                LiveActionExecutionResult(
                    summaryLabel = "Membuka YouTube",
                    responseJson = JSONObject().put("ok", true).put("verified", true).put("packageName", "com.google.android.youtube"),
                )
        }
        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            val deadlineMs = System.currentTimeMillis() + 3_000L
            while (fakeWs.callbacks == null && System.currentTimeMillis() < deadlineMs) {
                Thread.sleep(20L)
            }
            val cb = fakeWs.callbacks
            assertNotNull("Expected WebSocket transport to connect", cb)
            fakeWs.isConnected = true
            cb!!.onSetupComplete()

            // Register compound goal and simulate step 1 (open_app) finished before premature turnComplete.
            coordinator.proactiveGoalEngine.registerUserUtterance("buka YouTube lalu cari lagu Coldplay", "com.adamstudio.workspace", nowMs = 1_000L)
            coordinator.proactiveGoalEngine.onToolExecuted(
                canonicalTool = "open_app",
                ok = true,
                verified = true,
                taskState = "COMPLETED",
                postPackage = "com.google.android.youtube",
                nowMs = 1_100L,
            )
            val sent = coordinator.maybeEvaluateProactiveTurnComplete(
                turnHadTool = true,
                turnAssistantText = "YouTube sudah terbuka.",
                nowMs = 2_000L,
            )
            assertTrue("Expected proactive continuation directive to be sent", sent)
            assertTrue(fakeWs.sentTexts.any { it.contains("[PROACTIVE_GOAL_CONTINUE]") })

            // Stopping session resets proactive goal cleanly.
            coordinator.stopLiveSession()
            assertEquals(GoalStatus.IDLE, coordinator.proactiveGoalEngine.snapshot().status)
        } finally {
            LiveScreenShareBridge.setPrivacyPaused(false)
            LiveDeviceControlBridge.onUserManualTakeover = null
            scope.cancel()
            cleanup()
        }
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        fakeWs: RecordingLiveTransport,
        fakeRtc: RecordingLiveTransport,
        executor: LiveDeviceActionExecutor,
    ): Pair<LiveSessionCoordinator, () -> Unit> {
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaTestKey123456",
                liveModelId = "gemini-live-1",
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveInteractionMode = LiveInteractionMode.OBROLAN,
                liveDeviceControlEnabled = true,
            ),
        )
        val settingsStore = SettingsStore(app)
        val host = object : StudioCoordinatorHost {
            override val application: Application = app
            override val scope: CoroutineScope = scope
            override val persistenceFallbackScope: CoroutineScope = scope
            override val settingsStore: SettingsStore = settingsStore
            override val repository: StudioRepository = StudioRepository(db.conversationDao())
            override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
            override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
            override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
            override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
            override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
            override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
            override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
            override fun currentSessionKey(): String = "test-proactive"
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
            ): SessionComposerState = SessionComposerState()
            override fun showToast(msg: String) {}
            override fun openDialog(dialog: StudioDialog?) {}
            override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
            override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
            override fun refreshKeyPoolStatus(probe: Boolean) {}
            override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
            override fun cancelRecording() {}
        }
        val wsClient = object : GeminiLiveClient(OkHttpClient()) {
            override val isConnected: Boolean get() = fakeWs.isConnected
            override val supportsTextInput: Boolean get() = fakeWs.supportsTextInput
            override val ownsAudioPipeline: Boolean get() = fakeWs.ownsAudioPipeline
            override val supportsRawVideoTrack: Boolean get() = fakeWs.supportsRawVideoTrack
            override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                fakeWs.connect(geminiBaseUrl, apiKey, config, callbacks)
            }
            override fun disconnect() = fakeWs.disconnect()
            override fun sendTextMessage(text: String): Boolean = fakeWs.sendTextMessage(text)
            override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean =
                fakeWs.sendToolResponse(id, name, responseObj)
            override fun setOutputAudioMuted(muted: Boolean) = fakeWs.setOutputAudioMuted(muted)
        }
        val noOpAudio = object : LiveDuplexAudioEngine(app) {
            override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
            override fun stop() {}
            override fun interruptPlayback() {}
            override fun setMicMuted(muted: Boolean) {}
        }
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(settingsStore),
            liveClient = wsClient,
            audioEngine = noOpAudio,
            webRtcClient = fakeRtc,
            overlayController = LiveOverlayController(app),
            actionExecutor = executor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
            reconnectDelayProvider = { 0L },
        )
        return coordinator to {
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class RecordingLiveTransport(
        override val supportsTextInput: Boolean,
        override val ownsAudioPipeline: Boolean,
        override val supportsRawVideoTrack: Boolean = ownsAudioPipeline,
    ) : LiveSessionTransport {
        @Volatile
        override var isConnected: Boolean = false
        @Volatile
        var callbacks: GeminiLiveCallbacks? = null
        val sentTexts = CopyOnWriteArrayList<String>()

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            this.callbacks = callbacks
            isConnected = true
        }

        override fun disconnect() {
            isConnected = false
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = isConnected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = isConnected
        override fun sendTextMessage(text: String): Boolean {
            if (!isConnected) return false
            sentTexts.add(text)
            return true
        }
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = isConnected
        override fun setOutputAudioMuted(muted: Boolean) {}
    }
}
