package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.ui.sheets.workspace.WorkspacePreviewTab
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.mergeStreamingWorkspaceSnapshot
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class WorkspacePreviewSyncAndRemovalTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun buildMockHttpClient(): OkHttpClient {
        val sampleTinyPngB64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-sync-test" ->
                        """{"id":"sb-sync-test","state":"started","public":true,"autoStopInterval":15}"""
                    req.method == "GET" && path == "/api/sandbox/sb-sync-test/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-sync-test"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-sync-test/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-sync-test.daytona.app","token":"tok-sync-5173"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val txt = when {
                            cmd.contains("__ADAM_HOST_MODE__=") -> "__ALIVE__\n__HOST_MODE__=dev\n"
                            cmd.contains("adam-ss-runner.cjs") -> {
                                val ssJson = JSONObject()
                                    .put("ok", true)
                                    .put(
                                        "captures",
                                        JSONArray().put(
                                            JSONObject()
                                                .put("viewport", "desktop")
                                                .put("width", 1440)
                                                .put("height", 900)
                                                .put("mimeType", "image/png")
                                                .put("base64Data", sampleTinyPngB64)
                                                .put("rootTextLength", 240)
                                                .put("hasCustomScrollbar", true),
                                        ),
                                    )
                                "__ADAM_SS_START__${ssJson}__ADAM_SS_END__"
                            }
                            cmd.contains("adam-e2e-runner.cjs") -> {
                                val e2eJson = JSONObject()
                                    .put("ok", true)
                                    .put("browserRan", true)
                                    .put("viewportsTested", JSONArray().put("desktop"))
                                    .put("results", JSONArray())
                                    .put("hasCustomScrollbar", true)
                                "__ADAM_E2E_START__${e2eJson}__ADAM_E2E_END__"
                            }
                            cmd.contains("DEVALIVE=") ->
                                listOf(
                                    "NODE=v22.0.0",
                                    "NPM=10.0.0",
                                    "PY=3.11",
                                    "GIT=2.40",
                                    "LOAD=0.10 0.08 0.05",
                                    "MEM=512:8192",
                                    "DISK=15%|1.5G/10G",
                                    "DEVPID=1234",
                                    "DEVALIVE=1",
                                    "HOSTMODE=dev",
                                    "SUPALIVE=0",
                                    "SUPPID=",
                                    "HOSTRESTARTS=0",
                                    "TUNNELURL=",
                                    "TUNNELPROVIDER=",
                                    "PORTS=5173,",
                                    "FCOUNT=5",
                                    "GBRANCH=main",
                                    "GDIRTY=0",
                                ).joinToString("\n")
                            else -> "ok"
                        }
                        JSONObject().put("exitCode", 0).put("result", txt).toString()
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
    }

    private fun buildTestEngine(http: OkHttpClient): GeminiEngine = GeminiEngine(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
    )

    private fun sampleWorkspace(): VirtualWorkspace = VirtualWorkspace(
        projectId = "proj-sync-test",
        daytonaSandboxId = "sb-sync-test",
        daytonaPreviewUrl = null,
        daytonaPreviewToken = null,
        selectedPort = 5173,
        deployNonce = 0,
        files = linkedMapOf(
            "package.json" to WorkspaceFile(
                "package.json",
                """{"name":"app","scripts":{"dev":"vite","build":"vite build"},"dependencies":{"react":"^18.3.1"}}""",
                "json",
            ),
            "index.html" to WorkspaceFile("index.html", "<!doctype html><html><body><div id='root'></div></body></html>", "html"),
            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return <h1>Hello</h1>}", "tsx"),
        ),
    )

    @Test
    fun sandboxCaptureScreenshot_autoPopulatesDaytonaPreviewUrlAndStatus() = runBlocking {
        val engine = buildTestEngine(buildMockHttpClient())
        var updatedWs: VirtualWorkspace? = null
        val res = engine.executeAgentTool(
            name = "sandbox_capture_screenshot",
            args = JSONObject()
                .put("port", 5173)
                .put("viewports", JSONArray().put("desktop")),
            workspace = sampleWorkspace(),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key"),
            latestUserPrompt = "cek tampilan",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { updatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(res.ok)
        assertEquals("https://5173-sb-sync-test.daytona.app", res.json.optString("previewUrl"))
        assertEquals("https://5173-sb-sync-test.daytona.app", updatedWs?.daytonaPreviewUrl)
        assertEquals("tok-sync-5173", updatedWs?.daytonaPreviewToken)
        assertEquals(5173, updatedWs?.selectedPort)
        assertEquals(1, updatedWs?.deployNonce)
        assertEquals(true, updatedWs?.vmBacked)
        assertEquals("dev", updatedWs?.hostingMode)
    }

    @Test
    fun sandboxE2eVerify_and_sandboxServerStatus_autoPopulateDaytonaPreviewUrl() = runBlocking {
        val engine = buildTestEngine(buildMockHttpClient())
        var e2eUpdatedWs: VirtualWorkspace? = null
        val e2eRes = engine.executeAgentTool(
            name = "sandbox_e2e_verify",
            args = JSONObject()
                .put("port", 5173)
                .put("mode", "browser"),
            workspace = sampleWorkspace(),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key"),
            latestUserPrompt = "verifikasi e2e",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { e2eUpdatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(e2eRes.ok)
        assertEquals("https://5173-sb-sync-test.daytona.app", e2eRes.json.optString("previewUrl"))
        assertEquals("https://5173-sb-sync-test.daytona.app", e2eUpdatedWs?.daytonaPreviewUrl)
        assertEquals("tok-sync-5173", e2eUpdatedWs?.daytonaPreviewToken)
        assertEquals(1, e2eUpdatedWs?.deployNonce)
        assertEquals(true, e2eUpdatedWs?.vmBacked)

        var statusUpdatedWs: VirtualWorkspace? = null
        val statusRes = engine.executeAgentTool(
            name = "sandbox_server",
            args = JSONObject()
                .put("action", "status")
                .put("port", 5173),
            workspace = sampleWorkspace(),
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key"),
            latestUserPrompt = "cek status server",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { statusUpdatedWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )

        assertTrue(statusRes.ok)
        assertEquals("https://5173-sb-sync-test.daytona.app", statusRes.json.optString("previewUrl"))
        assertEquals("https://5173-sb-sync-test.daytona.app", statusUpdatedWs?.daytonaPreviewUrl)
        assertEquals("tok-sync-5173", statusUpdatedWs?.daytonaPreviewToken)
        assertEquals(1, statusUpdatedWs?.deployNonce)
        assertEquals(true, statusUpdatedWs?.vmBacked)
    }

    @Test
    fun mergeStreamingWorkspaceSnapshot_preservesDaytonaPreviewUrlGainedDuringStream() {
        val streamWs = sampleWorkspace()
        val liveWs = streamWs.copy(
            daytonaPreviewUrl = "https://5173-sb-sync-test.daytona.app",
            daytonaPreviewToken = "tok-sync-5173",
            deployNonce = 0,
            updatedAt = streamWs.updatedAt,
            vmBacked = true,
            hostingMode = "dev",
        )
        val merged = mergeStreamingWorkspaceSnapshot(streamWs, liveWs)
        assertEquals("https://5173-sb-sync-test.daytona.app", merged?.daytonaPreviewUrl)
        assertEquals("tok-sync-5173", merged?.daytonaPreviewToken)
        assertEquals(true, merged?.vmBacked)
    }

    @Test
    fun workspacePreviewTab_omitsLocalPreviewUiCompletely() {
        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspacePreviewTab(
                    workspace = sampleWorkspace(),
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = 5173,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onFetchDevLogsAndOpenTerminal = {},
                    onOpenVmTab = {},
                    onCloseSheet = {},
                    onFixWithAi = { _, _ -> },
                )
            }
        }

        composeTestRule.onNodeWithText("Daytona VM Preview Belum Aktif").assertIsDisplayed()
        composeTestRule.onNodeWithTag("workspace_run_daytona_empty_cta").assertIsDisplayed()
        composeTestRule.onNodeWithTag("workspace_local_preview_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("workspace_local_preview_chip").assertDoesNotExist()
    }
}
