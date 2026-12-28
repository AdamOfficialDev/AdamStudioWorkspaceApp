package com.adamstudio.workspace

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.sync.Mutex
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveAuditFixesTest {

    @After
    fun cleanupOverrides() {
        LiveBalGuard.isAppInForegroundOverride = null
        LiveBalGuard.canDrawOverlaysOverride = null
        LiveBalGuard.accessibilityServiceOverride = null
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.onImmediateFrameRequested = null
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.setSharingActive(false)
    }

    @Test
    fun `KeyPoolCooldownManager records live 429 and message-only quota failures`() = runBlocking {
        var savedJson: String? = null
        val manager = KeyPoolCooldownManager(
            loadCooldownJson = { savedJson },
            saveCooldownJson = { savedJson = it },
        )

        val recorded429 = manager.recordLiveFailureIfApplicable(
            apiKey = "AIzaKeyOne123456",
            model = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            statusCode = 429,
            message = "RESOURCE_EXHAUSTED retry after 60s",
        )
        assertTrue(recorded429)
        assertNotNull(savedJson)

        val recordedMessageOnly = manager.recordLiveFailureIfApplicable(
            apiKey = "AIzaKeyTwo123456",
            model = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            statusCode = null,
            message = "Quota exceeded for this project",
        )
        assertTrue(recordedMessageOnly)

        val recordedInvalidKey = manager.recordLiveFailureIfApplicable(
            apiKey = "AIzaKeyBad123456",
            model = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            statusCode = null,
            message = "API key not valid. Please pass a valid API key.",
        )
        assertTrue(recordedInvalidKey)

        val recorded400 = manager.recordLiveFailureIfApplicable(
            apiKey = "AIzaKeyGood123456",
            model = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            statusCode = 400,
            message = "Malformed SDP offer",
        )
        assertFalse(recorded400)

        val ordered = manager.buildOrderedCandidates(
            keys = listOf("AIzaKeyOne123456", "AIzaKeyGood123456"),
            targetModel = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
        )
        assertEquals("AIzaKeyGood123456", ordered.first().key)
    }

    @Test
    fun `GeminiLiveWebRtcProtocol helpers detect speaking state, packet deltas, and fill odd I420 planes`() {
        assertTrue(GeminiLiveWebRtcProtocol.isRemoteAudioSpeaking(0.05, 0.0))
        assertTrue(GeminiLiveWebRtcProtocol.isRemoteAudioSpeaking(0.0, 0.002))
        assertFalse(GeminiLiveWebRtcProtocol.isRemoteAudioSpeaking(0.001, 0.0))

        assertEquals(0, GeminiLiveWebRtcProtocol.computePacketDelta(10, 5))
        assertEquals(7, GeminiLiveWebRtcProtocol.computePacketDelta(10, 17))

        val w = 5
        val h = 3
        val pixels = IntArray(w * h) { idx ->
            val r = (idx * 17) and 0xFF
            val g = (idx * 31) and 0xFF
            val b = (idx * 47) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val yStride = 8
        val uvStride = 4
        val uvH = (h + 1) / 2
        val yPlane = ByteBuffer.allocateDirect(yStride * h)
        val uPlane = ByteBuffer.allocateDirect(uvStride * uvH)
        val vPlane = ByteBuffer.allocateDirect(uvStride * uvH)

        GeminiLiveWebRtcProtocol.fillI420Planes(
            argbPixels = pixels,
            width = w,
            height = h,
            yPlane = yPlane,
            yStride = yStride,
            uPlane = uPlane,
            uStride = uvStride,
            vPlane = vPlane,
            vStride = uvStride,
        )

        val y0 = yPlane.get(0).toInt() and 0xFF
        assertTrue(y0 in 16..235)
        val uLast = uPlane.get((uvH - 1) * uvStride + ((w + 1) / 2 - 1)).toInt() and 0xFF
        val vLast = vPlane.get((uvH - 1) * uvStride + ((w + 1) / 2 - 1)).toInt() and 0xFF
        assertTrue(uLast in 16..240)
        assertTrue(vLast in 16..240)
    }

    @Test
    fun `LivePrivacyGuard gates sensitive apps and clipboard reads while allowing safe back navigation`() {
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bca"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("id.dana"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.x8bit.bitwarden"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.google.android.permissioncontroller"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.zhiliaoapp.musically"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.whatsapp"))

        assertTrue(
            LivePrivacyGuard.requiresUserApproval(
                "clipboard_action",
                JSONObject().put("action", "read"),
                "com.whatsapp",
            ),
        )
        assertFalse(
            LivePrivacyGuard.requiresUserApproval(
                "clipboard_action",
                JSONObject().put("action", "write").put("text", "halo"),
                "com.whatsapp",
            ),
        )
        assertTrue(
            LivePrivacyGuard.requiresUserApproval(
                "tap_node",
                JSONObject().put("index", 2),
                "com.bca",
            ),
        )
        assertFalse(
            LivePrivacyGuard.requiresUserApproval(
                "tap_node",
                JSONObject().put("index", 2),
                "com.zhiliaoapp.musically",
            ),
        )
        assertFalse(
            LivePrivacyGuard.requiresUserApproval(
                "global_action",
                JSONObject().put("action", "back"),
                "com.bca",
            ),
        )
    }

    @Test
    fun `LiveBalGuard reports blockedByBal honestly when backgrounded without overlay or accessibility`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        LiveBalGuard.isAppInForegroundOverride = { false }
        LiveBalGuard.canDrawOverlaysOverride = { false }
        LiveBalGuard.accessibilityServiceOverride = { null }

        val blocked = LiveBalGuard.launchActivitySafely(
            context = ctx,
            intent = Intent(Intent.ACTION_VIEW),
            targetLabel = "WhatsApp",
        )
        assertFalse(blocked.ok)
        assertTrue(blocked.blockedByBal)
        assertTrue(blocked.error.contains("Overlay"))
    }

    @Test
    fun `AppSettings legacy JSON without stream tuning fields keeps defaults`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString<AppSettings>("""{"apiKey":"AIzaTest"}""")
        assertEquals(LiveTransportMode.WEBRTC, decoded.liveTransportMode)
        assertEquals(LiveModelCatalog.DEFAULT_FPS, decoded.liveFps)
        assertEquals(LiveModelCatalog.DEFAULT_JPEG_QUALITY, decoded.liveJpegQuality)
        assertEquals(LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX, decoded.liveMaxFrameEdgePx)
        assertEquals("", decoded.liveSystemInstruction)
    }

    @Test
    fun `LiveSessionCoordinator handles telemetry, GoAway reconnect, approval gate, mic-less WS, and transcript persistence`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val savedConversations = CopyOnWriteArrayList<Conversation>()
            var executedTools = 0
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyPrimary123456, AIzaKeyBackup123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveFps = 3,
                    liveJpegQuality = 80,
                    liveMaxFrameEdgePx = 1024,
                    liveSystemInstruction = "Instruksi custom singkat.",
                ),
            )
            var savedCooldown: String? = null
            val keyPool = KeyPoolCooldownManager(
                loadCooldownJson = { savedCooldown },
                saveCooldownJson = { savedCooldown = it },
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fakeAudio = FakeDuplexAudioEngine(app)
            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    executedTools += 1
                    return LiveActionExecutionResult("OK $name", JSONObject().put("ok", true))
                }
            }
            val host = FakeCoordinatorHost(
                application = app,
                scope = scope,
                settingsFlow = settingsFlow,
            )
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = fakeAudio,
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlayController(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                saveTranscriptConversation = { conv -> savedConversations.add(conv) },
            )

            // 1. Start WebRTC session and verify custom stream config propagation.
            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            assertEquals(3, fakeRtc.lastConfig?.fps)
            assertEquals(80, fakeRtc.lastConfig?.jpegQuality)
            assertEquals(1024, fakeRtc.lastConfig?.maxFrameEdgePx)
            assertTrue(fakeRtc.lastConfig?.systemInstruction?.contains("ADAM'S CUSTOM DIRECTIVE") == true)
            assertTrue(fakeRtc.lastConfig?.systemInstruction?.contains("Instruksi custom singkat.") == true)

            // 2. Complete setup and emit telemetry + transcripts.
            val firstCb = fakeRtc.callbacksHistory.last()
            firstCb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            firstCb.onTelemetry(micSentDelta = 12, speakerReceivedDelta = 8, isModelSpeaking = true)
            assertEquals(12, coordinator.uiState.value.audioChunksSent)
            assertEquals(8, coordinator.uiState.value.audioChunksReceived)
            assertTrue(coordinator.uiState.value.isModelSpeaking)

            firstCb.onInputTranscription("Halo buka WhatsApp", finished = true)
            firstCb.onOutputTranscription("Aplikasi WhatsApp sudah dibuka", finished = true)

            // 3. Sensitive tool approval gate: deny then approve.
            firstCb.onToolCalls(listOf(LiveToolCall("c_deny", "clipboard_action", """{"action":"read"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "c_deny" }
            coordinator.denyPendingAction()
            awaitCondition { fakeRtc.toolResponses.any { it.first == "c_deny" } }
            val deniedResp = fakeRtc.toolResponses.first { it.first == "c_deny" }.third
            assertFalse(deniedResp.optBoolean("ok"))
            assertTrue(deniedResp.optBoolean("deniedByUser"))
            assertEquals(0, executedTools)

            firstCb.onToolCalls(listOf(LiveToolCall("c_allow", "clipboard_action", """{"action":"read"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "c_allow" }
            coordinator.approvePendingAction()
            awaitCondition { fakeRtc.toolResponses.any { it.first == "c_allow" } }
            assertTrue(fakeRtc.toolResponses.first { it.first == "c_allow" }.third.optBoolean("ok"))
            assertEquals(1, executedTools)

            // 4. GoAway triggers reconnect while preserving transcripts and active screen share flag.
            LiveScreenShareBridge.setSharingActive(true, "720×1280")
            awaitCondition { coordinator.uiState.value.isScreenSharing }
            firstCb.onGoAway("5s")
            awaitCondition { fakeRtc.connectCount == 2 }
            // Stale callback from first generation must be ignored.
            firstCb.onFailure("stale_error", 500)
            assertEquals(LiveConnectionState.RECONNECTING, coordinator.uiState.value.connectionState)
            fakeRtc.callbacksHistory.last().onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertTrue(coordinator.uiState.value.isScreenSharing)
            assertTrue(coordinator.uiState.value.transcripts.any { it.text.contains("Halo buka WhatsApp") })

            // 5. Stop saves transcript ONCE (deduped on second stop).
            coordinator.stopLiveSession()
            awaitCondition { savedConversations.size == 1 }
            assertEquals(2, savedConversations.first().messages.size)
            coordinator.stopLiveSession()
            delay(50L)
            assertEquals(1, savedConversations.size)

            // 6. Failure cooldown recording on 429 + mic-less WebSocket start.
            coordinator.selectTransportMode(LiveTransportMode.WEBSOCKET)
            coordinator.startLiveSession(micAvailable = false)
            awaitCondition { fakeWs.connectCount == 1 }
            fakeWs.callbacksHistory.last().onFailure("quota exhausted", 429)
            awaitCondition { fakeWs.connectCount == 2 }
            assertNotNull(savedCooldown)
            fakeWs.callbacksHistory.last().onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertFalse(coordinator.uiState.value.isMicActive)
            assertTrue(coordinator.uiState.value.isMicMuted)
            coordinator.stopLiveSession()
            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `GeminiLiveWebRtcClient handleStatsReport parses BigInteger counts, partial inbound stats, clamps resets, and ignores video`() {
        val client = GeminiLiveWebRtcClient(
            context = null,
            signalingClient = GeminiLiveWebRtcSignalingClient(OkHttpClient()),
        )
        val emitted = mutableListOf<Triple<Int, Int, Boolean>>()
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
            override fun onTelemetry(micSentDelta: Int, speakerReceivedDelta: Int, isModelSpeaking: Boolean) {
                emitted.add(Triple(micSentDelta, speakerReceivedDelta, isModelSpeaking))
            }
        }

        // 1. Initial audio outbound+inbound with BigInteger + unrelated video stat.
        val report1 = RTCStatsReport(
            1_000L,
            mapOf(
                "out_audio" to RTCStats(
                    1_000L,
                    "outbound-rtp",
                    "out_audio",
                    mapOf("kind" to "audio", "packetsSent" to BigInteger.valueOf(10)),
                ),
                "in_audio" to RTCStats(
                    1_000L,
                    "inbound-rtp",
                    "in_audio",
                    mapOf(
                        "kind" to "audio",
                        "packetsReceived" to BigInteger.valueOf(5),
                        "audioLevel" to 0.08,
                        "totalAudioEnergy" to 0.005,
                    ),
                ),
                "in_video" to RTCStats(
                    1_000L,
                    "inbound-rtp",
                    "in_video",
                    mapOf("mediaType" to "video", "packetsReceived" to BigInteger.valueOf(999)),
                ),
            ),
        )
        client.handleStatsReport(report1, callbacks)
        assertEquals(listOf(Triple(10, 5, true)), emitted)

        // 2. Partial inbound-rtp omitting packetsReceived must still evaluate audioLevel & speaking state.
        val report2 = RTCStatsReport(
            2_000L,
            mapOf(
                "in_audio" to RTCStats(
                    2_000L,
                    "inbound-rtp",
                    "in_audio",
                    mapOf("mediaType" to "audio", "audioLevel" to 0.04),
                ),
            ),
        )
        client.handleStatsReport(report2, callbacks)
        assertEquals(1, emitted.size) // speaking stayed true, deltas stayed 0 -> no spam event

        // 3. Silence report transitions speaking back to false.
        val report3 = RTCStatsReport(
            3_000L,
            mapOf(
                "in_audio" to RTCStats(
                    3_000L,
                    "inbound-rtp",
                    "in_audio",
                    mapOf("kind" to "audio", "audioLevel" to 0.0, "totalAudioEnergy" to 0.005),
                ),
            ),
        )
        client.handleStatsReport(report3, callbacks)
        assertEquals(Triple(0, 0, false), emitted.last())

        // 4. Negative counter jump clamps deltas to 0 (no negative telemetry).
        val report4 = RTCStatsReport(
            4_000L,
            mapOf(
                "out_audio" to RTCStats(
                    4_000L,
                    "outbound-rtp",
                    "out_audio",
                    mapOf("kind" to "audio", "packetsSent" to 2L),
                ),
                "in_audio" to RTCStats(
                    4_000L,
                    "inbound-rtp",
                    "in_audio",
                    mapOf("kind" to "audio", "packetsReceived" to 1L, "audioLevel" to 0.05),
                ),
            ),
        )
        client.handleStatsReport(report4, callbacks)
        assertEquals(Triple(0, 0, true), emitted.last())

        // 5. disconnect() resets counters so a fresh report starts from 0.
        client.disconnect()
        val report5 = RTCStatsReport(
            5_000L,
            mapOf(
                "out_audio" to RTCStats(
                    5_000L,
                    "outbound-rtp",
                    "out_audio",
                    mapOf("kind" to "audio", "packetsSent" to 3L),
                ),
            ),
        )
        client.handleStatsReport(report5, callbacks)
        assertEquals(Triple(3, 0, false), emitted.last())
    }

    @Test
    fun `LiveDuplexAudioEngine start returns false cleanly without SecurityException when RECORD_AUDIO is denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val engine = LiveDuplexAudioEngine(app)
        val errors = CopyOnWriteArrayList<String>()

        val micStarted = engine.start(
            onMicChunk = {},
            onError = { errors.add(it) },
            onSpeakingChanged = {},
        )
        assertFalse(micStarted)
        engine.interruptPlayback()
        engine.stop()
    }

    @Test
    fun `LiveScreenShareBridge suppresses frames while privacy paused, rearms on resume, and resets on stop`() {
        var immediateCalls = 0
        LiveScreenShareBridge.onImmediateFrameRequested = { immediateCalls += 1 }
        LiveScreenShareBridge.setSharingActive(true, "540×960")

        LiveScreenShareBridge.setPrivacyPaused(true)
        assertTrue(LiveScreenShareBridge.isPrivacyPaused.value)
        LiveScreenShareBridge.forceNextFrame.set(false)
        LiveScreenShareBridge.requestImmediateFrame()
        assertFalse(LiveScreenShareBridge.forceNextFrame.get())
        assertEquals(0, immediateCalls)

        LiveScreenShareBridge.setPrivacyPaused(false)
        assertFalse(LiveScreenShareBridge.isPrivacyPaused.value)
        assertTrue(LiveScreenShareBridge.forceNextFrame.get())
        assertEquals(1, immediateCalls)

        LiveScreenShareBridge.setPrivacyPaused(true)
        LiveScreenShareBridge.setSharingActive(false)
        assertFalse(LiveScreenShareBridge.isPrivacyPaused.value)
        assertFalse(LiveScreenShareBridge.forceNextFrame.get())
    }

    @Test
    fun `LiveBalGuard prefers AccessibilityService in background and propagates blockedByBal across system tools and open_url`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var a11yStartCount = 0
        val fakeA11y = object : AccessibilityService() {
            override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
            override fun onInterrupt() {}
            override fun startActivity(intent: Intent?) {
                a11yStartCount += 1
            }
        }
        LiveBalGuard.isAppInForegroundOverride = { false }
        LiveBalGuard.canDrawOverlaysOverride = { false }
        LiveBalGuard.accessibilityServiceOverride = { fakeA11y }

        val viaA11y = LiveBalGuard.launchActivitySafely(ctx, Intent(Intent.ACTION_VIEW), "YouTube")
        assertTrue(viaA11y.ok)
        assertTrue(viaA11y.viaAccessibility)
        assertFalse(viaA11y.blockedByBal)
        assertEquals(1, a11yStartCount)

        // Now block all launch paths and verify blockedByBal propagates through every launch tool.
        LiveBalGuard.accessibilityServiceOverride = { null }
        assertTrue(LiveDeviceSystemTools.openSettings(ctx, "wifi").responseJson.optBoolean("blockedByBal"))
        assertTrue(LiveDeviceSystemTools.dialNumber(ctx, "08123456789").responseJson.optBoolean("blockedByBal"))
        assertTrue(LiveDeviceSystemTools.setAlarm(ctx, 7, 30, "Bangun").responseJson.optBoolean("blockedByBal"))
        assertTrue(LiveDeviceSystemTools.setTimer(ctx, 60, "Mie").responseJson.optBoolean("blockedByBal"))
        assertTrue(LiveDeviceSystemTools.shareText(ctx, "Halo dunia").responseJson.optBoolean("blockedByBal"))

        val executor = LiveDeviceActionExecutor(ctx, settleDelayFn = {})
        val openUrlRes = executor.execute("open_url", """{"url":"https://example.com"}""")
        assertFalse(openUrlRes.responseJson.optBoolean("ok"))
        assertTrue(openUrlRes.responseJson.optBoolean("blockedByBal"))
    }

    @Test
    @Config(sdk = [29])
    fun `LiveDeviceControlService pressKeyAction enter honestly reports enterUnsupportedOnApi on API 29`() {
        val service = Robolectric.buildService(LiveDeviceControlService::class.java).create().get()
        val res = service.pressKeyAction("enter")
        assertFalse(res.optBoolean("ok"))
        assertTrue(res.optBoolean("enterUnsupportedOnApi"))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `LiveDeviceControlService pauses privacy for sensitive overlay window, masks password, and never uses stale cached tap`() = runBlocking {
        val service = Robolectric.buildService(LiveDeviceControlService::class.java).create().get()
        val shadowSvc = Shadows.shadowOf(service)
        LiveDeviceControlBridge.setService(service)
        LiveScreenShareBridge.setSharingActive(true, "1080×2400")

        val mainRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
        }
        val pwNode = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.EditText"
            text = "SuperSecret123"
            isPassword = true
            isEditable = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(80, 400, 900, 520))
        }
        Shadows.shadowOf(mainRoot).addChild(pwNode)

        val sensitiveOverlayRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.bca"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(100, 600, 980, 1200))
        }
        val sensitiveBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.bca"
            className = "android.widget.Button"
            text = "Konfirmasi PIN 9988"
            isClickable = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(200, 800, 880, 920))
        }
        Shadows.shadowOf(sensitiveOverlayRoot).addChild(sensitiveBtn)

        val appWin = AccessibilityWindowInfo.obtain().apply {
            Shadows.shadowOf(this).apply {
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setActive(true)
                setFocused(true)
                setRoot(mainRoot)
            }
        }
        val overlayWin = AccessibilityWindowInfo.obtain().apply {
            Shadows.shadowOf(this).apply {
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setActive(false)
                setFocused(false)
                setRoot(sensitiveOverlayRoot)
            }
        }
        shadowSvc.setWindows(listOf(appWin, overlayWin))

        val dump = service.dumpScreenElements()
        assertTrue(dump.optBoolean("ok"))
        assertTrue(dump.optBoolean("sensitiveScreen"))
        assertTrue(LiveScreenShareBridge.isPrivacyPaused.value)

        val elements = dump.getJSONArray("elements")
        var sawMaskedPw = false
        var sawRedactedOverlay = false
        for (i in 0 until elements.length()) {
            val el = elements.getJSONObject(i)
            if (el.optBoolean("isPassword")) {
                assertEquals(LivePrivacyGuard.MASKED_PASSWORD_TEXT, el.optString("text"))
                sawMaskedPw = true
            }
            if (el.optBoolean("sensitiveScreen")) {
                assertEquals("[SENSITIVE]", el.optString("text"))
                sawRedactedOverlay = true
            }
        }
        assertTrue(sawMaskedPw)
        assertTrue(sawRedactedOverlay)

        // Now replace the live screen with an unrelated empty tree so cached index 0 is vanished.
        val emptyRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.whatsapp"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
        }
        val vanishedWin = AccessibilityWindowInfo.obtain().apply {
            Shadows.shadowOf(this).apply {
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setActive(true)
                setFocused(true)
                setRoot(emptyRoot)
            }
        }
        shadowSvc.setWindows(listOf(vanishedWin))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val tapRes = service.tapNodeByIndex(0)
        assertFalse(tapRes.optBoolean("ok"))
        assertFalse(tapRes.optString("method").contains("cached"))
        assertFalse(tapRes.optString("method").contains("gesture_tap_exact"))
    }

    @Test
    fun `LivePrivacyGuard gates mutating tools on wallets, password managers, and installers while keeping global navigation open`() {
        listOf("id.dana", "com.x8bit.bitwarden", "com.android.packageinstaller").forEach { pkg ->
            assertTrue(LivePrivacyGuard.isSensitivePackage(pkg))
            assertTrue(LivePrivacyGuard.requiresUserApproval("tap_node", JSONObject().put("index", 1), pkg))
            assertTrue(LivePrivacyGuard.requiresUserApproval("type_text", JSONObject().put("text", "abc"), pkg))
            assertTrue(LivePrivacyGuard.requiresUserApproval("tap_element", JSONObject().put("text", "Bayar"), pkg))
        }
        listOf("home", "recents", "back").forEach { action ->
            assertFalse(
                LivePrivacyGuard.requiresUserApproval(
                    "global_action",
                    JSONObject().put("action", action),
                    "com.bca",
                ),
            )
        }
    }

    @Test
    fun `LiveSessionCoordinator handles approval cancel and stop, reconnecting state, clamping, sticky healthy key, and real Room persistence`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .allowMainThreadQueries()
            .build()
        val repo = StudioRepository(db.conversationDao(), app.filesDir)
        try {
            var executedTools = 0
            val savedToRoom = CompletableDeferred<Unit>()
            var saveError: Throwable? = null
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFirst123456, AIzaKeySecond123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                ),
            )
            var savedCooldown: String? = null
            val keyPool = KeyPoolCooldownManager(
                loadCooldownJson = { savedCooldown },
                saveCooldownJson = { savedCooldown = it },
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    executedTools += 1
                    return LiveActionExecutionResult("OK $name", JSONObject().put("ok", true))
                }
            }
            val host = FakeCoordinatorHost(app, scope, settingsFlow)
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlayController(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                saveTranscriptConversation = { conv ->
                    try {
                        repo.saveConversation(conv)
                    } catch (t: Throwable) {
                        saveError = t
                    } finally {
                        savedToRoom.complete(Unit)
                    }
                },
            )

            // 1. Out-of-bounds stream tuning clamping.
            coordinator.selectLiveFps(99)
            assertEquals(LiveModelCatalog.MAX_FPS, coordinator.uiState.value.streamFps)
            coordinator.selectLiveFps(0)
            assertEquals(1, coordinator.uiState.value.streamFps)
            coordinator.selectLiveJpegQuality(10)
            assertEquals(30, coordinator.uiState.value.streamJpegQuality)
            coordinator.selectLiveJpegQuality(100)
            assertEquals(95, coordinator.uiState.value.streamJpegQuality)
            coordinator.selectLiveMaxFrameEdgePx(100)
            assertEquals(384, coordinator.uiState.value.streamMaxEdgePx)
            coordinator.selectLiveMaxFrameEdgePx(4000)
            assertEquals(1280, coordinator.uiState.value.streamMaxEdgePx)
            val longInstr = "x".repeat(2_000)
            coordinator.updateLiveSystemInstruction(longInstr)
            assertEquals(1_500, coordinator.uiState.value.customSystemInstruction.length)

            // 2. First key fails 429 -> cooldown recorded, second key succeeds -> pinned healthy.
            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            fakeRtc.callbacksHistory.last().onFailure("rate limited", 429)
            awaitCondition { fakeRtc.connectCount == 2 }
            assertNotNull(savedCooldown)
            val secondCb = fakeRtc.callbacksHistory.last()
            secondCb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            val reordered = keyPool.buildOrderedCandidates(
                keys = listOf("AIzaKeyFirst123456", "AIzaKeySecond123456"),
                targetModel = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
            )
            assertEquals("AIzaKeySecond123456", reordered.first().key)

            // 3. onConnectionReconnecting updates state and message.
            secondCb.onConnectionReconnecting("ICE terputus sementara…")
            assertEquals(LiveConnectionState.RECONNECTING, coordinator.uiState.value.connectionState)
            assertEquals("ICE terputus sementara…", coordinator.uiState.value.statusMessage)

            // 4. onToolCallsCancelled clears matching pending approval, executes 0 tools, and sends no stale tool response.
            secondCb.onToolCalls(listOf(LiveToolCall("c_cancel", "clipboard_action", """{"action":"read"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "c_cancel" }
            secondCb.onToolCallsCancelled(listOf("c_cancel"))
            awaitCondition { coordinator.uiState.value.pendingActionApproval == null }
            delay(50L)
            assertTrue(fakeRtc.toolResponses.none { it.first == "c_cancel" })
            assertEquals(0, executedTools)

            // 5. stopLiveSession while awaiting approval clears card, executes 0 tools, and persists transcript to real Room DB.
            secondCb.onInputTranscription("Halo tes Room DB", finished = true)
            secondCb.onOutputTranscription("Halo, tersimpan di database.", finished = true)
            secondCb.onToolCalls(listOf(LiveToolCall("c_stop", "clipboard_action", """{"action":"read"}""")))
            awaitCondition { coordinator.uiState.value.pendingActionApproval?.callId == "c_stop" }
            coordinator.stopLiveSession()
            assertNull(coordinator.uiState.value.pendingActionApproval)
            assertEquals(0, executedTools)

            withTimeout(5_000L) { savedToRoom.await() }
            assertNull("saveConversation threw: $saveError", saveError)
            val storedList = withContext(Dispatchers.IO) { db.conversationDao().getAllOnce() }
            assertEquals(1, storedList.size)
            val entity = withContext(Dispatchers.IO) { db.conversationDao().getByIdOnce(storedList.first().id) }
            assertNotNull(entity)
            val stored = repo.json.decodeFromString<Conversation>(entity!!.payloadJson)
            assertTrue(stored.title.contains("Halo tes Room DB"))
            assertEquals(2, stored.messages.size)
            coordinator.release()
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    @Test
    fun `LiveOverlayController renders Konfirmasi, Privasi, and Coba ulang states and detaches cleanly on hide`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val overlay = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = true
        }
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())

        fun attachedOverlayViews(): List<View> {
            val wmg = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val mViewsField = wmg.javaClass.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            return (mViewsField.get(wmg) as? List<View>).orEmpty()
        }

        fun collectTexts(view: View): List<String> {
            val out = mutableListOf<String>()
            if (view is TextView) out.add(view.text.toString())
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) out.addAll(collectTexts(view.getChildAt(i)))
            }
            return out
        }

        overlay.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                pendingActionApproval = com.adamstudio.workspace.data.model.LivePendingActionApproval(
                    callId = "c1",
                    toolName = "clipboard_action",
                    summary = "Baca clipboard",
                    reason = "AI ingin membaca clipboard.",
                ),
            ),
        )
        mainLooper.idle()
        assertTrue(overlay.isVisible())
        val approvalTexts = attachedOverlayViews().flatMap(::collectTexts)
        assertTrue(approvalTexts.contains("Konfirmasi"))
        assertTrue(approvalTexts.contains("Menunggu konfirmasi pengguna"))

        overlay.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                isPrivacyPaused = true,
            ),
        )
        mainLooper.idle()
        val privacyTexts = attachedOverlayViews().flatMap(::collectTexts)
        assertTrue(privacyTexts.contains("Privasi"))
        assertTrue(privacyTexts.contains("Privasi · Layar dijeda"))

        overlay.showOrUpdate(
            LiveSessionUiState(connectionState = LiveConnectionState.RECONNECTING),
        )
        mainLooper.idle()
        assertTrue(attachedOverlayViews().flatMap(::collectTexts).contains("Coba ulang"))

        overlay.hide()
        mainLooper.idle()
        assertFalse(overlay.isVisible())
        assertTrue(attachedOverlayViews().none { view -> collectTexts(view).contains("Coba ulang") })
    }

    @Test
    fun `GeminiLiveWebRtcClient handleServerEventJson routes transcriptions, tool calls, cancellations, turn lifecycle, and goAway`() {
        val client = GeminiLiveWebRtcClient(
            context = null,
            signalingClient = GeminiLiveWebRtcSignalingClient(OkHttpClient()),
        )
        val events = mutableListOf<String>()
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) { events.add("text:$text") }
            override fun onInputTranscription(text: String, finished: Boolean) { events.add("in:$text:$finished") }
            override fun onOutputTranscription(text: String, finished: Boolean) { events.add("out:$text:$finished") }
            override fun onToolCalls(calls: List<LiveToolCall>) { events.add("tool:${calls.joinToString { it.name }}") }
            override fun onToolCallsCancelled(ids: List<String>) { events.add("cancel:${ids.joinToString()}") }
            override fun onInterrupted() { events.add("interrupted") }
            override fun onTurnComplete() { events.add("turn_complete") }
            override fun onGoAway(timeLeft: String?) { events.add("go_away:$timeLeft") }
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) { events.add("err:$message") }
        }

        client.handleServerEventJson("""{"event_type":"input.transcript.stop","text":"buka youtube"}""", callbacks)
        client.handleServerEventJson("""{"event_type":"output.transcript.stop","text":"Aplikasi sudah dibuka"}""", callbacks)
        client.handleServerEventJson("""{"event_type":"tool_call","function_calls":[{"id":"t1","name":"open_app","args":{"app_name":"YouTube"}}]}""", callbacks)
        client.handleServerEventJson("""{"event_type":"tool_call.cancelled","id":"t1"}""", callbacks)
        client.handleServerEventJson("""{"event_type":"output.interrupted"}""", callbacks)
        client.handleServerEventJson("""{"event_type":"turn.completed"}""", callbacks)
        client.handleServerEventJson("""{"event_type":"interaction.requires_reconnection","time_left":"10s"}""", callbacks)

        assertTrue(events.any { it.startsWith("in:buka youtube") })
        assertTrue(events.any { it.startsWith("out:Aplikasi sudah dibuka") })
        assertTrue(events.any { it.startsWith("tool:open_app") })
        assertTrue(events.any { it == "cancel:t1" })
        assertTrue(events.contains("interrupted"))
        assertTrue(events.contains("turn_complete"))
        assertTrue(events.contains("go_away:10s"))
    }

    @Test
    fun `LiveSessionCoordinator does not rotate key on HTTP 400, blocks WebRTC text input, stops screen share cleanly, and clears stale projection on missing key`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                ),
            )
            var savedCooldown: String? = null
            val keyPool = KeyPoolCooldownManager(
                loadCooldownJson = { savedCooldown },
                saveCooldownJson = { savedCooldown = it },
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            var startScreenShareCalls = 0
            var stopProjectionCalls = 0
            val host = FakeCoordinatorHost(app, scope, settingsFlow)
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlayController(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> startScreenShareCalls += 1 },
                stopServiceProjectionOnly = { stopProjectionCalls += 1 },
                stopServiceAll = {},
            )

            // 1. Missing API key clears stale projection intent so adding a key later doesn't auto-share.
            coordinator.startLiveSession(projectionResult = -1 to Intent("mock_proj"))
            assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
            settingsFlow.value = settingsFlow.value.copy(apiKey = "AIzaKeyOne123456, AIzaKeyTwo123456")
            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            fakeRtc.callbacksHistory.last().onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertEquals(0, startScreenShareCalls)
            assertFalse(coordinator.uiState.value.isScreenSharing)

            // 2. WebRTC rejects discrete text input honestly.
            assertFalse(coordinator.sendLiveText("Halo teks"))
            assertTrue(coordinator.uiState.value.transcripts.none { it.text == "Halo teks" })

            // 3. stopScreenSharingOnly clears sharing state and calls stopServiceProjectionOnly.
            LiveScreenShareBridge.setSharingActive(true, "720×1280")
            awaitCondition { coordinator.uiState.value.isScreenSharing }
            coordinator.stopScreenSharingOnly()
            assertFalse(coordinator.uiState.value.isScreenSharing)
            assertEquals("", coordinator.uiState.value.screenResolutionLabel)
            assertEquals(1, stopProjectionCalls)

            // 4. HTTP 400 fails immediately without rotating key or recording cooldown.
            coordinator.stopLiveSession()
            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 2 }
            fakeRtc.callbacksHistory.last().onFailure("Malformed SDP offer", 400)
            assertEquals(2, fakeRtc.connectCount)
            assertNull(savedCooldown)
            assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
            assertTrue(coordinator.uiState.value.errorMessage.orEmpty().contains("400"))

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `onMediaProjectionResult propagates micAvailable false and ignores canceled consent`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyWsOnly123456",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                ),
            )
            val keyPool = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {})
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            var startedScreenShare = 0
            val host = FakeCoordinatorHost(app, scope, settingsFlow)
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = null,
                overlayController = NoOpOverlayController(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> startedScreenShare += 1 },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            // Canceled consent must not start a session.
            coordinator.onMediaProjectionResult(android.app.Activity.RESULT_CANCELED, null, micAvailable = false)
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
            assertEquals(0, fakeWs.connectCount)

            // Accepted consent with denied mic keeps WebSocket session in mic-less screen-share mode.
            coordinator.onMediaProjectionResult(android.app.Activity.RESULT_OK, Intent("proj"), micAvailable = false)
            awaitCondition { fakeWs.connectCount == 1 }
            fakeWs.callbacksHistory.last().onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertFalse(coordinator.uiState.value.isMicActive)
            assertTrue(coordinator.uiState.value.isMicMuted)
            assertTrue(coordinator.uiState.value.isScreenSharing)
            assertEquals(1, startedScreenShare)

            // Audio chunk delivery increments telemetry and onInterrupted resets speaking state.
            fakeWs.callbacksHistory.last().onOutputTranscription("Halo", finished = false)
            fakeWs.callbacksHistory.last().onAudioChunk(ByteArray(320), 24_000)
            assertEquals(1, coordinator.uiState.value.audioChunksReceived)
            fakeWs.callbacksHistory.last().onInterrupted()
            assertFalse(coordinator.uiState.value.isModelSpeaking)
            assertTrue(coordinator.uiState.value.transcripts.last { it.role == "assistant" }.isFinal)

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `final verification guards LivePrivacyGuard bankmega precision, LiveBalGuard exception fallback, WebRTC error routing, and prompt rule 7`() {
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bankmega.mbank"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.game.megacraft"))
        assertTrue(LivePrivacyGuard.approvalReason("clipboard_action", JSONObject().put("action", "read"), "com.whatsapp").contains("clipboard"))
        assertTrue(LivePrivacyGuard.approvalSummary("tap_node", JSONObject().put("index", 3), "com.bca").contains("#3"))

        assertTrue(com.adamstudio.workspace.harness.live.LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("7) PRIVASI & KONFIRMASI SENSITIF"))

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val throwingA11y = object : AccessibilityService() {
            override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
            override fun onInterrupt() {}
            override fun startActivity(intent: Intent?) {
                throw SecurityException("a11y start rejected")
            }
        }
        LiveBalGuard.isAppInForegroundOverride = { false }
        LiveBalGuard.canDrawOverlaysOverride = { true }
        LiveBalGuard.accessibilityServiceOverride = { throwingA11y }
        val fallback = LiveBalGuard.launchActivitySafely(ctx, Intent(Intent.ACTION_VIEW), "Browser")
        assertNotNull(fallback) // Must never crash even when a11y throws.

        val client = GeminiLiveWebRtcClient(
            context = null,
            signalingClient = GeminiLiveWebRtcSignalingClient(OkHttpClient()),
        )
        var capturedError = ""
        client.handleServerEventJson(
            """{"event_type":"error","error":{"code":503,"message":"Backend unavailable"}}""",
            object : GeminiLiveCallbacks {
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
                override fun onFailure(message: String, statusCode: Int?) { capturedError = message }
            },
        )
        assertTrue(capturedError.contains("Backend unavailable"))
        assertFalse(
            GeminiLiveWebRtcProtocol.redactSecrets(
                "Error with key=SECRET123 and tok=EPHEM456",
                apiKey = "SECRET123",
                authToken = "EPHEM456",
            ).contains("SECRET123"),
        )
    }

    private suspend fun awaitCondition(timeoutMs: Long = 2_000L, predicate: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
        }
    }

    private class FakeLiveTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsTextInput: Boolean,
        override val supportsRawVideoTrack: Boolean,
    ) : GeminiLiveClient(okhttp3.OkHttpClient()) {
        var connectCount = 0
        var lastConfig: LiveSessionConfig? = null
        val callbacksHistory = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connectedFlag = false

        override val isConnected: Boolean
            get() = connectedFlag

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCount += 1
            lastConfig = config
            callbacksHistory.add(callbacks)
            connectedFlag = true
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }

        override fun disconnect() {
            connectedFlag = false
        }

        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeDuplexAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true

        override fun stop() {}
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeCoordinatorHost(
        override val application: Application,
        override val scope: CoroutineScope,
        val settingsFlow: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "live_test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
        override fun cancelRecording() {}
    }

    private class NoOpOverlayController(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }
}
