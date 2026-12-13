package com.adamstudio.workspace

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceTerminalSessionStrip
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceTerminalTab
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class TerminalAndStatusBadgeRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun terminalSessionStrip_neverShowsDaytonaInternalPort2280AndPrefersSelectedPort() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ws = VirtualWorkspace(
            projectId = "proj-ui",
            daytonaSandboxId = "9bf67ee8-6",
            vmBacked = true,
            files = linkedMapOf("package.json" to WorkspaceFile("package.json", "{}", "json")),
        )
        val telemetry = DaytonaVmTelemetry(
            sandboxId = "9bf67ee8-6",
            state = "started",
            devServerRunning = true,
            listeningPorts = listOf(2280, 5173),
            nodeVersion = "v24.22.1",
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceTerminalSessionStrip(
                    workspace = ws,
                    terminalCwd = "~/adam-app",
                    vmTelemetry = telemetry,
                    daytonaBusy = false,
                    hasVmActive = true,
                    selectedPort = 5173,
                    copiedSandboxId = false,
                    context = ctx,
                    onCopiedSandboxId = {},
                    onRunCommand = {},
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Server :2280 UP").assertDoesNotExist()
        composeTestRule.onNodeWithText("Server :5173 UP").assertIsDisplayed()
        composeTestRule.onNodeWithText("Node v24.22.1").assertIsDisplayed()
    }

    @Test
    fun terminalTab_monorepoQuickCommandUsesCdFrontendAndDispatchesClick() {
        var executedCommand = ""
        val monoWs = VirtualWorkspace(
            projectId = "proj-mono-ui",
            daytonaSandboxId = "sb-mono-ui",
            vmBacked = true,
            files = linkedMapOf(
                "frontend/package.json" to WorkspaceFile(
                    "frontend/package.json",
                    """{"name":"fe","scripts":{"build":"vite build"}}""",
                    "json",
                ),
                "frontend/src/App.tsx" to WorkspaceFile("frontend/src/App.tsx", "export default function App(){return null}", "tsx"),
            ),
        )
        val telemetry = DaytonaVmTelemetry(
            sandboxId = "sb-mono-ui",
            state = "started",
            devServerRunning = false,
            listeningPorts = listOf(2280),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceTerminalTab(
                    workspace = monoWs,
                    terminalEntries = listOf(
                        TerminalEntry(
                            id = "e1",
                            kind = "info",
                            command = "pwd",
                            output = "/home/daytona/adam-app",
                            cwd = "~/adam-app",
                        ),
                    ),
                    terminalCwd = "~/adam-app",
                    commandHistory = emptyList(),
                    vmTelemetry = telemetry,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = 5173,
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onFetchDevLogs = {},
                    onInspectVm = {},
                    onStopSandbox = {},
                    onClearTerminal = {},
                    onRunCommand = { executedCommand = it },
                    onFixWithAi = { _, _ -> },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Server :2280 UP").assertDoesNotExist()
        composeTestRule.onNodeWithText("Server OFF").assertIsDisplayed()
        composeTestRule.onNodeWithText("cd frontend && npm run build").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals("cd frontend && npm run build", executedCommand)
    }
}
