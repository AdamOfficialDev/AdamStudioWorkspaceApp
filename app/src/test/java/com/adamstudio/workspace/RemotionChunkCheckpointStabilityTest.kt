package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.canonicalizeJsonForCheckpoint
import com.adamstudio.workspace.data.remote.countCompletedChunksInLog
import com.adamstudio.workspace.data.remote.downloadRemotionFileDirect
import com.adamstudio.workspace.data.remote.formatRemotionProgressStatus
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
        val singlePassIdx = normalizedCmd.indexOf("Muxing chunks with embedded audio (single-pass)...")
        val fallbackPassIdx = normalizedCmd.indexOf("Rendering continuous audio pass (missing embedded chunk audio)...")
        assertTrue(
            "Chunk render must check ALL_CHUNKS_HAVE_AUDIO and mux embedded audio before continuous fallback",
            singlePassIdx > 0 && fallbackPassIdx > singlePassIdx &&
                normalizedCmd.contains("-map 0:v:0 -map 1:a:0 -c:v copy -c:a copy -shortest"),
        )
        assertTrue("Single-pass embedded chunk mux must re-encode audio track cleanly with AAC 192k", normalizedCmd.contains("-c:v copy -c:a aac -b:a 192k"))
        val chunkRenderLine = normalizedCmd.lineSequence().firstOrNull { it.contains("npx remotion render") && it.contains("SEG_FILE") }.orEmpty()
        assertTrue("Expected chunk render command line in script", chunkRenderLine.isNotEmpty())
        assertFalse("Chunk render must not hardcode --muted when muted=false", chunkRenderLine.contains("--muted"))
        assertTrue("Legacy audio.done fallback must remain for old muted checkpoints", normalizedCmd.contains("audio.done"))
        val remotionOpsSrc = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
        val remotionOpsText = remotionOpsSrc.readText(StandardCharsets.UTF_8)
        assertTrue("Notification badge must switch to Audio/Mux during mux phase", remotionOpsText.contains("Audio/Mux"))
        assertTrue("Notification badge must switch to Audio Pass during fallback audio render", remotionOpsText.contains("Audio Pass"))
    }

    @Test
    fun formatRemotionProgressStatus_switchesFromChunkBadgeToAudioPassAndAudioMux() {
        val (b1, s1) = formatRemotionProgressStatus("MainVideo", "Chunk 9/9 (frames 2400-2699)...", "")
        assertEquals("Chunk 9/9", b1)
        assertEquals("Render MainVideo: Chunk 9/9 (frames 2400-2699)...", s1)

        // Fallback continuous audio pass must clear Chunk 9/9 badge instead of sticking on it
        val (b2, s2) = formatRemotionProgressStatus("MainVideo", "Rendering continuous audio pass (missing embedded chunk audio)...", b1)
        assertEquals("Audio Pass", b2)
        assertEquals("Render MainVideo: Rendering continuous audio pass (missing embedded chunk audio)...", s2)

        val (b3, s3) = formatRemotionProgressStatus("MainVideo", "Rendered 1025/2700, time remaining: 37s", b2)
        assertEquals("Audio Pass", b3)
        assertEquals("Render MainVideo [Audio Pass]: Rendered 1025/2700, time remaining: 37s", s3)

        val (b4, s4) = formatRemotionProgressStatus("MainVideo", "Audio track resumed from checkpoint.", "Chunk 9/9")
        assertEquals("Audio Pass", b4)
        assertEquals("Render MainVideo [Audio Pass]: Audio track resumed from checkpoint.", s4)

        val (b5, s5) = formatRemotionProgressStatus("MainVideo", "Muxing chunks with embedded audio (single-pass)...", b1)
        assertEquals("Audio/Mux", b5)
        assertEquals("Render MainVideo [Audio/Mux]: Muxing chunks with embedded audio (single-pass)...", s5)

        // Cumulative fullOutput stream (as emitted by DaytonaTelemetryAndCodeIntel background polling)
        val cumulative = buildString {
            appendLine("Chunking ACTIVE: 2700 frames -> 9 chunk(s) (size=300, key=abc)")
            appendLine("Chunk 9/9 (frames 2400-2699)...")
            appendLine("Rendered 300/300")
            appendLine("Rendering continuous audio pass (missing embedded chunk audio)...")
            appendLine("Rendered 1025/2700, time remaining: 37s")
        }
        val (cb1, cs1) = formatRemotionProgressStatus("MainVideo", cumulative, "Chunk 9/9")
        assertEquals("Audio Pass", cb1)
        assertEquals("Render MainVideo [Audio Pass]: Rendered 1025/2700, time remaining: 37s", cs1)

        // Fallback video-only mux must clear Audio Pass badge to Audio/Mux
        val withVideoOnly = cumulative + "WARNING: No audio track produced for chunked render; muxing video-only.\n"
        val (cb2, cs2) = formatRemotionProgressStatus("MainVideo", withVideoOnly, cb1)
        assertEquals("Audio/Mux", cb2)
        assertEquals("Render MainVideo [Audio/Mux]: muxing video-only.", cs2)

        val withMux = cumulative + "Muxing chunks with continuous audio track...\n"
        val (cb3, cs3) = formatRemotionProgressStatus("MainVideo", withMux, cb1)
        assertEquals("Audio/Mux", cb3)
        assertEquals("Render MainVideo [Audio/Mux]: Muxing chunks with continuous audio track...", cs3)
    }

    @Test
    fun emittedChunkAudioMuxScript_skipsSecondAudioPassWhenAllChunksHaveAudioAndFallsBackWhenMissing() {
        val hasBins = listOf("bash", "ffmpeg", "ffprobe").all { bin ->
            runCatching { ProcessBuilder("sh", "-c", "command -v $bin").start().waitFor() == 0 }.getOrDefault(false)
        }
        org.junit.Assume.assumeTrue("bash, ffmpeg, and ffprobe are required", hasBins)

        val capturedCommands = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = req.body?.let { okio.Buffer().also { b -> it.writeTo(b) }.readUtf8() }.orEmpty()
                val json = when {
                    path.endsWith("/process/execute") -> {
                        val cmd = runCatching { JSONObject(bodyStr).optString("command") }.getOrDefault("")
                        capturedCommands.add(cmd)
                        val out = if (cmd.contains("CKPT_DIR=")) {
                            """__ADAM_REMOTION_META__={"fileName":"mux.mp4","sizeBytes":2048,"compositionId":"MainVideo","codec":"h264","renderType":"video","mimeType":"video/mp4"}"""
                        } else {
                            "OK"
                        }
                        JSONObject().put("exitCode", 0).put("result", out).toString()
                    }
                    path.contains("/sandbox/") -> JSONObject()
                        .put("id", "sb-mux")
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
            projectTitle = "Mux E2E",
            port = 5173,
        )
        fun captureMuxBlock(muted: Boolean): String {
            capturedCommands.clear()
            runBlocking {
                DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                    workspace = ws.copy(daytonaSandboxId = "sb-mux", vmBacked = true, files = emptyMap()),
                    compositionId = "MainVideo",
                    codec = "h264",
                    renderType = "video",
                    muted = muted,
                    outputFileName = "mux.mp4",
                    apiKey = "dt_mock",
                )
            }
            val launchCmd = capturedCommands.first { it.contains("CKPT_DIR=") }
            val normalizedCmd = launchCmd.replace("'\\''", "'").replace("\\\"", "\"")
            val blockStart = normalizedCmd.indexOf("    ALL_CHUNKS_HAVE_AUDIO=0")
            val blockEnd = normalizedCmd.indexOf("\n  else\n    echo \"WARNING: Chunking SKIPPED", startIndex = blockStart)
            assertTrue("Expected ALL_CHUNKS_HAVE_AUDIO block in emitted script (muted=$muted)", blockStart > 0 && blockEnd > blockStart)
            return normalizedCmd.substring(blockStart, blockEnd)
        }

        val unmutedMuxBlock = captureMuxBlock(muted = false)
        val mutedMuxBlock = captureMuxBlock(muted = true)

        fun runMuxScenario(
            segHasAudio: List<Boolean>,
            muxBlock: String,
            preloadAudioCheckpoint: Boolean = false,
            failNpx: Boolean = false,
            hideFfprobe: Boolean = false,
        ): Triple<String, String, Pair<Pair<Boolean, Boolean>, Double>> {
            val tmpDir = java.nio.file.Files.createTempDirectory("adam_mux_e2e_").toFile()
            try {
                val ckptDir = File(tmpDir, "ckpt").apply { mkdirs() }
                File(tmpDir, "out").mkdirs()
                val binDir = File(tmpDir, "bin").apply { mkdirs() }
                val npxLog = File(tmpDir, "npx.log")
                val stubNpx = File(binDir, "npx")
                stubNpx.writeText(
                    """#!/usr/bin/bash
echo "${'$'}@" >> "${npxLog.absolutePath}"
if [ "${if (failNpx) "1" else "0"}" = "1" ]; then
  echo "simulated remotion audio failure" >&2
  exit 1
fi
OUT_TARGET="${'$'}5"
ffmpeg -y -v error -f lavfi -i sine=frequency=440:sample_rate=48000:duration=${segHasAudio.size} -c:a aac -b:a 192k "${'$'}OUT_TARGET"
""".trimIndent(),
                )
                stubNpx.setExecutable(true)

                val realFfprobe = ProcessBuilder("sh", "-c", "command -v ffprobe").start().inputStream.bufferedReader().readText().trim()
                val pathValue = if (hideFfprobe) {
                    val restrictedBin = File(tmpDir, "no_ffprobe_bin").apply { mkdirs() }
                    val realFfmpeg = ProcessBuilder("sh", "-c", "command -v ffmpeg").start().inputStream.bufferedReader().readText().trim()
                    val realGrep = ProcessBuilder("sh", "-c", "command -v grep").start().inputStream.bufferedReader().readText().trim()
                    val realMv = ProcessBuilder("sh", "-c", "command -v mv").start().inputStream.bufferedReader().readText().trim()
                    java.nio.file.Files.createSymbolicLink(File(restrictedBin, "ffmpeg").toPath(), File(realFfmpeg).toPath())
                    java.nio.file.Files.createSymbolicLink(File(restrictedBin, "grep").toPath(), File(realGrep).toPath())
                    java.nio.file.Files.createSymbolicLink(File(restrictedBin, "mv").toPath(), File(realMv).toPath())
                    "${binDir.absolutePath}:${restrictedBin.absolutePath}"
                } else {
                    "${binDir.absolutePath}:${System.getenv("PATH").orEmpty()}"
                }

                val concatLines = mutableListOf<String>()
                segHasAudio.forEachIndexed { idx, hasAud ->
                    val seg = File(ckptDir, "seg_${idx + 1}.mp4")
                    val color = if (idx % 2 == 0) "black" else "blue"
                    val cmd = if (hasAud) {
                        listOf(
                            "ffmpeg", "-y", "-v", "error",
                            "-f", "lavfi", "-i", "color=c=$color:s=160x160:r=30:d=1",
                            "-f", "lavfi", "-i", "sine=frequency=${330 + idx * 25}:sample_rate=48000:duration=1",
                            "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
                            "-c:a", "aac", "-b:a", "192k", seg.absolutePath,
                        )
                    } else {
                        listOf(
                            "ffmpeg", "-y", "-v", "error",
                            "-f", "lavfi", "-i", "color=c=$color:s=160x160:r=30:d=1",
                            "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
                            seg.absolutePath,
                        )
                    }
                    assertEquals(0, ProcessBuilder(cmd).start().waitFor())
                    concatLines.add("file '${seg.absolutePath}'")
                }

                if (preloadAudioCheckpoint) {
                    val ckptAudio = File(ckptDir, "audio.m4a")
                    assertEquals(
                        0,
                        ProcessBuilder(
                            "ffmpeg", "-y", "-v", "error",
                            "-f", "lavfi", "-i", "sine=frequency=520:sample_rate=48000:duration=${segHasAudio.size}",
                            "-c:a", "aac", "-b:a", "192k", ckptAudio.absolutePath,
                        ).start().waitFor(),
                    )
                    File(ckptDir, "audio.done").writeText("ok")
                }

                File(ckptDir, "concat.txt").writeText(concatLines.joinToString("\n") + "\n")
                val scriptFile = File(tmpDir, "run_mux.sh")
                scriptFile.writeText(
                    """set -e
export PATH="$pathValue"
cd "${tmpDir.absolutePath}"
COMPLETED_CHUNKS=${segHasAudio.size}
CKPT_DIR="ckpt"
CONCAT_FILE="ckpt/concat.txt"
OUT_FILE="final.mp4"
RENDER_SRC=".remotion/bundle"
COMP_ID="MainVideo"
START_F=0
END_F=${segHasAudio.size * 30 - 1}
PROPS_ARG=""
$muxBlock
""".trimIndent(),
                )
                val proc = ProcessBuilder("/usr/bin/bash", scriptFile.absolutePath).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("Mux script failed:\n$out", 0, proc.waitFor())
                val finalMp4 = File(tmpDir, "out/final.mp4")
                assertTrue("Expected final.mp4", finalMp4.exists() && finalMp4.length() > 0)
                val vStreams = ProcessBuilder(realFfprobe, "-v", "error", "-select_streams", "v", "-show_entries", "stream=codec_type", "-of", "csv=p=0", finalMp4.absolutePath)
                    .start().inputStream.bufferedReader().readText().trim()
                val aStreams = ProcessBuilder(realFfprobe, "-v", "error", "-select_streams", "a", "-show_entries", "stream=codec_type", "-of", "csv=p=0", finalMp4.absolutePath)
                    .start().inputStream.bufferedReader().readText().trim()
                val vDur = ProcessBuilder(realFfprobe, "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=duration", "-of", "default=nw=1:nk=1", finalMp4.absolutePath)
                    .start().inputStream.bufferedReader().readText().trim().toDoubleOrNull() ?: 0.0
                val aDur = ProcessBuilder(realFfprobe, "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=duration", "-of", "default=nw=1:nk=1", finalMp4.absolutePath)
                    .start().inputStream.bufferedReader().readText().trim().toDoubleOrNull() ?: 0.0
                val npxArgs = if (npxLog.exists()) npxLog.readText().trim() else ""
                return Triple(out, npxArgs, (vStreams.contains("video") to aStreams.contains("audio")) to kotlin.math.abs(aDur - vDur))
            } finally {
                tmpDir.deleteRecursively()
            }
        }

        // 1. All 9 chunks have audio -> single-pass mux, ZERO npx audio call, tight A/V sync across 9 boundaries
        val (singleOut, singleNpx, singleMeta) = runMuxScenario(
            segHasAudio = List(9) { true },
            muxBlock = unmutedMuxBlock,
        )
        assertTrue("Must NOT call npx remotion render for audio when all 9 chunks have audio: $singleNpx / $singleOut", singleNpx.isBlank())
        assertTrue("9-chunk single-pass output must contain video+audio: $singleMeta", singleMeta.first.first && singleMeta.first.second)
        assertTrue("9-chunk A/V duration drift too high: ${singleMeta.second}s", singleMeta.second < 0.08)
        assertTrue(singleOut.contains("Muxing chunks with embedded audio (single-pass)"))

        // 2. Chunk 2 missing audio -> continuous audio pass fallback with exact --codec=aac --image-format=none --frames=0-59
        val (fbOut, fbNpx, fbMeta) = runMuxScenario(
            segHasAudio = listOf(true, false),
            muxBlock = unmutedMuxBlock,
        )
        assertTrue("Must invoke continuous audio fallback with exact flags, got: $fbNpx", fbNpx.contains("--codec=aac") && fbNpx.contains("--image-format=none") && fbNpx.contains("--frames=0-59"))
        assertTrue("Fallback output must contain video+audio: $fbMeta", fbMeta.first.first && fbMeta.first.second)
        assertTrue(fbOut.contains("Rendering continuous audio pass (missing embedded chunk audio)"))

        // 3. Chunk 1 missing audio, chunk 2 has audio -> catches missing audio on first segment
        val (firstMissOut, firstMissNpx, firstMissMeta) = runMuxScenario(
            segHasAudio = listOf(false, true),
            muxBlock = unmutedMuxBlock,
        )
        assertTrue("Must catch missing audio on seg_1 and run continuous fallback: $firstMissOut", firstMissNpx.contains("--codec=aac"))
        assertTrue("First-miss fallback output must contain video+audio: $firstMissMeta", firstMissMeta.first.first && firstMissMeta.first.second)

        // 4. Resumed audio.done checkpoint -> skips npx remotion render and muxes checkpoint audio.m4a
        val (resumeOut, resumeNpx, resumeMeta) = runMuxScenario(
            segHasAudio = listOf(false, false),
            muxBlock = unmutedMuxBlock,
            preloadAudioCheckpoint = true,
        )
        assertTrue("Resumed audio checkpoint must NOT re-invoke npx: $resumeNpx", resumeNpx.isBlank())
        assertTrue("Resumed checkpoint output must contain video+audio: $resumeMeta", resumeMeta.first.first && resumeMeta.first.second)
        assertTrue(resumeOut.contains("Audio track resumed from checkpoint."))

        // 5. Fallback npx fails -> surfaces WARNING and still produces playable video without crashing
        val (failOut, failNpx, failMeta) = runMuxScenario(
            segHasAudio = listOf(false, false),
            muxBlock = unmutedMuxBlock,
            failNpx = true,
        )
        assertTrue("Expected npx attempt before warning: $failNpx", failNpx.contains("--codec=aac"))
        assertTrue("Expected video-only warning on audio pass failure: $failOut", failOut.contains("WARNING: No audio track produced for chunked render; muxing video-only."))
        assertTrue("Failed audio pass must still produce video-only MP4: $failMeta", failMeta.first.first && !failMeta.first.second)

        // 6. Muted render with leftover audio in seg_1 -> skips npx and strips leaked audio via -an
        val (mutedOut, mutedNpx, mutedMeta) = runMuxScenario(
            segHasAudio = listOf(true, false),
            muxBlock = mutedMuxBlock,
        )
        assertTrue("Muted render must NOT invoke continuous audio pass: $mutedNpx / $mutedOut", mutedNpx.isBlank())
        assertTrue("Muted output must contain video only (-an strips leaked audio): $mutedMeta", mutedMeta.first.first && !mutedMeta.first.second)

        // 7. Missing ffprobe -> safely falls back to continuous audio pass instead of dropping audio
        val (noProbeOut, noProbeNpx, noProbeMeta) = runMuxScenario(
            segHasAudio = listOf(true, true),
            muxBlock = unmutedMuxBlock,
            hideFfprobe = true,
        )
        assertTrue("Missing ffprobe must fall back to continuous audio pass: $noProbeNpx / $noProbeOut", noProbeNpx.contains("--codec=aac"))
        assertTrue("Missing ffprobe fallback output must contain video+audio: $noProbeMeta", noProbeMeta.first.first && noProbeMeta.first.second)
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
        assertTrue(viteCfg.contains("'0:v:0'") && viteCfg.contains("'1:a:0'"))
        assertTrue(viteCfg.contains("...(isMuted ? ['-an'] : [])"))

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
        assertTrue(text.contains("'-map', '0:v:0', '-map', '1:a:0'"))
        assertTrue(text.contains("...(mutedFlag ? ['-an'] : [])"))
    }

    @Test
    fun renderRemotionVideoInSandbox_streamsBackgroundPollStatusTransitionsWithoutStuckChunk9Badge() {
        val pollDeltas = listOf(
            "Chunking ACTIVE: 2700 frames -> 9 chunk(s)\nChunk 9/9 (frames 2400-2699)...\nRendered 300/300\n",
            "Rendering continuous audio pass (missing embedded chunk audio)...\nRendered 1025/2700, time remaining: 37s\n",
            "Muxing chunks with continuous audio track...\n__ADAM_REMOTION_META__={\"fileName\":\"poll.mp4\",\"sizeBytes\":4096,\"compositionId\":\"MainVideo\",\"codec\":\"h264\",\"renderType\":\"video\",\"mimeType\":\"video/mp4\"}\n",
        )
        var pollCursor = 0
        var offset = 0L
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = req.body?.let { okio.Buffer().also { b -> it.writeTo(b) }.readUtf8() }.orEmpty()
                val json = when {
                    path.endsWith("/process/execute") -> {
                        val cmd = runCatching { JSONObject(bodyStr).optString("command") }.getOrDefault("")
                        val out = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=run1:4242"
                            cmd.contains("__ADAM_LOG_DELTA__") -> {
                                val delta = pollDeltas.getOrElse(pollCursor) { "" }
                                val isLast = pollCursor >= pollDeltas.lastIndex
                                pollCursor += 1
                                offset += delta.toByteArray(StandardCharsets.UTF_8).size
                                buildString {
                                    append("__ADAM_OFFSET__=$offset\n")
                                    append("__ADAM_TOTAL__=$offset\n")
                                    if (isLast) append("__ADAM_DONE__=0\n")
                                    if (delta.isNotEmpty()) {
                                        append("__ADAM_LOG_DELTA__\n")
                                        append(delta)
                                    } else {
                                        append("__ADAM_NO_CHANGE__")
                                    }
                                }
                            }
                            else -> "OK"
                        }
                        JSONObject().put("exitCode", 0).put("result", out).toString()
                    }
                    path.contains("/sandbox/") -> JSONObject()
                        .put("id", "sb-poll")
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

        val statuses = mutableListOf<String>()
        val result = runBlocking {
            DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                workspace = WorkspaceEngine.createEmptyWorkspace().copy(
                    daytonaSandboxId = "sb-poll",
                    vmBacked = true,
                    files = emptyMap(),
                ),
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                outputFileName = "poll.mp4",
                apiKey = "dt_mock",
                onStatus = { statuses.add(it) },
            )
        }
        assertTrue("Expected polling render ok=true, got: ${result.message}", result.ok)
        assertTrue("Expected Chunk 9/9 status, got: $statuses", statuses.any { it.contains("Chunk 9/9") && it.contains("Rendered 300/300") })
        assertTrue(
            "Audio pass progress must show [Audio Pass] and never stay stuck on [Chunk 9/9], got: $statuses",
            statuses.any { it == "Render MainVideo [Audio Pass]: Rendered 1025/2700, time remaining: 37s" },
        )
        assertFalse(
            "Must never label full 1025/2700 audio pass as [Chunk 9/9], got: $statuses",
            statuses.any { it.contains("[Chunk 9/9]") && it.contains("1025/2700") },
        )
        assertTrue(
            "Mux phase must switch badge to [Audio/Mux], got: $statuses",
            statuses.any { it == "Render MainVideo [Audio/Mux]: Muxing chunks with continuous audio track..." },
        )
    }

    @Test
    fun viteAndHostingMuxArgs_executeInNodeAndMatchSinglePassMapAndMutedAnContract() {
        val hasNode = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
        org.junit.Assume.assumeTrue("node binary required", hasNode)

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Mux Args Parity",
            port = 5173,
        )
        val viteCfg = ws.files.getValue("vite.config.ts").content
        val viteStart = viteCfg.indexOf("const muxArgs = allHaveAudio")
        val viteEnd = viteCfg.indexOf("const muxRes = await runCli('ffmpeg', muxArgs);", startIndex = viteStart)
        assertTrue("Expected muxArgs expression in vite.config.ts", viteStart > 0 && viteEnd > viteStart)
        val viteMuxExpr = viteCfg.substring(viteStart, viteEnd)

        val hostingSrc = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaHostingOps.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaHostingOps.kt")
        val hostingText = hostingSrc.readText(StandardCharsets.UTF_8)
        val hostStart = hostingText.indexOf("const muxArgs = allHaveAudio")
        val hostEnd = hostingText.indexOf("const muxRes = await runRenderCli('ffmpeg', muxArgs);", startIndex = hostStart)
        assertTrue("Expected muxArgs expression in DaytonaHostingOps.kt", hostStart > 0 && hostEnd > hostStart)
        val hostMuxExpr = hostingText.substring(hostStart, hostEnd)

        val runner = """
const assert = require('node:assert/strict');
const concatPath = '/tmp/concat.txt';
const audioFile = '/tmp/audio.m4a';
const outFile = '/tmp/out.mp4';
const evalVite = (allHaveAudio, audioReady, isMuted) => {
  $viteMuxExpr
  return muxArgs;
};
const evalHost = (allHaveAudio, audioReady, mutedFlag) => {
  $hostMuxExpr
  return muxArgs;
};
const cases = [
  [true, false, false, ['-y','-f','concat','-safe','0','-i',concatPath,'-c:v','copy','-c:a','aac','-b:a','192k','-movflags','+faststart',outFile]],
  [false, true, false, ['-y','-f','concat','-safe','0','-i',concatPath,'-i',audioFile,'-map','0:v:0','-map','1:a:0','-c:v','copy','-c:a','copy','-shortest','-movflags','+faststart',outFile]],
  [false, false, false, ['-y','-f','concat','-safe','0','-i',concatPath,'-c:v','copy','-movflags','+faststart',outFile]],
  [false, false, true, ['-y','-f','concat','-safe','0','-i',concatPath,'-c:v','copy','-an','-movflags','+faststart',outFile]],
];
for (const [allAud, audRdy, muted, expected] of cases) {
  assert.deepStrictEqual(evalVite(allAud, audRdy, muted), expected, 'vite mismatch ' + JSON.stringify([allAud, audRdy, muted]));
  assert.deepStrictEqual(evalHost(allAud, audRdy, muted), expected, 'host mismatch ' + JSON.stringify([allAud, audRdy, muted]));
}
console.log('MUX_ARGS_PARITY_OK');
""".trimIndent()

        val proc = ProcessBuilder("node", "--input-type=commonjs", "-e", runner)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals("Node muxArgs parity check failed:\n$out", 0, proc.waitFor())
        assertTrue("Expected MUX_ARGS_PARITY_OK, got: $out", out.contains("MUX_ARGS_PARITY_OK"))
    }
}
