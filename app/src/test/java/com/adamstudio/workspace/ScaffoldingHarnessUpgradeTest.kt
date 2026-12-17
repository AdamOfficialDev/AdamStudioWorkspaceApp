package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.domain.WorkspaceEngine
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

class ScaffoldingHarnessUpgradeTest {

    private fun newEngine(daytonaClient: DaytonaClient = DaytonaClient()): GeminiEngine = GeminiEngine(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}),
        gitHubClient = GitHubClient(),
        daytonaClient = daytonaClient,
    )

    private fun mockDaytonaHttp(
        execOutput: String = "npm ERR! 404 Not Found - GET https://registry.npmjs.org/nonexistent-pkg-xyz",
        execExitCode: Int = 1,
        failSandboxLookup: Boolean = false,
        capturedCommands: MutableList<String>? = null,
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val bodyBuf = Buffer()
                req.body?.writeTo(bodyBuf)
                val bodyText = bodyBuf.readUtf8()
                val (code, payload) = when {
                    failSandboxLookup -> 503 to """{"error":"Daytona unavailable"}"""
                    url.endsWith("/process/execute") -> {
                        val cmd = runCatching { JSONObject(bodyText).optString("command") }.getOrDefault("")
                        capturedCommands?.add(cmd)
                        200 to JSONObject()
                            .put("exitCode", execExitCode)
                            .put("result", execOutput)
                            .toString()
                    }
                    url.endsWith("/toolbox-proxy-url") -> {
                        200 to JSONObject().put("url", "https://toolbox.mock.daytona.test").toString()
                    }
                    url.contains("/sandbox/sb-test") && !url.contains("/toolbox") -> {
                        200 to JSONObject().put("id", "sb-test").put("state", "started").toString()
                    }
                    url.endsWith("/sandbox") -> {
                        200 to JSONObject().put("id", "sb-test").put("state", "started").toString()
                    }
                    else -> {
                        200 to "{}"
                    }
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    @Test
    fun scaffoldRunnableProjectFiles_neverPollutesNextJsAstroOrPythonProjects() {
        val nextPkg = """{"name":"my-next","dependencies":{"next":"15.1.7","react":"19.0.0","react-dom":"19.0.0"}}"""
        val nextFiles = mapOf(
            "package.json" to WorkspaceFile("package.json", nextPkg, "json"),
            "src/app/page.tsx" to WorkspaceFile("src/app/page.tsx", "export default function Page() { return <main>Hi</main>; }", "tsx"),
        )
        val nextOut = WorkspaceEngine.scaffoldRunnableProjectFiles(nextFiles, "My Next")
        val nextPaths = nextOut.map { it.first }.toSet()
        assertFalse(nextPaths.contains("vite.config.ts"))
        assertFalse(nextPaths.contains("index.html"))
        assertFalse(nextPaths.contains("src/main.tsx"))
        assertFalse(nextPaths.contains("src/index.css"))
        assertTrue(nextPaths.contains("src/app/page.tsx"))

        val pyFiles = mapOf(
            "requirements.txt" to WorkspaceFile("requirements.txt", "fastapi==0.115.6\nuvicorn==0.34.0\n", "text"),
            "app/main.py" to WorkspaceFile("app/main.py", "from fastapi import FastAPI\napp = FastAPI()\n", "python"),
        )
        val pyOut = WorkspaceEngine.scaffoldRunnableProjectFiles(pyFiles, "Py API")
        val pyPaths = pyOut.map { it.first }.toSet()
        assertFalse(pyPaths.contains("package.json"))
        assertFalse(pyPaths.contains("vite.config.ts"))
        assertFalse(pyPaths.contains("index.html"))
        assertTrue(pyPaths.contains("app/main.py"))

        val expressOnlyPkg = """{"name":"api-only","dependencies":{"express":"4.21.2"}}"""
        val expressOnlyFiles = mapOf(
            "package.json" to WorkspaceFile("package.json", expressOnlyPkg, "json"),
            "src/index.ts" to WorkspaceFile("src/index.ts", "import express from 'express';\n", "typescript"),
        )
        val expressOut = WorkspaceEngine.scaffoldRunnableProjectFiles(expressOnlyFiles, "Express API")
        val expressPaths = expressOut.map { it.first }.toSet()
        assertFalse(expressPaths.contains("vite.config.ts"))
        assertFalse(expressPaths.contains("index.html"))
        assertFalse(expressPaths.contains("src/main.tsx"))
    }

    @Test
    fun initProjectTemplate_supportsFullstackPythonAliasesAndOfflineExtraDeps() {
        val (fullWs, fullPaths) = WorkspaceEngine.initProjectTemplate(
            ws = VirtualWorkspace(),
            template = "fullstack",
            projectTitle = "Acme Suite",
            port = 5173,
            extraDependencies = listOf("zustand", "zod@^3.23.0"),
        )
        assertTrue("server/index.ts" in fullPaths)
        assertTrue("vite.config.ts" in fullPaths)
        assertTrue("src/App.tsx" in fullPaths)
        assertTrue(".gitignore" in fullPaths)
        val fullPkg = JSONObject(fullWs.files.getValue("package.json").content)
        val deps = fullPkg.getJSONObject("dependencies")
        assertTrue(deps.has("express"))
        assertTrue(deps.has("zustand"))
        assertEquals("^3.23.0", deps.getString("zod"))
        assertTrue(fullPkg.getJSONObject("devDependencies").has("concurrently"))
        assertTrue(fullWs.files.getValue("vite.config.ts").content.contains("'/api'"))

        val (pyWs, pyPaths) = WorkspaceEngine.initProjectTemplate(
            ws = VirtualWorkspace(),
            template = "fastapi",
            projectTitle = "ML API",
            extraDependencies = listOf("pydantic==2.10.0"),
        )
        assertTrue("requirements.txt" in pyPaths)
        assertTrue("app/main.py" in pyPaths)
        assertTrue("app/__init__.py" in pyPaths)
        assertTrue(".gitignore" in pyPaths)
        assertFalse(pyWs.files.containsKey("package.json"))
        assertTrue(pyWs.files.getValue("requirements.txt").content.contains("fastapi"))
        assertTrue(pyWs.files.getValue("requirements.txt").content.contains("pydantic==2.10.0"))
        assertEquals("app/main.py", WorkspaceEngine.pickEntryPath(pyWs.files))

        val (vanillaWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = VirtualWorkspace(),
            template = "vite-vanilla-ts",
            projectTitle = "Canvas Lab",
        )
        val vanillaPkg = JSONObject(vanillaWs.files.getValue("package.json").content)
        assertTrue(vanillaPkg.getJSONObject("devDependencies").has("@types/node"))

        val (nextWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = VirtualWorkspace(),
            template = "nextjs-app",
            projectTitle = "Next Portal",
        )
        assertTrue(nextWs.files.getValue("next.config.mjs").content.contains("unoptimized: true"))
    }

    @Test
    fun workspaceInitProjectTool_validatesDepsPreservesMemoryOnOverwriteAndSurfacesFailures() = runBlocking {
        val engine = newEngine()
        // 1. Reject malformed extraDependencies immediately
        val badDepRes = engine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject()
                .put("template", "vite-react-ts")
                .put("extraDependencies", JSONArray().put("react; rm -rf /")),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock"),
            latestUserPrompt = "init",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(badDepRes.ok)
        assertTrue(badDepRes.json.getString("error").contains("extraDependencies"))

        // 2. Reject workspace_init_project immediately when DAYTONA_API_KEY is missing
        var currentWs = VirtualWorkspace()
        val missingKeyRes = engine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject()
                .put("template", "python-fastapi")
                .put("projectTitle", "Invoice API"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = ""),
            latestUserPrompt = "buat api python",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(missingKeyRes.ok)
        assertTrue(missingKeyRes.json.optString("error").contains("DAYTONA_API_KEY"))

        // 3. Switching stack via static-html with overwrite = true cleans old files while keeping ADAM.md & .adam/memory.json and syncs to Daytona VM
        val syncEngine = newEngine(DaytonaClient(mockDaytonaHttp(execExitCode = 0, execOutput = "ok")))
        currentWs = WorkspaceEngine.upsertWorkspaceFile(currentWs, "app/main.py", "print('old')")
        currentWs = WorkspaceEngine.upsertWorkspaceFile(currentWs, "requirements.txt", "fastapi")
        currentWs = WorkspaceEngine.upsertWorkspaceFile(currentWs, "ADAM.md", "# Project Notes\n")
        currentWs = WorkspaceEngine.upsertWorkspaceFile(currentWs, ".adam/memory.json", """{"notes":["keep"]}""")
        val overwriteRes = syncEngine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject()
                .put("template", "static-html")
                .put("overwrite", true),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = "dt-mock"),
            latestUserPrompt = "ganti ke html",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Expected static-html VM sync init to succeed: ${overwriteRes.json}", overwriteRes.ok)
        assertEquals("daytona-vm-sync", overwriteRes.json.getString("mode"))
        assertTrue(currentWs.vmBacked)
        assertFalse(currentWs.files.containsKey("app/main.py"))
        assertFalse(currentWs.files.containsKey("requirements.txt"))
        assertTrue(currentWs.files.containsKey("index.html"))
        assertTrue(currentWs.files.containsKey("ADAM.md"))
        assertTrue(currentWs.files.containsKey(".adam/memory.json"))

        // 4. Re-running with overwrite = false sets alreadyInitialized
        currentWs = WorkspaceEngine.upsertWorkspaceFile(currentWs, "package.json", """{"name":"app"}""")
        val reInitRes = syncEngine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject().put("template", "static-html"),
            workspace = currentWs,
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = "dt-mock"),
            latestUserPrompt = "init lagi",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { currentWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(reInitRes.ok)
        assertTrue(reInitRes.json.optBoolean("alreadyInitialized"))

        // 5. Daytona npm 404 package error MUST fail fast (no silent fallback)
        val npm404Engine = newEngine(
            DaytonaClient(
                mockDaytonaHttp(
                    execOutput = "npm error code E404\nnpm error 404 Not Found - GET https://registry.npmjs.org/fake-pkg-404",
                    execExitCode = 1,
                ),
            ),
        )
        val npm404Res = npm404Engine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject()
                .put("template", "vite-react-ts")
                .put("extraDependencies", JSONArray().put("fake-pkg-404")),
            workspace = VirtualWorkspace(daytonaSandboxId = "sb-test"),
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = "dt-mock"),
            latestUserPrompt = "init",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(npm404Res.ok)
        assertTrue(npm404Res.json.getString("error").contains("extraDependencies") || npm404Res.json.getString("summary").contains("extraDependencies"))

        // 6. Daytona infra failure MUST fail cleanly (Daytona Only — no local instant-template fallback)
        val infraFailEngine = newEngine(DaytonaClient(mockDaytonaHttp(failSandboxLookup = true)))
        val infraFailRes = infraFailEngine.executeAgentTool(
            name = "workspace_init_project",
            args = JSONObject().put("template", "vite-react-ts"),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = "dt-mock"),
            latestUserPrompt = "init",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(infraFailRes.ok)
        assertFalse(infraFailRes.json.optBoolean("fallbackFromDaytona"))
        assertTrue(infraFailRes.json.optString("error").contains("Daytona", ignoreCase = true))
    }

    @Test
    fun manualConfigWriteEmitsScaffoldHintAndGuardsExcludePureBackendFromUiScreenshots() = runBlocking {
        val engine = newEngine()
        var ws = VirtualWorkspace()
        val writeRes = engine.executeAgentTool(
            name = "workspace_write_file",
            args = JSONObject()
                .put("path", "package.json")
                .put("content", """{"name":"manual"}"""),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMock"),
            latestUserPrompt = "tulis package.json",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(writeRes.ok)
        assertTrue(writeRes.json.optString("scaffoldHint").contains("workspace_init_project"))

        val mutating = setOf("workspace_init_project", "workspace_write_file")
        val apiTracker = BehavioralVerificationTracker()
        apiTracker.recordToolOutcome(
            "workspace_init_project",
            JSONObject().put("template", "python-fastapi"),
            AgentToolResult(true, JSONObject().put("template", "python-fastapi")),
            mutating,
        )
        assertTrue(apiTracker.wroteFilesInRun)
        assertFalse(apiTracker.wroteUiFilesInRun)

        val expressTracker = BehavioralVerificationTracker()
        expressTracker.recordToolOutcome(
            "workspace_init_project",
            JSONObject().put("template", "node-express-api"),
            AgentToolResult(true, JSONObject().put("template", "node-express-api")),
            mutating,
        )
        assertTrue(expressTracker.wroteFilesInRun)
        assertFalse(expressTracker.wroteUiFilesInRun)

        val fullstackTracker = BehavioralVerificationTracker()
        fullstackTracker.recordToolOutcome(
            "workspace_init_project",
            JSONObject().put("template", "fullstack-vite-express"),
            AgentToolResult(true, JSONObject().put("template", "fullstack-vite-express")),
            mutating,
        )
        assertTrue(fullstackTracker.wroteUiFilesInRun)

        val scratchpad = AgentWorkingScratchpad()
        scratchpad.recordToolOutcome(
            "workspace_init_project",
            JSONObject().put("template", "vite-react-ts"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("mode", "daytona-cli")
                    .put("template", "vite-react-ts")
                    .put("files", JSONArray().put("package.json").put("src/App.tsx")),
            ),
            ws,
        )
        val rendered = scratchpad.renderCompactBlock()
        assertTrue(rendered.contains("Scaffold proyek aktif: vite-react-ts"))
        assertTrue(rendered.contains("daytona-cli"))
    }

    @Test
    fun declarationsExposeAllFullstackAndVmTemplates() {
        val activeDecl = buildWorkspaceDeclarations()
            .first { it.getString("name") == "workspace_init_project" }
        val activeEnum = activeDecl
            .getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("template")
            .getJSONArray("enum")
        val activeList = (0 until activeEnum.length()).map { activeEnum.getString(it) }
        assertTrue("fullstack-vite-express" in activeList)
        assertTrue("python-fastapi" in activeList)
        assertTrue("nextjs-app" in activeList)
        assertTrue("static-html" in activeList)
    }

    @Test
    fun runChatStream_emergentRequiresDaytonaApiKeyFailFast() = runBlocking {
        val engine = newEngine()
        var errorMsg: String? = null
        var finished = false
        engine.runChatStream(
            model = "gemini-2.5-pro",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat app dashboard")),
            settings = AppSettings(apiKey = "AIzaMock", daytonaApiKey = "", demoMode = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(status: String) {}
                override fun onToolEvent(trace: com.adamstudio.workspace.data.model.ToolTraceItem) {}
                override fun onPlan(plan: com.adamstudio.workspace.data.model.EmergentPlan) {}
                override fun onClarification(clarification: com.adamstudio.workspace.data.model.EmergentClarification) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: com.adamstudio.workspace.data.model.GroundingMetadataInfo) {}
                override fun onUsage(usage: com.adamstudio.workspace.data.model.TokenUsage) {}
                override fun onIncomplete(reason: String, canRetry: Boolean) {}
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) { errorMsg = message }
            },
        )
        assertFalse(finished)
        assertTrue(errorMsg?.contains("DAYTONA_API_KEY") == true)
    }

    @Test
    fun daytonaInitTemplate_usesRelativeStageNameAndNodeCopyWithoutCpRn() = runBlocking {
        val capturedCommands = mutableListOf<String>()
        val client = DaytonaClient(
            mockDaytonaHttp(
                execExitCode = 0,
                execOutput = "__ADAM_INIT_OK__ package.json\n",
                capturedCommands = capturedCommands,
            ),
        )
        val res = client.initTemplateInSandbox(
            sandboxId = "sb-test",
            projectId = "proj-1",
            template = "vite-react-ts",
            projectTitle = "PineScript Studio AI",
            port = 5173,
            extraDependencies = emptyList(),
            installDeps = false,
            overwrite = false,
            apiKey = "dt_mock_test",
        )
        assertTrue("Expected Daytona initTemplateInSandbox to succeed: ${res.message}", res.ok)
        val scaffoldCmd = capturedCommands.firstOrNull { it.contains("create-vite@6") }.orEmpty()
        assertTrue("Expected create-vite command to be captured", scaffoldCmd.isNotBlank())
        assertTrue("Expected STAGE_NAME relative target inside STAGE_PARENT", scaffoldCmd.contains("STAGE_NAME=\"adam-stage-"))
        assertTrue("Expected create-vite invoked with relative \"\$STAGE_NAME\"", scaffoldCmd.contains("create-vite@6 \"\$STAGE_NAME\""))
        assertFalse("Must not use GNU-only cp -rn flag", scaffoldCmd.contains("cp -rn"))
        assertTrue("Expected portable Node CommonJS no-clobber copy", scaffoldCmd.contains("node --input-type=commonjs"))
        assertTrue("Node copy must preserve symlinks via isSymbolicLink()", scaffoldCmd.contains("e.isSymbolicLink()"))
        assertTrue("Node copy must recreate symlinks via symlinkSync/readlinkSync", scaffoldCmd.contains("fs.symlinkSync(fs.readlinkSync(a),b)"))
        assertTrue("Bash fallback must preserve symlinks with cp -Pp", scaffoldCmd.contains("cp -Pp"))
    }
}
