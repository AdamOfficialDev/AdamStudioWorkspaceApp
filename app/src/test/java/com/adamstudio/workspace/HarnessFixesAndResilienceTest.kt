package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DoomLoopAction
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.adamTsIntelJs
import com.adamstudio.workspace.data.remote.outlineFileUnified
import com.adamstudio.workspace.data.remote.streamSingleRound
import com.adamstudio.workspace.data.remote.traceFeatureUnified
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    @Test
    fun runJournal_roundTripAndEngineResume_preservesVerificationStateAndScratchpad() = runBlocking {
        val scratchpad = AgentWorkingScratchpad()
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file")

        scratchpad.recordToolOutcome(
            "workspace_read_file",
            JSONObject().put("path", "src/Server.ts"),
            AgentToolResult(true, JSONObject().put("path", "src/Server.ts").put("startLine", 1).put("endLine", 80).put("totalLines", 80)),
            null,
        )
        val ws = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"api"}""", "json"),
                "src/Server.ts" to WorkspaceFile("src/Server.ts", "export const ok = true;\n", "ts"),
            ),
        )
        scratchpad.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/Server.ts"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            ws,
        )
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/Server.ts").put("content", "export const ok = true;"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            mutating,
        )

        val exported = tracker.buildJournalSnapshot(
            lastCompletedRound = 3,
            verifyGateRetries = 1,
            lastVerifyFailureHint = null,
            scratchpad = scratchpad,
        )
        val msg = ChatMessage(
            id = "msg-1",
            role = "assistant",
            content = "Partial output",
            stopped = true,
            runJournal = exported,
        )
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
        val decodedMsg = codec.decodeFromString<ChatMessage>(codec.encodeToString(msg))
        val restoredJournal = decodedMsg.runJournal!!
        assertTrue(restoredJournal.wroteFilesInRun)
        assertTrue(restoredJournal.staticOrBuildVerified)
        assertTrue(restoredJournal.vmBuildPassedInRun)
        assertEquals("written (2L)", restoredJournal.touchedFiles["src/Server.ts"])

        // Resume run via GeminiEngine with initialRunJournal: request body must receive hydrated scratchpad facts
        // and final text turn must NOT re-trigger verify gate since staticOrBuildVerified + vmBuildPassedInRun survived!
        var capturedRequestBody = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedRequestBody = buf.readUtf8()
                val sse = """data: {"candidates":[{"content":{"parts":[{"text":"Resumed and verified cleanly."}]},"finishReason":"STOP"}]}""" + "\n\n"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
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
        val emittedJournals = mutableListOf<PersistedAgentRunJournal>()
        var incompleteMsg: String? = null
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Lanjutkan backend API")),
            settings = AppSettings(apiKey = "AIzaResumeTestKey123", daytonaApiKey = "dt-key"),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = "[RESUMED RUN JOURNAL]",
            initialRunJournal = restoredJournal,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteMsg = reason }
                override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) { emittedJournals.add(journal) }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) { incompleteMsg = message }
            },
        )
        assertTrue("Resumed request must inject restored scratchpad touched file", capturedRequestBody.contains("src/Server.ts"))
        assertEquals("Already-verified resumed run must complete cleanly without failing verification gate", null, incompleteMsg)
        assertTrue(emittedJournals.isNotEmpty())
        assertTrue(emittedJournals.last().staticOrBuildVerified)
    }

    @Test
    fun workspaceToolHelpers_extractSymbolSpans_ignoresBlockCommentsAndMultilineBacktickBraces() {
        val tsCode = """
            /*
             * Old legacy code commented out:
             * export function FakeCommentedFunction() {
             *   return 42;
             * }
             */
            export function buildPrompt(name: string): string {
              const tpl = `
                Header { unbalancedBrace: }
                ${'$'}{name}
              `;
              /* inline block { with } braces */
              return tpl;
            }

            export function helperAfter(): number {
              return 1;
            }
        """.trimIndent()

        val spans = WorkspaceToolHelpers.extractSymbolSpans("src/prompt.ts", tsCode)
        val names = spans.map { it.name }
        assertFalse("Must skip symbol inside /* ... */ block comment", "FakeCommentedFunction" in names)
        assertTrue(names.containsAll(listOf("buildPrompt", "helperAfter")))

        val bp = spans.first { it.name == "buildPrompt" }
        val ha = spans.first { it.name == "helperAfter" }
        assertTrue("buildPrompt endLine (${bp.endLine}) must cover full function before helperAfter (${ha.startLine})", bp.endLine < ha.startLine && bp.endLine >= 14)
    }

    @Test
    fun workspaceToolHelpers_traceFeatureGraph_ignoresCommentedImportsAndEndpoints() {
        val files = mapOf(
            "src/Real.ts" to """
                // import { dead } from "./CommentedDep";
                /* import { ghost } from "./CommentedDep";
                   fetch("/api/commented-route");
                */
                import { helper } from "./Helper";
                export function loadReal() {
                  return fetch("/api/real-orders");
                }
            """.trimIndent(),
            "src/Helper.ts" to "export const helper = 1;\n",
            "src/CommentedDep.ts" to "export const dead = 0;\n",
        )

        val trace = WorkspaceToolHelpers.traceFeatureGraph(
            query = "real-orders",
            files = files,
            entryPath = "src/Real.ts",
            depth = 2,
            includeCode = false,
        )
        val realNode = trace.nodes.first { it.path == "src/Real.ts" }
        assertTrue(realNode.imports.contains("src/Helper.ts"))
        assertFalse("Must ignore commented-out import", realNode.imports.contains("src/CommentedDep.ts"))
        assertTrue(realNode.apiEndpoints.contains("/api/real-orders"))
        assertFalse("Must ignore commented-out API endpoint", realNode.apiEndpoints.contains("/api/commented-route"))
        assertTrue(trace.apiLinks.any { it.contains("/api/real-orders") })
        assertFalse("Must ignore commented-out API endpoint", trace.apiLinks.any { it.contains("/api/commented-route") })
    }

    @Test
    fun selfReview_ignoresCommentedOutImportsAndRawSelect() {
        val ws = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"^18.3.0"}}""", "json"),
                "requirements.txt" to WorkspaceFile("requirements.txt", "fastapi\n", "text"),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                        import React from "react";
                        // import FakePkg from "nonexistent-npm-pkg";
                        /* <select><option>Legacy</option></select> */
                        export default function App() {
                          return <div>Clean UI</div>;
                        }
                    """.trimIndent(),
                    "tsx",
                ),
                "server/main.py" to WorkspaceFile(
                    "server/main.py",
                    """
                        # import nonexistent_py_pkg
                        from fastapi import FastAPI
                        app = FastAPI()
                    """.trimIndent(),
                    "py",
                ),
            ),
        )
        val report = WorkspaceSelfReviewEngine.analyze(ws)
        assertTrue("Commented imports must not be flagged as missing: ${report.missingPackageDeps}", report.missingPackageDeps.isEmpty())
        assertTrue("Must have no blockers: ${report.blockers}", report.blockers.isEmpty())
        assertFalse(
            "Commented <select> must not trigger raw select warning",
            report.suggestions.any { it.contains("<select>") },
        )
    }

    @Test
    fun daytonaCodeIntel_tsAstExtractsApiRoutesFromAstStringNodesOnly() {
        assertTrue(
            "adamTsIntelJs must inspect AST string/template literal nodes",
            adamTsIntelJs.contains("ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)") &&
                adamTsIntelJs.contains("ts.isTemplateExpression(node)"),
        )
        assertFalse(
            "adamTsIntelJs must no longer run API_ROUTE_RX.exec(text) over raw uncommented source",
            adamTsIntelJs.contains("API_ROUTE_RX.exec(text)"),
        )
    }

    @Test
    fun codeIntelUnified_prefersVmTypeScriptAstWhenVmBackedEvenWithLocalCopy() = runBlocking {
        val localApp = "export function LocalOnlyRegexCopy() {\n  return 1;\n}"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = okio.Buffer().apply { req.body?.writeTo(this) }.readUtf8()
                val jsonOut = when {
                    url.contains("/execute") && body.contains("outline") -> JSONObject()
                        .put("exitCode", 0)
                        .put(
                            "result",
                            JSONObject()
                                .put("ok", true)
                                .put("engine", "typescript-ast")
                                .put("path", "src/App.tsx")
                                .put("totalLines", 3)
                                .put("symbols", JSONArray().put("L1-L3: [function:export] export function AstVerifiedSymbol()"))
                                .toString(),
                        )
                        .toString()
                    url.contains("/execute") && body.contains("trace") -> JSONObject()
                        .put("exitCode", 0)
                        .put(
                            "result",
                            JSONObject()
                                .put("ok", true)
                                .put("engine", "typescript-ast")
                                .put("entryFiles", JSONArray().put("src/App.tsx"))
                                .put("apiLinks", JSONArray().put("/api/ast-endpoint"))
                                .put(
                                    "nodes",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("path", "src/App.tsx")
                                            .put("role", "primary")
                                            .put("hop", 0)
                                            .put("totalLines", 3)
                                            .put("symbols", JSONArray().put(JSONObject().put("name", "AstVerifiedSymbol").put("kind", "function").put("startLine", 1).put("endLine", 3)))
                                            .put("imports", JSONArray())
                                            .put("importedBy", JSONArray())
                                            .put("apiEndpoints", JSONArray().put("/api/ast-endpoint")),
                                    ),
                                )
                                .toString(),
                        )
                        .toString()
                    url.contains("/execute") -> """{"exitCode":0,"result":"READY"}"""
                    url.contains("/sandbox/") -> """{"id":"sb-ast","state":"started","toolboxProxyUrl":"https://tb.mock.local"}"""
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonOut.toResponseBody("application/json".toMediaType()))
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
        val ws = VirtualWorkspace(
            daytonaSandboxId = "sb-ast",
            vmBacked = true,
            vmFileTree = listOf("src/App.tsx"),
            files = mapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", localApp, "tsx")),
        )
        val settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api")

        val (outOk, outJson) = engine.outlineFileUnified("src/App.tsx", "", ws, emptyMap(), null, settings)
        assertTrue(outOk)
        assertEquals("typescript-ast", outJson.optString("engine"))
        assertTrue(outJson.optJSONArray("symbols")?.toString()?.contains("AstVerifiedSymbol") == true)

        val (trOk, trJson) = engine.traceFeatureUnified("LocalOnlyRegexCopy", "src/App.tsx", 2, false, ws, emptyMap(), null, settings)
        assertTrue(trOk)
        assertEquals("typescript-ast", trJson.optString("engine"))
        assertTrue(trJson.optJSONArray("apiLinks")?.toString()?.contains("/api/ast-endpoint") == true)
        assertTrue(trJson.optJSONArray("nodes")?.optJSONObject(0)?.optBoolean("astBacked") == true)
    }
}
