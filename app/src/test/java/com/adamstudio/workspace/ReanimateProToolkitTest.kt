package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.ClipSegmentSpec
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildExportGifScript
import com.adamstudio.workspace.data.remote.buildExtractFramesScript
import com.adamstudio.workspace.data.remote.buildStabilizeClipScript
import com.adamstudio.workspace.data.remote.parseExportGifOutput
import com.adamstudio.workspace.data.remote.parseExtractFramesOutput
import com.adamstudio.workspace.data.remote.parseStabilizeClipOutput
import com.adamstudio.workspace.data.remote.sanitizeAssetImagePrefix
import com.adamstudio.workspace.data.remote.sanitizeGifOutputName
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ReanimateProToolkitTest {

    private fun isBinaryAvailable(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("which", cmd).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun runCmd(
        vararg cmd: String,
        env: Map<String, String> = emptyMap(),
        timeoutSec: Long = 60,
    ): Pair<Int, String> {
        val pb = ProcessBuilder(*cmd).redirectErrorStream(true)
        if (env.isNotEmpty()) pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            p.destroyForcibly()
            return -1 to "TIMEOUT: $out"
        }
        return p.exitValue() to out
    }

    private fun b64(s: String): String =
        Base64.getEncoder().encodeToString(s.toByteArray(StandardCharsets.UTF_8))

    private fun createSyntheticMp4(dir: File, name: String = "src.mp4", w: Int = 320, h: Int = 180, durSec: String = "1.2"): File {
        val out = File(dir, name)
        val (code, log) = runCmd(
            "ffmpeg", "-y", "-v", "error",
            "-f", "lavfi", "-i", "testsrc=size=${w}x${h}:rate=30:duration=$durSec",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=$durSec",
            "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-shortest",
            out.absolutePath,
        )
        assertEquals("Failed creating synthetic test video: $log", 0, code)
        assertTrue(out.exists() && out.length() > 1000L)
        return out
    }

    @Test
    fun audioKit_has58ValidStereoWavTracksSyncedWithAudioCatalogTs() {
        assertEquals(12, RemotionAudioGenerator.SUPPORTED_BGM_STYLES.size)
        assertEquals(42, RemotionAudioGenerator.SUPPORTED_SFX_STYLES.size)
        assertEquals(4, RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES.size)

        val bundle = RemotionAudioGenerator.getStarterAudioBundle()
        assertEquals(58, bundle.size)

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Pro Audio Kit Test",
            port = 5173,
        )
        val catalogTs = ws.files.getValue("src/remotion/audioCatalog.ts").content

        fun readChannels(bytes: ByteArray): Int =
            ((bytes[23].toInt() and 0xFF) shl 8) or (bytes[22].toInt() and 0xFF)

        for (style in RemotionAudioGenerator.SUPPORTED_BGM_STYLES) {
            val expectedFile = if (style == "tech-pulse") "audio/bgm-pulse.wav" else "audio/bgm-$style.wav"
            assertTrue("audioCatalog.ts missing BGM '$style'", catalogTs.contains("id: '$style'"))
            assertTrue("audioCatalog.ts missing path '$expectedFile'", catalogTs.contains(expectedFile))
            val uri = bundle["public/$expectedFile"]
            assertNotNull("Starter bundle missing public/$expectedFile", uri)
            val bytes = Base64.getDecoder().decode(uri!!.substringAfter("base64,"))
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
            assertEquals("BGM $style should be stereo", 2, readChannels(bytes))
            assertTrue("BGM $style too short", bytes.size > 50_000)
        }

        for (style in RemotionAudioGenerator.SUPPORTED_SFX_STYLES) {
            val expectedFile = "audio/sfx-$style.wav"
            assertTrue("audioCatalog.ts missing SFX '$style'", catalogTs.contains("id: '$style'"))
            assertTrue("audioCatalog.ts missing path '$expectedFile'", catalogTs.contains(expectedFile))
            val uri = bundle["public/$expectedFile"]
            assertNotNull("Starter bundle missing public/$expectedFile", uri)
            val bytes = Base64.getDecoder().decode(uri!!.substringAfter("base64,"))
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
            assertEquals("SFX $style should be stereo", 2, readChannels(bytes))
            assertTrue("SFX $style too short", bytes.size > 2_000)
        }

        for (style in RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES) {
            val expectedFile = "audio/amb-$style.wav"
            assertTrue("audioCatalog.ts missing ambience '$style'", catalogTs.contains("id: '$style'"))
            assertTrue("audioCatalog.ts missing path '$expectedFile'", catalogTs.contains(expectedFile))
            val uri = bundle["public/$expectedFile"]
            assertNotNull("Starter bundle missing public/$expectedFile", uri)
            val bytes = Base64.getDecoder().decode(uri!!.substringAfter("base64,"))
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
            assertEquals("Ambience $style should be stereo", 2, readChannels(bytes))
            assertTrue("Ambience $style too short", bytes.size > 50_000)
        }
    }

    @Test
    fun realFfmpeg_executesAllNewFiltersLooksAudioFxAndTransforms() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_pro_fx_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val src = createSyntheticMp4(mediaDir, "input.mp4", w = 320, h = 180, durSec = "0.8")
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // Verify every single newly added videoFilterPreset runs cleanly in FFmpeg
            val newVfx = listOf(
                "vignette-heavy", "cool-slate-news", "warm-halation", "posterize-pop",
                "night-vision", "negative-invert", "mirror-h", "scanline-crt",
                "comic-edge", "high-clarity-pop",
            )
            for (preset in newVfx) {
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = b64(src.absolutePath),
                    outputRelPathB64 = b64("public/clips/vfx_$preset.mp4"),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.5}]"""),
                    videoFilterPreset = preset,
                    normalizeLoudness = false,
                )
                val (code, out) = runCmd("bash", "-c", script, env = env)
                assertEquals("videoFilterPreset '$preset' failed: $out", 0, code)
                assertTrue(File(tmpHome, "adam-app/public/clips/vfx_$preset.mp4").length() > 500L)
            }

            // Verify every new lookPreset & audioFx runs cleanly
            val newLooks = listOf(
                "tokyo-neon", "nordic-cold", "sunset-magenta", "indie-amber",
                "desert-ochre", "velvet-noir", "broadcast-neutral", "cafe-latte",
            )
            val newAfx = listOf(
                "telephone-old", "stadium-pa", "vinyl-lofi", "studio-broadcast",
                "bass-boost", "de-mud-voice", "robot-flanger", "whisper-soft",
            )
            for (i in newLooks.indices) {
                val look = newLooks[i]
                val afx = newAfx[i]
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = b64(src.absolutePath),
                    outputRelPathB64 = b64("public/clips/combo_$i.mp4"),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.5}]"""),
                    lookPreset = look,
                    audioFx = afx,
                    normalizeLoudness = false,
                )
                val (code, out) = runCmd("bash", "-c", script, env = env)
                assertEquals("look '$look' + audioFx '$afx' failed: $out", 0, code)
                assertTrue(File(tmpHome, "adam-app/public/clips/combo_$i.mp4").length() > 500L)
            }

            // Verify rotateDeg=90 swaps dimensions (320x180 -> 180x320) + flip + fade + vignette + reverse + denoise
            val rotScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(src.absolutePath),
                outputRelPathB64 = b64("public/clips/rot_tx.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.7}]"""),
                flipH = true,
                rotateDeg = 90,
                vignette = 0.65,
                denoiseVideo = true,
                fadeInSec = 0.15,
                fadeOutSec = 0.15,
                reverse = true,
                normalizeLoudness = false,
            )
            val (rotCode, rotOut) = runCmd("bash", "-c", rotScript, env = env)
            assertEquals("Transform pipeline failed: $rotOut", 0, rotCode)
            val (_, rotJsonLine) = runCmd(
                "ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height", "-of", "json",
                File(tmpHome, "adam-app/public/clips/rot_tx.mp4").absolutePath,
            )
            val rotStream = JSONObject(rotJsonLine).getJSONArray("streams").getJSONObject(0)
            assertEquals("rotateDeg=90 must swap width", 180, rotStream.getInt("width"))
            assertEquals("rotateDeg=90 must swap height", 320, rotStream.getInt("height"))

            // Verify blurBackdropFill fills 16:9 clip cleanly into 360x640 vertical frame
            val fillScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(src.absolutePath),
                outputRelPathB64 = b64("public/clips/blur_fill.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.6}]"""),
                blurBackdropFill = true,
                targetWidth = 360,
                targetHeight = 640,
                normalizeLoudness = false,
            )
            val (fillCode, fillOut) = runCmd("bash", "-c", fillScript, env = env)
            assertEquals("blurBackdropFill failed: $fillOut", 0, fillCode)
            val (_, fillProbe) = runCmd(
                "ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height", "-of", "json",
                File(tmpHome, "adam-app/public/clips/blur_fill.mp4").absolutePath,
            )
            val fillStream = JSONObject(fillProbe).getJSONArray("streams").getJSONObject(0)
            assertEquals(360, fillStream.getInt("width"))
            assertEquals(640, fillStream.getInt("height"))
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun realFfmpeg_proOpsExtractFrameExportGifAndStabilizeWorkEndToEnd() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_pro_ops_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val src = createSyntheticMp4(mediaDir, "broll.mp4", w = 320, h = 180, durSec = "1.0")
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // 1) extract_frame (2 frames JPG)
            val frameScript = buildExtractFramesScript(
                remotePathB64 = b64(src.absolutePath),
                prefixB64 = b64(sanitizeAssetImagePrefix("../bad name!", "frame")),
                timesJsonB64 = b64("[0.1, 0.6]"),
                imageFormat = "jpg",
                maxWidth = 240,
            )
            val (fCode, fOut) = runCmd("bash", "-c", frameScript, env = env)
            assertEquals("extract_frame failed: $fOut", 0, fCode)
            val fRes = parseExtractFramesOutput(fOut).getOrThrow()
            assertEquals(2, fRes.frames.size)
            for (item in fRes.frames) {
                assertTrue(item.relPath.startsWith("public/assets/"))
                assertTrue(File(tmpHome, "adam-app/${item.relPath}").length() > 200L)
                assertEquals(240, item.width)
            }

            // 2) export_gif
            val gifName = sanitizeGifOutputName("Demo Loop!!.gif")
            assertEquals("demo_loop.gif", gifName)
            val gifScript = buildExportGifScript(
                remotePathB64 = b64(src.absolutePath),
                outputRelPathB64 = b64("public/clips/$gifName"),
                startSec = 0.0,
                endSec = 0.6,
                width = 240,
                fps = 10,
            )
            val (gCode, gOut) = runCmd("bash", "-c", gifScript, env = env)
            assertEquals("export_gif failed: $gOut", 0, gCode)
            val gRes = parseExportGifOutput(gOut).getOrThrow()
            assertEquals("public/clips/demo_loop.gif", gRes.outputRelPath)
            assertEquals(240, gRes.width)
            assertTrue(File(tmpHome, "adam-app/${gRes.outputRelPath}").length() > 500L)

            // 3) stabilize_clip + proxy
            val stabScript = buildStabilizeClipScript(
                remotePathB64 = b64(src.absolutePath),
                outputRelPathB64 = b64("public/clips/stab_01.mp4"),
                proxyRelPathB64 = b64("public/clips/stab_01_proxy.mp4"),
                fps = 30,
                makeProxy = true,
            )
            val (sCode, sOut) = runCmd("bash", "-c", stabScript, env = env)
            assertEquals("stabilize_clip failed: $sOut", 0, sCode)
            val sRes = parseStabilizeClipOutput(sOut).getOrThrow()
            assertEquals("public/clips/stab_01.mp4", sRes.outputRelPath)
            assertEquals("public/clips/stab_01_proxy.mp4", sRes.proxyRelPath)
            assertTrue(File(tmpHome, "adam-app/public/clips/stab_01.mp4").length() > 500L)
            assertTrue(File(tmpHome, "adam-app/public/clips/stab_01_proxy.mp4").length() > 200L)

            // 4) Malformed parser inputs must fail cleanly (no silent fallback)
            assertTrue(parseExtractFramesOutput("broken output").isFailure)
            assertTrue(parseExportGifOutput("broken output").isFailure)
            assertTrue(parseStabilizeClipOutput("broken output").isFailure)
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun edlTransitionsAndEffects_allNewVariantsEvaluateInNodeWithoutBlur() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "EDL Pro VFX Test",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val motionTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content
        assertFalse("edl.ts must stay blur-free", edlTs.contains("blur("))
        assertFalse("MotionCutaways.tsx must stay blur-free", motionTsx.contains("blur("))

        // Extract the three resolver functions with lightweight JS stubs for interpolate/noise2D
        val fxStart = edlTs.indexOf("export function resolveEdlVideoEffectsState(")
        val trStart = edlTs.indexOf("export interface SegmentTransitionVisual")
        val cutStart = edlTs.indexOf("export interface CutawayEnvelopeVisual")
        assertTrue(fxStart > 0 && trStart > fxStart && cutStart > trStart)

        val snippet = (edlTs.substring(fxStart, trStart) + "\n" + edlTs.substring(trStart, cutStart))
            .replace(Regex("export interface [^{]+\\{[^}]*\\}"), "")
            .replace("export function resolveEdlVideoEffectsState(", "function resolveEdlVideoEffectsState(")
            .replace("export function resolveSegmentTransitionVisual(", "function resolveSegmentTransitionVisual(")
            .replace("export function resolveSegmentTransitionFlash(", "function resolveSegmentTransitionFlash(")
            .replace(Regex("\\)\\s*:\\s*[A-Za-z<>\\[\\]|\\s]+\\{"), ") {")
            .replace(Regex("([a-zA-Z0-9_]+)\\?\\s*:\\s*[A-Za-z<>\\[\\]|\\s]+([,)])"), "$1$2")
            .replace(Regex("([a-zA-Z0-9_]+)\\s*:\\s*(EdlClipSpec \\| null|EdlSegmentTransition \\| undefined|EdlSegmentTransition|number|string|boolean)(\\s*[,)=])"), "$1$3")
            .replace("const filters: string[] = [];", "const filters = [];")
            .replace("let activeEffect: EdlVideoEffect | null = null;", "let activeEffect = null;")
            .replace("let freezeFrame: number | null = null;", "let freezeFrame = null;")
            .replace("let lightLeakColor: string | undefined;", "let lightLeakColor;")
            .replace("let duotoneTintHex: string | undefined;", "let duotoneTintHex;")

        val driver = """
            function interpolate(v, inp, out) {
              if (v <= inp[0]) return out[0];
              if (v >= inp[inp.length - 1]) return out[out.length - 1];
              for (let i = 0; i < inp.length - 1; i++) {
                if (v >= inp[i] && v <= inp[i + 1]) {
                  const t = (v - inp[i]) / Math.max(1e-6, inp[i + 1] - inp[i]);
                  return out[i] + t * (out[i + 1] - out[i]);
                }
              }
              return out[out.length - 1];
            }
            function noise2D(seed, x, y) { return Math.sin(x * 3.1 + y * 1.7) * 0.8; }
            $snippet
            const newTransitions = ['whip-pan-right','wipe-up','wipe-down','fade-black','fade-white','diagonal-wipe','shutter-bars','spin-zoom'];
            const trOut = {};
            for (const t of newTransitions) {
              trOut[t] = resolveSegmentTransitionVisual(t, 2, 60, 30, 0.3);
            }
            const flashBlack = resolveSegmentTransitionFlash('fade-black', 1, 60, 30, 0.3);
            const flashWhite = resolveSegmentTransitionFlash('fade-white', 1, 60, 30, 0.3);
            const newEffects = ['cool-noir','warm-amber-glow','vignette-dramatic','strobe-flash','heartbeat-zoom','letterbox-cinematic'];
            const effOut = {};
            for (const k of newEffects) {
              effOut[k] = resolveEdlVideoEffectsState({ videoEffects: [{ id: k, kind: k, fromSec: 0, durationSec: 2, intensity: 0.9 }] }, 2, 30);
            }
            console.log(JSON.stringify({ trOut, flashBlack, flashWhite, effOut }));
        """.trimIndent()

        val tempJs = File.createTempFile("adam_pro_edl_", ".js")
        try {
            tempJs.writeText(driver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("node", tempJs.absolutePath)
            assertEquals("Node EDL eval failed: $out", 0, code)
            val obj = JSONObject(out.trim())
            val trOut = obj.getJSONObject("trOut")
            assertTrue(trOut.getJSONObject("whip-pan-right").getString("transform").contains("translateX(-"))
            assertTrue(trOut.getJSONObject("wipe-up").getString("clipPath").startsWith("inset("))
            assertTrue(trOut.getJSONObject("wipe-down").getString("clipPath").startsWith("inset("))
            assertTrue(trOut.getJSONObject("diagonal-wipe").getString("clipPath").startsWith("polygon("))
            assertTrue(trOut.getJSONObject("shutter-bars").getString("clipPath").startsWith("inset("))
            assertTrue(trOut.getJSONObject("spin-zoom").getString("transform").contains("rotate("))
            assertEquals("#000000", obj.getJSONObject("flashBlack").getString("color"))
            assertEquals("#f8fafc", obj.getJSONObject("flashWhite").getString("color"))

            val effOut = obj.getJSONObject("effOut")
            for (k in listOf("cool-noir", "warm-amber-glow", "vignette-dramatic", "strobe-flash", "heartbeat-zoom", "letterbox-cinematic")) {
                assertNotNull("Missing effect state for $k", effOut.optJSONObject(k))
            }
            assertTrue(effOut.getJSONObject("heartbeat-zoom").getDouble("cameraScaleBoost") >= 1.0)
        } finally {
            tempJs.delete()
        }
    }

    @Test
    fun videoClipperTool_mutatingFlagsSummariesAndValidationForNewActions() = runBlocking {
        for (act in listOf("extract_frame", "export_gif", "stabilize_clip")) {
            val args = JSONObject().put("action", act)
            assertTrue("$act must be mutating", SandboxVideoClipperTool.isMutating("sandbox_video_clipper", args))
            assertTrue(SandboxVideoClipperTool.summarizeArgs("sandbox_video_clipper", args).isNotBlank())
        }

        val fakeClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(500)
                .message("ERR")
                .body("{}".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, fakeClient),
            gitHubClient = GitHubClient(fakeClient),
            daytonaClient = DaytonaClient(fakeClient),
            streamClient = fakeClient,
            quickClient = fakeClient,
            activeCalls = mutableSetOf(),
        )
        val ctx = HarnessToolContext(
            runtime = runtime,
            workspace = WorkspaceEngine.createEmptyWorkspace(),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(daytonaApiKey = "test-key"),
            builderMode = BuilderMode.REANIMATE,
        )

        // Missing remotePath must fail honestly without hitting network
        for (act in listOf("extract_frame", "export_gif", "stabilize_clip")) {
            val res = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject().put("action", act),
                ctx,
            )
            assertFalse("$act without remotePath should fail", res.ok)
            assertTrue(res.json.optString("error").contains("remotePath"))
        }

        // Invalid timesSec values should fail honestly
        val badTimes = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "extract_frame")
                .put("remotePath", "/home/user/.adam-media/a.mp4")
                .put("timesSec", JSONArray().put(-5.0)),
            ctx,
        )
        assertFalse(badTimes.ok)
    }
}
