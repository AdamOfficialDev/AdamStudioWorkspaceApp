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
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.data.remote.LiveToolCall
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
        assertEquals(750L, settled.last())
        assertEquals(2, frameRequests)
        assertTrue(urlRes.responseJson.has("screenAfter"))
        assertEquals("com.android.chrome", urlRes.responseJson.getJSONObject("screenAfter").getString("package"))
        assertEquals("real_display_0_1000", urlRes.responseJson.getJSONObject("screenAfter").getString("coordinateSpace"))

        // 10. Settle delay mapping check
        assertEquals(750L, LiveDeviceActionExecutor.settleDelayForAction("open_app"))
        assertEquals(280L, LiveDeviceActionExecutor.settleDelayForAction("tap_node"))
        assertEquals(380L, LiveDeviceActionExecutor.settleDelayForAction("swipe_scroll"))
        assertEquals(420L, LiveDeviceActionExecutor.settleDelayForAction("global_action"))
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
        assertEquals(25, LiveToolRegistry.DESCRIPTORS.size)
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
        assertEquals(750L, delays.last())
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
        val host = FakeCoordinatorHost(app, scope, AppSettings(apiKey = ""))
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
        host.settingsFlow.value = AppSettings(apiKey = "bad_key_1\ngood_key_2")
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
        LiveScreenShareBridge.onFrameEncoded?.invoke(byteArrayOf(5, 6, 7, 8))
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
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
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

    private class FakeLiveAudioEngine : LiveDuplexAudioEngine() {
        var muted = false
        var interruptCount = 0
        private var micCallback: ((ByteArray) -> Unit)? = null

        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean {
            micCallback = onMicChunk
            return true
        }

        fun emitMic(bytes: ByteArray) {
            if (!muted) micCallback?.invoke(bytes)
        }

        override fun setMicMuted(muted: Boolean) {
            this.muted = muted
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
