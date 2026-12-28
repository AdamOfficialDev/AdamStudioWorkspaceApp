package com.adamstudio.workspace

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePendingActionApproval
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
import com.adamstudio.workspace.ui.components.LiveCompactPresenceOrb
import com.adamstudio.workspace.ui.components.LiveWebRtcQualityBanner
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.sheets.bandwidthProfileLabel
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveOverlayAndUiOverhaulE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `LiveOverlayFormatter covers all truncation state badge priority dim snap and layout diff paths`() {
        assertEquals("", LiveOverlayFormatter.truncateAtWordBoundary("   ", 10))
        assertEquals("", LiveOverlayFormatter.truncateAtWordBoundary("Halo", 0))
        assertEquals("Halo", LiveOverlayFormatter.truncateAtWordBoundary("Halo", 4))
        assertEquals("Buka Pengaturan", LiveOverlayFormatter.formatCompactActionLabel("Buka Pengaturan (main)"))
        assertEquals("Mengetuk tombol", LiveOverlayFormatter.formatCompactActionLabel("Mengetuk tombol (index 4)"))
        val noParen = LiveOverlayFormatter.truncateAtWordBoundary("Membuka layar utama (menu pengaturan)", 24)
        assertFalse("Should not leave dangling '(' in $noParen", noParen.endsWith("(…") || noParen.contains("("))

        // Caption priority: approval > privacy > latestEntry > screenSharing > live > statusMessage
        val approvalSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isPrivacyPaused = true,
                transcripts = listOf(LiveTranscriptEntry("a1", "assistant", "Halo")),
                pendingActionApproval = LivePendingActionApproval("id1", "tap_node", "Hapus", "Hapus item?"),
            ),
        )
        assertEquals("Konfirmasi", approvalSnap.pillText)
        assertEquals("Menunggu konfirmasi pengguna", approvalSnap.expandedTitle)
        assertEquals("approval", approvalSnap.captionRole)
        assertEquals("amber", approvalSnap.accentKey)
        assertFalse(LiveOverlayFormatter.shouldAutoDim(approvalSnap, isExpanded = false))

        // Stale POOR quality must never show badge in WebSocket mode
        val wsSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBSOCKET,
                webRtcQuality = LiveNetworkQuality.POOR,
                isScreenSharing = true,
            ),
        )
        assertEquals("WS", wsSnap.transportBadge)
        assertEquals("", wsSnap.qualityBadge)
        assertTrue(LiveOverlayFormatter.shouldAutoDim(wsSnap, isExpanded = false))
        assertFalse(LiveOverlayFormatter.shouldAutoDim(wsSnap, isExpanded = true))

        // Speaking & error states disable auto-dim
        val speakingSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(connectionState = LiveConnectionState.LIVE, isModelSpeaking = true),
        )
        assertEquals("speaking", speakingSnap.accentKey)
        assertFalse(LiveOverlayFormatter.shouldAutoDim(speakingSnap, isExpanded = false))

        val degradedSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBRTC,
                webRtcQuality = LiveNetworkQuality.DEGRADED,
            ),
        )
        assertEquals("Jitter", degradedSnap.qualityBadge)

        val errSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(connectionState = LiveConnectionState.ERROR, statusMessage = "Gagal koneksi"),
        )
        assertEquals("Koneksi Error", errSnap.pillText)
        assertFalse(LiveOverlayFormatter.shouldAutoDim(errSnap, isExpanded = false))

        // Snap left & bottom inset clamp
        val (leftX, bottomY) = LiveOverlayFormatter.computeSafeSnapPosition(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            viewWidthPx = 300,
            viewHeightPx = 120,
            currentX = 50,
            currentY = 2390,
            marginPx = 20,
            topInsetPx = 80,
            bottomInsetPx = 60,
        )
        assertEquals(20, leftX)
        assertEquals(2400 - 120 - 60 - 20, bottomY)

        assertTrue(LiveOverlayFormatter.shouldUpdateWindowLayout(false, true, 0, 0, 0, 0))
        assertTrue(LiveOverlayFormatter.shouldUpdateWindowLayout(false, false, 0, 1, 0, 0))
        assertTrue(LiveOverlayFormatter.shouldUpdateWindowLayout(false, false, 0, 0, 0, 1))
        assertFalse(LiveOverlayFormatter.shouldUpdateWindowLayout(true, true, 5, 5, 9, 9))
    }

    @Test
    fun `LiveOverlayController dispatches approve deny mute stopScreen and endSession and detaches on permission loss`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var allowed = true
        val controller = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = allowed
        }
        var muteClicks = 0
        var stopScreenClicks = 0
        var approveClicks = 0
        var denyClicks = 0
        var stopSessionClicks = 0
        controller.onToggleMute = { muteClicks += 1 }
        controller.onStopScreenShare = { stopScreenClicks += 1 }
        controller.onApproveAction = { approveClicks += 1 }
        controller.onDenyAction = { denyClicks += 1 }
        controller.onStopSession = { stopSessionClicks += 1 }

        fun attachedViews(): List<View> {
            val wmg = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val mViewsField = wmg.javaClass.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            return (mViewsField.get(wmg) as? List<View>).orEmpty()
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

        fun findByContentDesc(root: View, desc: String): View? {
            if (root.contentDescription?.toString() == desc) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    findByContentDesc(root.getChildAt(i), desc)?.let { return it }
                }
            }
            return null
        }

        val looper = Shadows.shadowOf(Looper.getMainLooper())
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBRTC,
                webRtcQuality = LiveNetworkQuality.DEGRADED,
                isScreenSharing = true,
                pendingActionApproval = LivePendingActionApproval("k1", "clipboard_action", "Baca", "Baca isi?"),
            ),
        )
        looper.idle()
        assertTrue(controller.isVisible())
        assertTrue(controller.isExpandedForTest())

        val views = attachedViews()
        assertTrue(views.any { findTextView(it, "Jitter") != null })
        views.firstNotNullOf { findTextView(it, "Tolak") }.performClick()
        views.firstNotNullOf { findTextView(it, "Izinkan") }.performClick()
        views.firstNotNullOf { findByContentDesc(it, "Bisukan atau nyalakan mikrofon") }.performClick()
        views.firstNotNullOf { findByContentDesc(it, "Jeda atau info berbagi layar") }.performClick()
        assertEquals(1, denyClicks)
        assertEquals(1, approveClicks)
        assertEquals(1, muteClicks)
        assertEquals(1, stopScreenClicks)

        // Blank approvalSummary must not produce a leading ": "
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                pendingActionApproval = LivePendingActionApproval("k2", "clipboard_action", "   ", "Alasan saja"),
            ),
        )
        looper.idle()
        assertTrue(attachedViews().any { findTextView(it, "Alasan saja") != null })

        // Switching to WS hides degraded quality badge
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBSOCKET,
                webRtcQuality = LiveNetworkQuality.POOR,
            ),
        )
        looper.idle()
        val qualityView = attachedViews().firstNotNullOfOrNull { findTextView(it, "UDP Lemah") }
        assertTrue(qualityView == null || qualityView.visibility != View.VISIBLE)

        // Ending session via Akhiri triggers callback and detaches
        attachedViews().firstNotNullOf { findByContentDesc(it, "Akhiri sesi Gemini Live") }.performClick()
        looper.idle()
        assertEquals(1, stopSessionClicks)
        assertFalse(controller.isVisible())

        // Revoked overlay permission detaches safely
        controller.showOrUpdate(LiveSessionUiState(connectionState = LiveConnectionState.LIVE))
        looper.idle()
        assertTrue(controller.isVisible())
        allowed = false
        controller.showOrUpdate(LiveSessionUiState(connectionState = LiveConnectionState.LIVE, isMicMuted = true))
        looper.idle()
        assertFalse(controller.isVisible())
    }

    @Test
    fun `LiveSessionSettingsPanel displays bandwidth profile lock badge Media warning reset button and close callback`() {
        assertEquals("Hemat", bandwidthProfileLabel(1, 45, 512))
        assertEquals("Seimbang", bandwidthProfileLabel(2, 60, 768))
        assertEquals("Tajam", bandwidthProfileLabel(3, 80, 1024))

        var closed = false
        var updatedInstruction = "initial text"

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 3,
                        streamJpegQuality = 80,
                        streamMaxEdgePx = 1024,
                        customSystemInstruction = updatedInstruction,
                        webRtcAudioMode = LiveWebRtcAudioMode.MEDIA_ANTI_GATE,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = { closed = true },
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
                    onUpdateSystemInstruction = { updatedInstruction = it },
                )
            }
        }

        composeRule.onNodeWithText("Pengaturan Live").assertIsDisplayed()
        composeRule.onNodeWithText("Terkunci").assertIsNotDisplayed()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(
            androidx.compose.ui.test.hasText("Media Anti-Gate memakai jalur USAGE_MEDIA agar speaker tidak 'tidur' saat jeda — paling jernih dengan headset/TWS agar gema tidak masuk ke mic."),
        )
        composeRule.onNodeWithText("Media Anti-Gate memakai jalur USAGE_MEDIA agar speaker tidak 'tidur' saat jeda — paling jernih dengan headset/TWS agar gema tidak masuk ke mic.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_system_instruction_reset_button"))
        composeRule.onNodeWithText("Tajam").assertIsDisplayed()
        composeRule.onNodeWithText("12/1500").assertIsDisplayed()
        composeRule.onNodeWithTag("live_system_instruction_reset_button").performClick()
        composeRule.onNodeWithTag("live_settings_close_button").performClick()
        composeRule.waitForIdle()

        assertEquals("", updatedInstruction)
        assertTrue(closed)
    }

    @Test
    fun `LiveWebRtcQualityBanner and LiveCompactPresenceOrb handle degraded poor and zero-stat fallbacks`() {
        var switched = false
        composeRule.setContent {
            AdamStudioTheme {
                LiveCompactPresenceOrb(
                    accent = LocalStudioColors.current.emerald,
                    isActive = true,
                    isSpeaking = true,
                    isExecutingAction = false,
                    isMuted = false,
                    isScreenSharing = true,
                )
                LiveWebRtcQualityBanner(
                    quality = LiveNetworkQuality.DEGRADED,
                    packetsLost = 0,
                    jitterMs = 0,
                    onSwitchToWebSocket = { switched = true },
                )
            }
        }

        composeRule.onNodeWithText("Jitter WebRTC meningkat").assertIsDisplayed()
        composeRule.onNodeWithText("Kualitas UDP menurun").assertIsDisplayed()
        composeRule.onNodeWithTag("live_switch_to_websocket_banner_button").performClick()
        composeRule.waitForIdle()
        assertTrue(switched)
    }

    @Test
    fun `LiveSessionSheet hides degraded banner on WebSocket or GOOD quality and closes settings panel cleanly`() {
        var minimizeCalls = 0
        var backDispatcher: OnBackPressedDispatcher? = null
        composeRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        webRtcQuality = LiveNetworkQuality.POOR,
                    ),
                    hasApiKey = true,
                    onMinimize = { minimizeCalls += 1 },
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

        assertEquals(0, composeRule.onAllNodesWithTag("live_webrtc_quality_banner").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        // First Back closes the settings drawer without minimizing the Live sheet
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertEquals(0, minimizeCalls)
        composeRule.onNodeWithTag("live_readiness_strip").assertIsDisplayed()

        // Re-open and verify explicit close button still returns cleanly
        composeRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_settings_close_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_readiness_strip").assertIsDisplayed()

        // Back from main Live view calls onMinimize
        composeRule.runOnIdle { backDispatcher?.onBackPressed() }
        composeRule.waitForIdle()
        assertEquals(1, minimizeCalls)
    }
}
