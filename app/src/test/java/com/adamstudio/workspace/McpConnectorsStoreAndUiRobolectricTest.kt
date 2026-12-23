package com.adamstudio.workspace

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.McpConnectorStore
import com.adamstudio.workspace.data.local.SecretVault
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.McpApprovalDecision
import com.adamstudio.workspace.data.model.McpAuthHeaderType
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorPresets
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.McpDiscoveredTool
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.dialogs.ConnectorsDialog
import com.adamstudio.workspace.ui.dialogs.McpApprovalDialog
import com.adamstudio.workspace.ui.dialogs.SettingsDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class McpConnectorsStoreAndUiRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun connectorStore_decodesLegacyJsonWithoutOptionalFields_andDecryptsSecrets() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = McpConnectorStore(
            context = ctx,
            encryptSecret = { "${SecretVault.CIPHER_PREFIX}enc:$it" },
            decryptSecret = { raw -> raw.removePrefix("${SecretVault.CIPHER_PREFIX}enc:") },
            isVaultReady = { true },
        )
        // Legacy JSON missing newer optional fields (alwaysAllowedTools, lastServerName, lastProtocolVersion, readOnlyHint, etc.)
        val legacyJson = """
            [
              {
                "id": "leg-1",
                "name": "Composio Legacy",
                "url": "https://connect.composio.dev/mcp",
                "apiKey": "${SecretVault.CIPHER_PREFIX}enc:ak_legacy_777",
                "discoveredTools": [
                  { "name": "GMAIL_FETCH_EMAILS" }
                ]
              }
            ]
        """.trimIndent()
        val decoded = store.decodeAndDecrypt(legacyJson)
        assertEquals(1, decoded.size)
        assertEquals("Composio Legacy", decoded[0].name)
        assertEquals("ak_legacy_777", decoded[0].apiKey)
        assertEquals(McpAuthHeaderType.X_API_KEY, decoded[0].authHeaderType)
        assertTrue(decoded[0].enabled)
        assertTrue(decoded[0].confirmWriteActions)
        assertTrue(decoded[0].alwaysAllowedTools.isEmpty())
        assertEquals("GMAIL_FETCH_EMAILS", decoded[0].discoveredTools[0].name)
        assertTrue(decoded[0].discoveredTools[0].enabled)

        // Corrupted JSON degrades safely to empty list
        assertTrue(store.decodeAndDecrypt("{not-json").isEmpty())
    }

    @Test
    fun connectorsDialog_emptyOnboarding_opensComposioPresetPrefilled() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ConnectorsDialog(
                    connectors = emptyList(),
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
        composeTestRule.onNodeWithText("Composio MCP (Direkomendasikan)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("connectors_add_composio").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Tambah Konektor MCP").assertIsDisplayed()
        composeTestRule.onNodeWithText(McpConnectorPresets.COMPOSIO.defaultUrl).assertIsDisplayed()
        composeTestRule.onNodeWithTag("connector_cap_64").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("connector_test_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun connectorsDialog_connectedCard_expandsToolsAndTogglesTrustAndConnector() {
        var toggledConnector: Boolean? = null
        var toggledTool: Pair<String, Boolean>? = null
        val trustChanges = mutableListOf<Pair<String, Boolean>>()
        val sample = McpConnectorConfig(
            id = "comp-1",
            name = "Composio Personal",
            url = "https://connect.composio.dev/mcp",
            enabled = true,
            confirmWriteActions = true,
            // Include a stale tool name & a read-only tool name to ensure auto-izin badge counts only active non-read tools
            alwaysAllowedTools = setOf("GMAIL_CREATE_DRAFT", "GMAIL_FETCH_EMAILS", "REMOVED_TOOL"),
            lastConnectedAt = 1700000000000L,
            discoveredTools = listOf(
                McpDiscoveredTool("GMAIL_FETCH_EMAILS", "Fetch unread emails", enabled = true),
                McpDiscoveredTool("GMAIL_SEND_EMAIL", "Send an email", enabled = false),
                McpDiscoveredTool("GMAIL_CREATE_DRAFT", "Create email draft", enabled = true),
            ),
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ConnectorsDialog(
                    connectors = listOf(sample),
                    testingConnectorId = null,
                    onSaveConnector = { _, _ -> },
                    onDeleteConnector = {},
                    onToggleConnector = { _, enabled -> toggledConnector = enabled },
                    onToggleTool = { _, tool, enabled -> toggledTool = tool to enabled },
                    onToggleToolAlwaysAllowed = { _, tool, allow -> trustChanges.add(tool to allow) },
                    onRefreshTools = {},
                    onTestAndDiscover = { _, _ -> McpConnectorTestResult(ok = true) },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Composio Personal").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 auto-izin").assertIsDisplayed()
        composeTestRule.onNodeWithTag("connector_expand_tools_comp-1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Gmail · Fetch Emails").assertIsDisplayed()
        composeTestRule.onNodeWithText("GMAIL_FETCH_EMAILS").assertIsDisplayed()
        composeTestRule.onNodeWithText("READ").assertIsDisplayed()
        composeTestRule.onNodeWithText("ACTION").assertIsDisplayed()
        composeTestRule.onNodeWithText("AUTO").assertIsDisplayed()

        composeTestRule.onNodeWithTag("connector_trust_GMAIL_SEND_EMAIL").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("connector_trust_GMAIL_CREATE_DRAFT").performScrollTo().performClick()
        assertEquals(
            listOf("GMAIL_SEND_EMAIL" to true, "GMAIL_CREATE_DRAFT" to false),
            trustChanges,
        )

        composeTestRule.onNodeWithTag("connector_toggle_comp-1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(false, toggledConnector)
        assertEquals(null, toggledTool)
    }

    @Test
    fun mcpApprovalDialog_rendersArgsTogglesRawJsonAndHandlesAllDecisions() {
        var decision: Pair<String, McpApprovalDecision>? = null
        val req = McpPendingApproval(
            id = "apr-1",
            connectorId = "comp-1",
            connectorName = "Composio",
            toolName = "GMAIL_SEND_EMAIL",
            argsSummary = "to=boss@company.com",
            argsJson = """{"to":"boss@company.com","subject":"Update"}""",
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                McpApprovalDialog(
                    approval = req,
                    onDecision = { id, choice -> decision = id to choice },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Gmail").assertIsDisplayed()
        composeTestRule.onNodeWithText("Send Email").assertIsDisplayed()
        composeTestRule.onNodeWithText("GMAIL_SEND_EMAIL").assertIsDisplayed()
        composeTestRule.onNodeWithText("to").assertIsDisplayed()
        composeTestRule.onNodeWithText("boss@company.com").assertIsDisplayed()
        composeTestRule.onNodeWithText("JSON").assertIsDisplayed()

        composeTestRule.onNodeWithTag("mcp_approval_raw_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ringkas").assertIsDisplayed()

        composeTestRule.onNodeWithTag("mcp_approval_deny_button").performClick()
        assertEquals("apr-1" to McpApprovalDecision.DENY, decision)

        composeTestRule.onNodeWithTag("mcp_approval_allow_button").performClick()
        assertEquals("apr-1" to McpApprovalDecision.ALLOW_ONCE, decision)

        composeTestRule.onNodeWithTag("mcp_approval_allow_always_button").performClick()
        assertEquals("apr-1" to McpApprovalDecision.ALLOW_ALWAYS, decision)
        assertFalse(decision!!.first.isBlank())
    }

    @Test
    fun mcpApprovalDialog_showsMetaToolCallout_forComposioMultiExecute() {
        val req = McpPendingApproval(
            id = "apr-meta",
            connectorId = "comp-1",
            connectorName = "Composio Gateway",
            toolName = "COMPOSIO_MULTI_EXECUTE_TOOL",
            argsSummary = "tools=[GMAIL_SEND_EMAIL]",
            argsJson = """{"tools":["GMAIL_SEND_EMAIL"]}""",
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                McpApprovalDialog(
                    approval = req,
                    onDecision = { _, _ -> },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Composio Gateway").assertIsDisplayed()
        composeTestRule.onNodeWithText("Composio").assertIsDisplayed()
        composeTestRule.onNodeWithText("Multi Execute Tool").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Meta-tool gateway ini bisa menjalankan aksi baca maupun tulis (mis. Gmail, Sheets). Kalau kamu pilih Selalu Izinkan, aksi serupa berikutnya akan langsung jalan tanpa bertanya lagi.",
        ).assertIsDisplayed()
    }

    @Test
    fun connectorsDialog_largeToolList_filtersByCategoryAndSearch() {
        val sample = McpConnectorConfig(
            id = "comp-big",
            name = "Composio Big",
            url = "https://connect.composio.dev/mcp",
            enabled = true,
            confirmWriteActions = true,
            alwaysAllowedTools = setOf("GMAIL_CREATE_DRAFT"),
            lastConnectedAt = 1700000000000L,
            discoveredTools = listOf(
                McpDiscoveredTool("GMAIL_FETCH_EMAILS", "Fetch inbox"),
                McpDiscoveredTool("GMAIL_SEND_EMAIL", "Send mail"),
                McpDiscoveredTool("GMAIL_CREATE_DRAFT", "Create draft"),
                McpDiscoveredTool("GOOGLESHEETS_GET_VALUES", "Read sheet"),
                McpDiscoveredTool("GOOGLESHEETS_APPEND_ROW", "Append row"),
                McpDiscoveredTool("YOUTUBE_LIST_VIDEOS", "List videos"),
                McpDiscoveredTool("CANVA_SEARCH_DESIGNS", "Search designs"),
            ),
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ConnectorsDialog(
                    connectors = listOf(sample),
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
        composeTestRule.onNodeWithTag("connector_expand_tools_comp-big").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("connector_tool_search_comp-big").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("connector_filter_comp-big_auto").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("GMAIL_CREATE_DRAFT").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("GMAIL_SEND_EMAIL").assertDoesNotExist()

        composeTestRule.onNodeWithTag("connector_filter_comp-big_all").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("connector_tool_search_input_comp-big").performScrollTo().performTextInput("canva")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("CANVA_SEARCH_DESIGNS").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("YOUTUBE_LIST_VIDEOS").assertDoesNotExist()

        composeTestRule.onNodeWithTag("connector_tool_search_input_comp-big").performScrollTo().performTextInput("zzz_none")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Tidak ada tool yang cocok dengan filter.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun connectorsDialog_autoAllowedBadgeStaysSingleLine_andDeleteRequiresInlineConfirm() {
        val deletedIds = mutableListOf<String>()
        val sample = McpConnectorConfig(
            id = "comp-guard",
            name = "Composio",
            url = "https://connect.composio.dev/mcp",
            apiKey = "ck_live_example",
            enabled = true,
            confirmWriteActions = true,
            alwaysAllowedTools = setOf("GMAIL_SEND_EMAIL", "GMAIL_CREATE_DRAFT", "GMAIL_REPLY", "GMAIL_DELETE_THREAD"),
            lastConnectedAt = 1700000000000L,
            discoveredTools = listOf(
                McpDiscoveredTool("GMAIL_SEND_EMAIL", "Send"),
                McpDiscoveredTool("GMAIL_CREATE_DRAFT", "Draft"),
                McpDiscoveredTool("GMAIL_REPLY", "Reply"),
                McpDiscoveredTool("GMAIL_DELETE_THREAD", "Delete"),
            ),
        )
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                ConnectorsDialog(
                    connectors = listOf(sample),
                    testingConnectorId = null,
                    onSaveConnector = { _, _ -> },
                    onDeleteConnector = { deletedIds.add(it) },
                    onToggleConnector = { _, _ -> },
                    onToggleTool = { _, _, _ -> },
                    onRefreshTools = {},
                    onTestAndDiscover = { _, _ -> McpConnectorTestResult(ok = true) },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        val headerBounds = composeTestRule.onNodeWithText("Connectors (MCP)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Header should stay single line", headerBounds.height.value < 32f)
        val badgeBounds = composeTestRule.onNodeWithText("4 auto-izin", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Auto-izin badge must not wrap vertically: height=${badgeBounds.height}", badgeBounds.height.value < 28f)

        composeTestRule.onNodeWithTag("connector_delete_comp-guard").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Batal").performClick()
        composeTestRule.waitForIdle()
        assertTrue("Cancel must not delete connector", deletedIds.isEmpty())

        composeTestRule.onNodeWithTag("connector_delete_comp-guard").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("connector_confirm_delete_comp-guard").performClick()
        assertEquals(listOf("comp-guard"), deletedIds)
    }

    @Test
    fun settingsDialog_personaTab_thinkingLevelFlowDisplaysAllLevelsAndUpdatesDraft() {
        var saved: AppSettings? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                SettingsDialog(
                    initialTab = 2,
                    settings = AppSettings(thinkingLevel = ThinkingLevel.HIGH),
                    activeModelId = "gemini-3.8-flash",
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
        composeTestRule.onNodeWithTag("settings_thinking_level_flow").performScrollTo().assertIsDisplayed()
        listOf("off", "minimal", "low", "medium", "high").forEach { levelId ->
            composeTestRule.onNodeWithTag("settings_thinking_level_$levelId").performScrollTo().assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag("settings_thinking_level_medium").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_save_button").performClick()
        assertEquals(ThinkingLevel.MEDIUM, saved?.thinkingLevel)
    }
}
