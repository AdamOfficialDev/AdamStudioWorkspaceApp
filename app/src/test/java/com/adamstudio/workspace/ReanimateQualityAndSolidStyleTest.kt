package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.data.remote.resolveRequestedRemotionRenderScale
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class ReanimateQualityAndSolidStyleTest {

    @Test
    fun resolveRequestedRemotionRenderScaleEnforcesFullHdForFinalVideos() {
        assertEquals(
            1.0,
            resolveRequestedRemotionRenderScale(
                requestedScale = 0.5,
                renderType = "video",
                codec = "h264",
                latestUserPrompt = "Buatkan video podcast 9:16 editorial",
            ),
            0.001,
        )
        assertEquals(
            0.5,
            resolveRequestedRemotionRenderScale(
                requestedScale = 0.5,
                renderType = "video",
                codec = "h264",
                latestUserPrompt = "Render draft 540p cepat dulu buat cek",
            ),
            0.001,
        )
        assertEquals(
            0.5,
            resolveRequestedRemotionRenderScale(
                requestedScale = 0.5,
                renderType = "still",
                codec = "png",
                latestUserPrompt = "Buatkan video podcast 9:16",
            ),
            0.001,
        )
        assertEquals(
            0.5,
            resolveRequestedRemotionRenderScale(
                requestedScale = 0.5,
                renderType = "video",
                codec = "gif",
                latestUserPrompt = "Export gif pendek",
            ),
            0.001,
        )
        assertEquals(
            1.0,
            resolveRequestedRemotionRenderScale(
                requestedScale = Double.NaN,
                renderType = "video",
                codec = "h264",
                latestUserPrompt = "Render final",
            ),
            0.001,
        )
    }

    @Test
    fun renderRemotionVideoInSandboxEmitsYuv420pPixelFormat() {
        val capturedCommands = CopyOnWriteArrayList<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-rem-yuv") -> """{"id":"sb-rem-yuv","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=remp:888"
                            cmd.contains("__ADAM_DONE__") ->
                                "__ADAM_DONE__=0\n__ADAM_TOTAL__=32\n__ADAM_OFFSET__=32\n__ADAM_LOG_DELTA__\n" +
                                    "__ADAM_REMOTION_META__={\"fileName\":\"mainvideo.mp4\",\"sizeBytes\":3200000}\n"
                            else -> ""
                        }
                        JSONObject().put("exitCode", 0).put("result", res).toString()
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Solid HD Reel",
            port = 5173,
        )
        val syncedWs = ws.copy(
            daytonaSandboxId = "sb-rem-yuv",
            vmBacked = true,
            files = emptyMap(),
        )
        val result = runBlocking {
            DaytonaClient(mockHttp).renderRemotionVideoInSandbox(
                workspace = syncedWs,
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                scale = 1.0,
                apiKey = "dt_mock",
            )
        }
        assertTrue("Expected mock render ok=true, got: ${result.message}", result.ok)
        val launchCmd = capturedCommands.firstOrNull { it.contains("npx remotion") }
            ?: error("Expected Remotion launch command")
        assertTrue("Must emit --pixel-format=yuv420p", launchCmd.contains("--pixel-format=yuv420p"))
        assertTrue("Must keep --crf=18", launchCmd.contains("--crf=18"))
    }

    @Test
    fun viteConfigTemplateAndMediaBridgeUseYuv420pAndCrf17() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "HD Check",
            port = 5173,
        )
        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        assertTrue("vite.config.ts must pass --pixel-format=yuv420p", viteConfig.contains("'--pixel-format=yuv420p'"))

        val mediaBridgeFile = File("src/main/java/com/adamstudio/workspace/data/remote/DaytonaMediaBridgeOps.kt")
        assertTrue("DaytonaMediaBridgeOps.kt should exist", mediaBridgeFile.exists())
        val bridgeSource = mediaBridgeFile.readText()
        assertTrue("cut_clip intermediate CRF should be 17", bridgeSource.contains("'-crf', '17'"))
    }

    @Test
    fun scaffoldedRemotionTemplatesPassStrictSolidModeWithZeroColoredGradients() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Solid Motion",
            port = 5173,
        )
        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = ws.files,
            allowGradients = true,
            forbidGradients = false,
            strictSolidRemotion = true,
        )
        assertTrue("Scaffolded Remotion workspace must pass verification: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertFalse(
            "Scaffolded Remotion templates must have zero colored gradient warnings, got: $warnings",
            warnings.any { it.toString().contains("gradasi", ignoreCase = true) },
        )

        // Verify strictSolidRemotion catches colored gradients added under src/remotion/
        val pollutedFiles = ws.files.toMutableMap()
        pollutedFiles["src/remotion/CustomCard.tsx"] = WorkspaceFile(
            path = "src/remotion/CustomCard.tsx",
            language = "tsx",
            content = "export const CustomCard = () => <div style={{ background: 'linear-gradient(90deg, #facc15, #ef4444)' }} />;",
        )
        val (_, pollutedReport) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = pollutedFiles,
            allowGradients = true,
            forbidGradients = false,
            strictSolidRemotion = true,
        )
        val pollutedWarnings = pollutedReport["warnings"] as? List<*> ?: emptyList<Any>()
        assertTrue(
            "strictSolidRemotion must warn on colored gradient in src/remotion/",
            pollutedWarnings.any { it.toString().contains("CustomCard.tsx") && it.toString().contains("gradasi", ignoreCase = true) },
        )
    }

    @Test
    fun directorTemplateExportsAndCallsMergeHyphenatedCaptionCues() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Caption Merge",
            port = 5173,
        )
        val director = ws.files["src/remotion/director.ts"]?.content.orEmpty()
        assertTrue("director.ts must export mergeHyphenatedCaptionCues", director.contains("export function mergeHyphenatedCaptionCues"))
        assertTrue("buildCaptionPages must call mergeHyphenatedCaptionCues", director.contains("mergeHyphenatedCaptionCues(cues)"))
        assertTrue("mergeHyphenatedCaptionCues must drop standalone '-'", director.contains("token === '-'"))
        assertTrue("mergeHyphenatedCaptionCues must merge hyphen-prefixed tokens", director.contains("token.startsWith('-')"))
    }

    @Test
    fun reanimatePromptsEnforceSolidFirstFullHdDynamicFramingAndFullHarnessChecklist() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("WARNA SOLID-FIRST"))
        assertTrue(skill.contains("scale=1.0"))
        assertTrue(skill.contains("yuv420p"))
        assertTrue(skill.contains("ATURAN FRAMING DINAMIS PER-SHOT"))
        assertTrue(skill.contains("4:5"))
        assertTrue(skill.contains("CHECKLIST AKTIVASI 100% HARNESS REANIMATE"))
        assertTrue(skill.contains("framed `16:9`"))

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Edit video podcast lucu ini untuk TikTok",
            workspace = null,
            githubProject = null,
        ).systemSection
        assertTrue(routed.contains("SOLID-FIRST"))
        assertTrue(routed.contains("FRAMING DINAMIS"))
        assertTrue(routed.contains("scale=1.0"))
        assertTrue(routed.contains("yuv420p"))
    }
}
