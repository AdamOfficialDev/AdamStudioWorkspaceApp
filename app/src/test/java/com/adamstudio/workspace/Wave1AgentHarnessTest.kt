package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentDoomLoopTracker
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DoomLoopAction
import com.adamstudio.workspace.data.remote.GeminiContextCompactor
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GeminiWebResearchTools
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildE2eVerificationRunnerJs
import com.adamstudio.workspace.data.remote.buildWebResearchDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.sanitizeLocalApiPath
import com.adamstudio.workspace.data.remote.summarizeToolArgs
import com.adamstudio.workspace.data.remote.updateVerifiedStateAfterTool
import kotlinx.coroutines.runBlocking
import okhttp3.Call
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class Wave1AgentHarnessTest {

    private fun sseToolTurn(name: String, args: JSONObject): String {
        val part = JSONObject().put(
            "functionCall",
            JSONObject().put("name", name).put("args", args),
        )
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", JSONArray().put(part)))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    private fun sseTextTurn(text: String): String {
        val part = JSONObject().put("text", text)
        return "data: " + JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("content", JSONObject().put("parts", JSONArray().put(part)))
                    .put("finishReason", "STOP"),
            ),
        ).toString() + "\n\n"
    }

    @Test
    fun mandatoryVerifyGate_forcesVerificationAfterEditAndBoundsRetries() = runBlocking {
        // Scenario A: Agent writes file -> tries to stop early -> harness injects Verify Gate -> agent verifies -> clean finish
        var roundIdx = 0
        val capturedPayloads = mutableListOf<JSONObject>()
        val sseResponses = listOf(
            sseToolTurn(
                "workspace_write_file",
                JSONObject()
                    .put("path", "src/App.tsx")
                    .put("content", "export default function App() { return <main><h1>Halo</h1></main>; }"),
            ),
            sseTextTurn("Aplikasi selesai dibuat!"),
            sseToolTurn("workspace_verify_project", JSONObject()),
            sseToolTurn(
                "sandbox_e2e_verify",
                JSONObject()
                    .put("route", "/")
                    .put("assertions", JSONArray().put(JSONObject().put("type", "textVisible").put("text", "Halo"))),
            ),
            sseTextTurn("Sudah diverifikasi dan lolos tanpa error."),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-gate-a"}"""
                        u.endsWith("/process/execute") -> {
                            val b = Buffer()
                            req.body?.writeTo(b)
                            val cmdTxt = b.readUtf8()
                            when {
                                cmdTxt.contains("__ALIVE__") -> """{"exitCode":0,"result":"__ALIVE__"}"""
                                cmdTxt.contains("adam-e2e") || cmdTxt.contains("adam-pw") -> {
                                    val e2ePayload = JSONObject()
                                        .put("ok", true)
                                        .put("results", JSONArray().put(JSONObject().put("kind", "assertion").put("target", "textVisible:Halo").put("passed", true).put("detail", "OK")))
                                        .put("consoleErrors", JSONArray())
                                        .put("pageErrors", JSONArray())
                                        .put("httpErrors", JSONArray())
                                        .put("actionErrors", JSONArray())
                                        .put("pageTextPreview", "Halo")
                                        .toString()
                                    JSONObject()
                                        .put("exitCode", 0)
                                        .put("result", "__ADAM_E2E_START__\n$e2ePayload\n__ADAM_E2E_END__")
                                        .toString()
                                }
                                else -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                            }
                        }
                        u.contains("/sandbox") -> """{"id":"sb-gate-a","state":"started"}"""
                        else -> """{"ok":true}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(dBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
                val bodyStr = sseResponses.getOrElse(roundIdx) { sseTextTurn("Done") }
                roundIdx += 1
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("text/event-stream".toMediaType()))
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

        val statuses = mutableListOf<String>()
        var incompleteMsg: String? = null
        var finished = false
        var latestWs: VirtualWorkspace? = null

        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buatkan app React")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(
                projectId = "gate-a",
                files = linkedMapOf(
                    "package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"^18.3.1"}}""", "json"),
                ),
            ),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(message: String) { statuses.add(message) }
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) {}
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) { latestWs = workspace }
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteMsg = reason }
                override fun onFinish(usedModel: String, finishReason: String?) { finished = true }
                override fun onError(message: String, retryable: Boolean) {}
            },
        )

        assertTrue(finished)
        assertNull("Expected clean completion after forced verify gate pass, got: $incompleteMsg", incompleteMsg)
        assertEquals(5, roundIdx)
        assertTrue(statuses.any { it.contains("Gerbang verifikasi otomatis") })
        assertTrue(capturedPayloads[2].toString().contains("HARNESS VERIFICATION GATE"))
        assertTrue(latestWs?.files?.containsKey("src/App.tsx") == true)

        // Scenario B: Agent keeps stopping without verifying -> bounded to 3 Daytona gate retries then emits incomplete warning
        var unverifiedRounds = 0
        val brokenResponses = listOf(
            sseToolTurn(
                "workspace_write_file",
                JSONObject()
                    .put("path", "src/Broken.tsx")
                    .put("content", "// TODO: incomplete\nexport const X = 1;"),
            ),
            sseTextTurn("Selesai!"),
            sseTextTurn("Benar-benar selesai!"),
            sseTextTurn("Masih berhenti."),
            sseTextTurn("Tetap berhenti."),
        )
        val mockBrokenHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-gate-b"}"""
                        u.contains("/sandbox") -> """{"id":"sb-gate-b","state":"started"}"""
                        else -> """{"ok":true}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(dBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val bodyStr = brokenResponses.getOrElse(unverifiedRounds) { sseTextTurn("Stop") }
                unverifiedRounds += 1
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val engineBroken = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockBrokenHttp),
            gitHubClient = GitHubClient(mockBrokenHttp),
            daytonaClient = DaytonaClient(mockBrokenHttp),
            streamClient = mockBrokenHttp,
            quickClient = mockBrokenHttp,
        )
        var brokenIncomplete: String? = null
        var brokenPlan: EmergentPlan? = null
        engineBroken.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u2", role = "user", content = "Edit file")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(
                projectId = "gate-b",
                plan = EmergentPlan(
                    title = "Plan",
                    summary = "Sum",
                    tasks = listOf(EmergentPlanTask("t1", "Build", "in_progress")),
                    status = "building",
                ),
            ),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) {}
                override fun onThought(text: String) {}
                override fun onStatus(message: String) {}
                override fun onToolEvent(event: ToolTraceItem) {}
                override fun onClarification(clarification: EmergentClarification) {}
                override fun onPlan(plan: EmergentPlan) { brokenPlan = plan }
                override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
                override fun onGrounding(grounding: GroundingMetadataInfo) {}
                override fun onUsage(usage: TokenUsage) {}
                override fun onIncomplete(reason: String, retryable: Boolean) { brokenIncomplete = reason }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) {}
            },
        )
        assertEquals("Should enforce up to 3 Daytona gate retries (1 write + 4 text turns)", 5, unverifiedRounds)
        assertTrue(brokenIncomplete.orEmpty().contains("workspace_verify_project"))
        assertEquals("verifying", brokenPlan?.status)
    }

    @Test
    fun doomLoopTrackerAndStreamGuard_interceptRepeatedFailingCalls() = runBlocking {
        // 1. Direct tracker unit test: canonical key order + mutation reset + abort cap
        val tracker = AgentDoomLoopTracker()
        val argsA = JSONObject().put("path", "src/A.tsx").put("search", "NOPE").put("replace", "YES")
        val argsAReordered = JSONObject().put("replace", "YES").put("search", "NOPE").put("path", "src/A.tsx")

        assertEquals(DoomLoopAction.ALLOW, tracker.checkBeforeExecution("workspace_patch_file", argsA).action)
        assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_patch_file", argsA, ok = false).action)

        assertEquals(DoomLoopAction.ALLOW, tracker.checkBeforeExecution("workspace_patch_file", argsAReordered).action)
        val secondFail = tracker.recordAfterExecution("workspace_patch_file", argsAReordered, ok = false)
        assertEquals(DoomLoopAction.FORCE_PIVOT, secondFail.action)

        // Third consecutive identical call is blocked BEFORE execution
        val preBlocked = tracker.checkBeforeExecution("workspace_patch_file", argsA)
        assertEquals(DoomLoopAction.FORCE_PIVOT, preBlocked.action)

        // Check/verify failure resets cleanly after a successful code write
        val verifyArgs = JSONObject()
        assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_verify_project", verifyArgs, ok = false).action)
        assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_write_file", JSONObject().put("path", "src/A.tsx"), ok = true).action)
        assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_verify_project", verifyArgs, ok = false).action)

        // 2. Stream loop integration: agent repeats identical failing patch 4+ times -> aborted cleanly instead of burning 28 rounds
        var rounds = 0
        val capturedPayloads = mutableListOf<JSONObject>()
        val badPatchArgs = JSONObject()
            .put("path", "src/App.tsx")
            .put("search", "NON_EXISTENT_NEEDLE")
            .put("replace", "FIXED")
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
                rounds += 1
                val body = sseToolTurn("workspace_patch_file", badPatchArgs)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/event-stream".toMediaType()))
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
        var incompleteMsg: String? = null
        var errorMsg: String? = null
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Patch App.tsx")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(
                projectId = "doom-test",
                files = linkedMapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export const App = () => null;", "tsx")),
            ),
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
                override fun onIncomplete(reason: String, retryable: Boolean) { incompleteMsg = reason }
                override fun onFinish(usedModel: String, finishReason: String?) {}
                override fun onError(message: String, retryable: Boolean) { errorMsg = message }
            },
        )

        assertNull(errorMsg)
        assertTrue("Doom loop must abort well under maxRounds=28, ran $rounds rounds", rounds <= 6)
        assertTrue("Expected doom-loop abort reason, got: $incompleteMsg", incompleteMsg.orEmpty().contains("doom-loop", ignoreCase = true))
        val lastPayloadStr = capturedPayloads.last().toString()
        assertTrue(lastPayloadStr.contains("HARNESS ANTI-DOOM-LOOP") || lastPayloadStr.contains("doomLoopBlocked"))
    }

    @Test
    fun contextCompactor_compactsVerboseToolResponsesAndEnforcesTokenBudget() {
        val hugeLog = "INFO step ok\n".repeat(120) // ~1440 chars
        val working = JSONArray()
        val pairs = mutableListOf<Pair<Int, Int>>()

        // Add initial user prompt
        working.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", "Build complex app\n" + "detail ".repeat(150)))),
        )

        repeat(4) { idx ->
            val mIdx = working.length()
            working.put(
                JSONObject().put("role", "model").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "sandbox_run_command").put("args", JSONObject().put("command", "npm test #$idx")),
                        ),
                    ),
                ),
            )
            val uIdx = working.length()
            working.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray()
                        .put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", "sandbox_run_command").put(
                                    "response",
                                    JSONObject().put(
                                        "result",
                                        JSONObject()
                                            .put("ok", true)
                                            .put("output", hugeLog)
                                            .put("files", JSONArray().put(JSONObject().put("path", "src/A.ts").put("content", hugeLog))),
                                    ),
                                ),
                            ),
                        )
                        .put(
                            JSONObject().put("inlineData", JSONObject().put("mimeType", "image/webp").put("data", "UklGRg==")),
                        ),
                ),
            )
            pairs.add(mIdx to uIdx)
        }

        val stats = GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = working,
            toolTurnIndexPairs = pairs,
            systemInstruction = "System instructions",
            keepRecentToolRounds = 2,
            maxContextTokensBudget = 900, // Tight budget forces escalation from keepRecent=2 -> 1 + text trim
        )

        assertTrue(stats.compactedParts > 0)
        assertTrue("Expected tokensAfter (${stats.tokensAfter}) < tokensBefore (${stats.tokensBefore})", stats.tokensAfter < stats.tokensBefore)

        // Oldest tool response (round 0) should be compacted
        val round0Result = working.getJSONObject(pairs[0].second)
            .getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result")
        assertTrue(round0Result.getString("output").startsWith("[compacted:"))
        assertTrue(round0Result.getJSONArray("files").getJSONObject(0).getString("content").startsWith("[compacted:"))

        // Latest tool round (round 3) must remain completely uncompacted
        val latestResult = working.getJSONObject(pairs.last().second)
            .getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result")
        assertEquals(hugeLog, latestResult.getString("output"))
    }

    @Test
    fun webResearchTools_enforcesSsrfBlocksExtractsHtmlAndParsesGroundingSearch() = runBlocking {
        // 1. SSRF validation unit checks
        val blockedUrls = listOf(
            "http://127.0.0.1/admin",
            "http://localhost:5173/",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.5:8080/internal",
            "http://192.168.1.1/",
            "http://172.16.0.10/",
            "http://[::1]:3000/",
            "http://user:pass@example.com/",
            "file:///etc/passwd",
            "ftp://example.com/file",
        )
        for (bad in blockedUrls) {
            val res = GeminiWebResearchTools.validatePublicHttpUrl(bad)
            assertTrue("Expected SSRF check to block $bad", res.isFailure)
        }

        val publicIp = InetAddress.getByAddress("docs.example.test", byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
        val privateIp = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
        val testDns: (String) -> Array<InetAddress> = { host ->
            if (host == "docs.example.test") arrayOf(publicIp) else arrayOf(privateIp)
        }

        // 2. HTML extraction & redirect SSRF blocking via mock interceptor
        val activeCalls = ConcurrentHashMap.newKeySet<Call>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                when {
                    urlStr.contains("/redirect-internal") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://127.0.0.1:8080/secret")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()

                    urlStr.contains("generativelanguage.googleapis.com") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val sentPayload = JSONObject(buf.readUtf8())
                        assertTrue(sentPayload.toString().contains("googleSearch"))
                        assertFalse(sentPayload.toString().contains("functionDeclarations"))
                        val searchResp = JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject()
                                    .put(
                                        "content",
                                        JSONObject().put(
                                            "parts",
                                            JSONArray().put(JSONObject().put("text", "Gunakan @tailwindcss/vite untuk Vite v6.")),
                                        ),
                                    )
                                    .put(
                                        "groundingMetadata",
                                        JSONObject()
                                            .put("webSearchQueries", JSONArray().put("tailwindcss vite plugin"))
                                            .put(
                                                "groundingChunks",
                                                JSONArray().put(
                                                    JSONObject().put(
                                                        "web",
                                                        JSONObject()
                                                            .put("title", "Tailwind Docs")
                                                            .put("uri", "https://tailwindcss.com/docs"),
                                                    ),
                                                ),
                                            ),
                                    ),
                            ),
                        )
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(searchResp.toString().toResponseBody("application/json".toMediaType()))
                            .build()
                    }

                    else -> {
                        val html = """
                            <!doctype html><html>
                            <head><title>Vite &amp; React Guide</title><script>console.log('ignore');</script></head>
                            <body><h1>Install Vite</h1><p>Run npm create vite@latest &amp; enjoy.</p><style>.a{color:red}</style></body>
                            </html>
                        """.trimIndent()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(html.toResponseBody("text/html; charset=utf-8".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        // Redirect to internal IP must be rejected
        val redirectBlocked = GeminiWebResearchTools.fetchUrlCleanText(
            rawUrl = "https://docs.example.test/redirect-internal",
            httpClient = mockHttp,
            activeCalls = activeCalls,
            dnsResolver = testDns,
        )
        assertFalse(redirectBlocked.ok)
        assertTrue(redirectBlocked.json.optString("error").contains("diblokir", ignoreCase = true))

        // Public HTML fetch strips scripts/styles & decodes entities
        val htmlOk = GeminiWebResearchTools.fetchUrlCleanText(
            rawUrl = "https://docs.example.test/vite-guide",
            httpClient = mockHttp,
            activeCalls = activeCalls,
            dnsResolver = testDns,
        )
        assertTrue("Expected fetchUrlCleanText to succeed: ${htmlOk.json}", htmlOk.ok)
        assertEquals("Vite & React Guide", htmlOk.json.getString("title"))
        val content = htmlOk.json.getString("content")
        assertTrue(content.contains("Install Vite"))
        assertTrue(content.contains("npm create vite@latest & enjoy."))
        assertFalse(content.contains("console.log"))
        assertFalse(content.contains(".a{color:red}"))

        // Google Search grounding via GeminiEngine dispatch
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val searchRes = engine.executeAgentTool(
            name = "web_search_docs",
            args = JSONObject().put("query", "tailwindcss vite plugin"),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(apiKey = "AIzaMockKey1234567890"),
            latestUserPrompt = "cari docs",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Expected web_search_docs to succeed: ${searchRes.json}", searchRes.ok)
        assertTrue(searchRes.json.getString("answer").contains("@tailwindcss/vite"))
        assertEquals(1, searchRes.json.getJSONArray("sources").length())
        assertEquals("https://tailwindcss.com/docs", searchRes.json.getJSONArray("sources").getJSONObject(0).getString("url"))
    }

    @Test
    fun sandboxE2eAndLogs_exposeDeclarationsGuardPathsAndParseMockDaytonaResponses() = runBlocking {
        // 1. Declarations & arg summarizer checks
        val daytonaNames = buildDaytonaDeclarations().map { it.getString("name") }
        assertTrue("sandbox_read_logs" in daytonaNames)
        assertTrue("sandbox_e2e_verify" in daytonaNames)
        val webDecls = buildWebResearchDeclarations()
        val webNames = webDecls.map { it.getString("name") }
        assertEquals(listOf("web_research"), webNames)
        val webActions = webDecls.first().getJSONObject("parameters").getJSONObject("properties")
            .getJSONObject("action").getJSONArray("enum").toString()
        assertTrue(webActions.contains("search"))
        assertTrue(webActions.contains("fetch"))

        assertEquals("dev (80 baris)", summarizeToolArgs("sandbox_read_logs", JSONObject().put("source", "dev").put("lines", 80)))
        assertEquals("/checkout", summarizeToolArgs("sandbox_e2e_verify", JSONObject().put("route", "/checkout")))
        assertEquals("\"react router v7\"", summarizeToolArgs("web_research", JSONObject().put("action", "search").put("query", "react router v7")))
        assertEquals("\"react router v7\"", summarizeToolArgs("web_search_docs", JSONObject().put("query", "react router v7")))

        // 2. Local API path sanitizer blocks traversal and external hosts
        assertEquals("/api/health", sanitizeLocalApiPath("/api/health"))
        assertNull(sanitizeLocalApiPath("http://evil.com/api"))
        assertNull(sanitizeLocalApiPath("//evil.com/api"))
        assertNull(sanitizeLocalApiPath("/api/../etc/passwd"))
        assertNull(sanitizeLocalApiPath("api/no-slash"))

        // 3. E2E JS runner builder embeds steps, assertions, and apiChecks
        val js = buildE2eVerificationRunnerJs(
            targetUrl = "http://127.0.0.1:5173/login",
            apiBaseUrl = "http://127.0.0.1:3000",
            stepsJson = JSONArray().put(JSONObject().put("type", "click").put("text", "Masuk")).toString(),
            assertionsJson = JSONArray().put(JSONObject().put("type", "textVisible").put("text", "Dashboard")).toString(),
            apiChecksJson = JSONArray().put(JSONObject().put("method", "GET").put("path", "/api/health").put("expectedStatus", 200)).toString(),
        )
        assertTrue(js.contains("http://127.0.0.1:5173/login"))
        assertTrue(js.contains("http://127.0.0.1:3000"))
        assertTrue(js.contains("textVisible"))
        assertTrue(js.contains("/api/health"))

        // 4. Graceful degradation when DAYTONA_API_KEY is blank
        val emptyKeyEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}),
            gitHubClient = GitHubClient(),
            daytonaClient = DaytonaClient(),
        )
        val logsNoKey = emptyKeyEngine.executeAgentTool(
            name = "sandbox_read_logs",
            args = JSONObject(),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = ""),
            latestUserPrompt = "logs",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(logsNoKey.ok)
        assertTrue(logsNoKey.json.getString("error").contains("DAYTONA_API_KEY"))

        val e2eNoKey = emptyKeyEngine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject(),
            workspace = VirtualWorkspace(),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = ""),
            latestUserPrompt = "e2e",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(e2eNoKey.ok)
        assertTrue(e2eNoKey.json.getString("error").contains("DAYTONA_API_KEY"))

        // 5. Full mock Daytona execution for sandbox_read_logs & sandbox_e2e_verify + verify state invalidation on E2E failure
        var execMode = "logs"
        val mockDaytonaHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val bodyJson = when {
                    url.endsWith("/sandbox/sb-w1") -> """{"id":"sb-w1","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-w1"}"""
                    url.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmdTxt = buf.readUtf8()
                        when {
                            cmdTxt.contains("__ALIVE__") -> JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                            execMode == "logs" -> {
                                val logPayload = JSONObject()
                                    .put("ok", true)
                                    .put("devLogTail", "VITE v6 ready in 180 ms\nGET /api/orders 500")
                                    .put("extraLogs", JSONObject().put("logs/api.log", "Error: SQLITE_BUSY"))
                                    .put("serverAlive", true)
                                    .put("activePids", JSONArray().put("4242"))
                                    .put("listeningPorts", JSONArray().put(5173).put(3000))
                                    .toString()
                                JSONObject()
                                    .put("exitCode", 0)
                                    .put("result", "__ADAM_LOG_JSON_START__\n$logPayload\n__ADAM_LOG_JSON_END__")
                                    .toString()
                            }
                            else -> {
                                val e2ePayload = JSONObject()
                                    .put("ok", true)
                                    .put(
                                        "results",
                                        JSONArray()
                                            .put(JSONObject().put("kind", "assertion").put("target", "textVisible:Dashboard").put("passed", true).put("detail", "OK"))
                                            .put(JSONObject().put("kind", "api").put("target", "GET /api/orders").put("passed", false).put("detail", "status=500")),
                                    )
                                    .put("consoleErrors", JSONArray().put("Failed to load /api/orders"))
                                    .put("pageErrors", JSONArray())
                                    .put("httpErrors", JSONArray().put("500 http://127.0.0.1:5173/api/orders"))
                                    .put("actionErrors", JSONArray())
                                    .put("pageTextPreview", "Dashboard Sekolah")
                                    .toString()
                                JSONObject()
                                    .put("exitCode", 0)
                                    .put("result", "__ADAM_E2E_START__\n$e2ePayload\n__ADAM_E2E_END__")
                                    .toString()
                            }
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val daytona = DaytonaClient(mockDaytonaHttp)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockDaytonaHttp),
            gitHubClient = GitHubClient(mockDaytonaHttp),
            daytonaClient = daytona,
            streamClient = mockDaytonaHttp,
            quickClient = mockDaytonaHttp,
        )
        val ws = VirtualWorkspace(
            projectId = "proj-w1",
            daytonaSandboxId = "sb-w1",
            files = linkedMapOf("package.json" to WorkspaceFile("package.json", """{"name":"w1"}""", "json")),
        )
        daytona.markSyncedFiles("sb-w1", "proj-w1", listOf("package.json" to """{"name":"w1"}"""))

        val logRes = engine.executeAgentTool(
            name = "sandbox_read_logs",
            args = JSONObject().put("lines", 100).put("source", "all"),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt_live_test"),
            latestUserPrompt = "cek log",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(logRes.ok)
        assertTrue(logRes.json.getBoolean("serverAlive"))
        assertTrue(logRes.json.getString("devLogTail").contains("GET /api/orders 500"))
        assertTrue(logRes.json.getJSONObject("extraLogs").getString("logs/api.log").contains("SQLITE_BUSY"))

        execMode = "e2e"
        val e2eRes = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("route", "/")
                .put("assertions", JSONArray().put(JSONObject().put("type", "textVisible").put("text", "Dashboard")))
                .put("apiChecks", JSONArray().put(JSONObject().put("method", "GET").put("path", "/api/orders").put("expectedStatus", 200))),
            workspace = ws,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt_live_test"),
            latestUserPrompt = "uji e2e",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse("E2E should fail when API returns 500 & console/http errors exist", e2eRes.ok)
        assertEquals(1, e2eRes.json.getInt("passedAssertions"))
        assertEquals(1, e2eRes.json.getInt("failedApiChecks"))
        assertFalse(updateVerifiedStateAfterTool(true, "sandbox_e2e_verify", JSONObject(), ok = false))
        assertTrue(updateVerifiedStateAfterTool(true, "sandbox_e2e_verify", JSONObject(), ok = true))
        assertFalse(updateVerifiedStateAfterTool(false, "sandbox_e2e_verify", JSONObject(), ok = true))
    }

    @Test
    fun secondPassAudit_verifiesEdgeCasesAcrossAllWave1Modules() = runBlocking {
        // 1. E2E JS & path sanitizer edge cases
        assertNull(sanitizeLocalApiPath("/api/%2e%2e/etc/passwd"))
        assertNull(sanitizeLocalApiPath("/api/%5csecret"))
        assertNull(sanitizeLocalApiPath("/api/test%00.json"))

        val e2eJs = buildE2eVerificationRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            apiBaseUrl = "http://127.0.0.1:5173",
            stepsJson = "[]",
            assertionsJson = "[]",
            apiChecksJson = "[]",
        )
        assertTrue(e2eJs.contains("chk.expectedStatus !== undefined && chk.expectedStatus !== null"))
        assertTrue(e2eJs.contains("Parameter text/expected wajib diisi untuk textVisible"))
        assertTrue(e2eJs.contains("Parameter text/expected wajib diisi untuk textAbsent"))

        // Fail fast on invalid apiChecks only without booting Playwright/deploy
        var executedCommands = 0
        val failFastHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val body = when {
                    url.endsWith("/sandbox/sb-ff") -> """{"id":"sb-ff","state":"started"}"""
                    url.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-ff"}"""
                    url.endsWith("/process/execute") -> {
                        executedCommands += 1
                        """{"exitCode":0,"result":""}"""
                    }
                    else -> """{"ok":true}"""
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
        val failFastEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, failFastHttp),
            gitHubClient = GitHubClient(failFastHttp),
            daytonaClient = DaytonaClient(failFastHttp),
            streamClient = failFastHttp,
            quickClient = failFastHttp,
        )
        val failFastE2e = failFastEngine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject().put(
                "apiChecks",
                JSONArray().put(
                    JSONObject()
                        .put("method", "GET")
                        .put("path", "http://169.254.169.254/latest")
                        .put("jsonBody", JSONObject.NULL),
                ),
            ),
            workspace = VirtualWorkspace(projectId = "ff", daytonaSandboxId = "sb-ff"),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt_live_test"),
            latestUserPrompt = "test",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(failFastE2e.ok)
        assertEquals(1, failFastE2e.json.getInt("failedApiChecks"))
        assertEquals("Should fail fast without running shell/Playwright commands", 0, executedCommands)

        // 2. Web research trailing-dot SSRF, IPv6 transition blocks, charset, numeric HTML entities, and pagination
        val trailingDotBlocked = listOf(
            "http://localhost./admin",
            "http://metadata.google.internal./computeMetadata/v1/",
            "http://foo.internal./secret",
            "http://[::ffff:127.0.0.1]/",
            "http://[2001:db8::1]/",
        )
        for (u in trailingDotBlocked) {
            assertTrue("Expected SSRF check to block $u", GeminiWebResearchTools.validatePublicHttpUrl(u).isFailure)
        }
        val compatLoopback = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1),
        )
        assertFalse(GeminiWebResearchTools.isPublicRoutableAddress(compatLoopback))

        val latin1Html = "<html><head><title>Docs &mdash; Caf&#233; &#x26; Vite</title></head>" +
            "<body><p>Guide &#8217;26 &mdash; ${"x".repeat(600)}</p></body></html>"
        val publicIp = InetAddress.getByAddress("latin.example.test", byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
        val mockFetchHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val bytes = latin1Html.toByteArray(Charsets.ISO_8859_1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=ISO-8859-1")
                    .body(bytes.toResponseBody("text/html; charset=ISO-8859-1".toMediaType()))
                    .build()
            }
            .build()
        val pageRes = GeminiWebResearchTools.fetchUrlCleanText(
            rawUrl = "https://latin.example.test/page",
            maxChars = 500,
            offsetChars = 10,
            httpClient = mockFetchHttp,
            activeCalls = ConcurrentHashMap.newKeySet<Call>(),
            dnsResolver = { arrayOf(publicIp) },
        )
        assertTrue(pageRes.ok)
        assertEquals("Docs — Café & Vite", pageRes.json.getString("title"))
        assertTrue(pageRes.json.getBoolean("truncated"))
        assertEquals(500, pageRes.json.getInt("returnedChars"))
        assertEquals(10, pageRes.json.getInt("offsetChars"))

        // 3. DoomLoopTracker decays warnings after mutating recovery but still aborts true identical oscillation
        val tracker = AgentDoomLoopTracker()
        repeat(6) { round ->
            val badPatch = JSONObject().put("path", "src/F$round.tsx").put("search", "BAD").put("replace", "NEW")
            assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_patch_file", badPatch, ok = false).action)
            assertEquals(DoomLoopAction.FORCE_PIVOT, tracker.recordAfterExecution("workspace_patch_file", badPatch, ok = false).action)
            // Agent pivots and writes a corrected file -> decays totalPivotWarnings so build doesn't abort
            assertEquals(DoomLoopAction.ALLOW, tracker.recordAfterExecution("workspace_write_file", JSONObject().put("path", "src/F$round.tsx"), ok = true).action)
        }
        val oscFail = JSONObject().put("path", "src/Loop.tsx").put("search", "X").put("replace", "Y")
        var oscDecision = DoomLoopAction.ALLOW
        repeat(5) {
            // Interleave unrelated mutation so consecutive count stays 1, but totalFailuresBySig reaches 5 -> ABORT
            oscDecision = tracker.recordAfterExecution("workspace_patch_file", oscFail, ok = false).action
            tracker.recordAfterExecution("workspace_write_file", JSONObject().put("path", "src/Other.tsx"), ok = true)
        }
        assertEquals(DoomLoopAction.ABORT, oscDecision)

        // 4. Context compactor protects active user prompt & trims verbose extraLogs
        val longSpec = "SPEC_INTACT_HEADER " + "requirement ".repeat(140)
        val working = JSONArray()
            .put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Old history " + "h ".repeat(400)))))
            .put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "Old reply " + "r ".repeat(400)))))
            .put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", longSpec))))
        val pairs = mutableListOf<Pair<Int, Int>>()
        repeat(2) { idx ->
            val mIdx = working.length()
            working.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", "sandbox_read_logs").put("args", JSONObject())))))
            val uIdx = working.length()
            working.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject().put("name", "sandbox_read_logs").put(
                                "response",
                                JSONObject().put(
                                    "result",
                                    JSONObject()
                                        .put("ok", true)
                                        .put("extraLogs", JSONObject().put("logs/api.log", "ERR_LINE\n".repeat(120))),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            pairs.add(mIdx to uIdx)
        }
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = working,
            toolTurnIndexPairs = pairs,
            keepRecentToolRounds = 1,
            maxContextTokensBudget = 400,
        )
        // Oldest turn (idx 0) was compacted, active user prompt (idx 2) stayed intact, and round 0 extraLogs was compacted
        val compactedHistoryText = working.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(compactedHistoryText.startsWith("[compacted-turn:"))
        val activePromptText = working.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text")
        assertEquals(longSpec, activePromptText)
        val round0ExtraLog = working.getJSONObject(pairs[0].second)
            .getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result")
            .getJSONObject("extraLogs").getString("logs/api.log")
        assertTrue(round0ExtraLog.startsWith("[compacted:"))

        // 5. Verify Gate injects newline separator when premature text was streamed
        var vRound = 0
        val vResponses = listOf(
            sseToolTurn("workspace_write_file", JSONObject().put("path", "src/V.tsx").put("content", "export const V = () => <div/>;")),
            sseTextTurn("Draft awal selesai"),
            sseToolTurn("workspace_verify_project", JSONObject()),
            sseTextTurn("Terverifikasi bersih"),
        )
        val vHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val u = req.url.toString()
                if (!req.url.host.contains("generativelanguage.googleapis.com")) {
                    val dBody = when {
                        u.endsWith("/toolbox-proxy-url") -> """{"url":"https://tb.daytona.example/sb-vsep"}"""
                        u.endsWith("/process/execute") -> """{"exitCode":0,"result":"__ADAM_VERIFY_BUILD_OK__"}"""
                        u.contains("/sandbox") -> """{"id":"sb-vsep","state":"started"}"""
                        else -> """{"ok":true}"""
                    }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(dBody.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val bodyStr = vResponses.getOrElse(vRound++) { sseTextTurn("OK") }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()
        val vEngine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, vHttp),
            gitHubClient = GitHubClient(vHttp),
            daytonaClient = DaytonaClient(vHttp),
            streamClient = vHttp,
            quickClient = vHttp,
        )
        val streamedText = StringBuilder()
        vEngine.runChatStream(
            model = "gemini-2.5-flash",
            messages = listOf(ChatMessage(id = "u1", role = "user", content = "Buat komponen V")),
            settings = AppSettings(apiKey = "AIzaMockKey1234567890", daytonaApiKey = "dt_mock_test", demoMode = false, autoFallbackOnOverload = false),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = VirtualWorkspace(
                projectId = "v-sep",
                files = linkedMapOf("package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"^18.3.1"}}""", "json")),
            ),
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = object : GeminiStreamCallbacks {
                override fun onDelta(text: String) { streamedText.append(text) }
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
            },
        )
        assertTrue(
            "Expected clean newline separation between premature and post-verify text, got: $streamedText",
            streamedText.toString().contains("Draft awal selesai\n\nTerverifikasi bersih"),
        )
    }
}
