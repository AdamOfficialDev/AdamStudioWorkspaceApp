package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.JS_DOM_CONTRAST_AND_PLACEHOLDER
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
import com.adamstudio.workspace.data.remote.executeWave2HarnessTool
import com.adamstudio.workspace.data.remote.runIsolatedSubAgent
import com.adamstudio.workspace.domain.WebAssetGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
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
import org.junit.Test

class UiCraftsmanshipHarnessTest {

    @Test
    fun skillRouterAndPersonas_enforceModernCustomControlsScrollbarAndGpuPerf() {
        val routeUmkm = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan website UMKM kopi lengkap dengan katalog, filter dropdown, dan checkout",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in routeUmkm.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in routeUmkm.activeDomains)
        assertTrue(routeUmkm.systemSection.contains("ZERO RAW HTML CONTROLS"))
        assertTrue(routeUmkm.systemSection.contains("""role="listbox""""))
        assertTrue(routeUmkm.systemSection.contains("scrollbar-width: thin"))
        assertTrue(routeUmkm.systemSection.contains("content-visibility: auto"))
        assertTrue(routeUmkm.systemSection.contains("prefers-reduced-motion"))

        // Backend CLI prompt must still skip UI_DESIGN
        val cliRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan aplikasi CLI queue worker dengan Redis untuk memproses webhook JSON",
            workspace = null,
            githubProject = null,
        )
        assertFalse(AgentSkillDomain.UI_DESIGN in cliRoute.activeDomains)

        // Check emergent persona includes The Smartest Web Builder UI & performance baseline
        val emergentPreset = PersonaCatalog.PRESETS.first { it.id == "emergent" }
        assertTrue(emergentPreset.systemInstruction.contains("The Smartest Web Builder"))
        assertTrue(emergentPreset.systemInstruction.contains("bespoke custom components"))
        assertTrue(emergentPreset.systemInstruction.contains("custom thin scrollbar"))
    }

    @Test
    fun templatesAndScaffolder_emitLayeredCssWithCustomScrollbarAndGpuKeyframes() {
        val (reactWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "vite-react-ts",
            "Kopi Nusantara",
        )
        val indexCss = reactWs.files["src/index.css"]?.content.orEmpty()
        val viteCfg = reactWs.files["vite.config.ts"]?.content.orEmpty()
        val pkgJson = reactWs.files["package.json"]?.content.orEmpty()
        val tsconfig = reactWs.files["tsconfig.json"]?.content.orEmpty()

        assertTrue(indexCss.contains("@import \"tailwindcss\";"))
        assertTrue(indexCss.contains("@custom-variant dark"))
        assertTrue(indexCss.contains("@theme"))
        assertTrue(indexCss.contains("@layer base"))
        assertTrue(indexCss.contains("scrollbar-width: thin"))
        assertTrue(indexCss.contains("::-webkit-scrollbar"))
        assertTrue(indexCss.contains("--scrollbar-thumb"))
        assertTrue(indexCss.contains("--surface-subtle"))
        assertTrue(indexCss.contains("--accent: #18181b"))
        assertTrue(indexCss.contains("--accent-foreground"))
        assertTrue(indexCss.contains(":root.dark"))
        assertTrue(indexCss.contains("Plus Jakarta Sans"))
        assertTrue(indexCss.contains("JetBrains Mono"))
        assertTrue(indexCss.contains("prefers-reduced-motion: reduce"))
        assertTrue(indexCss.contains("@keyframes adamEnter"))
        assertTrue(viteCfg.contains("@tailwindcss/vite"))
        assertTrue(pkgJson.contains("\"react\": \"^19.0.0\""))
        assertTrue(pkgJson.contains("\"vite\": \"^6.2.0\""))
        assertTrue(pkgJson.contains("\"tailwindcss\": \"^4.1.0\""))
        assertTrue(tsconfig.contains("\"strict\": true"))
        org.junit.Assert.assertEquals(65536, AppSettings().maxOutputTokens)
        assertFalse(AppSettings().autoFallbackOnOverload)
        assertFalse(AppSettings().enableTieredModelRouting)
        assertTrue(reactWs.files.containsKey("src/components/ui/Button.tsx"))
        assertTrue(reactWs.files.containsKey("src/components/ui/Card.tsx"))
        assertTrue(reactWs.files.containsKey("src/components/ui/Badge.tsx"))
        assertTrue(reactWs.files.containsKey("src/components/ui/Input.tsx"))
        assertTrue(reactWs.files.containsKey("src/components/ui/Select.tsx"))
        assertTrue(reactWs.files.containsKey("src/components/ui/Tabs.tsx"))
        val selectCode = reactWs.files["src/components/ui/Select.tsx"]!!.content
        assertTrue(selectCode.contains("role=\"listbox\""))
        assertTrue(selectCode.contains("createPortal"))
        val reactReview = com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine.analyze(reactWs)
        assertTrue("Pre-wired UI kit files must not trigger unwiredModules warnings: ${reactReview.unwiredModules}", reactReview.unwiredModules.isEmpty())

        val (vanillaWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "vite-vanilla-ts",
            "Portofolio Studio",
        )
        val vanillaCss = vanillaWs.files["src/style.css"]?.content.orEmpty()
        assertTrue(vanillaCss.contains("scrollbar-width: thin"))
        assertTrue(vanillaCss.contains("::-webkit-scrollbar"))
        assertFalse(vanillaCss.contains("@import \"tailwindcss\";"))

        val (staticWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "static-html",
            "Landing UMKM",
        )
        val staticCss = staticWs.files["styles.css"]?.content.orEmpty()
        assertTrue(staticCss.contains("scrollbar-width: thin"))
        assertTrue(staticCss.contains("prefers-reduced-motion: reduce"))

        // Runnable fallback scaffolding must inject Tailwind v4 + React 19 + Vite 6 for greenfield apps
        val runnable = WorkspaceEngine.scaffoldRunnableProjectFiles(
            rawFiles = mapOf(
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <main>Hi</main>}", "tsx"),
            ),
            projectTitle = "Demo",
        ).toMap()
        assertTrue(runnable["src/index.css"].orEmpty().contains("scrollbar-width: thin"))
        assertTrue(runnable["src/index.css"].orEmpty().contains("@import \"tailwindcss\";"))
        assertTrue(runnable["vite.config.ts"].orEmpty().contains("@tailwindcss/vite"))
        assertFalse(runnable.containsKey("tailwind.config.js"))
    }

