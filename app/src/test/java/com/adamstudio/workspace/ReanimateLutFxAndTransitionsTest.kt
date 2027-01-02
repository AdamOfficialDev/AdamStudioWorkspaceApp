package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import com.adamstudio.workspace.harness.transport.buildGeminiPayload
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

class ReanimateLutFxAndTransitionsTest {

    private fun isBinaryAvailable(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("which", cmd).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun runCmd(vararg cmd: String, env: Map<String, String> = emptyMap(), timeoutSec: Long = 30): Pair<Int, String> {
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

    @Test
    fun lutCatalog_generatesValidIridasCubeForAll24PresetsAndRespectsIntensity() {
        assertEquals(24, RemotionLutCatalog.PRESETS.size)
        for (preset in RemotionLutCatalog.PRESETS) {
            val cubeFull = RemotionLutCatalog.generateCubeContent(preset, size = 17, intensity = 1.0)
            val lines = cubeFull.trim().lines()
            assertTrue("${preset.id} missing TITLE", lines[0].startsWith("TITLE \""))
            assertEquals("${preset.id} wrong size header", "LUT_3D_SIZE 17", lines[1])
            assertEquals("DOMAIN_MIN 0.0 0.0 0.0", lines[2])
            assertEquals("DOMAIN_MAX 1.0 1.0 1.0", lines[3])
            val dataLines = lines.drop(4)
            assertEquals("${preset.id} expected 17^3 rows", 4913, dataLines.size)

            var maxDiffFromIdentity = 0.0
            for (bi in 0 until 17) {
                for (gi in 0 until 17) {
                    for (ri in 0 until 17) {
                        val idx = (bi * 17 + gi) * 17 + ri
                        val parts = dataLines[idx].split(" ")
                        assertEquals(3, parts.size)
                        val r = parts[0].toDouble()
                        val g = parts[1].toDouble()
                        val b = parts[2].toDouble()
                        assertTrue("r out of range for ${preset.id}: $r", r in 0.0..1.0)
                        assertTrue("g out of range for ${preset.id}: $g", g in 0.0..1.0)
                        assertTrue("b out of range for ${preset.id}: $b", b in 0.0..1.0)
                        val diff = maxOf(
                            abs(r - ri / 16.0),
                            abs(g - gi / 16.0),
                            abs(b - bi / 16.0),
                        )
                        if (diff > maxDiffFromIdentity) maxDiffFromIdentity = diff
                    }
                }
            }
            assertTrue("${preset.id} LUT had no visible color transform ($maxDiffFromIdentity)", maxDiffFromIdentity > 0.02)

            // Intensity 0.0 must be exact identity
            val (r0, g0, b0) = RemotionLutCatalog.gradeRgb(0.2, 0.5, 0.8, preset, intensity = 0.0)
            assertEquals(0.2, r0, 1e-6)
            assertEquals(0.5, g0, 1e-6)
            assertEquals(0.8, b0, 1e-6)
        }

        // Normalization aliases
        assertEquals("kodak-2383", RemotionLutCatalog.normalizeLutId("builtin:kodak-2383"))
        assertEquals("kodak-2383", RemotionLutCatalog.normalizeLutId("public/luts/kodak-2383.cube"))
        assertEquals("kodak-2383", RemotionLutCatalog.normalizeLutId("luts/kodak-2383.cube"))
        assertEquals("teal-orange-cinema", RemotionLutCatalog.normalizeLutId("  TEAL-ORANGE-CINEMA "))
        assertEquals(null, RemotionLutCatalog.normalizeLutId("not-a-lut"))
    }

    @Test
    fun videoClipperTool_schemaMatchesCatalog1To1AndPromptsReferenceNewAssets() {
        val caps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "edit video cinematic pakai lut",
            isReanimate = true,
        )
        val props = SandboxVideoClipperTool.declaration(caps)
            .getJSONObject("parameters")
            .getJSONObject("properties")

        fun enumSet(field: String): Set<String> {
            val arr = props.getJSONObject(field).getJSONArray("enum")
            return (0 until arr.length()).map { arr.getString(it) }.toSet()
        }

        assertEquals(RemotionLutCatalog.SUPPORTED_LUT_IDS.toSet(), enumSet("lutPreset"))
        assertEquals(RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS.toSet(), enumSet("videoFilterPreset"))
        assertEquals(RemotionLutCatalog.SUPPORTED_LOOK_PRESETS.toSet(), enumSet("lookPreset"))
        assertEquals(RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS.toSet(), enumSet("audioFx"))
        assertTrue(props.has("lutIntensity"))
        val actions = enumSet("action")
        assertTrue("extract_frame" in actions && "export_gif" in actions && "stabilize_clip" in actions)
        assertTrue(props.has("flipH") && props.has("rotateDeg") && props.has("vignette") && props.has("blurBackdropFill") && props.has("reverse"))

        val reanimatePrompt = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(reanimatePrompt.contains("lutPreset"))
        assertTrue(reanimatePrompt.contains("kodak-2383"))
        assertTrue(reanimatePrompt.contains("rgb-split"))
        assertTrue(reanimatePrompt.contains("deep-voice"))
        assertTrue(reanimatePrompt.contains("whip-pan-left"))
        assertTrue(reanimatePrompt.contains("vhs-scanlines"))

        val skillResult = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "edit podcast ini",
            workspace = null,
            githubProject = null,
        )
        assertTrue(skillResult.systemSection.contains("lutCatalog.ts"))
        assertTrue(skillResult.systemSection.contains("iris-circle"))
        assertTrue(skillResult.systemSection.contains("rgb-glitch-flash"))
    }

