package com.adamstudio.workspace

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.LivePendingActionApproval
import com.adamstudio.workspace.data.model.LiveCapabilitiesStatus
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.ui.components.extractActionLatencyMs
import com.adamstudio.workspace.ui.sheets.ActiveLiveMiniBanner
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class LiveJarvisUiOverhaulE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun extractActionLatencyMs_parsesRealLatencyAndIgnoresUnmeasuredText() {
        assertEquals(28, extractActionLatencyMs("Tap elemen #4 (28 ms)"))
        assertEquals(145, extractActionLatencyMs("Geser ke bawah (145ms)"))
        assertNull(extractActionLatencyMs("Buka aplikasi YouTube"))
        assertNull(extractActionLatencyMs("Selesai tanpa angka"))
    }

    @Test
    fun idleCommandDeck_rendersJarvisHud_allQuickTiles_andMeets48dpTouchTargets() {
        var selectedMode: LiveInteractionMode? = null
        var startedLive = false
        var openedConfig = false

        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.AURORA) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        statusMessage = "Sistem siap menunggu perintah",
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = { startedLive = true },
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = { openedConfig = true },
                    onSelectInteractionMode = { selectedMode = it },
                )
            }
        }

        composeRule.onNodeWithText("Gemini Live").assertIsDisplayed()
        composeRule.onNodeWithText("J.A.R.V.I.S.").assertIsDisplayed()
        composeRule.onNodeWithText("MARK VII · SIAP EKSEKUSI").assertIsDisplayed()
        composeRule.onNodeWithTag("live_readiness_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("live_quick_command_observe").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_quick_command_youtube").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_quick_command_battery").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_quick_command_flash").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("live_mode_toggle_kendali").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(LiveInteractionMode.KENDALI, selectedMode)

        composeRule.onNodeWithTag("live_screen_share_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_mute_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_start_stop_button").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(startedLive)
        assertEquals(false, openedConfig)
    }

    @Test
    fun activeSession_rendersTranscriptRoles_latencyChip_approvalCard_andTextInput() {
        var approved = false
        var denied = false
        val sentTexts = mutableListOf<String>()

        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        statusMessage = "Mendengarkan perintah",
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        isScreenSharing = true,
                        isPrivacyPaused = true,
                        elapsedSeconds = 45,
                        framesSent = 18,
                        deviceActionsExecuted = 2,
                        pendingActionApproval = LivePendingActionApproval(
                            callId = "call-1",
                            toolName = "reply_notification",
                            summary = "Balas WhatsApp Budi",
                            reason = "Aksi mengirim pesan ke kontak luar.",
                        ),
                        transcripts = listOf(
                            LiveTranscriptEntry(id = "1", role = "system", text = "Sesi WebSocket terhubung"),
                            LiveTranscriptEntry(id = "2", role = "user", text = "Buka video pertama"),
                            LiveTranscriptEntry(id = "3", role = "action", text = "Tap video #1 (42 ms)"),
                            LiveTranscriptEntry(id = "4", role = "assistant", text = "Video pertama sudah dibuka, Adam."),
                        ),
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = {
                        sentTexts += it
                        true
                    },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                    onApprovePendingAction = { approved = true },
                    onDenyPendingAction = { denied = true },
                )
            }
        }

        composeRule.onNodeWithTag("live_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("live_privacy_paused_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("live_pending_approval_card").assertIsDisplayed()
        composeRule.onNodeWithText("OTORISASI DIPERLUKAN").assertIsDisplayed()

        composeRule.onNodeWithText("Sesi WebSocket terhubung").assertIsDisplayed()
        composeRule.onNodeWithText("KAMU · CMD").assertIsDisplayed()
        composeRule.onNodeWithText("Buka video pertama").assertIsDisplayed()
        composeRule.onNodeWithText("42 ms").assertIsDisplayed()
        composeRule.onNodeWithText("Tap video #1 (42 ms)").assertIsDisplayed()
        composeRule.onNodeWithText("Video pertama sudah dibuka, Adam.").assertIsDisplayed()

        composeRule.onNodeWithTag("live_approve_action_button").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(approved)
        composeRule.onNodeWithTag("live_deny_action_button").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(denied)

        composeRule.onNodeWithTag("live_text_input").performTextReplacement("Scroll ke bawah")
        composeRule.onNodeWithTag("live_send_text_button").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("Scroll ke bawah"), sentTexts)
    }

    @Test
    fun settingsDrawer_categoryFiltersSwitchVisibleSections_andDefaultAllPreservesScroll() {
        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        interactionMode = LiveInteractionMode.KENDALI,
                        savedMemoriesCount = 2,
                        savedRoutinesCount = 1,
                        capabilitiesStatus = LiveCapabilitiesStatus(
                            cameraGranted = true,
                            contactsGranted = true,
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

        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.onNodeWithText("Pengaturan Live").assertIsDisplayed()
        composeRule.onNodeWithText("SYS CFG").assertIsDisplayed()
        composeRule.onNodeWithText("Terkunci").assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_filter_bar").assertIsDisplayed()

        // Default "Semua" filter preserves full LazyColumn access
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_mode_option_kendali"))
        composeRule.onNodeWithTag("live_mode_option_kendali").assertIsDisplayed()

        // Filter to "Layar" shows screen stream settings only
        composeRule.onNodeWithTag("live_settings_filter_stream").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithText("KUALITAS STREAM LAYAR").assertIsDisplayed()
        composeRule.onNodeWithText("MODEL & TRANSPORT").assertDoesNotExist()

        // Filter to "Privasi & Izin" shows JARVIS intelligence + 7-sense permission panel
        composeRule.onNodeWithTag("live_settings_filter_privacy").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithText("SUB-AGENT & KECERDASAN J.A.R.V.I.S.").assertIsDisplayed()
        composeRule.onNodeWithText("2 memori · 1 rutin").assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_perm_location_button"))
        composeRule.onNodeWithText("2/7 aktif").assertIsDisplayed()

        // Reset back to "Semua" restores full settings list
        composeRule.onNodeWithTag("live_settings_filter_all").performScrollTo().performClick()
        composeRule.onNodeWithText("MODEL & TRANSPORT").assertIsDisplayed()
    }

    @Test
    fun paperLightTheme_andActiveLiveMiniBanner_renderCleanlyWithCallbacks() {
        var opened = false
        var stopped = false

        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.PAPER) {
                ActiveLiveMiniBanner(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        elapsedSeconds = 12,
                        isScreenSharing = true,
                    ),
                    onOpenSheet = { opened = true },
                    onStop = { stopped = true },
                )
            }
        }

        composeRule.onNodeWithTag("active_live_mini_banner").assertIsDisplayed()
        composeRule.onNodeWithText("RTC").assertIsDisplayed()
        composeRule.onNodeWithTag("active_live_mini_banner").performClick()
        assertTrue(opened)
        composeRule.onNodeWithTag("active_live_mini_stop_button").performClick()
        assertTrue(stopped)
    }
}
