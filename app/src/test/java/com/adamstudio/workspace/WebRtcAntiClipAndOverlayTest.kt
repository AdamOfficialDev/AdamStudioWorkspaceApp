package com.adamstudio.workspace

import android.media.AudioAttributes
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePendingActionApproval
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebRtcAntiClipAndOverlayTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `tuneAudioSdp disables DTX enables FEC adds playout delay and leaves video untouched`() {
        val rawSdp = listOf(
            "v=0",
            "o=- 1 1 IN IP4 127.0.0.1",
            "s=-",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 0",
            "a=extmap:1 urn:ietf:params:rtp-hdrext:ssrc-audio-level",
            "a=rtpmap:111 opus/48000/2",
            "a=fmtp:111 minptime=20;stereo=0;usedtx=1",
            "m=video 9 UDP/TLS/RTP/SAVPF 96",
            "a=rtpmap:96 VP8/90000",
        ).joinToString("\n")

        val tuned = GeminiLiveWebRtcProtocol.tuneAudioSdp(rawSdp, antiClipEnabled = true)

        assertTrue("SDP must use CRLF line endings", tuned.contains("\r\n") && tuned.endsWith("\r\n"))
        assertTrue(tuned.contains("a=fmtp:111 minptime=10;stereo=0;usedtx=0;useinbandfec=1\r\n"))
        assertTrue(tuned.contains("a=extmap:2 ${GeminiLiveWebRtcProtocol.PLAYOUT_DELAY_URI}\r\n"))
        assertTrue(tuned.contains("a=playout-delay:min=180,max=600\r\n"))
        assertFalse(
            "Video section must not receive audio playout-delay",
            tuned.substringAfter("m=video").contains("playout-delay"),
        )

        // Idempotency
        val retuned = GeminiLiveWebRtcProtocol.tuneAudioSdp(tuned, antiClipEnabled = true)
        assertEquals(tuned, retuned)
    }

    @Test
    fun `tuneAudioSdp respects antiClipEnabled false and missing audio section`() {
        val rawSdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        assertEquals(rawSdp, GeminiLiveWebRtcProtocol.tuneAudioSdp(rawSdp, antiClipEnabled = false))

        val videoOnly = "v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\na=rtpmap:96 VP8/90000\r\n"
        assertEquals(videoOnly, GeminiLiveWebRtcProtocol.tuneAudioSdp(videoOnly, antiClipEnabled = true))
    }

    @Test
    fun `classifyNetworkQuality distinguishes unknown good degraded and poor`() {
        assertEquals(
            LiveNetworkQuality.UNKNOWN,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 0, 0),
        )
        assertEquals(
            LiveNetworkQuality.GOOD,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 100, 18),
        )
        assertEquals(
            LiveNetworkQuality.DEGRADED,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(3, 97, 25),
        )
        assertEquals(
            LiveNetworkQuality.DEGRADED,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 100, 48),
        )
        assertEquals(
            LiveNetworkQuality.POOR,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(10, 90, 20),
        )
        assertEquals(
            LiveNetworkQuality.POOR,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 100, 95),
        )
    }

    @Test
    fun `shouldThrottleVideoForSpeechOnset honors window bounds`() {
        assertFalse(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(0L, 1000L))
        assertTrue(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(1000L, 1200L, windowMs = 450L))
        assertFalse(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(1000L, 1450L, windowMs = 450L))
        assertFalse(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(2000L, 1500L, windowMs = 450L))
    }

    @Test
    fun `resolveAudioUsage switches to USAGE_MEDIA when MEDIA_ANTI_GATE is active`() {
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            GeminiLiveWebRtcClient.resolveAudioUsage(
                communicationRouteOk = true,
                voiceCallStreamVolume = 5,
                audioMode = LiveWebRtcAudioMode.MEDIA_ANTI_GATE,
            ),
        )
        assertEquals(
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            GeminiLiveWebRtcClient.resolveAudioUsage(
                communicationRouteOk = true,
                voiceCallStreamVolume = 5,
                audioMode = LiveWebRtcAudioMode.COMMUNICATION,
            ),
        )
    }

    @Test
    fun `overlay formatter removes parentheticals avoids mid-word clipping and surfaces degraded badge`() {
        assertEquals("Buka Pengaturan", LiveOverlayFormatter.formatCompactActionLabel("Buka Pengaturan (main)"))
        val truncated = LiveOverlayFormatter.truncateAtWordBoundary("Membuka pengaturan sistem perangkat sekarang", 20)
        assertTrue("Expected ellipsis on truncated text: $truncated", truncated.endsWith("…"))
        assertFalse("Must not end with dangling open paren: $truncated", truncated.contains("("))

        val degradedState = LiveSessionUiState(
            connectionState = LiveConnectionState.LIVE,
            activeTransportMode = LiveTransportMode.WEBRTC,
            webRtcQuality = LiveNetworkQuality.POOR,
            isExecutingAction = true,
            lastDeviceAction = "Buka Pengaturan (main)",
            transcripts = listOf(LiveTranscriptEntry("a1", "assistant", "Baik, saya buka Pengaturan sekarang.")),
        )
        val snap = LiveOverlayFormatter.buildSnapshot(degradedState)
        assertEquals("Buka Pengaturan", snap.pillText)
        assertEquals("WebRTC", snap.transportBadge)
        assertEquals("UDP Lemah", snap.qualityBadge)
        assertFalse(LiveOverlayFormatter.shouldAutoDim(snap, isExpanded = false))

        val (snapX, snapY) = LiveOverlayFormatter.computeSafeSnapPosition(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            viewWidthPx = 300,
            viewHeightPx = 120,
            currentX = 700,
            currentY = 10,
            marginPx = 24,
            topInsetPx = 80,
            bottomInsetPx = 60,
        )
        assertEquals(1080 - 300 - 24, snapX)
        assertEquals(104, snapY)
        assertFalse(LiveOverlayFormatter.shouldUpdateWindowLayout(false, false, 10, 10, 20, 20))
        assertTrue(LiveOverlayFormatter.shouldUpdateWindowLayout(false, true, 10, 10, 20, 20))
    }

    @Test
    fun `overlay controller auto expands for pending approval and collapses back on resolution`() {
        val ctx = RuntimeEnvironment.getApplication()
        val controller = object : LiveOverlayController(ctx) {
            override fun canDrawOverlays(): Boolean = true
        }

        val liveBase = LiveSessionUiState(
            connectionState = LiveConnectionState.LIVE,
            activeTransportMode = LiveTransportMode.WEBRTC,
        )
        controller.showOrUpdate(liveBase)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.isExpandedForTest())

        val withApproval = liveBase.copy(
            pendingActionApproval = LivePendingActionApproval(
                callId = "call_99",
                toolName = "clipboard_action",
                summary = "Baca clipboard",
                reason = "AI ingin membaca clipboard.",
            ),
        )
        controller.showOrUpdate(withApproval)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.isExpandedForTest())
        assertTrue(controller.activeSnapshotForTest()?.hasPendingApproval == true)

        controller.showOrUpdate(liveBase)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.isExpandedForTest())

        controller.hide()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.isVisible())
    }

    @Test
    fun `legacy AppSettings JSON without new WebRTC fields deserializes with safe defaults`() {
        val legacyJson = """{"liveModelId":"gemini-live-1","liveVoiceName":"Puck"}"""
        val decoded = json.decodeFromString<AppSettings>(legacyJson)
        assertEquals(LiveWebRtcAudioMode.COMMUNICATION, decoded.liveWebRtcAudioMode)
        assertTrue(decoded.liveWebRtcAntiClipEnabled)
    }
}
