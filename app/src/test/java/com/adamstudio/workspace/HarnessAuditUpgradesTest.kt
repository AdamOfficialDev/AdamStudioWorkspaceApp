package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiContextCompactor
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.runSandboxCheckProject
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class HarnessAuditUpgradesTest {

    private fun testKeyPool(): KeyPoolCooldownManager =
        KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {})

    private fun testSettings(apiKey: String = "test-key-1", daytonaKey: String = "daytona-key"): AppSettings =
        AppSettings(
            apiKey = apiKey,
            daytonaApiKey = daytonaKey,
            daytonaApiUrl = "https://daytona.mock",
            geminiBaseUrl = "https://gemini.mock",
            demoMode = false,
        )

    private fun sseResponse(req: okhttp3.Request, bodyText: String): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(bodyText.toResponseBody("text/event-stream".toMediaType()))
        .build()

    @Test
    fun systemPrompts_trimsUiEssaysForStreamlinedBackendMode_whilePreservingUiDesignMode() {
        val fullUiPrompt = GeminiSystemPrompts.buildEmergentAgentSkill(includeUiDesignWorkflow = true)
        val streamlinedBackendPrompt = GeminiSystemPrompts.buildEmergentAgentSkill(includeUiDesignWorkflow = false)

        assertTrue(fullUiPrompt.contains("THE SMARTEST WEB BUILDER (ADAPTIVE FREE WILL)"))
        assertTrue(fullUiPrompt.contains("ROLEPLAY & MENTAL MODEL"))
        assertTrue(fullUiPrompt.contains("Principal Product Architect & Perfectionist Creative Technologist"))
        assertTrue(fullUiPrompt.contains("EVALUASI 2 LAPIS SAAT MELIHAT SCREENSHOT"))
        assertFalse(streamlinedBackendPrompt.contains("EVALUASI 2 LAPIS SAAT MELIHAT SCREENSHOT"))
        assertFalse(streamlinedBackendPrompt.contains("designContract"))
        assertTrue(streamlinedBackendPrompt.contains("STREAMLINED BACKEND/LOGIC MODE"))
        assertTrue(streamlinedBackendPrompt.contains("ROLEPLAY & MENTAL MODEL"))
        assertTrue(streamlinedBackendPrompt.contains("Principal Staff Backend & Systems Engineer"))
        assertTrue(streamlinedBackendPrompt.contains("WAJIB LEWATI `sandbox_capture_screenshot`"))
        assertTrue(
            "Streamlined prompt (${streamlinedBackendPrompt.length}) must be significantly shorter than full UI prompt (${fullUiPrompt.length})",
            streamlinedBackendPrompt.length < fullUiPrompt.length / 2,
        )

        val fullUniversal = GeminiSystemPrompts.buildUniversalMasterSkill(includeUiCraft = true)
        val coreUniversal = GeminiSystemPrompts.buildUniversalMasterSkill(includeUiCraft = false)
        assertTrue(fullUniversal.contains("Adaptive Free Will UI/UX"))
        assertFalse(coreUniversal.contains("Adaptive Free Will UI/UX"))
        assertTrue(coreUniversal.contains("Zero-Placeholder Rule"))
    }

    @Test
    fun preTurnVmSetupFailureHint_isInjectedIntoSystemInstruction_whenDaytonaEnsureFails() = runBlocking {
        val failingDaytonaHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .body("""{"message":"Daytona control plane down"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val requestBodies = CopyOnWriteArrayList<JSONObject>()
        val streamHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            requestBodies.add(JSONObject(buf.readUtf8()))
            val chunk = JSONObject().put(
                "candidates",
                JSONArray().put(
                    JSONObject()
                        .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Daytona unavailable."))))
                        .put("finishReason", "STOP"),
                ),
            )
            sseResponse(req, "data: $chunk\n\n")
        }.build()

        val engine = GeminiEngine(
            keyPoolManager = testKeyPool(),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(httpClient = failingDaytonaHttp),
            streamClient = streamHttp,
        )
        val ws = WorkspaceEngine.createEmptyWorkspace().copy(projectId = "proj-vm-fail")
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "m1", role = "user", content = "buatin REST API Express")),
            settings = testSettings(),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = ws,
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
                override fun onRoundCommitted(roundIndex: Int, roundText: String, isIntermediate: Boolean, reason: String?) {}
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {
                    throw AssertionError("Unexpected error: $message")
                }
            },
        )

        assertTrue("Expected at least 1 Gemini request", requestBodies.isNotEmpty())
        val sysText = requestBodies.first()
            .getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(
            "Expected pre-turn Daytona failure warning in system prompt",
            sysText.contains("PERINGATAN DAYTONA VM PRA-PUTARAN"),
        )
    }

    @Test
    fun contextCompactor_countsToolsSchemaCharsInBudget_andEscalatesCompaction() {
        val contents = JSONArray()
            .put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Refactor workspace"))))

        val pairs = mutableListOf<Pair<Int, Int>>()
        val longContent = "line\n".repeat(400)
        repeat(3) { round ->
            val callIdx = contents.length()
            contents.put(
                JSONObject().put("role", "model").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "sandbox_run_command").put("args", JSONObject().put("command", "echo $round")),
                        ),
                    ),
                ),
            )
            val respIdx = contents.length()
            contents.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", "sandbox_run_command")
                                .put("response", JSONObject().put("result", JSONObject().put("ok", true).put("output", longContent))),
                        ),
                    ),
                ),
            )
            pairs.add(callIdx to respIdx)
        }

        val noToolsTokens = GeminiContextCompactor.estimateRequestTokens("sys", contents, toolsSchemaChars = 0)
        val withToolsTokens = GeminiContextCompactor.estimateRequestTokens("sys", contents, toolsSchemaChars = 14_000)
        assertTrue(
            "toolsSchemaChars must increase estimated token count ($noToolsTokens -> $withToolsTokens)",
            withToolsTokens >= noToolsTokens + 3_900,
        )

        val stats = GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = contents,
            toolTurnIndexPairs = pairs,
            systemInstruction = "sys",
            keepRecentToolRounds = 2,
            maxContextTokensBudget = 4_500,
            toolsSchemaChars = 14_000,
        )
        assertTrue("Expected compaction triggered by tool schema budget pressure", stats.compactedParts > 0)
        // Escalation should have trimmed round 1 as well because keepRecentToolRounds drops to 1
        val round1Output = contents.getJSONObject(pairs[1].second)
            .getJSONArray("parts")
            .getJSONObject(0)
            .getJSONObject("functionResponse")
            .getJSONObject("response")
            .getJSONObject("result")
            .getString("output")
        assertTrue("Expected escalated compaction on older kept round: len=${round1Output.length}", round1Output.length < 400)
    }

    @Test
    fun runSandboxCheckProject_returnsStructuredErrorInsteadOfThrowingWhenVmUnavailable() = runBlocking {
        val failingHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(502)
                .message("Bad Gateway")
                .body("""{"error":"sandbox create failed"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val engine = GeminiEngine(
            keyPoolManager = testKeyPool(),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(httpClient = failingHttp),
        )
        val result = engine.runSandboxCheckProject(
            args = JSONObject().put("checkType", "build"),
            ws = WorkspaceEngine.createEmptyWorkspace().copy(projectId = "p1"),
            settings = testSettings(),
            onWorkspaceUpdate = {},
            onStatus = {},
        )
        assertFalse(result.ok)
        assertFalse(result.json.optBoolean("ok", true))
        assertEquals("build", result.json.optString("checkType"))
        assertTrue(result.json.optString("error").isNotBlank())
        assertTrue(result.json.optString("summary").isNotBlank())
    }

    @Test
    fun tsConfigAliases_andBoundaryAwareRouteMatching_avoidFalsePositives() {
        val files = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"app","dependencies":{"react":"^18.0.0"}}""",
                "json",
            ),
            "tsconfig.json" to WorkspaceFile(
                "tsconfig.json",
                """
                {
                  // JSONC comment supported cleanly
                  "compilerOptions": {
                    "baseUrl": ".",
                    "paths": {
                      "@components/*": ["src/components/*"],
                      "~/*": ["src/*"],
                    },
                  }
                }
                """.trimIndent(),
                "json",
            ),
            "src/components/StatCard.tsx" to WorkspaceFile(
                "src/components/StatCard.tsx",
                "export function StatCard() { return <div>Stat</div>; }",
                "tsx",
            ),
            "src/utils/formatters.ts" to WorkspaceFile(
                "src/utils/formatters.ts",
                "export function formatIdr(v: number) { return String(v); }",
                "ts",
            ),
            "src/hooks/useMetrics.ts" to WorkspaceFile(
                "src/hooks/useMetrics.ts",
                "export function useMetrics() { return [1, 2, 3]; }",
                "ts",
            ),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                """
                import { StatCard } from '@components/StatCard';
                import { formatIdr } from '~/utils/formatters';
                import { useMetrics } from 'src/hooks/useMetrics';

                export default function App() {
                  const data = useMetrics();
                  return <main><StatCard />{formatIdr(data.length)}</main>;
                }
                """.trimIndent(),
                "tsx",
            ),
            "server.ts" to WorkspaceFile(
                "server.ts",
                """
                import express from 'express';
                const app = express();
                app.get('/api/users-guide', (_req, res) => res.json({ guide: true }));
                """.trimIndent(),
                "ts",
            ),
        )

        val aliases = WorkspaceToolHelpers.extractTsConfigPathAliases(files)
        assertNotNull(aliases.paths["@components/*"])
        assertEquals(
            "src/components/StatCard.tsx",
            WorkspaceToolHelpers.resolveWorkspaceImportPath("src/App.tsx", "@components/StatCard", files.keys, aliases),
        )
        assertEquals(
            "src/utils/formatters.ts",
            WorkspaceToolHelpers.resolveWorkspaceImportPath("src/App.tsx", "~/utils/formatters", files.keys, aliases),
        )
        assertEquals(
            "src/hooks/useMetrics.ts",
            WorkspaceToolHelpers.resolveWorkspaceImportPath("src/App.tsx", "src/hooks/useMetrics", files.keys, aliases),
        )

        // Broken custom alias must fail resolution & be reported cleanly without blaming npm package
        assertNull(
            WorkspaceToolHelpers.resolveWorkspaceImportPath("src/App.tsx", "@components/Ghost", files.keys, aliases),
        )

        val (staticOk, staticReport) = WorkspaceToolHelpers.verifyWorkspaceProject(files)
        assertTrue("Expected valid tsconfig alias workspace to pass static check: $staticReport", staticOk)
        @Suppress("UNCHECKED_CAST")
        val staticWarnings = staticReport["warnings"] as List<String>
        assertFalse(
            "Configured alias '@components' and '~' must not be reported as missing npm deps: $staticWarnings",
            staticWarnings.any { it.contains("@components") || it.contains("'~'") },
        )

        // Contract asks for GET /api/user while code only implements /api/users-guide -> boundary check must flag missing!
        val ws = VirtualWorkspace(
            projectId = "p-review",
            files = files + (
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"app","dependencies":{"react":"^18.0.0","express":"^4.19.0"}}""",
                    "json",
                )
                ),
            plan = EmergentPlan(
                title = "Route & Alias Check",
                summary = "Verify boundary route & tsconfig aliases",
                apiContract = "GET /api/user\nGET /api/users-guide",
            ),
        )
        val review = WorkspaceSelfReviewEngine.analyze(ws)
        assertFalse(review.ok)
        assertTrue("Alias-imported modules must NOT be flagged as orphan: ${review.unwiredModules}", review.unwiredModules.isEmpty())
        assertTrue("Configured aliases must NOT appear in missingPackageDeps: ${review.missingPackageDeps}", review.missingPackageDeps.isEmpty())
        assertTrue("Expected /api/user to be flagged missing despite /api/users-guide existing: ${review.missingApiRoutes}", "/api/user" in review.missingApiRoutes)
        assertFalse("Existing /api/users-guide must NOT be flagged missing", "/api/users-guide" in review.missingApiRoutes)
    }
}
