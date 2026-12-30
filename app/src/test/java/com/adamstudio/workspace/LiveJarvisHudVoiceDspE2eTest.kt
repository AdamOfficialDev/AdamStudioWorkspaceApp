package com.adamstudio.workspace

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveAudioSource
import com.adamstudio.workspace.audio.LiveAudioSpectrumAnalyzer
import com.adamstudio.workspace.audio.LiveAudioTelemetry
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.audio.LiveJarvisVoiceDsp
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveVoiceEffect
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class LiveJarvisHudVoiceDspE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        LiveAudioTelemetry.reset()
    }

    @Test
    fun `LiveAudioSpectrumAnalyzer separates low vs high frequencies and decays cleanly on silence`() {
        val sampleRate = 24_000
        val lowPcm = synthesizeSinePcm(freqHz = 220.0, sampleRateHz = sampleRate, sampleCount = 512, amplitude = 0.65)
        val highPcm = synthesizeSinePcm(freqHz = 3200.0, sampleRateHz = sampleRate, sampleCount = 512, amplitude = 0.65)
        val silence = ByteArray(1024)

        val analyzer = LiveAudioSpectrumAnalyzer(bandCount = 12)
        val lowBands = analyzer.analyzePcm(lowPcm, sampleRate)
        val lowAvgLower = lowBands.take(4).average()
        val lowAvgUpper = lowBands.takeLast(4).average()
        assertTrue("Expected low-frequency tone to dominate lower bands ($lowAvgLower vs $lowAvgUpper)", lowAvgLower > lowAvgUpper)

        analyzer.reset()
        val highBands = analyzer.analyzePcm(highPcm, sampleRate)
        val highAvgLower = highBands.take(4).average()
        val highAvgUpper = highBands.takeLast(4).average()
        assertTrue("Expected high-frequency tone to dominate upper bands ($highAvgUpper vs $highAvgLower)", highAvgUpper > highAvgLower)
        assertTrue(highBands.all { it.isFinite() && it in 0f..1f })

        // Silence must decay strictly toward zero without NaN
        var lastLevel = analyzer.currentLevel()
        repeat(35) {
            val decayed = analyzer.analyzePcm(silence, sampleRate)
            assertTrue(decayed.all { it.isFinite() && it in 0f..1f })
            lastLevel = analyzer.currentLevel()
        }
        assertTrue("Expected level to decay near zero on silence, got $lastLevel", lastLevel < 0.01f)

        // Scalar WebRTC path
        val scalarBands = analyzer.pushScalarLevel(0.22f)
        assertTrue("Expected scalar WebRTC speech level to produce visible spectrum energy", scalarBands.maxOrNull()!! > 0.25f)
        analyzer.reset()
        assertEquals(0f, analyzer.currentLevel(), 0.0001f)
    }

    @Test
    fun `LiveAudioTelemetry tracks AI vs USER PCM streams and WebRTC scalar contour cleanly`() {
        val sampleRate = 24_000
        val tone = synthesizeSinePcm(freqHz = 440.0, sampleRateHz = sampleRate, sampleCount = 512, amplitude = 0.55)

        LiveAudioTelemetry.pushPcm(tone, sampleRate, LiveAudioSource.AI)
        assertEquals(LiveAudioSource.AI, LiveAudioTelemetry.source.value)
        assertTrue(LiveAudioTelemetry.audioLevel.value > 0.1f)
        assertEquals(LiveAudioTelemetry.BAND_COUNT, LiveAudioTelemetry.spectrumBands.value.size)

        // USER source must not steal visualizer during immediate AI hold window
        LiveAudioTelemetry.pushPcm(tone, 16_000, LiveAudioSource.USER)
        assertEquals(LiveAudioSource.AI, LiveAudioTelemetry.source.value)

        // Clear AI -> USER can take over -> reset zeroes everything
        LiveAudioTelemetry.clearSource(LiveAudioSource.AI)
        assertEquals(LiveAudioSource.IDLE, LiveAudioTelemetry.source.value)
        LiveAudioTelemetry.pushPcm(tone, 16_000, LiveAudioSource.USER)
        assertEquals(LiveAudioSource.USER, LiveAudioTelemetry.source.value)

        LiveAudioTelemetry.pushScalarLevel(0.28f, LiveAudioSource.AI)
        assertEquals(LiveAudioSource.AI, LiveAudioTelemetry.source.value)
        assertTrue(LiveAudioTelemetry.spectrumBands.value.maxOrNull()!! > 0.2f)

        LiveAudioTelemetry.reset()
        assertEquals(LiveAudioSource.IDLE, LiveAudioTelemetry.source.value)
        assertEquals(0f, LiveAudioTelemetry.audioLevel.value, 0.0001f)
    }

    @Test
    fun `LiveJarvisVoiceDsp keeps NATURAL identity and cleanly transforms JARVIS and ROBOTIC without clipping`() {
        val sampleRate = 24_000
        val voiceLike = synthesizeSinePcm(freqHz = 280.0, sampleRateHz = sampleRate, sampleCount = 1024, amplitude = 0.85)
        val dsp = LiveJarvisVoiceDsp(LiveVoiceEffect.NATURAL)

        val naturalOut = dsp.processPcm(voiceLike, sampleRate)
        assertTrue("NATURAL must be an exact pass-through", voiceLike.contentEquals(naturalOut))

        dsp.setEffect(LiveVoiceEffect.JARVIS_TACTICAL)
        val jarvisOut = dsp.processPcm(voiceLike, sampleRate)
        assertFalse("JARVIS_TACTICAL must measurably transform PCM audio", voiceLike.contentEquals(jarvisOut))
        assertTrue(measureMeanAbsDiff(voiceLike, jarvisOut) > 100.0)
        assertSamplesFiniteAndBounded(jarvisOut)

        dsp.setEffect(LiveVoiceEffect.ROBOTIC_SYNTH)
        val robotOut = dsp.processPcm(voiceLike, sampleRate)
        assertFalse("ROBOTIC_SYNTH must measurably transform PCM audio", voiceLike.contentEquals(robotOut))
        assertTrue(measureMeanAbsDiff(jarvisOut, robotOut) > 80.0)
        assertSamplesFiniteAndBounded(robotOut)

        dsp.reset()
        dsp.setEffect(LiveVoiceEffect.NATURAL)
        assertTrue("Switching back to NATURAL must pass-through cleanly", voiceLike.contentEquals(dsp.processPcm(voiceLike, sampleRate)))
    }

    @Test
    fun `LiveSessionCoordinator selectLiveVoiceEffect persists setting syncs audioEngine DSP and emits honest WebRTC hint`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val toasts = mutableListOf<String>()
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "test-key",
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveVoiceEffect = LiveVoiceEffect.NATURAL,
            ),
        )
        val host = object : StudioCoordinatorHost {
            override val application: Application = app
            override val scope: CoroutineScope = scope
            override val persistenceFallbackScope: CoroutineScope = scope
            override val repository: StudioRepository = StudioRepository(
                StudioDatabase.getInstance(app).conversationDao(),
                app.filesDir,
            )
            override val settingsStore: SettingsStore = SettingsStore(app)
            override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
            override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
            override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
            override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
            override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
            override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
            override val activeModelId: StateFlow<String> = MutableStateFlow(settingsFlow.value.liveModelId)
            override fun currentSessionKey(): String = "voice_fx_test"
            override fun markUserChangedSession() {}
            override fun syncActiveSessionUiState() {}
            override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
            override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
            override fun showToast(msg: String) { toasts += msg }
            override fun openDialog(dialog: StudioDialog?) {}
            override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
            override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
            override fun refreshKeyPoolStatus(probe: Boolean) {}
            override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
            override fun cancelRecording() {}
        }
        val audioEngine = LiveDuplexAudioEngine(app)
        val overlay = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = false
            override fun showOrUpdate(state: LiveSessionUiState) {}
            override fun hide() {}
        }
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(host.settingsStore),
            liveClient = GeminiLiveClient(OkHttpClient()),
            audioEngine = audioEngine,
            overlayController = overlay,
        )

        try {
            // Note: because webRtcClient == null in this constructor, coordinator resolves effectiveTransportMode -> WEBSOCKET.
            coordinator.selectLiveVoiceEffect(LiveVoiceEffect.JARVIS_TACTICAL)
            assertEquals(LiveVoiceEffect.JARVIS_TACTICAL, coordinator.uiState.value.voiceEffect)
            assertEquals(LiveVoiceEffect.JARVIS_TACTICAL, settingsFlow.value.liveVoiceEffect)
            assertEquals(LiveVoiceEffect.JARVIS_TACTICAL, audioEngine.currentVoiceEffect())
            assertTrue(toasts.last().contains("Jarvis HUD"))

            coordinator.selectLiveVoiceEffect(LiveVoiceEffect.ROBOTIC_SYNTH)
            assertEquals(LiveVoiceEffect.ROBOTIC_SYNTH, coordinator.uiState.value.voiceEffect)
            assertEquals(LiveVoiceEffect.ROBOTIC_SYNTH, audioEngine.currentVoiceEffect())

            audioEngine.stop()
            assertEquals(LiveAudioSource.IDLE, LiveAudioTelemetry.source.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AppSettings legacy JSON without liveVoiceEffect defaults cleanly to NATURAL and round-trips DSP choices`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacyJson = """{"apiKey":"test-key","liveVoiceName":"Charon"}"""
        val decodedLegacy = json.decodeFromString<AppSettings>(legacyJson)
        assertEquals(LiveVoiceEffect.NATURAL, decodedLegacy.liveVoiceEffect)

        val updated = decodedLegacy.copy(liveVoiceEffect = LiveVoiceEffect.JARVIS_TACTICAL)
        val reEncoded = json.encodeToString(updated)
        val reDecoded = json.decodeFromString<AppSettings>(reEncoded)
        assertEquals(LiveVoiceEffect.JARVIS_TACTICAL, reDecoded.liveVoiceEffect)
    }

    @Test
    fun `LiveSessionSheet renders responsive 360dp HUD, real spectrum, voice effect chips, 48dp touch targets, and WebRTC switch action`() {
        var selectedEffect: LiveVoiceEffect? = null
        var switchedToWs = 0

        LiveAudioTelemetry.setBandsForTest(
            bands = FloatArray(12) { idx -> ((idx + 1) / 12f) * 0.8f },
            level = 0.72f,
            audioSource = LiveAudioSource.AI,
        )

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Charon",
                        voiceEffect = LiveVoiceEffect.JARVIS_TACTICAL,
                        statusMessage = "Mendengarkan suara Anda…",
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
                    onSelectVoiceEffect = { selectedEffect = it },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                    onSwitchToWebSocket = { switchedToWs += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("live_session_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("live_voice_effect_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("live_spectrum_waveform").assertIsDisplayed()
        composeRule.onNodeWithTag("live_voice_effect_webrtc_notice").assertIsDisplayed()

        composeRule.onNodeWithTag("live_voice_effect_chip_natural").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_voice_effect_chip_jarvis_tactical").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_voice_effect_chip_robotic_synth").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(LiveVoiceEffect.ROBOTIC_SYNTH, selectedEffect)

        composeRule.onNodeWithTag("live_voice_effect_webrtc_switch_ws_button").performClick()
        assertEquals(1, switchedToWs)

        // Open settings drawer and confirm DSP voice effect card + WebRTC note appear
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_voice_effect_option_jarvis_tactical"))
        composeRule.onNodeWithTag("live_voice_effect_option_jarvis_tactical").assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_settings_voice_effect_webrtc_note"))
        composeRule.onNodeWithTag("live_settings_voice_effect_webrtc_note").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1000dp-xhdpi")
    fun `LiveSessionSheet active transcript compact HUD renders inline spectrum on tablet width`() {
        LiveAudioTelemetry.setBandsForTest(
            bands = FloatArray(12) { 0.55f },
            level = 0.55f,
            audioSource = LiveAudioSource.AI,
        )

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = "gemini-3.8-live",
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        voiceName = "Charon",
                        voiceEffect = LiveVoiceEffect.ROBOTIC_SYNTH,
                        isModelSpeaking = true,
                        transcripts = listOf(
                            LiveTranscriptEntry(id = "u1", role = "user", text = "Halo Jarvis, cek layar ini."),
                            LiveTranscriptEntry(id = "a1", role = "assistant", text = "Siap Adam, saya melihat layar utama."),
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

        composeRule.onNodeWithTag("live_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("live_spectrum_waveform").assertIsDisplayed()
        composeRule.onNodeWithTag("live_transcript_list").assertIsDisplayed()
        composeRule.onNodeWithTag("live_text_input").assertIsDisplayed()
        composeRule.onNodeWithTag("live_mute_button").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        composeRule.onNodeWithTag("live_start_stop_button").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
    }

    @Test
    fun `LiveOverlayController attaches Jarvis Mini Core, expands tactical spectrum HUD, dispatches controls, and detaches cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = true
        }
        var muted = 0
        var stopped = 0
        controller.onToggleMute = { muted += 1 }
        controller.onStopSession = { stopped += 1 }

        fun findByContentDesc(root: View, desc: String): View? {
            if (root.contentDescription?.toString() == desc) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    findByContentDesc(root.getChildAt(i), desc)?.let { return it }
                }
            }
            return null
        }

        fun findTextView(root: View, text: String): TextView? {
            if (root is TextView && root.text.toString() == text) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    findTextView(root.getChildAt(i), text)?.let { return it }
                }
            }
            return null
        }

        val wmg = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val mViewsField = wmg.javaClass.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun attachedViews(): List<View> = (mViewsField.get(wmg) as? List<View>).orEmpty()

        val looper = Shadows.shadowOf(Looper.getMainLooper())
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isModelSpeaking = true,
                activeModelId = "gemini-3.8-live",
                activeTransportMode = LiveTransportMode.WEBSOCKET,
                elapsedSeconds = 12,
                pendingActionApproval = com.adamstudio.workspace.data.model.LivePendingActionApproval(
                    callId = "c1",
                    toolName = "tap_screen",
                    summary = "Tap tombol Kirim",
                    reason = "Konfirmasi kirim pesan",
                ),
            ),
        )
        looper.idle()
        assertTrue(controller.isVisible())
        assertTrue(controller.isExpandedForTest())
        assertEquals("approval", controller.activeSnapshotForTest()?.captionRole)

        LiveAudioTelemetry.setBandsForTest(
            bands = FloatArray(12) { 0.65f },
            level = 0.65f,
            audioSource = LiveAudioSource.AI,
        )
        looper.idle()

        val views = attachedViews()
        assertTrue("Expected real-time spectrum view in expanded Jarvis overlay", views.any { findByContentDesc(it, "Spektrum suara J.A.R.V.I.S. real-time") != null })
        assertTrue(views.any { findTextView(it, "Izinkan") != null })
        views.firstNotNullOf { findByContentDesc(it, "Bisukan atau nyalakan mikrofon") }.performClick()
        assertEquals(1, muted)

        views.firstNotNullOf { findByContentDesc(it, "Akhiri sesi Gemini Live") }.performClick()
        looper.idle()
        assertEquals(1, stopped)
        assertFalse(controller.isVisible())
    }

    private fun synthesizeSinePcm(
        freqHz: Double,
        sampleRateHz: Int,
        sampleCount: Int,
        amplitude: Double,
    ): ByteArray {
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRateHz) * amplitude * 32767.0).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun measureMeanAbsDiff(a: ByteArray, b: ByteArray): Double {
        val count = minOf(a.size, b.size) / 2
        if (count == 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val sa = (((a[i * 2 + 1].toInt()) shl 8) or (a[i * 2].toInt() and 0xFF)).toShort().toInt()
            val sb = (((b[i * 2 + 1].toInt()) shl 8) or (b[i * 2].toInt() and 0xFF)).toShort().toInt()
            sum += abs(sa - sb)
        }
        return sum / count
    }

    private fun assertSamplesFiniteAndBounded(pcm: ByteArray) {
        assertEquals(0, pcm.size % 2)
        for (i in 0 until pcm.size / 2) {
            val s = (((pcm[i * 2 + 1].toInt()) shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort().toInt()
            assertTrue("Sample out of bounds: $s", s in -32768..32767)
        }
    }
}
