package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DAYTONA_RAW_MEDIA_MAX_BYTES
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.SilenceInterval
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildVideoProbeAndSilenceScript
import com.adamstudio.workspace.data.remote.buildWhisperTranscribeScript
import com.adamstudio.workspace.data.remote.computeNonSilentSegments
import com.adamstudio.workspace.data.remote.parseClipCutOutput
import com.adamstudio.workspace.data.remote.parseVideoProbeOutput
import com.adamstudio.workspace.data.remote.parseWhisperOutput
import com.adamstudio.workspace.data.remote.sanitizeClipOutputName
import com.adamstudio.workspace.data.remote.sanitizeRawMediaFileName
import com.adamstudio.workspace.data.remote.uploadFileStreaming
import com.adamstudio.workspace.data.remote.validateRemoteMediaPath
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.prompt.buildMissingRawVideoGateHint
import com.adamstudio.workspace.harness.prompt.buildRawVideoAttachmentsHint
import com.adamstudio.workspace.harness.prompt.collectMediaAttachments
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import com.adamstudio.workspace.harness.transport.FILES_API_ATTACHMENT_MAX_BYTES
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Base64

class VideoClipperPhase2Test {

    private fun jsonResp(req: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun makeRuntime(http: OkHttpClient): HarnessRuntime = HarnessRuntime(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
        activeCalls = mutableSetOf(),
    )

    private fun remotionWorkspace(sandboxId: String? = "sb-clip-1"): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Clipper Test",
            port = 5173,
        )
        return ws.copy(projectId = "proj-clip-1", daytonaSandboxId = sandboxId)
    }

    @Test
    fun uploadFileStreaming_usesMultipartFallsBackOn404AndCachesHome() = runBlocking {
        assertEquals(200_000_000L, DAYTONA_RAW_MEDIA_MAX_BYTES)
        assertEquals(200_000_000L, FILES_API_ATTACHMENT_MAX_BYTES)

        val tmp = File.createTempFile("adam_raw_", ".mp4")
        val payload = "FAKE_MP4_PAYLOAD_".repeat(4096).toByteArray(StandardCharsets.UTF_8)
        tmp.writeBytes(payload)
        try {
            val uploadUrls = mutableListOf<String>()
            var lastMultipartContentType = ""
            var lastMultipartBodySize = 0L
            var homeCalls = 0
            val http = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val urlStr = req.url.toString()
                    when {
                        req.url.encodedPath.endsWith("/toolbox-proxy-url") ->
                            jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                        req.url.encodedPath.endsWith("/process/execute") -> {
                            homeCalls += 1
                            jsonResp(req, 200, JSONObject().put("exitCode", 0).put("result", "__ADAM_HOME__/home/daytona__ADAM_HOME__").toString())
                        }
                        req.url.encodedPath.endsWith("/files/upload") && urlStr.startsWith("https://proxy.daytona.local") -> {
                            uploadUrls.add(urlStr)
                            jsonResp(req, 404, """{"message":"not found"}""")
                        }
                        req.url.encodedPath.endsWith("/files/upload-v2") -> {
                            uploadUrls.add(urlStr)
                            lastMultipartContentType = req.body?.contentType()?.toString().orEmpty()
                            val buf = Buffer()
                            req.body?.writeTo(buf)
                            lastMultipartBodySize = buf.size
                            val bodyPreview = buf.readUtf8(minOf(buf.size, 512L))
                            assertTrue(bodyPreview.contains("name=\"file\""))
                            jsonResp(req, 200, """{"ok":true}""")
                        }
                        else -> jsonResp(req, 404, """{"message":"unexpected $urlStr"}""")
                    }
                }
                .build()

            val client = DaytonaClient(http)
            val progressMarks = mutableListOf<Long>()
            val res = client.uploadFileStreaming(
                sandboxId = "sb-up-1",
                localFile = tmp,
                remotePath = ".adam-media/sample_abc.mp4",
                mimeType = "video/mp4",
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
                onProgress = { written, _ -> progressMarks.add(written) },
            ).getOrThrow()

            assertEquals("/home/daytona/.adam-media/sample_abc.mp4", res.remotePath)
            assertEquals(payload.size.toLong(), res.bytesUploaded)
            assertFalse(res.reusedCache)
            assertEquals(2, uploadUrls.size)
            assertTrue(uploadUrls[0].contains("/files/upload?path="))
            assertTrue(uploadUrls[1].contains("/files/upload-v2?path="))
            assertTrue(lastMultipartContentType.startsWith("multipart/form-data"))
            assertTrue(lastMultipartBodySize > payload.size.toLong())
            assertEquals(payload.size.toLong(), progressMarks.lastOrNull())
            assertEquals(1, homeCalls)

            // Second upload reuses cached homeDir without calling /process/execute again
            client.uploadFileStreaming(
                sandboxId = "sb-up-1",
                localFile = tmp,
                remotePath = "/home/daytona/.adam-media/sample_def.mp4",
                mimeType = "video/mp4",
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
            ).getOrThrow()
            assertEquals(1, homeCalls)

            client.invalidateSandboxCache("sb-up-1")
            assertNull(client.homeDirCache["sb-up-1"])
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun uploadFileStreaming_rejectsMissingEmptyAndOversized() = runBlocking {
        val client = DaytonaClient(OkHttpClient())

        val missing = client.uploadFileStreaming(
            sandboxId = "sb-x",
            localFile = File("/nonexistent/adam_missing_video_12345.mp4"),
            remotePath = ".adam-media/a.mp4",
            apiKey = "k",
        )
        assertTrue(missing.isFailure)

        val empty = File.createTempFile("adam_empty_", ".mp4")
        try {
            val emptyRes = client.uploadFileStreaming(
                sandboxId = "sb-x",
                localFile = empty,
                remotePath = ".adam-media/a.mp4",
                apiKey = "k",
            )
            assertTrue(emptyRes.isFailure)
        } finally {
            empty.delete()
        }

        val sparse = File.createTempFile("adam_huge_", ".mp4")
        try {
            val createdSparse = runCatching {
                RandomAccessFile(sparse, "rw").use { it.setLength(DAYTONA_RAW_MEDIA_MAX_BYTES + 1024L) }
                sparse.length() > DAYTONA_RAW_MEDIA_MAX_BYTES
            }.getOrDefault(false)
            if (createdSparse) {
                val hugeRes = client.uploadFileStreaming(
                    sandboxId = "sb-x",
                    localFile = sparse,
                    remotePath = ".adam-media/huge.mp4",
                    apiKey = "k",
                )
                assertTrue(hugeRes.isFailure)
                assertTrue(hugeRes.exceptionOrNull()?.message.orEmpty().contains("200 MB"))
            }
        } finally {
            sparse.delete()
        }
    }

    @Test
    fun sanitizersAndRemotePathValidator_blockTraversalAndControlChars() {
        val safe1 = sanitizeRawMediaFileName("../../My Video (Final)!?.MOV", "att-99887766", "mp4")
        assertFalse(safe1.contains(".."))
        assertFalse(safe1.contains("/"))
        assertTrue(safe1.endsWith(".mov"))
        assertTrue(safe1.contains("99887766"))

        val safe2 = sanitizeRawMediaFileName("evil.sh", "att-1", "webm")
        assertTrue(safe2.endsWith(".webm"))

        assertEquals("my_clip_01.mp4", sanitizeClipOutputName("../../my clip 01!.mp4"))
        assertEquals("clip_02.mp4", sanitizeClipOutputName("///", "clip_02"))

        val home = "/home/daytona"
        assertEquals(
            "/home/daytona/.adam-media/raw_1.mp4",
            validateRemoteMediaPath(".adam-media/raw_1.mp4", home).getOrThrow(),
        )
        assertEquals(
            "/home/daytona/.adam-media/raw_1.mp4",
            validateRemoteMediaPath("~/.adam-media/raw_1.mp4", home).getOrThrow(),
        )
        assertEquals(
            "/home/daytona/adam-app/public/clips/c1.mp4",
            validateRemoteMediaPath("public/clips/c1.mp4", home).getOrThrow(),
        )
        assertTrue(validateRemoteMediaPath("/home/daytona/.adam-media/../.ssh/id_rsa", home).isFailure)
        assertTrue(validateRemoteMediaPath("/etc/passwd", home).isFailure)
        assertTrue(validateRemoteMediaPath("src/App.tsx", home).isFailure)
        assertTrue(validateRemoteMediaPath(".adam-media/bad\u0000.mp4", home).isFailure)
        assertTrue(validateRemoteMediaPath(".adam-media/bad\n.mp4", home).isFailure)
        assertTrue(validateRemoteMediaPath(".adam-media/", home).isFailure)

        val client = DaytonaClient(OkHttpClient())
        assertTrue(client.isProtectedVmRuntimePath(".adam-media/a.mp4"))
        assertTrue(client.isProtectedVmRuntimePath("public/clips/clip_01.mp4"))
        assertTrue(client.isProtectedVmRuntimePath("public/renders/out.mp4"))
        assertFalse(client.isProtectedVmRuntimePath("src/remotion/edl.ts"))
    }

    @Test
    fun generatedClipperBashScripts_passBashSyntaxValidation() {
        if (System.getProperty("os.name")?.lowercase()?.contains("win") == true) return
        val enc = Base64.getEncoder()
        val pathB64 = enc.encodeToString("/home/daytona/.adam-media/raw 1'test.mp4".toByteArray(StandardCharsets.UTF_8))
        val outB64 = enc.encodeToString("public/clips/clip_01.mp4".toByteArray(StandardCharsets.UTF_8))
        val proxyB64 = enc.encodeToString("public/clips/clip_01_proxy.mp4".toByteArray(StandardCharsets.UTF_8))
        val segsB64 = enc.encodeToString("""[{"startSec":1.0,"endSec":4.5},{"startSec":6.2,"endSec":9.0}]""".toByteArray(StandardCharsets.UTF_8))

        val scripts = linkedMapOf(
            "probe" to buildVideoProbeAndSilenceScript(pathB64, noiseDb = -30.5, minSilenceSec = 0.25),
            "whisper" to buildWhisperTranscribeScript(pathB64, modelName = "base", language = "id", startSec = 1.0, endSec = 12.5),
            "cut" to buildClipCutNormalizeScript(pathB64, outB64, proxyB64, segsB64, fps = 30, normalizeLoudness = true, targetLufs = -14.0, makeProxy = true, maxWidth = 1080),
        )
        scripts.forEach { (name, script) ->
            assertFalse("$name must not contain literal {'$'}", script.contains("{'$'}"))
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(script) }
            val errOut = proc.inputStream.bufferedReader().readText()
            assertEquals("$name failed bash -n: $errOut\n$script", 0, proc.waitFor())
        }
    }

    @Test
    fun computeNonSilentSegments_mergesPaddingAndHandlesEdgeCases() {
        val silences = listOf(
            SilenceInterval(2.0, 3.0, 1.0),
            SilenceInterval(5.0, 5.1, 0.1), // shorter than 2*padding (0.16), kept intact
            SilenceInterval(7.0, 8.5, 1.5),
            SilenceInterval(8.4, 9.0, 0.6), // overlapping silence
        )
        val segs = computeNonSilentSegments(
            durationSec = 10.0,
            silences = silences,
            startSec = 0.0,
            endSec = 10.0,
            paddingSec = 0.08,
            minSegmentSec = 0.15,
        )
        assertEquals(3, segs.size)
        assertEquals(0.0, segs[0].startSec, 0.001)
        assertEquals(2.08, segs[0].endSec, 0.001)
        assertEquals(2.92, segs[1].startSec, 0.001)
        assertEquals(7.08, segs[1].endSec, 0.001)
        assertEquals(8.92, segs[2].startSec, 0.001)
        assertEquals(10.0, segs[2].endSec, 0.001)

        // All silence falls back to original window
        val allSil = computeNonSilentSegments(
            durationSec = 5.0,
            silences = listOf(SilenceInterval(0.0, 5.0, 5.0)),
            startSec = 1.0,
            endSec = 4.0,
        )
        assertEquals(1, allSil.size)
        assertEquals(1.0, allSil[0].startSec, 0.001)
        assertEquals(4.0, allSil[0].endSec, 0.001)

        // Invalid range
        assertTrue(computeNonSilentSegments(0.0, emptyList()).isEmpty())
    }

    @Test
    fun markerParsers_extractProbeWhisperAndClipJsonSafely() {
        val probeRaw = "some warning\n__ADAM_PROBE_START__\n" +
            """{"remotePath":"/home/daytona/.adam-media/a.mp4","sizeBytes":1234,"durationSec":15.5,"width":1920,"height":1080,"rotation":90,"videoCodec":"h264","audioCodec":"aac","hasAudio":true,"avgFps":29.97,"rFps":60.0,"isVfr":true,"silences":[{"startSec":2.0,"endSec":2.8,"durationSec":0.8}]}""" +
            "\n__ADAM_PROBE_END__\ntrailing"
        val probe = parseVideoProbeOutput(probeRaw).getOrThrow()
        assertEquals(1920, probe.width)
        assertEquals(90, probe.rotation)
        assertTrue(probe.isVfr)
        assertEquals(1, probe.silences.size)

        val whisperRaw = "loading model...\n__ADAM_WHISPER_START__\n" +
            """{"model":"base","language":"id","durationSec":3.2,"text":"Halo dunia","words":[{"text":"Halo","startSec":0.1,"endSec":0.5},{"text":"dunia","startSec":0.6,"endSec":1.1}],"captionsCount":2}""" +
            "\n__ADAM_WHISPER_END__"
        val whisper = parseWhisperOutput(whisperRaw).getOrThrow()
        assertEquals("id", whisper.language)
        assertEquals(2, whisper.words.size)
        assertEquals("Halo", whisper.words[0].text)

        val clipRaw = "__ADAM_CLIP_START__\n" +
            """{"outputRelPath":"public/clips/c1.mp4","outputSizeBytes":9000,"durationSec":4.2,"width":1080,"height":1920,"fps":30.0,"hasAudio":true,"proxyRelPath":"public/clips/c1_proxy.mp4","proxySizeBytes":1200}""" +
            "\n__ADAM_CLIP_END__"
        val clip = parseClipCutOutput(clipRaw).getOrThrow()
        assertEquals("public/clips/c1.mp4", clip.outputRelPath)
        assertEquals("public/clips/c1_proxy.mp4", clip.proxyRelPath)
        assertEquals(1200L, clip.proxySizeBytes)

        assertTrue(parseVideoProbeOutput("no markers here").isFailure)
        assertTrue(parseWhisperOutput("__ADAM_WHISPER_START__ {bad json} __ADAM_WHISPER_END__").isFailure)
    }

    @Test
    fun sandboxVideoClipperTool_exposureIsMutatingAndListAttachments() = runBlocking {
        assertNotNull(HarnessToolRegistry.findTool("sandbox_video_clipper"))

        val baseCaps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "potong video",
            isReanimate = true,
        )
        assertTrue(SandboxVideoClipperTool.isExposed(baseCaps))
        assertFalse(SandboxVideoClipperTool.isExposed(baseCaps.copy(daytonaActive = false)))
        assertFalse(SandboxVideoClipperTool.isExposed(baseCaps.copy(isEmergent = false)))
        assertFalse(SandboxVideoClipperTool.isExposed(baseCaps.copy(isReanimate = false)))
        assertTrue(SandboxVideoClipperTool.isExposed(baseCaps.copy(isReanimate = false, workspace = remotionWorkspace())))

        assertFalse(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "list_attachments")))
        assertFalse(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "list_vm_media")))
        assertFalse(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "probe")))
        assertFalse(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "transcribe")))
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "transcribe").put("writeCaptionsTs", true)))
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "upload_attachment")))
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "cut_clip")))

        assertTrue(isActionAwareMutatingToolCall("sandbox_video_clipper", JSONObject().put("action", "cut_clip")))
        assertFalse(isActionAwareMutatingToolCall("sandbox_video_clipper", JSONObject().put("action", "probe")))

        val ctx = HarnessToolContext(
            runtime = makeRuntime(OkHttpClient()),
            workspace = null,
            githubProject = null,
            attachmentFiles = emptyMap(),
            mediaAttachments = listOf(
                Attachment(id = "vid-1", kind = "video", name = "clip.mp4", mimeType = "video/mp4", size = 5000L, durationSec = 42),
            ),
            settings = AppSettings(),
        )
        val res = SandboxVideoClipperTool.execute("sandbox_video_clipper", JSONObject().put("action", "list_attachments"), ctx)
        assertTrue(res.ok)
        assertEquals(1, res.json.getInt("count"))
        assertEquals("vid-1", res.json.getJSONArray("attachments").getJSONObject(0).getString("attachmentId"))
    }

    @Test
    fun sandboxVideoClipperTool_endToEndUploadProbeCutUpdatesVmFileTreeAndPassesVerify() = runBlocking {
        val rawFile = File.createTempFile("adam_e2e_", ".mp4")
        val bytes = ByteArray(4096) { (it % 127).toByte() }
        rawFile.writeBytes(bytes)
        try {
            var uploadCount = 0
            val http = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val path = req.url.encodedPath
                    when {
                        path.endsWith("/sandbox/sb-clip-1") ->
                            jsonResp(req, 200, """{"id":"sb-clip-1","state":"started"}""")
                        path.endsWith("/toolbox-proxy-url") ->
                            jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                        path.endsWith("/files/upload") -> {
                            uploadCount += 1
                            jsonResp(req, 200, """{"ok":true}""")
                        }
                        path.endsWith("/process/execute") -> {
                            val buf = Buffer()
                            req.body?.writeTo(buf)
                            val cmd = JSONObject(buf.readUtf8()).optString("command")
                            val out = when {
                                cmd.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                                cmd.contains("stat -c") -> bytes.size.toString()
                                cmd.contains("__ADAM_PROBE_START__") -> "__ADAM_PROBE_START__\n" +
                                    """{"remotePath":"/home/daytona/.adam-media/raw_vid1.mp4","sizeBytes":${bytes.size},"durationSec":12.0,"width":1080,"height":1920,"rotation":0,"videoCodec":"h264","audioCodec":"aac","hasAudio":true,"avgFps":30.0,"rFps":30.0,"isVfr":false,"silences":[{"startSec":4.0,"endSec":5.0,"durationSec":1.0}]}""" +
                                    "\n__ADAM_PROBE_END__"
                                cmd.contains("__ADAM_CLIP_START__") -> "__ADAM_CLIP_START__\n" +
                                    """{"outputRelPath":"public/clips/clip_01.mp4","outputSizeBytes":2048,"durationSec":5.0,"width":1080,"height":1920,"fps":30.0,"hasAudio":true,"proxyRelPath":"public/clips/clip_01_proxy.mp4","proxySizeBytes":512}""" +
                                    "\n__ADAM_CLIP_END__"
                                else -> ""
                            }
                            jsonResp(req, 200, JSONObject().put("exitCode", 0).put("result", out).toString())
                        }
                        else -> jsonResp(req, 404, """{"message":"unexpected $path"}""")
                    }
                }
                .build()

            val runtime = makeRuntime(http)
            var currentWs = remotionWorkspace("sb-clip-1")
            val att = Attachment(
                id = "vid1",
                kind = "video",
                name = "raw.mp4",
                mimeType = "video/mp4",
                size = bytes.size.toLong(),
                previewUri = rawFile.absolutePath,
            )
            fun makeCtx() = HarnessToolContext(
                runtime = runtime,
                workspace = currentWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                mediaAttachments = listOf(att),
                settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
                builderMode = BuilderMode.REANIMATE,
                onWorkspaceUpdate = { currentWs = it },
            )

            // 1. Upload
            val up1 = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject().put("action", "upload_attachment").put("attachmentId", "vid1"),
                makeCtx(),
            )
            assertTrue("upload failed: ${up1.json}", up1.ok)
            assertFalse(up1.json.getBoolean("reusedCache"))
            val remotePath = up1.json.getString("remotePath")
            assertEquals("/home/daytona/.adam-media/raw_vid1.mp4", remotePath)
            assertEquals(1, uploadCount)

            // 1b. Re-upload hits cache + remote size verify
            val up2 = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject().put("action", "upload_attachment").put("attachmentId", "vid1"),
                makeCtx(),
            )
            assertTrue(up2.ok)
            assertTrue(up2.json.getBoolean("reusedCache"))
            assertEquals(1, uploadCount)

            // 2. Probe
            val probe = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject().put("action", "probe").put("remotePath", remotePath).put("genreProfile", "meme"),
                makeCtx(),
            )
            assertTrue("probe failed: ${probe.json}", probe.ok)
            assertEquals(0.20, probe.json.getDouble("minSilenceSecUsed"), 0.001)
            assertEquals(2, probe.json.getJSONArray("nonSilentSegments").length())

            // 3. Cut clip with proxy
            val cut = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject()
                    .put("action", "cut_clip")
                    .put("remotePath", remotePath)
                    .put("outputName", "clip_01.mp4")
                    .put("makeProxy", true)
                    .put(
                        "segments",
                        JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 5.0)),
                    ),
                makeCtx(),
            )
            assertTrue("cut failed: ${cut.json}", cut.ok)
            assertEquals("public/clips/clip_01.mp4", cut.json.getString("outputRelPath"))
            assertEquals("clips/clip_01.mp4", cut.json.getString("staticFileArg"))
            assertTrue("vmFileTree must contain clip", currentWs.vmFileTree.contains("public/clips/clip_01.mp4"))
            assertTrue("vmFileTree must contain proxy", currentWs.vmFileTree.contains("public/clips/clip_01_proxy.mp4"))

            // 4. Static verifier recognizes staticFile('clips/clip_01.mp4') via extraKnownPaths = vmFileTree
            val withRef = WorkspaceEngine.upsertWorkspaceFile(
                currentWs,
                "src/remotion/edl.ts",
                currentWs.files["src/remotion/edl.ts"]!!.content + "\n// ref staticFile('clips/clip_01.mp4')\n",
            )
            val (verifyOk, verifyReport) = WorkspaceToolHelpers.verifyWorkspaceProject(
                files = withRef.files,
                extraKnownPaths = withRef.vmFileTree,
            )
            assertTrue("verifyWorkspaceProject failed: $verifyReport", verifyOk)
        } finally {
            rawFile.delete()
        }
    }

    @Test
    fun remotionTemplate_includesEdlAndClipCompositorWithoutDeprecatedPropsOrBlur() {
        val ws = remotionWorkspace()
        val edlTs = ws.files["src/remotion/edl.ts"]?.content
        val compTsx = ws.files["src/remotion/ClipCompositor.tsx"]?.content
        assertNotNull("src/remotion/edl.ts must be scaffolded", edlTs)
        assertNotNull("src/remotion/ClipCompositor.tsx must be scaffolded", compTsx)

        assertTrue(edlTs!!.contains("export const DEFAULT_EDL"))
        assertTrue(edlTs.contains("export function getActiveEdlClip"))
        assertTrue(edlTs.contains("export function getEdlSegmentTimeline"))
        assertTrue(edlTs.contains("export function getEdlTotalFrames"))
        assertTrue(edlTs.contains("export function computeEdlCameraState"))
        assertTrue(edlTs.contains("noise2D"))
        val unresolvedPlaceholder = Regex("""\{\{[A-Z0-9_]+\}\}""")
        assertFalse(unresolvedPlaceholder.containsMatchIn(edlTs))

        assertTrue(compTsx!!.contains("<OffthreadVideo"))
        assertTrue(compTsx.contains("trimBefore="))
        assertTrue(compTsx.contains("durationInFrames="))
        assertFalse("Must not use deprecated startFrom", compTsx.contains("startFrom="))
        assertFalse("Must not use deprecated endAt", compTsx.contains("endAt="))
        assertFalse("Must not use deprecated trimAfter", compTsx.contains("trimAfter="))
        assertFalse("Must not use backdropFilter", compTsx.contains("backdropFilter"))
        assertFalse("Must not use feGaussianBlur", compTsx.contains("feGaussianBlur"))
        assertFalse(unresolvedPlaceholder.containsMatchIn(compTsx))
        assertEquals(0, WorkspaceToolHelpers.countGarishMultiStopGradients(compTsx))
    }

    @Test
    fun reanimatePromptRawVideoHintAndVerificationTracker() {
        val messages = listOf(
            ChatMessage(
                id = "m1",
                role = "user",
                content = "Potong video ini",
                attachments = listOf(
                    Attachment(id = "u-vid-1", kind = "video", name = "podcast.mp4", mimeType = "video/mp4", size = 15_000_000L, durationSec = 120),
                    Attachment(id = "u-img-1", kind = "image", name = "thumb.png", mimeType = "image/png", size = 1000L),
                ),
            ),
            ChatMessage(
                id = "m2",
                role = "assistant",
                content = "Ini hasil render",
                attachments = listOf(
                    Attachment(id = "a-vid-1", kind = "video", name = "render.mp4", mimeType = "video/mp4", size = 8_000_000L, badgeLabel = "Remotion H264"),
                ),
            ),
        )
        val collected = collectMediaAttachments(messages)
        assertEquals(1, collected.size)
        assertEquals("u-vid-1", collected[0].id)

        val hint = buildRawVideoAttachmentsHint(collected)
        assertTrue(hint.contains("sandbox_video_clipper"))
        assertTrue(hint.contains("u-vid-1"))
        assertTrue(hint.contains("podcast.mp4"))
        assertFalse(hint.contains("a-vid-1"))
        assertEquals("", buildRawVideoAttachmentsHint(emptyList()))

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("sandbox_video_clipper"))
        assertTrue(skill.contains("upload_attachment"))
        assertTrue(skill.contains("faster-whisper"))
        assertTrue(skill.contains("VOICEOVER_AUDIO_PATH"))
        assertTrue(skill.contains("ClipCompositor"))

        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        tracker.recordToolOutcome(
            "sandbox_render_remotion",
            JSONObject().put("renderType", "video"),
            AgentToolResult(true, JSONObject().put("ok", true)),
        )
        assertTrue(tracker.remotionRenderedInRun)

        // Upload alone does not mark wroteFilesInRun
        tracker.recordToolOutcome(
            "sandbox_video_clipper",
            JSONObject().put("action", "upload_attachment"),
            AgentToolResult(true, JSONObject().put("ok", true)),
        )
        assertFalse(tracker.wroteFilesInRun)

        // cut_clip marks wroteFilesInRun & touchedRemotionInRun and invalidates remotionRenderedInRun
        tracker.recordToolOutcome(
            "sandbox_video_clipper",
            JSONObject().put("action", "cut_clip"),
            AgentToolResult(true, JSONObject().put("ok", true).put("outputRelPath", "public/clips/c1.mp4")),
        )
        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.touchedRemotionInRun)
        assertFalse(tracker.remotionRenderedInRun)
    }

    @Test
    fun missingRawVideoGateHint_blocksBuildWithoutAttachmentAndIgnoresMotionGraphics() {
        val rawTurn1 = buildMissingRawVideoGateHint(
            userMessagesText = "Bisa enggak lu buatkan gua video, editkan gua video dari mentah gitu?",
            videoAttachments = emptyList(),
        )
        assertTrue(rawTurn1.contains("GATE WAJIB"))
        assertTrue(rawTurn1.contains("workspace_init_project"))
        assertTrue(rawTurn1.contains("emergent_plan"))

        // Turn 2 after user answers clarification ("TikTok") still blocks build when no video attached
        val rawTurn2 = buildMissingRawVideoGateHint(
            userMessagesText = "editkan gua video dari mentah\nTikTok / Reels / Shorts (Safe-Zone)",
            videoAttachments = emptyList(),
        )
        assertTrue(rawTurn2.contains("GATE WAJIB"))

        // Pure motion-graphics request must NOT trigger missing-video gate
        assertEquals(
            "",
            buildMissingRawVideoGateHint(
                userMessagesText = "buatkan video 9:16 cara melatih AI",
                videoAttachments = emptyList(),
            ),
        )

        // Once raw video is attached, gate hint disappears
        val attached = listOf(
            Attachment(id = "v1", kind = "video", name = "raw.mp4", mimeType = "video/mp4", size = 10_000_000L),
        )
        assertEquals(
            "",
            buildMissingRawVideoGateHint(
                userMessagesText = "editkan gua video dari mentah untuk TikTok",
                videoAttachments = attached,
            ),
        )

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("GATE FILE VIDEO MENTAH"))
    }
}
