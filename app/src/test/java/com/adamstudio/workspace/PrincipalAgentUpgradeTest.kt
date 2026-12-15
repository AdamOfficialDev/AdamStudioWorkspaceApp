package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildActivePlanSystemSection
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.mergePlanPreservingProgress
import com.adamstudio.workspace.data.remote.updateVerifiedStateAfterTool
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.ui.components.VisualQaOrganizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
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

class PrincipalAgentUpgradeTest {

    @Test
    fun skillRouter_routesContextAwareModularSkillsAcrossDomains() {
        // 1. New UMKM web app in Emergent -> UI_DESIGN + FRONTEND_MODULAR
        val uiRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan website landing page UMKM kedai kopi lengkap dengan keranjang order",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in uiRoute.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in uiRoute.activeDomains)
        assertFalse(AgentSkillDomain.BACKEND_SECURITY in uiRoute.activeDomains)
        assertFalse(uiRoute.systemSection.contains("Anti-AI-Slop"))
        assertTrue(uiRoute.systemSection.contains("Kelengkapan 4 State UI"))

        // 2. Pure backend API task without UI files -> BACKEND_SECURITY, skips UI_DESIGN
        val backendRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buat endpoint REST API Express dengan validasi JWT dan schema SQL",
            workspace = VirtualWorkspace(
                files = mapOf("server/index.ts" to WorkspaceFile("server/index.ts", "export {}", "typescript")),
            ),
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in backendRoute.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in backendRoute.activeDomains)

