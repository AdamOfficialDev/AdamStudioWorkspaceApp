package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.WorkspaceRuntimeTopology
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.executeAgentTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class DaytonaHostingAndControlTest {

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun detectWorkspaceTopology_classifiesAllStacksIncludingFullstackWithoutConcurrentlyAndPolyglot() {
        val staticSpec = detectWorkspaceTopology(
            listOf("index.html" to "<h1>Hi</h1>"),
        )
        assertEquals(WorkspaceRuntimeTopology.STATIC, staticSpec.topology)
        assertFalse(staticSpec.hasBackend)

        val viteSpaSpec = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"spa","dependencies":{"react":"^18.3.1"},"devDependencies":{"vite":"^5.4.0"}}""",
                "src/App.tsx" to "export default function App(){return null}",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.VITE_SPA, viteSpaSpec.topology)
        assertFalse(viteSpaSpec.hasBackend)

        // Key regression: Vite + Express WITHOUT `concurrently` must be detected as FULLSTACK_VITE_EXPRESS
        val fullstackNoConcurrently = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"fs","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
                "server/index.ts" to "import express from 'express'; const app = express(); app.listen(3001);",
                "src/App.tsx" to "export default function App(){return null}",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS, fullstackNoConcurrently.topology)
        assertTrue(fullstackNoConcurrently.hasFrontend)
        assertTrue(fullstackNoConcurrently.hasBackend)
        assertEquals("server/index.ts", fullstackNoConcurrently.backendEntry)

        val multiNode = detectWorkspaceTopology(
            listOf(
                "frontend/package.json" to """{"name":"fe","dependencies":{"vite":"^5.4.0","react":"^18.3.1"}}""",
                "frontend/index.html" to "<div id='root'></div>",
                "backend/package.json" to """{"name":"be","main":"src/index.ts","dependencies":{"express":"^4.21.0"}}""",
                "backend/src/index.ts" to "console.log('api');",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK, multiNode.topology)
        assertEquals("frontend", multiNode.frontendDir)
        assertEquals("backend", multiNode.backendDir)
        assertFalse(multiNode.isPolyglotPythonBackend)
        assertEquals("src/index.ts", multiNode.backendEntry)

        val multiPython = detectWorkspaceTopology(
            listOf(
                "frontend/package.json" to """{"name":"fe","dependencies":{"vite":"^5.4.0","react":"^18.3.1"}}""",
                "backend/requirements.txt" to "fastapi\nuvicorn\n",
                "backend/app/main.py" to "from fastapi import FastAPI\napp = FastAPI()",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK, multiPython.topology)
        assertTrue(multiPython.isPolyglotPythonBackend)
        assertEquals("app.main:app", multiPython.backendEntry)

        val pyRoot = detectWorkspaceTopology(
            listOf(
                "requirements.txt" to "fastapi\nuvicorn\n",
                "app/main.py" to "from fastapi import FastAPI\napp = FastAPI()",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.PYTHON_FASTAPI, pyRoot.topology)
        assertEquals("app.main:app", pyRoot.backendEntry)

        val nextSpec = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"dependencies":{"next":"15.0.0","react":"19.0.0"}}""",
                "app/api/health/route.ts" to "export async function GET(){}",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.NEXTJS, nextSpec.topology)
        assertTrue(nextSpec.hasBackend)

        val astroSpec = detectWorkspaceTopology(
            listOf("package.json" to """{"dependencies":{"astro":"^5.0.0","@astrojs/node":"^9.0.0"}}"""),
        )
        assertEquals(WorkspaceRuntimeTopology.ASTRO, astroSpec.topology)
        assertTrue(astroSpec.hasBackend)

        val nodeApiSpec = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"dependencies":{"fastify":"^5.0.0"}}""",
                "server.js" to "console.log('fastify');",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.NODE_API, nodeApiSpec.topology)
        assertFalse(nodeApiSpec.hasFrontend)
        assertTrue(nodeApiSpec.hasBackend)
    }

    @Test
    fun createCustomSandbox_preservesNeverDeleteAndFallsBackWhenResourceSpecRejected() = runBlocking {
        val createBodies = mutableListOf<String>()
        var postCount = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/api/sandbox" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        createBodies.add(buf.readUtf8())
                        postCount += 1
                        if (postCount == 1) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(400)
                                .message("Bad Request")
                                .body("""{"message":"custom cpu/memory not allowed on snapshot"}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""{"id":"sb-custom-1","state":"started"}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-custom-1" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"sb-custom-1","state":"started"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val client = DaytonaClient(mockHttp)
        val res = client.createCustomSandbox(
            request = DaytonaCreateSandboxRequest(
                name = "adam-prod-vm",
                snapshot = "daytona-large",
                language = "typescript",
                isPublic = true,
                autoStopInterval = 0,
                autoArchiveInterval = 1440,
                autoDeleteInterval = -1,
                cpu = 4,
                memory = 8,
                disk = 40,
            ),
            projectId = "proj-custom",
            apiKey = "daytona_key",
            apiUrl = "https://mock.daytona.local/api",
        )

        assertTrue(res.isSuccess)
        assertEquals("sb-custom-1", res.getOrNull())
        assertEquals(2, createBodies.size)
        val firstPayload = JSONObject(createBodies[0])
        assertEquals("adam-prod-vm", firstPayload.getString("name"))
        assertEquals("daytona-large", firstPayload.getString("snapshot"))
        assertEquals(0, firstPayload.getInt("autoStopInterval"))
        assertEquals(1440, firstPayload.getInt("autoArchiveInterval"))
        assertEquals(-1, firstPayload.getInt("autoDeleteInterval"))
        assertTrue(firstPayload.getBoolean("public"))
        assertEquals(4, firstPayload.getInt("cpu"))

        // Fallback candidate must drop cpu/memory/disk while still preserving autoStop=0 & autoDelete=-1
        val secondPayload = JSONObject(createBodies[1])
        assertFalse(secondPayload.has("cpu"))
        assertEquals(0, secondPayload.getInt("autoStopInterval"))
        assertEquals(-1, secondPayload.getInt("autoDeleteInterval"))
    }

    @Test
    fun lifecycleControlsAndSignedUrl_hitExactEndpointsAndPreserveNegativeAutoDelete() = runBlocking {
        val calls = mutableListOf<String>()
        var signedReturns404 = false

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                calls.add("${req.method} $path")
                val (code, body) = when {
                    req.method == "GET" && path == "/api/sandbox/sb-life" -> 200 to """
                        {"id":"sb-life","name":"prod-vm","state":"started","public":true,"autoStopInterval":0,"autoArchiveInterval":1440,"autoDeleteInterval":-1,"cpu":2,"memory":4,"disk":20}
                    """.trimIndent()
                    req.method == "POST" && path == "/api/sandbox/sb-life/ports/5173/signed-preview-url" -> {
                        if (signedReturns404) {
                            404 to """{"message":"not found"}"""
                        } else {
                            200 to """{"url":"https://5173-sb-life.daytona.app?token=signed123","token":"signed123"}"""
                        }
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-life/ports/5173/preview-url" ->
                        200 to """{"url":"https://5173-sb-life.daytona.app","token":"fallbackTok"}"""
                    else -> 200 to """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = DaytonaClient(mockHttp)
        val summary = client.getSandboxSummary("sb-life", "k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals("prod-vm", summary.name)
        assertTrue(summary.isPublic)
        assertEquals(0, summary.autoStopInterval)
        assertEquals(1440, summary.autoArchiveInterval)
        assertEquals(-1, summary.autoDeleteInterval)

        assertTrue(client.setAutoStopInterval("sb-life", 0, "k", "https://mock.daytona.local/api").isSuccess)
        assertTrue(client.setAutoArchiveInterval("sb-life", 1440, "k", "https://mock.daytona.local/api").isSuccess)
        assertTrue(client.setAutoDeleteInterval("sb-life", -99, "k", "https://mock.daytona.local/api").isSuccess)
        assertTrue(client.setSandboxPublic("sb-life", false, "k", "https://mock.daytona.local/api").isSuccess)
        assertTrue(client.archiveSandbox("sb-life", "k", "https://mock.daytona.local/api"))

        assertTrue(calls.contains("POST /api/sandbox/sb-life/autostop/0"))
        assertTrue(calls.contains("POST /api/sandbox/sb-life/autoarchive/1440"))
        assertTrue(calls.contains("POST /api/sandbox/sb-life/autodelete/-1"))
        assertTrue(calls.contains("POST /api/sandbox/sb-life/public/false"))
        assertTrue(calls.contains("POST /api/sandbox/sb-life/archive"))

        val signed1 = client.getSignedPreviewUrl("sb-life", 5173, 3600, "k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals("https://5173-sb-life.daytona.app?token=signed123", signed1.first)
        assertEquals("signed123", signed1.second)

        signedReturns404 = true
        val signedFallback = client.getSignedPreviewUrl("sb-life", 5173, 3600, "k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals("https://5173-sb-life.daytona.app", signedFallback.first)
        assertEquals("fallbackTok", signedFallback.second)
    }

    @Test
    fun deployProductionHost_installsBuildsConfiguresAlwaysOnSupervisorAndTunnel() = runBlocking {
        val endpointHits = mutableListOf<String>()
        val execCommands = mutableListOf<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                endpointHits.add("${req.method} $path")
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-prod" ->
                        """{"id":"sb-prod","state":"started","public":true,"autoStopInterval":0}"""
                    req.method == "GET" && path == "/api/sandbox/sb-prod/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-prod"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-prod/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-prod.daytona.app","token":"pubTok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        execCommands.add(cmd)
                        val resultText = when {
                            cmd.contains("start-host.sh") && cmd.contains("proxy.mjs") ->
                                "__ADAM_HOST_READY__=1\n__ADAM_SUP_PID__=4242\n__ADAM_PORTS__=3001,5173\n"
                            cmd.contains("cloudflared tunnel") ->
                                "__ADAM_TUNNEL_URL__=https://adam-prod-demo.trycloudflare.com\n"
                            cmd.contains("HOSTMODE=") ->
                                """
                                NODE=v22.12.0
                                NPM=10.9.0
                                PY=3.12.2
                                GIT=2.43.0
                                LOAD=0.15 0.12 0.10
                                MEM=512:4096
                                DISK=18%|3.2G/20G
                                DEVPID=4242
                                DEVALIVE=1
                                HOSTMODE=production
                                SUPALIVE=1
                                SUPPID=4242
                                HOSTRESTARTS=1
                                TUNNELURL=https://adam-prod-demo.trycloudflare.com
                                PORTS=3001,5173
                                FCOUNT=14
                                GBRANCH=main
                                GDIRTY=0
                                """.trimIndent()
                            else -> "ok"
                        }
                        JSONObject().put("exitCode", 0).put("result", resultText).toString()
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
        val fullstackFiles = listOf(
            "package.json" to """{"name":"fs-app","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
            "server/index.js" to "import express from 'express'; express().listen(3001);",
            "index.html" to "<div id='root'></div>",
            "src/App.tsx" to "export default function App(){return null}",
        )

        val status = client.deployProductionHost(
            sandboxId = "sb-prod",
            projectId = "proj-1",
            files = fullstackFiles,
            port = 5173,
            alwaysOn = true,
            makePublic = true,
            startTunnel = true,
            apiKey = "daytona_key",
            apiUrl = "https://mock.daytona.local/api",
        )

        assertTrue(status.ok)
        assertEquals("production", status.mode)
        assertTrue(status.alwaysOnEnabled)
        assertTrue(status.isPublic)
        assertTrue(status.supervisorAlive)
        assertEquals("4242", status.pid)
        assertEquals(listOf(3001, 5173), status.listeningPorts)
        assertEquals("https://5173-sb-prod.daytona.app", status.hostingUrl)
        assertEquals("https://adam-prod-demo.trycloudflare.com", status.tunnelUrl)
        assertTrue(endpointHits.contains("POST /api/sandbox/sb-prod/autostop/0"))
        assertTrue(endpointHits.contains("POST /api/sandbox/sb-prod/public/true"))

        // Verify .adam-host/proxy.mjs & supervisor scripts were uploaded
        val deployCmd = execCommands.firstOrNull { it.contains("proxy.mjs") && it.contains("supervisor.sh") }
        assertTrue("Expected supervisor + proxy deploy command", deployCmd != null)
        val unquotedDeploy = deployCmd!!.replace("'\\''", "'")
        val b64Regex = Regex("""printf '%s' '([A-Za-z0-9+/=]+)' \| base64 -d > ".*proxy\.mjs"""")
        val m = b64Regex.find(unquotedDeploy)
        assertTrue("Expected proxy.mjs base64 upload inside deploy command", m != null)
        val decodedProxy = String(Base64.getDecoder().decode(m!!.groupValues[1]))
        assertTrue(decodedProxy.contains("isApiPath"))
        assertTrue(decodedProxy.contains("server.on('upgrade'"))

        // Verify inspectVmTelemetry parses hosting supervisor + lifecycle fields
        val telemetry = client.inspectVmTelemetry("sb-prod", apiKey = "daytona_key", apiUrl = "https://mock.daytona.local/api").getOrThrow()
        assertEquals("production", telemetry.hostingMode)
        assertTrue(telemetry.hostingSupervisorAlive)
        assertEquals(1, telemetry.hostingRestartCount)
        assertEquals("https://adam-prod-demo.trycloudflare.com", telemetry.hostingTunnelUrl)
        assertEquals(0, telemetry.autoStopInterval)
        assertTrue(telemetry.isPublic)
    }

    @Test
    fun agentTool_sandboxStartPreview_supportsProductionHostingParametersAndUpdatesWorkspace() = runBlocking {
        val daytonaDecls = buildDaytonaDeclarations()
        val previewSchema = (0 until daytonaDecls.size)
            .map { daytonaDecls[it] }
            .first { it.getString("name") == "sandbox_start_preview" }
        val props = previewSchema.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("mode"))
        assertTrue(props.has("alwaysOn"))
        assertTrue(props.has("makePublic"))
        assertTrue(props.has("startTunnel"))

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-agent" ->
                        """{"id":"sb-agent","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-agent/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-agent"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-agent/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-agent.daytona.app","token":"agTok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val txt = when {
                            cmd.contains("start-host.sh") -> "__ADAM_HOST_READY__=1\n__ADAM_SUP_PID__=777\n__ADAM_PORTS__=5173\n"
                            cmd.contains("cloudflared tunnel") -> "__ADAM_TUNNEL_URL__=https://agent-live.trycloudflare.com\n"
                            else -> "ok"
                        }
                        JSONObject().put("exitCode", 0).put("result", txt).toString()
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

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        var updatedWs: VirtualWorkspace? = null
        val ws = VirtualWorkspace(
            projectId = "p-agent",
            daytonaSandboxId = "sb-agent",
            files = linkedMapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"app","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1"},"devDependencies":{"vite":"^5.4.0"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile("index.html", "<div id='root'></div>", "html"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return null}", "tsx"),
            ),
        )

        val res = engine.executeAgentTool(
            name = "sandbox_start_preview",
            args = JSONObject()
                .put("port", 5173)
                .put("mode", "production")
                .put("alwaysOn", true)
                .put("makePublic", true)
                .put("startTunnel", true),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-agent"),
            latestUserPrompt = "host project gw secara production always-on",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { updatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(res.ok)
        assertEquals("production", res.json.getString("mode"))
        assertEquals("https://5173-sb-agent.daytona.app", res.json.getString("hostingUrl"))
        assertEquals("https://agent-live.trycloudflare.com", res.json.getString("tunnelUrl"))
        assertTrue(res.json.getBoolean("alwaysOn"))
        assertTrue(res.json.getBoolean("supervisorAlive"))
        assertEquals("production", updatedWs?.hostingMode)
        assertEquals(true, updatedWs?.hostingAlwaysOn)
        assertEquals(true, updatedWs?.hostingPublic)
        assertEquals("https://agent-live.trycloudflare.com", updatedWs?.hostingTunnelUrl)
    }

    @Test
    fun restartSandboxAndResumeHosting_and_fullstackDevWithoutConcurrently_workCorrectly() = runBlocking {
        val calls = mutableListOf<String>()
        val executed = mutableListOf<String>()
        var sandboxState = "started"

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                calls.add("${req.method} $path")
                val body = when {
                    req.method == "POST" && path == "/api/sandbox/sb-fs/stop" -> {
                        sandboxState = "stopped"
                        """{"ok":true}"""
                    }
                    req.method == "POST" && path == "/api/sandbox/sb-fs/start" -> {
                        sandboxState = "started"
                        """{"ok":true}"""
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-fs" ->
                        """{"id":"sb-fs","state":"$sandboxState"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-fs/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-fs"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-fs/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-fs.daytona.app","token":"tok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        executed.add(cmd)
                        val out = when {
                            cmd.contains("start-host.sh") && cmd.contains("__RESUMED__") -> "__RESUMED__\n"
                            cmd.contains("/tmp/adam-dev.pid") -> "__READY__=1\n"
                            else -> "ok"
                        }
                        JSONObject().put("exitCode", 0).put("result", out).toString()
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
        val resumed = client.restartSandboxAndResumeHosting("sb-fs", 5173, "k", "https://mock.daytona.local/api").getOrThrow()
        assertTrue("Restart must auto-resume .adam-host production service", resumed)
        assertTrue(calls.contains("POST /api/sandbox/sb-fs/stop"))
        assertTrue(calls.contains("POST /api/sandbox/sb-fs/start"))

        val devOut = client.deployAndPreview(
            sandboxId = "sb-fs",
            projectId = "proj-fs",
            files = listOf(
                "package.json" to """{"name":"fs-dev","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
                "server/index.js" to "import express from 'express'; express().listen(3001);",
                "index.html" to "<div id='root'></div>",
                "src/App.tsx" to "export default function App(){return null}",
            ),
            port = 5173,
            preferBundle = true,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(devOut.ok)
        val devLaunchCmd = executed.lastOrNull { it.contains("/tmp/adam-dev.log") } ?: ""
        assertTrue("Non-concurrently fullstack dev must launch backend + frontend together", devLaunchCmd.contains("BE_PID") && devLaunchCmd.contains("server/index.js") && devLaunchCmd.contains("VITE_API_URL=http://127.0.0.1:3001"))
        assertTrue("feDevCmd must export env vars before `if` keyword", devLaunchCmd.contains("export API_PORT=3001 VITE_API_URL=http://127.0.0.1:3001 && if "))
        assertFalse("Fullstack dev must NOT misclassify as SPA vite preview", devLaunchCmd.contains("vitePreviewNodeRunner"))
        // Validate actual outer script syntax with `bash -n` on Linux/macOS host
        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val outerInner = devLaunchCmd.removePrefix("bash -lc '").removeSuffix("'").replace("'\\''", "'")
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(outerInner) }
            val bashOut = proc.inputStream.bufferedReader().readText()
            assertEquals("Generated startCmd must have valid bash syntax: $bashOut", 0, proc.waitFor())

            val innerMarker = "nohup bash -lc '"
            val innerStart = outerInner.indexOf(innerMarker)
            assertTrue("Expected inner bash -lc invocation", innerStart >= 0)
            val innerEnd = outerInner.indexOf("' > /tmp/adam-dev.log", innerStart + innerMarker.length)
            assertTrue("Expected inner bash -lc end", innerEnd > innerStart)
            val runExpr = outerInner.substring(innerStart + innerMarker.length, innerEnd).replace("'\\''", "'")
            val innerProc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            innerProc.outputStream.bufferedWriter().use { it.write(runExpr) }
            val innerOut = innerProc.inputStream.bufferedReader().readText()
            assertEquals("Inner runExpr must have valid bash syntax: $innerOut", 0, innerProc.waitFor())
        }
    }

    @Test
    fun virtualWorkspace_decodesLegacyJsonWithoutHostingFieldsAndPreservesNewFields() {
        val legacyJson = """{"projectId":"p1","activePath":"index.html","entryPath":"index.html","selectedPort":5173}"""
        val decoded = jsonCodec.decodeFromString(VirtualWorkspace.serializer(), legacyJson)
        assertEquals("dev", decoded.hostingMode)
        assertFalse(decoded.hostingAlwaysOn)
        assertTrue(decoded.hostingPublic)
        assertNull(decoded.hostingTunnelUrl)

        val prodWs = decoded.copy(
            hostingMode = "production",
            hostingAlwaysOn = true,
            hostingPublic = false,
            hostingTunnelUrl = "https://demo.trycloudflare.com",
        )
        val roundTrip = jsonCodec.decodeFromString(
            VirtualWorkspace.serializer(),
            jsonCodec.encodeToString(VirtualWorkspace.serializer(), prodWs),
        )
        assertEquals("production", roundTrip.hostingMode)
        assertTrue(roundTrip.hostingAlwaysOn)
        assertFalse(roundTrip.hostingPublic)
        assertEquals("https://demo.trycloudflare.com", roundTrip.hostingTunnelUrl)
    }
}
