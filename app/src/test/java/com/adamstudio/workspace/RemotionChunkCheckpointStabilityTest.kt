package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.canonicalizeJsonForCheckpoint
import com.adamstudio.workspace.data.remote.countCompletedChunksInLog
import com.adamstudio.workspace.data.remote.downloadRemotionFileDirect
import com.adamstudio.workspace.data.remote.parseExplicitCompositionFrames
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.data.model.WorkspaceFile
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class RemotionChunkCheckpointStabilityTest {

    @Test
    fun canonicalizeJsonForCheckpoint_ignoresKeyInsertionOrder() {
        val a = JSONObject()
            .put("title", "Podcast 9:16")
            .put("nested", JSONObject().put("z", 1).put("a", "ok"))
            .put("arr", JSONArray().put(JSONObject().put("b", 2).put("a", 1)))
        val b = JSONObject()
            .put("arr", JSONArray().put(JSONObject().put("a", 1).put("b", 2)))
            .put("nested", JSONObject().put("a", "ok").put("z", 1))
            .put("title", "Podcast 9:16")
        assertEquals(canonicalizeJsonForCheckpoint(a), canonicalizeJsonForCheckpoint(b))
    }

    @Test
    fun countCompletedChunksInLog_tracksResumedAndStartedProgress() {
        assertEquals(0, countCompletedChunksInLog("Chunk 1/10 (frames 0-299)..."))
        assertEquals(2, countCompletedChunksInLog("Chunk 1/10 (frames 0-299)...\nChunk 2/10 (frames 300-599)...\nChunk 3/10 (frames 600-899)..."))
        assertEquals(4, countCompletedChunksInLog("Chunk 4/10 (frames 900-1199) resumed from checkpoint."))
    }

    @Test
    fun renderRemotionVideoInSandbox_usesStableHashSwangleDetectionFallbackAndConcurrencyOne() {
        val capturedCommands = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = if (req.body != null) {
                    okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
                } else {
                    ""
                }
                val json = when {
                    path.endsWith("/process/execute") -> {
                        val cmd = runCatching { JSONObject(bodyStr).optString("command") }.getOrDefault("")
                        capturedCommands.add(cmd)
                        val out = if (cmd.contains("CKPT_DIR=")) {
                            """__ADAM_REMOTION_META__={"fileName":"podcast.mp4","sizeBytes":2048,"compositionId":"MainVideo","codec":"h264","renderType":"video","mimeType":"video/mp4"}"""
                        } else {
                            "OK"
                        }
                        JSONObject().put("exitCode", 0).put("result", out).toString()
                    }
                    path.contains("/sandbox/") -> JSONObject()
                        .put("id", "sb-stab")
                        .put("state", "started")
                        .put("toolboxProxyUrl", "https://tb.local")
                        .toString()
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Podcast Stability Test",
            port = 5173,
        )
        val syncedWs = ws.copy(daytonaSandboxId = "sb-stab", vmBacked = true, files = emptyMap())
        val result = runBlocking {
            DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                workspace = syncedWs,
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                scale = 1.0,
                outputFileName = "podcast.mp4",
                propsJson = JSONObject().put("b", 2).put("a", 1),
                apiKey = "dt_mock",
            )
        }
        assertTrue(result.ok)
        val launchCmd = capturedCommands.first { it.contains("CKPT_DIR=") }
        val normalizedCmd = launchCmd.replace("'\\''", "'").replace("\\\"", "\"")
        assertTrue("Large media hash must use head/tail sampling instead of mtimeMs", normalizedCmd.contains("hashLargeFile"))
        assertFalse("Large media hash must not depend on mtimeMs", normalizedCmd.contains("st.mtimeMs"))
        assertTrue("selectComposition must pass swangle chromiumOptions", normalizedCmd.contains("gl: 'swangle'"))
        assertTrue("selectComposition must enable multi-process on Linux", normalizedCmd.contains("enableMultiProcessOnLinux: true"))
        assertTrue("Must pass Kotlin fallback duration into script", normalizedCmd.contains("FALLBACK_COMP_FRAMES="))
        assertTrue("Must log when chunking is active", normalizedCmd.contains("Chunking ACTIVE:"))
        assertTrue("Must log when chunking is skipped", normalizedCmd.contains("WARNING: Chunking SKIPPED"))
        assertTrue("Must keep up to 2 recent sibling checkpoints unless disk is low", normalizedCmd.contains("_KEEP_SIBLINGS=2"))
        assertFalse("CKPT_KEY must not include OUT_FILE", normalizedCmd.contains("\"\$SRC_HASH\" \"\$COMP_ID\" \"\$OUT_FILE\""))
        assertFalse("CKPT_KEY must not use quoted ls output", normalizedCmd.contains("for _old_ckpt in \"\$(ls -1dt"))
        assertTrue("selectComposition must surface errors via DETECT_ERR", normalizedCmd.contains("DETECT_ERR="))
        assertTrue("selectComposition must hoist fs before catch handler", normalizedCmd.indexOf("const fs = require('fs');") < normalizedCmd.indexOf("(async () => {"))
        assertFalse("remotion compositions fallback must not pass --quiet", normalizedCmd.contains("remotion compositions \"\$RENDER_SRC\" \$PROPS_ARG \$_COMMON_FLAGS --quiet"))
        assertTrue("Chunk render must check ALL_CHUNKS_HAVE_AUDIO via ffprobe", normalizedCmd.contains("ALL_CHUNKS_HAVE_AUDIO=") && normalizedCmd.contains("ffprobe"))
        assertTrue(
            "Chunk render must prefer single continuous audio pass before embedded fallback",
            normalizedCmd.contains("Rendering single continuous audio pass to avoid chunk AAC drift...") &&
                normalizedCmd.contains("-map 0:v:0 -map 1:a:0 -c:v copy -c:a copy -shortest") &&
                normalizedCmd.contains("WARNING: Continuous audio pass failed; falling back to embedded per-chunk audio"),
        )
        assertTrue("Fallback embedded chunk mux must re-encode audio track cleanly with AAC 192k", normalizedCmd.contains("-c:v copy -c:a aac -b:a 192k"))
        val chunkRenderLine = normalizedCmd.lineSequence().firstOrNull { it.contains("npx remotion render") && it.contains("SEG_FILE") }.orEmpty()
        assertTrue("Expected chunk render command line in script", chunkRenderLine.isNotEmpty())
        assertFalse("Chunk render must not hardcode --muted when muted=false", chunkRenderLine.contains("--muted"))
        assertTrue("Legacy audio.done fallback must remain for old muted checkpoints", normalizedCmd.contains("audio.done"))
        val remotionOpsSrc = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
        val remotionOpsText = remotionOpsSrc.readText(StandardCharsets.UTF_8)
        assertTrue("Notification badge must switch to Audio/Mux during mux phase", remotionOpsText.contains("Audio/Mux"))
    }

    @Test
    fun parseExplicitCompositionFrames_doesNotFake180ForDynamicCalculateMetadata() {
        val dynamicRoot = mapOf(
            "src/remotion/Root.tsx" to WorkspaceFile(
                path = "src/remotion/Root.tsx",
                content = """<Composition id="MainVideo" component={MainVideo} durationInFrames={TOTAL_VIDEO_FRAMES} fps={30} width={1080} height={1920} />""",
                language = "tsx",
            ),
        )
        val staticRoot = mapOf(
            "src/remotion/Root.tsx" to WorkspaceFile(
                path = "src/remotion/Root.tsx",
                content = """<Composition id="MainVideo" component={MainVideo} durationInFrames={1386} fps={30} width={1080} height={1920} />""",
                language = "tsx",
            ),
        )
        assertEquals(0, parseExplicitCompositionFrames(dynamicRoot, "MainVideo"))
        assertEquals(1386, parseExplicitCompositionFrames(staticRoot, "MainVideo"))
    }

    @Test
    fun compositionsDurationParser_handlesRemotionV4FormatsAndAnsiCodes() {
        val hasNode = try {
            ProcessBuilder("node", "--version").start().waitFor() == 0
        } catch (_: Exception) {
            false
        }
        if (!hasNode) return
        val script = """
            const raw = String(process.env._COMP_RAW || '').replace(new RegExp(String.fromCharCode(27) + '\\[[0-9;]*[A-Za-z]', 'g'), '');
            const compId = String(process.argv[1] || '').toLowerCase();
            let found = 0;
            for (const line of raw.split(/\r?\n/)) {
              if (!line.toLowerCase().split(/[^a-z0-9_-]+/).includes(compId)) continue;
              const f1 = /(\d+)\s*frames?\b/i.exec(line);
              if (f1 && Number(f1[1]) > 0) { found = Number(f1[1]); break; }
              const f2 = /(\d+)\s*\(\s*\d+(?:\.\d+)?\s*(?:sec|s)\b/i.exec(line);
              if (f2 && Number(f2[1]) > 0) { found = Number(f2[1]); break; }
              const f3 = /\b\d+\s*x\s*\d+\s+(\d+)(?![\d.]|\s*(?:sec|s|fps|ms)\b)/i.exec(line);
              if (f3 && Number(f3[1]) > 0) { found = Number(f3[1]); break; }
              const fpsM = /\b(\d+(?:\.\d+)?)\s*fps\b/i.exec(line);
              const secM = /\b(\d+(?:\.\d+)?)\s*(?:sec|s)\b/i.exec(line);
              if (fpsM && secM) {
                const est = Math.round(Number(fpsM[1]) * Number(secM[1]));
                if (est > 0) { found = est; break; }
              }
            }
            console.log(found);
        """.trimIndent()
        val esc = "\u001B"
        val samples = listOf(
            "The following compositions are available:\n${esc}[32mMainVideo${esc}[0m   30      1080x1920      1386 (46.20 sec)" to "1386",
            "MainVideo   30 fps   1080x1920   1386 frames" to "1386",
            "MainVideo   30   1080x1920   1386" to "1386",
            "MainVideo   30 fps   1080x1920   46.20 sec" to "1386",
        )
        for ((sample, expected) in samples) {
            val pb = ProcessBuilder("node", "--input-type=commonjs", "-e", script, "MainVideo")
                .redirectErrorStream(true)
            pb.environment()["_COMP_RAW"] = sample
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            assertEquals("Failed for sample '$sample': $out", 0, proc.waitFor())
            assertEquals("Wrong frame count for sample '$sample'", expected, out)
        }
    }

    @Test
    fun downloadRemotionFileDirect_retriesTransientProbeAndPartFailureOnPreview() {
        val payload = ByteArray(4_500_000) { idx -> (idx % 127).toByte() }
        val probeAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val partFlaked = java.util.concurrent.atomic.AtomicBoolean(false)
        val hitToolbox = java.util.concurrent.atomic.AtomicBoolean(false)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val range = req.header("Range").orEmpty()
                if (req.url.encodedPath.contains("/files/download")) {
                    hitToolbox.set(true)
                }
                val respBuilder = okhttp3.Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                when {
                    range == "bytes=0-0" && probeAttempts.incrementAndGet() == 1 -> respBuilder
                        .code(502)
                        .message("Bad Gateway")
                        .body("warming up".toResponseBody("text/plain".toMediaType()))
                        .build()
                    range == "bytes=0-0" -> respBuilder
                        .code(206)
                        .message("Partial Content")
                        .header("Accept-Ranges", "bytes")
                        .header("Content-Range", "bytes 0-0/${payload.size}")
                        .body(byteArrayOf(payload[0]).toResponseBody("video/mp4".toMediaType()))
                        .build()
                    range.startsWith("bytes=") -> {
                        if (partFlaked.compareAndSet(false, true)) {
                            respBuilder
                                .code(503)
                                .message("Service Unavailable")
                                .body("transient".toResponseBody("text/plain".toMediaType()))
                                .build()
                        } else {
                            val spec = range.removePrefix("bytes=")
                            val s = spec.substringBefore('-').toInt()
                            val e = spec.substringAfter('-').toInt().coerceAtMost(payload.lastIndex)
                            val slice = payload.copyOfRange(s, e + 1)
                            respBuilder
                                .code(206)
                                .message("Partial Content")
                                .header("Accept-Ranges", "bytes")
                                .header("Content-Range", "bytes $s-$e/${payload.size}")
                                .body(slice.toResponseBody("video/mp4".toMediaType()))
                                .build()
                        }
                    }
                    else -> respBuilder
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val outFile = kotlin.io.path.createTempFile("adam_dl_retry_", ".mp4").toFile()
        try {
            val res = runBlocking {
                DaytonaClient(mockHttp).downloadRemotionFileDirect(
                    sandboxId = "sb-retry",
                    toolboxBaseUrl = "https://toolbox.local",
                    vmRelPath = "public/renders/podcast.mp4",
                    totalBytes = payload.size.toLong(),
                    targetFile = outFile,
                    apiKey = "dt_mock",
                    apiUrl = "https://api.daytona.local",
                    previewUrl = "https://5173-sb-retry.proxy.daytona.works",
                    previewToken = "tok",
                    finalFileName = "podcast.mp4",
                    onProgress = { _, _, _ -> },
                )
            }
            assertTrue("Expected retry to succeed on preview 6x: $res", res.ok)
            assertTrue("Expected usedParallelRange=true", res.usedParallelRange)
            assertEquals("preview 6x", res.sourceLabel)
            assertFalse("Must not fall back to slow toolbox when preview recovers", hitToolbox.get())
            assertTrue("Payload bytes must match after part retry", payload.contentEquals(outFile.readBytes()))
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun viteTemplateAndHostingProxy_haveStableChunkingAndCheckpointing() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Template Stability",
            port = 5173,
        )
        val viteCfg = ws.files.getValue("vite.config.ts").content
        val hashFnSlice = viteCfg.substringAfter("const computeRemotionSourceHash").substringBefore("const computeSafeConcurrency")
        assertTrue(hashFnSlice.contains("hashLargeMediaFile"))
        assertFalse(hashFnSlice.contains("Math.trunc(st.mtimeMs)"))
        assertTrue(viteCfg.contains("canonicalizeJson(inputProps)"))
        assertTrue(viteCfg.contains("readStaticCompositionFrames"))
        assertTrue(viteCfg.contains("'--gl=swangle'"))
        assertTrue(viteCfg.contains("if (memMb > 0 && memMb < 9216) return 1;"))
        assertFalse(viteCfg.contains("[srcHash || 'nosrc', compId, outName, totalFrames"))
        assertTrue(viteCfg.contains("fileHasAudioStream"))
        assertTrue(viteCfg.contains("if (!isMuted && !allHaveAudio)"))
        assertTrue(viteCfg.contains("...(isMuted ? ['--muted'] : [])"))
        assertTrue(viteCfg.contains("'-c:a',\n                'aac'"))

        // Also validate DaytonaHostingOps proxy server script contains chunking/checkpointing
        val hostingSrc = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaHostingOps.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaHostingOps.kt")
        val text = hostingSrc.readText(StandardCharsets.UTF_8)
        assertTrue(text.contains("const REMOTION_CHUNK_SIZE = 300;"))
        assertTrue(text.contains("const REMOTION_SUB_CHUNK_SIZE = 150;"))
        assertTrue(text.contains("computeRemotionSourceHash"))
        assertTrue(text.contains("computeSafeRemotionConcurrency"))
        assertTrue(text.contains("readStaticCompositionFrames"))
        assertTrue(text.contains(".adam_ckpt"))
        assertTrue(text.contains("audio.done"))
        assertTrue(text.contains("canonicalizeJson(inputProps)"))
        assertTrue(text.contains("fileHasAudioStream"))
        assertTrue(text.contains("allHaveAudio"))
        assertTrue(text.contains("mutedFlag"))
    }
}
