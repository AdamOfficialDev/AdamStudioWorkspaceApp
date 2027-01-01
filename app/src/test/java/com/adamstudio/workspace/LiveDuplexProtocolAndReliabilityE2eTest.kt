package com.adamstudio.workspace

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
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
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LivePipelineTelemetry
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveDuplexProtocolAndReliabilityE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.telemetry.reset()
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.telemetry.reset()
    }

    @Test
    fun `thinking_level defaults to high and supports low medium high for Duplex while omitted for Bidi`() {
        val duplexConfig = LiveSessionConfig(modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID)
        val bidiConfig = LiveSessionConfig(modelId = "gemini-live-1")

        val webrtcDuplex = JSONObject(GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(duplexConfig))
        assertEquals("high", webrtcDuplex.getJSONObject("generation_config").getString("thinking_level"))

        val webrtcBidi = JSONObject(GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(bidiConfig))
        assertFalse(webrtcBidi.getJSONObject("generation_config").has("thinking_level"))

        val wsDuplex = JSONObject(GeminiLiveInteractionsProtocol.buildInteractionCreateJson(duplexConfig))
        assertEquals("high", wsDuplex.getJSONObject("generation_config").getString("thinking_level"))

        val wsBidi = JSONObject(GeminiLiveInteractionsProtocol.buildInteractionCreateJson(bidiConfig))
        assertFalse(wsBidi.getJSONObject("generation_config").has("thinking_level"))

        com.adamstudio.workspace.data.model.LiveDuplexThinkingLevel.entries.forEach { level ->
            val cfg = duplexConfig.copy(duplexThinkingLevel = level)
            assertEquals(
                level.apiValue,
                JSONObject(GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(cfg))
                    .getJSONObject("generation_config").getString("thinking_level"),
            )
            assertEquals(
                level.apiValue,
                JSONObject(GeminiLiveInteractionsProtocol.buildInteractionCreateJson(cfg))
                    .getJSONObject("generation_config").getString("thinking_level"),
            )
        }
    }

    @Test
    fun `interactions parser handles alternate event and type envelopes, deduplicates direct function_call, and reports unknowns`() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()
        val unknowns = mutableListOf<String>()

        val created = parser.parse("""{"event":"session.created"}""") { unknowns.add(it) }
        assertTrue(created.single() is LiveServerEvent.SetupComplete)

        val userTx = parser.parse("""{"type":"input.transcription","text":"buka sudoku","transcription_type":"final"}""") { unknowns.add(it) }
        val inEvt = userTx.single() as LiveServerEvent.InputTranscription
        assertEquals("buka sudoku", inEvt.text)
        assertTrue(inEvt.finished)

        val modelTx = parser.parse("""{"event":"output.transcription","source":"model","text":"Siap buka"}""") { unknowns.add(it) }
        val outEvt = modelTx.single() as LiveServerEvent.OutputTranscription
        assertEquals("Siap buka", outEvt.text)
        assertFalse(outEvt.finished)

        val routedUser = parser.parse("""{"type":"output.transcript","source":"user","text":"ulang lagi","finished":true}""") { unknowns.add(it) }
        assertTrue(routedUser.single() is LiveServerEvent.InputTranscription)

        val firstCall = parser.parse(
            """{"type":"response.function_call","call_id":"fc_dup_1","name":"open_app","arguments":{"app_name":"Sudoku"}}""",
        ) { unknowns.add(it) }
        assertEquals(1, firstCall.size)
        assertEquals("fc_dup_1", (firstCall.single() as LiveServerEvent.ToolCall).calls.single().id)

        // Duplicate direct call and trailing step.stop with the same id MUST NOT re-fire.
        val dupCall = parser.parse(
            """{"event_type":"function_call","call_id":"fc_dup_1","name":"open_app","arguments":{"app_name":"Sudoku"}}""",
        ) { unknowns.add(it) }
        assertTrue(dupCall.none { it is LiveServerEvent.ToolCall })

        val trailingStop = parser.parse(
            """{"event_type":"step.stop","index":1,"step":{"type":"function_call","call_id":"fc_dup_1","name":"open_app"}}""",
        ) { unknowns.add(it) }
        assertTrue(trailingStop.none { it is LiveServerEvent.ToolCall })

        assertTrue("Known events must not be flagged unknown: $unknowns", unknowns.isEmpty())

        val unknownEvents = parser.parse("""{"event":"server.experimental_ping"}""") { unknowns.add(it) }
        assertTrue(unknownEvents.isEmpty())
        assertEquals(listOf("server.experimental_ping"), unknowns)
    }

    @Test
    fun `pipeline telemetry tracks protocol counters, formats compact summary, and resets cleanly`() {
        val telemetry = LivePipelineTelemetry()
        telemetry.recordInputTranscriptEvent()
        telemetry.recordInputTranscriptEvent()
        telemetry.recordOutputTranscriptEvent()
        telemetry.recordToolCallReceived("open_app", count = 2)
        telemetry.recordToolResultDelivery(sent = true)
        telemetry.recordToolResultDelivery(sent = false)
        telemetry.recordUnknownProtocolEvent("mystery.frame")

        val snap = telemetry.snapshot()
        assertEquals(2L, snap.inputTranscriptEvents)
        assertEquals(1L, snap.outputTranscriptEvents)
        assertEquals(2L, snap.toolCallsReceived)
        assertEquals(1L, snap.toolResultsSent)
        assertEquals(1L, snap.toolResultsFailed)
        assertEquals(1L, snap.unknownProtocolEvents)
        assertEquals("mystery.frame", snap.lastUnknownEventType)
        assertEquals("open_app", snap.lastToolCallName)

        val pill = snap.toCompactProtocolSummary()
        assertEquals("in:2 fn:2→1 fail:1 unk:1(mystery.frame)", pill)
        assertTrue(snap.toCompactSummary().contains(pill))

        telemetry.reset()
        val cleared = telemetry.snapshot()
        assertEquals(0L, cleared.inputTranscriptEvents)
        assertEquals(0L, cleared.toolCallsReceived)
        assertEquals(0L, cleared.toolResultsSent)
        assertEquals(0L, cleared.toolResultsFailed)
        assertEquals(0L, cleared.unknownProtocolEvents)
        assertEquals("", cleared.lastUnknownEventType)
    }

    @Test
    fun `non-launch tool call like observe_screen does not block grounded supervisor launch and unverified open_app does not fake foregroundPackage`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val fakeSvc = FakeAccessibilityService("com.android.launcher")
        LiveDeviceControlBridge.setService(fakeSvc)

        val launchedApps = CopyOnWriteArrayList<String>()
        val verifyGate = CompletableDeferred<Unit>()
        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override fun resolveLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else {
                    null
                }

            override fun resolveExactLaunchableAppFromCache(query: String): LaunchableAppInfo? = null

            override fun resolveUniqueLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else {
                    null
                }

            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                return LiveActionExecutionResult(
                    summaryLabel = "Membaca layar",
                    responseJson = JSONObject().put("ok", true),
                )
            }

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

            override suspend fun verifyRecentAppLaunch(
                packageName: String,
                appLabel: String,
                maxAttempts: Int,
            ): LiveActionExecutionResult {
                verifyGate.await()
                return LiveActionExecutionResult(
                    summaryLabel = "$appLabel terbuka",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("verified", true)
                        .put("taskState", "COMPLETED")
                        .put("packageName", packageName),
                )
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // Model emits observe_screen first (NOT open_app).
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("obs1", "observe_screen", "{}")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "obs1" } }

            // Compound user request + stalled assistant narration exercises the grounded supervisor (NOT just fast-path).
            fakeRtc.callbacks?.onInputTranscription("buka game sudoku lalu pilih level mudah", true)
            fakeRtc.callbacks?.onOutputTranscription("Memastikan tidak ada kendala saat membuka beranda Sudoku...", false)
            awaitCondition(onTick = { runCurrent() }) { launchedApps.isNotEmpty() }
            assertEquals(listOf("Sudoku Classic"), launchedApps)

            // Before deferred verification completes, foregroundPackage MUST NOT falsely claim Sudoku is open.
            assertFalse(
                "foregroundPackage must not be faked on LAUNCH_SENT",
                coordinator.uiState.value.foregroundPackage == "easy.sudoku.puzzle.solver.free",
            )

            // Once deferred verification confirms Sudoku actually opened, foregroundPackage & lastDeviceAction update honestly.
            verifyGate.complete(Unit)
            awaitCondition { coordinator.uiState.value.foregroundPackage == "easy.sudoku.puzzle.solver.free" }
            assertEquals("Sudoku Classic terbuka", coordinator.uiState.value.lastDeviceAction)

            coordinator.stopLiveSession()
            runCurrent()
        } finally {
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `sendToolResponseWithRetry retries transient failures and surfaces persistent delivery errors honestly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // Transient failure twice, then succeeds on 3rd attempt -> zero fail counter, zero error bubble.
            fakeRtc.failNextToolResponses.set(2)
            val okSent = coordinator.sendToolResponseWithRetry(
                id = "c_ok",
                name = "open_app",
                responseObj = JSONObject().put("ok", true),
                retryDelaysMs = listOf(1L, 1L, 1L),
            )
            assertTrue(okSent)
            assertEquals(3, fakeRtc.toolSendAttempts.get())
            assertEquals(1L, LiveScreenShareBridge.telemetry.snapshot().toolResultsSent)
            assertEquals(0L, LiveScreenShareBridge.telemetry.snapshot().toolResultsFailed)
            assertFalse(coordinator.uiState.value.protocolHasIssue)

            // Persistent failure -> fails after retries, records fail:1, sets protocolHasIssue=true, logs error action bubble.
            fakeRtc.failNextToolResponses.set(10)
            val failSent = coordinator.sendToolResponseWithRetry(
                id = "c_fail",
                name = "tap_element",
                responseObj = JSONObject().put("ok", true),
                retryDelaysMs = listOf(1L, 1L),
            )
            assertFalse(failSent)
            assertEquals(1L, LiveScreenShareBridge.telemetry.snapshot().toolResultsFailed)
            assertTrue(coordinator.uiState.value.protocolHasIssue)
            assertTrue(coordinator.uiState.value.protocolDiagnostics.contains("fail:1"))
            assertTrue(
                coordinator.uiState.value.transcripts.any {
                    it.role == "action" && it.isError && it.text.contains("tap_element")
                },
            )

            coordinator.stopLiveSession()
            runCurrent()
        } finally {
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `loop-break reconnect is deferred while a tool call is executing and suppressed final chunk closes assistant bubble`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val toolGate = CompletableDeferred<Unit>()
        val toolStarted = CompletableDeferred<Unit>()
        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                toolStarted.complete(Unit)
                toolGate.await()
                return LiveActionExecutionResult(
                    summaryLabel = "Selesai",
                    responseJson = JSONObject().put("ok", true),
                )
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()
            val connectsBefore = fakeRtc.connectCount.get()

            // Start a tool call and hold it open.
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("hold1", "observe_screen", "{}")))
            awaitCondition { toolStarted.isCompleted }

            // Emit a repetition loop while hold1 is active -> must NOT reconnect mid-tool!
            val loopPhrase = "Memastikan tidak ada kendala saat membuka beranda Sudoku... "
            repeat(4) {
                fakeRtc.callbacks?.onOutputTranscription(loopPhrase, false)
            }
            // Also send final chunk while suppressed -> bubble must finalize cleanly (not stuck streaming).
            fakeRtc.callbacks?.onOutputTranscription("", true)
            advanceTimeBy(400L)
            runCurrent()

            assertEquals("Must not reconnect while tool call is active", connectsBefore, fakeRtc.connectCount.get())
            val assistantEntries = coordinator.uiState.value.transcripts.filter { it.role == "assistant" }
            assertTrue("Assistant bubble must be finalized even when suppressed", assistantEntries.all { it.isFinal })

            toolGate.complete(Unit)
            awaitCondition { fakeRtc.toolResponses.any { it.first == "hold1" } }

            coordinator.stopLiveSession()
            runCurrent()
        } finally {
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `live_protocol_diagnostics_pill renders protocol stats and warning state in LiveSessionSheet`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                        protocolDiagnostics = "in:2 fn:1→0 fail:1 unk:1(foo)",
                        protocolHasIssue = true,
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_protocol_diagnostics_pill")
            .assertIsDisplayed()
            .assertTextContains("in:2 fn:1→0 fail:1 unk:1(foo)")
    }

    @Test
    fun `live_protocol_diagnostics_pill renders in compact transcript header layout`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                        protocolDiagnostics = "in:3 fn:2→2",
                        protocolHasIssue = false,
                        transcripts = listOf(
                            com.adamstudio.workspace.data.model.LiveTranscriptEntry(
                                id = "u1",
                                role = "user",
                                text = "Buka Sudoku",
                                isFinal = true,
                            ),
                        ),
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_protocol_diagnostics_pill")
            .assertIsDisplayed()
            .assertTextContains("in:3 fn:2→2")
    }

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
        val toolSendAttempts = AtomicInteger(0)
        val failNextToolResponses = AtomicInteger(0)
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
            toolSendAttempts.incrementAndGet()
            if (failNextToolResponses.getAndDecrement() > 0) {
                return false
            }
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
        override fun getCurrentForegroundPackage(): String = currentPkg
    }
}
