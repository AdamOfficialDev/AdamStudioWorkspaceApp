package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.AgentWorkingScratchpad
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.RemotionCompositionInfo
import com.adamstudio.workspace.data.remote.resolveEffectiveRemotionDimensions
import com.adamstudio.workspace.harness.prompt.buildRawVideoAttachmentsHint
import com.adamstudio.workspace.harness.tools.resolveEffectiveVideoAspect
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
                RemotionAudioGenerator.SUPPORTED_SFX_STYLES.size,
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
        assertTrue(skill.contains("24 ASET SIAP PAKAI"))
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
}
