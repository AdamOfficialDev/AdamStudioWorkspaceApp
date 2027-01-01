package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveDuplexThinkingLevel
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveDuplexFixesAndThinkingLevelE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @After
    fun tearDown() {
        UniversalTracker.shared.clear()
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

    private class FakeTransport(
        override val supportsTextInput: Boolean = false,
        override val ownsAudioPipeline: Boolean = true,
        override val supportsRawVideoTrack: Boolean = true,
    ) : LiveSessionTransport {
        @Volatile
        override var isConnected: Boolean = false
        @Volatile
        var callbacks: GeminiLiveCallbacks? = null
        @Volatile
        var lastConfig: LiveSessionConfig? = null
        @Volatile
        var everOutputMuted: Boolean = false
        @Volatile
        var outputMuted: Boolean = false

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            this.lastConfig = config
            this.callbacks = callbacks
            this.isConnected = true
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsTextInput
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
        override fun setMicMuted(muted: Boolean) {}
        override fun setOutputAudioMuted(muted: Boolean) {
            outputMuted = muted
            if (muted) everOutputMuted = true
        }
        override fun disconnect() {
            isConnected = false
        }
    }

    private fun createCoordinatorHarness(
        scope: CoroutineScope,
        fakeRtc: FakeTransport,
        initialSettings: AppSettings = AppSettings(
            apiKey = "AIzaSyTestKey1234567890",
            liveModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
            liveTransportMode = LiveTransportMode.WEBRTC,
            liveInteractionMode = LiveInteractionMode.OBROLAN,
            liveDeviceControlEnabled = true,
        ),
    ): Triple<LiveSessionCoordinator, MutableStateFlow<AppSettings>, () -> Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val settingsFlow = MutableStateFlow(initialSettings)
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
            override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)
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
        val fakeWs = FakeTransport(supportsTextInput = true, ownsAudioPipeline = false, supportsRawVideoTrack = false)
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
            actionExecutor = LiveDeviceActionExecutor(context = app, settleDelayFn = {}),
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
            reconnectDelayProvider = { 0L },
        )
        return Triple(coordinator, settingsFlow) {
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    @Test
    fun interactionsParser_recognizesOfficialLifecycleEvents_withoutUnknownWarnings() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()
        val unknowns = mutableListOf<String>()

        parser.parse("""{"event_type":"interaction.connected"}""") { unknowns.add(it) }
        parser.parse("""{"event_type":"output.audio.start","stream_id":"out_0"}""") { unknowns.add(it) }
        parser.parse("""{"event_type":"output.audio.stop","stream_id":"out_0"}""") { unknowns.add(it) }
        parser.parse(
            """{"event_type":"interaction.status_update","status":"in_progress","usage":{"total_audio_seconds":3}}""",
        ) { unknowns.add(it) }
        assertTrue("Official lifecycle/status events must not trigger unknown callback: $unknowns", unknowns.isEmpty())

        val statusErr = parser.parse(
            """{"event_type":"interaction.status_update","error":{"code":500,"message":"boom"}}""",
        ) { unknowns.add(it) }
        assertEquals(1, statusErr.size)
        assertTrue(statusErr.single() is LiveServerEvent.Error)

        parser.parse("""{"event_type":"brand_new.mystery_event"}""") { unknowns.add(it) }
        assertEquals(listOf("brand_new.mystery_event"), unknowns)
    }

    @Test
    fun appSettings_defaultsToHigh_roundTripsAllLevels_andDeserializesLegacyJson() {
        val legacyJson = """{"apiKey":"test","liveModelId":"gemini-live-duplex-1"}"""
        val decodedLegacy = json.decodeFromString<AppSettings>(legacyJson)
        assertEquals(LiveDuplexThinkingLevel.HIGH, decodedLegacy.liveDuplexThinkingLevel)

        LiveDuplexThinkingLevel.entries.forEach { level ->
            val encoded = json.encodeToString(AppSettings(liveDuplexThinkingLevel = level))
            val decoded = json.decodeFromString<AppSettings>(encoded)
            assertEquals(level, decoded.liveDuplexThinkingLevel)

            val cfg = LiveSessionConfig(
                modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                duplexThinkingLevel = level,
            )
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
    fun coordinator_mergesWordLevelFinishedChunksIntoSingleBubble_andBreaksLoopAcrossFinishedChunks() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val fake = FakeTransport()
        val (coordinator, _, cleanup) = createCoordinatorHarness(scope, fake)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fake.callbacks != null && fake.lastConfig != null }
            assertEquals(LiveDuplexThinkingLevel.HIGH, fake.lastConfig?.duplexThinkingLevel)
            fake.callbacks?.onSetupComplete()
            awaitCondition(onTick = { runCurrent() }) {
                coordinator.uiState.value.connectionState == LiveConnectionState.LIVE
            }

            // Simulate word-by-word finished=true chunks (exact pattern observed in video).
            listOf("Masih", "memproses", "kembali", "ke", "homescreen.").forEach { word ->
                fake.callbacks?.onOutputTranscription(word, true)
            }
            awaitCondition(onTick = { runCurrent() }) {
                coordinator.uiState.value.transcripts.any {
                    it.role == "assistant" && it.text == "Masih memproses kembali ke homescreen."
                }
            }

            val assistantBubbles = coordinator.uiState.value.transcripts.filter { it.role == "assistant" }
            assertEquals("Word-level chunks must merge into 1 bubble", 1, assistantBubbles.size)
            assertEquals("Masih memproses kembali ke homescreen.", assistantBubbles.single().text)

            // Turn boundary creates a fresh bubble and resets loop guard cleanly.
            fake.callbacks?.onTurnComplete()
            runCurrent()
            fake.callbacks?.onOutputTranscription("Siap.", true)
            awaitCondition(onTick = { runCurrent() }) {
                coordinator.uiState.value.transcripts.count { it.role == "assistant" } == 2
            }

            // Exact loop repro: same sentence emitted 3x with finished=true on each chunk!
            fake.callbacks?.onTurnComplete()
            runCurrent()
            UniversalTracker.shared.clear()
            fake.everOutputMuted = false
            repeat(3) {
                fake.callbacks?.onOutputTranscription("Masih menunggu respons sistem untuk kembali ke beranda.", true)
            }
            awaitCondition(onTick = { runCurrent() }) {
                UniversalTracker.shared.snapshot.value.events.any { it.event == "duplex_break_loop" }
            }
            assertTrue("Loop breaker must mute output audio", fake.everOutputMuted)
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun coordinator_selectLiveDuplexThinkingLevel_persistsAndAppliesToSessionConfig() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val fake = FakeTransport()
        val (coordinator, settingsFlow, cleanup) = createCoordinatorHarness(scope, fake)
        try {
            assertEquals(LiveDuplexThinkingLevel.HIGH, coordinator.uiState.value.duplexThinkingLevel)
            coordinator.selectLiveDuplexThinkingLevel(LiveDuplexThinkingLevel.MEDIUM)
            assertEquals(LiveDuplexThinkingLevel.MEDIUM, settingsFlow.value.liveDuplexThinkingLevel)
            awaitCondition(onTick = { runCurrent() }) {
                coordinator.uiState.value.duplexThinkingLevel == LiveDuplexThinkingLevel.MEDIUM
            }

            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fake.lastConfig != null }
            assertEquals(LiveDuplexThinkingLevel.MEDIUM, fake.lastConfig?.duplexThinkingLevel)
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun globalAction_returnsVerifiedAndTaskState_andHomeVerifiesLauncher() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = shadowOf(app.packageManager)
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.miui.home"
                name = "com.miui.home.Launcher"
            }
        }
        @Suppress("DEPRECATION")
        pm.addResolveInfoForIntent(homeIntent, resolveInfo)

        var currentPkg = "com.aistudio.adamstudio.kxmzpq"
        var dispatchOk = true
        val svc = object : LiveDeviceControlService() {
            override fun getApplicationContext() = app
            override fun getCurrentForegroundPackage(): String = currentPkg
            override fun dispatchSystemGlobalAction(actionCode: Int): Boolean {
                if (dispatchOk && actionCode == GLOBAL_ACTION_HOME) {
                    currentPkg = "com.miui.home"
                }
                return dispatchOk
            }
        }

        val homeOk = svc.executeGlobalActionSuspend("home")
        assertTrue(homeOk.getBoolean("ok"))
        assertTrue(homeOk.getBoolean("verified"))
        assertEquals("COMPLETED", homeOk.getString("taskState"))
        assertEquals("com.miui.home", homeOk.getString("foregroundPackage"))

        dispatchOk = false
        val backFail = svc.executeGlobalAction("back")
        assertFalse(backFail.getBoolean("ok"))
        assertFalse(backFail.getBoolean("verified"))
        assertEquals("FAILED", backFail.getString("taskState"))

        dispatchOk = true
        val backOk = svc.executeGlobalAction("back")
        assertTrue(backOk.getBoolean("ok"))
        assertTrue(backOk.getBoolean("verified"))
        assertEquals("COMPLETED", backOk.getString("taskState"))
    }

    @Test
    fun settingsPanel_rendersThinkingLevelSelector_switchesLevels_andLocksDuringActiveSession() {
        var selected: LiveDuplexThinkingLevel? = null
        val snapshot = LiveSettingsSnapshot(
            activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
            activeTransportMode = LiveTransportMode.WEBRTC,
            voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
            autoOverlayEnabled = true,
            hasOverlayPermission = true,
            deviceControlEnabled = true,
            isAccessibilityActive = true,
            isAccessibilitySettingOnButUnbound = false,
            streamFps = 1,
            streamJpegQuality = 70,
            streamMaxEdgePx = 768,
            customSystemInstruction = "",
            webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
            webRtcAntiClipEnabled = true,
            isLocked = false,
            duplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = snapshot,
                    statusAccent = Color(0xFF10B981),
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectVoiceEffect = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onToggleCursorEnabled = {},
                    onToggleDebugCrosshairEnabled = {},
                    onRecalibrateCursor = {},
                    onClearCoordinateLog = {},
                    onRequestAccessibilityPermission = {},
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                    onSelectDuplexThinkingLevel = { selected = it },
                )
            }
        }

        composeTestRule.onNodeWithTag("live_duplex_thinking_level_low").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_duplex_thinking_level_medium").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_duplex_thinking_level_high").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_duplex_thinking_level_low").performScrollTo().performClick()
        assertEquals(LiveDuplexThinkingLevel.LOW, selected)

        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = com.adamstudio.workspace.data.model.LivePersonaStyle.JARVIS_ADAM,
            isFullDuplexInteractions = true,
        )
        assertFalse(prompt.contains("Memastikan tidak ada kendala"))
        assertTrue(prompt.length < 9_000)
    }

    @Test
    fun settingsPanel_disablesThinkingLevelSelector_whenSessionIsLocked() {
        val snapshot = LiveSettingsSnapshot(
            activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
            activeTransportMode = LiveTransportMode.WEBRTC,
            voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
            autoOverlayEnabled = true,
            hasOverlayPermission = true,
            deviceControlEnabled = true,
            isAccessibilityActive = true,
            isAccessibilitySettingOnButUnbound = false,
            streamFps = 1,
            streamJpegQuality = 70,
            streamMaxEdgePx = 768,
            customSystemInstruction = "",
            webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
            webRtcAntiClipEnabled = true,
            isLocked = true,
            duplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = snapshot,
                    statusAccent = Color(0xFF10B981),
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onRequestAccessibilityPermission = {},
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("live_duplex_thinking_level_low").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_duplex_thinking_level_medium").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_duplex_thinking_level_high").performScrollTo().assertIsNotEnabled()
    }
}
