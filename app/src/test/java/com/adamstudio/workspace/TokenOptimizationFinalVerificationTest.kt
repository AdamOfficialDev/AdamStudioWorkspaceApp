package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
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
import com.adamstudio.workspace.harness.guards.GeminiContextCompactor
import com.adamstudio.workspace.harness.prompt.AgentSkillDomain
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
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

class TokenOptimizationFinalVerificationTest {

    private fun noopCallbacks() = object : GeminiStreamCallbacks {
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

    private fun buildMockEngine(
        firstRoundToolName: String,
        firstRoundToolArgsJson: String,
        capturedSystems: MutableList<String>,
        capturedThinkingLevels: MutableList<String>,
    ): GeminiEngine {
        var roundCounter = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val isGemini = req.url.host.contains("generativelanguage.googleapis.com") ||
                    req.url.encodedPath.contains("streamGenerateContent")
                if (!isGemini) {
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"id":"sb-mock","state":"started"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = JSONObject(buf.readUtf8())
                val sysText = reqJson.optJSONObject("systemInstruction")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                capturedSystems.add(sysText)
                val lvl = reqJson.optJSONObject("generationConfig")
                    ?.optJSONObject("thinkingConfig")
                    ?.optString("thinkingLevel")
                    .orEmpty()
                capturedThinkingLevels.add(lvl)

                val sseBody = if (roundCounter == 0) {
                    roundCounter += 1
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"$firstRoundToolName\",\"args\":$firstRoundToolArgsJson}}]},\"finishReason\":\"STOP\"}]}\n\n"
                } else {
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Siap.\"}]},\"finishReason\":\"STOP\"}]}\n\n"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        return GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, { }, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
        )
    }

    @Test
    fun reanimateWirePayload_sendsDeduplicatedPromptAndPreservesXHighThinkingAcrossRounds() = runBlocking {
        val capturedSystems = mutableListOf<String>()
        val capturedLevels = mutableListOf<String>()
        val engine = buildMockEngine(
            firstRoundToolName = "workspace_init_project",
            firstRoundToolArgsJson = """{"template":"remotion","projectTitle":"Podcast Test"}""",
            capturedSystems = capturedSystems,
            capturedThinkingLevels = capturedLevels,
        )

        engine.runChatStream(
            model = "gemini-helium",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Edit video podcast lucu ini untuk TikTok", createdAt = 1L)),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt_mock_test",
                demoMode = false,
                autoFallbackOnOverload = false,
                thinkingLevel = ThinkingLevel.XHIGH,
            ),
            builderMode = BuilderMode.REANIMATE,
            workspaceInitial = VirtualWorkspace(daytonaSandboxId = "sb-mock", vmBacked = true),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(),
        )

        assertTrue("Expected at least 2 Gemini rounds, got ${capturedSystems.size}", capturedSystems.size >= 2)
        capturedSystems.forEachIndexed { idx, sys ->
            assertTrue("Round $idx missing REMOTION LAYOUT HYGIENE delta", sys.contains("REMOTION LAYOUT HYGIENE (DELTA"))
            assertTrue("Round $idx missing REMOTION MODULARITY delta", sys.contains("REMOTION MODULARITY (DELTA"))
            assertFalse(
                "Round $idx must not duplicate full standalone Reanimate UI skill header",
                sys.contains("## SKILL: MOTION DESIGN CRAFTSMANSHIP & LOCKED REMOTION STUDIO SHELL"),
            )
            // Zero dropped rules on wire
            for (token in listOf(
                "TEMPLATE STUDIO PERMANEN TERKUNCI",
                "WARNA SOLID-FIRST",
                "backdropFilter",
                "kodak-2383",
                "rgb-split",
                "deep-voice",
                "whip-pan-left",
                "vhs-scanlines",
                "Rantai Fallback 3-Lapis",
                "Matriks Keputusan Editorial",
                "Video Hybrid / Campuran",
                "@adamofficialai",
                "censorProfanity=true",
            )) {
                assertTrue("Round $idx Reanimate wire prompt missing '$token'", sys.contains(token))
            }
        }
        capturedLevels.forEachIndexed { idx, lvl ->
            assertEquals("Round $idx must keep XHIGH thinking without downgrade", "xhigh", lvl.lowercase())
        }
    }

    @Test
    fun emergentWirePayload_sendsDeduplicatedPromptAndPreservesHighThinkingAcrossRounds() = runBlocking {
        val capturedSystems = mutableListOf<String>()
        val capturedLevels = mutableListOf<String>()
        val engine = buildMockEngine(
            firstRoundToolName = "workspace_snapshot",
            firstRoundToolArgsJson = """{"action":"checkpoint","label":"before_ui"}""",
            capturedSystems = capturedSystems,
            capturedThinkingLevels = capturedLevels,
        )

        engine.runChatStream(
            model = "gemini-helium",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buatkan landing page kopi modern dengan light/dark mode", createdAt = 1L)),
            settings = AppSettings(
                apiKey = "AIzaMockKey1234567890",
                daytonaApiKey = "dt_mock_test",
                demoMode = false,
                autoFallbackOnOverload = false,
                thinkingLevel = ThinkingLevel.HIGH,
            ),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(daytonaSandboxId = "sb-mock", vmBacked = true),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks(),
        )

        assertTrue("Expected at least 2 Gemini rounds, got ${capturedSystems.size}", capturedSystems.size >= 2)
        capturedSystems.forEachIndexed { idx, sys ->
            assertTrue("Round $idx missing EMERGENT delta header", sys.contains("(DELTA — ADAPTIVE FREE WILL OWNERSHIP & ADAPTIVE ECOSYSTEM ADOPTION)"))
            assertTrue("Round $idx missing ANTI-STAGNANT manifesto", sys.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))
            assertTrue("Round $idx missing portal popover hygiene", sys.contains("createPortal(..., document.body)"))
            assertTrue("Round $idx missing 4 UI states", sys.contains("Loading, Empty, Error, Success"))
        }
        capturedLevels.forEachIndexed { idx, lvl ->
            assertEquals("Round $idx must keep HIGH thinking without downgrade", "high", lvl.lowercase())
        }
    }