        // 3. Bug fix in existing GitHub repo -> SURGICAL_DEBUG
        val debugRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Perbaiki error crash saat submit form di halaman checkout",
            workspace = null,
            githubProject = GitHubProjectContext(
                owner = "acme",
                repo = "store",
                branch = "main",
                treePaths = listOf("src/App.tsx", "src/components/CheckoutForm.tsx"),
            ),
        )
        assertTrue(AgentSkillDomain.SURGICAL_DEBUG in debugRoute.activeDomains)
        assertTrue(uiRoute.systemSection.isNotBlank())

        // 4. Pure conceptual question in Chat mode -> zero bloat
        val chatQnA = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "Apa itu dependency injection?",
            workspace = null,
            githubProject = null,
        )
        assertTrue(chatQnA.activeDomains.isEmpty())
        assertEquals("", chatQnA.systemSection)
    }

    @Test
    fun verifyWorkspaceProject_catchesSecretLeaksMonolithAndEmptyStubs() {
        val longBody = (1..570).joinToString("\n") { "  const line$it = $it;" }
        val leakyFiles = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"app","dependencies":{"react":"^18.3.1"}}""",
                "json",
            ),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                """
                const KEY = "AIzaSyD1234567890ABCDEFGHIJKLMNOPQRSTUVWX";
                export default function App() {
                $longBody
                  return (
                    <div>
                      <button onClick={() => {}}>A</button>
                      <button onClick={() => {}}>B</button>
                      <a href="#">1</a><a href="#">2</a><a href="#">3</a>
                    </div>
                  );
                }
                """.trimIndent(),
                "tsx",
            ),
        )

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(leakyFiles)
        assertFalse(ok)
        @Suppress("UNCHECKED_CAST")
        val issues = report["issues"] as List<String>
        @Suppress("UNCHECKED_CAST")
        val warnings = report["warnings"] as List<String>

        assertTrue(issues.any { it.contains("API key/token sensitif") })
        assertTrue(warnings.any { it.contains("terlalu panjang") })
        assertTrue(warnings.any { it.contains("onClick={() => {}}") })
        assertTrue(warnings.any { it.contains("href=\"#\"") })
    }

    @Test
    fun findFileDependents_detectsRelativeAndAliasConsumers() {
        val files = linkedMapOf(
            "src/types/order.ts" to WorkspaceFile("src/types/order.ts", "export interface Order { id: string; }", "typescript"),
            "src/hooks/useOrders.ts" to WorkspaceFile("src/hooks/useOrders.ts", "import { Order } from '../types/order';", "typescript"),
            "src/components/OrderCard.tsx" to WorkspaceFile("src/components/OrderCard.tsx", "import type { Order } from '@/types/order';", "tsx"),
            "src/components/Footer.tsx" to WorkspaceFile("src/components/Footer.tsx", "export function Footer() { return null; }", "tsx"),
        )

        val impacted = WorkspaceToolHelpers.findFileDependents(files, listOf("src/types/order.ts"))
        assertEquals(
            listOf("src/components/OrderCard.tsx", "src/hooks/useOrders.ts"),
            impacted["src/types/order.ts"],
        )
    }

    private val testJson = Json { ignoreUnknownKeys = true }

    @Test
    fun parseProjectDiagnostics_parsesEslintUnixStylishAndTscFormats() {
        val mixedOutput = """
            src/components/Hero.tsx(14,9): error TS2322: Type 'number' is not assignable to type 'string'.
            src/hooks/useCart.ts:28:6: error React Hook useEffect has a missing dependency: 'items'. [react-hooks/exhaustive-deps]
            src/utils/format.ts:12:3: Unexpected any. [Warning/@typescript-eslint/no-explicit-any]
            /home/daytona/adam-app/src/pages/Menu.tsx
              42:11  warning  'unusedFlag' is assigned a value but never used  @typescript-eslint/no-unused-vars
        """.trimIndent()

        val diags = WorkspaceToolHelpers.parseProjectDiagnostics(mixedOutput)
        assertEquals(4, diags.size)
        assertEquals("TS2322", diags[0].code)
        assertEquals("react-hooks/exhaustive-deps", diags[1].code)
        assertEquals("src/hooks/useCart.ts", diags[1].file)
        assertEquals(28, diags[1].line)
        assertEquals("@typescript-eslint/no-explicit-any", diags[2].code)
        assertEquals("warning", diags[2].severity)
        assertEquals("src/pages/Menu.tsx", diags[3].file)
        assertEquals("@typescript-eslint/no-unused-vars", diags[3].code)
        assertEquals("warning", diags[3].severity)
    }

    @Test
    fun emergentPlan_preservesDesignAndApiContractBackwardCompatibly() {
        val legacyPlanJson = """{"title":"Legacy","summary":"Old","tasks":[]}"""
        val decodedLegacy = testJson.decodeFromString<EmergentPlan>(legacyPlanJson)
        assertNull(decodedLegacy.designContract)
        assertNull(decodedLegacy.apiContract)

        val prev = EmergentPlan(
            title = "Toko Roti",
            summary = "Web UMKM",
            designContract = "Warm Cream #FAF6F0, Espresso #2C1810, Playfair + Inter",
            apiContract = "GET /api/products, POST /api/orders",
            tasks = listOf(EmergentPlanTask("t1", "Scaffold", "completed")),
            status = "building",
        )
        val merged = mergePlanPreservingProgress(
            prevPlan = prev,
            incomingTitle = "Toko Roti",
            incomingSummary = "",
            incomingStack = emptyList(),
            incomingTasks = listOf(EmergentPlanTask("t2", "Checkout", "in_progress")),
            explicitPlanStatus = "building",
            isResumeTurn = false,
        )
        assertEquals(prev.designContract, merged.designContract)
        assertEquals(prev.apiContract, merged.apiContract)

        val sys = buildActivePlanSystemSection(merged, workspace = null, isResumeTurn = false)
        assertTrue(sys.contains("Kontrak Desain (WAJIB KONSISTEN): Warm Cream #FAF6F0"))
        assertTrue(sys.contains("Kontrak API & Data (WAJIB KONSISTEN): GET /api/products"))
    }

    @Test
    fun declarationsAndGeminiEngine_exposeContractsLintAndModularSkills() = runBlocking {
        val wsDecls = buildWorkspaceDeclarations().first { it.getString("name") == "emergent_plan" }
        val planProps = wsDecls.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(planProps.has("action"))
        assertTrue(planProps.has("designContract"))
        assertTrue(planProps.has("apiContract"))

        val checkDecl = buildWorkspaceDeclarations().first { it.getString("name") == "workspace_verify_project" }
        val checkEnums = checkDecl.getJSONObject("parameters").getJSONObject("properties")
            .getJSONObject("checkType").getJSONArray("enum").toString()
        assertTrue(checkEnums.contains("lint"))
        assertTrue(checkEnums.contains("static"))
        assertTrue(checkEnums.contains("test"))

        var capturedPayload: JSONObject? = null
        val sseSuccess = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}]},\"finishReason\":\"STOP\"}]}\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayload = JSONObject(buf.readUtf8())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseSuccess.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, { }, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
        )
        val noop = object : GeminiStreamCallbacks {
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
        }

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buatkan dashboard SaaS + REST API Express", createdAt = 1L)),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noop,
        )
        val sysText = capturedPayload!!.getJSONObject("systemInstruction").toString()
        assertTrue(sysText.contains("MODULAR ENGINEERING SKILLS AKTIF"))
        assertTrue(sysText.contains("SKILL: UI & DESIGN CRAFTSMANSHIP"))
        assertTrue(sysText.contains("SKILL: FRONTEND MODULARITY"))
        assertTrue(sysText.contains("SKILL: BACKEND, API & SECURITY"))
    }

    @Test
    fun skillRouter_honorsVisualTargetAndPlanContractsAcrossFollowUps() {
        // 1. Terse prompt + visualTarget attachment -> forces UI_DESIGN + FRONTEND_MODULAR
        val visualTargetRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "tolong perbaiki bagian ini biar lebih rapi",
            workspace = null,
            githubProject = null,
            hasVisualTarget = true,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in visualTargetRoute.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in visualTargetRoute.activeDomains)

        // 2. Follow-up prompt on workspace with existing designContract & apiContract preserves both domains
        val wsWithContracts = VirtualWorkspace(
            plan = EmergentPlan(
                title = "Portal Invoice",
                summary = "Fullstack",
                designContract = "Obsidian #0F172A, Electric Amber #F59E0B, Plus Jakarta Sans",
                apiContract = "POST /api/invoices, GET /api/invoices",
            ),
            files = mapOf("index.html" to WorkspaceFile("index.html", "<html></html>", "html")),
        )
        val followUpRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "lanjutkan step berikutnya",
            workspace = wsWithContracts,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in followUpRoute.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in followUpRoute.activeDomains)
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in followUpRoute.activeDomains)
    }

    @Test
    fun workspaceToolHelpers_detectsCommonJsRequireAndExpandedSecrets() {
        val files = linkedMapOf(
            "server/db.js" to WorkspaceFile("server/db.js", "module.exports = {};", "javascript"),
            "server/routes.js" to WorkspaceFile(
                "server/routes.js",
                "const db = require('./db');\nconst aws = \"AKIAIOSFODNN7EXAMPLE\";",
                "javascript",
            ),
            "server/billing.js" to WorkspaceFile(
                "server/billing.js",
                "const stripeKey = 'sk_live_51AbCdEfGhIjKlMnOpQrStUvWxYz';",
                "javascript",
            ),
            "server/github.js" to WorkspaceFile(
                "server/github.js",
                "const ghPat = \"github_pat_11ABCDEFG0123456789_abcdefg\";",
                "javascript",
            ),
        )
        val dependents = WorkspaceToolHelpers.findFileDependents(files, listOf("server/db.js"))
        assertEquals(listOf("server/routes.js"), dependents["server/db.js"])

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(files)
        assertFalse(ok)
        @Suppress("UNCHECKED_CAST")
        val issues = report["issues"] as List<String>
        assertTrue(issues.any { it.contains("server/routes.js") && it.contains("API key/token sensitif") })
        assertTrue(issues.any { it.contains("server/billing.js") && it.contains("API key/token sensitif") })
        assertTrue(issues.any { it.contains("server/github.js") && it.contains("API key/token sensitif") })
    }

    @Test
    fun verifyProjectTool_updatesLastBuildErrorAndSurfacesQualityWarnings() = runBlocking {
        val mockHttp = OkHttpClient()
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, { }, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
        )

        val brokenWs = VirtualWorkspace(
            files = mapOf(
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App() { // TODO fix }", "tsx"),
            ),
            plan = EmergentPlan(
                title = "Broken App",
                summary = "Test",
                tasks = listOf(EmergentPlanTask("t1", "Build", "in_progress")),
                status = "building",
            ),
        )
        var updatedWs: VirtualWorkspace? = null
        val failRes = engine.executeAgentTool(
            name = "workspace_verify_project",
            args = JSONObject(),
            workspace = brokenWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-mock"),
            latestUserPrompt = "verifikasi",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { updatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(failRes.ok)
        assertTrue(!updatedWs?.lastBuildError.isNullOrBlank())

        val warnWs = VirtualWorkspace(
            files = mapOf(
                "index.html" to WorkspaceFile("index.html", "<div id='root'></div>", "html"),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                    export default function App() {
                      return (
                        <div>
                          <button onClick={() => {}}>A</button>
                          <button onClick={() => {}}>B</button>
                        </div>
                      );
                    }
                    """.trimIndent(),
                    "tsx",
                ),
            ),
            lastBuildError = "previous build error",
            plan = EmergentPlan(
                title = "Warn App",
                summary = "Test",
                tasks = listOf(EmergentPlanTask("t1", "Build", "in_progress")),
                status = "building",
            ),
        )
        var clearedWs: VirtualWorkspace? = null
        val passRes = engine.executeAgentTool(
            name = "workspace_verify_project",
            args = JSONObject(),
            workspace = warnWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-mock"),
            latestUserPrompt = "verifikasi",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { clearedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(passRes.ok)
        assertNull(clearedWs?.lastBuildError)
        assertTrue(passRes.json.getString("summary").contains("catatan kualitas"))
    }

    @Test
    fun secondAuditFixes_verifyStateGitConcurrencyExtensionsSkillRoutingAndScreenshotScript() = runBlocking {
        // 1. updateVerifiedStateAfterTool must clear verification when test/lint check fails
        var verified = updateVerifiedStateAfterTool(false, "workspace_verify_project", JSONObject(), ok = true)
        assertTrue(verified)
        verified = updateVerifiedStateAfterTool(verified, "sandbox_check_project", JSONObject().put("checkType", "test"), ok = false)
        assertFalse(verified)
        // Passing lint alone when unverified must stay false, while passing build sets true
        assertFalse(updateVerifiedStateAfterTool(false, "sandbox_check_project", JSONObject().put("checkType", "lint"), ok = true))
        assertTrue(updateVerifiedStateAfterTool(false, "sandbox_check_project", JSONObject().put("checkType", "build"), ok = true))
        // Successful edit invalidates prior verification
        assertFalse(updateVerifiedStateAfterTool(true, "workspace_patch_file", JSONObject(), ok = true))

        // 2. .mjs/.cjs/.mts module verification checks imports, secrets, and braces
        val mjsFiles = linkedMapOf(
            "package.json" to WorkspaceFile("package.json", """{"name":"api","dependencies":{"fastify":"^5.0.0"}}""", "json"),
            "server.mjs" to WorkspaceFile("server.mjs", "import { ok } from './missing-mod.mjs';\nconst s = 'ghp_12345678901234567890123456';", "javascript"),
        )
        val (mjsOk, mjsRep) = WorkspaceToolHelpers.verifyWorkspaceProject(mjsFiles)
        assertFalse(mjsOk)
        @Suppress("UNCHECKED_CAST")
        val mjsIssues = mjsRep["issues"] as List<String>
        assertTrue(mjsIssues.any { it.contains("server.mjs") && it.contains("API key/token sensitif") })
        assertTrue(mjsIssues.any { it.contains("server.mjs") && it.contains("./missing-mod.mjs") })

        // 3. AgentSkillRouter detects fastify/prisma + image reference routing without falsely triggering UI on debug screenshots
        val fastifyRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Tambahkan endpoint health dan database schema",
            workspace = VirtualWorkspace(files = mjsFiles),
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in fastifyRoute.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in fastifyRoute.activeDomains)

        val imgUiRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "tirukan gaya ini",
            workspace = null,
            githubProject = null,
            hasImageReference = true,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in imgUiRoute.activeDomains)

        val imgDebugRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "kenapa error seperti di layar ini",
            workspace = null,
            githubProject = null,
            hasImageReference = true,
        )
        assertTrue(AgentSkillDomain.SURGICAL_DEBUG in imgDebugRoute.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in imgDebugRoute.activeDomains)

        // 4. Playwright screenshot script uses locator screenshot (no invalid fullPage + clip combo) & cssEscape
        val runnerJs = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """{"desktop":{"width":1440,"height":900}}""",
            captureScope = "element",
            selector = "#pricing",
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
        )
        assertTrue(runnerJs.contains("data-adam-qa-target"))
        assertTrue(runnerJs.contains(".locator('[data-adam-qa-target=\"1\"]').first().screenshot("))
        assertTrue(runnerJs.contains("function cssEscape"))
        assertFalse(runnerJs.contains("clip: { x: clipX, y: clipY"))

        // 5. Concurrent JGit snapshot commits on same conversationId serialize cleanly without index lock errors
        val tmpDir = Files.createTempDirectory("adam-git-conc-test").toFile()
        try {
            val convId = "conv_concurrent_test"
            val commitJobs = (1..5).map { idx ->
                async(Dispatchers.IO) {
                    WorkspaceGitEngine.commitWorkspaceSnapshot(
                        filesDir = tmpDir,
                        conversationId = convId,
                        files = mapOf(
                            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App() { return <div>v$idx</div>; }", "tsx"),
                        ),
                        commitMessage = "snap-$idx",
                    )
                }
            }
            val results = commitJobs.awaitAll()
            assertTrue(results.all { it.isSuccess })
            val history = WorkspaceGitEngine.getCommitHistory(tmpDir, convId, limit = 10)
            assertEquals(5, history.size)
            val oldest = history.last()
            val restored = WorkspaceGitEngine.loadFilesAtCommit(tmpDir, convId, oldest.commitId).getOrThrow()
            assertTrue(restored.containsKey("src/App.tsx"))
            val diffs = WorkspaceGitEngine.getCommitUnifiedDiffs(tmpDir, convId, history.first().commitId)
            assertTrue(diffs.any { it.path == "src/App.tsx" })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun visualQaStudioOrganizer_consolidatesRoundsViewportsPairsAndPreservesLegacyJson() {
        val sampleB64 = "aGVsbG8="
        val qaCaptures = buildList {
            // 3 consecutive check rounds x 3 viewports = 9 captures (simulating video clutter)
            for (chk in 1..3) {
                add(
                    Attachment(
                        id = "chk_${chk}_d",
                        kind = "image",
                        name = "vs_desktop_check_${chk}_1440x900.webp",
                        mimeType = "image/webp",
                        size = 66_000L,
                        data = sampleB64,
                        badgeLabel = "Preview",
                        viewport = "Desktop 1440x900",
                        comparisonGroup = "qa-app-run1-chk$chk:desktop",
                        qaRoute = "/dashboard",
                        qaTarget = "section#stats (\"Statistik Kehadiran\")",
                    ),
                )
                add(
                    Attachment(
                        id = "chk_${chk}_t",
                        kind = "image",
                        name = "vs_tablet_check_${chk}_768x1024.webp",
                        mimeType = "image/webp",
                        size = 54_000L,
                        data = sampleB64,
                        badgeLabel = "Preview",
                        viewport = "Tablet 768x1024",
                        comparisonGroup = "qa-app-run1-chk$chk:tablet",
                        qaRoute = "/dashboard",
                        qaTarget = "section#stats (\"Statistik Kehadiran\")",
                    ),
                )
                add(
                    Attachment(
                        id = "chk_${chk}_m",
                        kind = "image",
                        name = "vs_mobile_check_${chk}_390x844.webp",
                        mimeType = "image/webp",
                        size = 46_000L,
                        data = sampleB64,
                        badgeLabel = "Preview",
                        viewport = "Mobile 390x844",
                        comparisonGroup = "qa-app-run1-chk$chk:mobile",
                        qaRoute = "/dashboard",
                        qaTarget = "section#stats (\"Statistik Kehadiran\")",
                    ),
                )
            }
            // 1 Before-After paired round across Desktop, Tablet, Mobile = 6 more captures (15 total)
            listOf(
                Triple("desktop", "Desktop 1440x900", "Before"),
                Triple("tablet", "Tablet 768x1024", "Before"),
                Triple("mobile", "Mobile 390x844", "Before"),
                Triple("desktop", "Desktop 1440x900", "After"),
                Triple("tablet", "Tablet 768x1024", "After"),
                Triple("mobile", "Mobile 390x844", "After"),
            ).forEachIndexed { idx, (vpKey, vpLabel, phase) ->
                add(
                    Attachment(
                        id = "pair_$idx",
                        kind = "image",
                        name = "vm_${vpKey}_${phase.lowercase()}_shot.webp",
                        mimeType = "image/webp",
                        size = 52_000L,
                        data = sampleB64,
                        badgeLabel = phase,
                        viewport = vpLabel,
                        comparisonGroup = "qa-app-run1-r1:$vpKey",
                        qaRoute = "/analytics",
                        qaTarget = "#chart-panel",
                    ),
                )
            }
        }

        val regularAsset = Attachment(
            id = "gen_1",
            kind = "image",
            name = "gemini_asset_hero_banner.png",
            mimeType = "image/png",
            size = 128_000L,
            data = sampleB64,
        )

        assertTrue(qaCaptures.all { VisualQaOrganizer.isVisualQaScreenshot(it) })
        assertFalse(VisualQaOrganizer.isVisualQaScreenshot(regularAsset))

        val organized = VisualQaOrganizer.organize(qaCaptures)
        assertEquals(4, organized.rounds.size)
        assertEquals(15, organized.totalCaptures)
        assertEquals(listOf("desktop", "tablet", "mobile"), organized.availableViewports)
        assertTrue(organized.allWebp)

        val pairedRound = organized.rounds.last()
        assertTrue(pairedRound.hasAnyPair)
        assertEquals(listOf("desktop", "tablet", "mobile"), pairedRound.viewportOrder)
        assertTrue(pairedRound.slotsByViewport.getValue("desktop").hasPair)
        assertTrue(pairedRound.slotsByViewport.getValue("mobile").hasPair)
        assertFalse(pairedRound.title.contains("vm_"))
        assertFalse(pairedRound.title.contains("vs_"))
        assertTrue(pairedRound.title.contains("Before–After"))

        val gallery = VisualQaOrganizer.toGalleryItems(organized.orderedGallery, includeSaveAttachment = true)
        assertEquals(15, gallery.size)
        assertFalse(gallery.first().title.contains("vs_desktop_check"))
        assertTrue(gallery.first().title.contains("Desktop (1440×900)"))

        // Legacy Attachment JSON without qaRoute/qaTarget/qaRoundLabel deserializes safely
        val legacyJson = """{"id":"old_1","kind":"image","name":"vm_desktop_before.webp","mimeType":"image/webp","size":1234,"badgeLabel":"Before","viewport":"Desktop 1440x900","comparisonGroup":"qa-1:desktop"}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(Attachment.serializer(), legacyJson)
        assertEquals("old_1", decoded.id)
        assertNull(decoded.qaRoute)
        assertNull(decoded.qaTarget)
        assertNull(decoded.qaRoundLabel)
    }
}
