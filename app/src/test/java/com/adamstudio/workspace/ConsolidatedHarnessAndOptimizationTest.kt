package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildCodeIntelDeclarations
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildGitHubDeclarations
import com.adamstudio.workspace.data.remote.buildSubAgentDeclarations
import com.adamstudio.workspace.data.remote.buildWebResearchDeclarations
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.runIsolatedSubAgent
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsolidatedHarnessAndOptimizationTest {

    private fun ssePartsTurn(parts: JSONArray, promptTokens: Int = 100): String {
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", parts))
                    .put("finishReason", "STOP"),
            ),
        ).put(
            "usageMetadata",
            JSONObject()
                .put("promptTokenCount", promptTokens)
                .put("candidatesTokenCount", 25)
                .put("totalTokenCount", promptTokens + 25),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String, promptTokens: Int = 100): String {
        val parts = JSONArray().put(JSONObject().put("text", text))
        return ssePartsTurn(parts, promptTokens)
    }

    @Test
    fun consolidatedCatalog_respectsMax25CapAndSmartGatingBetween19And21() {
        // Max catalog with Daytona active + all gated flags enabled (no GitHub fallback) = 25
        val maxEmergent = buildCodeIntelDeclarations() +
            buildWorkspaceDeclarations(includeInit = true, includeAssets = true) +
            buildWebResearchDeclarations() +
            buildSubAgentDeclarations() +
            buildDaytonaDeclarations(
                alreadyCloned = false,
                includeGit = true,
                includeDb = true,
                includeSyncVm = true,
            )
        assertEquals(25, maxEmergent.size)
        assertEquals(25, maxEmergent.map { it.getString("name") }.toSet().size)

        // Typical UI follow-up turn (existing project, assets needed, no clone/git/db/sync) = 20
        val typicalUiTurn = buildCodeIntelDeclarations() +
            buildWorkspaceDeclarations(includeInit = false, includeAssets = true) +
            buildWebResearchDeclarations() +
            buildSubAgentDeclarations() +
            buildDaytonaDeclarations(
                alreadyCloned = true,
                includeGit = false,
                includeDb = false,
                includeSyncVm = false,
            )
        assertEquals(20, typicalUiTurn.size)

        // Pure backend follow-up turn (no init, no web assets, no clone/git/db/sync) = 19
        val pureBackendTurn = buildCodeIntelDeclarations() +
            buildWorkspaceDeclarations(includeInit = false, includeAssets = false) +
            buildWebResearchDeclarations() +
            buildSubAgentDeclarations() +
            buildDaytonaDeclarations(
                alreadyCloned = true,
                includeGit = false,
                includeDb = false,
                includeSyncVm = false,
            )
        assertEquals(19, pureBackendTurn.size)

        // Non-Daytona GitHub-only fallback adds 3 tools
        assertEquals(3, buildGitHubDeclarations().size)
    }

    @Test
    fun consolidatedTools_dispatchUnifiedActionsAndEnforceSubAgentGuards() = runBlocking {
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                val body = when {
                    req.method == "POST" && u.contains("generativelanguage.googleapis.com") -> {
                        JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject()
                                    .put(
                                        "content",
                                        JSONObject().put(
                                            "parts",
                                            JSONArray().put(JSONObject().put("text", "Vite 6 release notes verified.")),
                                        ),
                                    )
                                    .put(
                                        "groundingMetadata",
                                        JSONObject().put(
                                            "groundingChunks",
                                            JSONArray().put(
                                                JSONObject().put(
                                                    "web",
                                                    JSONObject().put("uri", "https://vite.dev/guide/").put("title", "Vite Guide"),
                                                ),
                                            ),
                                        ),
                                    ),
                            ),
                        ).toString()
                    }
                    u.contains("example.com/docs") -> "<html><title>Example Docs</title><body><h1>Hello Docs</h1></body></html>"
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

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKey123" }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val settings = AppSettings(apiKey = "AIzaMockKey123", demoMode = false)
        var ws = WorkspaceEngine.createEmptyWorkspace()
        ws = WorkspaceEngine.upsertWorkspaceFile(ws, "package.json", """{"name":"app","dependencies":{"react":"^18.3.1"}}""")
        ws = WorkspaceEngine.upsertWorkspaceFile(ws, "index.html", "<!doctype html><html><head><meta name='description' content='App'></head><body><div id='root'></div></body></html>")
        ws = WorkspaceEngine.upsertWorkspaceFile(ws, "src/App.tsx", "export default function App(){return <main>v1</main>;}")
        val cpStore = WorkspaceCheckpointStore().apply {
            ensureBaseline(ws)
        }

        // 1. emergent_plan set + update_task
        var latestPlan: EmergentPlan? = null
        val planSet = engine.executeAgentTool(
            name = "emergent_plan",
            args = JSONObject()
                .put("action", "set")
                .put("title", "App")
                .put("summary", "Unified test")
                .put("tasks", JSONArray().put(JSONObject().put("id", "t1").put("title", "Step 1").put("status", "pending"))),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "build",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = { latestPlan = it },
            onStatus = {},
        )
        assertTrue(planSet.ok)
        assertEquals("t1", latestPlan?.tasks?.firstOrNull()?.id)

        val planUpd = engine.executeAgentTool(
            name = "emergent_plan",
            args = JSONObject()
                .put("action", "update_task")
                .put("taskId", "t1")
                .put("status", "done"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "build",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = { latestPlan = it },
            onStatus = {},
        )
        assertTrue(planUpd.ok)
        assertEquals("completed", latestPlan?.tasks?.firstOrNull()?.status)

        // 2. workspace_write_files write + delete=true + workspace_snapshot checkpoint/diff/rollback
        val cpRes = engine.executeAgentTool(
            name = "workspace_snapshot",
            args = JSONObject().put("action", "checkpoint").put("label", "before-edit"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "cp",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(cpRes.ok)
        val cpId = cpRes.json.getString("checkpointId")

        val writeRes = engine.executeAgentTool(
            name = "workspace_write_files",
            args = JSONObject().put("path", "src/Temp.tsx").put("content", "export const X = 1;"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "write",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(writeRes.ok)
        assertTrue(ws.files.containsKey("src/Temp.tsx"))

        val diffRes = engine.executeAgentTool(
            name = "workspace_snapshot",
            args = JSONObject().put("action", "diff").put("against", cpId),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "diff",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(diffRes.ok)
        assertTrue(diffRes.json.toString().contains("src/Temp.tsx"))

        val delRes = engine.executeAgentTool(
            name = "workspace_write_files",
            args = JSONObject().put("path", "src/Temp.tsx").put("delete", true),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "delete",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(delRes.ok)
        assertFalse(ws.files.containsKey("src/Temp.tsx"))

        // 3. project_memory update + read
        val memUpd = engine.executeAgentTool(
            name = "project_memory",
            args = JSONObject().put("action", "update").put("category", "conventions").put("note", "Use 25-tool catalog"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "mem",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(memUpd.ok)
        val memRead = engine.executeAgentTool(
            name = "project_memory",
            args = JSONObject().put("action", "read"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "mem",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(memRead.ok)
        assertTrue(memRead.json.toString().contains("Use 25-tool catalog"))

        // 4. code_locate(kind="tree") & workspace_verify_project(checkType="static")
        val treeRes = engine.executeAgentTool(
            name = "code_locate",
            args = JSONObject().put("kind", "tree"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "tree",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(treeRes.ok)
        assertTrue(treeRes.json.toString().contains("src/App.tsx"))

        val staticRes = engine.executeAgentTool(
            name = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "audit",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(staticRes.ok)
        assertTrue(staticRes.json.has("readinessScore"))

        // 5. web_research(action="search")
        val webSearch = engine.executeAgentTool(
            name = "web_research",
            args = JSONObject().put("action", "search").put("query", "Vite 6 release"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "search",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(webSearch.ok)
        assertTrue(webSearch.json.optString("answer").contains("Vite 6"))

        // 6. Read-only subagent runtime guards on consolidated project_memory(action="update") & workspace_verify_project(checkType="build")
        val subRecordedReqs = mutableListOf<String>()
        var subTurnIdx = 0
        val subMockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                subRecordedReqs.add(buf.readUtf8())
                val sse = when (subTurnIdx++) {
                    0 -> ssePartsTurn(
                        JSONArray()
                            .put(
                                JSONObject().put(
                                    "functionCall",
                                    JSONObject().put("name", "project_memory").put(
                                        "args",
                                        JSONObject().put("action", "update").put("note", "should be blocked"),
                                    ),
                                ),
                            )
                            .put(
                                JSONObject().put(
                                    "functionCall",
                                    JSONObject().put("name", "workspace_verify_project").put(
                                        "args",
                                        JSONObject().put("checkType", "build"),
                                    ),
                                ),
                            )
                            .put(
                                JSONObject().put(
                                    "functionCall",
                                    JSONObject().put("name", "project_memory").put(
                                        "args",
                                        JSONObject().put("action", "read"),
                                    ),
                                ),
                            )
                            .put(
                                JSONObject().put(
                                    "functionCall",
                                    JSONObject().put("name", "workspace_verify_project").put(
                                        "args",
                                        JSONObject().put("checkType", "static"),
                                    ),
                                ),
                            ),
                    )
                    else -> sseTextTurn("Audit code_explorer selesai.")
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
        val subEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKey123" }, {}, subMockHttp),
            gitHubClient = GitHubClient(subMockHttp),
            daytonaClient = DaytonaClient(subMockHttp),
            streamClient = subMockHttp,
            quickClient = subMockHttp,
        )
        val subRes = subEngine.runIsolatedSubAgent(
            role = "code_explorer",
            goal = "Explore repo safely",
            scopePaths = emptyList(),
            maxRounds = 3,
            preferredModel = "gemini-2.5-flash",
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = settings,
            latestUserPrompt = "explore",
            onUsage = {},
            onStatus = {},
        )
        assertTrue(subRes.ok)
        val secondReqBody = subRecordedReqs.getOrElse(1) { "" }
        assertTrue("Expected blocked message for mutating calls in code_explorer: $secondReqBody", secondReqBody.contains("diblokir"))
        assertTrue("Expected allowed project_memory read result in code_explorer: $secondReqBody", secondReqBody.contains("Use 25-tool catalog"))
        assertTrue("Expected allowed workspace_verify_project(static) readinessScore in code_explorer: $secondReqBody", secondReqBody.contains("readinessScore"))
        val explorerThinking = JSONObject(subRecordedReqs.first())
            .optJSONObject("generationConfig")
            ?.optJSONObject("thinkingConfig")
            ?.optString("thinkingLevel")
            .orEmpty()
        assertEquals("code_explorer must preserve exact user HIGH thinking level with zero downgrade", "HIGH", explorerThinking)
    }

    @Test
    fun engineLoop_coalescesVmSyncAdaptsThinkingAndRunsDisjointWorkersInParallel() = runBlocking {
        val uploadCount = AtomicInteger(0)
        val vmFiles = ConcurrentHashMap<String, String>().apply {
            put("package.json", """{"name":"app","scripts":{"build":"vite build"}}""")
            put("index.html", "<!doctype html><html><head><meta name='description' content='App'></head><body><div id='root'></div></body></html>")
        }
        val recordedThinkingLevels = mutableListOf<String>()
        val recordedParentReqs = mutableListOf<String>()
        var geminiCallIdx = 0

        val geminiTurns = listOf(
            // Round 0 (parent): pure read-only call -> sets lastRoundWasPureReadOnly = true
            ssePartsTurn(
                JSONArray().put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject().put("name", "code_locate").put("args", JSONObject().put("kind", "tree")),
                    ),
                ),
            ),
            // Round 1 (parent): 2 writes + 1 verify in same round -> coalesces into 1 VM sync before verify!
            ssePartsTurn(
                JSONArray()
                    .put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "workspace_write_files").put(
                                "args",
                                JSONObject().put("path", "src/One.tsx").put("content", "export const One = () => <div>1</div>;"),
                            ),
                        ),
                    )
                    .put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "workspace_write_files").put(
                                "args",
                                JSONObject().put("path", "src/Two.tsx").put("content", "export const Two = () => <div>2</div>;"),
                            ),
                        ),
                    )
                    .put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "workspace_verify_project").put("args", JSONObject()),
                        ),
                    ),
            ),
            // Round 2 (parent): 2 disjoint worker_implementer calls in WORKER_PARALLEL
            ssePartsTurn(
                JSONArray()
                    .put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "delegate_subagent").put(
                                "args",
                                JSONObject()
                                    .put("role", "worker_implementer")
                                    .put("goal", "Create Header in src/components/Header.tsx")
                                    .put("scopePaths", JSONArray().put("src/components/Header.tsx")),
                            ),
                        ),
                    )
                    .put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "delegate_subagent").put(
                                "args",
                                JSONObject()
                                    .put("role", "worker_implementer")
                                    .put("goal", "Create Footer in src/components/Footer.tsx")
                                    .put("scopePaths", JSONArray().put("src/components/Footer.tsx")),
                            ),
                        ),
                    ),
            ),
            // Round 3 & 4: two worker sub-agent tool turns (Header + Footer) followed by their text summaries
            ssePartsTurn(
                JSONArray().put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject().put("name", "workspace_write_files").put(
                            "args",
                            JSONObject().put("path", "src/components/Header.tsx").put("content", "export function Header(){return <header>H</header>;}"),
                        ),
                    ),
                ),
            ),
            ssePartsTurn(
                JSONArray().put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject().put("name", "workspace_write_files").put(
                            "args",
                            JSONObject().put("path", "src/components/Footer.tsx").put("content", "export function Footer(){return <footer>F</footer>;}"),
                        ),
                    ),
                ),
            ),
            sseTextTurn("Worker done."),
            sseTextTurn("Worker done."),
            // Parent final verification + answer
            ssePartsTurn(
                JSONArray().put(
                    JSONObject().put(
                        "functionCall",
                        JSONObject().put("name", "workspace_verify_project").put("args", JSONObject()),
                    ),
                ),
            ),
            sseTextTurn("Semua komponen selesai dan tersinkronisasi."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val body = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.local/sb-opt"}"""
                        u.contains("/files/upload") || u.contains("/files/bulk") -> {
                            uploadCount.incrementAndGet()
                            """{"ok":true}"""
                        }
                        u.endsWith("/process/execute") -> {
                            val reqBuf = Buffer()
                            req.body?.writeTo(reqBuf)
                            val cmdStr = JSONObject(reqBuf.readUtf8()).optString("command")
                            if (cmdStr.contains("adam-apply.py") || (cmdStr.contains("mkdir -p") && cmdStr.contains("base64 -d > \"\$HOME/adam-app/"))) {
                                uploadCount.incrementAndGet()
                            }
                            """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__\n__ADAM_VM_OK__\n__ADAM_TREE_START__\npackage.json\nindex.html\n__ADAM_TREE_END__"}"""
                        }
                        u.contains("/sandbox") -> """{"id":"sb-opt","state":"started"}"""
                        else -> """{"ok":true}"""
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
                val rawBody = buf.readUtf8()
                val payload = JSONObject(rawBody)
                val sysStr = payload.optJSONObject("systemInstruction")?.toString().orEmpty()
                val isParentCall = !sysStr.contains("BATASAN KETAT SUB-AGENT:")
                if (isParentCall) {
                    recordedParentReqs.add(rawBody)
                    val lvl = payload.optJSONObject("generationConfig")
                        ?.optJSONObject("thinkingConfig")
                        ?.optString("thinkingLevel")
                        .orEmpty()
                    recordedThinkingLevels.add(lvl)
                }

                // Route worker calls deterministically by system prompt goal if subagent
                val bodyText = if (!isParentCall) {
                    val partsCount = payload.optJSONArray("contents")?.length() ?: 1
                    if (partsCount <= 1) {
                        if (sysStr.contains("Header.tsx")) geminiTurns[3] else geminiTurns[4]
                    } else {
                        geminiTurns[5]
                    }
                } else {
                    val turn = when (geminiCallIdx++) {
                        0 -> geminiTurns[0]
                        1 -> geminiTurns[1]
                        2 -> geminiTurns[2]
                        3 -> geminiTurns[7]
                        else -> geminiTurns[8]
                    }
                    turn
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyText.toResponseBody("text/event-stream".toMediaType()))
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

        var latestWs: VirtualWorkspace? = VirtualWorkspace(
            projectId = "p-opt",
            daytonaSandboxId = "sb-opt",
            vmBacked = true,
            vmFileTree = vmFiles.keys.sorted(),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", vmFiles["package.json"]!!, "json"),
                "index.html" to WorkspaceFile("index.html", vmFiles["index.html"]!!, "html"),
            ),
        )
        val finalText = StringBuilder()

        engine.runChatStream(
            model = "gemini-3-flash-preview",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat One, Two, Header, Footer")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt_mock",
                daytonaApiUrl = "https://mock.daytona.local/api",
                thinkingLevel = ThinkingLevel.HIGH,
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = latestWs,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { finalText.append(text) }
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        // 1. Both disjoint worker outputs merged cleanly into parent workspace!
        val finalWs = latestWs!!
        assertTrue(finalWs.files.containsKey("src/One.tsx"))
        assertTrue(finalWs.files.containsKey("src/Two.tsx"))
        assertTrue(finalWs.files.containsKey("src/components/Header.tsx"))
        assertTrue(finalWs.files.containsKey("src/components/Footer.tsx"))

        // 2. Stagnant user-driven thinking level: stays strictly at user's HIGH choice across all coding rounds (0, 1, 2+)
        assertTrue(recordedThinkingLevels.size >= 3)
        assertEquals("HIGH", recordedThinkingLevels[0])
        assertEquals("HIGH", recordedThinkingLevels[1])
        assertEquals("HIGH", recordedThinkingLevels[2])

        // 3. Coalesced VM sync: Round 1 deferred BOTH writes (vmSyncDeferred=true) and flushed together before verify
        val round2Req = recordedParentReqs.getOrElse(2) { "" }
        val deferredMatches = Regex(""""vmSyncDeferred":\s*true""").findAll(round2Req).count()
        assertEquals("Both Round 1 writes should have been deferred before coalesced flush", 2, deferredMatches)
        assertTrue("Expected coalesced sync uploads in 1..4, actual=${uploadCount.get()}", uploadCount.get() in 1..4)
        assertTrue(finalText.toString().contains("Semua komponen selesai"))
    }

    @Test
    fun legacyAliasesAndAllConsolidatedActions_executeWithZeroRegressions() = runBlocking {
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                val body = when {
                    u.contains("example.com/docs") ->
                        "<html><head><title>Doc</title></head><body><main>Unified fetch works</main></body></html>"
                    req.method == "POST" && u.contains("generativelanguage.googleapis.com") ->
                        JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Verified docs result"))),
                                ),
                            ),
                        ).toString()
                    u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.local/sb-reg"}"""
                    u.endsWith("/ports/5173/preview-url") -> """{"url":"https://5173-sb-reg.daytona.app","token":"tok"}"""
                    u.endsWith("/process/execute") -> {
                        val b = Buffer()
                        req.body?.writeTo(b)
                        val cmd = JSONObject(b.readUtf8()).optString("command")
                        val txt = when {
                            cmd.contains("stop.flag") -> "__ADAM_HOST_STOPPED__=1\n"
                            cmd.contains("start-host.sh") -> "__ADAM_HOST_READY__=1\n__ADAM_PORT__=5173\n__ADAM_SUP_PID__=101\n__ADAM_PORTS__=5173\n"
                            cmd.contains("cloudflared tunnel") -> "__ADAM_TUNNEL_URL__=https://reg.trycloudflare.com\n"
                            cmd.contains("HOSTMODE=") -> """
                                NODE=v22.0.0
                                NPM=10.0.0
                                PY=3.12.0
                                GIT=2.43.0
                                LOAD=0.10 0.12 0.15
                                MEM=256:4096
                                DISK=20%|4G/20G
                                DEVPID=101
                                DEVALIVE=1
                                HOSTMODE=production
                                SUPALIVE=1
                                SUPPID=101
                                HOSTRESTARTS=0
                                TUNNELURL=
                                PORTS=5173
                                FCOUNT=3
                                GBRANCH=main
                                GDIRTY=0
                            """.trimIndent()
                            else -> "__ADAM_CHECK_OK__\nok"
                        }
                        JSONObject().put("exitCode", 0).put("result", txt).toString()
                    }
                    u.contains("/sandbox") -> """{"id":"sb-reg","state":"started"}"""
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

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKey" }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val settings = AppSettings(
            apiKey = "AIzaMockKey",
            daytonaApiKey = "dt_mock",
            daytonaApiUrl = "https://mock.daytona.local/api",
            demoMode = false,
        )
        var ws = VirtualWorkspace(
            projectId = "p-reg",
            daytonaSandboxId = "sb-reg",
            vmBacked = true,
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"reg","scripts":{"build":"vite build","test":"vitest run"}}""", "json"),
                "index.html" to WorkspaceFile("index.html", "<!doctype html><html><head><meta name='description' content='Reg'></head><body><div id='root'></div></body></html>", "html"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export function greetUser() {\n  return 'Hello';\n}\nexport default function App(){return <main>{greetUser()}</main>;}\n", "tsx"),
            ),
        )
        val cpStore = WorkspaceCheckpointStore().apply { ensureBaseline(ws) }

        suspend fun call(name: String, args: JSONObject) = engine.executeAgentTool(
            name = name,
            args = args,
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "test",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = cpStore,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        // Legacy planning aliases
        assertTrue(call("emergent_set_plan", JSONObject().put("title", "Reg").put("summary", "S").put("tasks", JSONArray().put(JSONObject().put("id", "t1").put("title", "T1").put("status", "pending")))).ok)
        assertTrue(call("emergent_update_task", JSONObject().put("taskId", "t1").put("status", "done")).ok)

        // Legacy read/locate/outline aliases
        assertTrue(call("workspace_list_files", JSONObject()).ok)
        assertTrue(call("workspace_search", JSONObject().put("pattern", "greetUser")).ok)
        assertTrue(call("workspace_file_outline", JSONObject().put("path", "src/App.tsx")).ok)
        assertTrue(call("code_outline", JSONObject().put("path", "src/App.tsx")).ok)
        assertTrue(call("workspace_read_file", JSONObject().put("path", "src/App.tsx")).ok)
        assertTrue(call("code_read_lines", JSONObject().put("path", "src/App.tsx").put("startLine", 1).put("endLine", 2)).ok)
        assertTrue(call("code_read_symbol", JSONObject().put("path", "src/App.tsx").put("symbolName", "greetUser")).ok)

        // Consolidated workspace_read_files with outlineOnly, symbolName, and line slice in 1 batch
        val batchRead = call(
            "workspace_read_files",
            JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/App.tsx").put("outlineOnly", true))
                    .put(JSONObject().put("path", "src/App.tsx").put("symbolName", "greetUser"))
                    .put(JSONObject().put("path", "package.json").put("startLine", 1).put("endLine", 1)),
            ),
        )
        assertTrue(batchRead.ok)
        assertEquals(3, batchRead.json.getJSONArray("files").length())

        // Legacy write/patch/delete + checkpoint/diff/rollback aliases AND consolidated rollback
        assertTrue(call("workspace_checkpoint", JSONObject().put("label", "cp-legacy")).ok)
        assertTrue(call("workspace_write_file", JSONObject().put("path", "src/Extra.tsx").put("content", "export const E = 1;")).ok)
        assertTrue(call("workspace_patch_file", JSONObject().put("path", "src/Extra.tsx").put("search", "E = 1").put("replace", "E = 2")).ok)
        assertTrue(ws.files["src/Extra.tsx"]!!.content.contains("E = 2"))
        assertTrue(call("workspace_diff", JSONObject().put("against", "baseline")).ok)
        assertTrue(call("workspace_delete_file", JSONObject().put("path", "src/Extra.tsx")).ok)
        assertFalse(ws.files.containsKey("src/Extra.tsx"))
        assertTrue(call("workspace_write_file", JSONObject().put("path", "src/Extra.tsx").put("content", "export const E = 3;")).ok)
        val rbRes = call("workspace_snapshot", JSONObject().put("action", "rollback").put("target", "baseline"))
        assertTrue(rbRes.ok)
        assertFalse(ws.files.containsKey("src/Extra.tsx"))

        // Legacy memory & review aliases
        assertTrue(call("project_memory_update", JSONObject().put("category", "notes").put("note", "Keep clean")).ok)
        assertTrue(call("project_memory_read", JSONObject()).ok)
        assertTrue(call("workspace_self_review", JSONObject()).ok)

        // Legacy & consolidated web_research
        assertTrue(call("web_search_docs", JSONObject().put("query", "vite config")).ok)
        assertTrue(call("web_fetch_url", JSONObject().put("url", "https://example.com/docs")).ok)
        val wrFetch = call("web_research", JSONObject().put("action", "fetch").put("url", "https://example.com/docs"))
        assertTrue(wrFetch.ok)
        assertTrue(wrFetch.json.toString().contains("Unified fetch works"))

        // Legacy & consolidated sandbox server / check aliases
        assertTrue(call("sandbox_check_project", JSONObject().put("checkType", "typecheck")).ok)
        assertTrue(call("sandbox_start_preview", JSONObject().put("mode", "dev")).ok)
        assertTrue(call("sandbox_process_control", JSONObject().put("action", "status")).ok)
        assertTrue(call("sandbox_server", JSONObject().put("action", "start_production").put("startTunnel", true)).ok)
        assertTrue(call("sandbox_server", JSONObject().put("action", "status")).ok)
        assertTrue(call("sandbox_server", JSONObject().put("action", "tunnel")).ok)
        assertTrue(call("sandbox_server", JSONObject().put("action", "restart")).ok)
        assertTrue(call("sandbox_server", JSONObject().put("action", "stop")).ok)

        // Worker role MUST also be blocked from mutating project_memory(action="update")
        var workerTurn = 0
        val workerReqs = mutableListOf<String>()
        val workerHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                workerReqs.add(buf.readUtf8())
                val sse = when (workerTurn++) {
                    0 -> ssePartsTurn(
                        JSONArray().put(
                            JSONObject().put(
                                "functionCall",
                                JSONObject().put("name", "project_memory").put(
                                    "args",
                                    JSONObject().put("action", "update").put("note", "leak"),
                                ),
                            ),
                        ),
                    )
                    else -> sseTextTurn("Done worker.")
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
        val workerEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ "AIzaMockKey" }, {}, workerHttp),
            gitHubClient = GitHubClient(workerHttp),
            daytonaClient = DaytonaClient(workerHttp),
            streamClient = workerHttp,
            quickClient = workerHttp,
        )
        workerEngine.runIsolatedSubAgent(
            role = "worker_implementer",
            goal = "Update src/App.tsx",
            scopePaths = listOf("src/App.tsx"),
            maxRounds = 3,
            preferredModel = "gemini-2.5-flash",
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = settings,
            latestUserPrompt = "edit",
            onUsage = {},
            onStatus = {},
        )
        assertTrue("Worker project_memory(update) must be blocked: ${workerReqs.getOrNull(1)}", workerReqs.getOrElse(1) { "" }.contains("diblokir"))

        // Smart-gating edge cases: better-sqlite3 in package.json enables sandbox_db_inspect even without .db files,
        // and vmTotalFiles > files.size enables sandbox_sync_vm even below 400 files.
        val gatingReqs = mutableListOf<String>()
        val gatingHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                val isGemini = req.url.host.contains("generativelanguage.googleapis.com")
                val body = when {
                    isGemini -> {
                        val b = Buffer()
                        req.body?.writeTo(b)
                        gatingReqs.add(b.readUtf8())
                        sseTextTurn("OK")
                    }
                    u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.local/sb-gate"}"""
                    u.endsWith("/process/execute") -> """{"exitCode":0,"result":"__ADAM_VM_OK__\n__ADAM_TREE_START__\npackage.json\nsrc/App.tsx\n__ADAM_TREE_END__"}"""
                    u.contains("/sandbox") -> """{"id":"sb-gate","state":"started"}"""
                    else -> """{"ok":true}"""
                }
                val contentType = if (isGemini) "text/event-stream" else "application/json"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(contentType.toMediaType()))
                    .build()
            }
            .build()
        val gatingEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, gatingHttp),
            gitHubClient = GitHubClient(gatingHttp),
            daytonaClient = DaytonaClient(gatingHttp),
            streamClient = gatingHttp,
            quickClient = gatingHttp,
        )
        val dbAndUnpulledWs = VirtualWorkspace(
            projectId = "p-gate",
            daytonaSandboxId = "sb-gate",
            vmBacked = true,
            vmTotalFiles = 12,
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"better-sqlite3":"^11.0.0"}}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <div/>;}", "tsx"),
            ),
        )
        gatingEngine.runChatStream(
            model = "gemini-3-flash-preview",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Periksa komponen utama")),
            settings = settings.copy(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt_mock",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = dbAndUnpulledWs,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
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
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )
        assertTrue("Expected Gemini request to be captured", gatingReqs.isNotEmpty())
        val gateToolJson = JSONObject(gatingReqs.first())
            .getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations")
        val gatedToolNames = (0 until gateToolJson.length()).map { gateToolJson.getJSONObject(it).getString("name") }.toSet()
        assertTrue("Expected sandbox_db_inspect via package.json manifest", "sandbox_db_inspect" in gatedToolNames)
        assertTrue("Expected sandbox_sync_vm when vmTotalFiles > files.size", "sandbox_sync_vm" in gatedToolNames)
    }
}
