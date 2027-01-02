package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildAudioBeatAnalysisScript
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.parseAudioBeatAnalysisOutput
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import okhttp3.OkHttpClient
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.io.path.createTempDirectory
import java.util.Base64

class ReanimateFullyAdaptiveTest {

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

    @Test
    fun audioBeatAnalysisScriptAndParserHandleHappyAndErrorPaths() {
        val script = buildAudioBeatAnalysisScript(
            remotePathB64 = b64("/home/user/public/clips/clip_01.mp4"),
            startSec = 1.0,
            endSec = 12.5,
            maxBeats = 9999, // clamped to 600
            maxPeaks = 1,    // clamped to 4
            rmsBucketCount = 2, // clamped to 8
        )
        assertTrue(script.contains("VISION_PY"))
        assertTrue(script.contains("import numpy"))
        assertTrue(script.contains("ADAM_BEAT_START='1.000'"))
        assertTrue(script.contains("ADAM_BEAT_END='12.500'"))
        assertTrue(script.contains("ADAM_BEAT_MAX_BEATS='600'"))
        assertTrue(script.contains("ADAM_BEAT_MAX_PEAKS='4'"))
        assertTrue(script.contains("ADAM_BEAT_BUCKETS='8'"))
        assertTrue(script.contains("np.fft.rfft"))
        assertTrue(script.contains("np.correlate"))

        val okRaw = """
            preparing...
            __ADAM_BEATS_START__
            {"remotePath":"/home/u/c.mp4","durationSec":11.5,"bpm":122.5,"bpmConfidence":1.4,"beatTimesSec":[0.5,1.0,1.5,-2.0],"energyPeaksSec":[2.0,6.5],"rmsBuckets":[0.2,1.8,-0.3],"backend":"ffmpeg-numpy-spectral-flux"}
            __ADAM_BEATS_END__
        """.trimIndent()
        val parsed = parseAudioBeatAnalysisOutput(okRaw).getOrThrow()
        assertEquals(122.5, parsed.bpm, 0.001)
        assertEquals(1.0, parsed.bpmConfidence, 0.001)
        assertEquals(listOf(0.5, 1.0, 1.5), parsed.beatTimesSec)
        assertEquals(listOf(2.0, 6.5), parsed.energyPeaksSec)
        assertEquals(listOf(0.2, 1.0, 0.0), parsed.rmsBuckets)
        assertEquals("ffmpeg-numpy-spectral-flux", parsed.backend)

        val noAudioErr = "ERROR: File media tidak memiliki stream audio untuk analisis beat."
        val failRes = parseAudioBeatAnalysisOutput(noAudioErr)
        assertTrue(failRes.isFailure)
        assertTrue(failRes.exceptionOrNull()?.message.orEmpty().contains("stream audio"))
        assertTrue(parseAudioBeatAnalysisOutput("   ").isFailure)
    }

    @Test
    fun clipCutScriptSupportsLookPresetsLutVoiceCleanupAndChainedSpeedFactor() {
        val segs = b64("""[{"startSec":0,"endSec":8}]""")
        val src = b64("/home/user/.adam-media/raw.mp4")
        val out = b64("public/clips/clip_01.mp4")

        // Default backward-compatible call keeps new optional filters empty
        val defaultScript = buildClipCutNormalizeScript(
            remotePathB64 = src,
            outputRelPathB64 = out,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segs,
        )
        assertTrue(defaultScript.contains("""export ADAM_LOOK_FILTER="""""))
        assertTrue(defaultScript.contains("export ADAM_LUT_B64=''"))
        assertTrue(defaultScript.contains("export ADAM_VOICE_CLEANUP_FILTER=''"))
        assertTrue(defaultScript.contains("export ADAM_SPEED_VIDEO_FILTER=''"))
        assertTrue(defaultScript.contains("export ADAM_SPEED_AUDIO_FILTER=''"))

        // All look presets emit CPU-safe FFmpeg expressions
        listOf(
            "teal-orange-subtle" to "colorbalance=",
            "clean-editorial-warm" to "colorbalance=",
            "crisp-tech-cool" to "colorbalance=",
            "film-matte" to "curves=master='0/0.05",
        ).forEach { (preset, expectedToken) ->
            val s = buildClipCutNormalizeScript(
                remotePathB64 = src,
                outputRelPathB64 = out,
                proxyRelPathB64 = null,
                segmentsJsonB64 = segs,
                lookPreset = preset,
            )
            assertTrue("Missing $expectedToken for $preset", s.contains(expectedToken))
            assertTrue(s.contains("look_applied") || s.contains("look_filter"))
        }

        // Voice cleanup + LUT + ultra-slow speedFactor (< 0.5 -> chained atempo)
        val slowLutScript = buildClipCutNormalizeScript(
            remotePathB64 = src,
            outputRelPathB64 = out,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segs,
            lutPath = "public/luts/cinema.cube",
            voiceCleanup = true,
            speedFactor = 0.05, // clamped to 0.25
        )
        assertTrue(slowLutScript.contains("afftdn=nf=-25,highpass=f=80,acompressor="))
        assertTrue(slowLutScript.contains(b64("public/luts/cinema.cube")))
        assertTrue(slowLutScript.contains("lut3d=file="))
        assertTrue(slowLutScript.contains("File LUT .cube tidak ditemukan"))
        assertTrue(slowLutScript.contains("Path LUT tidak aman"))
        assertTrue(slowLutScript.contains("setpts=PTS/0.2500"))
        assertTrue(slowLutScript.contains("atempo=0.5000,atempo=0.5000"))

        // Fast speedFactor (> 2.0 -> chained atempo)
        val fastScript = buildClipCutNormalizeScript(
            remotePathB64 = src,
            outputRelPathB64 = out,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segs,
            speedFactor = 3.2,
        )
        assertTrue(fastScript.contains("setpts=PTS/3.2000"))
        assertTrue(fastScript.contains("atempo=2.0000,atempo=1.6000"))

        // Upper clamp (> 4.0 -> 4.0)
        val maxScript = buildClipCutNormalizeScript(
            remotePathB64 = src,
            outputRelPathB64 = out,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segs,
            speedFactor = 9.0,
        )
        assertTrue(maxScript.contains("setpts=PTS/4.0000"))
        assertTrue(maxScript.contains("atempo=2.0000,atempo=2.0000"))
    }

