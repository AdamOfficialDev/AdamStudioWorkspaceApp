package com.adamstudio.workspace

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeWave2HarnessTool
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionCaptionCue
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.DEFERRABLE_VM_SYNC_TOOLS
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.ui.dialogs.RemotionRenderDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class VoiceoverAudioSyncEndToEndTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private data class RecordedCall(
        val url: String,
        val path: String,
        val body: String,
    )

    private fun buildTonePcm16(durationSec: Double, sampleRate: Int = 24_000, freqHz: Double = 320.0): ByteArray {
        val samples = (durationSec * sampleRate).roundToInt().coerceAtLeast(sampleRate / 10)
        val buf = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val v = (sin(2.0 * PI * freqHz * i / sampleRate) * 14000.0).roundToInt().toShort()
            buf.putShort(v)
        }
        return buf.array()
    }

    private fun buildTtsSuccessJson(pcmBytes: ByteArray, sampleRate: Int = 24_000): String {
        val b64 = Base64.getEncoder().encodeToString(pcmBytes)
        return JSONObject()
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", "audio/L16;codec=pcm;rate=$sampleRate")
                                        .put("data", b64),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            .toString()
    }

    private fun buildCompressedAudioSuccessJson(bytes: ByteArray, mimeType: String = "audio/mpeg"): String {
        val b64 = Base64.getEncoder().encodeToString(bytes)
        return JSONObject()
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", mimeType)
                                        .put("data", b64),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            .toString()
    }

    private fun buildRecordingEngine(
        calls: MutableList<RecordedCall>,
        responder: (RecordedCall) -> Pair<Int, String>,
    ): GeminiEngine {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val call = RecordedCall(
                    url = req.url.toString(),
                    path = req.url.encodedPath,
                    body = buf.readUtf8(),
                )
                calls.add(call)
                val (code, bodyText) = responder(call)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(bodyText.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )
    }

    @Test
    fun voiceoverIsNeverDeferredWhileBgmAndSfxRemainDeferrable() {
        assertFalse(
            "DEFERRABLE_VM_SYNC_TOOLS must not globally defer generate_remotion_audio",
            "generate_remotion_audio" in DEFERRABLE_VM_SYNC_TOOLS,
        )
        assertFalse(HarnessToolRegistry.isDeferrableVmSync("generate_remotion_audio", JSONObject().put("kind", "voiceover")))
        assertFalse(HarnessToolRegistry.isDeferrableVmSync("generate_remotion_audio", JSONObject().put("kind", "tts")))
        assertFalse(HarnessToolRegistry.isDeferrableVmSync("generate_remotion_audio", JSONObject().put("kind", "narration")))
        assertTrue(HarnessToolRegistry.isDeferrableVmSync("generate_remotion_audio", JSONObject().put("kind", "bgm")))
        assertTrue(HarnessToolRegistry.isDeferrableVmSync("generate_remotion_audio", JSONObject().put("kind", "sfx")))
    }

    @Test
    fun stripTagsChunkingConcatAndWavDurationHandleEdgeCases() {
        val raw = "Eh bro, <short pause> ini tuh keren banget! <laugh> Serius deh , gak bohong <breath>."
        val stripped = RemotionAudioGenerator.stripInlineTtsTags(raw)
        assertEquals("Eh bro, ini tuh keren banget! Serius deh, gak bohong.", stripped)

        val cues = RemotionAudioGenerator.buildWordCaptionCues(raw, durationSec = 4.0)
        assertTrue("Captions must never contain angle-bracket TTS tags: $cues", cues.none { it.text.contains('<') || it.text.contains('>') })
        assertEquals("Eh", cues.first().text)

        val whisperWords = listOf(
            RemotionCaptionCue("Eh", 100L, 280L),
            RemotionCaptionCue("bro", 300L, 520L),
            RemotionCaptionCue("keren", 1100L, 1450L),
        )
        val aligned = RemotionAudioGenerator.alignScriptToWhisperWords(
            scriptText = "Eh bro, <short pause> keren banget!",
            whisperWords = whisperWords,
            totalMs = 2000L,
        )
        assertTrue("Aligned captions must strip <short pause>: $aligned", aligned.none { it.text.contains("short") || it.text.contains('<') })
        assertEquals(4, aligned.size)
        assertEquals(1100L, aligned[2].startMs)

        // Long script chunking must never drop any word.
        val sentence = "Ini adalah kalimat demo voiceover bahasa Indonesia yang cukup panjang untuk menguji pemecahan otomatis tanpa kehilangan kata. "
        val longScript = (1..24).joinToString(" ") { idx -> "Kalimat $idx: $sentence" }.trim()
        assertTrue(longScript.length > 2500)
        val chunks = RemotionAudioGenerator.splitScriptIntoTtsChunks(longScript, maxChars = 900)
        assertTrue("Expected >= 3 chunks, got ${chunks.size}", chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 900 })
        val rejoined = chunks.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
        assertEquals(longScript.replace(Regex("""\s+"""), " ").trim(), rejoined)

        // Concatenate mixed sample-rate 16-bit PCM WAVs (24kHz + 16kHz) with 120ms silence gap.
        val wav24 = RemotionAudioGenerator.wrapRawL16PcmToWav(buildTonePcm16(0.5, sampleRate = 24_000), sampleRate = 24_000)
        val wav16 = RemotionAudioGenerator.wrapRawL16PcmToWav(buildTonePcm16(0.4, sampleRate = 16_000), sampleRate = 16_000)
        val merged = RemotionAudioGenerator.concatenateWavPcmTracks(listOf(wav24, wav16), pauseMs = 120)
        assertNotNull(merged)
        val mergedDur = RemotionAudioGenerator.estimateWavDurationSec(merged!!, fallbackRate = 24_000)
        assertEquals(1.02, mergedDur, 0.03)

        // Reject non-PCM and mismatched channel counts honestly.
        val stereoWav = RemotionAudioGenerator.wrapRawL16PcmToWav(buildTonePcm16(0.2, sampleRate = 24_000), sampleRate = 24_000, channels = 2)
        assertNull(RemotionAudioGenerator.concatenateWavPcmTracks(listOf(wav24, stereoWav)))
        val fakeMp3 = ByteArray(1024) { if (it == 0) 'I'.code.toByte() else if (it == 1) 'D'.code.toByte() else if (it == 2) '3'.code.toByte() else 0x55 }
        assertNull(RemotionAudioGenerator.concatenateWavPcmTracks(listOf(fakeMp3, wav24)))
        assertEquals(0.0, RemotionAudioGenerator.estimateWavDurationSec(fakeMp3, fallbackRate = 24_000), 0.0)

        // Extra trailing LIST metadata chunk must NOT inflate duration.
        val extraChunk = ByteArrayOutputStream().apply {
            write("LIST".toByteArray())
            val sizeBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(200)
            write(sizeBuf.array())
            write(ByteArray(200) { 0x41 })
        }.toByteArray()
        val wavWithExtra = wav24 + extraChunk
        assertEquals(0.5, RemotionAudioGenerator.estimateWavDurationSec(wavWithExtra, fallbackRate = 24_000), 0.005)
    }

    @Test
    fun generateVoiceoverWavSendsSpeechMetadataChunksLongScriptAndSurfacesFailures() = runBlocking {
        val calls = mutableListOf<RecordedCall>()
        val engine = buildRecordingEngine(calls) {
            200 to buildTtsSuccessJson(buildTonePcm16(0.5, sampleRate = 24_000))
        }

        // 1. Long script (> 1800 chars) + deliveryStyle + speechRate
        val tailToken = "SELESAI_UNTUK_PENUTUP_AKHIR"
        val longScript = (1..25).joinToString(" ") { idx ->
            "Bagian $idx, ini narasi gaya santai supaya konten tetap sinkron dan enak didengar sampai habis."
        } + " $tailToken."
        assertTrue(longScript.length > 2000)

        val res = engine.generateVoiceoverWav(
            scriptText = longScript,
            voiceName = "Puck",
            rawApiKeys = "AIzaMockKey",
            deliveryStyle = "gaya gaul Indonesia santai dan ekspresif",
            speechRate = 1.18,
        )
        assertTrue("Expected success, got: ${res.exceptionOrNull()}", res.isSuccess)
        assertTrue("Expected >= 2 chunk calls, got ${calls.size}", calls.size >= 2)
        val firstPart = JSONObject(calls.first().body)
            .getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0)
        val styleSent = firstPart.getJSONObject("speechMetadata").getString("style")
        assertTrue("Expected gaul delivery style, got: $styleSent", styleSent.contains("gaul Indonesia santai"))
        assertTrue("Expected pace hint from speechRate=1.18, got: $styleSent", styleSent.contains("pace"))

        val allSentText = calls.joinToString(" ") {
            JSONObject(it.body).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        }
        assertTrue("Tail word must NOT be truncated!", allSentText.contains(tailToken))
        val mergedDur = RemotionAudioGenerator.estimateWavDurationSec(res.getOrThrow().first)
        val expectedDur = calls.size * 0.5 + (calls.size - 1) * 0.12
        assertEquals(expectedDur, mergedDur, 0.04)

        // 2. Blank deliveryStyle & null speechRate omits speechMetadata completely.
        calls.clear()
        val plainRes = engine.generateVoiceoverWav(
            scriptText = "Halo ini narasi standar tanpa gaya khusus.",
            voiceName = "Kore",
            rawApiKeys = "AIzaMockKey",
        )
        assertTrue(plainRes.isSuccess)
        val plainPart = JSONObject(calls.single().body)
            .getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0)
        assertFalse("speechMetadata must be omitted when blank", plainPart.has("speechMetadata"))

        // 3. Failure on chunk 2 surfaces honest error with chunk index.
        calls.clear()
        val failOnSecondEngine = buildRecordingEngine(calls) {
            if (calls.size == 1) 200 to buildTtsSuccessJson(buildTonePcm16(0.3))
            else 500 to """{"error":{"message":"TTS upstream boom"}}"""
        }
        val failRes = failOnSecondEngine.generateVoiceoverWav(
            scriptText = longScript,
            voiceName = "Kore",
            rawApiKeys = "AIzaMockKey",
        )
        assertTrue(failRes.isFailure)
        val err = failRes.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected chunk index in error, got: $err", err.contains("bagian 2/"))
        assertTrue(err.contains("TTS upstream boom"))

        // 4. Multi-chunk non-PCM returns honest failure instead of corrupt concatenated bytes.
        calls.clear()
        val mp3Engine = buildRecordingEngine(calls) {
            200 to buildCompressedAudioSuccessJson(ByteArray(512) { 0x49 }, "audio/mpeg")
        }
        val mp3MultiRes = mp3Engine.generateVoiceoverWav(
            scriptText = longScript,
            voiceName = "Kore",
            rawApiKeys = "AIzaMockKey",
        )
        assertTrue(mp3MultiRes.isFailure)
        assertTrue(mp3MultiRes.exceptionOrNull()?.message.orEmpty().contains("non-PCM"))
    }

    @Test
    fun generateRemotionAudioToolSurfacesWarningsHandlesMp3AndStripsTagsForOfflineTts() = runBlocking {
        // 1. Offline fallback receives tag-stripped script.
        val calls = mutableListOf<RecordedCall>()
        val failEngine = buildRecordingEngine(calls) {
            500 to """{"error":{"message":"Offline test"}}"""
        }
        var capturedOfflineScript: String? = null
        var ws = WorkspaceEngine.createEmptyWorkspace()
        val offlineRes = failEngine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Gas bro! <short pause> Ini demo offline <sigh>.")
                .put("voiceName", "Puck"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaMockKey", demoMode = false),
            latestUserPrompt = "buat voiceover offline",
            preferredModel = "gemini-2.5-flash",
            checkpointStore = null,
            offlineTtsFallback = { script ->
                capturedOfflineScript = script
                RemotionAudioGenerator.wrapRawL16PcmToWav(buildTonePcm16(0.6))
            },
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(offlineRes)
        assertTrue(offlineRes!!.ok)
        assertEquals("Gas bro! Ini demo offline.", capturedOfflineScript)
        assertEquals("android-tts:offline", offlineRes.json.optString("source"))
        assertEquals("pcm-phrase-aligned", offlineRes.json.optString("captionAlignment"))
        assertTrue(
            "Expected honest captionAlignmentWarning without sandbox: ${offlineRes.json}",
            offlineRes.json.optString("captionAlignmentWarning").contains("Sandbox Daytona belum aktif"),
        )
        val capTs = ws.files["src/remotion/captions.ts"]?.content.orEmpty()
        assertFalse("captions.ts must never contain <short pause>", capTs.contains("<short pause>"))

        // 2. Non-PCM MP3 response without sandbox reports durationSec=0 and durationWarning honestly.
        calls.clear()
        val mp3Engine = buildRecordingEngine(calls) {
            200 to buildCompressedAudioSuccessJson(ByteArray(1200) { if (it == 0) 0x49 else 0x44 }, "audio/mpeg")
        }
        var mp3Ws = WorkspaceEngine.createEmptyWorkspace()
        val mp3Res = mp3Engine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Halo ini MP3")
                .put("deliveryStyle", "santai gaul"),
            ws = mp3Ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaMockKey", demoMode = false),
            latestUserPrompt = "buat voiceover",
            preferredModel = "gemini-2.5-flash",
            checkpointStore = null,
            onWorkspaceUpdate = { mp3Ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(mp3Res)
        assertTrue(mp3Res!!.ok)
        assertTrue("Expected .mp3 extension, got ${mp3Res.json.optString("path")}", mp3Res.json.optString("path").endsWith(".mp3"))
        assertEquals(0.0, mp3Res.json.optDouble("durationSec", -1.0), 0.001)
        assertTrue("Expected durationWarning for non-PCM MP3", mp3Res.json.optString("durationWarning").contains("non-PCM"))
        assertFalse("Must not fabricate fake captions when MP3 duration is unknown", mp3Ws.files.containsKey("src/remotion/captions.ts"))
    }

    @Test
    fun chunkedRenderPrefersEmbeddedAudioAndKeepsContinuousFallbackAndSolidTemplates() {
        val daytonaOpsFile = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt")
        val daytonaOps = daytonaOpsFile.readText()
        val singlePassIdx = daytonaOps.indexOf("Muxing chunks with embedded audio (single-pass)...")
        val fallbackPassIdx = daytonaOps.indexOf("Rendering continuous audio pass (missing embedded chunk audio)...")
        assertTrue("Single-pass embedded chunk mux must be present", singlePassIdx > 0)
        assertTrue("Continuous audio fallback must follow single-pass check", fallbackPassIdx > singlePassIdx)
        assertTrue(daytonaOps.contains("-c:v copy -c:a aac -b:a 192k -movflags +faststart"))
        assertTrue(daytonaOps.contains("-map 0:v:0 -map 1:a:0 -c:v copy -c:a copy -shortest"))

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Audio Sync Template",
            port = 5173,
        )
        val appTsx = ws.files.getValue("src/App.tsx").content
        assertTrue(appTsx.contains("canplaythrough"))
        assertTrue(appTsx.contains("loadeddata"))
        assertTrue(appTsx.contains("audioReadyGate.then"))

        val mainVideoTsx = ws.files.getValue("src/remotion/MainVideo.tsx").content
        assertTrue(mainVideoTsx.contains("captions: VOICEOVER_CAPTIONS"))

        val directorTs = ws.files.getValue("src/remotion/director.ts").content
        assertTrue(directorTs.contains("captions?: readonly"))
        assertTrue(directorTs.contains("isSentenceEnd"))
        assertTrue(directorTs.contains("snappedHookCut"))
        assertTrue(directorTs.contains("snappedCtaStart"))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must remain strict-solid clean: $report", ok)
    }

    @Test
    fun remotionRenderDialogPassesDeliveryStyleToQuickGenerateAudio() {
        var capturedKind: String? = null
        var capturedVoiceName: String? = null
        var capturedDeliveryStyle: String? = null

        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                RemotionRenderDialog(
                    workspace = VirtualWorkspace(),
                    daytonaBusy = false,
                    onRender = { _, _, _, _, _, _, _ -> },
                    onQuickGenerateAudio = { kind, _, _, voiceName, _, deliveryStyle ->
                        capturedKind = kind
                        capturedVoiceName = voiceName
                        capturedDeliveryStyle = deliveryStyle
                    },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("remotion_tab_audio").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Voiceover AI", useUnmergedTree = true).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("voiceover_delivery_style_input")
            .performScrollTo()
            .performTextReplacement("gaya gaul Indonesia santai, akrab, tempo cepat")
        composeTestRule.onNodeWithText("Puck", useUnmergedTree = true).performScrollTo().performClick()
        composeTestRule.onNodeWithText("Buat Voiceover AI + Captions", useUnmergedTree = true)
            .performScrollTo()
            .performClick()

        assertEquals("voiceover", capturedKind)
        assertEquals("Puck", capturedVoiceName)
        assertEquals("gaya gaul Indonesia santai, akrab, tempo cepat", capturedDeliveryStyle)
    }

    @Test
    fun nodeExecutesResolveAdaptiveMotionTimelineWithSentenceSnapping() {
        val nodeBin = try {
            val proc = ProcessBuilder("sh", "-c", "command -v node").redirectErrorStream(true).start()
            val p = proc.inputStream.bufferedReader().readText().trim()
            if (proc.waitFor() == 0 && p.isNotBlank()) p else null
        } catch (_: Exception) {
            null
        }
        org.junit.Assume.assumeNotNull("node binary required", nodeBin)

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Timeline Snap Node E2E",
            port = 5173,
        )
        val directorTs = ws.files.getValue("src/remotion/director.ts").content
            .replace(
                "import { createTikTokStyleCaptions, type Caption, type TikTokPage } from '@remotion/captions';",
                "function createTikTokStyleCaptions({ captions }) { return { pages: [] }; }",
            )
            .replace(
                "import { fitText } from '@remotion/layout-utils';",
                "function fitText() { return { fontSize: 24 }; }",
            )
            .replace(
                "import { makeTransform, rotate, scale, translate } from '@remotion/animation-utils';",
                "const scale = (v) => 'scale(' + v + ')'; const translate = (x, y) => 'translate(' + x + 'px,' + y + 'px)'; const rotate = (d) => 'rotate(' + d + 'deg)'; const makeTransform = (arr) => arr.join(' ');",
            )
            .replace("from './director/directorPalette';", "from './director/directorPalette.ts';")
            .replace("from './director/directorArc';", "from './director/directorArc.ts';")

        val tmpDir = java.nio.file.Files.createTempDirectory("adam-vo-snap-").toFile()
        try {
            listOf(
                "src/remotion/director/directorPalette.ts" to "director/directorPalette.ts",
                "src/remotion/director/directorArc.ts" to "director/directorArc.ts",
            ).forEach { (wsRel, outRel) ->
                val outFile = File(tmpDir, outRel)
                outFile.parentFile?.mkdirs()
                outFile.writeText(ws.files.getValue(wsRel).content)
            }
            File(tmpDir, "director.ts").writeText(directorTs)
            val runner = File(tmpDir, "check_timeline.mjs")
            runner.writeText(
                """
                import assert from 'node:assert/strict';
                import { resolveAdaptiveMotionTimeline } from './director.ts';

                const captions = [
                  { text: 'Eh', startMs: 0, endMs: 300, startFrame: 0, endFrame: 9 },
                  { text: 'bro,', startMs: 320, endMs: 700, startFrame: 10, endFrame: 21 },
                  { text: 'dengerin', startMs: 750, endMs: 1400, startFrame: 23, endFrame: 42 },
                  { text: 'ini!', startMs: 1450, endMs: 2100, startFrame: 44, endFrame: 63 },
                  // Sentence boundary here -> next starts at frame 75 (2500ms)
                  { text: 'Sekarang', startMs: 2500, endMs: 3100, startFrame: 75, endFrame: 93 },
                  { text: 'semuanya', startMs: 3150, endMs: 3900, startFrame: 95, endFrame: 117 },
                  { text: 'jadi', startMs: 3950, endMs: 4500, startFrame: 119, endFrame: 135 },
                  { text: 'jauh', startMs: 4550, endMs: 5200, startFrame: 137, endFrame: 156 },
                  { text: 'lebih', startMs: 5250, endMs: 5900, startFrame: 158, endFrame: 177 },
                  { text: 'sinkron.', startMs: 5950, endMs: 6700, startFrame: 179, endFrame: 201 },
                  // Sentence boundary here -> next starts at frame 216 (7200ms)
                  { text: 'Gas', startMs: 7200, endMs: 7700, startFrame: 216, endFrame: 231 },
                  { text: 'coba', startMs: 7750, endMs: 8400, startFrame: 233, endFrame: 252 },
                  { text: 'sekarang!', startMs: 8450, endMs: 9200, startFrame: 254, endFrame: 276 },
                ];

                const snapped = resolveAdaptiveMotionTimeline({
                  totalFrames: 300,
                  fps: 30,
                  voiceoverFrames: 280,
                  genre: 'meme',
                  captions,
                });

                const showcaseStart = snapped.hookFrames - snapped.transitionFrames;
                const ctaStart = snapped.hookFrames + snapped.showcaseFrames - snapped.transitionFrames * 2;
                const effectiveFrames = snapped.hookFrames + snapped.showcaseFrames + snapped.ctaFrames - snapped.transitionFrames * 2;
                assert.equal(showcaseStart, 75, 'Hook->Showcase cut must snap to sentence boundary frame 75');
                assert.equal(ctaStart, 216, 'Showcase->CTA cut must snap to sentence boundary frame 216');
                assert.equal(snapped.sfxCues[1].fromFrame, 75, 'Mid SFX cue must lock to sentence boundary frame 75');
                assert.equal(snapped.sfxCues[2].fromFrame, 216, 'CTA SFX cue must lock to sentence boundary frame 216');
                assert.ok(effectiveFrames >= 300, 'Effective frames must cover requested duration: ' + effectiveFrames);

                // Proportional fallback works cleanly when captions are empty
                const noCap = resolveAdaptiveMotionTimeline({
                  totalFrames: 300,
                  fps: 30,
                  genre: 'meme',
                  captions: [],
                });
                assert.ok(noCap.hookFrames > 0 && noCap.showcaseFrames > 0 && noCap.ctaFrames > 0);
                console.log('NODE_TIMELINE_SNAP_OK');
                """.trimIndent(),
            )

            val proc = ProcessBuilder(nodeBin!!, runner.absolutePath)
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node script failed ($exitCode): $out", 0, exitCode)
            assertTrue("Expected NODE_TIMELINE_SNAP_OK, got: $out", out.contains("NODE_TIMELINE_SNAP_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun generateRemotionAudioToolWithActiveSandboxAlignsCaptionsViaWhisper() = runBlocking {
        val calls = mutableListOf<RecordedCall>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val path = req.url.encodedPath
                calls.add(RecordedCall(req.url.toString(), path, body))
                val respJson = when {
                    path.contains(":generateContent") ->
                        buildTtsSuccessJson(buildTonePcm16(2.0, sampleRate = 24_000))
                    path.endsWith("/sandbox/sb-vo-sync-1") ->
                        """{"id":"sb-vo-sync-1","state":"started"}"""
                    path.endsWith("/toolbox-proxy-url") ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/files/upload") ->
                        """{"ok":true}"""
                    path.endsWith("/process/execute") -> {
                        val cmd = JSONObject(body).optString("command", "")
                        when {
                            cmd.contains("__ADAM_HOME__") ->
                                """{"exitCode":0,"result":"__ADAM_HOME__/home/daytona__ADAM_HOME__"}"""
                            cmd.contains("__ADAM_WHISPER_START__") ->
                                """{"exitCode":0,"result":"__ADAM_WHISPER_START__\n{\"model\":\"small\",\"language\":\"id\",\"languageProbability\":0.98,\"durationSec\":2.0,\"text\":\"Halo bro keren banget\",\"words\":[{\"text\":\"Halo\",\"startSec\":0.12,\"endSec\":0.42,\"confidence\":0.95},{\"text\":\"bro\",\"startSec\":0.46,\"endSec\":0.78,\"confidence\":0.94},{\"text\":\"keren\",\"startSec\":1.10,\"endSec\":1.50,\"confidence\":0.93},{\"text\":\"banget\",\"startSec\":1.55,\"endSec\":1.92,\"confidence\":0.96}],\"captionsCount\":4,\"avgConfidence\":0.945,\"audioPreprocessed\":true,\"usedVadFallback\":false}\n__ADAM_WHISPER_END__"}"""
                            else -> """{"exitCode":0,"result":"ok"}"""
                        }
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(respJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )
        val (initWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Whisper Align VO",
            port = 5173,
        )
        var ws = initWs.copy(projectId = "proj-vo-1", daytonaSandboxId = "sb-vo-sync-1")

        val res = engine.executeWave2HarnessTool(
            name = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "voiceover")
                .put("text", "Halo bro, <short pause> keren banget!")
                .put("deliveryStyle", "gaya gaul santai")
                .put("voiceName", "Puck"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaMockKey",
                daytonaApiKey = "dt-mock-key",
                daytonaApiUrl = "https://mock.daytona.local/api",
                demoMode = false,
            ),
            latestUserPrompt = "buat voiceover gaya gaul",
            preferredModel = "gemini-2.5-flash",
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )

        assertNotNull(res)
        assertTrue("Expected success, got: ${res?.json}", res!!.ok)
        assertEquals("whisper-aligned", res.json.optString("captionAlignment"))
        assertFalse("captionAlignmentWarning should be omitted on Whisper success", res.json.has("captionAlignmentWarning"))
        val capTs = ws.files["src/remotion/captions.ts"]?.content.orEmpty()
        assertFalse(capTs.contains("<short pause>"))
        assertTrue("Expected Whisper-aligned timestamp 1100ms for 'keren': $capTs", capTs.contains("\"startMs\": 1100"))
        assertTrue(capTs.contains("\"text\": \"keren\""))
    }
}
