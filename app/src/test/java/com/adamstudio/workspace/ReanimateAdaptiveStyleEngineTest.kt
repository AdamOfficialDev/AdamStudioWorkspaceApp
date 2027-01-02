package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReanimateAdaptiveStyleEngineTest {

    private fun scaffoldRemotionWorkspace(): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Adaptive Style Engine Test",
            port = 5173,
        )
        return ws
    }

    @Test
    fun directorAndFonts_expose16Archetypes4DialsNewThemesAndSerifItalicPairing() {
        val ws = scaffoldRemotionWorkspace()
        val directorTs = ws.files["src/remotion/director.ts"]?.content.orEmpty()
        val fontsTs = ws.files["src/remotion/fonts.ts"]?.content.orEmpty()

        val expectedArchetypes = listOf(
            "comedy-podcast",
            "politics-news",
            "motivation",
            "explainer-tech",
            "storytelling",
            "product-promo",
            "editorial-poster-cutout",
            "apple-glass-ui",
            "dark-saas-motion",
            "vox-visual-essay",
            "dark-parallax-25d",
            "velocity-montage",
            "paper-collage",
            "screencast-demo",
            "minimal-talking-head",
            "calm-aesthetic",
        )
        expectedArchetypes.forEach { id ->
            assertTrue("director.ts missing archetype '$id'", directorTs.contains("'$id'"))
        }

        listOf(
            "CaptionStyleVariant",
            "'poster-editorial'",
            "'saas-mixed'",
            "BackdropStyleVariant",
            "'paper-grain'",
            "'spotlight-v'",
            "SurfaceThemeMode",
            "'paper'",
            "'noir-spotlight'",
            "CreativePacingDial",
            "CreativePaletteDial",
            "CreativeVisualLeadDial",
            "CreativeEmotionDial",
            "AutoStyleDirectionBrief",
            "export function buildAutoStyleBrief(",
            "autoDetectStyleArchetype",
        ).forEach { token ->
            assertTrue("director.ts missing token '$token'", directorTs.contains(token))
        }

        listOf(
            "'editorial-serif'",
            "export function getSerifItalicFontFamily(): string",
            "loadPlayfairDisplay('italic'",
        ).forEach { token ->
            assertTrue("fonts.ts missing token '$token'", fontsTs.contains(token))
        }
    }

    @Test
    fun edlAndMotionCutaways_wireVisualMetaphorUiMockupFallbackChainAndPassStrictSolid() {
        val ws = scaffoldRemotionWorkspace()
        val edlTs = ws.files["src/remotion/edl.ts"]?.content.orEmpty()
        val cutawaysTsx = ws.files["src/remotion/MotionCutaways.tsx"]?.content.orEmpty()
        val compositorTsx = ws.files["src/remotion/ClipCompositor.tsx"]?.content.orEmpty()

        listOf(
            "'visual-metaphor'",
            "'ui-mockup'",
            "VisualMetaphorTreatment",
            "VisualMetaphorFallbackGraphic",
            "UiMockupVariant",
            "imagePath?: string;",
            "treatment?: VisualMetaphorTreatment;",
            "fallbackGraphic?: VisualMetaphorFallbackGraphic;",
            "steppedFps?: number;",
            "uiVariant?: UiMockupVariant;",
            "uiRatingValue?: number;",
            "uiHandle?: string;",
            "uiPromptText?: string;",
            "uiStatusText?: string;",
            "backdropShape?: 'none' | 'circle' | 'rect';",
            "secondaryItalicSerif?: boolean;",
        ).forEach { token ->
            assertTrue("edl.ts missing token '$token'", edlTs.contains(token))
        }

        listOf(
            "getSerifItalicFontFamily",
            "resolveEdlMediaSrc",
            "backdropStyle === 'paper-grain'",
            "backdropStyle === 'spotlight-v'",
            "scene.kind === 'visual-metaphor'",
            "scene.kind === 'ui-mockup'",
            "VisualMetaphorCutaway",
            "UiMockupCutaway",
            "renderFallbackMetaphorSvg",
            "onError={() => setImgFailed(true)}",
            "steppedFps",
            "case 'puzzle':",
            "case 'coins':",
            "case 'chess':",
            "case 'book':",
            "case 'mirror':",
            "case 'cloud':",
            "case 'flame':",
            "case 'target':",
            "case 'clock':",
            "case 'lightning':",
            "case 'scale':",
            "case 'chart':",
            "case 'spark':",
            "variant === 'poll'",
            "variant === 'rating'",
            "variant === 'mini-timeline'",
            "variant === 'cta-follow'",
            "'prompt-box'",
            "title.backdropShape",
            "title.secondaryItalicSerif",
            "shapeMode === 'circle'",
            "shapeMode === 'rect'",
        ).forEach { token ->
            assertTrue("MotionCutaways.tsx missing token '$token'", cutawaysTsx.contains(token))
        }

        listOf(
            "getSerifItalicFontFamily",
            "capStyle === 'poster-editorial'",
            "capStyle === 'saas-mixed'",
            "serifItalicFontFamily",
            "fontStyle: isSaasMixed && isActive ? 'italic' : 'normal'",
        ).forEach { token ->
            assertTrue("ClipCompositor.tsx missing token '$token'", compositorTsx.contains(token))
        }

        val forbidden = listOf("blur(", "backdropFilter", "feGaussianBlur", "mixBlendMode", "playbackRate={0}", "startFrom=", "endAt=")
        listOf("edl.ts" to edlTs, "MotionCutaways.tsx" to cutawaysTsx, "ClipCompositor.tsx" to compositorTsx)
            .forEach { (name, content) ->
                forbidden.forEach { bad ->
                    assertFalse("Forbidden '$bad' found in $name", content.contains(bad))
                }
            }

        assertEquals(0, WorkspaceToolHelpers.countGarishMultiStopGradients(cutawaysTsx))
        assertEquals(0, WorkspaceToolHelpers.countGarishMultiStopGradients(compositorTsx))
        assertFalse(Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(cutawaysTsx))
        assertFalse(Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(compositorTsx))
        assertFalse(Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(edlTs))

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Upgraded Remotion scaffold failed strictSolidRemotion verify: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())
    }

    @Test
    fun promptsAndSkillRouter_documentAutoSelectStoryboardAnd3TierImageFallback() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "16 `STYLE_ARCHETYPES`",
            "buildAutoStyleBrief",
            "AUTO-SELECT KONTEKS-DULU",
            "STORYBOARD PER-BEAT WAJIB",
            "PETA KREATIF 27 GAYA EDITING",
            "generate_web_asset(format=\"raster\"",
            "Rantai Fallback 3-Lapis",
            "fallbackGraphic",
            "frame_<slug>.jpg",
            "visual-metaphor",
            "ui-mockup",
            "poster-editorial",
            "saas-mixed",
            "paper-grain",
            "spotlight-v",
            "noir-spotlight",
            "backdropShape",
            "secondaryItalicSerif",
            "getSerifItalicFontFamily()",
        ).forEach { token ->
            assertTrue("buildReanimateSkill() missing '$token'", skill.contains(token))
        }
        assertFalse("buildReanimateSkill() must not reference freehand", skill.contains("freehand", ignoreCase = true))

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan edit video motivasi elegan seperti poster editorial",
            workspace = null,
            githubProject = null,
        )
        assertTrue(routed.systemSection.contains("buildAutoStyleBrief"))
        assertTrue(routed.systemSection.contains("16 `STYLE_ARCHETYPES`"))
        assertTrue(routed.systemSection.contains("visual-metaphor"))
        assertTrue(routed.systemSection.contains("ui-mockup"))
        assertTrue(routed.systemSection.contains("fallback 3-lapis"))
    }

    @Test
    fun editorialGuard_recognizesVisualMetaphorAndUiMockupAsValidEditorialBeats() {
        assertTrue(ReanimateEditorialGuard.VALID_CUTAWAY_KINDS.contains("visual-metaphor"))
        assertTrue(ReanimateEditorialGuard.VALID_CUTAWAY_KINDS.contains("ui-mockup"))

        val sampleEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip-editorial',
                  surfaceTheme: 'paper',
                  segments: [
                    { id: 's1', sourcePath: 'clips/c1.mp4', trimBeforeSec: 0, durationSec: 32, transition: 'cut' }
                  ],
                  cutaways: [
                    { id: 'cw1', kind: 'visual-metaphor', fromSec: 6, durationSec: 4, fallbackGraphic: 'chess' },
                    { id: 'cw2', kind: 'ui-mockup', fromSec: 18, durationSec: 4, uiVariant: 'poll' }
                  ]
                }
              ]
            };
        """.trimIndent()

        val report = ReanimateEditorialGuard.auditEdl(sampleEdl)
        assertNotNull(report)
        assertTrue("Expected zero flat_span advisories, got: ${report.advisories}", report.advisories.isEmpty())
        assertEquals(100, report.score)
    }

    @Test
    fun director_nodeExecutesRealAutoDetectPaletteOverrideAndWordBoundaryLogic() {
        val nodeBin = findNodeBinary()
        org.junit.Assume.assumeNotNull("node binary required for real JS execution", nodeBin)

        val ws = scaffoldRemotionWorkspace()
        val directorTs = ws.files["src/remotion/director.ts"]?.content.orEmpty()
        assertTrue("director.ts must not be blank", directorTs.isNotBlank())

        val tmpDir = java.nio.file.Files.createTempDirectory("adam-director-e2e-").toFile()
        try {
            // Replace only external npm package imports with minimal in-file ESM stubs so Node 22
            // executes the exact real functions emitted from director.ts.tpl without npm install.
            val patched = directorTs
                .replace(
                    "import { createTikTokStyleCaptions, type Caption, type TikTokPage } from '@remotion/captions';",
                    "function createTikTokStyleCaptions({ captions }) { return { pages: [{ startMs: 0, durationMs: 1000, tokens: captions.map((c) => ({ text: c.text, fromMs: c.startMs, toMs: c.endMs })) }] }; }",
                )
                .replace(
                    "import { fitText } from '@remotion/layout-utils';",
                    "function fitText({ withinWidth, text }) { return { fontSize: Math.max(12, Math.floor(withinWidth / Math.max(1, text.length * 0.55))) }; }",
                )
                .replace(
                    "import { makeTransform, rotate, scale, translate } from '@remotion/animation-utils';",
                    "const scale = (v) => `scale(\${v})`; const translate = (x, y) => `translate(\${x}px,\${y}px)`; const rotate = (d) => `rotate(\${d}deg)`; const makeTransform = (arr) => arr.join(' ');",
                )
                .replace("from './director/directorPalette';", "from './director/directorPalette.ts';")
                .replace("from './director/directorArc';", "from './director/directorArc.ts';")
            listOf(
                "src/remotion/director/directorPalette.ts" to "director/directorPalette.ts",
                "src/remotion/director/directorArc.ts" to "director/directorArc.ts",
            ).forEach { (wsRel, outRel) ->
                val outFile = java.io.File(tmpDir, outRel)
                outFile.parentFile?.mkdirs()
                outFile.writeText(ws.files.getValue(wsRel).content)
            }
            val directorFile = java.io.File(tmpDir, "director.ts")
            directorFile.writeText(patched)

            val runnerFile = java.io.File(tmpDir, "run.mjs")
            runnerFile.writeText(
                """
                import assert from 'node:assert/strict';
                import {
                  STYLE_ARCHETYPES,
                  autoDetectStyleArchetype,
                  buildAutoStyleBrief,
                  getReadableTextColor,
                  resolveSurfacePalette,
                  resolveEffectiveDirectorProfile,
                } from './director.ts';

                // 1. All 16 archetypes unique & 4-Dial complete
                assert.equal(STYLE_ARCHETYPES.length, 16, 'Expected 16 STYLE_ARCHETYPES');
                const ids = new Set(STYLE_ARCHETYPES.map((a) => a.id));
                assert.equal(ids.size, 16, 'All archetype IDs must be unique');
                for (const a of STYLE_ARCHETYPES) {
                  assert.ok(a.pacing && a.paletteRule && a.visualLead && a.emotion, 'Missing 4-dial on ' + a.id);
                  assert.ok(Array.isArray(a.keywords) && a.keywords.length > 0, 'Empty keywords on ' + a.id);
                }

                // 2. Word-boundary regression guards (Indonesian & English trap words)
                const coffee = buildAutoStyleBrief('video santai ngopi damai di kafe pagi');
                assert.equal(coffee.archetype.id, 'calm-aesthetic', 'Expected calm-aesthetic, got ' + coffee.archetype.id);
                assert.equal(
                  autoDetectStyleArchetype('mulai pakai selesai santai damai').id,
                  'minimal-talking-head',
                  'Substring ai must never trigger explainer-tech over minimal-talking-head',
                );
                assert.equal(
                  buildAutoStyleBrief('mulai pakai selesai santai damai').matchedKeywords.includes('ai'),
                  false,
                  'Substring ai must never appear in matchedKeywords',
                );
                assert.notEqual(
                  autoDetectStyleArchetype('santai damai'),
                  STYLE_ARCHETYPES.find((a) => a.id === 'explainer-tech'),
                  'santai damai must not match keyword ai in explainer-tech',
                );
                const politik = buildAutoStyleBrief('berita debat partai pemilu');
                assert.equal(politik.archetype.id, 'politics-news', 'Expected politics-news, got ' + politik.archetype.id);
                assert.equal(
                  buildAutoStyleBrief('partai pemilu').matchedKeywords.includes('art'),
                  false,
                  'partai must not match keyword art',
                );
                assert.notEqual(
                  autoDetectStyleArchetype('happy morning vibe'),
                  STYLE_ARCHETYPES.find((a) => a.id === 'product-promo'),
                  'happy must not match keyword app',
                );
                assert.notEqual(
                  autoDetectStyleArchetype('stalk profil orang'),
                  STYLE_ARCHETYPES.find((a) => a.id === 'minimal-talking-head'),
                  'stalk must not match keyword talk',
                );

                // 3. Real positive detection across core style archetypes
                assert.equal(autoDetectStyleArchetype('editorial poster kertas merah monokrom').id, 'editorial-poster-cutout');
                assert.equal(autoDetectStyleArchetype('dark saas linear dashboard prompt ai agent').id, 'dark-saas-motion');
                assert.equal(autoDetectStyleArchetype('apple liquid glass iphone keynote').id, 'apple-glass-ui');
                assert.equal(autoDetectStyleArchetype('true crime misteri skandal bangkrut').id, 'dark-parallax-25d');
                assert.equal(autoDetectStyleArchetype('velocity beat otomotif mobil jedag jedug').id, 'velocity-montage');
                assert.equal(autoDetectStyleArchetype('podcast lucu ngakak roasting').id, 'comedy-podcast');
                assert.equal(autoDetectStyleArchetype('vox essay riset data geopolitik').id, 'vox-visual-essay');
                assert.equal(autoDetectStyleArchetype('kolase scrapbook zine stop motion').id, 'paper-collage');
                assert.equal(autoDetectStyleArchetype('screencast demo rekam layar tutorial aplikasi').id, 'screencast-demo');
                assert.equal(autoDetectStyleArchetype('minimalis bersih produktivitas ali abdaal').id, 'minimal-talking-head');

                // 4. Explicit standalone keyword 'ai' still matches explainer-tech
                const aiBrief = buildAutoStyleBrief('tutorial belajar ai dan coding');
                assert.equal(aiBrief.archetype.id, 'explainer-tech');
                assert.ok(aiBrief.matchedKeywords.includes('ai'));

                // 5. Fallback behavior for blank prompt
                assert.equal(autoDetectStyleArchetype('', 'cinematic').baseGenre, 'cinematic');
                assert.equal(buildAutoStyleBrief('', 'cinematic').matchedKeywords.length, 0);
                assert.equal(autoDetectStyleArchetype('').id, 'explainer-tech');

                // 6. Palette & WCAG contrast resolution
                const paper = resolveSurfacePalette('paper', 'cinematic');
                assert.equal(paper.isLight, true);
                assert.equal(paper.backdropBg, '#f4f1ea');
                assert.equal(paper.textPrimary, '#0a0a0a');
                assert.equal(getReadableTextColor(paper.backdropBg), '#090d16');

                const noir = resolveSurfacePalette('noir-spotlight', 'education');
                assert.equal(noir.isLight, false);
                assert.equal(noir.backdropBg, '#070a09');
                assert.equal(noir.textPrimary, '#f8fafc');
                assert.equal(getReadableTextColor(noir.backdropBg), '#f8fafc');

                // 7. Adaptive override merging (zero lock on base presets)
                const merged = resolveEffectiveDirectorProfile('podcast', {
                  captionStyle: 'poster-editorial',
                  backdropStyle: 'paper-grain',
                  surfaceTheme: 'paper',
                  springConfig: { damping: 22 },
                });
                assert.equal(merged.captionStyle, 'poster-editorial');
                assert.equal(merged.backdropStyle, 'paper-grain');
                assert.equal(merged.defaultSurfaceTheme, 'paper');
                assert.equal(merged.springConfig.damping, 22);
                assert.equal(merged.springConfig.stiffness, 150);
                assert.equal(merged.springConfig.mass, 0.9);

                console.log('DIRECTOR_E2E_OK');
                """.trimIndent(),
            )

            val proc = ProcessBuilder(nodeBin!!, runnerFile.absolutePath)
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node execution failed (exit $exitCode):\n$output", 0, exitCode)
            assertTrue("Expected DIRECTOR_E2E_OK marker, got:\n$output", output.contains("DIRECTOR_E2E_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun mainVideoAndClipCompositor_forwardSurfaceThemeAndDirectorOverrideAndAdaptSpotlightV() {
        val ws = scaffoldRemotionWorkspace()
        val compositorTsx = ws.files["src/remotion/ClipCompositor.tsx"]?.content.orEmpty()
        val mainVideoTsx = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        val cutawaysTsx = ws.files["src/remotion/MotionCutaways.tsx"]?.content.orEmpty()

        listOf(
            "surfaceTheme?: SurfaceThemeMode;",
            "directorOverride?: DirectorProfileOverride;",
            "effectiveDirectorOverride",
            "resolveEffectiveDirectorProfile(effectiveGenre, effectiveDirectorOverride)",
            "surfaceTheme ?? clip?.surfaceTheme ?? profile.defaultSurfaceTheme",
            "buildCaptionPages(effectiveCaptions, effectiveGenre, effectiveDirectorOverride)",
        ).forEach { token ->
            assertTrue("ClipCompositor.tsx missing '$token'", compositorTsx.contains(token))
        }

        listOf(
            "effectiveDirectorOverride",
            "surfaceTheme={props.surfaceTheme}",
            "directorOverride={props.directorOverride}",
        ).forEach { token ->
            assertTrue("MainVideo.tsx missing '$token'", mainVideoTsx.contains(token))
        }

        assertTrue(
            "spotlight-v must adapt polygon beam ink for light themes",
            cutawaysTsx.contains("isLightBg ? 'rgba(10,10,10,0.05)' : 'rgba(255,255,255,0.045)'"),
        )
    }

    @Test
    fun adaptiveFreeWillUnlocks_toolsShellGuardAndVerificationTrackerWorkWithoutLocks() {
        // 1. GenerateWebAssetTool must stay exposed in REANIMATE even without explicit image keywords
        val reanimateCaps = com.adamstudio.workspace.harness.core.HarnessCapabilities(
            workspace = null,
            isEmergent = BuilderMode.REANIMATE.usesEmergentHarness,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Edit video motivasi ini biar keren dan natural",
            isReanimate = true,
        )
        assertTrue(
            "GenerateWebAssetTool must be exposed in Mode Reanimate for Adaptive Free Will B-roll",
            com.adamstudio.workspace.harness.tools.GenerateWebAssetTool.isExposed(reanimateCaps),
        )

        // 2. Shell lock must ONLY protect the 6 web player files, NEVER src/remotion/* or public/assets/*
        listOf(
            "src/remotion/director.ts",
            "src/remotion/edl.ts",
            "src/remotion/fonts.ts",
            "src/remotion/MotionCutaways.tsx",
            "src/remotion/ClipCompositor.tsx",
            "src/remotion/MainVideo.tsx",
            "src/remotion/cutaways/CustomScene.tsx",
            "src/remotion/overlays/CustomOverlay.tsx",
            "public/assets/broll_chess.webp",
            "public/assets/frame_01.jpg",
        ).forEach { unlocked ->
            assertFalse(
                "Adaptive Free Will path MUST stay unlocked: $unlocked",
                com.adamstudio.workspace.harness.core.isLockedReanimateShellPath(unlocked),
            )
        }
        listOf(
            "src/App.tsx",
            "src/components/ClipSelectorPanel.tsx",
            "src/index.css",
            "src/main.tsx",
            "vite.config.ts",
            "index.html",
        ).forEach { locked ->
            assertTrue(
                "Intentional player shell file must stay locked by default: $locked",
                com.adamstudio.workspace.harness.core.isLockedReanimateShellPath(locked),
            )
        }
        assertFalse(
            com.adamstudio.workspace.harness.core.isReanimateShellOverrideRequested("Edit video biar estetik"),
        )
        assertTrue(
            com.adamstudio.workspace.harness.core.isReanimateShellOverrideRequested("Tolong ubah tampilan web player"),
        )

        // 3. BehavioralVerificationTracker handles generate_web_asset failure -> success & public/assets/*
        val tracker = com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker(
            allowGradients = false,
            allowMultiStopGradients = false,
            isReanimateMode = true,
        )
        // Failure must NOT leak wroteFilesInRun / touchedRemotionInRun / requiresMandatoryVisualScreenshot
        tracker.recordToolOutcome(
            toolName = "generate_web_asset",
            args = org.json.JSONObject().put("format", "raster").put("targetPath", "public/assets/broll_chess.webp"),
            result = com.adamstudio.workspace.harness.core.AgentToolResult(
                false,
                org.json.JSONObject().put("ok", false).put("error", "API key missing"),
            ),
        )
        assertFalse(tracker.wroteFilesInRun)
        assertFalse(tracker.touchedRemotionInRun)
        assertFalse(tracker.wroteUiFilesInRun)
        assertFalse(
            tracker.buildJournalSnapshot(0, 0, null, com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad()).requiresMandatoryVisualScreenshot,
        )

        // Success in Reanimate must mark Remotion touched WITHOUT forcing web browser screenshot
        tracker.recordToolOutcome(
            toolName = "generate_web_asset",
            args = org.json.JSONObject().put("format", "raster").put("targetPath", "public/assets/broll_chess.webp"),
            result = com.adamstudio.workspace.harness.core.AgentToolResult(
                true,
                org.json.JSONObject().put("ok", true).put("path", "public/assets/broll_chess.webp"),
            ),
        )
        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.touchedRemotionInRun)
        assertFalse(tracker.wroteUiFilesInRun)
        assertFalse(
            tracker.buildJournalSnapshot(0, 0, null, com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad()).requiresMandatoryVisualScreenshot,
        )

        // FFmpeg/workspace fallback frame written directly to public/assets/ in Reanimate
        val fallbackTracker = com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker(
            allowGradients = false,
            allowMultiStopGradients = false,
            isReanimateMode = true,
        )
        fallbackTracker.recordToolOutcome(
            toolName = "workspace_write_file",
            args = org.json.JSONObject().put("path", "public/assets/frame_01.jpg").put("content", "data:image/jpeg;base64,AA=="),
            result = com.adamstudio.workspace.harness.core.AgentToolResult(
                true,
                org.json.JSONObject().put("ok", true).put("path", "public/assets/frame_01.jpg"),
            ),
        )
        assertTrue(fallbackTracker.touchedRemotionInRun)
        assertFalse(fallbackTracker.wroteUiFilesInRun)
        assertFalse(
            fallbackTracker.buildJournalSnapshot(0, 0, null, com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad()).requiresMandatoryVisualScreenshot,
        )

        // Contrast guard: Emergent web app mode must NOT classify public/assets/* as Remotion
        val webTracker = com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker(
            allowGradients = true,
            allowMultiStopGradients = false,
            isReanimateMode = false,
        )
        webTracker.recordToolOutcome(
            toolName = "workspace_write_file",
            args = org.json.JSONObject().put("path", "public/assets/hero.webp").put("content", "data:image/webp;base64,AA=="),
            result = com.adamstudio.workspace.harness.core.AgentToolResult(
                true,
                org.json.JSONObject().put("ok", true).put("path", "public/assets/hero.webp"),
            ),
        )
        assertFalse(webTracker.touchedRemotionInRun)
    }

    @Test
    fun editorialGuard_catchesFlatSpanAndHandlesLegacyEdlCleanly() {
        val flatEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip-flat',
                  segments: [
                    { id: 's1', sourcePath: 'clips/c1.mp4', trimBeforeSec: 0, durationSec: 30, transition: 'cut' }
                  ]
                }
              ]
            };
        """.trimIndent()
        val flatReport = ReanimateEditorialGuard.auditEdl(flatEdl)
        assertTrue("Flat 30s clip must surface flat_span advisory", flatReport.advisories.any { it.contains("rentang datar") })
        assertTrue("Flat clip score must be < 100", flatReport.score < 100)

        val legacyEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip-legacy',
                  segments: [
                    { id: 's1', sourcePath: 'clips/c1.mp4', trimBeforeSec: 0, durationSec: 10, transition: 'cut' }
                  ]
                }
              ]
            };
        """.trimIndent()
        val legacyReport = ReanimateEditorialGuard.auditEdl(legacyEdl)
        assertEquals(100, legacyReport.score)
        assertTrue(legacyReport.advisories.isEmpty())
    }

    @Test
    fun templateSyntax_nodeParsesAllModifiedRemotionTsFiles() {
        val nodeBin = findNodeBinary()
        org.junit.Assume.assumeNotNull("node binary required for TS syntax check", nodeBin)

        val ws = scaffoldRemotionWorkspace()
        val tmpDir = java.nio.file.Files.createTempDirectory("adam-ts-syntax-").toFile()
        try {
            listOf("src/remotion/director.ts", "src/remotion/edl.ts", "src/remotion/fonts.ts").forEach { rel ->
                val content = ws.files[rel]?.content.orEmpty()
                assertTrue("$rel must exist", content.isNotBlank())
                val outFile = java.io.File(tmpDir, rel.substringAfterLast('/'))
                outFile.writeText(content)
            }
            val checkScript = """
                import fs from 'node:fs';
                import { stripTypeScriptTypes } from 'node:module';
                import vm from 'node:vm';
                for (const name of ['director.ts', 'edl.ts', 'fonts.ts']) {
                  const raw = fs.readFileSync(name, 'utf8');
                  const js = stripTypeScriptTypes(raw, { mode: 'strip' });
                  new vm.SourceTextModule(js, { identifier: name });
                }
                console.log('TS_SYNTAX_OK');
            """.trimIndent()
            val proc = ProcessBuilder(nodeBin!!, "--experimental-vm-modules", "--input-type=module", "-e", checkScript)
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node TS syntax check failed (exit $exitCode):\n$output", 0, exitCode)
            assertTrue("Expected TS_SYNTAX_OK, got:\n$output", output.contains("TS_SYNTAX_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun findNodeBinary(): String? {
        return try {
            val proc = ProcessBuilder("sh", "-c", "command -v node").redirectErrorStream(true).start()
            val path = proc.inputStream.bufferedReader().readText().trim()
            if (proc.waitFor() == 0 && path.isNotBlank()) path else null
        } catch (_: Exception) {
            null
        }
    }
}
