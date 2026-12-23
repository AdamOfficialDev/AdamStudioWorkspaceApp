package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.transport.buildGeminiPayload
import com.adamstudio.workspace.ui.components.QuickConfigPopoverDialog
import com.adamstudio.workspace.ui.dialogs.ConnectorsDialog
import com.adamstudio.workspace.ui.dialogs.McpApprovalDialog
import com.adamstudio.workspace.ui.dialogs.ModelSelectorDialog
import com.adamstudio.workspace.ui.dialogs.SettingsDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h740dp-xhdpi")
class HeliumXHighAndBalancedGridRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun modelCatalog_defaultsToGeminiHelium_withXHighCapabilitiesAndFallback() {
        assertEquals("gemini-helium", ModelCatalog.DEFAULT_MODEL_ID)
        assertEquals("gemini-helium", ModelCatalog.PRESET_MODELS.first().id)

        val helium = ModelCatalog.getModelInfo("gemini-helium")
        assertEquals("Gemini Helium", helium.name)
        assertEquals(1_048_576, helium.contextLimit)
        assertEquals(1.5, helium.inputPricePerMillion, 0.0001)
        assertEquals(7.5, helium.outputPricePerMillion, 0.0001)
        assertTrue(helium.isNew)

        val heliumCaps = ModelCatalog.getModelThinkingCapabilities("gemini-helium")
        assertTrue(heliumCaps.supported)
        assertFalse(heliumCaps.canDisable)
        assertEquals(
            listOf(
                ThinkingLevel.MINIMAL,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
                ThinkingLevel.XHIGH,
            ),
            heliumCaps.supportedLevels,
        )
        assertEquals(ThinkingLevel.HIGH, heliumCaps.defaultLevel)

        val hydrogen = ModelCatalog.getModelInfo("gemini-4-hydrogen")
        assertFalse(hydrogen.isNew)
        val hydrogenCaps = ModelCatalog.getModelThinkingCapabilities("gemini-4-hydrogen")
        assertEquals(
            listOf(
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
                ThinkingLevel.XHIGH,
            ),
            hydrogenCaps.supportedLevels,
        )
        assertFalse(hydrogenCaps.supportedLevels.contains(ThinkingLevel.MINIMAL))

        // Dynamic flagship regex also includes neon -> XHIGH
        assertTrue(
            ModelCatalog.getModelThinkingCapabilities("gemini-4-neon")
                .supportedLevels.contains(ThinkingLevel.XHIGH),
        )

        // Fallback safety for non-XHIGH models
        assertEquals(
            ThinkingLevel.XHIGH,
            ModelCatalog.resolveValidThinkingLevel("gemini-helium", ThinkingLevel.XHIGH),
        )
        assertEquals(
            ThinkingLevel.XHIGH,
            ModelCatalog.resolveValidThinkingLevel("gemini-4-hydrogen", ThinkingLevel.XHIGH),
        )
        assertEquals(
            ThinkingLevel.HIGH,
            ModelCatalog.resolveValidThinkingLevel("gemini-3.8-flash", ThinkingLevel.XHIGH),
        )
        assertEquals(
            ThinkingLevel.OFF,
            ModelCatalog.resolveValidThinkingLevel("gemini-1.5-flash", ThinkingLevel.XHIGH),
        )

