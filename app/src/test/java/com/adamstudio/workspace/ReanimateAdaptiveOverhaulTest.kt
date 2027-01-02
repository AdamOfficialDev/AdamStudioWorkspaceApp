package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.FaceBox
import com.adamstudio.workspace.data.remote.FaceTrackSample
import com.adamstudio.workspace.data.remote.RemotionCompositionInfo
import com.adamstudio.workspace.data.remote.WideShotRange
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildGridPrecompositeScript
import com.adamstudio.workspace.data.remote.buildWhisperTranscribeScript
import com.adamstudio.workspace.data.remote.detectWideShotRanges
import com.adamstudio.workspace.data.remote.parseFaceTrackOutput
import com.adamstudio.workspace.data.remote.resolveDominantObjectFit
import com.adamstudio.workspace.data.remote.resolveEffectiveRemotionDimensions
import com.adamstudio.workspace.data.remote.resolveRecommendedWideShotLayout
import com.adamstudio.workspace.data.remote.smoothFaceTrackKeyframes
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.prompt.buildRawVideoAttachmentsHint
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import com.adamstudio.workspace.harness.tools.resolveEffectiveVideoAspect
import com.adamstudio.workspace.ui.dialogs.resolveImageSaveMeta
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionCaptionCue
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.math.PI
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReanimateAdaptiveOverhaulTest {

    @Test
    fun prebundledStarterAudioKitExistsAndMatchesCatalog() {
        val (ws, createdPaths) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Adaptive Studio",
            port = 5173,
        )

        assertTrue(createdPaths.contains("src/remotion/audioCatalog.ts"))
        assertTrue(createdPaths.contains("public/audio/bgm-pulse.wav"))
        assertTrue(createdPaths.contains("public/audio/bgm-comedy-quirky.wav"))
        assertTrue(createdPaths.contains("public/audio/bgm-investigative-tension.wav"))
        assertTrue(createdPaths.contains("public/audio/bgm-motivation-piano-drive.wav"))
        assertTrue(createdPaths.contains("public/audio/sfx-vine-boom.wav"))
        assertTrue(createdPaths.contains("public/audio/sfx-record-scratch.wav"))
        assertTrue(createdPaths.contains("public/audio/sfx-news-stinger.wav"))

        val bundle = RemotionAudioGenerator.getStarterAudioBundle()
        assertEquals(
            RemotionAudioGenerator.SUPPORTED_BGM_STYLES.size +
                RemotionAudioGenerator.SUPPORTED_SFX_STYLES.size +
                RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES.size,
            bundle.size,
        )
        bundle.forEach { (path, dataUri) ->
            assertTrue("Expected $path in scaffolded workspace", ws.files.containsKey(path))
            assertTrue("Expected WAV data URI for $path", dataUri.startsWith("data:audio/wav;base64,"))
        }

        val catalogTs = ws.files.getValue("src/remotion/audioCatalog.ts").content
        val catalogPaths = Regex("""path:\s*'([^']+)'""")
            .findAll(catalogTs)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(bundle.size, catalogPaths.size)
        catalogPaths.forEach { rel ->
            val wsPath = "public/$rel"
            assertTrue("audioCatalog references missing file $wsPath", ws.files.containsKey(wsPath))
        }
    }

    @Test
    fun adaptiveDirectorProfilesAndDistinctCaptionStylesAreWired() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Adaptive Themes",
            port = 5173,
        )

        val directorTs = ws.files.getValue("src/remotion/director.ts").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content

        listOf(
            "CaptionStyleVariant",
            "BackdropStyleVariant",
            "export function autoDetectStyleArchetype(",
            "edu-pill",
            "meme-pop",
            "news-bar",
            "cinematic-minimal",
            "podcast-highlight",
            "dotted-grid",
            "broadcast-strip",
            "comic-hatch",
            "editorial-hairline",
            "recommendedBgmPath",
            "recommendedLocalSfx",
        ).forEach { token ->
            assertTrue("Expected '$token' in director.ts", directorTs.contains(token))
        }

        listOf(
            "meme-pop",
            "news-bar",
            "edu-pill",
            "cinematic-minimal",
            "podcast-highlight",
            "getGenreFontFamily",
            "backdropStyle={profile.backdropStyle}",
        ).forEach { token ->
            assertTrue("Expected '$token' in ClipCompositor.tsx", compositorTsx.contains(token))
        }

        listOf(
            "broadcast-strip",
            "comic-hatch",
            "editorial-hairline",
            "backdropStyle?: BackdropStyleVariant",
        ).forEach { token ->
            assertTrue("Expected '$token' in MotionCutaways.tsx", cutawaysTsx.contains(token))
        }
    }

    @Test
    fun googleFontsHelperLoadsSafelyWithOfflineFallbacks() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Fonts Check",
            port = 5173,
        )
        val fontsTs = ws.files.getValue("src/remotion/fonts.ts").content
        listOf(
            "@remotion/google-fonts/PlusJakartaSans",
            "@remotion/google-fonts/Bangers",
            "@remotion/google-fonts/PlayfairDisplay",
            "@remotion/google-fonts/SpaceGrotesk",
            "@remotion/google-fonts/Inter",
            "@remotion/google-fonts/JetBrainsMono",
            "ignoreTooManyRequestsWarning: true",
            "try {",
            "} catch {",
            "export function getGenreFontFamily(",
        ).forEach { token ->
            assertTrue("Expected '$token' in fonts.ts", fontsTs.contains(token))
        }
    }

    @Test
    fun trueFreezeFrameIsWiredWithoutCpuUnsafeCssOrZeroPlaybackRate() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Freeze Check",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content

        assertTrue(edlTs.contains("isFrozen: boolean;"))
        assertTrue(edlTs.contains("freezeFrame: number | null;"))
        assertTrue(edlTs.contains("eff.freezeAtSec"))
        assertTrue(compositorTsx.contains("Freeze,"))
        assertTrue(compositorTsx.contains("<Freeze frame={videoFxState.freezeFrame}>"))
        assertTrue(compositorTsx.contains("videoFxState.isFrozen"))

        val forbidden = listOf("blur(", "backdropFilter", "feGaussianBlur", "mixBlendMode", "playbackRate={0}")
        listOf("edl.ts" to edlTs, "ClipCompositor.tsx" to compositorTsx, "MotionCutaways.tsx" to cutawaysTsx)
            .forEach { (name, src) ->
                forbidden.forEach { bad ->
                    assertFalse("Forbidden '$bad' found in $name", src.contains(bad))
                }
            }

        ws.files.filterKeys { it.startsWith("src/") }.forEach { (path, file) ->
            assertFalse("Unresolved placeholder in $path", Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(file.content))
        }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must pass strict solid verify: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())
    }

    @Test
    fun verificationGateRequiresFinalMp4AfterCutClipAndPersistsInJournal() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Gate Check",
            port = 5173,
        )
        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        tracker.recordToolOutcome(
            toolName = "sandbox_video_clipper",
            args = JSONObject().put("action", "cut_clip"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("outputRelPath", "public/clips/c1.mp4")),
        )
        tracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
        )
        tracker.recordToolOutcome(
            toolName = "sandbox_render_remotion",
            args = JSONObject().put("renderType", "still"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("renderType", "still")),
        )

        assertTrue(tracker.clipperCutInRun)
        assertTrue(tracker.remotionRenderedInRun)
        assertFalse(tracker.remotionRenderedVideoInRun)
        val missingAfterStill = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(
            "Expected final MP4 render requirement after cut_clip + still only, got: $missingAfterStill",
            missingAfterStill.any { it.contains("renderType=\"video\"") },
        )

        val snap = tracker.buildJournalSnapshot(
            lastCompletedRound = 8,
            verifyGateRetries = 0,
            lastVerifyFailureHint = null,
            scratchpad = AgentWorkingScratchpad(),
        )
        val rehydrated = BehavioralVerificationTracker(isReanimateMode = true).apply {
            hydrateFromJournal(snap)
        }
        assertTrue(rehydrated.clipperCutInRun)
        assertFalse(rehydrated.remotionRenderedVideoInRun)

        rehydrated.recordToolOutcome(
            toolName = "sandbox_render_remotion",
            args = JSONObject().put("renderType", "video"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("renderType", "video")),
        )
        assertTrue(rehydrated.remotionRenderedVideoInRun)
        assertEquals(emptyList<String>(), rehydrated.missingGateRequirements(daytonaActive = true, workspace = ws))
    }

    @Test
    fun promptsStreamlineRawVideoEditingAndUsePrebundledAudio() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("VIDEO MENTAH SUDAH DILAMPIRKAN"))
        assertTrue(skill.contains("src/remotion/audioCatalog.ts"))
        assertTrue(skill.contains("58 ASET STEREO SIAP PAKAI"))
        assertTrue(skill.contains("autoDetectStyleArchetype"))
        assertTrue(skill.contains("true `<Freeze>`"))

        val hint = buildRawVideoAttachmentsHint(
            listOf(
                Attachment(
                    id = "vid-99",
                    name = "podcast.mp4",
                    mimeType = "video/mp4",
                    size = 15_000_000L,
                    kind = "video",
                    durationSec = 120,
                ),
            ),
        )
        assertTrue(hint.contains("emergent_plan.designContract"))
        assertTrue(hint.contains("src/remotion/audioCatalog.ts"))
        assertTrue(hint.contains("renderType=\"video\""))
        assertTrue(hint.contains("probe.suggestedAspect"))
    }

    @Test
    fun aspectRatioAdaptsAcrossProbeEdlRootAppAndRenderer() {
        val landscape = resolveEffectiveVideoAspect(1920, 1080, 0)
        assertEquals(1920, landscape.displayWidth)
        assertEquals(1080, landscape.displayHeight)
        assertEquals("landscape", landscape.orientation)
        assertEquals("16:9", landscape.suggestedAspect)
        assertEquals("standard", landscape.suggestedLayoutMode)

        val portrait = resolveEffectiveVideoAspect(1080, 1920, 0)
        assertEquals("portrait", portrait.orientation)
        assertEquals("9:16", portrait.suggestedAspect)
        assertEquals("social", portrait.suggestedLayoutMode)

        val rotated90 = resolveEffectiveVideoAspect(1920, 1080, 90)
        assertEquals(1080, rotated90.displayWidth)
        assertEquals(1920, rotated90.displayHeight)
        assertEquals("portrait", rotated90.orientation)
        assertEquals("9:16", rotated90.suggestedAspect)
        assertEquals("social", rotated90.suggestedLayoutMode)

        val rotated270 = resolveEffectiveVideoAspect(1920, 1080, -90)
        assertEquals(1080, rotated270.displayWidth)
        assertEquals(1920, rotated270.displayHeight)
        assertEquals("9:16", rotated270.suggestedAspect)

        val square = resolveEffectiveVideoAspect(1080, 1080, 0)
        assertEquals("square", square.orientation)
        assertEquals("1:1", square.suggestedAspect)
        assertEquals("standard", square.suggestedLayoutMode)

        val feed4x5 = resolveEffectiveVideoAspect(1080, 1350, 0)
        assertEquals("portrait", feed4x5.orientation)
        assertEquals("4:5", feed4x5.suggestedAspect)
        assertEquals("social", feed4x5.suggestedLayoutMode)

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Aspect Check",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val rootTsx = ws.files.getValue("src/remotion/Root.tsx").content
        val appTsx = ws.files.getValue("src/App.tsx").content

        assertTrue(edlTs.contains("aspect?: AspectPreset;"))
        assertTrue(edlTs.contains("export function resolveEdlClipAspect("))
        assertTrue(rootTsx.contains("width={defaultDims.width}"))
        assertTrue(rootTsx.contains("height={defaultDims.height}"))
        assertFalse(rootTsx.contains("width={1080}"))
        assertFalse(rootTsx.contains("height={1920}"))

        assertTrue(appTsx.contains("initialClip?.aspect ?? DEFAULT_VIDEO_PROPS.aspect ?? '9:16'"))
        assertTrue(appTsx.contains("aspect: clip.aspect ?? aspect"))
        assertTrue(appTsx.contains("if (found.aspect) {"))
        assertTrue(appTsx.contains("const isPortrait = dims.height > dims.width;"))
        assertTrue(appTsx.contains("const showSafeZoneOverlay = safeZone && isPortrait;"))
        assertTrue(appTsx.contains("{showSafeZoneOverlay && ("))

        val comp = RemotionCompositionInfo(id = "MainVideo", width = 1080, height = 1920)
        assertEquals(
            1920 to 1080,
            resolveEffectiveRemotionDimensions(
                compInfo = comp,
                propsJson = JSONObject().put("aspect", "16:9"),
                files = ws.files,
            ),
        )
        assertEquals(
            1080 to 1350,
            resolveEffectiveRemotionDimensions(
                compInfo = comp,
                propsJson = JSONObject().put("aspect", "4:5"),
                files = ws.files,
            ),
        )
        val landscapeTypesWs = ws.files.toMutableMap().apply {
            val orig = getValue("src/remotion/types.ts")
            put("src/remotion/types.ts", orig.copy(content = orig.content.replace("aspect: '9:16'", "aspect: '16:9'")))
        }
        assertEquals(
            1920 to 1080,
            resolveEffectiveRemotionDimensions(
                compInfo = comp,
                propsJson = null,
                files = landscapeTypesWs,
            ),
        )

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("suggestedAspect"))
        assertTrue(skill.contains("jangan memaksa `9:16` untuk video landscape"))
        assertTrue(skill.contains("1920×1080"))
    }

    @Test
    fun wideShotDetectionAndAutoObjectFitWorkEndToEnd() {
        val soloSamples = listOf(
            FaceTrackSample(0.0, 0.5, 0.36, 0.22, 0.9, faceCount = 1, detected = true),
            FaceTrackSample(0.5, 0.5, 0.36, 0.22, 0.9, faceCount = 1, detected = true),
            FaceTrackSample(1.0, 0.5, 0.36, 0.22, 0.9, faceCount = 1, detected = true),
        )
        assertTrue(detectWideShotRanges(soloSamples, durationSec = 1.5).isEmpty())
        assertEquals("cover", resolveDominantObjectFit(emptyList(), 1.5))

        // Mixed 3-camera podcast: close-up [0..4], 3-person wide-shot [4..9] (with 1 hiccup), close-up [9..12]
        val mixedSamples = listOf(
            FaceTrackSample(0.5, 0.42, 0.35, 0.22, 0.92, faceCount = 1, detected = true),
            FaceTrackSample(2.0, 0.43, 0.35, 0.22, 0.90, faceCount = 1, detected = true),
            FaceTrackSample(3.5, 0.42, 0.36, 0.21, 0.91, faceCount = 1, detected = true),
            FaceTrackSample(4.5, 0.50, 0.40, 0.10, 0.86, faceCount = 3, detected = true),
            FaceTrackSample(5.5, 0.50, 0.40, 0.10, 0.88, faceCount = 3, detected = true),
            // One person momentarily turns away (drops to 1 face), still majority wide-shot
            FaceTrackSample(6.5, 0.49, 0.40, 0.11, 0.80, faceCount = 1, detected = true),
            FaceTrackSample(7.5, 0.50, 0.40, 0.10, 0.89, faceCount = 2, detected = true),
            FaceTrackSample(8.5, 0.50, 0.40, 0.10, 0.87, faceCount = 3, detected = true),
            FaceTrackSample(9.5, 0.62, 0.36, 0.23, 0.92, faceCount = 1, detected = true),
            FaceTrackSample(11.0, 0.61, 0.36, 0.22, 0.91, faceCount = 1, detected = true),
        )
        val cuts = listOf(4.0, 9.0)
        val ranges = detectWideShotRanges(mixedSamples, durationSec = 12.0, sceneCutTimesSec = cuts)
        assertEquals(1, ranges.size)
        assertEquals(4.0, ranges[0].startSec, 1e-6)
        assertEquals(9.0, ranges[0].endSec, 1e-6)
        assertEquals(3, ranges[0].maxFaceCount)
        assertEquals("cover", resolveDominantObjectFit(ranges, durationSec = 12.0))

        // Mostly wide-shot video defaults dominantObjectFit to 'contain'
        assertEquals("contain", resolveDominantObjectFit(ranges, durationSec = 7.0))

        // Continuous shot (no cuts) with isolated 1-frame flicker vs sustained 2-person stretch
        val continuousSamples = listOf(
            FaceTrackSample(0.0, 0.5, 0.36, 0.20, 0.9, faceCount = 1, detected = true),
            FaceTrackSample(0.5, 0.5, 0.36, 0.20, 0.9, faceCount = 1, detected = true),
            FaceTrackSample(1.0, 0.5, 0.36, 0.20, 0.9, faceCount = 2, detected = true),
            FaceTrackSample(1.5, 0.5, 0.36, 0.20, 0.9, faceCount = 2, detected = true),
            FaceTrackSample(2.0, 0.5, 0.36, 0.20, 0.9, faceCount = 2, detected = true),
            FaceTrackSample(2.5, 0.5, 0.36, 0.20, 0.9, faceCount = 1, detected = true),
        )
        val contRanges = detectWideShotRanges(continuousSamples, durationSec = 3.0)
        assertEquals(1, contRanges.size)
        assertTrue(contRanges[0].startSec >= 0.7 && contRanges[0].startSec <= 1.0)
        assertTrue(contRanges[0].endSec >= 2.0 && contRanges[0].endSec <= 2.3)

        // smoothFaceTrackKeyframes emits keyframe when faceCount changes even at identical center coordinates
        val kfs = smoothFaceTrackKeyframes(continuousSamples)
        assertTrue("Expected faceCount=2 keyframe", kfs.any { it.faceCount == 2 })
        assertEquals(1, kfs.first().faceCount)
        assertEquals(1, kfs.last().faceCount)

        // Template wiring check
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Multi Speaker Check",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        assertTrue(edlTs.contains("export interface EdlObjectFitRange"))
        assertTrue(edlTs.contains("wideShotRanges?: EdlObjectFitRange[];"))
        assertTrue(edlTs.contains("autoObjectFit?: boolean;"))
        assertTrue(edlTs.contains("faceCount?: number;"))
        assertTrue(edlTs.contains("export function resolveEdlReframeObjectFit("))
        assertTrue(compositorTsx.contains("resolveEdlReframeObjectFit(seg.reframe, localTimeSec)"))
        assertTrue(compositorTsx.contains("segObjectFit === 'contain'"))
        assertTrue(compositorTsx.contains("'50% 50%'"))

        assertTrue(GeminiSystemPrompts.buildReanimateSkill().contains("wideShotRanges"))
    }

    @Test
    fun normalizeMonotonicCuesPullsBackOverlapWithoutPushingNextStartForward() {
        val raw = listOf(
            RemotionCaptionCue("Halo", 100L, 480L),
            RemotionCaptionCue("semua,", 360L, 760L),
            RemotionCaptionCue("selamat", 700L, 1100L),
            RemotionCaptionCue("datang!", 1100L, 1500L),
        )
        val normalized = RemotionAudioGenerator.normalizeMonotonicCues(raw, totalMs = 2000L)
        assertEquals(4, normalized.size)
        // Next word startMs stays locked to its original acoustic timestamp
        assertEquals(100L, normalized[0].startMs)
        assertEquals(360L, normalized[1].startMs)
        assertEquals(700L, normalized[2].startMs)
        assertEquals(1100L, normalized[3].startMs)
        // Previous word endMs is pulled back to prevent dual highlight & cumulative drift
        assertEquals(360L, normalized[0].endMs)
        assertEquals(700L, normalized[1].endMs)
        assertEquals(1100L, normalized[2].endMs)
        assertEquals(1500L, normalized[3].endMs)
    }

    @Test
    fun multiSegmentPcmCaptionSyncWaitsAcrossSilenceGap() {
        // Build a synthetic 16kHz mono 16-bit PCM WAV:
        // [0..100ms silence] [100..600ms speech burst 1] [600..1200ms silence (600ms gap)] [1200..1800ms speech burst 2] [1800..2000ms silence]
        val sampleRate = 16000
        val totalSamples = sampleRate * 2 // 2.0s
        val dataSize = totalSamples * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)
        buf.putShort(2) // blockAlign
        buf.putShort(16) // bitsPerSample
        buf.put("data".toByteArray())
        buf.putInt(dataSize)
        for (i in 0 until totalSamples) {
            val ms = i * 1000.0 / sampleRate
            val active = (ms in 100.0..600.0) || (ms in 1200.0..1800.0)
            val sample = if (active) (16000.0 * sin(2.0 * PI * 240.0 * i / sampleRate)).toInt().toShort() else 0.toShort()
            buf.putShort(sample)
        }
        val wavBytes = buf.array()

        val segs = RemotionAudioGenerator.detectSpeechSegmentsMs(wavBytes, totalMs = 2000L)
        assertEquals("Expected 2 detected speech segments, got $segs", 2, segs.size)
        assertTrue("Burst 1 should start near 100ms, got ${segs[0]}", segs[0].first in 60L..160L)
        assertTrue("Burst 2 should start near 1200ms, got ${segs[1]}", segs[1].first in 1140L..1260L)

        val cues = RemotionAudioGenerator.buildWordCaptionCues(
            text = "Halo semua. Ini bagian kedua!",
            durationSec = 2.0,
            wavBytes = wavBytes,
        )
        assertEquals(5, cues.size)
        val firstClauseEnd = cues[1].endMs
        val secondClauseStart = cues[2].startMs
        assertTrue("Clause 1 must finish before the silence gap, got $firstClauseEnd", firstClauseEnd <= 700L)
        assertTrue("Clause 2 must wait until after the 600ms silence gap, got $secondClauseStart", secondClauseStart >= 1140L)
        assertTrue("Non-overlapping monotonic cues required", secondClauseStart > firstClauseEnd)
    }

    @Test
    fun alignScriptToWhisperWordsPreservesScriptSpellingAndLocksAcousticAnchors() {
        val script = "Halo, semuanya! Ini brand AdamStudioAI keren."
        val whisperWords = listOf(
            RemotionCaptionCue("halo", 120L, 420L),
            RemotionCaptionCue("semuanya", 440L, 900L),
            RemotionCaptionCue("ini", 1150L, 1380L),
            RemotionCaptionCue("brand", 1400L, 1680L),
            // Mismatched ASR spelling for brand name
            RemotionCaptionCue("adamstudio", 1700L, 2320L),
            RemotionCaptionCue("keren", 2360L, 2800L),
        )
        val aligned = RemotionAudioGenerator.alignScriptToWhisperWords(
            scriptText = script,
            whisperWords = whisperWords,
            totalMs = 3000L,
        )
        assertEquals(6, aligned.size)
        assertEquals("Halo,", aligned[0].text)
        assertEquals(120L, aligned[0].startMs)
        assertEquals("semuanya!", aligned[1].text)
        assertEquals(440L, aligned[1].startMs)
        assertEquals("Ini", aligned[2].text)
        assertEquals(1150L, aligned[2].startMs)
        assertEquals("AdamStudioAI", aligned[4].text)
        assertTrue(
            "Unmatched word must interpolate strictly inside neighbor anchors [1680, 2360], got ${aligned[4]}",
            aligned[4].startMs >= 1680L && aligned[4].endMs <= 2360L,
        )
        assertEquals("keren.", aligned[5].text)
        assertEquals(2360L, aligned[5].startMs)
    }

    @Test
    fun whisperScriptAndRemotionTemplatesEnforceAudioCaptionSync() {
        val script = buildWhisperTranscribeScript(remotePathB64 = "L3RtcC92aWRlby5tcDQ=", modelName = "small")
        assertTrue(script.contains("aresample=async=1:first_pts=0"))
        assertTrue(script.contains("highpass=f=80,lowpass=f=7600,dynaudnorm=f=150:g=15"))
        assertTrue(script.contains("'min_silence_duration_ms': 400"))
        assertTrue(script.contains("'speech_pad_ms': 150"))
        assertTrue(script.contains("collected_words"))

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Sync Check",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val directorTs = ws.files.getValue("src/remotion/director.ts").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val mainVideoTsx = ws.files.getValue("src/remotion/MainVideo.tsx").content

        assertTrue(edlTs.contains("captionTimebase?: 'output' | 'source';"))
        assertTrue(edlTs.contains("export function resolveEdlCaptionTimeMs("))
        assertTrue(directorTs.contains("overrideCurrentMs?: number"))
        assertTrue(compositorTsx.contains("resolveEdlCaptionTimeMs("))
        assertTrue(compositorTsx.contains("captionTimeMs < tokEndMs"))
        assertTrue(mainVideoTsx.contains("currentMs < tokEndMs"))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must stay strict-solid clean after sync changes: $report", ok)
    }

    @Test
    fun previewBufferingFixesAreWiredCleanly() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Preview Stream Check",
            port = 5173,
        )
        val viteCfg = ws.files.getValue("vite.config.ts").content
        assertTrue(viteCfg.contains("urlPath.startsWith('/audio/')"))
        assertTrue(viteCfg.contains("'public, max-age=300, must-revalidate'"))
        assertTrue(viteCfg.contains("'private, max-age=3600, must-revalidate'"))
        assertTrue(viteCfg.contains("if-none-match"))
        assertTrue(viteCfg.contains("res.writeHead(304"))
        assertTrue(viteCfg.contains("res.writeHead(416"))
        assertTrue(viteCfg.contains("req.method === 'HEAD'"))
        assertTrue(viteCfg.contains("rs.destroy()"))
        assertFalse("vite.config.ts must not force no-store on clips/renders", viteCfg.contains("no-cache, no-store, must-revalidate"))

        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        assertTrue(compositorTsx.contains("premountFor={Math.round(fps * 1.5)}"))
        assertTrue(compositorTsx.contains("premountFor={Math.round(fps)}"))

        val appTsx = ws.files.getValue("src/App.tsx").content
        assertTrue(appTsx.contains("import { preloadAudio, preloadVideo } from '@remotion/preload';"))
        assertTrue(appTsx.contains("preloadVideo(url)"))
        assertTrue(appTsx.contains("activeClip?.sfxEvents"))

        val cutScript = buildClipCutNormalizeScript(
            remotePathB64 = "L3RtcC9pbi5tcDQ=",
            outputRelPathB64 = "cHVibGljL2NsaXBzL2MxLm1wNA==",
            proxyRelPathB64 = "cHVibGljL2NsaXBzL2MxX3Byb3h5Lm1wNA==",
            segmentsJsonB64 = "W3sic3RhcnRTZWMiOjAsImVuZFNlYyI6MTB9XQ==",
            fps = 30,
            normalizeLoudness = true,
            targetLufs = -14.0,
            makeProxy = true,
            maxWidth = 1080,
        )
        assertTrue("Master cut clip keeps CRF 17 quality", cutScript.contains("'-crf', '17'"))
        assertTrue("Master cut clip enforces short GOP keyframes", cutScript.contains("'-g', str(fps * 2)"))
        assertTrue("Proxy preview clip caps streaming bitrate", cutScript.contains("'-maxrate', '900k'"))
        assertTrue("Proxy preview clip enforces 1s GOP keyframes", cutScript.contains("'-g', str(fps)"))

        assertTrue(GeminiSystemPrompts.buildReanimateSkill().contains("makeProxy=true"))
    }

    @Test
    fun multiSpeakerFaceBoxesGridEngineAndBrandedStageWorkEndToEnd() {
        val raw = """
            __ADAM_FACES_START__
            {"remotePath":"public/clips/pod.mp4","backend":"mediapipe","sampleFps":3,"durationSec":10,"width":1920,"height":1080,"samples":[
              {"timeSec":1.0,"focusX":0.5,"focusY":0.4,"faceWidthNorm":0.12,"confidence":0.9,"faceCount":3,"detected":true,
               "faces":[
                 {"x":0.10,"y":0.22,"w":0.12,"h":0.24,"c":0.91},
                 {"x":0.44,"y":0.25,"w":0.13,"h":0.24,"c":0.94},
                 {"x":0.76,"y":0.23,"w":0.12,"h":0.24,"c":0.89}
               ]}
            ]}
            __ADAM_FACES_END__
        """.trimIndent()
        val parsed = parseFaceTrackOutput(raw).getOrThrow()
        assertEquals(1, parsed.samples.size)
        assertEquals(3, parsed.samples[0].faces.size)
        assertEquals(0.10, parsed.samples[0].faces[0].x, 1e-6)
        assertEquals(0.94, parsed.samples[0].faces[1].confidence, 1e-6)

        val smoothed = smoothFaceTrackKeyframes(parsed.samples)
        assertEquals(1, smoothed.size)
        assertEquals(3, smoothed[0].faces.size)

        assertEquals("contain", resolveRecommendedWideShotLayout(emptyList()))
        assertEquals(
            "grid-2",
            resolveRecommendedWideShotLayout(listOf(WideShotRange(0.0, 5.0, maxFaceCount = 2, avgFaceCount = 2.0))),
        )
        assertEquals(
            "grid-3",
            resolveRecommendedWideShotLayout(listOf(WideShotRange(0.0, 5.0, maxFaceCount = 3, avgFaceCount = 2.8))),
        )

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Grid Engine Check",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content

        listOf(
            "export interface EdlFaceBox",
            "export type EdlWideShotLayout",
            "wideShotLayout?: EdlWideShotLayout;",
            "faces?: EdlFaceBox[];",
            "export function resolveEdlWideShotFaces(",
            "export function resolveEdlWideShotLayout(",
        ).forEach { token ->
            assertTrue("Expected '$token' in edl.ts", edlTs.contains(token))
        }

        listOf(
            "resolveEdlWideShotLayout(seg.reframe, localTimeSec)",
            "resolveEdlWideShotFaces(seg.reframe, localTimeSec)",
            "useGrid3",
            "useGrid2",
            "useBrandedContain",
            "<DottedCanvasBackdrop",
            "volume={panelIdx === 0 ? effectiveVol : 0}",
            "muted={isOutgoingHold || panelIdx > 0 || effectiveVol <= 0}",
            "paddingTop={layout.safeTop}",
        ).forEach { token ->
            assertTrue("Expected '$token' in ClipCompositor.tsx", compositorTsx.contains(token))
        }

        assertFalse("ClipCompositor.tsx must not reference undefined layout.paddingTop", compositorTsx.contains("layout.paddingTop"))
        assertFalse("MotionCutaways.tsx must not reference undefined layout.paddingTop", cutawaysTsx.contains("layout.paddingTop"))
        assertFalse("MotionCutaways.tsx must not reference undefined layout.paddingBottom", cutawaysTsx.contains("layout.paddingBottom"))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must pass strict solid verify after grid engine: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())
    }

    @Test
    fun mobileProTypographyScaleRemovesTinyPrimaryLabels() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Typography Check",
            port = 5173,
        )
        val layoutTs = ws.files.getValue("src/remotion/layout.ts").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content

        assertTrue(
            "Portrait captionFontSize must use >= 0.056 scale",
            layoutTs.contains("Math.max(26, Math.round(baseUnit * (isLandscape ? 0.044 : 0.056)))"),
        )
        assertTrue(
            "CalloutCard badge must be mobile-pro readable",
            compositorTsx.contains("const badgeFontSize = Math.max(18, Math.round(baseUnit * 0.025));"),
        )
        val tinyFontRegex = Regex("""fontSize:\s*Math\.max\(\s*\d+\s*,\s*Math\.round\(\s*baseUnit\s*\*\s*0\.01[0-9]""")
        assertFalse(
            "MotionCutaways.tsx must not contain tiny 0.01x fontSize labels: ${tinyFontRegex.find(cutawaysTsx)?.value}",
            tinyFontRegex.containsMatchIn(cutawaysTsx),
        )
        assertFalse(
            "ClipCompositor.tsx must not contain tiny 0.01x fontSize labels: ${tinyFontRegex.find(compositorTsx)?.value}",
            tinyFontRegex.containsMatchIn(compositorTsx),
        )
    }

    @Test
    fun editorialQualityGuardCatchesFlatUncutClipAndHardContainWithoutBlockingCleanEdl() {
        val (emptyWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "EDL Quality Check",
            port = 5173,
        )
        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        assertTrue(tracker.inspectRemotionEdlQuality(emptyWs).isEmpty())

        val badEdl = """
            export const DEFAULT_EDL: EdlDocument = {
              version: 1,
              fps: 30,
              activeClipId: 'clip-1',
              clips: [
                {
                  id: 'clip-1',
                  title: 'Fans MU',
                  segments: [
                    { id: 'seg-1', sourcePath: 'public/clips/c1.mp4', trimBeforeSec: 0, durationSec: 87, reframe: { focusX: 0.5, focusY: 0.5, objectFit: 'contain' } }
                  ],
                  zoomEvents: [],
                  videoEffects: [],
                  sfxEvents: []
                }
              ],
            };
        """.trimIndent()
        val badWs = emptyWs.copy(
            files = emptyWs.files.toMutableMap().apply {
                put("src/remotion/edl.ts", getValue("src/remotion/edl.ts").copy(content = badEdl))
            },
        )
        val badFindings = tracker.inspectRemotionEdlQuality(badWs)
        assertEquals("Expected both flat-segment and hard-contain findings, got: $badFindings", 2, badFindings.size)
        assertTrue(badFindings.any { it.contains("1 segmen datar") })
        assertTrue(badFindings.any { it.contains("wideShotRanges") })

        // Ensure soft polish skip downgrades to advisory notes so retry cap cannot loop forever
        tracker.recordToolOutcome(
            toolName = "workspace_write_file",
            args = JSONObject().put("path", "src/remotion/edl.ts"),
            result = AgentToolResult(true, JSONObject().put("ok", true)),
        )
        tracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
        )
        tracker.recordToolOutcome(
            toolName = "sandbox_render_remotion",
            args = JSONObject().put("renderType", "video"),
            result = AgentToolResult(true, JSONObject().put("ok", true).put("renderType", "video")),
        )
        val blocking = tracker.missingGateRequirements(daytonaActive = true, workspace = badWs, allowSoftPolishSkip = false)
        assertTrue(blocking.any { it.contains("1 segmen datar") })
        val afterSkip = tracker.missingGateRequirements(daytonaActive = true, workspace = badWs, allowSoftPolishSkip = true)
        assertTrue("Expected empty blockers after allowSoftPolishSkip, got $afterSkip", afterSkip.isEmpty())
        assertTrue(tracker.advisoryVisualNotesInRun.any { it.contains("1 segmen datar") })

        val goodEdl = """
            export const DEFAULT_EDL: EdlDocument = {
              version: 1,
              fps: 30,
              activeClipId: 'clip-1',
              clips: [
                {
                  id: 'clip-1',
                  title: 'Fans MU',
                  segments: [
                    {
                      id: 'seg-1',
                      sourcePath: 'public/clips/c1.mp4',
                      trimBeforeSec: 0,
                      durationSec: 22,
                      reframe: {
                        focusX: 0.5,
                        focusY: 0.4,
                        objectFit: 'cover',
                        wideShotLayout: 'grid-3',
                        wideShotRanges: [{ startSec: 12, endSec: 20, layout: 'grid-3', maxFaceCount: 3 }]
                      }
                    },
                    { id: 'seg-2', sourcePath: 'public/clips/c1.mp4', trimBeforeSec: 22, durationSec: 18, reframe: { focusX: 0.5, focusY: 0.4, objectFit: 'contain' } }
                  ],
                  zoomEvents: [{ id: 'z1', fromSec: 5, durationSec: 2, scale: 1.15 }],
                  videoEffects: [{ id: 'v1', fromSec: 18, durationSec: 1.4, kind: 'bw-dramatic' }],
                  sfxEvents: [{ id: 's1', fromSec: 18, src: 'audio/sfx-vine-boom.wav' }]
                }
              ],
            };
        """.trimIndent()
        val goodWs = emptyWs.copy(
            files = emptyWs.files.toMutableMap().apply {
                put("src/remotion/edl.ts", getValue("src/remotion/edl.ts").copy(content = goodEdl))
            },
        )
        assertTrue("Expected clean multi-beat EDL to pass, got: ${tracker.inspectRemotionEdlQuality(goodWs)}", tracker.inspectRemotionEdlQuality(goodWs).isEmpty())
    }

    @Test
    fun previewBlobCacheAndChunkedWebRenderAndPrecompositeGridAreWiredCleanly() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Speed Overhaul",
            port = 5173,
        )
        val genreOverlays = ws.files.getValue("src/remotion/GenreOverlays.tsx").content
        assertTrue(genreOverlays.contains("export const usePreviewBlobVersion"))
        assertTrue(genreOverlays.contains("export const setPreviewBlobUrl"))
        assertTrue(genreOverlays.contains("export const clearPreviewBlobUrl"))
        assertTrue(genreOverlays.contains("useSyncExternalStore"))
        assertTrue(genreOverlays.contains("directBlob"))

        val compositor = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        assertTrue(compositor.contains("usePreviewBlobVersion()"))

        val appTsx = ws.files.getValue("src/App.tsx").content
        assertTrue(appTsx.contains("preloadAudio(url)"))
        assertTrue(appTsx.contains("preloadVideo(url)"))
        assertTrue(appTsx.contains("MAX_PREVIEW_BLOB_BYTES"))
        assertTrue(appTsx.contains("URL.createObjectURL(blob)"))
        assertTrue(appTsx.contains("URL.revokeObjectURL(url)"))
        assertTrue(appTsx.contains("setPreviewBlobUrl(rawPath, blobUrl)"))
        assertTrue(appTsx.contains("abortController.abort()"))
        assertTrue(appTsx.contains("Cache RAM"))

        val viteCfg = ws.files.getValue("vite.config.ts").content
        assertTrue(viteCfg.contains("const CHUNK_SIZE = 300;"))
        assertTrue(viteCfg.contains("const SUB_CHUNK_SIZE = 150;"))
        assertTrue(viteCfg.contains("--jpeg-quality=85"))
        assertTrue(viteCfg.contains(".adam_ckpt"))
        assertTrue(viteCfg.contains("--concurrency=1"))
        assertTrue(viteCfg.contains("--image-format=none"))
        assertTrue(viteCfg.contains("cleanTempRemotionDirs"))
        assertTrue(viteCfg.contains("remotion-"))
        assertTrue(viteCfg.contains("-movflags"))
        assertTrue(viteCfg.contains("+faststart"))

        val remotionCfg = ws.files.getValue("remotion.config.ts").content
        assertTrue(remotionCfg.contains("Config.setOffthreadVideoCacheSizeInBytes(512 * 1024 * 1024)"))

        // Validate FFmpeg grid pre-composite script for both grid-2 and grid-3
        val enc = Base64.getEncoder()
        val facesJson = """[{"x":0.1,"y":0.2,"w":0.18,"h":0.28},{"x":0.42,"y":0.22,"w":0.17,"h":0.26},{"x":0.72,"y":0.21,"w":0.18,"h":0.27}]"""
        val grid3Script = buildGridPrecompositeScript(
            remotePathB64 = enc.encodeToString("/home/user/.adam-media/raw.mp4".toByteArray(StandardCharsets.UTF_8)),
            outputRelPathB64 = enc.encodeToString("public/clips/grid3.mp4".toByteArray(StandardCharsets.UTF_8)),
            proxyRelPathB64 = enc.encodeToString("public/clips/grid3_proxy.mp4".toByteArray(StandardCharsets.UTF_8)),
            facesJsonB64 = enc.encodeToString(facesJson.toByteArray(StandardCharsets.UTF_8)),
            layout = "grid-3",
            targetWidth = 1080,
            targetHeight = 1920,
            startSec = 10.0,
            endSec = 25.0,
            fps = 30,
            makeProxy = true,
        )
        assertTrue(grid3Script.contains("layout = 'grid-3'"))
        assertTrue(grid3Script.contains("vstack=inputs=2"))
        assertTrue(grid3Script.contains("hstack=inputs=2"))
        assertTrue(grid3Script.contains("'-maxrate', '900k'"))
        assertTrue(grid3Script.contains("+faststart"))
        assertTrue(grid3Script.contains("__ADAM_CLIP_START__"))

        val grid2LandscapeScript = buildGridPrecompositeScript(
            remotePathB64 = enc.encodeToString("/home/user/.adam-media/raw.mp4".toByteArray(StandardCharsets.UTF_8)),
            outputRelPathB64 = enc.encodeToString("public/clips/grid2.mp4".toByteArray(StandardCharsets.UTF_8)),
            proxyRelPathB64 = null,
            facesJsonB64 = enc.encodeToString(facesJson.toByteArray(StandardCharsets.UTF_8)),
            layout = "grid-2",
            targetWidth = 1920,
            targetHeight = 1080,
            makeProxy = false,
        )
        assertTrue(grid2LandscapeScript.contains("layout = 'grid-2'"))
        assertTrue(grid2LandscapeScript.contains("target_w = 1920"))
        assertTrue(grid2LandscapeScript.contains("target_h = 1080"))
        assertTrue(grid2LandscapeScript.contains("make_proxy = False"))

        // Tool declaration exposes precomposite_grid
        val decl = SandboxVideoClipperTool.declaration(
            HarnessCapabilities(
                workspace = ws,
                isEmergent = true,
                daytonaActive = true,
                githubProject = null,
                hasGitHubTools = false,
                hasLargeAttachment = false,
                isPureBackendTask = false,
                latestUserPrompt = "precomposite grid 3 orang",
                isReanimate = true,
            ),
        )
        val declStr = decl.toString()
        assertTrue(declStr.contains("precomposite_grid"))
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", JSONObject().put("action", "precomposite_grid")))
        assertEquals("grid foo.mp4", SandboxVideoClipperTool.summarizeArgs("sandbox_video_clipper", JSONObject().put("action", "precomposite_grid").put("outputName", "foo.mp4")))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must pass strict solid verify after speed overhaul: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())
    }

    @Test
    fun resolveImageSaveMetaNormalizesFilenamesAndMimeTypes() {
        val (pngName, pngMime) = resolveImageSaveMeta(
            title = "Remotion Still • TikTokCover • Tik...",
            filePath = "/cache/renders/tiktok_cover_01.png",
            mimeType = "image/png",
        )
        assertEquals("tiktok_cover_01.png", pngName)
        assertEquals("image/png", pngMime)

        val (jpgName, jpgMime) = resolveImageSaveMeta(
            title = "Cover Podcast #1!",
            filePath = null,
            mimeType = "image/jpeg",
            timestampMs = 12345L,
        )
        assertEquals("Cover_Podcast_1.jpg", jpgName)
        assertEquals("image/jpeg", jpgMime)

        val (fallbackName, fallbackMime) = resolveImageSaveMeta(
            title = "///",
            filePath = null,
            mimeType = "image/webp",
            timestampMs = 999L,
        )
        assertEquals("adam_studio_999.webp", fallbackName)
        assertEquals("image/webp", fallbackMime)
    }

    @Test
    fun distantSingleFaceWideTableShot_isDetectedRelativeToCloseUps() {
        // Close-ups [0..6] and [14..18] have large faces (~0.22); wide table shot [6..14] only catches 1 small face (~0.09)
        val samples = listOf(
            FaceTrackSample(0.5, 0.48, 0.35, 0.22, 0.92, faceCount = 1, detected = true),
            FaceTrackSample(2.0, 0.50, 0.35, 0.23, 0.90, faceCount = 1, detected = true),
            FaceTrackSample(4.0, 0.49, 0.36, 0.21, 0.91, faceCount = 1, detected = true),
            FaceTrackSample(6.5, 0.46, 0.38, 0.09, 0.85, faceCount = 1, detected = true),
            FaceTrackSample(8.5, 0.47, 0.38, 0.095, 0.86, faceCount = 1, detected = true),
            FaceTrackSample(10.5, 0.46, 0.37, 0.09, 0.84, faceCount = 1, detected = true),
            FaceTrackSample(12.5, 0.48, 0.38, 0.10, 0.88, faceCount = 1, detected = true),
            FaceTrackSample(14.5, 0.52, 0.35, 0.22, 0.92, faceCount = 1, detected = true),
            FaceTrackSample(16.5, 0.51, 0.36, 0.23, 0.91, faceCount = 1, detected = true),
        )
        val ranges = detectWideShotRanges(
            samples = samples,
            durationSec = 18.0,
            sceneCutTimesSec = listOf(6.0, 14.0),
        )
        assertEquals(1, ranges.size)
        assertEquals(6.0, ranges[0].startSec, 1e-6)
        assertEquals(14.0, ranges[0].endSec, 1e-6)
        assertEquals(1, ranges[0].maxFaceCount)
    }
}
