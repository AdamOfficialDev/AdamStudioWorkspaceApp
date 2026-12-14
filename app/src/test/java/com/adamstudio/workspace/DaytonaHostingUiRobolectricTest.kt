package com.adamstudio.workspace

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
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

    @Test
    fun cloudflareTunnelBox_fleetRetryAndStop_and_blueprintOpenIde_workEndToEnd() {
        var listAttempts = 0
        var stoppedFleetId: String? = null
        var openedFilesTab = false

        val ws = VirtualWorkspace(
            projectId = "proj-audit",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>App</h1>", "html")),
            daytonaSandboxId = "sb-audit-1",
            daytonaPreviewUrl = null, // Intentionally null to verify CF tunnel renders independently
            selectedPort = 5173,
            hostingMode = "production",
            hostingTunnelUrl = "https://audit-tunnel.trycloudflare.com",
            plan = EmergentPlan(
                title = "Audit Plan",
                summary = "Summary",
                status = "ready",
                tasks = listOf(EmergentPlanTask("1", "Setup", status = "completed")),
            ),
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
                    totalLines = 10,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onStopSandbox = {},
                    onInspectVm = {},
                    onOpenDaytonaSettings = {},
                    onListSandboxes = { emptyList() },
                    onListSandboxesResult = {
                        listAttempts += 1
                        if (listAttempts == 1) {
                            Result.failure(IllegalStateException("Network timeout"))
                        } else {
                            Result.success(
                                listOf(
                                    DaytonaSandboxSummary(
                                        id = "sb-audit-1",
                                        name = "audit-box",
                                        state = "started",
                                        isPublic = true,
                                    )
                                )
                            )
                        }
                    },
                    onAttachSandbox = { _, _ -> },
                    onStartSandbox = { true },
                    onStopSandboxById = { id ->
                        stoppedFleetId = id
                        true
                    },
                    onDeleteSandbox = { true },
                    onReadVmEnv = { Result.success("") },
                    onSaveVmEnv = { Result.success(Unit) },
                    onOpenFilesTab = { openedFilesTab = true },
                )
            }
        }

        composeTestRule.waitForIdle()
        // CF Tunnel buttons must appear even when daytonaPreviewUrl is null
        composeTestRule.onNodeWithTag("hosting_open_tunnel_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("hosting_copy_tunnel_button").performScrollTo().assertIsDisplayed()

        // Fleet error banner + Retry must load the sandbox list and expose Stop button
        composeTestRule.onNodeWithTag("fleet_error_banner").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("fleet_retry_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("fleet_stop_button_sb-audit-1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("sb-audit-1", stoppedFleetId)

        // Blueprint Open IDE must open Files tab when workspace has files
        composeTestRule.onNodeWithTag("plan_card_open_ide_button").performScrollTo().performClick()
        assertTrue(openedFilesTab)
    }

    @Test
    fun signedUrlAndTelemetryPortActions_and_envEditorFlow_workEndToEnd() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val toasts = mutableListOf<String>()
        var savedEnv = ""
        var readEnvCalls = 0
        var activePort by mutableIntStateOf(5173)

        val ws = VirtualWorkspace(
            projectId = "proj-env",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>App</h1>", "html")),
            daytonaSandboxId = "sb-env-1",
            daytonaPreviewUrl = null, // Signed Link must still appear when hasVmActive is true
            selectedPort = 5173,
            hostingMode = "production",
        )
        val telemetry = DaytonaVmTelemetry(
            sandboxId = "sb-env-1",
            state = "started",
            isPublic = false,
            autoStopInterval = 0,
            hostingMode = "production",
            hostingSupervisorAlive = true,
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
                    selectedPort = activePort,
                    totalLines = 5,
                    onSelectPort = { activePort = it },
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
                    onReadVmEnv = {
                        readEnvCalls += 1
                        Result.success("PORT=5173")
                    },
                    onSaveVmEnv = { text ->
                        savedEnv = text
                        Result.success(Unit)
                    },
                    onGenerateSignedUrl = { port ->
                        Result.success("https://$port-sb-env-1.daytona.app" to "a+b=c/d")
                    },
                    onResolvePortUrl = { port ->
                        if (port == 3001) {
                            Result.success("https://3001-sb-env-1.daytona.app")
                        } else {
                            Result.failure(IllegalStateException("Port $port offline"))
                        }
                    },
                    onShowToast = { toasts.add(it) },
                )
            }
        }

        composeTestRule.waitForIdle()
        // Signed Link works even without daytonaPreviewUrl and URL-encodes special chars in token
        composeTestRule.onNodeWithTag("hosting_signed_url_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        val signedClip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertEquals("https://5173-sb-env-1.daytona.app?token=a%2Bb%3Dc%2Fd", signedClip)
        composeTestRule.onNodeWithText("Signed URL Disalin!").assertIsDisplayed()

        // Switch listening port to 3001 and verify clipboard + feedback state
        composeTestRule.onNodeWithTag("telemetry_port_chip_3001").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(3001, activePort)

        composeTestRule.onNodeWithTag("telemetry_copy_port_url_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("https://3001-sb-env-1.daytona.app", cm.primaryClip?.getItemAt(0)?.text?.toString())
        composeTestRule.onNodeWithText("URL :3001 Disalin!").assertIsDisplayed()

        // Switch back to 5173 where onResolvePortUrl fails and confirm error toast is surfaced
        composeTestRule.onNodeWithTag("telemetry_port_chip_5173").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("telemetry_open_port_url_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(toasts.any { it.contains("Port 5173 offline") })

        // Open .env editor -> loads from VM -> edit -> save -> badge shows -> refresh reloads
        composeTestRule.onNodeWithTag("telemetry_toggle_env_button").performScrollTo().performClick()
        composeTestRule.mainClock.advanceTimeBy(500)
        composeTestRule.waitForIdle()
        assertEquals(1, readEnvCalls)
        composeTestRule.onNodeWithTag("telemetry_env_editor_card").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("telemetry_env_input").performScrollTo().performTextInput("\nAPI_KEY=xyz")
        composeTestRule.onNodeWithTag("telemetry_env_save_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(savedEnv.contains("PORT=5173") && savedEnv.contains("API_KEY=xyz"))
        composeTestRule.onNodeWithTag("telemetry_env_saved_badge").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("telemetry_env_refresh_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, readEnvCalls)
        composeTestRule.onNodeWithTag("telemetry_env_saved_badge").assertDoesNotExist()
    }

    @Test
    fun enhancedHostingControls_portSelectorTunnelConfigStopHealthAndStoppedRecovery_workEndToEnd() {
        var selectedPortState by mutableIntStateOf(5173)
        var stoppedTunnel = false
        var startedActiveVm = false
        var detachedVm = false
        var savedTunnelConfig: Triple<String, String, Boolean>? = null

        val ws = VirtualWorkspace(
            projectId = "proj-enh",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>Hi</h1>", "html")),
            daytonaSandboxId = "sb-enh-1",
            daytonaPreviewUrl = "https://5173-sb-enh-1.daytona.app",
            selectedPort = 5173,
            hostingMode = "production",
            hostingTunnelUrl = "https://swift.lhr.life",
            hostingTunnelProvider = "localhost.run",
        )
        val stoppedTelemetry = DaytonaVmTelemetry(
            sandboxId = "sb-enh-1",
            state = "stopped",
            isPublic = true,
            autoStopInterval = 0,
            hostingMode = "stopped",
            hostingTunnelUrl = "https://swift.lhr.life",
            hostingTunnelProvider = "localhost.run",
            listeningPorts = listOf(3001, 5173),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspaceVmControlTab(
                    workspace = ws,
                    vmTelemetry = stoppedTelemetry,
                    vmTelemetryLoading = false,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
                    selectedPort = selectedPortState,
                    totalLines = 12,
                    onSelectPort = { selectedPortState = it },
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
                    onStopQuickTunnel = { stoppedTunnel = true },
                    onCheckHostingHealth = { port ->
                        Result.success(
                            DaytonaHostingHealth(
                                ok = true,
                                sandboxId = "sb-enh-1",
                                port = port,
                                httpStatus = 200,
                                latencyMs = 14L,
                                listening = true,
                                detail = "HTTP 200 (14ms) di :$port",
                            ),
                        )
                    },
                    onStartActiveSandbox = { startedActiveVm = true },
                    onDetachSandbox = { detachedVm = true },
                    onUpdateTunnelConfig = { tok, url, fb ->
                        savedTunnelConfig = Triple(tok, url, fb)
                    },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hosting_tunnel_provider_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("LOCALHOST.RUN").assertIsDisplayed()

        // Inline port switching
        composeTestRule.onNodeWithTag("hosting_port_chip_3001").performScrollTo().performClick()
        assertEquals(3001, selectedPortState)

        // Custom port entry
        composeTestRule.onNodeWithTag("hosting_custom_port_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("hosting_custom_port_input").performScrollTo().performTextReplacement("4200")
        composeTestRule.onNodeWithTag("hosting_custom_port_apply").performScrollTo().performClick()
        assertEquals(4200, selectedPortState)

        // Health check probe
        composeTestRule.onNodeWithTag("hosting_health_check_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hosting_health_result_badge").performScrollTo().assertIsDisplayed()

        // Stop active tunnel
        composeTestRule.onNodeWithTag("hosting_stop_tunnel_button").performScrollTo().performClick()
        assertTrue(stoppedTunnel)

        // Stopped VM recovery + Detach
        composeTestRule.onNodeWithTag("vm_start_button").performScrollTo().performClick()
        assertTrue(startedActiveVm)
        composeTestRule.onNodeWithTag("vm_detach_button").performScrollTo().performClick()
        assertTrue(detachedVm)

        // Tunnel config modal -> Named Tunnel -> save
        composeTestRule.onNodeWithTag("hosting_tunnel_config_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tunnel_mode_named").performClick()
        composeTestRule.onNodeWithTag("tunnel_config_token_input").performTextInput("named-tok-999")
        composeTestRule.onNodeWithTag("tunnel_config_url_input").performTextInput("https://my.app.dev")
        composeTestRule.onNodeWithTag("tunnel_config_fallback_switch").performClick()
        composeTestRule.onNodeWithTag("tunnel_config_save_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(Triple("named-tok-999", "https://my.app.dev", false), savedTunnelConfig)
    }

    @Test
    fun enhancedVmFleet_summaryFilterSearchArchiveCloneAutoArchiveAndStopIdle_workEndToEnd() {
        var archivedId: String? = null
        var stoppedIdleIds: List<String> = emptyList()
        var submittedClone: DaytonaCreateSandboxRequest? = null

        val ws = VirtualWorkspace(
            projectId = "proj-fleet-2",
            files = linkedMapOf("index.html" to WorkspaceFile("index.html", "<h1>Fleet</h1>", "html")),
            daytonaSandboxId = "sb-active",
            selectedPort = 5173,
        )
        val fleet = listOf(
            DaytonaSandboxSummary(
                id = "sb-active",
                name = "primary-vm",
                state = "started",
                cpu = 2,
                memory = 4,
                disk = 20,
                snapshot = "daytona-large",
                isPublic = true,
                autoStopInterval = 0,
                autoArchiveInterval = 1440,
                autoDeleteInterval = -1,
                labels = mapOf("adamProjectId" to "proj-fleet-2"),
            ),
            DaytonaSandboxSummary(
                id = "sb-idle-run",
                name = "worker-idle",
                state = "started",
                cpu = 4,
                memory = 8,
                disk = 40,
                snapshot = "daytona-medium",
                isPublic = false,
                autoStopInterval = 15,
            ),
            DaytonaSandboxSummary(
                id = "sb-stopped-old",
                name = "legacy-box",
                state = "stopped",
                cpu = 1,
                memory = 2,
                disk = 10,
                snapshot = "daytona-small",
                isPublic = true,
            ),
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
                    totalLines = 3,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onSyncToDaytona = {},
                    onPullFromDaytona = {},
                    onStopSandbox = {},
                    onInspectVm = {},
                    onOpenDaytonaSettings = {},
                    onListSandboxes = { fleet },
                    onAttachSandbox = { _, _ -> },
                    onStartSandbox = { true },
                    onDeleteSandbox = { true },
                    onReadVmEnv = { Result.success("") },
                    onSaveVmEnv = { Result.success(Unit) },
                    onArchiveSandboxById = { id ->
                        archivedId = id
                        true
                    },
                    onStopIdleSandboxes = { ids ->
                        stoppedIdleIds = ids
                        ids.size
                    },
                    onCreateCustomSandbox = { req ->
                        submittedClone = req
                        Result.success("sb-cloned")
                    },
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_summary_bar").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("2 Aktif").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 Stopped").assertIsDisplayed()

        // Filter to Stopped/Archived and test Archive action on stopped VM
        composeTestRule.onNodeWithTag("fleet_filter_stopped").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_sandbox_card_sb-stopped-old").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("fleet_sandbox_card_sb-active").assertDoesNotExist()
        composeTestRule.onNodeWithTag("fleet_archive_button_sb-stopped-old").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals("sb-stopped-old", archivedId)

        // Filter to Project Ini
        composeTestRule.onNodeWithTag("fleet_filter_project").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_project_badge_sb-active").performScrollTo().assertIsDisplayed()

        // Reset filter to All, search for worker-idle, clone it with custom auto-archive 60m
        composeTestRule.onNodeWithTag("fleet_filter_all").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_search_input").performScrollTo().performTextReplacement("worker-idle")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_clone_button_sb-idle-run").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("custom_vm_autoarchive_60").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("custom_vm_submit_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals("worker-idle-copy", submittedClone?.name)
        assertEquals(60, submittedClone?.autoArchiveInterval)
        assertEquals(4, submittedClone?.cpu)

        // Bulk stop idle (must exclude sb-active and include only sb-idle-run)
        composeTestRule.onNodeWithTag("fleet_stop_idle_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fleet_confirm_stop_idle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("sb-idle-run"), stoppedIdleIds)
    }
}
