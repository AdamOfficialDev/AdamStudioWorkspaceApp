package com.adamstudio.workspace

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.ui.sheets.ActiveLiveMiniBanner
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveSessionUiRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `idle sheet shows missing key banner and lets user choose model and voice`() {
        var selectedModel = ""
        var selectedVoice = ""
        var openedSettings = false
        var requestedScreenShare = false

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
                    ),
                    hasApiKey = false,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = { requestedScreenShare = true },
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = { selectedModel = it },
                    onSelectVoice = { selectedVoice = it },
                    onClearTranscripts = {},
                    onOpenSettings = { openedSettings = true },
                )
            }
        }

        composeRule.onNodeWithTag("live_missing_key_banner").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(openedSettings)

        composeRule.onNodeWithTag("live_readiness_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("live_quick_command_observe").assertIsDisplayed()
        composeRule.onNodeWithTag("live_quick_command_youtube").assertIsDisplayed()

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_model_option_${LiveModelCatalog.DUPLEX_LIVE_MODEL_ID}").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_voice_option_Puck"))
        composeRule.onNodeWithTag("live_voice_option_Puck").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasText("51 TOOL"))
        composeRule.onNodeWithText("51 TOOL").assertIsDisplayed()
        composeRule.waitForIdle()
        assertEquals(LiveModelCatalog.DUPLEX_LIVE_MODEL_ID, selectedModel)
        assertEquals("Puck", selectedVoice)

        composeRule.onNodeWithTag("live_screen_share_button").performClick()
        composeRule.waitForIdle()
        assertTrue(requestedScreenShare)
    }

    @Test
    fun `live sheet renders transcripts sends steering text toggles mute and stops session`() {
        var mutedToggled = false
        var stoppedScreen = false
        var stoppedSession = false
        val sentMessages = mutableListOf<String>()

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        isScreenSharing = true,
                        screenResolutionLabel = "540×1024",
                        framesSent = 12,
                        elapsedSeconds = 42,
                        isExecutingAction = true,
                        lastDeviceAction = "Tap elemen #4",
                        foregroundPackage = "com.google.android.youtube",
                        statusMessage = "LIVE · Suara & layar aktif",
                        transcripts = listOf(
                            LiveTranscriptEntry("u1", "user", "Lagi ada tombol apa ini?"),
                            LiveTranscriptEntry("act1", "action", "Membaca layar…"),
                            LiveTranscriptEntry("a1", "assistant", "Ada tombol Bagikan Layar di bagian bawah."),
                        ),
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = { stoppedSession = true },
                    onRequestScreenShare = {},
                    onStopScreenShare = { stoppedScreen = true },
                    onToggleMute = { mutedToggled = true },
                    onSendText = {
                        sentMessages.add(it)
                        true
                    },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithText("Lagi ada tombol apa ini?").assertIsDisplayed()
        composeRule.onNodeWithText("Ada tombol Bagikan Layar di bagian bawah.").assertIsDisplayed()
        composeRule.onNodeWithTag("live_action_ticker").assertIsDisplayed()
        composeRule.onNodeWithText("Tap elemen #4").assertIsDisplayed()
        composeRule.onNodeWithText("Youtube").assertIsDisplayed()
        composeRule.onNodeWithText("Membaca layar…").assertIsDisplayed()
        composeRule.onNodeWithText("12 frame").assertIsDisplayed()

        composeRule.onNodeWithTag("live_text_input").performTextReplacement("Jelaskan ikon kiri")
        composeRule.onNodeWithTag("live_send_text_button").performClick()
        composeRule.onNodeWithTag("live_mute_button").performClick()
        composeRule.onNodeWithTag("live_screen_share_button").performClick()
        composeRule.onNodeWithTag("live_start_stop_button").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("Jelaskan ikon kiri"), sentMessages)
        assertTrue(mutedToggled)
        assertTrue(stoppedScreen)
        assertTrue(stoppedSession)
    }

    @Test
    fun `mini banner opens sheet on tap and stops on close button`() {
        var opened = false
        var stopped = false

        composeRule.setContent {
            AdamStudioTheme {
                ActiveLiveMiniBanner(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        isScreenSharing = true,
                        elapsedSeconds = 15,
                    ),
                    onOpenSheet = { opened = true },
                    onStop = { stopped = true },
                )
            }
        }

        composeRule.onNodeWithTag("active_live_mini_banner").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("active_live_mini_stop_button").performClick()
        composeRule.waitForIdle()
        assertTrue(opened)
        assertTrue(stopped)
    }

    @Test
    fun `overlay config toggle permission button and live home overlay button work`() {
        var toggledAutoOverlay: Boolean? = null
        var requestedOverlayPermission = false
        var enteredOverlayHome = false
        var toggledDeviceControl: Boolean? = null
        var requestedAccessibilityCount = 0

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        isScreenSharing = true,
                        audioChunksSent = 9,
                        audioChunksReceived = 4,
                        audioOutputLabel = "Speaker",
                        deviceControlEnabled = true,
                        isAccessibilityActive = false,
                        deviceActionsExecuted = 3,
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
                    autoOverlayEnabled = true,
                    hasOverlayPermission = false,
                    onToggleAutoOverlay = { toggledAutoOverlay = it },
                    onRequestOverlayPermission = { requestedOverlayPermission = true },
                    onEnterOverlayHomeMode = { enteredOverlayHome = true },
                    onToggleDeviceControl = { toggledDeviceControl = it },
                    onRequestAccessibilityPermission = { requestedAccessibilityCount += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("live_audio_telemetry_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Speaker · mic 9 · suara 4").assertIsDisplayed()
        composeRule.onNodeWithText("3 aksi").assertIsDisplayed()
        composeRule.onNodeWithTag("live_accessibility_status_pill").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("live_overlay_home_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_auto_overlay_switch"))
        composeRule.onNodeWithTag("live_auto_overlay_switch").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_overlay_permission_button"))
        composeRule.onNodeWithTag("live_overlay_permission_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_device_control_switch"))
        composeRule.onNodeWithTag("live_device_control_switch").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_accessibility_button"))
        composeRule.onNodeWithTag("live_accessibility_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(enteredOverlayHome)
        assertEquals(false, toggledAutoOverlay)
        assertEquals(false, toggledDeviceControl)
        assertTrue(requestedOverlayPermission)
        assertEquals(2, requestedAccessibilityCount)
    }

    @Test
    fun `live sheet swallows taps on non-interactive areas so underlying screen never receives clicks`() {
        var underlyingHeaderClicks = 0
        var underlyingCenterClicks = 0
        var minimized = false

        composeRule.setContent {
            AdamStudioTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Simulate StudioRootScreen header pill + model selector underneath LiveSessionSheet
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .align(Alignment.TopCenter)
                            .clickable { underlyingHeaderClicks += 1 }
                            .testTag("underlying_header_button"),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .align(Alignment.Center)
                            .clickable { underlyingCenterClicks += 1 }
                            .testTag("underlying_center_button"),
                    )

                    LiveSessionSheet(
                        state = LiveSessionUiState(
                            connectionState = LiveConnectionState.IDLE,
                            activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                            voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
                        ),
                        hasApiKey = true,
                        onMinimize = { minimized = true },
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
        }

        // Tap directly over non-clickable top header title area and middle empty area
        composeRule.onNodeWithTag("live_session_sheet").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(centerX, 40f))
            click(center)
        }
        composeRule.waitForIdle()
        assertEquals(0, underlyingHeaderClicks)
        assertEquals(0, underlyingCenterClicks)

        // Internal controls inside LiveSessionSheet must remain clickable
        composeRule.onNodeWithTag("live_minimize_button").performClick()
        composeRule.waitForIdle()
        assertTrue(minimized)
        assertEquals(0, underlyingHeaderClicks)
    }

    @Test
    fun `unbound accessibility setting displays honest Re-bind state and opens settings callback`() {
        var requestedAccessibility = 0

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        deviceControlEnabled = true,
                        isAccessibilityActive = false,
                        isAccessibilitySettingOnButUnbound = true,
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
                    onRequestAccessibilityPermission = { requestedAccessibility += 1 },
                )
            }
        }

        composeRule.onNodeWithText("Re-bind").assertIsDisplayed()
        composeRule.onNodeWithTag("live_accessibility_status_pill").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Koneksi Aksesibilitas putus — ketuk untuk matikan & nyalakan ulang").assertIsDisplayed()

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasText("Re-bind Aksesibilitas (OFF → ON)"))
        composeRule.onNodeWithText("Re-bind Aksesibilitas (OFF → ON)").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(2, requestedAccessibility)
    }

    @Test
    fun `duplex live model hides discrete text input and shows honest full-duplex notice`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        voiceName = "Kore",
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
                )
            }
        }

        composeRule.onNodeWithTag("live_duplex_voice_only_note").assertIsDisplayed()
        composeRule.onNodeWithTag("live_text_input").assertDoesNotExist()
        composeRule.onNodeWithTag("live_quick_command_observe").assertDoesNotExist()
    }

    @Test
    fun `idle sheet lets user switch transport mode between WebRTC and WebSocket`() {
        var selectedMode: LiveTransportMode? = null

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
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
                    onSelectTransportMode = { selectedMode = it },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithText("gemini-live-1 · WebRTC · suara Zephyr").assertIsDisplayed()
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_transport_option_webrtc").assertIsDisplayed()
        composeRule.onNodeWithTag("live_transport_option_websocket").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LiveTransportMode.WEBSOCKET, selectedMode)
    }

    @Test
    fun `live WebRTC sheet displays WebRTC label hides text input and shows UDP notice`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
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
                )
            }
        }

        composeRule.onNodeWithText("gemini-live-1 · WebRTC · suara Zephyr").assertIsDisplayed()
        composeRule.onNodeWithTag("live_duplex_voice_only_note").assertIsDisplayed()
        composeRule.onNodeWithText("Mode WebRTC hanya suara & layar (tanpa ketik teks).").assertIsDisplayed()
        composeRule.onNodeWithTag("live_webrtc_switch_ws_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_text_input").assertDoesNotExist()
        composeRule.onNodeWithTag("live_quick_command_observe").assertDoesNotExist()
    }

    @Test
    fun `live sheet locks transport switching and shows next-session notice`() {
        var selectCalls = 0

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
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
                    onSelectTransportMode = { selectCalls += 1 },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("TRANSPORT LIVE (berlaku untuk sesi berikutnya)").assertIsDisplayed()
        composeRule.onNodeWithTag("live_transport_option_websocket").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(0, selectCalls)
    }

    @Test
    fun `tallest settings panel keeps bottom dock pinned and clickable`() {
        var screenShareClicked = false
        var startClicked = false

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        deviceControlEnabled = true,
                        isAccessibilityActive = false,
                        isAccessibilitySettingOnButUnbound = true,
                    ),
                    hasApiKey = false,
                    hasOverlayPermission = false,
                    onMinimize = {},
                    onStartLive = { startClicked = true },
                    onStopLive = {},
                    onRequestScreenShare = { screenShareClicked = true },
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { false },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onSelectTransportMode = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_transport_option_webrtc").assertIsDisplayed()
        composeRule.onNodeWithTag("live_transport_option_websocket").assertIsDisplayed()
        composeRule.onNodeWithTag("live_screen_share_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_start_stop_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(screenShareClicked)
        assertTrue(startClicked)
    }

    @Test
    fun `error sheet renders detailed WebRTC SDP failure while keeping settings switch and retry clickable`() {
        var retried = false
        var selectedMode: LiveTransportMode? = null
        val detailedErr = "Gagal menerapkan SDP answer dari server (Failed to parse SessionDescription)."

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.ERROR,
                        activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Kore",
                        errorMessage = detailedErr,
                        statusMessage = detailedErr,
                        transcripts = listOf(
                            LiveTranscriptEntry("err1", "system", "Error: $detailedErr"),
                        ),
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = { retried = true },
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { false },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onSelectTransportMode = { selectedMode = it },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithText("ERROR").assertIsDisplayed()
        composeRule.onNodeWithText(detailedErr).assertIsDisplayed()
        composeRule.onNodeWithText("Error: $detailedErr").assertIsDisplayed()

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_transport_option_websocket").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("live_start_stop_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(LiveTransportMode.WEBSOCKET, selectedMode)
        assertTrue(retried)
    }

    @Test
    fun `pending approval card and privacy banner render and dispatch approve and deny callbacks`() {
        var approved = false
        var denied = false

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        isMicActive = false,
                        isMicMuted = true,
                        isPrivacyPaused = true,
                        audioChunksReceived = 5,
                        pendingActionApproval = com.adamstudio.workspace.data.model.LivePendingActionApproval(
                            callId = "call_1",
                            toolName = "clipboard_action",
                            summary = "Baca clipboard",
                            reason = "AI ingin membaca isi clipboard perangkat kamu.",
                        ),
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
                    onApprovePendingAction = { approved = true },
                    onDenyPendingAction = { denied = true },
                )
            }
        }

        composeRule.onNodeWithTag("live_privacy_paused_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("live_pending_approval_card").assertIsDisplayed()
        composeRule.onNodeWithText("mic off · suara 5").assertIsDisplayed()
        composeRule.onNodeWithTag("live_approve_action_button").performClick()
        composeRule.onNodeWithTag("live_deny_action_button").performClick()
        composeRule.waitForIdle()

        assertTrue(approved)
        assertTrue(denied)
    }

    @Test
    fun `stream tuning controls dispatch fps, quality, resolution, and system instruction updates`() {
        var selectedFps = 0
        var selectedQuality = 0
        var selectedEdge = 0
        var updatedInstruction = ""

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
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
                    onSelectFps = { selectedFps = it },
                    onSelectJpegQuality = { selectedQuality = it },
                    onSelectMaxEdgePx = { selectedEdge = it },
                    onUpdateSystemInstruction = { updatedInstruction = it },
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_fps_option_3"))
        composeRule.onNodeWithTag("live_fps_option_3").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_quality_option_80"))
        composeRule.onNodeWithTag("live_quality_option_80").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_resolution_option_1024"))
        composeRule.onNodeWithTag("live_resolution_option_1024").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_system_instruction_input"))
        composeRule.onNodeWithTag("live_system_instruction_input").performTextInput("Ringkas saja")
        composeRule.waitForIdle()

        assertEquals(3, selectedFps)
        assertEquals(80, selectedQuality)
        assertEquals(1024, selectedEdge)
        assertEquals("Ringkas saja", updatedInstruction)
    }

    @Test
    fun `reconnecting state renders RETRY badge and status message`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.RECONNECTING,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        statusMessage = "Menyambung ulang WebRTC…",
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
                )
            }
        }

        composeRule.onNodeWithText("RETRY").assertIsDisplayed()
        composeRule.onNodeWithText("Menyambung ulang WebRTC…").assertIsDisplayed()
    }

    @Test
    fun `config panel shows Interactions API note for WebRTC default model and locks stream tuning controls while LIVE`() {
        var fpsCalls = 0
        var qualityCalls = 0
        var edgeCalls = 0

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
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
                    onSelectFps = { fpsCalls += 1 },
                    onSelectJpegQuality = { qualityCalls += 1 },
                    onSelectMaxEdgePx = { edgeCalls += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("WebRTC (UDP) memberi latensi paling responsif dan tetap terkunci sesuai pilihanmu (tanpa pindah otomatis). Gunakan WebSocket (TCP) jika firewall memblokir UDP atau butuh input teks terpisah.")
            .assertIsDisplayed()

        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_fps_option_3"))
        composeRule.onNodeWithTag("live_fps_option_3").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(
            androidx.compose.ui.test.hasText("FPS & Resolusi mengatur ketajaman dan beban bandwidth berbagi layar (untuk sinyal lemah, pilih 1 FPS · 512px agar suara tetap mulus). Kualitas JPEG berlaku pada WebSocket."),
        )
        composeRule.onNodeWithText("FPS & Resolusi mengatur ketajaman dan beban bandwidth berbagi layar (untuk sinyal lemah, pilih 1 FPS · 512px agar suara tetap mulus). Kualitas JPEG berlaku pada WebSocket.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_quality_option_80"))
        composeRule.onNodeWithTag("live_quality_option_80").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_resolution_option_1024"))
        composeRule.onNodeWithTag("live_resolution_option_1024").performClick()
        composeRule.waitForIdle()

        assertEquals(0, fpsCalls)
        assertEquals(0, qualityCalls)
        assertEquals(0, edgeCalls)
    }

    @Test
    fun `webrtc audio stability controls dispatch callbacks when idle and lock when live`() {
        var selectedMode: LiveWebRtcAudioMode? = null
        var toggledAntiClip: Boolean? = null

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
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
                    onSelectWebRtcAudioMode = { selectedMode = it },
                    onToggleWebRtcAntiClip = { toggledAntiClip = it },
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_webrtc_anticlip_switch"))
        composeRule.onNodeWithText("Kunci Opus nonstop (tanpa DTX), aktifkan FEC pemulih paket hilang, QoS audio prioritas tinggi, & tahan burst video agar awal kata WebRTC mulus.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("live_webrtc_anticlip_switch").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_webrtc_audio_mode_media"))
        composeRule.onNodeWithTag("live_webrtc_audio_mode_media").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(
            androidx.compose.ui.test.hasText("Komunikasi cocok untuk speaker HP tanpa headset karena memakai Echo Canceller penuh. Jika awal kata terasa kepotong gate HP, coba Media Anti-Gate."),
        )
        composeRule.onNodeWithText("Komunikasi cocok untuk speaker HP tanpa headset karena memakai Echo Canceller penuh. Jika awal kata terasa kepotong gate HP, coba Media Anti-Gate.")
            .assertIsDisplayed()
        composeRule.waitForIdle()

        assertEquals(false, toggledAntiClip)
        assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, selectedMode)
    }

    @Test
    fun `webrtc audio stability controls stay locked while live`() {
        var modeCalls = 0
        var antiClipCalls = 0

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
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
                    onSelectWebRtcAudioMode = { modeCalls += 1 },
                    onToggleWebRtcAntiClip = { antiClipCalls += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_webrtc_anticlip_switch"))
        composeRule.onNodeWithTag("live_webrtc_anticlip_switch").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_webrtc_audio_mode_media"))
        composeRule.onNodeWithTag("live_webrtc_audio_mode_media").performClick()
        composeRule.waitForIdle()

        assertEquals(0, antiClipCalls)
        assertEquals(0, modeCalls)
    }

    @Test
    fun `degraded webrtc banner renders with switch button and transcripts activate compact header`() {
        var switchedToWs = false

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        webRtcQuality = LiveNetworkQuality.POOR,
                        webRtcPacketsLost = 14,
                        webRtcJitterMs = 92,
                        transcripts = listOf(
                            LiveTranscriptEntry("u1", "user", "Hai"),
                            LiveTranscriptEntry("a1", "assistant", "Halo, ada yang bisa dibantu?"),
                        ),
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

        composeRule.onNodeWithTag("live_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("live_webrtc_quality_banner").assertIsDisplayed()
        composeRule.onNodeWithText("loss 14 · jitter 92ms").assertIsDisplayed()
        composeRule.onNodeWithTag("live_switch_to_websocket_banner_button").performClick()
        composeRule.waitForIdle()

        assertTrue(switchedToWs)
    }
}
