package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.runDemoSseStream
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.HarnessStarterTemplates
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.subagent.GeminiSubAgentRunner
import com.adamstudio.workspace.harness.tools.GenerateWebAssetTool
import com.adamstudio.workspace.harness.tools.SandboxCaptureScreenshotTool
import com.adamstudio.workspace.harness.tools.SandboxE2eVerifyTool
import com.adamstudio.workspace.harness.tools.WorkspaceInitProjectTool
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
import com.adamstudio.workspace.harness.tools.runSandboxCheckProjectImpl
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HarnessBuilderModeTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun testRuntime(): HarnessRuntime {
        val client = OkHttpClient()
        return HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager(
                loadCooldownJson = { null },
                saveCooldownJson = {},
            ),
            gitHubClient = GitHubClient(client),
            daytonaClient = DaytonaClient(client),
            streamClient = client,
            quickClient = client,
            activeCalls = mutableSetOf(),
        )
    }

    private fun isCommandAvailable(cmd: String, arg: String = "--version"): Boolean = try {
        val proc = ProcessBuilder(cmd, arg)
            .redirectErrorStream(true)
            .start()
        val finished = proc.waitFor(5, TimeUnit.SECONDS)
        finished && proc.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    @Test
    fun builderModeHarnessBuilder_serializesAndBackwardCompat() {
        val conv = Conversation(
            id = "conv-hrn-1",
            title = "CLI Harness",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspace = WorkspaceEngine.createEmptyWorkspace().let {
                WorkspaceEngine.initProjectTemplate(it, "ts-agent-harness", "CLI Harness").first
            },
        )
        val encoded = json.encodeToString(conv)
        assertTrue(encoded.contains("\"builderMode\":\"harness_builder\""))

        val decoded = json.decodeFromString<Conversation>(encoded)
        assertEquals(BuilderMode.HARNESS_BUILDER, decoded.builderMode)
        assertTrue(decoded.builderMode.usesEmergentHarness)
        assertTrue(StudioFormatUtils.convIsHarnessBuilder(decoded))
        assertFalse(StudioFormatUtils.convIsEmergent(decoded))
        assertFalse(StudioFormatUtils.convIsReanimate(decoded))
        assertTrue(SidebarFilter.entries.contains(SidebarFilter.HARNESS))
        assertEquals("Harness", SidebarFilter.HARNESS.label)

        // Legacy persisted JSON without builderMode must deserialize cleanly to CHAT
        val legacyJson = """{"id":"legacy-1","title":"Old Session","model":"gemini-2.5-flash","messages":[]}"""
        val legacyDecoded = json.decodeFromString<Conversation>(legacyJson)
        assertEquals(BuilderMode.CHAT, legacyDecoded.builderMode)
        assertFalse(StudioFormatUtils.convIsHarnessBuilder(legacyDecoded))
    }

    @Test
    fun allThreeStarterTemplates_scaffoldCleanlyAndScore100() {
        assertEquals("ts-agent-harness", WorkspaceEngine.normalizeTemplateId("ts-harness"))
        assertEquals("python-agent-harness", WorkspaceEngine.normalizeTemplateId("py-harness"))
        assertEquals("spec-only-harness", WorkspaceEngine.normalizeTemplateId("portable-spec"))

        for (templateId in HarnessStarterTemplates.TEMPLATE_IDS) {
            assertTrue("Expected backend-only template for $templateId", WorkspaceEngine.isBackendOnlyTemplate(templateId))
            val (ws, addedPaths) = WorkspaceEngine.initProjectTemplate(
                ws = WorkspaceEngine.createEmptyWorkspace(),
                template = templateId,
                projectTitle = "Audit Demo $templateId",
                overwrite = true,
            )
            assertTrue("Expected files created for $templateId", addedPaths.isNotEmpty())
            assertTrue("Expected AGENT_HARNESS.md for $templateId", ws.files.containsKey("AGENT_HARNESS.md"))
            assertTrue("Expected README.md for $templateId", ws.files.containsKey("README.md"))

            val report = HarnessSpecAuditGuard.auditWorkspace(
                files = ws.files,
                vmFileTree = ws.vmFileTree,
                userPrompt = "Build a headless agent harness",
            )
            assertTrue("Expected ok=true for $templateId, got: ${report.blockingIssues}", report.ok)
            assertEquals("Expected score=100 for $templateId, advisories=${report.advisories}", 100, report.score)
            assertFalse("Starter $templateId should be headless", report.hasWebUi)
            assertEquals(templateId == "spec-only-harness", report.isSpecOnly)
        }
    }

    @Test
    fun pythonStarterTemplate_executesRealUnitTestsCleanly() {
        assumeTrue("python3 runtime required", isCommandAvailable("python3"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Harness Runtime",
            overwrite = true,
        )
        val tmpDir = Files.createTempDirectory("adam_py_harness_test").toFile()
        try {
            ws.files.forEach { (relPath, wf) ->
                val outFile = File(tmpDir, relPath)
                outFile.parentFile?.mkdirs()
                outFile.writeText(wf.content)
            }
            val proc = ProcessBuilder("python3", "-m", "unittest", "discover", "-s", "tests", "-v")
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(15, TimeUnit.SECONDS)
            assertTrue("python3 unittest timed out: $output", finished)
            assertEquals("python3 unittest failed:\n$output", 0, proc.exitValue())
            assertTrue("Expected 5 passing tests:\n$output", output.contains("Ran 5 tests") && output.contains("OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun tsStarterTemplate_executesDryRunWithNode22TypeStripping() {
        assumeTrue("node with --experimental-strip-types required", isCommandAvailable("node"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "TS Harness Runtime",
            overwrite = true,
        )
        val tmpDir = Files.createTempDirectory("adam_ts_harness_test").toFile()
        try {
            ws.files.forEach { (relPath, wf) ->
                val outFile = File(tmpDir, relPath)
                outFile.parentFile?.mkdirs()
                val rewritten = if (relPath.endsWith(".ts")) {
                    wf.content.replace(Regex("""from\s+"\./([a-zA-Z0-9_-]+)\.js""""), """from "./$1.ts"""")
                } else {
                    wf.content
                }
                outFile.writeText(rewritten)
            }
            val probe = ProcessBuilder("node", "--experimental-strip-types", "src/dry-run.ts")
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val output = probe.inputStream.bufferedReader().readText()
            val finished = probe.waitFor(15, TimeUnit.SECONDS)
            assertTrue("node dry-run timed out: $output", finished)
            if (output.contains("bad option: --experimental-strip-types")) {
                assumeTrue("Installed node does not support --experimental-strip-types", false)
            }
            assertEquals("node dry-run failed:\n$output", 0, probe.exitValue())
            assertTrue("Expected DRY_RUN_OK:\n$output", output.contains("DRY_RUN_OK"))
            assertTrue("Expected scenariosPassed:5:\n$output", output.contains("\"scenariosPassed\":5"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun harnessSpecAuditGuard_detectsDefects_falsePositives_andRecoversCleanly() {
        // Empty workspace
        val emptyReport = HarnessSpecAuditGuard.auditWorkspace(emptyMap())
        assertFalse(emptyReport.ok)
        assertEquals(0, emptyReport.score)

        // Broken runtime workspace (all major violations)
        val fakeKey = "AIza" + "A".repeat(35)
        val brokenFiles = mapOf(
            "src/agent.ts" to WorkspaceFile(
                path = "src/agent.ts",
                language = "ts",
                content = """
                    const apiKey = "$fakeKey";
                    while (true) {
                      try {
                        // TODO: wire tool execution
                        runStep();
                      } catch (err) {}
                    }
                """.trimIndent(),
            ),
        )
        val brokenReport = HarnessSpecAuditGuard.auditWorkspace(brokenFiles)
        assertFalse(brokenReport.ok)
        assertTrue(brokenReport.blockingIssues.any { it.contains("AGENT_HARNESS.md") })
        assertTrue(brokenReport.blockingIssues.any { it.contains("batas iterasi") })
        assertTrue(brokenReport.blockingIssues.any { it.contains("catch {}") })
        assertTrue(brokenReport.blockingIssues.any { it.contains("API key") })
        assertTrue(brokenReport.blockingIssues.any { it.contains("TODO") })
        assertTrue(brokenReport.blockingIssues.any { it.contains("dry-run") })

        // State transition: fix all blockers -> clean pass with zero stale issues
        val (cleanWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Recovered Harness",
            overwrite = true,
        )
        val fixedReport = HarnessSpecAuditGuard.auditWorkspace(cleanWs.files)
        assertTrue("Expected clean pass after fix, got: ${fixedReport.blockingIssues}", fixedReport.ok)
        assertEquals(100, fixedReport.score)
        assertTrue(fixedReport.blockingIssues.isEmpty())

        // False-positive guard: TODO and fake secret in test/fixture paths must not trigger blockers
        val testAnnotated = cleanWs.files + mapOf(
            "tests/fixtures/mock_bad.ts" to WorkspaceFile(
                path = "tests/fixtures/mock_bad.ts",
                language = "ts",
                content = "// TODO: intentional fixture\nconst sample = \"$fakeKey\";\n",
            ),
        )
        val fpReport = HarnessSpecAuditGuard.auditWorkspace(testAnnotated)
        assertTrue("Test fixtures must not trigger blockers: ${fpReport.blockingIssues}", fpReport.ok)
        assertEquals(100, fpReport.score)

        // GitHub-ready advisory: missing README.md yields non-blocking advisory (-5 score)
        val noReadmeReport = HarnessSpecAuditGuard.auditWorkspace(cleanWs.files.filterKeys { it != "README.md" })
        assertTrue("Missing README.md must stay non-blocking", noReadmeReport.ok)
        assertEquals(95, noReadmeReport.score)
        assertTrue(noReadmeReport.advisories.any { it.contains("README.md") })

        // Python empty except: pass detection
        val pyEmptyExcept = cleanWs.files + mapOf(
            "harness/extra.py" to WorkspaceFile(
                path = "harness/extra.py",
                language = "py",
                content = "def helper():\n    try:\n        return 1\n    except Exception:\n        pass\n",
            ),
        )
        val pyReport = HarnessSpecAuditGuard.auditWorkspace(pyEmptyExcept)
        assertFalse(pyReport.ok)
        assertTrue(pyReport.blockingIssues.any { it.contains("except: pass") })
    }

    @Test
    fun workspaceVerifyProjectTool_attachesAndEnforcesHarnessAuditAcrossStaticAliasAndAll() = runTest {
        val runtime = testRuntime()
        val (goodWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "ts-agent-harness",
            projectTitle = "Verify Good",
            overwrite = true,
        )
        val badWs = goodWs.copy(
            files = goodWs.files.filterKeys { it != "AGENT_HARNESS.md" },
        )

        // Static check fails when AGENT_HARNESS.md is missing
        val staticBad = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = badWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse(staticBad.ok)
        assertNotNull(staticBad.json.optJSONObject("harnessAudit"))
        assertFalse(staticBad.json.getJSONObject("harnessAudit").getBoolean("ok"))

        // Alias workspace_self_review also enforces harnessAudit
        val aliasBad = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_self_review",
            args = JSONObject(),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = badWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse(aliasBad.ok)
        assertNotNull(aliasBad.json.optJSONObject("harnessAudit"))

        // Full checkType='all' without DAYTONA_API_KEY fails honestly
        val missingKey = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = goodWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = ""),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse(missingKey.ok)
        assertTrue(missingKey.json.optString("error").contains("DAYTONA_API_KEY"))

        // Full checkType='all' with spec-only workspace (no Node/Python roots -> skips VM build) enforces harnessAudit
        val (specWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "spec-only-harness",
            projectTitle = "Spec Verify",
            overwrite = true,
        )
        val brokenSpecWs = specWs.copy(
            files = specWs.files.filterKeys { it != "AGENT_HARNESS.md" },
        )
        var capturedPlan: EmergentPlan? = null
        val allBad = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = brokenSpecWs.copy(
                    plan = EmergentPlan(title = "Spec Plan", summary = "Test", status = "verifying"),
                ),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "test-key"),
                builderMode = BuilderMode.HARNESS_BUILDER,
                onPlan = { capturedPlan = it },
            ),
        )
        assertFalse("checkType='all' must fail when harnessAudit fails", allBad.ok)
        assertTrue(allBad.json.optBoolean("hasHarnessAuditBlockers", false))
        assertTrue(allBad.json.optString("issues").contains("[harnessAudit]"))
        assertEquals("verifying", capturedPlan?.status)

        // Fixing AGENT_HARNESS.md transitions checkType='all' back to ok=true and plan ready
        val allGood = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = specWs.copy(
                    plan = EmergentPlan(title = "Spec Plan", summary = "Test", status = "verifying"),
                ),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "test-key"),
                builderMode = BuilderMode.HARNESS_BUILDER,
                onPlan = { capturedPlan = it },
            ),
        )
        assertTrue("checkType='all' must pass after fixing AGENT_HARNESS.md: ${allGood.json}", allGood.ok)
        assertFalse(allGood.json.optBoolean("hasHarnessAuditBlockers", true))
        assertEquals("ready", capturedPlan?.status)
    }

    @Test
    fun skillRouter_routesHarnessDomainsOnlyWhenRelevantAndGatesUiCorrectly() {
        // Headless Harness Builder
        val headless = AgentSkillRouter.route(
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Bangun CLI agent harness dengan retry dan doom-loop guard",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.HARNESS_ARCHITECTURE in headless.activeDomains)
        assertTrue(AgentSkillDomain.TOOL_SCHEMA_CONTRACTS in headless.activeDomains)
        assertTrue(AgentSkillDomain.HARNESS_GUARDS_SECURITY in headless.activeDomains)
        assertTrue(AgentSkillDomain.PORTABLE_SPEC in headless.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in headless.activeDomains)
        assertFalse(AgentSkillDomain.FRONTEND_MODULAR in headless.activeDomains)
        assertTrue(headless.systemSection.contains("AGENT_HARNESS.md"))

        // Harness Builder WITH web dashboard request -> activates UI skills too
        val withUi = AgentSkillRouter.route(
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Buatkan agent harness lengkap dengan dashboard web monitoring React",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.HARNESS_ARCHITECTURE in withUi.activeDomains)
        assertTrue(AgentSkillDomain.UI_DESIGN in withUi.activeDomains)

        // Zero leak into EMERGENT, REANIMATE, CHAT
        for (otherMode in listOf(BuilderMode.EMERGENT, BuilderMode.REANIMATE, BuilderMode.CHAT)) {
            val otherRoute = AgentSkillRouter.route(
                builderMode = otherMode,
                latestUserPrompt = "Buat aplikasi todo modern",
                workspace = null,
                githubProject = null,
            )
            assertFalse("$otherMode must not activate HARNESS_ARCHITECTURE", AgentSkillDomain.HARNESS_ARCHITECTURE in otherRoute.activeDomains)
            assertFalse("$otherMode must not activate PORTABLE_SPEC", AgentSkillDomain.PORTABLE_SPEC in otherRoute.activeDomains)
        }
    }

    @Test
    fun toolExposureAndVerificationGate_hideWebToolsWhenHeadlessAndEnableWithWebUi() {
        val headlessCaps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = true,
            latestUserPrompt = "Buat python agent harness",
            isHarnessBuilder = true,
            harnessHasWebUi = false,
        )
        assertFalse(GenerateWebAssetTool.isExposed(headlessCaps))
        assertFalse(SandboxCaptureScreenshotTool.isExposed(headlessCaps))
        assertFalse(SandboxE2eVerifyTool.isExposed(headlessCaps))

        val explicitAssetCaps = headlessCaps.copy(
            latestUserPrompt = "Buat python agent harness lengkap dengan logo SVG",
            harnessHasWebUi = false,
        )
        assertTrue(GenerateWebAssetTool.isExposed(explicitAssetCaps))
        assertFalse(SandboxCaptureScreenshotTool.isExposed(explicitAssetCaps))
        assertFalse(SandboxE2eVerifyTool.isExposed(explicitAssetCaps))

        val uiCaps = headlessCaps.copy(
            isPureBackendTask = false,
            latestUserPrompt = "Buat harness dengan web dashboard",
            harnessHasWebUi = true,
        )
        assertTrue(GenerateWebAssetTool.isExposed(uiCaps))
        assertTrue(SandboxCaptureScreenshotTool.isExposed(uiCaps))
        assertTrue(SandboxE2eVerifyTool.isExposed(uiCaps))

        // Init project tool exposes all 3 harness template IDs in declaration
        val decl = WorkspaceInitProjectTool.declaration(headlessCaps).toString()
        assertTrue(decl.contains("ts-agent-harness"))
        assertTrue(decl.contains("python-agent-harness"))
        assertTrue(decl.contains("spec-only-harness"))

        // VerificationGateTracker skips browser screenshot & interactive E2E gates in headless harness mode
        val headlessTracker = BehavioralVerificationTracker(
            isHarnessBuilderMode = true,
            harnessHasWebUi = false,
        )
        headlessTracker.recordToolOutcome(
            toolName = "workspace_write_files",
            args = JSONObject()
                .put("path", "src/App.tsx")
                .put("content", "const api = FastAPI(); fetch('/api/run', { method: 'POST' }); // sqlite"),
            result = AgentToolResult(true, JSONObject().put("writtenPaths", org.json.JSONArray().put("src/App.tsx"))),
        )
        assertFalse(headlessTracker.wroteUiFilesInRun)
        assertFalse("Headless harness HTTP/DB writes must not demand browser E2E gate", headlessTracker.wroteInteractiveCodeInRun)

        // Python test suite detection + harnessAudit blocker propagation + clean re-verify reset
        val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Gate",
            overwrite = true,
        )
        assertTrue("Python unittest suite must be detected by hasRealTestScript", headlessTracker.hasRealTestScript(pyWs))
        headlessTracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            result = AgentToolResult(
                ok = false,
                json = JSONObject().put(
                    "harnessAudit",
                    JSONObject()
                        .put("ok", false)
                        .put("blockingIssues", org.json.JSONArray().put("File spesifikasi portabel AGENT_HARNESS.md belum ditemukan.")),
                ),
            ),
        )
        assertTrue(headlessTracker.hasSelfReviewBlockers)
        val missingWithAuditAndTest = headlessTracker.missingGateRequirements(daytonaActive = true, workspace = pyWs)
        assertTrue(missingWithAuditAndTest.any { it.contains("[harnessAudit]") })
        assertTrue(missingWithAuditAndTest.any { it.contains("checkType=\"test\"") })
        assertFalse(missingWithAuditAndTest.any { it.contains("sandbox_e2e_verify") })

        // Clean re-verify clears harnessAudit blocker & test pass clears test requirement
        headlessTracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            result = AgentToolResult(
                ok = true,
                json = JSONObject().put(
                    "harnessAudit",
                    JSONObject().put("ok", true).put("blockingIssues", org.json.JSONArray()),
                ),
            ),
        )
        headlessTracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "test"),
            result = AgentToolResult(ok = true, json = JSONObject().put("ok", true)),
        )
        assertFalse(headlessTracker.hasSelfReviewBlockers)
        assertTrue(headlessTracker.testPassedInRun)

        // VerificationGateTracker enforces UI gate when harness has web UI enabled
        val uiTracker = BehavioralVerificationTracker(
            isHarnessBuilderMode = true,
            harnessHasWebUi = true,
        )
        uiTracker.recordToolOutcome(
            toolName = "workspace_write_files",
            args = JSONObject().put("path", "src/App.tsx"),
            result = AgentToolResult(true, JSONObject().put("writtenPaths", org.json.JSONArray().put("src/App.tsx"))),
        )
        assertTrue(uiTracker.wroteUiFilesInRun)

        // SubAgent prompt adaptation
        val qaPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "qa_reviewer",
            builderMode = BuilderMode.HARNESS_BUILDER,
        )
        assertTrue(qaPrompt.contains("HARNESS BUILDER"))
        assertTrue(qaPrompt.contains("harnessAudit"))
        assertFalse(qaPrompt.contains("REMOTION"))

        val workerPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "worker_implementer",
            cleanScope = listOf("src/loop.ts"),
            builderMode = BuilderMode.HARNESS_BUILDER,
        )
        assertTrue(workerPrompt.contains("AGENT_HARNESS.md"))
        assertFalse(workerPrompt.contains("generate_web_asset"))

        // SystemPromptCatalog & SkillRouter include Principal Agent Systems Engineer roleplay
        val skill = GeminiSystemPrompts.buildHarnessBuilderSkill(hasWebUi = false)
        assertTrue(skill.contains("Principal Agent Systems Engineer"))
        assertTrue(skill.contains("README.md"))
        assertTrue(skill.contains("AGENT_HARNESS.md"))
        assertTrue(skill.contains("ts-agent-harness"))
        assertTrue(skill.contains("python-agent-harness"))
        assertTrue(skill.contains("spec-only-harness"))
        assertTrue(skill.contains("durationMs"))

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Buat agent harness Python production-grade",
            workspace = null,
            githubProject = null,
        )
        assertTrue(routed.systemSection.contains("Isolasi State"))
        assertTrue(routed.systemSection.contains("README.md"))
    }

    @Test
    fun workspaceInitProjectTool_reportsHarnessBuilderModeWhenDaytonaKeyMissing() = runTest {
        val runtime = testRuntime()
        val res = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject().put("template", "ts-agent-harness"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = ""),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse(res.ok)
        val err = res.json.optString("error")
        assertTrue("Expected Mode Harness Builder in error, got: $err", err.contains("Mode Harness Builder"))
        assertFalse(err.contains("Mode Emergent E1"))
    }

    @Test
    fun demoStreamSimulator_scaffoldsTsHarnessAndReportsHonestNotes() = runTest {
        var latestWs: VirtualWorkspace? = null
        val textBuf = StringBuilder()
        var finishedReason: String? = null
        var errorMsg: String? = null

        runDemoSseStream(
            model = "gemini-2.5-pro",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat agent harness riset")),
            settings = AppSettings(),
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspaceInitial = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { textBuf.append(text) }
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onFinish(usedModel: String, finishReason: String?) { finishedReason = finishReason }
                override fun onError(message: String, retryable: Boolean) { errorMsg = message }
            },
        )

        assertEquals(null, errorMsg)
        assertEquals("STOP", finishedReason)
        val ws = requireNotNull(latestWs)
        assertTrue(ws.files.containsKey("AGENT_HARNESS.md"))
        assertTrue(ws.files.containsKey("src/loop.ts"))
        assertTrue(textBuf.toString().contains("DAYTONA_API_KEY"))
        assertTrue(textBuf.toString().contains("MODEL_API_KEY"))
        assertTrue(PersonaCatalog.STARTER_PROMPTS.any { it.builderMode == BuilderMode.HARNESS_BUILDER })
    }

    @Test
    fun existingModes_remainCompletelyUnaffectedByHarnessBuilder() = runTest {
        val runtime = testRuntime()

        // 1. Conversation classification & sidebar isolation
        val emergentConv = Conversation(
            id = "e1-1",
            title = "Web Store",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.EMERGENT,
            workspace = WorkspaceEngine.initProjectTemplate(
                WorkspaceEngine.createEmptyWorkspace(),
                "vite-react-ts",
                "Web Store",
            ).first,
        )
        val harnessConv = Conversation(
            id = "hrn-1",
            title = "Agent Runner",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspace = WorkspaceEngine.initProjectTemplate(
                WorkspaceEngine.createEmptyWorkspace(),
                "ts-agent-harness",
                "Agent Runner",
            ).first,
        )
        assertTrue(StudioFormatUtils.convIsEmergent(emergentConv))
        assertFalse(StudioFormatUtils.convIsHarnessBuilder(emergentConv))
        assertFalse(StudioFormatUtils.convIsEmergent(harnessConv))
        assertTrue(StudioFormatUtils.convIsHarnessBuilder(harnessConv))
        assertFalse("Standard vite-react-ts must not include AGENT_HARNESS.md", emergentConv.workspace?.files?.containsKey("AGENT_HARNESS.md") == true)

        // 2. Primary mode skills & Daytona hints stay isolated for CHAT, EMERGENT, REANIMATE
        val emergentSkills = GeminiSystemPrompts.buildModePrimarySkills(
            isEmergent = true,
            isReanimate = false,
            includeUiPrompts = true,
            isPureQuestionOnlyTurn = false,
            isHarnessBuilder = false,
            harnessHasWebUi = false,
        ).joinToString("\n")
        assertFalse(emergentSkills.contains("AGENT HARNESS BUILDER"))
        assertFalse(GeminiSystemPrompts.buildDaytonaHint(isEmergent = true, isReanimate = false, isHarnessBuilder = false).contains("HARNESS BUILDER"))

        val reanimateSkills = GeminiSystemPrompts.buildModePrimarySkills(
            isEmergent = true,
            isReanimate = true,
            includeUiPrompts = false,
            isPureQuestionOnlyTurn = false,
            isHarnessBuilder = false,
            harnessHasWebUi = false,
        ).joinToString("\n")
        assertFalse(reanimateSkills.contains("AGENT HARNESS BUILDER"))
        assertFalse(GeminiSystemPrompts.buildDaytonaHint(isEmergent = true, isReanimate = true, isHarnessBuilder = false).contains("HARNESS BUILDER"))

        // 3. Tool exposure & BehavioralVerificationTracker remain intact for EMERGENT web apps
        val emergentWebCaps = HarnessCapabilities(
            workspace = emergentConv.workspace,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Buat dashboard ecommerce modern",
            isReanimate = false,
            isHarnessBuilder = false,
            harnessHasWebUi = false,
        )
        assertTrue(GenerateWebAssetTool.isExposed(emergentWebCaps))
        assertTrue(SandboxCaptureScreenshotTool.isExposed(emergentWebCaps))
        assertTrue(SandboxE2eVerifyTool.isExposed(emergentWebCaps))

        val emergentTracker = BehavioralVerificationTracker(isHarnessBuilderMode = false, harnessHasWebUi = false)
        emergentTracker.recordToolOutcome(
            toolName = "workspace_write_files",
            args = JSONObject()
                .put("path", "src/api.ts")
                .put("content", "fetch('/api/orders', { method: 'POST' })"),
            result = AgentToolResult(true, JSONObject().put("writtenPaths", org.json.JSONArray().put("src/api.ts"))),
        )
        assertTrue("EMERGENT interactive API writes must still trigger E2E gate", emergentTracker.wroteInteractiveCodeInRun)

        // 4. WorkspaceVerifyProjectTool does not attach harnessAudit in EMERGENT or REANIMATE
        val emergentVerifyStatic = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = emergentConv.workspace,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(),
                builderMode = BuilderMode.EMERGENT,
            ),
        )
        assertFalse(emergentVerifyStatic.json.has("harnessAudit"))

        // 5. Missing DAYTONA_API_KEY error preserves EMERGENT & REANIMATE mode labels
        val emergentMissingKey = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject().put("template", "vite-react-ts"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = ""),
                builderMode = BuilderMode.EMERGENT,
            ),
        )
        assertTrue(emergentMissingKey.json.optString("error").contains("Mode Emergent E1"))

        val reanimateMissingKey = WorkspaceInitProjectTool.execute(
            toolName = "workspace_init_project",
            args = JSONObject().put("template", "remotion"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = WorkspaceEngine.createEmptyWorkspace(),
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = ""),
                builderMode = BuilderMode.REANIMATE,
            ),
        )
        assertTrue(reanimateMissingKey.json.optString("error").contains("Mode Reanimate"))
    }

    @Test
    fun polyglotVmPythonCheck_executesUnittestWhenPytestAbsentAndFailsHonestlyOnFailuresOrZeroTests() {
        assumeTrue("python3 and bash required", isCommandAvailable("python3") && isCommandAvailable("bash"))
        val python3Path = ProcessBuilder("which", "python3").start().inputStream.bufferedReader().readText().trim()
        assumeTrue("absolute python3 path required", python3Path.isNotBlank())

        val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Unittest E2E",
            overwrite = true,
        )
        val tmpHome = Files.createTempDirectory("adam_vm_py_check").toFile()
        try {
            val fakeBin = File(tmpHome, "bin").apply { mkdirs() }
            Files.createSymbolicLink(File(fakeBin, "python3").toPath(), File(python3Path).toPath())

            val appDir = File(tmpHome, "adam-app").apply { mkdirs() }
            pyWs.files.forEach { (rel, wf) ->
                val out = File(appDir, rel)
                out.parentFile?.mkdirs()
                out.writeText(wf.content)
            }

            val checkCmd = buildPolyglotVmCheckCommand(
                nodeRoots = emptyList(),
                pythonRoots = listOf("."),
                checkType = "test",
                okMarker = "__ADAM_CHECK_OK__",
            )
            // 1. Validate bash syntax first
            val syntaxProc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            syntaxProc.outputStream.bufferedWriter().use { it.write(checkCmd) }
            val syntaxOut = syntaxProc.inputStream.bufferedReader().readText()
            assertEquals("bash -n failed:\n$syntaxOut\n$checkCmd", 0, syntaxProc.waitFor())

            fun runEmittedScript(targetDir: File): Pair<Int, String> {
                val fakeHome = targetDir.parentFile!!
                val pb = ProcessBuilder("bash", "-c", checkCmd)
                pb.environment()["HOME"] = fakeHome.absolutePath
                pb.environment()["PATH"] = "${fakeBin.absolutePath}:/bin:/usr/bin"
                pb.redirectErrorStream(true)
                val p = pb.start()
                val out = p.inputStream.bufferedReader().readText()
                assertTrue("Check command timed out:\n$out", p.waitFor(20, TimeUnit.SECONDS))
                return p.exitValue() to out
            }

            // 2. Happy path: pytest absent (isolated PATH without pytest) -> unittest runs all 5 tests and succeeds
            val (okExit, okOut) = runEmittedScript(appDir)
            assertEquals("Expected unittest fallback exit 0, got:\n$okOut", 0, okExit)
            assertTrue("Expected Ran 5 tests in output:\n$okOut", okOut.contains("Ran 5 tests"))
            assertTrue("Expected __ADAM_CHECK_OK__:\n$okOut", okOut.contains("__ADAM_CHECK_OK__"))

            // 3. Real test failure must exit 5 and NEVER emit __ADAM_CHECK_OK__
            val brokenTest = File(appDir, "tests/test_fail.py")
            brokenTest.writeText(
                """
                import unittest
                class TestFail(unittest.TestCase):
                    def test_broken(self):
                        self.assertEqual(1, 2)
                """.trimIndent(),
            )
            val (failExit, failOut) = runEmittedScript(appDir)
            assertEquals("Failing unittest must exit 5:\n$failOut", 5, failExit)
            assertFalse("Failing test must NOT emit __ADAM_CHECK_OK__:\n$failOut", failOut.contains("__ADAM_CHECK_OK__"))

            // 4. Pytest-only style test without pytest installed (Ran 0 tests) must exit 5 (zero false pass)
            File(appDir, "tests").deleteRecursively()
            File(appDir, "tests").mkdirs()
            File(appDir, "tests/test_pytest_style.py").writeText("def test_only_pytest():\n    assert True\n")
            val (zeroExit, zeroOut) = runEmittedScript(appDir)
            assertEquals("0-test unittest run without pytest must exit 5:\n$zeroOut", 5, zeroExit)
            assertFalse("0-test run must NOT emit __ADAM_CHECK_OK__:\n$zeroOut", zeroOut.contains("__ADAM_CHECK_OK__"))

            // 5. Root-level test_root.py with non-test tests/fixtures/ subdir -> must discover root test_root.py via UNIT_DIR='.'
            File(appDir, "tests").deleteRecursively()
            File(appDir, "tests/fixtures").mkdirs()
            File(appDir, "tests/fixtures/helper.py").writeText("VALUE = 42\n")
            File(appDir, "test_root.py").writeText(
                """
                import unittest
                from tests.fixtures.helper import VALUE
                class TestRoot(unittest.TestCase):
                    def test_value(self):
                        self.assertEqual(VALUE, 42)
                """.trimIndent(),
            )
            val (rootExit, rootOut) = runEmittedScript(appDir)
            assertEquals("Root unittest with fixture-only tests/ dir must exit 0:\n$rootOut", 0, rootExit)
            assertTrue(rootOut.contains("Ran 1 test") && rootOut.contains("__ADAM_CHECK_OK__"))

            // 6. pytest.ini without pytest installed and without unittest files must fail honestly (exit 5 + NO_PYTEST)
            File(appDir, "test_root.py").delete()
            File(appDir, "tests").deleteRecursively()
            File(appDir, "pytest.ini").writeText("[pytest]\ntestpaths = tests\n")
            val (iniExit, iniOut) = runEmittedScript(appDir)
            assertEquals("pytest.ini without pytest must exit 5:\n$iniOut", 5, iniExit)
            assertTrue(iniOut.contains("NO_PYTEST"))
            assertFalse(iniOut.contains("__ADAM_CHECK_OK__"))

            // 7. Polyglot FastAPI dir without any tests prints NO_PYTHON_TESTS and passes cleanly
            File(appDir, "pytest.ini").delete()
            val (noTestsExit, noTestsOut) = runEmittedScript(appDir)
            assertEquals("Python dir with no test files must exit 0:\n$noTestsOut", 0, noTestsExit)
            assertTrue(noTestsOut.contains("NO_PYTHON_TESTS"))
            assertTrue(noTestsOut.contains("__ADAM_CHECK_OK__"))
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun harnessBuilder_midRunWebUiCreation_activatesBrowserToolsAndEnforcesVisualGate() = runBlocking {
        val capturedRequestBodies = mutableListOf<String>()
        var roundNo = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-hrn"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-hrn","state":"started"}"""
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
                capturedRequestBodies.add(buf.readUtf8())
                val sse = when (roundNo++) {
                    0 -> {
                        val fcArgs = JSONObject().put(
                            "files",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("path", "index.html")
                                        .put("content", "<!doctype html><html><body><div id='root'></div></body></html>"),
                                )
                                .put(
                                    JSONObject()
                                        .put("path", "src/App.tsx")
                                        .put("content", "export default function App() { return <main>Monitor</main>; }"),
                                ),
                        )
                        val candidate = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put(
                                        "parts",
                                        JSONArray().put(
                                            JSONObject().put(
                                                "functionCall",
                                                JSONObject()
                                                    .put("name", "workspace_write_files")
                                                    .put("args", fcArgs),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        )
                        "data: $candidate\n\n"
                    }
                    else -> {
                        """data: {"candidates":[{"content":{"parts":[{"text":"UI monitoring siap."}]},"finishReason":"STOP"}]}""" + "\n\n"
                    }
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

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val journals = mutableListOf<PersistedAgentRunJournal>()
        var incompleteReason: String? = null
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat agent harness untuk monitor antrian tugas")),
            settings = AppSettings(apiKey = "AIzaHarnessDynamicUiTest", daytonaApiKey = "dt-test"),
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspaceInitial = VirtualWorkspace(projectId = "hrn-dyn-ui"),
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
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteReason = reason }
                override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) { journals.add(journal) }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) { incompleteReason = message }
            },
        )

        // Round 0 started headless (no screenshot tool); Round 1+ MUST expose screenshot tool & enforce browser QA gate
        assertTrue("Expected >= 2 LLM requests (round 0 + gate retries)", capturedRequestBodies.size >= 2)
        assertFalse("Round 0 headless prompt should hide sandbox_capture_screenshot", capturedRequestBodies[0].contains("sandbox_capture_screenshot"))
        assertTrue("Round 1 after writing index.html & App.tsx MUST expose sandbox_capture_screenshot", capturedRequestBodies[1].contains("sandbox_capture_screenshot"))
        assertTrue("Round 1 verification gate must detect UI files & demand real-browser audit", journals.last().wroteUiFilesInRun)
        assertTrue("Persisted journal must record harnessHasWebUiInRun=true", journals.last().harnessHasWebUiInRun)
        assertTrue("Gate prompt must mention browser QA or screenshot when UI created mid-run", capturedRequestBodies.drop(2).any { it.contains("sandbox_capture_screenshot") || it.contains("sandbox_e2e_verify") })
        assertNotNull("Ending without verification must report incomplete", incompleteReason)

        // Backward compatibility: legacy PersistedAgentRunJournal JSON without harnessHasWebUiInRun deserializes cleanly
        val legacyJournal = json.decodeFromString<PersistedAgentRunJournal>("""{"lastCompletedRound":2,"wroteFilesInRun":true}""")
        assertFalse(legacyJournal.harnessHasWebUiInRun)

        // Hydrating a resumed journal with harnessHasWebUiInRun=true restores dynamic Web UI enforcement
        val hydratedUiTracker = BehavioralVerificationTracker(isHarnessBuilderMode = true, harnessHasWebUi = false)
        hydratedUiTracker.hydrateFromJournal(
            PersistedAgentRunJournal(
                wroteFilesInRun = true,
                wroteUiFilesInRun = true,
                staticOrBuildVerified = true,
                vmBuildPassedInRun = true,
                harnessHasWebUiInRun = true,
            ),
        )
        assertTrue(hydratedUiTracker.harnessHasWebUi)
        val resumedReqs = hydratedUiTracker.missingGateRequirements(daytonaActive = true, workspace = null)
        assertTrue("Resumed harness with Web UI must require browser QA", resumedReqs.any { it.contains("sandbox_capture_screenshot") || it.contains("sandbox_e2e_verify") })
    }

    @Test
    fun specOnlyHarness_exportZipAndVmCheckSync_neverInjectBogusPackageJson() = runBlocking {
        val (specWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "spec-only-harness",
            projectTitle = "Portable Spec Harness",
            overwrite = true,
        )

        // 1. scaffoldRunnableProjectFiles & buildProjectZipBytes must NOT fabricate package.json
        val scaffolded = WorkspaceEngine.scaffoldRunnableProjectFiles(specWs.files, "Portable Spec Harness").toMap()
        assertFalse("spec-only-harness must NOT fabricate package.json", scaffolded.containsKey("package.json"))

        val zipBytes = WorkspaceEngine.buildProjectZipBytes(specWs.files, "Portable Spec Harness")
        val zipPaths = linkedSetOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                zipPaths.add(entry.name)
                entry = zis.nextEntry
            }
        }
        assertFalse("Exported ZIP of spec-only-harness must NOT contain package.json", zipPaths.contains("package.json"))
        assertTrue(zipPaths.contains("AGENT_HARNESS.md"))
        assertTrue(zipPaths.contains("harness.schema.json"))

        // 2. Custom spec-only workspace without README.md must also stay clean of npm README & package.json
        val minimalSpecFiles = specWs.files.filterKeys { it != "README.md" }
        val minimalScaffolded = WorkspaceEngine.scaffoldRunnableProjectFiles(minimalSpecFiles, "Minimal Spec").toMap()
        assertFalse(minimalScaffolded.containsKey("package.json"))
        assertFalse(minimalScaffolded.containsKey("README.md"))

        // 3. runSandboxCheckProjectImpl(checkType="build") on spec-only-harness must NOT sync a bogus package.json to Daytona
        val syncedPathsToVm = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqBody = buf.readUtf8()
                if (url.contains("/files/upload") || url.contains("toolbox")) {
                    // Daytona file sync passes path in query or multipart/json body
                    req.url.queryParameter("path")?.let { syncedPathsToVm.add(it) }
                    Regex("\"destination\":\"([^\"]+)\"").findAll(reqBody).forEach { m ->
                        syncedPathsToVm.add(m.groupValues[1])
                    }
                }
                val body = when {
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-spec"}"""
                    url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ADAM_CHECK_OK__").toString()
                    else -> """{"id":"sb-spec","state":"started"}"""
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
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = mutableSetOf(),
        )
        var updatedWs = specWs
        val checkRes = runSandboxCheckProjectImpl(
            runtime = runtime,
            args = JSONObject().put("checkType", "build"),
            ws = specWs,
            settings = AppSettings(daytonaApiKey = "dt-test"),
            onWorkspaceUpdate = { updatedWs = it },
            onStatus = {},
        )
        assertTrue("Expected spec-only build check to succeed: ${checkRes.json}", checkRes.ok)
        assertFalse("Daytona VM sync must NOT upload a fabricated package.json for spec-only-harness", syncedPathsToVm.any { it.endsWith("package.json") })

        // 4. Regression guard: static-html (with index.html) STILL receives static-serve package.json when missing
        val htmlOnly = mapOf(
            "index.html" to WorkspaceFile("index.html", "<!doctype html><html><body>Hi</body></html>", "html"),
        )
        val htmlScaffold = WorkspaceEngine.scaffoldRunnableProjectFiles(htmlOnly, "Static Site").toMap()
        assertTrue("static-html must still receive static-serve package.json", htmlScaffold.containsKey("package.json"))
    }

    @Test
    fun pythonHarness_workspaceVerifyTest_surfacesUnittestFailureAndClearsOnPass() = runBlocking {
        val (pyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "python-agent-harness",
            projectTitle = "Py Verify E2E",
            overwrite = true,
        )
        var simulatedExitCode = 5
        var simulatedOutput = "FAIL: test_broken\nFAILED (failures=1)\n"
        val executedCommands = mutableListOf<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val bodyText = buf.readUtf8()
                val body = when {
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-py"}"""
                    url.endsWith("/process/execute") -> {
                        val cmd = JSONObject(bodyText).optString("command")
                        val unquoted = cmd.replace("'\\''", "'")
                        if (unquoted.contains("__ADAM_CHECK_OK__")) {
                            executedCommands.add(unquoted)
                            JSONObject()
                                .put("exitCode", simulatedExitCode)
                                .put("result", simulatedOutput)
                                .toString()
                        } else {
                            // syncFiles / directory prep must succeed before VM check command runs
                            JSONObject()
                                .put("exitCode", 0)
                                .put("result", "ok")
                                .toString()
                        }
                    }
                    else -> """{"id":"sb-py","state":"started"}"""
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

        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = mutableSetOf(),
        )
        val tracker = BehavioralVerificationTracker(
            isHarnessBuilderMode = true,
            harnessHasWebUi = false,
        )
        // Mark workspace mutated in run
        tracker.recordToolOutcome(
            toolName = "workspace_init_project",
            args = JSONObject().put("template", "python-agent-harness"),
            result = AgentToolResult(true, JSONObject().put("ok", true)),
        )

        // 1. Failing Python unittest (exit 5) -> tool returns ok=false and gate keeps requiring test pass
        val failRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "test"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = pyWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertFalse("Expected checkType='test' failure to return ok=false", failRes.ok)
        assertEquals("Expected unittest failure exit code 5", 5, failRes.json.optInt("exitCode"))
        assertTrue(
            "Executed VM command must include unittest discover fallback",
            executedCommands.lastOrNull()?.contains("-m unittest discover") == true,
        )
        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "test"), failRes)
        assertFalse(tracker.testPassedInRun)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = pyWs).any { it.contains("test") })

        // 2. Passing Python unittest (exit 0 + __ADAM_CHECK_OK__) -> clears test requirement
        simulatedExitCode = 0
        simulatedOutput = "Ran 5 tests in 0.01s\nOK\n__ADAM_CHECK_OK__\n"
        val passRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "test"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = pyWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(daytonaApiKey = "dt-test"),
                builderMode = BuilderMode.HARNESS_BUILDER,
            ),
        )
        assertTrue("Expected checkType='test' pass to return ok=true: ${passRes.json}", passRes.ok)
        tracker.recordToolOutcome("workspace_verify_project", JSONObject().put("checkType", "test"), passRes)
        assertTrue(tracker.testPassedInRun)
    }

    @Test
    fun harnessBuilder_workerParallelWebUiCreation_refreshesTrackerAndEnforcesBrowserQa() = runBlocking {
        val capturedMainRequests = mutableListOf<String>()
        var mainCallIdx = 0

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("daytona")) {
                    val body = when {
                        url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-wp"}"""
                        url.endsWith("/process/execute") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        else -> """{"id":"sb-wp","state":"started"}"""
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
                val bodyStr = buf.readUtf8()

                val sysText = JSONObject(bodyStr).optJSONObject("systemInstruction")?.toString().orEmpty()
                val isSubAgent = sysText.contains("Sub-Agent Specialist")
                val sse = if (isSubAgent) {
                    val alreadyExecutedTool = bodyStr.contains("functionResponse")
                    if (alreadyExecutedTool) {
                        """data: {"candidates":[{"content":{"parts":[{"text":"Worker selesai."}]},"finishReason":"STOP"}]}""" + "\n\n"
                    } else if (bodyStr.contains("App.tsx")) {
                        val call = JSONObject()
                            .put("name", "workspace_write_file")
                            .put(
                                "args",
                                JSONObject()
                                    .put("path", "src/App.tsx")
                                    .put("content", "export default function App() { return <section>Worker UI</section>; }"),
                            )
                        val cand = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put("parts", JSONArray().put(JSONObject().put("functionCall", call))),
                                ),
                            ),
                        )
                        "data: $cand\n\n"
                    } else {
                        val call = JSONObject()
                            .put("name", "workspace_write_file")
                            .put(
                                "args",
                                JSONObject()
                                    .put("path", "src/loop.ts")
                                    .put("content", "export const MAX_ROUNDS = 4;"),
                            )
                        val cand = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put("parts", JSONArray().put(JSONObject().put("functionCall", call))),
                                ),
                            ),
                        )
                        "data: $cand\n\n"
                    }
                } else {
                    val idx = synchronized(capturedMainRequests) {
                        capturedMainRequests.add(bodyStr)
                        mainCallIdx++
                    }
                    if (idx == 0) {
                        // Emit 2 parallel worker_implementer delegations with disjoint scopes
                        val worker1 = JSONObject().put(
                            "functionCall",
                            JSONObject()
                                .put("name", "delegate_subagent")
                                .put(
                                    "args",
                                    JSONObject()
                                        .put("role", "worker_implementer")
                                        .put("goal", "Tulis src/loop.ts")
                                        .put("scopePaths", JSONArray().put("src/loop.ts")),
                                ),
                        )
                        val worker2 = JSONObject().put(
                            "functionCall",
                            JSONObject()
                                .put("name", "delegate_subagent")
                                .put(
                                    "args",
                                    JSONObject()
                                        .put("role", "worker_implementer")
                                        .put("goal", "Tulis src/App.tsx")
                                        .put("scopePaths", JSONArray().put("src/App.tsx")),
                                ),
                        )
                        val cand = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject().put(
                                    "content",
                                    JSONObject().put("parts", JSONArray().put(worker1).put(worker2)),
                                ),
                            ),
                        )
                        "data: $cand\n\n"
                    } else {
                        """data: {"candidates":[{"content":{"parts":[{"text":"Semua worker selesai."}]},"finishReason":"STOP"}]}""" + "\n\n"
                    }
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

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val journals = mutableListOf<PersistedAgentRunJournal>()
        var latestWs: VirtualWorkspace? = null
        var incompleteReason: String? = null
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat agent harness pemroses data")),
            settings = AppSettings(apiKey = "AIzaWorkerParallelUiTest", daytonaApiKey = "dt-test"),
            builderMode = BuilderMode.HARNESS_BUILDER,
            workspaceInitial = VirtualWorkspace(projectId = "hrn-worker-ui"),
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
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteReason = reason }
                override fun onRunJournalUpdated(journal: PersistedAgentRunJournal) { journals.add(journal) }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) { incompleteReason = message }
            },
        )

        val mergedFiles = requireNotNull(latestWs).files
        assertTrue("Expected src/loop.ts merged from parallel worker 1", mergedFiles.containsKey("src/loop.ts"))
        assertTrue("Expected src/App.tsx merged from parallel worker 2", mergedFiles.containsKey("src/App.tsx"))
        assertTrue(capturedMainRequests.size >= 2)
        assertFalse("Round 0 headless should hide screenshot tool", capturedMainRequests[0].contains("sandbox_capture_screenshot"))
        assertTrue("Round 1 after parallel worker wrote App.tsx MUST expose screenshot tool", capturedMainRequests[1].contains("sandbox_capture_screenshot"))
        assertTrue("WORKER_PARALLEL path must record wroteUiFilesInRun=true", journals.last().wroteUiFilesInRun)
        assertTrue("WORKER_PARALLEL path must persist harnessHasWebUiInRun=true", journals.last().harnessHasWebUiInRun)
        assertNotNull("Must block completion until browser/build verification passes", incompleteReason)
    }
}
