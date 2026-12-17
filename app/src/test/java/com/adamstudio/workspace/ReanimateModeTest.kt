package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.remote.AgentSkillDomain
import com.adamstudio.workspace.data.remote.AgentSkillRouter
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.domain.ArtifactEngine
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
        assertEquals(3, com.adamstudio.workspace.data.remote.listRemotionAudioTracks(ws.files).size)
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
}
