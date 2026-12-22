package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.PersistedVisualBaseline
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.DEFAULT_MUTATING_TOOLS
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
import com.adamstudio.workspace.ui.viewmodel.coordinators.resolveInitialPreviousIncompleteReason
import com.adamstudio.workspace.ui.viewmodel.coordinators.resolveNextAttemptPreviousReason
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VerificationGateLoopFixesTest {

    private fun makeRuntime(http: OkHttpClient = OkHttpClient()): HarnessRuntime = HarnessRuntime(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
        activeCalls = mutableSetOf(),
    )

    private fun makeEngine(http: OkHttpClient): GeminiEngine = GeminiEngine(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
    )

    private fun noopCallbacks(
        onIncomplete: (String, Boolean) -> Unit = { _, _ -> },
        onRunJournal: (PersistedAgentRunJournal) -> Unit = {},
    ) = object : GeminiStreamCallbacks {
        override fun onDelta(text: String) {}
        override fun onThought(text: String) {}
        override fun onStatus(message: String) {}
        override fun onToolEvent(event: ToolTraceItem) {}
        override fun onClarification(clarification: EmergentClarification) {}
        override fun onPlan(plan: EmergentPlan) {}
        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
        override fun onGrounding(grounding: GroundingMetadataInfo) {}
        override fun onUsage(usage: TokenUsage) {}
        override fun onIncomplete(reason: String, retryable: Boolean) = onIncomplete(reason, retryable)
        override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) = onRunJournal(journal)
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) = onIncomplete(message, retryable)
    }

    @Test
    fun fix1_orchestratorHydratesVerifyGateRetries_doesNotResetToAttempt1OnResume() = runBlocking {
        val capturedBodies = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-gate"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-gate","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBodies.add(buf.readUtf8())
                val sse = """data: {"candidates":[{"content":{"parts":[{"text":"Sudah selesai."}]},"finishReason":"STOP"}]}""" + "\n\n"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engine = makeEngine(mockHttp)
        val emitted = mutableListOf<PersistedAgentRunJournal>()
        var incompleteReason: String? = null
        var incompleteRetryable: Boolean? = null

        // Case A: Already exhausted max retries (3/3 with Daytona active) -> must NOT re-enter gate loop.
        val exhaustedJournal = PersistedAgentRunJournal(
            lastCompletedRound = 5,
            verifyGateRetries = 3,
            wroteFilesInRun = true,
            wroteUiFilesInRun = true,
            staticOrBuildVerified = true,
            vmBuildPassedInRun = true,
            browserQaPassedInRun = false,
            requiresMandatoryVisualScreenshot = true,
            touchedUiPathsInRun = listOf("src/App.tsx", "src/index.css"),
        )
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Lanjutkan UI")),
            settings = AppSettings(apiKey = "AIzaResumeGateTest123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "app"),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = "[RESUMED RUN JOURNAL]",
            initialRunJournal = exhaustedJournal,
            callbacks = noopCallbacks(
                onIncomplete = { r, retry ->
                    incompleteReason = r
                    incompleteRetryable = retry
                },
                onRunJournal = { emitted.add(it) },
            ),
        )
        assertEquals("Exhausted verifyGateRetries must NOT loop again", 1, capturedBodies.size)
        assertEquals(3, emitted.last().verifyGateRetries)
        assertNotNull("Missing visual QA must still be reported honestly", incompleteReason)
        assertEquals(false, incompleteRetryable)

        // Case B: Partially used retries (2/3) -> next gate prompt must be PERCOBAAN 3/3 (NOT 1/3!).
        capturedBodies.clear()
        emitted.clear()
        val partialJournal = exhaustedJournal.copy(verifyGateRetries = 2)
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Lanjutkan UI")),
            settings = AppSettings(apiKey = "AIzaResumeGateTest123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "app"),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = "[RESUMED RUN JOURNAL]",
            initialRunJournal = partialJournal,
            callbacks = noopCallbacks(onRunJournal = { emitted.add(it) }),
        )
        assertEquals("One remaining retry should execute exactly 1 extra gate round", 2, capturedBodies.size)
        val unescapedGateBody = capturedBodies[1].replace("\\/", "/")
        assertTrue(
            "Gate prompt must continue at PERCOBAAN 3/3 rather than resetting to 1/3",
            unescapedGateBody.contains("PERCOBAAN 3/3"),
        )
        assertEquals(3, emitted.last().verifyGateRetries)
    }

    @Test
    fun fix1_orchestratorMarksDoomLoopAbortNonRetryable() = runBlocking {
        var callCount = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callCount += 1
                val req = chain.request()
                val sse = if (callCount <= 8) {
                    // Repeatedly invoke workspace_read_file on a missing path -> triggers identical failure doom loop abort.
                    """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_read_file","args":{"path":"src/missing.ts"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                } else {
                    """data: {"candidates":[{"content":{"parts":[{"text":"Done"}]},"finishReason":"STOP"}]}""" + "\n\n"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engine = makeEngine(mockHttp)
        var capturedReason: String? = null
        var capturedRetryable: Boolean? = null

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Baca file")),
            settings = AppSettings(apiKey = "AIzaDoomLoopTest123"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "app"),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(
                onIncomplete = { r, retry ->
                    capturedReason = r
                    capturedRetryable = retry
                },
            ),
        )
        assertNotNull("Doom-loop abort must report incomplete reason", capturedReason)
        assertEquals(
            "Doom-loop abort MUST be retryable=false so StreamingRunSession does not restart with fresh tracker",
            false,
            capturedRetryable,
        )
    }

    @Test
    fun fix1_and_fix4_journalSerializationAndLegacyFallback() {
        val tracker = BehavioralVerificationTracker()
        val scratchpad = AgentWorkingScratchpad()
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put(
                        "selfReview",
                        JSONObject().put("blockers", JSONArray().put("Endpoint /api/orders belum ada")),
                    ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("phase", "before")
                    .put(
                        "captures",
                        JSONArray()
                            .put(JSONObject().put("viewport", "desktop").put("captureMode", "viewport").put("rawHtmlControlCount", 1))
                            .put(JSONObject().put("viewport", "mobile").put("captureMode", "viewport"))
                            .put(JSONObject().put("viewport", "desktop_alt_theme").put("captureMode", "theme_variant"))
                            .put(JSONObject().put("viewport", "desktop_lower").put("captureMode", "scrolled_viewport")),
                    ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        val snap = tracker.buildJournalSnapshot(
            lastCompletedRound = 4,
            verifyGateRetries = 2,
            lastVerifyFailureHint = "Self-review blocker: Endpoint /api/orders belum ada",
            scratchpad = scratchpad,
        )
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
        val restored = codec.decodeFromString<PersistedAgentRunJournal>(codec.encodeToString(snap))
        assertEquals(listOf("Endpoint /api/orders belum ada"), restored.selfReviewBlockersInRun)
        assertEquals(4, restored.beforeVisualBaseline?.captureCount)
        assertEquals(2, restored.beforeVisualBaseline?.primaryCaptureCount)
        assertEquals(1, restored.beforeVisualBaseline?.maxMetricCounts?.get("rawHtml"))

        // Legacy journal without primaryCaptureCount (defaults to 0) must fall back to captureCount=4, NOT 1!
        val legacyJson = """{"beforeVisualBaseline":{"wcagContrastIssueCount":1,"captureCount":4}}"""
        val legacyJournal = codec.decodeFromString<PersistedAgentRunJournal>(legacyJson)
        assertEquals(0, legacyJournal.beforeVisualBaseline?.primaryCaptureCount)
        val hydrated = BehavioralVerificationTracker()
        hydrated.hydrateFromJournal(legacyJournal)
        val reExported = hydrated.buildJournalSnapshot(0, 0, null, AgentWorkingScratchpad())
        assertEquals(4, reExported.beforeVisualBaseline?.primaryCaptureCount)
    }

    @Test
    fun fix2_clippedElementCountContract_alignedInDaytonaE2eAndTracker() = runBlocking {
        val e2ePayload = JSONObject()
            .put("ok", true)
            .put("browserRan", true)
            .put("viewportsTested", JSONArray().put("desktop"))
            .put("results", JSONArray().put(JSONObject().put("kind", "assertion").put("target", "body").put("passed", true).put("detail", "ok")))
            .put("consoleErrors", JSONArray())
            .put("pageErrors", JSONArray())
            .put("httpErrors", JSONArray())
            .put("actionErrors", JSONArray())
            .put("brokenImageCount", 0)
            .put("horizontalOverflowPx", 0)
            .put("clippedElementCount", 2)
            .put("wcagContrastIssueCount", 0)
            .put("placeholderTextCount", 0)
            .put("clsScore", 0.0)
            .toString()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/sandbox/sb-clip") -> """{"id":"sb-clip","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-clip"}"""
                    url.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                        if (cmd.contains("__ALIVE__")) {
                            JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        } else {
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_E2E_START__\n$e2ePayload\n__ADAM_E2E_END__").toString()
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = DaytonaClient(mockHttp)
        val failRes = client.verifyE2eInSandbox(
            sandboxId = "sb-clip",
            failOnDomIssues = true,
            apiKey = "dt-key",
        )
        assertFalse("clippedElementCount=2 with failOnDomIssues=true must fail E2E", failRes.ok)
        assertTrue("Summary must explicitly report clipped=2: ${failRes.message}", failRes.message.orEmpty().contains("clipped=2"))

        val softRes = client.verifyE2eInSandbox(
            sandboxId = "sb-clip",
            failOnDomIssues = false,
            apiKey = "dt-key",
        )
        assertTrue("failOnDomIssues=false keeps ok=true", softRes.ok)
        assertTrue("Summary still reports clipped=2: ${softRes.message}", softRes.message.orEmpty().contains("clipped=2"))

        // Tracker must reset browserQaPassedInRun when DOM has clipped elements and surface exact reason.
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx").put("content", "<div className=\"p-4\">Hi</div>"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome("workspace_verify_project", JSONObject(), AgentToolResult(true, JSONObject().put("ok", true)), DEFAULT_MUTATING_TOOLS)
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true).put("clippedElementCount", 0)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.browserQaPassedInRun)

        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true).put("clippedElementCount", 2)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Clipped elements must reset browserQaPassedInRun to false", tracker.browserQaPassedInRun)
        assertEquals(listOf("clipped=2"), tracker.lastE2eDomIssuesInRun)
        val missing = tracker.missingGateRequirements(daytonaActive = true, workspace = null)
        assertTrue(
            "Gate message must mention exact clipped=2 DOM issue: $missing",
            missing.any { it.contains("sandbox_e2e_verify") && it.contains("clipped=2") },
        )

        // Later failing E2E with clipped=0 must clear stale clipped=2 instead of leaking it.
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject(),
            AgentToolResult(false, JSONObject().put("ok", false).put("browserRan", true).put("clippedElementCount", 0)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue("Stale clipped=2 must be cleared on newer E2E failure with clipped=0", tracker.lastE2eDomIssuesInRun.isEmpty())
        assertFalse(tracker.browserQaPassedInRun)

        // Clean re-run of build + E2E clears DOM issues and passes gate.
        tracker.recordToolOutcome("workspace_verify_project", JSONObject(), AgentToolResult(true, JSONObject().put("ok", true)), DEFAULT_MUTATING_TOOLS)
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true).put("clippedElementCount", 0)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.browserQaPassedInRun)
        assertTrue(tracker.lastE2eDomIssuesInRun.isEmpty())
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = null).isEmpty())
    }

    @Test
    fun fix3_verifyProjectHonestBlockerSummary_andSchedulerPreservesFailureHint() = runBlocking {
        // Workspace with missing contract file triggers self-review blocker while static check stays green.
        val ws = VirtualWorkspace(
            projectId = "orders-app",
            daytonaSandboxId = "sb-verify",
            files = mapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"orders-app","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.2.0"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile(
                    "index.html",
                    """<!doctype html><html><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>""",
                    "html",
                ),
                "src/main.tsx" to WorkspaceFile(
                    "src/main.tsx",
                    """import React from "react"; export default function App() { return <div>Orders</div>; }""",
                    "tsx",
                ),
            ),
            plan = EmergentPlan(
                title = "Orders App",
                summary = "Aplikasi manajemen order",
                filesContract = listOf("src/api/orders.ts"),
                status = "building",
                tasks = listOf(
                    EmergentPlanTask(
                        id = "t1",
                        title = "API Orders",
                        status = "in_progress",
                    ),
                ),
            ),
        )
        var roundCall = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-verify"}"""
                        url.endsWith("/process/execute") ->
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_VERIFY_BUILD_OK__").toString()
                        else -> """{"id":"sb-verify","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                roundCall += 1
                val sse = if (roundCall == 1) {
                    """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"all"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                } else {
                    """data: {"candidates":[{"content":{"parts":[{"text":"Perlu perbaikan kontrak."}]},"finishReason":"STOP"}]}""" + "\n\n"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()
        val ctx = HarnessToolContext(
            runtime = makeRuntime(mockHttp),
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaHintPersistTest123", daytonaApiKey = "dt-key"),
        )
        val res = WorkspaceVerifyProjectTool.execute(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            ctx,
        )
        assertTrue("Build/static check itself stays ok=true for compatibility", res.ok)
        assertTrue("hasSelfReviewBlockers must be true", res.json.optBoolean("hasSelfReviewBlockers"))
        val blockersArr = res.json.optJSONArray("selfReviewBlockers")
        assertNotNull(blockersArr)
        assertTrue((blockersArr?.length() ?: 0) > 0)
        val summary = res.json.optString("summary")
        assertTrue("Summary must explicitly report self-review blocker: $summary", summary.contains("blocker", ignoreCase = true))
        assertTrue("Summary must mention missing contract file: $summary", summary.contains("src/api/orders.ts"))

        // VerificationGateTracker surfaces the exact blocker text (preserving "workspace_verify_project" and "blocker").
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/main.tsx").put("content", "export const x = 1;"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "all"), res, DEFAULT_MUTATING_TOOLS)
        val missing = tracker.missingGateRequirements(daytonaActive = false, workspace = ws)
        assertTrue(
            "Missing gate must contain workspace_verify_project, blocker, and exact file name: $missing",
            missing.any { it.contains("workspace_verify_project") && it.contains("blocker") && it.contains("src/api/orders.ts") },
        )

        // End-to-end scheduler check: when workspace_verify_project returns ok=true with selfReview.blockers,
        // emitted journal's lastVerifyFailureHint must NOT be wiped to null!
        val emitted = mutableListOf<PersistedAgentRunJournal>()
        makeEngine(mockHttp).runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Verifikasi")),
            settings = AppSettings(apiKey = "AIzaHintPersistTest123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(onRunJournal = { emitted.add(it) }),
        )
        val lastHint = emitted.lastOrNull()?.lastVerifyFailureHint
        assertNotNull("lastVerifyFailureHint must be preserved when self-review blockers exist", lastHint)
        assertTrue("lastVerifyFailureHint must contain blocker detail: $lastHint", lastHint!!.contains("src/api/orders.ts"))
        assertTrue(emitted.last().selfReviewBlockersInRun.any { it.contains("src/api/orders.ts") })
    }

    @Test
    fun fix4_exceededOrRegressed_noFalsePositivesOnTargetedAfterOrVariantDilution() {
        fun capture(
            vp: String,
            mode: String = "viewport",
            wcag: Int = 0,
            rawHtml: Int = 0,
            customScroll: Boolean = true,
        ) = JSONObject()
            .put("viewport", vp)
            .put("captureMode", mode)
            .put("horizontalOverflowPx", 0)
            .put("rootTextLength", 300)
            .put("brokenImageCount", 0)
            .put("wcagContrastIssueCount", wcag)
            .put("rawHtmlControlCount", rawHtml)
            .put("hasCustomScrollbar", customScroll)

        // 1) Before has 4 captures (2 primary + 2 variants) with wcag=1, rawHtml=1.
        //    Targeted after has 2 primary captures with SAME wcag=1, rawHtml=1 -> must NOT false-positive!
        val tracker1 = BehavioralVerificationTracker()
        tracker1.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "before").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 1, rawHtml = 1))
                        .put(capture("mobile"))
                        .put(capture("desktop_alt_theme", mode = "theme_variant"))
                        .put(capture("desktop_lower", mode = "scrolled_viewport")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker1.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 1, rawHtml = 1))
                        .put(capture("mobile")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Same count on fewer targeted captures must NOT trigger critical regression", tracker1.hasCriticalVisualBlockerInRun)
        assertFalse("Same count on fewer targeted captures must NOT trigger soft polish regression", tracker1.visualIssuesPendingInRun)
        assertTrue(tracker1.browserQaPassedInRun)

        // 2) Targeted after with HIGHER wcag=2 > 1 -> MUST catch real regression!
        tracker1.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 2))
                        .put(capture("mobile")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue("Higher issue count on fewer captures MUST trigger regression", tracker1.hasCriticalVisualBlockerInRun)
        assertFalse(tracker1.browserQaPassedInRun)

        // 3) Expanded after (4 captures) vs before (2 captures): same density (2/4 vs 1/2) -> NO false positive;
        //    worse density (3/4 vs 1/2) -> MUST catch regression!
        val tracker2 = BehavioralVerificationTracker()
        tracker2.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "before").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 1))
                        .put(capture("mobile")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker2.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 1))
                        .put(capture("mobile", wcag = 1))
                        .put(capture("desktop_alt_theme", mode = "theme_variant"))
                        .put(capture("desktop_lower", mode = "scrolled_viewport")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Same density on expanded captures must NOT regress", tracker2.hasCriticalVisualBlockerInRun)

        tracker2.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", wcag = 2))
                        .put(capture("mobile", wcag = 1))
                        .put(capture("desktop_alt_theme", mode = "theme_variant"))
                        .put(capture("desktop_lower", mode = "scrolled_viewport")),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue("Worse density on expanded captures MUST regress", tracker2.hasCriticalVisualBlockerInRun)

        // 4) Variant dilution guard for primary-only metrics (rawHtmlControlCount):
        //    Before: 1 primary + 2 variants (rawHtml=1). After: 2 primary, no variants (rawHtml=2 -> same primary density).
        val tracker3 = BehavioralVerificationTracker()
        tracker3.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "before").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", rawHtml = 1))
                        .put(capture("desktop_alt_theme", mode = "theme_variant", rawHtml = 0))
                        .put(capture("desktop_lower", mode = "scrolled_viewport", rawHtml = 0)),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker3.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", rawHtml = 1))
                        .put(capture("mobile", rawHtml = 1)),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(
            "Primary-only rawHtmlControlCount density (2/2 vs 1/1) must NOT be diluted by variants: ${tracker3.softVisualPolishNotesInRun}",
            tracker3.softVisualPolishNotesInRun.isEmpty(),
        )

        tracker3.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(capture("desktop", rawHtml = 2))
                        .put(capture("mobile", rawHtml = 1)),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(
            "Real increase in primary rawHtmlControlCount density (3/2 vs 1/1) MUST flag soft polish",
            tracker3.softVisualPolishNotesInRun.isEmpty(),
        )
    }

    @Test
    fun fix3_nullOrEmptySelfReviewBlockers_doNotLeakStaleState() {
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx").put("content", "export const ok = true;"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "static"),
            AgentToolResult(true, JSONObject().put("ok", true).put("blockers", JSONArray().put("Unused route"))),
            DEFAULT_MUTATING_TOOLS,
        )
        assertEquals(listOf("Unused route"), tracker.selfReviewBlockersInRun)

        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "static"),
            AgentToolResult(true, JSONObject().put("ok", true).put("blockers", JSONArray())),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.selfReviewBlockersInRun.isEmpty())
        assertFalse(tracker.hasSelfReviewBlockers)
    }

    @Test
    fun fix3_readParallelSelfReview_updatesLastVerifyFailureHint() = runBlocking {
        val ws = VirtualWorkspace(
            projectId = "parallel-sr-app",
            daytonaSandboxId = "sb-sr",
            files = mapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"parallel-sr-app","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.2.0"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile(
                    "index.html",
                    """<!doctype html><html><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>""",
                    "html",
                ),
                "src/main.tsx" to WorkspaceFile(
                    "src/main.tsx",
                    """import React from "react"; export default function App() { return <div>Hi</div>; }""",
                    "tsx",
                ),
            ),
            plan = EmergentPlan(
                title = "Parallel SR",
                summary = "Cek read-parallel self-review",
                filesContract = listOf("src/api/checkout.ts"),
                status = "building",
            ),
        )
        var roundCall = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-sr"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-sr","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                roundCall += 1
                val sse = if (roundCall == 1) {
                    """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_read_file","args":{"path":"src/main.tsx"}}},{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"static"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                } else {
                    """data: {"candidates":[{"content":{"parts":[{"text":"Selesai cek."}]},"finishReason":"STOP"}]}""" + "\n\n"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val emitted = mutableListOf<PersistedAgentRunJournal>()
        makeEngine(mockHttp).runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Audit statis")),
            settings = AppSettings(apiKey = "AIzaParallelSrTest123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(onRunJournal = { emitted.add(it) }),
        )
        val lastHint = emitted.lastOrNull()?.lastVerifyFailureHint
        assertNotNull("READ_PARALLEL static verify with blockers must set lastVerifyFailureHint", lastHint)
        assertTrue("Hint must mention missing contract file: $lastHint", lastHint!!.contains("src/api/checkout.ts"))
    }

    @Test
    fun fix1_resumePreviousIncompleteReason_readsStatusTextOnStoppedManualContinueAndErrorOnRetry() {
        assertNull(resolveInitialPreviousIncompleteReason(null))
        assertEquals(
            "HTTP 500 error",
            resolveInitialPreviousIncompleteReason(
                ChatMessage(id = "m1", role = "assistant", content = "", stopped = true, error = "HTTP 500 error", statusText = "Fallback status"),
            ),
        )
        assertEquals(
            "Doom-loop terdeteksi — silakan koreksi instruksi",
            resolveInitialPreviousIncompleteReason(
                ChatMessage(id = "m2", role = "assistant", content = "partial", stopped = true, error = null, statusText = "Doom-loop terdeteksi — silakan koreksi instruksi"),
            ),
        )
        assertEquals(
            "Batas 28 langkah tercapai",
            resolveInitialPreviousIncompleteReason(
                ChatMessage(id = "m3", role = "assistant", content = "partial", stopped = true, error = "   ", statusText = "Batas 28 langkah tercapai"),
            ),
        )
        assertNull(
            "Non-stopped statusText must NOT be treated as an incomplete reason",
            resolveInitialPreviousIncompleteReason(
                ChatMessage(id = "m4", role = "assistant", content = "ok", stopped = false, error = null, statusText = "Menghubungkan..."),
            ),
        )
        assertNull(
            resolveInitialPreviousIncompleteReason(
                ChatMessage(id = "m5", role = "assistant", content = "", stopped = true, error = " ", statusText = "   "),
            ),
        )

        assertEquals("Doom-loop", resolveNextAttemptPreviousReason("Doom-loop", "HTTP 500"))
        assertEquals("HTTP 500", resolveNextAttemptPreviousReason(null, "HTTP 500"))
        assertEquals("HTTP 500", resolveNextAttemptPreviousReason("  ", "HTTP 500"))
        assertNull(resolveNextAttemptPreviousReason(null, "  "))
    }
}

