package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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

/**
 * Comprehensive Final End-to-End Verification Suite covering every feature & fix
 * delivered across this entire chat session:
 * 1. Adaptive human-like scrolling (alarm wheels, single-stroke, stagnant escalation)
 * 2. Anti-loop abort on user Home switch, planner failure stop, compact JSON snapshot, WhatsApp Status synonyms
 * 3. Real LiveSessionCoordinator Mode Obrolan / Mode Kendali audio gating & active mission preemption
 * 4. Real LiveSessionCoordinator auto-routing of Gemini 3.8 Live / Extended Thinking / custom Bidi models to WebSocket
 * 5. Full Compose E2E journey (mode bar, settings drawer, Gemini 3.8 WS ONLY guard, custom ID input, KUSTOM badge)
 * 6. Locked-session Compose E2E (Mode Kendali remains editable live while model ID input stays locked)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveSessionFinalEndToEndTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    private fun awaitCondition(timeoutMs: Long = 8_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.runCurrent()
            if (predicate()) return
            Thread.sleep(10L)
        }
        testDispatcher.scheduler.runCurrent()
        assertTrue("Timed out waiting for condition within ${timeoutMs}ms", predicate())
    }

    @Test
    fun `final E2E 1 - adaptive alarm wheel scrolling uses single continuous stroke and escalates stagnant lists`() = runTest {
        val wheelRect = Rect(260, 820, 440, 1240)
        val fullListRect = Rect(0, 0, 1080, 2200)
        assertTrue(LiveGeometryGuard.isWheelPickerContainer("android.widget.NumberPicker", "hour_picker", wheelRect, 1080, 2400))
        assertFalse(LiveGeometryGuard.isWheelPickerContainer("androidx.recyclerview.widget.RecyclerView", "feed", fullListRect, 1080, 2400))
        val wheelProfile = LiveGeometryGuard.computeAdaptiveScrollProfile("small", LiveGeometryGuard.ScrollContainerKind.WHEEL_PICKER, 0)
        assertEquals(0L, wheelProfile.timing.endHoldMs)
        assertTrue(wheelProfile.useSingleStroke)
        val escalatedListProfile = LiveGeometryGuard.computeAdaptiveScrollProfile("small", LiveGeometryGuard.ScrollContainerKind.LIST, 2)
        assertEquals(0L, escalatedListProfile.timing.endHoldMs)

        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = Shadows.shadowOf(service)
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())
        try {
            LiveDeviceControlBridge.setService(service)
            @Suppress("DEPRECATION")
            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.alarm"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            @Suppress("DEPRECATION")
            val minuteWheel = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.alarm"
                className = "android.widget.NumberPicker"
                viewIdResourceName = "com.example.alarm:id/minute_picker"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                setBoundsInScreen(Rect(580, 820, 760, 1240))
            }
            Shadows.shadowOf(root).addChild(minuteWheel)
            shadowSvc.setRootInActiveWindow(root)

            val initialGestures = shadowSvc.gesturesDispatched.size
            val deferred = CompletableDeferred<JSONObject>()
            val job = CoroutineScope(dispatcher).launch {
                deferred.complete(service.swipeDirection("down", "small"))
            }
            dispatcher.scheduler.runCurrent()
            mainLooperShadow.idle()
            dispatcher.scheduler.runCurrent()
            val last = shadowSvc.gesturesDispatched.last()
            assertEquals(1, last.description().strokeCount)
            last.callback().onCompleted(last.description())
            mainLooperShadow.idle()
            dispatcher.scheduler.runCurrent()
            job.join()

            val res = deferred.await()
            assertTrue(res.getBoolean("ok"))
            assertEquals("wheel_picker", res.getString("containerKind"))
            assertEquals("adaptive_momentum_scroll", res.getString("method"))
            assertEquals(initialGestures + 1, shadowSvc.gesturesDispatched.size)
        } finally {
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
        }

        val recordedEscalations = mutableListOf<String>()
        val stagnantSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.list"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(
                IndexedScreenNode(
                    index = 0, text = "Item Tetap", desc = "", hint = "", viewId = "row0",
                    className = "android.widget.TextView", packageName = "com.example.list",
                    windowType = "app", rect = Rect(0, 200, 1080, 320),
                    xNorm = 500, yNorm = 108, observedScreenW = 1080, observedScreenH = 2400,
                    clickable = true, longClickable = false, editable = false, scrollable = false, enabled = true,
                ),
            )
            override fun dumpScreenElements(maxElements: Int): JSONObject =
                JSONObject().put("ok", true).put("package", "com.example.list").put("elements", JSONArray())
            override suspend fun swipeDirection(direction: String, amount: String): JSONObject {
                recordedEscalations.add("base:$amount:0")
                return JSONObject().put("ok", true)
            }
            override suspend fun swipeDirectionAdaptive(direction: String, amount: String, escalationLevel: Int): JSONObject {
                recordedEscalations.add("adaptive:$amount:$escalationLevel")
                return JSONObject().put("ok", true)
            }
        }
        val stagnantRes = stagnantSvc.scrollUntilFound("Tidak Ada", "down", "small", maxScrolls = 8)
        assertTrue(stagnantRes.getBoolean("ok"))
        assertFalse(stagnantRes.getBoolean("found"))
        assertTrue(stagnantRes.getBoolean("reachedEndOfList"))
        assertEquals(3, stagnantRes.getInt("stagnantEscalations"))
        assertEquals(listOf("base:small:0", "adaptive:medium:1", "adaptive:large:2"), recordedEscalations)
    }

    @Test
    fun `final E2E 2 - anti-loop abort on user Home switch stops planner failure and matches WhatsApp Status accurately`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1. User switches to Home launcher mid-mission -> ABORTED, canContinue=false, ok=false
        var currentPkg = "com.google.android.deskclock"
        val switchSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = currentPkg
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("elementCount", 1)
                .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "13:50").put("px", 540).put("py", 1200)))
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "pkg=$currentPkg")
            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                currentPkg = "com.google.android.apps.nexuslauncher"
                return JSONObject().put("ok", true)
            }
        }
        var plannerCalls = 0
        val switchOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { switchSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ ->
                    plannerCalls++
                    Result.success("""{"done":false,"verification":"Clock open","summary":"Tap time","tool":"tap_node","args":{"index":0}}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val switchRes = switchOrch.executeStep("delegate_ui_mission", """{"goal":"Set alarm 13:50","max_steps":10}""").result.responseJson
        assertFalse(switchRes.getBoolean("ok"))
        assertFalse(switchRes.getBoolean("canContinue"))
        assertTrue(switchRes.getBoolean("abortedByUserAppSwitch"))
        assertEquals("ABORTED", switchRes.getString("taskState"))
        assertEquals(1, plannerCalls)

        // 2. Planner failure -> canContinue=false (no infinite loop)
        val failOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = {
                    object : LiveDeviceControlService() {
                        override fun getCurrentForegroundPackage(): String = "com.whatsapp"
                        override fun dumpScreenElements(maxElements: Int): JSONObject =
                            JSONObject().put("ok", true).put("package", "com.whatsapp").put("elementCount", 0).put("elements", JSONArray())
                        override fun extractScreenDigest(maxItems: Int): JSONObject =
                            JSONObject().put("ok", true).put("digestText", "WA")
                    }
                },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ -> Result.failure(IllegalStateException("timeout")) },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val failRes = failOrch.executeStep("delegate_ui_mission", """{"goal":"Buat status WA","max_steps":6}""").result.responseJson
        assertFalse(failRes.getBoolean("ok"))
        assertFalse(failRes.getBoolean("canContinue"))

        // 3. compactSnapshotSafe keeps JSON valid & flags truncation
        val bigElements = JSONArray()
        repeat(20) { i ->
            bigElements.put(
                JSONObject()
                    .put("index", i)
                    .put("text", "Tombol Status Nomor $i dengan label panjang")
                    .put("px", 500)
                    .put("py", 100 + i * 90)
                    .put("clickable", true),
            )
        }
        val compact = LiveHarnessOrchestrator.compactSnapshotSafe(
            JSONObject().put("package", "com.whatsapp").put("elementCount", 20).put("elements", bigElements),
            maxChars = 900,
        )
        val reparsed = JSONObject(compact.toString())
        assertTrue(reparsed.optBoolean("elementsTruncated", false))
        assertTrue(reparsed.getJSONArray("elements").length() in 1..19)
        assertEquals("com.whatsapp", reparsed.getString("package"))

        // 4. Tight 5-unit dedup grid preserves adjacent unlabeled icons & WhatsApp Status bilingual matching
        val k1 = LiveDeviceControlService.buildDedupKey("", "", "", "icon", 100, 900, editable = false, scrollable = false)
        val k2 = LiveDeviceControlService.buildDedupKey("", "", "", "icon", 109, 900, editable = false, scrollable = false)
        assertTrue(k1 != k2)

        assertTrue(
            LiveElementMatcher.scoreCandidate(
                query = "status", text = "Pembaruan", desc = "", hint = "",
                viewId = "updates_tab", clickable = true, editable = false,
                rect = Rect(270, 2180, 540, 2360), screenW = 1080, screenH = 2400,
            ) > 0,
        )
        assertTrue(
            LiveElementMatcher.scoreCandidate(
                query = "tulis status", text = "", desc = "Type a status", hint = "Type a status",
                viewId = "entry", clickable = true, editable = true,
                rect = Rect(40, 900, 1040, 1200), screenW = 1080, screenH = 2400,
            ) > 0,
        )
        assertTrue(
            LiveElementMatcher.scoreCandidate(
                query = "kirim status", text = "", desc = "Send", hint = "",
                viewId = "send_btn", clickable = true, editable = false,
                rect = Rect(900, 2100, 1020, 2220), screenW = 1080, screenH = 2400,
            ) > 0,
        )
    }

    @Test
    fun `final E2E 3 - real LiveSessionCoordinator gates audio in Mode Kendali unmutes on questions errors and Mode Obrolan and preempts stale missions`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FinalFakeHost(
            app,
            scope,
            AppSettings(
                apiKey = "AIzaFinalModeKey",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveInteractionMode = LiveInteractionMode.KENDALI,
                liveAutoOverlay = false,
            ),
        )
        val wsClient = FinalFakeWsClient()
        val audioEngine = FinalFakeAudioEngine()
        val missionEntered = CompletableDeferred<Unit>()
        val missionGate = CompletableDeferred<Unit>()
        val cancelledTools = mutableListOf<String>()
        val actionExec = object : LiveDeviceActionExecutor(null) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                return when (name) {
                    "delegate_ui_mission" -> {
                        missionEntered.complete(Unit)
                        try {
                            missionGate.await()
                            LiveActionExecutionResult("Mission done", JSONObject().put("ok", true))
                        } catch (e: CancellationException) {
                            cancelledTools.add(name)
                            throw e
                        }
                    }
                    "tap_screen" -> LiveActionExecutionResult("Tap gagal", JSONObject().put("ok", false).put("error", "Elemen tidak ada"))
                    else -> LiveActionExecutionResult("Buka $name", JSONObject().put("ok", true))
                }
            }
        }
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = audioEngine,
            overlayController = FinalFakeOverlayController(app),
            actionExecutor = actionExec,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            assertFalse(LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.KENDALI).contains("Skyvern", ignoreCase = true))
            assertFalse(LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.OBROLAN).contains("Skyvern", ignoreCase = true))

            coordinator.startLiveSession()
        awaitCondition { wsClient.lastCallbacks != null }
        wsClient.markReady()
        awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
        assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

        // 1. Pure command in Mode Kendali mutes output, drops PCM, and tags SILENT_MODE_NO_AUDIO
        wsClient.lastCallbacks?.onInputTranscription("buka alarm jam 13.50", finished = true)
        wsClient.lastCallbacks?.onAudioChunk(ByteArray(320), 24_000)
        assertTrue(wsClient.mutedHistory.last())
        assertEquals(0, audioEngine.enqueuedPcmCount)

        wsClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("cmd-1", "open_app", """{"app_name":"Alarm"}""")))
        awaitCondition { wsClient.toolResponses.any { it.first == "cmd-1" } }
        assertEquals("SILENT_MODE_NO_AUDIO", wsClient.toolResponses.first { it.first == "cmd-1" }.third.optString("speechPolicy"))

        // 2. Explicit question unmutes audio and lets PCM play
        wsClient.lastCallbacks?.onInputTranscription("menurut lu jam berapa bagusnya?", finished = true)
        wsClient.lastCallbacks?.onAudioChunk(ByteArray(320), 24_000)
        assertFalse(wsClient.mutedHistory.last())
        assertEquals(1, audioEngine.enqueuedPcmCount)

        // 3. Tool failure unmutes audio even in Mode Kendali
        wsClient.lastCallbacks?.onInputTranscription("ketuk tombol simpan", finished = true)
        wsClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("err-1", "tap_screen", """{"x":100,"y":200}""")))
        awaitCondition { wsClient.toolResponses.any { it.first == "err-1" } }
        assertFalse(wsClient.mutedHistory.last())

        // 4. Switching to Mode Obrolan mid-session immediately clears mute
        coordinator.selectLiveInteractionMode(LiveInteractionMode.OBROLAN)
        assertFalse(wsClient.mutedHistory.last())
        assertEquals(LiveInteractionMode.OBROLAN, coordinator.uiState.value.interactionMode)

        // 5. Preemption: incoming new action tool cancels active delegate_ui_mission
        wsClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("mission-1", "delegate_ui_mission", """{"goal":"Set alarm"}""")))
        awaitCondition { missionEntered.isCompleted }
        wsClient.lastCallbacks?.onToolCalls(listOf(LiveToolCall("override-1", "open_app", """{"app_name":"WhatsApp"}""")))
        awaitCondition { cancelledTools.contains("delegate_ui_mission") && wsClient.toolResponses.any { it.first == "override-1" } }

        // 6. Legacy JSON without liveInteractionMode defaults cleanly to OBROLAN
        val legacyDecoded = Json { ignoreUnknownKeys = true }.decodeFromString<AppSettings>("""{"apiKey":"k"}""")
        assertEquals(LiveInteractionMode.OBROLAN, legacyDecoded.liveInteractionMode)

        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `final E2E 4 - real LiveSessionCoordinator routes gemini-3_8-live extended thinking and custom Bidi models to WebSocket while preserving WebRTC`() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val host = FinalFakeHost(
            app,
            scope,
            AppSettings(
                apiKey = "AIzaFinalRoutingKey",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = LiveTransportMode.WEBRTC,
                liveAutoOverlay = false,
            ),
        )
        val wsClient = FinalFakeWsClient()
        val rtcClient = FinalFakeRtcTransport()
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            audioEngine = FinalFakeAudioEngine(),
            webRtcClient = rtcClient,
            overlayController = FinalFakeOverlayController(app),
            actionExecutor = object : LiveDeviceActionExecutor(null) {},
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            val bidiModels = listOf(
                LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID,
                LiveModelCatalog.GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID,
                "  MODELS/gemini-2.5-flash-native-audio-preview-09-2025  ",
            )
        bidiModels.forEachIndexed { idx, rawModel ->
            val expectedNormalized = LiveModelCatalog.normalizeLiveModelId(rawModel)
            coordinator.selectLiveModel(rawModel)
            runCurrent()
            assertEquals(expectedNormalized, coordinator.uiState.value.activeModelId)
            assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveTransportMode.WEBRTC, host.settingsFlow.value.liveTransportMode)

            coordinator.startLiveSession()
            awaitCondition { wsClient.connectCalls.size == idx + 1 }
            assertEquals(idx + 1, wsClient.connectCalls.size)
            assertEquals(0, rtcClient.connectCalls.size)
            wsClient.lastCallbacks?.onClosed(1000, "done")
            runCurrent()
        }

        coordinator.selectTransportMode(LiveTransportMode.WEBRTC)
        runCurrent()
        assertEquals(LiveTransportMode.WEBSOCKET, coordinator.uiState.value.activeTransportMode)

        coordinator.selectLiveModel(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
        runCurrent()
        assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
        coordinator.startLiveSession()
        awaitCondition { rtcClient.connectCalls.size == 1 }
        assertEquals(1, rtcClient.connectCalls.size)

        val setup38 = JSONObject(GeminiLiveProtocol.buildSetupJson(LiveSessionConfig(modelId = LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID)))
        assertEquals("models/gemini-3.8-live", setup38.getJSONObject("setup").getString("model"))
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-live-duplex-2"))
        val duplexPayload = JSONObject(GeminiLiveInteractionsProtocol.buildInteractionCreateJson(LiveSessionConfig(modelId = "models/gemini-live-duplex-2")))
        assertEquals("gemini-live-duplex-2", duplexPayload.getString("model"))

        } finally {
            coordinator.release()
            scope.cancel()
        }
    }

    @Test
    fun `final E2E 5 - Compose full user journey across LiveSessionSheet mode bar Gemini 3_8 WS ONLY guard and custom model ID input`() {
        var uiState by mutableStateOf(
            LiveSessionUiState(
                connectionState = LiveConnectionState.IDLE,
                activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                activeTransportMode = LiveTransportMode.WEBRTC,
                interactionMode = LiveInteractionMode.OBROLAN,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = uiState,
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = { modelId ->
                        val clean = LiveModelCatalog.normalizeLiveModelId(modelId)
                        uiState = uiState.copy(
                            activeModelId = clean,
                            activeTransportMode = if (LiveModelCatalog.supportsInteractionsWebRtc(clean)) LiveTransportMode.WEBRTC else LiveTransportMode.WEBSOCKET,
                        )
                    },
                    onSelectVoice = {},
                    onSelectInteractionMode = { mode -> uiState = uiState.copy(interactionMode = mode) },
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_mode_toggle_kendali").assertIsDisplayed().performClick()
        assertEquals(LiveInteractionMode.KENDALI, uiState.interactionMode)
        composeTestRule.onNodeWithTag("live_mode_toggle_obrolan").performClick()
        assertEquals(LiveInteractionMode.OBROLAN, uiState.interactionMode)

        composeTestRule.onNodeWithTag("live_config_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_model_option_${LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID}")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(LiveModelCatalog.GEMINI_38_LIVE_MODEL_ID, uiState.activeModelId)
        composeTestRule.onNodeWithTag("live_transport_option_webrtc").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_transport_option_websocket").assertIsEnabled()
        composeTestRule.onNodeWithText("WS ONLY").assertIsDisplayed()

        composeTestRule.onNodeWithTag("live_model_custom_input")
            .performScrollTo()
            .performTextReplacement("  MODELS/gemini-2.5-flash-native-audio-preview-09-2025  ")
        composeTestRule.onNodeWithText("Protokol: BidiGenerateContent", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals("gemini-2.5-flash-native-audio-preview-09-2025", uiState.activeModelId)
        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertIsDisplayed()

        composeTestRule.onNodeWithTag("live_model_option_${LiveModelCatalog.DEFAULT_LIVE_MODEL_ID}")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertDoesNotExist()
        composeTestRule.onNodeWithTag("live_transport_option_webrtc").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `final E2E 6 - Compose locked session keeps Mode Kendali editable live while locking custom model ID controls`() {
        var mode by mutableStateOf(LiveInteractionMode.OBROLAN)
        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-2.5-flash-native-audio-preview-09-2025",
                        activeTransportMode = LiveTransportMode.WEBSOCKET,
                        voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = LiveModelCatalog.DEFAULT_FPS,
                        streamJpegQuality = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
                        streamMaxEdgePx = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
                        customSystemInstruction = "",
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = true,
                        interactionMode = mode,
                    ),
                    statusAccent = Color(0xFF10B981),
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
                    onSelectInteractionMode = { mode = it },
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_model_custom_active_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_model_custom_input").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("live_model_custom_apply_button").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Terkunci selama sesi aktif").assertIsDisplayed()

        composeTestRule.onNodeWithTag("live_settings_list").performScrollToKey("section_interaction_mode")
        composeTestRule.onNodeWithTag("live_mode_option_kendali").performClick()
        assertEquals(LiveInteractionMode.KENDALI, mode)
    }

    private class FinalFakeWsClient : GeminiLiveClient(OkHttpClient()) {
        val connectCalls = mutableListOf<String>()
        val toolResponses = mutableListOf<Triple<String, String, JSONObject>>()
        val mutedHistory = mutableListOf<Boolean>()
        var lastCallbacks: GeminiLiveCallbacks? = null
        private var connected = false

        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean get() = true

        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            connectCalls.add(config.modelId)
            lastCallbacks = callbacks
            connected = true
        }
        fun markReady() { lastCallbacks?.onSetupComplete() }
        override fun setOutputAudioMuted(muted: Boolean) { mutedHistory.add(muted) }
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }
        override fun sendTextMessage(text: String): Boolean = true
        override fun disconnect() { connected = false }
    }

    private class FinalFakeRtcTransport : LiveSessionTransport {
        val connectCalls = mutableListOf<String>()
        override val ownsAudioPipeline: Boolean = true
        override val supportsTextInput: Boolean = false
        override val isConnected: Boolean get() = connectCalls.isNotEmpty()
        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            connectCalls.add(config.modelId)
        }
        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = false
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = false
        override fun sendTextMessage(text: String): Boolean = false
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = false
        override fun disconnect() {}
    }

    private class FinalFakeAudioEngine : LiveDuplexAudioEngine() {
        var enqueuedPcmCount = 0
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
        override fun enqueueOutputPcm(pcmBytes: ByteArray, sampleRateHz: Int) { enqueuedPcmCount++ }
        override fun interruptPlayback() {}
        override fun stop() {}
    }

    private class FinalFakeOverlayController(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun isVisible(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FinalFakeHost(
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
        override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)

        override fun currentSessionKey(): String = "final_e2e"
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
}
