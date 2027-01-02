package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.prompt.AgentSkillDomain
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReanimateAdaptiveFinalVerificationTest {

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

    private fun scaffoldRemotionWorkspace(): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Adaptive Free Will Final Test",
            port = 5173,
        )
        return ws
    }

    private fun findNodeBinary(): String? = try {
        val proc = ProcessBuilder("sh", "-c", "command -v node").redirectErrorStream(true).start()
        val path = proc.inputStream.bufferedReader().readText().trim()
        if (proc.waitFor() == 0 && path.isNotBlank()) path else null
    } catch (_: Exception) {
        null
    }

    @Test
    fun edlAndDirector_nodeExecutesCameraTimelineLegacyAndAdaptiveClips() {
        val nodeBin = findNodeBinary()
        assumeNotNull("node binary required for real EDL/Director execution", nodeBin)

        val ws = scaffoldRemotionWorkspace()
        val directorTs = ws.files["src/remotion/director.ts"]?.content.orEmpty()
        val edlTs = ws.files["src/remotion/edl.ts"]?.content.orEmpty()
        assertTrue(directorTs.isNotBlank() && edlTs.isNotBlank())

        val tmpDir = Files.createTempDirectory("adam-edl-final-").toFile()
        try {
            val patchedDirector = directorTs
                .replace(
                    "import { createTikTokStyleCaptions, type Caption, type TikTokPage } from '@remotion/captions';",
                    "function createTikTokStyleCaptions({ captions }) { return { pages: captions.length ? [{ startMs: captions[0].startMs, durationMs: Math.max(100, captions[captions.length - 1].endMs - captions[0].startMs), tokens: captions.map((c) => ({ text: c.text, fromMs: c.startMs, toMs: c.endMs })) }] : [] }; }",
                )
                .replace(
                    "import { fitText } from '@remotion/layout-utils';",
                    "function fitText({ withinWidth, text }) { return { fontSize: Math.max(12, Math.floor(withinWidth / Math.max(1, text.length * 0.55))) }; }",
                )
                .replace(
                    "import { makeTransform, rotate, scale, translate } from '@remotion/animation-utils';",
                    "const scale = (v) => 'scale(' + v + ')'; const translate = (x, y) => 'translate(' + x + 'px,' + y + 'px)'; const rotate = (d) => 'rotate(' + d + 'deg)'; const makeTransform = (arr) => arr.join(' ');",
                )
            val patchedEdl = edlTs
                .replace(
                    "import { noise2D } from '@remotion/noise';",
                    "function noise2D(seed, x, y) { return Math.sin(x * 1.7 + y * 2.3 + String(seed).length) * 0.5; }",
                )
                .replace(
                    "import { interpolate } from 'remotion';",
                    """
                    function interpolate(input, inputRange, outputRange, opts) {
                      const extL = opts?.extrapolateLeft ?? 'extend';
                      const extR = opts?.extrapolateRight ?? 'extend';
                      let v = input;
                      if (v <= inputRange[0]) {
                        if (extL === 'clamp') return outputRange[0];
                        const slope = (outputRange[1] - outputRange[0]) / (inputRange[1] - inputRange[0] || 1);
                        return outputRange[0] + (v - inputRange[0]) * slope;
                      }
                      const last = inputRange.length - 1;
                      if (v >= inputRange[last]) {
                        if (extR === 'clamp') return outputRange[last];
                        const slope = (outputRange[last] - outputRange[last - 1]) / (inputRange[last] - inputRange[last - 1] || 1);
                        return outputRange[last] + (v - inputRange[last]) * slope;
                      }
                      for (let i = 0; i < last; i += 1) {
                        if (v >= inputRange[i] && v <= inputRange[i + 1]) {
                          const t = (v - inputRange[i]) / (inputRange[i + 1] - inputRange[i] || 1);
                          return outputRange[i] + t * (outputRange[i + 1] - outputRange[i]);
                        }
                      }
                      return outputRange[0];
                    }
                    """.trimIndent(),
                )
                .replace("from './director';", "from './director.ts';")
                .replace("from './edl/edlAudio';", "from './edl/edlAudio.ts';")
                .replace("from './edl/edlKeyframes';", "from './edl/edlKeyframes.ts';")
            val finalPatchedDirector = patchedDirector
                .replace("from './director/directorPalette';", "from './director/directorPalette.ts';")
                .replace("from './director/directorArc';", "from './director/directorArc.ts';")

            listOf(
                "src/remotion/edl/edlAudio.ts" to "edl/edlAudio.ts",
                "src/remotion/edl/edlKeyframes.ts" to "edl/edlKeyframes.ts",
                "src/remotion/director/directorPalette.ts" to "director/directorPalette.ts",
                "src/remotion/director/directorArc.ts" to "director/directorArc.ts",
            ).forEach { (wsRel, outRel) ->
                val outFile = File(tmpDir, outRel)
                outFile.parentFile?.mkdirs()
                outFile.writeText(ws.files.getValue(wsRel).content)
            }
            File(tmpDir, "director.ts").writeText(finalPatchedDirector)
            File(tmpDir, "edl.ts").writeText(patchedEdl)
            val runner = File(tmpDir, "run.mjs")
            runner.writeText(
                """
                import assert from 'node:assert/strict';
                import {
                  buildCaptionPages,
                  getActiveCaptionPage,
                  resolveAdaptiveMotionTimeline,
                } from './director.ts';
                import {
                  DEFAULT_EDL,
                  getActiveEdlClip,
                  getEdlSegmentTimeline,
                  computeEdlCameraState,
                  resolveEdlCaptionTimeMs,
                  resolveCutawayEnvelope,
                } from './edl.ts';

                // 1. DEFAULT_EDL starts empty & safe
                assert.equal(getActiveEdlClip(DEFAULT_EDL, undefined), null);

                // 2. Legacy clip JSON without any Adaptive Free Will fields still runs cleanly
                const legacyEdl = {
                  clips: [
                    {
                      id: 'legacy-1',
                      title: 'Legacy Clip',
                      aspect: '9:16',
                      layoutMode: 'standard',
                      genreProfile: 'education',
                      segments: [
                        { id: 's1', sourcePath: 'clips/raw.mp4', trimBeforeSec: 0, durationSec: 12, transition: 'cut' },
                      ],
                      captions: [
                        { text: 'Halo', startMs: 0, endMs: 400 },
                        { text: 'Dunia', startMs: 420, endMs: 900 },
                      ],
                    },
                  ],
                };
                const legacyClip = getActiveEdlClip(legacyEdl, 'legacy-1');
                assert.ok(legacyClip, 'legacy clip must resolve');
                const legacyTimeline = getEdlSegmentTimeline(legacyClip, 30);
                assert.equal(legacyTimeline.length, 1);
                const legacyCamStart = computeEdlCameraState(legacyClip, 0, 30, 360, 1080);
                const legacyCamEnd = computeEdlCameraState(legacyClip, 360, 30, 360, 1080);
                assert.ok(legacyCamEnd.scale >= legacyCamStart.scale);
                assert.ok(Math.abs(legacyCamEnd.scale - 1.05) < 0.03, 'expected base education push end ~1.05, got ' + legacyCamEnd.scale);
                assert.equal(resolveEdlCaptionTimeMs(legacyTimeline, 15, 30, legacyClip.captionTimebase), 500);

                // 3. Adaptive Free Will clip with directorOverride, paper theme, visual-metaphor, ui-mockup & depth-poster
                const adaptiveEdl = {
                  clips: [
                    {
                      id: 'adaptive-1',
                      title: 'Editorial Poster',
                      aspect: '9:16',
                      layoutMode: 'social',
                      genreProfile: 'education',
                      surfaceTheme: 'paper',
                      directorOverride: {
                        captionStyle: 'poster-editorial',
                        backdropStyle: 'paper-grain',
                        surfaceTheme: 'paper',
                        cameraPushStart: 1.0,
                        cameraPushEnd: 1.18,
                        punchInScale: 1.26,
                        transitionFrames: 14,
                        recommendedLocalSfx: ['audio/sfx-camera-shutter.wav', 'audio/sfx-sub-impact.wav'],
                      },
                      segments: [
                        { id: 's1', sourcePath: 'clips/raw.mp4', trimBeforeSec: 0, durationSec: 20, transition: 'cut' },
                      ],
                      kineticTitles: [
                        {
                          id: 't1',
                          layout: 'depth-poster',
                          primaryText: 'DISIPLIN',
                          secondaryText: 'yang tenang',
                          fromSec: 1,
                          durationSec: 3,
                          backdropShape: 'circle',
                          secondaryItalicSerif: true,
                        },
                      ],
                      cutaways: [
                        {
                          id: 'cw-meta',
                          kind: 'visual-metaphor',
                          fromSec: 4,
                          durationSec: 4,
                          imagePath: 'assets/broll_chess.webp',
                          treatment: 'mono-accent',
                          fallbackGraphic: 'chess',
                          steppedFps: 12,
                        },
                        {
                          id: 'cw-ui',
                          kind: 'ui-mockup',
                          fromSec: 12,
                          durationSec: 4,
                          uiVariant: 'prompt-box',
                          uiPromptText: 'Edit seperti poster editorial',
                          uiStatusText: 'READY',
                        },
                      ],
                      captions: [
                        { text: 'Fokus', startMs: 0, endMs: 500 },
                        { text: 'sekarang', startMs: 520, endMs: 1100 },
                      ],
                    },
                  ],
                };
                const adaptiveClip = getActiveEdlClip(adaptiveEdl, 'adaptive-1');
                const adaptiveCamEnd = computeEdlCameraState(adaptiveClip, 600, 30, 600, 1080);
                assert.ok(adaptiveCamEnd.scale > 1.12, 'directorOverride cameraPushEnd 1.18 must raise camera scale over base 1.05, got ' + adaptiveCamEnd.scale);

                const cwEnv = resolveCutawayEnvelope(adaptiveClip.cutaways[0], 60, 120, 30);
                assert.ok(cwEnv.opacity > 0.9, 'mid cutaway envelope should be visible');

                const motionTimeline = resolveAdaptiveMotionTimeline({
                  totalFrames: 300,
                  fps: 30,
                  genre: 'education',
                  override: adaptiveClip.directorOverride,
                });
                assert.equal(motionTimeline.transitionFrames, 14);
                assert.equal(motionTimeline.sfxCues[0].src, 'audio/sfx-camera-shutter.wav');
                assert.equal(motionTimeline.sfxCues[1].src, 'audio/sfx-sub-impact.wav');

                const pages = buildCaptionPages(adaptiveClip.captions, 'education', adaptiveClip.directorOverride);
                assert.equal(pages.length, 1);
                const activePage = getActiveCaptionPage(pages, 15, 30);
                assert.ok(activePage && activePage.tokens.length === 2);

                console.log('EDL_AND_DIRECTOR_FINAL_OK');
                """.trimIndent(),
            )

            val proc = ProcessBuilder(nodeBin!!, runner.absolutePath)
                .directory(tmpDir)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node EDL/Director execution failed (exit $exitCode):\n$output", 0, exitCode)
            assertTrue("Missing EDL_AND_DIRECTOR_FINAL_OK marker:\n$output", output.contains("EDL_AND_DIRECTOR_FINAL_OK"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun reanimateWriteFiles_unlocksRemotionAndPublicAssetsWhileProtectingPlayerShell() = runBlocking {
        var ws = scaffoldRemotionWorkspace()
        val runtime = testRuntime()
        val settings = AppSettings(demoMode = true)

        // 1. Writing src/remotion/*, custom cutaways/overlays, and public/assets/* MUST succeed without override
        val unlockedArgs = JSONObject().put(
            "files",
            JSONArray()
                .put(JSONObject().put("path", "src/remotion/cutaways/CustomCutaway.tsx").put("content", "export const CustomCutaway = () => null;"))
                .put(JSONObject().put("path", "src/remotion/overlays/CustomOverlay.tsx").put("content", "export const CustomOverlay = () => null;"))
                .put(JSONObject().put("path", "public/assets/frame_01.jpg").put("content", "data:image/jpeg;base64,AA==")),
        )
        val unlockedRes = HarnessToolRegistry.executeTool(
            name = "workspace_write_files",
            args = unlockedArgs,
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = ws,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = settings,
                builderMode = BuilderMode.REANIMATE,
                allowReanimateShellOverride = false,
                deferVmSync = true,
                onWorkspaceUpdate = { ws = it },
                onClarification = {},
                onPlan = {},
                onStatus = {},
            ),
        )
        assertTrue("Expected unlocked Reanimate writes to succeed: ${unlockedRes.json}", unlockedRes.ok)
        assertTrue(ws.files.containsKey("src/remotion/cutaways/CustomCutaway.tsx"))
        assertTrue(ws.files.containsKey("src/remotion/overlays/CustomOverlay.tsx"))
        assertTrue(ws.files.containsKey("public/assets/frame_01.jpg"))

        // 2. Writing locked player shell file src/App.tsx MUST be blocked when allowReanimateShellOverride=false
        val lockedArgs = JSONObject().put(
            "files",
            JSONArray().put(JSONObject().put("path", "src/App.tsx").put("content", "export default function App() { return null; }")),
        )
        val lockedRes = HarnessToolRegistry.executeTool(
            name = "workspace_write_files",
            args = lockedArgs,
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = ws,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = settings,
                builderMode = BuilderMode.REANIMATE,
                allowReanimateShellOverride = false,
                deferVmSync = true,
                onWorkspaceUpdate = { ws = it },
                onClarification = {},
                onPlan = {},
                onStatus = {},
            ),
        )
        assertFalse("Locked shell file must be blocked by default", lockedRes.ok)
        assertTrue(lockedRes.json.optBoolean("lockedShellBlocked", false))
        assertTrue(lockedRes.json.optJSONArray("blockedPaths")?.toString()?.contains("src/app.tsx", ignoreCase = true) == true)

        // 3. Explicit override MUST unlock src/App.tsx cleanly
        val overrideRes = HarnessToolRegistry.executeTool(
            name = "workspace_write_files",
            args = lockedArgs,
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = ws,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = settings,
                builderMode = BuilderMode.REANIMATE,
                allowReanimateShellOverride = true,
                deferVmSync = true,
                onWorkspaceUpdate = { ws = it },
                onClarification = {},
                onPlan = {},
                onStatus = {},
            ),
        )
        assertTrue("Expected shell write to succeed with allowReanimateShellOverride=true", overrideRes.ok)
    }

    @Test
    fun generateWebAsset_rasterFailureReportsHonestlyWithoutWritingPlaceholder() = runBlocking {
        val initialWs = scaffoldRemotionWorkspace()
        var currentWs = initialWs
        val runtime = testRuntime()

        // Case 1: Demo Mode
        val demoRes = HarnessToolRegistry.executeTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "illustration")
                .put("format", "raster")
                .put("targetPath", "public/assets/broll_chess.webp")
                .put("prompt", "minimalist black chess king on cream paper"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = currentWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(demoMode = true, apiKey = "AIzaTest"),
                builderMode = BuilderMode.REANIMATE,
                deferVmSync = true,
                onWorkspaceUpdate = { currentWs = it },
                onClarification = {},
                onPlan = {},
                onStatus = {},
            ),
        )
        assertFalse(demoRes.ok)
        assertFalse(demoRes.json.optBoolean("fallbackUsed", true))
        assertTrue(demoRes.json.optString("error").contains("Demo Mode", ignoreCase = true))
        assertFalse("Must NOT write fake placeholder on failure", currentWs.files.containsKey("public/assets/broll_chess.webp"))

        // Case 2: Missing API key (non-demo)
        val noKeyRes = HarnessToolRegistry.executeTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "illustration")
                .put("format", "raster")
                .put("targetPath", "public/assets/broll_coins.webp")
                .put("prompt", "gold coins editorial still life"),
            ctx = HarnessToolContext(
                runtime = runtime,
                workspace = currentWs,
                githubProject = null,
                attachmentFiles = emptyMap(),
                settings = AppSettings(demoMode = false, apiKey = ""),
                builderMode = BuilderMode.REANIMATE,
                deferVmSync = true,
                onWorkspaceUpdate = { currentWs = it },
                onClarification = {},
                onPlan = {},
                onStatus = {},
            ),
        )
        assertFalse(noKeyRes.ok)
        assertFalse(noKeyRes.json.optBoolean("fallbackUsed", true))
        assertTrue(noKeyRes.json.optString("error").contains("API Key", ignoreCase = true))
        assertFalse("Must NOT write fake placeholder on missing key", currentWs.files.containsKey("public/assets/broll_coins.webp"))
    }

    @Test
    fun computeActiveDeclarations_exposesFullAdaptiveFreeWillToolkitInReanimate() {
        val ws = scaffoldRemotionWorkspace()
        val prompt = "Edit video tentang REST API server dan database PostgreSQL biar estetik dan mengalir"
        val routing = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = prompt,
            workspace = ws,
            githubProject = null,
        )
        assertFalse(
            "BACKEND_SECURITY must never activate in Mode Reanimate",
            AgentSkillDomain.BACKEND_SECURITY in routing.activeDomains,
        )
        val isPureBackendTask = AgentSkillDomain.BACKEND_SECURITY in routing.activeDomains &&
            AgentSkillDomain.UI_DESIGN !in routing.activeDomains

        val decls = GeminiSystemPrompts.computeActiveDeclarations(
            wsNow = ws,
            isEmergent = BuilderMode.REANIMATE.usesEmergentHarness,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = isPureBackendTask,
            latestUserPrompt = prompt,
            isReanimate = true,
            allowReanimateShellOverride = false,
            touchedNonRemotionWebUi = false,
        )
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()

        listOf(
            "generate_web_asset",
            "generate_remotion_audio",
            "workspace_write_files",
            "workspace_patch_files",
            "sandbox_video_clipper",
        ).forEach { tool ->
            assertTrue("Expected '$tool' to be exposed in Reanimate declarations, got: $names", tool in names)
        }
        assertFalse("sandbox_capture_screenshot must stay gated until non-Remotion web UI is touched", "sandbox_capture_screenshot" in names)
        assertFalse("sandbox_e2e_verify must stay gated until non-Remotion web UI is touched", "sandbox_e2e_verify" in names)
    }

    @Test
    fun verifyWorkspaceProject_passesWithVisualMetaphorAndUiMockupEdlClips() {
        var ws = scaffoldRemotionWorkspace()
        ws = WorkspaceEngine.upsertWorkspaceFile(
            ws,
            "public/assets/broll_chess.webp",
            "data:image/webp;base64,UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAAAfQ//73v/+BiOh/AAA=",
        )
        val edlContent = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip-final',
                  title: 'Final Adaptive Clip',
                  aspect: '9:16',
                  layoutMode: 'social',
                  genreProfile: 'cinematic',
                  surfaceTheme: 'paper',
                  directorOverride: {
                    captionStyle: 'poster-editorial',
                    backdropStyle: 'paper-grain',
                    surfaceTheme: 'paper',
                  },
                  segments: [
                    { id: 's1', sourcePath: 'clips/c1.mp4', trimBeforeSec: 0, durationSec: 36, transition: 'cut' }
                  ],
                  kineticTitles: [
                    {
                      id: 'kt1',
                      layout: 'depth-poster',
                      primaryText: 'STRATEGI',
                      secondaryText: 'bukan kebetulan',
                      fromSec: 1,
                      durationSec: 3,
                      backdropShape: 'circle',
                      secondaryItalicSerif: true,
                    }
                  ],
                  cutaways: [
                    { id: 'cw1', kind: 'visual-metaphor', fromSec: 8, durationSec: 4, imagePath: 'assets/broll_chess.webp', treatment: 'mono-accent', steppedFps: 12 },
                    { id: 'cw2', kind: 'visual-metaphor', fromSec: 18, durationSec: 4, fallbackGraphic: 'chess', treatment: 'paper-frame' },
                    { id: 'cw3', kind: 'ui-mockup', fromSec: 27, durationSec: 4, uiVariant: 'poll', title: 'Pilih Strategi' },
                  ]
                }
              ]
            };
        """.trimIndent()
        ws = WorkspaceEngine.upsertWorkspaceFile(ws, "src/remotion/edl.ts", edlContent)

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Expected strictSolidRemotion verify ok, got: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings, got: $warnings", warnings.isEmpty())

        val audit = ReanimateEditorialGuard.auditWorkspace(ws.files)
        assertEquals("Expected editorial score 100, advisories: ${audit.advisories}", 100, audit.score)
        assertTrue(audit.advisories.isEmpty())
    }
}
