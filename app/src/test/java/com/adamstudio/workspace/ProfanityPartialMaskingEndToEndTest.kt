package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.WhisperWord
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfanityPartialMaskingEndToEndTest {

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

    private fun geminiTextResponse(text: String): String = JSONObject()
        .put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", text)),
                    ),
                ),
            ),
        )
        .toString()

    private fun remotionWorkspace(sandboxId: String = "sb-profanity-1"): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Profanity Test",
            port = 5173,
        )
        return ws.copy(projectId = "proj-profanity-1", daytonaSandboxId = sandboxId)
    }

    @Test
    fun partialMaskingHelpers_maskOnly1To2MiddleLettersAndNeverEraseWords() {
        assertEquals("f*", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("fu"))
        assertEquals("a*s", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("ass"))
        assertEquals("f*ck", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("fuck"))
        assertEquals("be*at", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("bejat"))
        assertEquals("go**ok", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("goblok"))
        assertEquals("\"go**ok!\"", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("\"goblok!\""))
        assertEquals("baj**gan", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("bajingan"))
        assertEquals("a", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("a"))

        // Already partially masked tokens must not be double-masked
        assertEquals("gob*ok", SingleTurnAiService.maskWordPartiallyPreservingPunctuation("gob*ok"))

        // Pure-star / bracket censor placeholders recover letters from original word (1-2 stars)
        assertEquals("go**ok", SingleTurnAiService.normalizePartialCensorReplacement("******", "goblok"))
        assertEquals("go**ok!", SingleTurnAiService.normalizePartialCensorReplacement("[censored]", "goblok!"))
        assertEquals("to*ol", SingleTurnAiService.normalizePartialCensorReplacement("[sensor]", "tolol"))
        assertEquals("go**ok!", SingleTurnAiService.normalizePartialCensorReplacement("g****k!", "goblok!"))
        assertEquals("dasar go**ok", SingleTurnAiService.normalizePartialCensorReplacement("dasar ******", "dasar goblok"))

        // Gemini already masked partially or translated -> preserve directly
        assertEquals("gob*ok", SingleTurnAiService.normalizePartialCensorReplacement("gob*ok", "goblok"))
        assertEquals("ta*i", SingleTurnAiService.normalizePartialCensorReplacement("ta*i", "shit"))
    }

    @Test
    fun applyCaptionProofreadPatches_normalizesOverCensoringAndPreservesTimestamps() {
        val original = listOf(
            WhisperWord("Dasar", 0.10, 0.40, 0.95),
            WhisperWord("goblok", 0.42, 0.85, 0.92),
            WhisperWord("[ __ ]", 0.88, 1.25, 0.30),
            WhisperWord("tolol!", 1.28, 1.70, 0.88),
            WhisperWord("hmm", 1.75, 1.92, 0.20),
        )
        val rawPatches = """
            [
              {"i": 1, "t": "******"},
              {"i": 2, "t": "anj*ng"},
              {"i": 3, "t": "[censored]"},
              {"i": 4, "t": ""}
            ]
        """.trimIndent()

        val (patched, count) = SingleTurnAiService.applyCaptionProofreadPatches(
            words = original,
            rawJsonResponse = rawPatches,
            censorProfanity = true,
        )
        assertEquals(4, count)
        assertEquals(4, patched.size)
        assertEquals("Dasar", patched[0].text)
        assertEquals("go**ok", patched[1].text)
        assertEquals(0.42, patched[1].startSec, 0.001)
        assertEquals(0.85, patched[1].endSec, 0.001)
        assertEquals("anj*ng", patched[2].text)
        assertEquals("to*ol!", patched[3].text)
        assertEquals(1.28, patched[3].startSec, 0.001)

        // When censorProfanity=false, replacements are passed literally
        val (uncensored, _) = SingleTurnAiService.applyCaptionProofreadPatches(
            words = listOf(WhisperWord("goblok", 0.1, 0.4, 0.9)),
            rawJsonResponse = """[{"i":0,"t":"******"}]""",
            censorProfanity = false,
        )
        assertEquals("******", uncensored.single().text)
    }

    @Test
    fun proofreadWhisperCaptionsWithAudio_enforcesContextualPartialMaskingOverHttp() = runBlocking {
        val promptsSent = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = JSONObject(buf.readUtf8())
                val promptText = reqJson.getJSONArray("contents")
                    .getJSONObject(0)
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                promptsSent.add(promptText)

                val patches = if (promptText.contains("DETEKSI KATA KASAR OTOMATIS")) {
                    """[{"i":1,"t":"gob*ok"},{"i":2,"t":"******"}]"""
                } else {
                    """[{"i":0,"t":"Gua"}]"""
                }
                jsonResp(req, 200, geminiTextResponse(patches))
            }
            .build()

        val runtime = makeRuntime(http)
        val mp3B64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        val words = listOf(
            WhisperWord("Kua", 0.10, 0.30, 0.50),
            WhisperWord("goblok", 0.35, 0.70, 0.91),
            WhisperWord("anjing!", 0.75, 1.15, 0.89),
        )

        val resEnabled = SingleTurnAiService.proofreadWhisperCaptionsWithAudio(
            runtime = runtime,
            mp3Base64 = mp3B64,
            words = words,
            languageHint = "id (terjemahkan bila perlu)",
            contextPrompt = null,
            rawApiKeys = "AIzaMockKey1",
            model = "gemini-2.5-flash",
            censorProfanity = true,
        ).getOrThrow()

        assertTrue(promptsSent.last().contains("HANYA 1 sampai 2 huruf"))
        assertTrue(promptsSent.last().contains("TANPA DAFTAR KAKU"))
        assertEquals(2, resEnabled.correctionsApplied)
        assertEquals("gob*ok", resEnabled.words[1].text)
        assertEquals("an**ng!", resEnabled.words[2].text)
        assertEquals(0.35, resEnabled.words[1].startSec, 0.001)
        assertEquals(1.15, resEnabled.words[2].endSec, 0.001)

        val resDisabled = SingleTurnAiService.proofreadWhisperCaptionsWithAudio(
            runtime = runtime,
            mp3Base64 = mp3B64,
            words = words,
            languageHint = "id",
            contextPrompt = null,
            rawApiKeys = "AIzaMockKey1",
            model = "gemini-2.5-flash",
            censorProfanity = false,
        ).getOrThrow()

        assertFalse(promptsSent.last().contains("DETEKSI KATA KASAR OTOMATIS"))
        assertEquals("Gua", resDisabled.words[0].text)
        assertEquals("goblok", resDisabled.words[1].text)
    }

    @Test
    fun transcribeWavAudio_viaGeminiEngine_requestsContextualPartialMasking() = runBlocking {
        val prompts = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val promptText = JSONObject(buf.readUtf8())
                    .getJSONArray("contents")
                    .getJSONObject(0)
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                prompts.add(promptText)
                val outText = if (promptText.contains("sensor bintang sebagian")) {
                    "Anj*ng keren banget yu ai yu eks nya"
                } else {
                    "Anjing keren banget"
                }
                jsonResp(req, 200, geminiTextResponse(outText))
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )
        val defaultRes = engine.transcribeWavAudio(
            wavBytes = ByteArray(64),
            rawApiKeys = "AIzaMockKey1",
            model = "gemini-2.5-flash",
        ).getOrThrow()

        assertTrue(prompts.last().contains("sensor bintang sebagian"))
        assertTrue(prompts.last().contains("HANYA 1 sampai 2 huruf"))
        assertEquals("Anj*ng keren banget UI/UX nya", defaultRes)

        val rawRes = engine.transcribeWavAudio(
            wavBytes = ByteArray(64),
            rawApiKeys = "AIzaMockKey1",
            model = "gemini-2.5-flash",
            censorProfanity = false,
        ).getOrThrow()

        assertFalse(prompts.last().contains("sensor bintang sebagian"))
        assertEquals("Anjing keren banget", rawRes)
    }

    @Test
    fun sandboxVideoClipper_transcribe_writesPartialMaskedCaptionsAndHonorsCensorToggle() = runBlocking {
        val geminiPrompts = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path.endsWith("/sandbox/sb-profanity-1") ->
                        jsonResp(req, 200, """{"id":"sb-profanity-1","state":"started"}""")
                    path.endsWith("/toolbox-proxy-url") ->
                        jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command", "")
                        when {
                            cmd.contains("__ADAM_HOME__") ->
                                jsonResp(req, 200, """{"exitCode":0,"result":"__ADAM_HOME__/home/daytona__ADAM_HOME__"}""")
                            cmd.contains("__ADAM_WHISPER_START__") ->
                                jsonResp(
                                    req,
                                    200,
                                    """{"exitCode":0,"result":"__ADAM_WHISPER_START__\n{\"model\":\"small\",\"language\":\"id\",\"languageProbability\":0.98,\"durationSec\":2.1,\"text\":\"Dasar goblok banget\",\"words\":[{\"text\":\"Dasar\",\"startSec\":0.1,\"endSec\":0.5,\"confidence\":0.96},{\"text\":\"goblok\",\"startSec\":0.55,\"endSec\":1.05,\"confidence\":0.92},{\"text\":\"banget\",\"startSec\":1.10,\"endSec\":1.60,\"confidence\":0.94}],\"captionsCount\":3,\"avgConfidence\":0.94,\"audioPreprocessed\":true,\"usedVadFallback\":false}\n__ADAM_WHISPER_END__"}""",
                                )
                            cmd.contains("__ADAM_AUDIO_B64_START__") ->
                                jsonResp(
                                    req,
                                    200,
                                    """{"exitCode":0,"result":"__ADAM_AUDIO_B64_START__\n${Base64.getEncoder().encodeToString(ByteArray(48) { (it % 120).toByte() })}\n__ADAM_AUDIO_B64_END__"}""",
                                )
                            else -> jsonResp(req, 200, """{"exitCode":0,"result":""}""")
                        }
                    }
                    path.contains(":generateContent") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val promptText = JSONObject(buf.readUtf8())
                            .getJSONArray("contents")
                            .getJSONObject(0)
                            .getJSONArray("parts")
                            .getJSONObject(0)
                            .getString("text")
                        geminiPrompts.add(promptText)
                        val patch = if (promptText.contains("DETEKSI KATA KASAR OTOMATIS")) {
                            """[{"i":1,"t":"gob*ok"}]"""
                        } else {
                            "[]"
                        }
                        jsonResp(req, 200, geminiTextResponse(patch))
                    }
                    else -> jsonResp(req, 200, """{"ok":true}""")
                }
            }
            .build()

        // Declaration includes censorProfanity parameter
        val caps = HarnessCapabilities(
            workspace = remotionWorkspace(),
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "transcribe video dengan sensor bintang",
            isReanimate = true,
        )
        val decl = SandboxVideoClipperTool.declaration(caps)
        val props = decl.getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props.has("censorProfanity"))

        var latestWs = remotionWorkspace()
        val ctx = HarnessToolContext(
            runtime = makeRuntime(http),
            workspace = latestWs,
            githubProject = null,
            attachmentFiles = emptyMap(),
            mediaAttachments = emptyList(),
            settings = AppSettings(
                apiKey = "AIzaMockKey1",
                daytonaApiKey = "daytona-mock-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
            ),
            preferredModel = "gemini-2.5-flash",
            deferVmSync = true,
            onWorkspaceUpdate = { updated -> latestWs = updated },
        )

        val res = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "transcribe")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("writeCaptionsTs", true),
            ctx,
        )
        assertTrue(res.ok)
        assertTrue(res.json.getBoolean("aiProofreadApplied"))
        assertTrue(res.json.getBoolean("censorProfanity"))
        assertTrue(res.json.getBoolean("censorProfanityApplied"))
        assertEquals("Dasar gob*ok banget", res.json.getString("text"))

        val capTs = latestWs.files["src/remotion/captions.ts"]?.content
        assertNotNull(capTs)
        assertTrue(capTs!!.contains("gob*ok"))
        assertFalse(capTs.contains("goblok"))
        assertTrue(geminiPrompts.last().contains("DETEKSI KATA KASAR OTOMATIS"))

        // Explicit censorProfanity = false disables masking
        val resUncensored = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "transcribe")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("censorProfanity", false),
            ctx,
        )
        assertTrue(resUncensored.ok)
        assertFalse(resUncensored.json.getBoolean("censorProfanity"))
        assertFalse(resUncensored.json.getBoolean("censorProfanityApplied"))
        assertEquals("Dasar goblok banget", resUncensored.json.getString("text"))
        assertFalse(geminiPrompts.last().contains("DETEKSI KATA KASAR OTOMATIS"))
    }

    @Test
    fun sandboxVideoClipper_transcribe_shiftsTimestampsAndSurfacesMissingKeyOrHttpErrorsHonestly() = runBlocking {
        var simulateGemini500 = false
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path.endsWith("/sandbox/sb-profanity-2") ->
                        jsonResp(req, 200, """{"id":"sb-profanity-2","state":"started"}""")
                    path.endsWith("/toolbox-proxy-url") ->
                        jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command", "")
                        when {
                            cmd.contains("__ADAM_HOME__") ->
                                jsonResp(req, 200, """{"exitCode":0,"result":"__ADAM_HOME__/home/daytona__ADAM_HOME__"}""")
                            cmd.contains("__ADAM_WHISPER_START__") ->
                                jsonResp(
                                    req,
                                    200,
                                    """{"exitCode":0,"result":"__ADAM_WHISPER_START__\n{\"model\":\"small\",\"language\":\"id\",\"languageProbability\":0.99,\"durationSec\":14.0,\"text\":\"Eh goblok!\",\"words\":[{\"text\":\"Eh\",\"startSec\":10.10,\"endSec\":10.40,\"confidence\":0.96},{\"text\":\"goblok!\",\"startSec\":10.55,\"endSec\":11.05,\"confidence\":0.91}],\"captionsCount\":2,\"avgConfidence\":0.935,\"audioPreprocessed\":true,\"usedVadFallback\":false}\n__ADAM_WHISPER_END__"}""",
                                )
                            cmd.contains("__ADAM_AUDIO_B64_START__") ->
                                jsonResp(
                                    req,
                                    200,
                                    """{"exitCode":0,"result":"__ADAM_AUDIO_B64_START__\n${Base64.getEncoder().encodeToString(ByteArray(48) { (it % 100).toByte() })}\n__ADAM_AUDIO_B64_END__"}""",
                                )
                            else -> jsonResp(req, 200, """{"exitCode":0,"result":""}""")
                        }
                    }
                    path.contains(":generateContent") -> {
                        if (simulateGemini500) {
                            jsonResp(req, 500, """{"error":{"code":500,"message":"Internal error"}}""")
                        } else {
                            // Gemini over-censored as full stars -> defensive guard must restore partial 1-2 star form
                            jsonResp(req, 200, geminiTextResponse("""[{"i":1,"t":"*******"}]"""))
                        }
                    }
                    else -> jsonResp(req, 200, """{"ok":true}""")
                }
            }
            .build()

        var latestWs = remotionWorkspace("sb-profanity-2")
        val baseCtx = HarnessToolContext(
            runtime = makeRuntime(http),
            workspace = latestWs,
            githubProject = null,
            attachmentFiles = emptyMap(),
            mediaAttachments = emptyList(),
            settings = AppSettings(
                apiKey = "AIzaMockKey1",
                daytonaApiKey = "daytona-mock-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
            ),
            preferredModel = "gemini-2.5-flash",
            deferVmSync = true,
            onWorkspaceUpdate = { updated -> latestWs = updated },
        )

        // 1. Range transcribe + shiftByStartSec + full-star recovery into partial masking
        val shiftedRes = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "transcribe")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("startSec", 10.0)
                .put("endSec", 14.0)
                .put("shiftByStartSec", true)
                .put("writeCaptionsTs", true),
            baseCtx,
        )
        assertTrue(shiftedRes.ok)
        assertTrue(shiftedRes.json.getBoolean("censorProfanityApplied"))
        assertEquals("Eh go**ok!", shiftedRes.json.getString("text"))
        val shiftedWords = shiftedRes.json.getJSONArray("words")
        assertEquals("go**ok!", shiftedWords.getJSONObject(1).getString("text"))
        assertEquals(0.55, shiftedWords.getJSONObject(1).getDouble("startSec"), 0.01)
        assertEquals(1.05, shiftedWords.getJSONObject(1).getDouble("endSec"), 0.01)
        val capTs = latestWs.files["src/remotion/captions.ts"]?.content.orEmpty()
        assertTrue(capTs.contains("go**ok!"))
        assertTrue(capTs.contains("\"startMs\": 550"))

        // 2. Missing Gemini API key -> honest note & censorProfanityApplied=false
        val noKeyCtx = baseCtx.copy(settings = baseCtx.settings.copy(apiKey = ""))
        val noKeyRes = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "transcribe")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4"),
            noKeyCtx,
        )
        assertTrue(noKeyRes.ok)
        assertFalse(noKeyRes.json.getBoolean("aiProofreadApplied"))
        assertFalse(noKeyRes.json.getBoolean("censorProfanityApplied"))
        assertTrue(noKeyRes.json.getString("aiProofreadNote").contains("API Key Gemini kosong"))

        // 3. Gemini HTTP 500 error -> honest failure reported on SingleTurnAiService & tool note
        simulateGemini500 = true
        val httpErrRes = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "transcribe")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4"),
            baseCtx,
        )
        assertTrue(httpErrRes.ok)
        assertFalse(httpErrRes.json.getBoolean("aiProofreadApplied"))
        assertFalse(httpErrRes.json.getBoolean("censorProfanityApplied"))
        assertTrue(httpErrRes.json.getString("aiProofreadNote").contains("HTTP 500"))

        val directWavFail = SingleTurnAiService.transcribeWavAudio(
            runtime = makeRuntime(http),
            wavBytes = ByteArray(32),
            rawApiKeys = "AIzaMockKey1",
            model = "gemini-2.5-flash",
        )
        assertTrue(directWavFail.isFailure)
    }

    @Test
    fun systemPromptCatalog_documentsContextualPartialProfanityMasking() {
        val reanimateSkill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(reanimateSkill.contains("censorProfanity=true"))
        assertTrue(reanimateSkill.contains("1–2 huruf tengah dengan `*`"))
    }
}
