package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GEMINI_RELAY_PROXY_THRESHOLD_BYTES
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.computeByteRanges
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.isReanimateShellOverrideRequested
import com.adamstudio.workspace.harness.subagent.GeminiSubAgentRunner
import com.adamstudio.workspace.harness.tools.WorkspaceWriteFilesTool
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class ReanimateCriticalFixesTest {

    @Test
    fun shellOverrideRegexRejectsNegationsAndBareFilenameMentions() {
        // Must NOT unlock on bare mentions or negated clauses
        assertFalse(isReanimateShellOverrideRequested("Jangan ubah src/App.tsx, fokus edit video aja"))
        assertFalse(isReanimateShellOverrideRequested("Kenapa src/App.tsx error saat build?"))
        assertFalse(isReanimateShellOverrideRequested("Tanpa edit src/components/ClipSelectorPanel.tsx ya"))
        assertFalse(isReanimateShellOverrideRequested("Cek src/index.css jangan diubah"))
        assertFalse(isReanimateShellOverrideRequested("Do not edit src/App.tsx"))
        assertFalse(isReanimateShellOverrideRequested("Dilarang mengubah web player"))

        // Must STILL unlock on explicit positive edit intent
        assertTrue(isReanimateShellOverrideRequested("Edit src/App.tsx dan tambahkan preset baru"))
        assertTrue(isReanimateShellOverrideRequested("Ubah tampilan web player agar tombol lebih besar"))
        assertTrue(isReanimateShellOverrideRequested("Perbaiki bug di src/components/ClipSelectorPanel.tsx"))
        assertTrue(isReanimateShellOverrideRequested("Update index.css untuk kontras teks"))
    }

    @Test
    fun lockedShellCheckIsCaseInsensitiveInMutationTool() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Lock Case Test",
            port = 5173,
        )
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            gitHubClient = GitHubClient(OkHttpClient()),
            daytonaClient = DaytonaClient(OkHttpClient()),
            streamClient = OkHttpClient(),
            quickClient = OkHttpClient(),
            activeCalls = ConcurrentHashMap.newKeySet<Call>(),
        )
        val ctx = HarnessToolContext(
            runtime = runtime,
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(),
            latestUserPrompt = "Jangan ubah src/App.tsx, fokus video",
            isResumeTurn = false,
            explicitResetRequested = false,
            qaComparisonGroupOverride = null,
            preferredModel = "gemini-2.5-pro",
            builderMode = BuilderMode.REANIMATE,
            allowReanimateShellOverride = isReanimateShellOverrideRequested("Jangan ubah src/App.tsx, fokus video"),
            onWorkspaceUpdate = {},
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        val args = JSONObject()
            .put("path", "src/app.tsx")
            .put("content", "export default function App() { return null; }")
        val res = runBlocking { WorkspaceWriteFilesTool.execute("workspace_write_file", args, ctx) }
        assertFalse("Lowercase src/app.tsx must be blocked by locked shell guard", res.ok)
        assertTrue(res.json.optBoolean("lockedShellBlocked", false))
    }

    @Test
    fun computeByteRangesCoversTotalBytesWithoutGapsOrOverlaps() {
        val total = 10_000_003L
        val ranges = computeByteRanges(total, 4)
        assertEquals(4, ranges.size)
        assertEquals(0L, ranges.first().first)
        assertEquals(total - 1L, ranges.last().last)
        for (i in 1 until ranges.size) {
            assertEquals("Ranges must be strictly contiguous", ranges[i - 1].last + 1L, ranges[i].first)
        }
        val summed = ranges.sumOf { (it.last - it.first) + 1L }
        assertEquals(total, summed)
        assertTrue(computeByteRanges(0L, 4).isEmpty())
    }

    @Test
    fun relayProxyThresholdSkipsCpuTranscodeForMediumClips() {
        assertTrue(
            "Proxy threshold should be >= 64 MB to avoid unnecessary CPU FFmpeg transcoding on normal clips",
            GEMINI_RELAY_PROXY_THRESHOLD_BYTES >= 64_000_000L,
        )
    }

    @Test
    fun renderRemotionCommandMergesRendersByClipCapturesBundleLogAndUsesUniqueTempProps() {
        val capturedCommands = CopyOnWriteArrayList<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-rem-fix") -> """{"id":"sb-rem-fix","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=remp:999"
                            cmd.contains("__ADAM_DONE__") ->
                                "__ADAM_DONE__=0\n__ADAM_TOTAL__=32\n__ADAM_OFFSET__=32\n__ADAM_LOG_DELTA__\n" +
                                    "__ADAM_REMOTION_META__={\"fileName\":\"clip-1.mp4\",\"sizeBytes\":1024}\n"
                            else -> ""
                        }
                        JSONObject().put("exitCode", 0).put("result", res).toString()
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Merge Latest Test",
            port = 5173,
        )
        val syncedWs = ws.copy(daytonaSandboxId = "sb-rem-fix", vmBacked = true, files = emptyMap())
        val result = runBlocking {
            DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                workspace = syncedWs,
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                scale = 1.0,
                propsJson = JSONObject().put("activeClipId", "clip-1"),
                apiKey = "dt_mock",
            )
        }
        assertTrue(result.ok)
        val launchCmd = capturedCommands.first { it.contains("npx remotion") }
        assertTrue("Must preserve existing rendersByClip in latest.json", launchCmd.contains("existingByClip"))
        assertTrue("Must use PID-scoped temp props file", launchCmd.contains("adam_remotion_props_"))
        assertFalse("Must not use fixed global temp props path", launchCmd.contains("PROPS_FILE=\"/tmp/adam_remotion_props.json\""))
        assertTrue("Must capture bundle error log instead of discarding to /dev/null", launchCmd.contains("BUNDLE_LOG"))
    }

    @Test
    fun scaffoldedViteConfigAndRemotionTemplatesIncludeReliabilityFixes() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Hardened Remotion",
            port = 5173,
        )
        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        assertTrue("vite.config.ts must validate .adam-hash before reusing bundle", viteConfig.contains(".adam-hash"))
        assertTrue("vite.config.ts must compute source hash", viteConfig.contains("computeRemotionSourceHash"))
        assertTrue("vite.config.ts must cap concurrency safely", viteConfig.contains("--concurrency="))
        assertTrue("vite.config.ts must spawn detached for group kill", viteConfig.contains("detached: process.platform !== 'win32'"))
        assertTrue("vite.config.ts must kill process group on cancel", viteConfig.contains("process.kill(-pid, 'SIGTERM')"))

        val cta = ws.files["src/remotion/scenes/CtaScene.tsx"]?.content.orEmpty()
        assertTrue("CtaScene must animate to actual composition fps", cta.contains("Math.max(1, fps)"))
        assertFalse("CtaScene must not hardcode 60 FPS counter target", cta.contains("[0, 28], [0, 60]"))

        val overlays = ws.files["src/remotion/GenreOverlays.tsx"]?.content.orEmpty()
        assertTrue("GenreOverlays remote Lottie fetch must use AbortController", overlays.contains("new AbortController()"))
        assertTrue("GenreOverlays remote Lottie fetch must enforce timeout", overlays.contains("controller.abort()"))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Scaffolded Remotion workspace must pass strictSolidRemotion verify: $report", ok)
    }

    @Test
    fun subAgentPromptMatchesLockedShellAndSolidFirstRules() {
        val workerPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "worker_implementer",
            cleanScope = listOf("src/remotion"),
            builderMode = BuilderMode.REANIMATE,
        )
        assertTrue(workerPrompt.contains("ClipSelectorPanel.tsx"))
        assertTrue(workerPrompt.contains("vite.config.ts"))
        assertTrue(workerPrompt.contains("solid-first"))
        assertFalse(workerPrompt.contains("pakai gradien maksimal 2 warna harmonis"))
    }

    @Test
    fun crossAgentPointerFilesReferenceRootAgentsMd() {
        listOf(
            "../CLAUDE.md",
            "../GEMINI.md",
            "../.github/copilot-instructions.md",
            "../.cursor/rules/agents.mdc",
        ).forEach { rel ->
            val f = File(rel)
            assertTrue("Expected pointer file $rel to exist", f.exists())
            assertTrue("$rel must reference AGENTS.md", f.readText().contains("AGENTS.md"))
        }
    }
}
