package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.components.ChatComposer
import com.adamstudio.workspace.ui.components.ComposerModeSelectorDialog
import com.adamstudio.workspace.ui.components.WelcomeScreen
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class HarnessBuilderUiRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun welcomeScreen_rendersHarnessBuilderCardIn2x2GridAndSelectsMode() {
        var selectedMode: BuilderMode? = null
        composeTestRule.setContent {
            AdamStudioTheme {
                WelcomeScreen(
                    currentModelInfo = ModelCatalog.getModelInfo(ModelCatalog.DEFAULT_MODEL_ID),
                    thinkingEnabled = true,
                    thinkingLevel = ThinkingLevel.MEDIUM,
                    activeKeyCount = 0,
                    keyPoolSummary = null,
                    builderMode = BuilderMode.HARNESS_BUILDER,
                    onSelectBuilderMode = { selectedMode = it },
                    onOpenWorkspace = {},
                    onSendPrompt = {},
                    onPrefillPrompt = {},
                    onOpenDialog = {},
                )
            }
        }

        composeTestRule.onNodeWithText("HARNESS BUILDER · AGENT SYSTEMS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_mode_harness_builder").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_mode_harness_builder").performClick()
        assertEquals(BuilderMode.HARNESS_BUILDER, selectedMode)
    }

    @Test
    fun composerModeSelectorDialog_displaysHarnessBuilderOptionAndTriggersCallback() {
        var pickedMode: BuilderMode? = null
        composeTestRule.setContent {
            AdamStudioTheme {
                ComposerModeSelectorDialog(
                    currentMode = BuilderMode.CHAT,
                    onDismiss = {},
                    onSelectMode = { pickedMode = it },
                )
            }
        }

        composeTestRule.onNodeWithText("Harness Builder").assertIsDisplayed()
        composeTestRule.onNodeWithText("Agent Systems").assertIsDisplayed()
        composeTestRule.onNodeWithText("Harness Builder").performClick()
        assertEquals(BuilderMode.HARNESS_BUILDER, pickedMode)
    }

    @Test
    fun chatComposer_showsHarnessBadgeAndPlaceholderWhenInHarnessBuilderMode() {
        composeTestRule.setContent {
            AdamStudioTheme {
                ChatComposer(
                    draft = "",
                    previousDraftBeforeEnhance = null,
                    isEnhancingPrompt = false,
                    attachments = emptyList(),
                    visualTarget = null,
                    modelId = ModelCatalog.DEFAULT_MODEL_ID,
                    builderMode = BuilderMode.HARNESS_BUILDER,
                    isStreaming = false,
                    isRecordingAudio = false,
                    recordingSeconds = 0,
                    isTranscribing = false,
                    transcribeStatus = "",
                    settings = AppSettings(),
                    onDraftChange = {},
                    onSend = {},
                    onStop = {},
                    onClearVisualTarget = {},
                    onRemoveAttachment = {},
                    onPickVisualMedia = {},
                    onPickDocuments = {},
                    onToggleVoiceInput = {},
                    onCancelRecording = {},
                    onEnhancePrompt = {},
                    onUndoEnhance = {},
                    onToggleBuilderMode = {},
                    onUpdateSettings = {},
                    onSelectPersona = {},
                    onOpenDialog = {},
                    onVoicePermissionDenied = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Harness").assertIsDisplayed()
        composeTestRule.onNodeWithText("Deskripsikan agent harness, tool, guardrails, atau stack target…").assertIsDisplayed()
    }

    @Test
    fun existingModes_onWelcomeScreenAndModeDialog_remainSelectableWithoutInterference() {
        val clickedModes = mutableListOf<BuilderMode>()
        composeTestRule.setContent {
            AdamStudioTheme {
                WelcomeScreen(
                    currentModelInfo = ModelCatalog.getModelInfo(ModelCatalog.DEFAULT_MODEL_ID),
                    thinkingEnabled = true,
                    thinkingLevel = ThinkingLevel.MEDIUM,
                    activeKeyCount = 0,
                    keyPoolSummary = null,
                    builderMode = BuilderMode.CHAT,
                    onSelectBuilderMode = { clickedModes += it },
                    onOpenWorkspace = {},
                    onSendPrompt = {},
                    onPrefillPrompt = {},
                    onOpenDialog = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("welcome_mode_chat").performClick()
        composeTestRule.onNodeWithTag("welcome_mode_emergent").performClick()
        composeTestRule.onNodeWithTag("welcome_mode_reanimate").performClick()
        composeTestRule.onNodeWithTag("welcome_mode_harness_builder").performClick()
        composeTestRule.waitForIdle()
        assertEquals(
            listOf(
                BuilderMode.CHAT,
                BuilderMode.EMERGENT,
                BuilderMode.REANIMATE,
                BuilderMode.HARNESS_BUILDER,
            ),
            clickedModes,
        )
    }
}
