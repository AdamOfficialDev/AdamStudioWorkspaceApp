package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.subagent.GeminiSubAgentRunner
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReanimateSeniorEditorRoleplayTest {

    @Test
    fun reanimateSkill_containsSeniorEditorTasteManifestoAndTwoLayerQa() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "SENIOR EDITOR & CINEMATOGRAPHER TASTE MANIFESTO",
            "Rule of Six",
            "Eye-trace",
            "Cut with Motivation",
            "Power of Stillness & Silence",
            "Shot Progression",
            "headroom",
            "lead room",
            "3-Act Energy & Color Arc",
            "Sound Design 3 Lapis",
            "Silence Before Impact",
            "Dual Instinct",
            "Creator/Viral vs Cinema/Storytelling",
            "TEKNIS + MATA SINEMATOGRAFER",
            "≥18s di `meme`",
            "≥22s di `education`",
            "≥28s di `podcast`",
            "≥38s pada `cinematic`/`storytelling`",
        ).forEach { token ->
            assertTrue("buildReanimateSkill() missing '$token'", skill.contains(token))
        }
        assertFalse(skill.contains("freehand", ignoreCase = true))
    }

    @Test
    fun reanimatePersonaAndSubAgent_shareSeniorEditorCinematographerCriteria() {
        val reanimatePreset = PersonaCatalog.PRESETS.first { it.id == "reanimate" }
        val p = reanimatePreset.systemInstruction
        listOf(
            "Rule of Six",
            "Eye-trace",
            "Cut with Motivation",
            "Power of Stillness & Silence",
            "Shot Progression",
            "3-Act Energy & Color Arc",
            "silence before impact",
            "Creator/Viral",
            "Cinema/Storytelling",
        ).forEach { token ->
            assertTrue("Reanimate persona missing '$token'", p.contains(token))
        }

        val qaPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "qa_reviewer",
            builderMode = BuilderMode.REANIMATE,
        )
        listOf(
            "SENIOR EDITOR & QA REVIEWER",
            "Rule of Six",
            "Eye-trace",
            "headroom",
            "lead room",
            "over-editing",
            "silence before impact",
            "cinematic",
            "storytelling",
            "introHook",
            "outroCta",
        ).forEach { token ->
            assertTrue("Reanimate QA sub-agent missing '$token'", qaPrompt.contains(token))
        }

        val workerPrompt = GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "worker_implementer",
            cleanScope = listOf("src/remotion/scenes"),
            builderMode = BuilderMode.REANIMATE,
        )
        assertTrue(workerPrompt.contains("Cut with Motivation"))
        assertTrue(workerPrompt.contains("Power of Stillness"))
        assertTrue(workerPrompt.contains("eye-trace"))
    }

    @Test
    fun editorialGuard_appliesGenreAwareThresholdsWithoutCrossClipLeakage() {
        assertEquals(18.0, ReanimateEditorialGuard.flatSpanThresholdForGenre("meme"), 0.001)
        assertEquals(22.0, ReanimateEditorialGuard.flatSpanThresholdForGenre("education"), 0.001)
        assertEquals(28.0, ReanimateEditorialGuard.flatSpanThresholdForGenre("podcast"), 0.001)
        assertEquals(38.0, ReanimateEditorialGuard.flatSpanThresholdForGenre("cinematic"), 0.001)
        assertEquals(22.0, ReanimateEditorialGuard.flatSpanThresholdForGenre(""), 0.001)
        assertEquals(22.0, ReanimateEditorialGuard.flatSpanThresholdForGenre(null), 0.001)

        // 1. Cinematic 32s clip with surfaceTheme and 0 beats -> allowed to breathe (no flat_span)
        val cinematic32 = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'cinema_32',
                  genreProfile: 'cinematic',
                  surfaceTheme: 'editorial-ink',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 32 }]
                }
              ]
            };
        """.trimIndent()
        val cinema32Report = ReanimateEditorialGuard.auditEdl(cinematic32)
        assertTrue(
            "Expected cinematic 32s clip to avoid flat_span advisory, got: ${cinema32Report.advisories}",
            cinema32Report.advisories.none { it.contains("rentang datar") },
        )

        // 2. Cinematic 42s clip with 0 beats -> still flagged at threshold 38s, noting stillness
        val cinematic42 = cinematic32.replace("durationSec: 32", "durationSec: 42")
        val cinema42Report = ReanimateEditorialGuard.auditEdl(cinematic42)
        val cinema42Flat = cinema42Report.advisories.firstOrNull { it.contains("rentang datar") }
        assertTrue("Expected cinematic 42s clip to trigger flat_span", cinema42Flat != null)
        assertTrue("Expected threshold 38s in advisory: $cinema42Flat", cinema42Flat!!.contains("ambang 38s"))
        assertTrue("Expected stillness guidance in advisory: $cinema42Flat", cinema42Flat.contains("stillness"))

        // 3. Cinematic raw 25s clip (no look/surfaceTheme, 0 beats) skips low_finishing_variation (< 30s)
        val cinematicRaw25 = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'cinema_raw_25',
                  genreProfile: 'cinematic',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        assertTrue(ReanimateEditorialGuard.auditEdl(cinematicRaw25).advisories.isEmpty())

        // Cinematic raw 32s clip triggers low_finishing_variation (>= 30s) but not flat_span (< 38s)
        val cinematicRaw32 = cinematicRaw25.replace("durationSec: 25", "durationSec: 32")
        val cinemaRaw32Report = ReanimateEditorialGuard.auditEdl(cinematicRaw32)
        assertTrue(cinemaRaw32Report.advisories.none { it.contains("rentang datar") })
        assertTrue(cinemaRaw32Report.advisories.any { it.contains("polish visual") })

        // 4. Podcast 25s -> ok (< 28s), Podcast 30s -> flagged (ambang 28s)
        val podcast25 = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'pod_25',
                  genreProfile: 'podcast',
                  surfaceTheme: 'warm',
                  segments: [{ id: 's1', sourcePath: 'clips/p.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        assertTrue(ReanimateEditorialGuard.auditEdl(podcast25).advisories.isEmpty())
        val podcast30 = podcast25.replace("durationSec: 25", "durationSec: 30")
        assertTrue(
            ReanimateEditorialGuard.auditEdl(podcast30).advisories.any { it.contains("ambang 28s") },
        )

        // 5. Meme 20s -> flagged (ambang 18s), Education 20s -> ok (< 22s)
        val meme20 = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'meme_20',
                  genreProfile: 'meme',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's1', sourcePath: 'clips/m.mp4', trimBeforeSec: 0, durationSec: 20 }]
                }
              ]
            };
        """.trimIndent()
        assertTrue(ReanimateEditorialGuard.auditEdl(meme20).advisories.any { it.contains("ambang 18s") })
        val edu20 = meme20.replace("'meme'", "'education'")
        assertTrue(ReanimateEditorialGuard.auditEdl(edu20).advisories.none { it.contains("rentang datar") })

        // 6. Zero cross-clip genre leakage: clip 1 cinematic must NOT leak into clip 2 without genreProfile
        val mixedEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'c1',
                  genreProfile: 'cinematic',
                  surfaceTheme: 'editorial-ink',
                  segments: [{ id: 's1', sourcePath: 'clips/1.mp4', trimBeforeSec: 0, durationSec: 15 }]
                },
                {
                  id: 'c2',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's2', sourcePath: 'clips/2.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val mixedReport = ReanimateEditorialGuard.auditEdl(mixedEdl)
        assertTrue(
            "Expected clip c2 to use default 22s threshold instead of leaking cinematic 38s, got: ${mixedReport.advisories}",
            mixedReport.advisories.any { it.contains("'c2'") && it.contains("ambang 22s") },
        )

        // 7. Doc-level genreProfile outside clips applies as fallback, overridden by explicit clip genre
        val docLevelEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              genreProfile: 'cinematic',
              clips: [
                {
                  id: 'inherited',
                  surfaceTheme: 'editorial-ink',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 32 }]
                },
                {
                  id: 'override_meme',
                  genreProfile: 'meme',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's2', sourcePath: 'clips/b.mp4', trimBeforeSec: 0, durationSec: 20 }]
                }
              ]
            };
        """.trimIndent()
        val docReport = ReanimateEditorialGuard.auditEdl(docLevelEdl)
        assertTrue(
            "Expected 'inherited' clip to inherit doc-level cinematic (38s), got: ${docReport.advisories}",
            docReport.advisories.none { it.contains("'inherited'") },
        )
        assertTrue(
            "Expected 'override_meme' clip to override doc-level cinematic with meme (18s), got: ${docReport.advisories}",
            docReport.advisories.any { it.contains("'override_meme'") && it.contains("ambang 18s") },
        )
    }

    @Test
    fun reanimateAgentHarnessSpec_isSyncedWithSeniorEditorManifestoAndThresholds() {
        val specFile = listOf(
            File("REANIMATE_AGENT_HARNESS.md"),
            File("../REANIMATE_AGENT_HARNESS.md"),
        ).firstOrNull { it.exists() }
        assertTrue("REANIMATE_AGENT_HARNESS.md not found", specFile != null)
        val content = specFile!!.readText()
        listOf(
            "Rule of Six",
            "Cut with Motivation",
            "Power of Stillness & Silence",
            "3-Act Energy & Color Arc",
            "Silence Before Impact",
            "Dual Instinct",
            "`meme` 18s",
            "`education` 22s",
            "`podcast` 28s",
            "`cinematic` 38s",
        ).forEach { token ->
            assertTrue("REANIMATE_AGENT_HARNESS.md missing '$token'", content.contains(token))
        }
    }

    @Test
    fun editorialGuard_ignoresCommentedGenresAndTypeAnnotationsAndNormalizesCase() {
        // 1. Commented-out doc-level and clip-level cinematic genres must NOT suppress default 22s threshold
        val commentedEdl = """
            // Example preset: genreProfile: 'cinematic'
            /* Alternative: genreProfile: 'podcast' */
            export const DEFAULT_EDL: { version: number; genreProfile?: string; clips: unknown[] } = {
              version: 1,
              // genreProfile: 'cinematic',
              clips: [
                {
                  id: 'commented_clip',
                  // genreProfile: 'cinematic',
                  /* genreProfile: 'podcast' */
                  surfaceTheme: 'dark',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val commentedReport = ReanimateEditorialGuard.auditEdl(commentedEdl)
        assertTrue(
            "Expected commented genres to be ignored and default 22s applied, got: ${commentedReport.advisories}",
            commentedReport.advisories.any { it.contains("'commented_clip'") && it.contains("ambang 22s") },
        )

        // 2. Sibling const outside DEFAULT_EDL must NOT pollute DEFAULT_EDL clips
        val siblingConstEdl = """
            export const EXAMPLE_PRESET = {
              genreProfile: 'cinematic',
            };
            export const DEFAULT_EDL = {
              version: 1,
              clips: [
                {
                  id: 'real_clip',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val siblingReport = ReanimateEditorialGuard.auditEdl(siblingConstEdl)
        assertTrue(
            "Expected EXAMPLE_PRESET genreProfile not to leak into DEFAULT_EDL, got: ${siblingReport.advisories}",
            siblingReport.advisories.any { it.contains("'real_clip'") && it.contains("ambang 22s") },
        )

        // 3. Uppercase/whitespace genre normalizes to podcast (28s); blank genre falls back to doc-level cinematic (38s)
        val normalizedEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              genreProfile: 'cinematic',
              clips: [
                {
                  id: 'padded_podcast',
                  genreProfile: '  PODCAST  ',
                  surfaceTheme: 'warm',
                  segments: [{ id: 's1', sourcePath: 'clips/p.mp4', trimBeforeSec: 0, durationSec: 30 }]
                },
                {
                  id: 'blank_inherits_cinema',
                  genreProfile: '   ',
                  surfaceTheme: 'editorial-ink',
                  segments: [{ id: 's2', sourcePath: 'clips/c.mp4', trimBeforeSec: 0, durationSec: 32 }]
                },
                {
                  id: 'unknown_uses_default',
                  genreProfile: 'experimental-doc',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's3', sourcePath: 'clips/u.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val normReport = ReanimateEditorialGuard.auditEdl(normalizedEdl)
        assertTrue(
            "Expected padded PODCAST 30s to hit ambang 28s, got: ${normReport.advisories}",
            normReport.advisories.any { it.contains("'padded_podcast'") && it.contains("ambang 28s") },
        )
        assertTrue(
            "Expected blank genre to inherit doc-level cinematic (38s), got: ${normReport.advisories}",
            normReport.advisories.none { it.contains("'blank_inherits_cinema'") },
        )
        assertTrue(
            "Expected unknown genre to safely fall back to 22s, got: ${normReport.advisories}",
            normReport.advisories.any { it.contains("'unknown_uses_default'") && it.contains("ambang 22s") },
        )
    }

    @Test
    fun editorialGuard_auditWorkspaceJsonAndMultiStepTransitionsStayClean() {
        fun workspaceFor(edl: String) = mapOf(
            "src/remotion/edl.ts" to WorkspaceFile("src/remotion/edl.ts", edl, "typescript"),
        )

        // Step 1: meme 20s -> advisory (ambang 18s), score 85
        val meme20 = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [{
                id: 'seq_clip',
                genreProfile: 'meme',
                surfaceTheme: 'dark',
                segments: [{ id: 's1', sourcePath: 'clips/v.mp4', trimBeforeSec: 0, durationSec: 20 }]
              }]
            };
        """.trimIndent()
        val s1 = ReanimateEditorialGuard.auditWorkspace(workspaceFor(meme20))
        assertEquals(85, s1.score)
        assertEquals(1, s1.toJson().getInt("advisoryCount"))

        // Step 2: switch to cinematic 32s -> clean 100, zero stale advisory
        val cinema32 = meme20
            .replace("'meme'", "'cinematic'")
            .replace("durationSec: 20", "durationSec: 32")
        val s2 = ReanimateEditorialGuard.auditWorkspace(workspaceFor(cinema32))
        assertEquals(100, s2.score)
        assertEquals(0, s2.toJson().getInt("advisoryCount"))

        // Step 3: extend cinematic to 42s -> advisory (ambang 38s), score 85
        val cinema42 = cinema32.replace("durationSec: 32", "durationSec: 42")
        val s3 = ReanimateEditorialGuard.auditWorkspace(workspaceFor(cinema42))
        assertEquals(85, s3.score)
        assertTrue(s3.advisories.single().contains("ambang 38s"))

        // Step 4: add 2 motivated beats at 14s and 28s -> clean 100 again
        val cinema42WithBeats = cinema42.replace(
            "segments: [{ id: 's1', sourcePath: 'clips/v.mp4', trimBeforeSec: 0, durationSec: 42 }]",
            "segments: [{ id: 's1', sourcePath: 'clips/v.mp4', trimBeforeSec: 0, durationSec: 42 }],\n" +
                "                zoomEvents: [{ id: 'z1', fromSec: 14, durationSec: 1.0, scale: 1.08 }, { id: 'z2', fromSec: 28, durationSec: 1.0, scale: 1.12 }]",
        )
        val s4 = ReanimateEditorialGuard.auditWorkspace(workspaceFor(cinema42WithBeats))
        assertEquals(100, s4.score)
        assertTrue(s4.advisories.isEmpty())
    }

    @Test
    fun editorialGuard_ignoresCommentedDefaultEdlPrefixAndStringLiteralGenre() {
        val trickyEdl = """
            // DEFAULT_EDL = { genreProfile: 'cinematic', clips: [] }
            export const DEFAULT_EDL_BACKUP = {
              genreProfile: 'cinematic',
              clips: []
            };
            export const DEFAULT_EDL: { version: number; clips: unknown[] } = {
              version: 1,
              clips: [
                {
                  id: 'string_trick',
                  title: "How genreProfile: 'cinematic' works",
                  surfaceTheme: 'dark',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val report = ReanimateEditorialGuard.auditEdl(trickyEdl)
        assertTrue(
            "Expected commented DEFAULT_EDL, DEFAULT_EDL_BACKUP, and string literal not to suppress default 22s, got: ${report.advisories}",
            report.advisories.any { it.contains("'string_trick'") && it.contains("ambang 22s") },
        )
    }

    @Test
    fun workspaceVerifyTool_surfacesGenreAwareEditorialAuditAcrossAllThreePaths() = runBlocking {
        val http = OkHttpClient()
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
            activeCalls = mutableSetOf(),
        )
        val (baseWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Roleplay QA Verification",
            port = 5173,
        )
        val memeEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              fps: 30,
              activeClipId: 'm1',
              clips: [{
                id: 'm1',
                title: 'Quick Joke',
                genreProfile: 'meme',
                surfaceTheme: 'dark',
                segments: [{ id: 's1', sourcePath: 'clips/m.mp4', trimBeforeSec: 0, durationSec: 20 }]
              }]
            };
        """.trimIndent()
        val memeWs = baseWs.copy(
            files = baseWs.files + ("src/remotion/edl.ts" to WorkspaceFile("src/remotion/edl.ts", memeEdl, "typescript")),
        )
        val baseCtx = HarnessToolContext(
            runtime = runtime,
            workspace = memeWs,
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

        // static & self_review tool paths surface meme 20s advisory (ambang 18s)
        val staticRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = baseCtx,
        )
        val selfReviewRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_self_review",
            args = JSONObject(),
            ctx = baseCtx,
        )
        listOf(
            "static" to staticRes,
            "self_review" to selfReviewRes,
        ).forEach { (label, res) ->
            val audit = res.json.getJSONObject("editorialAudit")
            val adv = audit.getJSONArray("advisories").toString()
            assertEquals("[$label] expected meme 20s score=85", 85, audit.getInt("score"))
            assertTrue("[$label] expected ambang 18s in $adv", adv.contains("ambang 18s"))
        }

        // checkType=all without DAYTONA_API_KEY reports honest missing-key error (no fake pass)
        val allRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "all"),
            ctx = baseCtx,
        )
        assertFalse(allRes.ok)
        assertTrue(allRes.json.optString("error").contains("DAYTONA_API_KEY"))

        // Switching to cinematic 32s clears the advisory cleanly through the real tool
        val cinemaEdl = memeEdl
            .replace("'meme'", "'cinematic'")
            .replace("durationSec: 20", "durationSec: 32")
        val cinemaWs = baseWs.copy(
            files = baseWs.files + ("src/remotion/edl.ts" to WorkspaceFile("src/remotion/edl.ts", cinemaEdl, "typescript")),
        )
        val cinemaRes = WorkspaceVerifyProjectTool.execute(
            toolName = "workspace_verify_project",
            args = JSONObject().put("checkType", "static"),
            ctx = baseCtx.copy(workspace = cinemaWs),
        )
        val cinemaAudit = cinemaRes.json.getJSONObject("editorialAudit")
        assertEquals(100, cinemaAudit.getInt("score"))
        assertEquals(0, cinemaAudit.getInt("advisoryCount"))
    }

    @Test
    fun editorialGuard_isolatesSurfaceThemeMaskCommentsAndNestedGenreProps() {
        // 1. Sibling clip surfaceTheme must NOT suppress low_finishing_variation on a raw 25s clip,
        //    and commented doc-level surfaceTheme must also be ignored.
        val crossClipThemeEdl = """
            // surfaceTheme: 'dark'
            export const DEFAULT_EDL = {
              version: 1,
              // surfaceTheme: 'editorial-ink',
              clips: [
                {
                  id: 'polished_clip',
                  surfaceTheme: 'dark',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 15 }]
                },
                {
                  id: 'raw_sibling',
                  segments: [{ id: 's2', sourcePath: 'clips/b.mp4', trimBeforeSec: 0, durationSec: 25 }]
                }
              ]
            };
        """.trimIndent()
        val themeReport = ReanimateEditorialGuard.auditEdl(crossClipThemeEdl)
        assertTrue(
            "Expected raw_sibling to trigger tanpa surfaceTheme without leaking polished_clip's theme, got: ${themeReport.advisories}",
            themeReport.advisories.any { it.contains("'raw_sibling'") && it.contains("tanpa surfaceTheme") },
        )

        // 2. Real doc-level surfaceTheme DOES satisfy low_finishing_variation on child clip
        val realDocThemeEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              surfaceTheme: 'editorial-ink',
              clips: [
                {
                  id: 'doc_themed_clip',
                  genreProfile: 'cinematic',
                  segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 32 }]
                }
              ]
            };
        """.trimIndent()
        assertTrue(ReanimateEditorialGuard.auditEdl(realDocThemeEdl).advisories.isEmpty())

        // 3. Commented foregroundMaskPath + grid-2 must NOT trigger unsynced_grid_mask false positive
        val commentedMaskEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              // foregroundMaskPath: 'clips/fg.webm',
              /* wideShotLayout: 'grid-2' */
              clips: [{
                id: 'clean_short',
                surfaceTheme: 'dark',
                segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 10 }]
              }]
            };
        """.trimIndent()
        val maskReport = ReanimateEditorialGuard.auditEdl(
            commentedMaskEdl,
            clipCompositorContent = "export const ClipCompositor = () => null;",
        )
        assertEquals(100, maskReport.score)
        assertTrue(maskReport.advisories.isEmpty())

        // 4. Nested genreProfile inside directorOverride/segments must NOT override missing clip-level genreProfile
        val nestedGenreEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [{
                id: 'nested_trick',
                surfaceTheme: 'dark',
                directorOverride: { genreProfile: 'cinematic' },
                segments: [{ id: 's1', sourcePath: 'clips/a.mp4', genreProfile: 'cinematic', trimBeforeSec: 0, durationSec: 25 }]
              }]
            };
        """.trimIndent()
        val nestedReport = ReanimateEditorialGuard.auditEdl(nestedGenreEdl)
        assertTrue(
            "Expected nested genreProfile not to override clip top-level default (22s), got: ${nestedReport.advisories}",
            nestedReport.advisories.any { it.contains("'nested_trick'") && it.contains("ambang 22s") },
        )

        // 5. Block comment directly between tokens and URL string literal must not corrupt parsing
        val urlAndBlockCommentEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [{
                id: 'url_clip',/*note*/genreProfile: 'cinematic',
                surfaceTheme: 'editorial-ink',
                segments: [{ id: 's1', sourcePath: 'https://cdn.example.com/v.mp4', trimBeforeSec: 0, durationSec: 32 }]
              }]
            };
        """.trimIndent()
        val urlReport = ReanimateEditorialGuard.auditEdl(urlAndBlockCommentEdl)
        assertEquals(100, urlReport.score)
        assertTrue(urlReport.advisories.isEmpty())

        // 6. Opening guidance in section 4 aligns with Dual Instinct (no unconditional hook override)
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("Opening kuat sesuai konteks"))

        // 7. Trailing doc-level genreProfile & surfaceTheme declared AFTER clips[] still apply
        val trailingDocEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [{
                id: 'trailing_clip',
                segments: [{ id: 's1', sourcePath: 'clips/a.mp4', trimBeforeSec: 0, durationSec: 32 }]
              }],
              genreProfile: 'cinematic',
              surfaceTheme: 'editorial-ink'
            };
        """.trimIndent()
        val trailingReport = ReanimateEditorialGuard.auditEdl(trailingDocEdl)
        assertEquals(100, trailingReport.score)
        assertTrue("Expected trailing doc-level cinematic+surfaceTheme to clear advisories, got: ${trailingReport.advisories}", trailingReport.advisories.isEmpty())

        // 8. Positive regression guard: real uncommented foregroundMaskPath + grid-2 without renderMaskTile STILL flags -20
        val realUnsyncedMaskEdl = """
            export const DEFAULT_EDL = {
              version: 1,
              clips: [{
                id: 'unsynced_short',
                surfaceTheme: 'dark',
                wideShotLayout: 'grid-2',
                segments: [{ id: 's1', sourcePath: 'clips/a.mp4', foregroundMaskPath: 'clips/fg.webm', trimBeforeSec: 0, durationSec: 8 }]
              }]
            };
        """.trimIndent()
        val realMaskReport = ReanimateEditorialGuard.auditEdl(
            realUnsyncedMaskEdl,
            clipCompositorContent = "export const ClipCompositor = () => null;",
        )
        assertEquals(80, realMaskReport.score)
        assertTrue(realMaskReport.advisories.any { it.contains("renderMaskTile") })
    }
}
