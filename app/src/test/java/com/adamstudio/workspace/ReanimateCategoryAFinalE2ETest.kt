package com.adamstudio.workspace

import com.adamstudio.workspace.domain.WorkspaceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * End-to-end verification tests for all 4 Category A fixes:
 * 1. Contrast & adaptive strokes on light/paper surfaceThemes across MainVideo, scenes, ClipCompositor, and MotionCutaways
 * 2. EDL caption activeColor precedence (directorOverride.captionHighlightHex -> secondaryHex -> profile default)
 * 3. Single-scale stat cutaway when surfaceStyle === 'liquid-glass'
 * 4. Cross-layer contract parity between REANIMATE_AGENT_HARNESS.md and real Kotlin/TS source files
 */
class ReanimateCategoryAFinalE2ETest {

    private fun scaffoldRemotionFiles(): Map<String, String> {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Category A Final Test",
            port = 5173,
        )
        return ws.files.mapValues { (_, f) -> f.content }
    }

    private fun repoFile(relPath: String): File {
        val direct = File(relPath)
        if (direct.isFile) return direct
        val parent = File("../$relPath")
        assertTrue("Repository file not found: $relPath", parent.isFile)
        return parent
    }

    private fun findNodeBinary(): String? {
        for (candidate in listOf("node", "/usr/local/bin/node", "/usr/bin/node")) {
            try {
                val proc = ProcessBuilder(candidate, "--version").redirectErrorStream(true).start()
                proc.inputStream.readBytes()
                if (proc.waitFor() == 0) return candidate
            } catch (_: Exception) {
                // continue
            }
        }
        return null
    }

    private fun runNodeDirectorHarness(directorTs: String, runnerJs: String): String {
        val nodeBin = findNodeBinary()
        assumeNotNull("node 22+ required to execute emitted director.ts", nodeBin)
        val tmpDir = Files.createTempDirectory("adam-cat-a-final-").toFile()
        try {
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
            val scaffolded = scaffoldRemotionFiles()
            listOf(
                "src/remotion/director/directorPalette.ts" to "director/directorPalette.ts",
                "src/remotion/director/directorArc.ts" to "director/directorArc.ts",
            ).forEach { (wsRel, outRel) ->
                val outFile = File(tmpDir, outRel)
                outFile.parentFile?.mkdirs()
                outFile.writeText(scaffolded.getValue(wsRel), StandardCharsets.UTF_8)
            }
            File(tmpDir, "director.ts").writeText(patched, StandardCharsets.UTF_8)
            val runner = File(tmpDir, "run.mjs")
            runner.writeText(runnerJs, StandardCharsets.UTF_8)
            val proc = ProcessBuilder(nodeBin!!, runner.absolutePath)
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            assertEquals("Node harness failed (exit $code):\n$out", 0, code)
            return out
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun surfacePaletteAndContrast_executedInNodeAgainstRealDirectorTs_passesWcagAcrossAllThemes() {
        val files = scaffoldRemotionFiles()
        val directorTs = files.getValue("src/remotion/director.ts")

        val out = runNodeDirectorHarness(
            directorTs,
            """
            import assert from 'node:assert/strict';
            import {
              DIRECTOR_PROFILES,
              getReadableTextColor,
              resolveEffectiveDirectorProfile,
              resolveSurfacePalette,
            } from './director.ts';

            const parseColor = (str, fallbackBg = [0, 0, 0]) => {
              const s = str.trim();
              if (s.startsWith('#')) {
                const h = s.slice(1);
                const f = h.length === 3 ? h[0]+h[0]+h[1]+h[1]+h[2]+h[2] : h;
                return [parseInt(f.slice(0,2),16), parseInt(f.slice(2,4),16), parseInt(f.slice(4,6),16)];
              }
              const m = s.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([0-9.]+))?\)/);
              assert.ok(m, 'Unparseable color: ' + str);
              const r = Number(m[1]), g = Number(m[2]), b = Number(m[3]);
              const a = m[4] === undefined ? 1 : Number(m[4]);
              return [
                Math.round(r * a + fallbackBg[0] * (1 - a)),
                Math.round(g * a + fallbackBg[1] * (1 - a)),
                Math.round(b * a + fallbackBg[2] * (1 - a)),
              ];
            };
            const relLum = ([r, g, b]) => {
              const ch = (v) => {
                const n = v / 255;
                return n <= 0.03928 ? n / 12.92 : Math.pow((n + 0.055) / 1.055, 2.4);
              };
              return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b);
            };
            const ratio = (c1, c2) => {
              const l1 = relLum(c1), l2 = relLum(c2);
              return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
            };

            const themes = ['dark', 'light', 'warm', 'editorial-ink', 'paper', 'noir-spotlight'];
            const genres = Object.keys(DIRECTOR_PROFILES);

            for (const theme of themes) {
              for (const genre of genres) {
                const p = resolveSurfacePalette(theme, genre);
                const bg = parseColor(p.backdropBg);
                const card = parseColor(p.cardBg, bg);
                const primary = parseColor(p.textPrimary, bg);
                const muted = parseColor(p.textMuted, bg);
                assert.ok(
                  ratio(primary, bg) >= 4.5,
                  theme + '/' + genre + ' textPrimary vs backdropBg too low: ' + ratio(primary, bg).toFixed(2),
                );
                assert.ok(
                  ratio(primary, card) >= 4.5,
                  theme + '/' + genre + ' textPrimary vs cardBg (HUD/Showcase) too low: ' + ratio(primary, card).toFixed(2),
                );
                assert.ok(
                  ratio(muted, card) >= 4.0,
                  theme + '/' + genre + ' textMuted vs cardBg (HUD timecode) too low: ' + ratio(muted, card).toFixed(2),
                );
                assert.ok(
                  ratio(muted, bg) >= 4.0,
                  theme + '/' + genre + ' textMuted vs backdropBg (HookScene subtitle) too low: ' + ratio(muted, bg).toFixed(2),
                );

                // Caption stroke outline must invert cleanly against textPrimary
                const stroke = getReadableTextColor(p.textPrimary, '#000000', '#ffffff');
                assert.ok(
                  ratio(parseColor(p.textPrimary), parseColor(stroke)) >= 7.0,
                  theme + ' stroke contrast too low: ' + p.textPrimary + ' vs ' + stroke,
                );
              }
            }

            // directorOverride.surfaceTheme must propagate through resolveEffectiveDirectorProfile -> resolveSurfacePalette
            const overridden = resolveEffectiveDirectorProfile('education', { surfaceTheme: 'paper' });
            const resolvedOverridePalette = resolveSurfacePalette(overridden.defaultSurfaceTheme, 'education');
            assert.equal(resolvedOverridePalette.mode, 'paper');
            assert.equal(resolvedOverridePalette.isLight, true);
            assert.equal(resolvedOverridePalette.textPrimary, '#0a0a0a');

            // CtaScene pill (bold large text): must pass >= 4.0 AND pick the higher-contrast option
            for (const accent of ['#0a0a0a', '#1e3a8a', '#6366f1', '#facc15', '#e2e8f0', '#f4f1ea']) {
              const fg = getReadableTextColor(accent);
              const alt = fg === '#f8fafc' ? '#090d16' : '#f8fafc';
              const chosenRatio = ratio(parseColor(accent), parseColor(fg));
              const altRatio = ratio(parseColor(accent), parseColor(alt));
              assert.ok(
                chosenRatio >= 4.0,
                'CTA pill contrast failed for ' + accent + ' -> ' + fg + ' (' + chosenRatio.toFixed(2) + ')',
              );
              assert.ok(
                chosenRatio >= altRatio - 0.15,
                'CTA pill picked lower contrast for ' + accent + ': ' + fg + ' (' + chosenRatio.toFixed(2) + ') < ' + alt + ' (' + altRatio.toFixed(2) + ')',
              );
            }

            console.log('CONTRAST_OK');
            """.trimIndent(),
        )
        assertTrue("Expected CONTRAST_OK, got:\n$out", out.contains("CONTRAST_OK"))
    }

    @Test
    fun edlCaptionActiveColorAndOutlines_executedFromRealClipCompositorLines_inNode() {
        val files = scaffoldRemotionFiles()
        val directorTs = files.getValue("src/remotion/director.ts")
        val comp = files.getValue("src/remotion/ClipCompositor.tsx")

        // Extract exact lines from emitted ClipCompositor.tsx so we execute real production expressions
        val activeColorSnippet = comp.lineSequence()
            .filter {
                it.trimStart().startsWith("const explicitCaptionHighlight =") ||
                    it.trimStart().startsWith("const activeColor =")
            }
            .joinToString("\n")
        assertTrue("Missing activeColor snippet in ClipCompositor.tsx", activeColorSnippet.lines().size == 2)

        val tokenColorStart = comp.indexOf("const tokenColor = eduPillHighlight")
        val strokeEnd = comp.indexOf("return (", tokenColorStart)
        assertTrue("Missing tokenColor/strokeHex block in ClipCompositor.tsx", tokenColorStart > 0 && strokeEnd > tokenColorStart)
        val tokenBlock = comp.substring(tokenColorStart, strokeEnd)

        val out = runNodeDirectorHarness(
            directorTs,
            """
            import assert from 'node:assert/strict';
            import { DIRECTOR_PROFILES, getReadableTextColor, resolveSurfacePalette } from './director.ts';

            const evalCaption = ({ genre, surfaceTheme, effectiveDirectorOverride, secondaryHex, capStyle, isActive }) => {
              const profile = DIRECTOR_PROFILES[genre];
              const surfacePalette = resolveSurfacePalette(surfaceTheme, genre);
              const eduPillHighlight = capStyle === 'edu-pill' && isActive;
              $activeColorSnippet
              $tokenBlock
              return { activeColor, tokenColor, strokeHex };
            };

            // 1. All 4 base genres must honor secondaryHex when directorOverride.captionHighlightHex is unset
            for (const genre of ['education', 'meme', 'podcast', 'cinematic']) {
              const res = evalCaption({
                genre,
                surfaceTheme: 'paper',
                effectiveDirectorOverride: undefined,
                secondaryHex: '#ec4899',
                capStyle: 'podcast-highlight',
                isActive: true,
              });
              assert.equal(res.activeColor, '#ec4899', genre + ' shadowed secondaryHex with ' + res.activeColor);
            }

            // 2. Explicit override wins over secondaryHex; whitespace override falls through to secondaryHex
            assert.equal(
              evalCaption({
                genre: 'cinematic',
                surfaceTheme: 'dark',
                effectiveDirectorOverride: { captionHighlightHex: '  #22c55e  ' },
                secondaryHex: '#ec4899',
                capStyle: 'cinematic-minimal',
                isActive: true,
              }).activeColor,
              '#22c55e',
            );
            assert.equal(
              evalCaption({
                genre: 'cinematic',
                surfaceTheme: 'dark',
                effectiveDirectorOverride: { captionHighlightHex: '   ' },
                secondaryHex: '#0a0a0a',
                capStyle: 'cinematic-minimal',
                isActive: true,
              }).activeColor,
              '#0a0a0a',
            );

            // 3. Empty/missing secondaryHex falls back cleanly to profile.captionHighlightHex
            assert.equal(
              evalCaption({
                genre: 'meme',
                surfaceTheme: 'dark',
                effectiveDirectorOverride: undefined,
                secondaryHex: '  ',
                capStyle: 'meme-pop',
                isActive: true,
              }).activeColor,
              '#facc15',
            );

            // 4. edu-pill text stays readable on both dark and bright secondaryHex
            assert.equal(
              evalCaption({
                genre: 'education',
                surfaceTheme: 'paper',
                effectiveDirectorOverride: undefined,
                secondaryHex: '#0a0a0a',
                capStyle: 'edu-pill',
                isActive: true,
              }).tokenColor,
              '#f8fafc',
            );
            assert.equal(
              evalCaption({
                genre: 'education',
                surfaceTheme: 'dark',
                effectiveDirectorOverride: undefined,
                secondaryHex: '#facc15',
                capStyle: 'edu-pill',
                isActive: true,
              }).tokenColor,
              '#05070d',
            );

            // 5. meme-pop on paper theme: dark inactive word gets white outline; bright active word gets black outline
            const paperInactive = evalCaption({
              genre: 'meme',
              surfaceTheme: 'paper',
              effectiveDirectorOverride: undefined,
              secondaryHex: '#facc15',
              capStyle: 'meme-pop',
              isActive: false,
            });
            assert.equal(paperInactive.tokenColor, '#0a0a0a');
            assert.equal(paperInactive.strokeHex, '#ffffff');

            const paperBrightActive = evalCaption({
              genre: 'meme',
              surfaceTheme: 'paper',
              effectiveDirectorOverride: undefined,
              secondaryHex: '#facc15',
              capStyle: 'meme-pop',
              isActive: true,
            });
            assert.equal(paperBrightActive.tokenColor, '#facc15');
            assert.equal(paperBrightActive.strokeHex, '#000000');

            console.log('CAPTION_COLOR_OK');
            """.trimIndent(),
        )
        assertTrue("Expected CAPTION_COLOR_OK, got:\n$out", out.contains("CAPTION_COLOR_OK"))
    }

    @Test
    fun statCutawayLiquidGlass_executedFromRealMotionCutawaysExpressions_scalesExactlyOnce() {
        val files = scaffoldRemotionFiles()
        val cutaways = files.getValue("src/remotion/MotionCutaways.tsx")
        val statStart = cutaways.indexOf("if (scene.kind === 'stat')")
        assertTrue("stat cutaway branch missing", statStart > 0)
        val statBlock = cutaways.substring(statStart, cutaways.indexOf("if (scene.kind === 'compare')", statStart))

        val innerTransformLine = statBlock.lineSequence()
            .firstOrNull { it.trimStart().startsWith("transform: isGlass ?") }
            ?.trim()
            ?.removeSuffix(",")
            ?.removePrefix("transform: ")
            ?: error("Missing inner stat transform expression in:\n$statBlock")
        val outerTransformLine = statBlock.lineSequence()
            .firstOrNull { it.trimStart().startsWith("transform: `scale(") }
            ?.trim()
            ?.removeSuffix(",")
            ?.removePrefix("transform: ")
            ?: error("Missing outer glass stat transform expression in:\n$statBlock")

        val nodeBin = findNodeBinary()
        assumeNotNull("node binary required", nodeBin)
        val js = """
            const assert = require('node:assert/strict');
            const parseScale = (t) => {
              if (t === undefined) return 1;
              const m = String(t).match(/scale\(([0-9.]+)\)/);
              assert.ok(m, 'Unexpected transform: ' + t);
              return Number(m[1]);
            };
            const interpolate = (v, inp, out) => out[0] + (out[1] - out[0]) * ((v - inp[0]) / (inp[1] - inp[0]));
            for (const enter of [0, 0.25, 0.5, 0.75, 1]) {
              const statScale = interpolate(enter, [0, 1], [0.76, 1]);
              for (const isGlass of [true, false]) {
                const innerT = $innerTransformLine;
                const outerT = isGlass ? $outerTransformLine : undefined;
                const effective = parseScale(outerT) * parseScale(innerT);
                assert.ok(
                  Math.abs(effective - statScale) < 0.002,
                  'isGlass=' + isGlass + ' enter=' + enter + ' effective=' + effective + ' expected=' + statScale,
                );
                if (isGlass) {
                  assert.equal(innerT, undefined, 'inner stat must not double-scale inside liquid-glass container');
                }
              }
            }
            console.log('STAT_SCALE_OK');
        """.trimIndent()
        val proc = ProcessBuilder(nodeBin!!, "-e", js).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals("stat scale test failed:\n$out", 0, proc.waitFor())
        assertTrue(out.contains("STAT_SCALE_OK"))
    }

    @Test
    fun reanimateHarnessDoc_matchesRealOpsViteConfigGuardAndClipperActions() {
        val doc = repoFile("REANIMATE_AGENT_HARNESS.md").readText(StandardCharsets.UTF_8)
        val ops = repoFile("app/src/main/java/com/adamstudio/workspace/data/remote/DaytonaRemotionOps.kt").readText(StandardCharsets.UTF_8)
        val vite = repoFile("app/src/main/resources/templates/remotion/vite.config.ts.tpl").readText(StandardCharsets.UTF_8)
        val verifyTools = repoFile("app/src/main/java/com/adamstudio/workspace/harness/tools/WorkspaceVerifyAndReviewTools.kt").readText(StandardCharsets.UTF_8)
        val clipperTools = repoFile("app/src/main/java/com/adamstudio/workspace/harness/tools/VideoClipperTools.kt").readText(StandardCharsets.UTF_8)

        // 1. Chunked H.264 audio muxing parity across doc + DaytonaRemotionOps.kt + vite.config.ts.tpl
        assertTrue(ops.contains("ALL_CHUNKS_HAVE_AUDIO=\"1\"") || ops.contains("ALL_CHUNKS_HAVE_AUDIO=1"))
        assertTrue(ops.contains("-c:v copy -c:a aac -b:a 192k"))
        assertTrue(ops.contains("audio.m4a"))
        assertTrue(vite.contains("allHaveAudio"))
        assertTrue(vite.contains("'aac'") && vite.contains("'192k'"))
        assertTrue(vite.contains("audio.m4a"))
        assertTrue(doc.contains("ALL_CHUNKS_HAVE_AUDIO=1") && doc.contains("allHaveAudio === true"))
        assertTrue(doc.contains("-c:v copy -c:a aac -b:a 192k") && doc.contains("audio.m4a"))
        assertFalse(doc.contains("selalu memprioritaskan satu pass audio kontinu (`audio.m4a`)"))

        // 2. Solid-first default parity with WorkspaceVerifyAndReviewTools.kt
        assertTrue(verifyTools.contains("strictSolidRemotion = ctx.builderMode == BuilderMode.REANIMATE && !allowMultiStopGradients"))
        assertTrue(doc.contains("Solid-First"))
        assertFalse(doc.contains("Maksimal 2 warna gradasi"))

        // 3. Every real sandbox_video_clipper action in VideoClipperTools.kt is documented in REANIMATE_AGENT_HARNESS.md
        val expectedActions = listOf(
            "list_attachments",
            "upload_attachment",
            "list_vm_media",
            "probe",
            "detect_scenes",
            "analyze_audio_beats",
            "track_faces",
            "precomposite_grid",
            "isolate_subject",
            "transcribe",
            "cut_clip",
        )
        expectedActions.forEach { action ->
            assertTrue("Action '$action' missing in VideoClipperTools.kt", clipperTools.contains("\"$action\""))
            assertTrue("Action '$action' missing in REANIMATE_AGENT_HARNESS.md", doc.contains("`$action`"))
        }
    }

    @Test
    fun editedRemotionTemplates_haveNoLeftoverPlaceholdersAndCleanSceneWiring() {
        val files = scaffoldRemotionFiles()
        val editedPaths = listOf(
            "src/remotion/MainVideo.tsx",
            "src/remotion/scenes/HookScene.tsx",
            "src/remotion/scenes/ShowcaseScene.tsx",
            "src/remotion/scenes/CtaScene.tsx",
            "src/remotion/ClipCompositor.tsx",
            "src/remotion/MotionCutaways.tsx",
        )
        val placeholderRegex = Regex("\\{\\{[A-Z0-9_]+}}")
        editedPaths.forEach { path ->
            val content = files.getValue(path)
            assertTrue("$path should not be blank", content.isNotBlank())
            assertFalse(
                "$path contains unresolved template placeholder: ${placeholderRegex.find(content)?.value}",
                placeholderRegex.containsMatchIn(content),
            )
            // Basic brace parity guard against accidental syntax truncation during edits
            val openBraces = content.count { it == '{' }
            val closeBraces = content.count { it == '}' }
            assertEquals("$path brace count mismatch ({=$openBraces, }=$closeBraces)", openBraces, closeBraces)
        }

        // Verify scenes & MotionMainVideo stay wired with surfaceTheme forwarding
        val mainVideo = files.getValue("src/remotion/MainVideo.tsx")
        assertTrue(mainVideo.contains("<HookScene {...props} surfaceTheme={surfacePalette.mode} />"))
        assertTrue(mainVideo.contains("<ShowcaseScene {...props} surfaceTheme={surfacePalette.mode} />"))
        assertTrue(mainVideo.contains("<CtaScene {...props} surfaceTheme={surfacePalette.mode} />"))
        // Verify MotionCutaways defines isLightTheme in the same scope as steps SVG connector
        val cutaways = files.getValue("src/remotion/MotionCutaways.tsx")
        val defIdx = cutaways.indexOf("const isLightTheme = Boolean(surfacePalette?.isLight);")
        val stepsIdx = cutaways.indexOf("stroke={isLightTheme ? 'rgba(15,23,42,0.16)' : 'rgba(255,255,255,0.16)'}")
        assertTrue("isLightTheme must be declared before steps SVG connector", defIdx in 1 until stepsIdx)
    }
}
