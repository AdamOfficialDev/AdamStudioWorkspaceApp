package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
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
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.guards.isEffectiveMutatingToolOutcome
import com.adamstudio.workspace.harness.guards.updateVerifiedStateAfterTool
import com.adamstudio.workspace.harness.subagent.DelegateSubAgentTool
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import kotlinx.coroutines.runBlocking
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
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VerificationGateFullAuditFixesTest {

    private fun makeEngine(http: OkHttpClient): GeminiEngine = GeminiEngine(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
    )

    private fun noopCallbacks(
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
        override fun onIncomplete(reason: String, retryable: Boolean) {}
        override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) = onRunJournal(journal)
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) {}
    }

    private fun baseWebWorkspace(): VirtualWorkspace = VirtualWorkspace(
        projectId = "gate-full-audit",
        daytonaSandboxId = "sb-full-audit",
        files = mapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"gate-full-audit","scripts":{"build":"vite build"},"dependencies":{"react":"^18.2.0"}}""",
                "json",
            ),
            "index.html" to WorkspaceFile(
                "index.html",
                """<!doctype html><html><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>""",
                "html",
            ),
            "src/main.tsx" to WorkspaceFile(
                "src/main.tsx",
                """export default function App() { return <div>Hi</div>; }""",
                "tsx",
            ),
        ),
    )

    @Test
    fun fix1_partialSubdirOrCustomCommandChecksNeverPassFullProjectBuildGate() {
        val subdirAll = JSONObject().put("checkType", "all").put("subdir", "frontend")
        val customCmd = JSONObject().put("checkType", "build").put("command", "echo custom-ok")
        val dotSubdir = JSONObject().put("checkType", "build").put("subdir", "./")

        assertFalse(updateVerifiedStateAfterTool(false, "workspace_verify_project", subdirAll, ok = true))
        assertFalse(updateVerifiedStateAfterTool(false, "workspace_verify_project", customCmd, ok = true))
        assertFalse(updateVerifiedStateAfterTool(false, "sandbox_check_project", subdirAll, ok = true))
        assertFalse(updateVerifiedStateAfterTool(false, "sandbox_check_project", customCmd, ok = true))
        // Dot subdir or blank still counts as full root scope
        assertTrue(updateVerifiedStateAfterTool(false, "workspace_verify_project", dotSubdir, ok = true))
        // Partial failure MUST invalidate an already-verified run
        assertFalse(updateVerifiedStateAfterTool(true, "sandbox_check_project", subdirAll, ok = false))

        val ws = baseWebWorkspace()
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "backend/server.ts").put("content", "export const x = 1;"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )

        // Subdir-scoped check & custom command must leave staticOrBuildVerified false
        tracker.recordToolOutcome(
            "workspace_verify_project",
            subdirAll,
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.staticOrBuildVerified)

        tracker.recordToolOutcome(
            "sandbox_check_project",
            customCmd,
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.staticOrBuildVerified)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = ws).isNotEmpty())

        // Full-scope check finally passes the build gate
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.vmBuildPassedInRun)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = ws).isEmpty())
    }

    @Test
    fun fix2_failedTypecheckLintAndPythonTestCannotBeBypassedByBuildOnlyCheck() {
        val pythonWs = VirtualWorkspace(
            projectId = "py-api",
            files = mapOf(
                "requirements.txt" to WorkspaceFile("requirements.txt", "fastapi\npytest\n", "text"),
                "app.py" to WorkspaceFile("app.py", "def health(): return {'ok': True}\n", "python"),
            ),
        )

        // 1. Failing typecheck cannot be bypassed by checkType="build", even after patching a file
        val tsTracker = BehavioralVerificationTracker()
        tsTracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/logic.ts").put("content", "export const x: number = 'bad';"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tsTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "typecheck"),
            AgentToolResult(false, JSONObject().put("ok", false).put("summary", "TS2322 type mismatch")),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tsTracker.staticOrBuildVerified)

        // Attempt to bypass with checkType="build" (ok=true) without running tsc
        tsTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("build-only check must NOT bypass failed typecheck", tsTracker.staticOrBuildVerified)
        val missing1 = tsTracker.missingGateRequirements(daytonaActive = true, workspace = baseWebWorkspace())
        assertTrue("Gate message must identify typecheck, got: $missing1", missing1.any { it.contains("typecheck") })

        // Even after patching file, checkType="build" alone stays blocked until typecheck or full "all" runs
        tsTracker.recordToolOutcome(
            "workspace_patch_file",
            JSONObject().put("path", "src/logic.ts").put("search", "'bad'").put("replace", "1"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tsTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tsTracker.staticOrBuildVerified)

        // Passing typecheck restores staticOrBuildVerified since build just passed cleanly
        tsTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "typecheck"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tsTracker.staticOrBuildVerified)
        assertTrue(tsTracker.missingGateRequirements(daytonaActive = true, workspace = baseWebWorkspace()).isEmpty())

        // 2. Python pytest failure (no package.json scripts.test) cannot be bypassed by build OR checkType="all"
        val pyTracker = BehavioralVerificationTracker()
        pyTracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "app.py").put("content", "def health(): return {'ok': False}\n"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        pyTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(false, JSONObject().put("ok", false).put("summary", "1 failed in pytest")),
            DEFAULT_MUTATING_TOOLS,
        )
        pyTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("checkType='all' must NOT clear failed test", pyTracker.staticOrBuildVerified)
        val missingPy = pyTracker.missingGateRequirements(daytonaActive = true, workspace = pythonWs)
        assertTrue("Gate must block on failed test even without package.json scripts.test: $missingPy", missingPy.any { it.contains("test") })

        // Journal round-trip keeps the failed test blocking across resume
        val snap = pyTracker.buildJournalSnapshot(1, 0, null, AgentWorkingScratchpad())
        val hydrated = BehavioralVerificationTracker().apply { hydrateFromJournal(snap) }
        assertFalse(hydrated.staticOrBuildVerified)
        assertTrue(hydrated.missingGateRequirements(daytonaActive = true, workspace = pythonWs).any { it.contains("test") })

        hydrated.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(hydrated.staticOrBuildVerified)
        assertTrue(hydrated.missingGateRequirements(daytonaActive = true, workspace = pythonWs).isEmpty())
    }

    @Test
    fun fix3_verifyFailureHint_clearsOnStaticResolveAndNeverWipedByUnrelatedTools() = runBlocking {
        val ws = baseWebWorkspace().copy(
            plan = EmergentPlan(
                title = "Orders",
                summary = "Cek hint cleanup",
                filesContract = listOf("src/api/orders.ts"),
                status = "building",
            ),
        )
        var callNum = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-full-audit"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ADAM_VERIFY_BUILD_OK__\n__ADAM_CHECK_OK__").toString()
                        else -> """{"id":"sb-full-audit","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                callNum += 1
                // Round 1: build passes with selfReview blocker (sets "Self-review blocker: ...")
                // Round 2: unrelated checkType="test" passes (must NOT wipe self-review hint!)
                // Round 3: write missing contract file + checkType="static" clean (MUST clear self-review hint!)
                val sse = when (callNum) {
                    1 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"all"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    2 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"test"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    3 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_write_file","args":{"path":"src/api/orders.ts","content":"export const orders = [];"}}},{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"static"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    else -> """data: {"candidates":[{"content":{"parts":[{"text":"Berhasil diperbaiki."}]},"finishReason":"STOP"}]}""" + "\n\n"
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
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Audit orders")),
            settings = AppSettings(apiKey = "AIzaHintLifecycleTest", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(onRunJournal = { emitted.add(it) }),
        )

        val hints = emitted.map { it.lastVerifyFailureHint }
        assertTrue(
            "Expected Self-review blocker hint to persist after unrelated test pass, hints=$hints",
            hints.count { it != null && it.contains("src/api/orders.ts") } >= 2,
        )
        assertNull(
            "Static self-review passing cleanly MUST clear Self-review blocker hint, got: ${emitted.lastOrNull()?.lastVerifyFailureHint}",
            emitted.lastOrNull()?.lastVerifyFailureHint,
        )

        // Second scenario: typecheck fails (READ/SEQUENTIAL), then static verify passes (READ_PARALLEL) -> must NOT wipe typecheck hint!
        var callNum2 = 0
        val mockHttp2 = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-full-audit"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 1).put("result", "error TS2304: Cannot find name 'Order'").toString()
                        else -> """{"id":"sb-full-audit","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                callNum2 += 1
                val sse = when (callNum2) {
                    1 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"typecheck"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    2 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_read_file","args":{"path":"src/main.tsx"}}},{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"static"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    else -> """data: {"candidates":[{"content":{"parts":[{"text":"Perlu fix TS."}]},"finishReason":"STOP"}]}""" + "\n\n"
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

        val emitted2 = mutableListOf<PersistedAgentRunJournal>()
        val cleanPlanWs = ws.copy(plan = EmergentPlan(title = "Orders", summary = "ok", filesContract = emptyList(), status = "building"))
        makeEngine(mockHttp2).runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u2", role = "user", content = "Cek typecheck")),
            settings = AppSettings(apiKey = "AIzaHintLifecycleTest2", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = cleanPlanWs,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(onRunJournal = { emitted2.add(it) }),
        )
        val finalHint2 = emitted2.lastOrNull()?.lastVerifyFailureHint
        assertNotNull("Static self-review passing in READ_PARALLEL must NOT wipe pending typecheck failure hint", finalHint2)
    }

    @Test
    fun fix4_e2eWithFailOnBrowserErrorsFalseBlocksConsolePageAndHttpErrors() {
        val ws = baseWebWorkspace()
        val tracker = BehavioralVerificationTracker()

        // Interactive backend/logic edit (non-UI .ts) so browserQa wouldn't run unless e2e catches it
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/api.ts").put("content", "export async function load() { return fetch('/api/orders', { method: 'POST' }); }"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )

        // sandbox_e2e_verify(failOnBrowserErrors=false) returns ok=true despite runtime console/page/http errors
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/").put("failOnBrowserErrors", false),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("consoleErrors", JSONArray().put("TypeError: x is null"))
                    .put("pageErrors", JSONArray().put("Uncaught ReferenceError"))
                    .put("httpErrors", JSONArray().put("500 /api/orders")),
            ),
            DEFAULT_MUTATING_TOOLS,
        )

        assertFalse("e2ePassedInRun must remain false when browser runtime errors occurred", tracker.e2ePassedInRun)
        assertTrue("e2eFailedInRun must arm when browser runtime errors occurred", tracker.e2eFailedInRun)
        assertFalse("browserQaPassedInRun must remain false when browser runtime errors occurred", tracker.browserQaPassedInRun)
        assertTrue(tracker.lastE2eDomIssuesInRun.contains("consoleErrors=1"))
        assertTrue(tracker.lastE2eDomIssuesInRun.contains("pageErrors=1"))
        assertTrue(tracker.lastE2eDomIssuesInRun.contains("httpErrors=1"))

        val missing = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Gate must block E2E with failOnBrowserErrors=false and surface error counts, got: $missing",
            missing.any { it.contains("consoleErrors=1") && it.contains("httpErrors=1") },
        )

        // Re-running clean E2E unblocks both e2ePassedInRun & browserQaPassedInRun
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("consoleErrors", JSONArray())
                    .put("pageErrors", JSONArray())
                    .put("httpErrors", JSONArray()),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.e2ePassedInRun)
        assertFalse(tracker.e2eFailedInRun)
        assertTrue(tracker.browserQaPassedInRun)
        assertTrue(tracker.lastE2eDomIssuesInRun.isEmpty())
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = ws).isEmpty())
    }

    @Test
    fun fix5_precompositeGridTrackedAsMutatingRemotionClipAndUpdatesVmTree() = runBlocking {
        val gridArgs = JSONObject().put("action", "precomposite_grid").put("outputName", "panel_grid.mp4")
        assertTrue(isActionAwareMutatingToolCall("sandbox_video_clipper", gridArgs))
        assertTrue(isEffectiveMutatingToolOutcome("sandbox_video_clipper", gridArgs, AgentToolResult(true, JSONObject().put("ok", true))))

        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "sandbox_render_remotion",
            JSONObject().put("renderType", "video"),
            AgentToolResult(true, JSONObject().put("ok", true).put("renderType", "video")),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.remotionRenderedVideoInRun)

        tracker.recordToolOutcome(
            "sandbox_video_clipper",
            gridArgs,
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("action", "precomposite_grid")
                    .put("outputRelPath", "public/clips/panel_grid.mp4"),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.touchedRemotionInRun)
        assertTrue(tracker.clipperCutInRun)
        assertFalse(tracker.staticOrBuildVerified)
        assertFalse(tracker.remotionRenderedInRun)
        assertFalse(tracker.remotionRenderedVideoInRun)

        val ws = VirtualWorkspace(projectId = "reanimate-grid", daytonaSandboxId = "sb-grid")
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "sandbox_render_remotion",
            JSONObject().put("renderType", "still"),
            AgentToolResult(true, JSONObject().put("ok", true).put("renderType", "still")),
            DEFAULT_MUTATING_TOOLS,
        )
        val missingAfterStill = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "precomposite_grid must demand final MP4 video render (not still only), got: $missingAfterStill",
            missingAfterStill.any { it.contains("sandbox_render_remotion") && it.contains("video") },
        )

        // Real tool execution test: handlePrecompositeGrid updates ws.vmFileTree with outputRelPath & proxyRelPath
        val clipPayload = JSONObject()
            .put("outputRelPath", "public/clips/panel_grid.mp4")
            .put("proxyRelPath", "public/clips/panel_grid_proxy.mp4")
            .put("outputSizeBytes", 123456L)
            .put("proxySizeBytes", 23456L)
            .put("durationSec", 12.5)
            .put("width", 1080)
            .put("height", 1920)
            .put("fps", 30)
            .put("hasAudio", true)
            .toString()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-grid"}"""
                    url.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmdBody = buf.readUtf8()
                        val resStr = when {
                            cmdBody.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/user__ADAM_HOME__"
                            cmdBody.contains("precomposite_grid") || cmdBody.contains("layout") ->
                                "__ADAM_CLIP_START__\n$clipPayload\n__ADAM_CLIP_END__"
                            else -> "__ALIVE__"
                        }
                        JSONObject().put("exitCode", 0).put("result", resStr).toString()
                    }
                    else -> """{"id":"sb-grid","state":"started"}"""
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

        var updatedWs = ws
        val daytona = DaytonaClient(mockHttp)
        val engine = makeEngine(mockHttp)
        val execRes = SandboxVideoClipperTool.execute(
            toolName = "sandbox_video_clipper",
            args = JSONObject()
                .put("action", "precomposite_grid")
                .put("remotePath", "/home/user/.adam-media/raw.mp4")
                .put("outputName", "panel_grid.mp4")
                .put(
                    "faces",
                    JSONArray()
                        .put(JSONObject().put("x", 0.1).put("y", 0.2).put("w", 0.2).put("h", 0.3))
                        .put(JSONObject().put("x", 0.6).put("y", 0.2).put("w", 0.2).put("h", 0.3)),
                ),
            ctx = HarnessToolContext(
                runtime = com.adamstudio.workspace.harness.core.HarnessRuntime(
                    daytonaClient = daytona,
                    gitHubClient = GitHubClient(mockHttp),
                    keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
                    streamClient = mockHttp,
                    quickClient = mockHttp,
                    activeCalls = Collections.synchronizedSet(mutableSetOf()),
                ),
                workspace = updatedWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-key"),
                onWorkspaceUpdate = { updatedWs = it },
            ),
        )
        assertTrue("precomposite_grid failed: ${execRes.json}", execRes.ok)
        assertTrue(updatedWs.vmFileTree.contains("public/clips/panel_grid.mp4"))
        assertTrue(updatedWs.vmFileTree.contains("public/clips/panel_grid_proxy.mp4"))
    }

    @Test
    fun fix6_workerNoOpVerifyDoesNotInvalidateGateAndWorkerWebAssetTriggersUiQa() = runBlocking {
        // 1. Worker running only workspace_verify_project (no file changes) must emit workspaceUpdated=false
        val ws = baseWebWorkspace()
        var subCall = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-full-audit"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ADAM_VERIFY_BUILD_OK__").toString()
                        else -> """{"id":"sb-full-audit","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                subCall += 1
                val sse = if (subCall == 1) {
                    """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_verify_project","args":{"checkType":"all"}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                } else {
                    """data: {"candidates":[{"content":{"parts":[{"text":"Verifikasi worker selesai, tidak ada perubahan."}]},"finishReason":"STOP"}]}""" + "\n\n"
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

        val workerVerifyOnlyRes = DelegateSubAgentTool.execute(
            toolName = "delegate_subagent",
            args = JSONObject()
                .put("role", "worker_implementer")
                .put("goal", "Verifikasi proyek tanpa edit file")
                .put("scopePaths", JSONArray().put("src"))
                .put("maxRounds", 3),
            ctx = HarnessToolContext(
                runtime = HarnessRuntime(
                    daytonaClient = DaytonaClient(mockHttp),
                    gitHubClient = GitHubClient(mockHttp),
                    keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
                    streamClient = mockHttp,
                    quickClient = mockHttp,
                    activeCalls = Collections.synchronizedSet(mutableSetOf()),
                ),
                workspace = ws,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(apiKey = "AIzaWorkerAuditTest", daytonaApiKey = "dt-key"),
                latestUserPrompt = "Audit",
                onWorkspaceUpdate = {},
            ),
        )
        assertTrue(workerVerifyOnlyRes.ok)
        assertFalse("worker_implementer without file edits must set workspaceUpdated=false", workerVerifyOnlyRes.json.optBoolean("workspaceUpdated"))

        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.e2ePassedInRun)

        tracker.recordToolOutcome("delegate_subagent", JSONObject().put("role", "worker_implementer"), workerVerifyOnlyRes, DEFAULT_MUTATING_TOOLS)
        assertFalse("Non-mutating worker_implementer must NOT set wroteFilesInRun", tracker.wroteFilesInRun)
        assertTrue("Non-mutating worker_implementer must NOT invalidate staticOrBuildVerified", tracker.staticOrBuildVerified)
        assertTrue("Non-mutating worker_implementer must NOT invalidate e2ePassedInRun", tracker.e2ePassedInRun)

        // 2. Worker generating web asset via stagedFiles / generatedWebAssets MUST arm UI + mandatory screenshot gate
        val assetTracker = BehavioralVerificationTracker(isReanimateMode = false)
        assetTracker.recordToolOutcome(
            "delegate_subagent",
            JSONObject().put("role", "worker_implementer"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("stagedFiles", JSONArray().put("public/assets/hero.webp"))
                    .put("generatedWebAssets", JSONArray().put("public/assets/hero.webp"))
                    .put("workspaceUpdated", true),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(assetTracker.wroteFilesInRun)
        assertTrue(assetTracker.wroteUiFilesInRun)
        assetTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        // E2E without screenshot shouldn't satisfy mandatory visual screenshot triggered by generated web asset
        assetTracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        val missingAssetQa = assetTracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Worker-generated web asset must require sandbox_capture_screenshot, got: $missingAssetQa",
            missingAssetQa.any { it.contains("sandbox_capture_screenshot") },
        )
    }

    @Test
    fun fix7_runCommandSyncedFromVmAndGitCheckoutArmWroteFilesAndInvalidateGates() {
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.wroteFilesInRun)
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.e2ePassedInRun)

        // Read-only / zero-sync sandbox_run_command must keep wroteFilesInRun=false
        tracker.recordToolOutcome(
            "sandbox_run_command",
            JSONObject().put("command", "ls -la"),
            AgentToolResult(true, JSONObject().put("exitCode", 0).put("syncedFromVm", 0)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.wroteFilesInRun)
        assertTrue(tracker.staticOrBuildVerified)

        // Even non-zero exit sandbox_run_command with syncedFromVm > 0 (e.g., partial codegen) MUST arm wroteFilesInRun & invalidate
        tracker.recordToolOutcome(
            "sandbox_run_command",
            JSONObject().put("command", "npx prisma generate"),
            AgentToolResult(false, JSONObject().put("exitCode", 1).put("syncedFromVm", 2)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.wroteFilesInRun)
        assertFalse(tracker.staticOrBuildVerified)
        assertFalse(tracker.vmBuildPassedInRun)
        assertFalse(tracker.e2ePassedInRun)

        // Now test sandbox_git(action="checkout"): clean 0-sync vs real branch switch
        val gitTracker = BehavioralVerificationTracker()
        gitTracker.recordToolOutcome(
            "sandbox_git",
            JSONObject().put("action", "status"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(gitTracker.wroteFilesInRun)

        gitTracker.recordToolOutcome(
            "sandbox_git",
            JSONObject().put("action", "checkout").put("branch", "main"),
            AgentToolResult(true, JSONObject().put("ok", true).put("syncedFromVm", 0)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Zero-file checkout must NOT set wroteFilesInRun", gitTracker.wroteFilesInRun)

        gitTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(gitTracker.staticOrBuildVerified)

        gitTracker.recordToolOutcome(
            "sandbox_git",
            JSONObject().put("action", "checkout").put("branch", "feature/v2"),
            AgentToolResult(true, JSONObject().put("ok", true).put("syncedFromVm", 3)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(gitTracker.wroteFilesInRun)
        assertFalse(gitTracker.staticOrBuildVerified)
        assertFalse(gitTracker.vmBuildPassedInRun)
        assertTrue(gitTracker.missingGateRequirements(daytonaActive = true, workspace = baseWebWorkspace()).isNotEmpty())
    }
}
