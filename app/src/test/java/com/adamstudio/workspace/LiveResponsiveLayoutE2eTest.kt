package com.adamstudio.workspace

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveVoiceEffect
import com.adamstudio.workspace.data.model.ThemeSkin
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
@Config(sdk = [36])
class LiveResponsiveLayoutE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun SemanticsNodeInteraction.assertTouchHeightAtLeast(minHeight: Dp): SemanticsNodeInteraction {
        val actualHeightDp = with(composeRule.density) { fetchSemanticsNode().touchBoundsInRoot.height.toDp() }
        assertTrue(
            "Expected touch target height >= $minHeight, actual was $actualHeightDp",
            actualHeightDp >= minHeight - 0.5.dp,
        )
        return this
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xxhdpi")
    fun narrowPhone_headerTwoRows_qualityBannerStacks_voiceNoticeStacks_andDiagnosticsVisible() {
        var switchWsClicks = 0
        var selectedMode: LiveInteractionMode? = null
        var cleared = false

        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.AURORA) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        statusMessage = "Mendengarkan suara & layar penuh secara langsung",
                        activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        voiceEffect = LiveVoiceEffect.JARVIS_TACTICAL,
                        isScreenSharing = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        webRtcQuality = LiveNetworkQuality.POOR,
                        webRtcPacketsLost = 12,
                        webRtcJitterMs = 88,
                        protocolDiagnostics = "in:0 out:2 fc:1",
                        transcripts = listOf(
                            LiveTranscriptEntry(
                                id = "t1",
                                role = "assistant",
                                text = "Siap membantu langsung dari layar sempit.",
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
                    onClearTranscripts = { cleared = true },
                    onOpenSettings = {},
                    onSelectInteractionMode = { selectedMode = it },
                    onSwitchToWebSocket = { switchWsClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        // 2-row narrow header keeps every control visible with >= 48.dp touch target.
        val minimizeBounds = composeRule.onNodeWithTag("live_minimize_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val configBounds = composeRule.onNodeWithTag("live_config_toggle_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val overlayBounds = composeRule.onNodeWithTag("live_overlay_home_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val clearNode = composeRule.onNodeWithTag("live_clear_transcripts_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)
        composeRule.onNodeWithTag("live_open_tracker_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)

        // Overlay/clear sit on the second header row below minimize/config on w320dp.
        assertTrue(
            "Expected overlay button on second header row (${overlayBounds.top} >= ${minimizeBounds.bottom})",
            overlayBounds.top >= minimizeBounds.top + 36.dp,
        )
        assertTrue(
            "Expected config button to stay on top row next to minimize",
            kotlin.math.abs((configBounds.top - minimizeBounds.top).value) < 12f,
        )
        clearNode.performClick()
        assertTrue(cleared)

        // Mode switcher & voice effect strip remain >= 48.dp and interactive on narrow phones.
        composeRule.onNodeWithTag("live_mode_toggle_kendali")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(LiveInteractionMode.KENDALI, selectedMode)

        composeRule.onNodeWithTag("live_voice_effect_chip_natural")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_voice_effect_chip_jarvis_tactical")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Protocol diagnostics pill is placed first so it stays visible immediately.
        composeRule.onNodeWithTag("live_protocol_diagnostics_pill").assertIsDisplayed()

        // Quality banner stacks switch button below the loss/jitter summary on < 330.dp.
        val bannerTextBounds = composeRule.onNodeWithText("loss 12 · jitter 88ms", substring = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val bannerButton = composeRule.onNodeWithTag("live_switch_to_websocket_banner_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val bannerButtonBounds = bannerButton.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected banner switch button stacked below text on narrow phone (${bannerButtonBounds.top} >= ${bannerTextBounds.bottom})",
            bannerButtonBounds.top >= bannerTextBounds.bottom - 2.dp,
        )
        bannerButton.performClick()

        // Voice-only WebRTC notice also stacks switch pill below text on < 360.dp.
        val noteBounds = composeRule.onNodeWithTag("live_duplex_voice_only_note")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val noticeButton = composeRule.onNodeWithTag("live_webrtc_switch_ws_button")
            .assertIsDisplayed()
            .assertTouchHeightAtLeast(48.dp)
        val noticeButtonBounds = noticeButton.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected voice-only switch pill stacked below note on narrow phone (${noticeButtonBounds.top} >= ${noteBounds.bottom})",
            noticeButtonBounds.top >= noteBounds.bottom - 2.dp,
        )
        noticeButton.performClick()
        assertEquals(2, switchWsClicks)
    }

    @Test
    @Config(qualifiers = "w800dp-h480dp-xhdpi")
    fun landscapeFoldable_rendersTwoPaneHeroDeckSideBySide() {
        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        statusMessage = "Siap digunakan di mode lanskap",
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        protocolDiagnostics = "in:0 out:0",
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
        composeRule.waitForIdle()

        val waveformBounds = composeRule.onNodeWithTag("live_spectrum_waveform")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag("live_protocol_diagnostics_pill").assertIsDisplayed()

        val readinessBounds = composeRule.onNodeWithTag("live_readiness_strip")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag("live_quick_command_observe")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("live_quick_command_youtube")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        assertTrue(
            "Expected readiness strip in right pane beside waveform (${readinessBounds.left} > ${waveformBounds.left})",
            readinessBounds.left > waveformBounds.left,
        )
    }

    @Test
    @Config(qualifiers = "w960dp-h1000dp-xhdpi")
    fun tablet_capsTranscriptBubbleWidth_andCentersSettingsPanel() {
        val longReply = "Ini adalah respons panjang di layar tablet untuk memastikan gelembung " +
            "transkrip tetap nyaman dibaca dan tidak melebar penuh ke seluruh layar sembilan ratus enam puluh dp."

        composeRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        statusMessage = "Aktif di tablet",
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        protocolDiagnostics = "in:2 out:2",
                        transcripts = listOf(
                            LiveTranscriptEntry(
                                id = "m1",
                                role = "assistant",
                                text = longReply,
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
        composeRule.waitForIdle()

        // Single-row top header on tablet keeps overlay & minimize vertically aligned.
        val minimizeBounds = composeRule.onNodeWithTag("live_minimize_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val overlayBounds = composeRule.onNodeWithTag("live_overlay_home_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-row header on w960dp",
            kotlin.math.abs((overlayBounds.top - minimizeBounds.top).value) < 12f,
        )

        composeRule.onNodeWithTag("live_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("live_protocol_diagnostics_pill").assertIsDisplayed()

        val bubbleBounds = composeRule.onNodeWithText(longReply)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val bubbleWidth = bubbleBounds.right - bubbleBounds.left
        assertTrue(
            "Expected tablet bubble width capped comfortably (was $bubbleWidth)",
            bubbleWidth <= 620.dp,
        )

        // Open settings drawer and confirm centered list + accessible filter chips.
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("live_settings_list").assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_filter_all")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
    }
}
