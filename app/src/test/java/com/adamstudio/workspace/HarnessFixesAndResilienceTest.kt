package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DoomLoopAction
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.streamSingleRound
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import org.junit.Test

class HarnessFixesAndResilienceTest {

    @Test
    fun doomLoopTracker_allowsPaginatedChunkReadsOfLargeFile_butFlagsIdenticalRangeRepeats() {
        val tracker = AgentDoomLoopTracker()

        // Sequential chunked reads via workspace_read_files of a large file must never trigger anti-read-loop pivot/abort
        for (chunk in 0 until 10) {
            val start = chunk * 500 + 1
            val end = (chunk + 1) * 500
            val args = JSONObject().put(
                "files",
                JSONArray().put(
                    JSONObject()
                        .put("path", "src/LargeModule.tsx")
                        .put("startLine", start)
                        .put("endLine", end),
                ),
            )
            val pre = tracker.checkBeforeExecution("workspace_read_files", args)
            assertEquals("Chunk $start-$end must be ALLOWED", DoomLoopAction.ALLOW, pre.action)
            val post = tracker.recordAfterExecution("workspace_read_files", args, ok = true)
            assertEquals(DoomLoopAction.ALLOW, post.action)
        }

        // Repeating the exact same tool+args 3 times consecutively triggers FORCE_PIVOT
        val sameRangeArgs = JSONObject()
            .put("path", "src/Repeat.tsx")
            .put("startLine", 1)
            .put("endLine", 120)
        for (i in 1..2) {
            assertEquals(DoomLoopAction.ALLOW, tracker.checkBeforeExecution("code_read_lines", sameRangeArgs).action)
            tracker.recordAfterExecution("code_read_lines", sameRangeArgs, ok = true)
        }
        assertEquals(
            DoomLoopAction.FORCE_PIVOT,
            tracker.checkBeforeExecution("code_read_lines", sameRangeArgs).action,
        )
    }

    @Test
    fun verificationTracker_demotesSoftPolishWhenAllowed_butAlwaysBlocksCriticalVisualErrors() {
        val mutating = setOf("workspace_write_file")
        val tracker = BehavioralVerificationTracker()

        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx").put("content", "export default function App(){return <div/>}"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            mutating,
        )

