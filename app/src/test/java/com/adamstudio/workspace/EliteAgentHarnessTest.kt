package com.adamstudio.workspace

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
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.GranularReadCacheHelper
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.runBlocking
import java.util.Base64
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class EliteAgentHarnessTest {

    private fun sseMultiToolTurn(calls: List<Pair<String, JSONObject>>): String {
        val parts = JSONArray()
        calls.forEach { (name, args) ->
            parts.put(
                JSONObject().put(
                    "functionCall",
                    JSONObject().put("name", name).put("args", args),
                ),
            )
        }
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", parts))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseToolTurn(name: String, args: JSONObject): String =
        sseMultiToolTurn(listOf(name to args))

    private fun sseTextTurn(text: String): String {
        return "data: " + JSONObject()
            .put(
                "usageMetadata",
                JSONObject()
                    .put("promptTokenCount", 100)
                    .put("candidatesTokenCount", 30)
                    .put("totalTokenCount", 130),
            )
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject()
                        .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))
                        .put("finishReason", "STOP"),
                ),
            ).toString() + "\n\n"
    }

    @Test
    fun checkpointPersistence_hydratesAcrossTurnsAndResolvesLastVerifiedGreen() {
        val storeTurn1 = WorkspaceCheckpointStore()
        val wsGreen = VirtualWorkspace(
            projectId = "persist-1",
            files = linkedMapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export const v = 'green';", "tsx")),
            activePath = "src/App.tsx",
            entryPath = "src/App.tsx",
        )
        storeTurn1.ensureBaseline(wsGreen)
        storeTurn1.saveCheckpoint("verified-green", wsGreen, autoCreated = true)
        for (i in 1..6) {
            storeTurn1.saveCheckpoint(
                label = "step-$i",
                ws = wsGreen.copy(
                    files = linkedMapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export const v = 'step-$i';", "tsx")),
                ),
                autoCreated = true,
            )
        }
        val persisted = storeTurn1.toPersistedList()
        assertTrue(persisted.size <= 5)
        assertTrue(
            "latest verified-green must always be preserved in persisted list",
            persisted.any { it.label == WorkspaceCheckpointStore.VERIFIED_GREEN_LABEL },
        )

        // Hydrate into a brand new turn store and roll back from broken state using last_verified_green
        val storeTurn2 = WorkspaceCheckpointStore().apply {
            hydrateFrom(persisted)
        }
        assertTrue(storeTurn2.hasVerifiedGreenCheckpoint())
        val brokenWs = wsGreen.copy(
            files = linkedMapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export const v = 'broken';", "tsx")),
            persistedCheckpoints = persisted,
        )
        val rb = storeTurn2.rollbackTo("last_verified_green", brokenWs)
        assertTrue(rb.ok)
        assertTrue(rb.changed)
        assertEquals("export const v = 'green';", rb.restoredWorkspace.files["src/App.tsx"]?.content)
    }

    @Test
    fun surgicalPatch_supportsUniqueWhitespaceFallbackNumberedHintsAndInlineSanity() = runBlocking {
        val sampleFile = listOf(
            "import React from 'react';",
            "export function Card(title: string) {",
            "    return <div className='p-4'>{title}</div>;",
            "}",
        ).joinToString("\n")

        // 1. Unique whitespace-collapsed match works even if indentation differs
        val patched = WorkspaceToolHelpers.applyPatch(
            original = sampleFile,
            startLine = null,
            endLine = null,
            search = "return   <div className='p-4'>{title}</div>;",
            replace = "return <section className='p-6'>{title}</section>;",
        )
        assertTrue(patched.isSuccess)
        assertTrue(patched.getOrThrow().contains("<section className='p-6'>"))

        // 2. Ambiguous whitespace-collapsed match is rejected safely
        val dupFile = "  const   a = 1;\n\tconst a  = 1;\n"
        val ambiguous = WorkspaceToolHelpers.applyPatch(
            original = dupFile,
            startLine = null,
            endLine = null,
            search = "const a = 1;",
            replace = "const a = 2;",
        )
        assertTrue(ambiguous.isFailure)

        // 3. Numbered failure hint suggests closest real lines via applyPatch error message
        val failRes = WorkspaceToolHelpers.applyPatch(
            original = sampleFile,
            startLine = null,
            endLine = null,
            search = "return <div className='p-99'>{missing}</div>;",
            replace = "x",
        )
        assertTrue(failRes.isFailure)
        val hint = failRes.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected numbered line hint in: $hint", hint.contains(" 3|"))
        assertTrue(hint.contains("Card") || hint.contains("div"))

        // 4. Inline syntax sanity catches invalid JSON, TODO, unbalanced braces, and clean code
        val badJson = WorkspaceToolHelpers.checkSingleFileInlineSanity("package.json", "{ \"name\": ")
        assertFalse(badJson.isEmpty())
        assertTrue(badJson.any { it.contains("JSON", ignoreCase = true) })

        val badTodo = WorkspaceToolHelpers.checkSingleFileInlineSanity("src/App.tsx", "export function A() {\n  if (true) {\n  // TODO: fix\n")
        assertTrue(badTodo.any { it.contains("TODO") })
        assertTrue(badTodo.any { it.contains("kurung kurawal", ignoreCase = true) })

        val cleanCode = WorkspaceToolHelpers.checkSingleFileInlineSanity("src/App.tsx", "export function A() {\n  return 1;\n}\n")
        assertTrue(cleanCode.isEmpty())

        // 5. executeAgentTool attaches syntaxCheckOk & inlineWarnings without blocking write
        val engine = GeminiEngine(
            KeyPoolCooldownManager({ null }, {}, OkHttpClient()),
            GitHubClient(OkHttpClient()),
            DaytonaClient(OkHttpClient()),
        )
        var ws = VirtualWorkspace(projectId = "sanity")
        val writeRes = engine.executeAgentTool(
            name = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/Broken.json")
                .put("content", "{ bad json"),
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(),
            latestUserPrompt = "test",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(writeRes.ok)
        assertFalse(writeRes.json.optBoolean("syntaxCheckOk", true))
        assertTrue((writeRes.json.optJSONArray("inlineWarnings")?.length() ?: 0) > 0)
    }

    @Test
    fun granularReadCache_invalidatesOnlyMutatedPathsAndGlobalReadTools() {
        val cache = HashMap<String, JSONObject>()
        val keyReadA = """code_read_lines::{"path":"src/A.tsx","startLine":1,"endLine":20}"""
        val keyReadB = """code_read_lines::{"path":"src/B.tsx","startLine":1,"endLine":20}"""
        val keyGithub = """github_read_file::{"path":"README.md"}"""
        val keySearch = """workspace_search::{"pattern":"foo"}"""
        val keyReview = """workspace_self_review::{}"""

        cache[keyReadA] = JSONObject().put("ok", true)
        cache[keyReadB] = JSONObject().put("ok", true)
        cache[keyGithub] = JSONObject().put("ok", true)
        cache[keySearch] = JSONObject().put("ok", true)
        cache[keyReview] = JSONObject().put("ok", true)

        val mutated = GranularReadCacheHelper.extractMutatedPaths(
            toolName = "workspace_patch_file",
            args = JSONObject().put("path", "src/A.tsx"),
            result = AgentToolResult(true, JSONObject().put("ok", true)),
        )
        assertEquals(setOf("src/A.tsx"), mutated)

        GranularReadCacheHelper.invalidate(cache, mutated)

        assertFalse("src/A.tsx cache should be evicted", cache.containsKey(keyReadA))
        assertFalse("workspace_search should be evicted", cache.containsKey(keySearch))
        assertFalse("workspace_self_review should be evicted", cache.containsKey(keyReview))
        assertTrue("unrelated src/B.tsx cache must remain valid", cache.containsKey(keyReadB))
        assertTrue("GitHub read cache must remain valid", cache.containsKey(keyGithub))
    }

    @Test
    fun workingScratchpadAndSelfReview_preserveFactsAndAuditPythonAndAppRoutes() {
        val pad = AgentWorkingScratchpad()
        pad.addSteeringDirective("Gunakan tema emerald gelap untuk sidebar")
        pad.recordToolOutcome(
            toolName = "workspace_write_file",
            args = JSONObject().put("path", "src/Sidebar.tsx"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("syntaxCheckOk", true)),
            workspaceAfter = VirtualWorkspace(
                files = linkedMapOf("src/Sidebar.tsx" to WorkspaceFile("src/Sidebar.tsx", "line1\nline2\nline3", "tsx")),
            ),
        )
        pad.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject(),
            result = AgentToolResult(false, JSONObject().put("ok", false).put("error", "TS2304 on Sidebar.tsx")),
            workspaceAfter = null,
        )
        val rendered = pad.renderCompactBlock("cp-2 'verified-green'")
        assertTrue(rendered.contains("src/Sidebar.tsx"))
        assertTrue(rendered.contains("TS2304 on Sidebar.tsx"))
        assertTrue(rendered.contains("Gunakan tema emerald gelap"))
        assertTrue(rendered.contains("verified-green"))

        // Self-review audits Next.js app/ layouts without flagging as orphan and flags missing Python requirement
        val wsPyAndApp = VirtualWorkspace(
            files = linkedMapOf(
                "app/page.tsx" to WorkspaceFile("app/page.tsx", "export default function Page(){ return <main/>; }", "tsx"),
                "app/layout.tsx" to WorkspaceFile("app/layout.tsx", "export default function Layout({children}:{children:any}){ return <html><body>{children}</body></html>; }", "tsx"),
                "components/UnusedWidget.tsx" to WorkspaceFile("components/UnusedWidget.tsx", "export const Unused = () => null;", "tsx"),
                "requirements.txt" to WorkspaceFile("requirements.txt", "fastapi==0.110.0\n", "text"),
                "backend/main.py" to WorkspaceFile("backend/main.py", "import fastapi\nimport httpx\n", "python"),
            ),
        )
        val review = WorkspaceSelfReviewEngine.analyze(wsPyAndApp)
        assertTrue("components/UnusedWidget.tsx should be detected as orphan", review.unwiredModules.contains("components/UnusedWidget.tsx"))
        assertFalse("app/page.tsx is a framework route and must NOT be marked orphan", review.unwiredModules.contains("app/page.tsx"))
        assertFalse("app/layout.tsx is a framework layout and must NOT be marked orphan", review.unwiredModules.contains("app/layout.tsx"))
        assertTrue("Missing python dependency 'httpx' should be flagged", review.missingPackageDeps.any { it.contains("httpx") })
        assertFalse("Installed 'fastapi' must not be flagged", review.missingPackageDeps.any { it.contains("fastapi") })
    }

    @Test
    fun behavioralVerificationGate_enforcesTestsAndVisualReverify() {
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file", "workspace_patch_file")
        val wsWithTest = VirtualWorkspace(
            files = linkedMapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"app","scripts":{"build":"vite build","test":"vitest run"}}""",
                    "json",
                ),
            ),
        )

        tracker.recordToolOutcome("workspace_write_file", JSONObject().put("path", "src/App.tsx"), AgentToolResult(true, JSONObject()), mutating)
        tracker.recordToolOutcome("workspace_verify_project", JSONObject(), AgentToolResult(true, JSONObject()), mutating)

        // When daytona is inactive, workspace_verify_project is enough
        assertTrue(tracker.missingGateRequirements(daytonaActive = false, workspace = wsWithTest).isEmpty())

        // When daytona is active and real test script exists, gate requires both test run and browser QA for UI edit
        val missingDaytona = tracker.missingGateRequirements(daytonaActive = true, workspace = wsWithTest)
        assertTrue(missingDaytona.any { it.contains("workspace_verify_project") && it.contains("test") })
        assertTrue(missingDaytona.any { it.contains("sandbox_capture_screenshot") })

        // Passing test check satisfies test requirement, still requires browser QA since src/App.tsx was modified
        tracker.recordToolOutcome(
            "sandbox_check_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        val missingAfterTest = tracker.missingGateRequirements(daytonaActive = true, workspace = wsWithTest)
        assertTrue(missingAfterTest.any { it.contains("sandbox_capture_screenshot") })

        // Clean browser screenshot satisfies browser QA gate
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, JSONObject().put("ok", true).put("hasVisualOrRuntimeIssues", false)),
            mutating,
        )
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = wsWithTest).isEmpty())

        // Visual screenshot with issues re-arms verification gate until resolved
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, JSONObject().put("ok", true).put("hasVisualOrRuntimeIssues", true)),
            mutating,
        )
        assertTrue(
            tracker.missingGateRequirements(daytonaActive = true, workspace = wsWithTest)
                .any { it.contains("screenshot", ignoreCase = true) },
        )

        // Backend-only tracker does NOT require browser QA
        val backendTracker = BehavioralVerificationTracker()
        backendTracker.recordToolOutcome("workspace_write_file", JSONObject().put("path", "server/routes.ts"), AgentToolResult(true, JSONObject()), mutating)
        backendTracker.recordToolOutcome("workspace_verify_project", JSONObject(), AgentToolResult(true, JSONObject()), mutating)
        assertTrue(backendTracker.missingGateRequirements(daytonaActive = true, workspace = VirtualWorkspace()).isEmpty())
    }

    @Test
    fun engine_runsReadOnlyBatchConcurrently_drainsLiveSteering_andSynthesizesSubAgentFallback() = runBlocking {
        // 1. Live steering + parallel read-only tool batch + scratchpad injection + sub-agent fallback synthesis
        val callCounter = AtomicInteger(0)
        val capturedPayloads = mutableListOf<JSONObject>()
        val steeringQueue = ArrayDeque<String>().apply {
            add("Prioritaskan komponen Header terlebih dahulu")
        }

        val responses = listOf(
            // Round 0: Parent issues 2 read-only tools + 1 delegate_subagent (all parallelizable!)
            sseMultiToolTurn(
                listOf(
                    "code_read_lines" to JSONObject().put("path", "src/A.tsx").put("startLine", 1).put("endLine", 10),
                    "code_read_lines" to JSONObject().put("path", "src/B.tsx").put("startLine", 1).put("endLine", 10),
                    "delegate_subagent" to JSONObject().put("role", "code_explorer").put("goal", "Cari entry").put("maxRounds", 2),
                ),
            ),
            // Inside delegate_subagent: sub-agent runs 2 tool rounds + empty text final round -> triggers deterministic fallback synthesis
            sseToolTurn("code_read_lines", JSONObject().put("path", "src/A.tsx").put("startLine", 1).put("endLine", 5)),
            sseToolTurn("code_locate", JSONObject().put("query", "export")),
            sseTextTurn("   "), // blank final synthesis -> deterministic fallback must still produce non-empty report!
            // Round 1 of parent: finishes cleanly
            sseTextTurn("Selesai membaca paralel dan menerapkan live steering."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-elite"}"""
                        u.endsWith("/process/execute") -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                        u.contains("/sandbox") -> """{"id":"sb-elite","state":"started"}"""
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
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
                val idx = callCounter.getAndIncrement()
                val body = responses.getOrElse(idx) { sseTextTurn("Done") }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/event-stream".toMediaType()))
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

        val deltas = StringBuilder()
        val traces = mutableListOf<ToolTraceItem>()
        val initialWs = VirtualWorkspace(
            projectId = "elite-test",
            files = linkedMapOf(
                "src/A.tsx" to WorkspaceFile("src/A.tsx", "export const A = 1;", "tsx"),
                "src/B.tsx" to WorkspaceFile("src/B.tsx", "export const B = 2;", "tsx"),
            ),
        )

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Inspeksi A dan B")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = initialWs,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { deltas.append(text) }
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) { traces.add(event) }
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
            steeringMessageDrain = {
                buildList {
                    while (steeringQueue.isNotEmpty()) {
                        add(steeringQueue.removeFirst())
                    }
                }
            },
        )

        // Verify steering was injected into initial request without creating consecutive user roles
        val payload0 = capturedPayloads.first()
        val contents0 = payload0.getJSONArray("contents")
        for (i in 1 until contents0.length()) {
            val prevRole = contents0.getJSONObject(i - 1).getString("role")
            val curRole = contents0.getJSONObject(i).getString("role")
            assertFalse("Gemini contents must strictly alternate or merge user turns, found $prevRole -> $curRole", prevRole == curRole)
        }
        assertTrue(contents0.toString().contains("LIVE USER STEERING"))
        assertTrue(contents0.toString().contains("Prioritaskan komponen Header"))

        // Verify scratchpad was injected ephemerally into contents while keeping systemInstruction static across rounds
        val lastParentPayload = capturedPayloads.last()
        val lastParentContents = lastParentPayload.getJSONArray("contents")
        for (i in 1 until lastParentContents.length()) {
            val prevRole = lastParentContents.getJSONObject(i - 1).getString("role")
            val curRole = lastParentContents.getJSONObject(i).getString("role")
            assertFalse("Gemini contents must strictly alternate user/model turns, found $prevRole -> $curRole", prevRole == curRole)
        }
        assertTrue(lastParentContents.toString().contains("AGENT WORKING SCRATCHPAD"))
        assertFalse(lastParentPayload.getJSONObject("systemInstruction").toString().contains("AGENT WORKING SCRATCHPAD"))
        assertEquals(
            payload0.getJSONObject("systemInstruction").toString(),
            lastParentPayload.getJSONObject("systemInstruction").toString(),
        )

        // Verify sub-agent fallback synthesis produced a valid report in functionResponse
        assertTrue(lastParentPayload.toString().contains("Ringkasan Otomatis Sub-Agent"))
        assertTrue(lastParentPayload.toString().contains("fallbackSynthesized"))
        assertTrue(traces.any { it.name == "delegate_subagent" && it.status == "done" })
        assertTrue(deltas.toString().contains("Selesai membaca paralel"))
    }

    @Test
    fun kingOfWebBuilder_scaffolderAndHtmlCompilerIncludeSemanticTokensSeoPreconnectAndMotionShim() {
        val (scaffoldedWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = VirtualWorkspace(),
            template = "vite-react-ts",
            projectTitle = "Aura Studio",
        )
        val indexHtml = scaffoldedWs.files["index.html"]?.content.orEmpty()
        val indexCss = scaffoldedWs.files["src/index.css"]?.content.orEmpty()

        assertTrue(indexHtml.contains("lang=\"id\""))
        assertTrue(indexHtml.contains("name=\"description\""))
        assertTrue(indexHtml.contains("rel=\"preconnect\" href=\"https://fonts.googleapis.com\""))
        assertTrue(indexCss.contains("--bg:"))
        assertTrue(indexCss.contains("--surface:"))
        assertTrue(indexCss.contains("--accent:"))
        assertTrue(indexCss.contains("prefers-reduced-motion"))
    }

    @Test
    fun kingOfWebBuilder_staticSeoA11yAndBundleBudgetAuditsDetectRegressionsAndCleanState() {
        val dirtyFiles = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"web","dependencies":{"react":"18.3.1","react-dom":"18.3.1"}}""",
                "json",
            ),
            "index.html" to WorkspaceFile("index.html", "<html><head><title>Vite App</title></head><body><div id='root'></div></body></html>", "html"),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                """
                import React from 'react';
                export default function App() {
                  return <main><img src="/hero.jpg" /><form><input type="email" /></form></main>;
                }
                """.trimIndent(),
                "tsx",
            ),
            "src/pages/P1.tsx" to WorkspaceFile("src/pages/P1.tsx", "export const P1 = () => null;", "tsx"),
            "src/pages/P2.tsx" to WorkspaceFile("src/pages/P2.tsx", "export const P2 = () => null;", "tsx"),
            "src/pages/P3.tsx" to WorkspaceFile("src/pages/P3.tsx", "export const P3 = () => null;", "tsx"),
            "src/pages/P4.tsx" to WorkspaceFile("src/pages/P4.tsx", "export const P4 = () => null;", "tsx"),
        )
        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(dirtyFiles)
        assertTrue(ok)
        @Suppress("UNCHECKED_CAST")
        val warnings = report["warnings"] as List<String>
        assertTrue(warnings.any { it.contains("lang") })
        assertTrue(warnings.any { it.contains("description") })
        assertTrue(warnings.any { it.contains("alt") })
        assertTrue(warnings.any { it.contains("CLS") })

        val review = WorkspaceSelfReviewEngine.analyze(VirtualWorkspace(files = dirtyFiles))
        assertTrue(review.suggestions.any { it.contains("React.lazy") })
        assertTrue(review.suggestions.any { it.contains("<label>") })

        val okBundle = WorkspaceToolHelpers.parseProductionBundleStats(
            """__ADAM_BUNDLE_STATS__{"available":true,"totalJsKb":210.4,"largestJsChunk":"index-abc.js","largestJsKb":180.2,"totalCssKb":18.5,"assetCount":4,"heavyAssets":[]}__ADAM_BUNDLE_STATS_END__""",
        )
        assertTrue(okBundle.available)
        assertFalse(okBundle.budgetExceeded)
        assertTrue(okBundle.warnings.isEmpty())

        val heavyBundle = WorkspaceToolHelpers.parseProductionBundleStats(
            """__ADAM_BUNDLE_STATS__{"available":true,"totalJsKb":950.0,"largestJsChunk":"vendor-big.js","largestJsKb":860.5,"totalCssKb":42.0,"assetCount":6,"heavyAssets":["hero.png(780KB)"]}__ADAM_BUNDLE_STATS_END__""",
        )
        assertTrue(heavyBundle.available)
        assertTrue(heavyBundle.budgetExceeded)
        assertTrue(heavyBundle.warnings.any { it.contains("800 KB") })
        assertTrue(heavyBundle.warnings.any { it.contains("WebP") })

        val splitVendorBundle = WorkspaceToolHelpers.parseProductionBundleStats(
            """__ADAM_BUNDLE_STATS__{"available":true,"totalJsKb":760.0,"largestJsChunk":"assets/motion-vendor-abc123.js","largestJsKb":420.0,"totalCssKb":28.0,"assetCount":7,"heavyAssets":[]}__ADAM_BUNDLE_STATS_END__""",
        )
        assertTrue(splitVendorBundle.available)
        assertFalse(splitVendorBundle.budgetExceeded)
        assertTrue(splitVendorBundle.warnings.isEmpty())

        val heavyEntryBundle = WorkspaceToolHelpers.parseProductionBundleStats(
            """__ADAM_BUNDLE_STATS__{"available":true,"totalJsKb":520.0,"largestJsChunk":"assets/index-abc123.js","largestJsKb":480.0,"totalCssKb":24.0,"assetCount":5,"heavyAssets":[]}__ADAM_BUNDLE_STATS_END__""",
        )
        assertTrue(heavyEntryBundle.available)
        assertTrue(heavyEntryBundle.budgetExceeded)
        assertTrue(heavyEntryBundle.warnings.any { it.contains("450 KB") })
    }

    @Test
    fun kingOfWebBuilder_playwrightScreenshotAuditAndScratchpadCaptureDomPerfMetrics() = runBlocking {
        val ssPayload = JSONObject()
            .put("ok", true)
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "mobile")
                        .put("width", 390)
                        .put("height", 844)
                        .put("mimeType", "image/jpeg")
                        .put("base64Data", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)))
                        .put("documentTitle", "Aura Studio")
                        .put("consoleErrors", JSONArray())
                        .put("pageErrors", JSONArray())
                        .put("httpErrors", JSONArray())
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 120)
                        .put("brokenImageCount", 1)
                        .put("brokenImageUrls", JSONArray().put("https://example.com/missing.jpg"))
                        .put("emptySvgCount", 0)
                        .put("clippedElementCount", 1)
                        .put("clippedDetails", JSONArray().put("button(\"Beli Sekarang\")"))
                        .put("deadControlCount", 0)
                        .put("missingLabelCount", 0)
                        .put("unloadedFontCount", 0)
                        .put("clsScore", 0.31)
                        .put("loadTimeMs", 680)
                        .put("domNodeCount", 142)
                        .put("heavyAssetCount", 0)
                        .put("interactiveProbeNote", "Mobile nav toggle OK")
                        .put("domAuditWarnings", JSONArray().put("1 gambar rusak/gagal dimuat")),
                ),
            )
            .toString()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/sandbox/sb-qa") -> """{"id":"sb-qa","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-qa"}"""
                    url.endsWith("/process/execute") -> JSONObject()
                        .put("exitCode", 0)
                        .put("result", "__ALIVE__\n__ADAM_SS_START__\n$ssPayload\n__ADAM_SS_END__")
                        .toString()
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

        val daytonaClient = DaytonaClient(httpClient = mockHttp)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = daytonaClient,
        )
        val ws = VirtualWorkspace(
            projectId = "proj-king",
            daytonaSandboxId = "sb-qa",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<!doctype html><html lang='id'><body>Hi</body></html>", "html")),
        )
        daytonaClient.markSyncedFiles("sb-qa", "proj-king", WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, null, ws.selectedPort))

        var capturedMetricsSummary: String? = null
        val ssRes = engine.executeAgentTool(
            name = "sandbox_capture_screenshot",
            args = JSONObject().put("phase", "after").put("viewports", JSONArray().put("mobile")),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dtn_test_key"),
            latestUserPrompt = "audit",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onScreenshotCapturedWithMeta = { _, _, _, _, _, _, _, _, _, metrics ->
                capturedMetricsSummary = metrics
            },
            onStatus = {},
        )

        assertTrue(ssRes.ok)
        assertTrue(ssRes.json.getBoolean("hasVisualOrRuntimeIssues"))
        assertNotNull(capturedMetricsSummary)
        assertTrue(capturedMetricsSummary!!.contains("Img rusak 1"))
        assertTrue(capturedMetricsSummary!!.contains("Clip 1"))
        assertTrue(capturedMetricsSummary!!.contains("CLS 0.31"))

        val cap0 = ssRes.json.getJSONArray("captures").getJSONObject(0)
        assertEquals(1, cap0.getInt("brokenImageCount"))
        assertEquals("Mobile nav toggle OK", cap0.getString("interactiveProbeNote"))

        val pad = AgentWorkingScratchpad()
        pad.recordToolOutcome("sandbox_capture_screenshot", JSONObject(), ssRes, ws)
        val padText = pad.renderCompactBlock()
        assertTrue(padText.contains("Audit Browser QA terakhir"))
        assertTrue(padText.contains("brokenImg=1"))
    }
}
