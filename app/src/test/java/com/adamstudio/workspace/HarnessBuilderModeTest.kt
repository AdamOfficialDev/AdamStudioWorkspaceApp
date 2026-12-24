package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.DaytonaClient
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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
}
