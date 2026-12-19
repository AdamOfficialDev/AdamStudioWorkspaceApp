package com.adamstudio.workspace

import com.adamstudio.workspace.data.local.StudioRepository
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
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.transport.GeminiFilesClient
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES
import com.adamstudio.workspace.harness.transport.PENDING_FILE_UPLOAD_MARKER_KEY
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class HybridAttachmentFilesApiTest {

    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        GeminiFilesClient.clearCacheForTest()
    }

    @After
    fun tearDown() {
        GeminiFilesClient.clearCacheForTest()
        tempDirs.forEach { dir -> runCatching { dir.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun createTempDir(): File =
        Files.createTempDirectory("hybrid_att_test_").toFile().also { tempDirs.add(it) }

    private fun createChunkedFile(dir: File, name: String, sizeBytes: Long): File {
        val file = File(dir, name)
        val chunk = ByteArray(64 * 1024) { 0x42 }
        var remaining = sizeBytes
        FileOutputStream(file).use { out ->
            while (remaining > 0L) {
                val writeLen = minOf(chunk.size.toLong(), remaining).toInt()
                out.write(chunk, 0, writeLen)
                remaining -= writeLen
            }
        }
        return file
    }

    private fun runtimeWithHttp(http: OkHttpClient): HarnessRuntime = HarnessRuntime(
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
    fun buildGeminiContents_routesSmallInlineAndLargeToPendingFilesApiMarker() {
        val dir = createTempDir()
        val largeVideo = createChunkedFile(dir, "sample_13mb.mp4", INLINE_ATTACHMENT_MAX_BYTES + 1_000_000L)

        val smallAudio = Attachment(
            id = "att_small_audio",
            kind = "audio",
            name = "clip.mp3",
            mimeType = "audio/mpeg",
            size = 256L,
            data = "SGVsbG8=",
        )
        val largeAttachment = Attachment(
            id = "att_large_video",
            kind = "video",
            name = "demo.mp4",
            mimeType = "video/mp4",
            size = largeVideo.length(),
            data = null,
            previewUri = largeVideo.absolutePath,
        )

        val messages = listOf(
            ChatMessage(
                id = "m_old",
                role = "user",
                content = "Cek video lama",
                attachments = listOf(largeAttachment),
            ),
            ChatMessage(
                id = "m_a",
                role = "assistant",
                content = "Sudah dicek.",
            ),
            ChatMessage(
                id = "m_latest",
                role = "user",
                content = "Analisis audio kecil & video besar ini",
                attachments = listOf(smallAudio, largeAttachment),
            ),
        )

        val contents = buildGeminiContents(messages, continueFrom = null)
        assertEquals(3, contents.length())

        // Historical turn must use lightweight summary text
        val oldParts = contents.getJSONObject(0).getJSONArray("parts")
        assertTrue(oldParts.getJSONObject(1).getString("text").contains("Riwayat Media: demo.mp4"))

        // Latest turn: small -> inlineData, large -> pending upload marker
        val latestParts = contents.getJSONObject(2).getJSONArray("parts")
        assertTrue(latestParts.getJSONObject(1).has("inlineData"))
        val markerHolder = latestParts.getJSONObject(2)
        assertTrue(markerHolder.has(PENDING_FILE_UPLOAD_MARKER_KEY))
        assertFalse(markerHolder.has("inlineData"))
        val marker = markerHolder.getJSONObject(PENDING_FILE_UPLOAD_MARKER_KEY)
        assertEquals(largeVideo.absolutePath, marker.getString("localPath"))
        assertEquals("video/mp4", marker.getString("mimeType"))
        assertEquals("demo.mp4", marker.getString("displayName"))
    }

    @Test
    fun geminiFilesClient_resumableUploadPollsProcessingAndCachesPerKeyFingerprint() = runBlocking {
        val dir = createTempDir()
        val sampleFile = createChunkedFile(dir, "clip_test.mp4", 65_536L)
        val startCalls = AtomicInteger(0)
        val uploadCalls = AtomicInteger(0)
        val pollCalls = AtomicInteger(0)

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> {
                        val n = startCalls.incrementAndGet()
                        assertEquals("resumable", req.header("X-Goog-Upload-Protocol"))
                        assertEquals("start", req.header("X-Goog-Upload-Command"))
                        assertEquals(sampleFile.length().toString(), req.header("X-Goog-Upload-Header-Content-Length"))
                        assertEquals("video/mp4", req.header("X-Goog-Upload-Header-Content-Type"))
                        val keyUsed = req.header("x-goog-api-key")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/$n?key=$keyUsed")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.startsWith("/upload/session/") -> {
                        uploadCalls.incrementAndGet()
                        assertEquals("upload, finalize", req.header("X-Goog-Upload-Command"))
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        assertEquals(sampleFile.length(), buf.size)
                        val keyUsed = req.url.queryParameter("key").orEmpty()
                        val json = """{"file":{"name":"files/id_$keyUsed","uri":"https://generativelanguage.googleapis.com/v1beta/files/id_$keyUsed","mimeType":"video/mp4","state":"PROCESSING"}}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path.startsWith("/v1beta/files/") -> {
                        val p = pollCalls.incrementAndGet()
                        val state = if (p == 1) "PROCESSING" else "ACTIVE"
                        val fileId = path.substringAfter("/v1beta/")
                        val json = """{"name":"$fileId","uri":"https://generativelanguage.googleapis.com/v1beta/$fileId","mimeType":"video/mp4","state":"$state"}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${req.method} ${req.url}")
                }
            }
            .build()

        val rt = runtimeWithHttp(mockHttp)

        // Upload 1 with KeyA (should poll twice: PROCESSING -> ACTIVE)
        val res1 = GeminiFilesClient.uploadFileResumable(rt, sampleFile, "video/mp4", "clip.mp4", "AIzaKeyAlpha").getOrThrow()
        assertEquals("ACTIVE", res1.state)
        assertTrue(res1.uri.endsWith("files/id_AIzaKeyAlpha"))
        assertEquals(1, startCalls.get())
        assertEquals(1, uploadCalls.get())
        assertEquals(2, pollCalls.get())

        // Repeat with KeyA -> must hit sessionCache without extra network calls
        val res1Cached = GeminiFilesClient.uploadFileResumable(rt, sampleFile, "video/mp4", "clip.mp4", "AIzaKeyAlpha").getOrThrow()
        assertEquals(res1.uri, res1Cached.uri)
        assertEquals(1, startCalls.get())
        assertEquals(1, uploadCalls.get())

        // Upload with KeyB -> distinct keyFingerprint must trigger fresh upload owned by KeyB
        val res2 = GeminiFilesClient.uploadFileResumable(rt, sampleFile, "video/mp4", "clip.mp4", "AIzaKeyBeta").getOrThrow()
        assertTrue(res2.uri.endsWith("files/id_AIzaKeyBeta"))
        assertEquals(2, startCalls.get())
        assertEquals(2, uploadCalls.get())
    }

    @Test
    fun streamSingleRound_resolvesPendingFileAndReuploadsOnKeyRotation429() = runBlocking {
        val dir = createTempDir()
        val bigFile = createChunkedFile(dir, "podcast_13mb.mp3", INLINE_ATTACHMENT_MAX_BYTES + 1_000_000L)
        val streamAttempt = AtomicInteger(0)
        val uploadKeysSeen = CopyOnWriteArrayList<String>()
        val streamKeysSeen = CopyOnWriteArrayList<String>()
        val streamFileUrisSeen = CopyOnWriteArrayList<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> {
                        val key = req.header("x-goog-api-key")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/$key")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.startsWith("/upload/session/") -> {
                        val key = path.substringAfterLast('/')
                        uploadKeysSeen.add(key)
                        val json = """{"file":{"name":"files/$key","uri":"https://generativelanguage.googleapis.com/v1beta/files/$key","mimeType":"audio/mpeg","state":"ACTIVE"}}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.endsWith(":streamGenerateContent") -> {
                        val key = req.header("x-goog-api-key").orEmpty()
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        val bodyJson = JSONObject(buf.readUtf8())
                        val parts = bodyJson.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
                        val filePart = parts.getJSONObject(1)
                        assertFalse(filePart.has(PENDING_FILE_UPLOAD_MARKER_KEY))
                        val fileUri = filePart.getJSONObject("fileData").getString("fileUri")
                        streamKeysSeen.add(key)
                        streamFileUrisSeen.add(fileUri)

                        // KeyPoolCooldownManager initializes roundRobinCursor randomly,
                        // so trigger 429 on whichever key is tried first.
                        if (streamAttempt.incrementAndGet() == 1) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(429)
                                .message("Too Many Requests")
                                .body("""{"error":{"message":"Quota exceeded"}}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        } else {
                            val sse = """data: {"candidates":[{"content":{"parts":[{"text":"Audio besar diproses"}]},"finishReason":"STOP"}]}""" + "\n\n"
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(sse.toResponseBody("text/event-stream".toMediaType()))
                                .build()
                        }
                    }
                    else -> error("Unexpected request: ${req.method} ${req.url}")
                }
            }
            .build()

        val contents = buildGeminiContents(
            messages = listOf(
                ChatMessage(
                    id = "u1",
                    role = "user",
                    content = "Ringkas audio ini",
                    attachments = listOf(
                        Attachment(
                            id = "a1",
                            kind = "audio",
                            name = "podcast_13mb.mp3",
                            mimeType = "audio/mpeg",
                            size = bigFile.length(),
                            data = null,
                            previewUri = bigFile.absolutePath,
                        ),
                    ),
                ),
            ),
            continueFrom = null,
        )

        val deltas = StringBuilder()
        val res = GeminiSseClientStreamSingleRound(
            runtime = runtimeWithHttp(mockHttp),
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("KeyFirst429", "KeySecondOk"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = object : GeminiStreamCallbacks by noOpCallbacks {
                override fun onDelta(text: String) {
                    deltas.append(text)
                }
            },
        )

        assertTrue("Expected retry after 429 to succeed, error=${res.errorMessage}", res.ok)
        assertEquals("Audio besar diproses", deltas.toString())
        assertEquals(2, streamKeysSeen.size)
        assertEquals(setOf("KeyFirst429", "KeySecondOk"), streamKeysSeen.toSet())
        assertEquals(streamKeysSeen.toList(), uploadKeysSeen.toList())
        assertEquals(
            streamKeysSeen.map { "https://generativelanguage.googleapis.com/v1beta/files/$it" },
            streamFileUrisSeen.toList(),
        )
    }

    @Test
    fun roomDatabase_readAttachmentBase64GuardsLargeDiskFiles() {
        val dir = createTempDir()
        val attDir = File(dir, "attachments").apply { mkdirs() }
        val smallFile = File(attDir, "small.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val hugeFile = createChunkedFile(attDir, "huge_17mb.mp4", 17_000_000L)

        val smallAtt = Attachment(
            id = "small",
            kind = "audio",
            name = "small.mp3",
            mimeType = "audio/mpeg",
            size = smallFile.length(),
            data = null,
            previewUri = smallFile.absolutePath,
        )
        val hugeAtt = Attachment(
            id = "huge",
            kind = "video",
            name = "huge_17mb.mp4",
            mimeType = "video/mp4",
            size = hugeFile.length(),
            data = null,
            previewUri = hugeFile.absolutePath,
        )

        assertNotNull(StudioRepository.readAttachmentBase64(smallAtt, allowedDir = attDir))
        assertNull(StudioRepository.readAttachmentBase64(hugeAtt, allowedDir = attDir))
    }

    @Test
    fun buildGeminiContents_skipsGeminiFilesApiForLargeVideoWhenVmClipperEnabled() {
        val dir = createTempDir()
        val largeVideo = createChunkedFile(dir, "raw_podcast_31mb.mp4", INLINE_ATTACHMENT_MAX_BYTES + 2_000_000L)
        val rawVideoAtt = Attachment(
            id = "att_raw_1",
            kind = "video",
            name = "raw_podcast_31mb.mp4",
            mimeType = "video/mp4",
            size = largeVideo.length(),
            data = null,
            previewUri = largeVideo.absolutePath,
            durationSec = 95,
        )
        val messages = listOf(
            ChatMessage(
                id = "u1",
                role = "user",
                content = "Editkan video ini untuk TikTok",
                attachments = listOf(rawVideoAtt),
            ),
        )

        val contents = buildGeminiContents(
            messages = messages,
            continueFrom = null,
            skipRawVideoUploadForVmClipper = true,
        )
        val parts = contents.getJSONObject(0).getJSONArray("parts")
        val mediaPart = parts.getJSONObject(1)
        assertFalse(mediaPart.has(PENDING_FILE_UPLOAD_MARKER_KEY))
        assertFalse(mediaPart.has("inlineData"))
        val text = mediaPart.getString("text")
        assertTrue(text.contains("sandbox_video_clipper"))
        assertTrue(text.contains("att_raw_1"))
        assertTrue(text.contains("raw_podcast_31mb.mp4"))
    }

    @Test
    fun streamSingleRound_capsFilesApiUploadKeyAttemptsAtTwoAcrossLargeKeyPool() = runBlocking {
        val dir = createTempDir()
        val bigFile = createChunkedFile(dir, "big_video.mp4", INLINE_ATTACHMENT_MAX_BYTES + 1_000_000L)
        val uploadKeysSeen = CopyOnWriteArrayList<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> {
                        val key = req.header("x-goog-api-key")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/$key")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.startsWith("/upload/session/") -> {
                        val key = path.substringAfterLast('/')
                        uploadKeysSeen.add(key)
                        val json = """{"file":{"name":"files/$key","uri":"https://generativelanguage.googleapis.com/v1beta/files/$key","mimeType":"video/mp4","state":"ACTIVE"}}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.endsWith(":streamGenerateContent") -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(429)
                            .message("Too Many Requests")
                            .body("""{"error":{"message":"Quota exceeded"}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${req.method} ${req.url}")
                }
            }
            .build()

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
                            name = "big_video.mp4",
                            mimeType = "video/mp4",
                            size = bigFile.length(),
                            data = null,
                            previewUri = bigFile.absolutePath,
                        ),
                    ),
                ),
            ),
            continueFrom = null,
        )

        val res = GeminiSseClientStreamSingleRound(
            runtime = runtimeWithHttp(mockHttp),
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("Key1", "Key2", "Key3", "Key4", "Key5"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
        )

        assertFalse(res.ok)
        assertFalse(res.retryable)
        assertEquals(2, uploadKeysSeen.size)
        assertTrue(res.errorMessage.orEmpty().contains("2 API key"))
    }

    @Test
    fun streamSingleRound_doesNotRotateOrCooldownOnMediaProcessingFailure() = runBlocking {
        val dir = createTempDir()
        val bigFile = createChunkedFile(dir, "bad_video.mp4", INLINE_ATTACHMENT_MAX_BYTES + 500_000L)
        val uploadKeysSeen = CopyOnWriteArrayList<String>()

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/upload/v1beta/files" -> {
                        val key = req.header("x-goog-api-key")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/$key")
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "POST" && path.startsWith("/upload/session/") -> {
                        val key = path.substringAfterLast('/')
                        uploadKeysSeen.add(key)
                        val json = """{"file":{"name":"files/$key","uri":"https://generativelanguage.googleapis.com/v1beta/files/$key","mimeType":"video/mp4","state":"FAILED"}}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${req.method} ${req.url}")
                }
            }
            .build()

        val rt = runtimeWithHttp(mockHttp)
        val contents = buildGeminiContents(
            messages = listOf(
                ChatMessage(
                    id = "u1",
                    role = "user",
                    content = "Analisis video rusak",
                    attachments = listOf(
                        Attachment(
                            id = "a1",
                            kind = "video",
                            name = "bad_video.mp4",
                            mimeType = "video/mp4",
                            size = bigFile.length(),
                            data = null,
                            previewUri = bigFile.absolutePath,
                        ),
                    ),
                ),
            ),
            continueFrom = null,
        )

        val res = GeminiSseClientStreamSingleRound(
            runtime = rt,
            targetModel = "gemini-2.5-flash",
            apiKeys = listOf("KeyAlpha", "KeyBeta"),
            contents = contents,
            systemInstruction = "sys",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.OFF,
            functionDeclarations = null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            callbacks = noOpCallbacks,
        )

        assertFalse(res.ok)
        assertFalse(res.retryable)
        assertEquals(1, uploadKeysSeen.size)
        assertFalse(rt.keyPoolManager.getKeyState(uploadKeysSeen.first()).cooling)
    }

    @Test
    fun geminiFilesClient_resumesPollingForCachedProcessingUploadWithoutReuploading() = runBlocking {
        val dir = createTempDir()
        val sampleFile = createChunkedFile(dir, "slow_video.mp4", 65_536L)
        val uploadCalls = AtomicInteger(0)
        val pollCalls = AtomicInteger(0)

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
                        .addHeader("X-Goog-Upload-URL", "https://generativelanguage.googleapis.com/upload/session/slow")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.method == "POST" && path == "/upload/session/slow" -> {
                        uploadCalls.incrementAndGet()
                        val json = """{"file":{"name":"files/slow123","uri":"https://generativelanguage.googleapis.com/v1beta/files/slow123","mimeType":"video/mp4","state":"PROCESSING"}}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path == "/v1beta/files/slow123" -> {
                        val state = if (pollCalls.incrementAndGet() >= 2) "ACTIVE" else "PROCESSING"
                        val json = """{"name":"files/slow123","uri":"https://generativelanguage.googleapis.com/v1beta/files/slow123","mimeType":"video/mp4","state":"$state"}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> error("Unexpected request: ${req.method} ${req.url}")
                }
            }
            .build()

        val rt = runtimeWithHttp(mockHttp)
        // First upload succeeds HTTP transfer, times out after 1 poll while still PROCESSING
        val first = GeminiFilesClient.uploadFileResumable(
            rt, sampleFile, "video/mp4", "slow.mp4", "AIzaSlow", maxPolls = 1,
        )
        assertTrue(first.isFailure)
        val firstErr = first.exceptionOrNull()
        assertTrue(firstErr is com.adamstudio.workspace.harness.transport.GeminiFileProcessingException)
        assertTrue((firstErr as com.adamstudio.workspace.harness.transport.GeminiFileProcessingException).isTimeout)
        assertEquals(1, uploadCalls.get())
        assertEquals(1, pollCalls.get())

        // Retry with same key must resume polling without re-uploading the file bytes
        val resumed = GeminiFilesClient.uploadFileResumable(
            rt, sampleFile, "video/mp4", "slow.mp4", "AIzaSlow", maxPolls = 3,
        ).getOrThrow()
        assertEquals("ACTIVE", resumed.state)
        assertTrue(resumed.uri.endsWith("files/slow123"))
        assertEquals(1, uploadCalls.get())
        assertEquals(2, pollCalls.get())

        // Subsequent call hits ACTIVE cache directly with zero extra network calls
        val cached = GeminiFilesClient.uploadFileResumable(
            rt, sampleFile, "video/mp4", "slow.mp4", "AIzaSlow",
        ).getOrThrow()
        assertEquals(resumed.uri, cached.uri)
        assertEquals(1, uploadCalls.get())
        assertEquals(2, pollCalls.get())
    }
}
