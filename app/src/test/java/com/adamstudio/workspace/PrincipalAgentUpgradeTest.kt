package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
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
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.mergePlanPreservingProgress
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
        assertTrue(uiRoute.systemSection.contains("Anti-AI-Slop"))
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

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(leakyFiles, daytonaActive = true)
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
        val wsDecls = buildWorkspaceDeclarations().first { it.getString("name") == "emergent_set_plan" }
        val planProps = wsDecls.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(planProps.has("designContract"))
        assertTrue(planProps.has("apiContract"))

        val checkDecl = buildDaytonaDeclarations().first { it.getString("name") == "sandbox_check_project" }
        val checkEnums = checkDecl.getJSONObject("parameters").getJSONObject("properties")
            .getJSONObject("checkType").getJSONArray("enum").toString()
        assertTrue(checkEnums.contains("lint"))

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
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", demoMode = false, autoFallbackOnOverload = false),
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
}
