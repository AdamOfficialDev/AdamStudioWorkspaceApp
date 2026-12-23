package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.buildSubjectIsolateScript
import com.adamstudio.workspace.data.remote.parseSubjectIsolateOutput
import com.adamstudio.workspace.data.remote.sanitizeMaskOutputName
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class ReanimateDepthAndGlassTest {

    @Test
    fun sanitizeMaskOutputNameForcesWebmAndStripsTraversal() {
        assertEquals("clip_01_fg.webm", sanitizeMaskOutputName("../evil/clip_01_fg.mp4"))
        assertEquals("clip_fg_mask.webm", sanitizeMaskOutputName("   "))
        assertEquals("hero_cut.webm", sanitizeMaskOutputName("hero cut.mov"))
        val longName = "a".repeat(120) + ".mp4"
        val sanitized = sanitizeMaskOutputName(longName)
        assertTrue(sanitized.endsWith(".webm"))
        assertTrue(sanitized.length <= 69)
    }

    @Test
    fun buildSubjectIsolateScriptUsesVerifiedMediaPipeAndVp9AlphaContract() {
        val enc = Base64.getEncoder()
        val srcB64 = enc.encodeToString("/home/user/public/clips/clip_01.mp4".toByteArray(StandardCharsets.UTF_8))
        val outB64 = enc.encodeToString("public/clips/clip_01_fg.webm".toByteArray(StandardCharsets.UTF_8))
        val proxyB64 = enc.encodeToString("public/clips/clip_01_fg_proxy.webm".toByteArray(StandardCharsets.UTF_8))

        val script = buildSubjectIsolateScript(
            remotePathB64 = srcB64,
            outputRelPathB64 = outB64,
            proxyRelPathB64 = proxyB64,
            startSec = 1.5,
            endSec = 6.0,
            fps = 30,
            maxWidth = 1080,
            threshold = 0.52,
            makeProxy = true,
        )
        assertTrue(script.contains("selfie_segmenter/float16/latest/selfie_segmenter.tflite"))
        assertTrue(script.contains("mp_vision.ImageSegmenterOptions"))
        assertTrue(script.contains("libvpx-vp9"))
        assertTrue(script.contains("yuva420p"))
        assertTrue(script.contains("-auto-alt-ref"))
        assertTrue(script.contains("make_proxy = True"))

        val noProxyScript = buildSubjectIsolateScript(
            remotePathB64 = srcB64,
            outputRelPathB64 = outB64,
            proxyRelPathB64 = null,
            makeProxy = false,
        )
        assertTrue(noProxyScript.contains("make_proxy = False"))
    }

    @Test
    fun parseSubjectIsolateOutputHandlesSuccessAndHonestErrors() {
        val okRaw = """
            noise before
            __ADAM_MASK_START__
            {"remotePath":"/home/u/c.mp4","outputRelPath":"public/clips/c_fg.webm","proxyRelPath":"","backend":"mediapipe-tasks-selfie-segmenter","width":1080,"height":1920,"fps":30,"frameCount":90,"durationSec":3.0,"outputSizeBytes":245120}
            __ADAM_MASK_END__
        """.trimIndent()
        val parsed = parseSubjectIsolateOutput(okRaw).getOrThrow()
        assertEquals("public/clips/c_fg.webm", parsed.outputRelPath)
        assertNull(parsed.proxyRelPath)
        assertEquals(90, parsed.frameCount)
        assertEquals(1080, parsed.width)

        val errRaw = "Preparing...\nERROR: MediaPipe Selfie Segmenter gagal diinisialisasi: offline"
        val errRes = parseSubjectIsolateOutput(errRaw)
        assertTrue(errRes.isFailure)
        assertTrue(errRes.exceptionOrNull()?.message.orEmpty().contains("gagal diinisialisasi"))

        assertTrue(parseSubjectIsolateOutput("   ").isFailure)
    }

    @Test
    fun sandboxVideoClipperExposesIsolateSubjectAndTracksMutationGate() {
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
        assertTrue(decl.contains("isolate_subject"))

        val isolateArgs = JSONObject().put("action", "isolate_subject").put("outputName", "hero_fg.webm")
        assertTrue(SandboxVideoClipperTool.isMutating("sandbox_video_clipper", isolateArgs))
        assertFalse(SandboxVideoClipperTool.isReadOnly("sandbox_video_clipper", isolateArgs))
        assertFalse(SandboxVideoClipperTool.isParallelizable("sandbox_video_clipper", isolateArgs))
        assertTrue(isActionAwareMutatingToolCall("sandbox_video_clipper", isolateArgs))
        assertEquals("mask hero_fg.webm", SandboxVideoClipperTool.summarizeArgs("sandbox_video_clipper", isolateArgs))

        val tracker = BehavioralVerificationTracker(isReanimateMode = true)
        tracker.recordToolOutcome(
            toolName = "sandbox_video_clipper",
            args = isolateArgs,
            result = AgentToolResult(true, JSONObject().put("ok", true).put("outputRelPath", "public/clips/hero_fg.webm")),
        )
        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.touchedRemotionInRun)
        assertTrue(tracker.clipperCutInRun)
        assertFalse(tracker.remotionRenderedVideoInRun)
    }

    @Test
    fun remotionTemplatesIncludeDepthSandwichAndStrictSolidLiquidGlass() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Depth Glass Test",
            port = 5173,
        )
        val edlTs = ws.files.getValue("src/remotion/edl.ts").content
        val cutawaysTsx = ws.files.getValue("src/remotion/MotionCutaways.tsx").content
        val compositorTsx = ws.files.getValue("src/remotion/ClipCompositor.tsx").content

        assertTrue(edlTs.contains("foregroundMaskPath?: string;"))
        assertTrue(edlTs.contains("'depth-poster'"))
        assertTrue(edlTs.contains("layer?: 'front' | 'behind-subject';"))
        assertTrue(edlTs.contains("surfaceStyle?: 'solid' | 'liquid-glass';"))

        assertTrue(cutawaysTsx.contains("buildLiquidGlassStyle"))
        assertTrue(cutawaysTsx.contains("LiquidGlassSheen"))
        assertTrue(cutawaysTsx.contains("title.layout === 'depth-poster'"))

        assertTrue(compositorTsx.contains("behindSubjectTitles"))
        assertTrue(compositorTsx.contains("foregroundMaskNodes"))
        assertTrue(compositorTsx.contains("transparent"))

        val forbidden = listOf("blur(", "backdropFilter", "feGaussianBlur", "mixBlendMode", "playbackRate={0}")
        listOf("edl.ts" to edlTs, "MotionCutaways.tsx" to cutawaysTsx, "ClipCompositor.tsx" to compositorTsx)
            .forEach { (name, src) ->
                forbidden.forEach { bad ->
                    assertFalse("Forbidden '$bad' found in $name", src.contains(bad))
                }
            }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            strictSolidRemotion = true,
        )
        assertTrue("Remotion template must pass strict solid verify: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue("Expected zero warnings under strictSolidRemotion, got: $warnings", warnings.isEmpty())

        val prompt = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(prompt.contains("isolate_subject"))
        assertTrue(prompt.contains("depth-poster"))
        assertTrue(prompt.contains("behind-subject"))
        assertTrue(prompt.contains("liquid-glass"))
    }
}
