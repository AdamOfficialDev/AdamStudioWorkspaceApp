package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GEMINI_RELAY_PROXY_THRESHOLD_BYTES
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.isDaytonaRelayEligibleMime
import com.adamstudio.workspace.data.remote.isSafeResumableUploadUrl
import com.adamstudio.workspace.data.remote.stageLocalMediaFileForRelay
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.transport.DaytonaFilesRelayConfig
import com.adamstudio.workspace.harness.transport.FilesUploadRunTracker
import com.adamstudio.workspace.harness.transport.GeminiFilesClient
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES
import com.adamstudio.workspace.harness.transport.buildGeminiContents
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DaytonaGeminiRelayAndUploadGuardTest {

    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        GeminiFilesClient.clearCacheForTest()
    }

    @After
    fun tearDown() {
        GeminiFilesClient.clearCacheForTest()
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun createTempDir(): File =
        Files.createTempDirectory("daytona_relay_test_").toFile().also { tempDirs.add(it) }

    private fun createDummyFile(dir: File, name: String, sizeBytes: Long): File {
        val f = File(dir, name)
        val chunk = ByteArray(64 * 1024) { 0x2A }
        var rem = sizeBytes
        FileOutputStream(f).use { out ->
            while (rem > 0L) {
                val n = minOf(chunk.size.toLong(), rem).toInt()
                out.write(chunk, 0, n)
                rem -= n
            }
        }
        return f
    }

    private fun jsonResp(req: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun resilientDone(payload: String): String =
        "__ADAM_DONE__=0\n__ADAM_TOTAL__=${payload.length}\n__ADAM_OFFSET__=${payload.length}\n__ADAM_LOG_DELTA__\n$payload"

    private fun runtimeWith(http: OkHttpClient): HarnessRuntime = HarnessRuntime(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
        activeCalls = mutableSetOf(),
    )

    private val noOpCallbacks = object : GeminiStreamCallbacks {
        override fun onDelta(text: String) {}
        override fun onThought(text: String) {}
        override fun onStatus(message: String) {}
        override fun onToolEvent(event: ToolTraceItem) {}
        override fun onClarification(clarification: EmergentClarification) {}
        override fun onPlan(plan: EmergentPlan) {}
        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
        override fun onGrounding(grounding: GroundingMetadataInfo) {}
        override fun onUsage(usage: TokenUsage) {}
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) {}
    }

    @Test
    fun daytonaRelay_stagesOnceCreatesProxyRelaysWithoutApiKeyAndReusesOnKeyRotation() = runBlocking {
        val dir = createTempDir()
        val videoFile = createDummyFile(dir, "podcast.mp4", GEMINI_RELAY_PROXY_THRESHOLD_BYTES + 1_000_000L)
        val proxyBytes = 2_500_000L

        val daytonaUploads = AtomicInteger(0)
        val directGeminiUploads = AtomicInteger(0)
        val proxyRuns = AtomicInteger(0)
        val relayRuns = AtomicInteger(0)
        val seenStartLengths = CopyOnWriteArrayList<Long>()
        val daytonaRequestDump = CopyOnWriteArrayList<String>()
        var activeBgKind = ""
        var remoteUploaded = false

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host
                val path = req.url.encodedPath
                if (host.contains("daytona")) {
                    val hdrs = req.headers.toString()
                    val bodyPreview = if (path.endsWith("/process/execute")) {
                        val b = Buffer()
                        req.body?.writeTo(b)
                        b.readUtf8()
                    } else {
                        ""
                    }
                    daytonaRequestDump.add("$path|$hdrs|$bodyPreview")
                    return@addInterceptor when {
                        path.endsWith("/toolbox-proxy-url") ->
                            jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                        path.contains("/files/upload") -> {
                            daytonaUploads.incrementAndGet()
                            remoteUploaded = true
                            jsonResp(req, 200, """{"ok":true}""")
                        }
                        path.endsWith("/process/execute") -> {
                            val cmd = JSONObject(bodyPreview).optString("command")
                            val out = when {
                                cmd.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                                cmd.contains("stat -c") && !cmd.contains("__ADAM_BG_LAUNCHED__=") ->
                                    if (remoteUploaded) videoFile.length().toString() else "-1"
                                cmd.contains("__ADAM_BG_LAUNCHED__=") -> {
                                    activeBgKind = when {
                                        cmd.contains("__ADAM_PROXY_RESULT__=") -> {
                                            proxyRuns.incrementAndGet()
                                            "proxy"
                                        }
                                        cmd.contains("__ADAM_RELAY_CODE__=") -> {
                                            relayRuns.incrementAndGet()
                                            "relay"
                                        }
                                        else -> "other"
                                    }
                                    "__ADAM_BG_LAUNCHED__=$activeBgKind:999"
                                }
                                cmd.contains("__ADAM_DONE__") -> when (activeBgKind) {
                                    "proxy" -> resilientDone("__ADAM_PROXY_RESULT__=PROXY:$proxyBytes\n")
                                    "relay" -> resilientDone(
                                        "__ADAM_RELAY_RC__=0\n__ADAM_RELAY_CODE__=200\n" +
                                            "__ADAM_RELAY_BODY_START__\n" +
                                            """{"file":{"name":"files/relayed_${relayRuns.get()}","uri":"https://generativelanguage.googleapis.com/v1beta/files/relayed_${relayRuns.get()}","mimeType":"video/mp4","state":"ACTIVE"}}""" +
                                            "\n__ADAM_RELAY_BODY_END__\n",
                                    )
                                    else -> resilientDone("")
                                }
                                else -> ""
                            }
                            jsonResp(req, 200, JSONObject().put("exitCode", 0).put("result", out).toString())
                        }
                        else -> jsonResp(req, 404, """{"message":"unexpected $path"}""")
                    }
                }

                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> {
                        val key = req.header("x-goog-api-key").orEmpty()
                        val len = req.header("X-Goog-Upload-Header-Content-Length")?.toLongOrNull() ?: -1L
                        seenStartLengths.add(len)
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/tok_${key.takeLast(4)}")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.startsWith("/upload/session/") -> {
                        directGeminiUploads.incrementAndGet()
                        error("Direct phone upload to Gemini should not happen when Daytona relay succeeds")
                    }
                    else -> jsonResp(req, 404, """{"error":{"message":"unexpected $path"}}""")
                }
            }
            .build()

        val rt = runtimeWith(mockHttp)
        val tracker = FilesUploadRunTracker(
            relayConfig = DaytonaFilesRelayConfig(
                sandboxIdProvider = { "sb-relay-1" },
                apiKey = "dt-secret-only",
                apiUrl = "https://mock.daytona.local/api",
            ),
        )

        val first = GeminiFilesClient.uploadFileResumable(
            runtime = rt,
            file = videoFile,
            mimeType = "video/mp4",
            displayName = "podcast.mp4",
            apiKey = "AIzaSecretAlpha",
            attachmentId = "att123",
            runTracker = tracker,
        ).getOrThrow()

        assertEquals("ACTIVE", first.state)
        assertTrue(first.uri.endsWith("files/relayed_1"))
        assertEquals(1, daytonaUploads.get())
        assertEquals(1, proxyRuns.get())
        assertEquals(1, relayRuns.get())
        assertEquals(0, directGeminiUploads.get())
        assertEquals(listOf(proxyBytes), seenStartLengths.toList())
        assertTrue(
            rt.daytonaClient.uploadedRawMediaCache.containsKey(
                "sb-relay-1|att123|${videoFile.length()}|${videoFile.lastModified()}",
            ),
        )

        // Simulate API key rotation: phone MUST NOT re-upload and ffmpeg proxy MUST NOT re-run.
        val second = GeminiFilesClient.uploadFileResumable(
            runtime = rt,
            file = videoFile,
            mimeType = "video/mp4",
            displayName = "podcast.mp4",
            apiKey = "AIzaSecretBeta",
            attachmentId = "att123",
            runTracker = tracker,
        ).getOrThrow()

        assertTrue(second.uri.endsWith("files/relayed_2"))
        assertEquals(1, daytonaUploads.get())
        assertEquals(1, proxyRuns.get())
        assertEquals(2, relayRuns.get())
        assertEquals(0, directGeminiUploads.get())

        // Gemini API keys must never be leaked into any Daytona request.
        assertTrue(daytonaRequestDump.none { it.contains("AIzaSecretAlpha") || it.contains("AIzaSecretBeta") })
    }

    @Test
    fun daytonaRelay_reusesExistingRemoteFileAfterRestartWithoutPhoneUpload() = runBlocking {
        val dir = createTempDir()
        val videoFile = createDummyFile(dir, "clip.mp4", 1_048_576L)
        val daytonaUploads = AtomicInteger(0)

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path.endsWith("/toolbox-proxy-url") ->
                        jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                    path.contains("/files/upload") -> {
                        daytonaUploads.incrementAndGet()
                        jsonResp(req, 200, """{"ok":true}""")
                    }
                    path.endsWith("/process/execute") -> {
                        val b = Buffer()
                        req.body?.writeTo(b)
                        val cmd = JSONObject(b.readUtf8()).optString("command")
                        val out = when {
                            cmd.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                            cmd.contains("stat -c") -> videoFile.length().toString()
                            else -> ""
                        }
                        jsonResp(req, 200, JSONObject().put("exitCode", 0).put("result", out).toString())
                    }
                    else -> jsonResp(req, 404, "{}")
                }
            }
            .build()

        val client = DaytonaClient(mockHttp)
        val staged = client.stageLocalMediaFileForRelay(
            sandboxId = "sb-restart",
            localFile = videoFile,
            attachmentId = "vid99",
            displayName = "clip.mp4",
            mimeType = "video/mp4",
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()

        assertTrue(staged.reusedExisting)
        assertEquals(0, daytonaUploads.get())
        assertTrue(client.uploadedRawMediaCache.containsValue(staged.remotePath))
    }

    @Test
    fun daytonaRelay_doesNotFallbackOnGemini403AndFallsBackOnVmInfraError() = runBlocking {
        val dir = createTempDir()
        val smallVideo = createDummyFile(dir, "small_13mb.mp4", INLINE_ATTACHMENT_MAX_BYTES + 200_000L)
        val directUploads = AtomicInteger(0)
        var relayMode = "gemini403"

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                if (req.url.host.contains("daytona")) {
                    return@addInterceptor when {
                        path.endsWith("/toolbox-proxy-url") ->
                            jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                        path.endsWith("/process/execute") -> {
                            val b = Buffer()
                            req.body?.writeTo(b)
                            val cmd = JSONObject(b.readUtf8()).optString("command")
                            val out = when {
                                cmd.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                                cmd.contains("stat -c") && !cmd.contains("__ADAM_BG_LAUNCHED__=") -> smallVideo.length().toString()
                                cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=rel:1"
                                cmd.contains("__ADAM_DONE__") -> if (relayMode == "gemini403") {
                                    resilientDone(
                                        "__ADAM_RELAY_RC__=0\n__ADAM_RELAY_CODE__=403\n" +
                                            "__ADAM_RELAY_BODY_START__\n{\"error\":{\"message\":\"API key denied\"}}\n__ADAM_RELAY_BODY_END__\n",
                                    )
                                } else {
                                    resilientDone("__ADAM_RELAY_RC__=3\n__ADAM_RELAY_CODE__=000\n__ADAM_RELAY_ERR__=curl missing\n")
                                }
                                else -> ""
                            }
                            jsonResp(req, 200, JSONObject().put("exitCode", 0).put("result", out).toString())
                        }
                        else -> jsonResp(req, 404, "{}")
                    }
                }
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/direct")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.method == "POST" && path == "/upload/session/direct" -> {
                        directUploads.incrementAndGet()
                        jsonResp(
                            req,
                            200,
                            """{"file":{"name":"files/direct_ok","uri":"https://generativelanguage.googleapis.com/v1beta/files/direct_ok","mimeType":"video/mp4","state":"ACTIVE"}}""",
                        )
                    }
                    else -> jsonResp(req, 404, "{}")
                }
            }
            .build()

        val rt = runtimeWith(mockHttp)
        val tracker = FilesUploadRunTracker(
            relayConfig = DaytonaFilesRelayConfig(
                sandboxIdProvider = { "sb-err" },
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
            ),
        )

        val rejected = GeminiFilesClient.uploadFileResumable(
            rt, smallVideo, "video/mp4", "small_13mb.mp4", "AIzaBad", runTracker = tracker,
        )
        assertTrue(rejected.isFailure)
        assertEquals(0, directUploads.get())
        assertFalse(tracker.relayDisabledForRun.get())

        relayMode = "vm_missing_curl"
        val recovered = GeminiFilesClient.uploadFileResumable(
            rt, smallVideo, "video/mp4", "small_13mb.mp4", "AIzaGood", runTracker = tracker,
        ).getOrThrow()
        assertTrue(recovered.uri.endsWith("files/direct_ok"))
        assertEquals(1, directUploads.get())
        assertTrue(tracker.relayDisabledForRun.get())
    }

    @Test
    fun streamSingleRound_setsRetryableFalseWhenSecondKeyUploadFailsAndCapsAcrossRounds() = runBlocking {
        val dir = createTempDir()
        val bigFile = createDummyFile(dir, "huge.mp4", INLINE_ATTACHMENT_MAX_BYTES + 100_000L)
        val uploadAttempts = AtomicInteger(0)

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when {
                    req.method == "POST" && req.url.encodedPath == "/upload/v1beta/files" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/fail")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.method == "POST" && req.url.encodedPath == "/upload/session/fail" -> {
                        uploadAttempts.incrementAndGet()
                        jsonResp(req, 500, """{"error":{"message":"backend upload failed"}}""")
                    }
                    else -> jsonResp(req, 404, "{}")
                }
            }
            .build()

        val rt = runtimeWith(mockHttp)
        val contents = buildGeminiContents(
            messages = listOf(
                ChatMessage(
                    id = "u1",
                    role = "user",
                    content = "Edit video ini",
                    attachments = listOf(
                        Attachment(
                            id = "a1",
                            kind = "video",
                            name = "huge.mp4",
                            mimeType = "video/mp4",
                            size = bigFile.length(),
                            previewUri = bigFile.absolutePath,
                        ),
                    ),
                ),
            ),
            continueFrom = null,
        )
        val sharedTracker = FilesUploadRunTracker()

        val round1 = GeminiSseClientStreamSingleRound(
            runtime = rt,
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("Key1", "Key2"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
            filesUploadTracker = sharedTracker,
        )
        assertFalse(round1.ok)
        assertFalse(round1.retryable)
        assertTrue(sharedTracker.exhausted.get())
        assertEquals(2, uploadAttempts.get())

        // Subsequent round / Auto-Continue sharing tracker must NOT upload on Key3/Key4.
        val round2 = GeminiSseClientStreamSingleRound(
            runtime = rt,
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("Key3", "Key4"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
            filesUploadTracker = sharedTracker,
        )
        assertFalse(round2.ok)
        assertFalse(round2.retryable)
        assertEquals(2, uploadAttempts.get())
    }

    @Test
    fun streamSingleRound_stripsDeliveredMediaMarkerOnDirectKeyRotationInsteadOfReuploading() = runBlocking {
        val dir = createTempDir()
        val bigFile = createDummyFile(dir, "clip.mp4", INLINE_ATTACHMENT_MAX_BYTES + 100_000L)
        val uploadAttempts = AtomicInteger(0)
        var capturedRound2Body = ""

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/ok")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.method == "POST" && path == "/upload/session/ok" -> {
                        uploadAttempts.incrementAndGet()
                        jsonResp(
                            req,
                            200,
                            """{"file":{"name":"files/k1","uri":"https://generativelanguage.googleapis.com/v1beta/files/k1","mimeType":"video/mp4","state":"ACTIVE"}}""",
                        )
                    }
                    req.method == "POST" && path.endsWith(":streamGenerateContent") -> {
                        val b = Buffer()
                        req.body?.writeTo(b)
                        capturedRound2Body = b.readUtf8()
                        val sse = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}]}\n\n"
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(sse.toResponseBody("text/event-stream".toMediaType()))
                            .build()
                    }
                    else -> jsonResp(req, 404, "{}")
                }
            }
            .build()

        val rt = runtimeWith(mockHttp)
        val contents = buildGeminiContents(
            messages = listOf(
                ChatMessage(
                    id = "u1",
                    role = "user",
                    content = "Analisis video",
                    attachments = listOf(
                        Attachment(
                            id = "a1",
                            kind = "video",
                            name = "clip.mp4",
                            mimeType = "video/mp4",
                            size = bigFile.length(),
                            previewUri = bigFile.absolutePath,
                        ),
                    ),
                ),
            ),
            continueFrom = null,
        )
        val tracker = FilesUploadRunTracker()
        tracker.stagedRemotePathsByLocalPath[bigFile.absolutePath] = "/home/daytona/.adam-media/clip_a1.mp4"

        // Round 0 succeeds on Key1
        val r1 = GeminiSseClientStreamSingleRound(
            runtime = rt,
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("Key1"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
            filesUploadTracker = tracker,
        )
        assertTrue(r1.ok)
        assertEquals(1, uploadAttempts.get())
        tracker.deliveredMediaRounds.incrementAndGet()

        // Round 1 rotates to Key2 without Daytona relay: MUST strip marker instead of re-uploading from phone
        val r2 = GeminiSseClientStreamSingleRound(
            runtime = rt,
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("Key2"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
            filesUploadTracker = tracker,
        )
        assertTrue(r2.ok)
        assertEquals(1, uploadAttempts.get())
        assertTrue(capturedRound2Body.contains("Media Besar Sudah Dianalisis"))
        assertTrue(capturedRound2Body.contains("/home/daytona/.adam-media/clip_a1.mp4"))
        assertFalse(capturedRound2Body.contains("\"fileData\""))
    }

    @Test
    fun uploadClientTimeoutsAndRelayValidationContracts() {
        val rt = runtimeWith(OkHttpClient())
        assertEquals(600_000, rt.uploadClient.writeTimeoutMillis)
        assertEquals(300_000, rt.uploadClient.readTimeoutMillis)
        assertEquals(0, rt.uploadClient.callTimeoutMillis)
        assertFalse(rt.uploadClient.retryOnConnectionFailure)

        assertTrue(isDaytonaRelayEligibleMime("video/mp4"))
        assertTrue(isDaytonaRelayEligibleMime("audio/mpeg"))
        assertFalse(isDaytonaRelayEligibleMime("application/pdf"))

        assertTrue(isSafeResumableUploadUrl("https://generativelanguage.googleapis.com/upload/v1beta/files?upload_id=abc-123"))
        assertFalse(isSafeResumableUploadUrl("file:///etc/passwd"))
        assertFalse(isSafeResumableUploadUrl("https://example.com/\"bad"))
        assertFalse(isSafeResumableUploadUrl("https://example.com/bad\nurl"))
        assertFalse(isSafeResumableUploadUrl("https://example.com/bad url"))
    }
}
