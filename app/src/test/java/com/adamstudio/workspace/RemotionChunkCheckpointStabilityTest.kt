package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.canonicalizeJsonForCheckpoint
import com.adamstudio.workspace.data.remote.countCompletedChunksInLog
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.domain.WorkspaceEngine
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
    }
}
