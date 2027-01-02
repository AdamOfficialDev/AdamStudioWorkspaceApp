package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.parseClipCutOutput
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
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

class ReanimateLutFxFinalVerificationTest {

    private fun isBinaryAvailable(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("which", cmd).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun runCmd(
        vararg cmd: String,
        env: Map<String, String> = emptyMap(),
        timeoutSec: Long = 45,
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

    private fun scaffoldRemotion(): Map<String, String> {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Final VFX Verification",
            port = 5173,
        )
        return ws.files.mapValues { it.value.content }
    }

    @Test
    fun lutCatalogTsAndKotlin_haveExact1To1ParityAndAllGenreRecommendationsValid() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val lutTs = scaffoldRemotion()["src/remotion/lutCatalog.ts"].orEmpty()
        assertTrue(lutTs.isNotBlank())

        val jsBody = lutTs
            .replace(Regex("^import .*$", RegexOption.MULTILINE), "")
            .replace(Regex("export interface [^{]+\\{[^}]*\\}"), "")
            .replace("export const BUILTIN_LUT_CATALOG: readonly BuiltinLutPresetEntry[] =", "const BUILTIN_LUT_CATALOG =")
            .replace("export const BUILTIN_VIDEO_FX_PRESETS: readonly string[] =", "const BUILTIN_VIDEO_FX_PRESETS =")
            .replace("export const BUILTIN_LOOK_PRESETS: readonly string[] =", "const BUILTIN_LOOK_PRESETS =")
            .replace("export const BUILTIN_AUDIO_FX_PRESETS: readonly string[] =", "const BUILTIN_AUDIO_FX_PRESETS =")
            .replace(
                "export function resolveRecommendedLutPreset(genre?: VideoGenreProfile | string): string",
                "function resolveRecommendedLutPreset(genre)",
            )

        val driver = """
            $jsBody
            const genres = ['cinematic','motivation','meme','comedy-podcast','politics-news','news','debate','podcast','storytelling','explainer-tech','dark-saas-motion','product-promo','calm-aesthetic','velocity-montage','unknown-custom',undefined];
            const recs = {};
            for (const g of genres) {
              recs[String(g)] = resolveRecommendedLutPreset(g);
            }
            console.log(JSON.stringify({
              luts: BUILTIN_LUT_CATALOG,
              vfx: BUILTIN_VIDEO_FX_PRESETS,
              looks: BUILTIN_LOOK_PRESETS,
              afx: BUILTIN_AUDIO_FX_PRESETS,
              recs
            }));
        """.trimIndent()

        val tempJs = File.createTempFile("adam_lut_parity_", ".js")
        try {
            tempJs.writeText(driver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("node", tempJs.absolutePath)
            assertEquals("Node lutCatalog parity failed: $out", 0, code)
            val obj = JSONObject(out.trim())

            val tsLuts = obj.getJSONArray("luts")
            assertEquals(RemotionLutCatalog.PRESETS.size, tsLuts.length())
            for (i in 0 until tsLuts.length()) {
                val entry = tsLuts.getJSONObject(i)
                val kt = RemotionLutCatalog.PRESETS[i]
                assertEquals(kt.id, entry.getString("id"))
                assertEquals(kt.label, entry.getString("label"))
                assertEquals(kt.mood, entry.getString("mood"))
                val genresArr = entry.getJSONArray("genres")
                val tsGenres = (0 until genresArr.length()).map { genresArr.getString(it) }
                assertEquals("Genres mismatch for ${kt.id}", kt.genres, tsGenres)
            }

            val tsVfx = obj.getJSONArray("vfx").let { a -> (0 until a.length()).map { a.getString(it) } }
            val tsLooks = obj.getJSONArray("looks").let { a -> (0 until a.length()).map { a.getString(it) } }
            val tsAfx = obj.getJSONArray("afx").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS.filter { it != "none" }, tsVfx)
            assertEquals(RemotionLutCatalog.SUPPORTED_LOOK_PRESETS.filter { it != "none" }, tsLooks)
            assertEquals(RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS.filter { it != "none" }, tsAfx)

            val recs = obj.getJSONObject("recs")
            val validIds = RemotionLutCatalog.SUPPORTED_LUT_IDS.toSet()
            for (key in recs.keys()) {
                val recId = recs.getString(key)
                assertTrue("Recommended LUT '$recId' for genre '$key' is not in catalog", recId in validIds)
            }
        } finally {
            tempJs.delete()
        }
    }

