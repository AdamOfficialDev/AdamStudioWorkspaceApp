package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.gunzipFromBase64
import com.adamstudio.workspace.ui.sheets.workspace.QuickCommandCategory
import com.adamstudio.workspace.ui.sheets.workspace.buildTerminalQuickCommands
import com.adamstudio.workspace.ui.sheets.workspace.resolveTerminalServerBadgeText
import com.adamstudio.workspace.ui.viewmodel.computeVmConfirmedFilesForCache
import com.adamstudio.workspace.ui.viewmodel.mergeStreamingWorkspaceSnapshot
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SyncAndPackageJsonRegressionTest {

    private fun unquoteShell(cmd: String): String = cmd.replace("'\\''", "'")

    private fun decodeEmbeddedBase64(cmd: String): String =
        Regex("printf '%s' '([A-Za-z0-9+/=]+)'").findAll(unquoteShell(cmd))
            .mapNotNull { m ->
                runCatching {
                    String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            .joinToString("\n")

    @Test
    fun syncFiles_withWarmCacheDetectsMissingVmManifestAndUploadsAllFiles() = runBlocking {
        val uploadedCmds = mutableListOf<String>()
        var sentinelProbed = false
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path.endsWith("/toolbox-proxy-url") ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        if (cmd.contains("__ADAM_VM_MISSING__")) {
                            sentinelProbed = true
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_VM_MISSING__\n").toString()
                        } else {
                            uploadedCmds.add(cmd)
                            JSONObject().put("exitCode", 0).put("result", "ok").toString()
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

        val client = DaytonaClient(mockHttp)
        val files = listOf(
            "package.json" to """{"name":"demo-app","scripts":{"build":"vite build"}}""",
            "src/App.tsx" to "export default function App() { return <div>Hi</div>; }\n".repeat(40),
        )
        // Simulate stale warm cache (e.g., VM slept/rebuilt or cache out of sync with disk)
        client.markSyncedFiles("sb-missing", "proj-missing", files)

        client.syncFiles(
            sandboxId = "sb-missing",
            files = files,
            projectId = "proj-missing",
            forceFull = false,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )

        assertTrue("Expected sentinel probe to check VM disk", sentinelProbed)
        val joined = unquoteShell(uploadedCmds.joinToString("\n"))
        val gzMatch = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py").find(joined)
        val gzPayload = gzMatch?.groupValues?.get(1).orEmpty()
        assertTrue("Expected full compressed upload after __ADAM_VM_MISSING__", gzPayload.isNotEmpty())
        val unpacked = JSONArray(String(gunzipFromBase64(gzPayload), StandardCharsets.UTF_8))
        val paths = (0 until unpacked.length()).map { unpacked.getJSONObject(it).getString("p") }.toSet()
        assertEquals(setOf("package.json", "src/App.tsx"), paths)
    }

    @Test
    fun syncFiles_withWarmCacheAndModifiedSrcStillDetectsMissingPackageJsonOnVm() = runBlocking {
        val uploadedCmds = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path.endsWith("/toolbox-proxy-url") ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        if (cmd.contains("__ADAM_VM_MISSING__")) {
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_VM_MISSING__\n").toString()
                        } else {
                            uploadedCmds.add(cmd)
                            JSONObject().put("exitCode", 0).put("result", "ok").toString()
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

        val client = DaytonaClient(mockHttp)
        val pkgJson = """{"name":"demo-app"}"""
        client.markSyncedFiles(
            "sb-partial",
            "proj-partial",
            listOf("package.json" to pkgJson, "src/App.tsx" to "v1"),
        )

        client.syncFiles(
            sandboxId = "sb-partial",
            files = listOf(
                "package.json" to pkgJson,
                "src/App.tsx" to "export default function App() { return <div>v2</div>; }\n".repeat(45),
            ),
            projectId = "proj-partial",
            forceFull = false,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )

        val joined = unquoteShell(uploadedCmds.joinToString("\n"))
        val gzPayload = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py")
            .find(joined)?.groupValues?.get(1).orEmpty()
        assertTrue(gzPayload.isNotEmpty())
        val unpacked = JSONArray(String(gunzipFromBase64(gzPayload), StandardCharsets.UTF_8))
        val paths = (0 until unpacked.length()).map { unpacked.getJSONObject(it).getString("p") }.toSet()
        assertTrue("package.json must be re-uploaded when sentinel detects it missing", paths.contains("package.json"))
        assertTrue(paths.contains("src/App.tsx"))
    }

    @Test
    fun syncFiles_withWarmCacheSkipsUploadWhenVmConfirmsOk() = runBlocking {
        val uploadedCmds = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path.endsWith("/toolbox-proxy-url") ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        if (cmd.contains("__ADAM_VM_OK__")) {
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_VM_OK__\n").toString()
                        } else {
                            uploadedCmds.add(cmd)
                            JSONObject().put("exitCode", 0).put("result", "ok").toString()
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

        val client = DaytonaClient(mockHttp)
        val files = listOf("package.json" to """{"name":"ok"}""", "src/App.tsx" to "export default 1;")
        client.markSyncedFiles("sb-ok", "proj-ok", files)

        client.syncFiles(
            sandboxId = "sb-ok",
            files = files,
            projectId = "proj-ok",
            forceFull = false,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )

        assertTrue("No file uploads should run when VM confirms sentinel OK", uploadedCmds.isEmpty())
    }

    @Test
    fun ensureSandbox_invalidatesSyncCacheWhenWakingStoppedSandbox() = runBlocking {
        var polls = 0
        var startCalled = false
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-sleep" -> {
                        polls += 1
                        if (polls == 1) """{"id":"sb-sleep","state":"stopped"}"""
                        else """{"id":"sb-sleep","state":"started"}"""
                    }
                    req.method == "POST" && path == "/api/sandbox/sb-sleep/start" -> {
                        startCalled = true
                        """{"ok":true}"""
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

        val client = DaytonaClient(mockHttp)
        client.markSyncedFiles("sb-sleep", "proj-sleep", listOf("package.json" to "{}"))
        assertTrue(client.syncedFileHashes.containsKey("sb-sleep"))

        val activeId = client.ensureSandbox(
            sandboxId = "sb-sleep",
            projectId = "proj-sleep",
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()

        assertEquals("sb-sleep", activeId)
        assertTrue(startCalled)
        assertFalse(
            "Stale syncedFileHashes must be cleared when waking a stopped sandbox",
            client.syncedFileHashes.containsKey("sb-sleep"),
        )
    }

    @Test
    fun computeVmConfirmedFilesForCache_excludesLocalOnlyPackageJson() {
        val localWorkspaceFiles = linkedMapOf(
            "package.json" to WorkspaceFile("package.json", """{"name":"local-only"}""", "json"),
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "old-app", "tsx"),
            "src/Theme.ts" to WorkspaceFile("src/Theme.ts", "theme-same", "typescript"),
        )
        val confirmed = computeVmConfirmedFilesForCache(
            vmAllPaths = listOf("src/App.tsx", "src/Theme.ts"),
            pulledFiles = listOf("src/App.tsx" to "new-app"),
            workspaceFiles = localWorkspaceFiles,
        ).toMap()

        assertFalse("Local-only package.json must NEVER be marked synced", confirmed.containsKey("package.json"))
        assertEquals("new-app", confirmed["src/App.tsx"])
        assertEquals("theme-same", confirmed["src/Theme.ts"])

        val mergedWorkspaceFiles = localWorkspaceFiles.toMutableMap().apply {
            put("src/App.tsx", WorkspaceFile("src/App.tsx", "new-app", "tsx"))
        }
        val client = DaytonaClient()
        client.markSyncedFiles("sb-pull-check", "proj-1", confirmed.entries.map { it.key to it.value })
        val (delta, _, _) = client.computeDeltaSyncPlan(
            sandboxId = "sb-pull-check",
            projectId = "proj-1",
            files = mergedWorkspaceFiles.values.map { it.path to it.content },
            deletedPaths = emptyList(),
            forceFull = false,
        )
        assertEquals(listOf("package.json"), delta.map { it.first })
    }

    @Test
    fun extractCloneableEntriesFromZipBytes_preservesRootAndSubfolderPackageJsonBeyondMaxFilesAndBytes() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val rootPrefix = "repo-main/"
            fun put(rel: String, content: String) {
                zos.putNextEntry(ZipEntry(rootPrefix + rel))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            // Place 15 regular non-priority docs/assets FIRST (exceeds maxFiles=8)
            for (i in 1..15) {
                put("docs/guide-$i.md", "# Guide $i\n" + "x".repeat(200))
            }
            // Place priority manifests & source AFTER those 15 entries
            put("package.json", """{"name":"my-app"}""")
            put("frontend/package.json", """{"name":"fe-app"}""")
            put("backend/requirements.txt", "fastapi\nuvicorn\n")
            put("src/App.tsx", "export default function App() { return null; }")
        }

        val extracted = GitHubClient().extractCloneableEntriesFromZipBytes(
            zipBytes = baos.toByteArray(),
            maxFiles = 8,
            maxTotalBytes = 10_000,
        )
        val paths = extracted.map { it.first }.toSet()
        assertEquals(8, extracted.size)
        assertTrue(paths.contains("package.json"))
        assertTrue(paths.contains("frontend/package.json"))
        assertTrue(paths.contains("backend/requirements.txt"))
        assertTrue(paths.contains("src/App.tsx"))
    }

    @Test
    fun workspaceInitProject_fallbackResetClearsVmCacheAndVmBacked() = runBlocking {
        val failingHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("""{"message":"Daytona offline"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val daytonaClient = DaytonaClient(failingHttp)
        daytonaClient.markSyncedFiles("sb-init", "proj-init", listOf("stale.txt" to "old"))

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, failingHttp),
            gitHubClient = GitHubClient(failingHttp),
            daytonaClient = daytonaClient,
        )

        val initialWs = VirtualWorkspace(
            projectId = "proj-init",
            daytonaSandboxId = "sb-init",
            vmBacked = true,
            files = linkedMapOf("stale.txt" to WorkspaceFile("stale.txt", "old", "text")),
        )
        var updatedWs: VirtualWorkspace = initialWs
        val res = engine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject()
                .put("template", "react-vite-tailwind")
                .put("projectTitle", "Fresh App")
                .put("overwrite", true),
            workspace = initialWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "buat app baru",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { updatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(res.ok)
        assertEquals("instant-template", res.json.getString("mode"))
        assertFalse("vmBacked must be reset until template files sync to VM", updatedWs.vmBacked)
        assertFalse("Stale syncedFileHashes must be cleared on template fallback init", daytonaClient.syncedFileHashes.containsKey("sb-init"))
        assertTrue("Local workspace must contain generated package.json", updatedWs.files.containsKey("package.json"))
    }

    @Test
    fun workspaceVerifyProject_detectsAndBuildsSubfolderFrontendPackageJson() = runBlocking {
        var executedVerifyCmd = ""
        val uploadedPaths = mutableSetOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-mono" ->
                        """{"id":"sb-mono","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-mono/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val unquoted = unquoteShell(cmd)
                        val decodedScript = decodeEmbeddedBase64(cmd)
                        val gzMatch = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py").find(unquoted)
                        if (gzMatch != null) {
                            val arr = JSONArray(String(gunzipFromBase64(gzMatch.groupValues[1]), StandardCharsets.UTF_8))
                            for (i in 0 until arr.length()) {
                                uploadedPaths.add(arr.getJSONObject(i).getString("p"))
                            }
                            JSONObject().put("exitCode", 0).put("result", "synced").toString()
                        } else if (cmd.contains("__ADAM_VERIFY_BUILD_OK__")) {
                            executedVerifyCmd = cmd
                            JSONObject().put("exitCode", 0).put("result", "build ok\n__ADAM_VERIFY_BUILD_OK__\n").toString()
                        } else if (decodedScript.contains("__ADAM_HASHES_START__")) {
                            val emptyGz = Base64.getEncoder().encodeToString(
                                ByteArrayOutputStream().apply {
                                    java.util.zip.GZIPOutputStream(this).use { it.write("{}".toByteArray()) }
                                }.toByteArray(),
                            )
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_HASHES_START__\n$emptyGz\n__ADAM_HASHES_END__").toString()
                        } else {
                            JSONObject().put("exitCode", 0).put("result", "ok").toString()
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

        val client = DaytonaClient(mockHttp)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = client,
        )

        val monoWs = VirtualWorkspace(
            projectId = "proj-mono",
            daytonaSandboxId = "sb-mono",
            vmBacked = false,
            files = linkedMapOf(
                "frontend/package.json" to WorkspaceFile(
                    "frontend/package.json",
                    """{"name":"fe","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1"}}""",
                    "json",
                ),
                "frontend/index.html" to WorkspaceFile("frontend/index.html", "<div id='root'></div>", "html"),
                "frontend/src/main.tsx" to WorkspaceFile("frontend/src/main.tsx", "console.log('hi');", "tsx"),
                "frontend/src/App.tsx" to WorkspaceFile("frontend/src/App.tsx", "export default function App(){return <div>Hi</div>}\n".repeat(45), "tsx"),
            ),
        )

        var latestWs = monoWs
        val res = engine.executeAgentTool(
            name = "workspace_verify_project",
            args = JSONObject(),
            workspace = monoWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "verify project",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { latestWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue("Expected workspace_verify_project to succeed: ${res.json}", res.ok)
        assertTrue(uploadedPaths.contains("frontend/package.json"))
        assertTrue(
            "Verify command must cd into frontend subfolder: $executedVerifyCmd",
            executedVerifyCmd.contains("adam-app/frontend"),
        )
        assertTrue(latestWs.vmBacked)
    }

    @Test
    fun inspectVmTelemetry_filtersDaytonaInternalPortsAndFixesServerBadge() = runBlocking {
        var fakePorts = "2222,2280"
        var fakeDevAlive = "0"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-tel" ->
                        """{"id":"sb-tel","state":"started","memory":4,"public":true}"""
                    req.method == "GET" && path == "/api/sandbox/sb-tel/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val out = """
                            NODE=v24.22.1
                            NPM=10.9.0
                            PY=3.12.0
                            GIT=2.45.0
                            LOAD=0.10
                            MEM=120:4096
                            DISK=12%|2G/20G
                            DEVPID=
                            DEVALIVE=$fakeDevAlive
                            HOSTMODE=
                            SUPALIVE=0
                            SUPPID=
                            HOSTRESTARTS=0
                            TUNNELURL=
                            PORTS=$fakePorts
                            FCOUNT=56
                            GBRANCH=main
                            GDIRTY=0
                        """.trimIndent()
                        JSONObject().put("exitCode", 0).put("result", out).toString()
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

        val client = DaytonaClient(mockHttp)
        val telOnlyInternal = client.inspectVmTelemetry(
            sandboxId = "sb-tel",
            targetPort = 5173,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()

        assertTrue("2280 and 2222 must be filtered from listeningPorts", telOnlyInternal.listeningPorts.isEmpty())
        assertFalse(telOnlyInternal.devServerRunning)
        assertEquals("Server OFF", resolveTerminalServerBadgeText(telOnlyInternal, 5173))

        // Even if someone passes a legacy telemetry object with port 2280 + devServerRunning = true,
        // the badge helper still hides :2280 and renders generic Server UP or :5173 if active
        val legacyWithInternal = DaytonaVmTelemetry(
            sandboxId = "sb-legacy",
            state = "started",
            devServerRunning = true,
            listeningPorts = listOf(2280),
        )
        assertEquals("Server UP", resolveTerminalServerBadgeText(legacyWithInternal, 5173))

        fakePorts = "2280,3001,5173"
        fakeDevAlive = "1"
        val telAppUp = client.inspectVmTelemetry(
            sandboxId = "sb-tel",
            targetPort = 5173,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()
        assertEquals(listOf(3001, 5173), telAppUp.listeningPorts)
        assertEquals("Server :5173 UP", resolveTerminalServerBadgeText(telAppUp, 5173))
    }

    @Test
    fun buildTerminalQuickCommands_adaptsToMonorepoAndPython() {
        val monoWs = VirtualWorkspace(
            projectId = "mono",
            files = linkedMapOf(
                "frontend/package.json" to WorkspaceFile(
                    "frontend/package.json",
                    """{"scripts":{"dev":"vite","build":"vite build"}}""",
                    "json",
                ),
            ),
        )
        val fromRoot = buildTerminalQuickCommands(QuickCommandCategory.SCRIPTS, monoWs, "~/adam-app", 5173)
        assertTrue(fromRoot.contains("cd frontend && npm install"))
        assertTrue(fromRoot.contains("cd frontend && npm run build"))

        val insideFrontend = buildTerminalQuickCommands(QuickCommandCategory.SCRIPTS, monoWs, "~/adam-app/frontend", 5173)
        assertTrue(insideFrontend.contains("npm run build"))
        assertFalse(insideFrontend.any { it.startsWith("cd frontend") })

        val sysMono = buildTerminalQuickCommands(QuickCommandCategory.SYSTEM, monoWs, "~/adam-app", 5173)
        assertTrue(sysMono.contains("cat frontend/package.json"))

        val pyWs = VirtualWorkspace(
            projectId = "py",
            files = linkedMapOf("backend/requirements.txt" to WorkspaceFile("backend/requirements.txt", "fastapi", "text")),
        )
        val pyScripts = buildTerminalQuickCommands(QuickCommandCategory.SCRIPTS, pyWs, "~/adam-app", 8000)
        assertTrue(pyScripts.any { it.contains("cd backend && pip install -r requirements.txt") })
        assertFalse(pyScripts.any { it.contains("npm run build") })
    }

    @Test
    fun mergeStreamingWorkspaceSnapshot_preservesConcurrentVmMetadataAndDeployNonce() {
        val streamWs = VirtualWorkspace(
            projectId = "proj-stream",
            daytonaSandboxId = null,
            vmBacked = false,
            files = linkedMapOf("src/NewFromAi.tsx" to WorkspaceFile("src/NewFromAi.tsx", "ai-code", "tsx")),
            deployNonce = 0,
            updatedAt = 100L,
        )
        val liveWsAfterDeploy = VirtualWorkspace(
            projectId = "proj-stream",
            daytonaSandboxId = "sb-live",
            daytonaPreviewUrl = "https://5173-sb-live.daytona.app",
            daytonaPreviewToken = "tok-1",
            vmBacked = true,
            vmFileTree = listOf("package.json", "src/NewFromAi.tsx"),
            vmTotalFiles = 2,
            selectedPort = 5173,
            deployNonce = 2,
            hostingMode = "dev",
            updatedAt = 200L,
        )

        val merged = mergeStreamingWorkspaceSnapshot(streamWs, liveWsAfterDeploy)!!
        assertEquals("sb-live", merged.daytonaSandboxId)
        assertEquals("https://5173-sb-live.daytona.app", merged.daytonaPreviewUrl)
        assertTrue(merged.vmBacked)
        assertEquals(2, merged.deployNonce)
        assertTrue("AI file edits from stream must be kept", merged.files.containsKey("src/NewFromAi.tsx"))

        // If user stops sandbox while stream is running, stop metadata is also preserved
        val liveStopped = liveWsAfterDeploy.copy(
            daytonaPreviewUrl = null,
            daytonaPreviewToken = null,
            hostingMode = "stopped",
            updatedAt = 300L,
        )
        val mergedStopped = mergeStreamingWorkspaceSnapshot(merged, liveStopped)!!
        assertNull(mergedStopped.daytonaPreviewUrl)
        assertEquals("stopped", mergedStopped.hostingMode)
    }
}
