package com.adamstudio.workspace

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.di.AppContainer
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.ui.components.StudioPremiumLaunchSplash
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import com.adamstudio.workspace.ui.viewmodel.adaptiveCheckpointIntervalMs
import com.adamstudio.workspace.ui.viewmodel.adaptiveUrgentCheckpointDelayMs
import com.adamstudio.workspace.ui.viewmodel.coordinators.ChatStreamCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StreamSessionHandle
import com.adamstudio.workspace.ui.viewmodel.estimateCheckpointPayloadChars
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackgroundStreamSurvivalAndReanimatePerfE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AgentForegroundService.stopStreamHandler = null
        StudioRepository.clearAllActiveStreaming()
    }

    @After
    fun tearDown() {
        AgentForegroundService.stopStreamHandler = null
        StudioRepository.clearAllActiveStreaming()
    }

    @Test
    fun realSseStream_survivesViewModelOnCleared_handlesDetachedHooks_andPersistsCompletion() = runBlocking {
        val container = AppContainer(app)
        container.repository.clearAllConversations()
        container.settingsStore.saveSettings(
            AppSettings(
                apiKey = "test-api-key-123456",
                daytonaApiKey = "test-daytona-key",
                demoMode = false,
                autoContinueOnError = false,
                soundChime = false,
            ),
        )
        waitUntil(timeoutMs = 3_000L) { container.settingsStateFlow.value.apiKey == "test-api-key-123456" }

        val chunk1Sent = CountDownLatch(1)
        val allowChunk2 = CountDownLatch(1)

        val sseClient = OkHttpClient.Builder()
            .addInterceptor(container.universalTracker.createHttpInterceptor(TrackerFeature.CHAT))
            .addInterceptor { chain ->
                val chunk1 = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Bagian 1 \"}]}}]}\n\n"
                val chunk2 = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Bagian 2 selesai.\"}]},\"finishReason\":\"STOP\"}]}\n\n"
                val rawSource = object : Source {
                    private var stage = 0
                    private val delegate = Buffer()
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (delegate.size == 0L) {
                            when (stage) {
                                0 -> {
                                    delegate.writeUtf8(chunk1)
                                    stage = 1
                                    chunk1Sent.countDown()
                                }
                                1 -> {
                                    allowChunk2.await(5, TimeUnit.SECONDS)
                                    delegate.writeUtf8(chunk2)
                                    stage = 2
                                }
                                else -> return -1L
                            }
                        }
                        return delegate.read(sink, byteCount)
                    }
                    override fun timeout() = okio.Timeout.NONE
                    override fun close() = delegate.close()
                }
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/event-stream".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource = object : ForwardingSource(rawSource) {}.buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val testEngine = GeminiEngine(
            keyPoolManager = container.keyPoolManager,
            gitHubClient = container.gitHubClient,
            daytonaClient = container.daytonaClient,
            streamClient = sseClient,
            quickClient = sseClient,
            mcpClient = container.mcpClient,
        )
        val coordinator = ChatStreamCoordinator(
            host = container.streamCoordinatorHost,
            geminiEngine = testEngine,
            daytonaClient = container.daytonaClient,
            gitHubClient = container.gitHubClient,
            ttsController = StudioTtsController(app),
            onAutoSyncNeeded = { _, _ -> },
            streamHandles = container.sharedStreamHandles,
            streamGeneration = container.sharedStreamGeneration,
        )

        val store1 = ViewModelStore()
        val vm1 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        store1.put("studio", vm1)

        val seedConv = Conversation(
            id = "reanimate-sse-1",
            title = "Reanimate Video Test",
            model = "gemini-2.5-flash",
            builderMode = BuilderMode.REANIMATE,
            workspace = VirtualWorkspace(daytonaSandboxId = "sb-test-1", vmBacked = true),
            messages = emptyList(),
            createdAt = 1L,
            updatedAt = 1L,
        )
        container.repository.saveConversation(seedConv)
        waitUntil(timeoutMs = 3_000L) { container.conversationsStateFlow.value.any { it.id == seedConv.id } }

        container.sharedSessionRegistry.selectConversation(seedConv.id)
        coordinator.sendMessage(overrideText = "Buat video pendek", targetConversationId = seedConv.id, overrideConversation = seedConv)

        assertTrue("Expected SSE chunk 1 to be emitted", chunk1Sent.await(5, TimeUnit.SECONDS))
        waitUntil(timeoutMs = 3_000L) {
            val s = container.sharedSessionRegistry.streamStatesByConv.value[seedConv.id]
            s != null && s.isStreaming && (s.liveRoundDraft.contains("Bagian 1") || s.content.contains("Bagian 1"))
        }

        // Destroy VM #1 while real SSE stream is mid-flight
        store1.clear()
        assertNull(container.activeStreamUiBridge)
        assertTrue(container.sharedStreamHandles.containsKey(seedConv.id))
        assertTrue(StudioRepository.activeStreamingConversationIds.contains(seedConv.id))
        assertSame(container.stopAllStreamsNotificationHandler, AgentForegroundService.stopStreamHandler)

        val vmClearedEv = container.universalTracker.snapshot.value.events.lastOrNull { it.event == "vm_cleared" }
        assertNotNull(vmClearedEv)
        assertEquals("1", vmClearedEv!!.details["activeStreams"])

        // Safe no-op / state preservation checks for all detached host hooks
        val h = container.streamCoordinatorHost
        h.showToast("detached toast")
        h.openDialog(null)
        h.refreshKeyPoolStatus(false)
        h.cancelRecording()
        assertTrue(h.activeMcpConnectors().isEmpty())
        assertFalse(
            h.requestMcpToolApproval(
                McpPendingApproval(
                    id = "ap-1",
                    connectorId = "c-1",
                    connectorName = "conn",
                    toolName = "tool",
                    argsSummary = "{}",
                    argsJson = "{}",
                ),
            ),
        )
        h.setWorkspaceSheetOpenFor(seedConv.id, true)
        assertTrue(container.sharedSessionRegistry.isWorkspaceSheetOpen(seedConv.id))
        val mutated = h.mutateComposerStateFor(seedConv.id) { it.copy(draft = "draft-while-detached") }
        assertEquals("draft-while-detached", mutated.draft)

        // Release chunk 2 while NO ViewModel is attached
        allowChunk2.countDown()

        waitUntil(timeoutMs = 5_000L) {
            !container.sharedStreamHandles.containsKey(seedConv.id) &&
                !StudioRepository.activeStreamingConversationIds.contains(seedConv.id)
        }

        // Reattach VM #2 and verify persisted final output contains BOTH chunks
        val store2 = ViewModelStore()
        val vm2 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        store2.put("studio", vm2)

        waitUntil(timeoutMs = 3_000L) {
            val saved = container.conversationsStateFlow.value.find { it.id == seedConv.id }
            val lastAssistant = saved?.messages?.lastOrNull { it.role == "assistant" }
            lastAssistant != null && !lastAssistant.isStreaming && lastAssistant.content.contains("Bagian 2 selesai.")
        }
        val persistedAssistant = container.conversationsStateFlow.value
            .first { it.id == seedConv.id }
            .messages.last { it.role == "assistant" }
        assertFalse(persistedAssistant.isStreaming)
        assertFalse(persistedAssistant.stopped)
        assertTrue(
            "Expected both SSE chunks preserved across VM clear, got: ${persistedAssistant.content}",
            persistedAssistant.content.contains("Bagian 1") && persistedAssistant.content.contains("Bagian 2 selesai."),
        )
        assertEquals("draft-while-detached", container.sharedSessionRegistry.getComposerState(seedConv.id).draft)
        store2.clear()
    }

    @Test
    fun viewModelOnCleared_zeroStreamsClearsOwnHandler_preservesForeignHandler_andNewerBridge() {
        val container = AppContainer(app)

        // Case A: zero active streams -> own stopStreamHandler cleared cleanly
        val store1 = ViewModelStore()
        val vm1 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        store1.put("studio", vm1)
        assertSame(container.stopAllStreamsNotificationHandler, AgentForegroundService.stopStreamHandler)
        store1.clear()
        assertNull(AgentForegroundService.stopStreamHandler)
        assertNull(container.activeStreamUiBridge)

        // Case B: foreign handler is NOT wiped on VM clear
        val store2 = ViewModelStore()
        val vm2 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        store2.put("studio", vm2)
        val foreignHandler: () -> Unit = {}
        AgentForegroundService.stopStreamHandler = foreignHandler
        store2.clear()
        assertSame(foreignHandler, AgentForegroundService.stopStreamHandler)

        // Case C: overlapping VM1 -> VM2 -> VM1.onCleared() does NOT detach VM2's bridge
        val storeOverlap1 = ViewModelStore()
        val vmOverlap1 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        storeOverlap1.put("studio", vmOverlap1)
        val bridge1 = container.activeStreamUiBridge
        assertNotNull(bridge1)

        val storeOverlap2 = ViewModelStore()
        val vmOverlap2 = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        storeOverlap2.put("studio", vmOverlap2)
        val bridge2 = container.activeStreamUiBridge
        assertNotNull(bridge2)
        assertTrue(bridge1 !== bridge2)

        storeOverlap1.clear()
        assertSame(bridge2, container.activeStreamUiBridge)
        storeOverlap2.clear()
        assertNull(container.activeStreamUiBridge)
    }

    @Test
    fun stopAllStreamsNotificationHandler_cancelsMultipleParallelStreams_andCleansState() {
        val container = AppContainer(app)
        val store = ViewModelStore()
        val vm = StudioViewModel.provideFactory(container).create(StudioViewModel::class.java)
        store.put("studio", vm)

        val job1 = container.appScope.launch { delay(60_000L) }
        val job2 = container.appScope.launch { delay(60_000L) }
        listOf("reanimate-p1" to job1, "chat-p2" to job2).forEachIndexed { idx, (convId, job) ->
            container.sharedStreamHandles[convId] = StreamSessionHandle(
                conversationId = convId,
                generation = idx + 1L,
                activeMessageId = "m-$idx",
                job = job,
            )
            container.sharedSessionRegistry.updateStreamState(
                convId,
                ActiveStreamState(conversationId = convId, messageId = "m-$idx", isStreaming = true),
            )
            StudioRepository.markConversationStreaming(convId, true)
        }

        // Destroy UI VM first — both parallel streams stay alive
        store.clear()
        assertTrue(job1.isActive)
        assertTrue(job2.isActive)
        assertEquals(2, container.activeStreamCount())

        // Notification "Hentikan" stops BOTH streams
        AgentForegroundService.stopStreamHandler?.invoke()
        assertTrue(job1.isCancelled)
        assertTrue(job2.isCancelled)
        assertTrue(container.sharedStreamHandles.isEmpty())
        assertFalse(container.sharedSessionRegistry.isStreaming("reanimate-p1"))
        assertFalse(container.sharedSessionRegistry.isStreaming("chat-p2"))
        assertTrue(StudioRepository.activeStreamingConversationIds.isEmpty())
    }

    @Test
    fun recoverInterruptedStreams_skipsLiveProcessStream_andRecoversOnlyOrphaned() = runBlocking {
        val container = AppContainer(app)
        container.repository.clearAllConversations()

        val liveConv = Conversation(
            id = "live-conv",
            title = "Active Reanimate",
            model = "gemini-2.5-flash",
            builderMode = BuilderMode.REANIMATE,
            messages = listOf(ChatMessage(id = "a1", role = "assistant", content = "working...", isStreaming = true)),
        )
        val orphanConv = Conversation(
            id = "orphan-conv",
            title = "Crashed Session",
            model = "gemini-2.5-flash",
            builderMode = BuilderMode.CHAT,
            messages = listOf(ChatMessage(id = "a2", role = "assistant", content = "partial", isStreaming = true)),
        )
        container.repository.saveAllConversations(listOf(liveConv, orphanConv))
        StudioRepository.markConversationStreaming(liveConv.id, true)

        val recovered = container.repository.recoverInterruptedStreams()
        assertEquals(1, recovered)

        waitUntil(timeoutMs = 3_000L) {
            val orphanMsg = container.conversationsStateFlow.value.find { it.id == orphanConv.id }?.messages?.firstOrNull()
            orphanMsg != null && !orphanMsg.isStreaming && orphanMsg.stopped
        }
        val liveMsg = container.conversationsStateFlow.value.first { it.id == liveConv.id }.messages.first()
        assertTrue("Live stream MUST NOT be falsely marked stopped", liveMsg.isStreaming)
        assertFalse(liveMsg.stopped)
    }

    @Test
    fun httpInterceptor_canceledVariantsAndIsCanceledFlag_logInfo_whileTimeoutLogsError_andWriterDoesNotDuplicate() {
        val tmpDir = File(app.cacheDir, "tracker_e2e_${System.nanoTime()}").apply { mkdirs() }
        try {
            val tracker = UniversalTracker(storageDir = tmpDir)
            val notified = AtomicInteger(0)
            tracker.onErrorNotified = { _: TrackerEvent -> notified.incrementAndGet() }

            // 1. IOException("Canceled") -> INFO http_canceled
            runCatching {
                OkHttpClient.Builder()
                    .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.CHAT))
                    .addInterceptor { throw IOException("Canceled") }
                    .build()
                    .newCall(Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/stream").build())
                    .execute()
            }
            // 2. IOException("Cancelled") -> INFO http_canceled
            runCatching {
                OkHttpClient.Builder()
                    .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.CHAT))
                    .addInterceptor { throw IOException("Cancelled") }
                    .build()
                    .newCall(Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/stream2").build())
                    .execute()
            }
            // 3. chain.call().isCanceled() == true with non-"Canceled" message -> INFO http_canceled
            runCatching {
                OkHttpClient.Builder()
                    .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.CHAT))
                    .addInterceptor { chain ->
                        chain.call().cancel()
                        throw IOException("stream reset")
                    }
                    .build()
                    .newCall(Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/stream3").build())
                    .execute()
            }

            tracker.flushSyncForTesting()
            val afterCancels = tracker.snapshot.value
            assertEquals(0, afterCancels.summary.errorCount)
            assertEquals(0, afterCancels.summary.unreadIssueCount)
            assertEquals(0, notified.get())
            assertEquals(3, afterCancels.events.count { it.event == "http_canceled" && it.level == TrackerLevel.INFO })

            // 4. Real network failure -> ERROR http_io_error + notifies listener
            runCatching {
                OkHttpClient.Builder()
                    .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.CHAT))
                    .addInterceptor { throw SocketTimeoutException("read timed out") }
                    .build()
                    .newCall(Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/timeout").build())
                    .execute()
            }
            // 5. Normal HTTP 200 -> no extra error
            OkHttpClient.Builder()
                .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.CHAT))
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("ok".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()
                .newCall(Request.Builder().url("https://example.com/ok").build())
                .execute()
                .close()

            tracker.flushSyncForTesting()
            val finalSnap = tracker.snapshot.value
            assertEquals(1, finalSnap.summary.errorCount)
            assertEquals(1, finalSnap.summary.unreadIssueCount)
            assertEquals(1, notified.get())
            assertEquals(4, finalSnap.events.size) // 3 canceled + 1 timeout, no duplicates
            assertEquals(1, finalSnap.events.count { it.event == "http_io_error" && it.level == TrackerLevel.ERROR })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun checkpointThrottling_boundariesOverflowProtection_andLargeReanimateWeights() {
        // Regular interval boundaries
        assertEquals(750L, adaptiveCheckpointIntervalMs(0))
        assertEquals(750L, adaptiveCheckpointIntervalMs(10_000))
        assertEquals(750L, adaptiveCheckpointIntervalMs(31_999))
        assertEquals(1_500L, adaptiveCheckpointIntervalMs(32_000))
        assertEquals(1_500L, adaptiveCheckpointIntervalMs(63_999))
        assertEquals(2_500L, adaptiveCheckpointIntervalMs(64_000))
        assertEquals(2_500L, adaptiveCheckpointIntervalMs(159_999))
        assertEquals(4_000L, adaptiveCheckpointIntervalMs(160_000))

        // Urgent debounce boundaries
        assertEquals(160L, adaptiveUrgentCheckpointDelayMs(0))
        assertEquals(160L, adaptiveUrgentCheckpointDelayMs(63_999))
        assertEquals(380L, adaptiveUrgentCheckpointDelayMs(64_000))
        assertEquals(380L, adaptiveUrgentCheckpointDelayMs(159_999))
        assertEquals(700L, adaptiveUrgentCheckpointDelayMs(160_000))

        // Negative & overflow safety
        assertEquals(0, estimateCheckpointPayloadChars(-50, -100, -5, -2))
        assertEquals(Int.MAX_VALUE, estimateCheckpointPayloadChars(Int.MAX_VALUE, Int.MAX_VALUE, 100, 100))

        // Small narrative but huge Reanimate workspace + tools + QA screenshots hits top tier
        val weight = estimateCheckpointPayloadChars(
            narrativeChars = 2_000,
            workspaceFilesChars = 150_000,
            toolEventsCount = 20, // +8_000
            attachmentsCount = 10, // +5_000
        )
        assertEquals(165_000, weight)
        assertEquals(4_000L, adaptiveCheckpointIntervalMs(weight))
        assertEquals(700L, adaptiveUrgentCheckpointDelayMs(weight))
    }

    @Test
    fun manifest_setsAlwaysRetainTaskState_andMainActivityLogsColdRecreatedAndTrimThresholds() {
        val info = app.packageManager.getActivityInfo(
            ComponentName(app, MainActivity::class.java),
            0,
        )
        assertTrue(
            "MainActivity should declare android:alwaysRetainTaskState=true",
            (info.flags and ActivityInfo.FLAG_ALWAYS_RETAIN_TASK_STATE) != 0,
        )

        val tracker = UniversalTracker.shared
        tracker.clear()

        // Cold launch (savedInstanceState == null)
        val coldController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val coldAct = coldController.get()
        coldAct.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) // ignored
        coldAct.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) // logged
        coldAct.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) // logged
        coldAct.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) // logged
        coldController.pause().stop().destroy()

        val coldEvents = tracker.snapshot.value.events
        assertEquals("true", coldEvents.first { it.event == "activity_create" }.details["savedInstanceStateNull"])
        val trimEvents = coldEvents.filter { it.event == "trim_memory" && it.level == TrackerLevel.WARN }
        assertEquals(3, trimEvents.size)
        assertFalse(trimEvents.any { it.details["level"] == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN.toString() })
        assertTrue(coldEvents.any { it.event == "activity_stop" })
        assertTrue(coldEvents.any { it.event == "activity_destroy" })

        // Recreated launch (savedInstanceState != null)
        tracker.clear()
        val savedState = Bundle().apply { putString("k", "v") }
        val recreatedController = Robolectric.buildActivity(MainActivity::class.java).setup(savedState)
        recreatedController.pause().stop().destroy()
        assertEquals(
            "false",
            tracker.snapshot.value.events.first { it.event == "activity_create" }.details["savedInstanceStateNull"],
        )
    }

    @Test
    fun splashOverlay_rendersWhenVisible_skipsOnTap_andRemovesFromCompositionWhenHidden() {
        var visible by mutableStateOf(true)
        composeTestRule.setContent {
            AdamStudioTheme {
                StudioPremiumLaunchSplash(visible = visible, onSkip = { visible = false })
            }
        }
        composeTestRule.onNodeWithTag("studio_launch_splash").assertIsDisplayed().performClick()

        composeTestRule.mainClock.advanceTimeBy(600L)
        composeTestRule.waitForIdle()
        assertFalse(visible)
        composeTestRule.onNodeWithTag("studio_launch_splash").assertDoesNotExist()
    }

    private suspend fun waitUntil(timeoutMs: Long, stepMs: Long = 20L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(stepMs)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }
}
