package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildVmTreeFindCommand
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.sanitizeSecretInOutput
import com.adamstudio.workspace.data.remote.streamSingleRound
import com.adamstudio.workspace.data.remote.summarizeToolArgs
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets
import java.util.Base64

class AuditFixesAndFeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun hasUnbalancedBraces_ignoresRegexLiteralsAndStringsWhileCatchingRealErrors() {
        val validWithRegex = """
            export function sanitize(input: string) {
              const bracesOnly = /\{|\}/g;
              const quant = input.replace(/\d{2,4}\/ok/, "x");
              const charClass = /[{}]/;
              return input.replace(bracesOnly, "").replace(quant, "").replace(charClass, "");
            }
        """.trimIndent()
        assertFalse(WorkspaceToolHelpers.hasUnbalancedBraces(validWithRegex))

        val brokenCode = """
            export function broken() {
              if (true) {
                if (false) {
                  return 1;
              }
        """.trimIndent()
        assertTrue(WorkspaceToolHelpers.hasUnbalancedBraces(brokenCode))
    }

    @Test
    fun verifyWorkspaceProject_avoidsUrlAndUiFalsePositivesAndSupportsJsonImports() {
        val cleanTodoApp = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"todo-app","dependencies":{"react":"^18.0.0"}}""",
                "json",
            ),
            "src/data/items.json" to WorkspaceFile(
                "src/data/items.json",
                """[{"id":1,"title":"Belajar Kotlin"}]""",
                "json",
            ),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                """
                    import items from '@/data/items.json';
                    export default function App() {
                      const docsUrl = "https://example.com//todo";
                      const rx = /\{|\}/g;
                      return <div data-url={docsUrl} data-rx={String(rx)}>{items.length} Todo List</div>;
                    }
                """.trimIndent(),
                "tsx",
            ),
        )
        val (okClean, reportClean) = WorkspaceToolHelpers.verifyWorkspaceProject(cleanTodoApp, daytonaActive = false)
        assertTrue("Clean Todo App with JSON import and regex should pass: $reportClean", okClean)

        val stubWithComment = cleanTodoApp.toMutableMap().apply {
            put(
                "src/App.tsx",
                WorkspaceFile(
                    "src/App.tsx",
                    """
                        // TODO: complete this UI
                        export default function App() { return <div>Stub</div>; }
                    """.trimIndent(),
                    "tsx",
                ),
            )
        }
        val (okStub, reportStub) = WorkspaceToolHelpers.verifyWorkspaceProject(stubWithComment, daytonaActive = false)
        assertFalse(okStub)
        @Suppress("UNCHECKED_CAST")
        val issues = reportStub["issues"] as List<String>
        assertTrue(issues.any { it.contains("TODO/FIXME") })
    }

    @Test
    fun parseProjectDiagnostics_parsesTscParenColonAndViteBuildErrors() {
        val rawOutput = """
            src/App.tsx(12,5): error TS2322: Type 'number' is not assignable to type 'string'.
            src/App.tsx(12,5): error TS2322: Type 'number' is not assignable to type 'string'.
            src/utils/calc.ts:8:3 - warning TS6133: 'unused' is declared but its value is never read.
            Unexpected token (4:12)
            file: /home/daytona/adam-app/src/components/Broken.tsx:4:12
        """.trimIndent()

        val diags = WorkspaceToolHelpers.parseProjectDiagnostics(rawOutput)
        assertEquals(3, diags.size)

        assertEquals("src/App.tsx", diags[0].file)
        assertEquals(12, diags[0].line)
        assertEquals(5, diags[0].column)
        assertEquals("TS2322", diags[0].code)
        assertEquals("error", diags[0].severity)

        assertEquals("src/utils/calc.ts", diags[1].file)
        assertEquals(8, diags[1].line)
        assertEquals("warning", diags[1].severity)
        assertEquals("TS6133", diags[1].code)

        assertEquals("src/components/Broken.tsx", diags[2].file)
        assertEquals(4, diags[2].line)
        assertEquals(12, diags[2].column)
        assertEquals("BUILD", diags[2].code)
    }

    @Test
    fun compileWorkspaceToHtml_includesJsonModulesAndVisualInspectorBridge() {
        val reactWs = VirtualWorkspace(
            projectId = "compiler-test",
            files = linkedMapOf(
                "src/data/config.json" to WorkspaceFile(
                    "src/data/config.json",
                    """{"brand":"Adam Studio","version":2}""",
                    "json",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    "import cfg from './data/config.json';\nexport default function App() { return <h1>{cfg.brand}</h1>; }",
                    "tsx",
                ),
            ),
            entryPath = "src/App.tsx",
        )
        val (reactHtml, mode) = WorkspaceEngine.compileWorkspaceToHtml(reactWs)
        assertEquals("react-tsx", mode)
        assertTrue(reactHtml.contains("window.__setAdamInspector"))
        assertTrue(reactHtml.contains("element-selected"))
        assertTrue(reactHtml.contains("""/\.json$/i.test(modPath)"""))

        // Decode embedded base64 payload to ensure src/data/config.json is bundled
        val b64Match = Regex("""\}\)\("([^"]+)"\);""").find(reactHtml)
        assertNotNull("Expected embedded base64 payload in compiled React HTML", b64Match)
        val decodedJson = String(Base64.getDecoder().decode(b64Match!!.groupValues[1]), StandardCharsets.UTF_8)
        val payloadObj = JSONObject(decodedJson)
        assertTrue(payloadObj.getJSONObject("modules").has("src/data/config.json"))

        // Static HTML mode must also include inspector bridge
        val htmlWs = VirtualWorkspace(
            projectId = "static-test",
            files = linkedMapOf(
                "index.html" to WorkspaceFile("index.html", "<!doctype html><html><head></head><body><h1>Hi</h1></body></html>", "html"),
            ),
            entryPath = "index.html",
        )
        val (staticHtml, staticMode) = WorkspaceEngine.compileWorkspaceToHtml(htmlWs)
        assertEquals("html", staticMode)
        assertTrue(staticHtml.contains("window.__setAdamInspector"))
        assertTrue(staticHtml.contains("element-selected"))
    }

    @Test
    fun executeAgentTool_reportsExplicitTruncationWarningsForBatchReadAndWrite() = runBlocking {
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        var ws = VirtualWorkspace(projectId = "batch-warn")

        // 18 files (> maxWriteBatch 16)
        val writeArr = JSONArray()
        for (i in 1..18) {
            writeArr.put(JSONObject().put("path", "src/F$i.ts").put("content", "export const v$i = $i;"))
        }
        val writeRes = engine.executeAgentTool(
            name = "workspace_write_files",
            args = JSONObject().put("files", writeArr),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "write 18",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(writeRes.ok)
        assertEquals(16, writeRes.json.getInt("count"))
        assertTrue(writeRes.json.getBoolean("truncated"))
        assertEquals(2, writeRes.json.getJSONArray("skippedPaths").length())
        assertEquals("src/F17.ts", writeRes.json.getJSONArray("skippedPaths").getString(0))
        assertTrue(writeRes.json.optString("warning").contains("src/F17.ts"))

        // 18 paths (> maxReadBatch 16)
        val readArr = JSONArray()
        for (i in 1..18) readArr.put(JSONObject().put("path", "src/F$i.ts"))
        val readRes = engine.executeAgentTool(
            name = "workspace_read_files",
            args = JSONObject().put("files", readArr),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(),
            latestUserPrompt = "read 18",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(readRes.ok)
        assertEquals(16, readRes.json.getJSONArray("files").length())
        assertTrue(readRes.json.getBoolean("truncated"))
        assertEquals(2, readRes.json.getJSONArray("skippedPaths").length())
        assertEquals("src/F17.ts", readRes.json.getJSONArray("skippedPaths").getString(0))
        assertTrue(readRes.json.optString("warning").contains("src/F17.ts"))
    }

    @Test
    fun executeAgentTool_checkProjectDiagnosticsAndScreenshotComparisonGroupAndHttpErrors() = runBlocking {
        val ssPayload = JSONObject()
            .put("ok", true)
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("width", 1440)
                        .put("height", 900)
                        .put("mimeType", "image/jpeg")
                        .put("base64Data", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)))
                        .put("documentTitle", "Demo")
                        .put("consoleErrors", JSONArray())
                        .put("pageErrors", JSONArray())
                        .put("httpErrors", JSONArray().put("500 http://127.0.0.1:5173/api/data"))
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 42),
                ),
            )
            .toString()

        var mockMode = "check_fail"
        val mockDaytonaHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val bodyJson = when {
                    url.endsWith("/sandbox/sb-test") -> """{"id":"sb-test","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-test"}"""
                    url.endsWith("/process/execute") -> {
                        if (mockMode == "check_fail") {
                            JSONObject()
                                .put("exitCode", 2)
                                .put("result", "src/App.tsx(7,14): error TS2304: Cannot find name 'Foo'.")
                                .toString()
                        } else {
                            JSONObject()
                                .put("exitCode", 0)
                                .put("result", "__ALIVE__\n__ADAM_SS_START__\n$ssPayload\n__ADAM_SS_END__")
                                .toString()
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val daytonaClient = DaytonaClient(httpClient = mockDaytonaHttp)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = daytonaClient,
        )

        var ws = VirtualWorkspace(
            projectId = "proj-qa",
            daytonaSandboxId = "sb-test",
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"app","scripts":{"build":"vite build"}}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App() { return <Foo />; }", "tsx"),
            ),
            entryPath = "src/App.tsx",
        )
        daytonaClient.markSyncedFiles("sb-test", "proj-qa", WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, null, ws.selectedPort))

        // 1. sandbox_check_project returns structured diagnostics
        val checkRes = engine.executeAgentTool(
            name = "sandbox_check_project",
            args = JSONObject().put("checkType", "typecheck"),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dtn_test_key"),
            latestUserPrompt = "check",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(checkRes.ok)
        assertEquals(1, checkRes.json.getInt("diagnosticCount"))
        val diag = checkRes.json.getJSONArray("diagnostics").getJSONObject(0)
        assertEquals("src/App.tsx", diag.getString("file"))
        assertEquals(7, diag.getInt("line"))
        assertEquals("TS2304", diag.getString("code"))

        // 2. sandbox_capture_screenshot honors qaComparisonGroupOverride & flags httpErrors
        mockMode = "screenshot"
        var capturedGroup = ""
        val ssRes = engine.executeAgentTool(
            name = "sandbox_capture_screenshot",
            args = JSONObject().put("phase", "after").put("viewports", JSONArray().put("desktop")),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dtn_test_key"),
            latestUserPrompt = "qa",
            isResumeTurn = false,
            explicitResetRequested = false,
            qaComparisonGroupOverride = "qa-proj-qa-run1-r2",
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
            onScreenshotCaptured = { _, _, _, _, _, group -> capturedGroup = group },
        )
        assertTrue("Screenshot tool should succeed: ${ssRes.json}", ssRes.ok)
        assertEquals("qa-proj-qa-run1-r2", ssRes.json.getString("comparisonGroup"))
        assertEquals("qa-proj-qa-run1-r2:desktop", capturedGroup)
        assertTrue(ssRes.json.getBoolean("hasVisualOrRuntimeIssues"))
        val cap0 = ssRes.json.getJSONArray("captures").getJSONObject(0)
        assertEquals(1, cap0.getJSONArray("httpErrors").length())
        assertTrue(ssRes.multimodalImages.first().caption.contains("httpErrors=1"))
    }

    @Test
    fun streamSingleRound_preservesThoughtAndThoughtSignaturePartsForFunctionCalling() = runBlocking {
        val sseStream = buildString {
            append("data: ")
            append(
                JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("thought", true)
                                            .put("text", "Planning tool step...")
                                            .put("thoughtSignature", "sig_thought_1"),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("functionCall", JSONObject().put("name", "workspace_list_files").put("args", JSONObject()))
                                            .put("thoughtSignature", "sig_fc_2"),
                                    )
                                    .put(
                                        JSONObject().put("thought_signature", "sig_tail_3"),
                                    ),
                            ),
                        ).put("finishReason", "STOP"),
                    ),
                ).toString(),
            )
            append("\n\n")
        }

        val mockStreamHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseStream.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
            streamClient = mockStreamHttp,
        )

        val thoughts = StringBuilder()
        val round = engine.streamSingleRound(
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("AIzaTestKey123456"),
            contents = JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "hi"))),
            ),
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = true,
            thinkingLevel = ThinkingLevel.LOW,
            functionDeclarations = JSONArray(buildWorkspaceDeclarations()),
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = false,
            fallbackModel = "",
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) { thoughts.append(text) }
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

        assertTrue(round.ok)
        assertEquals("Planning tool step...", thoughts.toString())
        assertEquals(1, round.functionCalls.size)
        assertEquals(3, round.modelPartsJson.length())
        assertEquals("sig_thought_1", round.modelPartsJson.getJSONObject(0).getString("thoughtSignature"))
        assertEquals("sig_fc_2", round.modelPartsJson.getJSONObject(1).getString("thoughtSignature"))
        assertEquals("sig_tail_3", round.modelPartsJson.getJSONObject(2).getString("thought_signature"))
    }

    @Test
    fun daytonaAndGitHubSecurityAndEncodingHelpers_scrubSecretsExcludeNoiseAndEncodeSpaces() = runBlocking {
        val rawErr = "fatal: could not clone https://x-access-token:ghp_SuperSecret99@github.com/org/repo.git (token ghp_SuperSecret99)"
        val scrubbed = sanitizeSecretInOutput(rawErr, "ghp_SuperSecret99")
        assertFalse(scrubbed.contains("ghp_SuperSecret99"))
        assertTrue(scrubbed.contains("x-access-token:***"))

        val findCmd = buildVmTreeFindCommand("\$HOME/adam-app", "\$HOME/adam-app")
        listOf(".git", "node_modules", "dist", ".next", ".turbo", "coverage", "out", ".cache", "build", ".vite").forEach { dir ->
            assertTrue("Expected find command to exclude $dir", findCmd.contains("! -path '*/$dir/*'"))
        }

        var capturedUrl = ""
        val mockGhHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("hello file".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val gh = GitHubClient(httpClient = mockGhHttp)
        val content = gh.fetchRawFile("adam", "repo", "main", "docs/my spec file.md", "ghp_tok")
        assertEquals("hello file", content)
        assertTrue("Space must encode as %20, not +: $capturedUrl", capturedUrl.contains("/contents/docs/my%20spec%20file.md"))
        assertFalse(capturedUrl.contains("+spec+"))
    }

    @Test
    fun workspaceGitEngine_commitHistoryDiffAndRestoreRoundtrip() = runBlocking {
        val filesDir = tempFolder.newFolder("files")
        val convId = "conv-git-test"

        val v1Files = linkedMapOf(
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export const v = 1;", "tsx"),
        )
        val c1 = WorkspaceGitEngine.commitWorkspaceSnapshot(filesDir, convId, v1Files, "auto(pre-agent): snap 1").getOrThrow()

        val v2Files = linkedMapOf(
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export const v = 2;", "tsx"),
            "src/New.tsx" to WorkspaceFile("src/New.tsx", "export const n = true;", "tsx"),
        )
        val c2 = WorkspaceGitEngine.commitWorkspaceSnapshot(filesDir, convId, v2Files, "auto(emergent): snap 2").getOrThrow()

        val history = WorkspaceGitEngine.getCommitHistory(filesDir, convId)
        assertEquals(2, history.size)
        assertEquals(c2.commitId, history[0].commitId)
        assertEquals(c1.commitId, history[1].commitId)

        val diffs = WorkspaceGitEngine.getCommitUnifiedDiffs(filesDir, convId, c2.commitId)
        assertTrue(diffs.any { it.path == "src/App.tsx" && it.addedLines >= 1 && it.removedLines >= 1 })
        assertTrue(diffs.any { it.path == "src/New.tsx" && it.status == "added" })

        val restored = WorkspaceGitEngine.loadFilesAtCommit(filesDir, convId, c1.commitId).getOrThrow()
        assertEquals(1, restored.size)
        assertEquals("export const v = 1;", restored["src/App.tsx"])
    }

    @Test
    fun geminiToolDeclarations_includesSandboxCheckProjectOnlyWhenDaytonaEnabled() {
        val workspaceNames = buildWorkspaceDeclarations().map { it.getString("name") }
        assertFalse("sandbox_check_project" in workspaceNames)

        val daytonaNames = buildDaytonaDeclarations().map { it.getString("name") }
        assertTrue("sandbox_check_project" in daytonaNames)

        val summary = summarizeToolArgs(
            "sandbox_check_project",
            JSONObject().put("checkType", "typecheck"),
        )
        assertEquals("typecheck", summary)
    }
}
