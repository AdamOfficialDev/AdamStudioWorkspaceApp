package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
import kotlin.math.sqrt

/**
 * End-to-end verification for the 4-phase Reanimate studio upgrade:
 * - Phase 1: Stereo DSP audio (58 tracks), ambience tool, 2-pass linear loudnorm, edlAudio.ts
 * - Phase 2: HSL skin-tone LUT parity, bezier keyframes, optical FX, live A/B transitions, SVG stickers
 * - Phase 3: Strict color budget & contrast gradient guard, emotional arc detection & catalog sync
 * - Phase 4: Modularized templates, EngineeringPrimitives, StoryboardEngine, strict solid-style compliance
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReanimateMaxUpgradeE2eTest {

    private fun isBinaryAvailable(cmd: String): Boolean = try {
        val p = ProcessBuilder("which", cmd).redirectErrorStream(true).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    private fun runCmd(
        vararg args: String,
        env: Map<String, String> = emptyMap(),
        timeoutSec: Long = 60,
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

    private fun wavChannelsAndRms(wavBytes: ByteArray): Triple<Int, Double, Double> {
        val hdr = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))
        val channels = hdr.getShort(22).toInt()
        val pcm = ByteBuffer.wrap(wavBytes, 44, wavBytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        var sumL = 0.0
        var sumR = 0.0
        val frames = (wavBytes.size - 44) / (channels * 2)
        for (i in 0 until frames) {
            val l = pcm.getShort().toDouble() / 32768.0
            sumL += l * l
            val r = if (channels == 2) pcm.getShort().toDouble() / 32768.0 else l
            sumR += r * r
        }
        return Triple(channels, sqrt(sumL / frames.coerceAtLeast(1)), sqrt(sumR / frames.coerceAtLeast(1)))
    }

    @Test
    fun phase1_stereoDspAudioAndGenerateRemotionAudioToolSupportAmbienceAndNewSfx() = runBlocking {
        // Verify new comedy & mechanical SFX + ambience beds produce real non-silent stereo WAVs
        val newSfx = listOf(
            "sad-trombone", "slide-whistle", "boing", "crowd-laugh", "crickets", "slap", "awkward-silence",
            "motor-hum", "gear-click", "water-flow", "bubble-pop", "solenoid-click",
            "steam-hiss", "hydraulic-whoosh", "electric-spark",
        )
        for (sfx in newSfx) {
            assertTrue("Missing SFX style '$sfx'", sfx in RemotionAudioGenerator.SUPPORTED_SFX_STYLES)
            val track = RemotionAudioGenerator.generateSfxTrack(style = sfx)
            assertEquals(2, track.channels)
            val (ch, rmsL, rmsR) = wavChannelsAndRms(track.wavBytes)
            assertEquals("SFX $sfx must encode 2 channels", 2, ch)
            assertTrue("SFX $sfx L channel silent (rms=$rmsL)", rmsL > 0.005)
            assertTrue("SFX $sfx R channel silent (rms=$rmsR)", rmsR > 0.005)
        }

        for (amb in RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES) {
            val track = RemotionAudioGenerator.generateAmbienceTrack(style = amb, durationSec = 2.5)
            assertEquals(2, track.channels)
            val (ch, rmsL, rmsR) = wavChannelsAndRms(track.wavBytes)
            assertEquals("Ambience $amb must encode 2 channels", 2, ch)
            assertTrue("Ambience $amb L channel silent (rms=$rmsL)", rmsL > 0.002)
            assertTrue("Ambience $amb R channel silent (rms=$rmsR)", rmsR > 0.002)
        }

        // Verify GenerateRemotionAudioTool end-to-end execution for kind="ambience"
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Audio Tool E2E",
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
            latestUserPrompt = "buat sound ambience studio",
            preferredModel = "gemini-2.5-flash",
            onWorkspaceUpdate = { latestWs = it },
            onPlan = {},
            onStatus = {},
        )
        val ambRes = GenerateRemotionAudioTool.execute(
            toolName = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "ambience")
                .put("style", "mechanical-bed")
                .put("durationSec", 3.0),
            ctx = ctx,
        )
        assertTrue("Expected ambience generation ok=true: ${ambRes.json}", ambRes.ok)
        val savedPath = ambRes.json.getString("path")
        assertTrue("Expected amb- prefix in path, got $savedPath", savedPath.startsWith("public/audio/amb-"))
        assertTrue("Workspace missing saved ambience file $savedPath", latestWs.files.containsKey(savedPath))

        val sfxRes = GenerateRemotionAudioTool.execute(
            toolName = "generate_remotion_audio",
            args = JSONObject()
                .put("kind", "sfx")
                .put("style", "motor-hum"),
            ctx = ctx.copy(workspace = latestWs),
        )
        assertTrue("Expected motor-hum SFX ok=true: ${sfxRes.json}", sfxRes.ok)
        assertTrue(sfxRes.json.getString("path").contains("sfx-motor-hum"))
    }

    @Test
    fun phase1_realFfmpeg_executesTwoPassLinearLoudnormAndSilentFallback() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_2pass_ln_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // 1. Normal tone input -> 2-pass linear loudnorm succeeds
            val srcTone = File(mediaDir, "tone.mp4")
            val (c1, log1) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x180:rate=30:duration=1.2",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=1.2",
                "-filter:a", "volume=0.2",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest",
                srcTone.absolutePath,
            )
            assertEquals("tone fixture failed: $log1", 0, c1)

            val scriptTone = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcTone.absolutePath),
                outputRelPathB64 = b64("public/clips/norm_tone.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":1.0}]"""),
                normalizeLoudness = true,
                targetLufs = -14.0,
            )
            assertTrue("Script must use 2-pass linear loudnorm", scriptTone.contains("linear=true"))
            assertTrue("Script must measure with print_format=json", scriptTone.contains("print_format=json"))
            val (rcTone, outTone) = runCmd("bash", "-c", scriptTone, env = env)
            assertEquals("2-pass loudnorm on tone failed: $outTone", 0, rcTone)
            assertTrue(File(tmpHome, "adam-app/public/clips/norm_tone.mp4").length() > 1000L)

            // 2. Silent input -> graceful fallback without crashing
            val srcSilent = File(mediaDir, "silent.mp4")
            val (c2, log2) = runCmd(
                "ffmpeg", "-y", "-v", "error",
                "-f", "lavfi", "-i", "color=c=black:size=320x180:rate=30:duration=1.0",
                "-f", "lavfi", "-i", "anullsrc=channel_layout=stereo:sample_rate=48000:duration=1.0",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest",
                srcSilent.absolutePath,
            )
            assertEquals("silent fixture failed: $log2", 0, c2)

            val scriptSilent = buildClipCutNormalizeScript(
                remotePathB64 = b64(srcSilent.absolutePath),
                outputRelPathB64 = b64("public/clips/norm_silent.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.8}]"""),
                normalizeLoudness = true,
                targetLufs = -14.0,
            )
            val (rcSilent, outSilent) = runCmd("bash", "-c", scriptSilent, env = env)
            assertEquals("2-pass loudnorm silent fallback failed: $outSilent", 0, rcSilent)
            assertTrue(File(tmpHome, "adam-app/public/clips/norm_silent.mp4").length() > 500L)
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun phase2_skinToneProtectionMatchesKotlinAndPython() {
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        // Natural warm skin RGB should get strong mask; pure blue/green should get 0
        val skinMask = RemotionLutCatalog.computeSkinToneMask(0.82, 0.58, 0.44)
        val blueMask = RemotionLutCatalog.computeSkinToneMask(0.10, 0.35, 0.85)
        val grayMask = RemotionLutCatalog.computeSkinToneMask(0.50, 0.50, 0.50)
        assertTrue("Expected skin mask > 0.25, got $skinMask", skinMask > 0.25)
        assertEquals("Blue sky must not trigger skin mask", 0.0, blueMask, 1e-6)
        assertEquals("Neutral gray must not trigger skin mask", 0.0, grayMask, 1e-6)

        // Compare teal-orange-cinema (skinProtect=0.62) in Kotlin vs Python _skin_mask
        val preset = RemotionLutCatalog.PRESETS.first { it.id == "teal-orange-cinema" }
        assertTrue(preset.skinProtect > 0.5)
        val script = buildClipCutNormalizeScript(
            remotePathB64 = b64("/tmp/in.mp4"),
            outputRelPathB64 = b64("public/clips/o.mp4"),
            proxyRelPathB64 = null,
            segmentsJsonB64 = b64("[]"),
            lutPreset = "teal-orange-cinema",
        )
        val fnStart = script.indexOf("def _clamp01(v):")
        val fnEnd = script.indexOf("lut_filter = ''")
        assertTrue("Python LUT helper block not found", fnStart > 0 && fnEnd > fnStart)
        val pyCode = script.substring(fnStart, fnEnd) + """
import json
print(json.dumps({
    "skin": _skin_mask(0.82, 0.58, 0.44),
    "blue": _skin_mask(0.10, 0.35, 0.85),
    "gray": _skin_mask(0.50, 0.50, 0.50),
}))
"""
        val tmpPy = File.createTempFile("adam_skin_mask_", ".py")
        try {
            tmpPy.writeText(pyCode, StandardCharsets.UTF_8)
            val (code, out) = runCmd("python3", tmpPy.absolutePath)
            assertEquals("Python _skin_mask failed: $out", 0, code)
            val obj = JSONObject(out.trim())
            assertEquals(skinMask, obj.getDouble("skin"), 1e-4)
            assertEquals(blueMask, obj.getDouble("blue"), 1e-6)
            assertEquals(grayMask, obj.getDouble("gray"), 1e-6)
        } finally {
            tmpPy.delete()
        }
    }

    @Test
    fun phase1To3_nodeExecutesAudioTimelineKeyframesPaletteAndEmotionalArcModules() {
        assumeTrue("node required", isBinaryAvailable("node"))
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Node Modules E2E",
            port = 5173,
        )
        val tmpDir = Files.createTempDirectory("adam_reanimate_ts_").toFile()
        try {
            val moduleFiles = listOf(
                "src/remotion/edl/edlAudio.ts",
                "src/remotion/edl/edlKeyframes.ts",
                "src/remotion/director/directorPalette.ts",
                "src/remotion/director/directorArc.ts",
                "src/remotion/audioCatalog.ts",
            )
            moduleFiles.forEach { rel ->
                val f = File(tmpDir, rel)
                f.parentFile?.mkdirs()
                f.writeText(ws.files.getValue(rel).content, StandardCharsets.UTF_8)
            }
            val driver = File(tmpDir, "run_checks.mts")
            driver.writeText(
                """
import assert from 'node:assert/strict';
import {
  resolveBgmDropsMultiplierAtSec,
  resolveAudioKeyframesAtSec,
  resolveActiveBgmSegments,
  resolveAmbienceGainAtFrame,
  buildAtempoChain,
} from './src/remotion/edl/edlAudio.ts';
import {
  evaluateCubicBezier,
  evaluateKeyframeTrackAtSec,
  evaluateCameraKeyframesAtSec,
} from './src/remotion/edl/edlKeyframes.ts';
import {
  validateScenePalette,
  validateContrastGradient,
  buildTwoStopContrastGradient,
} from './src/remotion/director/directorPalette.ts';
import { planEmotionalArcSegments } from './src/remotion/director/directorArc.ts';
import {
  PREBUNDLED_BGM_LIBRARY,
  PREBUNDLED_SFX_LIBRARY,
  PREBUNDLED_AMBIENCE_LIBRARY,
} from './src/remotion/audioCatalog.ts';

// 1. edlAudio
const drops = [{ fromSec: 4.0, durationSec: 1.0, level: 0, fadeDownSec: 0.2, fadeUpSec: 0.2 }];
assert.equal(resolveBgmDropsMultiplierAtSec(drops, 1.0), 1);
assert.equal(resolveBgmDropsMultiplierAtSec(drops, 4.5), 0);
assert.ok(resolveBgmDropsMultiplierAtSec(drops, 3.9) > 0 && resolveBgmDropsMultiplierAtSec(drops, 3.9) < 1);
const akf = [{ timeSec: 0, volume: 0.2 }, { timeSec: 2, volume: 1.0 }];
assert.ok(Math.abs(resolveAudioKeyframesAtSec(akf, 1.0) - 0.6) < 0.01);
const segs = resolveActiveBgmSegments([{ fromSec: 0, durationSec: 5, src: 'audio/bgm-lofi-chill.wav' }], 30, 300);
assert.equal(segs.length, 1);
assert.equal(segs[0].durationInFrames, 150);
assert.equal(resolveAmbienceGainAtFrame({ frame: 0, durationInFrames: 100, fps: 30, track: { src: 'audio/amb-studio-air.wav', volume: 0.2 } }), 0);
assert.ok(resolveAmbienceGainAtFrame({ frame: 50, durationInFrames: 100, fps: 30, track: { src: 'audio/amb-studio-air.wav', volume: 0.2 }, isSpeechActive: true }) < 0.2);
assert.equal(buildAtempoChain(3.0), 'atempo=2.0000,atempo=1.5000');

// 2. edlKeyframes
assert.ok(Math.abs(evaluateCubicBezier(0.5, 0, 0, 1, 1) - 0.5) < 0.001);
assert.ok(evaluateCubicBezier(0.6, 0.34, 1.56, 0.64, 1) > 1.0); // overshoot
const holdTrack = [{ timeSec: 0, value: 10, easing: 'hold' }, { timeSec: 2, value: 20, easing: 'hold' }];
assert.equal(evaluateKeyframeTrackAtSec(holdTrack, 1.0, 0), 10);
assert.equal(evaluateKeyframeTrackAtSec(holdTrack, 2.0, 0), 20);
const cam = evaluateCameraKeyframesAtSec({
  x: [{ timeSec: 0, value: 0 }, { timeSec: 2, value: 0.1, easing: 'linear' }],
  scale: [{ timeSec: 0, value: 1.0 }, { timeSec: 2, value: 1.2, easing: 'linear' }],
  opacity: [{ timeSec: 0, value: 0.5 }, { timeSec: 2, value: 1.0, easing: 'linear' }],
}, 1.0, 1000);
assert.equal(cam.hasKeyframes, true);
assert.ok(Math.abs(cam.offsetX - 50) < 0.5);
assert.ok(Math.abs(cam.scale - 1.1) < 0.01);
assert.ok(Math.abs(cam.opacity - 0.75) < 0.01);

// 3. directorPalette
assert.equal(validateScenePalette(['#0B0F1C', '#F8FAFC', '#FF4D00']).valid, true);
assert.equal(validateScenePalette(['#0B0F1C', '#F8FAFC', '#FF4D00', '#22C55E']).valid, false);
assert.equal(validateContrastGradient(['#0B0F1C', '#FFFFFF']).valid, true);
assert.equal(validateContrastGradient(['#0B0F1C', '#141B2D']).valid, false); // dark-to-dark
assert.equal(validateContrastGradient(['#FF0000', '#00FF00', '#0000FF']).valid, false); // 3-stop rainbow
assert.equal(buildTwoStopContrastGradient('#0B0F1C', '#141B2D'), '#0b0f1c'); // solid fallback

// 4. directorArc + audioCatalog reference integrity
const cues = [
  { text: 'wah lucu banget wkwk ngakak', startMs: 1000, endMs: 3000 },
  { text: 'stop bahaya krisis ancaman serius', startMs: 9000, endMs: 11000 },
  { text: 'kita harus fokus sukses disiplin masa depan', startMs: 17000, endMs: 19000 },
  { text: 'cara kerja mesin motor rpm dan katup air', startMs: 25000, endMs: 27000 },
];
const arcs = planEmotionalArcSegments(cues, 32, 'podcast', 8);
assert.deepEqual(arcs.map((a) => a.mood), ['humor', 'tension', 'motivation', 'technical']);

const bgmPaths = new Set(PREBUNDLED_BGM_LIBRARY.map((e) => e.path));
const ambPaths = new Set(PREBUNDLED_AMBIENCE_LIBRARY.map((e) => e.path));
const sfxIds = new Set(PREBUNDLED_SFX_LIBRARY.map((e) => e.id));
for (const seg of [...arcs, ...planEmotionalArcSegments([], 10, 'podcast', 8)]) {
  assert.ok(bgmPaths.has(seg.recommendedBgmPath), 'Missing BGM in catalog: ' + seg.recommendedBgmPath);
  assert.ok(ambPaths.has(seg.recommendedAmbiencePath), 'Missing ambience in catalog: ' + seg.recommendedAmbiencePath);
  assert.ok(sfxIds.has(seg.recommendedSfxStyle), 'Missing SFX in catalog: ' + seg.recommendedSfxStyle);
}
console.log('ALL_TS_MODULE_CHECKS_OK');
""".trimIndent(),
                StandardCharsets.UTF_8,
            )
            val (code, out) = runCmd("node", "--experimental-strip-types", driver.absolutePath)
            assertEquals("Node TS modules E2E failed:\n$out", 0, code)
            assertTrue(out.contains("ALL_TS_MODULE_CHECKS_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun phase2To4_scaffoldedTemplatesModularCpuSafeAndStrictColorBudgetPasses() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Max Upgrade Contract Test",
            port = 5173,
        )

        // All 8 new modular files must exist
        val expectedNewFiles = listOf(
            "src/remotion/director/directorPalette.ts",
            "src/remotion/director/directorArc.ts",
            "src/remotion/edl/edlAudio.ts",
            "src/remotion/edl/edlKeyframes.ts",
            "src/remotion/cutaways/cutawayShared.ts",
            "src/remotion/compositor/OpticalFxOverlay.tsx",
            "src/remotion/explainer/EngineeringPrimitives.tsx",
            "src/remotion/scenes/StoryboardEngine.tsx",
        )
        for (path in expectedNewFiles) {
            assertTrue("Scaffold missing modular file $path", ws.files.containsKey(path))
        }

        // Forbidden CSS properties must never appear in core Remotion templates
        val checkedTemplates = listOf(
            "src/remotion/edl.ts",
            "src/remotion/MotionCutaways.tsx",
            "src/remotion/ClipCompositor.tsx",
            "src/remotion/compositor/OpticalFxOverlay.tsx",
            "src/remotion/explainer/EngineeringPrimitives.tsx",
            "src/remotion/scenes/StoryboardEngine.tsx",
            "src/remotion/MainVideo.tsx",
        )
        for (path in checkedTemplates) {
            val content = ws.files.getValue(path).content
            assertFalse("$path must not contain blur(", content.contains("blur("))
            assertFalse("$path must not contain backdropFilter", content.contains("backdropFilter"))
            assertFalse("$path must not contain mixBlendMode", content.contains("mixBlendMode"))
        }

        // ClipCompositor: live A/B moving transition (no Freeze frame={0} in outgoingUnderlayNode) + rampAudioNode fix
        val compositor = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val txStart = compositor.indexOf("outgoingUnderlayNode = (")
        val txEnd = compositor.indexOf("const rampAudioNode =", txStart)
        assertTrue(txStart > 0 && txEnd > txStart)
        val outgoingBlock = compositor.substring(txStart, txEnd)
        assertFalse("outgoingUnderlayNode must not freeze outgoing clip", outgoingBlock.contains("<Freeze"))
        assertTrue("rampAudioNode must not be blocked by !hasAnyAudioOverlap", !compositor.substring(txEnd, txEnd + 160).contains("!hasAnyAudioOverlap"))

        // GenreOverlays: expressive SVG motion stickers, zero lucide-react pill-badge icons
        val overlays = ws.files.getValue("src/remotion/GenreOverlays.tsx").content
        assertTrue(overlays.contains("renderExpressiveMotionStickerSvg"))
        assertFalse(overlays.contains("from 'lucide-react'"))

        // Strict solid-first & zero colored gradients verification on scaffold
        val (verifyOk, verifyReport) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            allowGradients = true,
            forbidGradients = false,
            strictSolidRemotion = true,
        )
        assertTrue("Scaffolded Remotion project should pass verification: $verifyReport", verifyOk)
        val warnings = verifyReport["warnings"] as? List<*> ?: emptyList<Any>()
        assertFalse(
            "Scaffolded Remotion project should have zero colored gradient warnings: $warnings",
            warnings.any { it.toString().contains("gradasi", ignoreCase = true) || it.toString().contains("gradient", ignoreCase = true) },
        )

        // ReanimateEditorialGuard strict_color_budget check
        val rainbowIssues = ReanimateEditorialGuard.auditGradientStrings(
            "background: 'linear-gradient(90deg, #ff0000 0%, #00ff00 50%, #0000ff 100%)'",
        )
        assertEquals(1, rainbowIssues.size)
        val muddyIssues = ReanimateEditorialGuard.auditGradientStrings(
            "background: 'linear-gradient(135deg, #0b0f1c 0%, #141a2b 100%)'",
        )
        assertEquals(1, muddyIssues.size)
        val validTwoStop = ReanimateEditorialGuard.auditGradientStrings(
            "background: 'linear-gradient(135deg, #0b0f1c 0%, #f8fafc 100%)'",
        )
        assertTrue("High-contrast 2-stop gradient must be allowed: $validTwoStop", validTwoStop.isEmpty())

        val cleanEdl = ws.files.getValue("src/remotion/edl.ts").content
        val report = ReanimateEditorialGuard.auditEdl(cleanEdl, compositor)
        assertTrue(report.checksRun.contains("strict_color_budget"))
    }
}
