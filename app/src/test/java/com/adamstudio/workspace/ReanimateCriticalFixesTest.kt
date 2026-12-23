package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GEMINI_RELAY_PROXY_THRESHOLD_BYTES
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildRemotionDownloadServerScript
import com.adamstudio.workspace.data.remote.buildRemotionParallelRangeClient
import com.adamstudio.workspace.data.remote.buildRemotionPreviewDownloadRequest
import com.adamstudio.workspace.data.remote.computeByteRanges
import com.adamstudio.workspace.data.remote.computeParallelRangeWorkers
import com.adamstudio.workspace.data.remote.downloadRemotionFileDirect
import com.adamstudio.workspace.data.remote.parseClipCutOutput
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

    @Test
    fun renderRemotionScriptUsesCheckpointResumeMvHardlinkAndPassesBashSyntax() {
        val capturedCommands = CopyOnWriteArrayList<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-ckpt") -> """{"id":"sb-ckpt","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=remp:1001"
                            cmd.contains("__ADAM_DONE__") ->
                                "__ADAM_DONE__=0\n__ADAM_TOTAL__=32\n__ADAM_OFFSET__=32\n__ADAM_LOG_DELTA__\n" +
                                    "__ADAM_REMOTION_META__={\"fileName\":\"long.mp4\",\"sizeBytes\":2048}\n"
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
            projectTitle = "Checkpoint Test",
            port = 5173,
        )
        val syncedWs = ws.copy(daytonaSandboxId = "sb-ckpt", vmBacked = true, files = emptyMap())
        val result = runBlocking {
            DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                workspace = syncedWs,
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                scale = 1.0,
                outputFileName = "long.mp4",
                frameRange = "0-2299",
                propsJson = JSONObject().put("activeClipId", "clip-long"),
                apiKey = "dt_mock",
            )
        }
        assertTrue(result.ok)
        assertEquals("public/renders/long.mp4", result.outputPath)
        val launchCmd = capturedCommands.first { it.contains("CKPT_DIR=") }
        assertTrue("Must use CHUNK_SIZE=300", launchCmd.contains("CHUNK_SIZE=300"))
        assertTrue("Must support 150-frame sub-chunk split", launchCmd.contains("SUB_CHUNK_SIZE=150"))
        assertTrue("Must store checkpoints in out/.adam_ckpt", launchCmd.contains("out/.adam_ckpt"))
        assertTrue("Must write per-chunk .done markers atomically", launchCmd.contains("DONE_MARKER.tmp"))
        assertTrue("Must prune stale sibling checkpoints", launchCmd.contains("_old_ckpt"))
        assertTrue("Must cache audio track with audio.done marker", launchCmd.contains("audio.done"))
        assertTrue("Must check free disk space", launchCmd.contains("df -Pm ."))
        val normalizedCmd = launchCmd.replace("\\\"", "\"")
        assertTrue("Must move output instead of copying duplicate", normalizedCmd.contains("mv -f \"out/\$OUT_FILE\" \"public/renders/\$OUT_FILE\""))
        assertFalse("Must not copy duplicate out/ to public/renders/", normalizedCmd.contains("cp -f \"out/\$OUT_FILE\" \"public/renders/\$OUT_FILE\""))
        assertTrue("Must hardlink dist/renders output", normalizedCmd.contains("fs.linkSync(pubFile, distOut)"))
        assertFalse("Must never fall back to full 0..END single pass on chunk failure", normalizedCmd.contains("fallback to single pass"))
        assertTrue("Must exit non-zero leaving completed chunks intact on failure", normalizedCmd.contains("tetap tersimpan di \${CKPT_DIR} untuk resume"))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(launchCmd) }
            val err = proc.inputStream.bufferedReader().readText()
            assertEquals("renderScript failed bash -n: $err", 0, proc.waitFor())
        }
    }

    @Test
    fun compositorMovesFilterOffOuterLayerAndViteMovesOutput() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Filter Opt Test",
            port = 5173,
        )
        val comp = ws.files["src/remotion/ClipCompositor.tsx"]?.content.orEmpty()
        assertFalse(
            "Outer AbsoluteFill must not apply full-viewport CSS filter: colorGradeFilter",
            comp.contains("transformOrigin: 'center center',\n          filter: colorGradeFilter"),
        )
        assertTrue(
            "OffthreadVideo should only apply CSS filter when combinedVideoFilter is defined",
            comp.contains("...(combinedVideoFilter ? { filter: combinedVideoFilter } : {})"),
        )

        val edl = ws.files["src/remotion/edl.ts"]?.content.orEmpty()
        assertTrue("EdlColorGrade must expose baked flag", edl.contains("baked?: boolean;"))
        assertTrue("resolveColorGradeFilter must skip baked grades", edl.contains("if (!grade || grade.baked) return undefined;"))

        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        assertTrue("vite.config.ts must move outFile to pubFile", viteConfig.contains("fs.renameSync(outFile, pubFile)"))
        assertTrue("vite.config.ts must hardlink dist/renders", viteConfig.contains("fs.linkSync(pubFile, distOut)"))
    }

    @Test
    fun cutClipSupportsFastSeekAndFfmpegColorGradeBaking() {
        val b64 = java.util.Base64.getEncoder()
        val scriptGraded = buildClipCutNormalizeScript(
            remotePathB64 = b64.encodeToString("/home/daytona/.adam-media/pod.mp4".toByteArray()),
            outputRelPathB64 = b64.encodeToString("public/clips/clip_01.mp4".toByteArray()),
            proxyRelPathB64 = null,
            segmentsJsonB64 = b64.encodeToString("""[{"startSec":120.0,"endSec":180.0}]""".toByteArray()),
            colorContrast = 1.12,
            colorSaturate = 1.18,
            colorBrightness = 1.05,
        )
        assertTrue("Must emit FFmpeg eq filter when color grade provided", scriptGraded.contains("eq=contrast=1.12:saturation=1.18:brightness=0.05"))
        assertTrue("Must compute fast seek start/duration", scriptGraded.contains("seek_start = round(max(0.0, min_s - 1.0), 3)"))
        assertTrue("Must pass -ss/-t before -i", scriptGraded.contains("cmd += ['-ss', f'{seek_start:.3f}', '-t', f'{seek_dur:.3f}']"))
        assertTrue("Must report colorGradeBaked in JSON", scriptGraded.contains("'colorGradeBaked': bool(eq_filter or vpreset_filter or look_filter or lut_applied)"))

        val scriptNeutral = buildClipCutNormalizeScript(
            remotePathB64 = b64.encodeToString("/home/daytona/.adam-media/pod.mp4".toByteArray()),
            outputRelPathB64 = b64.encodeToString("public/clips/clip_01.mp4".toByteArray()),
            proxyRelPathB64 = null,
            segmentsJsonB64 = b64.encodeToString("""[{"startSec":0.0,"endSec":30.0}]""".toByteArray()),
        )
        assertTrue("Neutral cut_clip must export empty ADAM_EQ_FILTER", scriptNeutral.contains("export ADAM_EQ_FILTER=''"))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(scriptGraded) }
            val err = proc.inputStream.bufferedReader().readText()
            assertEquals("cut_clip script failed bash -n: $err", 0, proc.waitFor())
        }

        val parsed = parseClipCutOutput(
            "__ADAM_CLIP_START__\n" +
                """{"outputRelPath":"public/clips/clip_01.mp4","outputSizeBytes":123456,"durationSec":60.0,"width":1080,"height":1920,"fps":30,"hasAudio":true,"colorGradeBaked":true}""" +
                "\n__ADAM_CLIP_END__",
        ).getOrThrow()
        assertTrue(parsed.colorGradeBaked)
    }

    @Test
    fun previewDownloadRequestIncludesSkipWarningHeaderAndParallelRangeWorksByteForByte() {
        val req = buildRemotionPreviewDownloadRequest(
            previewUrl = "https://5173-sb-demo.proxy.daytona.works/",
            previewToken = "tok_123",
            finalFileName = "adam studio showcase.mp4",
        )
        assertEquals("true", req.header("x-daytona-skip-preview-warning"))
        assertEquals("tok_123", req.header("x-daytona-preview-token"))
        assertEquals("identity", req.header("Accept-Encoding"))
        assertTrue(req.url.encodedPath.endsWith("/renders/adam%20studio%20showcase.mp4"))
        assertEquals("tok_123", req.url.queryParameter("token"))

        assertEquals(1, computeParallelRangeWorkers(1_500_000L))
        assertEquals(4, computeParallelRangeWorkers(2_500_000L))
        assertEquals(6, computeParallelRangeWorkers(6_000_000L))

        val payload = ByteArray(4_200_000) { idx -> (idx * 31 % 251).toByte() }
        val seenRangeHeaders = CopyOnWriteArrayList<String>()
        val seenSkipHeaders = CopyOnWriteArrayList<String>()
        val hitToolbox = java.util.concurrent.atomic.AtomicBoolean(false)
        val hitExec = java.util.concurrent.atomic.AtomicBoolean(false)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val r = chain.request()
                val path = r.url.encodedPath
                if (path.contains("/files/download") || path.contains("/toolbox-proxy-url")) {
                    hitToolbox.set(true)
                }
                if (path.contains("/process/execute")) {
                    hitExec.set(true)
                }
                if (path.endsWith("/renders/showcase.mp4")) {
                    seenSkipHeaders.add(r.header("x-daytona-skip-preview-warning").orEmpty())
                    val rangeHdr = r.header("Range")
                    if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                        seenRangeHeaders.add(rangeHdr)
                        val parts = rangeHdr.removePrefix("bytes=").split("-")
                        val start = parts[0].toInt()
                        val end = parts[1].toInt().coerceAtMost(payload.lastIndex)
                        val slice = payload.copyOfRange(start, end + 1)
                        return@addInterceptor Response.Builder()
                            .request(r)
                            .protocol(Protocol.HTTP_1_1)
                            .code(206)
                            .message("Partial Content")
                            .header("Accept-Ranges", "bytes")
                            .header("Content-Range", "bytes $start-$end/${payload.size}")
                            .body(slice.toResponseBody("video/mp4".toMediaType()))
                            .build()
                    }
                    return@addInterceptor Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
                Response.Builder()
                    .request(r)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val outFile = kotlin.io.path.createTempFile("adam_dl_test_", ".mp4").toFile()
        try {
            val res = runBlocking {
                DaytonaClient(mockHttp).downloadRemotionFileDirect(
                    sandboxId = "sb-dl",
                    toolboxBaseUrl = "https://toolbox.local",
                    vmRelPath = "public/renders/showcase.mp4",
                    totalBytes = payload.size.toLong(),
                    targetFile = outFile,
                    apiKey = "dt_mock",
                    apiUrl = "https://api.daytona.local",
                    previewUrl = "https://5173-sb-dl.proxy.daytona.works",
                    previewToken = "tok_abc",
                    finalFileName = "showcase.mp4",
                    onProgress = { _, _, _ -> },
                )
            }
            assertTrue("Expected parallel range download ok=true: $res", res.ok)
            assertTrue("Expected usedParallelRange=true", res.usedParallelRange)
            assertEquals("preview 6x", res.sourceLabel)
            assertFalse("Must not fall back to toolbox when preview 206 succeeds", hitToolbox.get())
            assertFalse("Must not waste exec roundtrip for homeDir when preview 206 succeeds", hitExec.get())
            assertTrue("All preview requests must send x-daytona-skip-preview-warning=true", seenSkipHeaders.all { it == "true" })
            assertEquals("Expected probe + 6 parallel range requests", 7, seenRangeHeaders.size)
            assertTrue("Downloaded bytes must match payload exactly", payload.contentEquals(outFile.readBytes()))
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun downloadFallbackPreservesPreviewFailureReasonAndViteDevServesRanges() {
        val payload = ByteArray(2_200_000) { idx -> (idx % 127).toByte() }
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val r = chain.request()
                val path = r.url.encodedPath
                when {
                    path.endsWith("/renders/vid.mp4") -> Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("<html>warning</html>".toResponseBody("text/html".toMediaType()))
                        .build()
                    path.contains("/files/download") -> Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"exitCode":0,"result":"__ADAM_HOME__/home/daytona__ADAM_HOME__"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val outFile = kotlin.io.path.createTempFile("adam_dl_fb_", ".mp4").toFile()
        try {
            val res = runBlocking {
                DaytonaClient(mockHttp).downloadRemotionFileDirect(
                    sandboxId = "sb-fb",
                    toolboxBaseUrl = "https://toolbox.local",
                    vmRelPath = "public/renders/vid.mp4",
                    totalBytes = payload.size.toLong(),
                    targetFile = outFile,
                    apiKey = "dt_mock",
                    apiUrl = "https://api.daytona.local",
                    previewUrl = "https://5173-sb-fb.proxy.daytona.works",
                    previewToken = "tok",
                    finalFileName = "vid.mp4",
                    onProgress = { _, _, _ -> },
                )
            }
            assertTrue(res.ok)
            assertFalse(res.usedParallelRange)
            assertEquals("toolbox#0 1x", res.sourceLabel)
            assertTrue("Must record preview range failure reason: ${res.errorSummary}", res.errorSummary.contains("preview(range Content-Type=text/html"))
            assertTrue("Must record preview single failure reason: ${res.errorSummary}", res.errorSummary.contains("preview: Content-Type=text/html"))
        } finally {
            outFile.delete()
        }

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Vite Range Dev",
            port = 5173,
        )
        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        assertFalse("configureServer must serve /renders/ and /clips/ with Range support", viteConfig.contains("attachApi(server.middlewares, false)"))
        assertTrue(viteConfig.contains("configureServer(server) {\n      attachApi(server.middlewares, true);"))
    }

    @Test
    fun parallelRangeClientRaisesHostLimitAndDownloadServerScriptPassesSyntaxChecks() {
        val base = OkHttpClient.Builder().build()
        val parallel = buildRemotionParallelRangeClient(base)
        assertEquals(listOf(Protocol.HTTP_1_1), parallel.protocols)
        assertTrue("Expected dedicated dispatcher maxRequestsPerHost >= 8", parallel.dispatcher.maxRequestsPerHost >= 8)
        assertTrue("Expected dedicated dispatcher maxRequests >= 16", parallel.dispatcher.maxRequests >= 16)
        assertEquals("Base OkHttpClient dispatcher must not be mutated", 5, base.dispatcher.maxRequestsPerHost)

        val script = buildRemotionDownloadServerScript(
            preferredPort = 5173,
            finalFileName = "showcase.mp4",
            requireRangeSupport = true,
        )
        assertTrue(script.contains("__ADAM_DL_PORT__="))
        assertTrue(script.contains("__ADAM_DL_PID__="))

        val bashCheck = ProcessBuilder("bash", "-n")
            .redirectErrorStream(true)
            .start()
        bashCheck.outputStream.use { it.write(script.toByteArray()) }
        val bashOut = bashCheck.inputStream.bufferedReader().readText()
        assertEquals("bash -n failed for download server script:\n$bashOut", 0, bashCheck.waitFor())

        val b64Match = Regex("""printf '%s' '([A-Za-z0-9+/=]+)' \| base64 -d""").find(script)
        assertTrue("Expected base64-encoded Node download server", b64Match != null)
        val nodeJs = String(java.util.Base64.getDecoder().decode(b64Match!!.groupValues[1]), Charsets.UTF_8)
        assertTrue(nodeJs.contains("Accept-Ranges"))
        assertTrue(nodeJs.contains("writeHead(206"))

        val nodeCheckBin = listOf("node", "/usr/local/bin/node", "/usr/bin/node")
            .firstOrNull { cand ->
                runCatching { ProcessBuilder(cand, "--version").start().waitFor() == 0 }.getOrDefault(false)
            }
        if (nodeCheckBin != null) {
            val tmpJs = kotlin.io.path.createTempFile("adam_dl_srv_", ".cjs").toFile()
            try {
                tmpJs.writeText(nodeJs)
                val nodeProc = ProcessBuilder(nodeCheckBin, "--check", tmpJs.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val nodeOut = nodeProc.inputStream.bufferedReader().readText()
                assertEquals("node --check failed:\n$nodeOut", 0, nodeProc.waitFor())
            } finally {
                tmpJs.delete()
            }
        }
    }

    @Test
    fun edlClipModeHidesMotionOnlyControlsAndExcludesThemFromDirtyPropsCheck() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "EDL UI Contract Test",
            port = 5173,
        )
        val appTsx = ws.files["src/App.tsx"]?.content.orEmpty()
        assertTrue(
            "serializeComparableProps must support edlClipMode filtering",
            appTsx.contains("edlClipMode = false"),
        )
        assertTrue(
            "Active EDL clip dirty check must pass edlClipMode = true",
            appTsx.contains("serializeComparableProps(inputProps, true) !== serializeComparableProps(activeRenderMeta.renderedProps, true)"),
        )
        assertTrue(
            "Motion-only Waveform toggle and text inputs must be gated behind !hasEdlClips",
            appTsx.contains("{!hasEdlClips && (") && appTsx.contains("Kontrol Audio & Subtitle"),
        )
    }

    @Test
    fun delegateSubAgentPropagatesAllowReanimateShellOverrideToWorker() {
        val subOrchestratorSrc = File("src/main/java/com/adamstudio/workspace/harness/subagent/SubAgentOrchestrator.kt").readText()
        assertTrue(
            "DelegateSubAgentTool must forward allowReanimateShellOverride to runIsolatedSubAgent",
            subOrchestratorSrc.contains("allowReanimateShellOverride = ctx.allowReanimateShellOverride"),
        )

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "SubAgent Override Test",
            port = 5173,
        )
        val round = java.util.concurrent.atomic.AtomicInteger(0)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val idx = round.incrementAndGet()
                val sse = if (idx == 1) {
                    val fnPayload = JSONObject().put(
                        "candidates",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put(
                                    "parts",
                                    org.json.JSONArray().put(
                                        JSONObject().put(
                                            "functionCall",
                                            JSONObject()
                                                .put("name", "workspace_write_file")
                                                .put(
                                                    "args",
                                                    JSONObject()
                                                        .put("path", "src/App.tsx")
                                                        .put("content", "export default function App() { return <div>Edited</div>; }"),
                                                ),
                                        ),
                                    ),
                                ),
                            ).put("finishReason", "STOP"),
                        ),
                    )
                    "data: $fnPayload\n\n"
                } else {
                    val textPayload = JSONObject().put(
                        "candidates",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put(
                                    "parts",
                                    org.json.JSONArray().put(JSONObject().put("text", "Selesai memperbarui src/App.tsx.")),
                                ),
                            ).put("finishReason", "STOP"),
                        ),
                    )
                    "data: $textPayload\n\n"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = ConcurrentHashMap.newKeySet<Call>(),
        )
        var updatedWs = ws
        val res = runBlocking {
            com.adamstudio.workspace.harness.subagent.DelegateSubAgentTool.execute(
                toolName = "delegate_subagent",
                args = JSONObject()
                    .put("role", "worker_implementer")
                    .put("goal", "Ubah tampilan web player di src/App.tsx")
                    .put("scopePaths", org.json.JSONArray().put("src/App.tsx"))
                    .put("maxRounds", 3),
                ctx = HarnessToolContext(
                    runtime = runtime,
                    workspace = ws,
                    githubProject = null,
                    attachmentFiles = emptyMap(),
                    settings = AppSettings(apiKey = "AIzaMockTestKey12345"),
                    latestUserPrompt = "Edit src/App.tsx untuk menambah tombol custom",
                    isResumeTurn = false,
                    explicitResetRequested = false,
                    qaComparisonGroupOverride = null,
                    preferredModel = "gemini-2.5-pro",
                    builderMode = BuilderMode.REANIMATE,
                    allowReanimateShellOverride = true,
                    onWorkspaceUpdate = { updatedWs = it },
                ),
            )
        }
        assertTrue("Expected sub-agent with allowReanimateShellOverride=true to succeed: ${res.json}", res.ok)
        assertTrue(
            "Worker must be allowed to update src/App.tsx when shell override is requested",
            updatedWs.files["src/App.tsx"]?.content.orEmpty().contains("Edited"),
        )
    }
}
