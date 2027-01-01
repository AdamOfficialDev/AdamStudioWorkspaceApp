package com.adamstudio.workspace

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.webrtc.DataChannel
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveDuplexTransportAndVerificationE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.telemetry.reset()
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.telemetry.reset()
    }

    @Test
    fun `attachEventsChannel keeps OPEN local channel, ignores stale remote close, promotes fallback, and disposes both on disconnect`() {
        val client = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))
        val genField = GeminiLiveWebRtcClient::class.java.getDeclaredField("generationCounter").apply { isAccessible = true }
        val activeField = GeminiLiveWebRtcClient::class.java.getDeclaredField("eventsChannel").apply { isAccessible = true }
        val openField = GeminiLiveWebRtcClient::class.java.getDeclaredField("eventsChannelOpen").apply { isAccessible = true }
        val setupField = GeminiLiveWebRtcClient::class.java.getDeclaredField("setupCompleteDispatched").apply { isAccessible = true }
        val remoteAnswerField = GeminiLiveWebRtcClient::class.java.getDeclaredField("remoteAnswerApplied").apply { isAccessible = true }

        val myGen = (genField.get(client) as AtomicLong).incrementAndGet()
        (remoteAnswerField.get(client) as AtomicBoolean).set(true)

        val closedReasons = CopyOnWriteArrayList<Pair<Int, String>>()
        val setupCount = AtomicInteger(0)
        val inputTx = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val outputTx = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val receivedCalls = CopyOnWriteArrayList<LiveToolCall>()
        val callbacks = object : NoOpGeminiLiveCallbacks() {
            override fun onSetupComplete() { setupCount.incrementAndGet() }
            override fun onInputTranscription(text: String, finished: Boolean) { inputTx.add(text to finished) }
            override fun onOutputTranscription(text: String, finished: Boolean) { outputTx.add(text to finished) }
            override fun onToolCalls(calls: List<LiveToolCall>) { receivedCalls.addAll(calls) }
            override fun onClosed(code: Int, reason: String) { closedReasons.add(code to reason) }
        }

        val localDc = FakeDataChannel(DataChannel.State.OPEN)
        val remoteConnecting = FakeDataChannel(DataChannel.State.CONNECTING)
        val remoteReplacement = FakeDataChannel(DataChannel.State.CONNECTING)

        // 1. Attach OPEN local channel -> active, eventsChannelOpen=true, setupComplete fires once.
        client.attachEventsChannel(localDc, isRemote = false, myGen = myGen, callbacks = callbacks)
        assertSame(localDc, activeField.get(client))
        assertTrue((openField.get(client) as AtomicBoolean).get())
        assertEquals(1, setupCount.get())

        // 2. Attach CONNECTING remote channel -> MUST NOT overwrite OPEN local channel.
        client.attachEventsChannel(remoteConnecting, isRemote = true, myGen = myGen, callbacks = callbacks)
        assertSame(localDc, activeField.get(client))
        assertTrue((openField.get(client) as AtomicBoolean).get())

        // 3. Replacing remote channel unregisters observer from the old remote channel.
        client.attachEventsChannel(remoteReplacement, isRemote = true, myGen = myGen, callbacks = callbacks)
        assertEquals(1, remoteConnecting.unregisterCount.get())

        // 4. Remote becomes OPEN, then closes while local is still OPEN -> MUST NOT emit onClosed.
        remoteReplacement.transitionTo(DataChannel.State.OPEN)
        assertSame(localDc, activeField.get(client))
        remoteReplacement.transitionTo(DataChannel.State.CLOSED)
        assertTrue("Closing secondary channel must not fire onClosed", closedReasons.isEmpty())
        assertTrue((openField.get(client) as AtomicBoolean).get())

        // 5. Deliver UTF-8 Interactions JSON via DataChannel onMessage -> routes to callbacks + RX telemetry.
        localDc.emitMessage("""{"type":"input.transcription","text":"buka sudoku","transcription_type":"final"}""")
        localDc.emitMessage("""{"event":"output.transcription","text":"Siap buka"}""")
        localDc.emitMessage("""{"type":"response.function_call","call_id":"rtc_fc_1","name":"open_app","arguments":{"app_name":"Sudoku"}}""")
        localDc.emitMessage("""{"event":"server.unknown_probe"}""")
        assertEquals(listOf("buka sudoku" to true), inputTx)
        assertEquals(listOf("Siap buka" to false), outputTx)
        assertEquals(listOf("rtc_fc_1"), receivedCalls.map { it.id })
        val snap = LiveScreenShareBridge.telemetry.snapshot()
        assertEquals(1L, snap.inputTranscriptEvents)
        assertEquals(1L, snap.outputTranscriptEvents)
        assertEquals(1L, snap.toolCallsReceived)
        assertEquals(1L, snap.unknownProtocolEvents)
        assertEquals("server.unknown_probe", snap.lastUnknownEventType)

        // 6. Re-open remote, then close ACTIVE local channel -> promotes remote cleanly without onClosed.
        remoteReplacement.transitionTo(DataChannel.State.OPEN)
        localDc.transitionTo(DataChannel.State.CLOSED)
        assertSame(remoteReplacement, activeField.get(client))
        assertTrue((openField.get(client) as AtomicBoolean).get())
        assertTrue("Closing active channel with open fallback must not fire onClosed", closedReasons.isEmpty())

        // 7. Closing the LAST open channel fires onClosed(1000, "events_channel_closed").
        assertTrue((setupField.get(client) as AtomicBoolean).get())
        remoteReplacement.transitionTo(DataChannel.State.CLOSED)
        assertFalse((openField.get(client) as AtomicBoolean).get())
        assertEquals(listOf(1000 to "events_channel_closed"), closedReasons)

        // 8. disconnect() unregisters, closes, and disposes BOTH local and remote channels (and ignores stale callbacks).
        val prevLocalUnreg = localDc.unregisterCount.get()
        val prevRemoteUnreg = remoteReplacement.unregisterCount.get()
        client.disconnect()
        assertEquals(prevLocalUnreg + 1, localDc.unregisterCount.get())
        assertEquals(prevRemoteUnreg + 1, remoteReplacement.unregisterCount.get())
        assertEquals(1, localDc.closeCount.get())
        assertEquals(1, remoteReplacement.closeCount.get())
        assertEquals(1, localDc.disposeCount.get())
        assertEquals(1, remoteReplacement.disposeCount.get())

        // Stale observer event after disconnect must be ignored.
        localDc.emitMessage("""{"type":"input.transcription","text":"stale","transcription_type":"final"}""")
        assertEquals(1, inputTx.size)
    }

    @Test
    fun `GeminiLiveWebRtcClient handleServerEventJson records RX telemetry and redacts error secrets`() {
        val client = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))
        val keyField = GeminiLiveWebRtcClient::class.java.getDeclaredField("activeApiKey").apply { isAccessible = true }
        val secretKey = "AIzaRtcSecret987654321"
        keyField.set(client, secretKey)

        val errors = mutableListOf<String>()
        val callbacks = object : NoOpGeminiLiveCallbacks() {
            override fun onFailure(message: String, statusCode: Int?) { errors.add(message) }
        }

        client.handleServerEventJson("""{"event":"input.transcript","text":"halo","finished":true}""", callbacks)
        client.handleServerEventJson("""{"event":"output.transcript","text":"hai"}""", callbacks)
        client.handleServerEventJson("""{"event":"response.function_call","call_id":"fc_r1","name":"tap_element","arguments":{}}""", callbacks)
        client.handleServerEventJson("""{"event":"future.event_v2"}""", callbacks)
        client.handleServerEventJson("""{"event":"error","error":{"message":"bad key $secretKey"}}""", callbacks)

        val snap = LiveScreenShareBridge.telemetry.snapshot()
        assertEquals(1L, snap.inputTranscriptEvents)
        assertEquals(1L, snap.outputTranscriptEvents)
        assertEquals(1L, snap.toolCallsReceived)
        assertEquals("tap_element", snap.lastToolCallName)
        assertEquals(1L, snap.unknownProtocolEvents)
        assertEquals("future.event_v2", snap.lastUnknownEventType)
        assertEquals(1, errors.size)
        assertFalse("Secret key must be redacted", errors.single().contains(secretKey))
    }

    @Test
    fun `GeminiLiveClient handleRawPayload wires LIVE_INTERACTIONS RX telemetry, dedup, redaction, and BIDI compatibility`() {
        val wsClient = GeminiLiveClient(OkHttpClient())
        val keyField = GeminiLiveClient::class.java.getDeclaredField("activeApiKey").apply { isAccessible = true }
        val secretKey = "AIzaWsSecret123456789"
        keyField.set(wsClient, secretKey)

        val setupCount = AtomicInteger(0)
        val inputs = mutableListOf<String>()
        val outputs = mutableListOf<String>()
        val receivedCalls = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val callbacks = object : NoOpGeminiLiveCallbacks() {
            override fun onSetupComplete() { setupCount.incrementAndGet() }
            override fun onInputTranscription(text: String, finished: Boolean) { inputs.add(text) }
            override fun onOutputTranscription(text: String, finished: Boolean) { outputs.add(text) }
            override fun onToolCalls(calls: List<LiveToolCall>) { receivedCalls.addAll(calls.map { it.id }) }
            override fun onFailure(message: String, statusCode: Int?) { errors.add(message) }
        }

        wsClient.handleRawPayload("""{"event":"session.created"}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        wsClient.handleRawPayload("""{"type":"input.transcription","text":"buka wa","transcription_type":"final"}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        wsClient.handleRawPayload("""{"event":"output.transcription","text":"Membuka WA"}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        wsClient.handleRawPayload("""{"type":"response.function_call","call_id":"ws_fc_1","name":"open_app","arguments":{"app_name":"WA"}}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        // Duplicate direct call with same ID must not dispatch twice or inflate toolCallsReceived.
        wsClient.handleRawPayload("""{"event_type":"function_call","call_id":"ws_fc_1","name":"open_app","arguments":{"app_name":"WA"}}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        wsClient.handleRawPayload("""{"event":"mystery.ws_evt"}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)
        wsClient.handleRawPayload("""{"event":"error","error":{"message":"failed with $secretKey"}}""", LiveProtocolMode.LIVE_INTERACTIONS, callbacks)

        assertEquals(1, setupCount.get())
        assertEquals(listOf("buka wa"), inputs)
        assertEquals(listOf("Membuka WA"), outputs)
        assertEquals(listOf("ws_fc_1"), receivedCalls)
        assertEquals(1, errors.size)
        assertFalse(errors.single().contains(secretKey))

        val snap = LiveScreenShareBridge.telemetry.snapshot()
        assertEquals(1L, snap.inputTranscriptEvents)
        assertEquals(1L, snap.outputTranscriptEvents)
        assertEquals(1L, snap.toolCallsReceived)
        assertEquals(1L, snap.unknownProtocolEvents)
        assertEquals("mystery.ws_evt", snap.lastUnknownEventType)

        // BIDI payload path still routes transcripts + tool calls cleanly without spurious unknown events.
        wsClient.handleRawPayload(
            """{"serverContent":{"inputTranscription":{"text":"tes bidi","finished":true}}}""",
            LiveProtocolMode.BIDI_GENERATE_CONTENT,
            callbacks,
        )
        assertEquals(listOf("buka wa", "tes bidi"), inputs)
        assertEquals(2L, LiveScreenShareBridge.telemetry.snapshot().inputTranscriptEvents)
        assertEquals(1L, LiveScreenShareBridge.telemetry.snapshot().unknownProtocolEvents)
    }

    @Test
    fun `deferred open_app verification failure clears dedup locks, avoids fake foregroundPackage, logs error, and permits retry`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        LiveDeviceControlBridge.setService(FakeAccessibilityService("com.android.launcher"))

        val launchAttempts = AtomicInteger(0)
        val verifyGate = CompletableDeferred<Unit>()
        val verifyResultOk = AtomicBoolean(false)
        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override fun resolveLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override fun resolveExactLaunchableAppFromCache(query: String): LaunchableAppInfo? = null

            override fun resolveUniqueLaunchableAppFromCache(query: String): LaunchableAppInfo? =
                if (query.contains("sudoku", ignoreCase = true)) {
                    LaunchableAppInfo("Sudoku Classic", "easy.sudoku.puzzle.solver.free")
                } else null

            override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                if (name == TOOL_OPEN_APP) {
                    launchAttempts.incrementAndGet()
                }
                return LiveActionExecutionResult(
                    summaryLabel = "Membuka Sudoku Classic",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", "Sudoku Classic")
                        .put("packageName", "easy.sudoku.puzzle.solver.free")
                        .put("verified", false)
                        .put("taskState", "LAUNCH_SENT"),
                )
            }

            override suspend fun verifyRecentAppLaunch(
                packageName: String,
                appLabel: String,
                maxAttempts: Int,
            ): LiveActionExecutionResult {
                verifyGate.await()
                val ok = verifyResultOk.get()
                return LiveActionExecutionResult(
                    summaryLabel = if (ok) "$appLabel terbuka" else "Gagal: $appLabel belum terbuka",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("verified", ok)
                        .put("taskState", if (ok) "COMPLETED" else "FAILED")
                        .put("packageName", packageName)
                        .put("error", if (ok) "" else "timeout"),
                )
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // Trigger initial unverified LAUNCH_SENT open_app via supervisor.
            fakeRtc.callbacks?.onInputTranscription("buka game sudoku lalu pilih level mudah", true)
            fakeRtc.callbacks?.onOutputTranscription("Memastikan tidak ada kendala saat membuka beranda Sudoku...", false)
            awaitCondition(onTick = { runCurrent() }) { launchAttempts.get() == 1 }
            assertFalse(coordinator.uiState.value.foregroundPackage == "easy.sudoku.puzzle.solver.free")

            // Complete deferred verification with FAILURE (!vOk).
            verifyResultOk.set(false)
            verifyGate.complete(Unit)
            awaitCondition(onTick = { runCurrent() }) {
                coordinator.uiState.value.lastDeviceAction == "Gagal: Sudoku Classic belum terbuka"
            }
            assertFalse(
                "Failed verification must never fake foregroundPackage",
                coordinator.uiState.value.foregroundPackage == "easy.sudoku.puzzle.solver.free",
            )
            assertTrue(
                coordinator.uiState.value.transcripts.any {
                    it.role == "action" && it.isError && it.text.contains("Gagal: Sudoku Classic belum terbuka")
                },
            )

            // Dedup locks MUST be cleared so a retry genuinely executes open_app a second time.
            fakeRtc.callbacks?.onInputTranscription("buka sudoku", true)
            awaitCondition(onTick = { runCurrent() }) { launchAttempts.get() == 2 }
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `handleIncomingToolCalls keeps foregroundPackage truthful for LAUNCH_SENT, verified=true, and legacy ok=true`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val responseByCallId = ConcurrentHashMap<String, JSONObject>()

        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                val appName = JSONObject(argsJson).optString("app_name")
                val resp = responseByCallId[appName] ?: JSONObject().put("ok", false)
                return LiveActionExecutionResult(summaryLabel = appName, responseJson = resp)
            }
        }

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // Case 1: explicit LAUNCH_SENT + verified=false must NOT update foregroundPackage.
            responseByCallId["UnverifiedApp"] = JSONObject()
                .put("ok", true)
                .put("verified", false)
                .put("taskState", "LAUNCH_SENT")
                .put("packageName", "com.fake.unverified")
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("c1", "open_app", """{"app_name":"UnverifiedApp"}""")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "c1" } }
            assertFalse(coordinator.uiState.value.foregroundPackage == "com.fake.unverified")

            // Case 2: verified=true DOES update foregroundPackage.
            responseByCallId["VerifiedApp"] = JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("taskState", "COMPLETED")
                .put("packageName", "com.real.verified")
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("c2", "open_app", """{"app_name":"VerifiedApp"}""")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "c2" } }
            assertEquals("com.real.verified", coordinator.uiState.value.foregroundPackage)

            // Case 3: legacy ok=true omitting both verified and taskState remains compatible.
            responseByCallId["LegacyApp"] = JSONObject()
                .put("ok", true)
                .put("packageName", "com.legacy.ok")
            fakeRtc.callbacks?.onToolCalls(listOf(LiveToolCall("c3", "open_app", """{"app_name":"LegacyApp"}""")))
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.toolResponses.any { it.first == "c3" } }
            assertEquals("com.legacy.ok", coordinator.uiState.value.foregroundPackage)
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `startLiveSession resets stale protocol telemetry and sendToolResponseWithRetry aborts cleanly when generation changes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeWs = FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})

        // Seed stale telemetry from a previous broken session.
        LiveScreenShareBridge.telemetry.recordInputTranscriptEvent()
        LiveScreenShareBridge.telemetry.recordToolCallReceived("old_tool", count = 3)
        LiveScreenShareBridge.telemetry.recordToolResultDelivery(sent = false)
        LiveScreenShareBridge.telemetry.recordUnknownProtocolEvent("old.mystery")

        val (coordinator, cleanup) = createCoordinator(scope, fakeWs, fakeRtc, executor)
        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { fakeRtc.callbacks != null }
            val fresh = LiveScreenShareBridge.telemetry.snapshot()
            assertEquals(0L, fresh.inputTranscriptEvents)
            assertEquals(0L, fresh.toolCallsReceived)
            assertEquals(0L, fresh.toolResultsFailed)
            assertEquals(0L, fresh.unknownProtocolEvents)
            assertFalse(coordinator.uiState.value.protocolHasIssue)
            assertFalse(coordinator.uiState.value.protocolDiagnostics.contains("old.mystery"))

            fakeRtc.callbacks?.onSetupComplete()
            runCurrent()

            // Force send failures, start sendToolResponseWithRetry, then stop session mid-retry.
            fakeRtc.failNextToolResponses.set(10)
            var result: Boolean? = null
            val retryJob = scope.launch {
                result = coordinator.sendToolResponseWithRetry(
                    id = "c_stale_gen",
                    name = "tap_element",
                    responseObj = JSONObject().put("ok", true),
                    retryDelaysMs = listOf(100L, 100L, 100L),
                )
            }
            runCurrent() // Attempt 1 fails and suspends inside delay(100L).
            assertEquals(1, fakeRtc.toolSendAttempts.get())

            coordinator.stopLiveSession() // Bumps transportGeneration.
            advanceTimeBy(400L)
            runCurrent()
            retryJob.join()

            assertEquals(false, result)
            assertEquals("Must abort retries immediately after generation change", 1, fakeRtc.toolSendAttempts.get())
            assertFalse(
                "Stale generation must NOT append a DataChannel error bubble",
                coordinator.uiState.value.transcripts.any {
                    it.role == "action" && it.isError && it.text.contains("tap_element")
                },
            )
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    @Test
    fun `vertical slice feeds raw LIVE_INTERACTIONS JSON through GeminiLiveClient into LiveSessionCoordinator and updates protocol diagnostics`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val realWs = GeminiLiveClient(OkHttpClient())
        val fakeRtc = FakeLiveTransport(supportsTextInput = false, ownsAudioPipeline = true)
        val sentToolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()

        val executor = object : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
            override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult =
                LiveActionExecutionResult(
                    summaryLabel = "Sudoku dibuka",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("verified", true)
                        .put("taskState", "COMPLETED")
                        .put("packageName", "easy.sudoku.puzzle.solver.free"),
                )
        }

        val capturedCallbacks = arrayOfNulls<GeminiLiveCallbacks>(1)
        val (coordinator, cleanup) = createCoordinator(
            scope = scope,
            wsClientOverride = object : GeminiLiveClient(OkHttpClient()) {
                override val isConnected: Boolean = true
                override val supportsTextInput: Boolean = true
                override val ownsAudioPipeline: Boolean = false
                override val supportsRawVideoTrack: Boolean = false
                override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                    capturedCallbacks[0] = callbacks
                }
                override fun disconnect() {}
                override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
                    sentToolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
                    return true
                }
            },
            fakeRtc = fakeRtc,
            executor = executor,
            transportMode = LiveTransportMode.WEBSOCKET,
        )

        try {
            coordinator.startLiveSession(micAvailable = true)
            awaitCondition(onTick = { runCurrent() }) { capturedCallbacks[0] != null }
            val cb = capturedCallbacks[0]!!

            realWs.handleRawPayload("""{"event":"session.created"}""", LiveProtocolMode.LIVE_INTERACTIONS, cb)
            realWs.handleRawPayload("""{"type":"input.transcription","text":"buka sudoku","transcription_type":"final"}""", LiveProtocolMode.LIVE_INTERACTIONS, cb)
            realWs.handleRawPayload("""{"event":"output.transcription","text":"Siap buka Sudoku"}""", LiveProtocolMode.LIVE_INTERACTIONS, cb)
            realWs.handleRawPayload(
                """{"type":"response.function_call","call_id":"vs_fc_1","name":"open_app","arguments":{"app_name":"Sudoku"}}""",
                LiveProtocolMode.LIVE_INTERACTIONS,
                cb,
            )
            realWs.handleRawPayload("""{"event":"server.new_ping"}""", LiveProtocolMode.LIVE_INTERACTIONS, cb)
            realWs.handleRawPayload("""{"event":"turn.completed"}""", LiveProtocolMode.LIVE_INTERACTIONS, cb)

            awaitCondition(onTick = { runCurrent() }) { sentToolResponses.any { it.first == "vs_fc_1" } }
            runCurrent()

            assertEquals("easy.sudoku.puzzle.solver.free", coordinator.uiState.value.foregroundPackage)
            assertTrue(coordinator.uiState.value.protocolHasIssue)
            val diag = coordinator.uiState.value.protocolDiagnostics
            assertTrue("Expected in:1 in '$diag'", diag.contains("in:1"))
            assertTrue("Expected fn:1→1 in '$diag'", diag.contains("fn:1→1"))
            assertTrue("Expected unk:1(server.new_ping) in '$diag'", diag.contains("unk:1(server.new_ping)"))
        } finally {
            coordinator.stopLiveSession()
            runCurrent()
            scope.cancel()
            cleanup()
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        onTick: (() -> Unit)? = null,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            onTick?.invoke()
            if (condition()) return
            Thread.sleep(15L)
        }
        onTick?.invoke()
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        fakeWs: FakeLiveTransport? = null,
        fakeRtc: FakeLiveTransport,
        executor: LiveDeviceActionExecutor,
        wsClientOverride: GeminiLiveClient? = null,
        transportMode: LiveTransportMode = LiveTransportMode.WEBRTC,
    ): Pair<LiveSessionCoordinator, () -> Unit> {
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaTestKey123456",
                liveModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                liveTransportMode = transportMode,
                liveInteractionMode = LiveInteractionMode.OBROLAN,
                liveDeviceControlEnabled = true,
            ),
        )
        val settingsStore = SettingsStore(app)
        val host = object : StudioCoordinatorHost {
            override val application: Application = app
            override val scope: CoroutineScope = scope
            override val persistenceFallbackScope: CoroutineScope = scope
            override val settingsStore: SettingsStore = settingsStore
            override val repository: StudioRepository = StudioRepository(db.conversationDao())
            override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
            override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
            override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
            override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
            override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
            override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
            override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
            override fun currentSessionKey(): String = "test"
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
            ): SessionComposerState = SessionComposerState()
            override fun showToast(msg: String) {}
            override fun openDialog(dialog: StudioDialog?) {}
            override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
            override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
            override fun refreshKeyPoolStatus(probe: Boolean) {}
            override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
            override fun cancelRecording() {}
        }
        val wsClient = wsClientOverride ?: object : GeminiLiveClient(OkHttpClient()) {
            val transport = fakeWs ?: FakeLiveTransport(supportsTextInput = true, ownsAudioPipeline = false)
            override val isConnected: Boolean get() = transport.isConnected
            override val supportsTextInput: Boolean get() = transport.supportsTextInput
            override val ownsAudioPipeline: Boolean get() = transport.ownsAudioPipeline
            override val supportsRawVideoTrack: Boolean get() = transport.supportsRawVideoTrack
            override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                transport.connect(geminiBaseUrl, apiKey, config, callbacks)
            }
            override fun disconnect() = transport.disconnect()
            override fun sendTextMessage(text: String): Boolean = transport.sendTextMessage(text)
            override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean =
                transport.sendToolResponse(id, name, responseObj)
            override fun setOutputAudioMuted(muted: Boolean) = transport.setOutputAudioMuted(muted)
        }
        val noOpAudio = object : LiveDuplexAudioEngine(app) {
            override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
            override fun stop() {}
            override fun interruptPlayback() {}
            override fun setMicMuted(muted: Boolean) {}
        }
        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = KeyPoolCooldownManager(settingsStore),
            liveClient = wsClient,
            audioEngine = noOpAudio,
            webRtcClient = fakeRtc,
            overlayController = LiveOverlayController(app),
            actionExecutor = executor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
            reconnectDelayProvider = { 0L },
        )
        return coordinator to {
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class FakeDataChannel(
        @Volatile private var currentState: State,
    ) : DataChannel(0L) {
        @Volatile
        private var observer: Observer? = null
        val unregisterCount = AtomicInteger(0)
        val closeCount = AtomicInteger(0)
        val disposeCount = AtomicInteger(0)

        override fun state(): State = currentState

        override fun registerObserver(observer: Observer?) {
            this.observer = observer
        }

        override fun unregisterObserver() {
            unregisterCount.incrementAndGet()
            observer = null
        }

        override fun close() {
            closeCount.incrementAndGet()
            currentState = State.CLOSED
        }

        override fun dispose() {
            disposeCount.incrementAndGet()
        }

        fun transitionTo(next: State) {
            currentState = next
            observer?.onStateChange()
        }

        fun emitMessage(json: String) {
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            observer?.onMessage(Buffer(ByteBuffer.wrap(bytes), false))
        }
    }

    private class FakeLiveTransport(
        override val supportsTextInput: Boolean,
        override val ownsAudioPipeline: Boolean,
        override val supportsRawVideoTrack: Boolean = ownsAudioPipeline,
    ) : LiveSessionTransport {
        @Volatile
        override var isConnected: Boolean = false
        @Volatile
        var callbacks: GeminiLiveCallbacks? = null
        val toolSendAttempts = AtomicInteger(0)
        val failNextToolResponses = AtomicInteger(0)
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            this.callbacks = callbacks
            this.isConnected = true
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsTextInput
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolSendAttempts.incrementAndGet()
            if (failNextToolResponses.getAndDecrement() > 0) {
                return false
            }
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return true
        }
        override fun setMicMuted(muted: Boolean) {}
        override fun setOutputAudioMuted(muted: Boolean) {}
        override fun disconnect() {
            isConnected = false
        }
    }

    private open class NoOpGeminiLiveCallbacks : GeminiLiveCallbacks {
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

    private class FakeAccessibilityService(
        @Volatile var currentPkg: String,
    ) : LiveDeviceControlService() {
        override fun getCurrentForegroundPackage(): String = currentPkg
    }
}
