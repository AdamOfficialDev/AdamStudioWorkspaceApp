package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.TemplateResourceLoader
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.remotionTemplateFilesMap
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.isLockedReanimateShellPath
import com.adamstudio.workspace.harness.core.isReanimateShellOverrideRequested
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.tools.SandboxCaptureScreenshotTool
import com.adamstudio.workspace.harness.tools.SandboxE2eVerifyTool
import com.adamstudio.workspace.harness.tools.WorkspacePatchFilesTool
import com.adamstudio.workspace.harness.tools.WorkspaceWriteFilesTool
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessHardeningAndTemplateTest {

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

    private fun remotionInitializedWorkspace(): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Lock Check",
            port = 5173,
        )
        return ws
    }

    @Test
    fun reanimateShellLock_blocksLockedWebShellMutationsUnlessExplicitlyOverridden() = runBlocking {
        val ws = remotionInitializedWorkspace()
        assertTrue(isLockedReanimateShellPath("src/App.tsx"))
        assertTrue(isLockedReanimateShellPath("/src/index.css"))
        assertTrue(isLockedReanimateShellPath("vite.config.ts"))
        assertFalse(isLockedReanimateShellPath("src/remotion/MainVideo.tsx"))

        assertFalse(isReanimateShellOverrideRequested("Buatkan animasi hook scene 9:16 untuk fintech"))
        assertTrue(isReanimateShellOverrideRequested("Ubah tampilan web player agar tombol render lebih besar"))
        assertTrue(isReanimateShellOverrideRequested("Edit src/App.tsx dan tambahkan preset baru"))

        val lockedCtx = HarnessToolContext(
            runtime = testRuntime(),
            workspace = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(),
            latestUserPrompt = "Percepat animasi Scene 2 di HookScene",
            builderMode = BuilderMode.REANIMATE,
            allowReanimateShellOverride = false,
            deferVmSync = true,
        )

        // Single write to src/App.tsx must be blocked
        val blockedWrite = WorkspaceWriteFilesTool.execute(
            toolName = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/App.tsx")
                .put("content", "export default function App(){return null;}"),
            ctx = lockedCtx,
        )
        assertFalse(blockedWrite.ok)
        assertTrue(blockedWrite.json.optBoolean("lockedShellBlocked"))

        // Batch write containing src/index.css must also be blocked atomically
        val blockedBatch = WorkspaceWriteFilesTool.execute(
            toolName = "workspace_write_files",
            args = JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/remotion/types.ts").put("content", "export const x = 1;"))
                    .put(JSONObject().put("path", "src/index.css").put("content", "body{}")),
            ),
            ctx = lockedCtx,
        )
        assertFalse(blockedBatch.ok)
        assertTrue(blockedBatch.json.optBoolean("lockedShellBlocked"))

        // Patching vite.config.ts must be blocked
        val blockedPatch = WorkspacePatchFilesTool.execute(
            toolName = "workspace_patch_file",
            args = JSONObject()
                .put("path", "vite.config.ts")
                .put("search", "5173")
                .put("replace", "5174"),
            ctx = lockedCtx,
        )
        assertFalse(blockedPatch.ok)
        assertTrue(blockedPatch.json.optBoolean("lockedShellBlocked"))

        // Deleting index.html must be blocked
        val blockedDelete = WorkspaceWriteFilesTool.execute(
            toolName = "workspace_delete_file",
            args = JSONObject().put("path", "index.html"),
            ctx = lockedCtx,
        )
        assertFalse(blockedDelete.ok)
        assertTrue(blockedDelete.json.optBoolean("lockedShellBlocked"))

        // Writing inside src/remotion/* is allowed
        val allowedRemotionWrite = WorkspaceWriteFilesTool.execute(
            toolName = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/remotion/scenes/BonusScene.tsx")
                .put("content", "export const BonusScene = () => null;"),
            ctx = lockedCtx,
        )
        assertTrue(allowedRemotionWrite.ok)

        // With allowReanimateShellOverride = true, editing src/App.tsx succeeds
        val overrideCtx = lockedCtx.copy(
            latestUserPrompt = "Ubah tampilan web player di src/App.tsx",
            allowReanimateShellOverride = true,
        )
        val allowedShellWrite = WorkspaceWriteFilesTool.execute(
            toolName = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/App.tsx")
                .put("content", "export default function App(){return <main>Custom Player</main>;}"),
            ctx = overrideCtx,
        )
        assertTrue(allowedShellWrite.ok)
    }

    @Test
    fun reanimateQaTools_areGatedUnlessShellOverriddenOrWebUiTouched() {
        val baseCaps = HarnessCapabilities(
            workspace = null,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Buatkan video TikTok 9:16 tentang AI studio",
            isReanimate = true,
            allowReanimateShellOverride = false,
            touchedNonRemotionWebUi = false,
        )
        assertFalse(SandboxCaptureScreenshotTool.isExposed(baseCaps))
        assertFalse(SandboxE2eVerifyTool.isExposed(baseCaps))

        val overrideCaps = baseCaps.copy(allowReanimateShellOverride = true)
        assertTrue(SandboxCaptureScreenshotTool.isExposed(overrideCaps))
        assertTrue(SandboxE2eVerifyTool.isExposed(overrideCaps))

        val touchedUiCaps = baseCaps.copy(touchedNonRemotionWebUi = true)
        assertTrue(SandboxCaptureScreenshotTool.isExposed(touchedUiCaps))
        assertTrue(SandboxE2eVerifyTool.isExposed(touchedUiCaps))
    }

    @Test
    fun verificationGateTracker_separatesAdvisoryHeuristicsAndIgnoresStaticForms() {
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file", "workspace_patch_file")

        // Static <form> without submit handler or API call should not trigger E2E requirement
        tracker.recordToolOutcome(
            toolName = "workspace_write_file",
            args = JSONObject()
                .put("path", "src/components/StaticPreview.tsx")
                .put("content", "export function StaticPreview(){ return <form className=\"p-4\"><span>Demo</span></form>; }"),
            result = AgentToolResult(true, JSONObject().put("ok", true)),
            mutatingTools = mutating,
        )
        assertTrue(tracker.wroteUiFilesInRun)
        assertFalse(tracker.wroteInteractiveCodeInRun)

        // Advisory DOM metrics (unloadedFontCount, deadControlCount, emptySvgCount, smallTapTargetCount)
        // must NOT fail browserQaPassedInRun, whereas rawHtmlControlCount / missingCustomScrollbar do soft-polish gating.
        val advisoryOnlyPayload = JSONObject()
            .put("ok", true)
            .put("phase", "check")
            .put(
                "captures",
                JSONArray().put(
                    JSONObject()
                        .put("viewport", "desktop")
                        .put("horizontalOverflowPx", 0)
                        .put("rootTextLength", 300)
                        .put("brokenImageCount", 0)
                        .put("clsScore", 0.01)
                        .put("rawHtmlControlCount", 0)
                        .put("hasCustomScrollbar", true)
                        .put("unloadedFontCount", 2)
                        .put("deadControlCount", 3)
                        .put("emptySvgCount", 2)
                        .put("smallTapTargetCount", 4),
                ),
            )

        tracker.recordToolOutcome(
            toolName = "sandbox_capture_screenshot",
            args = JSONObject().put("phase", "check"),
            result = AgentToolResult(true, advisoryOnlyPayload),
            mutatingTools = mutating,
        )
        assertTrue(tracker.browserQaPassedInRun)
        assertFalse(tracker.visualIssuesPendingInRun)
        assertTrue(tracker.softVisualPolishNotesInRun.isEmpty())
        assertEquals(4, tracker.advisoryVisualNotesInRun.size)
        assertTrue(tracker.advisoryVisualNotesInRun.any { it.contains("custom font belum termuat") })
        assertTrue(tracker.advisoryVisualNotesInRun.any { it.contains("SVG kosong") })
    }

    @Test
    fun templateResourceLoader_andExtractedTemplatesContainNoUnresolvedPlaceholders() {
        val loaded = TemplateResourceLoader.load(
            "web/base-utilities.css.tpl",
        )
        assertTrue(loaded.contains("prefers-reduced-motion: reduce"))

        val remotionFiles = remotionTemplateFilesMap(
            projectTitle = "Template Hardening Check",
            port = 5173,
            designArchetype = "precision-saas",
            htmlLang = "id",
        )
        val placeholderRegex = Regex("""\{\{[A-Z0-9_]+\}\}""")
        remotionFiles.forEach { (path, content) ->
            if (!content.startsWith("data:")) {
                assertFalse("Unresolved {{PLACEHOLDER}} in remotion $path", placeholderRegex.containsMatchIn(content))
            }
        }

        val (reactWs, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "vite-react-ts",
            projectTitle = "Clean Web",
            port = 5173,
            designArchetype = "editorial-serif",
            htmlLang = "en",
        )
        reactWs.files.forEach { (path, wf) ->
            if (!wf.content.startsWith("data:")) {
                assertFalse("Unresolved {{PLACEHOLDER}} in vite-react-ts $path", placeholderRegex.containsMatchIn(wf.content))
            }
        }
        assertTrue(reactWs.files["src/components/ui/Select.tsx"]?.content.orEmpty().contains("createPortal"))
        assertTrue(reactWs.files["src/hooks/useTheme.ts"]?.content.orEmpty().contains("toggleTheme"))
    }
}
