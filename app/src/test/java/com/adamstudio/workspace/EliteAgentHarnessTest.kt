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
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
        val review = WorkspaceSelfReviewEngine.analyze(wsPyAndApp, daytonaActive = true)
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

        // When daytona is active and real test script exists, gate still requires test run
        val missingDaytona = tracker.missingGateRequirements(daytonaActive = true, workspace = wsWithTest)
        assertTrue(missingDaytona.any { it.contains("sandbox_check_project") })

        // Passing test check satisfies test requirement
        tracker.recordToolOutcome(
            "sandbox_check_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(true, JSONObject().put("ok", true)),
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
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", demoMode = false, autoFallbackOnOverload = false),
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

        // Verify scratchpad was injected on parent final round
        val lastParentPayload = capturedPayloads.last()
        assertTrue(lastParentPayload.getJSONObject("systemInstruction").toString().contains("AGENT WORKING SCRATCHPAD"))

        // Verify sub-agent fallback synthesis produced a valid report in functionResponse
        assertTrue(lastParentPayload.toString().contains("Ringkasan Otomatis Sub-Agent"))
        assertTrue(lastParentPayload.toString().contains("fallbackSynthesized"))
        assertTrue(traces.any { it.name == "delegate_subagent" && it.status == "done" })
        assertTrue(deltas.toString().contains("Selesai membaca paralel"))
    }
}
