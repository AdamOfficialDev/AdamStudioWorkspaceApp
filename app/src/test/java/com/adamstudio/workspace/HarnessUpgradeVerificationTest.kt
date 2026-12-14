package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DoomLoopAction
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.isActionAwareMutatingToolCall
import com.adamstudio.workspace.data.remote.runIsolatedSubAgent
import com.adamstudio.workspace.data.remote.streamSingleRound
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
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

class HarnessUpgradeVerificationTest {

    private fun sseMultiToolTurn(calls: List<Pair<String, JSONObject>>): String {
        val parts = JSONArray()
        calls.forEach { (name, args) ->
            parts.put(
                JSONObject().put(
                    "functionCall",
                    JSONObject().put("name", name).put("args", args),
                ),
            )
        }
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", parts))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String): String {
        return "data: " + JSONObject()
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject()
                        .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))
                        .put("finishReason", "STOP"),
                ),
            ).toString() + "\n\n"
    }

    private fun gzipCompressToBase64(bytes: ByteArray): String {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(bytes) }
        return Base64.getEncoder().encodeToString(baos.toByteArray())
    }

    private fun decodeEmbeddedBase64(cmd: String): String =
        Regex("printf '%s' '([A-Za-z0-9+/=]+)'").findAll(cmd.replace("'\\''", "'"))
            .mapNotNull { m ->
                runCatching {
                    String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            .joinToString("\n")

    @Test
    fun mutatingClassification_tracksGenerateWebAsset_andIgnoresReadOnlySandboxCommands() {
        val tracker = BehavioralVerificationTracker()
        val doom = AgentDoomLoopTracker()
        val mutating = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
            "generate_web_asset",
            "sandbox_clone_github", "sandbox_install_packages",
        )

        assertTrue(isActionAwareMutatingToolCall("generate_web_asset", JSONObject().put("kind", "hero"), mutating))
        assertFalse(isActionAwareMutatingToolCall("sandbox_run_command", JSONObject().put("command", "ls -la"), mutating))
        assertTrue(isActionAwareMutatingToolCall("sandbox_run_command", JSONObject().put("command", "npm install zod"), mutating))

        // Verify failure recorded first
        val verifyArgs = JSONObject()
        doom.checkBeforeExecution("workspace_verify_project", verifyArgs)
        doom.recordAfterExecution("workspace_verify_project", verifyArgs, ok = false)

        // Read-only sandbox command must NOT reset failure counters or clear staticOrBuildVerified
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            verifyArgs,
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            mutating,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.vmBuildPassedInRun)

        doom.checkBeforeExecution("sandbox_run_command", JSONObject().put("command", "git status"))
        doom.recordAfterExecution("sandbox_run_command", JSONObject().put("command", "git status"), ok = true)
        tracker.recordToolOutcome(
            "sandbox_run_command",
            JSONObject().put("command", "git status"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        assertTrue(tracker.staticOrBuildVerified)
        assertTrue(tracker.vmBuildPassedInRun)

        // Failing verify right after read-only command must still trigger FORCE_PIVOT on 2nd consecutive failure
        doom.checkBeforeExecution("workspace_verify_project", verifyArgs)
        val secondVerifyFail = doom.recordAfterExecution("workspace_verify_project", verifyArgs, ok = false)
        assertEquals(DoomLoopAction.FORCE_PIVOT, secondVerifyFail.action)

        // Generating a web asset must invalidate prior verified state and flag UI files touched
        tracker.recordToolOutcome(
            "generate_web_asset",
            JSONObject().put("kind", "hero").put("targetPath", "public/hero.svg"),
            AgentToolResult(true, JSONObject().put("ok", true).put("path", "public/hero.svg")),
            mutating,
        )
        assertFalse(tracker.staticOrBuildVerified)
        assertFalse(tracker.vmBuildPassedInRun)
        assertTrue(tracker.wroteUiFilesInRun)
    }

    @Test
    fun standaloneSelfReview_receivesVmBuildPassedStateFromVerificationTracker() = runBlocking {
        val mockHttp = OkHttpClient.Builder().build()
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        // TS project importing "@/components/Hero" which lives on VM / outside local files snapshot
        val ws = VirtualWorkspace(
            projectId = "vm-build-sr",
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"18.3.1"}}""", "json"),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                    import Hero from '@/components/Hero';
                    export default function App() { return <Hero />; }
                    """.trimIndent(),
                    "tsx",
                ),
            ),
        )
        val settings = AppSettings(daytonaApiKey = "dt-active-key")

        val tracker = BehavioralVerificationTracker()
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            emptySet(),
        )
        assertTrue(tracker.vmBuildPassedInRun)

        // Without vmBuildPassed, standalone workspace_self_review fails with import blocker
        val unverifiedRes = engine.executeAgentTool(
            name = "workspace_self_review",
            args = JSONObject(),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "review",
            isResumeTurn = false,
            explicitResetRequested = false,
            vmBuildPassed = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(unverifiedRes.ok)
        assertTrue((unverifiedRes.json.optJSONArray("blockers")?.length() ?: 0) > 0)

        // With vmBuildPassed propagated from tracker, soft import miss is downgraded to warning
        val verifiedRes = engine.executeAgentTool(
            name = "workspace_self_review",
            args = JSONObject(),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "review",
            isResumeTurn = false,
            explicitResetRequested = false,
            vmBuildPassed = tracker.vmBuildPassedInRun,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(verifiedRes.ok)
        assertEquals(0, verifiedRes.json.optJSONArray("blockers")?.length() ?: 0)
        assertTrue((verifiedRes.json.optJSONArray("warnings")?.length() ?: 0) > 0)
    }

    @Test
    fun visualCaptureBaselineDelta_ignoresUnchangedPreExistingSoftIssues_andFlagsRegressions() {
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file")
        tracker.recordToolOutcome(
            "workspace_write_file",
            JSONObject().put("path", "src/App.tsx"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )

        fun capturePayload(
            phase: String,
            wcag: Int,
            clipped: Int,
            brokenImg: Int = 0,
            consoleErrs: List<String> = emptyList(),
        ): JSONObject {
            val cap = JSONObject()
                .put("wcagContrastIssueCount", wcag)
                .put("clippedElementCount", clipped)
                .put("placeholderTextCount", 0)
                .put("unloadedFontCount", 0)
                .put("deadControlCount", 0)
                .put("emptySvgCount", 0)
                .put("horizontalOverflowPx", 0)
                .put("rootTextLength", 120)
                .put("brokenImageCount", brokenImg)
                .put("clsScore", 0.01)
                .put("consoleErrors", JSONArray(consoleErrs))
                .put("pageErrors", JSONArray())
                .put("httpErrors", JSONArray())
                .put("actionErrors", JSONArray())
            return JSONObject()
                .put("ok", true)
                .put("phase", phase)
                .put("hasVisualOrRuntimeIssues", wcag > 0 || clipped > 0 || brokenImg > 0 || consoleErrs.isNotEmpty())
                .put("captures", JSONArray().put(cap))
        }

        // Before baseline records 4 pre-existing WCAG & 1 clipped issue without blocking
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "before"),
            AgentToolResult(true, capturePayload("before", wcag = 4, clipped = 1)),
            mutating,
        )
        assertFalse(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)

        // After edit: legacy soft issues stayed identical (4, 1) with zero severe issues -> gate passes
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, capturePayload("after", wcag = 4, clipped = 1)),
            mutating,
        )
        assertFalse(tracker.visualIssuesPendingInRun)
        assertTrue(tracker.browserQaPassedInRun)

        // Regression in WCAG count (4 -> 6) must trigger blocking visualIssuesPendingInRun
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, capturePayload("after", wcag = 6, clipped = 1)),
            mutating,
        )
        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)

        // Even if soft counts return to baseline, any severe console/broken image error still blocks
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "after"),
            AgentToolResult(true, capturePayload("after", wcag = 4, clipped = 1, brokenImg = 1)),
            mutating,
        )
        assertTrue(tracker.visualIssuesPendingInRun)
        assertFalse(tracker.browserQaPassedInRun)
    }

    @Test
    fun streamSingleRound_disablesToolStrippingOnHttp400_whenFlagIsFalse() = runBlocking {
        val capturedBodies = mutableListOf<JSONObject>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val payload = JSONObject(buf.readUtf8())
                capturedBodies.add(payload)
                if (payload.has("tools")) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body("""{"error":{"code":400,"message":"Invalid function declaration schema for tool"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sseTextTurn("Fallback without tools").toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val declarations = JSONArray().put(
            JSONObject()
                .put("name", "workspace_list_files")
                .put("description", "List workspace files")
                .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject())),
        )
        val contents = JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "halo"))),
        )
        val noOpCallbacks = object : GeminiStreamCallbacks {
            override fun onDelta(text: String) {}
            override fun onThought(text: String) {}
            override fun onStatus(message: String) {}
            override fun onToolEvent(event: com.adamstudio.workspace.data.model.ToolTraceItem) {}
            override fun onClarification(clarification: com.adamstudio.workspace.data.model.EmergentClarification) {}
            override fun onPlan(plan: com.adamstudio.workspace.data.model.EmergentPlan) {}
            override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
            override fun onGrounding(grounding: com.adamstudio.workspace.data.model.GroundingMetadataInfo) {}
            override fun onUsage(usage: com.adamstudio.workspace.data.model.TokenUsage) {}
            override fun onFinish(usedModel: String, finishReason: String?) {}
            override fun onError(message: String, retryable: Boolean) {}
        }

        // Emergent mode (allowToolStrippingOn400 = false): must NOT drop tools silently and return text-only 200
        val emergentRound = engine.streamSingleRound(
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("AIzaMockKey1"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 2048,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = declarations,
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = false,
            fallbackModel = "gemini-2.5-flash",
            allowToolStrippingOn400 = false,
            callbacks = noOpCallbacks,
        )
        assertFalse(emergentRound.ok)
        assertTrue("Emergent round must never silently strip tools on 400", capturedBodies.all { it.has("tools") })

        // Chat mode (allowToolStrippingOn400 = true): preserves graceful tool-strip fallback
        capturedBodies.clear()
        val chatRound = engine.streamSingleRound(
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("AIzaMockKey1"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 2048,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = declarations,
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = false,
            fallbackModel = "gemini-2.5-flash",
            allowToolStrippingOn400 = true,
            callbacks = noOpCallbacks,
        )
        assertTrue(chatRound.ok)
        assertTrue(capturedBodies.any { !it.has("tools") })
    }

    @Test
    fun subAgentRunner_excludesFailedReadsFromCitedFiles_andRevertsOutOfScopeVmCommandPulls() = runBlocking {
        assertFalse(
            "worker_implementer tool set should have unique names",
            GeminiSubAgentRunner.allowedToolsForRole("worker_implementer", daytonaActive = true).isEmpty(),
        )

        val inScopeContent = "export const Generated = () => 'ok';"
        val outOfScopeContent = "export const Hijacked = () => 'bad';"
        val gzPull = gzipCompressToBase64(
            JSONArray()
                .put(
                    JSONObject()
                        .put("p", "src/components/Generated.tsx")
                        .put("b", Base64.getEncoder().encodeToString(inScopeContent.toByteArray(StandardCharsets.UTF_8))),
                )
                .put(
                    JSONObject()
                        .put("p", "src/App.tsx")
                        .put("b", Base64.getEncoder().encodeToString(outOfScopeContent.toByteArray(StandardCharsets.UTF_8))),
                )
                .toString()
                .toByteArray(StandardCharsets.UTF_8),
        )

        val geminiCounter = AtomicInteger(0)
        val geminiResponses = listOf(
            // Round 0: worker calls non-existent file read (fails) + sandbox_run_command (mutates both in-scope & out-of-scope in VM)
            sseMultiToolTurn(
                listOf(
                    "code_read_lines" to JSONObject().put("path", "src/does_not_exist.ts"),
                    "sandbox_run_command" to JSONObject().put("command", "npm run codegen"),
                ),
            ),
            sseTextTurn("Codegen selesai dalam scope."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                if (path.contains(":streamGenerateContent")) {
                    val idx = geminiCounter.getAndIncrement()
                    val sse = geminiResponses.getOrElse(idx) { sseTextTurn("Done") }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                val jsonBody = when {
                    req.method == "GET" && path == "/api/sandbox/sb-sub" ->
                        """{"id":"sb-sub","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-sub/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val decodedScript = decodeEmbeddedBase64(cmd)
                        when {
                            cmd.contains("does_not_exist.ts") || decodedScript.contains("does_not_exist.ts") ->
                                JSONObject().put("exitCode", 1).put("result", "cat: src/does_not_exist.ts: No such file or directory").toString()
                            cmd.contains("__ADAM_VM_OK__") ->
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_VM_OK__").toString()
                            decodedScript.contains("__ADAM_HASHES_START__") ->
                                JSONObject().put("exitCode", 0).put(
                                    "result",
                                    "__ADAM_HASHES_START__\n${gzipCompressToBase64("{}".toByteArray())}\n__ADAM_HASHES_END__",
                                ).toString()
                            cmd.contains("find ") ->
                                JSONObject().put("exitCode", 0).put("result", "src/App.tsx\nsrc/components/Generated.tsx\n").toString()
                            decodedScript.contains("__ADAM_BATCH_GZ_START__") ->
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_BATCH_GZ_START__\n$gzPull\n__ADAM_BATCH_GZ_END__").toString()
                            else -> JSONObject().put("exitCode", 0).put("result", "codegen ok").toString()
                        }
                    }
                    else -> """{}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = DaytonaClient(mockHttp)
        val originalApp = "export const App = () => 'original';"
        client.markSyncedFiles("sb-sub", "sub-proj", listOf("src/App.tsx" to originalApp))

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = client,
            streamClient = mockHttp,
            quickClient = mockHttp,
        )

        var updatedWs = VirtualWorkspace(
            projectId = "sub-proj",
            daytonaSandboxId = "sb-sub",
            vmBacked = true,
            files = linkedMapOf(
                "src/App.tsx" to WorkspaceFile("src/App.tsx", originalApp, "tsx"),
            ),
        )

        val res = engine.runIsolatedSubAgent(
            role = "worker_implementer",
            goal = "Jalankan codegen komponen di src/components",
            scopePaths = listOf("src/components"),
            maxRounds = 3,
            preferredModel = "gemini-2.5-flash",
            workspace = updatedWs,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey1",
                daytonaApiKey = "dt-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
                autoFallbackOnOverload = false,
            ),
            latestUserPrompt = "codegen",
            onUsage = {},
            onStatus = {},
            onWorkspaceUpdate = { updatedWs = it },
        )

        assertTrue(res.ok)
        val cited = res.json.optJSONArray("citedFiles")?.toString().orEmpty()
        assertFalse("Failed read path must not pollute citedFiles", cited.contains("does_not_exist.ts"))

        val staged = res.json.optJSONArray("stagedFiles")?.toString().orEmpty()
        assertTrue("In-scope pulled file should be staged", staged.contains("src/components/Generated.tsx"))
        assertEquals(inScopeContent, updatedWs.files["src/components/Generated.tsx"]?.content)
        assertEquals("Out-of-scope file must be reverted to original content", originalApp, updatedWs.files["src/App.tsx"]?.content)
    }

    @Test
    fun agentSkillRouter_doesNotMisrouteCliAndWorkerBackendPromptsToUi() {
        val cliWorker = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan aplikasi CLI queue worker dengan Redis untuk memproses job pipeline",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in cliWorker.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in cliWorker.activeDomains)
        assertFalse(AgentSkillDomain.FRONTEND_MODULAR in cliWorker.activeDomains)

        val fastApiService = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Bangun microservice FastAPI scraper dan cron job dengan database Postgres",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.BACKEND_SECURITY in fastApiService.activeDomains)
        assertFalse(AgentSkillDomain.UI_DESIGN in fastApiService.activeDomains)

        val realUiPrompt = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Buatkan dashboard halaman login responsif dengan React dan Tailwind",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in realUiPrompt.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in realUiPrompt.activeDomains)
    }
}