    @Test
    fun kotlinAndPythonLutCubeGenerators_produceMathematicallyIdenticalOutput() {
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        val script = buildClipCutNormalizeScript(
            remotePathB64 = Base64.getEncoder().encodeToString("/tmp/in.mp4".toByteArray(StandardCharsets.UTF_8)),
            outputRelPathB64 = Base64.getEncoder().encodeToString("public/clips/o.mp4".toByteArray(StandardCharsets.UTF_8)),
            proxyRelPathB64 = null,
            segmentsJsonB64 = Base64.getEncoder().encodeToString("[]".toByteArray(StandardCharsets.UTF_8)),
            lutPreset = "kodak-2383",
        )
        val fnStart = script.indexOf("def _clamp01(v):")
        val fnEnd = script.indexOf("lut_filter = ''")
        assertTrue("Could not slice Python LUT generator", fnStart > 0 && fnEnd > fnStart)
        val pyFuncs = script.substring(fnStart, fnEnd)

        val pyDriver = buildString {
            appendLine("import json, os, sys, tempfile")
            appendLine(pyFuncs)
            appendLine("specs = json.loads(sys.argv[1])")
            appendLine("out = {}")
            appendLine("for intensity in (1.0, 0.55):")
            appendLine("    for spec in specs:")
            appendLine("        p = generate_builtin_cube(spec, intensity=intensity, size=9)")
            appendLine("        try:")
            appendLine("            with open(p, 'r', encoding='utf-8') as f:")
            appendLine("                out[f\"{spec['id']}@{intensity}\"] = f.read()")
            appendLine("        finally:")
            appendLine("            os.remove(p)")
            appendLine("print(json.dumps(out))")
        }

        val specsJson = JSONArray().apply {
            RemotionLutCatalog.PRESETS.forEach { put(JSONObject(RemotionLutCatalog.toParamsJson(it))) }
        }.toString()

        val tempPy = File.createTempFile("adam_lut_math_", ".py")
        try {
            tempPy.writeText(pyDriver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("python3", tempPy.absolutePath, specsJson)
            assertEquals("Python LUT generator failed: $out", 0, code)
            val cubes = JSONObject(out)
            for (intensity in listOf(1.0, 0.55)) {
                for (preset in RemotionLutCatalog.PRESETS) {
                    val pyCube = cubes.getString("${preset.id}@$intensity").trim().lines()
                    val ktCube = RemotionLutCatalog.generateCubeContent(preset, size = 9, intensity = intensity).trim().lines()
                    assertEquals("Line count drift for ${preset.id}@$intensity", ktCube.size, pyCube.size)
                    // Compare headers strictly
                    for (i in 0 until 4) {
                        assertEquals("Header mismatch for ${preset.id}@$intensity line $i", ktCube[i], pyCube[i])
                    }
                    // Compare every RGB lattice point within 1e-5
                    for (i in 4 until ktCube.size) {
                        val kp = ktCube[i].split(" ").map { it.toDouble() }
                        val pp = pyCube[i].split(" ").map { it.toDouble() }
                        for (c in 0..2) {
                            assertEquals(
                                "Math drift for ${preset.id}@$intensity row $i ch $c",
                                kp[c],
                                pp[c],
                                1e-5,
                            )
                        }
                    }
                }
            }
        } finally {
            tempPy.delete()
        }
    }

    @Test
    fun realFfmpeg_verifiesPixelTransformAudioPitchShiftVideoOnlyAndStateFlags() {
        assumeTrue(
            "ffmpeg/ffprobe/python3 required",
            isBinaryAvailable("ffmpeg") && isBinaryAvailable("ffprobe") && isBinaryAvailable("python3"),
        )
        val tempHome = Files.createTempDirectory("adam_lut_final_test_").toFile()
        try {
            val mediaDir = File(tempHome, ".adam-media").apply { mkdirs() }
            val appDir = File(tempHome, "adam-app").apply { mkdirs() }
            val lutsDir = File(appDir, "public/luts").apply { mkdirs() }

            val srcAv = File(mediaDir, "src_av.mp4")
            val srcVideoOnly = File(mediaDir, "src_video_only.mp4")

            val (g1, go1) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=30:duration=2",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
                srcAv.absolutePath,
            )
            assertEquals("src_av gen failed: $go1", 0, g1)

            val (g2, go2) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=30:duration=2",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-an",
                srcVideoOnly.absolutePath,
            )
            assertEquals("src_video_only gen failed: $go2", 0, g2)

            // Build a real custom invert 3D LUT inside ~/adam-app/public/luts/
            val customLutFile = File(lutsDir, "custom_invert.cube")
            val invertCube = buildString {
                appendLine("TITLE \"Invert Test\"")
                appendLine("LUT_3D_SIZE 2")
                appendLine("DOMAIN_MIN 0.0 0.0 0.0")
                appendLine("DOMAIN_MAX 1.0 1.0 1.0")
                for (bi in 0..1) {
                    for (gi in 0..1) {
                        for (ri in 0..1) {
                            appendLine("${1 - ri}.0 ${1 - gi}.0 ${1 - bi}.0")
                        }
                    }
                }
            }
            customLutFile.writeText(invertCube, StandardCharsets.UTF_8)
            val identityLutFile = File(lutsDir, "identity.cube")
            val identityCube = buildString {
                appendLine("TITLE \"Identity Test\"")
                appendLine("LUT_3D_SIZE 2")
                appendLine("DOMAIN_MIN 0.0 0.0 0.0")
                appendLine("DOMAIN_MAX 1.0 1.0 1.0")
                for (bi in 0..1) {
                    for (gi in 0..1) {
                        for (ri in 0..1) {
                            appendLine("$ri.0 $gi.0 $bi.0")
                        }
                    }
                }
            }
            identityLutFile.writeText(identityCube, StandardCharsets.UTF_8)

            val enc = Base64.getEncoder()
            val segsB64 = enc.encodeToString("""[{"startSec":0.0,"endSec":1.2}]""".toByteArray(StandardCharsets.UTF_8))

            fun runCut(
                srcFile: File,
                outRel: String,
                videoFilterPreset: String = "none",
                lookPreset: String = "none",
                lutPreset: String? = null,
                lutIntensity: Double = 1.0,
                audioFx: String = "none",
                lutPath: String? = null,
            ): Pair<Int, String> {
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = enc.encodeToString(srcFile.absolutePath.toByteArray(StandardCharsets.UTF_8)),
                    outputRelPathB64 = enc.encodeToString(outRel.toByteArray(StandardCharsets.UTF_8)),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = segsB64,
                    fps = 30,
                    normalizeLoudness = true,
                    makeProxy = false,
                    audioFx = audioFx,
                    videoFilterPreset = videoFilterPreset,
                    lookPreset = lookPreset,
                    lutPath = lutPath,
                    lutPreset = lutPreset,
                    lutIntensity = lutIntensity,
                )
                return runCmd("bash", "-c", script, env = mapOf("HOME" to tempHome.absolutePath))
            }

