package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.adamstudio.workspace.data.model.AgentAttemptLog
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import com.adamstudio.workspace.ui.components.AssistantMessageCard
import com.adamstudio.workspace.ui.components.BackgroundRunCard
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.sheets.AgentRunInspectorSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class BackgroundRunAndInspectorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private fun sseToolTurn(name: String, args: JSONObject): String {
        val part = JSONObject().put(
            "functionCall",
            JSONObject().put("name", name).put("args", args),
        )
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", JSONArray().put(part)))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String): String {
        val part = JSONObject().put("text", text)
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", JSONArray().put(part)))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    @Test
    fun chatMessage_backgroundRunFields_roundTripAndLegacyDeserialize() {
        val log = AgentAttemptLog(
            id = "log-1",
            attempt = 2,
            round = 3,
            phase = "retrying",
            narrative = "Memperbaiki error memori VM dan membangun ulang UI.",
            statusText = "Perbaikan ulang",
            errorSummary = "VM memory limit reached",
            toolCount = 4,
            durationMs = 6200L,
            timestamp = 1700000000000L,
        )
        val original = ChatMessage(
            id = "m-bg-1",
            role = "assistant",
            content = "UI berhasil diperbaiki dan diverifikasi.",
            isBackgroundRun = true,
            attemptLogs = listOf(log),
            backgroundDurationMs = 15400L,
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<ChatMessage>(encoded)
        assertTrue(decoded.isBackgroundRun)
        assertEquals(1, decoded.attemptLogs?.size)
        assertEquals("log-1", decoded.attemptLogs?.first()?.id)
        assertEquals("retrying", decoded.attemptLogs?.first()?.phase)
        assertEquals(15400L, decoded.backgroundDurationMs)

        // Legacy payload without background fields must deserialize safely
        val legacyJson = """{"id":"legacy-1","role":"assistant","content":"Jawaban lama"}"""
        val legacyDecoded = json.decodeFromString<ChatMessage>(legacyJson)
        assertFalse(legacyDecoded.isBackgroundRun)
        assertNull(legacyDecoded.attemptLogs)
        assertNull(legacyDecoded.backgroundDurationMs)
    }

    @Test
    fun geminiEngine_emitsIntermediateAndFinalRoundCallbacks_whilePreservingDeltaContract() = runBlocking {
        var roundIdx = 0
        val responses = listOf(
            sseToolTurn("workspace_write_file", JSONObject().put("path", "src/V.tsx").put("content", "export const V = () => <div/>;")),
            sseTextTurn("Draft awal selesai"),
            sseToolTurn("workspace_verify_project", JSONObject()),
            sseToolTurn(
                "sandbox_e2e_verify",
                JSONObject()
                    .put("route", "/")
                    .put("assertions", JSONArray().put(JSONObject().put("type", "textVisible").put("text", "OK"))),
            ),
            sseTextTurn("Terverifikasi bersih"),
        )
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-bg"}"""
                        u.endsWith("/process/execute") -> {
                            val buf = okio.Buffer()
                            req.body?.writeTo(buf)
                            val cmdTxt = buf.readUtf8()
                            when {
                                cmdTxt.contains("__ALIVE__") -> """{"exitCode":0,"result":"__ALIVE__"}"""
                                cmdTxt.contains("adam-e2e") || cmdTxt.contains("adam-pw") -> {
                                    val e2ePayload = JSONObject()
                                        .put("ok", true)
                                        .put("results", JSONArray().put(JSONObject().put("kind", "assertion").put("target", "textVisible:OK").put("passed", true).put("detail", "OK")))
                                        .put("consoleErrors", JSONArray())
                                        .put("pageErrors", JSONArray())
                                        .put("httpErrors", JSONArray())
                                        .put("actionErrors", JSONArray())
                                    JSONObject()
                                        .put("exitCode", 0)
                                        .put("result", "__ADAM_E2E_START__\n$e2ePayload\n__ADAM_E2E_END__")
                                        .toString()
                                }
                                else -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                            }
                        }
                        u.contains("/sandbox") -> """{"id":"sb-bg","state":"started"}"""
                        else -> """{"ok":true}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(dBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val bodyStr = responses.getOrElse(roundIdx++) { sseTextTurn("OK") }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        val startedRounds = mutableListOf<Int>()
        val committed = mutableListOf<Triple<Int, String, Boolean>>()
        val deltas = StringBuilder()

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat komponen V")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt_mock_test",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(
                projectId = "bg-sep",
                files = linkedMapOf("package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"^18.3.1"}}""", "json")),
            ),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onRoundStarted(roundIndex: Int) {
                    startedRounds += roundIndex
                }

                override fun onRoundCommitted(
                    roundIndex: Int,
                    roundText: String,
                    isIntermediate: Boolean,
                    reason: String?,
                ) {
                    committed += Triple(roundIndex, roundText, isIntermediate)
                }

                override fun onDelta(text: String) { deltas.append(text) }
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        assertTrue("Expected multiple rounds started", startedRounds.size >= 3)
        assertTrue(
            "Expected intermediate rounds committed before final answer",
            committed.any { it.third && it.second.contains("Draft awal selesai") },
        )
        val finals = committed.filter { !it.third }
        assertEquals("Expected exactly one final non-intermediate round", 1, finals.size)
        assertEquals("Terverifikasi bersih", finals.first().second.trim())
        assertTrue(deltas.toString().contains("Draft awal selesai\n\nTerverifikasi bersih"))
    }

    @Test
    fun backgroundRunCard_rendersLiveAndCompletedStates_andFiresOpenCallback() {
        var openedLive = false
        composeTestRule.setContent {
            AdamStudioTheme {
                BackgroundRunCard(
                    messageId = "msg-live",
                    isStreaming = true,
                    hasFinalContent = false,
                    isStopped = false,
                    errorMessage = null,
                    statusText = "Memverifikasi UI di Daytona",
                    currentAttempt = 2,
                    currentRound = 3,
                    liveRoundDraft = "Menjalankan ulang vite build…",
                    attemptLogs = listOf(
                        AgentAttemptLog(id = "a1", attempt = 1, round = 1, phase = "retrying", toolCount = 2),
                    ),
                    toolEvents = listOf(
                        ToolTraceItem(
                            id = "t1",
                            name = "workspace_verify_project",
                            argsSummary = "npm run build",
                            status = "running",
                        ),
                    ),
                    thought = "",
                    startedAtMs = System.currentTimeMillis() - 4000L,
                    durationMs = null,
                    onOpenInspector = { openedLive = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Bekerja di latar belakang • Percobaan 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lihat Proses").assertIsDisplayed()
        composeTestRule.onNodeWithText("Verify").assertIsDisplayed()
        composeTestRule.onNodeWithText("VERIFIKASI").assertIsDisplayed()
        composeTestRule.onNodeWithTag("background_run_card_msg-live").performClick()
        assertTrue(openedLive)
    }

    @Test
    fun backgroundRunCard_collapsesToSummaryPillOnceFinished() {
        var openedDone = false
        composeTestRule.setContent {
            AdamStudioTheme {
                BackgroundRunCard(
                    messageId = "msg-done",
                    isStreaming = false,
                    hasFinalContent = true,
                    isStopped = false,
                    errorMessage = null,
                    statusText = "Selesai",
                    currentAttempt = 2,
                    currentRound = 4,
                    liveRoundDraft = "",
                    attemptLogs = listOf(
                        AgentAttemptLog(id = "a1", attempt = 1, round = 1, phase = "building"),
                        AgentAttemptLog(id = "a2", attempt = 2, round = 2, phase = "completed"),
                    ),
                    toolEvents = listOf(
                        ToolTraceItem(id = "t1", name = "workspace_patch_files", argsSummary = "App.tsx", status = "done"),
                    ),
                    thought = "Reasoning lengkap",
                    startedAtMs = 0L,
                    durationMs = 12_000L,
                    onOpenInspector = { openedDone = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Proses latar belakang selesai").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lihat Proses").assertIsDisplayed()
        composeTestRule.onNodeWithTag("background_run_card_msg-done").performClick()
        assertTrue(openedDone)
    }

    @Test
    fun assistantMessageCard_hidesInlineThinkingAndToolsInBackgroundMode_butPreservesNormalChatMode() {
        val thoughtText = "INTERNAL_THOUGHT_HIDDEN_IN_CHAT"
        val toolItem = ToolTraceItem(
            id = "t-inline",
            name = "workspace_read_files",
            argsSummary = "src/App.tsx",
            status = "done",
        )
        val msgBg = ChatMessage(
            id = "bg-card-msg",
            role = "assistant",
            content = "Jawaban final bersih untuk user.",
            thought = thoughtText,
            toolEvents = listOf(toolItem),
            isBackgroundRun = true,
            attemptLogs = listOf(AgentAttemptLog(id = "l1", attempt = 1, round = 1, phase = "completed")),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                AssistantMessageCard(
                    message = msgBg,
                    isStreaming = false,
                    statusText = "",
                    content = msgBg.content,
                    thought = thoughtText,
                    toolEvents = listOf(toolItem),
                    clarification = null,
                    plan = null,
                    grounding = null,
                    usage = null,
                    metrics = null,
                    isSpeaking = false,
                    hasWorkspaceFiles = true,
                    isBackgroundRun = true,
                    attemptLogs = msgBg.attemptLogs.orEmpty(),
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
        composeTestRule.onNodeWithTag("background_run_card_bg-card-msg").assertIsDisplayed()
        composeTestRule.onNodeWithText("Jawaban final bersih untuk user.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reasoning Process").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tool_trace_header_toggle").assertDoesNotExist()
    }

    @Test
    fun assistantMessageCard_keepsInlineThinkingAndToolsWhenNotBackgroundRun() {
        val thoughtText = "Normal chat reasoning trace"
        val toolItem = ToolTraceItem(
            id = "t-norm",
            name = "github_read_file",
            argsSummary = "README.md",
            status = "done",
        )
        val msgNormal = ChatMessage(
            id = "normal-msg",
            role = "assistant",
            content = "Hasil normal chat.",
            thought = thoughtText,
            toolEvents = listOf(toolItem),
            isBackgroundRun = false,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                AssistantMessageCard(
                    message = msgNormal,
                    isStreaming = false,
                    statusText = "",
                    content = msgNormal.content,
                    thought = thoughtText,
                    toolEvents = listOf(toolItem),
                    clarification = null,
                    plan = null,
                    grounding = null,
                    usage = null,
                    metrics = null,
                    isSpeaking = false,
                    hasWorkspaceFiles = false,
                    isBackgroundRun = false,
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
        composeTestRule.onNodeWithText("Reasoning Process").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tool_trace_header_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("background_run_card_normal-msg").assertDoesNotExist()
    }

    @Test
    fun agentRunInspectorSheet_switchesTabs_expandsTools_sendsSteering_andCloses() {
        var closed = false
        var sentSteering = ""
        val events = listOf(
            ToolTraceItem(
                id = "ev-diff",
                name = "workspace_patch_files",
                argsSummary = "src/App.tsx",
                status = "done",
                resultSummary = "Patch berhasil diterapkan",
                diffLines = listOf("@@ -1 +1 @@", "-broken", "+fixed"),
                diffAdded = 1,
                diffRemoved = 1,
            ),
        )
        val logs = listOf(
            AgentAttemptLog(
                id = "l-1",
                attempt = 1,
                round = 1,
                phase = "retrying",
                narrative = "Percobaan pertama menemukan error pada tipe layout.",
                statusText = "Perbaikan ulang",
                errorSummary = "Type error TS2322",
                toolCount = 1,
                durationMs = 3100L,
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                AgentRunInspectorSheet(
                    messageId = "insp-1",
                    modelLabel = "gemini-3.8-flash",
                    isStreaming = true,
                    isStopped = false,
                    errorMessage = null,
                    statusText = "Menjalankan verifikasi UI…",
                    currentAttempt = 2,
                    currentRound = 2,
                    liveRoundDraft = "Sedang menguji tampilan dashboard secara langsung.",
                    attemptLogs = logs,
                    toolEvents = events,
                    thought = "Analisis reasoning internal lengkap.",
                    hasFinalContent = false,
                    hasWorkspaceFiles = true,
                    startedAtMs = System.currentTimeMillis() - 5000L,
                    durationMs = null,
                    onClose = { closed = true },
                    onStop = {},
                    onContinue = {},
                    onOpenWorkspace = {},
                    onOpenArtifact = {},
                    onSendSteering = { dir ->
                        sentSteering = dir
                        true
                    },
                )
            }
        }

        composeTestRule.waitForIdle()
        // Attempts tab visible with timeline log and live round draft
        composeTestRule.onNodeWithTag("attempt_log_card_l-1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_round_timeline_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Percobaan pertama menemukan error pada tipe layout.").assertIsDisplayed()

        // Switch to Tools tab -> ToolTraceCard expanded automatically
        composeTestRule.onNodeWithTag("run_inspector_tab_tools").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("run_inspector_tools_content").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tool_diff_toggle_ev-diff").assertIsDisplayed()

        // Live badge on Reasoning tab must stay compact & single-line (no vertical letter wrapping like L/i/v/e)
        val liveBadgeNode = composeTestRule.onNodeWithText("Live", useUnmergedTree = true)
        liveBadgeNode.assertIsDisplayed()
        val liveSize = liveBadgeNode.fetchSemanticsNode().size
        assertTrue(
            "Expected single-line Live badge height <= 72px (24dp at xxhdpi), got ${liveSize.width}x${liveSize.height}",
            liveSize.height in 1..72 && liveSize.width > 0,
        )

        // Switch to Reasoning tab -> complete thought rendered
        composeTestRule.onNodeWithTag("run_inspector_tab_thinking").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("run_inspector_thinking_content").assertIsDisplayed()
        composeTestRule.onNodeWithText("Analisis reasoning internal lengkap.").assertIsDisplayed()

        // Send live steering command (and verify quick preset chip is rendered)
        composeTestRule.onNodeWithText("Fokus error terakhir").assertIsDisplayed()
        composeTestRule.onNodeWithTag("run_inspector_steering_input").performTextInput("Fokus perbaiki tombol checkout")
        composeTestRule.onNodeWithTag("run_inspector_steering_send_button").performClick()
        assertEquals("Fokus perbaiki tombol checkout", sentSteering)

        // Close inspector sheet
        composeTestRule.onNodeWithTag("run_inspector_close_button").performClick()
        assertTrue(closed)
    }

    @Test
    fun resolveBackgroundRunStage_handlesPlanBuildVerifyAndStreamingFinalCleanly() {
        assertEquals(
            com.adamstudio.workspace.ui.components.BackgroundRunStage.PLAN,
            com.adamstudio.workspace.ui.components.resolveBackgroundRunStage(
                isStreaming = true,
                hasFinalContent = false,
                isStopped = false,
                errorMessage = null,
                statusText = "Menyiapkan rencana…",
                attemptLogs = emptyList(),
                toolEvents = emptyList(),
                currentRound = 1,
            ),
        )
        assertEquals(
            com.adamstudio.workspace.ui.components.BackgroundRunStage.BUILD,
            com.adamstudio.workspace.ui.components.resolveBackgroundRunStage(
                isStreaming = true,
                hasFinalContent = false,
                isStopped = false,
                errorMessage = null,
                statusText = "Menulis komponen",
                attemptLogs = emptyList(),
                toolEvents = listOf(ToolTraceItem(id = "w1", name = "workspace_write_files", argsSummary = "App.tsx", status = "running")),
                currentRound = 2,
            ),
        )
        assertEquals(
            com.adamstudio.workspace.ui.components.BackgroundRunStage.VERIFY,
            com.adamstudio.workspace.ui.components.resolveBackgroundRunStage(
                isStreaming = true,
                hasFinalContent = false,
                isStopped = false,
                errorMessage = null,
                statusText = "Menjalankan E2E",
                attemptLogs = emptyList(),
                toolEvents = listOf(ToolTraceItem(id = "v1", name = "sandbox_e2e_verify", argsSummary = "/", status = "running")),
                currentRound = 3,
            ),
        )
        assertEquals(
            com.adamstudio.workspace.ui.components.BackgroundRunStage.FINAL,
            com.adamstudio.workspace.ui.components.resolveBackgroundRunStage(
                isStreaming = true,
                hasFinalContent = true,
                isStopped = false,
                errorMessage = null,
                statusText = "Menyusun jawaban",
                attemptLogs = listOf(AgentAttemptLog(id = "b1", attempt = 1, round = 2, phase = "building")),
                toolEvents = listOf(ToolTraceItem(id = "v1", name = "sandbox_e2e_verify", argsSummary = "/", status = "done")),
                currentRound = 4,
            ),
        )
    }

    @Test
    fun studioSegmentedTabBar_scrollableMode_rendersAllTabLabelsAndBadgesVisibly() {
        var selectedIdx = 3
        composeTestRule.setContent {
            AdamStudioTheme {
                StudioSegmentedTabBar(
                    tabs = listOf(
                        StudioTabItem(0, "Preview", Icons.Filled.Visibility, testTag = "workspace_tab_0"),
                        StudioTabItem(1, "Files", Icons.Filled.Code, badge = "27", testTag = "workspace_tab_1"),
                        StudioTabItem(2, "Terminal", Icons.Filled.Terminal, badge = "4", testTag = "workspace_tab_2"),
                        StudioTabItem(3, "Cloud VM", Icons.Filled.Cloud, testTag = "workspace_tab_3"),
                    ),
                    selectedIndex = selectedIdx,
                    onSelect = { selectedIdx = it },
                )
            }
        }

        composeTestRule.waitForIdle()
        listOf("Preview", "Files", "27", "Terminal", "4", "Cloud VM").forEach { label ->
            val node = composeTestRule.onNodeWithText(label, useUnmergedTree = true)
            node.assertIsDisplayed()
            val size = node.fetchSemanticsNode().size
            assertTrue("Expected positive dimensions for '$label', got ${size.width}x${size.height}", size.width > 0 && size.height > 0)
        }
        val previewBounds = composeTestRule.onNodeWithTag("workspace_tab_0").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected Preview tab not clipped on left edge, got left=${previewBounds.left}", previewBounds.left >= 0f)
        composeTestRule.onNodeWithTag("workspace_tab_2").performClick()
        assertEquals(2, selectedIdx)
    }

    @Test
    fun backgroundRunCard_whenStoppedWithFinalContent_showsPausedAndReasonInsteadOfCompleted() {
        composeTestRule.setContent {
            AdamStudioTheme {
                BackgroundRunCard(
                    messageId = "msg-stopped-content",
                    isStreaming = false,
                    hasFinalContent = true,
                    isStopped = true,
                    errorMessage = null,
                    statusText = "Perubahan kode belum lolos verifikasi akhir (`workspace_verify_project`).",
                    currentAttempt = 1,
                    currentRound = 4,
                    liveRoundDraft = "",
                    attemptLogs = listOf(
                        AgentAttemptLog(id = "a1", attempt = 1, round = 1, phase = "building"),
                        AgentAttemptLog(id = "a2", attempt = 1, round = 2, phase = "verifying"),
                    ),
                    toolEvents = listOf(
                        ToolTraceItem(id = "t1", name = "workspace_verify_project", argsSummary = "all", status = "error"),
                    ),
                    thought = "",
                    startedAtMs = 0L,
                    durationMs = 8_000L,
                    onOpenInspector = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Proses latar belakang terjeda").assertIsDisplayed()
        composeTestRule.onNodeWithText("Perubahan kode belum lolos verifikasi akhir (`workspace_verify_project`).").assertIsDisplayed()
        composeTestRule.onNodeWithText("Proses latar belakang selesai").assertDoesNotExist()
    }

    @Test
    fun backgroundRunCard_whenErroredWithFinalContent_showsFailedInsteadOfCompleted() {
        composeTestRule.setContent {
            AdamStudioTheme {
                BackgroundRunCard(
                    messageId = "msg-err-content",
                    isStreaming = false,
                    hasFinalContent = true,
                    isStopped = true,
                    errorMessage = "Koneksi Daytona VM terputus.",
                    statusText = "",
                    currentAttempt = 1,
                    currentRound = 2,
                    liveRoundDraft = "",
                    attemptLogs = emptyList(),
                    toolEvents = emptyList(),
                    thought = "",
                    startedAtMs = 0L,
                    durationMs = 3_000L,
                    onOpenInspector = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Proses latar belakang gagal").assertIsDisplayed()
        composeTestRule.onNodeWithText("Koneksi Daytona VM terputus.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Proses latar belakang selesai").assertDoesNotExist()
    }

    @Test
    fun agentRunInspectorSheet_whenStoppedWithFinalContent_showsTerjedaAndContinueButton() {
        var continued = false
        composeTestRule.setContent {
            AdamStudioTheme {
                AgentRunInspectorSheet(
                    messageId = "insp-stopped",
                    modelLabel = "gemini-3.8-flash",
                    isStreaming = false,
                    isStopped = true,
                    errorMessage = null,
                    statusText = "Perubahan kode belum lolos verifikasi akhir.",
                    currentAttempt = 1,
                    currentRound = 3,
                    liveRoundDraft = "",
                    attemptLogs = listOf(
                        AgentAttemptLog(id = "l1", attempt = 1, round = 1, phase = "building"),
                    ),
                    toolEvents = listOf(
                        ToolTraceItem(id = "t1", name = "workspace_verify_project", argsSummary = "all", status = "error"),
                    ),
                    thought = "",
                    hasFinalContent = true,
                    hasWorkspaceFiles = true,
                    startedAtMs = 0L,
                    durationMs = 7_500L,
                    onClose = {},
                    onStop = {},
                    onContinue = { continued = true },
                    onOpenWorkspace = {},
                    onOpenArtifact = {},
                    onSendSteering = { false },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Terjeda").assertIsDisplayed()
        composeTestRule.onNodeWithText("Selesai").assertDoesNotExist()
        composeTestRule.onNodeWithText("Terverifikasi").assertDoesNotExist()
        composeTestRule.onNodeWithTag("run_inspector_continue_button").assertIsDisplayed().performClick()
        assertTrue(continued)
    }

    @Test
    fun agentRunInspectorSheet_whenCompletedClean_showsSelesaiAndVerifiedWithoutContinueButton() {
        composeTestRule.setContent {
            AdamStudioTheme {
                AgentRunInspectorSheet(
                    messageId = "insp-clean",
                    modelLabel = "gemini-3.8-flash",
                    isStreaming = false,
                    isStopped = false,
                    errorMessage = null,
                    statusText = "Selesai",
                    currentAttempt = 1,
                    currentRound = 2,
                    liveRoundDraft = "",
                    attemptLogs = listOf(
                        AgentAttemptLog(id = "l1", attempt = 1, round = 1, phase = "completed"),
                    ),
                    toolEvents = listOf(
                        ToolTraceItem(id = "t1", name = "workspace_verify_project", argsSummary = "all", status = "done"),
                    ),
                    thought = "",
                    hasFinalContent = true,
                    hasWorkspaceFiles = true,
                    startedAtMs = 0L,
                    durationMs = 5_000L,
                    onClose = {},
                    onStop = {},
                    onContinue = {},
                    onOpenWorkspace = {},
                    onOpenArtifact = {},
                    onSendSteering = { false },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Selesai").assertIsDisplayed()
        composeTestRule.onNodeWithText("Terverifikasi").assertIsDisplayed()
        composeTestRule.onNodeWithText("Terjeda").assertDoesNotExist()
        composeTestRule.onNodeWithTag("run_inspector_continue_button").assertDoesNotExist()
    }
}

