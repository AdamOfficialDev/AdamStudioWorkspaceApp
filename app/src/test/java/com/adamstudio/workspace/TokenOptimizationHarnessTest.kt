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
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenOptimizationHarnessTest {

    @Test
    fun skillRouterDeduplication_slimsReanimateAndEmergentPromptsWithoutDroppingUniqueRules() {
        val reanimateFull = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Edit video podcast lucu ini jadi klip TikTok",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = false,
        )
        val reanimateDedup = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Edit video podcast lucu ini jadi klip TikTok",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertEquals(reanimateFull.activeDomains, reanimateDedup.activeDomains)
        assertTrue(
            "Reanimate dedup (${reanimateDedup.systemSection.length}) must cut >80% of duplicated routed section (${reanimateFull.systemSection.length})",
            reanimateDedup.systemSection.length * 5 < reanimateFull.systemSection.length,
        )
        assertTrue(reanimateDedup.systemSection.contains("paddingLeft === paddingRight"))
        assertTrue(reanimateDedup.systemSection.contains("Footer HUD tunggal"))
        assertTrue(reanimateDedup.systemSection.contains("CUSTOM_CUTAWAYS"))

        val reanimateEffective = listOf(
            GeminiSystemPrompts.buildReanimateSkill(),
            reanimateDedup.systemSection,
        ).joinToString("\n\n")
        for (token in listOf(
            "TEMPLATE STUDIO PERMANEN TERKUNCI",
            "src/remotion/types.ts",
            "WARNA SOLID-FIRST",
            "backdropFilter",
            "16 `STYLE_ARCHETYPES`",
            "58 ASET STEREO SIAP PAKAI",
            "kodak-2383",
            "rgb-split",
            "deep-voice",
            "whip-pan-left",
            "vhs-scanlines",
            "iris-circle",
            "rgb-glitch-flash",
            "Rantai Fallback 3-Lapis",
            "isolate_subject",
            "liquid-glass",
            "@adamofficialai",
            "censorProfanity=true",
            "1–2 huruf tengah dengan `*`",
        )) {
            assertTrue("Effective Turn-1 Reanimate prompt missing '$token'", reanimateEffective.contains(token))
        }

        val emergentFull = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan landing page kopi modern dengan light/dark mode",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = false,
        )
        val emergentDedup = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan landing page kopi modern dengan light/dark mode",
            workspace = null,
            githubProject = null,
            deduplicatePrimaryWorkflow = true,
        )
        assertEquals(emergentFull.activeDomains, emergentDedup.activeDomains)
        assertTrue(AgentSkillDomain.UI_DESIGN in emergentDedup.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in emergentDedup.activeDomains)
        assertTrue(
            "Emergent dedup (${emergentDedup.systemSection.length}) must cut >45% of duplicated routed section (${emergentFull.systemSection.length})",
            emergentDedup.systemSection.length * 100 < emergentFull.systemSection.length * 55,
        )
        for (token in listOf(
            "Editorial/Studio",
            "Precision SaaS/AI",
            "createPortal(..., document.body)",
            "startViewTransition",
            "overflow-x: clip",
            "prefers-reduced-motion: reduce",
            "Loading, Empty, Error, Success",
            "React.lazy",
        )) {
            assertTrue("Emergent dedup missing unique craft token '$token'", emergentDedup.systemSection.contains(token))
        }
    }

    @Test
    fun harnessOrchestrator_preservesUserHighThinkingLevelAcrossMechanicalRounds() = runBlocking {
        val capturedThinkingLevels = mutableListOf<String>()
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
                val lvl = reqJson.optJSONObject("generationConfig")
                    ?.optJSONObject("thinkingConfig")
                    ?.optString("thinkingLevel")
                    .orEmpty()
                capturedThinkingLevels.add(lvl)

                val sseBody = if (roundCounter == 0) {
                    roundCounter += 1
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"workspace_snapshot\",\"args\":{\"action\":\"checkpoint\",\"label\":\"base\"}}}]},\"finishReason\":\"STOP\"}]}\n\n"
                } else {
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Selesai.\"}]},\"finishReason\":\"STOP\"}]}\n\n"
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
            model = "gemini-helium",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Cek snapshot lalu rangkum", createdAt = 1L)),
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
            callbacks = noop,
        )

        assertTrue("Expected at least 2 rounds captured, got: $capturedThinkingLevels", capturedThinkingLevels.size >= 2)
        capturedThinkingLevels.forEachIndexed { idx, lvl ->
            assertEquals("Round $idx must preserve HIGH thinking without auto-downgrade", "high", lvl.lowercase())
        }
    }

    @Test
    fun printMeasuredPromptSavingsSnapshot() {
        val reanimatePrimary = GeminiSystemPrompts.buildReanimateSkill()
        val reanimateRoutedOld = AgentSkillRouter.route(BuilderMode.REANIMATE, "Edit video podcast lucu ini untuk TikTok", null, null, deduplicatePrimaryWorkflow = false).systemSection
        val reanimateRoutedNew = AgentSkillRouter.route(BuilderMode.REANIMATE, "Edit video podcast lucu ini untuk TikTok", null, null, deduplicatePrimaryWorkflow = true).systemSection
        val emergentPrimary = GeminiSystemPrompts.buildUniversalMasterSkill(true) + "\n\n" + GeminiSystemPrompts.buildEmergentAgentSkill(true)
        val emergentRoutedOld = AgentSkillRouter.route(BuilderMode.EMERGENT, "Buatkan landing page kopi modern", null, null, deduplicatePrimaryWorkflow = false).systemSection
        val emergentRoutedNew = AgentSkillRouter.route(BuilderMode.EMERGENT, "Buatkan landing page kopi modern", null, null, deduplicatePrimaryWorkflow = true).systemSection
        println(
            "PROMPT_BYTES_REPORT: " +
                "reanimate_primary=${reanimatePrimary.toByteArray().size} " +
                "reanimate_routed_old=${reanimateRoutedOld.toByteArray().size} " +
                "reanimate_routed_new=${reanimateRoutedNew.toByteArray().size} " +
                "emergent_primary=${emergentPrimary.toByteArray().size} " +
                "emergent_routed_old=${emergentRoutedOld.toByteArray().size} " +
                "emergent_routed_new=${emergentRoutedNew.toByteArray().size}"
        )
        assertTrue(reanimatePrimary.toByteArray().size < 26_000)
    }
}
