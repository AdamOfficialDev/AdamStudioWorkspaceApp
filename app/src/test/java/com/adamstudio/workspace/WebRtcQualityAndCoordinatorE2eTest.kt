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

            // 4. WebRTC quality callback updates uiState; overlay throttling skips identical snapshots
            webRtcTransport.lastCallbacks?.onWebRtcQuality(
                LiveWebRtcQualityStats(
                    packetsLost = 12,
                    jitterMs = 88,
                    jitterBufferDelayMs = 210,
                    concealedSamples = 5000L,
                    acceleratedSamples = 1200L,
                    quality = LiveNetworkQuality.POOR,
                ),
            )
            runCurrent()
            assertEquals(LiveNetworkQuality.POOR, coordinator.uiState.value.webRtcQuality)
            assertEquals(12, coordinator.uiState.value.webRtcPacketsLost)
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
