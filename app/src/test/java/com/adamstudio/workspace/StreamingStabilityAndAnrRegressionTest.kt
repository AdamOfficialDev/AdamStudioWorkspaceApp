package com.adamstudio.workspace

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.ChatMessageList
import com.adamstudio.workspace.ui.components.IdeCodeBlockCard
import com.adamstudio.workspace.ui.components.ThinkingCard
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.data.local.ConversationDao
import com.adamstudio.workspace.data.local.ConversationEntity
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.service.AgentForegroundService
import com.adamstudio.workspace.ui.components.AssistantMessageCard
import com.adamstudio.workspace.ui.components.MarkdownRenderer
import com.adamstudio.workspace.ui.components.MdBlock
import com.adamstudio.workspace.ui.components.countCodeLines
import com.adamstudio.workspace.ui.components.parseMarkdownBlocks
import com.adamstudio.workspace.ui.sheets.AgentRunInspectorSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.adaptiveCheckpointIntervalMs
import com.adamstudio.workspace.ui.viewmodel.adaptiveStreamEmitIntervalMs
import com.adamstudio.workspace.ui.viewmodel.coordinators.StreamSessionHandle
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import com.adamstudio.workspace.ui.viewmodel.coordinators.StreamingRunSession
import com.adamstudio.workspace.ui.viewmodel.effectiveBufferedCharsForEmit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class StreamingStabilityAndAnrRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var tempRoot: File

    private class FakeConversationDao : ConversationDao {
        val store = ConcurrentHashMap<String, ConversationEntity>()
        private val flow = MutableStateFlow<List<ConversationEntity>>(emptyList())

        private fun emit() {
            flow.value = store.values.sortedWith(
                compareByDescending<ConversationEntity> { it.pinned }.thenByDescending { it.updatedAt },
            )
        }

        override fun observeAll(): Flow<List<ConversationEntity>> = flow
        override suspend fun getAllOnce(): List<ConversationEntity> = flow.value
        override suspend fun getByIdOnce(id: String): ConversationEntity? = store[id]
        override suspend fun upsert(entity: ConversationEntity) {
            store[entity.id] = entity
            emit()
        }

        override suspend fun upsertAll(entities: List<ConversationEntity>) {
            entities.forEach { store[it.id] = it }
            emit()
        }

        override suspend fun deleteById(id: String) {
            store.remove(id)
            emit()
        }

        override suspend fun deleteAll() {
            store.clear()
            emit()
        }
    }

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("adam_stream_stability_").toFile()
        StudioRepository.clearAllActiveStreaming()
    }

    @After
    fun tearDown() {
        StudioRepository.clearAllActiveStreaming()
        StudioRepository.registeredAttachmentsDir = null
        AgentForegroundService.stopStreamHandler = null
        tempRoot.deleteRecursively()
    }

    @Test
    fun parseMarkdownBlocks_handlesGiantStreamingHtmlWithCrlf_bothOpenAndClosedFences() {
        val htmlBody = (1..2660).joinToString("\r\n") { idx ->
            """  <div class="row-$idx"><span>Item #$idx</span></div>"""
        }
        val unclosedMarkdown = "# Output\r\n\r\nSedang merender halaman:\r\n```html\r\n$htmlBody"
        val closedMarkdown = "$unclosedMarkdown\r\n```\r\n\r\nSelesai dirender."

        val openBlocks = parseMarkdownBlocks(unclosedMarkdown)
        assertEquals(3, openBlocks.size)
        assertTrue(openBlocks[0] is MdBlock.Heading)
        assertTrue(openBlocks[1] is MdBlock.Paragraph)
        val openFence = openBlocks[2] as MdBlock.CodeFence
        assertEquals("html", openFence.language)
        assertEquals(2660, countCodeLines(openFence.code))
        assertFalse("Code fence normalization must convert CRLF to LF", openFence.code.contains('\r'))

        val closedBlocks = parseMarkdownBlocks(closedMarkdown)
        assertEquals(4, closedBlocks.size)
        val closedFence = closedBlocks[2] as MdBlock.CodeFence
        assertEquals(2660, countCodeLines(closedFence.code))
        assertTrue(closedBlocks[3] is MdBlock.Paragraph)
        assertEquals("Selesai dirender.", (closedBlocks[3] as MdBlock.Paragraph).text)
    }

    @Test
    fun adaptiveEmitAndCheckpointThrottles_accountForBackgroundNarrativeThoughtAndAttemptLogs() {
        val total = effectiveBufferedCharsForEmit(
            contentLength = 0,
            liveRoundLength = 35_000,
            thoughtLength = 25_000,
            attemptNarrativeLength = 40_000,
        )
        assertEquals(100_000, total)
        assertEquals(400L, adaptiveStreamEmitIntervalMs(total))
        assertEquals(2_500L, adaptiveCheckpointIntervalMs(total))

        assertEquals(750L, adaptiveCheckpointIntervalMs(10_000))
        assertEquals(1_500L, adaptiveCheckpointIntervalMs(32_000))
        assertEquals(2_500L, adaptiveCheckpointIntervalMs(64_000))

        // Clamp against integer overflow
        val clamped = effectiveBufferedCharsForEmit(
            contentLength = Int.MAX_VALUE,
            liveRoundLength = 10_000,
            thoughtLength = 10_000,
            attemptNarrativeLength = 10_000,
        )
        assertEquals(Int.MAX_VALUE, clamped)
    }

    @Test
    fun assistantMessageCard_streamingGiantHtml_rendersCollapsedSafelyAndExpandsWhenSettled() {
        val htmlLines = (1..2660).joinToString("\n") { idx ->
            """<div data-row="$idx">Baris HTML ke-$idx</div>"""
        }
        val initialStreamingMd = "# Halaman Besar\n\n```html\n" + (1..60).joinToString("\n") { "<div>line-$it</div>" }
        val peakStreamingMd = "# Halaman Besar\n\n```html\n$htmlLines"
        val settledMd = "$peakStreamingMd\n```\n\nSelesai."

        var markdownState by mutableStateOf(initialStreamingMd)
        var streamingState by mutableStateOf(true)
        val msg = ChatMessage(
            id = "msg-giant-html",
            role = "assistant",
            content = "",
            model = ModelCatalog.DEFAULT_MODEL_ID,
            isStreaming = true,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                AssistantMessageCard(
                    message = msg.copy(isStreaming = streamingState),
                    isStreaming = streamingState,
                    statusText = if (streamingState) "Mengalirkan 85k+ karakter…" else "",
                    content = markdownState,
                    thought = "",
                    toolEvents = emptyList(),
                    clarification = null,
                    plan = null,
                    grounding = null,
                    usage = null,
                    metrics = null,
                    isSpeaking = false,
                    hasWorkspaceFiles = false,
                    onOpenArtifact = {},
                    onOpenWorkspace = {},
                    onSubmitClarification = {},
                    onContinue = {},
                    onRegenerate = {},
                    onQuote = {},
                    onToggleStar = {},
                    onToggleSpeak = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Halaman Besar").assertIsDisplayed()

        // Advance to >90k chars / 2660 lines mid-stream and settle debounce
        composeTestRule.runOnUiThread {
            markdownState = peakStreamingMd
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Tampilkan semua (2660 baris)")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Tampilkan semua (2660 baris)").assertIsDisplayed()

        // Complete stream -> SelectionContainer enabled & trailing text appears
        composeTestRule.runOnUiThread {
            markdownState = settledMd
            streamingState = false
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Selesai.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Selesai.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tampilkan semua (2660 baris)").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun markdownRenderer_guardsHugeInlineParagraphAgainstRegexBacktrackingStall() {
        val hugeInline = "Awal paragraf **tebal** dan " +
            "<div class=\"x\">" + "kata_*_uji ".repeat(1_250) + "akhiran."
        assertTrue(hugeInline.length > 12_000)

        composeTestRule.setContent {
            AdamStudioTheme {
                MarkdownRenderer(
                    markdown = "$hugeInline\n\nParagraf *normal* aman.",
                    messageId = "msg-inline-guard",
                    onOpenArtifact = {},
                    isStreaming = true,
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Paragraf normal aman.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Paragraf normal aman.", substring = true).assertIsDisplayed()
    }

    @Test
    fun agentRunInspectorSheet_rendersLiveDraftAndLargeThoughtTabCleanly() {
        val largeThought = (1..260).joinToString(" ") { idx -> "analisis_langkah_$idx" }
        val liveDraft = "Sedang menyusun modul:\n\n```kotlin\n" +
            (1..220).joinToString("\n") { "val item$it = $it" } +
            "\n```"

        composeTestRule.setContent {
            AdamStudioTheme {
                AgentRunInspectorSheet(
                    messageId = "msg-inspector-live",
                    modelLabel = "Gemini 2.5 Pro",
                    isStreaming = true,
                    isStopped = false,
                    errorMessage = null,
                    statusText = "Menulis kode workspace",
                    currentAttempt = 1,
                    currentRound = 2,
                    liveRoundDraft = liveDraft,
                    attemptLogs = emptyList(),
                    toolEvents = emptyList(),
                    thought = largeThought,
                    hasFinalContent = false,
                    hasWorkspaceFiles = true,
                    startedAtMs = System.currentTimeMillis() - 3_000L,
                    durationMs = null,
                    onClose = {},
                    onStop = {},
                    onContinue = {},
                    onOpenWorkspace = {},
                    onOpenArtifact = {},
                    onSendSteering = { true },
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("live_round_timeline_card")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("live_round_timeline_card").assertIsDisplayed()

        // Switch to Reasoning tab (tests countWordsFast + MarkdownRenderer with isStreaming=true)
        composeTestRule.onNodeWithTag("run_inspector_tab_thinking").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("260 kata")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("260 kata").assertIsDisplayed()
    }

    @Test
    fun agentForegroundService_sanitizesLongNotifications_updatesInPlace_andStopsCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        val hugeTitle = "Judul\nMultiBaris " + "A".repeat(160)
        val hugeDetail = "Mengalirkan respons\n(95120 kar.) " + "Z".repeat(250)

        assertEquals(AgentForegroundService.MAX_NOTIF_TITLE_CHARS, AgentForegroundService.sanitizeNotifTitle(hugeTitle).length)
        assertFalse(AgentForegroundService.sanitizeNotifTitle(hugeTitle).contains('\n'))
        assertEquals(AgentForegroundService.MAX_NOTIF_DETAIL_CHARS, AgentForegroundService.sanitizeNotifDetail(hugeDetail).length)
        assertFalse(AgentForegroundService.sanitizeNotifDetail(hugeDetail).contains('\n'))

        val controller = Robolectric.buildService(AgentForegroundService::class.java)
        val service = controller.create().get()
        service.onStartCommand(
            Intent(app, AgentForegroundService::class.java).apply {
                putExtra("extra_title", hugeTitle)
                putExtra("extra_detail", hugeDetail)
            },
            0,
            1,
        )

        val firstNotif = nm.activeNotifications.firstOrNull { it.id == AgentForegroundService.NOTIFICATION_ID }
        assertNotNull(firstNotif)

        // In-place update uses NotificationManager without crashing even with long strings
        AgentForegroundService.startOrUpdate(app, "Adam Studio • Chat", "Mengalirkan respons (98400 kar.)")
        val updatedText = nm.activeNotifications
            .firstOrNull { it.id == AgentForegroundService.NOTIFICATION_ID }
            ?.notification
            ?.extras
            ?.getCharSequence(android.app.Notification.EXTRA_TEXT)
            ?.toString()
        assertEquals("Mengalirkan respons (98400 kar.)", updatedText)

        AgentForegroundService.stop(app)
        controller.destroy()
    }

    @Test
    fun streamingRunSession_handles90kStreamingResponseAndOffloadsLargePayloadCleanly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dao = FakeConversationDao()
        val repo = StudioRepository(dao, tempRoot)
        val settingsStore = SettingsStore(app)
        val sessionRegistry = StudioSessionRegistry()
        val convLocks = ConcurrentHashMap<String, Mutex>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val longHtmlChunk = "```html\n" + (1..2700).joinToString("\n") { idx ->
                """<section data-id="$idx">Segment panjang respons streaming #$idx — konten multibyte UTF-8 ★</section>"""
            } + "\n```"
            assertTrue("Expected >90k chars, got ${longHtmlChunk.length}", longHtmlChunk.length > 90_000)

            val chunkSize = 18_000
            val ssePayload = buildString {
                var pos = 0
                while (pos < longHtmlChunk.length) {
                    val end = minOf(longHtmlChunk.length, pos + chunkSize)
                    val piece = longHtmlChunk.substring(pos, end)
                    val obj = JSONObject().put(
                        "candidates",
                        JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put(
                                    "parts",
                                    JSONArray().put(JSONObject().put("text", piece)),
                                ),
                            ).apply {
                                if (end == longHtmlChunk.length) put("finishReason", "STOP")
                            },
                        ),
                    )
                    append("data: ").append(obj.toString()).append("\n\n")
                    pos = end
                }
            }

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ssePayload.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                .build()

            val geminiEngine = GeminiEngine(
                keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKeyForStreamingTest123456" }, {}, mockHttp),
                gitHubClient = GitHubClient(mockHttp),
                daytonaClient = DaytonaClient(mockHttp),
                streamClient = mockHttp,
                quickClient = mockHttp,
            )

            val convId = "conv-stream-90k"
            val msgId = "msg-stream-90k"
            val userMsg = ChatMessage(id = "u-1", role = "user", content = "Buatkan halaman HTML sangat lengkap")
            val placeholder = ChatMessage(id = msgId, role = "assistant", content = "", isStreaming = true)
            val initialConv = Conversation(
                id = convId,
                title = "Tes Stream 90k",
                model = ModelCatalog.DEFAULT_MODEL_ID,
                builderMode = BuilderMode.CHAT,
                messages = listOf(userMsg, placeholder),
            )
            val convsFlow = MutableStateFlow(listOf(initialConv))
            val activeConvFlow = MutableStateFlow<Conversation?>(initialConv)
            val activeConvIdFlow = MutableStateFlow<String?>(convId)
            val activeModelFlow = MutableStateFlow(ModelCatalog.DEFAULT_MODEL_ID)
            val settingsFlow = MutableStateFlow(AppSettings(apiKey = "AIzaMockKeyForStreamingTest123456"))

            val host = object : StudioCoordinatorHost {
                override val application: Application = app
                override val scope: CoroutineScope = scope
                override val persistenceFallbackScope: CoroutineScope = scope
                override val repository: StudioRepository = repo
                override val settingsStore: SettingsStore = settingsStore
                override val sessionRegistry: StudioSessionRegistry = sessionRegistry
                override val convMutationLocks: ConcurrentHashMap<String, Mutex> = convLocks
                override val settings: StateFlow<AppSettings> = settingsFlow
                override val conversations: StateFlow<List<Conversation>> = convsFlow
                override val activeConversation: StateFlow<Conversation?> = activeConvFlow
                override val activeConversationId: StateFlow<String?> = activeConvIdFlow
                override val activeModelId: StateFlow<String> = activeModelFlow

                override fun currentSessionKey(): String = convId
                override fun markUserChangedSession() = Unit
                override fun syncActiveSessionUiState() = Unit
                override suspend fun updateConversationById(
                    convId: String,
                    fallback: Conversation?,
                    transform: (Conversation) -> Conversation,
                ): Conversation? = fallback?.let(transform)

                override fun mutateComposerStateFor(
                    sessionKey: String,
                    transform: (SessionComposerState) -> SessionComposerState,
                ): SessionComposerState = transform(SessionComposerState())

                override fun showToast(msg: String) = Unit
                override fun openDialog(dialog: StudioDialog?) = Unit
                override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) = Unit
                override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) = Unit
                override fun refreshKeyPoolStatus(probe: Boolean) = Unit
                override fun updateSettings(next: AppSettings) = Unit
                override fun cancelRecording() = Unit
            }

            val streamHandles = ConcurrentHashMap<String, StreamSessionHandle>()
            val handle = StreamSessionHandle(conversationId = convId, generation = 1L, activeMessageId = msgId)
            streamHandles[convId] = handle
            val notifUpdates = mutableListOf<String>()

            val session = StreamingRunSession(
                host = host,
                geminiEngine = geminiEngine,
                ttsController = StudioTtsController(app),
                streamHandles = streamHandles,
                refreshNotification = { hint, _ -> if (hint != null) notifUpdates.add(hint) },
                onAutoSyncNeeded = { _, _ -> },
                handle = handle,
                baseConv = initialConv.copy(messages = listOf(userMsg)),
                continueFromMsg = null,
                isNewConversation = false,
                assistantMsgId = msgId,
                placeholderAssistant = placeholder,
                initialConv = initialConv,
            )

            session.run()

            // Verify persisted conversation via repository + external payload offload for large UTF-8 payload
            val persistedList = repo.conversationsFlow.first()
            assertEquals(1, persistedList.size)
            val savedAssistant = persistedList.first().messages.last()
            assertFalse(savedAssistant.isStreaming)
            assertEquals(longHtmlChunk.length, savedAssistant.content.length)

            val rawEntity = dao.getByIdOnce(convId)
            assertNotNull(rawEntity)
            assertTrue(
                "Large >240KB payload must offload to external file pointer",
                rawEntity!!.payloadJson.contains("__externalPayloadVersion"),
            )
            assertTrue(notifUpdates.isNotEmpty())
            assertTrue(streamHandles.isEmpty())
            assertEquals(emptyMap<String, ActiveStreamState>(), sessionRegistry.streamStatesByConv.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chatMessageList_andIdeCodeBlockCard_handleConflatedStreamingAndWordWrapFallbackAbove400Lines() {
        val code460 = (1..460).joinToString("\n") { idx -> """<div id="n-$idx">Baris $idx</div>""" }
        val userMsg = ChatMessage(id = "u-list-1", role = "user", content = "Buat UI")
        val assistantMsg = ChatMessage(id = "a-list-1", role = "assistant", content = "", isStreaming = true)

        var streamContent by mutableStateOf("```html\n" + (1..40).joinToString("\n") { "<div>$it</div>" })
        var isStreamingState by mutableStateOf(true)

        composeTestRule.setContent {
            AdamStudioTheme {
                ChatMessageList(
                    messages = listOf(userMsg, assistantMsg.copy(isStreaming = isStreamingState)),
                    streamState = ActiveStreamState(
                        conversationId = "conv-list-e2e",
                        messageId = "a-list-1",
                        isStreaming = isStreamingState,
                        content = streamContent,
                    ),
                    playingTtsMessageId = null,
                    hasWorkspaceFiles = false,
                    conversationId = "conv-list-e2e",
                    onOpenArtifact = {},
                    onOpenWorkspace = {},
                    onSubmitClarification = { _, _ -> },
                    onContinueMessage = {},
                    onEditUserMessage = { _, _ -> },
                    onRegenerateAssistant = {},
                    onQuoteText = { _, _ -> },
                    onToggleStar = {},
                    onToggleSpeak = { _, _ -> },
                    onOpenDialog = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread {
            streamContent = "```html\n$code460\n```"
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Tampilkan semua (460 baris)")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.runOnUiThread { isStreamingState = false }
        composeTestRule.waitForIdle()

        // Expand 460-line code block and toggle word-wrap (> MAX_WRAPPED_CODE_ROWS=400 single-Text fallback)
        composeTestRule.onNodeWithText("Tampilkan semua (460 baris)").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Aktifkan word wrap").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Matikan wrap").assertIsDisplayed()
    }

    @Test
    fun thinkingCard_rendersLargeThoughtMidStreamAndSettlesCleanly() {
        val largeThought = buildString {
            appendLine("## Menganalisis Struktur")
            repeat(120) { idx -> appendLine("Memeriksa dependensi modul ke-$idx untuk kompatibilitas.") }
        }
        var streaming by mutableStateOf(true)
        composeTestRule.setContent {
            AdamStudioTheme {
                ThinkingCard(
                    thought = largeThought,
                    isStreaming = streaming,
                    durationMs = if (streaming) null else 2400L,
                    messageId = "msg-think-e2e",
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("LIVE").assertIsDisplayed()

        composeTestRule.runOnUiThread { streaming = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("2.4s").assertIsDisplayed()
    }

    @Test
    fun agentForegroundService_stopActionAndTimeout_invokeStopStreamHandlerAndClearNotification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var stopHandlerCount = 0
        AgentForegroundService.stopStreamHandler = { stopHandlerCount += 1 }

        val controller = Robolectric.buildService(AgentForegroundService::class.java)
        val service = controller.create().get()
        service.onStartCommand(
            Intent(app, AgentForegroundService::class.java).apply {
                putExtra("extra_title", "Harness Builder • Sesi")
                putExtra("extra_detail", "Putaran 2 (12000 kar.)")
            },
            0,
            1,
        )
        // Duplicate update should remain safe and no-op cleanly
        AgentForegroundService.startOrUpdate(app, "Harness Builder • Sesi", "Putaran 2 (12000 kar.)")

        // Action STOP_STREAM triggers handler
        service.onStartCommand(
            Intent(app, AgentForegroundService::class.java).apply {
                action = "com.adamstudio.workspace.action.STOP_STREAM"
            },
            0,
            2,
        )
        assertEquals(1, stopHandlerCount)

        // onTimeout also invokes stopStreamHandler safely
        service.onTimeout(3, 1)
        assertEquals(2, stopHandlerCount)
        controller.destroy()
    }

    @Test
    fun streamingRunSession_harnessBuilderBackgroundMode_persistsAttemptLogsAndHonorsCancellation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dao = FakeConversationDao()
        val repo = StudioRepository(dao, tempRoot)
        val settingsStore = SettingsStore(app)
        val sessionRegistry = StudioSessionRegistry()
        val convLocks = ConcurrentHashMap<String, Mutex>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val roundCounter = AtomicInteger(0)
            val largeThoughtPart = JSONObject().put("text", "Thinking ".repeat(2_000)).put("thought", true)
            val sseRound0 = "data: " + JSONObject().put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(largeThoughtPart)
                                .put(JSONObject().put("text", "Langkah 1: memindai struktur workspace.\n"))
                                .put(
                                    JSONObject().put(
                                        "functionCall",
                                        JSONObject()
                                            .put("name", "code_locate")
                                            .put("args", JSONObject().put("kind", "tree")),
                                    ),
                                ),
                        ),
                    ),
                ),
            ).toString() + "\n\n"
            val sseRound1 = "data: " + JSONObject().put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", "Menyusun harness builder tahap 1...")),
                        ),
                    ).put("finishReason", "STOP"),
                ),
            ).toString() + "\n\n"

            val cancelRoundReached = CountDownLatch(1)
            val allowCancelExit = CountDownLatch(1)
            val cancelTestActive = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    if (url.contains("daytona")) {
                        val body = when {
                            url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-hrn"}"""
                            url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                            else -> """{"id":"sb-hrn","state":"started"}"""
                        }
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    if (cancelTestActive.get() == 1) {
                        val r = roundCounter.getAndIncrement()
                        if (r == 0) {
                            return@addInterceptor Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(sseRound0.toResponseBody("text/event-stream".toMediaType()))
                                .build()
                        }
                        cancelRoundReached.countDown()
                        allowCancelExit.await(3, TimeUnit.SECONDS)
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(sseRound1.toResponseBody("text/event-stream".toMediaType()))
                            .build()
                    }
                    val body = if (roundCounter.getAndIncrement() == 0) sseRound0 else sseRound1
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                .build()

            val geminiEngine = GeminiEngine(
                keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKeyForHarnessTest123456" }, {}, mockHttp),
                gitHubClient = GitHubClient(mockHttp),
                daytonaClient = DaytonaClient(mockHttp),
                streamClient = mockHttp,
                quickClient = mockHttp,
            )

            val convId = "conv-harness-bg"
            val msgId = "msg-harness-bg"
            val userMsg = ChatMessage(id = "u-hrn", role = "user", content = "Bangun harness builder sederhana")
            val placeholder = ChatMessage(id = msgId, role = "assistant", content = "", isStreaming = true)
            val seededWs = VirtualWorkspace(projectId = "hrn-bg", daytonaSandboxId = "sb-hrn", vmBacked = true)
            val initialConv = Conversation(
                id = convId,
                title = "Harness Test",
                model = ModelCatalog.DEFAULT_MODEL_ID,
                builderMode = BuilderMode.HARNESS_BUILDER,
                workspace = seededWs,
                messages = listOf(userMsg, placeholder),
            )

            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaMockKeyForHarnessTest123456",
                    daytonaApiKey = "dt-mock-key",
                ),
            )
            val convsFlow = MutableStateFlow(listOf(initialConv))
            val activeConvFlow = MutableStateFlow<Conversation?>(initialConv)
            val activeConvIdFlow = MutableStateFlow<String?>(convId)
            val activeModelFlow = MutableStateFlow(ModelCatalog.DEFAULT_MODEL_ID)

            val host = object : StudioCoordinatorHost {
                override val application: Application = app
                override val scope: CoroutineScope = scope
                override val persistenceFallbackScope: CoroutineScope = scope
                override val repository: StudioRepository = repo
                override val settingsStore: SettingsStore = settingsStore
                override val sessionRegistry: StudioSessionRegistry = sessionRegistry
                override val convMutationLocks: ConcurrentHashMap<String, Mutex> = convLocks
                override val settings: StateFlow<AppSettings> = settingsFlow
                override val conversations: StateFlow<List<Conversation>> = convsFlow
                override val activeConversation: StateFlow<Conversation?> = activeConvFlow
                override val activeConversationId: StateFlow<String?> = activeConvIdFlow
                override val activeModelId: StateFlow<String> = activeModelFlow

                override fun currentSessionKey(): String = activeConvIdFlow.value ?: convId
                override fun markUserChangedSession() = Unit
                override fun syncActiveSessionUiState() = Unit
                override suspend fun updateConversationById(
                    convId: String,
                    fallback: Conversation?,
                    transform: (Conversation) -> Conversation,
                ): Conversation? = fallback?.let(transform)
                override fun mutateComposerStateFor(
                    sessionKey: String,
                    transform: (SessionComposerState) -> SessionComposerState,
                ): SessionComposerState = transform(SessionComposerState())
                override fun showToast(msg: String) = Unit
                override fun openDialog(dialog: StudioDialog?) = Unit
                override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) = Unit
                override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) = Unit
                override fun refreshKeyPoolStatus(probe: Boolean) = Unit
                override fun updateSettings(next: AppSettings) = Unit
                override fun cancelRecording() = Unit
            }

            val streamHandles = ConcurrentHashMap<String, StreamSessionHandle>()
            val handle = StreamSessionHandle(conversationId = convId, generation = 1L, activeMessageId = msgId)
            streamHandles[convId] = handle

            val session = StreamingRunSession(
                host = host,
                geminiEngine = geminiEngine,
                ttsController = StudioTtsController(app),
                streamHandles = streamHandles,
                refreshNotification = { _, _ -> },
                onAutoSyncNeeded = { _, _ -> },
                handle = handle,
                baseConv = initialConv.copy(messages = listOf(userMsg)),
                continueFromMsg = null,
                isNewConversation = false,
                assistantMsgId = msgId,
                placeholderAssistant = placeholder,
                initialConv = initialConv,
            )

            session.run()

            val persisted = repo.conversationsFlow.first().first { it.id == convId }
            val savedAssistant = persisted.messages.last()
            assertTrue(savedAssistant.isBackgroundRun)
            assertFalse(savedAssistant.isStreaming)
            assertTrue(savedAssistant.content.contains("Menyusun harness builder tahap 1"))
            assertTrue((savedAssistant.thought?.length ?: 0) > 10_000)
            assertTrue("Expected multi-round attemptLogs to be persisted", (savedAssistant.attemptLogs?.size ?: 0) >= 1)
            assertTrue(streamHandles.isEmpty())

            // Verify real cancellation persists stopped attemptLog & clears active stream handle
            cancelTestActive.set(1)
            roundCounter.set(0)
            val cancelConvId = "conv-harness-cancel"
            val cancelMsgId = "msg-harness-cancel"
            val cancelPlaceholder = ChatMessage(id = cancelMsgId, role = "assistant", content = "", isStreaming = true)
            val cancelConv = initialConv.copy(
                id = cancelConvId,
                messages = listOf(userMsg, cancelPlaceholder),
            )
            val cancelHandle = StreamSessionHandle(conversationId = cancelConvId, generation = 2L, activeMessageId = cancelMsgId)
            streamHandles[cancelConvId] = cancelHandle

            val cancelSession = StreamingRunSession(
                host = host,
                geminiEngine = geminiEngine,
                ttsController = StudioTtsController(app),
                streamHandles = streamHandles,
                refreshNotification = { _, _ -> },
                onAutoSyncNeeded = { _, _ -> },
                handle = cancelHandle,
                baseConv = cancelConv.copy(messages = listOf(userMsg)),
                continueFromMsg = null,
                isNewConversation = false,
                assistantMsgId = cancelMsgId,
                placeholderAssistant = cancelPlaceholder,
                initialConv = cancelConv,
            )
            val runJob = scope.launch { cancelSession.run() }
            assertTrue("Second round should start before cancellation", cancelRoundReached.await(5, TimeUnit.SECONDS))
            delay(50)
            cancelHandle.stopImmediateHook?.invoke()
            runJob.cancel()
            allowCancelExit.countDown()
            runJob.join()

            val stoppedConv = repo.conversationsFlow.first().first { it.id == cancelConvId }
            val stoppedMsg = stoppedConv.messages.last()
            assertTrue(stoppedMsg.stopped)
            assertFalse(stoppedMsg.isStreaming)
            assertTrue(stoppedMsg.attemptLogs.orEmpty().any { it.phase == "stopped" })
            assertTrue(streamHandles.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun domainHelpers_convHasCanvasArtifactsAndKeepLatestCode_preserveContractOnFastPathAndGiantBlocks() {
        val noFenceConv = Conversation(
            id = "c-plain",
            title = "Plain",
            model = ModelCatalog.DEFAULT_MODEL_ID,
            messages = listOf(ChatMessage(id = "m1", role = "assistant", content = "Tanpa kode blok apa pun.")),
        )
        assertFalse(StudioFormatUtils.convHasCanvas(noFenceConv))
        assertTrue(ArtifactEngine.extractArtifactsFromMarkdown("m1", "```html\nunclosed only").isEmpty())

        val htmlBlock = "```html\n" + (1..30).joinToString("\n") { "<div>line $it</div>" } + "\n```"
        val canvasConv = Conversation(
            id = "c-html",
            title = "HTML",
            model = ModelCatalog.DEFAULT_MODEL_ID,
            messages = listOf(ChatMessage(id = "m2", role = "assistant", content = htmlBlock)),
        )
        assertTrue(StudioFormatUtils.convHasCanvas(canvasConv))
        assertEquals(1, ArtifactEngine.extractArtifactsFromMarkdown("m2", htmlBlock).size)

        val msgs = listOf(
            ChatMessage(id = "a1", role = "assistant", content = htmlBlock),
            ChatMessage(id = "a2", role = "assistant", content = htmlBlock),
            ChatMessage(id = "a3", role = "assistant", content = "Teks biasa tanpa fence"),
        )
        val deduped = ContextManagerEngine.applyKeepLatestCodeToMessages(msgs, keepLatestBlocks = 1)
        assertTrue(deduped[0].content.contains("Versi kode html lama (31 baris)"))
        assertEquals(htmlBlock, deduped[1].content)
        assertEquals("Teks biasa tanpa fence", deduped[2].content)
    }
}
