package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.subagent.runIsolatedSubAgent
import com.adamstudio.workspace.harness.tools.WorkspaceInitProjectTool
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HarnessBuilderFinalE2eTest {

    private fun isCommandAvailable(cmd: String, arg: String = "--version"): Boolean = try {
        val proc = ProcessBuilder(cmd, arg).redirectErrorStream(true).start()
        proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    private fun mockDaytonaRuntime(
        onExec: (String) -> Pair<Int, String> = { 0 to "ok" },
    ): HarnessRuntime {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val bodyText = buf.readUtf8()
                val body = when {
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-final"}"""
                    url.endsWith("/process/execute") -> {
                        val cmd = JSONObject(bodyText).optString("command").replace("'\\''", "'")
                        val (code, out) = onExec(cmd)
                        JSONObject().put("exitCode", code).put("result", out).toString()
                    }
                    else -> """{"id":"sb-final","state":"started"}"""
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
        return HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, client),
            gitHubClient = GitHubClient(client),
            daytonaClient = DaytonaClient(client),
            streamClient = client,
            quickClient = client,
            activeCalls = mutableSetOf(),
        )
    }

    @Test
    fun starterTemplates_passHarnessSpecAuditGuardWithPerfectScore() {
        listOf("ts-agent-harness", "python-agent-harness", "spec-only-harness").forEach { tpl ->
            val (ws, _) = WorkspaceEngine.initProjectTemplate(
                ws = WorkspaceEngine.createEmptyWorkspace(),
                template = tpl,
                projectTitle = "Audit $tpl",
                overwrite = true,
            )
            val report = HarnessSpecAuditGuard.auditWorkspace(ws.files)
            assertTrue("Template $tpl must pass audit: ${report.blockingIssues}", report.ok)
            assertEquals("Template $tpl must have zero advisories: ${report.advisories}", emptyList<String>(), report.advisories)
            assertEquals("Template $tpl must score 100", 100, report.score)
            assertFalse("Template $tpl must be headless", report.hasWebUi)
        }
    }

    @Test
    fun workspaceInit_pythonExtraDepsInstallFailureRecoveryAndDeduplication() = runBlocking {
        // Deduplication inside requirements.txt and pyproject.toml
        val (pyDedup, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Dedup",
            extraDependencies = listOf("httpx>=0.27", "httpx>=0.27", "pydantic>=2.0"),
            overwrite = true,
        )
        val reqLines = pyDedup.files.getValue("requirements.txt").content.lines().filter { it.trim() == "httpx>=0.27" }
        assertEquals("Duplicate dependency must appear only once in requirements.txt", 1, reqLines.size)
        assertEquals(
            1,
            Regex("httpx>=0\\.27").findAll(pyDedup.files.getValue("pyproject.toml").content).count(),
        )

        // installDeps=false adds to manifest with honest hint and does NOT run pip install
        val pipCmds = mutableListOf<String>()
        var failPip = true
        var lastWs: VirtualWorkspace? = null
        val runtime = mockDaytonaRuntime { cmd ->
            if (cmd.contains("pip install")) {
                pipCmds.add(cmd)
                if (failPip) 2 to "No matching distribution found for bad-pkg" else 0 to "Successfully installed"
            } else {
                0 to "ok"
            }
        }
        val skipInstallRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "python-agent-harness")
                .put("extraDependencies", JSONArray(listOf("httpx>=0.27")))
                .put("installDeps", false),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertTrue(skipInstallRes.ok)
        assertFalse(skipInstallRes.json.optBoolean("installAttempted", true))
        assertFalse(skipInstallRes.json.optBoolean("installDeps", true))
        assertTrue(skipInstallRes.json.optString("hint").contains("belum di-install"))
        assertTrue(pipCmds.isEmpty())

        // installDeps=true failure -> honest ok=false, workspace still updated
        val failRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "python-agent-harness")
                .put("extraDependencies", JSONArray(listOf("bad-pkg")))
                .put("installDeps", true),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
                onWorkspaceUpdate = { lastWs = it },
            ),
        )
        assertFalse(failRes.ok)
        assertTrue(failRes.json.optBoolean("installAttempted", false))
        assertFalse(failRes.json.optBoolean("installDeps", true))
        assertTrue(failRes.json.optString("output").contains("No matching distribution"))
        assertNotNull(lastWs)
        assertTrue(pipCmds.single().contains("pip install -r requirements.txt"))

        // installDeps=true success -> ok=true, installDeps=true
        failPip = false
        val passRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "python-agent-harness")
                .put("extraDependencies", JSONArray(listOf("httpx>=0.27")))
                .put("installDeps", true),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertTrue(passRes.ok)
        assertTrue(passRes.json.optBoolean("installAttempted", false))
        assertTrue(passRes.json.optBoolean("installDeps", false))

        // static-html with extraDependencies reports ignoredDependencies honestly
        val staticRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "static-html")
                .put("extraDependencies", JSONArray(listOf("axios"))),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.EMERGENT,
            ),
        )
        assertTrue(staticRes.ok)
        assertFalse(staticRes.json.optBoolean("installDeps", true))
        assertEquals("axios", staticRes.json.getJSONArray("ignoredDependencies").getString(0))
    }

    @Test
    fun auditGuard_exhaustiveLexingSecretsToolParityAndSpecOnlyEvalChecks() {
        val base = mapOf(
            "AGENT_HARNESS.md" to WorkspaceFile(
                "AGENT_HARNESS.md",
                "# Spec\n## Role\nPersona\n## Loop\nWorkflow\n## Tools\n`inspect_status`\n## Guards\nSafety\n",
                "markdown",
            ),
            "README.md" to WorkspaceFile("README.md", "# Readme\n", "markdown"),
            "src/dry-run.ts" to WorkspaceFile(
                "src/dry-run.ts",
                "import assert from 'node:assert'; assert.ok(true); console.log('done');",
                "typescript",
            ),
        )

        // Block comment loop words & Python triple-quoted docstring do NOT trigger loop blocker
        val proseOnly = base + mapOf(
            "src/a.ts" to WorkspaceFile(
                "src/a.ts",
                "/* while (true) for (let i=0; i<1; i++) repeat this */\nexport const desc = `for user repeat once`;\n",
                "typescript",
            ),
            "src/b.py" to WorkspaceFile(
                "src/b.py",
                "\"\"\"for user in list: while running repeat step\"\"\"\ndef ok():\n    return 1\n",
                "python",
            ),
        )
        assertTrue(HarnessSpecAuditGuard.auditWorkspace(proseOnly).ok)

        // Block comment /* FIXME */ and line-comment catch (e) { // swallowed } ARE caught
        val blockFixme = HarnessSpecAuditGuard.auditWorkspace(
            base + mapOf("src/fix.ts" to WorkspaceFile("src/fix.ts", "/* FIXME: handle timeout */\nexport const a = 1;", "typescript")),
        )
        assertFalse(blockFixme.ok)
        assertTrue(blockFixme.blockingIssues.any { it.contains("fix.ts") })

        val lineCommentCatch = HarnessSpecAuditGuard.auditWorkspace(
            base + mapOf("src/swallow.ts" to WorkspaceFile("src/swallow.ts", "try { x(); } catch (e) { // ignore\n}", "typescript")),
        )
        assertFalse(lineCommentCatch.ok)
        assertTrue(lineCommentCatch.blockingIssues.any { it.contains("swallow.ts") })

        // Multiple secret formats across non-runtime config files (.yaml, .toml, .sh, .json, .md)
        val fakeOpenAi = "sk-proj-" + "1234567890abcdefghijklmno"
        val fakeAnthropic = "sk-ant-" + "1234567890abcdefghijklmno"
        val fakeStripeRk = "rk_live_" + "1234567890abcdefghij"
        val fakeSlack = "xoxb-" + "1234567890-abcdefghijklmno"
        val fakeGhp = "ghp_" + "1234567890abcdefghijklmnop"
        val fakeGcp = "AIza" + "SyFakeBinaryBytes12345678901234567890"
        val secretSamples = listOf(
            "config.yaml" to "openai: $fakeOpenAi",
            "settings.toml" to "anthropic = \"$fakeAnthropic\"",
            "deploy.sh" to "export STRIPE_RK=$fakeStripeRk",
            "slack.json" to """{"token":"$fakeSlack"}""",
            "notes.md" to "leaked $fakeGhp",
        )
        secretSamples.forEach { (path, content) ->
            val r = HarnessSpecAuditGuard.auditWorkspace(
                base + mapOf(
                    "src/ok.ts" to WorkspaceFile("src/ok.ts", "export const ok = true;", "typescript"),
                    path to WorkspaceFile(path, content, "text"),
                ),
            )
            assertFalse("Expected secret in $path to fail audit", r.ok)
            assertTrue("Expected $path in blockingIssues: ${r.blockingIssues}", r.blockingIssues.any { it.contains(path) })
        }

        // False-positive guard: binary extensions and tests/ fixtures skipped from secret scan
        val safeBinaryAndFixture = base + mapOf(
            "src/ok.ts" to WorkspaceFile("src/ok.ts", "export const ok = true;", "typescript"),
            "tests/secret_fixture.txt" to WorkspaceFile("tests/secret_fixture.txt", fakeGhp, "text"),
            "assets/logo.png" to WorkspaceFile("assets/logo.png", fakeGcp, "text"),
        )
        assertTrue(HarnessSpecAuditGuard.auditWorkspace(safeBinaryAndFixture).ok)

        // Long snake_case tool parity check (6 segments) -> advisory when undocumented, clean when documented
        val longToolName = "search_github_issue_comments_by_author_id"
        val parityMissing = HarnessSpecAuditGuard.auditWorkspace(
            base + mapOf(
                "src/tools.ts" to WorkspaceFile(
                    "src/tools.ts",
                    """export const tool = { name: "$longToolName", isReadOnly: true, inputSchema: { required: [] } };""",
                    "typescript",
                ),
            ),
        )
        assertTrue(parityMissing.advisories.any { it.contains(longToolName) })

        val parityFixed = HarnessSpecAuditGuard.auditWorkspace(
            (base + mapOf(
                "AGENT_HARNESS.md" to WorkspaceFile(
                    "AGENT_HARNESS.md",
                    base.getValue("AGENT_HARNESS.md").content + "\n`$longToolName`\n",
                    "markdown",
                ),
                "src/tools.ts" to WorkspaceFile(
                    "src/tools.ts",
                    """export const tool = { name: "$longToolName", isReadOnly: true, inputSchema: { required: [] } };""",
                    "typescript",
                ),
            )),
        )
        assertFalse(parityFixed.advisories.any { it.contains(longToolName) })

        // Spec-only invalid eval-scenarios.json triggers advisory; valid JSON clears it
        val badEval = HarnessSpecAuditGuard.auditWorkspace(
            mapOf(
                "AGENT_HARNESS.md" to base.getValue("AGENT_HARNESS.md"),
                "README.md" to base.getValue("README.md"),
                "harness.schema.json" to WorkspaceFile("harness.schema.json", """{"type":"object"}""", "json"),
                "eval-scenarios.json" to WorkspaceFile("eval-scenarios.json", """{"scenarios":[]}""", "json"),
            ),
        )
        assertTrue(badEval.isSpecOnly)
        assertTrue(badEval.advisories.any { it.contains("eval-scenarios.json") })

        val goodEval = HarnessSpecAuditGuard.auditWorkspace(
            mapOf(
                "AGENT_HARNESS.md" to base.getValue("AGENT_HARNESS.md"),
                "README.md" to base.getValue("README.md"),
                "harness.schema.json" to WorkspaceFile("harness.schema.json", """{"type":"object"}""", "json"),
                "eval-scenarios.json" to WorkspaceFile("eval-scenarios.json", """{"scenarios":[{"id":"s1"}]}""", "json"),
            ),
        )
        assertFalse(goodEval.advisories.any { it.contains("eval-scenarios.json") })

        // vmFileTree-only runtime file marks workspace non-spec-only with advisory
        val vmRuntimeOnly = HarnessSpecAuditGuard.auditWorkspace(
            files = mapOf("AGENT_HARNESS.md" to base.getValue("AGENT_HARNESS.md")),
            vmFileTree = listOf("src/loop.ts", "README.md"),
        )
        assertFalse(vmRuntimeOnly.isSpecOnly)
        assertTrue(vmRuntimeOnly.advisories.any { it.contains("belum termuat lokal") })

        // Negation & package.json devDependencies/peerDependencies/malformed JSON
        assertFalse(HarnessSpecAuditGuard.hasDetectedWebUi(emptyMap(), userPrompt = "Build headless agent without dashboard or react frontend"))
        assertFalse(HarnessSpecAuditGuard.hasDetectedWebUi(emptyMap(), userPrompt = "Build CLI agent without Next.js / React frontend"))
        assertFalse(HarnessSpecAuditGuard.hasDetectedWebUi(emptyMap(), userPrompt = "Audit proyek Next.js / React secara CLI"))
        assertTrue(HarnessSpecAuditGuard.hasDetectedWebUi(emptyMap(), userPrompt = "Audit proyek backend. Buat halaman React"))
        assertTrue(HarnessSpecAuditGuard.hasDetectedWebUi(emptyMap(), userPrompt = "Bangun halaman web dengan frontend React"))
        assertTrue(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                mapOf("package.json" to WorkspaceFile("package.json", """{"devDependencies":{"tailwindcss":"^4.0.0"}}""", "json")),
            ),
        )
        assertFalse(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                mapOf("package.json" to WorkspaceFile("package.json", "{not-valid-json", "json")),
            ),
        )
    }

    @Test
    fun verifyProject_enforcesHarnessAuditAcrossBuildTypecheckLintAliasStaticAndIsolatesTestFailure() = runBlocking {
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "All CheckTypes",
            overwrite = true,
        )
        val brokenWs = tsWs.copy(files = tsWs.files.filterKeys { it != "AGENT_HARNESS.md" })
        var execExit = 0
        var execOut = "ok\n__ADAM_CHECK_OK__\n"
        val runtime = mockDaytonaRuntime { cmd ->
            if (cmd.contains("__ADAM_CHECK_OK__")) execExit to execOut else 0 to "ok"
        }

        // alias & static both expose hasHarnessAuditBlockers + harnessAuditBlockers
        listOf("workspace_self_review" to JSONObject(), "workspace_verify_project" to JSONObject().put("checkType", "static")).forEach { (name, args) ->
            val res = WorkspaceVerifyProjectTool.execute(
                toolName = name,
                args = args,
                ctx = HarnessToolContext(
                    runtime = runtime,
                    workspace = brokenWs,
                    githubProject = null,
                    attachmentFiles = emptyMap(),
                    settings = AppSettings(daytonaApiKey = "dt-test"),
                    builderMode = BuilderMode.HARNESS_BUILDER,
                ),
            )
            assertFalse("$name must fail on missing AGENT_HARNESS.md", res.ok)
            assertTrue(res.json.optBoolean("hasHarnessAuditBlockers", false))
            assertTrue((res.json.optJSONArray("harnessAuditBlockers")?.length() ?: 0) > 0)
        }

        // build, typecheck, lint fail when harnessAudit fails even with VM exit 0, then pass when fixed
        listOf("build", "typecheck", "lint").forEach { ct ->
            val tracker = BehavioralVerificationTracker(isHarnessBuilderMode = true, harnessHasWebUi = false)
            tracker.recordToolOutcome("workspace_init_project", JSONObject().put("template", "ts-agent-harness"), AgentToolResult(true, JSONObject().put("ok", true)))

            val bad = WorkspaceVerifyProjectTool.execute(
                toolName = "workspace_verify_project",
                args = JSONObject().put("checkType", ct),
                ctx = HarnessToolContext(
                    runtime = runtime,
                    workspace = brokenWs,
                    githubProject = null,
                    attachmentFiles = emptyMap(),
                    settings = AppSettings(daytonaApiKey = "dt-test"),
                    builderMode = BuilderMode.HARNESS_BUILDER,
                ),
            )
            assertFalse("checkType=$ct must fail when harnessAudit fails", bad.ok)
            assertTrue(bad.json.optBoolean("hasHarnessAuditBlockers", false))
            assertTrue(bad.json.optString("issues").contains("[harnessAudit]"))
            assertTrue(bad.json.optString("summary").contains("harnessAudit"))

            tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", ct), bad)
            assertFalse(tracker.vmBuildPassedInRun)
            assertTrue(tracker.hasSelfReviewBlockers)

            val good = WorkspaceVerifyProjectTool.execute(
                toolName = "workspace_verify_project",
                args = JSONObject().put("checkType", ct),
                ctx = HarnessToolContext(
                    runtime = runtime,
                    workspace = tsWs,
                    githubProject = null,
                    attachmentFiles = emptyMap(),
                    settings = AppSettings(daytonaApiKey = "dt-test"),
                    builderMode = BuilderMode.HARNESS_BUILDER,
                ),
            )
            assertTrue("checkType=$ct must pass once AGENT_HARNESS.md restored: ${good.json}", good.ok)
            assertFalse(good.json.optBoolean("hasHarnessAuditBlockers", true))
            tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", ct), good)
            assertFalse(tracker.hasSelfReviewBlockers)
            assertTrue(tracker.selfReviewBlockersInRun.isEmpty())
        }

        // Real test failure (exit 5) with clean harnessAudit -> testPassedInRun=false, hasSelfReviewBlockers=false
        execExit = 5
        execOut = "FAIL dry-run assertion\n"
        val tracker = BehavioralVerificationTracker(isHarnessBuilderMode = true, harnessHasWebUi = false)
        val realTestFail = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "test"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = tsWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse(realTestFail.ok)
        assertFalse(realTestFail.json.optBoolean("hasHarnessAuditBlockers", true))
        assertFalse(realTestFail.json.optBoolean("testPassed", true))
        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "test"), realTestFail)
        assertFalse(tracker.testPassedInRun)
        assertFalse(tracker.hasSelfReviewBlockers)
    }

    @Test
    fun orchestrator_refreshesSystemPromptOnWebUiAddAndRevertAndTailorsSpecOnlyVerifyGate() = runBlocking {
        // 1. Dynamic sysPrompt transitions: headless -> Web UI added -> accidental UI deleted -> headless again
        val capturedSysPrompts = mutableListOf<String>()
        var round = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-dyn"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-dyn","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(body.toResponseBody("application/json".toMediaType())).build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = JSONObject(buf.readUtf8())
                val sysText = reqJson.optJSONObject("systemInstruction")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                capturedSysPrompts.add(sysText)

                val sse = when (round++) {
                    0 -> {
                        val args = JSONObject().put(
                            "files",
                            JSONArray().put(
                                JSONObject().put("path", "src/Dashboard.tsx")
                                    .put("content", "export function Dashboard() { return <section>UI</section>; }"),
                            ),
                        )
                        "data: " + JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put(
                                        "parts",
                                        JSONArray().put(
                                            JSONObject().put("functionCall", JSONObject().put("name", "workspace_write_files").put("args", args)),
                                        ),
                                    ),
                                ),
                            ),
                        ) + "\n\n"
                    }
                    1 -> {
                        val args = JSONObject().put(
                            "files",
                            JSONArray().put(JSONObject().put("path", "src/Dashboard.tsx").put("delete", true)),
                        )
                        "data: " + JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put(
                                        "parts",
                                        JSONArray().put(
                                            JSONObject().put("functionCall", JSONObject().put("name", "workspace_write_files").put("args", args)),
                                        ),
                                    ),
                                ),
                            ),
                        ) + "\n\n"
                    }
                    else -> """data: {"candidates":[{"content":{"parts":[{"text":"Selesai."}]},"finishReason":"STOP"}]}""" + "\n\n"
                }
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val journals = mutableListOf<PersistedAgentRunJournal>()
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Bangun CLI agent harness headless")),
            settings = AppSettings(apiKey = "AIzaDynamicPromptTest1234567890", daytonaApiKey = "dt-test"),
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspaceInitial = VirtualWorkspace(projectId = "hrn-dyn-sys"),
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
                override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) { journals.add(journal) }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )
        assertTrue("Expected at least 3 Gemini rounds, got ${capturedSysPrompts.size}", capturedSysPrompts.size >= 3)
        assertTrue("Round 0 must be headless", capturedSysPrompts[0].contains("LEWATI audit browser screenshot"))
        assertTrue("Round 1 must refresh prompt to Web UI mode", capturedSysPrompts[1].contains("memiliki Web UI/Dashboard"))
        assertTrue("Round 2 must revert prompt back to headless after UI file deletion", capturedSysPrompts[2].contains("LEWATI audit browser screenshot"))
        assertFalse("Final journal must reflect reverted harnessHasWebUiInRun=false", journals.last().harnessHasWebUiInRun)

        // 2. Spec-only verify gate asks for checkType="all" / workspace_self_review, NOT checkType="test"
        val specContentsCaptured = mutableListOf<String>()
        var specRound = 0
        val (specWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "spec-only-harness",
            projectTitle = "Spec Gate",
            overwrite = true,
        )
        val specHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-spec"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-spec","state":"started"}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(body.toResponseBody("application/json".toMediaType())).build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                specContentsCaptured.add(buf.readUtf8())
                val sse = when (specRound++) {
                    0 -> {
                        val args = JSONObject().put(
                            "files",
                            JSONArray().put(
                                JSONObject().put("path", "AGENT_HARNESS.md")
                                    .put("content", specWs.files.getValue("AGENT_HARNESS.md").content + "\nUpdated.\n"),
                            ),
                        )
                        "data: " + JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put(
                                        "parts",
                                        JSONArray().put(
                                            JSONObject().put("functionCall", JSONObject().put("name", "workspace_write_files").put("args", args)),
                                        ),
                                    ),
                                ),
                            ),
                        ) + "\n\n"
                    }
                    else -> """data: {"candidates":[{"content":{"parts":[{"text":"Done."}]},"finishReason":"STOP"}]}""" + "\n\n"
                }
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
            }
            .build()
        val specEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, specHttp),
            gitHubClient = GitHubClient(specHttp),
            daytonaClient = DaytonaClient(specHttp),
            streamClient = specHttp,
            quickClient = specHttp,
        )
        specEngine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u2", role = "user", content = "Perbarui spesifikasi AGENT_HARNESS.md")),
            settings = AppSettings(apiKey = "AIzaSpecGateTest1234567890", daytonaApiKey = "dt-test"),
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspaceInitial = specWs,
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
        val gateText = specContentsCaptured.firstNotNullOfOrNull { rawBody ->
            val contents = JSONObject(rawBody).optJSONArray("contents") ?: return@firstNotNullOfOrNull null
            (0 until contents.length()).firstNotNullOfOrNull { i ->
                val parts = contents.optJSONObject(i)?.optJSONArray("parts") ?: return@firstNotNullOfOrNull null
                (0 until parts.length()).firstNotNullOfOrNull { j ->
                    parts.optJSONObject(j)?.optString("text")?.takeIf { it.contains("HARNESS VERIFICATION GATE") }
                }
            }
        }
        assertNotNull("Expected verify gate injection on spec-only early finish", gateText)
        assertTrue("Spec-only gate must mention workspace_self_review/checkType=all: $gateText", gateText!!.contains("workspace_self_review"))
        assertFalse("Spec-only gate must NOT instruct checkType=test: $gateText", gateText.contains("checkType=\"test\""))
    }

    @Test
    fun subAgent_blocksUiSkillLeakOnHeadlessHarnessEvenWithDesignContract() = runBlocking {
        val capturedSubSys = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val sysText = JSONObject(buf.readUtf8())
                    .optJSONObject("systemInstruction")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                capturedSubSys.add(sysText)
                val sse = """data: {"candidates":[{"content":{"parts":[{"text":"Audit done."}]},"finishReason":"STOP"}]}""" + "\n\n"
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
            }
            .build()
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = mutableSetOf(),
        )
        val headlessWithContract = VirtualWorkspace(
            files = mapOf("src/loop.ts" to WorkspaceFile("src/loop.ts", "export const maxRounds = 4;", "typescript")),
            plan = EmergentPlan(title = "CLI Harness", summary = "Headless", designContract = "Clean terminal logs"),
        )
        runIsolatedSubAgent(
            runtime = runtime,
            role = "worker_implementer",
            goal = "Refactor loop guards",
            scopePaths = listOf("src/loop.ts"),
            maxRounds = 2,
            preferredModel = "gemini-2.5-flash",
            workspace = headlessWithContract,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaSubAgentTest1234567890"),
            latestUserPrompt = "Refactor CLI harness tanpa web UI",
            onUsage = {},
            onStatus = {},
            builderMode = BuilderMode.HARNESS_BUILDER,
        )
        assertFalse(
            "Headless HARNESS_BUILDER sub-agent must NOT receive Web UI design skill",
            capturedSubSys.last().contains("FRONTEND MODULARITY"),
        )

        val uiWorkspace = headlessWithContract.copy(
            files = headlessWithContract.files + mapOf("index.html" to WorkspaceFile("index.html", "<html></html>", "html")),
        )
        runIsolatedSubAgent(
            runtime = runtime,
            role = "worker_implementer",
            goal = "Update monitor page",
            scopePaths = listOf("src/loop.ts"),
            maxRounds = 2,
            preferredModel = "gemini-2.5-flash",
            workspace = uiWorkspace,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaSubAgentTest1234567890"),
            latestUserPrompt = "Perbarui halaman monitoring",
            onUsage = {},
            onStatus = {},
            builderMode = BuilderMode.HARNESS_BUILDER,
        )
        assertTrue(
            "UI-enabled HARNESS_BUILDER sub-agent MUST receive Web UI design skill",
            capturedSubSys.last().contains("FRONTEND MODULARITY"),
        )
    }

    @Test
    fun emittedTsAndPythonEdgeCases_validateParallelOverlapFiniteNumbersEnumsAndDuplicateFlags() {
        // 1. TypeScript edge cases in Node 22
        assumeTrue("node 22+ required", isCommandAvailable("node"))
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Edge TS",
            overwrite = true,
        )
        val tmpTs = Files.createTempDirectory("adam-hrn-ts-edge-").toFile()
        try {
            tsWs.files.forEach { (rel, file) ->
                val target = File(tmpTs, rel)
                target.parentFile?.mkdirs()
                val content = if (rel.endsWith(".ts")) {
                    file.content.replace(Regex("""from\s+"(\./[^"]+)\.js""""), """from "$1.ts"""")
                } else {
                    file.content
                }
                target.writeText(content)
            }
            File(tmpTs, "src/edge-check.ts").writeText(
                """
                import assert from "node:assert/strict";
                import { validateArgs } from "./guards.ts";
                import { runAgentLoop } from "./loop.ts";
                import { ToolRegistry } from "./tools.ts";
                import { DryRunStubTransport } from "./transport.ts";

                // Reject tool marked both readOnly and mutating
                assert.throws(() => new ToolRegistry([{
                  name: "bad_tool", description: "bad", isReadOnly: true, isMutating: true,
                  inputSchema: { required: [], properties: {} }, async execute() { return { ok: true, output: {} }; }
                }]));

                // Validate finite number, integer, enum
                const schemaTool = {
                  name: "cfg_tool", description: "cfg", isReadOnly: true, isMutating: false,
                  inputSchema: { required: ["mode"], properties: { mode: { type: "string", enum: ["a", "b"] }, n: { type: "number" }, i: { type: "integer" } } },
                  async execute() { return { ok: true, output: {} }; }
                };
                assert.equal(validateArgs(schemaTool, { mode: "c" }).ok, false);
                assert.equal(validateArgs(schemaTool, { mode: "a", n: Number.POSITIVE_INFINITY }).ok, false);
                assert.equal(validateArgs(schemaTool, { mode: "a", i: 1.5 }).ok, false);
                assert.equal(validateArgs(schemaTool, { mode: "a", n: 2.5, i: 3 }).ok, true);

                // Prove consecutive readOnly calls run in parallel via Promise.all
                let arrived = 0;
                let release: () => void = () => {};
                const gate = new Promise<void>((r) => { release = r; });
                const reg = new ToolRegistry([{
                  name: "parallel_probe", description: "p", isReadOnly: true, isMutating: false,
                  inputSchema: { required: ["id"], properties: { id: { type: "string" } } },
                  async execute(args) {
                    arrived += 1;
                    if (arrived === 2) release();
                    await Promise.race([gate, new Promise((_, rej) => setTimeout(() => rej(new Error("not parallel")), 1500))]);
                    return { ok: true, output: { id: args.id } };
                  }
                }]);
                const res = await runAgentLoop(
                  new DryRunStubTransport(({ round }) => round === 1
                    ? { text: "", toolCalls: [{ id: "1", name: "parallel_probe", args: { id: "a" } }, { id: "2", name: "parallel_probe", args: { id: "b" } }] }
                    : { text: "ok", toolCalls: [] }),
                  reg,
                  { systemPrompt: "s", userPrompt: "u", maxRounds: 3, doomLoopThreshold: 3, autonomyProfile: "read_only" }
                );
                assert.equal(res.ok, true);
                assert.equal(arrived, 2);
                console.log("TS_EDGE_OK");
                """.trimIndent(),
            )
            val proc = ProcessBuilder("node", "--experimental-strip-types", "src/edge-check.ts")
                .directory(tmpTs).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            assertTrue("TS edge check timed out", proc.waitFor(20, TimeUnit.SECONDS))
            assertEquals("TS edge check failed:\n$out", 0, proc.exitValue())
            assertTrue(out.contains("TS_EDGE_OK"))
        } finally {
            tmpTs.deleteRecursively()
        }

        // 2. Python edge cases (finite float, bool-as-int rejection, enum, unknown tool, on_approval_denied="continue")
        if (isCommandAvailable("python3")) {
            val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
                ws = WorkspaceEngine.createEmptyWorkspace(),
                template = "python-agent-harness",
                projectTitle = "Edge Py",
                overwrite = true,
            )
            val tmpPy = Files.createTempDirectory("adam-hrn-py-edge-").toFile()
            try {
                pyWs.files.forEach { (rel, file) ->
                    val target = File(tmpPy, rel)
                    target.parentFile?.mkdirs()
                    target.writeText(file.content)
                }
                val pyCheck = """
                    import math
                    from harness.contracts import HarnessTool, ModelTurnResponse, ToolCall, ToolContext, ToolResult
                    from harness.guards import validate_args
                    from harness.loop import run_agent_loop
                    from harness.tools import ToolRegistry, create_default_tool_registry
                    from harness.transport import DryRunStubTransport

                    t = HarnessTool("cfg", "d", True, False, {"required": ["m"], "properties": {"m": {"type": "string", "enum": ["a", "b"]}, "n": {"type": "number"}, "i": {"type": "integer"}}}, lambda a, c: ToolResult(True))
                    assert not validate_args(t, {"m": "z"})[0]
                    assert not validate_args(t, {"m": "a", "n": float("nan")})[0]
                    assert not validate_args(t, {"m": "a", "i": True})[0]
                    assert validate_args(t, {"m": "a", "n": 1.5, "i": 2})[0]

                    reg = create_default_tool_registry()
                    assert not reg.execute_safely("unknown_tool", {}, ToolContext("read_only")).ok

                    # Default on_approval_denied="continue" lets LLM recover instead of halting
                    res = run_agent_loop(
                        DryRunStubTransport(lambda s, m, r, ts: ModelTurnResponse("", [ToolCall("1", "save_note", {"key": "k", "value": "v"})]) if r == 1 else ModelTurnResponse("recovered", [])),
                        reg, "s", "u", max_rounds=3, autonomy_profile="sandbox_with_approval", request_approval=lambda n, a: False
                    )
                    assert res.ok and res.stop_reason == "completed" and not res.trace[0].ok
                    print("PY_EDGE_OK")
                """.trimIndent()
                val proc = ProcessBuilder("python3", "-c", pyCheck).directory(tmpPy).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                assertTrue("Python edge check timed out", proc.waitFor(20, TimeUnit.SECONDS))
                assertEquals("Python edge check failed:\n$out", 0, proc.exitValue())
                assertTrue(out.contains("PY_EDGE_OK"))
            } finally {
                tmpPy.deleteRecursively()
            }
        }

        // 3. VmCommandBuilders tsc deduplication flag variants
        assumeTrue("bash required", isCommandAvailable("bash"))
        val cmd = buildPolyglotVmCheckCommand(nodeRoots = listOf("."), pythonRoots = emptyList(), checkType = "all")
        val nodeLine = cmd.lines().first { it.contains("__SKIP_DUP_TSC__") }
        val extractTail = nodeLine.substringAfter("BUILD_TAIL=\"").substringBefore("\"; if [")
        val tmpVm = Files.createTempDirectory("adam-vm-tsc-").toFile()
        try {
            fun evalTail(buildScript: String): String {
                File(tmpVm, "package.json").writeText(JSONObject().put("scripts", JSONObject().put("build", buildScript)).toString())
                val proc = ProcessBuilder("bash", "-c", "cd '${tmpVm.absolutePath}' && echo \"$extractTail\"").redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText().trim()
                assertTrue(proc.waitFor(5, TimeUnit.SECONDS))
                assertEquals(0, proc.exitValue())
                return out
            }
            assertEquals("__SKIP_DUP_TSC__", evalTail("tsc --noEmit -p tsconfig.json"))
            assertEquals("node scripts/postbuild.js", evalTail("tsc && node scripts/postbuild.js"))
            assertEquals("", evalTail("npm run compile"))
        } finally {
            tmpVm.deleteRecursively()
        }
    }

    @Test
    fun finalVerification_subpathEvalTsDepsTrackerTransitionsAndCatchGuards() = runBlocking {
        // 1. Nested subpath eval-scenarios.json validation (empty/malformed -> advisory with exact path; valid -> clean)
        val (specBase, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "spec-only-harness",
            projectTitle = "Subpath Spec",
            overwrite = true,
        )
        val nestedBadEval = HarnessSpecAuditGuard.auditWorkspace(
            mapOf(
                "agent/AGENT_HARNESS.md" to specBase.files.getValue("AGENT_HARNESS.md"),
                "agent/README.md" to specBase.files.getValue("README.md"),
                "agent/harness.schema.json" to WorkspaceFile("agent/harness.schema.json", """{"type":"object"}""", "json"),
                "agent/eval-scenarios.json" to WorkspaceFile("agent/eval-scenarios.json", """{"scenarios":[]}""", "json"),
            ),
        )
        assertTrue(nestedBadEval.isSpecOnly)
        assertTrue(
            "Expected advisory referencing exact nested path agent/eval-scenarios.json: ${nestedBadEval.advisories}",
            nestedBadEval.advisories.any { it.contains("agent/eval-scenarios.json") },
        )
        val nestedGoodEval = HarnessSpecAuditGuard.auditWorkspace(
            mapOf(
                "agent/AGENT_HARNESS.md" to specBase.files.getValue("AGENT_HARNESS.md"),
                "agent/README.md" to specBase.files.getValue("README.md"),
                "agent/harness.schema.json" to WorkspaceFile("agent/harness.schema.json", """{"type":"object"}""", "json"),
                "agent/eval-scenarios.json" to WorkspaceFile("agent/eval-scenarios.json", """{"scenarios":[{"id":"case_1"}]}""", "json"),
            ),
        )
        assertFalse(
            "Valid nested agent/eval-scenarios.json must not emit advisory: ${nestedGoodEval.advisories}",
            nestedGoodEval.advisories.any { it.contains("eval-scenarios.json") },
        )

        // 2. WorkspaceInitProjectTool: reject invalid extraDependencies, merge TS extraDeps + npm install, detect nested alreadyInitialized
        val vmCommands = mutableListOf<String>()
        val runtime = mockDaytonaRuntime { cmd ->
            vmCommands += cmd
            0 to "ok"
        }
        val settings = AppSettings(apiKey = "AIzaFinalVerify1234567890", daytonaApiKey = "dt-final")
        var currentWs: VirtualWorkspace? = WorkspaceEngine.createEmptyWorkspace()
        fun makeCtx(ws: VirtualWorkspace?) = HarnessToolContext(
            runtime = runtime,
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = settings,
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Init TS harness",
            onWorkspaceUpdate = { updated -> currentWs = updated },
        )
        val badDepRes = WorkspaceInitProjectTool.execute(
            "workspace_init_project",
            JSONObject()
                .put("template", "ts-agent-harness")
                .put("extraDependencies", JSONArray().put("zod; rm -rf /")),
            makeCtx(currentWs),
        )
        assertFalse("Invalid shell-injection extraDependency must fail", badDepRes.ok)
        assertTrue("VM must not be touched for invalid extraDependencies", vmCommands.isEmpty())

        val nestedExistingWs = VirtualWorkspace(
            files = mapOf("packages/agent/package.json" to WorkspaceFile("packages/agent/package.json", """{"name":"existing"}""", "json")),
        )
        currentWs = nestedExistingWs
        val tsInitRes = WorkspaceInitProjectTool.execute(
            "workspace_init_project",
            JSONObject()
                .put("template", "ts-agent-harness")
                .put("projectTitle", "TS Final")
                .put("extraDependencies", JSONArray().put("zod@^3.23.0"))
                .put("installDeps", true)
                .put("overwrite", false),
            makeCtx(nestedExistingWs),
        )
        assertTrue("TS init should succeed: ${tsInitRes.json}", tsInitRes.ok)
        assertTrue("Nested packages/agent/package.json must set alreadyInitialized=true", tsInitRes.json.optBoolean("alreadyInitialized", false))
        assertTrue("npm install must execute on VM for TS extraDependencies", vmCommands.any { it.contains("npm install") && it.contains("--include=dev") })
        val pkgObj = JSONObject(currentWs.files.getValue("package.json").content)
        assertEquals("^3.23.0", pkgObj.getJSONObject("dependencies").optString("zod"))

        // 3. BehavioralVerificationTracker journal hydration + stale-state cleanup across test -> audit fail -> audit pass
        val tracker = BehavioralVerificationTracker(isHarnessBuilderMode = true, harnessHasWebUi = false)
        tracker.hydrateFromJournal(PersistedAgentRunJournal(harnessHasWebUiInRun = true))
        assertTrue("hydrateFromJournal must restore harnessHasWebUiInRun=true", tracker.harnessHasWebUi)
        tracker.refreshHarnessWebUi(false)
        assertFalse("refreshHarnessWebUi(false) must allow reverting back to headless", tracker.harnessHasWebUi)

        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("testPassed", true)
                    .put("hasHarnessAuditBlockers", false)
                    .put("harnessAudit", JSONObject().put("ok", true).put("blockingIssues", JSONArray())),
            ),
            emptySet(),
        )
        assertTrue(tracker.testPassedInRun)
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "test"),
            AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("testPassed", true)
                    .put("hasHarnessAuditBlockers", true)
                    .put("harnessAuditBlockers", JSONArray().put("Missing AGENT_HARNESS.md"))
                    .put(
                        "harnessAudit",
                        JSONObject()
                            .put("ok", false)
                            .put("blockingIssues", JSONArray().put("Missing AGENT_HARNESS.md")),
                    ),
            ),
            emptySet(),
        )
        assertTrue("testPassedInRun stays true when only harnessAudit failed", tracker.testPassedInRun)
        assertTrue("Audit blockers must surface on tracker", tracker.hasSelfReviewBlockers)
        assertTrue(tracker.selfReviewBlockersInRun.any { it.contains("AGENT_HARNESS.md") })

        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject().put("checkType", "all"),
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("hasHarnessAuditBlockers", false)
                    .put("harnessAuditBlockers", JSONArray())
                    .put("harnessAudit", JSONObject().put("ok", true).put("blockingIssues", JSONArray())),
            ),
            emptySet(),
        )
        assertFalse("Audit blocker flag must clear after clean checkType=all", tracker.hasSelfReviewBlockers)
        assertTrue("Audit blocker list must be empty after clean pass", tracker.selfReviewBlockersInRun.isEmpty())

        // 4. Catch/except/placeholder false-positive & true-positive guards
        val (tsClean, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Catch Guard",
            overwrite = true,
        )
        val tsWithHandledCatchAndTodoString = tsClean.files + mapOf(
            "src/safe.ts" to WorkspaceFile(
                "src/safe.ts",
                """
                export function parseSafe(raw: string): string {
                  const doc = "TODO: sample text inside string literal";
                  try {
                    return JSON.parse(raw).name ?? doc;
                  } catch (err) {
                    return err instanceof Error ? err.message : "invalid";
                  }
                }
                """.trimIndent(),
                "typescript",
            ),
        )
        val cleanReport = HarnessSpecAuditGuard.auditWorkspace(tsWithHandledCatchAndTodoString)
        assertTrue("Handled catch + TODO inside string must pass: ${cleanReport.blockingIssues}", cleanReport.ok)

        val tsWithSwallowedCatch = tsClean.files + mapOf(
            "src/swallow.ts" to WorkspaceFile(
                "src/swallow.ts",
                """
                export function swallow(raw: string): void {
                  try {
                    JSON.parse(raw);
                  } catch (err) { /* intentionally ignored */ }
                }
                """.trimIndent(),
                "typescript",
            ),
        )
        val swallowedReport = HarnessSpecAuditGuard.auditWorkspace(tsWithSwallowedCatch)
        assertFalse("Comment-only catch block must be blocked", swallowedReport.ok)
        assertTrue(swallowedReport.blockingIssues.any { it.contains("src/swallow.ts") && it.contains("catch") })

        val (pyClean, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Catch Guard",
            overwrite = true,
        )
        val pyWithHandledExcept = pyClean.files + mapOf(
            "harness/safe.py" to WorkspaceFile(
                "harness/safe.py",
                "\"\"\"TODO: docstring example is not a placeholder comment.\"\"\"\ndef safe(fn):\n    try:\n        return fn()\n    except Exception as exc:\n        raise RuntimeError(str(exc)) from exc\n",
                "python",
            ),
        )
        val pyCleanReport = HarnessSpecAuditGuard.auditWorkspace(pyWithHandledExcept)
        assertTrue("Handled except + TODO docstring must pass: ${pyCleanReport.blockingIssues}", pyCleanReport.ok)

        val pyWithEllipsisExcept = pyClean.files + mapOf(
            "harness/bad.py" to WorkspaceFile(
                "harness/bad.py",
                "def bad(fn):\n    try:\n        return fn()\n    except Exception:\n        ...\n",
                "python",
            ),
        )
        val pyBadReport = HarnessSpecAuditGuard.auditWorkspace(pyWithEllipsisExcept)
        assertFalse("except Exception: ... must be blocked", pyBadReport.ok)
        assertTrue(pyBadReport.blockingIssues.any { it.contains("harness/bad.py") })
    }

    @Test
    fun emittedTsAndPython_verifyPingPongCircularApprovalExceptionsTurnOrderAndPyOverlap() {
        // 1. Live TypeScript runtime checks (Node 22 strip-types)
        assumeTrue("node 22+ required", isCommandAvailable("node"))
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Resilience TS",
            overwrite = true,
        )
        val tmpTs = Files.createTempDirectory("adam-hrn-ts-resil-").toFile()
        try {
            tsWs.files.forEach { (rel, file) ->
                val target = File(tmpTs, rel)
                target.parentFile?.mkdirs()
                val content = if (rel.endsWith(".ts")) {
                    file.content.replace(Regex("""from\s+"(\./[^"]+)\.js""""), """from "$1.ts"""")
                } else {
                    file.content
                }
                target.writeText(content)
            }
            File(tmpTs, "src/resilience-check.ts").writeText(
                """
                import assert from "node:assert/strict";
                import { DoomLoopGuard, stableJson } from "./guards.ts";
                import { runAgentLoop } from "./loop.ts";
                import { ToolRegistry } from "./tools.ts";
                import { DryRunStubTransport } from "./transport.ts";

                // stableJson handles circular refs, BigInt, Map, Set, Date, and non-finite numbers
                const circular: Record<string, unknown> = { ok: true, big: 42n, inf: Number.POSITIVE_INFINITY, dt: new Date("2026-01-01T00:00:00.000Z") };
                circular.self = circular;
                circular.set = new Set([2, 1]);
                circular.map = new Map([["b", 2], ["a", 1]]);
                const sj = stableJson(circular);
                assert.ok(sj.includes("[Circular]"));
                assert.ok(sj.includes("42n"));
                assert.ok(sj.includes("2026-01-01T00:00:00.000Z"));
                assert.ok(sj.includes('"${'$'}set":[1,2]'));
                assert.ok(sj.includes('"${'$'}map":[["a",1],["b",2]]'));

                // DoomLoopGuard catches A -> B -> A -> B -> A ping-pong loop
                const guard = new DoomLoopGuard(3);
                const callA = [{ id: "a", name: "read_a", args: { k: 1 } }];
                const callB = [{ id: "b", name: "read_b", args: { k: 2 } }];
                assert.equal(guard.recordAndCheck(callA), false);
                assert.equal(guard.recordAndCheck(callB), false);
                assert.equal(guard.recordAndCheck(callA), false);
                assert.equal(guard.recordAndCheck(callB), false);
                assert.equal(guard.recordAndCheck(callA), true);

                // Tool registry handles circular output + approval callback throwing + assistant turn before tool turn
                let sawOrderOk = false;
                const reg = new ToolRegistry([
                  {
                    name: "emit_circular",
                    description: "returns circular output",
                    isReadOnly: true,
                    isMutating: false,
                    inputSchema: { required: [], properties: {} },
                    async execute() {
                      const out: Record<string, unknown> = { label: "loop" };
                      out.self = out;
                      return { ok: true, output: out };
                    },
                  },
                  {
                    name: "mutating_op",
                    description: "requires approval",
                    isReadOnly: false,
                    isMutating: true,
                    inputSchema: { required: [], properties: {} },
                    async execute() { return { ok: true, output: { mutated: true } }; },
                  },
                ]);

                const turnOrderRes = await runAgentLoop(
                  new DryRunStubTransport(({ round, messages }) => {
                    if (round === 1) {
                      return { text: "Calling circular", toolCalls: [{ id: "c1", name: "emit_circular", args: {} }] };
                    }
                    const assistantIdx = messages.findIndex((m) => m.role === "assistant" && m.toolCalls?.length === 1);
                    const toolIdx = messages.findIndex((m) => m.role === "tool" && m.toolCallId === "c1");
                    sawOrderOk = assistantIdx !== -1 && toolIdx > assistantIdx && messages[toolIdx].content.includes("[Circular]");
                    return { text: "Done", toolCalls: [] };
                  }),
                  reg,
                  { systemPrompt: "sys", userPrompt: "usr", maxRounds: 3, doomLoopThreshold: 3, autonomyProfile: "read_only" },
                );
                assert.equal(turnOrderRes.ok, true);
                assert.equal(sawOrderOk, true);

                // requestApproval throwing + onApprovalDenied="stop" halts cleanly with stopReason="approval_denied"
                const deniedRes = await runAgentLoop(
                  new DryRunStubTransport(({ round }) =>
                    round === 1
                      ? { text: "", toolCalls: [{ id: "m1", name: "mutating_op", args: {} }] }
                      : { text: "should not reach", toolCalls: [] }
                  ),
                  reg,
                  {
                    systemPrompt: "sys",
                    userPrompt: "usr",
                    maxRounds: 3,
                    doomLoopThreshold: 3,
                    autonomyProfile: "sandbox_with_approval",
                    onApprovalDenied: "stop",
                    async requestApproval() { throw new Error("approval dialog crashed"); },
                  },
                );
                assert.equal(deniedRes.ok, false);
                assert.equal(deniedRes.stopReason, "approval_denied");
                assert.equal(deniedRes.roundsUsed, 1);
                assert.equal(deniedRes.trace.length, 1);
                assert.equal(deniedRes.trace[0].ok, false);
                assert.ok((deniedRes.errorMessage ?? "").includes("approval") || (deniedRes.trace[0].error ?? "").includes("approval"));
                console.log("TS_RESILIENCE_OK");
                """.trimIndent(),
            )
            val proc = ProcessBuilder("node", "--experimental-strip-types", "src/resilience-check.ts")
                .directory(tmpTs).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            assertTrue("TS resilience check timed out", proc.waitFor(20, TimeUnit.SECONDS))
            assertEquals("TS resilience check failed:\n$out", 0, proc.exitValue())
            assertTrue(out.contains("TS_RESILIENCE_OK"))
        } finally {
            tmpTs.deleteRecursively()
        }

        // 2. Live Python 3 runtime checks
        assumeTrue("python3 required", isCommandAvailable("python3"))
        val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Resilience Py",
            overwrite = true,
        )
        val tmpPy = Files.createTempDirectory("adam-hrn-py-resil-").toFile()
        try {
            pyWs.files.forEach { (rel, file) ->
                val target = File(tmpPy, rel)
                target.parentFile?.mkdirs()
                target.writeText(file.content)
            }
            val pyScript = """
                import threading
                from harness.contracts import HarnessTool, ModelTurnResponse, ToolCall, ToolResult
                from harness.guards import DoomLoopGuard, canonical_json
                from harness.loop import run_agent_loop
                from harness.tools import ToolRegistry
                from harness.transport import DryRunStubTransport

                # canonical_json handles circular dict, set, nan/inf, and arbitrary objects
                cyc = {"a": 1, "tags": {2, 1}, "bad": float("inf"), "obj": object()}
                cyc["self"] = cyc
                cj = canonical_json(cyc)
                assert "[Circular]" in cj
                assert '"${'$'}set":[1,2]' in cj
                assert '"inf"' in cj

                # DoomLoopGuard catches A -> B -> A -> B -> A ping-pong
                g = DoomLoopGuard(threshold=3)
                ca = [ToolCall("1", "read_a", {"x": 1})]
                cb = [ToolCall("2", "read_b", {"x": 2})]
                assert not g.record_and_check(ca)
                assert not g.record_and_check(cb)
                assert not g.record_and_check(ca)
                assert not g.record_and_check(cb)
                assert g.record_and_check(ca)

                # ThreadPoolExecutor concurrent overlap + circular tool output + assistant-before-tool order
                barrier = threading.Barrier(2, timeout=2.0)
                def parallel_fn(args, ctx):
                    barrier.wait()
                    out = {"id": args["id"]}
                    out["self"] = out
                    return ToolResult(True, output=out)

                def mutating_fn(args, ctx):
                    return ToolResult(True, output={"mutated": True})

                reg = ToolRegistry([
                    HarnessTool("p_read", "parallel read", True, False, {"required": ["id"], "properties": {"id": {"type": "string"}}}, parallel_fn),
                    HarnessTool("m_write", "mutating write", False, True, {"required": [], "properties": {}}, mutating_fn),
                ])
                state = {"order_ok": False}
                def turn_fn(s, msgs, r, ts):
                    if r == 1:
                        return ModelTurnResponse("Reading pair", [ToolCall("p1", "p_read", {"id": "a"}), ToolCall("p2", "p_read", {"id": "b"})])
                    a_idx = next((i for i, m in enumerate(msgs) if m.get("role") == "assistant" and len(m.get("tool_calls", [])) == 2), -1)
                    t_idx = next((i for i, m in enumerate(msgs) if m.get("role") == "tool" and m.get("tool_call_id") == "p1"), -1)
                    state["order_ok"] = a_idx != -1 and t_idx > a_idx and "[Circular]" in msgs[t_idx]["content"]
                    return ModelTurnResponse("Complete", [])
                res = run_agent_loop(DryRunStubTransport(turn_fn), reg, "sys", "usr", max_rounds=3, autonomy_profile="read_only")
                assert res.ok and res.stop_reason == "completed" and state["order_ok"] and len(res.trace) == 2

                # request_approval exception + on_approval_denied="stop" halts cleanly
                def boom(name, args):
                    raise RuntimeError("approval backend down")
                stop_res = run_agent_loop(
                    DryRunStubTransport(lambda s, m, r, ts: ModelTurnResponse("", [ToolCall("w1", "m_write", {})]) if r == 1 else ModelTurnResponse("never", [])),
                    reg, "sys", "usr", max_rounds=3, autonomy_profile="sandbox_with_approval",
                    on_approval_denied="stop", request_approval=boom
                )
                assert not stop_res.ok and stop_res.stop_reason == "approval_denied" and stop_res.rounds_used == 1
                assert len(stop_res.trace) == 1 and not stop_res.trace[0].ok
                print("PY_RESILIENCE_OK")
            """.trimIndent()
            val proc = ProcessBuilder("python3", "-c", pyScript).directory(tmpPy).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            assertTrue("Python resilience check timed out", proc.waitFor(20, TimeUnit.SECONDS))
            assertEquals("Python resilience check failed:\n$out", 0, proc.exitValue())
            assertTrue(out.contains("PY_RESILIENCE_OK"))
        } finally {
            tmpPy.deleteRecursively()
        }
    }
}
