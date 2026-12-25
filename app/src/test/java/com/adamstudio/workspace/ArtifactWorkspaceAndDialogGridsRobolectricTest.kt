package com.adamstudio.workspace

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.dialogs.DaytonaCustomSandboxDialog
import com.adamstudio.workspace.ui.dialogs.RemotionRenderDialog
import com.adamstudio.workspace.ui.sheets.ArtifactCodePane
import com.adamstudio.workspace.ui.sheets.ArtifactConsoleEntry
import com.adamstudio.workspace.ui.sheets.ArtifactConsolePane
import com.adamstudio.workspace.ui.sheets.ArtifactPanelSheet
import com.adamstudio.workspace.ui.sheets.ConsoleFilter
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h740dp-xhdpi")
class ArtifactWorkspaceAndDialogGridsRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun artifactPanelSheet_tabsAndPreviewControls_fillEvenlyAt320dp() {
        val sample = ArtifactItem(
            id = "art-1",
            title = "Landing Page",
            language = "html",
            content = "<html><body><h1>Halo</h1></body></html>",
            kind = "html",
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ArtifactPanelSheet(
                    artifact = sample,
                    allArtifacts = listOf(
                        sample.copy(id = "art-0", content = "<html><body><h1>Lama</h1></body></html>"),
                        sample,
                    ),
                    onSelectArtifact = {},
                    onClose = {},
                    onAttachVisualTarget = {},
                    onFixWithAi = { _, _ -> },
                    onExportArtifact = { _, _ -> },
                    onToast = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        val t0 = composeTestRule.onNodeWithTag("artifact_tab_0").assertIsDisplayed().getUnclippedBoundsInRoot()
        val t1 = composeTestRule.onNodeWithTag("artifact_tab_1").assertIsDisplayed().getUnclippedBoundsInRoot()
        val t2 = composeTestRule.onNodeWithTag("artifact_tab_2").assertIsDisplayed().getUnclippedBoundsInRoot()
        val t3 = composeTestRule.onNodeWithTag("artifact_tab_3").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue("All 4 artifact tabs must share top", abs(t0.top.value - t1.top.value) < 2f && abs(t1.top.value - t2.top.value) < 2f && abs(t2.top.value - t3.top.value) < 2f)
        assertTrue(
            "All 4 artifact tabs must have equal width",
            abs(t0.width.value - t1.width.value) < 2f &&
                abs(t1.width.value - t2.width.value) < 2f &&
                abs(t2.width.value - t3.width.value) < 2f,
        )
        assertTrue("First tab must stay inside left edge", t0.left.value >= 0f)
        assertTrue("Last tab must stay inside right edge", t3.right.value <= 320f)
        // Diff count badge should remain visible in compactStacked mode
        composeTestRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

        // Preview controls: 3-column viewport row + 3-column utility row
        val vpFull = composeTestRule.onNodeWithTag("artifact_viewport_full").assertIsDisplayed().getUnclippedBoundsInRoot()
        val vpTablet = composeTestRule.onNodeWithTag("artifact_viewport_tablet").assertIsDisplayed().getUnclippedBoundsInRoot()
        val vpMobile = composeTestRule.onNodeWithTag("artifact_viewport_mobile").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Viewport buttons must share one row", abs(vpFull.top.value - vpTablet.top.value) < 2f && abs(vpTablet.top.value - vpMobile.top.value) < 2f)
        assertTrue("Viewport buttons must have equal width", abs(vpFull.width.value - vpTablet.width.value) < 2f && abs(vpTablet.width.value - vpMobile.width.value) < 2f)

        val inspect = composeTestRule.onNodeWithTag("artifact_inspector_toggle").assertIsDisplayed().getUnclippedBoundsInRoot()
        val theme = composeTestRule.onNodeWithTag("artifact_preview_theme_toggle").assertIsDisplayed().getUnclippedBoundsInRoot()
        val reload = composeTestRule.onNodeWithTag("artifact_preview_reload").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Utility buttons must share one row", abs(inspect.top.value - theme.top.value) < 2f && abs(theme.top.value - reload.top.value) < 2f)
        assertTrue("Utility buttons must have equal width", abs(inspect.width.value - theme.width.value) < 2f && abs(theme.width.value - reload.width.value) < 2f)
        assertTrue("Utility right edge aligns with viewport right edge", abs(reload.right.value - vpMobile.right.value) < 2f)
    }

    @Test
    fun artifactCodeAndConsolePanes_renderBalancedToolbarsAt320dp() {
        val sample = ArtifactItem(
            id = "art-2",
            title = "Widget",
            language = "html",
            content = "<div>A</div>",
            kind = "html",
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ArtifactCodePane(
                    artifact = sample,
                    editedContent = "<div>B</div>",
                    onEditedContentChange = {},
                    lineCount = 1,
                    sizeKbText = "12 B",
                    hasUnsavedEdits = true,
                    isPreviewable = true,
                    copiedEditorCode = false,
                    onCopyCode = {},
                    onSaveCode = {},
                    onResetCode = {},
                    onOpenPreview = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        val save = composeTestRule.onNodeWithTag("artifact_save_code_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val reset = composeTestRule.onNodeWithTag("artifact_reset_code_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        val preview = composeTestRule.onNodeWithTag("artifact_code_preview_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Edit action row must share top", abs(save.top.value - reset.top.value) < 2f && abs(reset.top.value - preview.top.value) < 2f)
        assertTrue("Edit actions must have equal width", abs(save.width.value - reset.width.value) < 2f && abs(reset.width.value - preview.width.value) < 2f)
    }

    @Test
    fun artifactConsolePane_filterGridAndClearButtonAlignCleanly() {
        val sample = ArtifactItem(
            id = "art-3",
            title = "App",
            language = "html",
            content = "<script>console.log('ok')</script>",
            kind = "html",
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                val logs = remember {
                    mutableStateListOf(
                        ArtifactConsoleEntry("1", "log", "ok"),
                        ArtifactConsoleEntry("2", "error", "boom"),
                    )
                }
                ArtifactConsolePane(
                    activeArtifact = sample,
                    consoleLogs = logs,
                    consoleFilter = ConsoleFilter.ALL,
                    onConsoleFilterChange = {},
                    copiedLogs = false,
                    onCopyLogs = {},
                    onClearLogs = { logs.clear() },
                    onFixWithAi = { _, _ -> },
                )
            }
        }
        composeTestRule.waitForIdle()
        val fAll = composeTestRule.onNodeWithTag("artifact_console_filter_all").assertIsDisplayed().getUnclippedBoundsInRoot()
        val fErr = composeTestRule.onNodeWithTag("artifact_console_filter_error").assertIsDisplayed().getUnclippedBoundsInRoot()
        val fWarn = composeTestRule.onNodeWithTag("artifact_console_filter_warn").assertIsDisplayed().getUnclippedBoundsInRoot()
        val fLog = composeTestRule.onNodeWithTag("artifact_console_filter_log").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("4 console filters must share one row", abs(fAll.top.value - fErr.top.value) < 2f && abs(fErr.top.value - fWarn.top.value) < 2f && abs(fWarn.top.value - fLog.top.value) < 2f)
        assertTrue(
            "4 console filters must have equal width",
            abs(fAll.width.value - fErr.width.value) < 2f &&
                abs(fErr.width.value - fWarn.width.value) < 2f &&
                abs(fWarn.width.value - fLog.width.value) < 2f,
        )
        val clearBtn = composeTestRule.onNodeWithTag("artifact_console_clear").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Clear button should align flush right under filter grid", abs(clearBtn.right.value - fErr.right.value) < 2f)
    }

    @Test
    fun studioSegmentedTabBar_compactStackedWorkspaceTabs_fillEvenlyWithBadges() {
        var selected by mutableIntStateOf(0)
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                StudioSegmentedTabBar(
                    tabs = listOf(
                        StudioTabItem(0, "Preview", Icons.Filled.Visibility, testTag = "workspace_tab_0"),
                        StudioTabItem(1, "Files", Icons.Filled.Code, badge = "27", testTag = "workspace_tab_1"),
                        StudioTabItem(2, "Terminal", Icons.Filled.Terminal, badge = "4", testTag = "workspace_tab_2"),
                        StudioTabItem(3, "Cloud VM", Icons.Filled.Cloud, testTag = "workspace_tab_3"),
                    ),
                    selectedIndex = selected,
                    onSelect = { selected = it },
                    compactStacked = true,
                )
            }
        }
        composeTestRule.waitForIdle()
        val w0 = composeTestRule.onNodeWithTag("workspace_tab_0").assertIsDisplayed().getUnclippedBoundsInRoot()
        val w1 = composeTestRule.onNodeWithTag("workspace_tab_1").assertIsDisplayed().getUnclippedBoundsInRoot()
        val w2 = composeTestRule.onNodeWithTag("workspace_tab_2").assertIsDisplayed().getUnclippedBoundsInRoot()
        val w3 = composeTestRule.onNodeWithTag("workspace_tab_3").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "All 4 workspace tabs must have equal width",
            abs(w0.width.value - w1.width.value) < 2f &&
                abs(w1.width.value - w2.width.value) < 2f &&
                abs(w2.width.value - w3.width.value) < 2f,
        )
        listOf("27", "4", "Cloud VM").forEach { text ->
            val n = composeTestRule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            assertTrue("Expected positive height for '$text'", n.getUnclippedBoundsInRoot().height.value > 0f)
        }
        composeTestRule.onNodeWithTag("workspace_tab_3").performClick()
        assertEquals(3, selected)
    }

