package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.tools.GenerateRemotionAudioTool
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.math.abs

class ReanimateAdaptiveRichEffectsTest {

    private fun hasNonZeroPcmEnergy(wavBytes: ByteArray): Boolean {
        if (wavBytes.size <= 46) return false
        val buf = ByteBuffer.wrap(wavBytes, 44, wavBytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= 2) {
            if (abs(buf.short.toInt()) > 50) return true
        }
        return false
    }

    @Test
    fun remotionAudioGenerator_synthesizesAllNewBgmAndSfxStylesWithValidWavPcm() {
        for (bgmStyle in RemotionAudioGenerator.SUPPORTED_BGM_STYLES) {
            val audio = RemotionAudioGenerator.generateBgmTrack(style = bgmStyle, durationSec = 3.0)
            assertTrue("BGM '$bgmStyle' missing RIFF header", String(audio.wavBytes, 0, 4) == "RIFF")
            assertTrue("BGM '$bgmStyle' too small", audio.wavBytes.size > 44_100)
            assertTrue("BGM '$bgmStyle' has zero PCM energy", hasNonZeroPcmEnergy(audio.wavBytes))
            assertEquals("synthesizer:$bgmStyle", audio.source)
        }

        for (sfxStyle in RemotionAudioGenerator.SUPPORTED_SFX_STYLES) {
            val audio = RemotionAudioGenerator.generateSfxTrack(style = sfxStyle)
            assertTrue("SFX '$sfxStyle' missing RIFF header", String(audio.wavBytes, 0, 4) == "RIFF")
            assertTrue("SFX '$sfxStyle' too small", audio.wavBytes.size > 2_048)
            assertTrue("SFX '$sfxStyle' has zero PCM energy", hasNonZeroPcmEnergy(audio.wavBytes))
            assertEquals("synthesizer:sfx-$sfxStyle", audio.source)
        }
    }

    @Test
    fun generateRemotionAudioTool_declarationExposesNewBgmAndSfxStyles() {
        val caps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = false,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "buatkan efek komedi dan b&w",
            isReanimate = true,
        )
        val decl = GenerateRemotionAudioTool.declaration(caps)
        val styleEnum = decl
            .getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("style")
            .getJSONArray("enum")
        val styles = (0 until styleEnum.length()).map { styleEnum.getString(it) }.toSet()