    @Test
    fun editorialGuardCatchesStagnationRepetitionUnsyncedMaskAndRespectsCleanEdls() {
        // 1. Flat long clip + repeated transitions/SFX/titles + unsynced grid mask
        val badEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_flat',
                  segments: [
                    { startSec: 0, endSec: 8, transition: 'fade', foregroundMaskPath: 'clips/fg.webm' },
                    { startSec: 8, endSec: 16, transition: 'fade' },
                    { startSec: 16, endSec: 24, transition: 'fade' },
                    { startSec: 24, endSec: 32, transition: 'fade' },
                  ],
                  reframe: { wideShotLayout: 'grid-2' },
                  sfxEvents: [
                    { timeSec: 1.0, src: 'audio/sfx-pop.wav' },
                    { timeSec: 1.5, src: 'audio/sfx-pop.wav' },
                    { timeSec: 2.0, src: 'audio/sfx-pop.wav' },
                  ],
                  kineticTitles: [
                    { startSec: 1.0, layout: 'slam', text: 'A' },
                    { startSec: 1.6, layout: 'slam', text: 'B' },
                    { startSec: 2.2, layout: 'slam', text: 'C' },
                  ],
                },
              ],
            };
        """.trimIndent()
        val badReport = ReanimateEditorialGuard.auditEdl(badEdl, clipCompositorContent = "export const ClipCompositor = () => null;")
        assertEquals(1, badReport.clipCount)
        assertTrue(badReport.score < 60)
        assertTrue(badReport.advisories.any { it.contains("rentang datar") })
        assertTrue(badReport.advisories.any { it.contains("transisi 'fade'") })
        assertTrue(badReport.advisories.any { it.contains("sfx-pop.wav") })
        assertTrue(badReport.advisories.any { it.contains("layout kineticTitles 'slam'") })
        assertTrue(badReport.advisories.any { it.contains("renderMaskTile") })

        // 2. Improved clip -> score 100 and zero advisories (state transition check)
        val goodEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_pro',
                  surfaceTheme: 'editorial-ink',
                  lookPreset: 'clean-editorial-warm',
                  segments: [
                    { startSec: 0, endSec: 10, transition: 'cut', foregroundMaskPath: 'clips/fg.webm' },
                    { startSec: 10, endSec: 20, transition: 'cut' },
                    { startSec: 20, endSec: 30, transition: 'wipe-left' },
                    { startSec: 30, endSec: 40, transition: 'cut' },
                  ],
                  reframe: { wideShotLayout: 'grid-3' },
                  sfxEvents: [
                    { timeSec: 2.0, src: 'audio/sfx-whoosh.wav' },
                    { timeSec: 12.0, src: 'audio/sfx-pop.wav' },
                    { timeSec: 22.0, src: 'audio/sfx-chime.wav' },
                    { timeSec: 32.0, src: 'audio/sfx-bass-drop.wav' },
                  ],
                  kineticTitles: [
                    { startSec: 4.0, layout: 'depth-poster', text: 'FOKUS' },
                    { startSec: 18.0, layout: 'lower-third', text: 'HOST' },
                    { startSec: 28.0, layout: 'hero-stat', text: '99%' },
                  ],
                },
              ],
            };
        """.trimIndent()
        val goodReport = ReanimateEditorialGuard.auditEdl(goodEdl, clipCompositorContent = "const renderMaskTile = () => null;")
        assertEquals(100, goodReport.score)
        assertTrue("Expected zero advisories, got: ${goodReport.advisories}", goodReport.advisories.isEmpty())

        // 3. Short minimal clip false-positive guard (< 12s)
        val shortEdl = """
            export const DEFAULT_EDL = {
              clips: [{ id: 'tiny', segments: [{ startSec: 0, endSec: 6 }] }],
            };
        """.trimIndent()
        val shortReport = ReanimateEditorialGuard.auditEdl(shortEdl)
        assertEquals(100, shortReport.score)
        assertTrue(shortReport.advisories.isEmpty())

        // 4. Legacy empty EDL backward compatibility
        val legacyReport = ReanimateEditorialGuard.auditEdl("export const DEFAULT_EDL = { version: 1 };")
        assertEquals(0, legacyReport.clipCount)
        assertEquals(100, legacyReport.score)
        assertTrue(legacyReport.advisories.isEmpty())

        // 5. Long unpolished clip with zero beats triggers low variation
        val rawLongEdl = """
            export const DEFAULT_EDL = {
              clips: [{ id: 'raw', segments: [{ startSec: 0, endSec: 25 }] }],
            };
        """.trimIndent()
        val rawLongReport = ReanimateEditorialGuard.auditEdl(rawLongEdl)
        assertTrue(rawLongReport.advisories.any { it.contains("tanpa surfaceTheme") })

        // 6. Consecutive 'cut' transitions must NOT trigger repeated_transitions
        val manyCutsEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'fast_cuts',
                  surfaceTheme: 'dark',
                  segments: [
                    { startSec: 0, endSec: 4, transition: 'cut' },
                    { startSec: 4, endSec: 8, transition: 'cut' },
                    { startSec: 8, endSec: 12, transition: 'cut' },
                    { startSec: 12, endSec: 16, transition: 'cut' },
                  ],
                },
              ],
            };
        """.trimIndent()
        val manyCutsReport = ReanimateEditorialGuard.auditEdl(manyCutsEdl)
        assertEquals(100, manyCutsReport.score)
        assertTrue(manyCutsReport.advisories.isEmpty())

        // 7. playbackRate scales effective clip duration (60s @ 3x = 20s -> no flat_span >= 22s)
        val fastRateEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'fast_rate',
                  surfaceTheme: 'warm',
                  segments: [{ startSec: 0, endSec: 60, playbackRate: 3 }],
                },
              ],
            };
        """.trimIndent()
        val fastRateReport = ReanimateEditorialGuard.auditEdl(fastRateEdl)
        assertTrue("Expected no flat_span for 20s effective duration, got: ${fastRateReport.advisories}",
            fastRateReport.advisories.none { it.contains("rentang datar") })

        // 8. beatMarkersSec breaks up a 30s clip and prevents flat_span
        val beatMarkedEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'beat_marked',
                  surfaceTheme: 'dark',
                  segments: [{ startSec: 0, endSec: 30 }],
                  beatMarkersSec: [10, 20],
                },
              ],
            };
        """.trimIndent()
        val beatMarkedReport = ReanimateEditorialGuard.auditEdl(beatMarkedEdl)
        assertTrue("Expected beatMarkersSec to prevent flat_span, got: ${beatMarkedReport.advisories}",
            beatMarkedReport.advisories.none { it.contains("rentang datar") })

        // 9. Legacy EDL without clips[] still flags unsynced foregroundMaskPath + grid-2
        val legacyUnsynced = ReanimateEditorialGuard.auditEdl(
            edlContent = "export const DEFAULT_EDL = { foregroundMaskPath: 'clips/fg.webm', wideShotLayout: 'grid-2' };",
            clipCompositorContent = "export const ClipCompositor = () => null;",
        )
        assertEquals(0, legacyUnsynced.clipCount)
        assertTrue(legacyUnsynced.advisories.any { it.contains("renderMaskTile") })
    }

    @Test
    fun clipperToolExposesBeatsAsReadOnlyAndFinishingParamsInCutClip() {
        val caps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "",
            isReanimate = true,
        )
        val decl = SandboxVideoClipperTool.declaration(caps).toString()
        listOf("analyze_audio_beats", "lookPreset", "lutPath", "voiceCleanup", "speedFactor").forEach { token ->
            assertTrue("Missing '$token' in declaration", decl.contains(token))
        }

        val beatArgs = JSONObject().put("action", "analyze_audio_beats").put("remotePath", "/home/u/public/clips/c1.mp4")
        assertTrue(SandboxVideoClipperTool.isReadOnly("sandbox_video_clipper", beatArgs))
        assertFalse(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", beatArgs))
        assertFalse(SandboxVideoClipperTool.isParallelizable("sandbox_video_clipper", beatArgs))
        assertFalse(isActionAwareMutatingToolCall("sandbox_video_clipper", beatArgs))
        assertEquals("beats c1.mp4", SandboxVideoClipperTool.summarizeArgs("sandbox_video_clipper", beatArgs))

        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        tracker.recordToolOutcome(
            toolName = "sandbox_video_clipper",
            args = beatArgs,
            result = AgentToolResult(true, JSONObject().put("ok", true).put("bpm", 120.0)),
        )
        assertFalse(tracker.wroteFilesInRun)
        assertFalse(tracker.clipperCutInRun)

        val cutArgs = JSONObject().put("action", "cut_clip").put("lookPreset", "film-matte")
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", cutArgs))
    }

    @Test
    fun verifyToolAttachesEditorialAuditOnlyInReanimateModeWithEdl() = runBlocking {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Editorial Audit Test",
            port = 5173,
        )
        val reanimateCtx = HarnessToolContext(
            runtime = testRuntime(),
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(),
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "",
            preferredModel = "gemini-2.5-flash",
            onWorkspaceUpdate = {},
            onPlan = {},
            onStatus = {},
        )
        val reanimateRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = reanimateCtx,
        )
        assertTrue(reanimateRes.json.has("editorialAudit"))
        val auditObj = reanimateRes.json.getJSONObject("editorialAudit")
        assertTrue(auditObj.has("score"))
        assertTrue(auditObj.has("advisories"))

        val emergentCtx = reanimateCtx.copy(builderMode = BuilderMode.EMERGENT)
        val emergentRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = emergentCtx,
        )
        assertFalse(emergentRes.json.has("editorialAudit"))

        // Alias path: workspace_self_review in REANIMATE mode also attaches editorialAudit
        val selfReviewRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_self_review",
            args = JSONObject(),
            ctx = reanimateCtx,
        )
        assertTrue(selfReviewRes.json.has("editorialAudit"))

        // Nested subdir EDL is still discovered by auditWorkspace
        val nestedFiles = ws.files.mapKeys { (k, _) -> "project/$k" }
        val nestedAudit = ReanimateEditorialGuard.auditWorkspace(nestedFiles)
        assertTrue(nestedAudit.checksRun.contains("flat_span"))
    }

    @Test
    fun shellScriptsPassBashSyntaxPythonAstAndLutValidation() {
        if (System.getProperty("os.name")?.lowercase()?.contains("win") == true) return

        val beatScript = buildAudioBeatAnalysisScript(
            remotePathB64 = b64("/home/user/public/clips/clip_01.mp4"),
            startSec = 0.0,
            endSec = 10.0,
        )
        val cutScript = buildClipCutNormalizeScript(
            remotePathB64 = b64("/home/user/.adam-media/raw.mp4"),
            outputRelPathB64 = b64("public/clips/clip_01.mp4"),
            proxyRelPathB64 = null,
            segmentsJsonB64 = b64("""[{"startSec":0,"endSec":8}]"""),
            lookPreset = "film-matte",
            lutPath = "public/luts/cinema.cube",
            voiceCleanup = true,
            speedFactor = 0.25,
        )

        listOf("audioBeat" to beatScript, "clipCut" to cutScript).forEach { (label, script) ->
            val bashProc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            bashProc.outputStream.bufferedWriter().use { it.write(script) }
            val bashOut = bashProc.inputStream.bufferedReader().readText()
            assertEquals("bash -n failed for $label: $bashOut", 0, bashProc.waitFor())
        }

        // Validate Python AST of both emitted heredocs and test real LUT security checks
        val pyCheck = """
