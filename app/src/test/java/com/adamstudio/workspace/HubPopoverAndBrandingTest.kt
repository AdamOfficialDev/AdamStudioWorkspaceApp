package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.components.StudioHubPopoverDialog
import com.adamstudio.workspace.ui.components.WelcomeScreen
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class HubPopoverAndBrandingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun hubPopover_hidesDesktopShortcuts_removesDuplicateThemePill_andTriggersActions() {
        var commandClicked = false
        var zenClicked = false
        var themeClicked = false
        var settingsClicked = false

        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                StudioHubPopoverDialog(
                    currentModelInfo = ModelCatalog.PRESET_MODELS.first(),
                    thinkingLevel = ThinkingLevel.HIGH,
                    readyCount = 0,
                    activeKeyCount = 0,
                    skin = ThemeSkin.OBSIDIAN,
                    zenMode = false,
                    hasActiveConversation = true,
                    githubRepoLabel = null,
                    onDismiss = {},
                    onSelectModel = {},
                    onOpenWorkspace = {},
                    onOpenGitHub = {},
                    onOpenImport = {},
                    onOpenBookmarks = {},
                    onOpenCommandPalette = { commandClicked = true },
                    onCycleSkin = { themeClicked = true },
                    onToggleZenMode = { zenClicked = true },
                    onOpenContextOrShortcuts = {},
                    onOpenSettings = { settingsClicked = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        // Desktop shortcut keycaps must not exist on mobile
        composeTestRule.onNodeWithText("Ctrl+K").assertDoesNotExist()
        composeTestRule.onNodeWithText("Ctrl+\\").assertDoesNotExist()

        // Single theme label (no duplicate Obsidian pill)
        composeTestRule.onNodeWithText("Obsidian").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hub_theme_button").performClick()
        composeTestRule.onNodeWithTag("hub_zen_mode_button").performClick()
        composeTestRule.onNodeWithTag("hub_command_palette_row").performClick()
        composeTestRule.onNodeWithTag("hub_settings_button").performClick()

        assertTrue(themeClicked)
        assertTrue(zenClicked)
        assertTrue(commandClicked)
        assertTrue(settingsClicked)
    }

    @Test
    fun welcomeScreen_displaysAdamStudioWorkspaceBranding() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.PAPER) {
                WelcomeScreen(
                    currentModelInfo = ModelCatalog.PRESET_MODELS.first(),
                    thinkingEnabled = true,
                    thinkingLevel = ThinkingLevel.HIGH,
                    activeKeyCount = 0,
                    keyPoolSummary = null,
                    builderMode = BuilderMode.CHAT,
                    onSelectBuilderMode = {},
                    onOpenWorkspace = {},
                    onSendPrompt = {},
                    onPrefillPrompt = {},
                    onOpenDialog = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("welcome_brand_title").assertIsDisplayed()
        composeTestRule.onNodeWithText("Adam Studio Workspace").assertIsDisplayed()
        composeTestRule.onNodeWithText("Mau bangun apa hari ini?").assertDoesNotExist()
    }
}
