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
import com.adamstudio.workspace.data.remote.buildSafeEnvLoaderSnippet
import com.adamstudio.workspace.data.remote.buildStartQuickTunnelShellScript
import com.adamstudio.workspace.data.remote.detectPreferredBackendPort
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.sanitizeExternalTunnelUrl
import com.adamstudio.workspace.data.remote.sanitizeQuickTunnelUrl
import com.adamstudio.workspace.domain.WorkspaceEngine
import java.io.File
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
        val serverSchema = (0 until daytonaDecls.size)
            .map { daytonaDecls[it] }
            .first { it.getString("name") == "sandbox_server" }
        val props = serverSchema.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("action"))
        val actionEnums = props.getJSONObject("action").getJSONArray("enum").toString()
        assertTrue(actionEnums.contains("start_dev"))
        assertTrue(actionEnums.contains("start_production"))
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
        assertTrue("Non-concurrently fullstack dev must launch backend + frontend together", devLaunchCmd.contains("BE_PID") && devLaunchCmd.contains("server/index.js") && devLaunchCmd.contains("API_PORT=3001 BACKEND_PORT=3001"))
        assertTrue("feDevCmd must export env vars before `if` keyword", devLaunchCmd.contains("export API_PORT=3001 BACKEND_PORT=3001 && if "))
        assertFalse("Dev must NOT bake 127.0.0.1 into client VITE_API_URL", devLaunchCmd.contains("VITE_API_URL=http://127.0.0.1"))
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

    @Test
    fun deployProductionHost_emitsForwardedHeadersBackoffCircuitBreakerAndStopHostingWorks() = runBlocking {
        val execCommands = mutableListOf<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-hardened" ->
                        """{"id":"sb-hardened","state":"started","public":true,"autoStopInterval":0}"""
                    req.method == "GET" && path == "/api/sandbox/sb-hardened/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-hardened"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-hardened/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-hardened.daytona.app","token":"tok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        execCommands.add(cmd)
                        val txt = when {
                            cmd.contains("start-host.sh") && cmd.contains("proxy.mjs") ->
                                "__ADAM_HOST_READY__=1\n__ADAM_SUP_PID__=5150\n__ADAM_PORTS__=3001,5173\n"
                            cmd.contains("__ADAM_HOST_STOPPED__=1") ->
                                "__ADAM_HOST_STOPPED__=1\n"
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

        val client = DaytonaClient(mockHttp)
        val fullstackFiles = listOf(
            "package.json" to """{"name":"fs-app","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
            "server/index.js" to "import express from 'express'; express().listen(3001);",
            "index.html" to "<div id='root'></div>",
            "src/App.tsx" to "export default function App(){return null}",
        )

        val status = client.deployProductionHost(
            sandboxId = "sb-hardened",
            projectId = "proj-h",
            files = fullstackFiles,
            port = 5173,
            alwaysOn = true,
            makePublic = true,
            startTunnel = false,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(status.ok)

        val deployCmd = execCommands.first { it.contains("proxy.mjs") && it.contains("supervisor.sh") }
            .replace("'\\''", "'")

        fun decodeB64File(filename: String): String {
            val regex = Regex("""printf '%s' '([A-Za-z0-9+/=]+)' \| base64 -d > ".*${Regex.escape(filename)}"""")
            val m = regex.find(deployCmd)
            assertTrue("Expected $filename upload in deployCmd", m != null)
            return String(Base64.getDecoder().decode(m!!.groupValues[1]))
        }

        val proxyJs = decodeB64File("proxy.mjs")
        assertTrue(proxyJs.contains("x-forwarded-for"))
        assertTrue(proxyJs.contains("x-forwarded-proto"))
        assertTrue(proxyJs.contains("x-forwarded-host"))
        assertTrue(proxyJs.contains("API_PREFIXES"))
        assertTrue(proxyJs.contains("prefersJsonOnly"))
        assertTrue(proxyJs.contains("ipv6Only: false"))
        assertTrue(proxyJs.contains("Accept-Ranges"))
        assertTrue(proxyJs.contains("Content-Range"))
        assertTrue(proxyJs.contains(".wav"))
        assertTrue(proxyJs.contains(".mp4"))
        assertTrue(proxyJs.contains("/api/remotion-render"))
        assertTrue(proxyJs.contains("/api/remotion-render/status"))
        assertTrue(proxyJs.contains("adam_web_preview_props.json"))

        val supervisorSh = decodeB64File("supervisor.sh")
        assertTrue(supervisorSh.contains("RAPID_CRASHES"))
        assertTrue(supervisorSh.contains("trim_host_log"))
        assertTrue(supervisorSh.contains("Circuit breaker"))

        val runServiceSh = decodeB64File("run-service.sh")
        assertFalse("Fullstack monitor must not use bash-4.3-only wait -n", runServiceSh.contains("wait -n"))
        assertTrue("Frontend proxy must stay alive even if backend crashes", runServiceSh.contains("BE_SUP_PID") && runServiceSh.contains("wait \"\$FE_PID\""))

        val startHostSh = decodeB64File("start-host.sh")
        assertTrue("start-host.sh must include ss port cleanup fallback", startHostSh.contains("ss -tlnp"))
        assertTrue("deployHostCmd must verify post-probe stability", deployCmd.contains("sleep 1.5") && deployCmd.contains("kill -0 \"\$APP_PID\""))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            listOf(
                "run-service.sh" to runServiceSh,
                "supervisor.sh" to supervisorSh,
                "start-host.sh" to startHostSh,
            ).forEach { (name, script) ->
                val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
                proc.outputStream.bufferedWriter().use { it.write(script) }
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("$name must pass bash -n syntax check: $out", 0, proc.waitFor())
            }
        }

        val stopStatus = client.stopHostingService(
            sandboxId = "sb-hardened",
            port = 5173,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(stopStatus.ok)
        assertEquals("stopped", stopStatus.mode)
        assertFalse(stopStatus.supervisorAlive)
    }

    @Test
    fun detectWorkspaceTopology_doesNotMisclassifyViteSpaWithClientApiOrBarrelIndexAsFullstack() {
        val viteWithApiFolderAndBarrel = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"sekohadir-smart-mvp","scripts":{"dev":"vite","build":"tsc -b && vite build","preview":"vite preview"},"dependencies":{"react":"^18.3.1","@supabase/supabase-js":"^2.45.0"},"devDependencies":{"vite":"^5.4.21"}}""",
                "index.html" to "<div id='root'></div>",
                "src/index.ts" to "export * from './types';",
                "api/attendance.ts" to "export async function fetchAttendance() { return []; }",
                "src/App.tsx" to "export default function App(){return null}",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.VITE_SPA, viteWithApiFolderAndBarrel.topology)
        assertFalse(viteWithApiFolderAndBarrel.hasBackend)
        assertNull(viteWithApiFolderAndBarrel.backendEntry)

        val rootViteWithServerPkg = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"root-fe","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.3.1"},"devDependencies":{"vite":"^5.4.21"}}""",
                "index.html" to "<div id='root'></div>",
                "src/App.tsx" to "export default function App(){return null}",
                "server/package.json" to """{"name":"server-be","main":"index.js","dependencies":{"express":"^4.21.0"}}""",
                "server/index.js" to "import express from 'express'; express().listen(3001);",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK, rootViteWithServerPkg.topology)
        assertEquals(".", rootViteWithServerPkg.frontendDir)
        assertEquals("server", rootViteWithServerPkg.backendDir)
        assertEquals("index.js", rootViteWithServerPkg.backendEntry)
    }

    @Test
    fun topologyAndPortDetection_handlesServerSrcHybridMonorepoAndViteProxyPort() {
        val serverSrcSpec = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"app","dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
                "index.html" to "<div id='root'></div>",
                "src/App.tsx" to "export default function App(){return null}",
                "server/src/index.ts" to "import express from 'express'; express().listen(process.env.PORT || 3001);",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS, serverSrcSpec.topology)
        assertEquals("server/src/index.ts", serverSrcSpec.backendEntry)

        val hybridClientPkgWithRootServer = detectWorkspaceTopology(
            listOf(
                "package.json" to """{"name":"root-monorepo","dependencies":{"express":"^4.21.0"}}""",
                "client/package.json" to """{"name":"client","dependencies":{"react":"^18.3.1"},"devDependencies":{"vite":"^5.4.0"}}""",
                "client/index.html" to "<div id='root'></div>",
                "server/src/server.ts" to "import express from 'express'; express().listen(5000);",
            ),
        )
        assertEquals(WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK, hybridClientPkgWithRootServer.topology)
        assertEquals("client", hybridClientPkgWithRootServer.frontendDir)
        assertEquals(".", hybridClientPkgWithRootServer.backendDir)
        assertEquals("server/src/server.ts", hybridClientPkgWithRootServer.backendEntry)

        // Hardcoded .listen(5000) without process.env.PORT must align to 5000
        assertEquals(
            5000,
            detectPreferredBackendPort(
                listOf("server/src/server.ts" to "import express from 'express'; const app = express(); app.listen(5000);"),
                hybridClientPkgWithRootServer,
                frontendPort = 5173,
            ),
        )

        // Vite /api proxy target http://localhost:3000 must align backend port to 3000
        assertEquals(
            3000,
            detectPreferredBackendPort(
                listOf(
                    "server/src/index.ts" to "import express from 'express'; express().listen(process.env.PORT || 3000);",
                    "vite.config.ts" to "export default { server: { proxy: { '/api': { target: 'http://localhost:3000', changeOrigin: true } } } };",
                ),
                serverSrcSpec,
                frontendPort = 5173,
            ),
        )
    }

    @Test
    fun safeEnvLoader_handlesCrlfSpacesCommentsAndSubfolderEnv() {
        val snippet = buildSafeEnvLoaderSnippet(backendDir = "server")
        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val tmpHome = createTempDirCompat("adam-env-test")
            try {
                val appDir = File(tmpHome, "adam-app").apply { mkdirs() }
                File(appDir, ".env").writeText(
                    "# comment\r\nAPP_NAME=Adam Studio App\r\nexport QUOTED=\"hello world\"\r\nSINGLE='abc 123'\r\n",
                )
                File(appDir, "server").mkdirs()
                File(File(appDir, "server"), ".env").writeText("PORT=4500\r\n")

                val script = "#!/usr/bin/env bash\nset -e\n$snippet\nprintf '%s|%s|%s|%s' \"\$APP_NAME\" \"\$QUOTED\" \"\$SINGLE\" \"\$PORT\"\n"
                val proc = ProcessBuilder("bash", "-c", script)
                    .apply { environment()["HOME"] = tmpHome.absolutePath }
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("Env loader bash failed: $out", 0, proc.waitFor())
                assertEquals("Adam Studio App|hello world|abc 123|4500", out)
            } finally {
                tmpHome.deleteRecursively()
            }
        }
    }

    @Test
    fun workspaceEngine_doesNotPolluteTailwindV4OrMonorepoScaffolding() {
        val tw4Files = mapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"tw4","dependencies":{"react":"^19.0.0"},"devDependencies":{"vite":"^6.0.0","@tailwindcss/vite":"^4.0.0","tailwindcss":"^4.0.0"}}""",
                "json",
            ),
            "index.html" to WorkspaceFile("index.html", "<div id='root'></div>", "html"),
            "src/main.tsx" to WorkspaceFile("src/main.tsx", "console.log('ok');", "tsx"),
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return null}", "tsx"),
        )
        val scaffoldedTw4 = WorkspaceEngine.scaffoldRunnableProjectFiles(tw4Files, "tw4").toMap()
        assertFalse("Tailwind v4 repo must NOT get tailwind.config.js", scaffoldedTw4.containsKey("tailwind.config.js"))
        assertFalse("Tailwind v4 repo must NOT get postcss.config.js", scaffoldedTw4.containsKey("postcss.config.js"))

        val monoFiles = mapOf(
            "frontend/package.json" to WorkspaceFile("frontend/package.json", """{"name":"fe"}""", "json"),
            "server/package.json" to WorkspaceFile("server/package.json", """{"name":"be"}""", "json"),
        )
        val scaffoldedMono = WorkspaceEngine.scaffoldRunnableProjectFiles(monoFiles, "mono").toMap()
        assertFalse("Monorepo must NOT get fabricated root package.json", scaffoldedMono.containsKey("package.json"))
        assertFalse("Monorepo must NOT get fabricated root index.html", scaffoldedMono.containsKey("index.html"))
    }

    @Test
    fun deployProductionHost_buildsNodeApiAndSurfacesBackendDownWarning() = runBlocking {
        val execCommands = mutableListOf<String>()
        var beUpFlag = 0

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-warn" ->
                        """{"id":"sb-warn","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-warn/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-warn"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-warn/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-warn.daytona.app","token":"tok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        execCommands.add(cmd)
                        val txt = when {
                            cmd.contains("start-host.sh") && cmd.contains("proxy.mjs") ->
                                "__ADAM_BE_UP__=$beUpFlag\n__ADAM_HOST_READY__=1\n__ADAM_SUP_PID__=9001\n__ADAM_PORTS__=5173\n"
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

        val client = DaytonaClient(mockHttp)
        val statusWarn = client.deployProductionHost(
            sandboxId = "sb-warn",
            projectId = "proj-w",
            files = listOf(
                "package.json" to """{"name":"fs","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1","express":"^4.21.0"},"devDependencies":{"vite":"^5.4.0"}}""",
                "server/src/index.ts" to "import express from 'express'; express().listen(process.env.PORT || 3001);",
                "index.html" to "<div id='root'></div>",
                "src/App.tsx" to "export default function App(){return null}",
            ),
            port = 5173,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(statusWarn.ok)
        assertTrue("Warning expected when __ADAM_BE_UP__=0", statusWarn.message?.contains("belum merespons") == true)
        assertTrue("tsx pre-install should be requested for server/src/index.ts", execCommands.any { it.contains("npm install --no-save") && it.contains("tsx") })

        execCommands.clear()
        beUpFlag = 1
        val nodeApiStatus = client.deployProductionHost(
            sandboxId = "sb-warn",
            projectId = "proj-api",
            files = listOf(
                "package.json" to """{"name":"api-only","scripts":{"build":"tsc","start":"node dist/index.js"},"dependencies":{"express":"^4.21.0"}}""",
                "src/index.ts" to "import express from 'express'; express().listen(process.env.PORT || 5173);",
            ),
            port = 5173,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(nodeApiStatus.ok)
        assertTrue("NODE_API with build script must execute npm run build", execCommands.any { it.contains("npm run build 2>&1") })
    }

    @Test
    fun sanitizeQuickTunnelUrl_and_startQuickTunnelScript_ignoreApiTrycloudflare() = runBlocking {
        assertNull(sanitizeQuickTunnelUrl("https://api.trycloudflare.com"))
        assertNull(sanitizeQuickTunnelUrl("https://api.trycloudflare.com/"))
        assertNull(sanitizeQuickTunnelUrl("https://www.trycloudflare.com"))
        assertNull(sanitizeQuickTunnelUrl(""))
        assertEquals(
            "https://lucky-breeze-1234.trycloudflare.com",
            sanitizeQuickTunnelUrl("https://lucky-breeze-1234.trycloudflare.com/"),
        )

        var capturedCmd = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        capturedCmd = JSONObject(buf.readUtf8()).optString("command")
                        val txt = if (capturedCmd.contains("HOSTMODE=")) {
                            "NODE=v22\nNPM=10\nPY=3.12\nGIT=2.43\nLOAD=0.1\nMEM=100:2048\nDISK=10%|1G/10G\nDEVPID=1\nDEVALIVE=1\nHOSTMODE=production\nSUPALIVE=1\nSUPPID=1\nHOSTRESTARTS=0\nTUNNELURL=https://api.trycloudflare.com\nPORTS=5173\nFCOUNT=10\nGBRANCH=main\nGDIRTY=0\n"
                        } else {
                            "__ADAM_TUNNEL_URL__=https://api.trycloudflare.com\n"
                        }
                        JSONObject().put("exitCode", 0).put("result", txt).toString()
                    }
                    else -> """{"id":"sb-cf","state":"started"}"""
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
        val failRes = client.startQuickTunnel("sb-cf", 5173, "k", "https://mock.daytona.local/api")
        assertTrue("Kotlin must reject reserved https://api.trycloudflare.com", failRes.isFailure)

        val telemetry = client.inspectVmTelemetry("sb-cf", apiKey = "k", apiUrl = "https://mock.daytona.local/api").getOrThrow()
        assertNull("Telemetry must ignore stale api.trycloudflare.com", telemetry.hostingTunnelUrl)

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val logFile = File.createTempFile("adam-tunnel-test", ".log")
            try {
                logFile.writeText(
                    """
                    2026-12-13T18:00:00Z INF Requesting new quick Tunnel on trycloudflare.com...
                    2026-12-13T18:00:01Z INF POST https://api.trycloudflare.com/tunnel
                    2026-12-13T18:00:02Z INF |  https://solar-pine-9876.trycloudflare.com  |
                    """.trimIndent(),
                )
                val bashSnippet = "grep -oE 'https://[a-zA-Z0-9-]+\\.trycloudflare\\.com' '${logFile.absolutePath}' | grep -Ev '^https://(api|www|update|cdn|dash|developers|blog|support)\\.trycloudflare\\.com$' | tail -n 1"
                val proc = ProcessBuilder("bash", "-c", bashSnippet).redirectErrorStream(true).start()
                val extracted = proc.inputStream.bufferedReader().readText().trim()
                assertEquals(0, proc.waitFor())
                assertEquals("https://solar-pine-9876.trycloudflare.com", extracted)
            } finally {
                logFile.delete()
            }
        }
    }

    @Test
    fun startQuickTunnelScript_passesBashSyntaxUsesHttp2AndTracksRealPidWithoutSetsid() {
        val script = buildStartQuickTunnelShellScript(5173)
        assertTrue(script.contains("echo \$\$ > /tmp/adam-tunnel.pid"))
        assertTrue(script.contains("exec cloudflared tunnel --no-autoupdate"))
        assertTrue(script.contains("--protocol http2"))
        assertTrue("Tunnel script must kill exact cloudflared binary with pkill -x", script.contains("pkill -x cloudflared"))
        assertFalse("Tunnel script must NOT use pkill -f which self-kills bash -lc wrapper", script.contains("pkill -f"))
        assertFalse("Should not launch with setsid which detaches PID tracking", script.contains("setsid cloudflared"))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(script) }
            val out = proc.inputStream.bufferedReader().readText()
            assertEquals("Tunnel launch script must pass bash -n: $out", 0, proc.waitFor())

            // Verify pkill -x cloudflared does NOT self-kill when parent bash -lc arg string contains "cloudflared tunnel"
            val selfKillCheck = ProcessBuilder(
                "bash",
                "-lc",
                "pkill -x cloudflared >/dev/null 2>&1 || true; echo SURVIVED_CLOUDFLARED_TUNNEL_ARG",
            ).redirectErrorStream(true).start()
            val selfKillOut = selfKillCheck.inputStream.bufferedReader().readText().trim()
            assertEquals("pkill -x cloudflared must not self-kill parent bash -lc", 0, selfKillCheck.waitFor())
            assertTrue(selfKillOut.contains("SURVIVED_CLOUDFLARED_TUNNEL_ARG"))

            val pidFile = File.createTempFile("adam-pid-check", ".pid")
            try {
                val pidCmd = "nohup bash -c 'echo \$\$ > \"${pidFile.absolutePath}\"; exec sleep 1' >/dev/null 2>&1 < /dev/null & sleep 0.15; TP=\$(cat \"${pidFile.absolutePath}\"); kill -0 \"\$TP\" && echo ALIVE && kill -TERM \"\$TP\" 2>/dev/null || true"
                val pidProc = ProcessBuilder("bash", "-c", pidCmd).redirectErrorStream(true).start()
                val pidOut = pidProc.inputStream.bufferedReader().readText().trim()
                assertEquals(0, pidProc.waitFor())
                assertTrue("Expected real child PID to be alive, got: $pidOut", pidOut.contains("ALIVE"))
            } finally {
                pidFile.delete()
            }
        }
    }

    @Test
    fun restartHostingService_probesDynamicTargetPortAndReturnsPreviewUrl() = runBlocking {
        var capturedCmd = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-dyn" ->
                        """{"id":"sb-dyn","state":"started","public":true,"autoStopInterval":0}"""
                    req.method == "GET" && path == "/api/sandbox/sb-dyn/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-dyn"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-dyn/ports/3001/preview-url" ->
                        """{"url":"https://3001-sb-dyn.daytona.app","token":"pTok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        capturedCmd = JSONObject(buf.readUtf8()).optString("command")
                        JSONObject().put("exitCode", 0).put("result", "__ADAM_RESTART_READY__=1\n").toString()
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
        val res = client.restartHostingService(
            sandboxId = "sb-dyn",
            port = 3001,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue("Restart failed: msg=${res.message}, out=${res.output}, captured=${capturedCmd.take(120)}", res.ok)
        assertEquals("https://3001-sb-dyn.daytona.app", res.hostingUrl)
        assertEquals(listOf(3001), res.listeningPorts)
        assertTrue("Restart script must pass TARGET_PORT=3001 dynamically", capturedCmd.contains("TARGET_PORT=3001") && capturedCmd.contains("_adam_probe_port \"\$TARGET_PORT\""))
    }

    @Test
    fun fleetListResult_stoppedTelemetry_and_missingEnvFile_handleAllCasesCleanly() = runBlocking {
        var listResponseCode = 200
        var listBody = """
            {"items":[
              {"id":"sb-arr-1","name":"web-prod","state":"started","public":true,"autoStopInterval":0,"resources":{"cpu":2,"memory":4,"disk":20}}
            ]}
        """.trimIndent()
        var execCalledForStopped = false

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "GET" && path == "/api/sandbox" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(listResponseCode)
                            .message(if (listResponseCode == 200) "OK" else "Unauthorized")
                            .body(listBody.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-stopped" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"sb-stopped","state":"stopped","public":false,"autoStopInterval":15,"resources":{"memory":4}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-running" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"sb-running","state":"started"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path.endsWith("/toolbox-proxy-url") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"url":"https://tb.daytona.local/sb-running"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        if (path.contains("sb-stopped")) execCalledForStopped = true
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(JSONObject().put("exitCode", 0).put("result", "").toString().toResponseBody("application/json".toMediaType()))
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
        val wrappedList = client.listSandboxesResult("k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals(1, wrappedList.size)
        assertEquals("sb-arr-1", wrappedList[0].id)
        assertEquals(2, wrappedList[0].cpu)
        assertEquals(4, wrappedList[0].memory)
        assertEquals(20, wrappedList[0].disk)

        listBody = """[{"id":"sb-raw","state":"stopped","cpu":1,"memory":2,"disk":10}]"""
        val rawList = client.listSandboxesResult("k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals(1, rawList.size)
        assertEquals("sb-raw", rawList[0].id)

        listResponseCode = 401
        listBody = """{"message":"Invalid API key"}"""
        val errList = client.listSandboxesResult("bad", "https://mock.daytona.local/api")
        assertTrue(errList.isFailure)
        assertTrue(errList.exceptionOrNull()?.message?.contains("Invalid API key") == true)

        val stoppedTelemetry = client.inspectVmTelemetry("sb-stopped", apiKey = "k", apiUrl = "https://mock.daytona.local/api").getOrThrow()
        assertEquals("stopped", stoppedTelemetry.state)
        assertFalse(stoppedTelemetry.devServerRunning)
        assertEquals(4096, stoppedTelemetry.memoryTotalMb)
        assertFalse("Stopped VM inspection must not execute toolbox command", execCalledForStopped)

        val envRes = client.readEnvFile("sb-running", "k", "https://mock.daytona.local/api").getOrThrow()
        assertEquals("", envRes)
    }

    @Test
    fun startQuickTunnelScript_resilienceFallbackAndNamedTokenModesPassBashSyntax() {
        val quickWithFallback = buildStartQuickTunnelShellScript(
            port = 5173,
            tunnelToken = null,
            customPublicUrl = null,
            allowFallbackTunnel = true,
        )
        assertTrue(quickWithFallback.contains("GODEBUG=http2client=0"))
        assertTrue(quickWithFallback.contains("--edge-ip-version 4"))
        assertTrue(quickWithFallback.contains("--protocol quic"))
        assertTrue(quickWithFallback.contains("launch_ssh_fallback \"localhost.run\""))
        assertTrue(quickWithFallback.contains("launch_ssh_fallback \"pinggy\""))

        val quickNoFallback = buildStartQuickTunnelShellScript(
            port = 5173,
            tunnelToken = null,
            customPublicUrl = null,
            allowFallbackTunnel = false,
        )
        assertFalse(quickNoFallback.contains("launch_ssh_fallback"))

        val secretToken = "cf-secret-token-xyz-987"
        val namedScript = buildStartQuickTunnelShellScript(
            port = 5173,
            tunnelToken = secretToken,
            customPublicUrl = "https://app.adamstudio.dev/",
            allowFallbackTunnel = false,
        )
        assertTrue(namedScript.contains("base64 -d > \"\$HOME/adam-app/.adam-host/tunnel.token\""))
        assertTrue(namedScript.contains("chmod 600 \"\$HOME/adam-app/.adam-host/tunnel.token\""))
        assertTrue(namedScript.contains("run --token \"\$TOK\""))
        assertTrue(namedScript.contains("https://app.adamstudio.dev"))
        assertFalse("Raw secret token must never appear inline in script", namedScript.contains(secretToken))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            listOf(
                "quickWithFallback" to quickWithFallback,
                "quickNoFallback" to quickNoFallback,
                "namedScript" to namedScript,
            ).forEach { (label, script) ->
                val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
                proc.outputStream.bufferedWriter().use { it.write(script) }
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("$label must pass bash -n: $out", 0, proc.waitFor())
            }
        }
    }

    @Test
    fun tunnelLifecycleAndHealthCheck_handleQuickFallbackNamedErrorsAndExternalSanitization() = runBlocking {
        assertNull(sanitizeExternalTunnelUrl("https://api.trycloudflare.com"))
        assertNull(sanitizeExternalTunnelUrl("https://developers.cloudflare.com/cloudflare-one"))
        assertNull(sanitizeExternalTunnelUrl("http://insecure.trycloudflare.com"))
        assertEquals("cloudflare-named://active", sanitizeExternalTunnelUrl("cloudflare-named://active"))
        assertEquals("https://demo.lhr.life", sanitizeExternalTunnelUrl("https://demo.lhr.life/"))
        assertEquals("https://app.custom-domain.id", sanitizeExternalTunnelUrl("https://app.custom-domain.id/"))

        var scenario = "fallback_lhr"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-tun" ->
                        """{"id":"sb-tun","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-tun/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-tun"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val (exitCode, txt) = when (scenario) {
                            "fallback_lhr" -> 0 to "__ADAM_TUNNEL_PROVIDER__=localhost.run\n__ADAM_TUNNEL_URL__=https://swift-fox.lhr.life\n"
                            "named_active" -> 0 to "__ADAM_TUNNEL_PROVIDER__=cloudflare-named\n__ADAM_TUNNEL_URL__=cloudflare-named://active\n"
                            "cf_reset" -> 1 to "__ADAM_LOCAL_PORT_DOWN__=1\n__ADAM_CF_FAIL__=1\nfailed to request quick Tunnel: Post \"https://api.trycloudflare.com/tunnel\": read: connection reset by peer\n"
                            "stop_tunnel" -> 0 to "__ADAM_TUNNEL_STOPPED__=1\n"
                            "health_ok" -> 0 to "__HEALTH_LISTENING__=1\n__HEALTH_HTTP__=200\n__HEALTH_LAT_MS__=18\n"
                            "health_down" -> 0 to "__HEALTH_LISTENING__=0\n__HEALTH_HTTP__=000\n__HEALTH_LAT_MS__=0\n"
                            else -> 0 to "ok"
                        }
                        JSONObject().put("exitCode", exitCode).put("result", txt).toString()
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

        val lhrRes = client.startQuickTunnelDetailed("sb-tun", 5173, apiKey = "k", apiUrl = "https://mock.daytona.local/api").getOrThrow()
        assertEquals("https://swift-fox.lhr.life", lhrRes.url)
        assertEquals("localhost.run", lhrRes.provider)

        scenario = "named_active"
        val namedRes = client.startQuickTunnelDetailed(
            sandboxId = "sb-tun",
            port = 5173,
            tunnelToken = "tok123",
            customPublicUrl = null,
            allowFallbackTunnel = false,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()
        assertEquals("cloudflare-named://active", namedRes.url)
        assertEquals("cloudflare-named", namedRes.provider)

        scenario = "cf_reset"
        val resetErr = client.startQuickTunnelDetailed("sb-tun", 5173, apiKey = "k", apiUrl = "https://mock.daytona.local/api")
        assertTrue(resetErr.isFailure)
        val msg = resetErr.exceptionOrNull()?.message.orEmpty()
        assertTrue("Clean message should explain connection reset: $msg", msg.contains("connection reset by peer"))
        assertTrue("Clean message should surface local port down hint: $msg", msg.contains("Port lokal :5173"))
        assertTrue("Clean message should recommend Named Tunnel: $msg", msg.contains("Named Tunnel"))

        scenario = "stop_tunnel"
        assertTrue(client.stopQuickTunnel("sb-tun", "k", "https://mock.daytona.local/api").isSuccess)

        scenario = "health_ok"
        val healthUp = client.checkHostingHealth("sb-tun", 5173, "k", "https://mock.daytona.local/api").getOrThrow()
        assertTrue(healthUp.ok)
        assertEquals(200, healthUp.httpStatus)
        assertEquals(18L, healthUp.latencyMs)
        assertTrue(healthUp.listening)

        scenario = "health_down"
        val healthDown = client.checkHostingHealth("sb-tun", 5173, "k", "https://mock.daytona.local/api").getOrThrow()
        assertFalse(healthDown.ok)
        assertEquals(0, healthDown.httpStatus)
        assertFalse(healthDown.listening)
    }

    @Test
    fun appSettingsAndWorkspace_preserveTunnelConfigAndProviderAcrossJsonSerialization() {
        val legacySettings = jsonCodec.decodeFromString(AppSettings.serializer(), """{"daytonaApiKey":"dt-1"}""")
        assertEquals("", legacySettings.cloudflareTunnelToken)
        assertEquals("", legacySettings.cloudflareTunnelUrl)
        assertTrue(legacySettings.cloudflareTunnelFallback)

        val updatedSettings = legacySettings.copy(
            cloudflareTunnelToken = "tok-abc",
            cloudflareTunnelUrl = "https://tunnel.adam.dev",
            cloudflareTunnelFallback = false,
        )
        val roundSettings = jsonCodec.decodeFromString(
            AppSettings.serializer(),
            jsonCodec.encodeToString(AppSettings.serializer(), updatedSettings),
        )
        assertEquals("tok-abc", roundSettings.cloudflareTunnelToken)
        assertEquals("https://tunnel.adam.dev", roundSettings.cloudflareTunnelUrl)
        assertFalse(roundSettings.cloudflareTunnelFallback)

        val ws = VirtualWorkspace(
            projectId = "p-tun",
            hostingTunnelUrl = "https://swift.lhr.life",
            hostingTunnelProvider = "localhost.run",
        )
        val roundWs = jsonCodec.decodeFromString(
            VirtualWorkspace.serializer(),
            jsonCodec.encodeToString(VirtualWorkspace.serializer(), ws),
        )
        assertEquals("https://swift.lhr.life", roundWs.hostingTunnelUrl)
        assertEquals("localhost.run", roundWs.hostingTunnelProvider)
    }

    private fun createTempDirCompat(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}