import ast, base64, os, re, subprocess, sys, tempfile

beat_script = os.environ['ADAM_TEST_BEAT_SCRIPT']
cut_script = os.environ['ADAM_TEST_CUT_SCRIPT']

for label, s in [('beat', beat_script), ('cut', cut_script)]:
    m = re.search(r"<<\s*'?PYEOF'?\s*\n(.*?)\nPYEOF", s, re.S)
    assert m, f'missing PYEOF in {label}'
    ast.parse(m.group(1))

# Extract the exact LUT guard block from cut_script and execute it against real temp paths
m_cut = re.search(r"<<\s*'?PYEOF'?\s*\n(.*?)\nPYEOF", cut_script, re.S).group(1)
start = m_cut.index('lut_filter = ')
end = m_cut.index('if not os.path.isfile(src):')
lut_block = m_cut[start:end]

def run_lut_case(home_dir, lut_value):
    env = os.environ.copy()
    env['HOME'] = home_dir
    runner = (
        "import base64, os, sys\n"
        f"home = {home_dir!r}\n"
        "app_dir = os.path.join(home, 'adam-app')\n"
        f"lut_b64 = {base64.b64encode(lut_value.encode()).decode()!r}\n"
        + lut_block
        + "\nprint('OK:' + lut_filter)\n"
    )
    return subprocess.run([sys.executable, '-c', runner], capture_output=True, text=True, env=env)