            fun parseClip(raw: String): JSONObject {
                val res = parseClipCutOutput(raw).getOrThrow()
                return JSONObject()
                    .put("outputRelPath", res.outputRelPath)
                    .put("hasAudio", res.hasAudio)
                    .put("colorGradeBaked", res.colorGradeBaked)
                    .put("lutApplied", res.lutApplied)
                    .put("durationSec", res.durationSec)
            }

            fun sampleFrameRgb(mp4: File): Triple<Double, Double, Double> {
                val py = """
                    import subprocess, sys
                    raw = subprocess.check_output([
                        'ffmpeg','-v','error','-ss','0.4','-i',sys.argv[1],
                        '-frames:v','1','-f','rawvideo','-pix_fmt','rgb24','-'
                    ])
                    n = len(raw) // 3
                    r = sum(raw[0::3]) / n
                    g = sum(raw[1::3]) / n
                    b = sum(raw[2::3]) / n
                    print(f'{r:.3f},{g:.3f},{b:.3f}')
                """.trimIndent()
                val (c, o) = runCmd("python3", "-c", py, mp4.absolutePath)
                assertEquals("RGB sample failed for ${mp4.name}: $o", 0, c)
                val p = o.trim().split(",").map { it.toDouble() }
                return Triple(p[0], p[1], p[2])
            }

