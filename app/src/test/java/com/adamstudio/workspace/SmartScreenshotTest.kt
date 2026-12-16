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
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaScreenshotAction
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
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
import java.util.Base64

class SmartScreenshotTest {

    @Test
    fun buildDaytonaDeclarations_exposesSmartScreenshotTargetingPropertiesAndConditionalRule() {
        val decl = buildDaytonaDeclarations().first { it.getString("name") == "sandbox_capture_screenshot" }
        val desc = decl.getString("description")
        assertTrue(desc.contains("Panggil HANYA jika"))
        assertTrue(desc.contains("lewati untuk tugas backend/logika/tanya-jawab non-UI"))

        val props = decl.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("selector"))
        assertTrue(props.has("textTarget"))
        assertTrue(props.has("scrollPercent"))
        assertTrue(props.has("captureScope"))
        assertTrue(props.has("actions"))
    }

    @Test
    fun geminiEngine_gatesScreenshotToolToEmergentWithDaytonaAndEnforcesConditionalPrompt() = runBlocking {
        val capturedPayloads = mutableListOf<JSONObject>()
        val sseSuccess = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}]},\"finishReason\":\"STOP\"}]}\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedPayloads.add(JSONObject(buf.readUtf8()))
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
            keyPoolManager = KeyPoolCooldownManager(
                loadCooldownJson = { null },
                saveCooldownJson = { },
                httpClient = mockHttp,
            ),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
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
            override fun onError(message: String, retryable: Boolean) {}
        }

        val msgs = listOf(ChatMessage(id = "u1", role = "user", content = "Cek fungsi parser JSON", createdAt = 1L))
        val activeDaytonaSettings = AppSettings(
            apiKey = "AIzaMockKey1234567890",
            daytonaApiKey = "dt-key-123",
            demoMode = false,
            autoFallbackOnOverload = false,
        )

        // 1. Emergent + Daytona active -> screenshot tool exposed WITH strict conditional skip rules
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = msgs,
            settings = activeDaytonaSettings,
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks,
        )
        val emergentPayload = capturedPayloads.last()
        val emergentSys = emergentPayload.getJSONObject("systemInstruction").toString()
        val emergentDecls = emergentPayload.optJSONArray("tools")
            ?.optJSONObject(0)
            ?.optJSONArray("functionDeclarations")
            ?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("name") } }
            .orEmpty()
        assertTrue(emergentDecls.contains("sandbox_capture_screenshot"))
        assertTrue(emergentSys.contains("ATURAN PEMICU SCREENSHOT (KAPAN DIPANGGIL vs DILEWATI)"))
        assertTrue(emergentSys.contains("WAJIB LEWATI `sandbox_capture_screenshot`"))

        // 2. Chat mode (even with Daytona key set) -> screenshot tool NOT exposed
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = msgs,
            settings = activeDaytonaSettings,
            builderMode = BuilderMode.CHAT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks,
        )
        val chatPayload = capturedPayloads.last()
        val chatPayloadText = chatPayload.toString()
        assertFalse(chatPayloadText.contains("sandbox_capture_screenshot"))

        // 3. Emergent without Daytona key -> screenshot tool NOT exposed
        engine.runChatStream(
            model = "gemini-2.5-flash",
            messages = msgs,
            settings = activeDaytonaSettings.copy(daytonaApiKey = ""),
            builderMode = BuilderMode.EMERGENT,
            workspaceInitial = null,
            githubProject = null,
            sessionSystemInstruction = null,
            continueFrom = null,
            callbacks = noopCallbacks,
        )
        val noDaytonaPayload = capturedPayloads.last()
        val noDaytonaDecls = noDaytonaPayload.optJSONArray("tools")
            ?.optJSONObject(0)
            ?.optJSONArray("functionDeclarations")
            ?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("name") } }
            .orEmpty()
        assertFalse(noDaytonaDecls.contains("sandbox_capture_screenshot"))
    }

    @Test
    fun buildSmartScreenshotRunnerJs_embedsTargetingActionsAndSectionDiscovery() {
        val actionsJson = JSONArray().apply {
            put(JSONObject().put("type", "click").put("text", "Analytics"))
        }.toString()
        val js = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/dashboard",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = "#section-a",
            textTarget = "Section A",
            scrollPercent = 65,
            actionsJson = actionsJson,
        )

        assertTrue(js.contains("const targetSelector = \"#section-a\";"))
        assertTrue(js.contains("const targetText = \"Section A\";"))
        assertTrue(js.contains("const targetScrollPct = 65;"))
        assertTrue(js.contains("const captureScope = \"auto\";"))
        assertTrue(js.contains("pickSectionContainer"))
        assertTrue(js.contains("discoveredSections"))
        assertTrue(js.contains("resolveActionLocator"))
        assertTrue(js.contains("Analytics"))
    }

    @Test
    fun capturePreviewScreenshots_parsesSmartTargetingAndDiscoveredSectionsFromVm() = runBlocking {
        val sampleB64 = Base64.getEncoder().encodeToString("fake-jpeg-bytes".toByteArray())
        val runnerResponsePayload = JSONObject()
            .put("ok", true)
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "mobile")
                        .put("width", 390)
                        .put("height", 844)
                        .put("mimeType", "image/jpeg")
                        .put("base64Data", sampleB64)
                        .put("documentTitle", "Landing App")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 420)
                        .put("captureMode", "element")
                        .put("matchedTarget", "section#section-a (\"Section A\")")
                        .put("scrollY", 1280)
                        .put("documentHeight", 3200)
                        .put(
                            "discoveredSections",
                            JSONArray()
                                .put("header (\"Navbar\") @y=0px h=72px")
                                .put("section#section-a (\"Section A\") @y=1280px h=980px"),
                        )
                        .put("actionErrors", JSONArray()),
                ),
            )
            .toString()

        var executedCmd = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-smart" ->
                        """{"id":"sb-smart","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-smart/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmdReq = buf.readUtf8()
                        if (cmdReq.contains("__ALIVE__")) {
                            JSONObject().put("exitCode", 0).put("result", "__ALIVE__").toString()
                        } else {
                            executedCmd = cmdReq
                            val stdout = "__ADAM_SS_START__\n$runnerResponsePayload\n__ADAM_SS_END__"
                            JSONObject().put("exitCode", 0).put("result", stdout).toString()
                        }
                    }
                    else -> """{}"""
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

        val client = DaytonaClient(mockHttp)
        val res = client.capturePreviewScreenshots(
            sandboxId = "sb-smart",
            port = 5173,
            route = "/",
            viewports = listOf("mobile"),
            textTarget = "Section A",
            captureScope = "auto",
            actions = listOf(DaytonaScreenshotAction(type = "click", text = "Detail")),
            apiKey = "daytona-test-key",
            apiUrl = "https://mock.daytona.local/api",
        )

        assertTrue(res.ok)
        assertTrue(executedCmd.contains("adam-ss-runner.cjs"))
        assertEquals(1, res.captures.size)
        val cap = res.captures.first()
        assertEquals("element", cap.captureMode)
        assertEquals("section#section-a (\"Section A\")", cap.matchedTarget)
        assertEquals(1280, cap.scrollY)
        assertEquals(3200, cap.documentHeight)
        assertEquals(2, cap.discoveredSections.size)
        assertTrue(cap.discoveredSections[1].contains("Section A"))
    }

    @Test
    fun buildSmartScreenshotRunnerJs_passesAllowGradientsIntoBrowserEvaluateContext() {
        val runnerFalse = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
            allowGradients = false,
        )
        assertTrue(runnerFalse.contains("const allowGradients = false;"))
        assertTrue(runnerFalse.contains("await page.evaluate((allowGradients) => {"))
        assertTrue(runnerFalse.contains("}, allowGradients);"))

        val runnerTrue = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
            allowGradients = true,
            allowMultiStopGradients = false,
        )
        assertTrue(runnerTrue.contains("const allowGradients = true;"))
        assertTrue(runnerTrue.contains("const allowMultiStopGradients = false;"))
        assertTrue(runnerTrue.contains("await page.evaluate((allowGradients) => {"))
        assertTrue(runnerTrue.contains("}, allowGradients);"))
        assertTrue(runnerTrue.contains("const hardMin = isLarge ? 3.0 : 4.5;"))
        assertTrue(runnerTrue.contains("r.width < 44 || r.height < 44"))
        assertTrue(runnerTrue.contains("stuckHiddenCount"))
        assertTrue(runnerTrue.contains("data-adam-theme-probe"))
    }
}
