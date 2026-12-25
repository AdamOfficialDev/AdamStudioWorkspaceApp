package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.data.remote.ALLOWED_WHISPER_MODELS
import com.adamstudio.workspace.data.remote.WhisperWord
import com.adamstudio.workspace.data.remote.buildExtractSpeechMp3B64Script
import com.adamstudio.workspace.data.remote.buildWhisperTranscribeScript
import com.adamstudio.workspace.data.remote.parseSpeechMp3Base64Output
import com.adamstudio.workspace.data.remote.parseWhisperOutput
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class ReanimateFreeWillMotionTest {

    private fun scaffoldRemotionWorkspace(): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Reanimate Free Will Demo",
            port = 5173,
        )
        return ws
    }

    private fun scaffoldRemotionFiles(): Map<String, String> =
        scaffoldRemotionWorkspace().files.mapValues { (_, f) -> f.content }

    @Test
    fun motionCutawaysTemplate_isScaffoldedCpuSafeAndSupportsAllHybridLayers() {
        val files = scaffoldRemotionFiles()
        val motionTsx = files["src/remotion/MotionCutaways.tsx"]
        assertNotNull("src/remotion/MotionCutaways.tsx must be scaffolded", motionTsx)
        val content = motionTsx!!

        listOf(
            "export interface CustomCutawayProps",
            "export const CutawaySceneOverlay",
            "export const KineticTitleOverlay",
            "export const BeatEffectOverlay",
            "export const ClipProgressBar",
            "evolvePath",
            "fitTextToWidth",
            "resolveCutawayEnvelope",
            "scene.kind === 'steps'",
            "scene.kind === 'stat'",
            "scene.kind === 'compare'",
            "scene.kind === 'quote'",
            "scene.kind === 'bar-chart'",
            "scene.kind === 'custom'",
            "title.layout === 'hero-stat'",
            "title.layout === 'split'",
            "title.layout === 'lower-third'",
            "title.layout === 'chapter'",
            "effect.kind === 'flash-cut'",
            "effect.kind === 'mood-tint'",
            "effect.kind === 'vignette-pulse'",
            "bars-snap",
        ).forEach { token ->
            assertTrue("MotionCutaways.tsx missing '$token'", content.contains(token))
        }

        // Strict CPU-safe & anti-deprecation checks
        assertFalse("Must not use backdropFilter", content.contains("backdropFilter"))
        assertFalse("Must not use feGaussianBlur", content.contains("feGaussianBlur"))
        assertFalse("Must not use filter: blur", content.contains("blur("))
        assertFalse("Must not use mixBlendMode", content.contains("mixBlendMode"))
        assertFalse("Must not use deprecated startFrom", content.contains("startFrom="))
        assertFalse("Must not use deprecated endAt", content.contains("endAt="))
        assertEquals(0, WorkspaceToolHelpers.countGarishMultiStopGradients(content))
        assertFalse(Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(content))
    }

    @Test
    fun directorAndEdlTemplates_supportOverridesStyleArchetypesAndTransitions() {
        val files = scaffoldRemotionFiles()
        val directorTs = files["src/remotion/director.ts"].orEmpty()
        val edlTs = files["src/remotion/edl.ts"].orEmpty()

        listOf(
            "export type DirectorProfileOverride",
            "export function resolveEffectiveDirectorProfile(",
            "export const STYLE_ARCHETYPES",
            "comedy-podcast",
            "politics-news",
            "motivation",
            "explainer-tech",
            "storytelling",
            "product-promo",
        ).forEach { token ->
            assertTrue("director.ts missing '$token'", directorTs.contains(token))
        }

        listOf(
            "export type EdlSegmentTransition",
            "export interface EdlColorGrade",
            "export interface EdlCutawayScene",
            "export interface EdlKineticTitle",
            "export interface EdlBeatEffect",
            "directorOverride?: DirectorProfileOverride;",
            "cutaways?: EdlCutawayScene[];",
            "kineticTitles?: EdlKineticTitle[];",
            "beatEffects?: EdlBeatEffect[];",
            "colorGrade?: EdlColorGrade;",
            "showProgressBar?: boolean;",
            "export function resolveColorGradeFilter(",
            "export function resolveSegmentTransitionVisual(",
            "export function resolveCutawayEnvelope(",
        ).forEach { token ->
            assertTrue("edl.ts missing '$token'", edlTs.contains(token))
        }
        assertFalse("edl.ts must not emit CSS blur filters", edlTs.contains("blur("))
    }

    @Test
    fun clipCompositorAndMainVideo_wireFourHybridLayersAndCustomCutawayRegistry() {
        val files = scaffoldRemotionFiles()
        val compTsx = files["src/remotion/ClipCompositor.tsx"].orEmpty()
        val mainTsx = files["src/remotion/MainVideo.tsx"].orEmpty()

        listOf(
            "resolveEffectiveDirectorProfile",
            "resolveColorGradeFilter",
            "resolveSegmentTransitionVisual",
            "CutawaySceneOverlay",
            "BeatEffectOverlay",
            "KineticTitleOverlay",
            "ClipProgressBar",
            "customCutaways",
        ).forEach { token ->
            assertTrue("ClipCompositor.tsx missing '$token'", compTsx.contains(token))
        }

        assertTrue(mainTsx.contains("export const CUSTOM_CUTAWAYS"))
        assertTrue(mainTsx.contains("customCutaways={CUSTOM_CUTAWAYS}"))

        // Ensure complete scaffold still passes WorkspaceToolHelpers verification
        val ws = scaffoldRemotionWorkspace()
        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("Reanimate 2.0 scaffold failed verification: $report", ok)
    }

    @Test
    fun reanimatePrompts_documentFreeWillRoleplayHybridFfmpegAndMultiFrameQa() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "ROLEPLAY & MENTAL MODEL",
            "Creative Motion Director, Lead Video Editor & Remotion Studio Engineer",
            "MULTI-FRAME VISUAL QA",
            "2–3 titik kunci",
            "directorOverride",
            "CUSTOM_CUTAWAYS",
            "STYLE_ARCHETYPES",
            "Podcast Lucu",
            "Podcast Politik",
            "Motivasi / Edukasi",
            "HYBRID FFMPEG MEDIA POLISH",
            "eq=contrast=",
            "tpad=stop_mode=clone",
            "setpts=PTS/",
            "acompressor=",
            "ADAPTIVE FREE WILL ECOSYSTEM",
            "sandbox_install_packages",
            "web_research",
            "recharts",
            "katex",
            "shiki",
            "@remotion/rive",
            "100% ADAPTIVE FREE WILL",
        ).forEach { token ->
            assertTrue("buildReanimateSkill() missing '$token'", skill.contains(token))
        }
        assertFalse("buildReanimateSkill() should not reference freehand", skill.contains("freehand", ignoreCase = true))

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Editkan podcast lucu ini jadi klip TikTok dengan motion graphic",
            workspace = null,
            githubProject = null,
        )
        assertTrue(routed.systemSection.contains("Adaptive Free Will Penuh"))
        assertTrue(routed.systemSection.contains("FREE WILL HYBRID CONTRACT"))
        assertTrue(routed.systemSection.contains("CUSTOM_CUTAWAYS"))
        assertTrue(routed.systemSection.contains("directorOverride"))
        assertTrue(routed.systemSection.contains("MotionCutaways.tsx"))

        val emergentPreset = PersonaCatalog.PRESETS.first { it.id == "emergent" }
        assertTrue(emergentPreset.systemInstruction.contains("Roleplay & Mental Model"))
        assertTrue(emergentPreset.systemInstruction.contains("Adaptive Free Will"))
        val reanimatePreset = PersonaCatalog.PRESETS.first { it.id == "reanimate" }
        assertTrue(reanimatePreset.systemInstruction.contains("Roleplay & Mental Model"))
        assertTrue(reanimatePreset.systemInstruction.contains("Adaptive Free Will"))
    }

    @Test
    fun directorOverride_isPropagatedToCaptionPagesCameraAndBgmDucking() {
        val files = scaffoldRemotionFiles()
        val directorTs = files["src/remotion/director.ts"].orEmpty()
        val compTsx = files["src/remotion/ClipCompositor.tsx"].orEmpty()
        val edlTs = files["src/remotion/edl.ts"].orEmpty()
        val mainTsx = files["src/remotion/MainVideo.tsx"].orEmpty()

        // 1. buildCaptionPages accepts override and resolves effective profile
        assertTrue(directorTs.contains("override?: DirectorProfileOverride"))
        assertTrue(directorTs.contains("const profile = resolveEffectiveDirectorProfile(genre, override);"))
        assertTrue(compTsx.contains("effectiveDirectorOverride"))
        assertTrue(compTsx.contains("clip?.directorOverride"))
        assertTrue(compTsx.contains("buildCaptionPages(effectiveCaptions, effectiveGenre, effectiveDirectorOverride)"))

        // 2. computeEdlCameraState uses resolveEffectiveDirectorProfile
        assertTrue(edlTs.contains("resolveEffectiveDirectorProfile(clip?.genreProfile, clip?.directorOverride)"))
        assertFalse(edlTs.contains("getDirectorProfile(clip?.genreProfile)"))

        // 3. EdlClipMainVideo uses resolveEffectiveDirectorProfile with merged effectiveDirectorOverride for bgmDuckFactor
        assertTrue(mainTsx.contains("effectiveDirectorOverride"))
        assertTrue(mainTsx.contains("clip.directorOverride"))
        assertTrue(mainTsx.contains("resolveEffectiveDirectorProfile(\n    props.genreProfile ?? clip.genreProfile,\n    effectiveDirectorOverride,"))
        assertFalse(mainTsx.contains("getDirectorProfile(props.genreProfile ?? clip.genreProfile)"))
    }

    @Test
    fun autoCaptionPipeline_whisperScriptsPassBashSyntaxAndExposeAccuracyControls() {
        assertTrue(ALLOWED_WHISPER_MODELS.containsAll(listOf("tiny", "base", "small", "medium", "large-v3-turbo")))
        val pathB64 = Base64.getEncoder().encodeToString("/home/daytona/.adam-media/podcast lucu's.mp4".toByteArray(StandardCharsets.UTF_8))
        val whisperScript = buildWhisperTranscribeScript(
            remotePathB64 = pathB64,
            modelName = "large-v3-turbo",
            language = "id",
            startSec = 5.0,
            endSec = 65.0,
            initialPrompt = "Podcast Bareng Budi & Andi, bahasa gaul: gua, lo, gokil!",
        )
        listOf(
            "highpass=f=80,lowpass=f=7600,dynaudnorm=f=150:g=15",
            "'beam_size': 5",
            "'condition_on_previous_text': False",
            "'min_silence_duration_ms': 400",
            "hallucination_silence_threshold=1.5",
            "used_vad_fallback",
            "avgConfidence",
            "lowConfidenceCount",
            "ADAM_INITIAL_PROMPT_B64",
        ).forEach { token ->
            assertTrue("Whisper script missing '$token'", whisperScript.contains(token))
        }
        // Prompt must be safely base64-encoded, not interpolated raw
        assertFalse(whisperScript.contains("Podcast Bareng Budi"))

        val mp3Script = buildExtractSpeechMp3B64Script(pathB64, startSec = 5.0, endSec = 65.0)
        assertTrue(mp3Script.contains("-b:a', '48k'"))
        assertTrue(mp3Script.contains("__ADAM_AUDIO_B64_START__"))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            listOf("whisper" to whisperScript, "mp3" to mp3Script).forEach { (name, script) ->
                val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
                proc.outputStream.bufferedWriter().use { it.write(script) }
                val err = proc.inputStream.bufferedReader().readText()
                assertEquals("$name failed bash -n: $err", 0, proc.waitFor())
            }
        }

        val sampleOut = "__ADAM_WHISPER_START__\n" +
            """{"model":"small","language":"id","languageProbability":0.98,"durationSec":4.5,"text":"Gua suka banget","words":[{"text":"Gua","startSec":0.1,"endSec":0.3,"confidence":0.94},{"text":"suk","startSec":0.35,"endSec":0.6,"confidence":0.42}],"captionsCount":2,"avgConfidence":0.68,"lowConfidenceCount":1,"usedVadFallback":true,"audioPreprocessed":true}""" +
            "\n__ADAM_WHISPER_END__"
        val parsed = parseWhisperOutput(sampleOut).getOrThrow()
        assertEquals("small", parsed.model)
        assertEquals(0.98, parsed.languageProbability, 0.001)
        assertEquals(0.42, parsed.words[1].confidence, 0.001)
        assertEquals(1, parsed.lowConfidenceCount)
        assertTrue(parsed.usedVadFallback)
        assertTrue(parsed.audioPreprocessed)

        val mp3Raw = "ffmpeg ok\n__ADAM_AUDIO_B64_START__\nSUQzBAAAAAAAI1RTU0UAAAAPAAADTGF2ZjYwLjE2LjEwMAAAAAAAAAAAAAAA\n__ADAM_AUDIO_B64_END__"
        assertTrue(parseSpeechMp3Base64Output(mp3Raw).getOrThrow().startsWith("SUQz"))
        assertTrue(parseSpeechMp3Base64Output("missing markers").isFailure)
    }

    @Test
    fun captionProofreadPatches_preserveTimestampsDropHallucinationsAndGuardMassDelete() {
        val original = listOf(
            WhisperWord("Kua", 0.10, 0.32, 0.48),
            WhisperWord("juga", 0.35, 0.55, 0.96),
            WhisperWord("pukis", 0.58, 0.90, 0.35),
            WhisperWord("hmm", 0.95, 1.12, 0.25),
            WhisperWord("banget", 1.15, 1.48, 0.92),
        )
        val fencedJson = """
            ```json
            [
              {"i": 0, "t": "Gua"},
              {"i": 2, "t": "suka"},
              {"i": 3, "t": ""},
              {"i": 99, "t": "ignored"}
            ]
            ```
        """.trimIndent()
        val (patched, count) = SingleTurnAiService.applyCaptionProofreadPatches(original, fencedJson)
        assertEquals(3, count)
        assertEquals(4, patched.size)
        assertEquals("Gua", patched[0].text)
        assertEquals(0.10, patched[0].startSec, 0.001)
        assertEquals(0.32, patched[0].endSec, 0.001)
        assertEquals("suka", patched[2].text)
        assertEquals(0.58, patched[2].startSec, 0.001)
        assertEquals("banget", patched[3].text)

        // Mass deletion (>25%) must be blocked
        val badMassDelete = """[{"i":0,"t":""},{"i":1,"t":""},{"i":2,"t":""}]"""
        val (safeWords, safeCount) = SingleTurnAiService.applyCaptionProofreadPatches(original, badMassDelete)
        assertEquals(0, safeCount)
        assertEquals(5, safeWords.size)
    }
}