with tempfile.TemporaryDirectory() as td:
    lut_dir = os.path.join(td, 'adam-app', 'public', 'luts')
    os.makedirs(lut_dir, exist_ok=True)
    valid_lut = os.path.join(lut_dir, 'warm.cube')
    with open(valid_lut, 'w', encoding='utf-8') as f:
        f.write('TITLE "warm"\n')
    outside_lut = os.path.join(td, 'outside.cube')
    with open(outside_lut, 'w', encoding='utf-8') as f:
        f.write('TITLE "outside"\n')

    r_ok = run_lut_case(td, 'public/luts/warm.cube')
    assert r_ok.returncode == 0 and 'OK:lut3d=file=' in r_ok.stdout, r_ok.stdout + r_ok.stderr

    r_missing = run_lut_case(td, 'public/luts/missing.cube')
    assert r_missing.returncode != 0 and 'tidak ditemukan' in r_missing.stdout, r_missing.stdout

    r_trav = run_lut_case(td, '../outside.cube')
    assert r_trav.returncode != 0 and 'tidak aman' in r_trav.stdout, r_trav.stdout

    r_ext = run_lut_case(td, 'public/luts/warm.txt')
    assert r_ext.returncode != 0 and '.cube' in r_ext.stdout, r_ext.stdout

    r_out = run_lut_case(td, outside_lut)
    assert r_out.returncode != 0 and 'harus berada di dalam' in r_out.stdout, r_out.stdout
