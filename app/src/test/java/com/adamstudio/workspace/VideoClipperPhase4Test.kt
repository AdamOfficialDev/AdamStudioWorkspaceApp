package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.isLockedReanimateShellPath
import com.adamstudio.workspace.harness.core.isReanimateShellOverrideRequested
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64

class VideoClipperPhase4Test {

    private fun remotionWorkspace(): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Clipper Phase 4 Test",
            port = 5173,
        )
        return ws
    }

    @Test
    fun remotionTemplate_includesPhase4MultiClipContractsAndRootCalculateMetadata() {
        val ws = remotionWorkspace()
        val typesTs = ws.files["src/remotion/types.ts"]?.content
        val edlTs = ws.files["src/remotion/edl.ts"]?.content
        val rootTsx = ws.files["src/remotion/Root.tsx"]?.content
        val compTsx = ws.files["src/remotion/ClipCompositor.tsx"]?.content
        assertNotNull(typesTs)
        assertNotNull(edlTs)
        assertNotNull(rootTsx)
        assertNotNull(compTsx)

        assertTrue(typesTs!!.contains("activeClipId?: string;"))
        assertTrue(typesTs.contains("useProxy?: boolean;"))

        assertTrue(edlTs!!.contains("hookReason?: string;"))
        assertTrue(edlTs.contains("captions?: WordCaptionCue[];"))
        assertTrue(edlTs.contains("export function getEdlFps("))
        assertTrue(edlTs.contains("export function hasEdlClipProxy("))
        assertTrue(edlTs.contains("export function sortEdlClipsByHook("))

        assertTrue(rootTsx!!.contains("DEFAULT_EDL"))
        assertTrue(rootTsx.contains("getActiveEdlClip"))
        assertTrue(rootTsx.contains("getEdlFps"))
        assertTrue(rootTsx.contains("getEdlTotalFrames"))
        assertTrue(rootTsx.contains("props.activeClipId"))

        assertTrue(compTsx!!.contains("clip?.captions"))
    }

    @Test
    fun appTsxAndClipSelectorPanel_supportMultiClipBatchExportAndPreservePerfInvariants() {
        val ws = remotionWorkspace()
        val appTsx = ws.files["src/App.tsx"]?.content
        val panelTsx = ws.files["src/components/ClipSelectorPanel.tsx"]?.content
        assertNotNull(appTsx)
        assertNotNull("src/components/ClipSelectorPanel.tsx must be scaffolded", panelTsx)

        // Multi-clip & batch export wiring in App.tsx
        for (token in listOf(
            "ClipSelectorPanel",
            "sortEdlClipsByHook",
            "hasEdlClipProxy",
            "rendersByClip",
            "handleStartBatchRender",
            "handleCancelRender",
            "/api/remotion-render/cancel",
            "useProxy: false",
            "raw.output ?? raw.latest",
            "raw.job ?? raw",
            "activeClipId",
        )) {
            assertTrue("App.tsx missing '$token'", appTsx!!.contains(token))
        }

        // ClipSelectorPanel controls
        for (token in listOf(
            "export const ClipSelectorPanel",
            "Kandidat Klip",
            "Proxy 480p",
            "onStartBatchRender",
            "onCancelRender",
            "onDownloadClip",
            "role=\"checkbox\"",
            "aria-checked",
            "min-h-[44px]",
        )) {
            assertTrue("ClipSelectorPanel.tsx missing '$token'", panelTsx!!.contains(token))
        }

        val unresolved = Regex("""\{\{[A-Z0-9_]+\}\}""")
        for ((label, content) in listOf("src/App.tsx" to appTsx!!, "src/components/ClipSelectorPanel.tsx" to panelTsx!!)) {
            assertFalse("$label must not have unresolved placeholders", unresolved.containsMatchIn(content))
            assertFalse("$label must not use setInterval", content.contains("setInterval"))
            assertFalse("$label must not use backdrop-blur", content.contains("backdrop-blur"))
            assertFalse("$label must not use transition-all", content.contains("transition-all"))
            assertEquals("$label must have 0 garish multi-stop gradients", 0, WorkspaceToolHelpers.countGarishMultiStopGradients(content))
        }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("verifyWorkspaceProject failed: $report", ok)
    }

    @Test
    fun mainVideo_routesEdlClipsWithoutBreakingMotionStarterOrBlurRules() {
        val ws = remotionWorkspace()
        val mainVideo = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        assertTrue(mainVideo.contains("ClipCompositor"))
        assertTrue(mainVideo.contains("DEFAULT_EDL"))
        assertTrue(mainVideo.contains("getActiveEdlClip(DEFAULT_EDL, props.activeClipId)"))
        assertTrue(mainVideo.contains("EdlClipMainVideo"))
        assertTrue(mainVideo.contains("MotionMainVideo"))
        assertTrue(mainVideo.contains("hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol"))
        assertFalse(mainVideo.contains("backdropFilter"))
        assertFalse(mainVideo.contains("feGaussianBlur"))
        assertFalse(Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(mainVideo))
    }

    @Test
    fun viteConfigAndProductionProxy_supportPerClipOutputCancelAndClipsServing() = runBlocking {
        val ws = remotionWorkspace()
        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        for (token in listOf(
            "sanitizeRenderSlug",
            "useProxy: false",
            "rendersByClip",
            "output: latest",
            "/api/remotion-render/cancel",
            "cancelRender",
            "SIGTERM",
            "urlPath.startsWith('/clips/')",
            "adam_web_preview_props.json",
        )) {
            assertTrue("vite.config.ts missing '$token'", viteConfig.contains(token))
        }

        val execCommands = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-p4-host" ->
                        """{"id":"sb-p4-host","state":"started","public":true,"autoStopInterval":0}"""
                    req.method == "GET" && path == "/api/sandbox/sb-p4-host/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/sb-p4-host"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-p4-host/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-p4-host.daytona.app","token":"tok"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        execCommands.add(cmd)
                        val txt = when {
                            cmd.contains("start-host.sh") && cmd.contains("proxy.mjs") ->
                                "__ADAM_HOST_READY__=1\n__ADAM_SUP_PID__=5150\n__ADAM_PORTS__=5173\n"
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

        val client = DaytonaClient(http)
        val status = client.deployProductionHost(
            sandboxId = "sb-p4-host",
            projectId = "proj-p4",
            files = ws.files.map { (k, v) -> k to v.content },
            port = 5173,
            alwaysOn = true,
            makePublic = true,
            startTunnel = false,
            apiKey = "k",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue("deployProductionHost failed: ${status.message}", status.ok)
        val deployCmd = execCommands.first { it.contains("proxy.mjs") }.replace("'\\''", "'")
        val regex = Regex("""printf '%s' '([A-Za-z0-9+/=]+)' \| base64 -d > ".*proxy\.mjs"""")
        val match = regex.find(deployCmd)
        assertNotNull("Expected proxy.mjs upload in deployCmd", match)
        val proxyJs = String(Base64.getDecoder().decode(match!!.groupValues[1]), StandardCharsets.UTF_8)

        for (token in listOf(
            "sanitizeRenderSlug",
            "useProxy: false",
            "rendersByClip",
            "output: latest",
            "/api/remotion-render/cancel",
            "cancelRemotionRenderJob",
            "SIGTERM",
            "cleanRel.startsWith('clips/')",
            "adam_web_preview_props.json",
        )) {
            assertTrue("proxy.mjs missing '$token'", proxyJs.contains(token))
        }

        val hasNode = try {
            ProcessBuilder("node", "--version").start().waitFor() == 0
        } catch (_: Exception) {
            false
        }
        if (hasNode) {
            val tmp = File.createTempFile("adam_proxy_", ".mjs")
            try {
                tmp.writeText(proxyJs, StandardCharsets.UTF_8)
                val proc = ProcessBuilder("node", "--check", tmp.absolutePath).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("node --check failed for proxy.mjs:\n$out", 0, proc.waitFor())
            } finally {
                tmp.delete()
            }
        }
    }

    @Test
    fun lockedShellPaths_protectClipSelectorPanelAndAllowExplicitOverride() {
        assertTrue(isLockedReanimateShellPath("src/components/ClipSelectorPanel.tsx"))
        assertTrue(isLockedReanimateShellPath("/src/components/clipselectorpanel.tsx"))
        assertTrue(isReanimateShellOverrideRequested("Edit src/components/ClipSelectorPanel.tsx untuk ubah warna kartu"))
        assertFalse(isReanimateShellOverrideRequested("Tambahkan 3 kandidat klip ke DEFAULT_EDL"))
    }

    @Test
    fun reanimatePrompt_documentsMultiClipPlayerAndBatchExport() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        for (token in listOf(
            "src/components/ClipSelectorPanel.tsx",
            "activeClipId",
            "useProxy",
            "hookReason",
            "/api/remotion-render/cancel",
            "Batch Export",
        )) {
            assertTrue("Reanimate skill missing '$token'", skill.contains(token))
        }
        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "buatkan 3 klip dari video podcast",
            workspace = remotionWorkspace(),
            githubProject = null,
        )
        assertTrue(routed.systemSection.contains("src/components/ClipSelectorPanel.tsx"))
    }
}