    @Test
    fun subAgentRunner_injectsDesignContractAndUiCraftsmanshipForFrontendWorkers() = runBlocking {
        var capturedSystemText = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val body = JSONObject(buf.readUtf8())
                capturedSystemText = body.optJSONObject("systemInstruction")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                val sse = "data: " + JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", "Selesai mengaudit FilterDropdown.tsx")),
                            ),
                        ).put("finishReason", "STOP"),
                    ),
                ).toString() + "\n\n"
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
        val ws = VirtualWorkspace(
            files = mapOf(
                "src/components/FilterDropdown.tsx" to WorkspaceFile(
                    "src/components/FilterDropdown.tsx",
                    "export function FilterDropdown() { return <div />; }",
                    "tsx",
                ),
            ),
            plan = EmergentPlan(
                title = "Toko Kopi Modern",
                summary = "E-commerce kopi spesialti dengan custom filter & checkout",
                designContract = "Warm cream #FAF7F2, espresso accent #7C2D12, Fraunces + Plus Jakarta Sans, 12px radius, custom popover select & 6px scrollbar",
            ),
        )

        val rolePrompt = GeminiSubAgentRunner.buildRoleSystemPrompt("worker_implementer", listOf("src/components/FilterDropdown.tsx"))
        assertTrue(rolePrompt.contains("bespoke custom component"))
        assertTrue(rolePrompt.contains("Portal untuk dropdown"))
        assertTrue(rolePrompt.contains("custom thin scrollbar"))

        val res = engine.runIsolatedSubAgent(
            role = "worker_implementer",
            goal = "Bangun FilterDropdown aksesibel dengan custom popover listbox",
            scopePaths = listOf("src/components/FilterDropdown.tsx"),
            maxRounds = 2,
            preferredModel = "gemini-2.5-flash",
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaSyMockTestKeyForSubAgent12345"),
            latestUserPrompt = "Buatkan UI filter modern tanpa dropdown HTML mentah",
            onUsage = {},
            onStatus = {},
        )
        assertTrue(res.ok)
        assertTrue(capturedSystemText.contains("Design Contract: Warm cream #FAF7F2"))
        assertTrue(capturedSystemText.contains("ZERO RAW HTML CONTROLS"))
        assertTrue(capturedSystemText.contains("scrollbar-width: thin"))
    }

    @Test
    fun staticVerifierAndSelfReview_detectRawHtmlControlsMissingScrollbarCssAndPerfAntipatterns() {
        val rawHtmlWs = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"umkm-ui","dependencies":{"react":"^18.3.1"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile(
                    "index.html",
                    """<!doctype html><html lang="id"><head><meta name="description" content="Toko"><title>Toko Kopi</title></head><body><div id="root"></div></body></html>""",
                    "html",
                ),
                "src/index.css" to WorkspaceFile(
                    "src/index.css",
                    "body { margin: 0; font-family: sans-serif; }",
                    "css",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                        export default function App() {
                          const alertUser = () => window.alert("Halo");
                          return (
                            <main>
                              <label htmlFor="kat">Kategori</label>
                              <select id="kat" className="transition-all"><option>Kopi</option></select>
                              <button className="transition-all" onClick={alertUser}>A</button>
                              <button className="transition-all" onClick={alertUser}>B</button>
                            </main>
                          );
                        }
                    """.trimIndent(),
                    "tsx",
                ),
            ),
        )

        val (staticOk, staticMap) = WorkspaceToolHelpers.verifyWorkspaceProject(rawHtmlWs.files)
        assertTrue(staticOk)
        @Suppress("UNCHECKED_CAST")
        val staticWarnings = staticMap["warnings"] as List<String>
        assertTrue(staticWarnings.any { it.contains("<select>") })
        assertTrue(staticWarnings.any { it.contains("custom thin scrollbar") })

        val review = WorkspaceSelfReviewEngine.analyze(rawHtmlWs)
        assertTrue(review.suggestions.any { it.contains("<select>") })
        assertTrue(review.suggestions.any { it.contains("window.alert") })
        assertTrue(review.suggestions.any { it.contains("transition-all") })
        assertTrue(review.suggestions.any { it.contains("custom thin scrollbar") })
        assertTrue(review.readinessScore < 100)
    }

    @Test
    fun browserDomAuditAndVisualTracker_flagRawSelectAndDefaultScrollbarUntilFixed() {
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("rawSelectCount"))
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("hasCustomScrollbar"))
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("scrollbar-width"))

        val ssRunner = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
        )
        assertTrue(ssRunner.contains("rawHtmlControlCount"))
        assertTrue(ssRunner.contains("hasCustomScrollbar"))
        assertTrue(ssRunner.contains("domNodeCount > 2200"))

        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file", "workspace_patch_file")

        // Dirty capture with raw <select> + OS scrollbar triggers pending fix
        val dirtyPayload = JSONObject()
            .put("ok", true)
            .put("phase", "check")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 320)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.01)
                        .put("rawHtmlControlCount", 2)
                        .put("hasCustomScrollbar", false),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, dirtyPayload),
            mutating,
        )
        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)

        // Fixed capture passes visual QA cleanly
        val cleanPayload = JSONObject()
            .put("ok", true)
            .put("phase", "after")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 320)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.01)
                        .put("rawHtmlControlCount", 0)
                        .put("hasCustomScrollbar", true),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, cleanPayload),
            mutating,
        )
        assertFalse(tracker.visualIssuesPendingInRun)
        assertTrue(tracker.browserQaPassedInRun)
    }

    @Test
    fun coreEngineHarness_enforcesFreeWillPerfectionismAndLibraryAdoptionAcrossAllPersonas() = runBlocking {
        val capturedSystems = mutableListOf<String>()
        var lastErrorMsg = ""

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val rawBody = buf.readUtf8()
                if (rawBody.startsWith("{")) {
                    val body = JSONObject(rawBody)
                    val sysText = body.optJSONObject("systemInstruction")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        .orEmpty()
                    if (sysText.isNotBlank()) {
                        capturedSystems.add(sysText)
                    }
                }
                val sse = "data: " + JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", "OK")),
                            ),
                        ).put("finishReason", "STOP"),
                    ),
                ).toString() + "\n\n"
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

        val noopCallbacks = object : GeminiStreamCallbacks {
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
            override fun onError(message: String, retryable: Boolean) {
                lastErrorMsg = message
            }
        }

        // Even with non-designer "Executive Brief" persona, Emergent engine injects full Adaptive Free Will UI/UX & library ownership
        val concisePreset = PersonaCatalog.PRESETS.first { it.id == "concise" }
        val existingWs = VirtualWorkspace(
            daytonaSandboxId = "sb-mock-123",
            vmBacked = true,
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"web","dependencies":{"react":"^18.3.1"}}""", "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <div/>}", "tsx"),
            ),
        )
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(
                ChatMessage(
                    id = "m1",
                    role = "user",
                    content = "Audit dan upgrade tampilan UI/UX website ini biar lebih modern dan smooth",
                ),
            ),
            settings = AppSettings(
                apiKey = "AIzaSyMockTestKeyForCoreHarness1234",
                daytonaApiKey = "daytona-mock-key-1234",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = existingWs,
            githubProject = null,
            sessionSystemInstruction = concisePreset.systemInstruction,
            continueFrom = null,
            callbacks = noopCallbacks,
        )

        val capturedEmergentSystem = capturedSystems.lastOrNull().orEmpty()
        assertTrue("count=${capturedSystems.size}, err=$lastErrorMsg", capturedEmergentSystem.contains("AKTIF UNTUK SEMUA MODEL & SEMUA PERSONA"))
        assertTrue(capturedEmergentSystem.contains("Fit-for-Purpose Package & Native Web API Excellence"))
        assertTrue(capturedEmergentSystem.contains("ADAPTIVE FREE WILL OWNERSHIP"))
        assertTrue(capturedEmergentSystem.contains("ADAPTIVE ECOSYSTEM ADOPTION"))
        assertTrue(capturedEmergentSystem.contains("ADAPTIVE FREE WILL PACKAGE INSTALLATION"))
        assertTrue(capturedEmergentSystem.contains("EVALUASI 2 LAPIS SAAT MELIHAT SCREENSHOT"))
        assertTrue(capturedEmergentSystem.contains("ADAPTIVE FREE WILL"))
        assertTrue(capturedEmergentSystem.contains("ROLEPLAY & MENTAL MODEL"))
        assertTrue(capturedEmergentSystem.contains("Principal Product Architect & Perfectionist Creative Technologist"))
        assertTrue(capturedEmergentSystem.contains("Scope Bedah vs Upgrade Free Will"))

        // Even with "Principal Engineer" persona in CHAT mode, UI prompt activates engine-level UI craftsmanship & library awareness
        val engineerPreset = PersonaCatalog.PRESETS.first { it.id == "engineer" }
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(
                ChatMessage(
                    id = "m2",
                    role = "user",
                    content = "Buatkan UI dashboard analytics modern dengan grafik dan custom dropdown",
                ),
            ),
            settings = AppSettings(
                apiKey = "AIzaSyMockTestKeyForCoreHarness1234",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            builderMode = BuilderMode.CHAT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = engineerPreset.systemInstruction,
            continueFrom = null,
            callbacks = noopCallbacks,
        )

        val capturedChatSystem = capturedSystems.lastOrNull().orEmpty()
        assertTrue(capturedChatSystem.contains("AKTIF UNTUK SEMUA MODEL & SEMUA PERSONA"))
        assertTrue(capturedChatSystem.contains("Adaptive Free Will UI/UX & Modern Craftsmanship"))
        assertTrue(capturedChatSystem.contains("The Smartest Web Builder"))
        assertTrue(capturedChatSystem.contains("ZERO RAW HTML CONTROLS"))

        // Tool declarations & sub-agent prompts also empower Adaptive Free Will library installation
        val daytonaDecls = buildDaytonaDeclarations()
        val installPkgDecl = daytonaDecls.first { it.optString("name") == "sandbox_install_packages" }
        assertTrue(installPkgDecl.optString("description").contains("tanpa whitelist kaku"))
        assertTrue(installPkgDecl.optString("description").contains("jangan memaksakan paket yang tidak perlu"))
        assertTrue(capturedEmergentSystem.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))
        assertTrue(capturedEmergentSystem.contains("ZERO WHITELIST & ZERO BLACKLIST"))
        val ssDecl = daytonaDecls.first { it.optString("name") == "sandbox_capture_screenshot" }
        assertTrue(ssDecl.optString("description").contains("kritik estetika & UX perfeksionis"))

        val workerPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt("worker_implementer", listOf("src/components/ChartPanel.tsx"))
        assertTrue(workerPrompt.contains("sandbox_install_packages"))
        val qaPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt("qa_reviewer", emptyList())
        assertTrue(qaPrompt.contains("rekomendasikan library"))
    }

    @Test
    fun smartScreenshotRunner_includesLcpLongTaskDistortionTapTargetOverlapAndComboboxProbes() {
        val ssRunner = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
        )
        assertTrue(ssRunner.contains("largest-contentful-paint"))
        assertTrue(ssRunner.contains("__adamLcpMs"))
        assertTrue(ssRunner.contains("longtask"))
        assertTrue(ssRunner.contains("__adamMaxLongTaskMs"))
        assertTrue(ssRunner.contains("distortedImageCount"))
        assertTrue(ssRunner.contains("smallTapTargetCount"))
        assertTrue(ssRunner.contains("overlapIssueCount"))
        assertTrue(ssRunner.contains("data-adam-combo-probe"))

        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file", "workspace_patch_file")

        val jankAndOverlapPayload = JSONObject()
            .put("ok", true)
            .put("phase", "check")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "mobile")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 450)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.02)
                        .put("rawHtmlControlCount", 0)
                        .put("hasCustomScrollbar", true)
                        .put("distortedImageCount", 1)
                        .put("overlapIssueCount", 1)
                        .put("maxLongTaskMs", 280),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, jankAndOverlapPayload),
            mutating,
        )
        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)

        val fixedPayload = JSONObject()
            .put("ok", true)
            .put("phase", "after")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "mobile")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 450)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.01)
                        .put("rawHtmlControlCount", 0)
                        .put("hasCustomScrollbar", true)
                        .put("distortedImageCount", 0)
                        .put("overlapIssueCount", 0)
                        .put("smallTapTargetCount", 0)
                        .put("maxLongTaskMs", 40),
                ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, fixedPayload),
            mutating,
        )
        assertFalse(tracker.visualIssuesPendingInRun)
        assertTrue(tracker.browserQaPassedInRun)
    }

    @Test
    fun templatesAndRunnableScaffold_emitManualChunksCnHelperOverflowClipAndTouchHygiene() {
        val templatesToCheck = listOf("vite-react-ts", "fullstack-vite-express", "fullstack-vite-sqlite")
        for (tpl in templatesToCheck) {
            val (ws, _) = WorkspaceEngine.initProjectTemplate(
                WorkspaceEngine.createEmptyWorkspace(),
                tpl,
                "Studio Modern",
            )
            val viteCfg = ws.files["vite.config.ts"]?.content.orEmpty()
            val cnTs = ws.files["src/lib/cn.ts"]?.content.orEmpty()
            val css = ws.files["src/index.css"]?.content.orEmpty()

            assertTrue("manualChunks missing in $tpl", viteCfg.contains("manualChunks"))
            assertTrue("react-vendor missing in $tpl", viteCfg.contains("react-vendor"))
            assertTrue("motion-vendor missing in $tpl", viteCfg.contains("motion-vendor"))
            assertTrue("src/lib/cn.ts missing in $tpl", cnTs.contains("twMerge(clsx(inputs))"))
            assertTrue("overflow-x: clip missing in $tpl", css.contains("overflow-x: clip"))
            assertTrue("touch-action: manipulation missing in $tpl", css.contains("touch-action: manipulation"))
        }

        val runnable = WorkspaceEngine.scaffoldRunnableProjectFiles(
            rawFiles = mapOf(
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <main>OK</main>}", "tsx"),
            ),
            projectTitle = "Fallback Check",
        ).toMap()
        assertTrue(runnable["vite.config.ts"].orEmpty().contains("manualChunks"))
        assertTrue(runnable["src/lib/cn.ts"].orEmpty().contains("export function cn"))
    }

    @Test
    fun staticVerifierAndSelfReview_catchLayoutKeyframesStickyOverflowHiddenAndUncroppedImages() {
        val jankWs = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"jank-ui","dependencies":{"react":"^18.3.1"}}""", "json"),
                "index.html" to WorkspaceFile(
                    "index.html",
                    """<!doctype html><html lang="id"><head><meta name="description" content="Demo"><title>Demo UI</title></head><body><div id="root"></div></body></html>""",
                    "html",
                ),
                "src/index.css" to WorkspaceFile(
                    "src/index.css",
                    """
                        * { scrollbar-width: thin; }
                        @keyframes slidePanel {
                          from { width: 0px; left: -20px; }
                          to { width: 240px; left: 0px; }
                        }
                    """.trimIndent(),
                    "css",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                        export default function App() {
                          return (
                            <div className="overflow-x-hidden">
                              <header className="sticky top-0">Nav</header>
                              <img src="/hero.jpg" alt="Produk kopi spesialti" className="w-64 h-40" />
                            </div>
                          );
                        }
                    """.trimIndent(),
                    "tsx",
                ),
            ),
        )

        val (_, staticMap) = WorkspaceToolHelpers.verifyWorkspaceProject(jankWs.files)
        @Suppress("UNCHECKED_CAST")
        val staticWarnings = staticMap["warnings"] as List<String>
        assertTrue(staticWarnings.any { it.contains("overflow-x-clip") })
        assertTrue(staticWarnings.any { it.contains("object-cover") })
        assertTrue(staticWarnings.any { it.contains("@keyframes") })

        val review = WorkspaceSelfReviewEngine.analyze(jankWs)
        assertTrue(review.suggestions.any { it.contains("overflow-x-clip") })
        assertTrue(review.suggestions.any { it.contains("object-cover") })
        assertTrue(review.suggestions.any { it.contains("@keyframes") })
    }

    @Test
    fun skillRouter_injectsDomainArchetypesAndChatCanvasNativePolish() {
        val emergentRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Bangun SaaS Analytics Dashboard dengan sidebar sticky dan landing page",
            workspace = null,
            githubProject = null,
        )
        assertTrue(emergentRoute.systemSection.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))
        assertTrue(emergentRoute.systemSection.contains("Editorial / Magazine / Creative Studio"))
        assertTrue(emergentRoute.systemSection.contains("Precision SaaS / Developer / AI Product"))
        assertTrue(emergentRoute.systemSection.contains("Warm Organic / UMKM / Culinary / Lifestyle"))
        assertTrue(emergentRoute.systemSection.contains("overflow-x: clip"))
        assertTrue(emergentRoute.systemSection.contains("manualChunks"))
        assertTrue(emergentRoute.systemSection.contains("src/lib/cn.ts"))

        val chatRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "Buatkan UI landing page UMKM kopi modern",
            workspace = null,
            githubProject = null,
        )
        assertTrue(chatRoute.systemSection.contains("MODE CHAT HTML ARTIFACT CANVAS"))
        assertTrue(chatRoute.systemSection.contains("IntersectionObserver"))
        assertTrue(chatRoute.systemSection.contains("touch-action: manipulation"))
    }

    @Test
    fun e1HarnessAndVerifiers_enforceTastefulTwoColorGradientsAdaptiveMotionAndCustomUiControls() {
        val emergentRoute = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan website SaaS analytics modern",
            workspace = null,
            githubProject = null,
        )
        assertTrue(emergentRoute.systemSection.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))
        assertTrue(emergentRoute.systemSection.contains("REFINED 2-COLOR GRADIENT"))
        assertTrue(emergentRoute.systemSection.contains("VARIASI ANIMASI & TRANSISI LIGHT/DARK MODE"))
        assertTrue(emergentRoute.systemSection.contains("ZERO RAW HTML CONTROLS"))
        assertTrue(emergentRoute.systemSection.contains("createPortal"))

        val emergentPreset = PersonaCatalog.PRESETS.first { it.id == "emergent" }
        assertTrue(emergentPreset.systemInstruction.contains("2-warna"))
        assertTrue(
            emergentPreset.systemInstruction.contains("gradien ramai 3+ warna") &&
                emergentPreset.systemInstruction.contains("DILARANG"),
        )

        val rolePrompt = GeminiSubAgentRunner.buildRoleSystemPrompt("worker_implementer", listOf("src/App.tsx"))
        assertTrue(rolePrompt.contains("gradien 2-warna halus"))
        assertTrue(rolePrompt.contains("DILARANG gradien ramai 3+ warna"))
        assertTrue(rolePrompt.contains("DILARANG memakai HTML mentah browser"))

        // User gradient intent & negation detection
        assertFalse(WorkspaceToolHelpers.isGradientForbiddenByUser("Buatkan landing page modern"))
        assertTrue(WorkspaceToolHelpers.isGradientForbiddenByUser("Buatkan dashboard tanpa gradien dan jangan pakai gradasi"))
        assertFalse(WorkspaceToolHelpers.isGradientRequestedByUser("Buatkan dashboard tanpa gradien"))
        assertTrue(WorkspaceToolHelpers.isGradientRequestedByUser("Tolong pakai warna gradien di hero section"))
        assertTrue(WorkspaceToolHelpers.isGradientRequestedByUser("Add a subtle gradient banner"))

        // Generated SVG supports solid-only when disallowed and diverse multi-motif 2-color SVGs
        val solidSvg = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Modern fintech dashboard illustration",
            title = "Hero",
            allowGradients = false,
        )
        assertFalse(solidSvg.contains("linearGradient"))
        assertFalse(solidSvg.contains("radialGradient"))
        val gradientSvg = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Modern fintech dashboard telemetry analytics",
            title = "Hero",
            allowGradients = true,
        )
        assertTrue(gradientSvg.contains("linearGradient"))

        val editorialSvg = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Editorial creative studio architecture magazine",
            title = "Atelier",
            allowGradients = true,
        )
        val organicSvg = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Artisan botanical coffee craft wellness brand",
            title = "Kopi Bumi",
            allowGradients = true,
        )
        org.junit.Assert.assertNotEquals(editorialSvg, organicSvg)

        // Static verifier allows 2-color tasteful gradients by default, flags garish >=3 stop gradients, and blocks all when forbidGradients=true
        val subtleTwoColorWs = VirtualWorkspace(
            files = mapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"grad-app","dependencies":{"react":"^19.0.0"}}""", "json"),
                "index.html" to WorkspaceFile("index.html", """<!doctype html><html lang="id"><head><meta name="description" content="Demo"><title>Kopi Atelier</title></head><body><div id="root"></div></body></html>""", "html"),
                "src/index.css" to WorkspaceFile("src/index.css", "* { scrollbar-width: thin; }", "css"),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """export default function App(){ return <div className="bg-linear-to-r from-zinc-900 to-zinc-700">Hi</div>; }""",
                    "tsx",
                ),
            ),
        )
        val (_, subtleAllowedMap) = WorkspaceToolHelpers.verifyWorkspaceProject(subtleTwoColorWs.files, allowGradients = true, forbidGradients = false)
        @Suppress("UNCHECKED_CAST")
        val subtleWarnings = subtleAllowedMap["warnings"] as List<String>
        assertFalse("2-color gradient must be allowed by default: $subtleWarnings", subtleWarnings.any { it.contains("gradasi", ignoreCase = true) })

        val (_, explicitForbidMap) = WorkspaceToolHelpers.verifyWorkspaceProject(subtleTwoColorWs.files, allowGradients = true, forbidGradients = true)
        @Suppress("UNCHECKED_CAST")
        val explicitForbidWarnings = explicitForbidMap["warnings"] as List<String>
        assertTrue(explicitForbidWarnings.any { it.contains("gradasi", ignoreCase = true) })

        val garishRainbowWs = VirtualWorkspace(
            files = subtleTwoColorWs.files + (
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """export default function App(){ return <div className="bg-linear-to-r from-pink-500 via-purple-500 to-cyan-400">Loud</div>; }""",
                    "tsx",
                )
            ),
        )
        val (_, garishBlockedMap) = WorkspaceToolHelpers.verifyWorkspaceProject(garishRainbowWs.files, allowGradients = true, forbidGradients = false)
        @Suppress("UNCHECKED_CAST")
        val garishWarnings = garishBlockedMap["warnings"] as List<String>
        assertTrue("3+ stop rainbow gradient must be flagged: $garishWarnings", garishWarnings.any { it.contains("3 warna", ignoreCase = true) })

        // Browser DOM audit tracker allows 2-color tasteful gradientCount>0 when garishGradientCount==0, flags garish >=3 color or stuckHiddenCount, and blocks all when allowGradients=false
        val mutating = setOf("workspace_write_file")
        val subtleGradPayload = JSONObject()
            .put("ok", true)
            .put("phase", "check")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 240)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.0)
                        .put("rawHtmlControlCount", 0)
                        .put("gradientCount", 2)
                        .put("garishGradientCount", 0)
                        .put("stuckHiddenCount", 0)
                        .put("hasCustomScrollbar", true),
                ),
            )
        val trackerDefault = BehavioralVerificationTracker(allowGradients = true, allowMultiStopGradients = false)
        trackerDefault.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, subtleGradPayload),
            mutating,
        )
        assertFalse(trackerDefault.visualIssuesPendingInRun)
        assertTrue(trackerDefault.browserQaPassedInRun)

        val trackerGarish = BehavioralVerificationTracker(allowGradients = true, allowMultiStopGradients = false)
        val garishPayload = JSONObject(subtleGradPayload.toString()).apply {
            getJSONArray("captures").getJSONObject(0).put("garishGradientCount", 1)
        }
        trackerGarish.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, garishPayload),
            mutating,
        )
        assertTrue(trackerGarish.visualIssuesPendingInRun)
        assertFalse(trackerGarish.browserQaPassedInRun)

        val trackerStuckHidden = BehavioralVerificationTracker(allowGradients = true, allowMultiStopGradients = false)
        val stuckPayload = JSONObject(subtleGradPayload.toString()).apply {
            getJSONArray("captures").getJSONObject(0).put("stuckHiddenCount", 1)
        }
        trackerStuckHidden.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, stuckPayload),
            mutating,
        )
        assertTrue(trackerStuckHidden.visualIssuesPendingInRun)

        val trackerNoGrad = BehavioralVerificationTracker(allowGradients = false)
        trackerNoGrad.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, subtleGradPayload),
            mutating,
        )
        assertTrue(trackerNoGrad.visualIssuesPendingInRun)
        assertFalse(trackerNoGrad.browserQaPassedInRun)
    }

    @Test
    fun zeroFallbackAndFullCapacityUnlock_enforcedAcrossEngineSubAgentsAndDaytona() = runBlocking {
        // 1. Main stream never switches to fallbackModel even on HTTP 429 and even if autoFallbackOnOverload=true in stale JSON
        val mainModelsHit = mutableListOf<String>()
        val mainHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                mainModelsHit.add(req.url.encodedPath)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body("""{"error":{"message":"Quota exceeded for gemini-4-hydrogen"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val mainEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mainHttp),
            gitHubClient = GitHubClient(mainHttp),
            daytonaClient = DaytonaClient(mainHttp),
            streamClient = mainHttp,
            quickClient = mainHttp,
        )
        var mainError: String? = null
        mainEngine.runChatStream(
            model = "gemini-4-hydrogen",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Halo")),
            settings = AppSettings(
                apiKey = "AIzaMockKey1",
                demoMode = false,
                autoFallbackOnOverload = true,
                fallbackModel = "gemini-3.8-flash",
                thinkingLevel = com.adamstudio.workspace.data.model.ThinkingLevel.HIGH,
            ),
            builderMode = BuilderMode.CHAT,
            workspaceInitial = null,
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
                override fun onError(message: String, retryable: Boolean) { mainError = message }
            },
        )
        assertTrue(mainError?.isNotBlank() == true)
        assertTrue("Every main stream attempt must stay strictly on gemini-4-hydrogen", mainModelsHit.isNotEmpty() && mainModelsHit.all { it.contains("gemini-4-hydrogen") })
        assertFalse("Must never silently fall back to gemini-3.8-flash", mainModelsHit.any { it.contains("gemini-3.8-flash") })

        // 2. streamSingleRound must never strip thinkingConfig or downgrade thinkingLevel on HTTP 400
        val thinkingPayloads = mutableListOf<JSONObject>()
        val thinking400Http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                thinkingPayloads.add(JSONObject(buf.readUtf8()))
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"message":"Invalid thinking config for model"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val thinkingEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, thinking400Http),
            gitHubClient = GitHubClient(thinking400Http),
            daytonaClient = DaytonaClient(thinking400Http),
            streamClient = thinking400Http,
            quickClient = thinking400Http,
        )
        val noOpCb = object : GeminiStreamCallbacks {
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
        // Exercise via runChatStream so streamSingleRound 400 path runs end-to-end
        var err400: String? = null
        thinkingEngine.runChatStream(
            model = "gemini-4-hydrogen",
            messages = listOf(ChatMessage(id = "u2", role = "user", content = "Tes thinking")),
            settings = AppSettings(
                apiKey = "AIzaMockKey2",
                demoMode = false,
                thinkingLevel = com.adamstudio.workspace.data.model.ThinkingLevel.HIGH,
            ),
            builderMode = BuilderMode.CHAT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks by noOpCb {
                override fun onError(message: String, retryable: Boolean) { err400 = message }
            },
        )
        assertTrue(err400?.contains("thinking", ignoreCase = true) == true)
        assertEquals(1, thinkingPayloads.size)
        assertEquals(
            "HIGH",
            thinkingPayloads.first().getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"),
        )

        // 3. Sub-agents (including code_explorer) keep exact primary model, HIGH thinking level, and full 65536 maxOutputTokens
        var capturedSubPath = ""
        var capturedSubBody = JSONObject()
        val subHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedSubPath = req.url.encodedPath
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedSubBody = JSONObject(buf.readUtf8())
                val sse = "data: " + JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "OK"))),
                        ).put("finishReason", "STOP"),
                    ),
                ).toString() + "\n\n"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()
        val subEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, subHttp),
            gitHubClient = GitHubClient(subHttp),
            daytonaClient = DaytonaClient(subHttp),
            streamClient = subHttp,
            quickClient = subHttp,
        )
        val exploreRes = subEngine.runIsolatedSubAgent(
            role = "code_explorer",
            goal = "Inspect architecture",
            scopePaths = emptyList(),
            maxRounds = 2,
            preferredModel = "gemini-4-hydrogen",
            workspace = WorkspaceEngine.createEmptyWorkspace(),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockSub",
                thinkingLevel = com.adamstudio.workspace.data.model.ThinkingLevel.HIGH,
                maxOutputTokens = 65536,
            ),
            latestUserPrompt = "Inspect",
            onUsage = {},
            onStatus = {},
        )
        assertTrue(exploreRes.ok)
        assertTrue("code_explorer must stay on primary model gemini-4-hydrogen by default", capturedSubPath.contains("gemini-4-hydrogen"))
        val subGenCfg = capturedSubBody.getJSONObject("generationConfig")
        org.junit.Assert.assertEquals(65536, subGenCfg.getInt("maxOutputTokens"))
        org.junit.Assert.assertEquals("HIGH", subGenCfg.getJSONObject("thinkingConfig").getString("thinkingLevel"))

        // 4. Daytona scaffolder parity: Tailwind v4 + React 19 + Vite 6 + modern neutral fonts + manualChunks + portal Select kit
        val capturedScripts = mutableListOf<String>()
        val dtHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    req.method == "GET" && path == "/api/sandbox/sb-parity/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        capturedScripts.add(cmd)
                        JSONObject().put("exitCode", 0).put("result", "ok").toString()
                    }
                    else -> """{"id":"sb-parity","state":"started"}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val dtClient = DaytonaClient(dtHttp)
        val dtRes = dtClient.initTemplateInSandbox(
            sandboxId = "sb-parity",
            projectId = "proj-parity",
            template = "vite-react-ts",
            projectTitle = "Flagship Parity Test",
            port = 5173,
            installDeps = false,
            apiKey = "dt_mock_parity",
        )
        assertTrue(dtRes.ok)
        val initCmd = capturedScripts.firstOrNull { it.contains("create-vite@6") }.orEmpty()
        assertTrue(initCmd.contains("src/lib src/components/ui"))
        assertTrue(initCmd.contains("@tailwindcss/vite"))
        // Decode embedded base64 payloads inside the init command to verify fonts, manualChunks, and UI kit
        val b64Tokens = Regex("'([A-Za-z0-9+/=]{24,})'").findAll(initCmd).mapNotNull { m ->
            runCatching {
                String(java.util.Base64.getDecoder().decode(m.groupValues[1]), java.nio.charset.StandardCharsets.UTF_8)
            }.getOrNull()
        }.toList()
        assertTrue("Daytona index.html must load Inter + JetBrains Mono + Plus Jakarta Sans", b64Tokens.any {
            it.contains("Inter:") && it.contains("JetBrains+Mono") && it.contains("Plus+Jakarta+Sans")
        })
        assertTrue("Daytona vite.config.ts must include @tailwindcss/vite and manualChunks code-splitting", b64Tokens.any {
            it.contains("@tailwindcss/vite") && it.contains("manualChunks") && it.contains("chunkSizeWarningLimit")
        })
        assertTrue("Daytona template must materialize Portal-backed Select.tsx UI primitive", b64Tokens.any {
            it.contains("role=\"listbox\"") && it.contains("createPortal")
        })

        // 5. Raster image generation routes to image-capable Gemini model, never chat-only text models
        val imageEndpointHits = mutableListOf<String>()
        val imgHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                imageEndpointHits.add(req.url.encodedPath)
                val bodyJson = JSONObject().put(
                    "candidates",
                    JSONArray().put(
                        JSONObject().put(
                            "content",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", "image/png")
                                            .put("data", "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ).toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val imgEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, imgHttp),
            gitHubClient = GitHubClient(imgHttp),
            daytonaClient = DaytonaClient(imgHttp),
            streamClient = imgHttp,
            quickClient = imgHttp,
        )
        var imgWs = WorkspaceEngine.createEmptyWorkspace()
        val imgToolRes = imgEngine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("prompt", "Editorial architectural coffee studio"),
            ws = imgWs,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaMockImgKey", demoMode = false),
            latestUserPrompt = "Buatkan website kedai kopi",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { updated -> imgWs = updated },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(imgToolRes)
        assertTrue(imgToolRes!!.ok)
        assertEquals("gemini-3.1-flash-lite-image", ModelCatalog.DEFAULT_IMAGE_MODEL_ID)
        assertEquals(
            listOf("gemini-3.1-flash-lite-image"),
            ModelCatalog.IMAGE_CAPABLE_FALLBACK_MODELS,
        )
        assertTrue(
            "Raster image tool must route only to gemini-3.1-flash-lite-image (${imageEndpointHits.joinToString()})",
            imageEndpointHits.any { it.contains("gemini-3.1-flash-lite-image") } &&
                imageEndpointHits.none {
                    it.contains("gemini-2.5-flash-image") ||
                        it.contains("gemini-2.0-flash-exp-image-generation") ||
                        it.contains("gemini-helium") ||
                        it.contains("gemini-4-hydrogen") ||
                        it.contains("gemini-3.8-flash")
                },
        )
    }
}
