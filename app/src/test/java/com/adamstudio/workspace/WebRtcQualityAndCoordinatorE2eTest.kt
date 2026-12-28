package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.media.AudioAttributes
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.di.AppContainer
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebRtcQualityAndCoordinatorE2eTest {

    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
    }

    @Test
    fun `models serialize and default cleanly across legacy and updated AppSettings`() {
        val custom = AppSettings(
            liveWebRtcAudioMode = LiveWebRtcAudioMode.MEDIA_ANTI_GATE,
            liveWebRtcAntiClipEnabled = false,
        )
        val encoded = json.encodeToString(custom)
        val decoded = json.decodeFromString<AppSettings>(encoded)
        assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, decoded.liveWebRtcAudioMode)
        assertFalse(decoded.liveWebRtcAntiClipEnabled)

        val legacy = json.decodeFromString<AppSettings>("""{"liveModelId":"gemini-live-1"}""")
        assertEquals(LiveWebRtcAudioMode.COMMUNICATION, legacy.liveWebRtcAudioMode)
        assertTrue(legacy.liveWebRtcAntiClipEnabled)

        val cfg = LiveSessionConfig()
        assertEquals(LiveWebRtcAudioMode.COMMUNICATION, cfg.webRtcAudioMode)
        assertTrue(cfg.webRtcAntiClipEnabled)

        val ui = LiveSessionUiState()
        assertEquals(LiveNetworkQuality.UNKNOWN, ui.webRtcQuality)
        assertEquals(0, ui.webRtcPacketsLost)
        assertEquals(0, ui.webRtcJitterMs)
        assertEquals(0, ui.webRtcJitterBufferMs)
        assertEquals(0L, ui.webRtcConcealedSamples)
        assertEquals(0L, ui.webRtcAcceleratedSamples)

        val noOpCallbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) {}
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) {}
        }
        // Default onWebRtcQuality must be safe no-op.
        noOpCallbacks.onWebRtcQuality(LiveWebRtcQualityStats(packetsLost = 3, quality = LiveNetworkQuality.DEGRADED))
    }

    @Test
    fun `tuneAudioSdp handles missing fmtp multiple opus PTs existing playout delay full extmap ids and clamping`() {
        val noFmtpSdp = listOf(
            "v=0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 112",
            "a=rtpmap:111 opus/48000/2",
            "a=rtpmap:112 OPUS/48000/1",
            "m=video 9 UDP/TLS/RTP/SAVPF 96",
            "a=rtpmap:96 VP8/90000",
        ).joinToString("\n")

        val tuned = GeminiLiveWebRtcProtocol.tuneAudioSdp(
            rawSdp = noFmtpSdp,
            antiClipEnabled = true,
            minPlayoutDelayMs = -10,
            maxPlayoutDelayMs = 50,
        )
        assertTrue(tuned.contains("a=fmtp:111 minptime=10;usedtx=0;useinbandfec=1\r\n"))
        assertTrue(tuned.contains("a=fmtp:112 minptime=10;usedtx=0;useinbandfec=1\r\n"))
        assertTrue(tuned.contains("a=extmap:1 ${GeminiLiveWebRtcProtocol.PLAYOUT_DELAY_URI}\r\n"))
        assertTrue(tuned.contains("a=playout-delay:min=0,max=50\r\n"))

        // Existing extmap + attr reused without duplicates.
        val existingExt = listOf(
            "v=0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
            "a=extmap:5 ${GeminiLiveWebRtcProtocol.PLAYOUT_DELAY_URI}",
            "a=rtpmap:111 opus/48000/2",
            "a=playout-delay:min=10,max=40",
        ).joinToString("\r\n")
        val updated = GeminiLiveWebRtcProtocol.tuneAudioSdp(existingExt, antiClipEnabled = true)
        assertEquals(1, updated.split(GeminiLiveWebRtcProtocol.PLAYOUT_DELAY_URI).size - 1)
        assertEquals(1, updated.split("a=playout-delay:").size - 1)
        assertTrue(updated.contains("a=playout-delay:min=180,max=600\r\n"))

        // All extmap IDs 1..14 occupied -> skips adding extmap cleanly without invalid ID 15.
        val fullExtIds = buildList {
            add("v=0")
            add("m=audio 9 UDP/TLS/RTP/SAVPF 111")
            for (id in 1..14) add("a=extmap:$id urn:example:ext-$id")
            add("a=rtpmap:111 opus/48000/2")
        }.joinToString("\n")
        val tunedFull = GeminiLiveWebRtcProtocol.tuneAudioSdp(fullExtIds, antiClipEnabled = true)
        assertFalse(tunedFull.contains("a=extmap:15"))
        assertTrue(tunedFull.contains("a=playout-delay:min=180,max=600\r\n"))
    }

    @Test
    fun `protocol delta quality thresholds and speech onset throttle handle edge cases`() {
        assertEquals(0L, GeminiLiveWebRtcProtocol.computeLongDelta(-5L, 10L))
        assertEquals(0L, GeminiLiveWebRtcProtocol.computeLongDelta(10L, 4L))
        assertEquals(7L, GeminiLiveWebRtcProtocol.computeLongDelta(3L, 10L))

        // Concealed and accelerated sample thresholds.
        assertEquals(
            LiveNetworkQuality.DEGRADED,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 50, 10, concealedSamplesDelta = 3_200L),
        )
        assertEquals(
            LiveNetworkQuality.POOR,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 50, 10, concealedSamplesDelta = 9_600L),
        )
        assertEquals(
            LiveNetworkQuality.DEGRADED,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 50, 10, acceleratedSamplesDelta = 4_800L),
        )
        assertEquals(
            LiveNetworkQuality.POOR,
            GeminiLiveWebRtcProtocol.classifyNetworkQuality(0, 50, 10, acceleratedSamplesDelta = 9_600L),
        )
        // Loss ratio exact boundary checks: 2% DEGRADED, 8% POOR.
        assertEquals(LiveNetworkQuality.DEGRADED, GeminiLiveWebRtcProtocol.classifyNetworkQuality(2, 98, 0))
        assertEquals(LiveNetworkQuality.POOR, GeminiLiveWebRtcProtocol.classifyNetworkQuality(8, 92, 0))
        assertEquals(LiveNetworkQuality.GOOD, GeminiLiveWebRtcProtocol.classifyNetworkQuality(1, 99, 39))

        assertFalse(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(1000L, 1010L, windowMs = 0L))
        assertFalse(GeminiLiveWebRtcProtocol.shouldThrottleVideoForSpeechOnset(1000L, 1010L, windowMs = -10L))

        // computeActiveConcealedDelta: ignores silence padding when silentConcealedSamples is reported
        assertEquals(
            0L,
            GeminiLiveWebRtcProtocol.computeActiveConcealedDelta(
                previousTotalConcealed = 1_000L,
                currentTotalConcealed = 17_800L,
                previousSilentConcealed = 1_000L,
                currentSilentConcealed = 17_800L,
                hasSilentField = true,
            ),
        )
        assertEquals(
            4_500L,
            GeminiLiveWebRtcProtocol.computeActiveConcealedDelta(
                previousTotalConcealed = 1_000L,
                currentTotalConcealed = 7_500L,
                previousSilentConcealed = 500L,
                currentSilentConcealed = 2_500L,
                hasSilentField = true,
            ),
        )
        assertEquals(
            16_800L,
            GeminiLiveWebRtcProtocol.computeActiveConcealedDelta(
                previousTotalConcealed = 1_000L,
                currentTotalConcealed = 17_800L,
                previousSilentConcealed = 0L,
                currentSilentConcealed = 0L,
                hasSilentField = false,
            ),
        )
        assertEquals(
            0L,
            GeminiLiveWebRtcProtocol.computeActiveConcealedDelta(
                previousTotalConcealed = 5_000L,
                currentTotalConcealed = 2_000L,
                previousSilentConcealed = 2_000L,
                currentSilentConcealed = 1_000L,
                hasSilentField = true,
            ),
        )
    }

    @Test
    fun `tuneRemoteAudioAnswerSdp enforces Opus DTX off and FEC on without touching extmap or video`() {
        val answerSdp = listOf(
            "v=0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 112",
            "a=rtpmap:111 opus/48000/2",
            "a=fmtp:111 maxplaybackrate=48000;usedtx=1;stereo=0",
            "a=rtpmap:112 OPUS/48000/1",
            "m=video 9 UDP/TLS/RTP/SAVPF 96",
            "a=rtpmap:96 VP8/90000",
        ).joinToString("\n")

        val tuned = GeminiLiveWebRtcProtocol.tuneRemoteAudioAnswerSdp(answerSdp, antiClipEnabled = true)
        assertTrue(tuned.contains("a=fmtp:111 maxplaybackrate=48000;usedtx=0;stereo=0;minptime=10;useinbandfec=1\r\n"))
        assertTrue(tuned.contains("a=fmtp:112 minptime=10;usedtx=0;useinbandfec=1\r\n"))
        assertFalse(tuned.contains("a=playout-delay:"))
        assertFalse(tuned.contains("a=extmap:"))
        assertTrue(tuned.contains("m=video 9 UDP/TLS/RTP/SAVPF 96\r\na=rtpmap:96 VP8/90000\r\n"))

        // Idempotent on second pass
        assertEquals(tuned, GeminiLiveWebRtcProtocol.tuneRemoteAudioAnswerSdp(tuned, antiClipEnabled = true))

        // antiClipEnabled = false returns normalized SDP without modifying usedtx=1
        val untuned = GeminiLiveWebRtcProtocol.tuneRemoteAudioAnswerSdp(answerSdp, antiClipEnabled = false)
        assertTrue(untuned.contains("usedtx=1"))
        assertFalse(untuned.contains("a=fmtp:112"))
    }

    @Test
    fun `computeVideoRtpBudget scales caps across resolution fps and network quality`() {
        val good512 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 1, maxEdgePx = 512, quality = LiveNetworkQuality.GOOD)
        assertEquals(240_000, good512.maxBitrateBps)
        assertEquals(1, good512.maxFramerate)

        val good1024 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 3, maxEdgePx = 1024, quality = LiveNetworkQuality.GOOD)
        assertEquals(720_000, good1024.maxBitrateBps)
        assertEquals(3, good1024.maxFramerate)

        val degraded768 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 3, maxEdgePx = 768, quality = LiveNetworkQuality.DEGRADED)
        assertEquals((540_000 * 0.70).toInt(), degraded768.maxBitrateBps)
        assertEquals(2, degraded768.maxFramerate)

        val poor512 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 3, maxEdgePx = 512, quality = LiveNetworkQuality.POOR)
        assertEquals((380_000 * 0.45).toInt(), poor512.maxBitrateBps)
        assertEquals(1, poor512.maxFramerate)

        val poorFloor = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 1, maxEdgePx = 512, quality = LiveNetworkQuality.POOR)
        assertEquals(140_000, poorFloor.maxBitrateBps)
        assertEquals(1, poorFloor.maxFramerate)
    }

    @Test
    fun `GeminiLiveWebRtcClient ignores silentConcealedSamples pauses detects active loss and throttles on speech onset events`() {
        val client = GeminiLiveWebRtcClient(
            context = null,
            signalingClient = GeminiLiveWebRtcSignalingClient(OkHttpClient()),
        )
        val qualities = mutableListOf<LiveWebRtcQualityStats>()
        val transcripts = mutableListOf<String>()
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) {}
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {
                transcripts.add(text)
            }
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) {}
            override fun onWebRtcQuality(stats: LiveWebRtcQualityStats) {
                qualities.add(stats)
            }
        }

        fun makeStats(
            ts: Long,
            recv: Long,
            lost: Long,
            concealed: Long,
            silentConcealed: Long,
        ): RTCStatsReport = RTCStatsReport(
            ts,
            mapOf(
                "in_audio" to RTCStats(
                    ts,
                    "inbound-rtp",
                    "in_audio",
                    mapOf(
                        "kind" to "audio",
                        "packetsReceived" to BigInteger.valueOf(recv),
                        "packetsLost" to BigInteger.valueOf(lost),
                        "jitter" to 0.008,
                        "jitterBufferDelay" to 1.0,
                        "jitterBufferEmittedCount" to BigInteger.valueOf(10L),
                        "concealedSamples" to BigInteger.valueOf(concealed),
                        "silentConcealedSamples" to BigInteger.valueOf(silentConcealed),
                    ),
                ),
            ),
        )

        // 1. Healthy baseline
        client.handleStatsReport(makeStats(1, recv = 40, lost = 0, concealed = 0, silentConcealed = 0), callbacks)
        assertEquals(1, qualities.size)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)

        // 2. Inter-turn pause adds 16,800 silent concealed samples -> activeConcealedDelta == 0 -> stays GOOD, no warning emitted
        client.handleStatsReport(makeStats(2, recv = 55, lost = 0, concealed = 16_800, silentConcealed = 16_800), callbacks)
        assertEquals(1, qualities.size)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)

        // 3. Active non-silent concealment (+11,000 non-silent) triggers POOR
        client.handleStatsReport(makeStats(3, recv = 75, lost = 0, concealed = 28_800, silentConcealed = 17_800), callbacks)
        assertEquals(2, qualities.size)
        assertEquals(LiveNetworkQuality.POOR, qualities.last().quality)

        // 4. Recovery back to GOOD
        client.handleStatsReport(makeStats(4, recv = 140, lost = 0, concealed = 28_800, silentConcealed = 17_800), callbacks)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)

        // 5. Disconnect resets silentConcealedSamples baseline cleanly
        client.disconnect()
        client.handleStatsReport(makeStats(5, recv = 20, lost = 0, concealed = 4_800, silentConcealed = 4_800), callbacks)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)

        // 6. Server OutputTranscription / AudioChunk marks immediate speech onset when not already speaking
        val speechOnsetField = GeminiLiveWebRtcClient::class.java.getDeclaredField("lastSpeechOnsetMs").apply { isAccessible = true }
        val antiClipField = GeminiLiveWebRtcClient::class.java.getDeclaredField("activeAntiClipEnabled").apply { isAccessible = true }
        val shouldThrottleMethod = GeminiLiveWebRtcClient::class.java.getDeclaredMethod("shouldThrottleVideoNow").apply { isAccessible = true }

        antiClipField.setBoolean(client, true)
        speechOnsetField.setLong(client, 0L)
        client.handleServerEventJson("""{"event_type":"output.transcript.delta","text":"Halo"}""", callbacks)
        assertEquals(listOf("Halo"), transcripts)
        assertTrue(speechOnsetField.getLong(client) > 0L)
        assertTrue(shouldThrottleMethod.invoke(client) as Boolean)

        speechOnsetField.setLong(client, 0L)
        client.handleServerEventJson("""{"event_type":"output.audio.append","data":"AQID","mime_type":"audio/pcm;rate=24000"}""", callbacks)
        assertTrue(speechOnsetField.getLong(client) > 0L)
        assertTrue(shouldThrottleMethod.invoke(client) as Boolean)

        // 7. Interrupted clears speech-onset throttle immediately for responsive barge-in, then re-arms next turn
        val modelSpeakingField = GeminiLiveWebRtcClient::class.java.getDeclaredField("lastModelSpeaking").apply { isAccessible = true }
        modelSpeakingField.setBoolean(client, true)
        client.handleServerEventJson("""{"event_type":"output.interrupted"}""", callbacks)
        assertEquals(0L, speechOnsetField.getLong(client))
        assertFalse(modelSpeakingField.getBoolean(client))
        assertFalse(shouldThrottleMethod.invoke(client) as Boolean)

        client.handleServerEventJson("""{"event_type":"output.audio.append","data":"AQID","mime_type":"audio/pcm;rate=24000"}""", callbacks)
        assertTrue(speechOnsetField.getLong(client) > 0L)
    }

    @Test
    fun `GeminiLiveWebRtcSignalingClient end-to-end Offer and tuned Answer SDP flow preserves Opus anti-clip and redacts tokens`() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedOfferBodies = mutableListOf<String>()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                capturedUrls.add(url)
                val bodyText = req.body?.let { body ->
                    okio.Buffer().also { body.writeTo(it) }.readUtf8()
                }.orEmpty()
                val (code, jsonResp) = when {
                    url.endsWith("/v1beta/interactions") -> 200 to """{"id":"int_123"}"""
                    url.endsWith("/v1beta/interactions/int_123/auth_tokens") -> 200 to """{"auth_token":"tok_secret_999"}"""
                    url.contains("/v1beta/interactions/int_123:webrtc") -> {
                        capturedOfferBodies.add(bodyText)
                        val answer = listOf(
                            "v=0",
                            "o=- 2 2 IN IP4 127.0.0.1",
                            "s=-",
                            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
                            "a=rtpmap:111 opus/48000/2",
                            "a=fmtp:111 usedtx=1;stereo=0",
                        ).joinToString("\n")
                        200 to JSONObject().put("answer_sdp", answer).toString()
                    }
                    else -> 404 to """{"error":{"message":"not found"}}"""
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(okhttp3.ResponseBody.Companion.run { jsonResp.toResponseBody(null) })
                    .build()
            }
            .build()

        val signaling = GeminiLiveWebRtcSignalingClient(fakeClient)
        val cfg = LiveSessionConfig(modelId = "gemini-live-1", voiceName = "Aoede")
        val interactionId = signaling.createInteraction("https://generativelanguage.googleapis.com", "AIzaFakeKey123", cfg).getOrThrow()
        assertEquals("int_123", interactionId)

        val token = signaling.mintAuthToken("https://generativelanguage.googleapis.com", "AIzaFakeKey123", interactionId).getOrThrow()
        assertEquals("tok_secret_999", token)

        val rawOffer = listOf(
            "v=0",
            "o=- 1 1 IN IP4 127.0.0.1",
            "s=-",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
            "a=rtpmap:111 opus/48000/2",
            "a=fmtp:111 minptime=20;usedtx=1",
        ).joinToString("\n")
        val tunedOffer = GeminiLiveWebRtcProtocol.tuneAudioSdp(rawOffer, antiClipEnabled = true)
        val answerRaw = signaling.exchangeSdpOffer(
            geminiBaseUrl = "https://generativelanguage.googleapis.com",
            apiKey = "AIzaFakeKey123",
            interactionId = interactionId,
            authToken = token,
            offerSdp = tunedOffer,
        ).getOrThrow()
        val tunedAnswer = GeminiLiveWebRtcProtocol.tuneRemoteAudioAnswerSdp(answerRaw, antiClipEnabled = true)

        assertTrue(capturedUrls.any { it.contains("auth_token=tok_secret_999") })
        assertTrue(capturedOfferBodies.single().contains("usedtx=0"))
        assertTrue(capturedOfferBodies.single().contains("useinbandfec=1"))
        assertTrue(tunedAnswer.contains("usedtx=0"))
        assertTrue(tunedAnswer.contains("useinbandfec=1"))
        assertFalse(tunedAnswer.contains("a=playout-delay:"))

        val redacted = GeminiLiveWebRtcProtocol.redactSecrets(
            "Failed url https://example.com?auth_token=tok_secret_999&key=AIzaFakeKey123",
            apiKey = "AIzaFakeKey123",
            authToken = "tok_secret_999",
        )
        assertFalse(redacted.contains("tok_secret_999"))
        assertFalse(redacted.contains("AIzaFakeKey123"))
    }

    @Test
    fun `GeminiLiveWebRtcClient handleStatsReport transitions GOOD DEGRADED POOR GOOD ignores video and resets on disconnect`() {
        val client = GeminiLiveWebRtcClient(
            context = null,
            signalingClient = GeminiLiveWebRtcSignalingClient(OkHttpClient()),
        )
        val qualities = mutableListOf<LiveWebRtcQualityStats>()
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) {}
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) {}
            override fun onWebRtcQuality(stats: LiveWebRtcQualityStats) {
                qualities.add(stats)
            }
        }

        fun makeInboundAudio(
            ts: Long,
            recv: Long,
            lost: Long,
            jitterSec: Double?,
            jbDelay: Double,
            jbEmitted: Long,
            concealed: Long = 0L,
            accel: Long = 0L,
            includeVideoNoise: Boolean = false,
        ): RTCStatsReport {
            val map = linkedMapOf<String, Any>(
                "kind" to "audio",
                "packetsReceived" to BigInteger.valueOf(recv),
                "packetsLost" to BigInteger.valueOf(lost),
                "jitterBufferDelay" to jbDelay,
                "jitterBufferEmittedCount" to BigInteger.valueOf(jbEmitted),
                "concealedSamples" to BigInteger.valueOf(concealed),
                "removedSamplesForAcceleration" to BigInteger.valueOf(accel),
            )
            if (jitterSec != null) map["jitter"] = jitterSec
            val stats = mutableMapOf("in_audio" to RTCStats(ts, "inbound-rtp", "in_audio", map))
            if (includeVideoNoise) {
                stats["in_video"] = RTCStats(
                    ts,
                    "inbound-rtp",
                    "in_video",
                    mapOf("mediaType" to "video", "packetsLost" to BigInteger.valueOf(500), "jitter" to 0.9),
                )
            }
            return RTCStatsReport(ts, stats)
        }

        // 1. GOOD (ignores video loss/jitter)
        client.handleStatsReport(makeInboundAudio(1, recv = 50, lost = 0, jitterSec = 0.015, jbDelay = 1.8, jbEmitted = 10, includeVideoNoise = true), callbacks)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)
        assertEquals(180, qualities.last().jitterBufferDelayMs)
        assertEquals(0, qualities.last().packetsLost)

        // 2. Duplicate GOOD with zero deltas -> no spam emission
        client.handleStatsReport(makeInboundAudio(2, recv = 50, lost = 0, jitterSec = 0.015, jbDelay = 1.8, jbEmitted = 10), callbacks)
        assertEquals(1, qualities.size)

        // 3. DEGRADED via jitter
        client.handleStatsReport(makeInboundAudio(3, recv = 90, lost = 0, jitterSec = 0.055, jbDelay = 3.8, jbEmitted = 20), callbacks)
        assertEquals(LiveNetworkQuality.DEGRADED, qualities.last().quality)
        assertEquals(55, qualities.last().jitterMs)
        assertEquals(200, qualities.last().jitterBufferDelayMs)

        // 4. POOR via packet loss + concealed samples
        client.handleStatsReport(makeInboundAudio(4, recv = 100, lost = 10, jitterSec = 0.025, jbDelay = 4.0, jbEmitted = 20, concealed = 10_000L), callbacks)
        assertEquals(LiveNetworkQuality.POOR, qualities.last().quality)
        assertEquals(10, qualities.last().packetsLost)
        assertEquals(10_000L, qualities.last().concealedSamples)

        // 5. Partial report without packets/jitter -> UNKNOWN, must not falsely clear POOR
        val partial = RTCStatsReport(5, mapOf("in_audio" to RTCStats(5, "inbound-rtp", "in_audio", mapOf("kind" to "audio"))))
        client.handleStatsReport(partial, callbacks)
        assertEquals(3, qualities.size)

        // 6. Recovery back to GOOD
        client.handleStatsReport(makeInboundAudio(6, recv = 180, lost = 10, jitterSec = 0.012, jbDelay = 7.6, jbEmitted = 40, concealed = 10_000L), callbacks)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)

        // 7. Disconnect resets counters so next session starts clean from zero
        client.disconnect()
        client.handleStatsReport(makeInboundAudio(7, recv = 20, lost = 0, jitterSec = 0.010, jbDelay = 0.9, jbEmitted = 5), callbacks)
        assertEquals(LiveNetworkQuality.GOOD, qualities.last().quality)
        assertEquals(0, qualities.last().packetsLost)

        // resolveAudioUsage edge cases
        assertEquals(AudioAttributes.USAGE_MEDIA, GeminiLiveWebRtcClient.resolveAudioUsage(false, 0, LiveWebRtcAudioMode.MEDIA_ANTI_GATE))
        assertEquals(AudioAttributes.USAGE_MEDIA, GeminiLiveWebRtcClient.resolveAudioUsage(true, 0, LiveWebRtcAudioMode.COMMUNICATION))
        assertEquals(AudioAttributes.USAGE_MEDIA, GeminiLiveWebRtcClient.resolveAudioUsage(false, 5, LiveWebRtcAudioMode.COMMUNICATION))
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, GeminiLiveWebRtcClient.resolveAudioUsage(true, 5, LiveWebRtcAudioMode.COMMUNICATION))
    }

    @Test
    fun `coordinator handles WebRTC settings lock live switch to WebSocket overlay throttling and stale state cleanup`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .allowMainThreadQueries()
            .build()
        try {
            val host = TestCoordinatorHost(
                application = app,
                scope = scope,
                db = db,
                initialSettings = AppSettings(
                    apiKey = "AIzaTestCoordinatorKey",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                    liveWebRtcAntiClipEnabled = true,
                    liveAutoOverlay = true,
                ),
            )
            val webRtcTransport = FakeLiveTransport(ownsAudioPipeline = true, supportsRawVideoTrack = true, supportsTextInput = false)
            val wsTransport = FakeLiveTransport(ownsAudioPipeline = false, supportsRawVideoTrack = false, supportsTextInput = true)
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
            var overlayUpdates = 0
            val overlay = object : LiveOverlayController(app) {
                override fun canDrawOverlays(): Boolean = true
                override fun showOrUpdate(state: LiveSessionUiState) {
                    overlayUpdates += 1
                }
            }
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
                liveClient = liveClient,
                audioEngine = NoOpAudioEngine(app),
                webRtcClient = webRtcTransport,
                overlayController = overlay,
                actionExecutor = NoOpActionExecutor(app),
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            // 1. IDLE setting changes update both persisted settings and uiState
            coordinator.setWebRtcAudioMode(LiveWebRtcAudioMode.MEDIA_ANTI_GATE)
            coordinator.setWebRtcAntiClipEnabled(false)
            assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, host.settings.value.liveWebRtcAudioMode)
            assertFalse(host.settings.value.liveWebRtcAntiClipEnabled)
            assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, coordinator.uiState.value.webRtcAudioMode)
            assertFalse(coordinator.uiState.value.webRtcAntiClipEnabled)

            // 2. Start WebRTC session + screen share
            coordinator.startLiveSession(projectionResult = -1 to Intent())
            runCurrent()
            assertNotNull(webRtcTransport.lastConfig)
            assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, webRtcTransport.lastConfig?.webRtcAudioMode)
            assertFalse(webRtcTransport.lastConfig?.webRtcAntiClipEnabled == true)
            assertNotNull(LiveScreenShareBridge.onFrameArgb)
            assertNull(LiveScreenShareBridge.onFrameEncoded)

            webRtcTransport.lastCallbacks?.onSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
            assertTrue(coordinator.uiState.value.isScreenSharing)

            // 3. While LIVE, changing WebRTC audio mode/anti-clip persists for next session but keeps active uiState locked
            coordinator.setWebRtcAudioMode(LiveWebRtcAudioMode.COMMUNICATION)
            coordinator.setWebRtcAntiClipEnabled(true)
            assertEquals(LiveWebRtcAudioMode.COMMUNICATION, host.settings.value.liveWebRtcAudioMode)
            assertTrue(host.settings.value.liveWebRtcAntiClipEnabled)
            assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, coordinator.uiState.value.webRtcAudioMode)
            assertFalse(coordinator.uiState.value.webRtcAntiClipEnabled)

            // 4. WebRTC quality callback updates uiState without auto-switching; overlay throttling skips identical snapshots
            repeat(3) { idx ->
                webRtcTransport.lastCallbacks?.onWebRtcQuality(
                    LiveWebRtcQualityStats(
                        packetsLost = 12 + idx,
                        jitterMs = 88,
                        jitterBufferDelayMs = 210,
                        concealedSamples = 5000L,
                        acceleratedSamples = 1200L,
                        quality = LiveNetworkQuality.POOR,
                    ),
                )
            }
            runCurrent()
            assertEquals(LiveNetworkQuality.POOR, coordinator.uiState.value.webRtcQuality)
            assertEquals(14, coordinator.uiState.value.webRtcPacketsLost)
            assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveTransportMode.WEBRTC, host.settings.value.liveTransportMode)
            assertFalse(webRtcTransport.disconnected)
            val beforeNoiseUpdates = overlayUpdates
            // Repeated audio chunk telemetry does not change LiveOverlaySnapshot -> no IPC spam
            webRtcTransport.lastCallbacks?.onTelemetry(micSentDelta = 3, speakerReceivedDelta = 0, isModelSpeaking = false)
            webRtcTransport.lastCallbacks?.onTelemetry(micSentDelta = 4, speakerReceivedDelta = 0, isModelSpeaking = false)
            runCurrent()
            assertEquals(beforeNoiseUpdates, overlayUpdates)

            // 5. Capture transcript & stale WebRTC callback reference, then switch LIVE to WebSocket keeping screen share
            webRtcTransport.lastCallbacks?.onOutputTranscription("Halo", finished = true)
            val staleWebRtcCallbacks = webRtcTransport.lastCallbacks!!
            coordinator.switchToWebSocketAndReconnect()
            runCurrent()
            assertEquals(LiveTransportMode.WEBSOCKET, host.settings.value.liveTransportMode)
            assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveNetworkQuality.UNKNOWN, coordinator.uiState.value.webRtcQuality)
            assertEquals(0, coordinator.uiState.value.webRtcPacketsLost)
            assertTrue(webRtcTransport.disconnected)

            // Advance past 400ms reconnect delay
            advanceTimeBy(450L)
            runCurrent()
            wsTransport.lastCallbacks?.onSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
            assertTrue(coordinator.uiState.value.isScreenSharing)
            assertNull(LiveScreenShareBridge.onFrameArgb)
            assertNotNull(LiveScreenShareBridge.onFrameEncoded)
            assertTrue(coordinator.uiState.value.transcripts.any { it.text == "Halo" })
            assertTrue(coordinator.uiState.value.transcripts.any { it.text.contains("Beralih ke WebSocket (TCP)") })

            // Stale WebRTC quality callback after switch must be ignored
            staleWebRtcCallbacks.onWebRtcQuality(LiveWebRtcQualityStats(packetsLost = 99, quality = LiveNetworkQuality.POOR))
            runCurrent()
            assertEquals(LiveNetworkQuality.UNKNOWN, coordinator.uiState.value.webRtcQuality)
            assertEquals(0, coordinator.uiState.value.webRtcPacketsLost)

            // 6. Overlay stop screen share hook stops only screen sharing
            overlay.onStopScreenShare?.invoke()
            runCurrent()
            assertFalse(coordinator.uiState.value.isScreenSharing)
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            // 7. Stop clears quality fields; release clears overlay hooks
            wsTransport.lastCallbacks?.onWebRtcQuality(LiveWebRtcQualityStats(packetsLost = 7, quality = LiveNetworkQuality.DEGRADED))
            runCurrent()
            coordinator.stopLiveSession()
            runCurrent()
            assertEquals(LiveNetworkQuality.UNKNOWN, coordinator.uiState.value.webRtcQuality)
            assertEquals(0, coordinator.uiState.value.webRtcPacketsLost)
            assertEquals(0, coordinator.uiState.value.webRtcJitterMs)
            assertEquals(0, coordinator.uiState.value.webRtcJitterBufferMs)
            assertEquals(0L, coordinator.uiState.value.webRtcConcealedSamples)
            assertEquals(0L, coordinator.uiState.value.webRtcAcceleratedSamples)

            // 8. Switch from IDLE clears stale state without connecting
            coordinator.selectTransportMode(LiveTransportMode.WEBRTC)
            coordinator.switchToWebSocketAndReconnect()
            assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)

            coordinator.release()
            assertNull(overlay.onStopScreenShare)
            assertNull(overlay.onApproveAction)
            assertNull(overlay.onDenyAction)
            assertNull(overlay.onToggleMute)
            assertNull(overlay.onOpenApp)
            assertNull(overlay.onStopSession)
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    @Test
    fun `StudioViewModel delegates WebRTC audio mode anti-clip and WebSocket switch controls`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioViewModel(app, AppContainer(app))
        vm.selectLiveWebRtcAudioMode(LiveWebRtcAudioMode.MEDIA_ANTI_GATE)
        vm.setLiveWebRtcAntiClipEnabled(false)
        assertEquals(LiveWebRtcAudioMode.MEDIA_ANTI_GATE, vm.liveSessionState.value.webRtcAudioMode)
        assertFalse(vm.liveSessionState.value.webRtcAntiClipEnabled)

        vm.switchLiveToWebSocketAndReconnect()
        assertEquals(LiveTransportMode.WEBSOCKET, vm.liveSessionState.value.activeTransportMode)
        vm.stopLiveSession()
    }

    private class FakeLiveTransport(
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

    private class NoOpActionExecutor(app: Application) : LiveDeviceActionExecutor(app) {
        override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult =
            LiveActionExecutionResult("OK", JSONObject().put("ok", true))
    }

    private class TestCoordinatorHost(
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
        override fun currentSessionKey(): String = "test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState =
            SessionComposerState()
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { _settings.value = next }
        override fun cancelRecording() {}
    }
}