            fun perPixelMae(a: File, b: File): Double {
                val py = """
                    import subprocess, sys
                    def load(path):
                        return subprocess.check_output([
                            'ffmpeg','-v','error','-ss','0.4','-i',path,
                            '-frames:v','1','-f','rawvideo','-pix_fmt','rgb24','-'
                        ])
                    x, y = load(sys.argv[1]), load(sys.argv[2])
                    n = min(len(x), len(y))
                    print(f'{sum(abs(x[i] - y[i]) for i in range(n)) / n:.3f}')
                """.trimIndent()
                val (c, o) = runCmd("python3", "-c", py, a.absolutePath, b.absolutePath)
                assertEquals("Per-pixel MAE failed: $o", 0, c)
                return o.trim().toDouble()
            }

            fun dominantFrequencyHz(mp4: File): Double {
                val py = """
                    import math, struct, subprocess, sys
                    sr = 16000
                    pcm = subprocess.check_output([
                        'ffmpeg','-v','error','-i',sys.argv[1],
                        '-ac','1','-ar',str(sr),'-f','s16le','-'
                    ])
                    samples = struct.unpack('<' + 'h' * (len(pcm)//2), pcm)
                    # Analyze middle 0.5s window with Goertzel sweep 150..900 Hz
                    start = len(samples) // 4
                    seg = samples[start:start + int(sr * 0.5)]
                    n = len(seg)
                    best_f, best_p = 0, -1.0
                    for f in range(150, 901, 5):
                        w = 2.0 * math.pi * f / sr
                        coeff = 2.0 * math.cos(w)
                        s1 = s2 = 0.0
                        for x in seg:
                            s0 = x + coeff * s1 - s2
                            s2, s1 = s1, s0
                        p = s1*s1 + s2*s2 - coeff*s1*s2
                        if p > best_p:
                            best_p, best_f = p, f
                    print(best_f)
                """.trimIndent()
                val (c, o) = runCmd("python3", "-c", py, mp4.absolutePath)
                assertEquals("Freq probe failed for ${mp4.name}: $o", 0, c)
                return o.trim().toDouble()
            }

            // 1. Clean baseline: no FX/LUT -> colorGradeBaked=false, lutApplied=false
            val (cBase, oBase) = runCut(srcAv, "public/clips/base.mp4")
            assertEquals("base failed: $oBase", 0, cBase)
            val jBase = parseClip(oBase)
            assertFalse("Unfiltered clip must have colorGradeBaked=false", jBase.getBoolean("colorGradeBaked"))
            assertFalse("Unfiltered clip must have lutApplied=false", jBase.getBoolean("lutApplied"))
            val rgbBase = sampleFrameRgb(File(appDir, "public/clips/base.mp4"))
            val freqBase = dominantFrequencyHz(File(appDir, "public/clips/base.mp4"))
            assertEquals("Baseline tone should stay near 440Hz", 440.0, freqBase, 20.0)

            // 2. LUT intensity 0.0 vs pure identity .cube (isolates FFmpeg yuv->rgb->yuv rounding) & vs intensity 1.0
            val baseFile = File(appDir, "public/clips/base.mp4")
            val (cId, oId) = runCut(srcAv, "public/clips/lut_id.mp4", lutPath = "public/luts/identity.cube")
            assertEquals("identity lut failed: $oId", 0, cId)
            val idFile = File(appDir, "public/clips/lut_id.mp4")

