package com.adamstudio.workspace

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveCustomModelInputE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun baseSnapshot(
        activeModelId: String,
        isLocked: Boolean = false,
    ): LiveSettingsSnapshot = LiveSettingsSnapshot(
        activeModelId = activeModelId,
        activeTransportMode = LiveTransportMode.WEBSOCKET,
        voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
        autoOverlayEnabled = true,
        hasOverlayPermission = true,
        deviceControlEnabled = true,
        isAccessibilityActive = true,
        isAccessibilitySettingOnButUnbound = false,
        streamFps = LiveModelCatalog.DEFAULT_FPS,
        streamJpegQuality = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
        streamMaxEdgePx = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
        customSystemInstruction = "",
        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
        webRtcAntiClipEnabled = true,
        isLocked = isLocked,
    )

    @Test
    fun `custom Live model normalization protocol routing payload building and persistence round-trip`() {
        val customBidiRaw = "  MODELS/gemini-2.5-flash-native-audio-preview-09-2025  "
        val customBidi = LiveModelCatalog.normalizeLiveModelId(customBidiRaw)
        assertEquals("gemini-2.5-flash-native-audio-preview-09-2025", customBidi)
        assertFalse(LiveModelCatalog.isPresetLiveModel(customBidi))
        assertTrue(LiveModelCatalog.isPresetLiveModel("models/${LiveModelCatalog.DEFAULT_LIVE_MODEL_ID}"))
        assertTrue(LiveModelCatalog.isPresetLiveModel(LiveModelCatalog.DUPLEX_LIVE_MODEL_ID))
        assertEquals(LiveProtocolMode.BIDI_GENERATE_CONTENT, LiveModelCatalog.protocolForModel(customBidi))
        assertTrue(LiveModelCatalog.supportsTextInput(customBidi))

        val setupJson = JSONObject(
            GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(modelId = customBidiRaw)),
        )
        assertEquals(
            "models/gemini-2.5-flash-native-audio-preview-09-2025",
            setupJson.getJSONObject("setup").getString("model"),
        )

        val customDuplexRaw = "models/gemini-live-duplex-2"
        val customDuplex = LiveModelCatalog.normalizeLiveModelId(customDuplexRaw)
        assertEquals("gemini-live-duplex-2", customDuplex)
        assertFalse(LiveModelCatalog.isPresetLiveModel(customDuplex))
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel(customDuplex))
        assertFalse(LiveModelCatalog.supportsTextInput(customDuplex))

        val interactionJson = JSONObject(
            GeminiLiveInteractionsProtocol.buildInteractionCreateJson(LiveSessionConfig(modelId = customDuplexRaw)),
        )
        assertEquals("gemini-live-duplex-2", interactionJson.getString("model"))

        // AppSettings JSON round-trip keeps arbitrary custom model ID intact
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = json.encodeToString(AppSettings(liveModelId = customBidi))
        val decoded = json.decodeFromString<AppSettings>(encoded)
        assertEquals(customBidi, decoded.liveModelId)
        assertEquals(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, LiveModelCatalog.normalizeLiveModelId("   models/   "))

        // WebRTC capability routing: only Interactions models use /v1beta/interactions:webrtc
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID))
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc(LiveModelCatalog.DUPLEX_LIVE_MODEL_ID))
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc("gemini-live-duplex-2"))
        assertFalse(LiveModelCatalog.supportsInteractionsWebRtc(LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID))
        assertFalse(LiveModelCatalog.supportsInteractionsWebRtc(LiveModelCatalog.GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID))
        assertFalse(LiveModelCatalog.supportsInteractionsWebRtc(customBidi))
        assertTrue(LiveModelCatalog.isPresetLiveModel(LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID))
        assertTrue(LiveModelCatalog.isPresetLiveModel(LiveModelCatalog.GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID))

        val setup38 = JSONObject(
            GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(modelId = LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID)),
        ).getJSONObject("setup")
        assertEquals("models/gemini-3.8-live", setup38.getString("model"))
        assertFalse(setup38.getJSONObject("generationConfig").has("thinkingConfig"))

        val setup38Thinking = JSONObject(
            GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(modelId = LiveModelCatalog.GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID)),
        ).getJSONObject("setup")
        assertEquals("models/gemini-3.8-live-extended-thinking", setup38Thinking.getString("model"))
    }

    @Test
    fun `Compose E2E lets user enter custom Bidi and Duplex Live model IDs show active KUSTOM badge and revert to preset`() {
        var activeModel by mutableStateOf(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
        val appliedModels = mutableListOf<String>()

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = baseSnapshot(activeModelId = activeModel, isLocked = false),
                    statusAccent = Color(0xFF10B981),
                    onClose = {},
                    onSelectModel = {
                        appliedModels.add(it)
                        activeModel = it
                    },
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
        composeTestRule.waitForIdle()

        // Preset is active initially -> no KUSTOM badge and apply button disabled on blank input
        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertDoesNotExist()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button").assertIsNotEnabled()

        // Enter custom BidiGenerateContent model ID with mixed-case models/ prefix and whitespace
        composeTestRule.onNodeWithTag("live_model_custom_input")
            .performScrollTo()
            .performTextReplacement("  MODELS/gemini-2.5-flash-native-audio-preview-09-2025  ")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Protokol: BidiGenerateContent", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button")
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals("gemini-2.5-flash-native-audio-preview-09-2025", activeModel)
        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("KUSTOM").assertIsDisplayed()
        composeTestRule.onNodeWithText("ID Model Sudah Aktif").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button").assertIsNotEnabled()

        // Replace with custom Duplex model ID -> protocol hint switches to Live Interactions
        composeTestRule.onNodeWithTag("live_model_custom_input")
            .performScrollTo()
            .performTextReplacement("gemini-live-duplex-2")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Protokol: Live Interactions", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button")
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals("gemini-live-duplex-2", activeModel)

        // Switching back to preset clears the KUSTOM badge cleanly
        composeTestRule.onNodeWithTag("live_model_option_${LiveModelCatalog.DEFAULT_LIVE_MODEL_ID}")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, activeModel)
        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertDoesNotExist()
        assertEquals(
            listOf(
                "gemini-2.5-flash-native-audio-preview-09-2025",
                "gemini-live-duplex-2",
                LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            ),
            appliedModels,
        )

        // Selecting Gemini 3.8 Live preset disables WebRTC (WS ONLY) and explains BidiGenerateContent requirement
        composeTestRule.onNodeWithTag("live_model_option_${LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID}")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID, activeModel)
        composeTestRule.onNodeWithTag("live_transport_option_webrtc")
            .performScrollTo()
            .assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_transport_option_websocket").assertIsEnabled()
        composeTestRule.onNodeWithText("WS ONLY").assertIsDisplayed()
        composeTestRule.onNodeWithText("otomatis terhubung lewat WebSocket", substring = true).assertIsDisplayed()

        // Returning to Gemini Live 1 re-enables WebRTC
        composeTestRule.onNodeWithTag("live_model_option_${LiveModelCatalog.DEFAULT_LIVE_MODEL_ID}")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_transport_option_webrtc")
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `Compose E2E disables custom model input and apply button when live session is locked`() {
        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = baseSnapshot(
                        activeModelId = "gemini-2.5-flash-native-audio-preview-09-2025",
                        isLocked = true,
                    ),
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
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_input").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Terkunci selama sesi aktif").assertIsDisplayed()
    }
}