        assertEquals("He", StudioFormatUtils.shortModelTag("gemini-helium"))
        assertEquals("H4", StudioFormatUtils.shortModelTag("gemini-4-hydrogen"))
    }

    @Test
    fun thinkingLevelXHigh_serializesToOfficialApiContractAndPersistsJson() {
        assertEquals("XHIGH", ModelCatalog.THINKING_LEVEL_META[ThinkingLevel.XHIGH]?.apiValue)
        val payload = buildGeminiPayload(
            contents = JSONArray(),
            systemInstruction = "",
            maxOutputTokens = 8192,
            includeThoughts = true,
            thinkingLevel = ThinkingLevel.XHIGH,
            withThinkingConfig = true,
            functionDeclarations = null,
            withGoogleSearch = false,
            withUrlContext = false,
            withToolConfig = false,
        )
        val thinkingConfig = payload.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("XHIGH", thinkingConfig.getString("thinkingLevel"))
        assertTrue(thinkingConfig.getBoolean("includeThoughts"))

        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val encoded = json.encodeToString(AppSettings.serializer(), AppSettings(thinkingLevel = ThinkingLevel.XHIGH))
        assertTrue("Expected xhigh serial name in JSON: $encoded", encoded.contains("\"xhigh\""))
        val decoded = json.decodeFromString(AppSettings.serializer(), encoded)
        assertEquals(ThinkingLevel.XHIGH, decoded.thinkingLevel)
    }

    @Test
    fun settingsPersonaTab_heliumDisplaysXHighInBalancedGridAndSaves() {
        var saved: AppSettings? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                SettingsDialog(
                    initialTab = 2,
                    settings = AppSettings(thinkingLevel = ThinkingLevel.HIGH),
                    activeModelId = ModelCatalog.DEFAULT_MODEL_ID,
                    keyPoolSummary = null,
                    onSaveSettings = { saved = it },
                    onProbeKeys = {},
                    onClearKeyCooldowns = {},
                    onExportBackup = {},
                    onImportBackup = {},
                    onClearAllConversations = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        val minimal = composeTestRule.onNodeWithTag("settings_thinking_level_minimal").performScrollTo().getUnclippedBoundsInRoot()
        val low = composeTestRule.onNodeWithTag("settings_thinking_level_low").performScrollTo().getUnclippedBoundsInRoot()
        val medium = composeTestRule.onNodeWithTag("settings_thinking_level_medium").performScrollTo().getUnclippedBoundsInRoot()
        val high = composeTestRule.onNodeWithTag("settings_thinking_level_high").performScrollTo().getUnclippedBoundsInRoot()
        val xhigh = composeTestRule.onNodeWithTag("settings_thinking_level_xhigh").performScrollTo().getUnclippedBoundsInRoot()

        // 5 items in 3+2 balanced grid: top 3 equal width, bottom 2 equal width spanning same total width
        assertTrue("Top row widths must match", abs(minimal.width.value - low.width.value) < 2f && abs(low.width.value - medium.width.value) < 2f)
        assertTrue("Bottom row widths must match", abs(high.width.value - xhigh.width.value) < 2f)
        assertTrue("Bottom row right edge should align with top row", abs(xhigh.right.value - medium.right.value) < 2f)

        composeTestRule.onNodeWithTag("settings_thinking_level_xhigh").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_save_button").performClick()
        assertEquals(ThinkingLevel.XHIGH, saved?.thinkingLevel)
    }

    @Test
    fun connectorEditor_narrow320dp_presetsAndToolCapsUseBalancedRowsWithoutClipping() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ConnectorsDialog(
                    connectors = listOf(
                        McpConnectorConfig(
                            id = "c1",
                            name = "Composio",
                            url = "https://connect.composio.dev/mcp",
                            apiKey = "ak_123",
                        ),
                    ),
                    testingConnectorId = null,
                    onSaveConnector = { _, _ -> },
                    onDeleteConnector = {},
                    onToggleConnector = { _, _ -> },
                    onToggleTool = { _, _, _ -> },
                    onRefreshTools = {},
                    onTestAndDiscover = { _, _ -> McpConnectorTestResult(ok = true) },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Card badges: 3 items (Belum dites, AES-256, Izin tulis) should sit in one balanced 3-col row
        val belumDites = composeTestRule.onNodeWithText("Belum dites", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val aesBadge = composeTestRule.onNodeWithText("AES-256", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val izinTulis = composeTestRule.onNodeWithText("Izin tulis", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Card badges must align on a single row", abs(belumDites.top.value - izinTulis.top.value) < 2f)
        assertTrue("Card badges must stay single line", aesBadge.height.value < 28f)

        // Open editor via + Custom MCP
        composeTestRule.onNodeWithTag("connectors_add_custom").performClick()
        composeTestRule.waitForIdle()

        val composio = composeTestRule.onNodeWithTag("connector_preset_composio").performScrollTo().getUnclippedBoundsInRoot()
        val zapier = composeTestRule.onNodeWithTag("connector_preset_zapier").performScrollTo().getUnclippedBoundsInRoot()
        val custom = composeTestRule.onNodeWithTag("connector_preset_custom").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("3 preset buttons must share one row", abs(composio.top.value - custom.top.value) < 2f)
        assertTrue("3 preset buttons must have equal width", abs(composio.width.value - zapier.width.value) < 2f && abs(zapier.width.value - custom.width.value) < 2f)

        val cap12 = composeTestRule.onNodeWithTag("connector_cap_12").performScrollTo().getUnclippedBoundsInRoot()
        val cap24 = composeTestRule.onNodeWithTag("connector_cap_24").performScrollTo().getUnclippedBoundsInRoot()
        val cap48 = composeTestRule.onNodeWithTag("connector_cap_48").performScrollTo().getUnclippedBoundsInRoot()
        val cap64 = composeTestRule.onNodeWithTag("connector_cap_64").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("4 tool cap buttons must share one row", abs(cap12.top.value - cap64.top.value) < 2f)
        assertTrue(
            "4 tool cap buttons must have equal width",
            abs(cap12.width.value - cap24.width.value) < 2f &&
                abs(cap24.width.value - cap48.width.value) < 2f &&
                abs(cap48.width.value - cap64.width.value) < 2f,
        )
        composeTestRule.onNodeWithText("Maks 24 tools").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun mcpApprovalAndModelSelector_renderHeliumAndBalancedBadgesCleanly() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                McpApprovalDialog(
                    approval = McpPendingApproval(
                        id = "ap-1",
                        connectorId = "c1",
                        connectorName = "Composio Workspace",
                        toolName = "GMAIL_SEND_EMAIL",
                        argsSummary = "to=user@example.com",
                        argsJson = """{"to":"user@example.com"}""",
                    ),
                    onDecision = { _, _ -> },
                )
            }
        }
        composeTestRule.waitForIdle()
        val svc = composeTestRule.onNodeWithText("Gmail", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val perm = composeTestRule.onNodeWithText("Perlu Izin", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Service and permission badges must align on one row", abs(svc.top.value - perm.top.value) < 2f)
        assertTrue("Service badge must stay single line", svc.height.value < 28f)
    }

    @Test
    fun modelSelectorDialog_showsHeliumDefaultAndHydrogenWithEqualMetricChips() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ModelSelectorDialog(
                    activeModelId = ModelCatalog.DEFAULT_MODEL_ID,
                    customSavedModels = emptyList(),
                    onSelectModel = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("model_card_gemini-helium").assertIsDisplayed()
        composeTestRule.onNodeWithTag("model_card_gemini-4-hydrogen").performScrollTo().assertIsDisplayed()
        val ctxNodes = composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("1M context"), useUnmergedTree = true)
        assertTrue("Helium and Flash share 1M context label", ctxNodes.fetchSemanticsNodes().isNotEmpty())
        val ctxBounds = ctxNodes[0].performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("1M context chip must stay single line", ctxBounds.height.value < 28f)
        val allIn = composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("In $1.5/1M"), useUnmergedTree = true)
        val allOut = composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("Out $7.5/1M"), useUnmergedTree = true)
        assertTrue("Both Helium and Hydrogen show In $1.5/1M chip", allIn.fetchSemanticsNodes().size >= 2)
        assertTrue("Both Helium and Hydrogen show Out $7.5/1M chip", allOut.fetchSemanticsNodes().size >= 2)
        val firstInBounds = allIn[0].getUnclippedBoundsInRoot()
        val firstOutBounds = allOut[0].getUnclippedBoundsInRoot()
        assertTrue("Metric chips on same card must have equal width", abs(firstInBounds.width.value - firstOutBounds.width.value) < 2f)
    }

    @Test
    fun quickConfigPopover_heliumMandatoryThinking_rendersBalanced3Plus2GridAndUpdatesSettings() {
        var updated: AppSettings? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                QuickConfigPopoverDialog(
                    modelId = ModelCatalog.DEFAULT_MODEL_ID,
                    draft = "",
                    isEnhancingPrompt = false,
                    settings = AppSettings(
                        thinkingLevel = ThinkingLevel.HIGH,
                        includeThoughts = false,
                    ),
                    onDismiss = {},
                    onOpenModelSelector = {},
                    onOpenTemplates = {},
                    onEnhancePrompt = {},
                    onUpdateSettings = { updated = it },
                    onSelectPersona = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        val minimal = composeTestRule.onNodeWithTag("quick_config_thinking_level_minimal").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val low = composeTestRule.onNodeWithTag("quick_config_thinking_level_low").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val medium = composeTestRule.onNodeWithTag("quick_config_thinking_level_medium").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val high = composeTestRule.onNodeWithTag("quick_config_thinking_level_high").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val xhigh = composeTestRule.onNodeWithTag("quick_config_thinking_level_xhigh").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue("Top row must share vertical top", abs(minimal.top.value - low.top.value) < 2f && abs(low.top.value - medium.top.value) < 2f)
        assertTrue("Top row widths must match", abs(minimal.width.value - low.width.value) < 2f && abs(low.width.value - medium.width.value) < 2f)
        assertTrue("Bottom row must share vertical top", abs(high.top.value - xhigh.top.value) < 2f)
        assertTrue("Bottom row widths must match", abs(high.width.value - xhigh.width.value) < 2f)
        assertTrue("Bottom row right edge should align with medium", abs(xhigh.right.value - medium.right.value) < 2f)

        composeTestRule.onNodeWithTag("quick_config_thinking_level_xhigh").performScrollTo().performClick()
        assertEquals(ThinkingLevel.XHIGH, updated?.thinkingLevel)
        assertEquals(true, updated?.includeThoughts)
    }
}