            val (cLut0, oLut0) = runCut(srcAv, "public/clips/lut0.mp4", lutPreset = "kodak-2383", lutIntensity = 0.0)
            assertEquals("lut0 failed: $oLut0", 0, cLut0)
            val lut0File = File(appDir, "public/clips/lut0.mp4")
            val maeIdVs0 = perPixelMae(idFile, lut0File)
            assertTrue(
                "intensity=0.0 must match pure identity LUT (mae=$maeIdVs0)",
                maeIdVs0 < 1.0,
            )

            val (cLut1, oLut1) = runCut(srcAv, "public/clips/lut1.mp4", lutPreset = "kodak-2383", lutIntensity = 1.0)
            assertEquals("lut1 failed: $oLut1", 0, cLut1)
            val mae0Vs1 = perPixelMae(lut0File, File(appDir, "public/clips/lut1.mp4"))
            assertTrue(
                "intensity=1.0 must visibly transform pixels vs intensity=0.0 (mae=$mae0Vs1)",
                mae0Vs1 > 5.0,
            )

            val (cDream, oDream) = runCut(srcAv, "public/clips/dreamy.mp4", videoFilterPreset = "dreamy-soft")
            assertEquals("dreamy-soft failed: $oDream", 0, cDream)
            val maeDream = perPixelMae(baseFile, File(appDir, "public/clips/dreamy.mp4"))
            assertTrue(
                "dreamy-soft must visibly transform pixels (mae=$maeDream)",
                maeDream > 3.0,
            )

            // 3. high-fashion-bw lookPreset actually desaturates RGB channels
            val (cBw, oBw) = runCut(srcAv, "public/clips/bw.mp4", lookPreset = "high-fashion-bw")
            assertEquals("high-fashion-bw failed: $oBw", 0, cBw)
            val rgbBw = sampleFrameRgb(File(appDir, "public/clips/bw.mp4"))
            val chromaSpread = abs(rgbBw.first - rgbBw.second) + abs(rgbBw.second - rgbBw.third)
            assertTrue("high-fashion-bw must be monochrome (spread=$chromaSpread)", chromaSpread < 3.0)

            // 4. Real audio pitch shift direction verified via Goertzel DFT
            val (cDeep, oDeep) = runCut(srcAv, "public/clips/deep.mp4", audioFx = "deep-voice")
            assertEquals("deep-voice failed: $oDeep", 0, cDeep)
            val freqDeep = dominantFrequencyHz(File(appDir, "public/clips/deep.mp4"))
            assertTrue("deep-voice must pitch down 440Hz tone (got ${freqDeep}Hz)", freqDeep in 300.0..390.0)

            val (cChip, oChip) = runCut(srcAv, "public/clips/chip.mp4", audioFx = "chipmunk")
            assertEquals("chipmunk failed: $oChip", 0, cChip)
            val freqChip = dominantFrequencyHz(File(appDir, "public/clips/chip.mp4"))
            assertTrue("chipmunk must pitch up 440Hz tone (got ${freqChip}Hz)", freqChip in 530.0..630.0)

            // 5. Video-only clip with audioFx + built-in LUT succeeds cleanly
            val (cVo, oVo) = runCut(
                srcVideoOnly,
                "public/clips/vo_fx.mp4",
                lutPreset = "teal-orange-cinema",
                audioFx = "deep-voice",
            )
            assertEquals("video-only clip failed: $oVo", 0, cVo)
            val jVo = parseClip(oVo)
            assertFalse(jVo.getBoolean("hasAudio"))
            assertTrue(jVo.getBoolean("lutApplied"))
            assertTrue(jVo.getBoolean("colorGradeBaked"))

            // 6. Real custom .cube overrides lutPreset and visibly inverts pixels
            val (cInv, oInv) = runCut(
                srcAv,
                "public/clips/custom_inv.mp4",
                lutPreset = "kodak-2383",
                lutPath = "public/luts/custom_invert.cube",
            )
            assertEquals("custom invert LUT failed: $oInv", 0, cInv)
            assertTrue(parseClip(oInv).getBoolean("lutApplied"))
            val rgbInv = sampleFrameRgb(File(appDir, "public/clips/custom_inv.mp4"))
            assertTrue(
                "Custom invert LUT must strongly invert RGB (base=$rgbBase, inv=$rgbInv)",
                abs((rgbBase.first + rgbInv.first) - 255.0) < 35.0,
            )

