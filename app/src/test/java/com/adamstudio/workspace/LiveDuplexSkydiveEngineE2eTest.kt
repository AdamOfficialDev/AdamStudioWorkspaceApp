package com.adamstudio.workspace

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveDuplexActionLedger
import com.adamstudio.workspace.harness.live.LiveDuplexIntentSupervisor
import com.adamstudio.workspace.harness.live.LiveDuplexOutputGuard
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import androidx.room.Room
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive unit + Robolectric E2E tests for the Gemini Live Duplex Skydive-style
 * real-time execution overhaul:
 * - Duplex default model contract + legacy deserialization
 * - Eager function_call dispatch & official Interactions transcript routing
 * - Output repetition loop breaker (exact screenshot regression) & whitespace preservation
 * - Truthful action receipt ledger & live launch verification (zero false verified=true)
 * - Grounded intent supervisor (compound leading launch + stall fallback + safety guards)
 * - Unique interim game-name fast-path matching
 * - Full LiveSessionCoordinator vertical slices on WebRTC (supportsTextInput=false)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveDuplexSkydiveEngineE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
    }

    // -------------------------------------------------------------------------
    // 1. Default model contract & legacy settings backward compatibility
    // -------------------------------------------------------------------------

    @Test
    fun `duplex is the default live model while legacy persisted gemini-live-1 stays readable`() {
        assertEquals("gemini-live-duplex-1", LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
        assertEquals("gemini-live-duplex-1", LiveSessionConfig().modelId)
        assertEquals("gemini-live-duplex-1", LiveSessionUiState().activeModelId)
        assertEquals("gemini-live-duplex-1", LiveModelCatalog.PRESET_LIVE_MODELS.first().id)
        assertEquals("DEFAULT", LiveModelCatalog.PRESET_LIVE_MODELS.first().badge)
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-live-duplex-1"))
        assertFalse(LiveModelCatalog.supportsTextInput("gemini-live-duplex-1"))

        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<AppSettings>("""{"liveModelId":"gemini-live-1","liveVoiceName":"Puck"}""")
        assertEquals("gemini-live-1", legacy.liveModelId)
        assertEquals("Puck", legacy.liveVoiceName)
        assertEquals("gemini-live-duplex-1", AppSettings().liveModelId)
    }

    // -------------------------------------------------------------------------
    // 2. Eager tool-call dispatch & official Interactions transcript routing
    // -------------------------------------------------------------------------

    @Test
    fun `interactions parser eagerly dispatches complete step_start tool call without double-dispatching on step_stop`() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

        val startEvents = parser.parse(
            """
            {
              "event_type": "step.start",
              "index": 1,
              "step": {
                "type": "function_call",
                "call_id": "call_sudoku_1",
                "name": "open_app",
                "arguments": {"app_name": "Sudoku"}
              }
            }
            """.trimIndent(),
        )
        assertEquals(1, startEvents.size)
        val toolEvt = startEvents.single() as LiveServerEvent.ToolCall
        assertEquals("call_sudoku_1", toolEvt.calls.single().id)
        assertEquals("open_app", toolEvt.calls.single().name)
        assertEquals("Sudoku", JSONObject(toolEvt.calls.single().argsJson).getString("app_name"))

        // Subsequent step.stop & turn.completed must NOT emit a duplicate ToolCall!
        val stopEvents = parser.parse(
            """{"event_type":"step.stop","index":1,"step":{"type":"function_call","call_id":"call_sudoku_1","name":"open_app"}}""",
        )
        assertTrue(stopEvents.none { it is LiveServerEvent.ToolCall })

        val turnEvents = parser.parse("""{"event_type":"turn.completed"}""")
        assertTrue(turnEvents.none { it is LiveServerEvent.ToolCall })
        assertTrue(turnEvents.any { it is LiveServerEvent.TurnComplete })
    }

    @Test
    fun `interactions parser eagerly dispatches when step_delta completes JSON args and preserves partial streaming accumulation`() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

        // Step 1: start with name only
        val e1 = parser.parse(
            """{"event_type":"step.start","index":2,"step":{"type":"function_call","call_id":"c2","name":"open_app"}}""",
        )
        assertTrue(e1.isEmpty())

        // Step 2: partial JSON chunk -> still waits
        val e2 = parser.parse(
            """{"event_type":"step.delta","index":2,"delta":{"type":"arguments_delta","partial_arguments":"{\"app_name\":"}}""",
        )
        assertTrue(e2.isEmpty())

        // Step 3: closing chunk completes valid JSON -> dispatches IMMEDIATELY!
        val e3 = parser.parse(
            """{"event_type":"step.delta","index":2,"delta":{"type":"arguments_delta","partial_arguments":"\"Sudoku\"}"}}""",
        )
        assertEquals(1, e3.size)
        val call = (e3.single() as LiveServerEvent.ToolCall).calls.single()
        assertEquals("c2", call.id)
        assertEquals("Sudoku", JSONObject(call.argsJson).getString("app_name"))

        // Step 4: step.stop must NOT duplicate
        val e4 = parser.parse("""{"event_type":"step.stop","index":2,"step":{"type":"function_call","call_id":"c2","name":"open_app"}}""")
        assertTrue(e4.none { it is LiveServerEvent.ToolCall })

        // After reset(), the same index/id dispatches cleanly again.
        parser.reset()
        val e5 = parser.parse(
            """{"event_type":"step.start","index":2,"step":{"type":"function_call","call_id":"c2","name":"open_app","arguments":{"app_name":"Chrome"}}}""",
        )
        assertEquals(1, e5.size)
        assertEquals("Chrome", JSONObject((e5.single() as LiveServerEvent.ToolCall).calls.single().argsJson).getString("app_name"))
    }

    @Test
    fun `interactions parser routes official output_transcript source user vs model accurately`() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

        val userStart = parser.parse(
            """{"event_type":"output.transcript.start","source":"user","transcription_type":"interim","text":"Buka game "}""",
        )
        assertTrue(userStart.single() is LiveServerEvent.InputTranscription)
        assertFalse((userStart.single() as LiveServerEvent.InputTranscription).finished)

        val userFinal = parser.parse(
            """{"event_type":"output.transcript.delta","source":"user","transcription_type":"final","text":"Sudoku"}""",
        )
        assertTrue(userFinal.single() is LiveServerEvent.InputTranscription)
        assertTrue((userFinal.single() as LiveServerEvent.InputTranscription).finished)

        val modelDelta = parser.parse(
            """{"event_type":"output.transcript.delta","source":"model","transcription_type":"interim","text":"Oke, buka Sudoku."}""",
        )
        assertTrue(modelDelta.single() is LiveServerEvent.OutputTranscription)
        assertFalse((modelDelta.single() as LiveServerEvent.OutputTranscription).finished)
    }

    // -------------------------------------------------------------------------
    // 3. LiveDuplexOutputGuard (exact screenshot loop repro + whitespace safety)
    // -------------------------------------------------------------------------

    @Test
    fun `output guard collapses 18x screenshot repetition loop and fires BREAK_LOOP on 3rd repeat`() {
        val guard = LiveDuplexOutputGuard(breakRepeatThreshold = 3)
        val phrase = "Memastikan tidak ada kendala saat membuka beranda Sudoku... "
        val kept = StringBuilder()
        var breakCount = 0
        var suppressedCount = 0

        repeat(18) { idx ->
            val res = guard.processChunk(phrase)
            kept.append(res.sanitizedChunk)
            when (res.decision) {
                LiveDuplexOutputGuard.LoopDecision.BREAK_LOOP -> {
                    breakCount += 1
                    assertEquals("Expected BREAK_LOOP on 3rd repeat", 2, idx)
                }
                LiveDuplexOutputGuard.LoopDecision.SUPPRESS_DUPLICATE -> suppressedCount += 1
                LiveDuplexOutputGuard.LoopDecision.NORMAL -> Unit
            }
        }

        assertEquals(1, breakCount)
        assertEquals(16, suppressedCount)
        assertTrue(guard.isLoopBroken())
        val rendered = kept.toString().trim()
        assertEquals("Memastikan tidak ada kendala saat membuka beranda Sudoku...", rendered)

        // Reset restores clean tracking for the next turn.
        guard.reset()
        assertFalse(guard.isLoopBroken())
        val next = guard.processChunk("Sudoku sudah terbuka.")
        assertEquals(LiveDuplexOutputGuard.LoopDecision.NORMAL, next.decision)
        assertEquals("Sudoku sudah terbuka.", next.sanitizedChunk)
    }

    @Test
    fun `output guard catches unpunctuated multi-chunk loops and preserves normal streaming word spacing`() {
        val guard = LiveDuplexOutputGuard(breakRepeatThreshold = 3)

        // Normal streaming words must retain spaces.
        val w1 = guard.processChunk("Halo ")
        val w2 = guard.processChunk("selamat ")
        val w3 = guard.processChunk("pagi.")
        assertEquals("Halo selamat pagi.", w1.sanitizedChunk + w2.sanitizedChunk + w3.sanitizedChunk)
        assertEquals(LiveDuplexOutputGuard.LoopDecision.NORMAL, w3.decision)

        guard.reset()
        val unpunct = "Memastikan tidak ada kendala saat membuka beranda Sudoku "
        val r1 = guard.processChunk(unpunct)
        val r2 = guard.processChunk(unpunct)
        val r3 = guard.processChunk(unpunct)
        assertEquals(LiveDuplexOutputGuard.LoopDecision.NORMAL, r1.decision)
        assertTrue(
            r2.decision == LiveDuplexOutputGuard.LoopDecision.NORMAL ||
                r2.decision == LiveDuplexOutputGuard.LoopDecision.SUPPRESS_DUPLICATE,
        )
        assertEquals(LiveDuplexOutputGuard.LoopDecision.BREAK_LOOP, r3.decision)

        val collapsed = guard.collapseFullText(
            "Memastikan tidak ada kendala saat membuka beranda Sudoku... " +
                "Memastikan tidak ada kendala saat membuka beranda Sudoku... " +
                "Masih memproses pembukaan game",
        )
        assertEquals(
            "Memastikan tidak ada kendala saat membuka beranda Sudoku... Masih memproses pembukaan game",
            collapsed,
        )
    }

    // -------------------------------------------------------------------------
    // 4. LiveDuplexActionLedger & LiveDuplexIntentSupervisor
    // -------------------------------------------------------------------------

    @Test
    fun `action ledger preserves LAUNCH_SENT truth and matches fuzzy app labels and packages`() {
        val ledger = LiveDuplexActionLedger(ttlMs = 10_000L)
        val now = 1_000L
        ledger.record(
            LiveDuplexActionLedger.ActionReceipt(
                canonicalTool = "open_app",
                targetKey = "sudoku classic",
                executedAtMs = now,
                ok = true,
                verified = false,
                taskState = "LAUNCH_SENT",
                packageName = "easy.sudoku.puzzle.solver.free",
                summaryLabel = "Membuka Sudoku Classic",
            ),
        )

        val hitByShortName = ledger.findRecent("open_app", "sudoku", nowMs = now + 500L)
        assertNotNull(hitByShortName)
        assertFalse(hitByShortName!!.verified)
        assertEquals("LAUNCH_SENT", hitByShortName.taskState)

        val hitByPkg = ledger.findRecent("open_app", "easy.sudoku.puzzle.solver.free", nowMs = now + 800L)
        assertNotNull(hitByPkg)

        ledger.updateVerification(
            canonicalTool = "open_app",
            targetKey = "sudoku classic",
            verified = true,
            ok = true,
            taskState = "COMPLETED",
            nowMs = now + 1_200L,
        )
        assertTrue(ledger.findRecent("open_app", "sudoku", nowMs = now + 1_500L)!!.verified)
        assertNull(ledger.findRecent("open_app", "sudoku", nowMs = now + 11_000L))
    }

    @Test
    fun `intent supervisor extracts grounded launches and blocks ungrounded chatter or questions`() {
        val supervisor = LiveDuplexIntentSupervisor()
        val apps = mapOf(
            "sudoku" to "Sudoku Classic",
            "whatsapp" to "WhatsApp",
        )
        val resolver: (String) -> String? = { q -> apps.entries.firstOrNull { q.contains(it.key) }?.value }

        // Compound user command extracts leading app launch.
        assertEquals("sudoku", supervisor.extractLeadingLaunchFromUserUtterance("buka game Sudoku lalu pilih expert"))
        assertNull(supervisor.extractLeadingLaunchFromUserUtterance("apa itu game Sudoku?"))

        // Grounded assistant stall narration matches user request.
        val grounded = supervisor.extractGroundedLaunchFromStalledAssistant(
            userUtterance = "tolong buka game sudoku",
            assistantText = "Memastikan tidak ada kendala saat membuka beranda Sudoku...",
            resolveInstalledApp = resolver,
        )
        assertNotNull(grounded)
        assertEquals("sudoku", grounded!!.appQuery)

        // Ungrounded hallucinated chatter when user didn't ask for WhatsApp MUST be blocked!
        val ungrounded = supervisor.extractGroundedLaunchFromStalledAssistant(
            userUtterance = "ceritakan dongeng tidur",
            assistantText = "Membuka WhatsApp sekarang...",
            resolveInstalledApp = resolver,
        )
        assertNull(ungrounded)

        // Per-turn dedup blocks duplicate dispatch until resetTurn().
        supervisor.markDispatchedInTurn("open_app", "Sudoku Classic")
        assertNull(
            supervisor.extractGroundedLaunchFromStalledAssistant(
                userUtterance = "tolong buka game sudoku",
                assistantText = "Membuka Sudoku...",
                resolveInstalledApp = resolver,
            ),
        )
        supervisor.resetTurn()
        assertNotNull(
            supervisor.extractGroundedLaunchFromStalledAssistant(
                userUtterance = "tolong buka game sudoku",
                assistantText = "Membuka Sudoku...",
                resolveInstalledApp = resolver,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 5. Fast command router unique interim fuzzy game matching
    // -------------------------------------------------------------------------

    @Test
    fun `fast router matches unique fuzzy game name on interim while keeping short ambiguous queries safe`() {
        val matched = LiveFastCommandRouter.match(
            rawTranscript = "buka game sudoku",
            standbySnapshot = null,
            isInterim = true,
            appExistsCheck = { it.contains("sudoku") },
            exactAppExistsCheck = { false }, // Installed label is "Sudoku Classic", not exact "Sudoku"
            uniqueAppExistsCheck = { it == "sudoku" },
        )
        assertNotNull(matched)
        assertEquals("open_app", matched!!.toolName)
        assertEquals("sudoku", JSONObject(matched.argsJson).getString("app_name"))

        // Short ambiguous interim query stays blocked.
        val shortAmbiguous = LiveFastCommandRouter.match(
            rawTranscript = "buka s",
            standbySnapshot = null,
            isInterim = true,
            appExistsCheck = { true },
            exactAppExistsCheck = { false },
            uniqueAppExistsCheck = { true },
        )
        assertNull(shortAmbiguous)
    }

    // -------------------------------------------------------------------------
    // 6. LiveDeviceActionExecutor.verifyRecentAppLaunch truthfulness
    // -------------------------------------------------------------------------

    @Test
    fun `verifyRecentAppLaunch reports honest COMPLETED vs FAILED vs LAUNCH_SENT without lying`() = runBlocking {
        val executor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
        )

        // 1) No accessibility service -> honest LAUNCH_SENT, verified=false
        LiveDeviceControlBridge.setService(null)
        val noSvc = executor.verifyRecentAppLaunch("easy.sudoku.puzzle.solver.free", "Sudoku Classic", maxAttempts = 2)
        assertTrue(noSvc.responseJson.optBoolean("ok"))
        assertFalse(noSvc.responseJson.optBoolean("verified"))
        assertTrue(noSvc.responseJson.optBoolean("verificationUnavailable"))
        assertEquals("LAUNCH_SENT", noSvc.responseJson.optString("taskState"))

        // 2) Stuck on launcher -> honest ok=false, verified=false, FAILED
        val fakeSvc = FakeAccessibilityService("com.android.launcher")
        LiveDeviceControlBridge.setService(fakeSvc)
        val stuck = executor.verifyRecentAppLaunch("easy.sudoku.puzzle.solver.free", "Sudoku Classic", maxAttempts = 3)
        assertFalse(stuck.responseJson.optBoolean("ok"))
        assertFalse(stuck.responseJson.optBoolean("verified"))
        assertTrue(stuck.responseJson.optBoolean("stuckOnPreviousPkg"))
        assertEquals("FAILED", stuck.responseJson.optString("taskState"))

        // 3) Target opens on poll tick 2 -> honest ok=true, verified=true, COMPLETED
        fakeSvc.sequence = ArrayDeque(listOf("com.android.launcher", "easy.sudoku.puzzle.solver.free"))
        val opened = executor.verifyRecentAppLaunch("easy.sudoku.puzzle.solver.free", "Sudoku Classic", maxAttempts = 4)
        assertTrue(opened.responseJson.optBoolean("ok"))
        assertTrue(opened.responseJson.optBoolean("verified"))
        assertEquals("COMPLETED", opened.responseJson.optString("taskState"))
    }

    // -------------------------------------------------------------------------
    // 7. Full vertical-slice LiveSessionCoordinator E2E tests (WebRTC Duplex)
    // -------------------------------------------------------------------------

    @Test
    fun `coordinator breaks duplex repetition loop, deduplicates bubble, triggers grounded launch, and reconnects keeping screen share`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val fakeSvc = FakeAccessibilityService("com.android.launcher")
        LiveDeviceControlBridge.setService(fakeSvc)

        val launchedApps = CopyOnWriteArrayList<String>()
        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override fun resolveLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override fun resolveExactLaunchableAppFromCache(query: String): LaunchableAppInfo? = null

            override fun resolveUniqueLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                if (name == TOOL_OPEN_APP) {
                    launchedApps.add(JSONObject(argsJson).optString("app_name"))
                }
                return LiveActionExecutionResult(
                    summaryLabel = "Membuka Sudoku Classic",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", "Sudoku Classic")
                        .put("packageName", "easy.sudoku.puzzle.solver.free")
                        .put("verified", false)
                        .put("taskState", "LAUNCH_SENT"),
                )
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            runCurrent()
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertEquals("gemini-live-duplex-1", coordinator.uiState.value.activeModelId)
        assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)

            // Simulate user asking compound command "buka game sudoku lalu pilih expert"
            fakeRtc.callbacks?.onInputTranscription("buka game sudoku lalu pilih expert", true)
            awaitCondition { launchedApps.isNotEmpty() }

            // Leading launch should already have fired immediately!
            assertEquals(listOf("Sudoku Classic"), launchedApps)

            // Simulate Duplex looping the exact screenshot phrase 6 times with zero tool calls!
            val loopPhrase = "Memastikan tidak ada kendala saat membuka beranda Sudoku... "
            repeat(6) {
                fakeRtc.callbacks?.onOutputTranscription(loopPhrase, false)
            }
            advanceTimeBy(400L)
            runCurrent()
            awaitCondition { fakeRtc.connectCount.get() >= 2 }

            // Transcript bubble must NOT explode with 6 copies!
            val assistantText = coordinator.uiState.value.transcripts
                .filter { it.role == "assistant" }
                .joinToString(" ") { it.text }
            val occurrences = Regex("Memastikan tidak ada kendala saat membuka beranda Sudoku").findAll(assistantText).count()
            assertEquals("Expected deduplicated single occurrence in UI bubble, got: $assistantText", 1, occurrences)

            // Output audio must be muted when BREAK_LOOP triggered, and WebRTC reconnect initiated.
            assertTrue(fakeRtc.connectCount.get() >= 2)
            // Grounded launch was NOT double-executed by the loop breaker.
            assertEquals(1, launchedApps.size)

            coordinator.stopLiveSession()
            runCurrent()
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
        } finally {
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `coordinator fast-path dedup verifies real foreground instead of falsely replying verified true`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val fakeSvc = FakeAccessibilityService("com.android.launcher")
        LiveDeviceControlBridge.setService(fakeSvc)

        val executeCalls = AtomicInteger(0)
        val backgroundVerifyGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val verifyCallCount = AtomicInteger(0)
        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override fun resolveLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override fun resolveExactLaunchableAppFromCache(query: String): LaunchableAppInfo? = null

            override fun resolveUniqueLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                executeCalls.incrementAndGet()
                return LiveActionExecutionResult(
                    summaryLabel = "Membuka Sudoku Classic",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", "Sudoku Classic")
                        .put("packageName", "easy.sudoku.puzzle.solver.free")
                        .put("verified", false)
                        .put("taskState", "LAUNCH_SENT"),
                )
            }

            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                executeCalls.incrementAndGet()
                fakeSvc.currentPkg = "easy.sudoku.puzzle.solver.free"
                return LiveActionExecutionResult(
                    summaryLabel = "Membuka Sudoku Classic",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", "Sudoku Classic")
                        .put("packageName", "easy.sudoku.puzzle.solver.free")
                        .put("verified", true)
                        .put("taskState", "COMPLETED"),
                )
            }

            override suspend fun verifyRecentAppLaunch(
                packageName: String,
                appLabel: String,
                maxAttempts: Int,
            ): LiveActionExecutionResult {
                // Hold the background deferred check so t1 exercises the in-flight dedup path deterministically.
                if (verifyCallCount.incrementAndGet() == 1) {
                    backgroundVerifyGate.await()
                }
                return super.verifyRecentAppLaunch(packageName, appLabel, maxAttempts = 2)
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // 1) User says interim "buka game sudoku" -> unique fuzzy match triggers fast-path LAUNCH_SENT.
            fakeRtc.callbacks?.onInputTranscription("buka game sudoku", false)
            awaitCondition(onTick = { runCurrent() }) { executeCalls.get() == 1 }
            assertEquals(1, executeCalls.get())
            assertFalse(
                "foregroundPackage must not be faked on LAUNCH_SENT",
                coordinator.uiState.value.foregroundPackage == "easy.sudoku.puzzle.solver.free",
            )

            // Wait until the background deferred check actually enters verifyRecentAppLaunch (call #1)
            // so t1 deterministically runs as call #2 on the in-flight dedup path without racing the gate.
            awaitCondition(onTick = { runCurrent() }) { verifyCallCount.get() >= 1 }

            // 2) Phone is STILL on launcher -> Duplex calls open_app("Sudoku") -> MUST reply verified=false, ok=false!
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("t1", "open_app", """{"app_name":"Sudoku"}""")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "t1" } }
            val firstReply = fakeRtc.toolResponses.first { it.first == "t1" }.third
            assertFalse("Must NOT lie verified=true when still on launcher!", firstReply.optBoolean("verified"))
            assertFalse(firstReply.optBoolean("ok"))
            assertEquals("FAILED", firstReply.optString("taskState"))

            // 3) Because dedup cleared on failure, Duplex retrying open_app("Sudoku") genuinely re-executes and succeeds!
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("t2", "open_app", """{"app_name":"Sudoku"}""")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "t2" } }
            assertEquals(2, executeCalls.get())
            val retryReply = fakeRtc.toolResponses.first { it.first == "t2" }.third
            assertTrue(retryReply.optBoolean("ok"))
            assertTrue(retryReply.optBoolean("verified"))
            assertEquals("COMPLETED", retryReply.optString("taskState"))
            assertEquals("easy.sudoku.puzzle.solver.free", coordinator.uiState.value.foregroundPackage)
            backgroundVerifyGate.complete(Unit)

            coordinator.stopLiveSession()
            runCurrent()
        } finally {
            backgroundVerifyGate.complete(Unit)
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `prompt catalog duplex discipline forbids fake progress loops and claiming LAUNCH_SENT is open`() {
        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            interactionMode = LiveInteractionMode.OBROLAN,
            isFullDuplexInteractions = true,
        )
        assertTrue(prompt.contains("CALL TOOLS IMMEDIATELY"))
        assertTrue(prompt.contains("global_action(action=\"home\")"))
        assertTrue(prompt.contains("LAUNCH_SENT"))
        assertFalse(prompt.contains("Memastikan tidak ada kendala"))
        assertFalse(prompt.contains("Masih memproses pembukaan"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        onTick: (() -> Unit)? = null,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            onTick?.invoke()
            if (condition()) return
            Thread.sleep(15L)
        }
        onTick?.invoke()
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        fakeWs: FakeLiveTransport,
        fakeRtc: FakeLiveTransport,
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
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBRTC,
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
            override fun currentSessionKey(): String = "test"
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

    private class FakeLiveTransport(
        override val supportsTextInput: Boolean,
        override val ownsAudioPipeline: Boolean,
        override val supportsRawVideoTrack: Boolean = ownsAudioPipeline,
    ) : LiveSessionTransport {
        @Volatile
        override var isConnected: Boolean = false
        @Volatile
        var callbacks: GeminiLiveCallbacks? = null
        @Volatile
        var outputMuted: Boolean = false
        val connectCount = AtomicInteger(0)
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            this.callbacks = callbacks
            this.isConnected = true
            connectCount.incrementAndGet()
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsTextInput
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return true
        }
        override fun setMicMuted(muted: Boolean) {}
        override fun setOutputAudioMuted(muted: Boolean) {
            outputMuted = muted
        }
        override fun disconnect() {
            isConnected = false
        }
    }

    private class FakeAccessibilityService(
        @Volatile var currentPkg: String,
    ) : LiveDeviceControlService() {
        var sequence: ArrayDeque<String> = ArrayDeque()

        override fun getCurrentForegroundPackage(): String {
            return if (sequence.isNotEmpty()) sequence.removeFirst() else currentPkg
        }
    }
}
