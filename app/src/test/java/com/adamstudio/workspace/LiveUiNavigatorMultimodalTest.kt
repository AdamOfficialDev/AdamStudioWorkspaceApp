package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveUiNavigatorMultimodalTest {

    @After
    fun tearDown() {
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.latestFrameJpegProvider = null
    }

    @Test
    fun `LiveScreenShareBridge exposes live stream frames and blocks capture during privacy pause or stop`() {
        val sampleJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        LiveScreenShareBridge.latestFrameJpegProvider = { sampleJpeg }

        // Sharing inactive -> null
        assertNull(LiveScreenShareBridge.captureLatestFrameJpeg())

        // Sharing active -> returns live buffer frame
        LiveScreenShareBridge.setSharingActive(true, "720x1280")
        assertArrayEquals(sampleJpeg, LiveScreenShareBridge.captureLatestFrameJpeg())

        // Privacy pause on sensitive app -> returns null
        LiveScreenShareBridge.setPrivacyPaused(true)
        assertNull(LiveScreenShareBridge.captureLatestFrameJpeg())

        // Privacy resumed -> returns frame again
        LiveScreenShareBridge.setPrivacyPaused(false)
        assertArrayEquals(sampleJpeg, LiveScreenShareBridge.captureLatestFrameJpeg())

        // Stop sharing -> clears provider and returns null
        LiveScreenShareBridge.setSharingActive(false)
        assertNull(LiveScreenShareBridge.captureLatestFrameJpeg())
        assertNull(LiveScreenShareBridge.latestFrameJpegProvider)
    }

    @Test
    fun `encodeArgbFrameToJpeg converts valid ARGB frame and rejects invalid dimensions`() {
        assertNull(LiveScreenFrameEncoder.encodeArgbFrameToJpeg(LiveScreenFrameEncoder.ArgbFrame(IntArray(0), 0, 0)))
        assertNull(LiveScreenFrameEncoder.encodeArgbFrameToJpeg(LiveScreenFrameEncoder.ArgbFrame(IntArray(2), 2, 2)))

        val pixels = IntArray(4 * 4) { 0xFF336699.toInt() }
        val encoded = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            LiveScreenFrameEncoder.ArgbFrame(pixels, 4, 4),
            jpegQuality = 80,
        )
        assertNotNull(encoded)
        assertTrue(encoded!!.isNotEmpty())
    }

    @Test
    fun `SingleTurnAiService sends inline image JPEG and low temperature to Gemini generateContent`() = runBlocking {
        val sampleFrame = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x12, 0x34, 0x56, 0x78)
        var capturedBody = ""
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                capturedBody = sink.readUtf8()
                val respJson = """{"candidates":[{"content":{"parts":[{"text":"{\"done\":true,\"verification\":\"03:00 confirmed\",\"summary\":\"Alarm set\"}"}]}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(respJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val harnessRuntime = HarnessRuntime(
            quickClient = client,
            streamClient = client,
            gitHubClient = com.adamstudio.workspace.data.remote.GitHubClient(client),
            daytonaClient = com.adamstudio.workspace.data.remote.DaytonaClient(client),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            activeCalls = java.util.concurrent.ConcurrentHashMap.newKeySet(),
        )

        val res = SingleTurnAiService.generateSingleTurnText(
            runtime = harnessRuntime,
            prompt = "GOAL: Set alarm 03:00",
            preferredModel = "gemini-2.5-flash",
            rawApiKeys = "AIzaVisionKeyTest",
            maxTokens = 512,
            inlineImageJpeg = sampleFrame,
            inlineImageMimeType = "image/jpeg",
            temperature = 0.1,
        )

        assertTrue(res.isSuccess)
        val payload = JSONObject(capturedBody)
        assertEquals(0.1, payload.getJSONObject("generationConfig").getDouble("temperature"), 0.001)
        val parts = payload.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(2, parts.length())
        assertTrue(parts.getJSONObject(0).getString("text").contains("03:00"))
        val inlineData = parts.getJSONObject(1).getJSONObject("inlineData")
        assertEquals("image/jpeg", inlineData.getString("mimeType"))
        assertEquals(Base64.encodeToString(sampleFrame, Base64.NO_WRAP), inlineData.getString("data"))
    }

    @Test
    fun `closed-loop UI Navigator uses live frames, verifies exact alarm time before done, and never fakes ok on incomplete run`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeSvc = FakeAlarmAccessibilityService()
        val framesSeen = mutableListOf<ByteArray?>()
        val promptsSeen = mutableListOf<String>()
        var frameSeq = 0
        var stepIdx = 0

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = { frameSeq += 1 },
                latestFrameJpegProvider = {
                    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), frameSeq.toByte(), fakeSvc.screenState.hashCode().toByte())
                },
                uiPlannerWithImage = { prompt, frame ->
                    promptsSeen.add(prompt)
                    framesSeen.add(frame)
                    stepIdx += 1
                    when (stepIdx) {
                        1 -> Result.success("""{"done":false,"verification":"Alarm list shown, no 03:00 alarm yet","summary":"Tap add alarm","tool":"tap_node","args":{"index":0}}""")
                        2 -> Result.success("""{"done":false,"verification":"Picker opened at default 12:00","summary":"Change time to 03:00","tool":"tap_node","args":{"index":1}}""")
                        3 -> Result.success("""{"done":false,"verification":"Picker now shows 03:00 AM","summary":"Save 03:00 alarm","tool":"tap_node","args":{"index":2}}""")
                        else -> Result.success("""{"done":true,"verification":"Saved alarm list confirms 03:00 AM ON","summary":"Alarm jam 03:00 berhasil dibuat"}""")
                    }
                },
            ),
            openAppHandler = { name ->
                fakeSvc.screenState = "list"
                LiveActionExecutionResult("Buka $name", JSONObject().put("ok", true))
            },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )

        // 1. Compound mission: opens third-party alarm app, sees live frame every step, sets exact 03:00, verifies saved state.
        val missionOk = orchestrator.executeStep(
            "delegate_ui_mission",
            """{"goal":"Buka Alarmy dan buat alarm tepat jam 03:00 AM","start_app":"Alarmy","max_steps":10}""",
        )
        val jsonOk = missionOk.result.responseJson
        assertTrue(jsonOk.optBoolean("ok"))
        assertTrue(jsonOk.optBoolean("completed"))
        assertEquals(3, jsonOk.optInt("stepsExecuted"))
        assertEquals(4, jsonOk.optInt("visionFramesSent"))
        assertTrue(framesSeen.all { it != null && it.isNotEmpty() })
        assertTrue(jsonOk.optString("verification").contains("03:00"))
        assertEquals(listOf("add", "set_0300", "save"), fakeSvc.actionsExecuted)

        // 2. Anti-fake-success: planner never reaches done=true -> ok MUST be false!
        fakeSvc.screenState = "list"
        fakeSvc.actionsExecuted.clear()
        var stuckCalls = 0
        val stuckPrompts = mutableListOf<String>()
        val incompleteOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7) },
                uiPlannerWithImage = { prompt, _ ->
                    stuckPrompts.add(prompt)
                    stuckCalls += 1
                    Result.success("""{"done":false,"verification":"Still on list screen","summary":"Try again","tool":"tap_node","args":{"index":99}}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("Buka $it", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val incompleteRes = incompleteOrch.executeStep(
            "delegate_ui_mission",
            """{"goal":"Set alarm jam 03:00","max_steps":3}""",
        )
        assertFalse(incompleteRes.result.responseJson.optBoolean("ok"))
        assertFalse(incompleteRes.result.responseJson.optBoolean("completed"))
        assertTrue(incompleteRes.result.responseJson.optString("error").isNotBlank())

        // 3. Stuck-screen warning fires when screen does not change after an action.
        var noChangeCalls = 0
        val noChangePrompts = mutableListOf<String>()
        val noChangeOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9) },
                uiPlannerWithImage = { prompt, _ ->
                    noChangePrompts.add(prompt)
                    noChangeCalls += 1
                    if (noChangeCalls == 1) {
                        Result.success("""{"done":false,"verification":"unchanged","summary":"tap noop","tool":"tap_node","args":{"index":7}}""")
                    } else {
                        Result.success("""{"done":false,"verification":"still unchanged","summary":"abort","tool":"invalid_stop","args":{}}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("Buka $it", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val noChangeRes = noChangeOrch.executeStep("delegate_ui_mission", """{"goal":"Test stuck","max_steps":3}""")
        assertFalse(noChangeRes.result.responseJson.optBoolean("ok"))
        assertTrue(noChangePrompts[1].contains("WARNING: Screen unchanged"))

        // 4. Sensitive screen aborts BEFORE capturing any frame!
        var frameCapturedOnBank = false
        fakeSvc.pkg = "com.bca.mobile"
        val bankOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = {
                    frameCapturedOnBank = true
                    byteArrayOf(1, 2, 3)
                },
                uiPlannerWithImage = { _, _ -> Result.success("""{"done":true}""") },
            ),
            openAppHandler = { LiveActionExecutionResult("Buka $it", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val bankRes = bankOrch.executeStep("delegate_ui_mission", """{"goal":"Check balance","max_steps":3}""")
        assertFalse(bankRes.result.responseJson.optBoolean("ok"))
        assertTrue(bankRes.result.responseJson.optBoolean("abortedBySensitiveScreen"))
        assertFalse(frameCapturedOnBank)
    }

    @Test
    fun `open_app returns non-terminal continuation hint and prompt enforces compound goal routing`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { name ->
                LiveActionExecutionResult("Membuka $name", JSONObject().put("ok", true).put("appName", name))
            },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )
        val openRes = orchestrator.executeStep("open_app", """{"app_name":"Alarmy"}""")
        assertTrue(openRes.result.responseJson.optBoolean("ok"))
        assertTrue(openRes.result.responseJson.optString("note").contains("delegate_ui_mission"))

        val prompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM)
        assertTrue(prompt.contains("delegate_ui_mission"))
        assertTrue(prompt.contains("completed=true"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("pihak ketiga"))

        val delegateDesc = LiveToolRegistry.resolve("delegate_ui_mission")?.description.orEmpty()
        assertTrue(delegateDesc.contains("completed=true"))
        val alarmDesc = LiveToolRegistry.resolve("set_alarm")?.description.orEmpty()
        assertTrue(alarmDesc.contains("HANYA di aplikasi Jam bawaan Android"))
    }

    private class FakeAlarmAccessibilityService : LiveDeviceControlService() {
        var pkg = "com.alarmy.app"
        var screenState = "list" // list -> picker_default -> picker_0300 -> saved
        val actionsExecuted = mutableListOf<String>()

        override fun getCurrentForegroundPackage(): String = pkg

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val elements = JSONArray()
            val titles = JSONArray()
            when (screenState) {
                "list" -> {
                    titles.put("Alarmy")
                    elements.put(JSONObject().put("index", 0).put("text", "+").put("desc", "Add alarm").put("clickable", true))
                    elements.put(JSONObject().put("index", 7).put("text", "No-op").put("clickable", true))
                }
                "picker_default" -> {
                    titles.put("New Alarm - 12:00 PM")
                    elements.put(JSONObject().put("index", 1).put("text", "03:00 AM").put("clickable", true))
                }
                "picker_0300" -> {
                    titles.put("New Alarm - 03:00 AM")
                    elements.put(JSONObject().put("index", 2).put("text", "Save").put("clickable", true))
                }
                "saved" -> {
                    titles.put("Alarmy - 03:00 AM ON")
                    elements.put(JSONObject().put("index", 3).put("text", "03:00 AM ON").put("clickable", false))
                }
            }
            return JSONObject()
                .put("ok", true)
                .put("package", pkg)
                .put("coordinateSpace", "real_display_0_1000")
                .put("elementCount", elements.length())
                .put("titles", titles)
                .put("elements", elements)
        }

        override fun extractScreenDigest(maxItems: Int): JSONObject {
            val text = when (screenState) {
                "list" -> "Alarmy | No alarms"
                "picker_default" -> "New Alarm 12:00 PM"
                "picker_0300" -> "New Alarm 03:00 AM"
                else -> "Saved 03:00 AM ON"
            }
            return JSONObject().put("ok", true).put("digestText", text)
        }

        override fun getSnapshotNode(index: Int): IndexedScreenNode? = IndexedScreenNode(
            index = index,
            text = "btn-$index",
            desc = "",
            hint = "",
            viewId = "",
            className = "android.widget.Button",
            packageName = pkg,
            windowType = "APP",
            rect = Rect(0, 0, 100, 100),
            xNorm = 50,
            yNorm = 50,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )

        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            return when (index) {
                0 -> {
                    actionsExecuted.add("add")
                    screenState = "picker_default"
                    JSONObject().put("ok", true)
                }
                1 -> {
                    actionsExecuted.add("set_0300")
                    screenState = "picker_0300"
                    JSONObject().put("ok", true)
                }
                2 -> {
                    actionsExecuted.add("save")
                    screenState = "saved"
                    JSONObject().put("ok", true)
                }
                7 -> {
                    // Intentional no-op to test stuck-screen detection!
                    JSONObject().put("ok", true)
                }
                else -> JSONObject().put("ok", false).put("error", "index not found")
            }
        }
    }
}