    @Test
    fun remotionScaffold_includesLutCatalogExpandedTransitionsAndEffectsWithZeroWarnings() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Pro VFX & LUT Studio",
            port = 5173,
        )
        val files = ws.files.mapValues { it.value.content }
        val lutCatalogTs = files["src/remotion/lutCatalog.ts"].orEmpty()
        val edlTs = files["src/remotion/edl.ts"].orEmpty()
        val motionTsx = files["src/remotion/MotionCutaways.tsx"].orEmpty()
        val compTsx = files["src/remotion/ClipCompositor.tsx"].orEmpty()

        assertTrue("lutCatalog.ts missing from scaffold", lutCatalogTs.isNotBlank())
        for (id in RemotionLutCatalog.SUPPORTED_LUT_IDS) {
            assertTrue("lutCatalog.ts missing LUT '$id'", lutCatalogTs.contains("id: '$id'"))
        }

        listOf(
            "wipe-right", "slide-left", "slide-right", "zoom-through",
            "whip-pan-left", "iris-circle", "split-curtain", "flash-white", "glitch-slice",
            "whip-pan-right", "wipe-up", "wipe-down", "fade-black", "fade-white",
            "diagonal-wipe", "shutter-bars", "spin-zoom",
            "resolveSegmentTransitionFlash",
            "vhs-scanlines", "film-dust-flicker", "rgb-glitch-flash", "spotlight-focus", "duotone-tint",
            "cool-noir", "warm-amber-glow", "vignette-dramatic", "strobe-flash", "heartbeat-zoom", "letterbox-cinematic",
        ).forEach { token ->
            assertTrue("edl.ts missing '$token'", edlTs.contains(token))
        }

        listOf(
            "vhs-scanlines", "film-dust-flicker", "rgb-glitch-flash", "spotlight-focus", "duotone-tint",
            "cool-noir", "warm-amber-glow", "vignette-dramatic", "strobe-flash", "heartbeat-zoom", "letterbox-cinematic",
        ).forEach { kind ->
            assertTrue("MotionCutaways.tsx missing overlay for '$kind'", motionTsx.contains("effect.kind === '$kind'"))
        }

        assertTrue("ClipCompositor.tsx missing resolveSegmentTransitionFlash", compTsx.contains("resolveSegmentTransitionFlash"))

        // Strict CPU-safety checks across all Remotion source files
        for ((name, content) in listOf(
            "lutCatalog.ts" to lutCatalogTs,
            "edl.ts" to edlTs,
            "MotionCutaways.tsx" to motionTsx,
            "ClipCompositor.tsx" to compTsx,
        )) {
            assertFalse("$name must not contain blur(", content.contains("blur("))
            assertFalse("$name must not contain backdropFilter", content.contains("backdropFilter"))
            assertFalse("$name must not contain feGaussianBlur", content.contains("feGaussianBlur"))
            assertFalse("$name must not contain mixBlendMode", content.contains("mixBlendMode"))
            assertFalse("$name must not set playbackRate={0}", content.contains("playbackRate={0}"))
        }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            allowGradients = true,
            forbidGradients = false,
            strictSolidRemotion = true,
        )
        assertTrue("Strict solid Remotion verification failed: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings in Remotion scaffold, got: $warnings", warnings.isEmpty())

        // Verify editorial guard lists new transition options on repetition
        val repeatedEdl = """
            export const DEFAULT_EDL = {
              fps: 30,
              clips: [{
                id: 'c1',
                segments: [
                  { id: 's1', durationSec: 5, transition: 'flash-white' },
                  { id: 's2', durationSec: 5, transition: 'flash-white' },
                  { id: 's3', durationSec: 5, transition: 'flash-white' },
                ],
              }],
            };
        """.trimIndent()
        val audit = ReanimateEditorialGuard.auditEdl(repeatedEdl, compTsx)
        assertTrue(audit.advisories.any { it.contains("whip-pan-left") && it.contains("iris-circle") })
    }

    @Test
    fun realFfmpegExecutesAllNewLutPresetsVideoFxLookPresetsAndAudioFx() {
        assumeTrue("ffmpeg/ffprobe/python3 required", isBinaryAvailable("ffmpeg") && isBinaryAvailable("ffprobe") && isBinaryAvailable("python3"))
        val tempHome = Files.createTempDirectory("adam_lut_fx_test_").toFile()
        try {
            val mediaDir = File(tempHome, ".adam-media").apply { mkdirs() }
            val appDir = File(tempHome, "adam-app").apply { mkdirs() }
            val src48k = File(mediaDir, "src_48k.mp4")
            val src44k = File(mediaDir, "src_44k.mp4")

            // Create crisp synthetic test videos with color bars + 440Hz tone at 48kHz & 44.1kHz
            val (gen48Code, gen48Out) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=30:duration=2",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
                src48k.absolutePath,
            )
            assertEquals("Failed to generate 48k sample: $gen48Out", 0, gen48Code)

            val (gen44Code, gen44Out) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=30:duration=2",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=2",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
                src44k.absolutePath,
            )
            assertEquals("Failed to generate 44.1k sample: $gen44Out", 0, gen44Code)

            val enc = Base64.getEncoder()
            val segsB64 = enc.encodeToString("""[{"startSec":0.0,"endSec":1.2}]""".toByteArray(StandardCharsets.UTF_8))

            fun runCutScript(
                srcFile: File,
                outRel: String,
                videoFilterPreset: String = "none",
                lookPreset: String = "none",
                lutPreset: String? = null,
                lutIntensity: Double = 1.0,
                audioFx: String = "none",
                lutPath: String? = null,
                extraEnv: Map<String, String> = emptyMap(),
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
                return runCmd("bash", "-c", script, env = mapOf("HOME" to tempHome.absolutePath) + extraEnv, timeoutSec = 45)
            }

            fun extractMarkedJson(raw: String): JSONObject {
                val start = raw.indexOf("__ADAM_CLIP_START__")
                val end = raw.indexOf("__ADAM_CLIP_END__")
                assertTrue("Missing clip markers in output: $raw", start >= 0 && end > start)
                val body = raw.substring(start + "__ADAM_CLIP_START__".length, end).trim()
                return JSONObject(body)
            }

            // 1. Test combined built-in LUT + videoFilterPreset + deep-voice on 48kHz
            val (c1, o1) = runCutScript(
                srcFile = src48k,
                outRel = "public/clips/combo_48k.mp4",
                videoFilterPreset = "film-grain",
                lutPreset = "kodak-2383",
                lutIntensity = 0.85,
                audioFx = "deep-voice",
            )
            assertEquals("combo_48k failed: $o1", 0, c1)
            val j1 = extractMarkedJson(o1)
            assertTrue(j1.getBoolean("lutApplied"))
            assertTrue(j1.getBoolean("colorGradeBaked"))
            assertTrue(j1.getBoolean("hasAudio"))
            assertEquals("Duration drifted on deep-voice 48kHz", 1.2, j1.getDouble("durationSec"), 0.25)

            // 2. Test chipmunk pitch-shift on 44.1kHz (verifies dynamic sample-rate handling)
            val (c2, o2) = runCutScript(
                srcFile = src44k,
                outRel = "public/clips/chipmunk_44k.mp4",
                audioFx = "chipmunk",
            )
            assertEquals("chipmunk_44k failed: $o2", 0, c2)
            val j2 = extractMarkedJson(o2)
            assertTrue(j2.getBoolean("hasAudio"))
            assertEquals("Duration drifted on chipmunk 44.1kHz", 1.2, j2.getDouble("durationSec"), 0.25)

            // 3. Test ALL new videoFilterPresets directly in FFmpeg
            for (preset in listOf("rgb-split", "film-grain", "vhs-retro", "crisp-sharpen", "duotone-cobalt", "duotone-crimson", "dreamy-soft")) {
                val (code, out) = runCutScript(
                    srcFile = src48k,
                    outRel = "public/clips/vfx_$preset.mp4",
                    videoFilterPreset = preset,
                )
                assertEquals("videoFilterPreset '$preset' failed: $out", 0, code)
                assertTrue(File(appDir, "public/clips/vfx_$preset.mp4").length() > 1024)
            }

            // 4. Test ALL new lookPresets directly in FFmpeg
            for (look in listOf("golden-hour-glow", "moody-emerald", "warm-sepia-matte", "high-fashion-bw")) {
                val (code, out) = runCutScript(
                    srcFile = src48k,
                    outRel = "public/clips/look_$look.mp4",
                    lookPreset = look,
                )
                assertEquals("lookPreset '$look' failed: $out", 0, code)
                assertTrue(File(appDir, "public/clips/look_$look.mp4").length() > 1024)
            }

            // 5. Test ALL new audioFx directly in FFmpeg
            for (afx in listOf("megaphone", "hall-reverb", "underwater-muffled")) {
                val (code, out) = runCutScript(
                    srcFile = src48k,
                    outRel = "public/clips/afx_$afx.mp4",
                    audioFx = afx,
                )
                assertEquals("audioFx '$afx' failed: $out", 0, code)
                assertTrue(File(appDir, "public/clips/afx_$afx.mp4").length() > 1024)
            }

            // 6. Test builtin:<id> alias through lutPath
            val (cAlias, oAlias) = runCutScript(
                srcFile = src48k,
                outRel = "public/clips/lut_alias.mp4",
                lutPath = "builtin:teal-orange-cinema",
                lutIntensity = 0.7,
            )
            assertEquals("builtin LUT alias failed: $oAlias", 0, cAlias)
            assertTrue(extractMarkedJson(oAlias).getBoolean("lutApplied"))

            // 7. Test path traversal is still blocked
            val (cTrav, oTrav) = runCutScript(
                srcFile = src48k,
                outRel = "public/clips/lut_bad.mp4",
                lutPath = "../etc/evil.cube",
            )
            assertTrue("Traversal lutPath must fail", cTrav != 0)
            assertTrue("Expected honest path error: $oTrav", oTrav.contains("Path LUT tidak aman"))

            // 8. Test missing source with built-in LUT exits cleanly without leaking temp .cube files
            val tmpCheckDir = File(tempHome, "tmpcheck").apply { mkdirs() }
            val (cMiss, _) = runCutScript(
                srcFile = File(mediaDir, "does_not_exist.mp4"),
                outRel = "public/clips/lut_missing.mp4",
                lutPreset = "kodak-2383",
                extraEnv = mapOf("TMPDIR" to tmpCheckDir.absolutePath),
            )
            assertTrue("Missing source must fail", cMiss != 0)
            val leakedCubes = tmpCheckDir.listFiles { f -> f.name.startsWith("adam_lut_") }?.toList().orEmpty()
            assertTrue("Temp LUT file leaked on early failure: $leakedCubes", leakedCubes.isEmpty())
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun nodeVerifiesAllSegmentTransitionsAndFlashHelpers() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Transition Math Test",
            port = 5173,
        )
        val edlTs = ws.files["src/remotion/edl.ts"]?.content.orEmpty()
        val visStart = edlTs.indexOf("export function resolveSegmentTransitionVisual(")
        val flashEnd = edlTs.indexOf("export interface CutawayEnvelopeVisual")
        assertTrue("Could not slice transition helpers from edl.ts", visStart > 0 && flashEnd > visStart)
        val snippet = edlTs.substring(visStart, flashEnd)
            .replace(Regex("export interface [^{]+\\{[^}]*\\}"), "")
            .replace(Regex("export function (\\w+)\\(([^)]*)\\):[^\\{]+\\{"), "function $1($2) {")
            .replace(": EdlSegmentTransition | undefined", "")
            .replace(": number", "")
            .replace("= 0.28", "= 0.28")

        val jsDriver = """
            function interpolate(v, [in0, in1, in2], [out0, out1, out2], opts) {
              if (in2 === undefined) {
                const t = Math.max(0, Math.min(1, (v - in0) / (in1 - in0)));
                return out0 + (out1 - out0) * t;
              }
              if (v <= in1) {
                const t = Math.max(0, Math.min(1, (v - in0) / (in1 - in0)));
                return out0 + (out1 - out0) * t;
              }
              const t = Math.max(0, Math.min(1, (v - in1) / (in2 - in1)));
              return out1 + (out2 - out1) * t;
            }
            $snippet
            const kinds = ['cut','fade','wipe-left','wipe-right','slide-up','slide-left','slide-right','zoom-punch','zoom-through','whip-pan-left','iris-circle','split-curtain','flash-white','glitch-slice'];
            const out = {};
            for (const k of kinds) {
              const start = resolveSegmentTransitionVisual(k, 0, 60, 30, 0.28);
              const mid = resolveSegmentTransitionVisual(k, 4, 60, 30, 0.28);
              const end = resolveSegmentTransitionVisual(k, 20, 60, 30, 0.28);
              const f0 = resolveSegmentTransitionFlash(k, 0, 60, 30, 0.28);
              const fLate = resolveSegmentTransitionFlash(k, 20, 60, 30, 0.28);
              if (end.opacity !== 1) throw new Error(k + ' end opacity=' + end.opacity);
              if (fLate !== null) throw new Error(k + ' leaked late flash');
              out[k] = { start, mid, end, f0 };
            }
            if (!out['iris-circle'].start.clipPath.includes('circle(')) throw new Error('iris-circle missing circle clipPath');
            if (!out['split-curtain'].start.clipPath.includes('inset(0 50.0% 0 50.0%)')) throw new Error('split-curtain start wrong');
            if (out['flash-white'].f0 === null || out['flash-white'].f0.color !== '#ffffff') throw new Error('flash-white missing white flash');
            if (out['glitch-slice'].f0 === null) throw new Error('glitch-slice missing chromatic flash');
            console.log('OK:' + kinds.length);
        """.trimIndent()

        val tempJs = File.createTempFile("adam_tx_test_", ".js")
        try {
            tempJs.writeText(jsDriver, StandardCharsets.UTF_8)
            val (code, out) = runCmd("node", tempJs.absolutePath)
            assertEquals("Node transition test failed: $out", 0, code)
            assertTrue("Expected OK:14, got: $out", out.trim().endsWith("OK:14"))
        } finally {
            tempJs.delete()
        }
    }

    @Test
    fun lutPresetValidation_isCaseInsensitiveAndRejectsUnknownPresetHonestly() = runBlocking {
        val preset = RemotionLutCatalog.findPreset("Kodak-2383")
        assertNotNull(preset)
        assertEquals("kodak-2383", preset?.id)
        val paramsJson = JSONObject(RemotionLutCatalog.toParamsJson(preset!!))
        assertEquals("kodak-2383", paramsJson.getString("id"))
        assertEquals(3, paramsJson.getJSONArray("lift").length())
        assertEquals(3, paramsJson.getJSONArray("gamma").length())
        assertEquals(3, paramsJson.getJSONArray("gain").length())

        val capturedCmds = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    path.endsWith("/state") || path.contains("/sandbox/") && req.method == "GET" ->
                        """{"id":"sb-lut-1","state":"started"}"""
                    path.endsWith("/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                        capturedCmds += cmd
                        val out = if (cmd.contains("__ADAM_CLIP_START__")) {
                            """
                            __ADAM_CLIP_START__
                            {"outputRelPath":"public/clips/out.mp4","outputSizeBytes":12345,"durationSec":2.0,"width":1080,"height":1920,"fps":30,"hasAudio":true,"colorGradeBaked":true,"lutApplied":true}
                            __ADAM_CLIP_END__
                            """.trimIndent()
                        } else {
                            "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                        }
                        JSONObject().put("exitCode", 0).put("result", out).toString()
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
            projectTitle = "LUT Validation Test",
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
            workspace = ws.copy(projectId = "proj-lut-1", daytonaSandboxId = "sb-lut-1"),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            builderMode = BuilderMode.REANIMATE,
        )

        val badPreset = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("segments", JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 2.0)))
                .put("lutPreset", "not-a-real-lut"),
            ctx,
        )
        assertFalse("Unknown lutPreset must fail", badPreset.ok)
        assertTrue(badPreset.json.optString("error").contains("kodak-2383"))

        val badBuiltinPath = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("segments", JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 2.0)))
                .put("lutPath", "builtin:does-not-exist"),
            ctx,
        )
        assertFalse("Unknown builtin: lutPath must fail", badBuiltinPath.ok)
        assertTrue(badBuiltinPath.json.optString("error").contains("kodak-2383"))

        val customOverride = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("segments", JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 2.0)))
                .put("lutPreset", "kodak-2383")
                .put("lutPath", "public/luts/custom.cube"),
            ctx,
        )
        assertTrue("Custom override failed: ${customOverride.json}", customOverride.ok)
        assertEquals("public/luts/custom.cube", customOverride.json.optString("lutPath"))
        assertFalse("Custom lutPath must suppress echoed lutPreset", customOverride.json.has("lutPreset"))
        assertTrue(customOverride.json.optBoolean("lutApplied"))
        val customCmd = capturedCmds.last { it.contains("__ADAM_CLIP_START__") }.replace("'\\''", "'")
        val expectedCustomB64 = Base64.getEncoder().encodeToString("public/luts/custom.cube".toByteArray(StandardCharsets.UTF_8))
        assertTrue("Custom cut_clip must send ADAM_LUT_B64", customCmd.contains("export ADAM_LUT_B64='$expectedCustomB64'"))

        val builtinAlias = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/raw.mp4")
                .put("segments", JSONArray().put(JSONObject().put("startSec", 0.0).put("endSec", 2.0)))
                .put("lutPath", "builtin:teal-orange-cinema")
                .put("lutIntensity", 0.65),
            ctx,
        )
        assertTrue("builtin: alias failed: ${builtinAlias.json}", builtinAlias.ok)
        assertEquals("teal-orange-cinema", builtinAlias.json.optString("lutPreset"))
        assertEquals(0.65, builtinAlias.json.optDouble("lutIntensity"), 0.001)
        val builtinCmd = capturedCmds.last { it.contains("__ADAM_CLIP_START__") }.replace("'\\''", "'")
        assertTrue("builtin: alias must send empty ADAM_LUT_B64", builtinCmd.contains("export ADAM_LUT_B64=''"))
        assertTrue("builtin: alias must send ADAM_LUT_INTENSITY='0.650'", builtinCmd.contains("export ADAM_LUT_INTENSITY='0.650'"))
        val specMatch = Regex("export ADAM_LUT_SPEC_B64='([^']+)'").find(builtinCmd)
        assertNotNull("builtin: alias must populate ADAM_LUT_SPEC_B64", specMatch)
        val decodedSpec = JSONObject(String(Base64.getDecoder().decode(specMatch!!.groupValues[1]), StandardCharsets.UTF_8))
        assertEquals("teal-orange-cinema", decodedSpec.getString("id"))
    }

    @Test
    fun allHarnessAndLiveToolDeclarations_obeyGeminiSchemaEnumAndTypeContract() {
        val allowedTypes = setOf("OBJECT", "ARRAY", "STRING", "NUMBER", "INTEGER", "BOOLEAN")

        fun validateSchemaNode(node: JSONObject, path: String) {
            val type = node.optString("type", "")
            assertTrue("Schema node $path must declare valid Gemini type, got '$type'", type in allowedTypes)
            if (node.has("enum")) {
                assertEquals(
                    "Gemini Schema.enum at $path is ONLY allowed when type == STRING (found type='$type')",
                    "STRING",
                    type,
                )
                val enumArr = node.optJSONArray("enum")
                assertNotNull("enum at $path must be a JSONArray", enumArr)
                assertTrue("enum at $path must not be empty", enumArr!!.length() > 0)
                for (i in 0 until enumArr.length()) {
                    val item = enumArr.opt(i)
                    assertTrue(
                        "enum[$i] at $path must be String (TYPE_STRING), got ${item?.javaClass?.simpleName} ($item)",
                        item is String && item.isNotBlank(),
                    )
                }
            }
            if (type == "ARRAY") {
                val items = node.optJSONObject("items")
                assertNotNull("ARRAY node at $path must define items", items)
                validateSchemaNode(items!!, "$path.items")
            }
            if (type == "OBJECT") {
                val props = node.optJSONObject("properties")
                if (props != null) {
                    val keys = props.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val propNode = props.optJSONObject(key)
                        assertNotNull("Property '$key' at $path must be JSONObject", propNode)
                        validateSchemaNode(propNode!!, "$path.properties.$key")
                    }
                    val req = node.optJSONArray("required")
                    if (req != null) {
                        for (i in 0 until req.length()) {
                            val reqName = req.optString(i)
                            assertTrue(
                                "Required field '$reqName' at $path must exist in properties",
                                props.has(reqName),
                            )
                        }
                    }
                }
            }
        }

        val caps = HarnessCapabilities(
            workspace = WorkspaceEngine.createEmptyWorkspace().copy(
                daytonaSandboxId = "sb-schema-test",
                vmBacked = true,
                files = mapOf("package.json" to com.adamstudio.workspace.data.model.WorkspaceFile("package.json", "{}", "json")),
            ),
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = true,
            hasLargeAttachment = true,
            isPureBackendTask = false,
            latestUserPrompt = "edit video podcast reanimate",
            isReanimate = true,
        )
        val harnessDecls = HarnessToolRegistry.buildDeclarations(caps)
        assertTrue("Expected non-empty Harness declarations", harnessDecls.length() >= 20)

        var sawClipper = false
        for (i in 0 until harnessDecls.length()) {
            val decl = harnessDecls.getJSONObject(i)
            val name = decl.getString("name")
            val params = decl.getJSONObject("parameters")
            validateSchemaNode(params, "harness[$i:$name]")
            if (name == "sandbox_video_clipper") {
                sawClipper = true
                val rotSchema = params.getJSONObject("properties").getJSONObject("rotateDeg")
                assertEquals("INTEGER", rotSchema.getString("type"))
                assertFalse(
                    "rotateDeg must not declare enum on INTEGER schema (causes Gemini HTTP 400)",
                    rotSchema.has("enum"),
                )
            }
        }
        assertTrue("Expected sandbox_video_clipper in Reanimate declarations", sawClipper)

        val geminiPayload = buildGeminiPayload(
            contents = JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "test"))),
            ),
            systemInstruction = "Test",
            maxOutputTokens = 1024,
            includeThoughts = false,
            thinkingLevel = ThinkingLevel.LOW,
            withThinkingConfig = true,
            functionDeclarations = harnessDecls,
            withGoogleSearch = false,
            withUrlContext = false,
            withToolConfig = true,
        )
        assertEquals(
            harnessDecls.length(),
            geminiPayload.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").length(),
        )

        val liveDecls = LiveToolRegistry.toFunctionDeclarationsJsonArray()
        assertTrue("Expected 53 Live tool declarations", liveDecls.length() >= 53)
        for (i in 0 until liveDecls.length()) {
            val decl = liveDecls.getJSONObject(i)
            validateSchemaNode(decl.getJSONObject("parameters"), "live[$i:${decl.getString("name")}]")
        }
    }
}