    @Test
    fun standaloneSubAgentsAndHarnessBuilder_areUnaffectedByPrimaryDeduplicationFlag() {
        val reanimateStandalone = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Edit video podcast lucu ini untuk TikTok",
            workspace = null,
            githubProject = null,
        )
        assertTrue(reanimateStandalone.systemSection.contains("## SKILL: MOTION DESIGN CRAFTSMANSHIP & LOCKED REMOTION STUDIO SHELL"))
        assertTrue(reanimateStandalone.systemSection.contains("FREE WILL HYBRID CONTRACT"))

        val emergentStandalone = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan dashboard SaaS modern",
            workspace = null,
            githubProject = null,
        )
        assertFalse(emergentStandalone.systemSection.contains("(DELTA —"))

        val subReanimate = AgentSkillRouter.buildSubAgentUiGuidance(BuilderMode.REANIMATE)
        assertTrue(subReanimate.contains("FREE WILL HYBRID CONTRACT"))
        val subEmergent = AgentSkillRouter.buildSubAgentUiGuidance(BuilderMode.EMERGENT)
        assertFalse(subEmergent.contains("(DELTA —"))

        val harnessWs = VirtualWorkspace(
            files = mapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <div/>}", "tsx")),
        )
        val harnessDedup = AgentSkillRouter.route(
            builderMode = BuilderMode.HARNESS_BUILDER,
            latestUserPrompt = "Bangun harness agent dengan dashboard web UI",
            workspace = harnessWs,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in harnessDedup.activeDomains)
        assertFalse(
            "HARNESS_BUILDER with Web UI does not have buildEmergentAgentSkill(UI) so must keep full UI skill",
            harnessDedup.systemSection.contains("(DELTA —"),
        )

        val chatUiFull = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "Buatkan UI dashboard modern dengan HTML CSS JS",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = false,
        )
        val chatUiWithFlag = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "Buatkan UI dashboard modern dengan HTML CSS JS",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertEquals("CHAT mode must remain untouched regardless of deduplicatePrimaryWorkflow", chatUiFull.systemSection, chatUiWithFlag.systemSection)
        assertTrue(chatUiWithFlag.systemSection.contains("MODE CHAT HTML ARTIFACT CANVAS"))

        val chatGeneralQna = AgentSkillRouter.route(
            builderMode = BuilderMode.CHAT,
            latestUserPrompt = "Apa itu clean architecture?",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertTrue("CHAT Q&A should stay empty/minimal", chatGeneralQna.activeDomains.isEmpty())

        val emergentBackend = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan REST API Express dengan endpoint auth JWT dan PostgreSQL",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertFalse("Pure backend EMERGENT task must not inject UI_DESIGN", AgentSkillDomain.UI_DESIGN in emergentBackend.activeDomains)
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in emergentBackend.activeDomains)
    }

    @Test
    fun restoredCompactorBudget_keepsSevenCodeReadRoundsIntactUnder240k() {
        val workingContents = JSONArray()
        val pairs = mutableListOf<Pair<Int, Int>>()
        val sampleCode = "export const line = 'x';\n".repeat(120) // ~3,000 chars each, total << 240k tokens

        for (i in 0 until 7) {
            val mIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "model")
                    .put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "functionCall",
                                JSONObject()
                                    .put("name", "workspace_read_files")
                                    .put("args", JSONObject().put("paths", JSONArray().put("src/module_$i.ts"))),
                            ),
                        ),
                    ),
            )
            val uIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", "workspace_read_files")
                                    .put(
                                        "response",
                                        JSONObject().put(
                                            "result",
                                            JSONObject()
                                                .put("ok", true)
                                                .put("content", sampleCode),
                                        ),
                                    ),
                            ),
                        ),
                    ),
            )
            pairs.add(mIdx to uIdx)
        }

        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = pairs,
            systemInstruction = GeminiSystemPrompts.buildReanimateSkill(),
            keepRecentToolRounds = 4,
            keepRecentInlineDataRounds = 3,
            keepRecentCodeReadRounds = 8,
            maxContextTokensBudget = 240_000,
        )

        val round0Content = workingContents
            .getJSONObject(pairs[0].second)
            .getJSONArray("parts")
            .getJSONObject(0)
            .getJSONObject("functionResponse")
            .getJSONObject("response")
            .getJSONObject("result")
            .getString("content")

        assertEquals(
            "Round 0 code read must stay completely uncompacted under restored 8-round / 240k budget",
            sampleCode,
            round0Content,
        )
    }
}