            // 7. Honest error paths (zero silent fallback to lutPreset)
            val (cMissCube, oMissCube) = runCut(
                srcAv,
                "public/clips/miss_cube.mp4",
                lutPreset = "kodak-2383",
                lutPath = "public/luts/does_not_exist.cube",
            )
            assertTrue("Missing custom .cube must fail honestly", cMissCube != 0)
            assertTrue("Expected missing .cube error: $oMissCube", oMissCube.contains("tidak ditemukan"))

            val (cBadExt, oBadExt) = runCut(srcAv, "public/clips/bad_ext.mp4", lutPath = "public/luts/not_lut.txt")
            assertTrue("Non-.cube extension must fail", cBadExt != 0)
            assertTrue("Expected .cube extension error: $oBadExt", oBadExt.contains("harus file .cube"))

            val (cOutside, oOutside) = runCut(srcAv, "public/clips/outside.mp4", lutPath = "/tmp/outside.cube")
            assertTrue("Path outside app/media must fail", cOutside != 0)
            assertTrue("Expected sandbox dir restriction error: $oOutside", oOutside.contains("harus berada di dalam"))
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun nodeVerifiesAll5NewVideoEffectsAndFlashCutoffs() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val edlTs = scaffoldRemotion()["src/remotion/edl.ts"].orEmpty()
        val start = edlTs.indexOf("export function resolveEdlVideoEffectsState(")
        val end = edlTs.indexOf("export interface SegmentTransitionVisual")
        assertTrue("Could not slice resolveEdlVideoEffectsState from edl.ts", start > 0 && end > start)

        val snippet = edlTs.substring(start, end)
            .replace(
                Regex("export function resolveEdlVideoEffectsState\\([\\s\\S]*?\\): ResolvedEdlVideoEffectState \\{"),
                "function resolveEdlVideoEffectsState(clip, frame, fps) {",
            )
            .replace("const filters: string[] = [];", "const filters = [];")
            .replace("let activeEffect: EdlVideoEffect | null = null;", "let activeEffect = null;")
            .replace("let freezeFrame: number | null = null;", "let freezeFrame = null;")
            .replace("let lightLeakColor: string | undefined;", "let lightLeakColor;")
            .replace("let duotoneTintHex: string | undefined;", "let duotoneTintHex;")

        val driver = """
            function noise2D(seed, x, y) {
              const v = Math.sin(x * 12.9898 + y * 78.233 + seed.length * 4.1) * 43758.5453;
              return (v - Math.floor(v)) * 2 - 1;
            }
            function interpolate(v, [in0, in1], [out0, out1]) {
              const t = Math.max(0, Math.min(1, (v - in0) / (in1 - in0)));
              return out0 + (out1 - out0) * t;
            }
            $snippet
            const check = (cond, msg) => { if (!cond) throw new Error(msg); };
            const wrap = (videoEffects) => ({ videoEffects });

            const outside = resolveEdlVideoEffectsState(wrap([{ kind: 'vhs-scanlines', fromSec: 2, durationSec: 1 }]), 0, 30);
            check(outside.filterCss === undefined && outside.activeEffect === null && outside.offsetX === 0 && outside.cameraScaleBoost === 1, 'outside window not neutral');

            const vhs = resolveEdlVideoEffectsState(wrap([{ kind: 'vhs-scanlines', fromSec: 0, durationSec: 1, intensity: 1 }]), 5, 30);
            check(vhs.filterCss.includes('saturate(') && vhs.filterCss.includes('contrast(') && vhs.filterCss.includes('brightness('), 'vhs filters missing');

            const dust = resolveEdlVideoEffectsState(wrap([{ kind: 'film-dust-flicker', fromSec: 0, durationSec: 1, intensity: 1 }]), 5, 30);
            check(dust.filterCss.includes('sepia(') && dust.filterCss.includes('brightness(') && dust.filterCss.includes('contrast('), 'dust filters missing');

            const rgbStart = resolveEdlVideoEffectsState(wrap([{ kind: 'rgb-glitch-flash', fromSec: 0, durationSec: 1, intensity: 1 }]), 2, 30);
            const rgbAfter = resolveEdlVideoEffectsState(wrap([{ kind: 'rgb-glitch-flash', fromSec: 0, durationSec: 1, intensity: 1 }]), 8, 30);
            check(rgbStart.filterCss && rgbStart.filterCss.includes('saturate('), 'rgb glitch start missing');
            check(rgbAfter.filterCss === undefined && rgbAfter.offsetX === 0, 'rgb glitch must end after 6 frames');

            const spot = resolveEdlVideoEffectsState(wrap([{ kind: 'spotlight-focus', fromSec: 0, durationSec: 1, intensity: 1 }]), 5, 30);
            check(spot.cameraScaleBoost > 1.01 && spot.filterCss.includes('contrast('), 'spotlight boost missing');

            const duo = resolveEdlVideoEffectsState(wrap([{ kind: 'duotone-tint', fromSec: 0, durationSec: 1, intensity: 1 }]), 5, 30);
            check(duo.filterCss.includes('grayscale(') && duo.filterCss.includes('contrast('), 'duotone filters missing');

            console.log('OK:VIDEO_FX_5');
        """.trimIndent()

