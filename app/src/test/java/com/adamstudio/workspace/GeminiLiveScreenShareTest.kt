package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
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
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.data.remote.WebRtcSignalingError
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.AccessibilityBridgeStatus
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeminiLiveScreenShareTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onProjectionStoppedBySystem = null
        LiveScreenShareBridge.onStopRequestedFromNotification = null
        LiveScreenShareBridge.onCaptureError = null
        Dispatchers.resetMain()
    }

    @Test
    fun `buildWebSocketUrl converts http and https and rejects blank key`() {
        val official = GeminiLiveProtocol.buildWebSocketUrl(
            "https://generativelanguage.googleapis.com/v1beta",
            "AIzaSyTest+Key=1",
        )
        assertTrue(official.startsWith("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key="))
        assertTrue(official.contains("AIzaSyTest%2BKey%3D1"))

        val local = GeminiLiveProtocol.buildWebSocketUrl("http://localhost:8080/v1/", "secret-key")
        assertTrue(local.startsWith("ws://localhost:8080/ws/"))

        val redacted = GeminiLiveProtocol.redactApiKey("failed connecting to $official", "AIzaSyTest+Key=1")
        assertFalse(redacted.contains("AIzaSyTest+Key=1"))
        assertTrue(redacted.contains("key=***"))

        val threw = runCatching { GeminiLiveProtocol.buildWebSocketUrl("https://generativelanguage.googleapis.com", "  ") }.isFailure
        assertTrue(threw)
    }

    @Test
    fun `buildSetupJson places speechConfig inside generationConfig and transcriptions at setup root`() {
        val raw = GeminiLiveProtocol.buildSetupJson(
            LiveSessionConfig(
                modelId = "models/gemini-live-1",
                voiceName = "Puck",
                systemInstruction = "Halo layar",
            ),
        )
        val root = JSONObject(raw)
        val setup = root.getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        // Critical contract: speechConfig MUST NOT sit directly under setup (WS 1007 error)
        assertFalse(setup.has("speechConfig"))
        assertTrue(setup.has("inputAudioTranscription"))
        val inputLangs = setup.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes")
        assertEquals("id-ID", inputLangs.getString(0))
        assertEquals("en-US", inputLangs.getString(1))
        assertTrue(setup.has("outputAudioTranscription"))
        val genCfg = setup.getJSONObject("generationConfig")
        assertEquals("AUDIO", genCfg.getJSONArray("responseModalities").getString(0))
        assertEquals(
            "Puck",
            genCfg.getJSONObject("speechConfig")
                .getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig")
                .getString("voiceName"),
        )
        assertEquals(
            "Halo layar",
            setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"),
        )
        val realtimeCfg = setup.getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtimeCfg.getString("activityHandling"))
        val vad = realtimeCfg.getJSONObject("automaticActivityDetection")
        assertFalse(vad.getBoolean("disabled"))
        assertEquals(250, vad.getInt("prefixPaddingMs"))
        assertEquals(500, vad.getInt("silenceDurationMs"))
    }

    @Test
    fun `realtime input builders emit official audio and video fields without deprecated mediaChunks`() {
        val audioJson = JSONObject(GeminiLiveProtocol.buildRealtimeAudioJson("AAAA"))
        val audioRealtime = audioJson.getJSONObject("realtimeInput")
        assertFalse(audioRealtime.has("mediaChunks"))
        val audioChunk = audioRealtime.getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audioChunk.getString("mimeType"))
        assertEquals("AAAA", audioChunk.getString("data"))

        val imageJson = JSONObject(GeminiLiveProtocol.buildRealtimeImageJson("BBBB"))
        val imageRealtime = imageJson.getJSONObject("realtimeInput")
        assertFalse(imageRealtime.has("mediaChunks"))
        val imageChunk = imageRealtime.getJSONObject("video")
        assertEquals("image/jpeg", imageChunk.getString("mimeType"))
        assertEquals("BBBB", imageChunk.getString("data"))

        val textJson = JSONObject(GeminiLiveProtocol.buildRealtimeTextJson("Lagi ada apa di layar?"))
        assertEquals("Lagi ada apa di layar?", textJson.getJSONObject("realtimeInput").getString("text"))
    }

    @Test
    fun `parseServerMessage handles setupComplete audio transcriptions interrupt turnComplete goAway and errors`() {
        assertEquals(listOf(LiveServerEvent.SetupComplete), GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}"""))

        val pcmB64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        val events = GeminiLiveProtocol.parseServerMessage(
            """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": {"text": "halo ", "finished": false},
                "outputTranscription": {"text": "Hai!", "finished": true},
                "modelTurn": {
                  "parts": [
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$pcmB64"}},
                    {"text": "hidden thought", "thought": true},
                    {"text": "visible reply"}
                  ]
                },
                "turnComplete": true
              },
              "goAway": {"timeLeft": "30s"}
            }
            """.trimIndent(),
        )

        assertTrue(events.any { it is LiveServerEvent.GoAway && it.timeLeft == "30s" })
        assertTrue(events.contains(LiveServerEvent.Interrupted))
        assertTrue(events.any { it is LiveServerEvent.InputTranscription && it.text == "halo " && !it.finished })
        assertTrue(events.any { it is LiveServerEvent.OutputTranscription && it.text == "Hai!" && it.finished })
        assertTrue(events.any { it is LiveServerEvent.AudioChunk && it.base64Pcm == pcmB64 && it.sampleRateHz == 24_000 })
        assertTrue(events.any { it is LiveServerEvent.TextPart && it.text == "visible reply" })
        assertFalse(events.any { it is LiveServerEvent.TextPart && it.text == "hidden thought" })
        assertTrue(events.contains(LiveServerEvent.TurnComplete))

        val errorEvents = GeminiLiveProtocol.parseServerMessage("""{"error":{"code":403,"message":"API key invalid"}}""")
        assertEquals(1, errorEvents.size)
        assertTrue((errorEvents.first() as LiveServerEvent.Error).message.contains("API key invalid"))

        val badJson = GeminiLiveProtocol.parseServerMessage("{broken")
        assertEquals(1, badJson.size)
        assertTrue(badJson.first() is LiveServerEvent.Error)
    }

    @Test
    fun `legacy AppSettings JSON without live fields deserializes with defaults`() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(AppSettings.serializer(), """{"apiKey":"abc"}""")
        assertEquals(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, decoded.liveModelId)
        assertEquals(LiveModelCatalog.DEFAULT_VOICE_NAME, decoded.liveVoiceName)
        assertTrue(decoded.liveAutoOverlay)
        assertTrue(decoded.liveDeviceControlEnabled)
    }

    @Test
    fun `device control setup tools toolCall parsing and toolResponse contract match BidiGenerateContent`() {
        val withTools = JSONObject(
            GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(enableDeviceControl = true)),
        ).getJSONObject("setup")
        val decls = withTools.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertEquals(LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS, names)
        assertTrue(names.contains("observe_screen"))
        assertTrue(names.contains("tap_node"))
        assertTrue(names.contains("long_press"))
        assertTrue(names.contains("double_tap"))
        assertTrue(names.contains("drag_swipe"))
        assertTrue(names.contains("press_key"))
        assertTrue(names.contains("open_settings"))
        assertTrue(names.contains("set_alarm"))
        assertTrue(names.contains("set_timer"))
        assertTrue(names.contains("dial_number"))
        assertTrue(names.contains("get_device_state"))
        assertTrue(names.contains("media_control"))
        assertTrue(names.contains("adjust_volume"))
        assertTrue(names.contains("set_flashlight"))
        assertTrue(names.contains("clipboard_action"))

        val withoutTools = JSONObject(
            GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(enableDeviceControl = false)),
        ).getJSONObject("setup")
        assertFalse(withoutTools.has("tools"))

        val parsed = GeminiLiveProtocol.parseServerMessage(
            """{"toolCall":{"functionCalls":[{"id":"c1","name":"open_app","args":{"app_name":"YouTube"}}]}}""",
        )
        assertEquals(1, parsed.size)
        val toolEvt = parsed.first() as LiveServerEvent.ToolCall
        assertEquals("c1", toolEvt.calls.first().id)
        assertEquals("open_app", toolEvt.calls.first().name)
        assertTrue(toolEvt.calls.first().argsJson.contains("YouTube"))

        val cancelled = GeminiLiveProtocol.parseServerMessage("""{"toolCallCancellation":{"ids":["c1","c2"]}}""")
        assertEquals(listOf("c1", "c2"), (cancelled.first() as LiveServerEvent.ToolCallCancelled).ids)

        val resp = JSONObject(GeminiLiveProtocol.buildToolResponseJson("c1", "open_app", JSONObject().put("ok", true)))
        assertEquals(1, resp.length())
        val fnResp = resp.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("c1", fnResp.getString("id"))
        assertEquals("open_app", fnResp.getString("name"))
        assertTrue(fnResp.getJSONObject("response").getBoolean("ok"))
    }

    @Test
    fun `device action helpers map coordinates match apps validate urls and fail honestly without accessibility`() = runTest(testDispatcher) {
        assertEquals(0 to 0, LiveDeviceActionExecutor.normalizedToPixel(0.0, 0.0, 1080, 2400))
        assertEquals(540 to 1200, LiveDeviceActionExecutor.normalizedToPixel(500.0, 500.0, 1080, 2400))
        assertEquals(1079 to 2399, LiveDeviceActionExecutor.normalizedToPixel(1400.0, 1200.0, 1080, 2400))
        assertEquals(0 to 0, LiveDeviceActionExecutor.normalizedToPixel(-10.0, -5.0, 1080, 2400))

        val apps = listOf(
            LaunchableAppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
            LaunchableAppInfo("YouTube", "com.google.android.youtube"),
            LaunchableAppInfo("WhatsApp", "com.whatsapp"),
        )
        assertEquals("com.google.android.youtube", LiveDeviceActionExecutor.findBestAppMatch("youtube", apps)?.packageName)
        assertEquals("com.whatsapp", LiveDeviceActionExecutor.findBestAppMatch("whats", apps)?.packageName)
        assertNull(LiveDeviceActionExecutor.findBestAppMatch("nonexistent", apps))

        assertTrue(LiveDeviceActionExecutor.isSafeHttpUrl("https://google.com"))
        assertTrue(LiveDeviceActionExecutor.isSafeHttpUrl("http://example.com"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("javascript:alert(1)"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("file:///etc/passwd"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl(""))

        val executor = LiveDeviceActionExecutor(ApplicationProvider.getApplicationContext<Application>())
        val tapRes = executor.execute("tap_screen", """{"x":500,"y":500}""")
        assertFalse(tapRes.responseJson.getBoolean("ok"))
        assertTrue(tapRes.responseJson.getString("error").contains("Aksesibilitas"))

        val obsRes = executor.execute("observe_screen", "{}")
        assertFalse(obsRes.responseJson.getBoolean("ok"))
        assertTrue(obsRes.responseJson.getString("error").contains("Aksesibilitas"))

        val legacyObsRes = executor.execute("get_screen_elements", "{}")
        assertFalse(legacyObsRes.responseJson.getBoolean("ok"))
        assertTrue(legacyObsRes.responseJson.getString("error").contains("Aksesibilitas"))
    }

    @Test
    fun `observer geometry dedup system validators and auto screenAfter loop behave accurately`() = runTest(testDispatcher) {
        // 1. Overlay skip policy
        assertTrue(
            LiveDeviceControlService.shouldSkipOverlayWindow(
                windowPackage = "com.adamstudio.workspace",
                ownPackage = "com.adamstudio.workspace",
                windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                isFocused = false,
                isActive = false,
                totalWindows = 2,
            ),
        )
        assertTrue(
            LiveDeviceControlService.shouldSkipOverlayWindow(
                windowPackage = "com.adamstudio.workspace",
                ownPackage = "com.adamstudio.workspace",
                windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM,
                isFocused = false,
                isActive = false,
                totalWindows = 3,
            ),
        )
        assertFalse(
            LiveDeviceControlService.shouldSkipOverlayWindow(
                windowPackage = "com.adamstudio.workspace",
                ownPackage = "com.adamstudio.workspace",
                windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                isFocused = true,
                isActive = true,
                totalWindows = 2,
            ),
        )

        // 2. Dedup merges nested duplicate nodes in same coarse bucket
        val k1 = LiveDeviceControlService.buildDedupKey("Cari", "", "", "search_btn", 500, 100, editable = false, scrollable = false)
        val k2 = LiveDeviceControlService.buildDedupKey("cari", "", "", "search_btn", 503, 101, editable = false, scrollable = false)
        assertEquals(k1, k2)

        // 3. Swipe coords scale properly with amount
        val small = LiveDeviceControlService.computeSwipeCoords("down", "small", 1000, 2000)!!
        val large = LiveDeviceControlService.computeSwipeCoords("down", "large", 1000, 2000)!!
        assertTrue((large[1] - large[3]) > (small[1] - small[3]))
        assertNull(LiveDeviceControlService.computeSwipeCoords("diagonal", "medium", 1000, 2000))

        // 4. System validators
        assertEquals(android.provider.Settings.ACTION_WIFI_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("wifi"))
        assertEquals(android.provider.Settings.ACTION_DISPLAY_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("layar"))
        assertNull(LiveDeviceSystemTools.resolveSettingsAction("secret_hidden_page"))
        assertEquals("+6281234567890", LiveDeviceSystemTools.sanitizePhoneNumber("+62 812-3456-7890"))
        assertNull(LiveDeviceSystemTools.sanitizePhoneNumber("tel:javascript:1"))
        assertNull(LiveDeviceSystemTools.sanitizePhoneNumber("12"))

        // 5. Validation errors for malformed parameters + honest failures
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val settled = mutableListOf<Long>()
        var frameRequests = 0
        val fakeSnapshot = JSONObject()
            .put("ok", true)
            .put("package", "com.android.chrome")
            .put("keyboardOpen", false)
            .put("elementCount", 1)
            .put("elements", org.json.JSONArray().put(JSONObject().put("index", 0).put("text", "OK")))
        val executor = LiveDeviceActionExecutor(
            context = ctx,
            settleDelayFn = { ms -> settled.add(ms) },
            onRequestImmediateFrame = { frameRequests += 1 },
            screenSnapshotProvider = { fakeSnapshot },
        )

        assertFalse(executor.execute("tap_node", "{}").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("drag_swipe", """{"start_x":10}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("set_alarm", """{"hour":25,"minute":10}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("set_timer", """{"seconds":0}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("dial_number", """{"phone_number":"abc"}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("open_settings", """{"page":"invalid"}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("media_control", """{"action":"explode"}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("adjust_volume", """{"stream":"unknown","action":"up"}""").responseJson.getBoolean("ok"))
        assertFalse(executor.execute("clipboard_action", """{"action":"unknown"}""").responseJson.getBoolean("ok"))
        assertEquals(0, frameRequests)

        // 6. Wait triggers immediate frame capture
        val waitRes = executor.execute("wait_ms", """{"ms":450}""")
        assertTrue(waitRes.responseJson.getBoolean("ok"))
        assertEquals(listOf(450L), settled)
        assertEquals(1, frameRequests)

        // 7. Read-only get_device_state does NOT trigger settle delay or screenAfter
        val stateRes = executor.execute("get_device_state", "{}")
        assertTrue(stateRes.responseJson.getBoolean("ok"))
        assertFalse(stateRes.responseJson.has("screenAfter"))
        assertEquals(1, frameRequests)

        // 8. Mutating clipboard write returns ok cleanly
        val clipWrite = executor.execute("clipboard_action", """{"action":"write","text":"halo live"}""")
        assertTrue(clipWrite.responseJson.getBoolean("ok"))
        val clipRead = executor.execute("clipboard_action", """{"action":"read"}""")
        assertEquals("halo live", clipRead.responseJson.getString("text"))

        // 9. Mutating open_url triggers settle delay + immediate frame + screenAfter injection
        val urlRes = executor.execute("open_url", """{"url":"https://example.com"}""")
        assertTrue(urlRes.responseJson.getBoolean("ok"))
        assertEquals(450L, settled.last())
        assertEquals(2, frameRequests)
        assertTrue(urlRes.responseJson.has("screenAfter"))
        assertEquals("com.android.chrome", urlRes.responseJson.getJSONObject("screenAfter").getString("package"))
        assertEquals("real_display_0_1000", urlRes.responseJson.getJSONObject("screenAfter").getString("coordinateSpace"))

        // 10. Settle delay mapping check
        assertEquals(450L, LiveDeviceActionExecutor.settleDelayForAction("open_app"))
        assertEquals(180L, LiveDeviceActionExecutor.settleDelayForAction("tap_node"))
        assertEquals(240L, LiveDeviceActionExecutor.settleDelayForAction("swipe_scroll"))
        assertEquals(260L, LiveDeviceActionExecutor.settleDelayForAction("global_action"))
        assertEquals(0L, LiveDeviceActionExecutor.settleDelayForAction("observe_screen"))
        assertEquals(0L, LiveDeviceActionExecutor.settleDelayForAction("get_device_state"))
    }

    @Test
    fun `real display coordinate round-trip stale tap guard and app aliases prevent TikTok-style misclicks`() {
        // 1. Symmetric round-trip across real 1080x2400 display including bottom nav bar (y=2280).
        val realW = 1080
        val realH = 2400
        val samplePixels = listOf(540 to 120, 540 to 1200, 108 to 2280, 972 to 2280, 540 to 2340)
        for ((origX, origY) in samplePixels) {
            val (nx, ny) = LiveDisplayGeometry.pixelToNormalizedRounded(origX, origY, realW, realH)
            val (backX, backY) = LiveDeviceActionExecutor.normalizedToPixel(nx.toDouble(), ny.toDouble(), realW, realH)
            assertTrue("X drift too large: $origX -> $backX", kotlin.math.abs(origX - backX) <= 2)
            assertTrue("Y drift too large: $origY -> $backY", kotlin.math.abs(origY - backY) <= 2)
        }

        // 2. Stale snapshot guard blocks taps when foreground app or screen orientation changed.
        val tiktokPostSnapshot = IndexedScreenNode(
            index = 4,
            text = "Post",
            desc = "Posting",
            hint = "",
            viewId = "post_btn",
            className = "Button",
            packageName = "com.zhiliaoapp.musically",
            windowType = "app",
            rect = android.graphics.Rect(420, 2100, 660, 2240),
            xNorm = 500,
            yNorm = 904,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        assertFalse(LiveDeviceControlService.isSnapshotStale(tiktokPostSnapshot, "com.zhiliaoapp.musically", 1080, 2400))
        assertTrue(LiveDeviceControlService.isSnapshotStale(tiktokPostSnapshot, "com.instagram.android", 1080, 2400))
        assertTrue(LiveDeviceControlService.isSnapshotStale(tiktokPostSnapshot, "com.zhiliaoapp.musically", 2400, 1080))

        // 3. IME keyboard snapshot allowed even while underlying app package differs.
        val imeSnapshot = tiktokPostSnapshot.copy(windowType = "ime", packageName = "com.google.android.inputmethod.latin")
        assertFalse(LiveDeviceControlService.isSnapshotStale(imeSnapshot, "com.instagram.android", 1080, 2400))

        // 4. App alias & compact matching resolves popular Indonesian shortcuts without tapping screen.
        val apps = listOf(
            LaunchableAppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
            LaunchableAppInfo("YouTube", "com.google.android.youtube"),
            LaunchableAppInfo("Instagram", "com.instagram.android"),
            LaunchableAppInfo("WhatsApp", "com.whatsapp"),
            LaunchableAppInfo("TikTok", "com.zhiliaoapp.musically"),
            LaunchableAppInfo("Settings", "com.android.settings"),
            LaunchableAppInfo("Camera", "com.android.camera"),
        )
        assertEquals("com.instagram.android", LiveDeviceActionExecutor.findBestAppMatch("ig", apps)?.packageName)
        assertEquals("com.whatsapp", LiveDeviceActionExecutor.findBestAppMatch("wa", apps)?.packageName)
        assertEquals("com.google.android.youtube", LiveDeviceActionExecutor.findBestAppMatch("yt", apps)?.packageName)
        assertEquals("com.zhiliaoapp.musically", LiveDeviceActionExecutor.findBestAppMatch("tt", apps)?.packageName)
        assertEquals("com.zhiliaoapp.musically", LiveDeviceActionExecutor.findBestAppMatch("tik tok", apps)?.packageName)
        assertEquals("com.android.settings", LiveDeviceActionExecutor.findBestAppMatch("pengaturan", apps)?.packageName)
        assertEquals("com.android.camera", LiveDeviceActionExecutor.findBestAppMatch("kamera", apps)?.packageName)

        // 5. System instruction explicitly enforces open_app before touching coordinates.
        assertTrue(LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("open_app(app_name)"))
        assertTrue(LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("real_display_0_1000"))
        assertEquals(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION, LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION)
    }

    @Test
    fun `live harness matcher handles TikTok dynamic counters bilingual synonyms and full-screen penalty`() {
        // 1. Dynamic counter normalization handles ticking likes/comments, K/M, multi-comma, and Indonesian rb/jt.
        assertEquals(
            LiveElementMatcher.normalizeDynamicText("Read or add comments. 1,234 comments"),
            LiveElementMatcher.normalizeDynamicText("Read or add comments. 1,235 comments"),
        )
        assertEquals(
            LiveElementMatcher.normalizeDynamicText("1,234,567 likes"),
            LiveElementMatcher.normalizeDynamicText("12.5K likes"),
        )
        assertEquals("komentar", LiveElementMatcher.normalizeDynamicText("3,4 rb komentar"))

        // 2. Snapshot identity survives ticking counters on playing video but rejects unrelated Post button.
        val commentNode = IndexedScreenNode(
            index = 7,
            text = "1,234",
            desc = "Read or add comments. 1,234 comments",
            hint = "",
            viewId = "comment_btn",
            className = "ImageView",
            packageName = "com.zhiliaoapp.musically",
            windowType = "app",
            rect = android.graphics.Rect(940, 1480, 1060, 1600),
            xNorm = 926,
            yNorm = 642,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        assertTrue(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = commentNode,
                liveText = "1,235",
                liveDesc = "Read or add comments. 1,235 comments",
                liveViewId = "com.zhiliaoapp.musically:id/comment_btn",
            ),
        )
        assertFalse(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = commentNode,
                liveText = "Post",
                liveDesc = "Post video",
                liveViewId = "com.zhiliaoapp.musically:id/post_btn",
            ),
        )

        // 3. Bilingual query ("komentar") matches English TikTok comment button even when label is numeric.
        val btnScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "1,234",
            desc = "Read or add comments. 1,234 comments",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/comment_btn",
            clickable = true,
            editable = false,
            rect = android.graphics.Rect(940, 1480, 1060, 1600),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Expected strong score for comment button, got $btnScore", btnScore >= 80)

        // 4. Full-screen video player wrapper is heavily penalized compared to the actual button.
        val fullScreenWrapperScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "",
            desc = "Read or add comments",
            hint = "",
            viewId = "player_container",
            clickable = true,
            editable = false,
            rect = android.graphics.Rect(0, 0, 1080, 2200),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Button ($btnScore) must outrank full-screen wrapper ($fullScreenWrapperScore)", btnScore > fullScreenWrapperScore)

        // 5. Auto-re-observe recovery picks refreshed comment node index and returns null for unrelated screens.
        val refreshedNodes = listOf(
            commentNode.copy(index = 0, text = "Like", desc = "Like video", viewId = "like_btn", rect = android.graphics.Rect(940, 1300, 1060, 1420)),
            commentNode.copy(index = 12, text = "1,239", desc = "Read or add comments. 1,239 comments", viewId = "comment_btn"),
        )
        assertEquals(12, LiveElementMatcher.findBestRecoveryNodeIndex("komentar", refreshedNodes))
        assertNull(LiveElementMatcher.findBestRecoveryNodeIndex("pengaturan wifi", refreshedNodes))
    }

    @Test
    fun `tiktok playing video komentar query never collides with profile create caption or fullscreen player`() {
        // 1. Regression repro: "komentar"/"comment"/"home"/"camera" MUST NOT expand to "me"/"profile",
        // and "Read or add comments" MUST NOT expand to "add"/"create".
        val forbiddenForComment = setOf("profil", "profile", "akun", "account", "saya", "me", "my profile", "tambah", "add", "create", "buat", "plus")
        for (q in listOf("komentar", "komen", "comment", "comments", "Read or add comments. 1,234 comments", "Baca atau tambahkan komentar")) {
            val expanded = LiveElementMatcher.expandQueryTerms(q)
            val leaked = expanded.intersect(forbiddenForComment)
            assertTrue("Query '$q' leaked unrelated terms: $leaked", leaked.isEmpty())
        }
        assertFalse(LiveElementMatcher.expandQueryTerms("home").contains("profile"))
        assertFalse(LiveElementMatcher.expandQueryTerms("camera").contains("profile"))
        assertTrue(LiveElementMatcher.expandQueryTerms("profil").contains("profile"))
        assertTrue(LiveElementMatcher.expandQueryTerms("tambah").contains("create"))

        // 2. Real TikTok playing-video screen nodes: Comment button MUST win cleanly; Profile & Create score 0.
        val screenW = 1080
        val screenH = 2400
        val commentRect = android.graphics.Rect(940, 1480, 1060, 1600)
        val profileRect = android.graphics.Rect(864, 2180, 1080, 2350)
        val createRect = android.graphics.Rect(460, 2180, 620, 2350)
        val captionRect = android.graphics.Rect(24, 1800, 820, 2050)
        val playerRect = android.graphics.Rect(0, 0, 1080, 2200)

        val commentScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "1,234",
            desc = "Read or add comments. 1,234 comments",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/c4x",
            clickable = true,
            editable = false,
            rect = commentRect,
            screenW = screenW,
            screenH = screenH,
        )
        val profileScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "Profile",
            desc = "Profile",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/profile_tab",
            clickable = true,
            editable = false,
            rect = profileRect,
            screenW = screenW,
            screenH = screenH,
        )
        val createScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "+",
            desc = "Create",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/create_btn",
            clickable = true,
            editable = false,
            rect = createRect,
            screenW = screenW,
            screenH = screenH,
        )
        val captionScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "Jangan lupa komen dan follow ya guys untuk part 2!",
            desc = "",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/desc",
            clickable = true,
            editable = false,
            rect = captionRect,
            screenW = screenW,
            screenH = screenH,
        )
        val playerScore = LiveElementMatcher.scoreCandidate(
            query = "komentar",
            text = "",
            desc = "Read or add comments",
            hint = "",
            viewId = "com.zhiliaoapp.musically:id/player_view",
            clickable = true,
            editable = false,
            rect = playerRect,
            screenW = screenW,
            screenH = screenH,
        )

        assertEquals("Profile tab must score 0 for 'komentar'", 0, profileScore)
        assertEquals("Create button must score 0 for 'komentar'", 0, createScore)
        assertTrue("Comment ($commentScore) must strongly beat caption ($captionScore)", commentScore > captionScore + 20)
        assertTrue("Comment ($commentScore) must strongly beat full-screen player ($playerScore)", commentScore > playerScore + 40)

        // 3. Contradictory semantic labels sharing an obfuscated TikTok viewId must NOT match.
        val snap = IndexedScreenNode(
            index = 3,
            text = "1,234",
            desc = "Read or add comments. 1,234 comments",
            hint = "",
            viewId = "c4x",
            className = "ImageView",
            packageName = "com.zhiliaoapp.musically",
            windowType = "app",
            rect = commentRect,
            xNorm = 926,
            yNorm = 642,
            observedScreenW = screenW,
            observedScreenH = screenH,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        assertFalse(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = snap,
                liveText = "Profile",
                liveDesc = "My Profile",
                liveViewId = "com.zhiliaoapp.musically:id/c4x",
            ),
        )
        assertTrue(
            LiveElementMatcher.matchesSnapshotIdentity(
                snapshot = snap,
                liveText = "1,240",
                liveDesc = "Read or add comments. 1,240 comments",
                liveViewId = "com.zhiliaoapp.musically:id/c4x",
            ),
        )

        // 4. Ancestor ACTION_CLICK guard blocks climbing into full-screen video player surface (prevents pausing video).
        assertFalse(LiveGeometryGuard.shouldClimbToParentForClick(playerRect, screenW, screenH))
        assertFalse(LiveGeometryGuard.shouldClimbToParentForClick(android.graphics.Rect(0, 0, 0, 0), screenW, screenH))
        assertTrue(LiveGeometryGuard.shouldClimbToParentForClick(commentRect, screenW, screenH))

        // 5. Recovery skips full-screen wrapper and prefers the smaller exact Comment button over a wider parent wrapper.
        val nodes = listOf(
            snap.copy(index = 0, text = "Profile", desc = "Profile", viewId = "profile_tab", rect = profileRect),
            snap.copy(index = 1, text = "", desc = "Read or add comments", viewId = "player", rect = playerRect),
            snap.copy(index = 2, text = "", desc = "Read or add comments. 1,235 comments", viewId = "rail_box", rect = android.graphics.Rect(880, 1400, 1080, 1700)),
            snap.copy(index = 9, text = "1,235", desc = "Read or add comments. 1,235 comments", viewId = "c4x", rect = commentRect),
        )
        assertEquals(
            9,
            LiveElementMatcher.findBestRecoveryNodeIndex(
                targetQuery = "Read or add comments. 1,234 comments",
                nodes = nodes,
                preferredViewId = "c4x",
            ),
        )
        // Without preferredViewId, smaller exact icon rect (#9) still beats wider wrapper (#2).
        assertEquals(
            9,
            LiveElementMatcher.findBestRecoveryNodeIndex(
                targetQuery = "komentar",
                nodes = nodes.map { it.copy(viewId = "") },
            ),
        )
    }

    @Test
    fun `in-app settings context guard keeps TikTok and WhatsApp settings inside active app while allowing explicit system settings`() = runTest(testDispatcher) {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var currentFg = "com.zhiliaoapp.musically"
        val launcherPkgs = setOf("com.google.android.apps.nexuslauncher")
        val openedApps = mutableListOf<String>()

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
                snapshotProvider = {
                    JSONObject()
                        .put("ok", true)
                        .put("package", currentFg)
                        .put("keyboardOpen", false)
                        .put("elementCount", 2)
                        .put(
                            "elements",
                            org.json.JSONArray()
                                .put(JSONObject().put("index", 0).put("text", "Profile"))
                                .put(JSONObject().put("index", 1).put("desc", "Menu")),
                        )
                },
                foregroundPackageProvider = { currentFg },
                launcherPackagesProvider = { launcherPkgs },
            ),
            openAppHandler = { app ->
                openedApps.add(app)
                LiveActionExecutionResult(
                    summaryLabel = "Membuka $app",
                    responseJson = JSONObject().put("ok", true).put("appName", app),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("0 app", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("URL", JSONObject().put("ok", true)) },
        )

        // 1. Inside TikTok: ambiguous open_settings("main") and open_app("setting"/"pengaturan") MUST be blocked with guidance + screenAfter.
        val tiktokSysBlock = orchestrator.executeStep("open_settings", """{"page":"main"}""").result.responseJson
        assertFalse(tiktokSysBlock.getBoolean("ok"))
        assertTrue(tiktokSysBlock.getBoolean("blockedByContext"))
        assertEquals("com.zhiliaoapp.musically", tiktokSysBlock.getString("foregroundPackage"))
        assertTrue(tiktokSysBlock.getString("error").contains("TikTok"))
        assertEquals("com.zhiliaoapp.musically", tiktokSysBlock.getJSONObject("screenAfter").getString("package"))

        val tiktokAppBlock = orchestrator.executeStep("open_app", """{"app_name":"setting"}""").result.responseJson
        assertFalse(tiktokAppBlock.getBoolean("ok"))
        assertTrue(tiktokAppBlock.getBoolean("blockedByContext"))
        assertTrue(openedApps.isEmpty())

        // 2. Inside WhatsApp: ambiguous open_settings("") and open_app("pengaturan") MUST be blocked with WhatsApp guidance.
        currentFg = "com.whatsapp"
        val waBlock = orchestrator.executeStep("open_settings", """{"page":""}""").result.responseJson
        assertFalse(waBlock.getBoolean("ok"))
        assertTrue(waBlock.getBoolean("blockedByContext"))
        assertTrue(waBlock.getString("error").contains("WhatsApp"))

        val waAppBlock = orchestrator.executeStep("open_app", """{"app_name":"pengaturan"}""").result.responseJson
        assertFalse(waAppBlock.getBoolean("ok"))
        assertTrue(waAppBlock.getBoolean("blockedByContext"))
        assertTrue(openedApps.isEmpty())

        // 3. Explicit system settings inside WhatsApp/TikTok MUST still be allowed immediately!
        val explicitApp = orchestrator.executeStep("open_app", """{"app_name":"pengaturan","is_system_explicit":true}""").result.responseJson
        assertTrue(explicitApp.getBoolean("ok"))
        assertEquals(listOf("pengaturan"), openedApps)

        val wifiRes = orchestrator.executeStep("open_settings", """{"page":"wifi"}""").result.responseJson
        assertFalse(wifiRes.optBoolean("blockedByContext", false))

        val explicitMain = orchestrator.executeStep("open_settings", """{"page":"main","is_system_explicit":true}""").result.responseJson
        assertFalse(explicitMain.optBoolean("blockedByContext", false))

        // 4. Switching to another real app inside TikTok is never blocked.
        currentFg = "com.zhiliaoapp.musically"
        val switchToWa = orchestrator.executeStep("open_app", """{"app_name":"WhatsApp"}""").result.responseJson
        assertTrue(switchToWa.getBoolean("ok"))
        assertEquals("WhatsApp", openedApps.last())

        // 5. On Launcher / Adam Studio / Android Settings, open_app("settings") & open_settings("main") are never blocked.
        for (nonThirdParty in listOf("com.google.android.apps.nexuslauncher", ctx.packageName, "com.android.settings", "")) {
            assertFalse(
                "Expected $nonThirdParty not to be treated as third-party app",
                LiveHarnessOrchestrator.isThirdPartyForegroundApp(nonThirdParty, ctx.packageName, launcherPkgs),
            )
        }
        currentFg = "com.google.android.apps.nexuslauncher"
        val homeSettings = orchestrator.executeStep("open_app", """{"app_name":"settings"}""").result.responseJson
        assertTrue(homeSettings.getBoolean("ok"))

        // 6. Matcher cleanly distinguishes Settings/Setelan from generic More options buttons.
        val settingsItemScore = LiveElementMatcher.scoreCandidate(
            query = "setting",
            text = "Settings and privacy",
            desc = "",
            hint = "",
            viewId = "settings_row",
            clickable = true,
            editable = false,
            rect = android.graphics.Rect(40, 1200, 1000, 1340),
            screenW = 1080,
            screenH = 2400,
        )
        val waSetelanScore = LiveElementMatcher.scoreCandidate(
            query = "setting",
            text = "Setelan",
            desc = "",
            hint = "",
            viewId = "menuitem_settings",
            clickable = true,
            editable = false,
            rect = android.graphics.Rect(500, 400, 1040, 520),
            screenW = 1080,
            screenH = 2400,
        )
        val moreBtnScore = LiveElementMatcher.scoreCandidate(
            query = "setting",
            text = "",
            desc = "More options",
            hint = "",
            viewId = "more_btn",
            clickable = true,
            editable = false,
            rect = android.graphics.Rect(940, 100, 1060, 220),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Expected strong score for TikTok Settings and privacy, got $settingsItemScore", settingsItemScore >= 90)
        assertTrue("Expected strong score for WhatsApp Setelan, got $waSetelanScore", waSetelanScore >= 90)
        assertEquals("Generic More options must not collide with 'setting'", 0, moreBtnScore)

        // 7. Prompt & schema expose in-app context rule and is_system_explicit parameter.
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("KONTEKS APLIKASI AKTIF"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("is_system_explicit"))
        val openSettingsDecl = LiveToolRegistry.resolve("open_settings")!!.toFunctionDeclarationJson()
        assertTrue(openSettingsDecl.getJSONObject("parameters").getJSONObject("properties").has("is_system_explicit"))
        val openAppDecl = LiveToolRegistry.resolve("open_app")!!.toFunctionDeclarationJson()
        assertTrue(openAppDecl.getJSONObject("parameters").getJSONObject("properties").has("is_system_explicit"))
    }

    @Test
    fun `live harness registry prompt geometry guard and orchestrator stay strictly aligned`() = runTest(testDispatcher) {
        // 1. Registry parity with protocol JSON and canonical set.
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS)
        assertEquals("observe_screen", LiveToolRegistry.resolve("get_screen_elements")?.name)
        assertNull(LiveToolRegistry.resolve("does_not_exist"))

        val decls = GeminiLiveProtocol.buildDeviceControlToolsJson()
            .getJSONObject(0)
            .getJSONArray("functionDeclarations")
        assertEquals(LiveToolRegistry.DESCRIPTORS.size, decls.length())

        // 2. Prompt enforces immediate zero-confirmation execution without legacy verbal-confirmation phrasing.
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("TANPA KONFIRMASI"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("open_app(app_name)"))
        assertFalse(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("minta konfirmasi lisan"))

        // 3. Geometry guard checks.
        assertTrue(LiveGeometryGuard.isFullScreenContainer(android.graphics.Rect(0, 0, 1080, 2200), 1080, 2400))
        assertFalse(LiveGeometryGuard.isFullScreenContainer(android.graphics.Rect(940, 1480, 1060, 1600), 1080, 2400))
        assertTrue(LiveGeometryGuard.isWithinTolerance(100, 200, 105, 205, maxManhattanPx = 12))
        assertFalse(LiveGeometryGuard.isWithinTolerance(100, 200, 130, 200, maxManhattanPx = 12))
        assertEquals("tiktok", LiveGeometryGuard.compactKey("Tik-Tok ."))

        // 4. Direct orchestrator dispatch checks (alias, unknown tool, wait_ms clamp, app switch settle + screenAfter).
        val delays = mutableListOf<Long>()
        var frames = 0
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ApplicationProvider.getApplicationContext<Application>(),
                accessibilityProvider = { null },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = { frames += 1 },
                snapshotProvider = {
                    JSONObject()
                        .put("ok", true)
                        .put("package", "com.zhiliaoapp.musically")
                        .put("keyboardOpen", false)
                        .put("elementCount", 1)
                },
            ),
            openAppHandler = { app ->
                LiveActionExecutionResult(
                    summaryLabel = "Membuka $app",
                    responseJson = JSONObject().put("ok", true).put("appName", app).put("packageName", "com.zhiliaoapp.musically"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("0 app", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("URL", JSONObject().put("ok", true)) },
        )

        val unknown = orchestrator.executeStep("magic_tool", "{}")
        assertFalse(unknown.result.responseJson.getBoolean("ok"))

        val aliasMissing = orchestrator.executeStep("get_screen_elements", "{}")
        assertFalse(aliasMissing.result.responseJson.getBoolean("ok"))
        assertTrue(aliasMissing.result.responseJson.getString("error").contains("Aksesibilitas"))

        val clampedWait = orchestrator.executeStep("wait_ms", """{"ms":99999}""")
        assertTrue(clampedWait.result.responseJson.getBoolean("ok"))
        assertEquals(3_000L, clampedWait.result.responseJson.getLong("waitedMs"))
        assertEquals(1, frames)

        val openTikTok = orchestrator.executeStep("open_app", """{"app_name":"TikTok"}""")
        assertTrue(openTikTok.result.responseJson.getBoolean("ok"))
        assertEquals(450L, delays.last())
        assertEquals(2, frames)
        assertEquals("com.zhiliaoapp.musically", openTikTok.result.responseJson.getJSONObject("screenAfter").getString("package"))
    }

    @Test
    fun `accessibility bridge distinguishes disabled unbound-zombie and full or short component names`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val expected = android.content.ComponentName(ctx.packageName, LiveDeviceControlService::class.java.name)
        val fullName = "${ctx.packageName}/${LiveDeviceControlService::class.java.name}"
        val samePkgExpected = android.content.ComponentName(
            "com.adamstudio.workspace",
            "com.adamstudio.workspace.service.LiveDeviceControlService",
        )
        val samePkgShort = "com.adamstudio.workspace/.service.LiveDeviceControlService"

        // 1. Matches both full component name (debug/custom applicationId) and shortened `.Class` form (matching package).
        assertTrue(LiveDeviceControlBridge.matchesEnabledServicesString(fullName, expected))
        assertTrue(LiveDeviceControlBridge.matchesEnabledServicesString("com.other.app/.Svc:$fullName", expected))
        assertTrue(LiveDeviceControlBridge.matchesEnabledServicesString(samePkgShort, samePkgExpected))
        assertFalse(LiveDeviceControlBridge.matchesEnabledServicesString("", expected))
        assertFalse(LiveDeviceControlBridge.matchesEnabledServicesString("com.other.app/.Svc", expected))

        // 2. When setting is empty and service is unbound -> DISABLED
        android.provider.Settings.Secure.putString(
            ctx.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
        assertEquals(AccessibilityBridgeStatus.DISABLED, LiveDeviceControlBridge.getAccessibilityStatus(ctx))
        assertFalse(LiveDeviceControlBridge.isAccessibilityEnabled(ctx))

        // 3. When OS toggle looks ON but service instance is null -> ENABLED_BUT_DISCONNECTED (honest false!)
        android.provider.Settings.Secure.putString(
            ctx.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            fullName,
        )
        assertTrue(LiveDeviceControlBridge.isAccessibilitySettingEnabled(ctx))
        assertEquals(AccessibilityBridgeStatus.ENABLED_BUT_DISCONNECTED, LiveDeviceControlBridge.getAccessibilityStatus(ctx))
        assertFalse(LiveDeviceControlBridge.isAccessibilityEnabled(ctx))
    }

    @Test
    fun `calculateScaledSize preserves aspect ratio with even bounds`() {
        val portrait = LiveScreenFrameEncoder.calculateScaledSize(1080, 2400, 1024)
        assertEquals(1024, portrait.height)
        assertTrue(portrait.width % 2 == 0)
        assertTrue(portrait.width in 456..464)

        val landscape = LiveScreenFrameEncoder.calculateScaledSize(1920, 1080, 1024)
        assertEquals(1024, landscape.width)
        assertEquals(576, landscape.height)

        val small = LiveScreenFrameEncoder.calculateScaledSize(401, 701, 1024)
        assertEquals(402, small.width)
        assertEquals(702, small.height)
    }

    @Test
    fun `coordinator fails honestly when api key missing and cleans up stale state after retry`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "", liveModelId = "gemini-live-1"))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        var voiceServiceStarted = 0
        var stopAllCalled = 0

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            startServiceVoiceOnly = { voiceServiceStarted += 1 },
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = { stopAllCalled += 1 },
        )

        // 1. Missing API key -> honest ERROR
        coordinator.startLiveSession()
        advanceUntilIdle()
        assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
        assertNotNull(coordinator.uiState.value.errorMessage)
        assertEquals(0, fakeClient.connectCalls.size)

        // 2. Add two keys: first fails with 403, second succeeds!
        host.settingsFlow.value = AppSettings(apiKey = "bad_key_1\ngood_key_2", liveModelId = "gemini-live-1")
        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        assertEquals(1, fakeClient.connectCalls.size)
        assertEquals("bad_key_1", fakeClient.connectCalls[0])

        fakeClient.lastCallbacks?.onFailure("API key invalid", statusCode = 403)
        runCurrent()
        assertEquals(2, fakeClient.connectCalls.size)
        assertEquals("good_key_2", fakeClient.connectCalls[1])

        fakeClient.markConnectedAndSetupComplete()
        runCurrent()
        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertNull(coordinator.uiState.value.errorMessage)
        assertEquals(1, voiceServiceStarted)

        // 3. Stream mic audio + screen frame + barge-in interrupt + transcripts
        fakeAudio.emitMic(byteArrayOf(1, 2, 3, 4))
        assertEquals(true, LiveScreenShareBridge.onFrameEncoded?.invoke(byteArrayOf(5, 6, 7, 8)))
        fakeClient.lastCallbacks?.onInputTranscription("baca ", false)
        fakeClient.lastCallbacks?.onInputTranscription("layar ini", true)
        fakeClient.lastCallbacks?.onOutputTranscription("Oke, ", false)
        fakeClient.lastCallbacks?.onAudioChunk(byteArrayOf(9, 10), 24_000)
        fakeClient.lastCallbacks?.onInterrupted()
        runCurrent()

        assertEquals(1, coordinator.uiState.value.audioChunksSent)
        assertEquals(1, coordinator.uiState.value.framesSent)
        assertEquals(1, coordinator.uiState.value.audioChunksReceived)
        assertEquals(1, fakeAudio.interruptCount)
        assertTrue(coordinator.uiState.value.transcripts.any { it.role == "user" && it.text == "baca layar ini" && it.isFinal })
        assertTrue(coordinator.uiState.value.transcripts.any { it.role == "assistant" && it.text.startsWith("Oke,") && it.isFinal })

        // 4. Mute toggle & text steering
        coordinator.toggleMicMute()
        assertTrue(coordinator.uiState.value.isMicMuted)
        assertTrue(fakeAudio.muted)
        assertTrue(coordinator.sendLiveText("Fokus bagian atas"))
        assertEquals("Fokus bagian atas", fakeClient.sentTexts.last())

        // 5. Stop resets stale flags cleanly
        coordinator.stopLiveSession()
        advanceUntilIdle()
        assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
        assertFalse(coordinator.uiState.value.isMicMuted)
        assertFalse(coordinator.uiState.value.isModelSpeaking)
        assertFalse(coordinator.uiState.value.isScreenSharing)
        assertNull(coordinator.uiState.value.errorMessage)
        assertTrue(stopAllCalled >= 1)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `system projection revoke stops screen share while keeping live voice connected`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "live_key"))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        var screenServiceStarts = 0

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> screenServiceStarts += 1 },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.onMediaProjectionResult(android.app.Activity.RESULT_OK, Intent("mock_projection"))
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        runCurrent()

        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertTrue(coordinator.uiState.value.isScreenSharing)
        assertEquals(1, screenServiceStarts)

        LiveScreenShareBridge.onProjectionStoppedBySystem?.invoke()
        runCurrent()
        assertFalse(coordinator.uiState.value.isScreenSharing)
        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertTrue(coordinator.uiState.value.transcripts.any { it.role == "system" && it.text.contains("dihentikan oleh sistem") })

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `screen share with autoOverlay enabled shows overlay returns home and cleans up on stop`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val fakeOverlay = FakeLiveOverlayController(app, overlayAllowed = true)
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "live_key", liveAutoOverlay = true))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        var homeNavCount = 0

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            overlayController = fakeOverlay,
            navigateToHome = { homeNavCount += 1 },
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.openSheet()
        assertTrue(coordinator.sheetOpen.value)

        coordinator.onMediaProjectionResult(android.app.Activity.RESULT_OK, Intent("mock_projection"))
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        runCurrent()

        assertTrue(coordinator.uiState.value.isOverlayVisible)
        assertTrue(fakeOverlay.showing)
        assertFalse(coordinator.sheetOpen.value)
        assertEquals("Speaker", coordinator.uiState.value.audioOutputLabel)

        testDispatcher.scheduler.advanceTimeBy(300L)
        testDispatcher.scheduler.runCurrent()
        assertEquals(1, homeNavCount)

        // Overlay stop action terminates session and hides overlay cleanly
        fakeOverlay.onStopSession?.invoke()
        runCurrent()
        assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
        assertFalse(coordinator.uiState.value.isOverlayVisible)
        assertFalse(fakeOverlay.showing)
        assertEquals("", coordinator.uiState.value.audioOutputLabel)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `screen share with autoOverlay disabled stays in sheet without navigating home`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val fakeOverlay = FakeLiveOverlayController(app, overlayAllowed = true)
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "live_key", liveAutoOverlay = false))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        var homeNavCount = 0

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            overlayController = fakeOverlay,
            navigateToHome = { homeNavCount += 1 },
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.openSheet()
        coordinator.onMediaProjectionResult(android.app.Activity.RESULT_OK, Intent("mock_projection"))
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        testDispatcher.scheduler.advanceTimeBy(500L)
        testDispatcher.scheduler.runCurrent()

        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertTrue(coordinator.sheetOpen.value)
        assertFalse(coordinator.uiState.value.isOverlayVisible)
        assertFalse(fakeOverlay.showing)
        assertEquals(0, homeNavCount)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `coordinator executes toolCall sends matching toolResponse and respects disabled guard`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val fakeOverlay = FakeLiveOverlayController(app, overlayAllowed = true)
        val fakeExecutor = FakeActionExecutor()
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "live_key", liveAutoOverlay = false, liveDeviceControlEnabled = true))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            overlayController = fakeOverlay,
            actionExecutor = fakeExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        runCurrent()

        fakeClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("id_1", "open_app", """{"app_name":"YouTube"}""")))
        awaitCondition { fakeClient.toolResponses.size == 1 }
        runCurrent()
        assertEquals("open_app", fakeExecutor.calls.single().first)
        assertEquals("id_1", fakeClient.toolResponses.single().first)
        assertEquals(true, fakeClient.toolResponses.single().third.getBoolean("ok"))
        assertEquals(1, coordinator.uiState.value.deviceActionsExecuted)
        assertEquals("Membuka YouTube", coordinator.uiState.value.lastDeviceAction)
        assertFalse(coordinator.uiState.value.isExecutingAction)
        assertEquals("com.google.android.youtube", coordinator.uiState.value.foregroundPackage)
        assertTrue(coordinator.uiState.value.transcripts.any { it.role == "action" && it.text == "Membuka YouTube" })

        // Turning off device control blocks execution and sends honest error back
        coordinator.setDeviceControlEnabled(false)
        fakeClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("id_2", "open_app", """{"app_name":"Chrome"}""")))
        awaitCondition { fakeClient.toolResponses.size == 2 }
        runCurrent()
        assertEquals(1, fakeExecutor.calls.size)
        assertEquals("id_2", fakeClient.toolResponses.last().first)
        assertFalse(fakeClient.toolResponses.last().third.getBoolean("ok"))
        assertFalse(coordinator.uiState.value.isExecutingAction)

        coordinator.stopLiveSession()
        runCurrent()
        assertEquals("", coordinator.uiState.value.lastDeviceAction)
        assertEquals("", coordinator.uiState.value.foregroundPackage)
        assertFalse(coordinator.uiState.value.isExecutingAction)

        coordinator.release()
        scope.cancel()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `real LiveDeviceControlService and LiveDeviceActionExecutor handle playing TikTok node tree and in-app settings context end to end`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = org.robolectric.Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = org.robolectric.Shadows.shadowOf(service)
        val mainLooperShadow = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())

        try {
            LiveDeviceControlBridge.setService(service)

            // Build real AccessibilityNodeInfo tree for a playing TikTok video:
            // - Full-screen clickable video player (must NEVER receive ACTION_CLICK when tapping komentar!)
            // - Non-clickable Comment wrapper inside it (forces ancestor guard + fallback gesture tap at exact center)
            // - Long caption mentioning "komen", Profile tab, and Create "+" button
            val playerActions = mutableListOf<Int>()
            val playerRoot = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.zhiliaoapp.musically"
                className = "android.widget.FrameLayout"
                viewIdResourceName = "com.zhiliaoapp.musically:id/player_view"
                isClickable = true
                isVisibleToUser = true
                setBoundsInScreen(android.graphics.Rect(0, 0, 1080, 2200))
            }
            org.robolectric.Shadows.shadowOf(playerRoot).setOnPerformActionListener { action, _ ->
                playerActions.add(action)
                true
            }

            val captionNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.zhiliaoapp.musically"
                className = "android.widget.TextView"
                text = "Jangan lupa komen dan follow ya guys untuk part 2!"
                viewIdResourceName = "com.zhiliaoapp.musically:id/desc"
                isClickable = true
                isVisibleToUser = true
                setBoundsInScreen(android.graphics.Rect(24, 1800, 820, 2050))
            }

            val commentNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.zhiliaoapp.musically"
                className = "android.widget.LinearLayout"
                text = "1,234"
                contentDescription = "Read or add comments. 1,234 comments"
                viewIdResourceName = "com.zhiliaoapp.musically:id/comment_btn"
                isClickable = false
                isVisibleToUser = true
                setBoundsInScreen(android.graphics.Rect(940, 1480, 1060, 1600))
            }

            val profileNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.zhiliaoapp.musically"
                className = "android.widget.TextView"
                text = "Profile"
                contentDescription = "Profile"
                viewIdResourceName = "com.zhiliaoapp.musically:id/profile_tab"
                isClickable = true
                isVisibleToUser = true
                setBoundsInScreen(android.graphics.Rect(864, 2180, 1080, 2350))
            }

            val createNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.zhiliaoapp.musically"
                className = "android.widget.ImageView"
                text = "+"
                contentDescription = "Create"
                viewIdResourceName = "com.zhiliaoapp.musically:id/create_btn"
                isClickable = true
                isVisibleToUser = true
                setBoundsInScreen(android.graphics.Rect(460, 2180, 620, 2350))
            }

            val shadowPlayer = org.robolectric.Shadows.shadowOf(playerRoot)
            shadowPlayer.addChild(captionNode)
            shadowPlayer.addChild(commentNode)
            shadowPlayer.addChild(profileNode)
            shadowPlayer.addChild(createNode)

            shadowSvc.setRootInActiveWindow(playerRoot)

            val executor = LiveDeviceActionExecutor(
                context = app,
                settleDelayFn = {},
                onRequestImmediateFrame = {},
            )

            // 1. observe_screen indexes TikTok buttons and excludes full-screen player ahead of labeled controls
            val observeRes = executor.execute("observe_screen", "{}").responseJson
            assertTrue(observeRes.getBoolean("ok"))
            assertEquals("com.zhiliaoapp.musically", observeRes.getString("package"))
            val elements = observeRes.getJSONArray("elements")
            var commentIndex = -1
            for (i in 0 until elements.length()) {
                val el = elements.getJSONObject(i)
                if (el.optString("viewId") == "comment_btn") {
                    commentIndex = el.getInt("index")
                }
            }
            assertTrue("Expected comment_btn in observed elements", commentIndex >= 0)

            // Helper to execute async gesture-backed tools while completing Robolectric's ShadowAccessibilityService callback
            suspend fun runWithGestureCompletion(block: suspend () -> LiveActionExecutionResult): LiveActionExecutionResult {
                val initialCount = shadowSvc.gesturesDispatched.size
                val deferred = kotlinx.coroutines.CompletableDeferred<LiveActionExecutionResult>()
                val job = kotlinx.coroutines.CoroutineScope(testDispatcher).launch {
                    deferred.complete(block())
                }
                testDispatcher.scheduler.runCurrent()
                mainLooperShadow.idle()
                testDispatcher.scheduler.runCurrent()
                if (shadowSvc.gesturesDispatched.size > initialCount) {
                    val lastDispatch = shadowSvc.gesturesDispatched.last()
                    lastDispatch.callback().onCompleted(lastDispatch.description())
                    mainLooperShadow.idle()
                    testDispatcher.scheduler.runCurrent()
                }
                job.join()
                return deferred.await()
            }

            // 2. tap_element("komentar") MUST tap Comment center (1000, 1540) via gesture and NEVER pause playerRoot
            val tapByText = runWithGestureCompletion {
                executor.execute("tap_element", """{"text":"komentar"}""")
            }
            assertTrue(tapByText.responseJson.getBoolean("ok"))
            assertEquals("gesture_tap_exact", tapByText.responseJson.getString("method"))
            assertTrue(playerActions.isEmpty())
            assertTrue(tapByText.responseJson.has("screenAfter"))
            val firstTapBounds = android.graphics.Rect(940, 1480, 1060, 1600)
            val tapPx = tapByText.responseJson.getInt("px")
            val tapPy = tapByText.responseJson.getInt("py")
            assertTrue("Tap ($tapPx,$tapPy) must land inside comment icon bounds", firstTapBounds.contains(tapPx, tapPy))

            // 3. Simulate live video counter ticking ("1,234" -> "1,299"), then tap_node(commentIndex)
            commentNode.text = "1,299"
            commentNode.contentDescription = "Read or add comments. 1,299 comments"
            val tapByNode = runWithGestureCompletion {
                executor.execute("tap_node", """{"index":$commentIndex}""")
            }
            assertTrue(tapByNode.responseJson.getBoolean("ok"))
            assertEquals("gesture_tap_exact", tapByNode.responseJson.getString("method"))
            assertTrue("Playing video player must NEVER receive ACTION_CLICK", playerActions.isEmpty())

            // 4. Inside active TikTok window, ambiguous open_settings("main") and open_app("setting") are blocked by real service foreground package
            val blockedSettings = executor.execute("open_settings", """{"page":"main"}""").responseJson
            assertFalse(blockedSettings.getBoolean("ok"))
            assertTrue(blockedSettings.getBoolean("blockedByContext"))
            assertEquals("com.zhiliaoapp.musically", blockedSettings.getString("foregroundPackage"))
            assertTrue(blockedSettings.getString("error").contains("TikTok"))
            assertEquals("com.zhiliaoapp.musically", blockedSettings.getJSONObject("screenAfter").getString("package"))

            val blockedApp = executor.execute("open_app", """{"app_name":"setting"}""").responseJson
            assertFalse(blockedApp.getBoolean("ok"))
            assertTrue(blockedApp.getBoolean("blockedByContext"))

            // 5. System page ("wifi") is NOT blocked by context
            val wifiAttempt = executor.execute("open_settings", """{"page":"wifi"}""").responseJson
            assertFalse(wifiAttempt.optBoolean("blockedByContext", false))

            // 6. Unbinding clears bridge cleanly
            service.onUnbind(null)
            assertNull(LiveDeviceControlBridge.activeService)
        } finally {
            LiveDeviceControlBridge.setService(null)
        }
    }

    @Test
    fun `coordinator tracks 3-state accessibility transitions disabled unbound and connected cleanly`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = "live_key"))
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        val fullName = "${app.packageName}/${LiveDeviceControlService::class.java.name}"

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            // 1. Initially disabled
            LiveDeviceControlBridge.setService(null)
            android.provider.Settings.Secure.putString(
                app.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                "",
            )
            assertFalse(coordinator.refreshAccessibilityStatus())
            assertFalse(coordinator.uiState.value.isAccessibilityActive)
            assertFalse(coordinator.uiState.value.isAccessibilitySettingOnButUnbound)

            // 2. OS toggle turned ON while service not bound -> ENABLED_BUT_DISCONNECTED
            android.provider.Settings.Secure.putString(
                app.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                fullName,
            )
            assertFalse(coordinator.refreshAccessibilityStatus())
            assertFalse(coordinator.uiState.value.isAccessibilityActive)
            assertTrue(coordinator.uiState.value.isAccessibilitySettingOnButUnbound)

            // 3. Service connects -> CONNECTED reacts automatically via LiveDeviceControlBridge.isConnected
            val svc = org.robolectric.Robolectric.buildService(LiveDeviceControlService::class.java).create().get()
            LiveDeviceControlBridge.setService(svc)
            runCurrent()
            assertTrue(coordinator.uiState.value.isAccessibilityActive)
            assertFalse(coordinator.uiState.value.isAccessibilitySettingOnButUnbound)

            // 4. OS kills/unbinds service while toggle stays ON -> reverts cleanly to unbound warning state
            LiveDeviceControlBridge.setService(null)
            runCurrent()
            assertFalse(coordinator.uiState.value.isAccessibilityActive)
            assertTrue(coordinator.uiState.value.isAccessibilitySettingOnButUnbound)
        } finally {
            LiveDeviceControlBridge.setService(null)
            android.provider.Settings.Secure.putString(
                app.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                "",
            )
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `interactions api protocol builds valid gemini-live-duplex-1 payloads and parses server events`() {
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-live-duplex-1"))
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("models/gemini-live-duplex-1"))
        assertEquals(LiveProtocolMode.BIDI_GENERATE_CONTENT, LiveModelCatalog.protocolForModel("gemini-live-1"))
        assertFalse(LiveModelCatalog.supportsTextInput("gemini-live-duplex-1"))
        assertTrue(LiveModelCatalog.supportsTextInput("gemini-live-1"))

        val wsUrl = GeminiLiveInteractionsProtocol.buildWebSocketUrl("https://generativelanguage.googleapis.com/v1beta")
        assertEquals("wss://generativelanguage.googleapis.com/v1beta/interactions/live", wsUrl)

        val localUrl = GeminiLiveInteractionsProtocol.buildWebSocketUrl("http://localhost:8080/v1/")
        assertEquals("ws://localhost:8080/v1beta/interactions/live", localUrl)

        val headerRedacted = GeminiLiveProtocol.redactApiKey("""{"x-goog-api-key": "AIzaSecretValue123"}""", "AIzaSecretValue123")
        assertFalse(headerRedacted.contains("AIzaSecretValue123"))
        assertTrue(headerRedacted.contains("***"))

        val createObj = JSONObject(
            GeminiLiveInteractionsProtocol.buildInteractionCreateJson(
                LiveSessionConfig(
                    modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                    voiceName = "Kore",
                    systemInstruction = "Pantau layar",
                    enableDeviceControl = true,
                ),
            ),
        )
        assertEquals("interaction.create", createObj.getString("event_type"))
        assertEquals("gemini-live-duplex-1", createObj.getString("model"))
        assertFalse(createObj.getBoolean("store"))
        assertEquals("Pantau layar", createObj.getString("system_instruction"))
        val genCfg = createObj.getJSONObject("generation_config")
        assertEquals("Kore", genCfg.getJSONArray("speech_config").getJSONObject(0).getString("voice"))
        assertEquals("audio/pcm;rate=16000", genCfg.getJSONObject("audio_config").getString("input_stream"))
        val tools = createObj.getJSONArray("tools")
        assertEquals(53, tools.length())
        val firstTool = tools.getJSONObject(0)
        assertEquals("function", firstTool.getString("type"))
        assertEquals("object", firstTool.getJSONObject("parameters").getString("type"))

        val audioEvt = JSONObject(GeminiLiveInteractionsProtocol.buildAudioAppendJson("AAAA"))
        assertEquals("input.audio.append", audioEvt.getString("event_type"))
        assertEquals("AAAA", audioEvt.getString("data"))

        val videoEvt = JSONObject(GeminiLiveInteractionsProtocol.buildVideoAppendJson("BBBB"))
        assertEquals("input.video.append", videoEvt.getString("event_type"))
        assertEquals("image/jpeg", videoEvt.getString("mime_type"))
        assertEquals("BBBB", videoEvt.getString("data"))

        val okRes = JSONObject(GeminiLiveInteractionsProtocol.buildFunctionResultJson("c1", "open_app", JSONObject().put("ok", true)))
        assertEquals("function_result", okRes.getString("event_type"))
        assertEquals("c1", okRes.getString("call_id"))
        assertFalse(okRes.getBoolean("is_error"))

        val errRes = JSONObject(GeminiLiveInteractionsProtocol.buildFunctionResultJson("c2", "tap_node", JSONObject().put("ok", false)))
        assertTrue(errRes.getBoolean("is_error"))

        assertEquals("interaction.complete", JSONObject(GeminiLiveInteractionsProtocol.buildInteractionCompleteJson()).getString("event_type"))

        assertEquals(listOf(LiveServerEvent.SetupComplete), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"interaction.created"}"""))
        val pcmB64 = Base64.getEncoder().encodeToString(byteArrayOf(5, 6, 7, 8))
        val audioEvents = GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"output.audio.append","mime_type":"audio/pcm;rate=24000","data":"$pcmB64"}""")
        assertEquals(listOf(LiveServerEvent.AudioChunk(pcmB64, 24_000)), audioEvents)
        assertEquals(listOf(LiveServerEvent.InputTranscription("hai ", false)), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"input.transcript.delta","delta":"hai "}"""))
        assertEquals(listOf(LiveServerEvent.InputTranscription("selesai", true)), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"input.transcript.stop","text":"selesai"}"""))
        assertEquals(listOf(LiveServerEvent.OutputTranscription("oke", false)), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"output.transcript.delta","text":"oke"}"""))
        assertEquals(listOf(LiveServerEvent.OutputTranscription("", true)), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"output.transcript.stop"}"""))
        assertEquals(listOf(LiveServerEvent.Interrupted), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"output.interrupted"}"""))
        assertEquals(listOf(LiveServerEvent.TurnComplete), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"output.stop"}"""))

        val fnCallEvents = GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"function_call","call_id":"fc9","name":"tap_node","arguments":{"index":3}}""")
        assertEquals(1, fnCallEvents.size)
        val fc = (fnCallEvents.first() as LiveServerEvent.ToolCall).calls.single()
        assertEquals("fc9", fc.id)
        assertEquals("tap_node", fc.name)
        assertTrue(fc.argsJson.contains("\"index\":3"))

        val wrappedCall = GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"step.delta","delta":{"type":"function_call","id":"fc10","name":"open_app","arguments":"{\"app_name\":\"Chrome\"}"}}""")
        assertEquals("fc10", (wrappedCall.first() as LiveServerEvent.ToolCall).calls.single().id)

        assertEquals(listOf(LiveServerEvent.GoAway("20s")), GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"interaction.requires_reconnection","time_left":"20s"}"""))
        assertTrue(GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"error","error":{"message":"Quota habis"}}""").first() is LiveServerEvent.Error)
        assertTrue(GeminiLiveInteractionsProtocol.parseServerMessage("""{"event_type":"interaction.completed"}""").isEmpty())
    }

    @Test
    fun `low-latency frame gating signature detection default 1024px and queueSize backpressure work accurately`() {
        assertEquals(1024, LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX)
        val scaled = LiveScreenFrameEncoder.calculateScaledSize(1080, 2400, LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX)
        assertEquals(1024, scaled.height)
        assertEquals(0, scaled.width % 2)

        assertTrue(LiveScreenFrameEncoder.shouldSendFrame(1000L, 0L, 450L, 2000L, forced = false, signatureChanged = false))
        assertTrue(LiveScreenFrameEncoder.shouldSendFrame(1050L, 1000L, 450L, 2000L, forced = true, signatureChanged = false))
        assertFalse(LiveScreenFrameEncoder.shouldSendFrame(1200L, 1000L, 450L, 2000L, forced = false, signatureChanged = true))
        assertTrue(LiveScreenFrameEncoder.shouldSendFrame(1500L, 1000L, 450L, 2000L, forced = false, signatureChanged = true))
        assertFalse(LiveScreenFrameEncoder.shouldSendFrame(2500L, 1000L, 450L, 2000L, forced = false, signatureChanged = false))
        assertTrue(LiveScreenFrameEncoder.shouldSendFrame(3000L, 1000L, 450L, 2000L, forced = false, signatureChanged = false))

        val bufA = java.nio.ByteBuffer.allocate(64 * 64 * 4)
        val bufB = java.nio.ByteBuffer.allocate(64 * 64 * 4)
        val sigA1 = LiveScreenFrameEncoder.computeFrameSignature(bufA, 64, 64, 64 * 4, 4)
        val sigA2 = LiveScreenFrameEncoder.computeFrameSignature(bufB, 64, 64, 64 * 4, 4)
        assertEquals(sigA1, sigA2)
        // Change interior pixel (around 10, 10)
        val changedIdx = (10 * 64 + 10) * 4
        bufB.put(changedIdx, 0xF0.toByte())
        val sigB = LiveScreenFrameEncoder.computeFrameSignature(bufB, 64, 64, 64 * 4, 4)
        assertTrue("Expected signature to change after interior pixel update", sigA1 != sigB)

        assertEquals(64L * 1024L, GeminiLiveClient.MAX_VIDEO_QUEUE_BYTES)
        assertTrue(GeminiLiveClient.shouldEnqueueVideoFrame(0L))
        assertTrue(GeminiLiveClient.shouldEnqueueVideoFrame(GeminiLiveClient.MAX_VIDEO_QUEUE_BYTES))
        assertFalse(GeminiLiveClient.shouldEnqueueVideoFrame(GeminiLiveClient.MAX_VIDEO_QUEUE_BYTES + 1L))
        assertTrue(com.adamstudio.workspace.service.LiveScreenShareService.shouldCommitFrameState(true))
        assertFalse(com.adamstudio.workspace.service.LiveScreenShareService.shouldCommitFrameState(false))
    }

    @Test
    fun `category A fixes serialize batched tool calls clear stale projection on missing key and update status on capture error`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val eventsLog = java.util.Collections.synchronizedList(mutableListOf<String>())
        val firstGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val sequentialExecutor = object : LiveDeviceActionExecutor(null) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                eventsLog.add("start:$name")
                if (name == "observe_screen") {
                    firstGate.await()
                }
                eventsLog.add("end:$name")
                return LiveActionExecutionResult(
                    summaryLabel = "Done $name",
                    responseJson = JSONObject().put("ok", true),
                )
            }
        }
        val startedScreenShares = mutableListOf<String>()
        val host = FakeCoordinatorHost(
            app,
            scope,
            AppSettings(
                apiKey = "",
                liveModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                liveAutoOverlay = false,
            ),
        )
        val keyPool = KeyPoolCooldownManager(host.settingsStore)
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            actionExecutor = sequentialExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, cfg -> startedScreenShares.add(cfg.modelId) },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        // Category A.2: missing API key clears pendingProjection so next voice-only start does NOT launch screen share.
        coordinator.onMediaProjectionResult(android.app.Activity.RESULT_OK, Intent("stale_proj"))
        assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
        host.updateSettings(host.settings.value.copy(apiKey = "valid_key"))
        coordinator.startLiveSession(projectionResult = null)
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        runCurrent()
        assertTrue("Stale pendingProjection must be cleared after missing-key failure", startedScreenShares.isEmpty())
        assertTrue("duplex-1 must enable silence-on-mute", fakeAudio.silenceWhenMutedEnabled)

        // duplex-1 rejects mid-session text input honestly without appending transcript.
        val beforeTranscriptCount = coordinator.uiState.value.transcripts.size
        assertFalse(coordinator.sendLiveText("halo"))
        assertEquals(beforeTranscriptCount, coordinator.uiState.value.transcripts.size)

        // Category A.4: onCaptureError while LIVE updates statusMessage honestly.
        LiveScreenShareBridge.onCaptureError?.invoke("Virtual display gagal")
        runCurrent()
        assertEquals("Berbagi layar gagal · sesi suara tetap aktif", coordinator.uiState.value.statusMessage)
        assertFalse(coordinator.uiState.value.isScreenSharing)

        // Category A.1: batched tool calls execute strictly sequentially (second waits for first).
        fakeClient.lastCallbacks?.onToolCalls(
            listOf(
                LiveToolCall("seq_1", "observe_screen", "{}"),
                LiveToolCall("seq_2", "tap_node", """{"index":1}"""),
            ),
        )
        awaitCondition { eventsLog.contains("start:observe_screen") }
        Thread.sleep(50L)
        assertFalse("Second tool call must wait for first tool call to complete", eventsLog.contains("start:tap_node"))
        firstGate.complete(Unit)
        awaitCondition { fakeClient.toolResponses.size == 2 }
        assertEquals(listOf("start:observe_screen", "end:observe_screen", "start:tap_node", "end:tap_node"), eventsLog.toList())

        // Consecutive identical failure messages do not spam duplicate system error bubbles.
        fakeClient.lastCallbacks?.onFailure("This model only supports Interactions API.")
        runCurrent()
        fakeClient.lastCallbacks?.onFailure("This model only supports Interactions API.")
        runCurrent()
        val errorBubbles = coordinator.uiState.value.transcripts.count { it.text == "Error: This model only supports Interactions API." }
        assertEquals(1, errorBubbles)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `real GeminiLiveClient routes dual protocols enforces 64KB video backpressure guards stale sockets and redacts keys`() {
        data class RecordedSocket(
            val request: okhttp3.Request,
            val listener: okhttp3.WebSocketListener,
            val sentPayloads: MutableList<String> = mutableListOf(),
            var queueBytes: Long = 0L,
            var closedCode: Int? = null,
            var closedReason: String? = null,
        ) {
            val socket: okhttp3.WebSocket = object : okhttp3.WebSocket {
                override fun request(): okhttp3.Request = this@RecordedSocket.request
                override fun queueSize(): Long = queueBytes
                override fun send(text: String): Boolean {
                    sentPayloads.add(text)
                    return true
                }
                override fun send(bytes: okio.ByteString): Boolean = true
                override fun close(code: Int, reason: String?): Boolean {
                    closedCode = code
                    closedReason = reason
                    return true
                }
                override fun cancel() {}
            }
        }

        val sockets = mutableListOf<RecordedSocket>()
        val recordingOkHttp = object : OkHttpClient() {
            override fun newWebSocket(
                request: okhttp3.Request,
                listener: okhttp3.WebSocketListener,
            ): okhttp3.WebSocket {
                val rec = RecordedSocket(request, listener)
                sockets.add(rec)
                return rec.socket
            }
        }

        fun openResponse(req: okhttp3.Request): okhttp3.Response = okhttp3.Response.Builder()
            .request(req)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()

        val client = GeminiLiveClient(recordingOkHttp)
        val events = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val closedReasons = mutableListOf<String>()
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() { events.add("open") }
            override fun onSetupComplete() { events.add("ready") }
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) { events.add("text:$text") }
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) { closedReasons.add(reason) }
            override fun onFailure(message: String, statusCode: Int?) { errors.add(message) }
        }

        // --- 1. Live Interactions API (gemini-live-duplex-1) ---
        val secretKey = "AIzaSecretLiveKey999"
        client.connect(
            geminiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = secretKey,
            config = LiveSessionConfig(modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID, voiceName = "Kore"),
            callbacks = callbacks,
        )
        val duplexWs = sockets.last()
        assertEquals("/v1beta/interactions/live", duplexWs.request.url.encodedPath)
        assertFalse("Interactions API must not embed API key in URL query", duplexWs.request.url.toString().contains(secretKey))
        assertEquals(secretKey, duplexWs.request.header("x-goog-api-key"))
        assertFalse(client.supportsTextInput)

        duplexWs.listener.onOpen(duplexWs.socket, openResponse(duplexWs.request))
        assertEquals("interaction.create", JSONObject(duplexWs.sentPayloads.single()).getString("event_type"))
        // Before interaction.created, outbound media & tool calls must return false.
        assertFalse(client.sendAudioChunk(byteArrayOf(1, 2)))
        assertFalse(client.sendScreenFrameJpeg(byteArrayOf(3, 4)))
        assertFalse(client.sendToolResponse("t0", "tap_node", JSONObject().put("ok", true)))

        duplexWs.listener.onMessage(duplexWs.socket, """{"event_type":"interaction.created"}""")
        assertTrue(client.isConnected)

        // Backpressure boundary: 64KB accepted, 64KB+1 dropped, while audio & tool responses stay unblocked.
        duplexWs.queueBytes = GeminiLiveClient.MAX_VIDEO_QUEUE_BYTES
        assertTrue(client.sendScreenFrameJpeg(byteArrayOf(10, 11)))
        assertEquals("input.video.append", JSONObject(duplexWs.sentPayloads.last()).getString("event_type"))

        duplexWs.queueBytes = GeminiLiveClient.MAX_VIDEO_QUEUE_BYTES + 1L
        val countBeforeDrop = duplexWs.sentPayloads.size
        assertFalse(client.sendScreenFrameJpeg(byteArrayOf(12, 13)))
        assertEquals(countBeforeDrop, duplexWs.sentPayloads.size)

        assertTrue(client.sendAudioChunk(byteArrayOf(20, 21)))
        assertEquals("input.audio.append", JSONObject(duplexWs.sentPayloads.last()).getString("event_type"))
        assertFalse("duplex-1 must reject discrete text messages", client.sendTextMessage("halo"))
        assertTrue(client.sendToolResponse("call_1", "observe_screen", JSONObject().put("ok", true)))
        assertEquals("function_result", JSONObject(duplexWs.sentPayloads.last()).getString("event_type"))

        client.disconnect()
        assertEquals("interaction.complete", JSONObject(duplexWs.sentPayloads.last()).getString("event_type"))
        assertEquals(1000, duplexWs.closedCode)

        // --- 2. BidiGenerateContent (gemini-live-1) + stale socket guard + key redaction ---
        client.connect(
            geminiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = secretKey,
            config = LiveSessionConfig(modelId = "gemini-live-1", voiceName = "Kore"),
            callbacks = callbacks,
        )
        val bidiWs = sockets.last()
        assertTrue(bidiWs.request.url.toString().contains("key=$secretKey"))
        assertNull(bidiWs.request.header("x-goog-api-key"))
        assertTrue(client.supportsTextInput)

        // Stale event from previous duplex socket must be ignored completely.
        val eventsBeforeStale = events.size
        duplexWs.listener.onMessage(duplexWs.socket, """{"event_type":"output.transcript.delta","text":"stale"}""")
        duplexWs.listener.onFailure(duplexWs.socket, RuntimeException("boom $secretKey"), null)
        assertEquals(eventsBeforeStale, events.size)
        assertTrue(errors.isEmpty())

        bidiWs.listener.onOpen(bidiWs.socket, openResponse(bidiWs.request))
        val setupObj = JSONObject(bidiWs.sentPayloads.single()).getJSONObject("setup")
        val realtimeCfg = setupObj.getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtimeCfg.getString("activityHandling"))
        assertEquals(500, realtimeCfg.getJSONObject("automaticActivityDetection").getInt("silenceDurationMs"))
        assertEquals(250, realtimeCfg.getJSONObject("automaticActivityDetection").getInt("prefixPaddingMs"))

        bidiWs.listener.onMessage(bidiWs.socket, """{"setupComplete":{}}""")
        assertTrue(client.sendTextMessage("cek layar"))
        assertEquals("cek layar", JSONObject(bidiWs.sentPayloads.last()).getJSONObject("realtimeInput").getString("text"))

        bidiWs.listener.onFailure(bidiWs.socket, RuntimeException("network error key=$secretKey"), null)
        assertEquals(1, errors.size)
        assertFalse(errors.single().contains(secretKey))
        assertTrue(errors.single().contains("key=***"))

        client.connect(
            geminiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = secretKey,
            config = LiveSessionConfig(modelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, voiceName = "Kore"),
            callbacks = callbacks,
        )
        val bidiWs2 = sockets.last()
        bidiWs2.listener.onClosed(bidiWs2.socket, 1001, "closed key=$secretKey")
        assertEquals(1, closedReasons.size)
        assertFalse(closedReasons.single().contains(secretKey))
        assertTrue(closedReasons.single().contains("key=***"))
    }

    @Test
    fun `coordinator suppresses framesSent and timestamp on dropped frame then commits on retry`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val fakeClient = FakeLiveClient()
        val fakeAudio = FakeLiveAudioEngine()
        val host = FakeCoordinatorHost(
            app,
            scope,
            AppSettings(
                apiKey = "valid_key",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveAutoOverlay = false,
            ),
        )
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(host.settingsStore),
            liveClient = fakeClient,
            audioEngine = fakeAudio,
            actionExecutor = LiveDeviceActionExecutor(null),
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.startLiveSession(projectionResult = null)
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            fakeClient.connectCalls.size == 1
        }
        fakeClient.markConnectedAndSetupComplete()
        runCurrent()

        // First frame dropped by WebSocket backpressure: coordinator returns false & leaves counters untouched.
        fakeClient.acceptScreenFrames = false
        assertEquals(false, LiveScreenShareBridge.onFrameEncoded?.invoke(byteArrayOf(1, 2, 3, 4)))
        assertEquals(0, coordinator.uiState.value.framesSent)
        assertEquals(0L, coordinator.uiState.value.lastFrameTimestampMs)

        // Retry after queue drains: coordinator returns true & commits framesSent + timestamp.
        fakeClient.acceptScreenFrames = true
        assertEquals(true, LiveScreenShareBridge.onFrameEncoded?.invoke(byteArrayOf(5, 6, 7, 8)))
        assertEquals(1, coordinator.uiState.value.framesSent)
        assertTrue(coordinator.uiState.value.lastFrameTimestampMs > 0L)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `audio engine configures 20ms 16kHz PCM16 capture chunk size`() {
        val engine = LiveDuplexAudioEngine()
        val field = LiveDuplexAudioEngine::class.java.getDeclaredField("chunkSizeBytes")
        field.isAccessible = true
        assertEquals(640, field.getInt(engine))
    }

    @Test
    fun `legacy AppSettings JSON without liveTransportMode defaults to WEBRTC`() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(AppSettings.serializer(), """{"apiKey":"xyz"}""")
        assertEquals(LiveTransportMode.WEBRTC, decoded.liveTransportMode)
        val decodedWs = json.decodeFromString(AppSettings.serializer(), """{"apiKey":"xyz","liveTransportMode":"WEBSOCKET"}""")
        assertEquals(LiveTransportMode.WEBSOCKET, decodedWs.liveTransportMode)
    }

    @Test
    fun `webrtc protocol builds urls payloads parses sdp redacts secrets and converts ARGB to I420 accurately`() {
        val base = "https://generativelanguage.googleapis.com/v1beta"
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/interactions",
            GeminiLiveWebRtcProtocol.buildCreateInteractionUrl(base),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/interactions/int-123/auth_tokens",
            GeminiLiveWebRtcProtocol.buildMintAuthTokenUrl(base, "int-123"),
        )
        val offerUrl = GeminiLiveWebRtcProtocol.buildWebRtcOfferUrl(base, "int-123", "auth_tokens/tok+1=2")
        assertTrue(offerUrl.startsWith("https://generativelanguage.googleapis.com/v1beta/interactions/int-123:webrtc?auth_token="))
        assertTrue(offerUrl.contains("auth_tokens%2Ftok%2B1%3D2"))

        val createPayload = JSONObject(
            GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(
                LiveSessionConfig(
                    modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                    voiceName = "Kore",
                    systemInstruction = "Pantau layar",
                    enableDeviceControl = true,
                ),
            ),
        )
        assertEquals(LiveModelCatalog.DUPLEX_LIVE_MODEL_ID, createPayload.getString("model"))
        assertFalse(createPayload.getBoolean("store"))
        assertEquals("Kore", createPayload.getJSONObject("generation_config").getJSONArray("speech_config").getJSONObject(0).getString("voice"))
        assertEquals("Pantau layar", createPayload.getString("system_instruction"))
        assertTrue(createPayload.has("tools"))

        assertEquals("int-42", GeminiLiveWebRtcProtocol.parseInteractionId("""{"id":"int-42"}""").getOrThrow())
        assertEquals("auth_tokens/abc", GeminiLiveWebRtcProtocol.parseAuthToken("""{"auth_token":"auth_tokens/abc"}""").getOrThrow())

        val jsonAnswer = GeminiLiveWebRtcProtocol.parseAnswerSdp("""{"answer_sdp":"v=0\no=- 1 1 IN IP4 0.0.0.0\n\n"}""").getOrThrow()
        assertEquals("v=0\r\no=- 1 1 IN IP4 0.0.0.0\r\n", jsonAnswer)
        val nestedAnswer = GeminiLiveWebRtcProtocol.parseAnswerSdp("""{"answer":{"sdp":"v=0\\r\\ns=Nested\\r\\n"}}""").getOrThrow()
        assertEquals("v=0\r\ns=Nested\r\n", nestedAnswer)
        val rawAnswer = GeminiLiveWebRtcProtocol.parseAnswerSdp("v=0\r\ns=Gemini").getOrThrow()
        assertEquals("v=0\r\ns=Gemini\r\n", rawAnswer)
        val normalizedOffer = JSONObject(GeminiLiveWebRtcProtocol.buildOfferPayloadJson("v=0\ns=Offer")).getString("offer_sdp")
        assertEquals("v=0\r\ns=Offer\r\n", normalizedOffer)
        assertTrue(GeminiLiveWebRtcProtocol.parseAnswerSdp("""{"answer_sdp":"not-sdp"}""").isFailure)

        val redacted = GeminiLiveWebRtcProtocol.redactSecrets(
            "failed key=AIzaSecret&auth_token=auth_tokens/tok+1=2 at $offerUrl",
            apiKey = "AIzaSecret",
            authToken = "auth_tokens/tok+1=2",
        )
        assertFalse(redacted.contains("AIzaSecret"))
        assertFalse(redacted.contains("tok+1=2"))
        assertFalse(redacted.contains("tok%2B1%3D2"))

        // DataChannel video cap: 46 KB allowed, >46 KB or full buffer rejected.
        assertTrue(GeminiLiveWebRtcProtocol.shouldSendDataChannelVideo(1024L, 46 * 1024))
        assertFalse(GeminiLiveWebRtcProtocol.shouldSendDataChannelVideo(1024L, 46 * 1024 + 1))
        assertFalse(GeminiLiveWebRtcProtocol.shouldSendDataChannelVideo(65 * 1024L, 1024))

        // ARGB -> BT.601 I420 conversion for 2x2 solid red frame (R=255, G=0, B=0).
        val redPixel = 0xFFFF0000.toInt()
        val argb = intArrayOf(redPixel, redPixel, redPixel, redPixel)
        val yBuf = java.nio.ByteBuffer.allocate(4)
        val uBuf = java.nio.ByteBuffer.allocate(1)
        val vBuf = java.nio.ByteBuffer.allocate(1)
        GeminiLiveWebRtcProtocol.fillI420Planes(
            argbPixels = argb,
            width = 2,
            height = 2,
            yPlane = yBuf,
            yStride = 2,
            uPlane = uBuf,
            uStride = 1,
            vPlane = vBuf,
            vStride = 1,
        )
        assertEquals(82, yBuf.get(0).toInt() and 0xFF)
        assertEquals(90, uBuf.get(0).toInt() and 0xFF)
        assertEquals(240, vBuf.get(0).toInt() and 0xFF)
    }

    @Test
    fun `webrtc signaling client executes real HTTP create auth_token and SDP exchange and redacts errors`() = runTest(testDispatcher) {
        val seenRequests = mutableListOf<Triple<String, String?, String>>()
        val secretKey = "AIzaRealTestKey-999"
        val secretToken = "auth_tokens/eph-secret+42"

        var return403 = false
        val fakeOkHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val bodyText = buf.readUtf8()
                seenRequests.add(Triple(req.url.toString(), req.header("x-goog-api-key"), bodyText))

                val (code, respBody) = when {
                    return403 -> 403 to """{"error":{"message":"Denied for key=$secretKey token=$secretToken"}}"""
                    req.url.encodedPath.endsWith("/interactions") -> 200 to """{"id":"int-live-1"}"""
                    req.url.encodedPath.endsWith("/auth_tokens") -> 200 to """{"auth_token":"$secretToken"}"""
                    req.url.encodedPath.endsWith(":webrtc") -> 200 to """{"answer_sdp":"v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\n"}"""
                    else -> 404 to """{"error":{"message":"not found"}}"""
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(okhttp3.ResponseBody.create(null, respBody))
                    .build()
            }
            .build()

        val client = GeminiLiveWebRtcSignalingClient(fakeOkHttp)
        val baseUrl = "https://generativelanguage.googleapis.com/v1beta"
        val cfg = LiveSessionConfig(modelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, voiceName = "Zephyr")

        val interactionId = client.createInteraction(baseUrl, secretKey, cfg).getOrThrow()
        assertEquals("int-live-1", interactionId)
        val token = client.mintAuthToken(baseUrl, secretKey, interactionId).getOrThrow()
        assertEquals(secretToken, token)
        val answer = client.exchangeSdpOffer(baseUrl, secretKey, interactionId, token, "v=0\r\no=offer").getOrThrow()
        assertTrue(answer.startsWith("v=0"))

        assertEquals(3, seenRequests.size)
        assertEquals(secretKey, seenRequests[0].second)
        assertTrue(seenRequests[0].third.contains("\"store\":false"))
        assertEquals(secretKey, seenRequests[1].second)
        assertTrue(seenRequests[2].first.contains("auth_token="))
        assertTrue(JSONObject(seenRequests[2].third).has("offer_sdp"))

        // Error path must redact BOTH API key and ephemeral auth token.
        return403 = true
        val err = client.exchangeSdpOffer(baseUrl, secretKey, interactionId, token, "v=0\r\no=offer").exceptionOrNull()
        assertTrue(err is WebRtcSignalingError)
        assertEquals(403, (err as WebRtcSignalingError).statusCode)
        assertFalse(err.message.contains(secretKey))
        assertFalse(err.message.contains(secretToken))
        assertTrue(err.message.contains("***"))
    }

    @Test
    fun `coordinator routes WebRTC mode without double mic capture forwards mute ARGB frames and surfaces errors honestly`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FakeCoordinatorHost(
            application = app,
            scope = scope,
            initialSettings = AppSettings(
                apiKey = "AIzaPrimaryKey",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveAutoOverlay = false,
            ),
        )
        val wsClient = FakeLiveClient()
        val rtcClient = FakeWebRtcTransport()
        val audioEngine = FakeLiveAudioEngine()
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = audioEngine,
            webRtcClient = rtcClient,
            overlayController = FakeLiveOverlayController(app, overlayAllowed = false),
            actionExecutor = FakeActionExecutor(),
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.startLiveSession(projectionResult = android.app.Activity.RESULT_OK to Intent())
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            rtcClient.connectCalls.size == 1
        }
        assertEquals(1, rtcClient.connectCalls.size)
        assertEquals(0, wsClient.connectCalls.size)

        rtcClient.markConnectedAndSetupComplete()
        runCurrent()

        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
        assertEquals(0, audioEngine.startCount) // No double mic capture!
        assertNotNull(LiveScreenShareBridge.onFrameArgb)
        assertNull(LiveScreenShareBridge.onFrameEncoded)
        assertEquals(true, rtcClient.videoEnabled)

        // ARGB frame forwarding honors accept/reject backpressure.
        rtcClient.acceptArgbFrames = false
        assertEquals(false, LiveScreenShareBridge.onFrameArgb?.invoke(intArrayOf(0, 0, 0, 0), 2, 2))
        assertEquals(0, coordinator.uiState.value.framesSent)
        rtcClient.acceptArgbFrames = true
        assertEquals(true, LiveScreenShareBridge.onFrameArgb?.invoke(intArrayOf(0, 0, 0, 0), 2, 2))
        assertEquals(1, coordinator.uiState.value.framesSent)

        // Mute forwards to WebRTC native track instead of local AudioEngine.
        coordinator.toggleMicMute()
        assertTrue(rtcClient.muted)
        assertFalse(audioEngine.muted)

        // Discrete text input is honestly rejected in WebRTC mode.
        assertFalse(coordinator.sendLiveText("Halo"))
        assertTrue(wsClient.sentTexts.isEmpty())

        // Tool calls respond over WebRTC transport.
        rtcClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("tc-1", "open_app", """{"app_name":"YouTube"}""")))
        awaitCondition { rtcClient.toolResponses.isNotEmpty() }
        assertEquals("tc-1", rtcClient.toolResponses.first().first)

        // Stop screen share disables video track cleanly.
        coordinator.stopScreenSharingOnly()
        assertEquals(false, rtcClient.videoEnabled)

        // WebRTC failure surfaces honestly WITHOUT silent fallback to WebSocket.
        rtcClient.lastCallbacks?.onFailure("Koneksi media WebRTC (UDP/ICE) gagal.")
        runCurrent()
        assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
        assertTrue(coordinator.uiState.value.errorMessage.orEmpty().contains("WebRTC"))
        assertEquals(0, wsClient.connectCalls.size)

        // User can switch explicitly to WebSocket in 1 tap.
        coordinator.selectTransportMode(LiveTransportMode.WEBSOCKET)
        assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
        assertEquals(LiveTransportMode.WEBSOCKET, host.settingsFlow.value.liveTransportMode)
        assertNull(LiveScreenShareBridge.onFrameArgb)
        assertNotNull(LiveScreenShareBridge.onFrameEncoded)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `webrtc signaling handles blank inputs HTTP 200 error payloads raw SDP non-JSON 500 and IOException redaction`() = runTest(testDispatcher) {
        val secretKey = "AIzaEdgeKey-777"
        val secretToken = "auth_tokens/eph-edge+88"
        var mode = "raw_sdp"

        val fakeOkHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (mode) {
                    "io_error" -> throw java.io.IOException("Socket reset key=$secretKey auth_token=$secretToken")
                    "http_200_err" -> okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"error":{"message":"Quota exceeded for $secretKey"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    "http_500_text" -> okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(500)
                        .message("Internal Server Error")
                        .body("upstream crash token=$secretToken key=$secretKey".toResponseBody("text/plain".toMediaType()))
                        .build()
                    "sdp_field" -> okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"sdp":"v=0\r\ns=Fallback"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    else -> okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("v=0\r\ns=RawAnswer".toResponseBody("application/sdp".toMediaType()))
                        .build()
                }
            }
            .build()

        // Base URL with wss:// normalizes to https:// and omits tools when device control is disabled.
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/interactions",
            GeminiLiveWebRtcProtocol.buildCreateInteractionUrl("wss://generativelanguage.googleapis.com/v1beta/"),
        )
        val noToolsPayload = JSONObject(
            GeminiLiveWebRtcProtocol.buildCreateInteractionPayloadJson(
                LiveSessionConfig(modelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, enableDeviceControl = false),
            ),
        )
        assertFalse(noToolsPayload.has("tools"))

        val client = GeminiLiveWebRtcSignalingClient(fakeOkHttp)
        val baseUrl = "https://generativelanguage.googleapis.com/v1beta"

        // Validation guards reject blank interactionId / authToken / offerSdp before network.
        assertTrue(client.mintAuthToken(baseUrl, secretKey, "  ").isFailure)
        assertTrue(client.exchangeSdpOffer(baseUrl, secretKey, "int-1", "  ", "v=0").isFailure)
        assertTrue(client.exchangeSdpOffer(baseUrl, secretKey, "int-1", secretToken, "  ").isFailure)

        // Raw SDP response starting with v=0 succeeds and preserves RFC 4566 trailing CRLF.
        mode = "raw_sdp"
        assertEquals(
            "v=0\r\ns=RawAnswer\r\n",
            client.exchangeSdpOffer(baseUrl, secretKey, "int-1", secretToken, "v=0\r\no=offer").getOrThrow(),
        )

        // JSON "sdp" fallback field succeeds and preserves RFC 4566 trailing CRLF.
        mode = "sdp_field"
        assertEquals(
            "v=0\r\ns=Fallback\r\n",
            client.exchangeSdpOffer(baseUrl, secretKey, "int-1", secretToken, "v=0\r\no=offer").getOrThrow(),
        )

        // HTTP 200 carrying JSON error payload fails honestly with secret redaction.
        mode = "http_200_err"
        val err200 = client.createInteraction(baseUrl, secretKey, LiveSessionConfig()).exceptionOrNull()
        assertTrue(err200 is WebRtcSignalingError)
        assertFalse(err200!!.message.orEmpty().contains(secretKey))

        // HTTP 500 plain-text body fails honestly with status 500 and redacts both secrets.
        mode = "http_500_text"
        val err500 = client.exchangeSdpOffer(baseUrl, secretKey, "int-1", secretToken, "v=0\r\no=offer").exceptionOrNull() as WebRtcSignalingError
        assertEquals(500, err500.statusCode)
        assertFalse(err500.message.contains(secretKey))
        assertFalse(err500.message.contains(secretToken))
        assertTrue(err500.message.contains("***"))

        // Network IOException redacts both secrets and leaves statusCode null.
        mode = "io_error"
        val errIo = client.exchangeSdpOffer(baseUrl, secretKey, "int-1", secretToken, "v=0\r\no=offer").exceptionOrNull() as WebRtcSignalingError
        assertNull(errIo.statusCode)
        assertFalse(errIo.message.contains(secretKey))
        assertFalse(errIo.message.contains(secretToken))
        assertTrue(errIo.message.contains("***"))
    }

    @Test
    fun `webrtc client guards null context blank apiKey disconnected sends and invalid frame bounds honestly`() {
        val signaling = GeminiLiveWebRtcSignalingClient(OkHttpClient())
        var failedMsg: String? = null
        val nullCtxClient = GeminiLiveWebRtcClient(context = null, signalingClient = signaling)
        nullCtxClient.connect(
            geminiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIzaAny",
            config = LiveSessionConfig(),
            callbacks = object : GeminiLiveCallbacks {
                override fun onSocketOpened() {}
                override fun onSetupComplete() {}
                override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
                override fun onTextPart(text: String) {}
                override fun onInputTranscription(text: String, finished: Boolean) {}
                override fun onOutputTranscription(text: String, finished: Boolean) {}
                override fun onToolCalls(calls: List<LiveToolCall>) {}
                override fun onToolCallsCancelled(ids: List<String>) {}
                override fun onInterrupted() {}
                override fun onTurnComplete() {}
                override fun onGoAway(timeLeft: String?) {}
                override fun onClosed(code: Int, reason: String) {}
                override fun onFailure(message: String, statusCode: Int?) { failedMsg = message }
            },
        )
        assertTrue(failedMsg.orEmpty().contains("Konteks Android"))
        assertFalse(nullCtxClient.isConnected)
        assertFalse(nullCtxClient.supportsTextInput)
        assertTrue(nullCtxClient.ownsAudioPipeline)
        assertTrue(nullCtxClient.supportsRawVideoTrack)
        assertFalse(nullCtxClient.sendAudioChunk(ByteArray(160)))
        assertFalse(nullCtxClient.sendTextMessage("halo"))
        assertFalse(nullCtxClient.sendScreenFrameJpeg(byteArrayOf(1, 2, 3)))
        assertFalse(nullCtxClient.sendScreenFrameArgb(IntArray(4), 0, 2, 1L))
        assertFalse(nullCtxClient.sendScreenFrameArgb(IntArray(2), 2, 2, 1L))
        assertFalse(nullCtxClient.sendToolResponse("id1", "open_app", JSONObject().put("ok", true)))

        val app = ApplicationProvider.getApplicationContext<Application>()
        var blankKeyMsg: String? = null
        val realCtxClient = GeminiLiveWebRtcClient(context = app, signalingClient = signaling)
        realCtxClient.connect(
            geminiBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "   ",
            config = LiveSessionConfig(),
            callbacks = object : GeminiLiveCallbacks {
                override fun onSocketOpened() {}
                override fun onSetupComplete() {}
                override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
                override fun onTextPart(text: String) {}
                override fun onInputTranscription(text: String, finished: Boolean) {}
                override fun onOutputTranscription(text: String, finished: Boolean) {}
                override fun onToolCalls(calls: List<LiveToolCall>) {}
                override fun onToolCallsCancelled(ids: List<String>) {}
                override fun onInterrupted() {}
                override fun onTurnComplete() {}
                override fun onGoAway(timeLeft: String?) {}
                override fun onClosed(code: Int, reason: String) {}
                override fun onFailure(message: String, statusCode: Int?) { blankKeyMsg = message }
            },
        )
        assertTrue(blankKeyMsg.orEmpty().contains("API Key"))
        realCtxClient.disconnect()
    }

    @Test
    fun `coordinator WebRTC handles key-pool failover before setup disabled tool calls mid-call transport change and system projection stop`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FakeCoordinatorHost(
            application = app,
            scope = scope,
            initialSettings = AppSettings(
                apiKey = "AIzaKeyOne\nAIzaKeyTwo",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveAutoOverlay = false,
                liveDeviceControlEnabled = false,
            ),
        )
        val wsClient = FakeLiveClient()
        val rtcClient = FakeWebRtcTransport()
        val audioEngine = FakeLiveAudioEngine()
        val actionExec = FakeActionExecutor()
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = audioEngine,
            webRtcClient = rtcClient,
            overlayController = FakeLiveOverlayController(app, overlayAllowed = false),
            actionExecutor = actionExec,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            rtcClient.connectCalls.isNotEmpty()
        }
        assertEquals(listOf("AIzaKeyOne"), rtcClient.connectCalls)
        assertEquals(0, wsClient.connectCalls.size)

        // HTTP 429 BEFORE setup retries key #2 strictly on WebRTC (never falling back to WebSocket).
        rtcClient.lastCallbacks?.onFailure("Rate limit", statusCode = 429)
        runCurrent()
        assertEquals(listOf("AIzaKeyOne", "AIzaKeyTwo"), rtcClient.connectCalls)
        assertEquals(0, wsClient.connectCalls.size)

        rtcClient.markConnectedAndSetupComplete()
        runCurrent()
        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)
        assertEquals(false, rtcClient.videoEnabled)

        // onInterrupted / onAudioChunk must NOT touch local AudioEngine on WebRTC.
        rtcClient.lastCallbacks?.onAudioChunk(ByteArray(320), 24_000)
        rtcClient.lastCallbacks?.onInterrupted()
        assertEquals(0, audioEngine.interruptCount)
        assertEquals(1, coordinator.uiState.value.audioChunksReceived)

        // Tool call while deviceControlEnabled = false replies ok=false over WebRTC without executing action.
        rtcClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("tc-off", "tap_screen", """{"x":10,"y":10}""")))
        awaitCondition { rtcClient.toolResponses.isNotEmpty() }
        assertFalse(rtcClient.toolResponses.first().third.getBoolean("ok"))
        assertTrue(actionExec.calls.isEmpty())

        // Mid-call transport selection persists setting for next session WITHOUT mutating active WebRTC session.
        coordinator.selectTransportMode(LiveTransportMode.WEBSOCKET)
        assertEquals(LiveTransportMode.WEBSOCKET, host.settingsFlow.value.liveTransportMode)
        assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
        assertNotNull(LiveScreenShareBridge.onFrameArgb)

        // Late screen-share consent while LIVE enables video track without dropping WebRTC.
        coordinator.startLiveSession(projectionResult = android.app.Activity.RESULT_OK to Intent())
        assertEquals(true, rtcClient.videoEnabled)
        assertEquals(2, rtcClient.connectCalls.size)

        // System revoking projection disables WebRTC video track while keeping voice LIVE.
        LiveScreenShareBridge.onProjectionStoppedBySystem?.invoke()
        assertEquals(false, rtcClient.videoEnabled)
        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

        // Failure AFTER setup rotates/retries with bounded backoff, then surfaces ERROR when retries exhaust.
        val waitForReconnectConnect: (Int) -> Unit = { expectedSize ->
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && rtcClient.connectCalls.size < expectedSize) {
                advanceUntilIdle()
                if (rtcClient.connectCalls.size >= expectedSize) break
                Thread.sleep(15L)
            }
            advanceUntilIdle()
        }
        rtcClient.lastCallbacks?.onFailure("Quota exhausted", statusCode = 429)
        waitForReconnectConnect(3)
        assertEquals(LiveConnectionState.RECONNECTING, coordinator.uiState.value.connectionState)
        assertTrue(rtcClient.connectCalls.size >= 3)
        var expectedConnects = rtcClient.connectCalls.size
        repeat(GeminiLiveClient.MAX_TRANSIENT_RETRIES) { attemptIdx ->
            rtcClient.lastCallbacks?.onFailure("Quota exhausted", statusCode = 429)
            if (attemptIdx < GeminiLiveClient.MAX_TRANSIENT_RETRIES - 1) {
                expectedConnects += 1
                waitForReconnectConnect(expectedConnects)
            } else {
                advanceUntilIdle()
            }
        }
        assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
        assertNull(LiveScreenShareBridge.onFrameArgb)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `rowStride padded RGBA Image extraction feeds WebRTC I420 conversion accurately`() {
        val width = 2
        val height = 2
        val pixelStride = 4
        val rowPaddingBytes = 8 // 2 unused padding pixels per row
        val rowStride = width * pixelStride + rowPaddingBytes
        val buf = java.nio.ByteBuffer.allocateDirect(rowStride * height)

        // Row 0: Red (255,0,0,255), Green (0,255,0,255) + 8 garbage padding bytes
        buf.put(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0xFF.toByte()))
        buf.put(byteArrayOf(0x00, 0xFF.toByte(), 0x00, 0xFF.toByte()))
        buf.put(byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x00))
        // Row 1: Blue (0,0,255,255), White (255,255,255,255) + 8 garbage padding bytes
        buf.put(byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0xFF.toByte()))
        buf.put(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        buf.put(byteArrayOf(0x00, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11))
        buf.rewind()

        val scratch = LiveScreenFrameEncoder.FrameScratch()
        try {
            assertNull(LiveScreenFrameEncoder.extractArgbPixelsFromBuffer(buf, 0, height, pixelStride, rowStride, scratch))
            assertNull(LiveScreenFrameEncoder.extractArgbPixelsFromBuffer(buf, width, height, pixelStride, 0, scratch))

            val extracted = LiveScreenFrameEncoder.extractArgbPixelsFromBuffer(
                buffer = buf,
                width = width,
                height = height,
                pixelStride = pixelStride,
                rowStride = rowStride,
                scratch = scratch,
            )
            assertNotNull(extracted)
            assertEquals(width, extracted!!.width)
            assertEquals(height, extracted.height)
            assertEquals(0xFFFF0000.toInt(), extracted.pixels[0]) // Red
            assertEquals(0xFF00FF00.toInt(), extracted.pixels[1]) // Green
            assertEquals(0xFF0000FF.toInt(), extracted.pixels[2]) // Blue
            assertEquals(0xFFFFFFFF.toInt(), extracted.pixels[3]) // White

            val yBuf = java.nio.ByteBuffer.allocate(4)
            val uBuf = java.nio.ByteBuffer.allocate(1)
            val vBuf = java.nio.ByteBuffer.allocate(1)
            GeminiLiveWebRtcProtocol.fillI420Planes(
                argbPixels = extracted.pixels,
                width = extracted.width,
                height = extracted.height,
                yPlane = yBuf,
                yStride = 2,
                uPlane = uBuf,
                uStride = 1,
                vPlane = vBuf,
                vStride = 1,
            )
            // BT.601 integer Y values: Red=82, Green=144, Blue=41, White=235
            assertEquals(82, yBuf.get(0).toInt() and 0xFF)
            assertEquals(144, yBuf.get(1).toInt() and 0xFF)
            assertEquals(41, yBuf.get(2).toInt() and 0xFF)
            assertEquals(235, yBuf.get(3).toInt() and 0xFF)
        } finally {
            scratch.release()
        }
    }

    @Test
    fun `odd-dimension padded I420 fill preserves stride padding and LiveSessionUiState matrix gates text input`() {
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val argb = IntArray(3 * 3) { idx -> if (idx % 2 == 0) red else blue }
        val yStride = 6
        val uStride = 4
        val vStride = 4
        val yBuf = java.nio.ByteBuffer.allocate(yStride * 3).apply {
            for (i in 0 until capacity()) put(i, 0x55.toByte())
        }
        val uBuf = java.nio.ByteBuffer.allocate(uStride * 2).apply {
            for (i in 0 until capacity()) put(i, 0x55.toByte())
        }
        val vBuf = java.nio.ByteBuffer.allocate(vStride * 2).apply {
            for (i in 0 until capacity()) put(i, 0x55.toByte())
        }

        GeminiLiveWebRtcProtocol.fillI420Planes(
            argbPixels = argb,
            width = 3,
            height = 3,
            yPlane = yBuf,
            yStride = yStride,
            uPlane = uBuf,
            uStride = uStride,
            vPlane = vBuf,
            vStride = vStride,
        )

        // Pixel (0,0) Red Y=82; padding bytes beyond width=3 remain untouched (0x55).
        assertEquals(82, yBuf.get(0).toInt() and 0xFF)
        assertEquals(0x55, yBuf.get(3).toInt() and 0xFF)
        assertEquals(0x55, yBuf.get(yStride + 4).toInt() and 0xFF)
        // Subsampled chroma padding bytes beyond uvWidth=2 remain untouched (0x55).
        assertEquals(0x55, uBuf.get(2).toInt() and 0xFF)
        assertEquals(0x55, vBuf.get(vStride + 3).toInt() and 0xFF)

        // Full (transport x model) supportsTextInput matrix.
        assertFalse(
            com.adamstudio.workspace.data.model.LiveSessionUiState(
                activeModelId = "gemini-live-1",
                activeTransportMode = LiveTransportMode.WEBRTC,
            ).supportsTextInput,
        )
        assertFalse(
            com.adamstudio.workspace.data.model.LiveSessionUiState(
                activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                activeTransportMode = LiveTransportMode.WEBRTC,
            ).supportsTextInput,
        )
        assertTrue(
            com.adamstudio.workspace.data.model.LiveSessionUiState(
                activeModelId = "gemini-live-1",
                activeTransportMode = LiveTransportMode.WEBSOCKET,
            ).supportsTextInput,
        )
        assertFalse(
            com.adamstudio.workspace.data.model.LiveSessionUiState(
                activeModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                activeTransportMode = LiveTransportMode.WEBSOCKET,
            ).supportsTextInput,
        )
        assertFalse(
            com.adamstudio.workspace.data.model.LiveSessionUiState(
                activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                activeTransportMode = LiveTransportMode.WEBSOCKET,
            ).supportsTextInput,
        )
    }

    @Test
    fun `coordinator handles clean vs unexpected WebRTC close and persists transport preference through SettingsStore`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = SettingsStore(app)
        val original = runBlocking(Dispatchers.IO) { store.settingsFlow.first() }
        try {
            runBlocking(Dispatchers.IO) {
                store.saveSettings(original.copy(liveTransportMode = LiveTransportMode.WEBSOCKET))
                assertEquals(LiveTransportMode.WEBSOCKET, store.settingsFlow.first().liveTransportMode)
                store.saveSettings(original.copy(liveTransportMode = LiveTransportMode.WEBRTC))
                assertEquals(LiveTransportMode.WEBRTC, store.settingsFlow.first().liveTransportMode)
            }

            val scope = CoroutineScope(SupervisorJob() + testDispatcher)
            val host = FakeCoordinatorHost(
                application = app,
                scope = scope,
                initialSettings = AppSettings(
                    apiKey = "AIzaCloseTestKey",
                    liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveAutoOverlay = false,
                ),
            )
            val wsClient = FakeLiveClient()
            val rtcClient = FakeWebRtcTransport()
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(store),
                liveClient = wsClient,
                audioEngine = FakeLiveAudioEngine(),
                webRtcClient = rtcClient,
                overlayController = FakeLiveOverlayController(app, overlayAllowed = false),
                actionExecutor = FakeActionExecutor(),
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            // 1. Clean remote close (code 1000) after setup returns cleanly to IDLE without error.
            coordinator.startLiveSession()
            awaitCondition {
                testDispatcher.scheduler.runCurrent()
                rtcClient.connectCalls.size == 1
            }
            rtcClient.markConnectedAndSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            rtcClient.lastCallbacks?.onClosed(1000, "events_channel_closed")
            runCurrent()
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
            assertNull(coordinator.uiState.value.errorMessage)

            // 2. Unexpected remote close (1011) auto-reconnects with bounded backoff, then surfaces ERROR once exhausted.
            coordinator.startLiveSession()
            awaitCondition {
                testDispatcher.scheduler.runCurrent()
                rtcClient.connectCalls.size == 2
            }
            rtcClient.markConnectedAndSetupComplete()
            runCurrent()
            rtcClient.lastCallbacks?.onClosed(1011, "ice_disconnected")
            advanceUntilIdle()
            assertEquals(LiveConnectionState.RECONNECTING, coordinator.uiState.value.connectionState)
            repeat(GeminiLiveClient.MAX_TRANSIENT_RETRIES) {
                rtcClient.lastCallbacks?.onClosed(1011, "ice_disconnected")
                advanceUntilIdle()
            }
            assertEquals(LiveConnectionState.ERROR, coordinator.uiState.value.connectionState)
            assertTrue(coordinator.uiState.value.errorMessage.orEmpty().contains("ice_disconnected"))

            coordinator.release()
            scope.cancel()
        } finally {
            runBlocking(Dispatchers.IO) { store.saveSettings(original) }
        }
    }

    @Test
    fun `coordinator auto-routes gemini-3_8-live and extended thinking to WebSocket without hitting Interactions WebRTC and restores WebRTC for Interactions presets`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FakeCoordinatorHost(
            application = app,
            scope = scope,
            initialSettings = AppSettings(
                apiKey = "AIzaTestKey38Live",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveAutoOverlay = false,
            ),
        )
        val wsClient = FakeLiveClient()
        val rtcClient = FakeWebRtcTransport()
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = FakeLiveAudioEngine(),
            webRtcClient = rtcClient,
            overlayController = FakeLiveOverlayController(app, overlayAllowed = false),
            actionExecutor = FakeActionExecutor(),
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        // 1. Selecting gemini-3.8-live auto-switches effective transport to WEBSOCKET without overwriting WEBRTC preference
        coordinator.selectLiveModel(LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID)
        runCurrent()
        assertEquals(LiveTransportMode.WEBRTC, host.settingsFlow.value.liveTransportMode)
        assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            wsClient.connectCalls.size == 1
        }
        assertEquals(1, wsClient.connectCalls.size)
        assertEquals(0, rtcClient.connectCalls.size)
        wsClient.lastCallbacks?.onClosed(1000, "done")
        runCurrent()

        // 2. Selecting gemini-3.8-live-extended-thinking also routes strictly via WebSocket BidiGenerateContent
        coordinator.selectLiveModel(LiveModelCatalog.GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID)
        runCurrent()
        assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            wsClient.connectCalls.size == 2
        }
        assertEquals(2, wsClient.connectCalls.size)
        assertEquals(0, rtcClient.connectCalls.size)
        wsClient.lastCallbacks?.onClosed(1000, "done")
        runCurrent()

        // 3. Trying to force WebRTC on gemini-3.8-live keeps effective transport on WEBSOCKET
        coordinator.selectTransportMode(LiveTransportMode.WEBRTC)
        runCurrent()
        assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)

        // 4. Switching back to gemini-live-1 restores saved WEBRTC transport automatically
        coordinator.selectLiveModel(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
        runCurrent()
        assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
        coordinator.startLiveSession()
        awaitCondition {
            testDispatcher.scheduler.runCurrent()
            rtcClient.connectCalls.size == 1
        }
        assertEquals(1, rtcClient.connectCalls.size)

        coordinator.release()
        scope.cancel()
    }

    @Test
    fun `webrtc SDP normalization handles CR whitespace blank answers and client async failure redacts secrets`() {
        // 1. Bare CR, trailing horizontal whitespace, intermediate blank lines, and blank inputs.
        assertEquals(
            "v=0\r\no=- 1 1 IN IP4 0.0.0.0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",
            GeminiLiveWebRtcProtocol.normalizeSdp("v=0  \ro=- 1 1 IN IP4 0.0.0.0\t\r\r  \rm=audio 9 UDP/TLS/RTP/SAVPF 111\r"),
        )
        assertEquals("", GeminiLiveWebRtcProtocol.normalizeSdp("  \r\n\t  "))
        assertTrue(GeminiLiveWebRtcProtocol.parseAnswerSdp("""{"answer":{"sdp":"   "}}""").isFailure)
        assertTrue(GeminiLiveWebRtcProtocol.parseAnswerSdp("""{"sdp":"not-an-sdp"}""").isFailure)

        // 2. Real GeminiLiveWebRtcClient async signaling failures redact API key and ignore stale disconnects.
        val app = ApplicationProvider.getApplicationContext<Application>()
        val secretKey = "AIzaAsyncSecret-555"
        val secretToken = "auth_tokens/async-eph+99"
        val latch = java.util.concurrent.CountDownLatch(1)
        var observedMsg: String? = null
        var observedCode: Int? = null

        var stage = "fail_mint"
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val (code, body) = when {
                    stage == "fail_create" ->
                        401 to """{"error":{"message":"Unauthorized key=$secretKey"}}"""
                    req.url.encodedPath.endsWith("/interactions") ->
                        200 to """{"id":"int-async-1"}"""
                    req.url.encodedPath.endsWith("/auth_tokens") && stage == "fail_mint" ->
                        403 to """{"error":{"message":"Forbidden key=$secretKey"}}"""
                    else ->
                        200 to """{"auth_token":"$secretToken"}"""
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = GeminiLiveWebRtcClient(
            context = app,
            signalingClient = GeminiLiveWebRtcSignalingClient(httpClient),
        )
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) {}
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {}
            override fun onToolCalls(calls: List<LiveToolCall>) {}
            override fun onToolCallsCancelled(ids: List<String>) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) {
                observedMsg = message
                observedCode = statusCode
                latch.countDown()
            }
        }

        client.connect("https://generativelanguage.googleapis.com/v1beta", secretKey, LiveSessionConfig(), callbacks)
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(403, observedCode)
        assertFalse(observedMsg.orEmpty().contains(secretKey))
        assertTrue(observedMsg.orEmpty().contains("***"))

        // Immediate disconnect after connect invalidates stale generation so delayed failures never fire.
        stage = "fail_create"
        var staleFired = false
        val slowHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Thread.sleep(150L)
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(500)
                    .message("Error")
                    .body("""{"error":{"message":"late error $secretKey"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val staleClient = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(slowHttp))
        staleClient.connect(
            "https://generativelanguage.googleapis.com/v1beta",
            secretKey,
            LiveSessionConfig(),
            object : GeminiLiveCallbacks by callbacks {
                override fun onFailure(message: String, statusCode: Int?) {
                    staleFired = true
                }
            },
        )
        staleClient.disconnect()
        Thread.sleep(250L)
        assertFalse(staleFired)
        client.disconnect()
    }

    @Test
    fun `interactions stateful parser assembles chunked step start delta stop parallel calls cancellations and turn flushes`() {
        val parser = GeminiLiveInteractionsProtocol.InteractionsEventParser()

        // 1. Streaming single call across step.start -> 2x step.delta -> step.stop:
        //    never emits empty {} early, eagerly dispatches the instant JSON args complete, and does not double-dispatch on step.stop.
        assertTrue(
            parser.parse(
                """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"call_tt","name":"open_app","arguments":{}}}""",
            ).isEmpty(),
        )
        assertTrue(
            parser.parse(
                """{"event_type":"step.delta","index":0,"delta":{"type":"arguments","partial_arguments":"{\"app_"}}""",
            ).isEmpty(),
        )
        val eagerEvents = parser.parse(
            """{"event_type":"step.delta","index":0,"delta":{"type":"arguments_delta","arguments_delta":"name\":\"TikTok\"}"}}""",
        )
        assertEquals(1, eagerEvents.size)
        val ttCall = (eagerEvents.single() as LiveServerEvent.ToolCall).calls.single()
        assertEquals("call_tt", ttCall.id)
        assertEquals("open_app", ttCall.name)
        assertEquals("""{"app_name":"TikTok"}""", ttCall.argsJson)
        assertTrue(parser.parse("""{"event_type":"step.stop","index":0}""").isEmpty())

        // 2. Concurrent interleaved calls resolved by index & id fallback (even when delta omits type/index), plus zero-arg tool & cancellation.
        assertTrue(
            parser.parse("""{"event_type":"step.start","index":1,"step":{"type":"function_call","id":"c_obs","name":"observe_screen"}}""").isEmpty(),
        )
        assertTrue(
            parser.parse("""{"event_type":"step.start","index":2,"step":{"type":"function_call","id":"c_yt","name":"open_app"}}""").isEmpty(),
        )
        assertTrue(
            parser.parse("""{"event_type":"step.start","index":3,"step":{"type":"function_call","id":"c_cancel","name":"tap_node"}}""").isEmpty(),
        )
        // Untyped delta matched by call_id while multiple steps are pending -> eagerly dispatches once JSON completes.
        val eagerYtEvents = parser.parse(
            """{"event_type":"step.delta","delta":{"id":"c_yt","partial_arguments":"{\"app_name\":\"YouTube\"}"}}""",
        )
        assertEquals(1, eagerYtEvents.size)
        val eagerYtCall = (eagerYtEvents.single() as LiveServerEvent.ToolCall).calls.single()
        assertEquals("c_yt", eagerYtCall.id)
        assertEquals("""{"app_name":"YouTube"}""", eagerYtCall.argsJson)
        val cancelled = parser.parse("""{"event_type":"step.cancelled","index":3,"id":"c_cancel"}""")
        assertEquals(listOf(LiveServerEvent.ToolCallCancelled(listOf("c_cancel"))), cancelled)
        assertTrue(parser.parse("""{"event_type":"step.stop","index":3}""").isEmpty())

        val obsDone = parser.parse("""{"event_type":"step.stop","index":1}""")
        val obsCall = (obsDone.single() as LiveServerEvent.ToolCall).calls.single()
        assertEquals("c_obs", obsCall.id)
        assertEquals("observe_screen", obsCall.name)
        assertEquals("{}", obsCall.argsJson)

        // Turn completion emits TurnComplete without re-dispatching the already eagerly dispatched c_yt call.
        val turnEvents = parser.parse("""{"event_type":"output.stop"}""")
        assertEquals(listOf(LiveServerEvent.TurnComplete), turnEvents)

        // 3. Alternative direct envelopes (output.function_call / tool_call / outputs array) + step.stop carrying full step payload.
        val outputsDirect = parser.parse(
            """{"event_type":"response.done","outputs":[{"type":"function_call","call":{"id":"c_out","name":"open_app","arguments":{"app_name":"Chrome"}}}]}""",
        )
        assertEquals("c_out", (outputsDirect.single() as LiveServerEvent.ToolCall).calls.single().id)
        val stepStopOnly = parser.parse(
            """{"event_type":"step.stop","index":5,"step":{"type":"function_call","id":"c_s5","name":"open_app","arguments":{"app_name":"WhatsApp"}}}""",
        )
        assertEquals("c_s5", (stepStopOnly.single() as LiveServerEvent.ToolCall).calls.single().id)
    }

    @Test
    fun `real GeminiLiveClient and GeminiLiveWebRtcClient assemble streaming duplex tool calls and reset stale parser state`() {
        data class RecordedWs(
            val request: okhttp3.Request,
            val listener: okhttp3.WebSocketListener,
            val sent: MutableList<String> = mutableListOf(),
        ) {
            val socket: okhttp3.WebSocket = object : okhttp3.WebSocket {
                override fun request(): okhttp3.Request = this@RecordedWs.request
                override fun queueSize(): Long = 0L
                override fun send(text: String): Boolean { sent.add(text); return true }
                override fun send(bytes: okio.ByteString): Boolean = true
                override fun close(code: Int, reason: String?): Boolean = true
                override fun cancel() {}
            }
        }
        val sockets = mutableListOf<RecordedWs>()
        val wsClient = GeminiLiveClient(
            object : OkHttpClient() {
                override fun newWebSocket(req: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                    return RecordedWs(req, listener).also { sockets.add(it) }.socket
                }
            },
        )
        val receivedCalls = mutableListOf<LiveToolCall>()
        val callbacks = object : GeminiLiveCallbacks {
            override fun onSocketOpened() {}
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
            override fun onTextPart(text: String) {}
            override fun onInputTranscription(text: String, finished: Boolean) {}
            override fun onOutputTranscription(text: String, finished: Boolean) {}
            override fun onToolCalls(calls: List<LiveToolCall>) { receivedCalls.addAll(calls) }
            override fun onToolCallsCancelled(ids: List<String>) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onGoAway(timeLeft: String?) {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(message: String, statusCode: Int?) {}
        }

        // 1. WebSocket (gemini-live-duplex-1): incomplete step on disconnect must NOT leak after reconnect.
        wsClient.connect(
            "https://generativelanguage.googleapis.com/v1beta",
            "AIzaDuplexTestKey123",
            LiveSessionConfig(modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID),
            callbacks,
        )
        val ws1 = sockets.last()
        val okResp = okhttp3.Response.Builder()
            .request(ws1.request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
        ws1.listener.onOpen(ws1.socket, okResp)
        ws1.listener.onMessage(ws1.socket, """{"event_type":"interaction.created"}""")
        ws1.listener.onMessage(ws1.socket, """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"stale_call","name":"open_app"}}""")
        assertTrue(receivedCalls.isEmpty())
        wsClient.disconnect()

        wsClient.connect(
            "https://generativelanguage.googleapis.com/v1beta",
            "AIzaDuplexTestKey123",
            LiveSessionConfig(modelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID),
            callbacks,
        )
        val ws2 = sockets.last()
        ws2.listener.onOpen(ws2.socket, okResp)
        ws2.listener.onMessage(ws2.socket, """{"event_type":"interaction.created"}""")
        // Stale step.stop without new step.start must NOT resurrect stale_call from previous session.
        ws2.listener.onMessage(ws2.socket, """{"event_type":"step.stop","index":0}""")
        assertTrue(receivedCalls.isEmpty())

        ws2.listener.onMessage(ws2.socket, """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"live_tt","name":"open_app"}}""")
        ws2.listener.onMessage(ws2.socket, """{"event_type":"step.delta","index":0,"delta":{"type":"arguments","partial_arguments":"{\"app_name\":\"TikTok\"}"}}""")
        assertEquals(1, receivedCalls.size)
        ws2.listener.onMessage(ws2.socket, """{"event_type":"step.stop","index":0}""")
        assertEquals(1, receivedCalls.size)
        assertEquals("live_tt", receivedCalls.single().id)
        assertEquals("""{"app_name":"TikTok"}""", receivedCalls.single().argsJson)
        assertTrue(wsClient.sendToolResponse("live_tt", "open_app", JSONObject().put("ok", true)))
        assertEquals("function_result", JSONObject(ws2.sent.last()).getString("event_type"))
        wsClient.disconnect()

        // 2. WebRTC DataChannel parser path eagerly dispatches on complete delta, ignores duplicate step.stop & resets on disconnect.
        val app = ApplicationProvider.getApplicationContext<Application>()
        val rtcClient = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))
        receivedCalls.clear()
        rtcClient.handleServerEventJson("""{"event_type":"step.start","index":4,"step":{"type":"function_call","id":"rtc_yt","name":"open_app"}}""", callbacks)
        rtcClient.handleServerEventJson("""{"event_type":"step.delta","index":4,"delta":{"type":"arguments","partial_arguments":"{\"app_name\":\"YouTube\"}"}}""", callbacks)
        assertEquals(1, receivedCalls.size)
        rtcClient.handleServerEventJson("""{"event_type":"step.stop","index":4}""", callbacks)
        assertEquals(1, receivedCalls.size)
        assertEquals("rtc_yt", receivedCalls.single().id)
        assertEquals("""{"app_name":"YouTube"}""", receivedCalls.single().argsJson)

        // Unclosed step cleared on disconnect().
        receivedCalls.clear()
        rtcClient.handleServerEventJson("""{"event_type":"step.start","index":7,"step":{"type":"function_call","id":"rtc_stale","name":"open_app"}}""", callbacks)
        rtcClient.disconnect()
        rtcClient.handleServerEventJson("""{"event_type":"step.stop","index":7}""", callbacks)
        assertTrue(receivedCalls.isEmpty())
    }

    @Test
    fun `webrtc audio constraints disable AGC gain pumping audio routing falls back cleanly and prompt enforces tool honesty`() {
        val constraints = GeminiLiveWebRtcClient.buildAudioMediaConstraints().mandatory
            .associate { it.key to it.value }
        assertEquals("true", constraints["googEchoCancellation"])
        assertEquals("false", constraints["googAutoGainControl"])
        assertEquals("true", constraints["googNoiseSuppression"])
        assertEquals("true", constraints["googHighpassFilter"])

        assertEquals(
            android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION,
            GeminiLiveWebRtcClient.resolveAudioUsage(communicationRouteOk = true, voiceCallStreamVolume = 4),
        )
        assertEquals(
            android.media.AudioAttributes.USAGE_MEDIA,
            GeminiLiveWebRtcClient.resolveAudioUsage(communicationRouteOk = false, voiceCallStreamVolume = 4),
        )
        assertEquals(
            android.media.AudioAttributes.USAGE_MEDIA,
            GeminiLiveWebRtcClient.resolveAudioUsage(communicationRouteOk = true, voiceCallStreamVolume = 0),
        )

        assertTrue(GeminiLiveWebRtcClient.isExternalHeadsetType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(GeminiLiveWebRtcClient.isExternalHeadsetType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals("Bluetooth", GeminiLiveWebRtcClient.headsetLabelForType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("Headset", GeminiLiveWebRtcClient.headsetLabelForType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES))

        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("KEJUJURAN EKSEKUSI TOOL"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("ok=true"))
    }

    @Test
    fun `coordinator end-to-end duplex streaming step start delta stop executes open_app and sends function_result`() = runTest(testDispatcher) {
        data class RecordedSocket(
            val request: okhttp3.Request,
            val listener: okhttp3.WebSocketListener,
            val sent: java.util.concurrent.CopyOnWriteArrayList<String> = java.util.concurrent.CopyOnWriteArrayList(),
        ) {
            val socket: okhttp3.WebSocket = object : okhttp3.WebSocket {
                override fun request(): okhttp3.Request = this@RecordedSocket.request
                override fun queueSize(): Long = 0L
                override fun send(text: String): Boolean { sent.add(text); return true }
                override fun send(bytes: okio.ByteString): Boolean = true
                override fun close(code: Int, reason: String?): Boolean = true
                override fun cancel() {}
            }
        }
        val sockets = mutableListOf<RecordedSocket>()
        val realLiveClient = GeminiLiveClient(
            object : OkHttpClient() {
                override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                    return RecordedSocket(request, listener).also { sockets.add(it) }.socket
                }
            },
        )
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FakeCoordinatorHost(
            application = app,
            scope = scope,
            initialSettings = AppSettings(
                apiKey = "AIzaDuplexE2EKey",
                liveModelId = LiveModelCatalog.DUPLEX_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveAutoOverlay = false,
                liveDeviceControlEnabled = true,
            ),
        )
        val actionExec = FakeActionExecutor()
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = realLiveClient,
            audioEngine = FakeLiveAudioEngine(),
            overlayController = FakeLiveOverlayController(app, overlayAllowed = false),
            actionExecutor = actionExec,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            coordinator.startLiveSession()
            awaitCondition(timeoutMs = 10_000L) {
                testDispatcher.scheduler.runCurrent()
                sockets.isNotEmpty()
            }
            val ws = sockets.single()
            val okResp = okhttp3.Response.Builder()
                .request(ws.request)
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            ws.listener.onOpen(ws.socket, okResp)
            ws.listener.onMessage(ws.socket, """{"event_type":"interaction.created"}""")
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            // Verify interaction.create contains tool declarations + anti-hallucination rule.
            val setupPayload = JSONObject(ws.sent.first())
            assertEquals("interaction.create", setupPayload.getString("event_type"))
            assertTrue(setupPayload.getString("system_instruction").contains("EXECUTION HONESTY"))
            assertTrue(setupPayload.getString("system_instruction").contains("NEVER claim an action succeeded"))
            assertEquals(53, setupPayload.getJSONArray("tools").length())

            // Stream open_app("TikTok") across step.start -> 2x step.delta -> step.stop (eager dispatch on completed delta, no duplicate on step.stop).
            ws.listener.onMessage(ws.socket, """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"call_tt_e2e","name":"open_app"}}""")
            ws.listener.onMessage(ws.socket, """{"event_type":"step.delta","index":0,"delta":{"type":"arguments","partial_arguments":"{\"app_"}}""")
            assertTrue("Action must wait while JSON args are still partial", actionExec.calls.isEmpty())
            ws.listener.onMessage(ws.socket, """{"event_type":"step.delta","index":0,"delta":{"type":"arguments","partial_arguments":"name\":\"TikTok\"}"}}""")
            ws.listener.onMessage(ws.socket, """{"event_type":"step.stop","index":0}""")
            awaitCondition(timeoutMs = 10_000L) {
                testDispatcher.scheduler.runCurrent()
                ws.sent.any { it.contains(""""event_type":"function_result"""") }
            }

            assertEquals(1, actionExec.calls.size)
            assertEquals("open_app", actionExec.calls.single().first)
            assertEquals("""{"app_name":"TikTok"}""", actionExec.calls.single().second)
            assertEquals(1, coordinator.uiState.value.deviceActionsExecuted)

            val toolRespJson = JSONObject(ws.sent.last { it.contains("function_result") })
            assertEquals("function_result", toolRespJson.getString("event_type"))
            assertEquals("call_tt_e2e", toolRespJson.getString("call_id"))
            assertEquals("open_app", toolRespJson.getString("name"))
            assertFalse(toolRespJson.getBoolean("is_error"))
            assertTrue(toolRespJson.getJSONObject("result").getBoolean("ok"))
        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(15L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }

    private class FakeLiveClient : GeminiLiveClient(OkHttpClient()) {
        val connectCalls = mutableListOf<String>()
        val sentTexts = mutableListOf<String>()
        val toolResponses = mutableListOf<Triple<String, String, JSONObject>>()
        var lastCallbacks: GeminiLiveCallbacks? = null
        var acceptScreenFrames: Boolean = true
        private var connected = false

        override val isConnected: Boolean
            get() = connected

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCalls.add(apiKey)
            lastCallbacks = callbacks
            connected = false
        }

        fun markConnectedAndSetupComplete() {
            connected = true
            lastCallbacks?.onSetupComplete()
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected && acceptScreenFrames
        override fun sendTextMessage(text: String): Boolean {
            if (!connected) return false
            sentTexts.add(text)
            return true
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            if (!connected) return false
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }

        override fun disconnect() {
            connected = false
        }
    }

    private class FakeWebRtcTransport : LiveSessionTransport {
        val connectCalls = mutableListOf<String>()
        val toolResponses = mutableListOf<Triple<String, String, JSONObject>>()
        var lastCallbacks: GeminiLiveCallbacks? = null
        var acceptArgbFrames: Boolean = true
        var muted: Boolean = false
        var videoEnabled: Boolean = false
        private var connected = false

        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean = false
        override val ownsAudioPipeline: Boolean = true
        override val supportsRawVideoTrack: Boolean = true

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCalls.add(apiKey)
            lastCallbacks = callbacks
            connected = false
        }

        fun markConnectedAndSetupComplete() {
            connected = true
            lastCallbacks?.onSetupComplete()
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = false
        override fun sendScreenFrameArgb(argbPixels: IntArray, width: Int, height: Int, timestampNs: Long): Boolean =
            connected && acceptArgbFrames
        override fun sendTextMessage(text: String): Boolean = false
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            if (!connected) return false
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }
        override fun setMicMuted(muted: Boolean) { this.muted = muted }
        override fun setVideoTrackEnabled(enabled: Boolean) { this.videoEnabled = enabled }
        override fun currentRouteLabel(): String = "Speaker"
        override fun disconnect() { connected = false }
    }

    private class FakeLiveAudioEngine : LiveDuplexAudioEngine() {
        var startCount = 0
        var muted = false
        var silenceWhenMutedEnabled = false
        var interruptCount = 0
        private var micCallback: ((ByteArray) -> Unit)? = null

        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean {
            startCount += 1
            micCallback = onMicChunk
            return true
        }

        fun emitMic(bytes: ByteArray) {
            if (!muted) micCallback?.invoke(bytes)
        }

        override fun setMicMuted(muted: Boolean) {
            this.muted = muted
        }

        override fun setSendSilenceWhenMuted(enabled: Boolean) {
            this.silenceWhenMutedEnabled = enabled
        }

        override fun enqueueOutputPcm(pcmBytes: ByteArray, sampleRateHz: Int) {}

        override fun interruptPlayback() {
            interruptCount += 1
        }

        override fun stop() {
            micCallback = null
            muted = false
        }
    }

    private class FakeLiveOverlayController(
        app: Application,
        private val overlayAllowed: Boolean,
    ) : LiveOverlayController(app) {
        var showing = false
        var lastState: com.adamstudio.workspace.data.model.LiveSessionUiState? = null

        override fun canDrawOverlays(): Boolean = overlayAllowed
        override fun isVisible(): Boolean = showing
        override fun showOrUpdate(state: com.adamstudio.workspace.data.model.LiveSessionUiState) {
            if (!overlayAllowed) return
            showing = true
            lastState = state
        }
        override fun hide() {
            showing = false
        }
    }

    private class FakeActionExecutor : LiveDeviceActionExecutor(null) {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
            calls.add(name to argsJson)
            return LiveActionExecutionResult(
                summaryLabel = "Membuka YouTube",
                responseJson = JSONObject()
                    .put("ok", true)
                    .put("appName", "YouTube")
                    .put("packageName", "com.google.android.youtube"),
            )
        }
    }

    private class FakeCoordinatorHost(
        override val application: Application,
        override val scope: CoroutineScope,
        initialSettings: AppSettings,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()

        val settingsFlow = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings> = settingsFlow
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow("gemini-helium")
        val toasts = mutableListOf<String>()

        override fun currentSessionKey(): String = "new_1"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) { toasts.add(msg) }
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
        override fun cancelRecording() {}
    }
}
