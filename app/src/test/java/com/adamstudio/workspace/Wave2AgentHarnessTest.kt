package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GitHubProjectFile
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildSubAgentDeclarations
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.summarizeToolArgs
import com.adamstudio.workspace.data.remote.updateVerifiedStateAfterTool
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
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

class Wave2AgentHarnessTest {

    private fun sseToolTurn(name: String, args: JSONObject, textPrefix: String? = null): String {
        val parts = JSONArray()
        if (!textPrefix.isNullOrBlank()) {
            parts.put(JSONObject().put("text", textPrefix))
        }
        parts.put(
            JSONObject().put(
                "functionCall",
                JSONObject().put("name", name).put("args", args),
            ),
        )
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", parts))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String, promptTokens: Int = 120): String {
        val part = JSONObject().put("text", text)
        return "data: " + JSONObject()
            .put(
                "usageMetadata",
                JSONObject()
                    .put("promptTokenCount", promptTokens)
                    .put("candidatesTokenCount", 45)
                    .put("totalTokenCount", promptTokens + 45),
            )
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject()
                        .put("content", JSONObject().put("parts", JSONArray().put(part)))
                        .put("finishReason", "STOP"),
                ),
            ).toString() + "\n\n"
    }

    @Test
    fun checkpointDiffAndRollback_handlesFullSelectiveVmDeletedPathsAndVerifyReset() = runBlocking {
        val store = WorkspaceCheckpointStore()
        var currentWs = VirtualWorkspace(
            projectId = "cp-proj",
            vmBacked = true,
            vmFileTree = listOf("package.json", "src/App.tsx", "src/utils/calc.ts"),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"app"}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){ return <h1>V1</h1>; }", "tsx"),
                "src/utils/calc.ts" to WorkspaceFile("src/utils/calc.ts", "export const add = (a:number,b:number)=>a+b;", "typescript"),
            ),
            activePath = "src/App.tsx",
            entryPath = "src/App.tsx",
        )
        store.ensureBaseline(currentWs)

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )

        // 1. Save named checkpoint before risky edits
        val cpRes = engine.executeAgentTool(
            name = "workspace_checkpoint",
            args = JSONObject().put("label", "before-refactor"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "save cp",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = store,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(cpRes.ok)
        val cpId = cpRes.json.getString("checkpointId")
        assertEquals("before-refactor", cpRes.json.getString("label"))

        // 2. Edit src/App.tsx, delete src/utils/calc.ts, and add src/NewTemp.tsx
        currentWs = WorkspaceEngine.upsertWorkspaceFile(
            currentWs,
            "src/App.tsx",
            "export default function App(){ return <h1>BrokenV2</h1>; }",
        )
        currentWs = WorkspaceEngine.removeWorkspaceFile(currentWs, "src/utils/calc.ts")
        currentWs = WorkspaceEngine.upsertWorkspaceFile(
            currentWs,
            "src/NewTemp.tsx",
            "export const Temp = () => null;",
        )
        assertTrue("src/utils/calc.ts" in currentWs.deletedPaths)

        // 3. Diff against named checkpoint with and without trailing-slash path filter
        val fullDiff = engine.executeAgentTool(
            name = "workspace_diff",
            args = JSONObject().put("against", cpId),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "diff",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = store,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(fullDiff.ok)
        assertEquals(listOf("src/NewTemp.tsx"), (0 until fullDiff.json.getJSONArray("addedPaths").length()).map { fullDiff.json.getJSONArray("addedPaths").getString(it) })
        assertEquals(listOf("src/App.tsx"), (0 until fullDiff.json.getJSONArray("modifiedPaths").length()).map { fullDiff.json.getJSONArray("modifiedPaths").getString(it) })
        assertEquals(listOf("src/utils/calc.ts"), (0 until fullDiff.json.getJSONArray("deletedPaths").length()).map { fullDiff.json.getJSONArray("deletedPaths").getString(it) })

        val folderDiff = store.diffAgainst(target = "before-refactor", currentWs = currentWs, filterPath = "src/utils/")
        assertTrue(folderDiff.ok)
        assertEquals(listOf("src/utils/calc.ts"), folderDiff.deletedPaths)
        assertTrue(folderDiff.addedPaths.isEmpty())

        // Reject traversal path filter safely
        val badDiff = store.diffAgainst(target = cpId, currentWs = currentWs, filterPath = "../secret")
        assertFalse(badDiff.ok)

        // 4. Selective rollback of src/utils/ only restores calc.ts while keeping src/App.tsx edit & NewTemp.tsx
        val partialRb = engine.executeAgentTool(
            name = "workspace_rollback",
            args = JSONObject()
                .put("checkpointId", "before-refactor")
                .put("paths", JSONArray().put("src/utils/")),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "partial rollback",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = store,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(partialRb.ok)
        assertTrue(currentWs.files.containsKey("src/utils/calc.ts"))
        assertFalse("calc.ts should be removed from deletedPaths after restore", "src/utils/calc.ts" in currentWs.deletedPaths)
        assertTrue(currentWs.files["src/App.tsx"]!!.content.contains("BrokenV2"))
        assertTrue(currentWs.files.containsKey("src/NewTemp.tsx"))

        // 5. Full rollback restores V1 and marks src/NewTemp.tsx in deletedPaths for Daytona VM sync
        val fullRb = engine.executeAgentTool(
            name = "workspace_rollback",
            args = JSONObject().put("checkpointId", "last_checkpoint"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "full rollback",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = store,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(fullRb.ok)
        assertTrue(fullRb.json.getBoolean("changed"))
        assertTrue(currentWs.files["src/App.tsx"]!!.content.contains("V1"))
        assertFalse(currentWs.files.containsKey("src/NewTemp.tsx"))
        assertTrue("NewTemp must be queued in deletedPaths for VM", "src/NewTemp.tsx" in currentWs.deletedPaths)

        // 6. Verify state invalidation after workspace_rollback
        assertFalse(updateVerifiedStateAfterTool(true, "workspace_rollback", JSONObject(), ok = true))
    }

    @Test
    fun projectMemoryEngine_readsUpdatesPreservesCustomProseAndPassesAllWorkspaceChecks() = runBlocking {
        var ws = VirtualWorkspace(
            projectId = "mem-proj",
            files = linkedMapOf(
                "ADAM.md" to WorkspaceFile(
                    "ADAM.md",
                    "# Custom Header\nNever use TODO <!-- inject --> markers.\n",
                    "markdown",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    "export default function App() { return <div>Memory Ready</div>; }",
                    "tsx",
                ),
            ),
            entryPath = "src/App.tsx",
            activePath = "src/App.tsx",
        )
        val gh = GitHubProjectContext(
            owner = "adam",
            repo = "demo",
            branch = "main",
            pinnedFiles = listOf(
                GitHubProjectFile(".cursorrules", "Use strict TypeScript types everywhere.", 12),
            ),
        )

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )

        val updateRes = engine.executeAgentTool(
            name = "project_memory_update",
            args = JSONObject()
                .put("category", "architecture")
                .put("note", "State form dikelola melalui useOrderForm hook di src/hooks/. <!-- bad -->")
                .put("verifiedCommand", "npm run build"),
            workspace = ws,
            githubProject = gh,
            settings = AppSettings(),
            latestUserPrompt = "update memory",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Memory update failed: ${updateRes.json}", updateRes.ok)
        assertTrue(ws.files.containsKey(".adam/memory.json"))
        assertTrue(ws.files.containsKey("ADAM.md"))

        val mdText = ws.files["ADAM.md"]!!.content
        assertTrue("Custom user header must be preserved", mdText.contains("# Custom Header"))
        assertFalse("Comment delimiters should be sanitized from notes", mdText.contains("<!-- bad -->"))
        assertTrue(mdText.contains("useOrderForm"))
        assertTrue(mdText.contains("npm run build"))

        val readRes = engine.executeAgentTool(
            name = "project_memory_read",
            args = JSONObject(),
            workspace = ws,
            githubProject = gh,
            settings = AppSettings(),
            latestUserPrompt = "read memory",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(readRes.ok)
        assertEquals(1, readRes.json.getJSONArray("architecture").length())
        assertEquals(1, readRes.json.getJSONArray("commands").length())
        assertTrue(readRes.json.getJSONArray("externalFiles").toString().contains(".cursorrules"))

        val sysSection = ProjectMemoryEngine.buildMemorySystemSection(ws, gh)
        assertTrue(sysSection.contains("[PROJECT MEMORY & CONVENTIONS"))
        assertTrue(sysSection.contains("useOrderForm"))
        assertTrue(sysSection.contains("npm run build"))
        assertTrue(sysSection.contains(".cursorrules"))

        // Verify .adam/memory.json & ADAM.md never break verifyWorkspaceProject or pickEntryPath
        val (verifyOk, verifyMap) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("Workspace verify failed because of memory files: ${verifyMap["issues"]}", verifyOk)
        assertEquals("src/App.tsx", WorkspaceEngine.pickEntryPath(ws.files))
    }

    @Test
    fun selfReviewEngine_scoresContractsDependenciesOrphanModulesAndUiHygiene() = runBlocking {
        val plan = EmergentPlan(
            title = "Order Manager",
            summary = "Fullstack orders",
            filesContract = listOf("src/App.tsx", "src/hooks/useOrders.ts", "src/MissingContract.tsx"),
            apiContract = "GET /api/orders, POST /api/orders/:id/cancel",
            tasks = listOf(EmergentPlanTask("t1", "Build", "in_progress")),
            status = "building",
        )

        val brokenWs = VirtualWorkspace(
            projectId = "sr-1",
            plan = plan,
            files = linkedMapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"orders","dependencies":{"react":"^18.3.1","react-dom":"^18.3.1"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile("index.html", "<div id='root'></div>", "html"),
                "src/main.tsx" to WorkspaceFile(
                    "src/main.tsx",
                    "import ReactDOM from 'react-dom/client';\nimport App from './App';\nReactDOM.createRoot(document.getElementById('root')!).render(<App />);",
                    "tsx",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    "import dayjs from 'dayjs';\nexport default function App() { const run = () => fetch('/api/orders'); return <button onClick={run}>{dayjs().format()}</button>; }",
                    "tsx",
                ),
                "src/hooks/useOrders.ts" to WorkspaceFile(
                    "src/hooks/useOrders.ts",
                    "export function useOrders() { return []; }",
                    "typescript",
                ),
                "src/components/UnusedBanner.tsx" to WorkspaceFile(
                    "src/components/UnusedBanner.tsx",
                    "export function UnusedBanner() { return <div>Orphan</div>; }",
                    "tsx",
                ),
            ),
        )

        val badReport = WorkspaceSelfReviewEngine.analyze(brokenWs)
        assertFalse(badReport.ok)
        assertTrue("Score must drop significantly (<75), was ${badReport.readinessScore}", badReport.readinessScore < 75)
        assertTrue("src/MissingContract.tsx" in badReport.missingContractFiles)
        assertTrue("POST /api/orders/:id/cancel".let { badReport.missingApiRoutes.any { r -> r.contains("/cancel") } })
        assertTrue("dayjs" in badReport.missingPackageDeps)
        assertTrue("src/hooks/useOrders.ts" in badReport.unwiredModules)
        assertTrue("src/components/UnusedBanner.tsx" in badReport.unwiredModules)
        assertTrue(badReport.suggestions.any { it.contains("error", ignoreCase = true) })

        // Fix everything -> score should reach 100 and ok=true
        val cleanWs = brokenWs.copy(
            plan = plan.copy(filesContract = listOf("src/App.tsx", "src/hooks/useOrders.ts")),
            files = linkedMapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"orders","dependencies":{"react":"^18.3.1","react-dom":"^18.3.1","dayjs":"^1.11.13"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile("index.html", "<div id='root'></div>", "html"),
                "src/main.tsx" to brokenWs.files["src/main.tsx"]!!,
                "src/hooks/useOrders.ts" to brokenWs.files["src/hooks/useOrders.ts"]!!,
                "src/components/UnusedBanner.tsx" to brokenWs.files["src/components/UnusedBanner.tsx"]!!,
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                    import dayjs from 'dayjs';
                    import { useState } from 'react';
                    import { useOrders } from './hooks/useOrders';
                    import { UnusedBanner } from './components/UnusedBanner';
                    export default function App() {
                      const [isLoading, setIsLoading] = useState(false);
                      const [error, setError] = useState<string | null>(null);
                      const orders = useOrders();
                      const cancelOrder = async (id: string) => {
                        setIsLoading(true);
                        try {
                          await fetch('/api/orders/' + id + '/cancel', { method: 'POST' });
                        } catch (e) {
                          setError(String(e));
                        } finally {
                          setIsLoading(false);
                        }
                      };
                      return <div><UnusedBanner />{orders.length}{dayjs().format()}{error}{String(isLoading)}</div>;
                    }
                    """.trimIndent(),
                    "tsx",
                ),
            ),
        )
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        val cleanRes = engine.executeAgentTool(
            name = "workspace_self_review",
            args = JSONObject(),
            workspace = cleanWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt_live"),
            latestUserPrompt = "self review",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Clean workspace self-review failed: ${cleanRes.json}", cleanRes.ok)
        assertEquals(100, cleanRes.json.getInt("readinessScore"))
        assertEquals(0, cleanRes.json.getJSONArray("blockers").length())
        assertEquals(0, cleanRes.json.getJSONArray("unwiredModules").length())
    }

    @Test
    fun isolatedSubAgentRunner_enforcesReadOnlyIsolationCollectsCitationsAndBlocksMutations() = runBlocking {
        // 1. Validate sub-agent declarations & read-only filtering
        val allowedNames = (0 until GeminiSubAgentRunner.buildSubAgentAllowedDeclarations(hasGitHubTools = true, hasDaytonaLogs = true).length())
            .map {
                GeminiSubAgentRunner.buildSubAgentAllowedDeclarations(hasGitHubTools = true, hasDaytonaLogs = true)
                    .getJSONObject(it)
                    .getString("name")
            }
        assertTrue("code_locate" in allowedNames)
        assertTrue("workspace_verify_project" in allowedNames)
        assertTrue("project_memory" in allowedNames)
        assertFalse("delegate_subagent" in allowedNames)
        assertFalse("workspace_write_files" in allowedNames)
        assertFalse("workspace_snapshot" in allowedNames)
        assertFalse("project_memory_update" in allowedNames)

        // 2. End-to-end GeminiEngine.runChatStream where parent delegates to security_auditor sub-agent
        var httpCallIdx = 0
        val recordedRequests = mutableListOf<JSONObject>()
        val mockResponses = listOf(
            // Turn 0 (Parent): delegates to security_auditor
            sseToolTurn(
                "delegate_subagent",
                JSONObject()
                    .put("role", "security_auditor")
                    .put("goal", "Audit secret & XSS in src/App.tsx")
                    .put("maxRounds", 3),
            ),
            // Turn 1 (Sub-agent round 0): tries a forbidden write AND a permitted code_read_lines
            "data: " + JSONObject().put(
                "candidates",
                JSONArray().put(
                    JSONObject()
                        .put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray()
                                    .put(
                                        JSONObject().put(
                                            "functionCall",
                                            JSONObject()
                                                .put("name", "workspace_write_file")
                                                .put("args", JSONObject().put("path", "src/Pwned.tsx").put("content", "bad")),
                                        ),
                                    )
                                    .put(
                                        JSONObject().put(
                                            "functionCall",
                                            JSONObject()
                                                .put("name", "code_read_lines")
                                                .put("args", JSONObject().put("path", "src/App.tsx")),
                                        ),
                                    ),
                            ),
                        )
                        .put("finishReason", "STOP"),
                ),
            ).toString() + "\n\n",
            // Turn 2 (Sub-agent round 1): produces structured security report
            sseTextTurn("## Audit Keamanan\n- Critical: Tidak ada secret hardcoded.\n- Info: `src/App.tsx:L1` aman.", promptTokens = 80),
            // Turn 3 (Parent final response): receives sub-agent JSON and finishes
            sseTextTurn("Audit oleh sub-agent selesai: `src/App.tsx` aman."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-sub"}"""
                        u.endsWith("/process/execute") -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                        u.contains("/sandbox") -> """{"id":"sb-sub","state":"started"}"""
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
                recordedRequests.add(JSONObject(buf.readUtf8()))
                val body = mockResponses.getOrElse(httpCallIdx) { sseTextTurn("Done") }
                httpCallIdx += 1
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

        val parentDeltas = StringBuilder()
        val statuses = mutableListOf<String>()
        val toolEvents = mutableListOf<ToolTraceItem>()
        val usages = mutableListOf<TokenUsage>()
        var latestWs: VirtualWorkspace? = VirtualWorkspace(
            projectId = "sub-test",
            files = linkedMapOf(
                "ADAM.md" to WorkspaceFile("ADAM.md", "# Rules\nAlways audit inputs.", "markdown"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){ return <p>Safe</p>; }", "tsx"),
            ),
        )

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "m1", role = "user", content = "Audit aplikasi ini")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = latestWs,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { parentDeltas.append(text) }
                override fun onThought(text: String) {}
                override fun onStatus(message: String) { statuses.add(message) }
                override fun onToolEvent(event: ToolTraceItem) { toolEvents.add(event) }
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) { usages.add(usage) }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        assertEquals(4, httpCallIdx)
        // Parent request 0 must have injected ADAM.md project memory AND Wave 2 declarations
        val parentSys0 = recordedRequests[0].getJSONObject("systemInstruction").toString()
        assertTrue(parentSys0.contains("[PROJECT MEMORY & CONVENTIONS"))
        assertTrue(parentSys0.contains("Always audit inputs."))

        // Sub-agent request 1 must NOT expose delegate_subagent or workspace_write_file
        val subToolsStr = recordedRequests[1].getJSONArray("tools").toString()
        assertFalse(subToolsStr.contains("delegate_subagent"))
        assertFalse(subToolsStr.contains("workspace_write_file"))

        // Sub-agent request 2 must show runtime block for attempted write & actual code_read_lines result
        val subReq2 = recordedRequests[2].toString()
        assertTrue(subReq2.contains("diblokir"))
        assertTrue(subReq2.contains("export default function App"))

        // Sub-agent failed write MUST NOT mutate workspace, and sub-agent text MUST NOT leak to parent deltas
        assertFalse(latestWs!!.files.containsKey("src/Pwned.tsx"))
        assertFalse(parentDeltas.toString().contains("## Audit Keamanan"))
        assertTrue(parentDeltas.toString().contains("Audit oleh sub-agent selesai"))

        // Parent request 3 receives structured functionResponse with citedFiles and sub-agent report
        val parentReq3 = recordedRequests[3].toString()
        assertTrue(parentReq3.contains("security_auditor"))
        assertTrue(parentReq3.contains("src/App.tsx"))
        assertTrue(parentReq3.contains("Audit Keamanan"))

        // Tool traces & usage propagated
        assertTrue(toolEvents.any { it.name == "delegate_subagent" && it.status == "done" })
        assertTrue(statuses.any { it.contains("sub-agent", ignoreCase = true) })
        assertEquals(2, usages.size)
    }

    @Test
    fun wave2DeclarationsAndArgSummarizers_coverAllNewToolsAndRejectInvalidSubAgentArgs() = runBlocking {
        val wsToolNames = buildWorkspaceDeclarations().map { it.getString("name") }
        val subToolNames = buildSubAgentDeclarations().map { it.getString("name") }
        val expected = listOf(
            "workspace_snapshot",
            "project_memory",
            "workspace_verify_project",
            "emergent_plan",
        )
        expected.forEach { assertTrue("Missing workspace tool $it", it in wsToolNames) }
        assertEquals(listOf("delegate_subagent"), subToolNames)

        assertEquals("cp: pre-auth", summarizeToolArgs("workspace_snapshot", JSONObject().put("action", "checkpoint").put("label", "pre-auth")))
        assertEquals("diff vs baseline (src/App.tsx)", summarizeToolArgs("workspace_snapshot", JSONObject().put("action", "diff").put("against", "baseline").put("path", "src/App.tsx")))
        assertEquals("rb: cp-1", summarizeToolArgs("workspace_snapshot", JSONObject().put("action", "rollback").put("checkpointId", "cp-1")))
        assertEquals("read ADAM.md / memory.json", summarizeToolArgs("project_memory", JSONObject().put("action", "read")))
        assertEquals("update (commands)", summarizeToolArgs("project_memory", JSONObject().put("action", "update").put("category", "commands")))
        assertEquals("static", summarizeToolArgs("workspace_verify_project", JSONObject().put("checkType", "static")))

        // Legacy alias arg summarizers preserved
        assertEquals("cp: pre-auth", summarizeToolArgs("workspace_checkpoint", JSONObject().put("label", "pre-auth")))
        assertEquals("vs baseline (src/App.tsx)", summarizeToolArgs("workspace_diff", JSONObject().put("against", "baseline").put("path", "src/App.tsx")))
        assertEquals("cp-1", summarizeToolArgs("workspace_rollback", JSONObject().put("checkpointId", "cp-1")))
        assertEquals("ADAM.md / memory.json", summarizeToolArgs("project_memory_read", JSONObject()))
        assertEquals("commands", summarizeToolArgs("project_memory_update", JSONObject().put("category", "commands")))
        assertEquals("kontrak & dep audit", summarizeToolArgs("workspace_self_review", JSONObject()))
        assertEquals("qa_reviewer: Audit UI flow", summarizeToolArgs("delegate_subagent", JSONObject().put("role", "qa_reviewer").put("goal", "Audit UI flow")))

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        val badRole = engine.executeAgentTool(
            name = "delegate_subagent",
            args = JSONObject().put("role", "root_admin").put("goal", "do something"),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock"),
            latestUserPrompt = "test",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(badRole.ok)
        assertTrue(badRole.json.getString("error").contains("Role sub-agent"))

        val noKeySub = engine.executeAgentTool(
            name = "delegate_subagent",
            args = JSONObject().put("role", "code_explorer").put("goal", "Map project"),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(apiKey = ""),
            latestUserPrompt = "test",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(noKeySub.ok)
        assertTrue(noKeySub.json.getString("error").contains("API key"))
        assertNotNull(noKeySub.json.optString("summary"))
    }
}
