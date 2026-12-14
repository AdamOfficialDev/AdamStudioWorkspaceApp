package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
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
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.gunzipFromBase64
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream

class EmergentVmFirstWorkflowTest {

    private fun unquoteShell(cmd: String): String = cmd.replace("'\\''", "'")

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

    private fun decodeBase64Snippets(cmd: String): String =
        Regex("printf '%s' '([A-Za-z0-9+/=]+)'").findAll(unquoteShell(cmd))
            .mapNotNull { m ->
                runCatching {
                    String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            .joinToString("\n")

    private fun createMockVmHttp(
        sandboxId: String = "sb-vm-first",
        vmFiles: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        events: MutableList<String> = mutableListOf(),
        clonedRepoFiles: Map<String, String> = emptyMap(),
        onApplyPayload: ((List<JSONObject>) -> Unit)? = null,
        onGeminiRequest: ((okhttp3.Request, String) -> String)? = null,
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                if (req.url.host.contains("generativelanguage.googleapis.com") && onGeminiRequest != null) {
                    val buf = Buffer()
                    req.body?.writeTo(buf)
                    val sseBody = onGeminiRequest(req, buf.readUtf8())
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                val body = when {
                    req.method == "POST" && path == "/api/sandbox" -> {
                        events.add("POST:/api/sandbox")
                        """{"id":"$sandboxId","state":"started"}"""
                    }
                    req.method == "GET" && path == "/api/sandbox/$sandboxId" -> {
                        events.add("GET:/api/sandbox/$sandboxId")
                        """{"id":"$sandboxId","state":"started"}"""
                    }
                    req.method == "GET" && path == "/api/sandbox/$sandboxId/toolbox-proxy-url" -> {
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    }
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val unquoted = unquoteShell(cmd)
                        val decoded = decodeBase64Snippets(cmd)
                        val gzMatch = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py").find(unquoted)
                        val singleUploadMatches = Regex("printf '%s' '([A-Za-z0-9+/=]+)' \\| base64 -d > \"\\\$HOME/adam-app/\"'([^']+)'").findAll(unquoted).toList()
                        val rmMatches = Regex("rm -f \"\\\$HOME/adam-app/\"'([^']+)'").findAll(unquoted).toList()
                        when {
                            gzMatch != null -> {
                                val arr = JSONArray(String(gunzipFromBase64(gzMatch.groupValues[1]), StandardCharsets.UTF_8))
                                val items = mutableListOf<JSONObject>()
                                for (i in 0 until arr.length()) {
                                    val obj = arr.getJSONObject(i)
                                    items.add(obj)
                                    val p = obj.getString("p")
                                    if (obj.optBoolean("del", false)) {
                                        vmFiles.remove(p)
                                    } else {
                                        vmFiles[p] = obj.optString("c")
                                    }
                                }
                                onApplyPayload?.invoke(items)
                                events.add("SYNC:${items.joinToString(",") { it.getString("p") }}")
                                JSONObject().put("exitCode", 0).put("result", "synced ${items.size}").toString()
                            }
                            singleUploadMatches.isNotEmpty() || rmMatches.isNotEmpty() -> {
                                rmMatches.forEach { m ->
                                    vmFiles.remove(m.groupValues[1])
                                }
                                singleUploadMatches.forEach { m ->
                                    val contentStr = String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                                    val p = m.groupValues[2]
                                    vmFiles[p] = contentStr
                                }
                                events.add("SYNC_SINGLE:${singleUploadMatches.size}_DEL:${rmMatches.size}")
                                JSONObject().put("exitCode", 0).put("result", "ok").toString()
                            }
                            cmd.contains("__ADAM_VM_OK__") -> {
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_VM_OK__\n").toString()
                            }
                            unquoted.contains("git clone") -> {
                                vmFiles.clear()
                                vmFiles.putAll(clonedRepoFiles)
                                events.add("GIT_CLONE")
                                JSONObject().put("exitCode", 0).put("result", "Cloned ${vmFiles.size} files").toString()
                            }
                            unquoted.contains("find \$HOME/adam-app") -> {
                                val out = vmFiles.keys.sorted().joinToString("\n")
                                JSONObject().put("exitCode", 0).put("result", out).toString()
                            }
                            decoded.contains("__ADAM_HASHES_START__") -> {
                                val emptyGz = Base64.getEncoder().encodeToString(
                                    ByteArrayOutputStream().apply {
                                        GZIPOutputStream(this).use { it.write("{}".toByteArray()) }
                                    }.toByteArray(),
                                )
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_HASHES_START__\n$emptyGz\n__ADAM_HASHES_END__").toString()
                            }
                            decoded.contains("__ADAM_PULL_GZ__") || unquoted.contains("adam_pull") || unquoted.contains("__ADAM_PULL_GZ__") -> {
                                val payloadJson = JSONObject().apply {
                                    vmFiles.forEach { (k, v) ->
                                        put(k, Base64.getEncoder().encodeToString(v.toByteArray(StandardCharsets.UTF_8)))
                                    }
                                }.toString()
                                val gzB64 = Base64.getEncoder().encodeToString(
                                    ByteArrayOutputStream().apply {
                                        GZIPOutputStream(this).use { it.write(payloadJson.toByteArray(StandardCharsets.UTF_8)) }
                                    }.toByteArray(),
                                )
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_PULL_GZ__\n$gzB64").toString()
                            }
                            cmd.contains("__ADAM_VERIFY_BUILD_OK__") -> {
                                events.add("VM_VERIFY_BUILD")
                                JSONObject().put("exitCode", 0).put("result", "build ok\n__ADAM_VERIFY_BUILD_OK__\n").toString()
                            }
                            else -> {
                                JSONObject().put("exitCode", 0).put("result", "ok").toString()
                            }
                        }
                    }
                    else -> """{}"""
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
    }

    @Test
    fun writeThrough_writeFilesPatchAndDeleteTools_syncImmediatelyToVmAndUpdateTree() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>()
        val events = mutableListOf<String>()
        val mockHttp = createMockVmHttp(sandboxId = "sb-wt-1", vmFiles = vmFiles, events = events)

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        val settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api")
        var currentWs = VirtualWorkspace(projectId = "proj-wt")

        // 1. workspace_write_files auto-provisions sandbox and writes straight to VM
        val writeRes = engine.executeAgentTool(
            name = "workspace_write_files",
            args = JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "package.json").put("content", """{"name":"wt-app","dependencies":{"react":"^18.3.1"}}"""))
                    .put(JSONObject().put("path", "index.html").put("content", "<!doctype html><html><body><div id='root'></div></body></html>"))
                    .put(JSONObject().put("path", "src/App.tsx").put("content", "export default function App(){return <h1>V1</h1>;}"))
                    .put(JSONObject().put("path", "src/Unused.tsx").put("content", "export const Unused = 1;")),
            ),
            workspace = currentWs,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "buat app",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue("workspace_write_files should succeed: ${writeRes.json}", writeRes.ok)
        assertTrue(writeRes.json.getBoolean("vmSynced"))
        assertEquals("sb-wt-1", currentWs.daytonaSandboxId)
        assertTrue(currentWs.vmBacked)
        assertEquals("export default function App(){return <h1>V1</h1>;}", vmFiles["src/App.tsx"])
        assertTrue(vmFiles.containsKey("src/Unused.tsx"))
        assertTrue(currentWs.vmFileTree.contains("src/App.tsx"))

        // 2. workspace_patch_file writes delta immediately to VM
        val patchRes = engine.executeAgentTool(
            name = "workspace_patch_file",
            args = JSONObject()
                .put("path", "src/App.tsx")
                .put("search", "<h1>V1</h1>")
                .put("replace", "<h1>V2</h1>"),
            workspace = currentWs,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "update heading",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(patchRes.ok)
        assertTrue(patchRes.json.getBoolean("vmSynced"))
        assertTrue(vmFiles["src/App.tsx"].orEmpty().contains("<h1>V2</h1>"))

        // 3. workspace_delete_file deletes file on VM and updates vmFileTree
        val deleteRes = engine.executeAgentTool(
            name = "workspace_delete_file",
            args = JSONObject().put("path", "src/Unused.tsx"),
            workspace = currentWs,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "hapus Unused",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(deleteRes.ok)
        assertTrue(deleteRes.json.getBoolean("vmSynced"))
        assertFalse("src/Unused.tsx must be deleted on VM", vmFiles.containsKey("src/Unused.tsx"))
        assertFalse("src/Unused.tsx must be removed from vmFileTree", currentWs.vmFileTree.contains("src/Unused.tsx"))
        assertTrue("deletedPaths should be cleared after VM sync", currentWs.deletedPaths.isEmpty())
    }

    @Test
    fun writeThrough_whenDaytonaOffline_preservesLocalWorkspaceEditAndClearsSyncCache() = runBlocking {
        val failingHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("""{"message":"Daytona down"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val daytonaClient = DaytonaClient(failingHttp)
        daytonaClient.markSyncedFiles("sb-offline", "proj-off", listOf("src/Old.tsx" to "old"))

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, failingHttp),
            gitHubClient = GitHubClient(failingHttp),
            daytonaClient = daytonaClient,
            streamClient = failingHttp,
            quickClient = failingHttp,
        )

        var currentWs = VirtualWorkspace(
            projectId = "proj-off",
            daytonaSandboxId = "sb-offline",
            vmBacked = true,
            files = linkedMapOf("src/Old.tsx" to WorkspaceFile("src/Old.tsx", "old", "tsx")),
        )

        val res = engine.executeAgentTool(
            name = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/NewFile.tsx")
                .put("content", "export const NewFile = () => <div>Saved locally</div>;"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "buat file baru",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue("Local workspace write must remain ok even if VM sync fails", res.ok)
        assertFalse(res.json.getBoolean("vmSynced"))
        assertTrue(res.json.optString("vmSyncWarning").isNotBlank())
        assertTrue(currentWs.files.containsKey("src/NewFile.tsx"))
        assertFalse("vmBacked must drop to false until VM catches up", currentWs.vmBacked)
        assertFalse("Stale syncedFileHashes must be invalidated after write-through failure", daytonaClient.syncedFileHashes.containsKey("sb-offline"))
    }

    @Test
    fun workspaceRollback_syncsRolledBackFilesFullToVm() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>()
        val mockHttp = createMockVmHttp(sandboxId = "sb-rb", vmFiles = vmFiles)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        val store = WorkspaceCheckpointStore()
        var ws = VirtualWorkspace(
            projectId = "proj-rb",
            daytonaSandboxId = "sb-rb",
            vmBacked = true,
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"rb"}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <p>Clean</p>}", "tsx"),
            ),
        )
        store.saveCheckpoint("clean-v1", ws, autoCreated = false)

        // Mutate file
        ws = ws.copy(
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"rb"}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <p>Broken</p>}", "tsx"),
            ),
        )
        vmFiles["src/App.tsx"] = "export default function App(){return <p>Broken</p>}"

        val res = engine.executeAgentTool(
            name = "workspace_rollback",
            args = JSONObject().put("target", "clean-v1"),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "rollback",
            isResumeTurn = false,
            explicitResetRequested = false,
            checkpointStore = store,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue("workspace_rollback should succeed: ${res.json}", res.ok)
        assertTrue(res.json.getBoolean("vmSynced"))
        assertTrue(ws.vmBacked)
        assertTrue(vmFiles["src/App.tsx"].orEmpty().contains("Clean"))
    }

    @Test
    fun runChatStream_emergentFromScratchWithDaytona_autoProvisionsSandboxBeforeRound0AndWritesThrough() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>()
        val eventOrder = mutableListOf<String>()
        val sseResponses = listOf(
            sseToolTurn(
                "workspace_write_files",
                JSONObject().put(
                    "files",
                    JSONArray()
                        .put(JSONObject().put("path", "package.json").put("content", """{"name":"coffee-shop","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1"}}"""))
                        .put(JSONObject().put("path", "index.html").put("content", "<!doctype html><html lang='id'><head><meta name='description' content='Coffee Shop'></head><body><div id='root'></div></body></html>"))
                        .put(JSONObject().put("path", "src/App.tsx").put("content", "export default function App(){return <main><h1>Kopi Nusantara</h1></main>;}")),
                ),
            ),
            sseToolTurn("workspace_verify_project", JSONObject()),
            sseTextTurn("Website Kopi Nusantara siap dan sudah tersinkron di Daytona VM."),
        )
        var geminiRound = 0

        val combinedHttp = createMockVmHttp(
            sandboxId = "sb-fresh-vm",
            vmFiles = vmFiles,
            events = eventOrder,
        ) { _, _ ->
            eventOrder.add("GEMINI_ROUND_$geminiRound")
            val bodyStr = sseResponses.getOrElse(geminiRound) { sseTextTurn("Selesai.") }
            geminiRound += 1
            bodyStr
        }

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, combinedHttp),
            gitHubClient = GitHubClient(combinedHttp),
            daytonaClient = DaytonaClient(combinedHttp),
            streamClient = combinedHttp,
            quickClient = combinedHttp,
        )

        var latestWs: VirtualWorkspace? = null
        var finished = false
        var errorMsg: String? = null

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buatkan website landing page kopi modern")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "proj-scratch"),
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
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) { errorMsg = message }
            },
        )

        assertNull("Unexpected error: $errorMsg", errorMsg)
        assertTrue(finished)
        val createSandboxIdx = eventOrder.indexOf("POST:/api/sandbox")
        val firstGeminiIdx = eventOrder.indexOf("GEMINI_ROUND_0")
        assertTrue("Sandbox must be created BEFORE Gemini Round 0: $eventOrder", createSandboxIdx in 0 until firstGeminiIdx)
        assertEquals("sb-fresh-vm", latestWs?.daytonaSandboxId)
        assertTrue(latestWs?.vmBacked == true)
        assertTrue(vmFiles.containsKey("src/App.tsx"))
        assertTrue(eventOrder.contains("VM_VERIFY_BUILD"))
    }

    @Test
    fun runChatStream_emergentWithConnectedGitHub_autoClonesIntoVmBeforeRound0() = runBlocking {
        val clonedRepo = mapOf(
            "package.json" to """{"name":"shop-web","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1"}}""",
            "index.html" to "<!doctype html><html><body><div id='root'></div></body></html>",
            "src/Checkout.tsx" to "export function Checkout(){ return <div>Total: Rp 50.000</div>; }",
        )
        val vmFiles = ConcurrentHashMap<String, String>()
        val eventOrder = mutableListOf<String>()
        val capturedPayloads = mutableListOf<String>()

        val combinedHttp = createMockVmHttp(
            sandboxId = "sb-gh-preturn",
            vmFiles = vmFiles,
            events = eventOrder,
            clonedRepoFiles = clonedRepo,
        ) { _, bodyJson ->
            capturedPayloads.add(bodyJson)
            eventOrder.add("GEMINI_ROUND")
            sseTextTurn("Checkout.tsx sudah tersedia dan terverifikasi.")
        }

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, combinedHttp),
            gitHubClient = GitHubClient(combinedHttp),
            daytonaClient = DaytonaClient(combinedHttp),
            streamClient = combinedHttp,
            quickClient = combinedHttp,
        )

        var latestWs: VirtualWorkspace? = null
        val toolTraces = mutableListOf<ToolTraceItem>()
        var finished = false

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Cek komponen Checkout di repo ini")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "proj-gh-auto"),
            githubProject = GitHubProjectContext(
                owner = "acme",
                repo = "shop-web",
                branch = "main",
                totalFiles = 3,
                treePaths = listOf("package.json", "index.html", "src/Checkout.tsx"),
            ),
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) { toolTraces.add(event) }
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        assertTrue(finished)
        val cloneIdx = eventOrder.indexOf("GIT_CLONE")
        val geminiIdx = eventOrder.indexOf("GEMINI_ROUND")
        assertTrue("GitHub repo must be cloned into VM BEFORE Gemini Round 0: $eventOrder", cloneIdx in 0 until geminiIdx)
        assertTrue(toolTraces.any { it.name == "sandbox_clone_github" && it.status == "done" })
        assertTrue(latestWs?.vmBacked == true)
        assertTrue(latestWs?.files?.containsKey("src/Checkout.tsx") == true)
        assertTrue(
            "Round 0 Gemini payload should already know Checkout.tsx is in workspace",
            capturedPayloads.firstOrNull().orEmpty().contains("src/Checkout.tsx"),
        )
    }

    @Test
    fun runChatStream_pureQuestionTurnWithEmptyWorkspace_doesNotProvisionSandboxWastefully() = runBlocking {
        val eventOrder = mutableListOf<String>()
        val combinedHttp = createMockVmHttp(
            sandboxId = "sb-never",
            events = eventOrder,
        ) { _, _ ->
            eventOrder.add("GEMINI_ROUND")
            sseTextTurn("React Server Components adalah komponen yang dirender di server.")
        }

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, combinedHttp),
            gitHubClient = GitHubClient(combinedHttp),
            daytonaClient = DaytonaClient(combinedHttp),
            streamClient = combinedHttp,
            quickClient = combinedHttp,
        )

        var finished = false
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Apa itu React Server Components?")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(projectId = "proj-qa"),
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
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        assertTrue(finished)
        assertFalse("Pure Q&A turn should not spin up a Daytona sandbox", eventOrder.contains("POST:/api/sandbox"))
    }

    @Test
    fun isReadOnlySandboxCommand_distinguishesReadOnlyInspectionFromMutatingCommands() {
        assertTrue(isReadOnlySandboxCommand("ls -la"))
        assertTrue(isReadOnlySandboxCommand("git status"))
        assertTrue(isReadOnlySandboxCommand("cat package.json"))
        assertTrue(isReadOnlySandboxCommand("ps aux | grep vite"))

        assertFalse(isReadOnlySandboxCommand("npm install axios"))
        assertFalse(isReadOnlySandboxCommand("touch src/helper.ts"))
        assertFalse(isReadOnlySandboxCommand("rm -f src/old.ts"))
        assertFalse(isReadOnlySandboxCommand("mkdir -p src/hooks"))
        assertFalse(isReadOnlySandboxCommand("echo 'hello' > src/note.txt"))
    }
}
