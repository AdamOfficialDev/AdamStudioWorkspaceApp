package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.graphics.Rect
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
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
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Comprehensive end-to-end verification for Gemini Live Duplex (`gemini-live-duplex-1`)
 * sync, app discovery, transition frame freshness, spurious interruption protection,
 * auto-recovery non-interference, and severe WebRTC packet-loss advisories.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveDuplexSyncAndReliabilityE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.onImmediateFrameRequested = null
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveScreenShareBridge.sharpFrameJpegProvider = null
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.onImmediateFrameRequested = null
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveScreenShareBridge.sharpFrameJpegProvider = null
    }

    @Test
    fun `fast command router strips game and apk prefixes for open_app while preserving compound commands`() {
        val exactApps = setOf("sudoku", "whatsapp")
        val cases = listOf(
            "Buka game Sudoku" to "sudoku",
            "bukain game sudoku" to "sudoku",
            "mainkan game Sudoku" to "sudoku",
            "buka apk WhatsApp" to "whatsapp",
            "buka aplikasi game Sudoku" to "sudoku",
            "open game Sudoku" to "sudoku",
        )
        for ((phrase, expected) in cases) {
            val matched = LiveFastCommandRouter.match(
                rawTranscript = phrase,
                standbySnapshot = null,
                isInterim = true,
                appExistsCheck = { it in exactApps },
                exactAppExistsCheck = { it in exactApps },
            )
            assertNotNull("Expected fast-path match for '$phrase'", matched)
            assertEquals("open_app", matched!!.toolName)
            assertEquals(expected, JSONObject(matched.argsJson).getString("app_name"))
        }

        // Compound command must NOT hijack early — let Gemini Live execute the full plan.
        val compound = LiveFastCommandRouter.match(
            rawTranscript = "buka game sudoku lalu pilih expert",
            standbySnapshot = null,
            isInterim = false,
            appExistsCheck = { it in exactApps },
            exactAppExistsCheck = { it in exactApps },
        )
        assertNull(compound)
    }

    @Test
    fun `filterAndRankApps matches game sudoku and aplikasi whatsapp and rejects gibberish`() {
        val installed = listOf(
            LaunchableAppInfo("Calculator", "com.android.calculator2"),
            LaunchableAppInfo("Sudoku", "easy.sudoku.puzzle.solver.free"),
            LaunchableAppInfo("WhatsApp", "com.whatsapp"),
            LaunchableAppInfo("Play Games", "com.google.android.play.games"),
        )

        val sudokuMatches = LiveDeviceActionExecutor.filterAndRankApps("game sudoku", installed)
        assertTrue("Expected Sudoku to be found for 'game sudoku'", sudokuMatches.isNotEmpty())
        assertEquals("Sudoku", sudokuMatches.first().label)

        val waMatches = LiveDeviceActionExecutor.filterAndRankApps("aplikasi whatsapp", installed)
        assertTrue(waMatches.isNotEmpty())
        assertEquals("WhatsApp", waMatches.first().label)

        assertEquals(installed, LiveDeviceActionExecutor.filterAndRankApps("", installed))
        assertTrue(LiveDeviceActionExecutor.filterAndRankApps("zzzznonexistentapp999", installed).isEmpty())
    }

    @Test
    fun `prompt catalog injects full-duplex sync discipline only for LIVE_INTERACTIONS models`() {
        val duplexPrompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.STANDARD,
            interactionMode = LiveInteractionMode.OBROLAN,
            isFullDuplexInteractions = true,
        )
        assertTrue(duplexPrompt.contains("FULL-DUPLEX OPERATOR DISCIPLINE"))
        assertTrue(duplexPrompt.contains("CALL TOOLS IMMEDIATELY"))
        assertTrue(duplexPrompt.contains("ONE BRIEF ACKNOWLEDGMENT ONLY"))
        assertTrue(duplexPrompt.contains("GROUNDED, TRUTHFUL REPORTS ONLY"))
        assertTrue(duplexPrompt.contains("delegate_ui_mission"))

        val bidiPrompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.STANDARD,
            interactionMode = LiveInteractionMode.OBROLAN,
            isFullDuplexInteractions = false,
        )
        assertFalse(bidiPrompt.contains("FULL-DUPLEX OPERATOR DISCIPLINE"))
    }

    @Test
    fun `awaitFreshFrameJpeg returns null when requireFreshAfterSeq times out and returns frame once seq advances`() = runBlocking {
        LiveScreenShareBridge.setSharingActive(true, "720x1600")
        val staleJpeg = byteArrayOf(1, 2, 3)
        val freshJpeg = byteArrayOf(9, 8, 7, 6)
        var currentJpeg = staleJpeg
        LiveScreenShareBridge.sharpFrameJpegProvider = { _, _ -> currentJpeg }
        LiveScreenShareBridge.latestFrameJpegProvider = { currentJpeg }

        val seqBefore = LiveScreenShareBridge.telemetry.currentFrameSeq()

        // 1. No new frame arrives -> requireFreshAfterSeq=true MUST return null so real screenshot fallback runs.
        val timedOutFresh = LiveScreenShareBridge.awaitFreshFrameJpeg(
            afterSeq = seqBefore,
            timeoutMs = 50L,
            maxEdgePx = 1024,
            jpegQuality = 80,
            requireFreshAfterSeq = true,
        )
        assertNull("Expected null when frame seq did not advance", timedOutFresh)

        // 2. Legacy default (requireFreshAfterSeq=false) still returns cached frame.
        val legacyFallback = LiveScreenShareBridge.awaitFreshFrameJpeg(
            afterSeq = seqBefore,
            timeoutMs = 30L,
            maxEdgePx = 1024,
            jpegQuality = 80,
        )
        assertNotNull(legacyFallback)
        assertEquals(staleJpeg.size, legacyFallback!!.size)

        // 3. New frame advances seq -> returns the fresh frame immediately.
        LiveScreenShareBridge.onImmediateFrameRequested = {
            currentJpeg = freshJpeg
            LiveScreenShareBridge.telemetry.recordFrameCapture(captureMs = 5L, encodeMs = 5L, sent = true)
        }
        val arrived = LiveScreenShareBridge.awaitFreshFrameJpeg(
            afterSeq = seqBefore,
            timeoutMs = 200L,
            maxEdgePx = 1024,
            jpegQuality = 80,
            requireFreshAfterSeq = true,
        )
        assertNotNull(arrived)
        assertEquals(freshJpeg.size, arrived!!.size)
    }

    @Test
    fun `UI Navigator uses pre-launch frame seq, transition timeout, and includes top-left back safety rule`() = runBlocking {
        val currentPkg = java.util.concurrent.atomic.AtomicReference("com.adamstudio.workspace")
        val seqCounter = AtomicLong(10L)
        val recordedCalls = CopyOnWriteArrayList<Pair<Long, Long>>()
        val capturedPrompts = CopyOnWriteArrayList<String>()
        var pollCount = 0

        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = currentPkg.get()
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", currentPkg.get())
                .put("elementCount", 0)
                .put("elements", JSONArray())
            override fun extractScreenDigest(maxItems: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("digestText", "")
        }

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                foregroundPackageProvider = { currentPkg.get() },
                settleDelayFn = {
                    pollCount += 1
                    // Simulate cold-start taking ~840ms (> old 600ms limit!) before Sudoku reaches foreground.
                    if (pollCount >= 7) {
                        currentPkg.set("easy.sudoku.puzzle.solver.free")
                    }
                },
                requestImmediateFrame = {},
                frameSeqProvider = { seqCounter.get() },
                freshFrameProvider = { afterSeq, timeoutMs, _, _ ->
                    recordedCalls.add(afterSeq to timeoutMs)
                    seqCounter.incrementAndGet()
                    byteArrayOf(4, 5, 6)
                },
                uiPlannerWithImage = { prompt, _ ->
                    capturedPrompts.add(prompt)
                    if (capturedPrompts.size == 1) {
                        Result.success("""{"done":false,"verification":"open","summary":"wait","tool":"wait_ms","args":{"ms":50}}""")
                    } else {
                        Result.success("""{"done":true,"verification":"board ready","summary":"done"}""")
                    }
                },
            ),
            openAppHandler = {
                // Simulate splash frame advancing seq mid-launch while app is not yet settled.
                seqCounter.set(11L)
                LiveActionExecutionResult(
                    summaryLabel = "Membuka Sudoku",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", "Sudoku")
                        .put("packageName", "easy.sudoku.puzzle.solver.free"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val res = orchestrator.executeStep(
            "delegate_ui_mission",
            """{"goal":"Open Expert board","start_app":"Sudoku","max_steps":4}""",
        )
        assertTrue(res.result.responseJson.optBoolean("ok", false))
        assertEquals("easy.sudoku.puzzle.solver.free", currentPkg.get())
        assertTrue("Expected at least 1 fresh-frame call", recordedCalls.isNotEmpty())
        assertEquals(
            "Step 1 must wait past pre-launch frame seq (10), not splash seq (11)",
            10L,
            recordedCalls.first().first,
        )
        assertEquals(
            LiveSubAgentEngine.APP_TRANSITION_FRAME_WAIT_TIMEOUT_MS,
            recordedCalls.first().second,
        )
        assertTrue(capturedPrompts.first().contains("TRANSITION SAFETY"))
    }

    @Test
    fun `duplex coordinator ignores spurious model-speaking interrupts, cancels on real user speech, and injects duplex prompt`() = runTest {
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val host = TestHost(
                application = app,
                scope = scope,
                db = db,
                initialSettings = AppSettings(
                    apiKey = "AIzaTestDuplexKey",
                    liveModelId = "gemini-live-duplex-1",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveAutoOverlay = false,
                    liveDeviceControlEnabled = true,
                ),
            )
            val webRtcTransport = FakeTransport(ownsAudioPipeline = true, supportsRawVideoTrack = true, supportsTextInput = false)
            val wsTransport = FakeTransport(ownsAudioPipeline = false, supportsRawVideoTrack = false, supportsTextInput = true)
            val missionStarted = CountDownLatch(1)
            val missionCancelledLatch = CountDownLatch(1)

            val executor = object : LiveDeviceActionExecutor(app) {
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    if (name == "delegate_ui_mission") {
                        missionStarted.countDown()
                        try {
                            awaitCancellation()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            missionCancelledLatch.countDown()
                            throw e
                        }
                    }
                    return LiveActionExecutionResult("ok", JSONObject().put("ok", true))
                }
            }

            val liveClient = object : GeminiLiveClient(OkHttpClient()) {
                override val isConnected: Boolean get() = wsTransport.isConnected
                override val supportsTextInput: Boolean get() = true
                override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                    wsTransport.connect(geminiBaseUrl, apiKey, config, callbacks)
                }
                override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = wsTransport.sendAudioChunk(pcm16kBytes)
                override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = wsTransport.sendScreenFrameJpeg(jpegBytes)
                override fun sendTextMessage(text: String): Boolean = wsTransport.sendTextMessage(text)
                override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean =
                    wsTransport.sendToolResponse(id, name, responseObj)
                override fun disconnect() = wsTransport.disconnect()
            }

            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager({ null }, {}),
                liveClient = liveClient,
                audioEngine = NoOpAudioEngine(app),
                webRtcClient = webRtcTransport,
                overlayController = LiveOverlayController(app),
                actionExecutor = executor,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession(projectionResult = -1 to Intent())
            val connectDeadline = System.currentTimeMillis() + 5_000L
            while (webRtcTransport.lastConfig == null && System.currentTimeMillis() < connectDeadline) {
                runCurrent()
                Thread.sleep(15L)
            }
            runCurrent()
            assertNotNull(webRtcTransport.lastConfig)
            assertTrue(
                "Duplex system instruction must include full-duplex operator discipline",
                webRtcTransport.lastConfig!!.systemInstruction.contains("FULL-DUPLEX OPERATOR DISCIPLINE"),
            )

            webRtcTransport.lastCallbacks!!.onSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            // Start long-running UI mission (e.g., Sudoku Expert).
            webRtcTransport.lastCallbacks!!.onToolCalls(
                listOf(LiveToolCall(id = "m1", name = "delegate_ui_mission", argsJson = """{"goal":"Solve Sudoku"}""")),
            )
            runCurrent()
            assertTrue("Mission should start", missionStarted.await(1, TimeUnit.SECONDS))

            // Simulate full-duplex model narrating (isModelSpeaking=true, activeAssistantTranscriptId!=null)
            // with NO user speech -> spurious echo onInterrupted MUST NOT cancel the mission!
            webRtcTransport.lastCallbacks!!.onOutputTranscription("Siap, kukerjakan...", finished = false)
            webRtcTransport.lastCallbacks!!.onTelemetry(0, 2, isModelSpeaking = true)
            runCurrent()
            webRtcTransport.lastCallbacks!!.onInterrupted()
            runCurrent()
            assertFalse(
                "Spurious echo interrupt during model speech must NOT cancel duplex UI mission",
                missionCancelledLatch.await(150, TimeUnit.MILLISECONDS),
            )

            // Simulate REAL user speech barge-in (activeUserTranscriptId!=null) -> MUST cancel the mission!
            webRtcTransport.lastCallbacks!!.onInputTranscription("berhenti dulu", finished = false)
            runCurrent()
            webRtcTransport.lastCallbacks!!.onInterrupted()
            runCurrent()
            assertTrue(
                "Real user speech interrupt MUST cancel duplex UI mission",
                missionCancelledLatch.await(1, TimeUnit.SECONDS),
            )

            // Unit verification for Bidi vs Duplex helper parity.
            assertFalse(
                coordinator.shouldCancelMissionOnInterrupt(
                    isFullDuplexInteractions = true,
                    hasActiveUserSpeech = false,
                    isModelSpeaking = true,
                    hasActiveAssistantTranscript = true,
                ),
            )
            assertTrue(
                coordinator.shouldCancelMissionOnInterrupt(
                    isFullDuplexInteractions = true,
                    hasActiveUserSpeech = true,
                    isModelSpeaking = false,
                    hasActiveAssistantTranscript = false,
                ),
            )
            assertTrue(
                coordinator.shouldCancelMissionOnInterrupt(
                    isFullDuplexInteractions = false,
                    hasActiveUserSpeech = false,
                    isModelSpeaking = true,
                    hasActiveAssistantTranscript = false,
                ),
            )

            // Severe WebRTC packet loss emits ONE non-disruptive WebSocket advisory, without disconnecting.
            repeat(3) {
                webRtcTransport.lastCallbacks!!.onWebRtcQuality(
                    LiveWebRtcQualityStats(packetsLost = 3167, jitterMs = 25, quality = LiveNetworkQuality.POOR),
                )
            }
            runCurrent()
            val advisories = coordinator.uiState.value.transcripts.filter {
                it.text.contains("Kualitas WebRTC sangat buruk")
            }
            assertEquals("Advisory must appear exactly once per session", 1, advisories.size)
            assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
            assertFalse(webRtcTransport.disconnected)

            // Low packet-loss helper check (preserves existing WebRtcQualityAndCoordinatorE2eTest contract).
            assertFalse(
                coordinator.shouldAdviseWebSocketSwitch(
                    webRtcQuality = LiveNetworkQuality.POOR,
                    consecutivePoorTicks = 3,
                    packetsLost = 14,
                    jitterMs = 88,
                    alreadySuggested = false,
                ),
            )

            // Switching to WebSocket clears counters cleanly and reconnects.
            coordinator.switchToWebSocketAndReconnect()
            runCurrent()
            advanceTimeBy(450L)
            runCurrent()
            wsTransport.lastCallbacks!!.onSetupComplete()
            runCurrent()
            assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveNetworkQuality.UNKNOWN, coordinator.uiState.value.webRtcQuality)
            coordinator.stopLiveSession()
            runCurrent()
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class FakeTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsRawVideoTrack: Boolean,
        override val supportsTextInput: Boolean,
    ) : LiveSessionTransport {
        override var isConnected: Boolean = false
        var disconnected: Boolean = false
        var lastConfig: LiveSessionConfig? = null
        var lastCallbacks: GeminiLiveCallbacks? = null

        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            isConnected = true
            disconnected = false
            lastConfig = config
            lastCallbacks = callbacks
        }
        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsTextInput
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
        override fun disconnect() {
            isConnected = false
            disconnected = true
        }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
        override fun stop() {}
        override fun interruptPlayback() {}
        override fun setMicMuted(muted: Boolean) {}
    }

    private class TestHost(
        override val application: Application,
        override val scope: CoroutineScope,
        db: StudioDatabase,
        initialSettings: AppSettings,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val repository: StudioRepository = StudioRepository(db.conversationDao())
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        private val _settings = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings> = _settings.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)
        override fun currentSessionKey(): String = "duplex-test"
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
        override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { _settings.value = next }
        override fun cancelRecording() {}
    }
}