print('PY_LUT_ALL_OK')
        """.trimIndent()
        val pb = ProcessBuilder("python3", "-c", pyCheck).redirectErrorStream(true)
        pb.environment()["ADAM_TEST_BEAT_SCRIPT"] = beatScript
        pb.environment()["ADAM_TEST_CUT_SCRIPT"] = cutScript
        val pyProc = pb.start()
        val pyOut = pyProc.inputStream.bufferedReader().readText()
        assertEquals("Python AST/LUT validation failed: $pyOut", 0, pyProc.waitFor())
        assertTrue(pyOut.contains("PY_LUT_ALL_OK"))
    }

    @Test
    fun remotionTemplatesAndPromptExposeFullAdaptiveUpgradesWithZeroForbiddenCss() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Fully Adaptive Test",
            port = 5173,
        )
        val directorTs = ws.files.getValue("src/remotion/director.ts").content
        val typesTs = ws.files.getValue("src/remotion/types.ts").content
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content
        val genreOverlaysTsx = ws.files.getValue("src/remotion/GenreOverlays.tsx").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content
        val mainVideoTsx = ws.files.getValue("src/remotion/MainVideo.tsx").content

        assertTrue(directorTs.contains("resolveSurfacePalette"))
        assertTrue(directorTs.contains("resolveAdaptiveMotionTimeline"))
        assertTrue(directorTs.contains("defaultSurfaceTheme"))
        assertTrue(typesTs.contains("surfaceTheme?: SurfaceThemeMode"))
        assertTrue(typesTs.contains("directorOverride?: DirectorProfileOverride"))
        assertTrue(edlTs.contains("resolveSegmentAudioWindow"))
        assertTrue(edlTs.contains("resolveDynamicBgmVolumeAtFrame"))
        assertTrue(edlTs.contains("resolveEdlSegmentPlaybackRateAtFrame"))
        assertTrue(edlTs.contains("isDynamicSpeedRampSegment"))
        assertTrue(edlTs.contains("resolveEdlSegmentSourceFrameOffset"))
        assertTrue(edlTs.contains("resolveEdlSegmentSourceTimeSec"))
        assertTrue(edlTs.contains("getBeatAlignedSnapTime"))
        assertTrue(edlTs.contains("speedRamp"))
        assertTrue(edlTs.contains("audioPreRollSec"))
        assertTrue(edlTs.contains("audioPostRollSec"))
        assertTrue(cutawaysTsx.contains("buildLiquidGlassStyle"))
        assertTrue(genreOverlaysTsx.contains("surfacePalette"))
        assertTrue(compositorTsx.contains("renderMaskTile"))
        assertTrue(compositorTsx.contains("resolveSegmentAudioWindow"))
        assertTrue(compositorTsx.contains("isDynamicSpeedRampSegment"))
        assertTrue(compositorTsx.contains("resolveEdlSegmentSourceFrameOffset"))
        assertTrue(compositorTsx.contains("resolveEdlSegmentSourceTimeSec"))
        assertTrue(compositorTsx.contains("SpeedRampVideoFrame"))
        val speedRampUsages = Regex("""<SpeedRampVideoFrame\b""").findAll(compositorTsx).count()
        assertEquals("Expected all 6 OffthreadVideo render sites (3 video + 3 mask) to route through SpeedRampVideoFrame", 6, speedRampUsages)
        assertTrue(compositorTsx.contains("segHasSpeedRamp"))
        assertTrue(compositorTsx.contains("if (seg.muted || isDynamicSpeedRampSegment(seg)) return null;"))
        assertTrue(compositorTsx.contains("<Freeze frame={videoFxState.freezeFrame}>{footageNodes}</Freeze>"))
        assertTrue(compositorTsx.contains("<Freeze frame={videoFxState.freezeFrame}>{foregroundMaskNodes}</Freeze>"))
        assertTrue(mainVideoTsx.contains("MotionMainVideo"))
        assertTrue(mainVideoTsx.contains("CTA_SCENE_DURATION"))
        assertTrue(mainVideoTsx.contains("resolveAdaptiveMotionTimeline"))
        assertTrue(mainVideoTsx.contains("resolveDynamicBgmVolumeAtFrame"))
        assertTrue(mainVideoTsx.contains("resolveEdlCaptionTimeMs("))
        assertTrue(mainVideoTsx.contains("overrideCurrentMs: captionTimeMs"))

        val forbidden = listOf("blur(", "backdropFilter", "feGaussianBlur", "mixBlendMode", "playbackRate={0}")
        ws.files.filterKeys { it.startsWith("src/remotion/") && (it.endsWith(".ts") || it.endsWith(".tsx")) }
            .forEach { (name, file) ->
                forbidden.forEach { bad ->
                    assertFalse("Forbidden '$bad' found in $name", file.content.contains(bad))
                }
                assertFalse(
                    "Unresolved template token in $name",
                    Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(file.content),
                )
            }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must pass strict solid verify: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "analyze_audio_beats",
            "surfaceTheme",
            "resolveAdaptiveMotionTimeline",
            "speedRamp",
            "isDynamicSpeedRampSegment",
            "resolveEdlSegmentSourceFrameOffset",
            "resolveEdlSegmentSourceTimeSec",
            "resolveEdlCaptionTimeMs",
            "audioPreRollSec",
            "audioPostRollSec",
            "lookPreset",
            "lutPath",
            "voiceCleanup",
            "speedFactor",
            "editorialAudit",
            "backdropFilter", // prohibition rule preserved
        ).forEach { token ->
            assertTrue("Missing '$token' in buildReanimateSkill()", skill.contains(token))
        }
    }

    @Test
    fun editorialGuardMatchesProductionEdlSchemaWithDurationSecAndFromSec() {
        // 1. Multi-segment clip using production trimBeforeSec + durationSec summing to 32s with zero beats
        val flatProdEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_prod_flat',
                  segments: [
                    { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 10, durationSec: 8 },
                    { id: 's2', sourcePath: 'clips/a.mp4', trimBeforeSec: 25, durationSec: 8 },
                    { id: 's3', sourcePath: 'clips/a.mp4', trimBeforeSec: 40, durationSec: 8 },
                    { id: 's4', sourcePath: 'clips/a.mp4', trimBeforeSec: 60, durationSec: 8 },
                  ],
                },
              ],
            };
        """.trimIndent()
        val flatReport = ReanimateEditorialGuard.auditEdl(flatProdEdl)
        assertEquals(1, flatReport.clipCount)
        assertTrue(
            "Expected flat_span on 32s production-schema clip, got: ${flatReport.advisories}",
            flatReport.advisories.any { it.contains("rentang datar") },
        )
        assertTrue(
            "Expected low finishing variation on 32s unpolished clip, got: ${flatReport.advisories}",
            flatReport.advisories.any { it.contains("tanpa surfaceTheme") },
        )

        // 2. Rich 40s multi-segment clip using production fromSec on events -> score 100, zero advisories
        val richProdEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_prod_rich',
                  surfaceTheme: 'editorial-ink',
                  lookPreset: 'clean-editorial-warm',
                  segments: [
                    { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 10, transition: 'cut' },
                    { id: 's2', sourcePath: 'clips/a.mp4', trimBeforeSec: 15, durationSec: 10, transition: 'cut' },
                    { id: 's3', sourcePath: 'clips/a.mp4', trimBeforeSec: 30, durationSec: 10, transition: 'wipe-left' },
                    { id: 's4', sourcePath: 'clips/a.mp4', trimBeforeSec: 50, durationSec: 10, transition: 'cut' },
                  ],
                  zoomEvents: [
                    { fromSec: 5, durationSec: 1.5, scale: 1.15 },
                  ],
                  sfxEvents: [
                    { fromSec: 12, src: 'audio/sfx-whoosh.wav' },
                    { fromSec: 22, src: 'audio/sfx-pop.wav' },
                  ],
                  kineticTitles: [
                    { fromSec: 18, durationSec: 2.5, layout: 'lower-third', text: 'HOST' },
                  ],
                  cutaways: [
                    { fromSec: 28, durationSec: 3.0, kind: 'steps' },
                  ],
                  videoEffects: [
                    { fromSec: 35, durationSec: 1.8, kind: 'bw-dramatic' },
                  ],
                },
              ],
            };
        """.trimIndent()
        val richReport = ReanimateEditorialGuard.auditEdl(richProdEdl)
        assertEquals(100, richReport.score)
        assertTrue(
            "Expected zero advisories on rich production-schema EDL, got: ${richReport.advisories}",
            richReport.advisories.isEmpty(),
        )

        // 3. playbackRate scales durationSec (60s @ 3x = 20s effective -> no flat_span >= 22s)
        val fastProdEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_prod_fast',
                  surfaceTheme: 'dark',
                  segments: [
                    { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 5, durationSec: 60, playbackRate: 3 },
                  ],
                },
              ],
            };
        """.trimIndent()
        val fastReport = ReanimateEditorialGuard.auditEdl(fastProdEdl)
        assertTrue(
            "Expected no flat_span for 20s effective durationSec/playbackRate, got: ${fastReport.advisories}",
            fastReport.advisories.none { it.contains("rentang datar") },
        )

        // 4. Zero-duration segment must NOT fall back to an unrelated nested event durationSec
        val zeroSegEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_zero_seg',
                  segments: [
                    { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 0 },
                  ],
                  kineticTitles: [
                    { fromSec: 1, durationSec: 30, layout: 'slam', text: 'UNRELATED' },
                  ],
                },
              ],
            };
        """.trimIndent()
        val zeroSegReport = ReanimateEditorialGuard.auditEdl(zeroSegEdl)
        assertEquals(100, zeroSegReport.score)
        assertTrue(
            "Zero-duration segment must not borrow nested event durationSec: ${zeroSegReport.advisories}",
            zeroSegReport.advisories.isEmpty(),
        )

        // 5. Remaining 4 event arrays (callouts, beatEffects, annotations, stickers) with fromSec + mixed legacy/prod segments
        val remainingEventsEdl = """
            export const DEFAULT_EDL = {
              clips: [
                {
                  id: 'clip_prod_all_arrays',
                  surfaceTheme: 'warm',
                  segments: [
                    { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 20, transition: 'cut' },
                    { id: 's2', sourcePath: 'clips/b.mp4', startSec: 20, endSec: 40, transition: 'cut' },
                    { id: 's3', sourcePath: 'clips/c.mp4', trimBeforeSec: 0, durationSec: -5 },
                  ],
                  callouts: [{ fromSec: 8, text: 'POIN' }],
                  beatEffects: [{ fromSec: 18, kind: 'flash-cut' }],
                  annotations: [{ fromSec: 26, kind: 'circle' }],
                  stickers: [{ fromSec: 34, preset: 'spark' }],
                },
              ],
            };
        """.trimIndent()
        val remainingEventsReport = ReanimateEditorialGuard.auditEdl(remainingEventsEdl)
        assertEquals(100, remainingEventsReport.score)
        assertTrue(
            "Expected zero advisories when remaining 4 event arrays use fromSec on mixed segments, got: ${remainingEventsReport.advisories}",
            remainingEventsReport.advisories.isEmpty(),
        )
    }

    @Test
    fun edlRuntimeMathEnsuresMonotonicSpeedRampAndSourceTimebaseBgmDucking() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "EDL Math Test",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val tempDir = createTempDirectory("edl_math_test").toFile()
        try {
            listOf(
                "src/remotion/edl/edlAudio.ts" to "edl/edlAudio.ts",
                "src/remotion/edl/edlKeyframes.ts" to "edl/edlKeyframes.ts",
            ).forEach { (wsRel, outRel) ->
                val outFile = File(tempDir, outRel)
                outFile.parentFile?.mkdirs()
                outFile.writeText(ws.files.getValue(wsRel).content)
            }
            val edlFile = File(tempDir, "edl_under_test.ts")
            val rebuiltEdlTs = buildString {
                appendLine("import { resolveAudioKeyframesAtSec, resolveBgmDropsMultiplierAtSec } from './edl/edlAudio.ts';")
                appendLine("import { evaluateCameraKeyframesAtSec } from './edl/edlKeyframes.ts';")
                appendLine("export { buildAtempoChain, resolveActiveBgmSegments, resolveAmbienceGainAtFrame, resolveAudioKeyframesAtSec, resolveBgmDropsMultiplierAtSec } from './edl/edlAudio.ts';")
                appendLine("export { evaluateCameraKeyframesAtSec, evaluateCubicBezier, evaluateKeyframeTrackAtSec, resolveNamedBezier } from './edl/edlKeyframes.ts';")
                val bodyStart = edlTs.indexOf("export interface ")
                val body = if (bodyStart >= 0) edlTs.substring(bodyStart) else edlTs
                appendLine(
                    body
                        .replace("noise2D(", "(() => 0)(")
                        .replace("interpolate(", "(() => 0)(")
                        .replace("resolveEffectiveDirectorProfile(", "(() => ({}))("),
                )
            }
            edlFile.writeText(rebuiltEdlTs)
            val runnerFile = File(tempDir, "verify_edl.mjs")
            runnerFile.writeText(
                """
                import assert from 'node:assert/strict';
                import {
                  isDynamicSpeedRampSegment,
                  resolveEdlSegmentSourceFrameOffset,
                  resolveEdlSegmentSourceFrameAtFrame,
                  resolveEdlSegmentSourceTimeSec,
                  resolveEdlCaptionTimeMs,
                  resolveDynamicBgmVolumeAtFrame,
                } from './edl_under_test.ts';

                const fps = 30;
                const makeItem = (speedRamp, trimBeforeSec = 10, durationSec = 10, playbackRate = 1) => ({
                  index: 0,
                  segment: { id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec, durationSec, playbackRate, speedRamp },
                  fromFrame: 0,
                  durationInFrames: Math.max(1, Math.round((durationSec / playbackRate) * fps)),
                  trimBeforeFrames: Math.round(trimBeforeSec * fps),
                  playbackRate,
                });

                // 1. Dynamic speed-ramp presets produce strictly monotonic non-decreasing offsets
                assert.equal(isDynamicSpeedRampSegment(makeItem('constant').segment), false);
                assert.equal(isDynamicSpeedRampSegment(makeItem(undefined).segment), false);
                for (const preset of ['punch-fast-in', 'slow-mo-reveal', 'hero-hold']) {
                  const item = makeItem(preset, 10, 10, 1);
                  assert.equal(isDynamicSpeedRampSegment(item.segment), true);
                  const maxOffset = Math.round(10 * fps) - 1;
                  assert.equal(resolveEdlSegmentSourceFrameOffset(item, 0, fps), 0);
                  assert.equal(resolveEdlSegmentSourceFrameOffset(item, item.durationInFrames - 1, fps), maxOffset);
                  assert.equal(resolveEdlSegmentSourceFrameAtFrame(item, 0, fps), 300);
                  assert.equal(resolveEdlSegmentSourceFrameAtFrame(item, item.durationInFrames - 1, fps), 300 + maxOffset);
                  let prev = -1;
                  for (let f = 0; f < item.durationInFrames; f += 1) {
                    const cur = resolveEdlSegmentSourceFrameOffset(item, f, fps);
                    assert.ok(cur >= prev, preset + ' jumped backward at frame ' + f + ': ' + cur + ' < ' + prev);
                    assert.ok(cur >= 0 && cur <= maxOffset, preset + ' out of bounds at frame ' + f + ': ' + cur);
                    prev = cur;
                  }
                  const tMid = resolveEdlSegmentSourceTimeSec(item, 150, fps);
                  const midOffset = resolveEdlSegmentSourceFrameOffset(item, 150, fps);
                  assert.ok(Math.abs(tMid - (10 + midOffset / fps)) < 1e-6);
                }

                // 2. Constant-rate segment matches linear trimBefore + localFrame * playbackRate
                const fastConst = makeItem('constant', 10, 10, 2);
                assert.equal(resolveEdlSegmentSourceFrameOffset(fastConst, 0, fps), 0);
                assert.equal(resolveEdlSegmentSourceFrameOffset(fastConst, 75, fps), 150);
                assert.equal(resolveEdlSegmentSourceTimeSec(fastConst, 75, fps), 15);

                // 3. resolveEdlCaptionTimeMs maps active + ramped + post-clip outro frames cleanly
                const tlConst = [fastConst]; // output frames [0..149] -> source [10s..20s]
                assert.equal(resolveEdlCaptionTimeMs(tlConst, 0, fps, 'source'), 10000);
                assert.equal(resolveEdlCaptionTimeMs(tlConst, 75, fps, 'source'), 15000);
                // Past clip end (frame 150, outroCta start): continues from 20000ms instead of jumping back to 5000ms
                assert.equal(resolveEdlCaptionTimeMs(tlConst, 150, fps, 'source'), 20000);
                assert.equal(resolveEdlCaptionTimeMs(tlConst, 180, fps, 'source'), 21000);

                // Output timebase ignores source offsets
                assert.equal(resolveEdlCaptionTimeMs(tlConst, 75, fps, 'output'), 2500);

                // 4. resolveDynamicBgmVolumeAtFrame honors overrideCurrentMs for source-time ducking
                const captions = [{ text: 'Halo', startMs: 14500, endMs: 16500 }];
                const atFrame75Raw = resolveDynamicBgmVolumeAtFrame({
                  frame: 75, // 2500ms output (silent in source coords)
                  fps,
                  baseVolume: 0.5,
                  duckFactor: 0.25,
                  captions,
                  enabled: true,
                });
                const atFrame75Source = resolveDynamicBgmVolumeAtFrame({
                  frame: 75,
                  fps,
                  baseVolume: 0.5,
                  duckFactor: 0.25,
                  captions,
                  enabled: true,
                  overrideCurrentMs: resolveEdlCaptionTimeMs(tlConst, 75, fps, 'source'), // 15000ms speech
                });
                const atOutroSource = resolveDynamicBgmVolumeAtFrame({
                  frame: 180,
                  fps,
                  baseVolume: 0.5,
                  duckFactor: 0.25,
                  captions,
                  enabled: true,
                  overrideCurrentMs: resolveEdlCaptionTimeMs(tlConst, 180, fps, 'source'), // 21000ms silence
                });
                assert.ok(Math.abs(atFrame75Raw - 0.5) < 1e-6, 'without override, raw output time is silent');
                assert.ok(Math.abs(atFrame75Source - 0.125) < 1e-6, 'with source override, speech ducks BGM');
                assert.ok(Math.abs(atOutroSource - 0.5) < 1e-6, 'outro past clip end swells BGM cleanly');

                // Ramped segment captionTimeMs uses integrated monotonic offset too
                const tlRamp = [makeItem('punch-fast-in', 10, 10, 1)];
                const rampMidMs = resolveEdlCaptionTimeMs(tlRamp, 150, fps, 'source');
                const expectedRampMidMs = resolveEdlSegmentSourceTimeSec(tlRamp[0], 150, fps) * 1000;
                assert.ok(Math.abs(rampMidMs - expectedRampMidMs) < 1e-6);
                assert.ok(rampMidMs > 15000, 'punch-fast-in should be ahead of linear 15000ms at midpoint');

                // 5. Dynamic speedRamp combined with non-1.0 base playbackRate stays monotonic and lands cleanly
                const heroFast = makeItem('hero-hold', 12, 10, 1.5); // 200 output frames -> 300 source frames
                const heroMaxOffset = Math.round(10 * fps) - 1;
                assert.equal(resolveEdlSegmentSourceFrameOffset(heroFast, 0, fps), 0);
                assert.equal(resolveEdlSegmentSourceFrameOffset(heroFast, heroFast.durationInFrames - 1, fps), heroMaxOffset);
                let prevHero = -1;
                for (let f = 0; f < heroFast.durationInFrames; f += 1) {
                  const cur = resolveEdlSegmentSourceFrameOffset(heroFast, f, fps);
                  assert.ok(cur >= prevHero, 'hero-hold 1.5x jumped backward at frame ' + f);
                  prevHero = cur;
                }

                // 6. Boundary safety: 1-frame segment & out-of-bounds localFrame
                const oneFrameSeg = {
                  index: 0,
                  segment: { id: 'one', sourcePath: 'clips/a.mp4', trimBeforeSec: 2, durationSec: 0.03, playbackRate: 1, speedRamp: 'slow-mo-reveal' },
                  fromFrame: 0,
                  durationInFrames: 1,
                  trimBeforeFrames: 60,
                  playbackRate: 1,
                };
                assert.equal(resolveEdlSegmentSourceFrameOffset(oneFrameSeg, 0, fps), 0);
                assert.equal(resolveEdlSegmentSourceFrameOffset(heroFast, -5, fps), 0);
                assert.equal(resolveEdlSegmentSourceFrameOffset(heroFast, 9999, fps), heroMaxOffset);

                // 7. Multi-segment jump-cut timeline + ramped segment + outroCta:
                //    captions before trim (3s) or in jump-cut gap / raw outro frame (10s) must NOT duck BGM.
                const seg1 = {
                  index: 0,
                  segment: { id: 'seg1', sourcePath: 'clips/a.mp4', trimBeforeSec: 5, durationSec: 4, playbackRate: 1, speedRamp: 'constant' },
                  fromFrame: 0,
                  durationInFrames: 120,
                  trimBeforeFrames: 150,
                  playbackRate: 1,
                };
                const seg2 = {
                  index: 1,
                  segment: { id: 'seg2', sourcePath: 'clips/a.mp4', trimBeforeSec: 30, durationSec: 6, playbackRate: 1, speedRamp: 'slow-mo-reveal' },
                  fromFrame: 120,
                  durationInFrames: 180,
                  trimBeforeFrames: 900,
                  playbackRate: 1,
                };
                const multiTl = [seg1, seg2];
                assert.equal(resolveEdlCaptionTimeMs(multiTl, 0, fps, 'source'), 5000);
                assert.equal(resolveEdlCaptionTimeMs(multiTl, 120, fps, 'source'), 30000);
                // Frame 300 is start of outroCta -> continues from seg2 source end (36000ms), NOT raw 10000ms
                assert.equal(resolveEdlCaptionTimeMs(multiTl, 300, fps, 'source'), 36000);
                assert.equal(resolveEdlCaptionTimeMs(multiTl, 330, fps, 'source'), 37000);

                const strayCaptions = [
                  { text: 'PreTrim', startMs: 3000, endMs: 4000 },
                  { text: 'JumpGap', startMs: 10000, endMs: 12000 },
                ];
                const outroWithStray = resolveDynamicBgmVolumeAtFrame({
                  frame: 300,
                  fps,
                  baseVolume: 0.6,
                  duckFactor: 0.25,
                  captions: strayCaptions,
                  enabled: true,
                  overrideCurrentMs: resolveEdlCaptionTimeMs(multiTl, 300, fps, 'source'),
                });
                assert.ok(Math.abs(outroWithStray - 0.6) < 1e-6, 'stray gap/outro captions must not duck BGM');

                // Disabled dynamic ducking returns constant ducked base volume regardless of overrideCurrentMs
                const disabledDuck = resolveDynamicBgmVolumeAtFrame({
                  frame: 300,
                  fps,
                  baseVolume: 0.6,
                  duckFactor: 0.25,
                  captions: strayCaptions,
                  enabled: false,
                  overrideCurrentMs: 36000,
                });
                assert.ok(Math.abs(disabledDuck - 0.15) < 1e-6);

                console.log('NODE_EDL_MATH_OK');
                """.trimIndent(),
            )
            val proc = ProcessBuilder("node", "--experimental-strip-types", runnerFile.absolutePath)
                .directory(tempDir)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node EDL math test failed (exit $exitCode):\n$out", 0, exitCode)
            assertTrue(out.contains("NODE_EDL_MATH_OK"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