        val tempJs = File.createTempFile("adam_vfx_state_", ".js")
        try {
            tempJs.writeText(driver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("node", tempJs.absolutePath)
            assertEquals("Node videoEffects test failed: $out", 0, code)
            assertTrue("Expected OK:VIDEO_FX_5, got: $out", out.trim().endsWith("OK:VIDEO_FX_5"))
        } finally {
            tempJs.delete()
        }
    }

    @Test
    fun parseClipCutOutput_supportsLegacyAndModernJsonSchemas() {
        val legacy = """
            __ADAM_CLIP_START__
            {"outputRelPath":"public/clips/old.mp4","outputSizeBytes":2048,"durationSec":3.5,"width":720,"height":1280,"fps":30,"hasAudio":true,"colorGradeBaked":false}
            __ADAM_CLIP_END__
        """.trimIndent()
        val parsedLegacy = parseClipCutOutput(legacy).getOrThrow()
        assertFalse("Legacy JSON without lutApplied must default to false", parsedLegacy.lutApplied)
        assertFalse(parsedLegacy.colorGradeBaked)

        val modern = """
            __ADAM_CLIP_START__
            {"outputRelPath":"public/clips/new.mp4","outputSizeBytes":4096,"durationSec":3.5,"width":1080,"height":1920,"fps":30,"hasAudio":true,"colorGradeBaked":true,"lutApplied":true}
            __ADAM_CLIP_END__
        """.trimIndent()
        val parsedModern = parseClipCutOutput(modern).getOrThrow()
        assertTrue(parsedModern.lutApplied)
        assertTrue(parsedModern.colorGradeBaked)
    }

