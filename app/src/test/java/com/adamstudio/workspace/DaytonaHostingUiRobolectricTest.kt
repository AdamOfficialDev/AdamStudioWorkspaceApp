package com.adamstudio.workspace

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceVmControlTab
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class DaytonaHostingUiRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun vmControlTab_displaysHostingBadgesAndDispatchesHostingAndLifecycleActions() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Adam Studio", ctx.getString(R.string.app_name))

        var deployedProdPort = -1
        var updatedAutoStop = -1
        var updatedPublic: Boolean? = null
        var restartedSandbox = false
        var archivedSandbox = false
        var stoppedSandbox = false
        var tunnelPort = -1

        val ws = VirtualWorkspace(
            projectId = "proj-ui",
            files = linkedMapOf(
                "index.html" to WorkspaceFile("index.html", "<h1>Hi</h1>", "html"),
            ),
            daytonaSandboxId = "sb-ui-1",
            daytonaPreviewUrl = "https://5173-sb-ui-1.daytona.app",
            selectedPort = 5173,
            hostingMode = "production",
            hostingAlwaysOn = true,
            hostingPublic = true,
            hostingTunnelUrl = "https://ui-demo.trycloudflare.com",
        )
        val telemetry = DaytonaVmTelemetry(
            sandboxId = "sb-ui-1",
            state = "started",
            isPublic = true,
            autoStopInterval = 0,
            autoArchiveInterval = 1440,
            autoDeleteInterval = -1,
            hostingMode = "production",
            hostingSupervisorAlive = true,
            hostingRestartCount = 2,
            hostingTunnelUrl = "https://ui-demo.trycloudflare.com",
            listeningPorts = listOf(3001, 5173),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceVmControlTab(
                    workspace = ws,
                    vmTelemetry = telemetry,
                    vmTelemetryLoading = false,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = 5173,
                    totalLines = 42,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onStopSandbox = { stoppedSandbox = true },
                    onInspectVm = {},
                    onOpenDaytonaSettings = {},
                    onListSandboxes = { emptyList() },
                    onAttachSandbox = { _, _ -> },
                    onStartSandbox = { true },
                    onDeleteSandbox = { true },
                    onReadVmEnv = { Result.success("") },
                    onSaveVmEnv = { Result.success(Unit) },
                    onDeployProductionHost = { port, _, _, _ -> deployedProdPort = port },
                    onRestartHostingService = {},
                    onStartQuickTunnel = { port -> tunnelPort = port },
                    onUpdateAutoStop = { mins -> updatedAutoStop = mins },
                    onUpdateAutoArchive = {},
                    onUpdateAutoDelete = {},
                    onUpdateSandboxPublic = { pub -> updatedPublic = pub },
                    onRestartSandbox = { restartedSandbox = true },
                    onArchiveSandbox = { archivedSandbox = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("daytona_hosting_control_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hosting_mode_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("PROD HOST").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hosting_always_on_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("ALWAYS-ON").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hosting_visibility_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("PUBLIC").assertIsDisplayed()

        composeTestRule.onNodeWithTag("hosting_deploy_prod_button").performScrollTo().performClick()
        assertEquals(5173, deployedProdPort)

        composeTestRule.onNodeWithTag("hosting_start_tunnel_button").performScrollTo().performClick()
        assertEquals(5173, tunnelPort)

        composeTestRule.onNodeWithTag("hosting_always_on_switch").performScrollTo().performClick()
        assertEquals(15, updatedAutoStop)

        composeTestRule.onNodeWithTag("hosting_public_switch").performScrollTo().performClick()
        assertEquals(false, updatedPublic)

        composeTestRule.onNodeWithTag("vm_restart_button").performScrollTo().performClick()
        assertTrue(restartedSandbox)

        composeTestRule.onNodeWithTag("vm_archive_button").performScrollTo().performClick()
        assertTrue(archivedSandbox)

        composeTestRule.onNodeWithTag("vm_stop_button").performScrollTo().performClick()
        assertTrue(stoppedSandbox)
    }

    @Test
    fun customSandboxDialog_opensFromFleetAndSubmitsAlwaysOnAndNeverDeleteRequest() {
        var submitted: DaytonaCreateSandboxRequest? = null

        val ws = VirtualWorkspace(
            projectId = "proj-fleet",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>Hi</h1>", "html")),
            selectedPort = 5173,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceVmControlTab(
                    workspace = ws,
                    vmTelemetry = null,
                    vmTelemetryLoading = false,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = 5173,
                    totalLines = 1,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onStopSandbox = {},
                    onInspectVm = {},
                    onOpenDaytonaSettings = {},
                    onListSandboxes = { emptyList() },
                    onAttachSandbox = { _, _ -> },
                    onStartSandbox = { true },
                    onDeleteSandbox = { true },
                    onReadVmEnv = { Result.success("") },
                    onSaveVmEnv = { Result.success(Unit) },
                    onCreateCustomSandbox = { req ->
                        submitted = req
                        Result.success("sb-created-ui")
                    },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_create_custom_vm_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("custom_vm_name_input").performTextInput("prod-api-box")
        composeTestRule.onNodeWithTag("custom_vm_autostop_0").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("custom_vm_autodelete_-1").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("custom_vm_submit_button").performClick()
        composeTestRule.waitForIdle()

        assertNotNull(submitted)
        assertEquals("prod-api-box", submitted?.name)
        assertEquals(0, submitted?.autoStopInterval)
        assertEquals(-1, submitted?.autoDeleteInterval)
        assertEquals(true, submitted?.isPublic)
    }

    @Test
    fun hostingCard_usesTelemetryAutoStopAndDispatchesStopServiceAndHostLogs() {
        var stoppedServicePort = -1
        var fetchedLogs = false

        val ws = VirtualWorkspace(
            projectId = "proj-sync",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>Hi</h1>", "html")),
            daytonaSandboxId = "sb-sync-1",
            daytonaPreviewUrl = "https://5173-sb-sync-1.daytona.app",
            selectedPort = 5173,
            hostingMode = "production",
            hostingAlwaysOn = true, // Stale local flag should be overridden by vmTelemetry.autoStopInterval = 15
            hostingPublic = true,
        )
        val telemetry = DaytonaVmTelemetry(
            sandboxId = "sb-sync-1",
            state = "started",
            isPublic = true,
            autoStopInterval = 15,
            hostingMode = "production",
            hostingSupervisorAlive = true,
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceVmControlTab(
                    workspace = ws,
                    vmTelemetry = telemetry,
                    vmTelemetryLoading = false,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = 5173,
                    totalLines = 1,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onStopSandbox = {},
                    onInspectVm = {},
                    onOpenDaytonaSettings = {},
                    onListSandboxes = { emptyList() },
                    onAttachSandbox = { _, _ -> },
                    onStartSandbox = { true },
                    onDeleteSandbox = { true },
                    onReadVmEnv = { Result.success("") },
                    onSaveVmEnv = { Result.success(Unit) },
                    onStopHostingService = { port -> stoppedServicePort = port },
                    onFetchHostLogs = { fetchedLogs = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hosting_always_on_badge").assertDoesNotExist()
        composeTestRule.onNodeWithText("AUTO-STOP 15m").assertIsDisplayed()

        composeTestRule.onNodeWithTag("hosting_stop_service_button").performScrollTo().performClick()
        assertEquals(5173, stoppedServicePort)

        composeTestRule.onNodeWithTag("hosting_logs_button").performScrollTo().performClick()
        assertTrue(fetchedLogs)
    }
}
