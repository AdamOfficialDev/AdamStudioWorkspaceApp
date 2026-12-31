package com.adamstudio.workspace

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unified End-to-End Verification Suite covering the complete feature arc across this session:
 * 1. Fast closed-loop UI Navigator + user cancellation + mission preemption (never stuck).
 * 2. Flexible manual UI sub-agent model + thinkingLevel (NO deprecated temperature anywhere).
 * 3. Human-paced gentle scrolling, adaptive mission continuation, & Android OS system control.
 * 4. Per-pixel Portrait & Landscape calibration (`px`/`py`/`coord_space`), horizontal vs vertical
 *    `scrollAxis` routing + mismatch warning, and exact target-reach stop (Alarm 10:00 AM, zero overshoot).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionFullCycleLiveE2eVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    @Config(qualifiers = "w800dp-h360dp-xxhdpi")
    fun `full vertical slice SettingsStore to LiveSessionCoordinator to HTTP SubAgent to Landscape 2400x1080 Alarm 10_00 AM stops with zero overshoot`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settingsStore = SettingsStore(app)
        val saved = AppSettings(
            apiKey = "AIzaFullCycleTestKey",
            liveTransportMode = LiveTransportMode.WEBSOCKET,
            liveAutoOverlay = false,
            liveDeviceControlEnabled = true,
            liveUiSubAgentModel = "models/gemini-custom-navigator",
            liveUiSubAgentThinkingLevel = ThinkingLevel.LOW,
        )
        runBlocking { settingsStore.saveSettings(saved) }
        val reloaded = runBlocking { settingsStore.settingsFlow.first() }
        assertEquals("gemini-custom-navigator", reloaded.liveUiSubAgentModel)
        assertEquals(ThinkingLevel.LOW, reloaded.liveUiSubAgentThinkingLevel)

        val settingsFlow = MutableStateFlow(reloaded)
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val rawSvc = controller.get()
        val shadowSvc = Shadows.shadowOf(rawSvc)
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())

        var alarmHour = 8
        var savedAlarm = false
        var savedHourAtTap = -1

        var seenGestures = 0
        fun pumpGesturesAndMainLooper() {
            mainLooperShadow.idle()
            val cur = shadowSvc.gesturesDispatched
            if (cur.size > seenGestures) {
                val pending = cur.subList(seenGestures, cur.size).toList()
                seenGestures = cur.size
                pending.forEach { dispatched ->
                    val points = Shadows.shadowOf(dispatched.description().getStroke(0).path).points
                    val firstPt = points.firstOrNull()
                    val lastPt = points.lastOrNull()
                    if (firstPt != null && lastPt != null) {
                        if (firstPt.x in 720f..920f && firstPt.y > lastPt.y + 40f) {
                            alarmHour += 1
                            shadowSvc.setRootInActiveWindow(buildLandscapeAlarmTree(alarmHour, savedAlarm))
                        } else if (firstPt.x in 1680f..1960f && firstPt.y in 860f..980f) {
                            savedHourAtTap = alarmHour
                            savedAlarm = true
                            shadowSvc.setRootInActiveWindow(buildLandscapeAlarmTree(alarmHour, savedAlarm))
                        }
                    }
                    dispatched.callback().onCompleted(dispatched.description())
                }
                mainLooperShadow.idle()
            }
        }

        val capturedUrls = CopyOnWriteArrayList<String>()
        val capturedPayloads = CopyOnWriteArrayList<JSONObject>()

        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                capturedUrls.add(req.url.toString())
                capturedPayloads.add(JSONObject(sink.readUtf8()))

                val decisionJson = when {
                    alarmHour < 10 -> """{"done":false,"verification":"Hour at $alarmHour","summary":"Geser kolom jam ke 10","tool":"drag_swipe","args":{"start_px":820,"start_py":640,"end_px":820,"end_py":440,"coord_space":"pixel","duration_ms":300}}"""
                    !savedAlarm -> """{"done":false,"verification":"Hour reached 10 — STOP scrolling and tap Save","summary":"Ketuk Simpan di landscape pixel","tool":"tap_screen","args":{"px":1820,"py":920,"coord_space":"pixel"}}"""
                    else -> """{"done":true,"verification":"Alarm 10:00 AM tersimpan","summary":"Alarm jam 10:00 pagi berhasil disetel"}"""
                }
                val responseJson = JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", decisionJson)),
                            ),
                        ),
                    ),
                )
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val harnessRt = HarnessRuntime(
            quickClient = okHttp,
            streamClient = okHttp,
            gitHubClient = GitHubClient(okHttp),
            daytonaClient = DaytonaClient(okHttp),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(settingsStore),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )

        val liveClient = RecordingLiveClient()
        val actionExecutor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
            onRequestImmediateFrame = {},
            harnessRuntimeProvider = { harnessRt },
            settingsProvider = { settingsFlow.value },
            latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), alarmHour.toByte()) },
        )

        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settingsFlow, settingsStore),
            keyPoolManager = KeyPoolCooldownManager(settingsStore),
            liveClient = liveClient,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = actionExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            LiveDeviceControlBridge.setService(rawSvc)
            LiveScreenShareBridge.setSharingActive(true, "768×346")
            LiveScreenShareBridge.updateCaptureGeometry(
                displayWidthPx = 2400,
                displayHeightPx = 1080,
                frameWidthPx = 768,
                frameHeightPx = 346,
                rotationDegrees = 90,
                orientation = LiveDisplayGeometry.ORIENTATION_LANDSCAPE,
            )
            shadowSvc.setRootInActiveWindow(buildLandscapeAlarmTree(alarmHour, savedAlarm))

            coordinator.startLiveSession()
            awaitTrue { liveClient.lastCallbacks != null }
            liveClient.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            liveClient.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("alarm_1", "delegate_ui_mission", """{"goal":"Set alarm jam 10:00 pagi","max_steps":6}""")),
            )

            awaitTrue(timeoutMs = 5_000L) {
                pumpGesturesAndMainLooper()
                liveClient.toolResponses.any { it.first == "alarm_1" }
            }
            val resp = liveClient.toolResponses.first { it.first == "alarm_1" }.third

            assertTrue("Expected full vertical slice mission ok=true, got $resp", resp.getBoolean("ok"))
            assertTrue(resp.getBoolean("completed"))
            assertEquals(10, alarmHour)
            assertEquals(10, savedHourAtTap)
            assertTrue(savedAlarm)

            // Verify every HTTP call used custom sub-agent model + thinkingLevel=LOW and ZERO temperature
            assertTrue(capturedUrls.isNotEmpty())
            assertTrue(capturedUrls.all { it.contains("/models/gemini-custom-navigator:generateContent") })
            assertTrue(
                capturedPayloads.all { body ->
                    val gen = body.getJSONObject("generationConfig")
                    !gen.has("temperature") &&
                        gen.getJSONObject("thinkingConfig").getString("thinkingLevel") == "LOW"
                },
            )
            val firstPrompt = capturedPayloads[0]
                .getJSONArray("contents")
                .getJSONObject(0)
                .getJSONArray("parts")
                .toString()
            assertTrue(firstPrompt.contains("DISPLAY: 2400x1080px | ORIENTATION: landscape (90deg) | IMAGE_FRAME: 768x346px"))
            assertTrue(firstPrompt.contains("SCROLL_CONTAINERS:"))
            assertTrue(firstPrompt.contains("STOP-AT-TARGET RULE"))

            // Coordinator resets executing state cleanly after completion
            awaitTrue { !coordinator.uiState.value.isExecutingAction }
            assertTrue(coordinator.uiState.value.deviceActionsExecuted >= 1)

            coordinator.release()
        } finally {
            LiveScreenShareBridge.setSharingActive(false)
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
            scope.cancel()
        }
    }

    @Test
    fun `cancel mid-mission, preemption, Live settings UI without temperature, and host-safe global actions all pass together`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaCancelTestKey",
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveAutoOverlay = false,
                liveDeviceControlEnabled = true,
            ),
        )
        val firstHttpStarted = CountDownLatch(1)
        val firstHttpCancelled = CountDownLatch(1)

        // Real HTTP interceptor holding first request until cancelled -> proves real HTTP/coroutine cancellation never hangs!
        val cancelableOkHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val call = chain.call()
                firstHttpStarted.countDown()
                val deadline = System.currentTimeMillis() + 5_000L
                while (!call.isCanceled() && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(20L)
                    } catch (_: InterruptedException) {
                        firstHttpCancelled.countDown()
                        throw CancellationException("interrupted")
                    }
                }
                if (call.isCanceled()) firstHttpCancelled.countDown()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(499)
                    .message("Cancelled")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val harnessRt = HarnessRuntime(
            quickClient = cancelableOkHttp,
            streamClient = cancelableOkHttp,
            gitHubClient = GitHubClient(cancelableOkHttp),
            daytonaClient = DaytonaClient(cancelableOkHttp),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val rawSvc = controller.get()
        Shadows.shadowOf(rawSvc).setRootInActiveWindow(
            AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.demo"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            },
        )
        val client = RecordingLiveClient()
        val actionExecutor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
            onRequestImmediateFrame = {},
            harnessRuntimeProvider = { harnessRt },
            settingsProvider = { settingsFlow.value },
            latestFrameJpegProvider = { null },
        )
        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settingsFlow, SettingsStore(app)),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = client,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = actionExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            LiveDeviceControlBridge.setService(rawSvc)
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            client.lastCallbacks?.onToolCalls(
                listOf(LiveToolCall("hang_http", "delegate_ui_mission", """{"goal":"Buka menu lambat","max_steps":3}""")),
            )
            assertTrue("HTTP planner call should start promptly", firstHttpStarted.await(3, TimeUnit.SECONDS))
            awaitTrue { coordinator.uiState.value.isExecutingAction }

            coordinator.cancelActiveToolAction()
            assertTrue("Active OkHttp call must be cancelled immediately", firstHttpCancelled.await(2, TimeUnit.SECONDS))
            assertFalse(coordinator.uiState.value.isExecutingAction)
            assertEquals("Aksi dibatalkan", coordinator.uiState.value.lastDeviceAction)
            awaitTrue { client.toolResponses.any { it.first == "hang_http" } }
            val cancelledResp = client.toolResponses.first { it.first == "hang_http" }.third
            assertFalse(cancelledResp.getBoolean("ok"))
            assertTrue(cancelledResp.getBoolean("cancelledByUser"))

            coordinator.release()
        } finally {
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
            scope.cancel()
        }

        // Compose Live Settings UI check: custom manual model + thinkingLevel work without any temperature UI
        var updatedModel = ""
        var updatedLevel: ThinkingLevel? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Puck",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 1,
                        streamJpegQuality = 70,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        uiSubAgentModel = "",
                        uiSubAgentDefaultModel = ModelCatalog.DEFAULT_FAST_MODEL_ID,
                        uiSubAgentThinkingLevel = ThinkingLevel.OFF,
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = {},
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
                    onUpdateSystemInstruction = {},
                    onUpdateUiSubAgentModel = { updatedModel = it },
                    onSelectUiSubAgentThinkingLevel = { updatedLevel = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("live_ui_subagent_temp_slider").assertCountEquals(0)
        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_model_input"))
        composeTestRule.onNodeWithTag("live_ui_subagent_model_input").performTextReplacement("models/my-custom-flash")
        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_thinking_medium"))
        composeTestRule.onNodeWithTag("live_ui_subagent_thinking_medium").performClick()
        assertEquals("models/my-custom-flash", updatedModel)
        assertEquals(ThinkingLevel.MEDIUM, updatedLevel)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `Portrait 1080x2400 axis detection, adaptive retry continuation, host-safe Android close_app, and 53-tool contract stay intact`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1. Canonical 53-tool registry invariant
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS)
        val declCount = GeminiLiveProtocol.buildDeviceControlToolsJson()
            .getJSONObject(0)
            .getJSONArray("functionDeclarations")
            .length()
        assertEquals(53, declCount)

        // 2. Portrait Accessibility dual-axis verification (Horizontal ViewPager2 + Vertical RecyclerView)
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val svc = controller.get()
        val shadowSvc = Shadows.shadowOf(svc)
        try {
            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.feed"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            val bannerPager = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.feed"
                className = "androidx.viewpager2.widget.ViewPager2"
                viewIdResourceName = "com.example.feed:id/top_carousel"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
                setBoundsInScreen(Rect(0, 140, 1080, 440))
            }
            val verticalList = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.feed"
                className = "androidx.recyclerview.widget.RecyclerView"
                viewIdResourceName = "com.example.feed:id/vertical_feed"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                setBoundsInScreen(Rect(0, 500, 1080, 2240))
            }
            Shadows.shadowOf(root).addChild(bannerPager)
            Shadows.shadowOf(root).addChild(verticalList)
            shadowSvc.setRootInActiveWindow(root)

            val snap = svc.dumpScreenElements(40)
            assertTrue(snap.getBoolean("ok"))
            assertEquals("portrait", snap.getString("orientation"))
            val containers = snap.getJSONArray("scrollContainers")
            assertEquals(2, containers.length())
            val axisMap = (0 until containers.length()).associate { idx ->
                val obj = containers.getJSONObject(idx)
                obj.getString("viewId") to obj.getString("axis")
            }
            assertEquals(LiveGeometryGuard.SCROLL_AXIS_HORIZONTAL, axisMap["top_carousel"])
            assertEquals(LiveGeometryGuard.SCROLL_AXIS_VERTICAL, axisMap["vertical_feed"])
        } finally {
            controller.destroy()
        }

        // 3. Adaptive continuation + HTTP retry across real LiveSubAgentEngine -> HTTP -> LiveDeviceControlService
        var currentPage = 0
        val persistentSvc = object : LiveDeviceControlService() {
            init { attachBaseContext(app) }
            val globals = mutableListOf<Int>()
            override fun getCurrentForegroundPackage(): String = app.packageName
            override fun dispatchSystemGlobalAction(actionCode: Int): Boolean {
                globals.add(actionCode)
                return true
            }
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.settings")
                    .put("orientation", "portrait")
                    .put("screenWidthPx", 1080)
                    .put("screenHeightPx", 2400)
                    .put("elementCount", 1)
                    .put(
                        "elements",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("text", "Step_$currentPage")
                                .put("px", 540)
                                .put("py", 900)
                                .put("clickable", true),
                        ),
                    )
            }
            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                currentPage += 1
                return JSONObject().put("ok", true)
            }
        }

        val httpAttempt = AtomicInteger(0)
        val retryClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val n = httpAttempt.incrementAndGet()
                when (n) {
                    1 -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Busy")
                        .body("""{"error":{"message":"transient"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    2 -> {
                        val txt = """{"candidates":[{"content":{"parts":[{"text":"bukan json valid"}]}}]}"""
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(txt.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> {
                        val decision = if (currentPage < 3) {
                            """{"done":false,"verification":"page $currentPage","summary":"Lanjut step $currentPage","tool":"tap_node","args":{"index":0}}"""
                        } else {
                            """{"done":true,"verification":"page 3 confirmed","summary":"Pengaturan selesai"}"""
                        }
                        val body = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", decision))),
                                ),
                            ),
                        ).toString()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val rt = HarnessRuntime(
            quickClient = retryClient,
            streamClient = retryClient,
            gitHubClient = GitHubClient(retryClient),
            daytonaClient = DaytonaClient(retryClient),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )
        LiveDeviceControlBridge.setService(persistentSvc)
        try {
            val exec = LiveDeviceActionExecutor(
                context = app,
                settleDelayFn = {},
                onRequestImmediateFrame = {},
                harnessRuntimeProvider = { rt },
                settingsProvider = { AppSettings(apiKey = "AIzaRetryKey") },
                latestFrameJpegProvider = { null },
            )
            // Initial max_steps=2 forces adaptive step extension + HTTP 503 retry + malformed JSON retry
            val missionRes = exec.execute("delegate_ui_mission", """{"goal":"Selesaikan 3 langkah","max_steps":2}""").responseJson
            assertTrue(missionRes.getBoolean("ok"))
            assertTrue(missionRes.getBoolean("completed"))
            assertTrue(missionRes.getInt("progressExtensionsUsed") >= 1)
            assertEquals(3, currentPage)

            // close_app protects Adam Studio host when in foreground
            val closeHost = exec.execute("global_action", """{"action":"close_app"}""").responseJson
            assertTrue(closeHost.getBoolean("ok"))
            assertEquals("home_protect_live_host", closeHost.getString("method"))
            assertTrue(persistentSvc.globals.contains(AccessibilityService.GLOBAL_ACTION_HOME))
        } finally {
            LiveDeviceControlBridge.setService(null)
        }
    }

    private fun buildLandscapeAlarmTree(hour: Int, saved: Boolean): AccessibilityNodeInfo {
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.deskclock"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 2400, 1080))
        }
        val hourWheel = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.deskclock"
            className = "android.widget.NumberPicker"
            viewIdResourceName = "com.android.deskclock:id/hour_wheel"
            text = String.format("%02d", hour)
            isScrollable = true
            isVisibleToUser = true
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
            setBoundsInScreen(Rect(720, 320, 920, 760))
        }
        val minWheel = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.deskclock"
            className = "android.widget.NumberPicker"
            viewIdResourceName = "com.android.deskclock:id/minute_wheel"
            text = "00"
            isScrollable = true
            isVisibleToUser = true
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
            setBoundsInScreen(Rect(980, 320, 1180, 760))
        }
        val amBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.deskclock"
            className = "android.widget.Button"
            text = "AM"
            isClickable = true
            isCheckable = true
            isChecked = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(1260, 480, 1420, 600))
        }
        val saveBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.deskclock"
            className = "android.widget.Button"
            text = if (saved) "Saved" else "Save"
            isClickable = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(1700, 860, 1940, 980))
        }
        Shadows.shadowOf(root).apply {
            addChild(hourWheel)
            addChild(minWheel)
            addChild(amBtn)
            addChild(saveBtn)
        }
        return root
    }

    private fun awaitTrue(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
        var lastCallbacks: GeminiLiveCallbacks? = null
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        @Volatile private var connected = false

        override val isConnected: Boolean get() = connected

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            lastCallbacks = callbacks
            connected = true
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }

        override fun disconnect() {
            connected = false
        }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun currentRouteLabel(): String = "Speaker"
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun stop() {}
    }

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        override val settings: MutableStateFlow<AppSettings>,
        override val settingsStore: SettingsStore,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: com.adamstudio.workspace.data.local.StudioRepository get() = error("unused")
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks = ConcurrentHashMap<String, MutexProxyPlaceholder>()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow("gemini-3.8-flash")
        override fun currentSessionKey(): String = "new"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(
            convId: String,
            fallback: Conversation?,
            transform: (Conversation) -> Conversation,
        ): Conversation? = null
        override fun mutateComposerStateFor(
            sessionKey: String,
            transform: (SessionComposerState) -> SessionComposerState,
        ): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settings.value = next }
        override fun cancelRecording() {}
    }
}

private typealias MutexProxyPlaceholder = kotlinx.coroutines.sync.Mutex
