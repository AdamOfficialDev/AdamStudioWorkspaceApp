package com.adamstudio.workspace

import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.RemotionAudioExtras
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Behavioral regression suite verifying every Category A bug fix from the full
 * Mode Reanimate audit (DSP stereo balance, ducking wiring, keyframe unit continuity,
 * J-cut playbackRate scaling, speed-ramp audio slicing, continuous mechanical rotation,
 * topic-agnostic storyboard fallback, gradient guard rgba/balanced-paren parsing, and
 * REANIMATE_AGENT_HARNESS.md sync).
 */
class ReanimateAuditCategoryAFixesTest {

    private fun initRemotionWorkspace() = WorkspaceEngine.initProjectTemplate(
        ws = WorkspaceEngine.createEmptyWorkspace(),
        template = "remotion",
        projectTitle = "Audit Category A Fixes",
        port = 5173,
    ).first

    private fun decodeStereoWav(bytes: ByteArray): Pair<DoubleArray, DoubleArray> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = bb.getShort(22).toInt()
        assertEquals("Expected stereo WAV", 2, channels)
        val dataStart = 44
        val frameCount = (bytes.size - dataStart) / 4
        val left = DoubleArray(frameCount)
        val right = DoubleArray(frameCount)
        var offset = dataStart
        for (i in 0 until frameCount) {
            left[i] = bb.getShort(offset).toDouble() / 32768.0
            right[i] = bb.getShort(offset + 2).toDouble() / 32768.0
            offset += 4
        }
        return left to right
    }

    private fun meanAbsDerivative(samples: DoubleArray): Double {
        if (samples.size < 2) return 0.0
        var sum = 0.0
        for (i in 1 until samples.size) {
            sum += abs(samples[i] - samples[i - 1])
        }
        return sum / (samples.size - 1)
    }

    private fun rms(samples: DoubleArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (s in samples) sum += s * s
        return sqrt(sum / samples.size)
    }

    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        val n = minOf(a.size, b.size)
        var dot = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in 0 until n) {
            dot += a[i] * b[i]
            aa += a[i] * a[i]
            bb += b[i] * b[i]
        }
        val denom = sqrt(aa * bb)
        return if (denom < 1e-12) 0.0 else dot / denom
    }

    private fun isBinaryAvailable(name: String): Boolean = runCatching {
        val proc = ProcessBuilder("which", name).redirectErrorStream(true).start()
        proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
    }.getOrDefault(false)

    private fun runCmd(vararg cmd: String): Pair<Int, String> {
        val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val finished = proc.waitFor(30, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return -1 to "TIMEOUT: $out"
        }
        return proc.exitValue() to out
    }

    @Test
    fun item1_bgmStereoPadFilter_keepsLeftAndRightBrightnessBalanced() {
        for (style in listOf("ambient-pad", "dark-synthwave", "epic-trailer")) {
            val generated = RemotionAudioGenerator.generateBgmTrack(
                style = style,
                durationSec = 3.0,
                sampleRate = 22_050,
            )
            val (left, right) = decodeStereoWav(generated.wavBytes)
            assertTrue("$style left RMS too low", rms(left) > 0.01)
            assertTrue("$style right RMS too low", rms(right) > 0.01)
            val derivL = meanAbsDerivative(left)
            val derivR = meanAbsDerivative(right)
            val brightnessRatio = derivR / derivL.coerceAtLeast(1e-9)
            assertTrue(
                "$style right channel brightness ratio ($brightnessRatio) should stay balanced near 1.0 (unfiltered pad bug would spike R)",
                brightnessRatio in 0.72..1.35,
            )
        }
    }

    @Test
    fun item2_steamHissStereo_usesIndependentHighPassFiltersWithoutCorruption() {
        val pair = RemotionAudioExtras.synthesizeExtraSfxStereo("steam-hiss", 44_100, 0.85)
        assertNotNull(pair)
        val (left, right) = pair!!
        assertTrue(left.all { it.isFinite() })
        assertTrue(right.all { it.isFinite() })
        val rmsL = rms(left)
        val rmsR = rms(right)
        assertTrue("steam-hiss L RMS expected active, got $rmsL", rmsL > 0.02)
        assertTrue("steam-hiss R RMS expected active, got $rmsR", rmsR > 0.02)
        val ratio = rmsR / rmsL
        assertTrue("steam-hiss R/L RMS ratio ($ratio) should be near 0.72/0.78~0.92", ratio in 0.65..1.30)
        val corr = abs(correlation(left, right))
        assertTrue("steam-hiss L/R noise should be decorrelated stereo, corr=$corr", corr < 0.35)
        val derivRatio = meanAbsDerivative(right) / meanAbsDerivative(left).coerceAtLeast(1e-9)
        assertTrue("steam-hiss R/L high-freq ratio ($derivRatio) should match independent HP filter", derivRatio in 0.75..1.25)
    }

    @Test
    fun item3And4_mainVideoWiresBgmDropsWithoutVoAndAmbienceSpeechDucking() {
        val ws = initRemotionWorkspace()
        val mainVideo = ws.files.getValue("src/remotion/MainVideo.tsx").content
        // Item 3: bgmSegments fallback without voiceover still routes through resolveDynamicBgmVolumeAtFrame
        val segsWithoutVoIdx = mainVideo.indexOf("baseVolume: bgmVol * seg.volumeScale")
        assertTrue("Expected bgmSegments no-VO branch to call resolveDynamicBgmVolumeAtFrame", segsWithoutVoIdx >= 0)
        val segsCallStart = mainVideo.lastIndexOf(": resolveDynamicBgmVolumeAtFrame({", segsWithoutVoIdx)
        val segsCallEnd = mainVideo.indexOf("});", segsWithoutVoIdx)
        assertTrue("Expected enclosing resolveDynamicBgmVolumeAtFrame({ ... }); call", segsCallStart >= 0 && segsCallEnd > segsWithoutVoIdx)
        val window = mainVideo.substring(segsCallStart, segsCallEnd + 3)
        assertTrue("bgmSegments no-VO branch must honor bgmDrops", window.contains("bgmDrops: props.bgmDrops"))
        assertTrue("bgmSegments no-VO branch must honor volumeKeyframes", window.contains("volumeKeyframes: props.bgmVolumeKeyframes"))
        assertTrue("bgmSegments no-VO branch must disable caption ducking", window.contains("enabled: false"))

        // Item 4: EdlClipMainVideo ambience passes real isSpeechActive computed from captionTimeMs
        val edlAmbIdx = mainVideo.indexOf("track: effectiveAmbience")
        assertTrue("Expected EdlClipMainVideo ambience track block", edlAmbIdx >= 0)
        val ambStart = mainVideo.lastIndexOf("volume={(f) => {", edlAmbIdx)
        val ambEnd = mainVideo.indexOf("});", edlAmbIdx)
        assertTrue("Expected enclosing ambience volume={(f) => { ... }); callback", ambStart >= 0 && ambEnd > edlAmbIdx)
        val ambWindow = mainVideo.substring(ambStart, ambEnd + 3)
        assertTrue("EdlClipMainVideo ambience must resolve captionTimeMs", ambWindow.contains("resolveEdlCaptionTimeMs("))
        assertTrue("EdlClipMainVideo ambience must pass isSpeechActive", ambWindow.contains("isSpeechActive,"))
        assertFalse("EdlClipMainVideo ambience must not skip speech ducking", ambWindow.contains("isSpeechActive: false"))
    }

    @Test
    fun item5_6_7_9_nodeExecutesKeyframesJCutSpeedRampSlicesAndRotationIntegrator() {
        assumeTrue("node required for TS runtime verification", isBinaryAvailable("node"))
        val ws = initRemotionWorkspace()
        val tmpDir = Files.createTempDirectory("adam_audit_cat_a_").toFile()
        try {
            listOf(
                "src/remotion/edl/edlAudio.ts",
                "src/remotion/edl/edlKeyframes.ts",
            ).forEach { rel ->
                val f = File(tmpDir, rel)
                f.parentFile?.mkdirs()
                f.writeText(ws.files.getValue(rel).content, StandardCharsets.UTF_8)
            }
            val edlOut = File(tmpDir, "src/remotion/edl.ts")
            edlOut.parentFile?.mkdirs()
            val patchedEdl = ws.files.getValue("src/remotion/edl.ts").content
                .replace(
                    "import { noise2D } from '@remotion/noise';",
                    "function noise2D(seed: string, x: number, y: number): number { const v = Math.sin(x * 12.9898 + y * 78.233 + seed.length * 4.1) * 43758.5453; return (v - Math.floor(v)) * 2 - 1; }",
                )
                .replace(
                    "import { interpolate } from 'remotion';",
                    """
                    function interpolate(v: number, inp: readonly number[], out: readonly number[], opts?: { extrapolateLeft?: string; extrapolateRight?: string }): number {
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
            edlOut.writeText(patchedEdl, StandardCharsets.UTF_8)
            // Extract pure computeIntegratedRotationDeg without React/Remotion imports
            val engSrc = ws.files.getValue("src/remotion/explainer/EngineeringPrimitives.tsx").content
            val startIdx = engSrc.indexOf("export function computeIntegratedRotationDeg(")
            val endIdx = engSrc.indexOf("/**\n * Physics-synced rotating mechanical element", startIdx)
            assertTrue("Expected computeIntegratedRotationDeg export in EngineeringPrimitives.tsx", startIdx >= 0 && endIdx > startIdx)
            val rotFile = File(tmpDir, "rotHelper.ts")
            rotFile.writeText(engSrc.substring(startIdx, endIdx), StandardCharsets.UTF_8)

            // Stub remotion's unused import in edl.ts if any, or check if edl.ts runs cleanly under Node strip-types
            val driver = File(tmpDir, "audit_checks.mts")
            driver.writeText(
                """
import assert from 'node:assert/strict';
import { evaluateCameraKeyframesAtSec } from './src/remotion/edl/edlKeyframes.ts';
import {
  resolveSegmentAudioWindow,
  resolveEdlSpeedRampAudioSlices,
} from './src/remotion/edl.ts';
import { computeIntegratedRotationDeg } from './rotHelper.ts';

// --- Item 5: evaluateCameraKeyframesAtSec unit continuity across 1.5 ---
const pxTrack = {
  x: [{ timeSec: 0, value: 0 }, { timeSec: 1, value: 10, easing: 'linear' as const }],
};
const px14 = evaluateCameraKeyframesAtSec(pxTrack, 0.14, 1080).offsetX;
const px15 = evaluateCameraKeyframesAtSec(pxTrack, 0.15, 1080).offsetX;
const px16 = evaluateCameraKeyframesAtSec(pxTrack, 0.16, 1080).offsetX;
assert.ok(Math.abs(px14 - 1.4) < 1e-3, 'px14=' + px14);
assert.ok(Math.abs(px15 - 1.5) < 1e-3, 'px15=' + px15);
assert.ok(Math.abs(px16 - 1.6) < 1e-3, 'px16=' + px16);
assert.ok(Math.abs(px16 - px15) < 0.2, 'no jump across 1.5');

const normTrack = {
  x: [{ timeSec: 0, value: 0 }, { timeSec: 1, value: 0.2, easing: 'linear' as const }],
};
assert.ok(Math.abs(evaluateCameraKeyframesAtSec(normTrack, 0.5, 1000).offsetX - 100) < 1e-3);

const explicitPxSmall = {
  unit: 'px' as const,
  x: [{ timeSec: 0, value: 0 }, { timeSec: 1, value: 1.2, easing: 'linear' as const }],
};
assert.ok(Math.abs(evaluateCameraKeyframesAtSec(explicitPxSmall, 1.0, 1000).offsetX - 1.2) < 1e-3);

const explicitNormLarge = {
  unit: 'normalized' as const,
  x: [{ timeSec: 0, value: 0 }, { timeSec: 1, value: 2.0, easing: 'linear' as const }],
};
assert.ok(Math.abs(evaluateCameraKeyframesAtSec(explicitNormLarge, 0.5, 1000).offsetX - 1000) < 1e-3);

// --- Item 6: resolveSegmentAudioWindow J-cut playbackRate scaling ---
const mkSeg = (fromFrame: number, durationInFrames: number, trimBeforeFrames: number, playbackRate: number, speedRamp: any = 'none') => ({
  index: 0,
  fromFrame,
  durationInFrames,
  trimBeforeFrames,
  playbackRate,
  segment: {
    id: 's1',
    sourcePath: 'clips/a.mp4',
    trimBeforeSec: trimBeforeFrames / 30,
    durationSec: durationInFrames / 30,
    audioPreRollSec: 0.5,
    audioPostRollSec: 0.5,
    speedRamp,
  },
});

const jCutFast = resolveSegmentAudioWindow(mkSeg(60, 120, 100, 2.0) as any, 30, 300);
assert.equal(jCutFast.preRollFrames, 15);
assert.equal(jCutFast.trimBeforeFrames, 70); // 100 - 15 * 2.0

const jCutSlow = resolveSegmentAudioWindow(mkSeg(60, 120, 100, 0.5) as any, 30, 300);
assert.equal(jCutSlow.preRollFrames, 15);
assert.equal(jCutSlow.trimBeforeFrames, 92); // 100 - Math.round(15 * 0.5)

const jCutClamped = resolveSegmentAudioWindow(mkSeg(60, 120, 10, 2.0) as any, 30, 300);
assert.equal(jCutClamped.preRollFrames, 5); // floor(10 / 2.0)
assert.equal(jCutClamped.trimBeforeFrames, 0);

// --- Item 7: computeIntegratedRotationDeg continuity across sign reversal & ramp ---
const sampleAgitation = (f: number) => Math.sin((f / 45) * Math.PI) * 260;
let prevA = computeIntegratedRotationDeg(0, 30, sampleAgitation, 0);
let maxStep = 0;
for (let f = 1; f <= 120; f += 1) {
  const cur = computeIntegratedRotationDeg(f, 30, sampleAgitation, 0);
  maxStep = Math.max(maxStep, Math.abs(cur - prevA));
  prevA = cur;
}
assert.ok(maxStep <= (260 / 30) + 0.05, 'continuous rotation step too large: ' + maxStep);

// --- Item 9: resolveEdlSpeedRampAudioSlices tracks ramp curve monotonically ---
for (const ramp of ['punch-fast-in', 'slow-mo-reveal', 'hero-hold']) {
  const item = mkSeg(30, 90, 15, 1.0, ramp);
  const slices = resolveEdlSpeedRampAudioSlices(item as any, 30, 0.4);
  assert.ok(slices.length >= 4, ramp + ' expected multiple slices, got ' + slices.length);
  let expectedFrom = 30;
  let prevTrim = -1;
  const rates: number[] = [];
  for (const s of slices) {
    assert.equal(s.fromFrame, expectedFrom, ramp + ' slices must be contiguous');
    expectedFrom += s.durationInFrames;
    assert.ok(s.trimBeforeFrames >= prevTrim, ramp + ' trimBeforeFrames must be monotonic non-decreasing');
    prevTrim = s.trimBeforeFrames;
    assert.ok(s.playbackRate >= 0.25 && s.playbackRate <= 4.0);
    rates.push(s.playbackRate);
  }
  assert.equal(expectedFrom, 120, ramp + ' slices must cover full segment');
  const spread = Math.max(...rates) - Math.min(...rates);
  assert.ok(spread > 0.15, ramp + ' slice playbackRates should vary across curve, got ' + rates.join(','));
}

const constSlices = resolveEdlSpeedRampAudioSlices(mkSeg(0, 90, 0, 1.25, 'none') as any, 30);
assert.equal(constSlices.length, 1);
assert.equal(constSlices[0].playbackRate, 1.25);

console.log('AUDIT_CAT_A_NODE_OK');
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )
            val (code, out) = runCmd("node", "--experimental-strip-types", driver.absolutePath)
            assertEquals("Node verification failed: $out", 0, code)
            assertTrue("Expected marker in Node output, got: $out", out.contains("AUDIT_CAT_A_NODE_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun item7_8_9_templateContractsForExplainerStoryboardAndClipCompositor() {
        val ws = initRemotionWorkspace()
        val eng = ws.files.getValue("src/remotion/explainer/EngineeringPrimitives.tsx").content
        assertFalse("WashingMachineExplainerDemo must not hard-flip direction via Math.floor(frame / 45)", eng.contains("Math.floor(frame / 45)"))
        assertTrue(eng.contains("angleDeg={drumAngleDeg}"))
        assertTrue(eng.contains("angleDeg={pulleyAngleDeg}"))

        val storyboard = ws.files.getValue("src/remotion/scenes/StoryboardEngine.tsx").content
        assertTrue(storyboard.contains("cutawayPreset?: 'washing-machine'"))
        assertTrue(storyboard.contains("scene.kind === 'cutaway' && scene.cutawayPreset === 'washing-machine'"))
        assertTrue("Storyboard SFX Audio should use fade volume callback", storyboard.contains("const fadeIn = interpolate(f, [0, 2]"))
        assertTrue("Storyboard SFX Audio should use fadeOut callback", storyboard.contains("const fadeOut = interpolate("))

        val compositor = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        assertTrue("Outgoing underlay must use targetItem.playbackRate", compositor.contains("const effectivePlaybackRate = targetItem.playbackRate;"))
        assertTrue("Speed ramp audio must use sliced curves", compositor.contains("resolveEdlSpeedRampAudioSlices(item, fps)"))
    }

    @Test
    fun item10_cutawaySharedGlassAndGradientGuardSupportRgbaAndBalancedParens() {
        val ws = initRemotionWorkspace()
        val cutawayShared = ws.files.getValue("src/remotion/cutaways/cutawayShared.ts").content
        val motionCutaways = ws.files.getValue("src/remotion/MotionCutaways.tsx").content

        assertTrue(
            "cutawayShared.ts gradients must pass auditGradientStrings: ${ReanimateEditorialGuard.auditGradientStrings(cutawayShared)}",
            ReanimateEditorialGuard.auditGradientStrings(cutawayShared).isEmpty(),
        )
        assertTrue(
            "MotionCutaways buildLiquidGlassStyle must delegate to buildSharedLiquidGlassStyle",
            motionCutaways.contains("=> buildSharedLiquidGlassStyle(borderRadius, isLight)"),
        )
        val threeStopRgba = ReanimateEditorialGuard.auditGradientStrings(
            "linear-gradient(135deg, rgba(255, 255, 255, 0.25) 0%, rgba(120, 120, 120, 0.5) 50%, rgba(0, 0, 0, 0.8) 100%)",
        )
        assertEquals("Must flag 3-stop rgba gradient", 1, threeStopRgba.size)
        val lowContrastRgba = ReanimateEditorialGuard.auditGradientStrings(
            "linear-gradient(135deg, rgba(20, 20, 25, 0.9) 0%, rgba(30, 32, 38, 0.9) 100%)",
        )
        assertEquals("Must flag low-contrast 2-stop rgba gradient", 1, lowContrastRgba.size)
        val validTwoStopRgba = ReanimateEditorialGuard.auditGradientStrings(
            "linear-gradient(135deg, rgba(255, 255, 255, 0.92) 0%, rgba(16, 16, 16, 0.85) 100%)",
        )
        assertTrue("High-contrast 2-stop rgba gradient must pass", validTwoStopRgba.isEmpty())
        val validTwoStopHex = ReanimateEditorialGuard.auditGradientStrings("linear-gradient(90deg, #000000, #ffffff)")
        assertTrue("High-contrast 2-stop hex gradient must pass", validTwoStopHex.isEmpty())
    }

    @Test
    fun item11_reanimateHarnessDocMatchesActualAudioAndLutCatalogCounts() {
        val docFile = File("REANIMATE_AGENT_HARNESS.md").takeIf { it.exists() }
            ?: File("../REANIMATE_AGENT_HARNESS.md")
        assumeTrue("REANIMATE_AGENT_HARNESS.md must be accessible from test CWD", docFile.exists())
        val doc = docFile.readText(StandardCharsets.UTF_8)
        val totalAudio = RemotionAudioGenerator.SUPPORTED_BGM_STYLES.size +
            RemotionAudioGenerator.SUPPORTED_SFX_STYLES.size +
            RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES.size
        assertEquals(58, totalAudio)
        assertEquals(24, RemotionLutCatalog.PRESETS.size)
        assertTrue(doc.contains("58 WAV stereo") || doc.contains("58 aset audio stereo"))
        assertTrue(doc.contains("24 3D LUT"))
        assertTrue(doc.contains("42 SFX"))
        assertTrue(doc.contains("studio-air"))
        assertFalse("Doc should not keep stale 39 aset audio count", doc.contains("39 aset audio"))
        assertFalse("Doc should not keep stale 12 BGM loop + 27 SFX count", doc.contains("12 BGM loop + 27 SFX"))
        assertFalse("Doc should not keep stale 12 3D LUT count", doc.contains("12 3D LUT"))
    }
}