        assertTrue(styles.containsAll(RemotionAudioGenerator.SUPPORTED_BGM_STYLES))
        assertTrue(styles.containsAll(RemotionAudioGenerator.SUPPORTED_SFX_STYLES))
    }

    @Test
    fun remotionEdlAndOverlays_supportVideoEffectsIntroHookOutroCtaAndPassStrictSolidVerification() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Adaptive Rich Reanimate",
            port = 5173,
        )
        val files = ws.files.mapValues { (_, f) -> f.content }
        val typesTs = files["src/remotion/types.ts"].orEmpty()
        val edlTs = files["src/remotion/edl.ts"].orEmpty()
        val directorTs = files["src/remotion/director.ts"].orEmpty()
        val motionTsx = files["src/remotion/MotionCutaways.tsx"].orEmpty()
        val compTsx = files["src/remotion/ClipCompositor.tsx"].orEmpty()
        val ctaTsx = files["src/remotion/scenes/CtaScene.tsx"].orEmpty()

        assertTrue(typesTs.contains("export const DEFAULT_OFFICIAL_AI_CTA_HANDLE = '@adamofficialai';"))
        assertTrue(typesTs.contains("ctaLabel: 'Ikuti @adamofficialai'"))
        assertTrue(ctaTsx.contains("@adamofficialai"))

        listOf(
            "export type EdlVideoEffectKind",
            "black-and-white",
            "bw-dramatic",
            "bw-to-color-reveal",
            "freeze-reaction",
            "sepia-flashback",
            "warm-nostalgia",
            "red-alert",
            "tension-pulse",
            "glitch-snap",
            "export interface EdlIntroHook",
            "export interface EdlOutroCta",
            "videoEffects?: EdlVideoEffect[];",
            "introHook?: EdlIntroHook;",
            "outroCta?: EdlOutroCta;",
            "export function getEdlContentFrames(",
            "export function getEdlOutroTiming(",
            "export function resolveEdlVideoEffectsState(",
            "export function combineCssFilters(",
        ).forEach { token ->
            assertTrue("edl.ts missing '$token'", edlTs.contains(token))
        }

        listOf(
            "recommendedVideoEffects",
            "defaultIntroStyle",
            "defaultOutroStyle",
            "officialAiCtaHandle: '@adamofficialai'",
        ).forEach { token ->
            assertTrue("director.ts missing '$token'", directorTs.contains(token))
        }

        listOf(
            "export const VideoEffectOverlay",
            "export const IntroHookOverlay",
            "export const OutroCtaOverlay",
            "DEFAULT_OFFICIAL_AI_CTA_HANDLE",
        ).forEach { token ->
            assertTrue("MotionCutaways.tsx missing '$token'", motionTsx.contains(token))
        }

        listOf(
            "VideoEffectOverlay",
            "IntroHookOverlay",
            "OutroCtaOverlay",
            "resolveEdlVideoEffectsState",
            "combineCssFilters",
            "getEdlOutroTiming",
            "getEdlContentFrames",
        ).forEach { token ->
            assertTrue("ClipCompositor.tsx missing '$token'", compTsx.contains(token))
        }

        // Strict CPU-safety checks across all edited Remotion files
        for ((name, content) in listOf(
            "edl.ts" to edlTs,
            "MotionCutaways.tsx" to motionTsx,
            "ClipCompositor.tsx" to compTsx,
        )) {
            assertFalse("$name must not contain blur(", content.contains("blur("))
            assertFalse("$name must not contain backdropFilter", content.contains("backdropFilter"))
            assertFalse("$name must not contain feGaussianBlur", content.contains("feGaussianBlur"))
            assertFalse("$name must not contain mixBlendMode", content.contains("mixBlendMode"))
            assertFalse("$name must not set playbackRate={0}", content.contains("playbackRate={0}"))
        }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            allowGradients = true,
            forbidGradients = false,
            strictSolidRemotion = true,
        )
        assertTrue("Strict solid Remotion verification failed: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings in Remotion scaffold, got: $warnings", warnings.isEmpty())
    }

    @Test
    fun videoClipperCutScript_supportsAudioFxAndVideoFilterPresetsSafely() {
        val enc = Base64.getEncoder()
        val pathB64 = enc.encodeToString("/home/daytona/.adam-media/podcast.mp4".toByteArray(StandardCharsets.UTF_8))
        val outB64 = enc.encodeToString("public/clips/clip_fx.mp4".toByteArray(StandardCharsets.UTF_8))
        val segsB64 = enc.encodeToString("""[{"startSec":1.0,"endSec":6.5}]""".toByteArray(StandardCharsets.UTF_8))

        val scriptBwRadio = buildClipCutNormalizeScript(
            remotePathB64 = pathB64,
            outputRelPathB64 = outB64,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segsB64,
            audioFx = "radio-eq",
            videoFilterPreset = "bw-dramatic",
        )
        assertTrue(scriptBwRadio.contains("highpass=f=340,lowpass=f=3200"))
        assertTrue(scriptBwRadio.contains("hue=s=0,eq=contrast=1.32:brightness=-0.04"))
        assertTrue(scriptBwRadio.contains("'-crf', '17'"))

        val scriptEchoSepia = buildClipCutNormalizeScript(
            remotePathB64 = pathB64,
            outputRelPathB64 = outB64,
            proxyRelPathB64 = null,
            segmentsJsonB64 = segsB64,
            audioFx = "dramatic-echo",
            videoFilterPreset = "sepia-vintage",
        )
        assertTrue(scriptEchoSepia.contains("aecho=0.8:0.85:180|360:0.35|0.18"))
        assertTrue(scriptEchoSepia.contains("colorchannelmixer="))

        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            listOf("bwRadio" to scriptBwRadio, "echoSepia" to scriptEchoSepia).forEach { (label, script) ->
                val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
                proc.outputStream.bufferedWriter().use { it.write(script) }
                val err = proc.inputStream.bufferedReader().readText()
                assertEquals("$label failed bash -n: $err", 0, proc.waitFor())
            }
        }

        val caps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "potong video",
            isReanimate = true,
        )
        val props = SandboxVideoClipperTool.declaration(caps)
            .getJSONObject("parameters")
            .getJSONObject("properties")
        assertNotNull(props.optJSONObject("audioFx"))
        assertNotNull(props.optJSONObject("videoFilterPreset"))
    }

    @Test
    fun adaptiveEditorialDecisionMatrix_replacesRigidChecklistAndSetsDefaultOfficialAiCta() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "@adamofficialai",
            "Matriks Keputusan Editorial",
            "Video Hybrid / Campuran",
            "WAJIB",
            "OPSIONAL",
            "DILARANG",
            "videoEffects[]",
            "black-and-white",
            "bw-dramatic",
            "bw-to-color-reveal",
            "freeze-reaction",
            "sepia-flashback",
            "red-alert",
            "glitch-snap",
            "introHook",
            "outroCta",
            "comedy-quirky",
            "investigative-tension",
            "motivation-piano-drive",
            "vine-boom",
            "record-scratch",
            "sad-deflate",
            "rimshot",
            "news-stinger",
            "radio-eq",
        ).forEach { token ->
            assertTrue("buildReanimateSkill() missing '$token'", skill.contains(token))
        }

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan editan podcast lucu pakai efek black and white di punchline",
            workspace = null,
            githubProject = null,
        ).systemSection
        assertTrue(routed.contains("@adamofficialai"))
        assertTrue(routed.contains("videoEffects"))
        assertTrue(routed.contains("introHook"))
        assertTrue(routed.contains("outroCta"))
    }
}
