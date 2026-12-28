package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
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
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveUiNavigatorSpeedAndCancelTest {

    @Test
    fun `SingleTurnAiService sends OFF thinkingConfig for flash, MINIMAL for helium, and caps key attempts`() = runBlocking {
        val capturedPayloads = mutableListOf<JSONObject>()
        val capturedUrls = mutableListOf<String>()
        val failClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                capturedPayloads.add(JSONObject(sink.readUtf8()))
                capturedUrls.add(req.url.toString())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("""{"error":{"message":"busy"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val rt = HarnessRuntime(
            quickClient = failClient,
            streamClient = failClient,
            gitHubClient = GitHubClient(failClient),
            daytonaClient = DaytonaClient(failClient),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )

        // 1. Flash model gets thinkingLevel = OFF and maxKeyAttempts = 2 out of 4 keys
        val flashRes = SingleTurnAiService.generateSingleTurnText(
            runtime = rt,
            prompt = "tap +",
            preferredModel = "gemini-3.8-flash",
            rawApiKeys = "Key1\nKey2\nKey3\nKey4",
            maxTokens = 700,
            temperature = 0.0,
            thinkingLevel = ThinkingLevel.OFF,
            callTimeoutMs = 14_000L,
            maxKeyAttempts = 2,
        )
        assertTrue(flashRes.isFailure)
        assertEquals(2, capturedPayloads.size)
        val flashThinking = capturedPayloads[0].getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(false, flashThinking.getBoolean("includeThoughts"))
        assertEquals("OFF", flashThinking.getString("thinkingLevel"))

        // 2. Helium model (cannot disable thinking) auto-resolves OFF -> MINIMAL
        capturedPayloads.clear()
        val heliumRes = SingleTurnAiService.generateSingleTurnText(
            runtime = rt,
            prompt = "tap +",
            preferredModel = "gemini-helium",
            rawApiKeys = "Key1",
            maxTokens = 700,
            temperature = 0.0,
            thinkingLevel = ThinkingLevel.OFF,
            callTimeoutMs = 14_000L,
            maxKeyAttempts = 2,
        )
        assertTrue(heliumRes.isFailure)
        val heliumThinking = capturedPayloads[0].getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(false, heliumThinking.getBoolean("includeThoughts"))
        assertEquals("MINIMAL", heliumThinking.getString("thinkingLevel"))
    }

    @Test
    fun `encodeArgbFrameToJpeg downscales oversized WebRTC frame cleanly when maxEdgePx is set`() {
        val pixels = IntArray(800 * 1600) { 0xFF224466.toInt() }
        val full = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(pixels, 800, 1600),
            jpegQuality = 78,
        )
        val downscaled = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = LiveScreenFrameEncoder.ArgbFrame(pixels, 800, 1600),
            jpegQuality = 68,
            maxEdgePx = 640,
        )
        assertNotNull(full)
        assertNotNull(downscaled)
        assertTrue(downscaled!!.size <= full!!.size)
    }

    @Test
    fun `UI Navigator emits live step progress, includes wheel drag_swipe rules, and propagates cancellation`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val progressEvents = mutableListOf<String>()
        var capturedPrompt = ""
        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.alarmy.app"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.alarmy.app")
                .put("elementCount", 1)
                .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "03").put("bounds", Rect(200, 400, 400, 700).toShortString())))
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Wake-up alarm 03:22")
        }

        // 1. Happy path verifies progress callback & compact wheel picker prompt
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { byteArrayOf(1, 2, 3) },
                onUiMissionProgress = { progressEvents.add(it) },
                uiPlannerWithImage = { prompt, _ ->
                    capturedPrompt = prompt
                    Result.success("""{"done":true,"verification":"confirmed","summary":"OK"}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val okRes = orch.executeStep("delegate_ui_mission", """{"goal":"Set 12:50","max_steps":4}""")
        assertTrue(okRes.result.responseJson.getBoolean("ok"))
        assertTrue(progressEvents.any { it.contains("UI 1/4") })
        assertTrue(capturedPrompt.contains("drag_swipe"))
        assertTrue(capturedPrompt.contains("WHEEL / ROLLER PICKERS"))

        // 2. CancellationException inside frame provider / planner MUST propagate instead of being swallowed
        var threwCancel = false
        val cancelOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { throw CancellationException("user cancelled") },
                uiPlannerWithImage = { _, _ -> error("should not be reached") },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        try {
            cancelOrch.executeStep("delegate_ui_mission", """{"goal":"Set 12:50","max_steps":4}""")
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue("Expected CancellationException to propagate immediately", threwCancel)
    }

    @Test
    fun `coordinator cancels stuck UI mission cleanly, preempts superseded mission, and cancels on screen share pause`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaTestKey",
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveAutoOverlay = false,
                liveDeviceControlEnabled = true,
            ),
        )
        val client = RecordingLiveClient()
        val missionStarted = CountDownLatch(1)
        val secondMissionStarted = CountDownLatch(1)
        val callCounter = AtomicInteger(0)

        val exec = object : LiveDeviceActionExecutor(app) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                val n = callCounter.incrementAndGet()
                val args = JSONObject(argsJson)
                if (args.optString("goal").contains("HANG")) {
                    missionStarted.countDown()
                    awaitCancellation()
                }
                if (args.optString("goal").contains("PREEMPT_NEW")) {
                    secondMissionStarted.countDown()
                    return LiveActionExecutionResult(
                        summaryLabel = "UI Mission selesai",
                        responseJson = JSONObject().put("ok", true).put("completed", true).put("callNum", n),
                    )
                }
                return LiveActionExecutionResult("OK", JSONObject().put("ok", true))
            }
        }

        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settings),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = client,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = exec,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1. User cancels a stuck mission via cancelActiveToolAction()
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("m1", "delegate_ui_mission", """{"goal":"HANG_1"}""")))
            assertTrue(missionStarted.await(2, TimeUnit.SECONDS))
            awaitTrue { coordinator.uiState.value.isExecutingAction }

            coordinator.cancelActiveToolAction()
            assertFalse(coordinator.uiState.value.isExecutingAction)
            assertEquals("Aksi dibatalkan", coordinator.uiState.value.lastDeviceAction)
            awaitTrue { client.toolResponses.any { it.first == "m1" } }
            val m1Resp = client.toolResponses.first { it.first == "m1" }.third
            assertFalse(m1Resp.getBoolean("ok"))
            assertTrue(m1Resp.getBoolean("cancelledByUser"))

            // 2. A newer delegate_ui_mission immediately preempts an older stuck mission
            val hang2Latch = CountDownLatch(1)
            val exec2 = object : LiveDeviceActionExecutor(app) {
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    val goal = JSONObject(argsJson).optString("goal")
                    return if (goal == "HANG_2") {
                        hang2Latch.countDown()
                        awaitCancellation()
                    } else {
                        secondMissionStarted.countDown()
                        LiveActionExecutionResult("Set 12:50", JSONObject().put("ok", true).put("completed", true))
                    }
                }
            }
            val client2 = RecordingLiveClient()
            val coordinator2 = LiveSessionCoordinator(
                host = FakeHost(app, scope, settings),
                keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
                liveClient = client2,
                audioEngine = NoOpAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = exec2,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )
            coordinator2.startLiveSession()
            awaitTrue { client2.lastCallbacks != null }
            client2.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator2.uiState.value.connectionState == LiveConnectionState.LIVE }

            client2.lastCallbacks?.onToolCalls(listOf(LiveToolCall("m2", "delegate_ui_mission", """{"goal":"HANG_2"}""")))
            assertTrue(hang2Latch.await(2, TimeUnit.SECONDS))

            client2.lastCallbacks?.onToolCalls(listOf(LiveToolCall("m3", "delegate_ui_mission", """{"goal":"PREEMPT_NEW"}""")))
            assertTrue("New mission must preempt old stuck mission immediately", secondMissionStarted.await(2, TimeUnit.SECONDS))
            awaitTrue { client2.toolResponses.any { it.first == "m2" } && client2.toolResponses.any { it.first == "m3" } }
            assertTrue(client2.toolResponses.first { it.first == "m2" }.third.getBoolean("cancelledByUser"))
            assertTrue(client2.toolResponses.first { it.first == "m3" }.third.getBoolean("ok"))

            // 3. stopScreenSharingOnly() cancels any active delegate_ui_mission
            val hang3Latch = CountDownLatch(1)
            val exec3 = object : LiveDeviceActionExecutor(app) {
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    hang3Latch.countDown()
                    awaitCancellation()
                }
            }
            val client3 = RecordingLiveClient()
            val coordinator3 = LiveSessionCoordinator(
                host = FakeHost(app, scope, settings),
                keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
                liveClient = client3,
                audioEngine = NoOpAudioEngine(app),
                overlayController = NoOpOverlay(app),
                actionExecutor = exec3,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )
            coordinator3.startLiveSession()
            awaitTrue { client3.lastCallbacks != null }
            client3.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator3.uiState.value.connectionState == LiveConnectionState.LIVE }

            client3.lastCallbacks?.onToolCalls(listOf(LiveToolCall("m4", "delegate_ui_mission", """{"goal":"HANG_3"}""")))
            assertTrue(hang3Latch.await(2, TimeUnit.SECONDS))
            coordinator3.stopScreenSharingOnly()
            awaitTrue { client3.toolResponses.any { it.first == "m4" } }
            assertTrue(client3.toolResponses.first { it.first == "m4" }.third.getBoolean("cancelledByUser"))

            coordinator.release()
            coordinator2.release()
            coordinator3.release()
        } finally {
            scope.cancel()
        }
    }

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
        var lastCallbacks: GeminiLiveCallbacks? = null
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connected = false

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
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: com.adamstudio.workspace.data.local.StudioRepository get() = error("unused")
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks = ConcurrentHashMap<String, Mutex>()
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