    @Test
    fun sandboxVideoClipperTool_clampsIntensitySurfacesVmFailureAndGuardHasNoFalsePositive() = runBlocking {
        var simulateVmFailure = false
        val capturedCmds = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    path.endsWith("/state") || (path.contains("/sandbox/") && req.method == "GET") ->
                        """{"id":"sb-final-1","state":"started"}"""
                    path.endsWith("/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                        capturedCmds += cmd
                        val isClip = cmd.contains("__ADAM_CLIP_START__")
                        val exitCode = if (isClip && simulateVmFailure) 1 else 0
                        val out = when {
                            !isClip -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                            simulateVmFailure -> "ERROR: ffmpeg cut_clip gagal: simulated failure"
                            else -> """
                                __ADAM_CLIP_START__
                                {"outputRelPath":"public/clips/out.mp4","outputSizeBytes":5000,"durationSec":2.0,"width":1080,"height":1920,"fps":30,"hasAudio":true,"colorGradeBaked":true,"lutApplied":true}
                                __ADAM_CLIP_END__
                            """.trimIndent()
                        }
                        JSONObject().put("exitCode", exitCode).put("result", out).toString()
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Final Tool Contract Test",
            port = 5173,
        )
        val ctx = HarnessToolContext(
            runtime = HarnessRuntime(
                keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
                gitHubClient = GitHubClient(http),
                daytonaClient = DaytonaClient(http),
                streamClient = http,
                quickClient = http,
                activeCalls = mutableSetOf(),
            ),
            workspace = ws.copy(projectId = "proj-final-1", daytonaSandboxId = "sb-final-1"),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            builderMode = BuilderMode.REANIMATE,
        )

        fun cutArgs(intensity: Any?, lutPreset: String, lutPath: String? = null) = JSONObject()
            .put("action", "cut_clip")
            .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
            .put("segments", JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 2.0)))
            .put("lutPreset", lutPreset)
            .apply {
                if (intensity != null) put("lutIntensity", intensity)
                if (lutPath != null) put("lutPath", lutPath)
            }

        // Intensity clamping high & low
        val hi = SandboxVideoClipperTool.execute("sandbox_video_clipper", cutArgs(5.0, "kodak-2383"), ctx)
        assertTrue(hi.ok)
        assertEquals(1.0, hi.json.getDouble("lutIntensity"), 0.001)
        assertTrue(capturedCmds.last { it.contains("__ADAM_CLIP_START__") }.replace("'\\''", "'").contains("export ADAM_LUT_INTENSITY='1.000'"))

        val lo = SandboxVideoClipperTool.execute("sandbox_video_clipper", cutArgs(-2.0, "kodak-2383"), ctx)
        assertTrue(lo.ok)
        assertEquals(0.0, lo.json.getDouble("lutIntensity"), 0.001)
        assertTrue(capturedCmds.last { it.contains("__ADAM_CLIP_START__") }.replace("'\\''", "'").contains("export ADAM_LUT_INTENSITY='0.000'"))

        // Precedence when both lutPreset and builtin: lutPath are supplied
        val bothBuiltin = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            cutArgs(0.75, "moody-noir", lutPath = "builtin:fuji-eternal"),
            ctx,
        )
        assertTrue(bothBuiltin.ok)
        assertEquals("moody-noir", bothBuiltin.json.getString("lutPreset"))
        val bothCmd = capturedCmds.last { it.contains("__ADAM_CLIP_START__") }.replace("'\\''", "'")
        val specB64 = Regex("export ADAM_LUT_SPEC_B64='([^']+)'").find(bothCmd)?.groupValues?.get(1)
        assertNotNull(specB64)
        assertEquals("moody-noir", JSONObject(String(Base64.getDecoder().decode(specB64), StandardCharsets.UTF_8)).getString("id"))

        // VM failure surfaces honestly with ok=false and zero lutApplied flag
        simulateVmFailure = true
        val failed = SandboxVideoClipperTool.execute("sandbox_video_clipper", cutArgs(0.8, "moody-noir"), ctx)
        assertFalse("VM failure must return ok=false", failed.ok)
        assertFalse("VM failure must not leak lutApplied", failed.json.optBoolean("lutApplied", false))
        assertTrue("Expected honest FFmpeg failure message: ${failed.json}", failed.json.optString("error").contains("simulated failure"))

        // ReanimateEditorialGuard false-positive check on varied new transitions
        val variedEdl = """
            export const DEFAULT_EDL = {
              fps: 30,
              surfaceTheme: 'dark-neon',
              clips: [{
                id: 'c1',
                colorGrade: { baked: true },
                segments: [
                  { id: 's1', durationSec: 4, transition: 'cut' },
                  { id: 's2', durationSec: 4, transition: 'whip-pan-left' },
                  { id: 's3', durationSec: 4, transition: 'iris-circle' },
                  { id: 's4', durationSec: 4, transition: 'split-curtain' },
                  { id: 's5', durationSec: 4, transition: 'flash-white' },
                  { id: 's6', durationSec: 4, transition: 'glitch-slice' },
                ],
              }],
            };
        """.trimIndent()
        val audit = ReanimateEditorialGuard.auditEdl(variedEdl, "")
        assertTrue(
            "Varied transitions must not trigger repetition advisory: ${audit.advisories}",
            audit.advisories.none { it.contains("transisi") || it.contains("berturut-turut") },
        )
    }
}