    @Test
    fun daytonaCustomSandboxDialog_allPresetGroupsUseBalancedGrids() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                DaytonaCustomSandboxDialog(
                    visible = true,
                    onDismiss = {},
                    onCreate = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        val sLarge = composeTestRule.onNodeWithTag("custom_vm_snapshot_daytona-large").performScrollTo().getUnclippedBoundsInRoot()
        val sMed = composeTestRule.onNodeWithTag("custom_vm_snapshot_daytona-medium").performScrollTo().getUnclippedBoundsInRoot()
        val sSmall = composeTestRule.onNodeWithTag("custom_vm_snapshot_daytona-small").performScrollTo().getUnclippedBoundsInRoot()
        val sCustom = composeTestRule.onNodeWithTag("custom_vm_snapshot_custom").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Snapshot 2x2 widths must match", abs(sLarge.width.value - sMed.width.value) < 2f && abs(sSmall.width.value - sCustom.width.value) < 2f)
        assertTrue("Snapshot top/bottom rows must align", abs(sLarge.top.value - sMed.top.value) < 2f && abs(sSmall.top.value - sCustom.top.value) < 2f)

        val lTs = composeTestRule.onNodeWithTag("custom_vm_lang_typescript").performScrollTo().getUnclippedBoundsInRoot()
        val lPy = composeTestRule.onNodeWithTag("custom_vm_lang_python").performScrollTo().getUnclippedBoundsInRoot()
        val lJs = composeTestRule.onNodeWithTag("custom_vm_lang_javascript").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("3 languages must share row & width", abs(lTs.top.value - lJs.top.value) < 2f && abs(lTs.width.value - lPy.width.value) < 2f && abs(lPy.width.value - lJs.width.value) < 2f)

        val dNever = composeTestRule.onNodeWithTag("custom_vm_autodelete_-1").performScrollTo().getUnclippedBoundsInRoot()
        val d24h = composeTestRule.onNodeWithTag("custom_vm_autodelete_1440").performScrollTo().getUnclippedBoundsInRoot()
        val d7d = composeTestRule.onNodeWithTag("custom_vm_autodelete_10080").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("3 auto-delete options must share row & width", abs(dNever.top.value - d7d.top.value) < 2f && abs(dNever.width.value - d24h.width.value) < 2f && abs(d24h.width.value - d7d.width.value) < 2f)

        val r1 = composeTestRule.onNodeWithTag("custom_vm_res_1").performScrollTo().getUnclippedBoundsInRoot()
        val r2 = composeTestRule.onNodeWithTag("custom_vm_res_2").performScrollTo().getUnclippedBoundsInRoot()
        val r4 = composeTestRule.onNodeWithTag("custom_vm_res_4").performScrollTo().getUnclippedBoundsInRoot()
        val r0 = composeTestRule.onNodeWithTag("custom_vm_res_0").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Resources 2x2 widths must match", abs(r1.width.value - r2.width.value) < 2f && abs(r4.width.value - r0.width.value) < 2f)
    }

    @Test
    fun remotionRenderDialog_formatOutputUsesBalancedTwoByTwoGrid() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                RemotionRenderDialog(
                    workspace = VirtualWorkspace(),
                    daytonaBusy = false,
                    onRender = { _, _, _, _, _, _, _ -> },
                    onQuickGenerateAudio = { _, _, _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        val mp4 = composeTestRule.onNodeWithText("MP4 (H.264)", useUnmergedTree = true).performScrollTo().getUnclippedBoundsInRoot()
        val webm = composeTestRule.onNodeWithText("WebM (VP8)", useUnmergedTree = true).performScrollTo().getUnclippedBoundsInRoot()
        val gif = composeTestRule.onNodeWithText("GIF", useUnmergedTree = true).performScrollTo().getUnclippedBoundsInRoot()
        val png = composeTestRule.onNodeWithText("Cover PNG", useUnmergedTree = true).performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Top format row must align", abs(mp4.top.value - webm.top.value) < 2f)
        assertTrue("Bottom format row must align", abs(gif.top.value - png.top.value) < 2f)
        assertTrue("Format columns must align vertically", abs(mp4.left.value - gif.left.value) < 4f || abs(webm.left.value - png.left.value) < 24f)
    }
}
