package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReanimateModeTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun builderModeReanimateSerializesAndUsesEmergentHarness() {
        val conv = Conversation(
            id = "conv-rem-1",
            title = "TikTok Hook",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.REANIMATE,
        )
        val encoded = json.encodeToString(conv)
        assertTrue(encoded.contains("\"builderMode\":\"reanimate\""))

        val decoded = json.decodeFromString<Conversation>(encoded)
        assertEquals(BuilderMode.REANIMATE, decoded.builderMode)
        assertTrue(decoded.builderMode.usesEmergentHarness)
        assertTrue(BuilderMode.EMERGENT.usesEmergentHarness)
        assertFalse(BuilderMode.CHAT.usesEmergentHarness)
        assertTrue(StudioFormatUtils.convIsReanimate(decoded))
        assertFalse(StudioFormatUtils.convIsEmergent(decoded))
        assertTrue(SidebarFilter.entries.contains(SidebarFilter.REANIMATE))
    }

    @Test
    fun artifactEngineDetectsRemotionTsxAndReanimateBlocks() {
        val markdown = """
            Berikut komposisi Remotion TSX:

            ```tsx
            import React from 'react';
            import { AbsoluteFill, Sequence, useCurrentFrame, spring, interpolate } from 'remotion';

            export const MainComposition = () => {
              const frame = useCurrentFrame();
              const s = spring({ frame, fps: 30 });
              const opacity = interpolate(frame, [0, 15], [0, 1], { extrapolateRight: 'clamp' });
              return (
                <AbsoluteFill style={{ opacity }}>
                  <Sequence from={0} durationInFrames={60} name="Hook">
                    <div>Viral TikTok Motion {s}</div>
                  </Sequence>
                </AbsoluteFill>
              );
            };
            ```
        """.trimIndent()

        val artifacts = ArtifactEngine.extractArtifactsFromMarkdown("msg-1", markdown)
        assertEquals(1, artifacts.size)
        val remotion = artifacts.first()
        assertEquals("reanimate", remotion.kind)
        assertEquals("tsx", remotion.language)
        assertTrue(ArtifactEngine.isRemotionCode("tsx", remotion.content))
        assertEquals("tsx", ArtifactEngine.getExtensionForLanguage("reanimate"))
    }

    @Test
    fun artifactEngineWrapsRemotionCodeInInteractiveStudioPlayer() {
        val tsxArtifact = ArtifactItem(
            id = "art-1",
            title = "Remotion Reel #1",
            language = "tsx",
            kind = "reanimate",
            content = """
                import { AbsoluteFill, Sequence, useCurrentFrame, spring } from 'remotion';
                export const compositionConfig = { fps: 30, durationInFrames: 150, defaultAspect: '9:16' };
                export const MainComposition = () => {
                  const frame = useCurrentFrame();
                  return <AbsoluteFill><Sequence from={0} durationInFrames={60} name="Intro">{frame}</Sequence></AbsoluteFill>;
                };
            """.trimIndent(),
        )

        val previewHtml = ArtifactEngine.buildPreviewHtml(tsxArtifact, isDarkBg = true)
        assertTrue(previewHtml.contains("data-aspect=\"9:16\""))
        assertTrue(previewHtml.contains("data-aspect=\"16:9\""))
        assertTrue(previewHtml.contains("Safe Zone"))
        assertTrue(previewHtml.contains("useCurrentFrame"))
        assertTrue(previewHtml.contains("AbsoluteFill"))
        assertTrue(previewHtml.contains("AdamBridge"))
    }

    @Test
    fun reanimateSkillAndRouterConfiguredForUnifiedEmergentRemotion() {
        val routing = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan video TikTok kinetic typography SaaS launch",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in routing.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in routing.activeDomains)
        assertTrue(routing.systemSection.contains("REMOTION"))
        assertTrue(routing.systemSection.contains("sandbox_render_remotion"))

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("MainVideo"))
        assertTrue(skill.contains("registerRoot"))
        assertTrue(skill.contains("workspace_init_project"))
        assertTrue(skill.contains("sandbox_render_remotion"))
    }

    @Test
    fun remotionTemplateScaffoldsRealRemotionProjectAndManifest() {
        assertEquals("remotion", WorkspaceEngine.normalizeTemplateId("remotion"))
        assertEquals("remotion", WorkspaceEngine.normalizeTemplateId("remotion-studio"))
        assertEquals("remotion", WorkspaceEngine.normalizeTemplateId("reanimate"))

        val (ws, createdPaths) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Reel Demo",
            port = 5173,
        )

        assertTrue(createdPaths.contains("package.json"))
        assertTrue(createdPaths.contains("remotion.config.ts"))
        assertTrue(createdPaths.contains("src/remotion/index.ts"))
        assertTrue(createdPaths.contains("src/remotion/Root.tsx"))
        assertTrue(createdPaths.contains("src/remotion/MainVideo.tsx"))
        assertTrue(createdPaths.contains("src/remotion/scenes/HookScene.tsx"))
        assertTrue(createdPaths.contains("public/audio/bgm-pulse.wav"))
        assertTrue(createdPaths.contains("public/audio/sfx-whoosh.wav"))
        assertTrue(createdPaths.contains("public/audio/sfx-pop.wav"))
        assertTrue(createdPaths.contains("src/App.tsx"))

        val pkg = ws.files["package.json"]?.content.orEmpty()
        assertTrue(pkg.contains("\"remotion\""))
        assertTrue(pkg.contains("\"@remotion/cli\""))
        assertTrue(pkg.contains("\"@remotion/player\""))
        assertTrue(pkg.contains("\"@remotion/transitions\""))
        assertTrue(pkg.contains("\"@remotion/media-utils\""))

        assertTrue(ws.files["src/remotion/index.ts"]?.content.orEmpty().contains("registerRoot"))
        assertTrue(ws.files["src/remotion/Root.tsx"]?.content.orEmpty().contains("MainVideo"))
        assertTrue(ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty().contains("<Audio"))
        assertTrue(ws.files["src/App.tsx"]?.content.orEmpty().contains("@remotion/player"))
        assertTrue(hasRemotionProjectManifest(ws.files))
        assertTrue(createdPaths.contains("src/remotion/audioCatalog.ts"))
        assertTrue(createdPaths.contains("src/remotion/fonts.ts"))
        val expectedTracks =
            RemotionAudioGenerator.SUPPORTED_BGM_STYLES.size +
                RemotionAudioGenerator.SUPPORTED_SFX_STYLES.size +
                RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES.size
        assertEquals(expectedTracks, com.adamstudio.workspace.data.remote.listRemotionAudioTracks(ws.files).size)
        val comps = com.adamstudio.workspace.data.remote.parseRemotionCompositions(ws.files)
        assertTrue(comps.any { it.id == "MainVideo" })
    }

    @Test
    fun reanimateModeExposesUnifiedEmergentAndRemotionDeclarations() {
        val decls = GeminiSystemPrompts.computeActiveDeclarations(
            wsNow = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Buat video TikTok Remotion untuk launch app dengan suara",
            isReanimate = true,
        )

        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }
        assertTrue("emergent_plan" in names)
        assertTrue("workspace_init_project" in names)
        assertTrue("workspace_write_files" in names)
        assertTrue("workspace_verify_project" in names)
        assertTrue("generate_remotion_audio" in names)
        assertTrue("sandbox_render_remotion" in names)

        val initObj = (0 until decls.length())
            .map { decls.getJSONObject(it) }
            .first { it.getString("name") == "workspace_init_project" }
        val templateEnum = initObj
            .getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("template")
            .getJSONArray("enum")
        val templates = (0 until templateEnum.length()).map { templateEnum.getString(it) }
        assertTrue("remotion" in templates)
    }

    @Test
    fun remotionAudioGeneratorProducesValidWavCaptionsAndBinaryMask() {
        val bgm = com.adamstudio.workspace.domain.RemotionAudioGenerator.generateBgmTrack(
            style = "tech-pulse",
            durationSec = 3.0,
        )
        assertEquals("public/audio/bgm-tech-pulse.wav", bgm.path)
        assertTrue(bgm.dataUri.startsWith("data:audio/wav;base64,"))
        assertEquals("RIFF", String(bgm.wavBytes.copyOfRange(0, 4)))
        assertEquals("WAVE", String(bgm.wavBytes.copyOfRange(8, 12)))
        assertTrue(bgm.durationSec >= 2.9)

        val sfx = com.adamstudio.workspace.domain.RemotionAudioGenerator.generateSfxTrack(style = "whoosh")
        assertEquals("public/audio/sfx-whoosh.wav", sfx.path)
        assertEquals("RIFF", String(sfx.wavBytes.copyOfRange(0, 4)))

        val cues = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildWordCaptionCues(
            text = "Halo dunia Remotion bersuara",
            durationSec = 2.4,
        )
        assertEquals(4, cues.size)
        val capTs = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildCaptionsTsFile(cues, fps = 30)
        assertTrue(capTs.contains("VOICEOVER_CAPTIONS"))
        assertTrue(capTs.contains("\"Halo\""))

        assertTrue(
            com.adamstudio.workspace.domain.WorkspaceToolHelpers.isBinaryDataUriAsset(
                bgm.path,
                bgm.dataUri,
            )
        )
    }

    @Test
    fun personaCatalogExposesReanimatePresetsAndSlashCommands() {
        assertTrue(PersonaCatalog.PRESETS.any { it.id == "reanimate" })
        assertTrue(PersonaCatalog.SLASH_PROMPTS.any { it.command == "/reanimate" })
        assertTrue(PersonaCatalog.SLASH_PROMPTS.any { it.command == "/tiktok" })
        assertTrue(PersonaCatalog.STARTER_PROMPTS.any { it.builderMode == BuilderMode.REANIMATE })
    }

    @Test
    fun daytonaBinarySyncHashesDecodedAudioBytesAndDetectsMediaDataUris() {
        val bgm = com.adamstudio.workspace.domain.RemotionAudioGenerator.generateBgmTrack(
            style = "tech-pulse",
            durationSec = 1.5,
        )
        assertTrue(com.adamstudio.workspace.data.remote.isBinaryMediaDataUri(bgm.path, bgm.dataUri))
        assertFalse(com.adamstudio.workspace.data.remote.isBinaryMediaDataUri("src/remotion/MainVideo.tsx", "export const x = 1;"))

        val client = com.adamstudio.workspace.data.remote.DaytonaClient()
        val syncHash = client.contentSha256HexForSync(bgm.path, bgm.dataUri)
        val rawSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bgm.wavBytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(rawSha, syncHash)
    }

    @Test
    fun remotionVoiceoverCaptionsAndBgmWiringIntegrateWithTemplate() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Launch Promo",
            port = 5173,
        )
        val mainVideo = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        assertTrue(mainVideo.contains("VOICEOVER_AUDIO_PATH"))
        assertTrue(mainVideo.contains("VOICEOVER_CAPTIONS"))
        assertTrue(mainVideo.contains("CTA_SCENE_DURATION"))
        assertTrue(mainVideo.contains("hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol"))

        val captionsTs = ws.files["src/remotion/captions.ts"]?.content.orEmpty()
        assertTrue(captionsTs.contains("VOICEOVER_AUDIO_PATH"))
        assertTrue(captionsTs.contains("VOICEOVER_DURATION_FRAMES"))

        val cues = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildWordCaptionCues(
            text = "Cepat ringan dan otomatis",
            durationSec = 4.0,
        )
        val updatedCaptions = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildCaptionsTsFile(
            cues = cues,
            fps = 30,
            audioPath = "public/audio/vo-launch.wav",
            durationFrames = 120,
        )
        assertTrue(updatedCaptions.contains("export const VOICEOVER_AUDIO_PATH = \"audio/vo-launch.wav\";"))
        assertTrue(updatedCaptions.contains("export const VOICEOVER_DURATION_FRAMES = 120;"))

        val typesTs = ws.files["src/remotion/types.ts"]?.content.orEmpty()
        val updatedTypes = com.adamstudio.workspace.domain.RemotionAudioGenerator.updateBgmPathInTypesTs(
            typesTsContent = typesTs,
            bgmStaticFileArg = "audio/bgm-lofi-chill.wav",
        )
        assertTrue(updatedTypes.contains("bgmPath: 'audio/bgm-lofi-chill.wav'"))
    }

    @Test
    fun verifyWorkspaceProjectValidatesRemotionStaticFilesAndSkipsWebSeoNoise() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Audio Verify",
            port = 5173,
        )
        val (okClean, reportClean) = com.adamstudio.workspace.domain.WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue(okClean)
        val cleanWarnings = reportClean["warnings"] as? List<*> ?: emptyList<Any>()
        assertFalse(cleanWarnings.any { it.toString().contains("SEO") })

        val brokenFiles = ws.files.toMutableMap().apply {
            val prev = get("src/remotion/MainVideo.tsx")!!
            put(
                "src/remotion/MainVideo.tsx",
                prev.copy(content = prev.content + "\nconst broken = staticFile('audio/missing-track.wav');"),
            )
        }
        val (okBroken, reportBroken) = com.adamstudio.workspace.domain.WorkspaceToolHelpers.verifyWorkspaceProject(brokenFiles)
        assertFalse(okBroken)
        val issues = reportBroken["issues"] as? List<*> ?: emptyList<Any>()
        assertTrue(issues.any { it.toString().contains("audio/missing-track.wav") })
    }

    @Test
    fun renderRemotionVideoRejectsReversedFrameRangeImmediately() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Range Check",
            port = 5173,
        )
        val client = com.adamstudio.workspace.data.remote.DaytonaClient()
        val result = kotlinx.coroutines.runBlocking {
            client.renderRemotionVideoInSandbox(
                workspace = ws,
                apiKey = "dummy-key",
                frameRange = "90-10",
            )
        }
        assertFalse(result.ok)
        assertTrue(result.message.orEmpty().contains("frameRange"))
    }

    @Test
    fun virtualWorkspaceLatestRemotionRenderArtifactSerializesCleanly() {
        val base = WorkspaceEngine.createEmptyWorkspace().copy(
            latestRemotionRender = com.adamstudio.workspace.data.model.RemotionRenderArtifact(
                fileName = "mainvideo.mp4",
                mimeType = "video/mp4",
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                sizeBytes = 1_250_000L,
                localFilePath = "/cache/remotion_renders/mainvideo.mp4",
                previewDownloadUrl = "https://preview.example/renders/mainvideo.mp4",
                renderedAt = 1730000000000L,
            ),
        )
        val encoded = json.encodeToString(base)
        val decoded = json.decodeFromString<com.adamstudio.workspace.data.model.VirtualWorkspace>(encoded)
        assertEquals("mainvideo.mp4", decoded.latestRemotionRender?.fileName)
        assertEquals(1_250_000L, decoded.latestRemotionRender?.sizeBytes)
        assertEquals("/cache/remotion_renders/mainvideo.mp4", decoded.latestRemotionRender?.localFilePath)
    }

    @Test
    fun initTemplateInSandboxRemotionKeepsCommandsSmallAndSyncsBinaries() {
        val capturedCommands = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mockHttp = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-rem") -> """{"id":"sb-rem","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = org.json.JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=rem:123"
                            cmd.contains("__ADAM_DONE__") -> "__ADAM_DONE__=0\n__ADAM_TOTAL__=0\n__ADAM_OFFSET__=0\n__ADAM_NO_CHANGE__"
                            cmd.contains("find ") -> "package.json\nsrc/remotion/MainVideo.tsx\npublic/audio/bgm-pulse.wav\n"
                            else -> ""
                        }
                        org.json.JSONObject().put("exitCode", 0).put("result", res).toString()
                    }
                    else -> "{}"
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.Companion.run { bodyStr.toResponseBody(okhttp3.MediaType.Companion.run { "application/json".toMediaType() }) })
                    .build()
            }
            .build()

        val client = com.adamstudio.workspace.data.remote.DaytonaClient(mockHttp)
        val res = kotlinx.coroutines.runBlocking {
            client.initTemplateInSandbox(
                sandboxId = "sb-rem",
                projectId = "proj-rem",
                template = "remotion",
                projectTitle = "Evolusi AI",
                installDeps = false,
                overwrite = true,
                apiKey = "dt_mock",
            )
        }

        assertTrue("Expected Remotion scaffold to succeed: ${res.message}", res.ok)
        assertTrue(capturedCommands.isNotEmpty())
        assertTrue(
            "Every /process/execute command must stay well below Linux MAX_ARG_STRLEN (131072 bytes), max was ${capturedCommands.maxOf { it.length }}",
            capturedCommands.all { it.length < 90_000 },
        )
        assertTrue(res.files.any { it.first == "public/audio/bgm-pulse.wav" && it.second.startsWith("data:audio/wav;base64,") })
    }

    @Test
    fun execCommandResilientChunksOversizedScriptsBelowLinuxArgMax() {
        val capturedCommands = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mockHttp = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = org.json.JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=chunk:999"
                            cmd.contains("__ADAM_DONE__") -> "__ADAM_DONE__=0\n__ADAM_TOTAL__=2\n__ADAM_OFFSET__=2\n__ADAM_LOG_DELTA__\nOK"
                            else -> ""
                        }
                        org.json.JSONObject().put("exitCode", 0).put("result", res).toString()
                    }
                    else -> "{}"
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.Companion.run { bodyStr.toResponseBody(okhttp3.MediaType.Companion.run { "application/json".toMediaType() }) })
                    .build()
            }
            .build()

        val client = com.adamstudio.workspace.data.remote.DaytonaClient(mockHttp)
        val hugeCommand = "echo '" + "Z".repeat(160_000) + "'"
        val res = kotlinx.coroutines.runBlocking {
            client.execCommandResilient(
                sandboxId = "sb-chunk",
                command = hugeCommand,
                timeoutSec = 60,
                apiKey = "dt_mock",
            )
        }

        assertEquals(0, res.exitCode)
        assertTrue(capturedCommands.count { it.contains(".b64") } >= 4)
        assertTrue(
            "Every chunked /process/execute command must stay well under Linux MAX_ARG_STRLEN, max was ${capturedCommands.maxOf { it.length }}",
            capturedCommands.all { it.length < 40_000 },
        )
    }

    @Test
    fun reanimateRouterLocksStudioShellAndExcludesWebsiteRedesignManifesto() {
        val routing = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan video TikTok 9:16 tentang AI agent masa depan dengan voiceover",
            workspace = null,
            githubProject = null,
        )
        assertTrue(AgentSkillDomain.UI_DESIGN in routing.activeDomains)
        assertTrue(AgentSkillDomain.FRONTEND_MODULAR in routing.activeDomains)
        assertTrue(routing.systemSection.contains("STUDIO TEMPLATE TERKUNCI"))
        assertTrue(routing.systemSection.contains("src/remotion/"))
        assertFalse(
            "Reanimate mode must NOT receive generic website ANTI-STAGNANT redesign manifesto",
            routing.systemSection.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"),
        )
        assertFalse(
            "Reanimate mode must NOT instruct adding react-router-dom web pages",
            routing.systemSection.contains("react-router-dom"),
        )

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("TEMPLATE STUDIO PERMANEN TERKUNCI"))
        assertTrue(skill.contains("src/remotion/types.ts"))
    }

    @Test
    fun remotionStudioTemplateIsMobileFirstZeroLag60fpsAndTwoColorClean() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Studio Template Check",
            port = 5173,
        )
        val appTsx = ws.files["src/App.tsx"]?.content.orEmpty()
        val indexCss = ws.files["src/index.css"]?.content.orEmpty()

        // Zero-lag 60fps architecture checks
        assertFalse("App.tsx must NOT use root setInterval frame polling", appTsx.contains("setInterval"))
        assertFalse("App.tsx must NOT use backdrop-blur over video canvas", appTsx.contains("backdrop-blur"))
        assertFalse("App.tsx must NOT use transition-all during theme switch", appTsx.contains("transition-all"))
        assertTrue(appTsx.contains("addEventListener('frameupdate'"))
        assertTrue(appTsx.contains("ThemeToggleButton"))
        assertTrue(appTsx.contains("data-theme"))
        assertTrue(appTsx.contains("React, { memo"))

        // Mobile-first responsive + touch target + max-2-color gradient checks
        assertTrue(appTsx.contains("min-h-[44px]"))
        assertTrue(appTsx.contains("lg:grid-cols-"))
        assertTrue(appTsx.contains("role=\"tablist\""))
        assertTrue(appTsx.contains("STUDIO_PALETTES"))
        assertTrue(indexCss.contains("studio-range"))
        assertTrue(indexCss.contains("contain: layout style"))

        // Workspace verification must pass with zero garish gradient or CSS/TS warnings
        val (ok, report) = com.adamstudio.workspace.domain.WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("Template verification should succeed: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertFalse(warnings.any { it.toString().contains("gradasi", ignoreCase = true) })

        val showcase = ws.files["src/remotion/scenes/ShowcaseScene.tsx"]?.content.orEmpty()
        assertFalse("ShowcaseScene must not reference undefined item.tone", showcase.contains("item.tone"))
    }

    @Test
    fun renderRemotionVideoUsesPreBundleSwangleVeryfastCrf18AndChunkedLongVideoSupport() {
        val capturedCommands = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mockHttp = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-rem-perf") -> """{"id":"sb-rem-perf","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = org.json.JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val res = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=remp:777"
                            cmd.contains("__ADAM_DONE__") ->
                                "__ADAM_DONE__=0\n__ADAM_TOTAL__=48\n__ADAM_OFFSET__=48\n__ADAM_LOG_DELTA__\n" +
                                    "__ADAM_REMOTION_META__={\"fileName\":\"mainvideo.mp4\",\"sizeBytes\":2500000}\n"
                            else -> ""
                        }
                        org.json.JSONObject().put("exitCode", 0).put("result", res).toString()
                    }
                    else -> "{}"
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.Companion.run { bodyStr.toResponseBody(okhttp3.MediaType.Companion.run { "application/json".toMediaType() }) })
                    .build()
            }
            .build()

        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Long Reel",
            port = 5173,
        )
        val syncedWs = ws.copy(
            daytonaSandboxId = "sb-rem-perf",
            vmBacked = true,
            files = emptyMap(),
        )

        val client = com.adamstudio.workspace.data.remote.DaytonaClient(mockHttp)
        val result = kotlinx.coroutines.runBlocking {
            client.renderRemotionVideoInSandbox(
                workspace = syncedWs,
                compositionId = "MainVideo",
                codec = "h264",
                renderType = "video",
                apiKey = "dt_mock",
            )
        }

        assertTrue("Expected mock render result ok=true, got: ${result.message}", result.ok)
        val launchCmd = capturedCommands.firstOrNull { it.contains("npx remotion") }
            ?: error("Expected a launched Remotion render script in capturedCommands")
        assertTrue(launchCmd.contains(".remotion/bundle"))
        assertTrue(launchCmd.contains("npx remotion bundle"))
        assertTrue(launchCmd.contains("--gl=swangle"))
        assertTrue(launchCmd.contains("--enable-multi-process-on-linux"))
        assertTrue(launchCmd.contains("--image-format=jpeg --jpeg-quality=85 --x264-preset=veryfast --crf=18"))
        assertTrue(launchCmd.contains("CHUNK_SIZE=300"))
        assertTrue(launchCmd.contains("--image-format=none"))
        assertTrue(launchCmd.contains("ffmpeg -y -f concat"))

        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("backdropFilter"))
        assertTrue(skill.contains("DILARANG keras"))
    }

    @Test
    fun reanimatePrimarySkillsAndDaytonaHintExcludeEmergentBackendAndE2eBleed() {
        val reanimateSkills = GeminiSystemPrompts.buildModePrimarySkills(
            isEmergent = true,
            isReanimate = true,
            includeUiPrompts = true,
            isPureQuestionOnlyTurn = false,
        ).joinToString("\n\n")

        assertTrue(reanimateSkills.contains("GEMINI REANIMATE × REMOTION STUDIO"))
        assertFalse(
            "Reanimate primary skills must NOT include Emergent E1 workflow",
            reanimateSkills.contains("EMERGENT E1 AUTONOMOUS"),
        )
        assertFalse(
            "Reanimate primary skills must NOT include streamlined backend/API workflow",
            reanimateSkills.contains("STREAMLINED BACKEND/LOGIC MODE"),
        )
        assertFalse(
            "Reanimate primary skills must NOT require sandbox_e2e_verify",
            reanimateSkills.contains("sandbox_e2e_verify"),
        )

        val emergentSkills = GeminiSystemPrompts.buildModePrimarySkills(
            isEmergent = true,
            isReanimate = false,
            includeUiPrompts = true,
            isPureQuestionOnlyTurn = false,
        ).joinToString("\n\n")
        assertTrue(emergentSkills.contains("EMERGENT E1 AUTONOMOUS APP BUILDER WORKFLOW"))
        assertFalse(emergentSkills.contains("GEMINI REANIMATE × REMOTION STUDIO"))

        val reanimateDaytonaHint = GeminiSystemPrompts.buildDaytonaHint(
            isEmergent = true,
            includeUiFeatures = true,
            isReanimate = true,
        )
        assertTrue(reanimateDaytonaHint.contains("MODE REMOTION RENDER VM"))
        assertTrue(reanimateDaytonaHint.contains("sandbox_render_remotion"))
        assertFalse(reanimateDaytonaHint.contains("sandbox_e2e_verify"))
        assertFalse(reanimateDaytonaHint.contains("start_production"))
    }

    @Test
    fun reanimateVerificationTrackerAcceptsVerifyProjectPlusRemotionRenderWithoutBrowserScreenshot() {
        val tracker = com.adamstudio.workspace.data.remote.BehavioralVerificationTracker(isReanimateMode = true)
        val mutatingTools = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file",
            "workspace_rollback", "generate_web_asset", "generate_remotion_audio",
            "sandbox_clone_github", "sandbox_install_packages",
        )
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Reanimate Gate Check",
            port = 5173,
        )

        tracker.recordToolOutcome(
            toolName = "workspace_init_project",
            args = org.json.JSONObject().put("template", "remotion"),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true)),
            mutatingTools = mutatingTools,
        )
        tracker.recordToolOutcome(
            toolName = "generate_remotion_audio",
            args = org.json.JSONObject().put("kind", "bgm"),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(
                true,
                org.json.JSONObject().put("ok", true).put("path", "public/audio/bgm-tech-pulse.wav"),
            ),
            mutatingTools = mutatingTools,
        )
        tracker.recordToolOutcome(
            toolName = "workspace_write_files",
            args = org.json.JSONObject().put(
                "files",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("path", "src/remotion/MainVideo.tsx").put("content", "export const MainVideo = () => null;"))
                    .put(org.json.JSONObject().put("path", "src/remotion/scenes/HookScene.tsx").put("content", "// fetch('/demo') snippet\nexport const HookScene = () => null;")),
            ),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true)),
            mutatingTools = mutatingTools,
        )

        assertTrue(tracker.wroteFilesInRun)
        assertTrue(tracker.touchedRemotionInRun)
        assertFalse(tracker.wroteUiFilesInRun)
        assertFalse(tracker.wroteInteractiveCodeInRun)

        val missingBeforeVerify = tracker.missingGateRequirements(daytonaActive = true, workspace = ws)
        assertTrue(missingBeforeVerify.any { it.contains("workspace_verify_project") })
        assertTrue(missingBeforeVerify.any { it.contains("sandbox_render_remotion") })
        assertFalse(missingBeforeVerify.any { it.contains("sandbox_capture_screenshot") })
        assertFalse(missingBeforeVerify.any { it.contains("sandbox_e2e_verify") })

        tracker.recordToolOutcome(
            toolName = "workspace_verify_project",
            args = org.json.JSONObject().put("checkType", "all"),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true).put("vmBuildRan", true)),
            mutatingTools = mutatingTools,
        )
        tracker.recordToolOutcome(
            toolName = "sandbox_render_remotion",
            args = org.json.JSONObject().put("renderType", "still"),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true).put("renderType", "still")),
            mutatingTools = mutatingTools,
        )

        assertTrue(tracker.remotionRenderedInRun)
        assertEquals(emptyList<String>(), tracker.missingGateRequirements(daytonaActive = true, workspace = ws))

        // Journal round-trip preserves Remotion verification state
        val snap = tracker.buildJournalSnapshot(
            lastCompletedRound = 3,
            verifyGateRetries = 0,
            lastVerifyFailureHint = null,
            scratchpad = com.adamstudio.workspace.data.remote.AgentWorkingScratchpad(),
        )
        val rehydrated = com.adamstudio.workspace.data.remote.BehavioralVerificationTracker(isReanimateMode = true).apply {
            hydrateFromJournal(snap)
        }
        assertTrue(rehydrated.touchedRemotionInRun)
        assertTrue(rehydrated.remotionRenderedInRun)
        assertEquals(emptyList<String>(), rehydrated.missingGateRequirements(daytonaActive = true, workspace = ws))

        // Subsequent mutation invalidates previous Remotion render until re-verified
        tracker.recordToolOutcome(
            toolName = "workspace_patch_files",
            args = org.json.JSONObject()
                .put("path", "src/remotion/MainVideo.tsx")
                .put("search", "null")
                .put("replace", "<div />"),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true)),
            mutatingTools = mutatingTools,
        )
        assertFalse(tracker.remotionRenderedInRun)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = ws).any { it.contains("sandbox_render_remotion") })

        // Explicit edits to web player shell files (src/App.tsx + src/index.css) DO trigger browser QA
        tracker.recordToolOutcome(
            toolName = "workspace_write_files",
            args = org.json.JSONObject().put(
                "files",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("path", "src/App.tsx").put("content", "export default function App(){return null;}"))
                    .put(org.json.JSONObject().put("path", "src/index.css").put("content", "body{}")),
            ),
            result = com.adamstudio.workspace.data.remote.AgentToolResult(true, org.json.JSONObject().put("ok", true)),
            mutatingTools = mutatingTools,
        )
        assertTrue(tracker.wroteUiFilesInRun)
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = ws).any { it.contains("sandbox_capture_screenshot") })
    }

    @Test
    fun subAgentGuidanceRespectsReanimateBuilderMode() {
        val workerPrompt = com.adamstudio.workspace.data.remote.GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "worker_implementer",
            cleanScope = listOf("src/remotion/scenes/HeroScene.tsx"),
            isParallelWorker = false,
            builderMode = BuilderMode.REANIMATE,
        )
        assertTrue(workerPrompt.contains("Reanimate/Remotion"))
        assertTrue(workerPrompt.contains("backdropFilter"))
        assertTrue(workerPrompt.contains("src/App.tsx"))
        assertFalse(workerPrompt.contains("Portal"))
        assertFalse(workerPrompt.contains("4 state UI"))

        val qaPrompt = com.adamstudio.workspace.data.remote.GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "qa_reviewer",
            cleanScope = emptyList(),
            isParallelWorker = false,
            builderMode = BuilderMode.REANIMATE,
        )
        assertTrue(qaPrompt.contains("REANIMATE/REMOTION"))
        assertTrue(qaPrompt.contains("src/remotion/types.ts"))
        assertFalse(qaPrompt.contains("uji E2E"))
        assertFalse(qaPrompt.contains("4 state UI"))

        val reanimateSubUi = AgentSkillRouter.buildSubAgentUiGuidance(BuilderMode.REANIMATE)
        assertTrue(reanimateSubUi.contains("STUDIO TEMPLATE TERKUNCI"))
        assertFalse(reanimateSubUi.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))

        val emergentSubUi = AgentSkillRouter.buildSubAgentUiGuidance(BuilderMode.EMERGENT)
        assertTrue(emergentSubUi.contains("ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO"))
    }

    @Test
    fun remotionUpgradeIncludesProMotionLibrariesAudioSequenceSyncAndWysiwygRenderBridge() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Pro Studio Upgrade",
            port = 5173,
        )
        val pkg = ws.files["package.json"]?.content.orEmpty()
        assertTrue(pkg.contains("\"@remotion/preload\""))
        assertTrue(pkg.contains("\"@remotion/paths\""))
        assertTrue(pkg.contains("\"@remotion/noise\""))
        assertTrue(pkg.contains("\"@remotion/light-leaks\""))

        val viteConfig = ws.files["vite.config.ts"]?.content.orEmpty()
        assertTrue(viteConfig.contains("remotionRenderBridgePlugin"))
        assertTrue(viteConfig.contains("/api/remotion-render"))
        assertTrue(viteConfig.contains("/api/remotion-render/status"))
        assertTrue(viteConfig.contains("renderedProps"))

        val mainVideo = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        assertTrue(mainVideo.contains("useAudioData"))
        assertTrue(mainVideo.contains("visualizeAudio"))
        assertTrue(mainVideo.contains("springTiming"))
        assertTrue(mainVideo.contains("wipe("))
        assertTrue(mainVideo.contains("noise2D"))
        assertTrue(mainVideo.contains("VOICEOVER_AUDIO_PATH"))
        assertTrue(mainVideo.contains("VOICEOVER_CAPTIONS"))
        assertTrue(mainVideo.contains("CTA_SCENE_DURATION"))
        assertTrue(mainVideo.contains("hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol"))
        assertFalse("MainVideo must avoid CPU-slowing backdropFilter", mainVideo.contains("backdropFilter"))
        assertFalse("MainVideo must avoid CSS feGaussianBlur", mainVideo.contains("feGaussianBlur"))

        val hookScene = ws.files["src/remotion/scenes/HookScene.tsx"]?.content.orEmpty()
        val showcaseScene = ws.files["src/remotion/scenes/ShowcaseScene.tsx"]?.content.orEmpty()
        val ctaScene = ws.files["src/remotion/scenes/CtaScene.tsx"]?.content.orEmpty()
        assertTrue(hookScene.contains("evolvePath"))
        assertTrue(hookScene.contains("noise2D"))
        assertTrue(showcaseScene.contains("evolvePath"))
        assertTrue(showcaseScene.contains("perspective(1100px)"))
        assertTrue(ctaScene.contains("makeCircle"))
        assertTrue(ctaScene.contains("makeStar"))

        val appTsx = ws.files["src/App.tsx"]?.content.orEmpty()
        assertTrue(appTsx.contains("preloadAudio"))
        assertTrue(appTsx.contains("numberOfSharedAudioTags"))
        assertTrue(appTsx.contains("/api/remotion-render"))
        assertTrue(appTsx.contains("/api/remotion-render/status"))
        assertTrue(appTsx.contains("isPreviewDirty"))
        assertTrue(appTsx.contains("renderedProps"))
        assertTrue(appTsx.contains("window.setTimeout"))
        assertFalse("App.tsx must still avoid setInterval", appTsx.contains("setInterval"))
    }

    @Test
    fun captionAlignmentDetectsSpeechEnergyWindowFromWavAndWeightsPunctuation() {
        val sampleRate = 24_000
        val totalSamples = sampleRate * 3 // 3.0s WAV: 0.6s silence + 1.6s speech + 0.8s silence
        val pcm = ShortArray(totalSamples)
        val speechStartSample = (sampleRate * 0.6).toInt()
        val speechEndSample = (sampleRate * 2.2).toInt()
        for (i in speechStartSample until speechEndSample) {
            pcm[i] = (kotlin.math.sin(2.0 * Math.PI * 220.0 * i / sampleRate) * 16_000).toInt().toShort()
        }
        val wavBytes = com.adamstudio.workspace.domain.RemotionAudioGenerator.encodeWavHeaderAndPcm(
            pcm16Mono = pcm,
            sampleRate = sampleRate,
        )
        val cues = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildWordCaptionCues(
            text = "Satu, dua. Tiga empat",
            durationSec = 3.0,
            wavBytes = wavBytes,
        )
        assertEquals(4, cues.size)
        assertTrue(
            "Expected first caption to skip leading silence (>= 450ms), got ${cues.first().startMs}ms",
            cues.first().startMs >= 450L,
        )
        assertTrue(
            "Expected last caption to finish near active speech end (<= 2400ms), got ${cues.last().endMs}ms",
            cues.last().endMs <= 2400L,
        )
        val sentenceBreakDur = cues[1].endMs - cues[1].startMs
        val plainWordDur = cues[2].endMs - cues[2].startMs
        assertTrue(
            "Punctuated word 'dua.' ($sentenceBreakDur ms) should receive more duration/pause than 'Tiga' ($plainWordDur ms)",
            sentenceBreakDur > plainWordDur,
        )
    }

    @Test
    fun buildResilientBgLaunchCommandWritesExitCodeEvenWithSetEAndExplicitExit() {
        val runId = "subshell_test_${System.currentTimeMillis()}"
        val ecFile = "/tmp/adam-bg-$runId.ec"
        val logFile = "/tmp/adam-bg-$runId.log"
        val pidFile = "/tmp/adam-bg-$runId.pid"
        val scriptFile = "/tmp/adam-bg-$runId.sh"
        try {
            val launchCmd = com.adamstudio.workspace.data.remote.buildResilientBgLaunchCommand(
                runId = runId,
                command = "set -e\necho 'failing early'\n(exit 7) || exit 7\necho 'never'",
                cwd = null,
            )
            val proc = ProcessBuilder("bash", "-c", launchCmd).redirectErrorStream(true).start()
            val launchOut = proc.inputStream.bufferedReader().readText()
            assertEquals("launch failed: $launchOut", 0, proc.waitFor())
            assertTrue(launchOut.contains("__ADAM_BG_LAUNCHED__=$runId:"))

            val ec = java.io.File(ecFile)
            val deadline = System.currentTimeMillis() + 5_000L
            while (!ec.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50L)
            }
            assertTrue("Expected exit-code file $ecFile to be written on set -e / exit 7", ec.exists())
            assertEquals("7", ec.readText().trim())
            val logText = java.io.File(logFile).readText()
            assertTrue(logText.contains("failing early"))
            assertFalse(logText.contains("never"))
        } finally {
            listOf(ecFile, logFile, pidFile, scriptFile).forEach { java.io.File(it).delete() }
        }
    }

    @Test
    fun scaffoldSnippetsPassBashSyntaxAndSkipNodeModulesCopyAndBlindPeerRetry() {
        val finalizeOverwrite = com.adamstudio.workspace.data.remote.buildScaffoldFinalizeStageSnippet(overwrite = true, pidB64 = "cHJvajE=")
        val finalizeMerge = com.adamstudio.workspace.data.remote.buildScaffoldFinalizeStageSnippet(overwrite = false, pidB64 = "cHJvajE=")
        val smartNpm = com.adamstudio.workspace.data.remote.buildSmartNpmInstallSnippet(installDeps = true)
        val remotionCache = com.adamstudio.workspace.data.remote.buildRemotionCachedInstallSnippet(
            installDeps = true,
            cacheKey = "remotion-test123",
            basePkgHash = "abc123",
            basePkgB64 = java.util.Base64.getEncoder().encodeToString("""{"name":"base"}""".toByteArray()),
            fullPkgB64 = java.util.Base64.getEncoder().encodeToString("""{"name":"full","dependencies":{"zod":"^3.24.0"}}""".toByteArray()),
            hasExtraDeps = true,
        )

        listOf(
            "finalizeOverwrite" to finalizeOverwrite,
            "finalizeMerge" to finalizeMerge,
            "smartNpm" to smartNpm,
            "remotionCache" to remotionCache,
        ).forEach { (name, script) ->
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(script) }
            val err = proc.inputStream.bufferedReader().readText()
            assertEquals("$name failed bash -n: $err\n$script", 0, proc.waitFor())
        }

        assertTrue(finalizeOverwrite.contains("mv \"\$STAGE_DIR/node_modules\" \"\$APP_DIR/node_modules\""))
        assertTrue(finalizeMerge.contains("e.name==='node_modules'"))
        assertTrue(finalizeMerge.contains("-path './node_modules' -prune"))
        assertTrue(remotionCache.contains("cp -al"))
        assertTrue(remotionCache.contains("Memasang extraDependencies Remotion"))

        assertEquals(
            "Memasang extraDependencies Remotion…",
            com.adamstudio.workspace.data.remote.extractScaffoldProgressStage(
                "__ADAM_STAGE__: Menulis file…\nwarn foo\n__ADAM_STAGE__: Memasang extraDependencies Remotion…\n",
            ),
        )
        org.junit.Assert.assertNull(com.adamstudio.workspace.data.remote.extractScaffoldProgressStage("plain log without marker"))
    }

    @Test
    fun smartNpmInstallRetriesLegacyPeerDepsOnlyOnPeerConflict() {
        val tmpDir = java.nio.file.Files.createTempDirectory("adam-smart-npm-test").toFile()
        try {
            val callsLog = java.io.File(tmpDir, "calls.log")
            val fakeBin = java.io.File(tmpDir, "bin").apply { mkdirs() }
            val fakeNpm = java.io.File(fakeBin, "npm").apply {
                writeText(
                    """#!/usr/bin/env bash
echo "$*" >> "${callsLog.absolutePath}"
if [[ "$*" == *"--legacy-peer-deps"* ]]; then
  echo "recovered with legacy peer deps"
  exit 0
fi
if [ "${'$'}FAKE_NPM_MODE" = "eresolve" ]; then
  echo "npm error code ERESOLVE"
  echo "npm error ERESOLVE unable to resolve dependency tree"
  exit 1
fi
echo "npm error code E404"
echo "npm error 404 Not Found - not-a-real-package"
exit 1
""",
                )
                setExecutable(true)
            }
            assertTrue(fakeNpm.canExecute())

            val snippet = "set -e\n" + com.adamstudio.workspace.data.remote.buildSmartNpmInstallSnippet(installDeps = true)

            // Case 1: E404 must fail fast without retrying --legacy-peer-deps
            val p404 = ProcessBuilder("bash", "-c", snippet)
                .apply {
                    environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
                    environment()["HOME"] = tmpDir.absolutePath
                    environment()["FAKE_NPM_MODE"] = "e404"
                }
                .redirectErrorStream(true)
                .start()
            val out404 = p404.inputStream.bufferedReader().readText()
            assertEquals("Expected exit 1 on E404", 1, p404.waitFor())
            assertTrue(out404.contains("E404"))
            val e404Calls = callsLog.readLines()
            assertEquals("E404 must NOT retry with --legacy-peer-deps: $e404Calls", 1, e404Calls.size)

            // Case 2: ERESOLVE must trigger exactly one --legacy-peer-deps retry and succeed
            callsLog.delete()
            val pPeer = ProcessBuilder("bash", "-c", snippet)
                .apply {
                    environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
                    environment()["HOME"] = tmpDir.absolutePath
                    environment()["FAKE_NPM_MODE"] = "eresolve"
                }
                .redirectErrorStream(true)
                .start()
            val outPeer = pPeer.inputStream.bufferedReader().readText()
            assertEquals("Expected exit 0 after legacy-peer-deps recovery: $outPeer", 0, pPeer.waitFor())
            val peerCalls = callsLog.readLines()
            assertEquals("ERESOLVE should retry once with --legacy-peer-deps: $peerCalls", 2, peerCalls.size)
            assertTrue(peerCalls[1].contains("--legacy-peer-deps"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun remotionTemplatePinsAllPackagesToMatchingVersionSupportingLightLeaks() {
        val files = com.adamstudio.workspace.domain.remotionTemplateFilesMap(
            projectTitle = "Version Check",
            port = 5173,
        )
        val pkg = org.json.JSONObject(files.getValue("package.json"))
        val deps = pkg.getJSONObject("dependencies")
        val remotionKeys = deps.keys().asSequence()
            .filter { it == "remotion" || it.startsWith("@remotion/") }
            .toList()
        assertTrue(remotionKeys.contains("@remotion/light-leaks"))
        val versions = remotionKeys.map { deps.getString(it) }.distinct()
        assertEquals("All Remotion packages must share one exact version: $versions", 1, versions.size)
        val parts = versions.single().split(".").mapNotNull { it.toIntOrNull() }
        assertEquals("Expected semver X.Y.Z, got ${versions.single()}", 3, parts.size)
        val minSupported = parts[0] > 4 || (parts[0] == 4 && (parts[1] > 0 || parts[2] >= 415))
        assertTrue(
            "@remotion/light-leaks requires Remotion >= 4.0.415 on npm, got ${versions.single()}",
            minSupported,
        )
    }

    @Test
    fun extractScaffoldErrorSummarySkipsNpmCompleteLogFooter() {
        val sampleNpmErr = """
            __ADAM_STAGE__: Memasang dependensi base Remotion…
            npm error code ETARGET
            npm error notarget No matching version found for @remotion/light-leaks@4.0.245.
            npm error notarget In most cases you or one of your dependencies are requesting a package version that doesn't exist.
            npm error A complete log of this run can be found in: /root/.npm/_logs/2026-12-18T00_00_00_000Z-debug-0.log
        """.trimIndent()
        val summary = com.adamstudio.workspace.data.remote.extractScaffoldErrorSummary(sampleNpmErr)
        assertTrue("Expected real npm diagnostic, got: $summary", summary != null && summary.contains("ETARGET"))
        assertFalse(summary!!.contains("A complete log"))
    }

    @Test
    fun remotionTemplateSupportsStandardAndSocialLayoutModesWithUnifiedAudioHud() {
        val (ws, createdPaths) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Layout Contract Check",
            port = 5173,
        )
        assertTrue(createdPaths.contains("src/remotion/layout.ts"))

        val typesTs = ws.files["src/remotion/types.ts"]?.content.orEmpty()
        assertTrue(typesTs.contains("export type VideoLayoutMode = 'standard' | 'social';"))
        assertTrue(typesTs.contains("layoutMode: VideoLayoutMode;"))
        assertTrue(typesTs.contains("layoutMode: 'standard',"))

        val layoutTs = ws.files["src/remotion/layout.ts"]?.content.orEmpty()
        assertTrue(layoutTs.contains("export function getVideoLayoutMetrics("))
        assertTrue(layoutTs.contains("export function getSceneStageStyle("))
        assertTrue(layoutTs.contains("export function getSectionStackStyle("))
        assertTrue(layoutTs.contains("export function formatTimecode("))
        assertTrue(layoutTs.contains("const isSocialSafeZone = mode === 'social' && isPortrait;"))
        assertTrue(layoutTs.contains("const paddingLeft = isSocialSafeZone ? Math.round(baseUnit * 0.06) : symmetricPad;"))
        assertTrue(layoutTs.contains("const paddingRight = isSocialSafeZone ? Math.round(baseUnit * 0.15) : symmetricPad;"))

        val mainVideo = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        val hookScene = ws.files["src/remotion/scenes/HookScene.tsx"]?.content.orEmpty()
        val showcaseScene = ws.files["src/remotion/scenes/ShowcaseScene.tsx"]?.content.orEmpty()
        val ctaScene = ws.files["src/remotion/scenes/CtaScene.tsx"]?.content.orEmpty()

        listOf(mainVideo, hookScene, showcaseScene, ctaScene).forEach { src ->
            assertTrue("Expected shared layout helper usage", src.contains("getVideoLayoutMetrics"))
            assertFalse("Must remove legacy asymmetric 0.12 portrait padding", src.contains("baseUnit * 0.12"))
            assertFalse("Must remove legacy asymmetric 0.14 portrait padding", src.contains("baseUnit * 0.14"))
            assertFalse("Must avoid backdropFilter for CPU render speed", src.contains("backdropFilter"))
            assertFalse("Must avoid feGaussianBlur for CPU render speed", src.contains("feGaussianBlur"))
        }

        // Unified Audio HUD replaces hardcoded tiny pixel offsets
        assertFalse(mainVideo.contains("left: 28,"))
        assertFalse(mainVideo.contains("bottom: 34,"))
        assertFalse(mainVideo.contains("bottom: 20,"))
        assertFalse(mainVideo.contains("height: 26,"))
        assertFalse(mainVideo.contains("width: 4,"))
        assertTrue(mainVideo.contains("formatTimecode"))
        assertTrue(mainVideo.contains("flex: 1,"))
        assertTrue(mainVideo.contains("tabular-nums"))
        assertTrue(mainVideo.contains("scaleX(\${progress})"))
        assertTrue(mainVideo.contains("paddingLeft: layout.paddingLeft"))
        assertTrue(mainVideo.contains("paddingRight: layout.paddingRight"))
        assertTrue(mainVideo.contains("maxWidth: layout.contentMaxWidth"))
        assertTrue(showcaseScene.contains("isLandscape ? 'row' : 'column'"))

        val (ok, report) = com.adamstudio.workspace.domain.WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("Remotion template with layout.ts must verify cleanly: $report", ok)
    }

    @Test
    fun reanimatePromptEnforcesClarifyFirstLayoutModeAndAntiDuplicateHud() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        assertTrue(skill.contains("emergent_ask_clarification"))
        assertTrue(skill.contains("video_layout_mode"))
        assertTrue(skill.contains("layoutMode: 'standard'"))
        assertTrue(skill.contains("layoutMode: 'social'"))
        assertTrue(skill.contains("TikTok"))
        assertTrue(skill.contains("video biasa"))
        assertTrue(skill.contains("src/remotion/layout.ts"))
        assertTrue(skill.contains("VideoLayoutMode"))

        val routing = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan video 9:16 tentang cara melatih AI",
            workspace = null,
            githubProject = null,
        )
        assertTrue(routing.systemSection.contains("getVideoLayoutMetrics"))
        assertTrue(routing.systemSection.contains("paddingLeft === paddingRight"))
        assertTrue(routing.systemSection.contains("flex: 1"))
        assertTrue(routing.systemSection.contains("tabular-nums"))
        assertTrue(routing.systemSection.contains("VideoLayoutMode"))
        assertTrue(routing.systemSection.contains("TIME"))

        val decls = GeminiSystemPrompts.computeActiveDeclarations(
            wsNow = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Buatkan video 9:16 tentang cara melatih AI",
            isReanimate = true,
        )
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }
        assertTrue("Reanimate mode must expose emergent_ask_clarification", "emergent_ask_clarification" in names)
    }

    @Test
    fun remotionTemplateIncludesProMotionPackAndDirectorProfiles() {
        val (ws, createdPaths) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Pro Motion Pack Check",
            port = 5173,
        )
        assertTrue(createdPaths.contains("src/remotion/director.ts"))

        val pkg = org.json.JSONObject(ws.files.getValue("package.json").content)
        val deps = pkg.getJSONObject("dependencies")
        val requiredProMotion = listOf(
            "@remotion/captions",
            "@remotion/layout-utils",
            "@remotion/animation-utils",
            "@remotion/sfx",
        )
        val remotionVersion = deps.getString("remotion")
        requiredProMotion.forEach { pkgName ->
            assertTrue("Expected $pkgName in dependencies", deps.has(pkgName))
            assertEquals("Expected $pkgName pinned to $remotionVersion", remotionVersion, deps.getString(pkgName))
        }

        val directorTs = ws.files["src/remotion/director.ts"]?.content.orEmpty()
        listOf(
            "education:",
            "meme:",
            "podcast:",
            "cinematic:",
            "createTikTokStyleCaptions",
            "fitText",
            "makeTransform",
            "export function getDirectorProfile(",
            "export function buildCaptionPages(",
            "export function getActiveCaptionPage(",
            "export function fitTextToWidth(",
            "export function buildCameraTransform(",
        ).forEach { token ->
            assertTrue("Expected '$token' in src/remotion/director.ts", directorTs.contains(token))
        }

        val typesTs = ws.files["src/remotion/types.ts"]?.content.orEmpty()
        assertTrue(typesTs.contains("export type VideoGenreProfile = 'education' | 'meme' | 'podcast' | 'cinematic';"))
        assertTrue(typesTs.contains("genreProfile: VideoGenreProfile;"))
        assertTrue(typesTs.contains("genreProfile: 'education',"))

        val mainVideo = ws.files["src/remotion/MainVideo.tsx"]?.content.orEmpty()
        assertTrue(mainVideo.contains("buildCaptionPages"))
        assertTrue(mainVideo.contains("getActiveCaptionPage"))
        assertTrue(mainVideo.contains("getDirectorProfile"))
        assertTrue(mainVideo.contains("profile.bgmDuckFactor"))
        assertTrue(mainVideo.contains("profile.sfxVolumeScale"))
        assertTrue(mainVideo.contains("hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol"))

        val hookScene = ws.files["src/remotion/scenes/HookScene.tsx"]?.content.orEmpty()
        val showcaseScene = ws.files["src/remotion/scenes/ShowcaseScene.tsx"]?.content.orEmpty()
        val ctaScene = ws.files["src/remotion/scenes/CtaScene.tsx"]?.content.orEmpty()
        listOf(hookScene, showcaseScene, ctaScene).forEach { src ->
            assertTrue("Expected getDirectorProfile usage in starter scene", src.contains("getDirectorProfile"))
            assertTrue("Expected fitTextToWidth usage in starter scene", src.contains("fitTextToWidth"))
        }
        assertTrue(hookScene.contains("buildCameraTransform"))

        // No unresolved template placeholders across generated src/ files
        ws.files.filterKeys { it.startsWith("src/") }.forEach { (path, file) ->
            assertFalse("Unresolved placeholder in $path", Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(file.content))
        }

        val (ok, report) = com.adamstudio.workspace.domain.WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("Remotion Pro Motion template must verify cleanly: $report", ok)
        val warnings = report["warnings"] as? List<*> ?: emptyList<Any>()
        assertFalse(
            "Expected zero gradient warnings, got: $warnings",
            warnings.any { it.toString().contains("gradasi", ignoreCase = true) },
        )
    }

    @Test
    fun reanimatePromptDocumentsProMotionPackAndCpuSafeGuards() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        listOf(
            "@remotion/captions",
            "@remotion/layout-utils",
            "@remotion/animation-utils",
            "@remotion/sfx",
            "VideoGenreProfile",
            "src/remotion/director.ts",
            "fitTextToWidth",
            "CameraMotionBlur",
            "vineBoom",
        ).forEach { token ->
            assertTrue("Expected '$token' in buildReanimateSkill()", skill.contains(token))
        }

        val routing = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "Buatkan video edukasi 9:16 tentang cara kerja compiler",
            workspace = null,
            githubProject = null,
        )
        listOf(
            "@remotion/captions",
            "@remotion/animation-utils",
            "VideoGenreProfile",
            "genreProfile",
            "src/remotion/director.ts",
            "fitTextToWidth",
            "buildCaptionPages",
            "buildCameraTransform",
        ).forEach { token ->
            assertTrue("Expected '$token' in REANIMATE routed skill", routing.systemSection.contains(token))
        }

        val workerPrompt = com.adamstudio.workspace.data.remote.GeminiSubAgentRunner.buildRoleSystemPrompt(
            role = "worker_implementer",
            cleanScope = listOf("src/remotion/scenes/HookScene.tsx"),
            isParallelWorker = false,
            builderMode = BuilderMode.REANIMATE,
        )
        assertTrue(workerPrompt.contains("src/remotion/director.ts"))
        assertTrue(workerPrompt.contains("genreProfile"))
    }

    @Test
    fun sandboxRenderRemotionStillGeneratesThumbnailAndExposesMultimodalImage() {
        val capturedCommands = java.util.concurrent.CopyOnWriteArrayList<String>()
        var includeThumb = true
        val fakePngB64 = java.util.Base64.getEncoder().encodeToString("FAKEPNG".toByteArray())
        val fakeThumbB64 = java.util.Base64.getEncoder().encodeToString("FAKEJPG".toByteArray())

        val mockHttp = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val bodyStr = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/sandbox/sb-rem-still") -> """{"id":"sb-rem-still","state":"started"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = okio.Buffer()
                        req.body?.writeTo(buf)
                        val cmd = org.json.JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val out = when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> "__ADAM_BG_LAUNCHED__=rem:456"
                            cmd.contains("__ADAM_DONE__") -> {
                                val payload = buildString {
                                    appendLine("""__ADAM_REMOTION_META__={"fileName":"still.png","sizeBytes":245000,"compositionId":"MainVideo","codec":"png","renderType":"still","mimeType":"image/png"}""")
                                    appendLine("__ADAM_REMOTION_B64_START__")
                                    appendLine(fakePngB64)
                                    appendLine("__ADAM_REMOTION_B64_END__")
                                    if (includeThumb) {
                                        appendLine("__ADAM_REMOTION_THUMB_START__")
                                        appendLine(fakeThumbB64)
                                        appendLine("__ADAM_REMOTION_THUMB_END__")
                                    }
                                }
                                buildString {
                                    appendLine("__ADAM_DONE__=0")
                                    appendLine("__ADAM_TOTAL__=${payload.length}")
                                    appendLine("__ADAM_OFFSET__=${payload.length}")
                                    appendLine("__ADAM_LOG_DELTA__")
                                    append(payload)
                                }
                            }
                            else -> ""
                        }
                        org.json.JSONObject().put("exitCode", 0).put("result", out).toString()
                    }
                    else -> "{}"
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        okhttp3.ResponseBody.Companion.run {
                            bodyStr.toResponseBody(okhttp3.MediaType.Companion.run { "application/json".toMediaType() })
                        },
                    )
                    .build()
            }
            .build()

        val ws = WorkspaceEngine.createEmptyWorkspace().copy(
            daytonaSandboxId = "sb-rem-still",
            vmBacked = true,
            files = emptyMap(),
        )
        val runtime = com.adamstudio.workspace.harness.core.HarnessRuntime(
            keyPoolManager = com.adamstudio.workspace.data.remote.KeyPoolCooldownManager(
                loadCooldownJson = { null },
                saveCooldownJson = {},
            ),
            gitHubClient = com.adamstudio.workspace.data.remote.GitHubClient(),
            daytonaClient = com.adamstudio.workspace.data.remote.DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
            activeCalls = mutableSetOf(),
            mediaJson = okhttp3.MediaType.Companion.run { "application/json; charset=utf-8".toMediaType() },
        )
        val ctx = com.adamstudio.workspace.harness.core.HarnessToolContext(
            runtime = runtime,
            settings = com.adamstudio.workspace.data.model.AppSettings(daytonaApiKey = "dt_mock"),
            workspace = ws,
            githubProject = null,
            latestUserPrompt = "Cek frame 45",
            attachmentFiles = emptyMap(),
            onWorkspaceUpdate = {},
            onStatus = {},
        )
        val args = org.json.JSONObject()
            .put("compositionId", "MainVideo")
            .put("renderType", "still")
            .put("codec", "png")
            .put("frameRange", "45")

        val resWithThumb = kotlinx.coroutines.runBlocking {
            com.adamstudio.workspace.harness.tools.SandboxRenderRemotionTool.execute(
                "sandbox_render_remotion",
                args,
                ctx,
            )
        }
        assertTrue("Expected still render ok=true: ${resWithThumb.json}", resWithThumb.ok)
        assertEquals(1, resWithThumb.multimodalImages.size)
        assertEquals("image/jpeg", resWithThumb.multimodalImages[0].mimeType)
        assertEquals(fakeThumbB64, resWithThumb.multimodalImages[0].base64Data)
        assertTrue(resWithThumb.multimodalImages[0].caption.contains("frame 45"))

        val launchCmd = capturedCommands.firstOrNull { it.contains("npx remotion still") }
            ?: error("Expected launched still render script")
        assertTrue("Must clear stale thumbnail before render", launchCmd.contains("rm -f out/_adam_thumb.jpg"))
        assertTrue("Must generate compact JPEG QA thumbnail via ffmpeg", launchCmd.contains("ffmpeg -y -i"))

        includeThumb = false
        val resFallback = kotlinx.coroutines.runBlocking {
            com.adamstudio.workspace.harness.tools.SandboxRenderRemotionTool.execute(
                "sandbox_render_remotion",
                args,
                ctx,
            )
        }
        assertTrue("Expected fallback still render ok=true", resFallback.ok)
        assertEquals(1, resFallback.multimodalImages.size)
        assertEquals("image/png", resFallback.multimodalImages[0].mimeType)
        assertEquals(fakePngB64, resFallback.multimodalImages[0].base64Data)
        assertTrue(resFallback.multimodalImages[0].caption.contains("frame 45"))
    }

    @Test
    fun reanimateRawVideoUsesMultimodalFilesApiAndAntiClichePrompt() {
        val dir = kotlin.io.path.createTempDirectory("adam_raw_vid_").toFile()
        try {
            val largeVideo = java.io.File(dir, "podcast_raw.mp4")
            java.io.RandomAccessFile(largeVideo, "rw").use { raf ->
                raf.setLength(com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES + 1_000_000L)
            }
            val att = com.adamstudio.workspace.data.model.Attachment(
                id = "att_vid_1",
                kind = "video",
                name = "podcast_raw.mp4",
                mimeType = "video/mp4",
                size = largeVideo.length(),
                data = null,
                previewUri = largeVideo.absolutePath,
                durationSec = 120,
            )
            val msgs = listOf(
                com.adamstudio.workspace.data.model.ChatMessage(
                    id = "u1",
                    role = "user",
                    content = "Edit podcast ini jadi klip TikTok",
                    attachments = listOf(att),
                ),
            )
            // Default call path (matching HarnessOrchestrator) must emit Gemini Files API upload marker
            val contents = com.adamstudio.workspace.harness.transport.buildGeminiContents(
                messages = msgs,
                continueFrom = null,
            )
            val mediaPart = contents.getJSONObject(0).getJSONArray("parts").getJSONObject(1)
            assertTrue(
                "Raw videos >12MB must be uploaded to Gemini Files API for multimodal vision",
                mediaPart.has(com.adamstudio.workspace.harness.transport.PENDING_FILE_UPLOAD_MARKER_KEY),
            )

            val rawHint = com.adamstudio.workspace.harness.prompt.buildRawVideoAttachmentsHint(listOf(att))
            assertTrue(rawHint.contains("multimodal", ignoreCase = true))

            val skill = GeminiSystemPrompts.buildReanimateSkill()
            assertTrue(skill.contains("Gemini Files API"))
            assertTrue(skill.contains("framed `16:9`"))
            assertTrue(skill.contains("Periksa langsung gambar yang dikembalikan tool"))
        } finally {
            dir.deleteRecursively()
        }
    }
}



