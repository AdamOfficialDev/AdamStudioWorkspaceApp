package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveCursorMotionMath
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveScreenShareBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveExecutionSpeedOptimizationE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.latestFrameJpegProvider = null
    }

    @Test
    fun `open_app skips extra settle when verified and exits early when foreground changes`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var fgPkg = "com.android.launcher"
        val delays = mutableListOf<Long>()
        var frameRequests = 0
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = fgPkg
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", fgPkg)
                .put("elementCount", 1)
                .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "Home")))
        }

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = { frameRequests += 1 },
            ),
            openAppHandler = { target ->
                fgPkg = "com.whatsapp"
                LiveActionExecutionResult(
                    summaryLabel = "Membuka $target",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("verified", true)
                        .put("packageName", "com.whatsapp"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1. Verified open_app -> ZERO extra settle delay, still refreshes frame and captures screenAfter.
        val verifiedRes = orchestrator.executeStep("open_app", """{"app_name":"WhatsApp"}""")
        assertTrue(verifiedRes.result.responseJson.optBoolean("ok"))
        assertEquals(0L, delays.sum())
        assertEquals(1, frameRequests)
        assertEquals("com.whatsapp", verifiedRes.result.responseJson.getJSONObject("screenAfter").getString("package"))

        // 2. Unverified open_app -> exits after first 50ms poll once foreground package changes.
        fgPkg = "com.android.launcher"
        delays.clear()
        val adaptiveOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = { ms ->
                    delays.add(ms)
                    fgPkg = "com.instagram.android"
                },
                requestImmediateFrame = { frameRequests += 1 },
            ),
            openAppHandler = { target ->
                LiveActionExecutionResult(
                    summaryLabel = "Membuka $target",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("verified", false)
                        .put("packageName", "com.instagram.android"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val unverifiedRes = adaptiveOrch.executeStep("open_app", """{"app_name":"Instagram"}""")
        assertTrue(unverifiedRes.result.responseJson.optBoolean("ok"))
        assertEquals(50L, delays.sum())
        assertEquals("com.instagram.android", unverifiedRes.result.responseJson.getJSONObject("screenAfter").getString("package"))
    }

    @Test
    fun `tap_node exits early on UI change without double dump and reports unchanged state cleanly`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val delays = mutableListOf<Long>()
        val dumpCalls = AtomicInteger(0)
        var screenText = "Before"

        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.app"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(
                testNode(text = screenText, pkg = "com.example.app", rect = Rect(10, 10, 200, 100), px = 105, py = 55),
            )
            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                screenText = "After"
                return JSONObject().put("ok", true)
            }
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                dumpCalls.incrementAndGet()
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.example.app")
                    .put("elementCount", 1)
                    .put(
                        "elements",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("text", screenText)
                                .put("px", 105)
                                .put("py", 55),
                        ),
                    )
            }
        }

        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val changedRes = orch.executeStep("tap_node", """{"index":0}""")
        assertTrue(changedRes.result.responseJson.optBoolean("ok"))
        assertTrue(changedRes.result.responseJson.optBoolean("actionEffectDetected"))
        assertEquals(50L, delays.sum())
        assertEquals("Should reuse candidate dump without calling dumpScreenElements twice", 1, dumpCalls.get())

        // No-change path waits up to tightened 180ms ceiling and truthfully sets actionEffectDetected=false.
        delays.clear()
        val staticSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.app"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(
                testNode(text = "Static", pkg = "com.example.app", rect = Rect(10, 10, 200, 100), px = 105, py = 55),
            )
            override suspend fun tapNodeByIndex(index: Int): JSONObject = JSONObject().put("ok", true)
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example.app")
                .put("elementCount", 1)
                .put(
                    "elements",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("text", "Static")
                            .put("px", 105)
                            .put("py", 55),
                    ),
                )
        }
        val staticOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { staticSvc },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val staticRes = staticOrch.executeStep("tap_node", """{"index":0}""")
        assertTrue(staticRes.result.responseJson.optBoolean("ok"))
        assertFalse(staticRes.result.responseJson.optBoolean("actionEffectDetected"))
        assertEquals(LiveToolRegistry.settleDelayFor("tap_node"), delays.sum())
        assertEquals(180L, delays.sum())
    }

    @Test
    fun `search_in_app exits early when search box and results appear instead of sleeping 1550ms`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val delays = mutableListOf<Long>()
        var submitted = false

        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.google.android.youtube"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(
                testNode(
                    text = if (submitted) "Hasil Kucing Lucu" else "",
                    desc = if (submitted) "Hasil" else "Search",
                    className = if (submitted) "android.widget.TextView" else "android.widget.EditText",
                    pkg = "com.google.android.youtube",
                    viewId = "search_edit",
                    rect = Rect(10, 10, 500, 100),
                    px = 250,
                    py = 55,
                    editable = !submitted,
                ),
            )
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.google.android.youtube")
                .put("elementCount", 1)
                .put(
                    "elements",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("text", if (submitted) "Hasil Kucing Lucu" else "")
                            .put("class", if (submitted) "android.widget.TextView" else "android.widget.EditText")
                            .put("editable", !submitted),
                    ),
                )
            override suspend fun typeTextIntoField(
                text: String,
                clearExisting: Boolean,
                pressEnter: Boolean,
                targetIndex: Int?,
            ): JSONObject {
                submitted = pressEnter
                return JSONObject().put("ok", true)
            }
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Hasil Kucing Lucu")
        }

        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = {},
            ),
            openAppHandler = {
                LiveActionExecutionResult(
                    "Membuka YouTube",
                    JSONObject().put("ok", true).put("verified", true).put("packageName", "com.google.android.youtube"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val res = orch.executeStep("search_in_app", """{"app_name":"YouTube","query":"kucing lucu","submit":true}""")
        assertTrue(res.result.responseJson.optBoolean("ok"))
        // Only the post-submit adaptive poll ran (60ms), skipping the old 720 + 380 + 450 = 1550ms sleeps.
        assertTrue("Expected total delay < 350ms, got ${delays.sum()}ms ($delays)", delays.sum() < 350L)
        assertTrue(res.result.responseJson.optString("digestText").contains("Kucing Lucu"))
    }

    @Test
    fun `UI Navigator uses adaptive settle, tighter OkHttp payload, and propagates cancellation in probe loop`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val delays = mutableListOf<Long>()
        var frameSeq = 0
        var capturedPayload: JSONObject? = null
        val stepCounter = AtomicInteger(0)

        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                capturedPayload = JSONObject(sink.readUtf8())
                val stepNum = stepCounter.incrementAndGet()
                val modelJson = if (stepNum == 1) {
                    """{"done":false,"verification":"Launcher visible","summary":"Open app","tool":"open_app","args":{"app_name":"Clock"}}"""
                } else {
                    """{"done":true,"verification":"Clock visible","summary":"Done"}"""
                }
                val body = JSONObject()
                    .put(
                        "candidates",
                        JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", modelJson))),
                            ),
                        ),
                    ).toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val rt = HarnessRuntime(
            quickClient = okHttpClient,
            streamClient = okHttpClient,
            gitHubClient = GitHubClient(okHttpClient),
            daytonaClient = DaytonaClient(okHttpClient),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )

        var fgPkg = "com.android.launcher"
        val bigElements = JSONArray().apply {
            for (i in 0 until 80) {
                put(
                    JSONObject()
                        .put("index", i)
                        .put("text", "Item dengan label sangat panjang nomor $i untuk uji pemangkasan payload")
                        .put("px", 100 + i)
                        .put("py", 200 + i),
                )
            }
        }
        val fakeSvc = object : LiveDeviceControlService() {
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean = true
            override fun getCurrentForegroundPackage(): String = fgPkg
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", fgPkg)
                .put("elementCount", 80)
                .put("elements", bigElements)
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Clock test")
        }

        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                foregroundPackageProvider = { fgPkg },
                settleDelayFn = { delays.add(it) },
                requestImmediateFrame = { frameSeq += 1 },
                latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), frameSeq.toByte()) },
                harnessRuntimeProvider = { rt },
                settingsProvider = {
                    AppSettings(
                        apiKey = "AIzaSpeedTestKey",
                        liveUiSubAgentThinkingLevel = ThinkingLevel.OFF,
                    )
                },
            ),
            openAppHandler = {
                fgPkg = "com.google.android.deskclock"
                LiveActionExecutionResult(
                    "Membuka Clock",
                    JSONObject().put("ok", true).put("verified", true).put("packageName", "com.google.android.deskclock"),
                )
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val res = orch.executeStep("delegate_ui_mission", """{"goal":"Buka aplikasi Clock","max_steps":4}""")
        assertTrue(res.result.responseJson.optBoolean("ok"))
        assertEquals(40L, delays.sum())

        val payload = requireNotNull(capturedPayload)
        val genConfig = payload.getJSONObject("generationConfig")
        assertEquals(384, genConfig.getInt("maxOutputTokens"))
        assertEquals("OFF", genConfig.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        val parts = payload.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(2, parts.length())
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))
        val sentPrompt = parts.getJSONObject(0).getString("text")
        val elementsSection = sentPrompt.substringAfter("ELEMENTS (px/py + 0..1000):\n").substringBefore("\nSTRICT JSON ONLY:")
        val parsedCompact = JSONObject(elementsSection)
        assertTrue("Expected compacted JSON <= 8200 chars, got ${elementsSection.length}", elementsSection.length <= 8_200)
        assertTrue(parsedCompact.optBoolean("elementsTruncated", false))

        // CancellationException inside post-action frame probe MUST propagate cleanly.
        var threwCancel = false
        val probeCalls = AtomicInteger(0)
        val cancelOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                foregroundPackageProvider = { "com.android.launcher" },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = {
                    val call = probeCalls.incrementAndGet()
                    if (call >= 2) throw CancellationException("abort probe")
                    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)
                },
                uiPlannerWithImage = { _, _ ->
                    Result.success("""{"done":false,"verification":"still here","summary":"tap","tool":"tap_screen","args":{"x":500,"y":500}}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        try {
            cancelOrch.executeStep("delegate_ui_mission", """{"goal":"Tap tengah","max_steps":3}""")
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue("Expected CancellationException from post-action probe to propagate", threwCancel)
    }

    @Test
    fun `cursor glide stays smooth and fast, fallback screenshot uses lighter quality, and prompt reinforces fast-path`() = runBlocking {
        // 1. Snappy continuous cursor math
        assertEquals(55L, LiveCursorMotionMath.MIN_GLIDE_DURATION_MS)
        assertEquals(145L, LiveCursorMotionMath.MAX_GLIDE_DURATION_MS)
        assertEquals(0L, LiveCursorMotionMath.computeGlideDurationMs(50f, 50f, 51f, 51f))
        val shortDur = LiveCursorMotionMath.computeGlideDurationMs(100f, 100f, 120f, 120f)
        val longDur = LiveCursorMotionMath.computeGlideDurationMs(50f, 50f, 1050f, 2200f)
        assertTrue(shortDur in 55L..80L)
        assertTrue(longDur in 120L..145L)
        assertTrue(longDur > shortDur)

        // 2. Fallback screenshot uses lighter jpegQuality = 62 through real LiveDeviceActionExecutor path
        var capturedQuality = -1
        val spySvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.app"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example.app")
                .put("elementCount", 0)
                .put("elements", JSONArray())
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "")
            override suspend fun captureScreenshotJpeg(maxEdgePx: Int, jpegQuality: Int): ByteArray {
                capturedQuality = jpegQuality
                return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9)
            }
        }
        LiveDeviceControlBridge.setService(spySvc)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val exec = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = {},
            uiPlannerWithImage = { _, _ ->
                Result.success("""{"done":true,"verification":"ok","summary":"ok"}""")
            },
        )
        exec.execute("delegate_ui_mission", """{"goal":"Cek layar","max_steps":1}""")
        assertEquals(62, capturedQuality)

        // 3. Fast-path routing prompt guidance present in both default and built instructions
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("ROUTING CEPAT"))
        val built = LivePromptCatalog.buildSystemInstruction(personaStyle = LivePersonaStyle.JARVIS_ADAM)
        assertTrue(built.contains("FAST-PATH"))
        assertTrue(built.contains("delegate_ui_mission"))
        assertTrue(built.contains("STRICT TRUTHFUL COMPLETION RULE"))
    }

    private fun testNode(
        text: String,
        desc: String = "",
        className: String = "android.widget.Button",
        pkg: String,
        viewId: String = "btn",
        rect: Rect,
        px: Int,
        py: Int,
        editable: Boolean = false,
    ): IndexedScreenNode = IndexedScreenNode(
        index = 0,
        text = text,
        desc = desc,
        hint = "",
        viewId = viewId,
        className = className,
        packageName = pkg,
        windowType = "APPLICATION",
        rect = rect,
        xNorm = 500,
        yNorm = 500,
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = true,
        longClickable = false,
        editable = editable,
        scrollable = false,
        enabled = true,
        px = px,
        py = py,
    )
}
