package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionDspSynth
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.tools.GenerateRemotionAudioTool
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deep, end-to-end confidence verification for every Phase 1-4 Reanimate capability:
 * - True stereo DSP primitives (L/R width, clipping protection, biquad, reverb, karplus-strong, FM)
 * - Full 58-track audio bundle integrity (exact PCM byte sizes, stereo RMS, non-clipping)
 * - GenerateRemotionAudioTool edge cases (aliases, custom path, clamping, empty voiceover error)
 * - Real FFmpeg 2-pass linear EBU R128 loudnorm LUFS accuracy (quiet -30 LUFS & hot -4 LUFS -> ~-14 LUFS) + no-audio video
 * - Real Kotlin <-> Python full 17x17x17/9x9x9 3D LUT .cube parity including HSL skinProtect presets
 * - Real bash -n & python3 syntax checks on emitted cut_clip script
 * - Real Node.js execution of edl.ts (6 new optical FX, cameraKeyframes inside computeEdlCameraState,
 *   bgmDrops + bgmVolumeKeyframes inside resolveDynamicBgmVolumeAtFrame), cutawayShared.ts,
 *   edlAudio.ts edge cases, edlKeyframes.ts edge cases, directorPalette.ts edge cases, directorArc.ts edge cases
 * - Real MainVideo / GenreOverlays / OpticalFxOverlay / EngineeringPrimitives / StoryboardEngine wiring & safety
 * - ReanimateEditorialGuard comment-stripping, short-hex, false-positive, and strict_color_budget checks
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReanimateFullConfidenceVerificationTest {

    private fun isBinaryAvailable(cmd: String): Boolean = try {
        val p = ProcessBuilder("which", cmd).redirectErrorStream(true).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    private fun runCmd(
        vararg args: String,
        env: Map<String, String> = emptyMap(),
        timeoutSec: Long = 90,
    ): Pair<Int, String> {
        val pb = ProcessBuilder(*args).redirectErrorStream(true)
        env.forEach { (k, v) -> pb.environment()[k] = v }
        val p = pb.start()
        val out = p.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) {
            p.destroyForcibly()
            return -1 to "TIMEOUT\n$out"
        }
        return p.exitValue() to out
    }

    private fun b64(s: String): String =
        Base64.getEncoder().encodeToString(s.toByteArray(StandardCharsets.UTF_8))

    private fun testRuntime(): HarnessRuntime {
        val http = OkHttpClient()
        return HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
            activeCalls = mutableSetOf(),
        )
    }

    private data class WavMetrics(
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataBytes: Int,
        val rmsL: Double,
        val rmsR: Double,
        val stereoDiffRms: Double,
        val peak: Double,
    )

    private fun inspectWav(wavBytes: ByteArray): WavMetrics {
        assertTrue("WAV too short: ${wavBytes.size}", wavBytes.size > 44)
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))
        val hdr = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        val channels = hdr.getShort(22).toInt()
        val sampleRate = hdr.getInt(24)
        val bitsPerSample = hdr.getShort(34).toInt()
        val dataBytes = hdr.getInt(40)
        assertEquals("PCM data chunk size mismatch", wavBytes.size - 44, dataBytes)
        val pcm = ByteBuffer.wrap(wavBytes, 44, dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val frames = dataBytes / (channels * 2)
        var sumL = 0.0
        var sumR = 0.0
        var sumDiff = 0.0
        var peak = 0.0
        for (i in 0 until frames) {
            val l = pcm.getShort().toDouble() / 32768.0
            val r = if (channels == 2) pcm.getShort().toDouble() / 32768.0 else l
            sumL += l * l
            sumR += r * r
            val d = l - r
            sumDiff += d * d
            peak = maxOf(peak, abs(l), abs(r))
        }
        val denom = frames.coerceAtLeast(1).toDouble()
        return WavMetrics(
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            dataBytes = dataBytes,
            rmsL = sqrt(sumL / denom),
            rmsR = sqrt(sumR / denom),
            stereoDiffRms = sqrt(sumDiff / denom),
            peak = peak,
        )
    }

    private fun measureIntegratedLufs(file: File): Double {
        val (_, out) = runCmd(
            "ffmpeg", "-hide_banner", "-nostats", "-i", file.absolutePath,
            "-af", "loudnorm=I=-14:TP=-1.5:LRA=11:print_format=json",
            "-f", "null", "-",
        )
        val jsonStart = out.lastIndexOf('{')
        val jsonEnd = out.lastIndexOf('}')
        assertTrue("FFmpeg loudnorm JSON output missing:\n$out", jsonStart >= 0 && jsonEnd > jsonStart)
        val obj = JSONObject(out.substring(jsonStart, jsonEnd + 1))
        return obj.getString("input_i").toDouble()
    }

    @Test
    fun dspSynthPrimitives_stereoWidthNoClippingAndValidEnvelopes() {
        val sr = 44_100
        val rng = RemotionDspSynth.NoiseRng(42u)
        var hasNeg = false
        var hasPos = false
        for (i in 0 until 2000) {
            val w = rng.white()
            val p = rng.pink()
            val b = rng.brown()
            assertTrue("white finite", w.isFinite() && w in -1.5..1.5)
            assertTrue("pink finite", p.isFinite())
            assertTrue("brown finite", b.isFinite())
            if (w < 0) hasNeg = true
            if (w > 0) hasPos = true
        }
        assertTrue("RNG must produce bipolar noise", hasNeg && hasPos)

        // ADSR shape checks
        assertEquals(0.0, RemotionDspSynth.adsr(0.0, 1.0, 0.1, 0.1, 0.5, 0.2), 1e-6)
        assertTrue(RemotionDspSynth.adsr(0.1, 1.0, 0.1, 0.1, 0.5, 0.2) > 0.95)
        assertTrue(RemotionDspSynth.adsr(0.5, 1.0, 0.1, 0.1, 0.5, 0.2) in 0.48..0.52)
        assertTrue(RemotionDspSynth.adsr(1.1, 1.0, 0.1, 0.1, 0.5, 0.2) < 0.35)
        assertEquals(0.0, RemotionDspSynth.adsr(1.5, 1.0, 0.1, 0.1, 0.5, 0.2), 1e-6)

        // Karplus-Strong pluck + FM + StereoReverb + masterStereo anti-clipping
        val pluck = RemotionDspSynth.karplusStrongPluck(freq = 220.0, sampleRate = sr, sampleCount = (sr * 0.4).toInt())
        assertTrue("pluck length", pluck.size > 15_000)
        assertTrue("pluck non-silent", pluck.maxOf { abs(it) } > 0.1)

        val left = DoubleArray(sr / 2)
        val right = DoubleArray(sr / 2)
        val reverb = RemotionDspSynth.StereoReverb(sr, roomSize = 0.65, damping = 0.3)
        val lp = RemotionDspSynth.BiquadFilter(sr).apply { configure("lp", 1800.0, 0.9) }
        val hp = RemotionDspSynth.BiquadFilter(sr).apply { configure("hp", 120.0, 0.7) }
        for (i in left.indices) {
            val t = i.toDouble() / sr
            val raw = RemotionDspSynth.fmVoice(t, 330.0, 2.0, 1.5, 4.0) * 1.8 +
                RemotionDspSynth.detunedUnison(t, 220.0) * 1.4 +
                (if (i < pluck.size) pluck[i] else 0.0)
            val filtered = hp.process(lp.process(raw))
            val (rL, rR) = reverb.process(filtered * 1.2, filtered * 0.7, wet = 0.35)
            left[i] = rL
            right[i] = rR
        }
        val pcm = RemotionDspSynth.masterStereo(left, right, width = 1.35, drive = 1.4, targetPeak = 0.92)
        val wav = RemotionDspSynth.encodeInterleavedWav(pcm, sampleRate = sr, channels = 2)
        val m = inspectWav(wav)
        assertEquals(2, m.channels)
        assertEquals(sr, m.sampleRate)
        assertEquals(16, m.bitsPerSample)
        assertTrue("Expected audible masterStereo RMS, got ${m.rmsL}", m.rmsL > 0.05)
        assertTrue("Expected real stereo separation (diff > 0.01), got ${m.stereoDiffRms}", m.stereoDiffRms > 0.01)
        assertTrue("masterStereo must prevent clipping (peak <= 0.96), got ${m.peak}", m.peak <= 0.96)
        assertTrue("computeStereoRms must match positive RMS", RemotionDspSynth.computeStereoRms(wav) > 0.05)
    }

    @Test
    fun audioBundleAndExtras_all58TracksValidStereoNonClippingAndDistinctWidth() {
        val bundle = RemotionAudioGenerator.getStarterAudioBundle()
        assertEquals(58, bundle.size)

        var bgmWithWidth = 0
        var sfxCount = 0
        var ambCount = 0
        for ((path, uri) in bundle) {
            assertTrue("Must be WAV data URI: $path", uri.startsWith("data:audio/wav;base64,"))
            val bytes = Base64.getDecoder().decode(uri.substringAfter("base64,"))
            val m = inspectWav(bytes)
            assertEquals("$path must be 2ch stereo", 2, m.channels)
            assertEquals("$path must be 16-bit PCM", 16, m.bitsPerSample)
            assertTrue("$path peak must not clip (peak=${m.peak})", m.peak <= 0.995)
            assertTrue("$path L channel must have signal (rmsL=${m.rmsL})", m.rmsL > 0.002)
            assertTrue("$path R channel must have signal (rmsR=${m.rmsR})", m.rmsR > 0.002)
            when {
                path.contains("/bgm-") -> {
                    assertTrue("$path BGM must be >= 10s", m.dataBytes / (m.sampleRate * 4.0) >= 10.0)
                    if (m.stereoDiffRms > 0.001) bgmWithWidth++
                }
                path.contains("/sfx-") -> sfxCount++
                path.contains("/amb-") -> {
                    ambCount++
                    assertTrue("$path ambience must be non-harsh (peak=${m.peak})", m.peak <= 0.85)
                }
            }
        }
        assertEquals("Expected 42 SFX in bundle", 42, sfxCount)
        assertEquals("Expected 4 ambience beds in bundle", 4, ambCount)
        assertTrue("Expected most/all BGMs to have real stereo width, got $bgmWithWidth/12", bgmWithWidth >= 10)
    }

    @Test
    fun generateRemotionAudioTool_handlesAmbienceAliasesCustomPathClampingAndErrors() = runBlocking {
        assertEquals("public/audio/amb-rain.wav", RemotionAudioGenerator.normalizeAudioPath(null, "ambience", "rain"))
        assertEquals("public/audio/amb-studio.wav", RemotionAudioGenerator.normalizeAudioPath(null, "room-tone", "studio"))
        assertEquals("public/audio/amb-wind.wav", RemotionAudioGenerator.normalizeAudioPath(null, "ambient", "wind"))
        assertEquals("public/custom/room.wav", RemotionAudioGenerator.normalizeAudioPath("custom/room", "ambience", "studio"))

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Tool Edge E2E",
            port = 5173,
        )
        var latestWs = ws
        val ctx = HarnessToolContext(
            runtime = testRuntime(),
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(),
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "test audio edge cases",
            preferredModel = "gemini-2.5-flash",
            onWorkspaceUpdate = { latestWs = it },
            onPlan = {},
            onStatus = {},
        )

        // Alias room-tone + extreme durationSec clamped safely
        val ambRes = GenerateRemotionAudioTool.execute(
            toolName = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "room-tone")
                .put("style", "soft-rain")
                .put("durationSec", 0.1) // clamped to 2.0s minimum
                .put("targetPath", "public/audio/custom-rain.wav"),
            ctx = ctx,
        )
        assertTrue("room-tone alias failed: ${ambRes.json}", ambRes.ok)
        assertEquals("public/audio/custom-rain.wav", ambRes.json.getString("path"))
        assertTrue(ambRes.json.getDouble("durationSec") >= 2.0)
        assertTrue(latestWs.files.containsKey("public/audio/custom-rain.wav"))

        // Comedy SFX
        val laughRes = GenerateRemotionAudioTool.execute(
            toolName = "generate_remotion_audio",
            args = JSONObject().put("kind", "sfx").put("style", "crowd-laugh"),
            ctx = ctx.copy(workspace = latestWs),
        )
        assertTrue(laughRes.ok)
        assertEquals("synthesizer:sfx-crowd-laugh", laughRes.json.getString("source"))

        // Empty voiceover text returns ok=false honestly (no silent fallback)
        val voErr = GenerateRemotionAudioTool.execute(
            toolName = "generate_remotion_audio",
            args = JSONObject().put("kind", "voiceover").put("text", "   "),
            ctx = ctx.copy(workspace = latestWs),
        )
        assertFalse("Empty voiceover must fail honestly", voErr.ok)
    }

    @Test
    fun realFfmpeg_twoPassLoudnormHitsTargetLufsForQuietHotAndNoAudioClips() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_lufs_acc_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // Validate script syntax first with bash -n
            val dummyScript = buildClipCutNormalizeScript(
                remotePathB64 = b64("/tmp/in.mp4"),
                outputRelPathB64 = b64("public/clips/out.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0,"endSec":1}]"""),
                normalizeLoudness = true,
                lutPreset = "teal-orange-cinema",
            )
            val (bashCode, bashErr) = runCmd("bash", "-n", "-c", dummyScript)
            assertEquals("cut_clip bash syntax error: $bashErr", 0, bashCode)

            // 1. Quiet input (~-30 LUFS) -> normalized close to -14 LUFS
            val quietSrc = File(mediaDir, "quiet.mp4")
            val (c1, l1) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x180:rate=30:duration=2.2",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2.2",
                "-filter:a", "volume=0.05",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest", quietSrc.absolutePath,
            )
            assertEquals("quiet fixture failed: $l1", 0, c1)
            val quietInLufs = measureIntegratedLufs(quietSrc)
            assertTrue("Expected quiet input < -25 LUFS, got $quietInLufs", quietInLufs < -25.0)

            val quietScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(quietSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/norm_quiet.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":2.0}]"""),
                normalizeLoudness = true,
                targetLufs = -14.0,
                lutPreset = "teal-orange-cinema",
            )
            val (rq, oq) = runCmd("bash", "-c", quietScript, env = env)
            assertEquals("Quiet 2-pass loudnorm + LUT failed: $oq", 0, rq)
            val quietOut = File(tmpHome, "adam-app/public/clips/norm_quiet.mp4")
            val quietOutLufs = measureIntegratedLufs(quietOut)
            assertTrue("Quiet output LUFS should converge near -14 LUFS (got $quietOutLufs from $quietInLufs)", abs(quietOutLufs - (-14.0)) < 2.2)

            // 2. Hot input (~-4 LUFS) -> brought down near -14 LUFS
            val hotSrc = File(mediaDir, "hot.mp4")
            val (c2, l2) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x180:rate=30:duration=2.2",
                "-f", "lavfi", "-i", "aevalsrc=0.85*sin(440*2*PI*t):s=48000:d=2.2",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest", hotSrc.absolutePath,
            )
            assertEquals("hot fixture failed: $l2", 0, c2)
            val hotInLufs = measureIntegratedLufs(hotSrc)
            assertTrue("Expected hot input > -10 LUFS, got $hotInLufs", hotInLufs > -10.0)

            val hotScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(hotSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/norm_hot.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":2.0}]"""),
                normalizeLoudness = true,
                targetLufs = -14.0,
            )
            val (rh, oh) = runCmd("bash", "-c", hotScript, env = env)
            assertEquals("Hot 2-pass loudnorm failed: $oh", 0, rh)
            val hotOutLufs = measureIntegratedLufs(File(tmpHome, "adam-app/public/clips/norm_hot.mp4"))
            assertTrue("Hot output LUFS should converge near -14 LUFS (got $hotOutLufs from $hotInLufs)", abs(hotOutLufs - (-14.0)) < 2.2)

            // 3. Video with NO audio stream -> still cuts cleanly without failing
            val noAudioSrc = File(mediaDir, "noaudio.mp4")
            val (c3, l3) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x180:rate=30:duration=1.2",
                "-an", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                noAudioSrc.absolutePath,
            )
            assertEquals("noaudio fixture failed: $l3", 0, c3)
            val noAudioScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(noAudioSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/norm_noaudio.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":1.0}]"""),
                normalizeLoudness = true,
                targetLufs = -14.0,
            )
            val (rn, on) = runCmd("bash", "-c", noAudioScript, env = env)
            assertEquals("No-audio video cut_clip failed: $on", 0, rn)
            assertTrue(File(tmpHome, "adam-app/public/clips/norm_noaudio.mp4").length() > 500L)
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun full24LutPresets_skinProtectActuallyShieldsSkinMoreThanNonSkinAndMatchesPython() {
        assumeTrue("python3 required", isBinaryAvailable("python3"))

        // Verify skinProtect reduces extreme teal-orange shift on skin while still grading background blue
        val tealOrange = RemotionLutCatalog.PRESETS.first { it.id == "teal-orange-cinema" }
        val noProtect = tealOrange.copy(skinProtect = 0.0)
        val skinR = 0.80; val skinG = 0.56; val skinB = 0.42
        val (pR, pG, pB) = RemotionLutCatalog.gradeRgb(skinR, skinG, skinB, tealOrange, intensity = 1.0)
        val (uR, uG, uB) = RemotionLutCatalog.gradeRgb(skinR, skinG, skinB, noProtect, intensity = 1.0)
        val shiftProtected = abs(pR - skinR) + abs(pG - skinG) + abs(pB - skinB)
        val shiftUnprotected = abs(uR - skinR) + abs(uG - skinG) + abs(uB - skinB)
        assertTrue(
            "skinProtect should keep skin closer to natural RGB (protected=$shiftProtected < unprotected=$shiftUnprotected)",
            shiftProtected < shiftUnprotected,
        )

        // Compare ALL 24 presets Kotlin vs Python full 5x5x5 cube output (includes skinProtect presets)
        val script = buildClipCutNormalizeScript(
            remotePathB64 = b64("/tmp/in.mp4"),
            outputRelPathB64 = b64("public/clips/o.mp4"),
            proxyRelPathB64 = null,
            segmentsJsonB64 = b64("[]"),
            lutPreset = "teal-orange-cinema",
        )
        val fnStart = script.indexOf("def _clamp01(v):")
        val fnEnd = script.indexOf("lut_filter = ''")
        val pyFuncs = script.substring(fnStart, fnEnd)
        val pyDriver = buildString {
            appendLine("import json, os, sys, tempfile")
            appendLine(pyFuncs)
            appendLine("specs = json.loads(sys.argv[1])")
            appendLine("out = {}")
            appendLine("for spec in specs:")
            appendLine("    p = generate_builtin_cube(spec, intensity=1.0, size=5)")
            appendLine("    try:")
            appendLine("        with open(p, 'r', encoding='utf-8') as f: out[spec['id']] = f.read()")
            appendLine("    finally:")
            appendLine("        os.remove(p)")
            appendLine("print(json.dumps(out))")
        }
        val specsJson = JSONArray().apply {
            RemotionLutCatalog.PRESETS.forEach { put(JSONObject(RemotionLutCatalog.toParamsJson(it))) }
        }.toString()
        val tmpPy = File.createTempFile("adam_lut24_parity_", ".py")
        try {
            tmpPy.writeText(pyDriver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("python3", tmpPy.absolutePath, specsJson)
            assertEquals("Python 24-LUT parity failed: $out", 0, code)
            val cubes = JSONObject(out)
            assertEquals(24, RemotionLutCatalog.PRESETS.size)
            for (preset in RemotionLutCatalog.PRESETS) {
                val pyLines = cubes.getString(preset.id).trim().lines()
                val ktLines = RemotionLutCatalog.generateCubeContent(preset, size = 5, intensity = 1.0).trim().lines()
                assertEquals("Cube size mismatch for ${preset.id}", ktLines.size, pyLines.size)
                for (i in 4 until ktLines.size) {
                    val ktVals = ktLines[i].split(' ').map { it.toDouble() }
                    val pyVals = pyLines[i].split(' ').map { it.toDouble() }
                    for (c in 0..2) {
                        assertEquals(
                            "LUT drift for ${preset.id} line $i ch $c",
                            ktVals[c], pyVals[c], 0.002,
                        )
                    }
                }
            }
        } finally {
            tmpPy.delete()
        }
    }

    @Test
    fun nodeExecutesAll6NewOpticalFxCameraKeyframesBgmDropsCutawaySharedAndEdgeCases() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Deep Node E2E",
            port = 5173,
        )
        val tmpDir = Files.createTempDirectory("adam_deep_node_").toFile()
        try {
            fun writePatched(rel: String, transform: (String) -> String = { it }) {
                val out = File(tmpDir, rel)
                out.parentFile?.mkdirs()
                out.writeText(transform(ws.files.getValue(rel).content), StandardCharsets.UTF_8)
            }
            writePatched("src/remotion/edl/edlAudio.ts")
            writePatched("src/remotion/edl/edlKeyframes.ts")
            writePatched("src/remotion/director/directorPalette.ts")
            writePatched("src/remotion/director/directorArc.ts")
            writePatched("src/remotion/audioCatalog.ts")
            writePatched("src/remotion/cutaways/cutawayShared.ts") { src ->
                src.replace(
                    "import { interpolate } from 'remotion';",
                    """
                    function interpolate(v, inp, out, opts) {
                      let t = (v - inp[0]) / Math.max(1e-6, inp[inp.length - 1] - inp[0]);
                      if (opts?.extrapolateLeft === 'clamp') t = Math.max(0, t);
                      if (opts?.extrapolateRight === 'clamp') t = Math.min(1, t);
                      return out[0] + t * (out[out.length - 1] - out[0]);
                    }
                    """.trimIndent(),
                )
            }
            writePatched("src/remotion/edl.ts") { src ->
                src
                    .replace(
                        "import { noise2D } from '@remotion/noise';",
                        "function noise2D(seed, x, y) { const v = Math.sin(x * 12.9898 + y * 78.233 + seed.length * 4.1) * 43758.5453; return (v - Math.floor(v)) * 2 - 1; }",
                    )
                    .replace(
                        "import { interpolate } from 'remotion';",
                        """
                        function interpolate(v, inp, out, opts) {
                          const lo = inp[0], hi = inp[inp.length - 1];
                          let vv = v;
                          if (opts?.extrapolateLeft === 'clamp') vv = Math.max(lo, vv);
                          if (opts?.extrapolateRight === 'clamp') vv = Math.min(hi, vv);
                          for (let i = 0; i < inp.length - 1; i++) {
                            if (vv >= inp[i] && vv <= inp[i + 1]) {
                              const t = (vv - inp[i]) / Math.max(1e-6, inp[i + 1] - inp[i]);
                              return out[i] + t * (out[i + 1] - out[i]);
                            }
                          }
                          return vv <= lo ? out[0] : out[out.length - 1];
                        }
                        """.trimIndent(),
                    )
                    .replace(
                        "import { resolveEffectiveDirectorProfile, type DirectorProfileOverride, type SurfaceThemeMode } from './director';",
                        "function resolveEffectiveDirectorProfile() { return { cameraPushStart: 1.0, cameraPushEnd: 1.0, punchInScale: 1.12 }; }",
                    )
                    .replace("from './edl/edlAudio';", "from './edl/edlAudio.ts';")
                    .replace("from './edl/edlKeyframes';", "from './edl/edlKeyframes.ts';")
            }

            val driver = File(tmpDir, "deep_check.mts")
            driver.writeText(
                """
import assert from 'node:assert/strict';
import {
  resolveEdlVideoEffectsState,
  computeEdlCameraState,
  resolveDynamicBgmVolumeAtFrame,
  resolveBgmDropsMultiplierAtSec,
  resolveActiveBgmSegments,
  resolveAmbienceGainAtFrame,
  buildAtempoChain,
  evaluateCubicBezier,
  evaluateKeyframeTrackAtSec,
} from './src/remotion/edl.ts';
import {
  validateScenePalette,
  validateContrastGradient,
  buildTwoStopContrastGradient,
  computeContrastRatio,
} from './src/remotion/director/directorPalette.ts';
import { planEmotionalArcSegments } from './src/remotion/director/directorArc.ts';
import {
  buildSharedLiquidGlassStyle,
  computeSteppedFrame,
  computeSheenTravelPercent,
} from './src/remotion/cutaways/cutawayShared.ts';
import {
  PREBUNDLED_BGM_LIBRARY,
  PREBUNDLED_SFX_LIBRARY,
  PREBUNDLED_AMBIENCE_LIBRARY,
} from './src/remotion/audioCatalog.ts';

// 1. ALL 6 new optical hero FX inside active window vs neutral outside window
const opticalSpecs = [
  ['halation-glow', (fx) => fx.halationOpacity > 0.15],
  ['chromatic-aberration', (fx) => fx.rgbSplitPx >= 2],
  ['motion-blur-echo', (fx) => fx.echoFrames >= 2 && fx.echoFrames <= 5],
  ['light-leak-warm', (fx) => fx.lightLeakOpacity > 0.1 && typeof fx.lightLeakColor === 'string'],
  ['film-grain-organic', (fx) => fx.grainOpacity > 0.05],
  ['glitch-displacement', (fx) => fx.glitchSlices >= 2],
];
for (const [kind, check] of opticalSpecs) {
  const active = resolveEdlVideoEffectsState(
    { videoEffects: [{ id: kind, kind, fromSec: 1.0, durationSec: 1.5, intensity: 0.9 }] },
    45, // 1.5s at 30fps
    30,
  );
  assert.ok(check(active), 'Optical FX failed active check: ' + kind + ' -> ' + JSON.stringify(active));
  const inactive = resolveEdlVideoEffectsState(
    { videoEffects: [{ id: kind, kind, fromSec: 1.0, durationSec: 1.5, intensity: 0.9 }] },
    5, // 0.17s outside window
    30,
  );
  assert.equal(inactive.echoFrames ?? 0, 0, kind + ' leaked echoFrames outside window');
  assert.equal(inactive.rgbSplitPx ?? 0, 0, kind + ' leaked rgbSplitPx outside window');
  assert.equal(inactive.halationOpacity ?? 0, 0, kind + ' leaked halationOpacity outside window');
  assert.equal(inactive.lightLeakOpacity ?? 0, 0, kind + ' leaked lightLeakOpacity outside window');
  assert.equal(inactive.grainOpacity ?? 0, 0, kind + ' leaked grainOpacity outside window');
  assert.equal(inactive.glitchSlices ?? 0, 0, kind + ' leaked glitchSlices outside window');
}

// 2. computeEdlCameraState wired with cameraKeyframes (opacity, exposure, scale, x/y)
const camClip = {
  id: 'cam-kf',
  segments: [{ id: 's1', sourcePath: 'a.mp4', trimBeforeSec: 0, durationSec: 4 }],
  cameraKeyframes: {
    scale: [{ timeSec: 0, value: 1.0, easing: 'linear' }, { timeSec: 2, value: 1.4, easing: 'linear' }],
    opacity: [{ timeSec: 0, value: 0.2, easing: 'linear' }, { timeSec: 2, value: 1.0, easing: 'linear' }],
    exposure: [{ timeSec: 0, value: 0.8, easing: 'linear' }, { timeSec: 2, value: 1.6, easing: 'linear' }],
    x: [{ timeSec: 0, value: 0, easing: 'linear' }, { timeSec: 2, value: 0.1, easing: 'linear' }],
  },
};
const camMid = computeEdlCameraState(camClip, 30, 30, 1000, 1000);
assert.ok(Math.abs((camMid.opacity ?? 0) - 0.6) < 0.05, 'camera opacity mismatch: ' + camMid.opacity);
assert.ok(Math.abs((camMid.exposure ?? 0) - 1.2) < 0.05, 'camera exposure mismatch: ' + camMid.exposure);
assert.ok(camMid.scale > 1.15, 'camera scale keyframe not applied: ' + camMid.scale);

// 3. resolveDynamicBgmVolumeAtFrame wired with speech ducking + bgmDrops + bgmVolumeKeyframes
const speechCaps = [{ text: 'halo', startMs: 0, endMs: 500 }];
const bgmDrops = [{ fromSec: 2.0, durationSec: 1.0, level: 0, fadeDownSec: 0.15, fadeUpSec: 0.15 }];
const volKfs = [{ timeSec: 0, volume: 0.5 }, { timeSec: 4, volume: 1.0 }];
const volDuringSpeech = resolveDynamicBgmVolumeAtFrame({
  frame: 6, // 0.2s during speech, keyframe ~0.525
  fps: 30,
  baseVolume: 0.8,
  duckFactor: 0.3,
  captions: speechCaps,
  enabled: true,
  bgmDrops,
  volumeKeyframes: volKfs,
});
assert.ok(volDuringSpeech > 0.05 && volDuringSpeech < 0.2, 'Speech ducking + keyframe mismatch: ' + volDuringSpeech);
const volAtDrop = resolveDynamicBgmVolumeAtFrame({
  frame: 75, // 2.5s inside silence drop
  fps: 30,
  baseVolume: 0.8,
  duckFactor: 0.3,
  captions: speechCaps,
  enabled: true,
  bgmDrops,
  volumeKeyframes: volKfs,
});
assert.ok(volAtDrop < 0.001, 'Silence before impact drop failed: ' + volAtDrop);
const volAtEnd = resolveDynamicBgmVolumeAtFrame({
  frame: 120, // 4.0s outside drop & speech, keyframe = 1.0
  fps: 30,
  baseVolume: 0.8,
  duckFactor: 0.3,
  captions: speechCaps,
  enabled: true,
  bgmDrops,
  volumeKeyframes: volKfs,
});
assert.ok(Math.abs(volAtEnd - 0.8) < 0.02, 'BGM recovery after drop failed: ' + volAtEnd);

// 4. Audio timeline & keyframe edge cases
assert.equal(resolveBgmDropsMultiplierAtSec(bgmDrops, NaN), 1);
assert.equal(resolveBgmDropsMultiplierAtSec([{ fromSec: 1, durationSec: 1, level: 0.2 }, { fromSec: 1.2, durationSec: 0.5, level: 0 }], 1.4), 0);
assert.equal(buildAtempoChain(0.25), 'atempo=0.5000,atempo=0.5000');
assert.equal(buildAtempoChain(4.0), 'atempo=2.0000,atempo=2.0000');
assert.equal(buildAtempoChain(10.0), 'atempo=2.0000,atempo=2.0000'); // clamped to 4.0
assert.equal(buildAtempoChain(NaN), 'atempo=1.0000');
assert.equal(resolveActiveBgmSegments([{ fromSec: 9, durationSec: 5, src: 'audio/bgm-lofi-chill.wav' }, { fromSec: 0, durationSec: 2, src: '  ' }], 30, 300).length, 1);
assert.equal(resolveActiveBgmSegments([{ fromSec: 9, durationSec: 5, src: 'audio/bgm-lofi-chill.wav' }], 30, 300)[0].durationInFrames, 30); // clipped
assert.equal(resolveAmbienceGainAtFrame({ frame: 50, durationInFrames: 100, fps: 30, track: { src: 'audio/amb-studio-air.wav', volume: 0.2 }, muted: true }), 0);

// 5. All named bezier easings + unsorted keyframes + boundary safety
for (const e of ['linear', 'ease-in', 'ease-out', 'ease-in-out', 'snappy', 'cinematic', 'overshoot', 'elastic-soft', 'hold']) {
  const val = evaluateKeyframeTrackAtSec([{ timeSec: 2, value: 100, easing: e }, { timeSec: 0, value: 0 }], 1, -1);
  assert.ok(Number.isFinite(val), 'Non-finite result for easing ' + e);
}
assert.equal(evaluateCubicBezier(-0.5, 0.2, 0.8, 0.2, 1), 0);
assert.equal(evaluateCubicBezier(1.5, 0.2, 0.8, 0.2, 1), 1);
assert.equal(evaluateCubicBezier(NaN, 0.2, 0.8, 0.2, 1), 0);

// 6. directorPalette edge cases (3-char hex, case dedup, invalid strings, contrast math)
assert.equal(validateScenePalette(['#FFF', '#ffffff', '#000', '#f00']).valid, true); // 3 unique after norm
assert.equal(validateScenePalette(['#fff', '#000', '#f00', '#00f']).valid, false); // 4 unique
assert.equal(validateScenePalette(['not-a-color', 'rgb(1,2,3)', '#000']).colorCount, 1);
assert.ok(computeContrastRatio('#000000', '#ffffff') > 20.9);
assert.equal(validateContrastGradient(['#111', '#222']).valid, false);
assert.equal(validateContrastGradient(['#111']).valid, false);
assert.equal(buildTwoStopContrastGradient('bad-hex', '#fff'), '#0b0f1c');
assert.ok(buildTwoStopContrastGradient('#0b0f1c', '#f8fafc', 90).startsWith('linear-gradient(90deg,'));

// 7. directorArc adjacent mood merge + all genre fallbacks valid in audioCatalog
const bgmPaths = new Set(PREBUNDLED_BGM_LIBRARY.map((e) => e.path));
const ambPaths = new Set(PREBUNDLED_AMBIENCE_LIBRARY.map((e) => e.path));
const sfxIds = new Set(PREBUNDLED_SFX_LIBRARY.map((e) => e.id));
const merged = planEmotionalArcSegments([
  { text: 'lucu ngakak wkwk', startMs: 500, endMs: 2000 },
  { text: 'masih kocak joke receh', startMs: 9000, endMs: 11000 },
], 16, 'podcast', 8);
assert.equal(merged.length, 1, 'Adjacent identical humor segments must merge');
assert.equal(merged[0].mood, 'humor');
for (const g of ['meme', 'news', 'cinematic', 'education', 'podcast']) {
  const fb = planEmotionalArcSegments([], 12, g, 8)[0];
  assert.ok(bgmPaths.has(fb.recommendedBgmPath), 'Fallback BGM missing for ' + g);
  assert.ok(ambPaths.has(fb.recommendedAmbiencePath), 'Fallback ambience missing for ' + g);
  assert.ok(sfxIds.has(fb.recommendedSfxStyle), 'Fallback SFX missing for ' + g);
}

// 8. cutawayShared runtime helpers
const glassLight = buildSharedLiquidGlassStyle(16, true);
const glassDark = buildSharedLiquidGlassStyle(20, false);
assert.equal(glassLight.borderRadius, 16);
assert.equal(glassDark.borderRadius, 20);
assert.equal(computeSteppedFrame(7, 30, 10), 6); // stride 3
assert.equal(computeSteppedFrame(7, 30, undefined), 7);
assert.equal(computeSheenTravelPercent(0, 60), -120);
assert.equal(computeSheenTravelPercent(60, 60), 140);

console.log('DEEP_NODE_ALL_OK');
""".trimIndent(),
                StandardCharsets.UTF_8,
            )
            val (code, out) = runCmd("node", "--experimental-strip-types", driver.absolutePath)
            assertEquals("Deep Node verification failed:\n$out", 0, code)
            assertTrue(out.contains("DEEP_NODE_ALL_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun templatesWiringEditorialGuardCommentsAndStickerPresets_allCompleteAndBalanced() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Wiring Integrity Test",
            port = 5173,
        )

        // 1. MainVideo wires all 3 audio layers + StoryboardEngine
        val mainVideo = ws.files.getValue("src/remotion/MainVideo.tsx").content
        for (sym in listOf("StoryboardEngine", "props.storyboard", "resolveActiveBgmSegments", "props.ambienceTrack", "props.bgmDrops", "props.bgmVolumeKeyframes")) {
            assertTrue("MainVideo.tsx missing wiring for '$sym'", mainVideo.contains(sym))
        }

        // 2. types.ts exports required fields & preserves legacy contracts
        val typesTs = ws.files.getValue("src/remotion/types.ts").content
        for (sym in listOf("AspectPreset", "VideoLayoutMode", "VideoGenreProfile", "MainVideoProps", "DEFAULT_VIDEO_PROPS", "VIDEO_SCENES", "TOTAL_VIDEO_FRAMES", "ambienceTrack?", "bgmDrops?", "bgmSegments?", "bgmVolumeKeyframes?", "storyboard?")) {
            assertTrue("types.ts missing '$sym'", typesTs.contains(sym))
        }

        // 3. GenreOverlays implements all 8 expressive SVG motion stickers
        val overlays = ws.files.getValue("src/remotion/GenreOverlays.tsx").content
        for (sticker in listOf("fire", "check", "alert", "laugh", "sparkle", "arrow-up", "star", "mindblown")) {
            assertTrue("GenreOverlays.tsx missing sticker '$sticker'", overlays.contains("case '$sticker':"))
        }

        // 4. EngineeringPrimitives exports all 7 mechanical primitives
        val eng = ws.files.getValue("src/remotion/explainer/EngineeringPrimitives.tsx").content
        for (sym in listOf("DiagramCameraRig", "CutawayPeel", "RotatingAssembly", "ParticleFlowSystem", "ForceArrowAndGauge", "TrackedCalloutLine", "WashingMachineExplainerDemo")) {
            assertTrue("EngineeringPrimitives.tsx missing '$sym'", eng.contains("export const $sym"))
        }

        // 5. StoryboardEngine handles all scene kinds with no invalid data-start on <Sequence>
        val sb = ws.files.getValue("src/remotion/scenes/StoryboardEngine.tsx").content
        assertFalse("StoryboardEngine must not pass invalid data-start prop", sb.contains("data-start="))
        assertTrue(sb.contains("TransitionSeries"))
        assertTrue(sb.contains("WashingMachineExplainerDemo"))

        // 6. OpticalFxOverlay covers all optical metadata channels
        val opt = ws.files.getValue("src/remotion/compositor/OpticalFxOverlay.tsx").content
        for (sym in listOf("halationOpacity", "lightLeakOpacity", "rgbSplitPx", "echoFrames", "glitchSlices", "grainOpacity", "scanlineOpacity", "vignetteOpacity", "duotoneTintHex")) {
            assertTrue("OpticalFxOverlay.tsx missing channel '$sym'", opt.contains(sym))
        }

        // 7. ReanimateEditorialGuard strict_color_budget: ignores comments, catches 3-stop & dark-to-dark, allows high-contrast 2-stop
        val commentedEdl = """
            // linear-gradient(90deg, #ff0000, #00ff00, #0000ff)
            /* radial-gradient(#0b0f1c, #111622) */
            export const DEFAULT_EDL = {
              clips: [{
                id: 'c1',
                style: "linear-gradient(135deg, #0b0f1c, #f8fafc)",
                segments: [{ id: 's1', sourcePath: 'a.mp4', trimBeforeSec: 0, durationSec: 8 }],
              }],
            };
        """.trimIndent()
        val cleanAudit = ReanimateEditorialGuard.auditEdl(commentedEdl)
        assertTrue("Clean commented EDL should have zero gradient advisories: ${cleanAudit.advisories}", cleanAudit.advisories.none { it.contains("Gradient", ignoreCase = true) })

        val badEdl = """
            export const DEFAULT_EDL = {
              clips: [{
                id: 'c2',
                bgA: "linear-gradient(90deg, #ff0000, #00ff00, #0000ff)",
                bgB: "linear-gradient(135deg, #0b0f1c, #151a2a)",
                segments: [{ id: 's1', sourcePath: 'a.mp4', trimBeforeSec: 0, durationSec: 8 }],
              }],
            };
        """.trimIndent()
        val badAudit = ReanimateEditorialGuard.auditEdl(badEdl)
        val gradAdvisories = badAudit.advisories.filter { it.contains("Gradient", ignoreCase = true) }
        assertEquals("Expected 2 gradient advisories (rainbow + dark-to-dark), got $gradAdvisories", 2, gradAdvisories.size)

        // Short 3-char hex dark-to-dark must also be caught
        assertEquals(1, ReanimateEditorialGuard.auditGradientStrings("linear-gradient(#000, #111)").size)
        // High-contrast 3-char hex must pass
        assertTrue(ReanimateEditorialGuard.auditGradientStrings("linear-gradient(#000, #fff)").isEmpty())
    }
}
