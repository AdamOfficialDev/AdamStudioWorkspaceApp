package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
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
class HarnessBuilderHardeningTest {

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
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-hrn"}"""
                    url.endsWith("/process/execute") -> {
                        val cmd = JSONObject(bodyText).optString("command").replace("'\\''", "'")
                        val (code, out) = onExec(cmd)
                        JSONObject().put("exitCode", code).put("result", out).toString()
                    }
                    else -> """{"id":"sb-hrn","state":"started"}"""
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
    fun initTemplate_mergesExtraDepsForTsAndPythonAndReportsSpecOnlyHonestly() = runBlocking {
        // 1. TS merges extraDependencies into package.json dependencies
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "TS Deps Harness",
            extraDependencies = listOf("zod@^3.23.8", "dotenv"),
            overwrite = true,
        )
        val pkgObj = JSONObject(tsWs.files.getValue("package.json").content)
        val deps = pkgObj.getJSONObject("dependencies")
        assertEquals("^3.23.8", deps.getString("zod"))
        assertTrue(deps.has("dotenv"))

        // 2. Python merges extraDependencies into requirements.txt and pyproject.toml
        val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Deps Harness",
            extraDependencies = listOf("pydantic>=2.0", "httpx"),
            overwrite = true,
        )
        val reqText = pyWs.files.getValue("requirements.txt").content
        val pyProj = pyWs.files.getValue("pyproject.toml").content
        assertTrue(reqText.contains("pydantic>=2.0"))
        assertTrue(reqText.contains("httpx"))
        assertTrue(pyProj.contains("dependencies = [\"pydantic>=2.0\", \"httpx\"]"))

        // 3. Tool init installs deps when installDeps=true, surfaces failure honestly, and updates workspace
        val executedCmds = mutableListOf<String>()
        var failInstall = true
        var updatedWs: VirtualWorkspace? = null
        val runtime = mockDaytonaRuntime { cmd ->
            if (cmd.contains("npm install")) {
                executedCmds.add(cmd)
                if (failInstall) 1 to "E404 package missing" else 0 to "added 1 package"
            } else {
                0 to "ok"
            }
        }
        val failRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "ts-agent-harness")
                .put("extraDependencies", JSONArray(listOf("zod@^3.23.8")))
                .put("installDeps", true),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
                onWorkspaceUpdate = { updatedWs = it },
            ),
        )
        assertFalse(failRes.ok)
        assertTrue(failRes.json.optBoolean("installAttempted", false))
        assertFalse(failRes.json.optBoolean("installDeps", true))
        assertTrue(executedCmds.any { it.contains("npm install") })
        assertNotNull("Workspace must still be updated after VM sync even if install fails", updatedWs)

        // Retry with install success + alreadyInitialized detection on pyproject.toml & harness.schema.json
        failInstall = false
        val okRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "ts-agent-harness")
                .put("extraDependencies", JSONArray(listOf("zod@^3.23.8")))
                .put("installDeps", true),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = pyWs.copy(files = mapOf("pyproject.toml" to pyWs.files.getValue("pyproject.toml"))),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertTrue("Expected init ok=true: ${okRes.json}", okRes.ok)
        assertTrue(okRes.json.optBoolean("installDeps", false))
        assertTrue(okRes.json.optBoolean("alreadyInitialized", false))

        // 4. Spec-only harness reports ignoredDependencies honestly and detects harness.schema.json as alreadyInitialized
        val (specWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "spec-only-harness",
            projectTitle = "Spec Only",
            overwrite = true,
        )
        val specRes = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject()
                .put("template", "spec-only-harness")
                .put("extraDependencies", JSONArray(listOf("lodash"))),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = specWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertTrue(specRes.ok)
        assertFalse(specRes.json.optBoolean("installDeps", true))
        assertTrue(specRes.json.optBoolean("alreadyInitialized", false))
        assertEquals("lodash", specRes.json.getJSONArray("ignoredDependencies").getString(0))
        assertTrue(specRes.json.optString("hint").contains("diabaikan"))
    }

    @Test
    fun auditGuard_handlesCommentStrippingSecretsWebUiNegationAndVmTree() {
        // 1. No false positive loop blocker from comments/strings, and no TODO false positive inside string literal
        val cleanFiles = mapOf(
            "AGENT_HARNESS.md" to WorkspaceFile(
                "AGENT_HARNESS.md",
                "# Spec\n## Role\nSystem prompt\n## Loop\nWorkflow\n## Tools\n`inspect_status`\n## Guards\nSafety\n",
                "markdown",
            ),
            "README.md" to WorkspaceFile("README.md", "# Demo\n", "markdown"),
            "src/tools.ts" to WorkspaceFile(
                "src/tools.ts",
                """
                // Prepare data for user and repeat this summary
                export const note = "TODO: example placeholder text inside string";
                export const tool = { name: "inspect_status", isReadOnly: true, inputSchema: { required: [] } };
                """.trimIndent(),
                "typescript",
            ),
            "src/dry-run.ts" to WorkspaceFile(
                "src/dry-run.ts",
                "import assert from 'node:assert'; assert.equal(1 + 1, 2); console.log('ok');",
                "typescript",
            ),
        )
        val cleanReport = HarnessSpecAuditGuard.auditWorkspace(cleanFiles)
        assertTrue("Expected clean report, got blockers: ${cleanReport.blockingIssues}", cleanReport.ok)

        // 2. Commented catch, single-line except: pass, and except: ... are caught as blockers
        val badCatchReport = HarnessSpecAuditGuard.auditWorkspace(
            cleanFiles + mapOf(
                "src/bad_ts.ts" to WorkspaceFile(
                    "src/bad_ts.ts",
                    "export function f() { try { return 1; } catch (e) { /* ignored */ } }",
                    "typescript",
                ),
                "src/bad_py.py" to WorkspaceFile(
                    "src/bad_py.py",
                    "def g():\n    try:\n        return 1\n    except Exception: pass\n",
                    "python",
                ),
                "src/bad_ellipsis.py" to WorkspaceFile(
                    "src/bad_ellipsis.py",
                    "def h():\n    try:\n        return 1\n    except Exception:\n        ...\n",
                    "python",
                ),
            ),
        )
        assertFalse(badCatchReport.ok)
        assertTrue(badCatchReport.blockingIssues.any { it.contains("bad_ts.ts") })
        assertTrue(badCatchReport.blockingIssues.any { it.contains("bad_py.py") })
        assertTrue(badCatchReport.blockingIssues.any { it.contains("bad_ellipsis.py") })

        // 3. Real comment TODO is still caught
        val todoCommentReport = HarnessSpecAuditGuard.auditWorkspace(
            cleanFiles + mapOf(
                "src/wip.ts" to WorkspaceFile("src/wip.ts", "// TODO: finish tool\nexport const x = 1;", "typescript"),
            ),
        )
        assertFalse(todoCommentReport.ok)
        assertTrue(todoCommentReport.blockingIssues.any { it.contains("wip.ts") })

        // 4. Unified secret scan catches github_pat_, AKIA, sk_live_ inside .env/.yaml even when !isSpecOnly
        val fakeGhPat = "github_pat_" + "1234567890abcdefghij"
        val fakeAwsKey = "AKIA" + "IOSFODNN7EXAMPLE"
        val fakeStripeKey = "sk_live_" + "1234567890abcdefghij"
        val secretEnvReport = HarnessSpecAuditGuard.auditWorkspace(
            cleanFiles + mapOf(
                ".env" to WorkspaceFile(".env", "GH_TOKEN=$fakeGhPat\nAWS_KEY=$fakeAwsKey\nSTRIPE=$fakeStripeKey\n", "text"),
            ),
        )
        assertFalse(secretEnvReport.ok)
        assertTrue(secretEnvReport.blockingIssues.any { it.contains(".env") })

        // 5. Negation-aware Web UI detection + JSON-parsed package.json
        assertFalse(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = emptyMap(),
                userPrompt = "Bangun agent harness CLI headless tanpa web UI maupun dashboard",
            ),
        )
        assertFalse(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = emptyMap(),
                userPrompt = "Buat agen untuk analisis repo React secara otomatis",
            ),
        )
        assertTrue(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = emptyMap(),
                userPrompt = "Bangun agent harness lengkap dengan dashboard web UI monitoring",
            ),
        )
        assertFalse(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = mapOf(
                    "package.json" to WorkspaceFile(
                        "package.json",
                        """{"name":"cli-agent","description":"CLI tool to audit react repos","keywords":["react"]}""",
                        "json",
                    ),
                ),
            ),
        )
        assertTrue(
            HarnessSpecAuditGuard.hasDetectedWebUi(
                files = mapOf(
                    "package.json" to WorkspaceFile(
                        "package.json",
                        """{"name":"ui-agent","dependencies":{"react":"^19.0.0"}}""",
                        "json",
                    ),
                ),
            ),
        )

        // 6. Empty dry-run stub fails validation
        val emptyDryRun = HarnessSpecAuditGuard.auditWorkspace(
            cleanFiles + mapOf("src/dry-run.ts" to WorkspaceFile("src/dry-run.ts", "// empty", "typescript")),
        )
        assertFalse(emptyDryRun.ok)
        assertTrue(emptyDryRun.blockingIssues.any { it.contains("dry-run") })

        // 7. vmFileTree prevents false missing AGENT_HARNESS.md / dry-run when files exist on VM
        val vmOnlyReport = HarnessSpecAuditGuard.auditWorkspace(
            files = mapOf("src/tools.ts" to cleanFiles.getValue("src/tools.ts")),
            vmFileTree = listOf("AGENT_HARNESS.md", "README.md", "src/dry-run.ts"),
        )
        assertTrue("Expected VM-backed spec & dry-run to avoid blockers: ${vmOnlyReport.blockingIssues}", vmOnlyReport.ok)
    }

    @Test
    fun verifyToolAndTracker_enforceHarnessAuditOnTestCheckAndAllowWebUiRevert() = runBlocking {
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Unified Audit",
            overwrite = true,
        )
        val missingSpecWs = tsWs.copy(files = tsWs.files.filterKeys { it != "AGENT_HARNESS.md" })
        val runtime = mockDaytonaRuntime { cmd ->
            if (cmd.contains("__ADAM_CHECK_OK__")) 0 to "DRY_RUN_OK\n__ADAM_CHECK_OK__\n" else 0 to "ok"
        }
        val tracker = BehavioralVerificationTracker(isHarnessBuilderMode = true, harnessHasWebUi = false)
        tracker.recordToolOutcome(
            "workspace_init_project",
            JSONObject().put("template", "ts-agent-harness"),
            AgentToolResult(true, JSONObject().put("ok", true)),
        )

        // Passing test command with missing AGENT_HARNESS.md -> ok=false, testPassed=true, audit blocker tracked
        val badAuditTest = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "test"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = missingSpecWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse("checkType='test' must fail when harnessAudit has blockers", badAuditTest.ok)
        assertTrue(badAuditTest.json.optBoolean("hasHarnessAuditBlockers", false))
        assertTrue(badAuditTest.json.optBoolean("testPassed", false))
        assertTrue(badAuditTest.json.optString("issues").contains("[harnessAudit]"))

        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "test"), badAuditTest)
        assertTrue(tracker.testPassedInRun)
        assertTrue(tracker.hasSelfReviewBlockers)
        assertTrue(tracker.selfReviewBlockersInRun.any { it.contains("AGENT_HARNESS.md") })

        // Restoring AGENT_HARNESS.md and re-running test clears stale blockers
        val cleanAuditTest = WorkspaceVerifyProjectTool.execute(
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
        assertTrue("Expected clean test check ok=true: ${cleanAuditTest.json}", cleanAuditTest.ok)
        assertFalse(cleanAuditTest.json.optBoolean("hasHarnessAuditBlockers", true))
        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "test"), cleanAuditTest)
        assertFalse(tracker.hasSelfReviewBlockers)
        assertTrue(tracker.selfReviewBlockersInRun.isEmpty())

        // refreshHarnessWebUi reverts cleanly when accidental UI files are removed
        tracker.refreshHarnessWebUi(true)
        assertTrue(tracker.harnessHasWebUi)
        tracker.refreshHarnessWebUi(false)
        assertFalse(tracker.harnessHasWebUi)
    }

    @Test
    fun emittedPythonAndTypeScriptTemplates_executeAllContractsSuccessfully() {
        // 1. Execute emitted Python template via real python3 unittest
        if (isCommandAvailable("python3")) {
            val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
                ws = WorkspaceEngine.createEmptyWorkspace(),
                template = "python-agent-harness",
                projectTitle = "Exec Py Harness",
                overwrite = true,
            )
            val tmpPy = Files.createTempDirectory("adam-hrn-py-").toFile()
            try {
                pyWs.files.forEach { (rel, file) ->
                    val target = File(tmpPy, rel)
                    target.parentFile?.mkdirs()
                    target.writeText(file.content)
                }
                val proc = ProcessBuilder("python3", "-m", "unittest", "discover", "-s", "tests", "-v")
                    .directory(tmpPy)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                assertTrue("Python dry-run timed out", proc.waitFor(20, TimeUnit.SECONDS))
                assertEquals("Python dry-run failed:\n$out", 0, proc.exitValue())
                assertTrue("Expected Ran 6 tests in output:\n$out", out.contains("Ran 6 tests"))
            } finally {
                tmpPy.deleteRecursively()
            }
        }

        // 2. Execute emitted TypeScript template via Node 22 strip-types
        assumeTrue("node 22+ required to execute TS template", isCommandAvailable("node"))
        val (tsWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Exec TS Harness",
            overwrite = true,
        )
        val tmpTs = Files.createTempDirectory("adam-hrn-ts-").toFile()
        try {
            tsWs.files.forEach { (rel, file) ->
                val target = File(tmpTs, rel)
                target.parentFile?.mkdirs()
                // Node native strip-types resolves .ts extension directly without tsc build step
                val content = if (rel.endsWith(".ts")) {
                    file.content.replace(Regex("""from\s+"(\./[^"]+)\.js""""), """from "$1.ts"""")
                } else {
                    file.content
                }
                target.writeText(content)
            }
            val proc = ProcessBuilder("node", "--experimental-strip-types", "src/dry-run.ts")
                .directory(tmpTs)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            assertTrue("TS dry-run timed out", proc.waitFor(20, TimeUnit.SECONDS))
            assertEquals("TS dry-run failed:\n$out", 0, proc.exitValue())
            assertTrue("Expected DRY_RUN_OK:\n$out", out.contains("DRY_RUN_OK"))
        } finally {
            tmpTs.deleteRecursively()
        }
    }

    @Test
    fun vmCommandBuilders_skipsDuplicateTscWhenBuildScriptIsPureTsc() {
        assumeTrue("node and bash required", isCommandAvailable("node") && isCommandAvailable("bash"))
        val cmd = buildPolyglotVmCheckCommand(nodeRoots = listOf("."), pythonRoots = emptyList(), checkType = "all")
        val nodeLine = cmd.lines().firstOrNull { it.contains("__SKIP_DUP_TSC__") }
        assertNotNull("Expected __SKIP_DUP_TSC__ guard in generated VM check command", nodeLine)

        val tmp = Files.createTempDirectory("adam-tsc-dedup-").toFile()
        try {
            val extractTail = nodeLine!!.substringAfter("BUILD_TAIL=\"").substringBefore("\"; if [")
            fun evalTail(buildScript: String): String {
                File(tmp, "package.json").writeText(
                    JSONObject().put("scripts", JSONObject().put("build", buildScript)).toString(),
                )
                val proc = ProcessBuilder("bash", "-c", "cd '${tmp.absolutePath}' && echo \"$extractTail\"")
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText().trim()
                assertTrue(proc.waitFor(5, TimeUnit.SECONDS))
                assertEquals(0, proc.exitValue())
                return out
            }
            assertEquals("__SKIP_DUP_TSC__", evalTail("tsc -p tsconfig.json"))
            assertEquals("vite build", evalTail("tsc -b && vite build"))
            assertEquals("", evalTail("vite build"))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun promptCatalogAndSkillRouter_stayDeduplicatedAndAlignedWithRuntimeContracts() {
        val sysSkill = GeminiSystemPrompts.buildHarnessBuilderSkill(hasWebUi = false)
        assertTrue(sysSkill.contains("segmentasi berurutan"))
        assertTrue(sysSkill.contains("onApprovalDenied"))
        assertTrue(sysSkill.contains("ping-pong"))
        assertFalse("SystemPromptCatalog should stay lean without duplicated NO-SLOP pillar dump", sysSkill.contains("NO-SLOP REPO"))

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Bangun TS agent harness dengan README.md siap GitHub",
            workspace = null,
            githubProject = null,
        )
        assertTrue(routed.systemSection.contains("Isolasi State"))
        assertTrue(routed.systemSection.contains("README.md"))
        assertTrue(routed.systemSection.contains("Segmentasi berurutan"))
        assertTrue(routed.systemSection.contains("ping-pong"))
    }
}
