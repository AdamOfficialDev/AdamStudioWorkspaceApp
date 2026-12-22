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
import com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.isEffectiveMutatingToolOutcome
import com.adamstudio.workspace.harness.guards.updateVerifiedStateAfterTool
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EmergentGateAuditFixesTest {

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

    private fun baseWorkspace(): VirtualWorkspace = VirtualWorkspace(
        projectId = "gate-audit-app",
        files = mapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"gate-audit-app","scripts":{"build":"vite build"},"dependencies":{"react":"^18.2.0"}}""",
                "json",
            ),
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App() { return <div/>; }", "tsx"),
        ),
    )

    @Test
    fun a1_selfReviewBlockerCannotBeBypassedByMutationAndBuildOnlyVerify() {
        val tracker = BehavioralVerificationTracker()
        val ws = baseWorkspace()

        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx").put("content", "export default function App() { return <div>v1</div>; }"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("vmBuildRan", true)
                    .put(
                        "selfReview",
                        JSONObject().put("ok", false).put("blockers", JSONArray().put("Missing src/api/orders.ts")),
                    ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.hasSelfReviewBlockers)
        assertFalse(tracker.needsSelfReviewReverifyInRun)

        // Mutate unrelated file: old blocker list clears, but re-verification flag MUST stay armed.
        tracker.recordToolOutcome(
            "workspace_patch_file",
            JSONObject().put("path", "src/App.tsx").put("search", "v1").put("replace", "v2"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.hasSelfReviewBlockers)
        assertTrue(tracker.needsSelfReviewReverifyInRun)

        // Build-only verify skips WorkspaceSelfReviewEngine -> gate MUST remain blocked!
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.needsSelfReviewReverifyInRun)
        val missingAfterBuild = tracker.missingGateRequirements(daytonaActive = false, workspace = ws)
        assertTrue(
            "Expected gate to demand self-review re-run after build-only verify, got: $missingAfterBuild",
            missingAfterBuild.any { it.contains("self-review", ignoreCase = true) },
        )

        // Journal round-trip preserves needsSelfReviewReverifyInRun across resume.
        val snap = tracker.buildJournalSnapshot(1, 0, null, AgentWorkingScratchpad())
        val hydrated = BehavioralVerificationTracker().apply { hydrateFromJournal(snap) }
        assertTrue(hydrated.needsSelfReviewReverifyInRun)

        // sandbox_check_project(build) must NOT clear needsSelfReviewReverifyInRun either.
        hydrated.recordToolOutcome(
            "sandbox_check_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(hydrated.needsSelfReviewReverifyInRun)

        // Re-running static self-review with clean blockers clears the flag and unblocks the gate.
        hydrated.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "static"),
            AgentToolResult(true, JSONObject().put("ok", true).put("blockers", JSONArray())),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(hydrated.needsSelfReviewReverifyInRun)
        assertFalse(hydrated.hasSelfReviewBlockers)
        assertTrue(hydrated.missingGateRequirements(daytonaActive = false, workspace = ws).isEmpty())
    }

    @Test
    fun a2_workspaceDeleteFileTriggersWroteFilesAndUiPathTracking() {
        val ws = baseWorkspace()

        // Deleting a non-UI .ts file must arm wroteFilesInRun & block gate until verified.
        val tsTracker = BehavioralVerificationTracker()
        tsTracker.recordToolOutcome(
            "workspace_delete_file",
            JSONObject().put("path", "src/utils/helper.ts"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tsTracker.wroteFilesInRun)
        assertFalse(tsTracker.wroteUiFilesInRun)
        assertFalse(tsTracker.staticOrBuildVerified)
        assertTrue(tsTracker.missingGateRequirements(daytonaActive = false, workspace = ws).isNotEmpty())

        // Deleting a UI .tsx file must also arm wroteUiFilesInRun and require browser QA.
        val uiTracker = BehavioralVerificationTracker()
        uiTracker.recordToolOutcome(
            "workspace_delete_file",
            JSONObject().put("path", "src/components/Banner.tsx"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(uiTracker.wroteFilesInRun)
        assertTrue(uiTracker.wroteUiFilesInRun)
        assertFalse(uiTracker.minorNonLayoutUiOnlyInRun)
        uiTracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        val missingUi = uiTracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Deleting UI file should require real-browser QA when Daytona active, got: $missingUi",
            missingUi.any { it.contains("real-browser", ignoreCase = true) || it.contains("sandbox_capture_screenshot") },
        )

        // Failed delete must NOT arm wroteFilesInRun or wroteUiFilesInRun.
        val failedTracker = BehavioralVerificationTracker()
        failedTracker.recordToolOutcome(
            "workspace_delete_file",
            JSONObject().put("path", "src/components/Banner.tsx"),
            AgentToolResult(false, JSONObject().put("ok", false).put("error", "not found")),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(failedTracker.wroteFilesInRun)
        assertFalse(failedTracker.wroteUiFilesInRun)
    }

    @Test
    fun a3_e2eClsScoreAboveThresholdIsTrackedAsDomIssueWithBoundaryChecks() {
        val ws = baseWorkspace()
        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx").put("content", "export default function App() { return <div>Hi</div>; }"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )

        // ok=true (failOnDomIssues=false) with CLS=0.45 must block browserQaPassedInRun and surface CLS detail.
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("clsScore", 0.45),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(tracker.browserQaPassedInRun)
        assertEquals(listOf("CLS=0.45"), tracker.lastE2eDomIssuesInRun)
        val missing = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue("Gate message should mention CLS=0.45, got: $missing", missing.any { it.contains("CLS=0.45") })

        // ok=false with CLS=0.45 as sole failure must also preserve CLS detail.
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("browserRan", true)
                    .put("clsScore", 0.45),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertEquals(listOf("CLS=0.45"), tracker.lastE2eDomIssuesInRun)

        // Exact boundary 0.25 must NOT trigger a CLS issue.
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("clsScore", 0.25),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.browserQaPassedInRun)
        assertTrue(tracker.lastE2eDomIssuesInRun.isEmpty())

        // NaN must NOT trigger a CLS issue.
        tracker.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("browserRan", true)
                    .put("clsScore", "not-a-number"),
            ),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(tracker.browserQaPassedInRun)
        assertTrue(tracker.lastE2eDomIssuesInRun.isEmpty())
    }

    @Test
    fun a4_transientSubcheckFailureRestoresBuildVerifiedOnlyWhenAllSubchecksClearWithoutMutation() {
        val ws = baseWorkspace()

        // Pure helper contract remains unchanged: E2E alone never sets false -> true.
        assertFalse(updateVerifiedStateAfterTool(false, "sandbox_e2e_verify", JSONObject(), ok = true))

        // Sequence 1: build pass -> e2e fail -> e2e pass (no mutation) restores staticOrBuildVerified = true.
        val t1 = BehavioralVerificationTracker()
        t1.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/logic.ts").put("content", "export const x = 1;"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(t1.staticOrBuildVerified)
        t1.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false).put("browserRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t1.staticOrBuildVerified)

        // Journal round-trip mid-failure preserves restoration ability.
        val snap = t1.buildJournalSnapshot(1, 0, null, AgentWorkingScratchpad())
        val t1Resumed = BehavioralVerificationTracker().apply { hydrateFromJournal(snap) }
        t1Resumed.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true).put("browserRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue("Build verified should restore after transient E2E failure passes", t1Resumed.staticOrBuildVerified)
        assertTrue(t1Resumed.missingGateRequirements(daytonaActive = true, workspace = ws).isEmpty())

        // Sequence 2: build pass -> test fail -> e2e fail -> e2e pass stays false until test pass!
        val t2 = BehavioralVerificationTracker()
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Must stay false while test subcheck is still failing", t2.staticOrBuildVerified)
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue("Must restore once all failed subchecks pass", t2.staticOrBuildVerified)

        // Sequence 3: build pass -> e2e fail -> file mutated -> e2e pass stays false!
        val t3 = BehavioralVerificationTracker()
        t3.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t3.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t3.recordToolOutcome(
            "workspace_patch_file",
            JSONObject().put("path", "src/logic.ts").put("search", "1").put("replace", "2"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t3.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("Mutation after build must prevent E2E pass from restoring build verified", t3.staticOrBuildVerified)

        // Sequence 4: build never ran -> e2e fail -> e2e pass stays false!
        val t4 = BehavioralVerificationTracker()
        t4.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t4.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t4.staticOrBuildVerified)

        // Sequence 5: build pass -> e2e fail -> build fail -> e2e pass stays false!
        val t5 = BehavioralVerificationTracker()
        t5.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "build"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t5.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t5.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t5.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t5.staticOrBuildVerified)

        // Legacy persisted JSON without newly added fields deserializes cleanly.
        val legacyJson = """{"lastCompletedRound":2,"wroteFilesInRun":true,"staticOrBuildVerified":false}"""
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<PersistedAgentRunJournal>(legacyJson)
        assertFalse(legacy.needsSelfReviewReverifyInRun)
        assertFalse(legacy.buildVerifiedBeforeSubcheckFailure)
        assertTrue(legacy.failedSubchecksInRun.isEmpty())
        val encoded = json.encodeToString(snap)
        val roundTripped = json.decodeFromString<PersistedAgentRunJournal>(encoded)
        assertEquals(snap.buildVerifiedBeforeSubcheckFailure, roundTripped.buildVerifiedBeforeSubcheckFailure)
        assertEquals(snap.failedSubchecksInRun, roundTripped.failedSubchecksInRun)
    }

    @Test
    fun a5_sandboxSyncVmPullWithZeroPulledCountDoesNotInvalidateVerification() {
        val noOpPullArgs = JSONObject().put("direction", "pull")
        val noOpPullRes = AgentToolResult(true, JSONObject().put("ok", true).put("pulledCount", 0))
        val realPullRes = AgentToolResult(true, JSONObject().put("ok", true).put("pulledCount", 2))

        assertFalse(isEffectiveMutatingToolOutcome("sandbox_sync_vm", noOpPullArgs, noOpPullRes))
        assertTrue(isEffectiveMutatingToolOutcome("sandbox_sync_vm", noOpPullArgs, realPullRes))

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
        assertTrue(tracker.vmBuildPassedInRun)
        assertTrue(tracker.e2ePassedInRun)

        // Zero-file pull must preserve all green flags and must not set wroteFilesInRun.
        tracker.recordToolOutcome("sandbox_sync_vm", noOpPullArgs, noOpPullRes, DEFAULT_MUTATING_TOOLS)
        assertFalse(tracker.wroteFilesInRun)
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.vmBuildPassedInRun)
        assertTrue(tracker.e2ePassedInRun)

        // Real pull (pulledCount > 0) must set wroteFilesInRun and reset verification flags.
        tracker.recordToolOutcome("sandbox_sync_vm", noOpPullArgs, realPullRes, DEFAULT_MUTATING_TOOLS)
        assertTrue(tracker.wroteFilesInRun)
        assertFalse(tracker.staticOrBuildVerified)
        assertFalse(tracker.vmBuildPassedInRun)
        assertFalse(tracker.e2ePassedInRun)
    }

    @Test
    fun a6_gatePromptPrefersFreshLastVerifyFailureHintOverStaleLastBuildError() = runBlocking {
        val capturedBodies = mutableListOf<String>()
        var geminiCall = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-hint"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-hint","state":"started"}"""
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
                geminiCall += 1
                val sse = when (geminiCall) {
                    1 -> """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"workspace_write_file","args":{"path":"src/logic.ts","content":"export const v = 2;"}}},{"functionCall":{"name":"sandbox_e2e_verify","args":{"route":"/","apiChecks":[{"method":"GET","path":"/api/health","expectedStatus":200}]}}}]},"finishReason":"STOP"}]}""" + "\n\n"
                    else -> """data: {"candidates":[{"content":{"parts":[{"text":"Selesai."}]},"finishReason":"STOP"}]}""" + "\n\n"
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

        val wsWithStaleBuildError = baseWorkspace().copy(
            daytonaSandboxId = "sb-hint",
            lastBuildError = "TS2322: stale old build error",
        )
        val emitted = mutableListOf<PersistedAgentRunJournal>()
        makeEngine(mockHttp).runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Perbaiki bug")),
            settings = AppSettings(apiKey = "AIzaHintTest123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = wsWithStaleBuildError,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(onRunJournal = { emitted.add(it) }),
        )

        val e2eHint = emitted.lastOrNull()?.lastVerifyFailureHint
        assertTrue(
            "Expected sequential run journal to contain fresh E2E hint, got: $e2eHint",
            !e2eHint.isNullOrBlank() && !e2eHint.contains("TS2322"),
        )
        val gateBody = capturedBodies.firstOrNull { it.contains("[HARNESS VERIFICATION GATE") }
        assertTrue("Expected verification gate prompt to be sent", gateBody != null)
        assertTrue(
            "Gate prompt should prefer fresh verify hint over stale lastBuildError: $gateBody",
            gateBody!!.contains("Kegagalan verifikasi terakhir:") && !gateBody.contains("TS2322: stale old build error"),
        )
    }

    @Test
    fun a7_workspacePatchFileWithPatchesArrayTriggersInteractiveE2eGate() {
        val ws = baseWorkspace()
        val tracker = BehavioralVerificationTracker()

        tracker.recordToolOutcome(
            "workspace_patch_file",
            JSONObject()
                .put("path", "src/App.tsx")
                .put(
                    "patches",
                    JSONArray().put(
                        JSONObject()
                            .put("search", "const label = 'Save';")
                            .put("replace", "await fetch('/api/orders', { method: 'POST' });"),
                    ),
                ),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )

        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.wroteUiFilesInRun)
        assertTrue(tracker.wroteInteractiveCodeInRun)
        assertFalse(tracker.minorNonLayoutUiOnlyInRun)

        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )

        val missing = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Interactive code added via workspace_patch_file(patches[]) must require sandbox_e2e_verify, got: $missing",
            missing.any { it.contains("sandbox_e2e_verify") },
        )
    }

    @Test
    fun a8_lineRangePatchWithoutSearchIsNotTreatedAsMinorUiPatch() {
        val ws = baseWorkspace()

        // 1) workspace_patch_file with startLine/endLine and no search must require browser QA.
        val t1 = BehavioralVerificationTracker()
        t1.recordToolOutcome(
            "workspace_patch_file",
            JSONObject()
                .put("path", "src/App.tsx")
                .put("startLine", 10)
                .put("endLine", 45)
                .put("replace", ""),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t1.minorNonLayoutUiOnlyInRun)
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        val missing1 = t1.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Line-range patch without search must require browser QA, got: $missing1",
            missing1.any { it.contains("real-browser", ignoreCase = true) || it.contains("sandbox_capture_screenshot") },
        )

        // 2) workspace_patch_files with nested patches[] lacking search must also NOT count as minor.
        val t2 = BehavioralVerificationTracker()
        t2.recordToolOutcome(
            "workspace_patch_files",
            JSONObject().put(
                "files",
                JSONArray().put(
                    JSONObject()
                        .put("path", "src/App.tsx")
                        .put(
                            "patches",
                            JSONArray().put(
                                JSONObject()
                                    .put("startLine", 5)
                                    .put("endLine", 20)
                                    .put("replace", "Done"),
                            ),
                        ),
                ),
            ),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t2.minorNonLayoutUiOnlyInRun)

        // 3) Bounded line-range patch WITH explicit non-layout search remains minor copy patch.
        val t3 = BehavioralVerificationTracker()
        t3.recordToolOutcome(
            "workspace_patch_file",
            JSONObject()
                .put("path", "src/App.tsx")
                .put("startLine", 10)
                .put("endLine", 12)
                .put("search", "const CTA = 'Start';")
                .put("replace", "const CTA = 'Mulai';"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(t3.minorNonLayoutUiOnlyInRun)
    }

    @Test
    fun a9_fullAllVerifyClearsPriorTypecheckAndLintFailuresWithoutClearingTest() {
        val t1 = BehavioralVerificationTracker()
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "typecheck"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "lint"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        // Full all-check clears typecheck and lint subcheck failures.
        t1.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(t1.staticOrBuildVerified)
        // Transient E2E failure then pass must cleanly restore staticOrBuildVerified.
        t1.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse(t1.staticOrBuildVerified)
        t1.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertTrue(t1.staticOrBuildVerified)

        // Subdir-scoped checkType="all" must NOT clear global typecheck failure; and full "all" must NOT clear "test" failure.
        val t2 = BehavioralVerificationTracker()
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "typecheck"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all").put("subdir", "frontend"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(false, JSONObject().put("ok", false)),
            DEFAULT_MUTATING_TOOLS,
        )
        t2.recordToolOutcome(
            "sandbox_e2e_verify",
            JSONObject().put("route", "/"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            DEFAULT_MUTATING_TOOLS,
        )
        assertFalse("test failure must still prevent restoration until test passes", t2.staticOrBuildVerified)
    }

    @Test
    fun a10_noOpRollbackPreservesVerificationAndDoesNotMarkWroteFiles() {
        val noOpRbRes = AgentToolResult(true, JSONObject().put("ok", true).put("changed", false))
        val realRbRes = AgentToolResult(true, JSONObject().put("ok", true).put("changed", true))
        val snapRbArgs = JSONObject().put("action", "rollback").put("checkpointId", "cp-1")

        assertFalse(isEffectiveMutatingToolOutcome("workspace_rollback", JSONObject(), noOpRbRes))
        assertTrue(isEffectiveMutatingToolOutcome("workspace_rollback", JSONObject(), realRbRes))
        assertFalse(isEffectiveMutatingToolOutcome("workspace_snapshot", snapRbArgs, noOpRbRes))
        assertTrue(isEffectiveMutatingToolOutcome("workspace_snapshot", snapRbArgs, realRbRes))
        // Legacy/synthetic call without 'changed' key stays mutating.
        assertTrue(isEffectiveMutatingToolOutcome("workspace_rollback", JSONObject(), AgentToolResult(true, JSONObject().put("ok", true))))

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
        assertTrue(tracker.vmBuildPassedInRun)
        assertTrue(tracker.e2ePassedInRun)

        // No-op rollback must keep all green flags and leave wroteFilesInRun false.
        tracker.recordToolOutcome("workspace_rollback", JSONObject(), noOpRbRes, DEFAULT_MUTATING_TOOLS)
        tracker.recordToolOutcome("workspace_snapshot", snapRbArgs, noOpRbRes, DEFAULT_MUTATING_TOOLS)
        assertFalse(tracker.wroteFilesInRun)
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.vmBuildPassedInRun)
        assertTrue(tracker.e2ePassedInRun)

        // Real rollback (changed=true) must mark wroteFilesInRun and reset verification flags.
        tracker.recordToolOutcome("workspace_snapshot", snapRbArgs, realRbRes, DEFAULT_MUTATING_TOOLS)
        assertTrue(tracker.wroteFilesInRun)
        assertFalse(tracker.staticOrBuildVerified)
        assertFalse(tracker.vmBuildPassedInRun)
        assertFalse(tracker.e2ePassedInRun)
    }

    @Test
    fun a11_expandedScreenshotCapturesCatchSingleViewportVisualRegression() {
        fun cap(vp: String, mode: String = "viewport", wcag: Int = 0) = JSONObject()
            .put("viewport", vp)
            .put("captureMode", mode)
            .put("horizontalOverflowPx", 0)
            .put("rootTextLength", 300)
            .put("brokenImageCount", 0)
            .put("wcagContrastIssueCount", wcag)
            .put("hasCustomScrollbar", true)

        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "before").put(
                    "captures",
                    JSONArray()
                        .put(cap("desktop", wcag = 1))
                        .put(cap("mobile", wcag = 0)),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )

        // Expanded to 4 captures where desktop worsened 1 -> 2 and 2 clean variants keep average at 2/4 == 1/2.
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(
                true,
                JSONObject().put("ok", true).put("phase", "after").put(
                    "captures",
                    JSONArray()
                        .put(cap("desktop", wcag = 2))
                        .put(cap("mobile", wcag = 0))
                        .put(cap("desktop_alt_theme", mode = "theme_variant", wcag = 0))
                        .put(cap("desktop_lower", mode = "scrolled_viewport", wcag = 0)),
                ),
            ),
            DEFAULT_MUTATING_TOOLS,
        )

        assertTrue("Single-viewport regression (wcag 1->2) must NOT be masked by extra clean captures", tracker.hasCriticalVisualBlockerInRun)
        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)
    }
}