        // Screenshot has ONLY soft polish items (raw <select> and default OS scrollbar), zero critical blockers
        val softPolishOnlyPayload = JSONObject()
            .put("ok", true)
            .put("phase", "after")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 300)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.0)
                        .put("wcagContrastIssueCount", 0)
                        .put("rawHtmlControlCount", 1)
                        .put("hasCustomScrollbar", false),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, softPolishOnlyPayload),
            mutating,
        )

        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.hasCriticalVisualBlockerInRun)
        assertEquals(2, tracker.softVisualPolishNotesInRun.size)
        // During retry loop (allowSoftPolishSkip = false), gate still nudges the agent to polish
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = null, allowSoftPolishSkip = false).isNotEmpty())
        // At post-retry exhaustion (allowSoftPolishSkip = true), soft polish alone does not fail the run
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = null, allowSoftPolishSkip = true).isEmpty())

        // Now simulate a REAL critical visual error (broken image + WCAG contrast)
        val criticalPayload = JSONObject()
            .put("ok", true)
            .put("phase", "after")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 300)
                        .put("brokenImageCount", 1)
                        .put("clsScore", 0.0)
                        .put("wcagContrastIssueCount", 2)
                        .put("rawHtmlControlCount", 0)
                        .put("hasCustomScrollbar", true),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, criticalPayload),
            mutating,
        )
        assertTrue(tracker.hasCriticalVisualBlockerInRun)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = null, allowSoftPolishSkip = true).isNotEmpty())
    }

    @Test
    fun keyPoolCooldownManager_isThreadSafeUnderConcurrentRoundRobinCalls() = runBlocking {
        val manager = KeyPoolCooldownManager({ null }, {})
        val keys = listOf("AIzaKeyOne11111", "AIzaKeyTwo22222", "AIzaKeyThree333", "AIzaKeyFour4444")

        val results = (1..24).map {
            async {
                manager.buildOrderedCandidates(keys, targetModel = "gemini-2.5-flash")
            }
        }.awaitAll()

        results.forEach { list ->
            assertEquals(keys.size, list.size)
            assertEquals(keys.toSet(), list.map { it.key }.toSet())
        }
    }

    @Test
    fun streamSingleRound_honorsAutoFallbackOnlyWhenExplicitlyEnabled() = runBlocking {
        val hitPaths = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                hitPaths.add(path)
                if (path.contains("primary-model")) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"Quota exceeded"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    val sse = """data: {"candidates":[{"content":{"parts":[{"text":"OK fallback"}]},"finishReason":"STOP"}]}""" + "\n\n"
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val noOpCallbacks = object : GeminiStreamCallbacks {
            override fun onDelta(text: String) {}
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
        }

        val res = engine.streamSingleRound(
            targetModel = "primary-model",
            apiKeys = listOf("AIzaFallbackTestKey123"),
            contents = JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Hi"))),
            ),
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = true,
            fallbackModel = "backup-model",
            callbacks = noOpCallbacks,
        )
        assertTrue(res.ok)
        assertEquals("backup-model", res.usedModel)
        assertTrue(hitPaths.any { it.contains("primary-model") })
        assertTrue(hitPaths.any { it.contains("backup-model") })
    }

    @Test
    fun selfReview_doesNotAllowCommentOnlyApiRoutesToSatisfyApiContract() {
        val commentOnlyWs = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"api","dependencies":{"express":"^4.19.0"}}""", "json"),
                "server/index.ts" to WorkspaceFile(
                    "server/index.ts",
                    """
                        import express from "express";
                        const app = express();
                        // TODO: POST /api/orders
                        /* GET /api/invoices */
                        app.get("/api/health", (_req, res) => res.json({ ok: true }));
                    """.trimIndent(),
                    "ts",
                ),
            ),
            plan = EmergentPlan(
                title = "API",
                summary = "API test",
                apiContract = "POST /api/orders, GET /api/invoices, GET /api/health",
            ),
        )

        val report1 = WorkspaceSelfReviewEngine.analyze(commentOnlyWs)
        assertTrue(report1.missingApiRoutes.contains("/api/orders"))
        assertTrue(report1.missingApiRoutes.contains("/api/invoices"))
        assertFalse(report1.missingApiRoutes.contains("/api/health"))

        val implementedWs = commentOnlyWs.copy(
            files = commentOnlyWs.files + (
                "server/index.ts" to WorkspaceFile(
                    "server/index.ts",
                    """
                        import express from "express";
                        const app = express();
                        app.get("/api/health", (_req, res) => res.json({ ok: true }));
                        app.post("/api/orders", (_req, res) => res.json({ id: 1 }));
                        app.get("/api/invoices", (_req, res) => res.json([]));
                    """.trimIndent(),
                    "ts",
                )
            ),
        )
        val report2 = WorkspaceSelfReviewEngine.analyze(implementedWs)
        assertTrue("All real routes should pass: ${report2.missingApiRoutes}", report2.missingApiRoutes.isEmpty())
    }

    @Test
    fun skillRouter_skipsUiEssayOnFocusedBackendTaskEvenWhenFrontendFilesExist() {
        val fullstackWs = VirtualWorkspace(
            files = mapOf(
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <div/>}", "tsx"),
                "server/index.ts" to WorkspaceFile("server/index.ts", "export const ok = true;", "ts"),
            ),
        )
        val route = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Tambahkan endpoint REST API POST /api/orders dengan validasi JWT dan migration SQLite",
            workspace = fullstackWs,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in route.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in route.activeDomains)
        assertFalse(AgentSkillDomain.FRONTEND_MODULAR in route.activeDomains)
    }
}
