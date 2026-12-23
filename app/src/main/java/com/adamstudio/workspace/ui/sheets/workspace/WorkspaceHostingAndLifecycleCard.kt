package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.sanitizeExternalTunnelUrl
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

@Composable
internal fun DaytonaHostingAndControlCard(
    workspace: VirtualWorkspace,
    hasVmActive: Boolean,
    vmTelemetry: DaytonaVmTelemetry?,
    daytonaBusy: Boolean,
    selectedPort: Int,
    onSelectPort: (Int) -> Unit = {},
    onDeployProductionHost: (port: Int, alwaysOn: Boolean, makePublic: Boolean, startTunnel: Boolean) -> Unit,
    onDeployDevPreview: (Int) -> Unit,
    onRestartHostingService: (Int) -> Unit,
    onStopHostingService: (Int) -> Unit,
    onFetchHostLogs: () -> Unit,
    onStartQuickTunnel: (Int) -> Unit,
    onStopQuickTunnel: () -> Unit = {},
    onCheckHostingHealth: (suspend (Int) -> Result<DaytonaHostingHealth>)? = null,
    onUpdateAutoStop: (Int) -> Unit,
    onUpdateAutoArchive: (Int) -> Unit,
    onUpdateAutoDelete: (Int) -> Unit,
    onUpdateSandboxPublic: (Boolean) -> Unit,
    onStartActiveSandbox: () -> Unit = {},
    onRestartSandbox: () -> Unit,
    onArchiveSandbox: () -> Unit,
    onStopSandbox: () -> Unit,
    onDetachSandbox: () -> Unit = {},
    onGenerateSignedUrl: suspend (Int) -> Result<Pair<String, String?>>,
    cloudflareTunnelToken: String = "",
    cloudflareTunnelUrl: String = "",
    cloudflareTunnelFallback: Boolean = true,
    onUpdateTunnelConfig: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onShowToast: (String) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val scopedTelemetry = vmTelemetry?.takeIf {
        !workspace.daytonaSandboxId.isNullOrBlank() && it.sandboxId == workspace.daytonaSandboxId
    }
    val vmState = scopedTelemetry?.state?.lowercase().orEmpty()
    val isVmStoppedOrArchived = vmState in setOf("stopped", "archived")
    val effectiveMode = scopedTelemetry?.hostingMode ?: workspace.hostingMode
    val isProdMode = effectiveMode.equals("production", ignoreCase = true)
    val isStoppedMode = effectiveMode.equals("stopped", ignoreCase = true) || isVmStoppedOrArchived
    var preDeployAlwaysOn by remember(workspace.projectId) { mutableStateOf(true) }
    var preDeployPublic by remember(workspace.projectId) { mutableStateOf(workspace.hostingPublic) }
    var preDeployAutoTunnel by remember(workspace.projectId) { mutableStateOf(false) }
    val effectiveAutoStop = scopedTelemetry?.autoStopInterval ?: if (hasVmActive) {
        if (workspace.hostingAlwaysOn) 0 else 15
    } else {
        if (preDeployAlwaysOn) 0 else 15
    }
    val isAlwaysOn = if (hasVmActive) {
        scopedTelemetry?.autoStopInterval?.let { it == 0 } ?: workspace.hostingAlwaysOn
    } else {
        preDeployAlwaysOn
    }
    val isPublic = if (hasVmActive) {
        scopedTelemetry?.isPublic ?: workspace.hostingPublic
    } else {
        preDeployPublic
    }
    val rawTunnelUrl = scopedTelemetry?.hostingTunnelUrl ?: workspace.hostingTunnelUrl
    val effectiveTunnelUrl = sanitizeExternalTunnelUrl(rawTunnelUrl)
    val effectiveTunnelProvider = (scopedTelemetry?.hostingTunnelProvider ?: workspace.hostingTunnelProvider)
        ?: when {
            effectiveTunnelUrl == null -> null
            effectiveTunnelUrl == "cloudflare-named://active" -> "cloudflare-named"
            effectiveTunnelUrl.contains("trycloudflare.com", ignoreCase = true) -> "cloudflare"
            effectiveTunnelUrl.contains("lhr.life", ignoreCase = true) || effectiveTunnelUrl.contains("localhost.run", ignoreCase = true) -> "localhost.run"
            effectiveTunnelUrl.contains("pinggy", ignoreCase = true) -> "pinggy"
            else -> "cloudflare-named"
        }

    var copiedUrl by remember { mutableStateOf(false) }
    var copiedSigned by remember { mutableStateOf(false) }
    var copiedTunnel by remember { mutableStateOf(false) }
    var signedError by remember { mutableStateOf<String?>(null) }
    var showTunnelConfigDialog by remember { mutableStateOf(false) }
    var checkingHealth by remember { mutableStateOf(false) }
    var healthResult by remember(workspace.daytonaSandboxId, selectedPort) { mutableStateOf<DaytonaHostingHealth?>(null) }
    var healthError by remember(workspace.daytonaSandboxId, selectedPort) { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedUrl) {
        if (copiedUrl) {
            delay(1800)
            copiedUrl = false
        }
    }
    LaunchedEffect(copiedSigned) {
        if (copiedSigned) {
            delay(2000)
            copiedSigned = false
        }
    }
    LaunchedEffect(copiedTunnel) {
        if (copiedTunnel) {
            delay(1800)
            copiedTunnel = false
        }
    }

    fun copyClipboard(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        border = BorderStroke(1.dp, if (isProdMode) colors.emerald.copy(alpha = 0.48f) else colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("daytona_hosting_control_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = if (isProdMode) colors.emerald else colors.primary, alpha = 0.72f)
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Header Title Row (full width, no colliding badges)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Public,
                        contentDescription = null,
                        tint = if (isProdMode) colors.emerald else colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Direct Hosting & VM Control",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Unified Status & Supervisor Badge Grid (live pill full width, badges balanced evenly)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val supAlive = scopedTelemetry?.hostingSupervisorAlive == true && !isVmStoppedOrArchived
                    val portListening = scopedTelemetry?.listeningPorts?.contains(selectedPort) == true
                    val restartCount = scopedTelemetry?.hostingRestartCount ?: 0
                    val hasCrashLoop = supAlive && !portListening && restartCount > 0
                    val supLabel = when {
                        vmState == "archived" -> "VM ARCHIVED"
                        vmState == "stopped" -> "VM STOPPED"
                        hasCrashLoop -> "Crash-Loop • :$selectedPort DOWN (${restartCount}x)"
                        supAlive && !portListening -> "Supervisor Standby • :$selectedPort DOWN"
                        supAlive -> "Supervisor UP • ${restartCount}x restart"
                        scopedTelemetry?.devServerRunning == true && portListening -> "Live Process UP :$selectedPort"
                        scopedTelemetry?.devServerRunning == true -> "Process UP (:$selectedPort DOWN)"
                        isStoppedMode -> "Service Stopped"
                        hasVmActive -> "Process Standby"
                        else -> "VM Belum Aktif"
                    }
                    val statusHealthy = (supAlive && portListening) ||
                        (scopedTelemetry?.devServerRunning == true && portListening)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.background.copy(alpha = 0.75f),
                        border = BorderStroke(
                            1.dp,
                            when {
                                hasCrashLoop -> colors.destructive.copy(alpha = 0.5f)
                                statusHealthy -> colors.emerald.copy(alpha = 0.35f)
                                else -> colors.border
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        ) {
                            PulsingStatusDot(
                                color = when {
                                    hasCrashLoop || isStoppedMode -> colors.destructive
                                    statusHealthy -> colors.emerald
                                    else -> colors.amber
                                },
                                active = statusHealthy || hasCrashLoop,
                                size = 6.dp,
                            )
                            Text(
                                text = supLabel,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = if (hasCrashLoop || isVmStoppedOrArchived) colors.destructive else colors.foreground,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val statusBadgeItems: List<Triple<String, Color, String>> = buildList {
                        add(
                            Triple(
                                when {
                                    vmState == "archived" -> "VM ARCHIVED"
                                    vmState == "stopped" -> "VM STOPPED"
                                    isProdMode -> "PROD HOST"
                                    isStoppedMode -> "STOPPED"
                                    else -> "DEV PREVIEW"
                                },
                                when {
                                    isVmStoppedOrArchived || isStoppedMode -> colors.destructive
                                    isProdMode -> colors.emerald
                                    else -> colors.primary
                                },
                                "hosting_mode_badge",
                            ),
                        )
                        if (isAlwaysOn) {
                            add(Triple("ALWAYS-ON", colors.emerald, "hosting_always_on_badge"))
                        }
                        add(
                            Triple(
                                if (isPublic) "PUBLIC" else "PRIVATE",
                                if (isPublic) colors.emerald else colors.amber,
                                "hosting_visibility_badge",
                            ),
                        )
                        add(
                            Triple(
                                if (effectiveAutoStop == 0) "AUTO-STOP 0m" else "AUTO-STOP ${effectiveAutoStop}m",
                                if (effectiveAutoStop == 0) colors.emerald else colors.mutedForeground,
                                "hosting_autostop_badge",
                            ),
                        )
                        if (!effectiveTunnelUrl.isNullOrBlank()) {
                            val providerText = when (effectiveTunnelProvider) {
                                "cloudflare-named" -> "CF NAMED"
                                "localhost.run" -> "LOCALHOST.RUN"
                                "pinggy" -> "PINGGY"
                                else -> "CF QUICK"
                            }
                            add(
                                Triple(
                                    providerText,
                                    if (effectiveTunnelProvider == "cloudflare-named") colors.emerald else colors.amber,
                                    "hosting_tunnel_provider_badge",
                                ),
                            )
                        }
                    }
                    val statusBadgeCols = when (statusBadgeItems.size) {
                        1 -> 1
                        2, 4 -> 2
                        else -> 3
                    }
                    StudioBalancedGrid(
                        items = statusBadgeItems,
                        columns = statusBadgeCols,
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
                    ) { (label, accent, tag) ->
                        HostingStatusBadge(
                            text = label,
                            accent = accent,
                            testTag = tag,
                            fillWidth = true,
                        )
                    }
                }

                // Inline Target Port Selector
                HostingPortSelectorRow(
                    selectedPort = selectedPort,
                    listeningPorts = scopedTelemetry?.listeningPorts.orEmpty(),
                    enabled = !daytonaBusy,
                    onSelectPort = onSelectPort,
                )

                // Primary Hosting Action Pair (balanced full-width row, never cut off)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StudioInteractiveSurface(
                        onClick = {
                            onDeployProductionHost(
                                selectedPort,
                                isAlwaysOn,
                                isPublic,
                                if (hasVmActive) false else preDeployAutoTunnel,
                            )
                        },
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(11.dp),
                        color = colors.emerald,
                        borderColor = colors.emerald,
                        pressedScale = 0.96f,
                        modifier = Modifier
                            .weight(1.25f)
                            .heightIn(min = 40.dp)
                            .testTag("hosting_deploy_prod_button"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Filled.RocketLaunch, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                            Text(
                                text = " Host Production :$selectedPort",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryForeground,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    StudioInteractiveSurface(
                        onClick = { onDeployDevPreview(selectedPort) },
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(11.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                        borderColor = colors.primary.copy(alpha = 0.42f),
                        pressedScale = 0.96f,
                        modifier = Modifier
                            .weight(0.75f)
                            .heightIn(min = 40.dp)
                            .testTag("hosting_deploy_dev_button"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Filled.PlayArrow, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                            Text(
                                text = " Dev Preview",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Secondary Service Actions (symmetric 2-column grid, all actions visible)
                if (hasVmActive) {
                    val secondaryActions: List<@Composable () -> Unit> = buildList {
                        add {
                            StudioInteractiveSurface(
                                onClick = { onRestartHostingService(selectedPort) },
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hosting_restart_service_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.RestartAlt, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Restart App",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        add {
                            StudioInteractiveSurface(
                                onClick = { onStopHostingService(selectedPort) },
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.destructive.copy(alpha = 0.12f),
                                borderColor = colors.destructive.copy(alpha = 0.36f),
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hosting_stop_service_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Stop Service",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.destructive,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        add {
                            StudioInteractiveSurface(
                                onClick = { onStartQuickTunnel(selectedPort) },
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.amber.copy(alpha = 0.14f),
                                borderColor = colors.amber.copy(alpha = 0.4f),
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hosting_start_tunnel_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.Language, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = if (effectiveTunnelUrl.isNullOrBlank()) "Cloudflare Tunnel" else "Refresh Tunnel",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.amber,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (!effectiveTunnelUrl.isNullOrBlank()) {
                            add {
                                StudioInteractiveSurface(
                                    onClick = onStopQuickTunnel,
                                    enabled = !daytonaBusy,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.destructive.copy(alpha = 0.12f),
                                    borderColor = colors.destructive.copy(alpha = 0.36f),
                                    pressedScale = 0.95f,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("hosting_stop_tunnel_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 9.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = "Stop Tunnel",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.destructive,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        add {
                            StudioInteractiveSurface(
                                onClick = { showTunnelConfigDialog = true },
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.secondary,
                                borderColor = if (cloudflareTunnelToken.isNotBlank()) colors.emerald.copy(alpha = 0.45f) else colors.border,
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hosting_tunnel_config_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(
                                        Icons.Filled.Settings,
                                        null,
                                        tint = if (cloudflareTunnelToken.isNotBlank()) colors.emerald else colors.amber,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = if (cloudflareTunnelToken.isNotBlank()) "Tunnel: Named" else "Konfigurasi Tunnel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (onCheckHostingHealth != null) {
                            add {
                                StudioInteractiveSurface(
                                    onClick = {
                                        if (!checkingHealth) {
                                            scope.launch {
                                                checkingHealth = true
                                                healthError = null
                                                onCheckHostingHealth(selectedPort)
                                                    .onSuccess { healthResult = it }
                                                    .onFailure {
                                                        healthResult = null
                                                        healthError = it.message ?: "Gagal memeriksa health port"
                                                    }
                                                checkingHealth = false
                                            }
                                        }
                                    },
                                    enabled = !daytonaBusy && !checkingHealth,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.95f,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("hosting_health_check_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 9.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(Icons.Filled.HealthAndSafety, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = if (checkingHealth) "Checking…" else "Cek Health",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.foreground,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        add {
                            StudioInteractiveSurface(
                                onClick = onFetchHostLogs,
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hosting_logs_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.Description, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Host Logs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    StudioBalancedGrid(
                        items = secondaryActions,
                        columns = 2,
                        horizontalSpacing = 7.dp,
                        verticalSpacing = 7.dp,
                    ) { action ->
                        action()
                    }

                    HostingHealthCheckStrip(
                        checking = checkingHealth,
                        result = healthResult,
                        errorMessage = healthError,
                    )
                }

                // Hint if port is not listening before/with Cloudflare Tunnel
                if (hasVmActive && scopedTelemetry != null && !isVmStoppedOrArchived && !scopedTelemetry.listeningPorts.contains(selectedPort)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.amber.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.36f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Port :$selectedPort belum aktif di VM — jalankan Host Production atau Dev Preview dahulu sebelum membuka Cloudflare Tunnel.",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = colors.amber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }

                // Public URL & Signed Link Box (renders when Preview URL, Cloudflare Tunnel, or active VM exists)
                val previewUrl = workspace.daytonaPreviewUrl?.takeIf { it.isNotBlank() }
                if (previewUrl != null || !effectiveTunnelUrl.isNullOrBlank() || !signedError.isNullOrBlank() || hasVmActive) {
                    val resolvedOpenUrl = remember(previewUrl, isPublic, workspace.daytonaPreviewToken) {
                        val base = previewUrl.orEmpty()
                        val tok = workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }
                        if (!isPublic && tok != null && base.isNotBlank() && !base.contains("token=")) {
                            val sep = if (base.contains("?")) "&" else "?"
                            val encodedTok = runCatching { URLEncoder.encode(tok, "UTF-8") }.getOrDefault(tok)
                            "$base${sep}token=$encodedTok"
                        } else {
                            base
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(11.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (previewUrl != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = previewUrl,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.sp,
                                        color = colors.emerald,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StudioAnimatedCopyPill(
                                        copied = copiedUrl,
                                        idleLabel = "Copy",
                                        copiedLabel = "Copied",
                                        onClick = {
                                            copyClipboard("hosting-url", resolvedOpenUrl)
                                            copiedUrl = true
                                        },
                                        modifier = Modifier.testTag("hosting_copy_url_button"),
                                    )
                                    StudioInteractiveSurface(
                                        onClick = {
                                            runCatching { uriHandler.openUri(resolvedOpenUrl) }
                                                .onFailure { onShowToast(it.message ?: "Gagal membuka URL hosting") }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                        pressedScale = 0.94f,
                                        modifier = Modifier.testTag("hosting_open_browser_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                                            Text(
                                                text = "Open",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.primary,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val hasActiveTunnelLink = !effectiveTunnelUrl.isNullOrBlank() && effectiveTunnelUrl != "cloudflare-named://active"
                                if (hasVmActive || hasActiveTunnelLink) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (hasVmActive) {
                                            StudioInteractiveSurface(
                                                onClick = {
                                                    scope.launch {
                                                        signedError = null
                                                        onGenerateSignedUrl(selectedPort)
                                                            .onSuccess { (url, tok) ->
                                                                val finalSignedUrl = if (!tok.isNullOrBlank() && !url.contains("token=")) {
                                                                    val sep = if (url.contains("?")) "&" else "?"
                                                                    val encodedTok = runCatching { URLEncoder.encode(tok, "UTF-8") }.getOrDefault(tok)
                                                                    "$url${sep}token=$encodedTok"
                                                                } else {
                                                                    url
                                                                }
                                                                copyClipboard("signed-preview-url", finalSignedUrl)
                                                                copiedSigned = true
                                                            }
                                                            .onFailure { signedError = it.message }
                                                    }
                                                },
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.secondary,
                                                borderColor = colors.border,
                                                pressedScale = 0.94f,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("hosting_signed_url_button"),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                                ) {
                                                    Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(12.dp))
                                                    Text(
                                                        text = if (copiedSigned) "Signed URL Disalin!" else "Signed Link (1h)",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (copiedSigned) colors.emerald else colors.foreground,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                        if (hasActiveTunnelLink && effectiveTunnelUrl != null) {
                                            StudioAnimatedCopyPill(
                                                copied = copiedTunnel,
                                                idleLabel = "Copy Tunnel",
                                                copiedLabel = "Copied",
                                                onClick = {
                                                    copyClipboard("cloudflare-tunnel-url", effectiveTunnelUrl)
                                                    copiedTunnel = true
                                                },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("hosting_copy_tunnel_button"),
                                            )
                                        }
                                    }
                                }
                                if (!effectiveTunnelUrl.isNullOrBlank()) {
                                    if (effectiveTunnelUrl == "cloudflare-named://active") {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.emerald.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.4f)),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("hosting_named_tunnel_active_pill"),
                                        ) {
                                            Text(
                                                text = "Zero Trust Tunnel Aktif (Isi Public URL di Konfigurasi)",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.emerald,
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            )
                                        }
                                    } else {
                                        val prefixLabel = when (effectiveTunnelProvider) {
                                            "cloudflare-named" -> "Named"
                                            "localhost.run" -> "LHR"
                                            "pinggy" -> "Pinggy"
                                            else -> "CF"
                                        }
                                        StudioInteractiveSurface(
                                            onClick = {
                                                runCatching { uriHandler.openUri(effectiveTunnelUrl) }
                                                    .onFailure { onShowToast(it.message ?: "Gagal membuka URL Tunnel") }
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.amber.copy(alpha = 0.14f),
                                            borderColor = colors.amber.copy(alpha = 0.45f),
                                            pressedScale = 0.94f,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("hosting_open_tunnel_button"),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "$prefixLabel: ${effectiveTunnelUrl.removePrefix("https://")}",
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    color = colors.amber,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (!effectiveTunnelUrl.isNullOrBlank()) {
                                Text(
                                    text = when (effectiveTunnelProvider) {
                                        "cloudflare-named" -> "Cloudflare Named Tunnel aktif melalui Token Zero Trust."
                                        "localhost.run", "pinggy" -> "Fallback Tunnel ($effectiveTunnelProvider) aktif — URL bersifat sementara."
                                        else -> "Quick Tunnel bersifat sementara — URL berubah saat VM atau tunnel di-restart."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                )
                            }
                            if (!signedError.isNullOrBlank()) {
                                Text(
                                    text = signedError.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.destructive,
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.border.copy(alpha = 0.5f))

                // Always-On Switch (works pre-deploy as preference, and live on active VM)
                StudioPremiumSwitchRow(
                    title = "Always-On VM (Anti Sleep)",
                    subtitle = if (hasVmActive) {
                        "Atur autoStopInterval = 0 agar VM tetap hidup 24/7"
                    } else {
                        "Aktifkan autoStopInterval = 0 saat deploy Production Host"
                    },
                    checked = isAlwaysOn,
                    enabled = !daytonaBusy,
                    onCheckedChange = { wantAlwaysOn ->
                        if (hasVmActive) {
                            onUpdateAutoStop(if (wantAlwaysOn) 0 else 15)
                        } else {
                            preDeployAlwaysOn = wantAlwaysOn
                        }
                    },
                    accent = colors.emerald,
                    modifier = Modifier.testTag("hosting_always_on_switch"),
                )

                // Public URL & Auto-Tunnel toggles (pre-deploy before first VM, or live Public toggle on active VM)
                if (!hasVmActive) {
                    StudioPremiumSwitchRow(
                        title = "Public Hosting URL",
                        subtitle = "Buka preview publik tanpa preview token saat VM dibuat",
                        checked = preDeployPublic,
                        enabled = !daytonaBusy,
                        onCheckedChange = { preDeployPublic = it },
                        accent = colors.primary,
                        modifier = Modifier.testTag("hosting_predeploy_public_switch"),
                    )
                    StudioPremiumSwitchRow(
                        title = "Auto-Tunnel Saat Deploy",
                        subtitle = "Otomatis buka Cloudflare/Fallback Tunnel setelah Host Production",
                        checked = preDeployAutoTunnel,
                        enabled = !daytonaBusy,
                        onCheckedChange = { preDeployAutoTunnel = it },
                        accent = colors.amber,
                        modifier = Modifier.testTag("hosting_predeploy_tunnel_switch"),
                    )
                }

                // Active VM Visibility, Lifecycle Presets & Power Controls
                if (hasVmActive) {
                    StudioPremiumSwitchRow(
                        title = "Public Hosting URL",
                        subtitle = "Izinkan akses URL preview publik langsung tanpa preview token",
                        checked = isPublic,
                        enabled = !daytonaBusy,
                        onCheckedChange = onUpdateSandboxPublic,
                        accent = colors.primary,
                        modifier = Modifier.testTag("hosting_public_switch"),
                    )

                    LifecyclePresetRow(
                        title = "Auto-Stop",
                        options = listOf(0 to "0m (Always)", 15 to "15m", 60 to "60m", 360 to "6h"),
                        selected = effectiveAutoStop,
                        accent = colors.emerald,
                        enabled = !daytonaBusy,
                        testTagPrefix = "autostop_chip_",
                        onSelect = onUpdateAutoStop,
                    )

                    LifecyclePresetRow(
                        title = "Auto-Archive",
                        options = listOf(0 to "Max (0)", 60 to "1h", 1440 to "24h", 10080 to "7d"),
                        selected = scopedTelemetry?.autoArchiveInterval,
                        accent = colors.primary,
                        enabled = !daytonaBusy,
                        testTagPrefix = "autoarchive_chip_",
                        onSelect = onUpdateAutoArchive,
                    )

                    LifecyclePresetRow(
                        title = "Auto-Delete",
                        options = listOf(-1 to "Never (-1)", 1440 to "24h", 10080 to "7d"),
                        selected = scopedTelemetry?.autoDeleteInterval,
                        accent = colors.amber,
                        enabled = !daytonaBusy,
                        testTagPrefix = "autodelete_chip_",
                        onSelect = onUpdateAutoDelete,
                    )

                    if (isVmStoppedOrArchived) {
                        StudioInteractiveSurface(
                            onClick = onStartActiveSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.emerald,
                            borderColor = colors.emerald,
                            pressedScale = 0.96f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vm_start_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Filled.PlayArrow, null, tint = colors.primaryForeground, modifier = Modifier.size(15.dp))
                                Text(
                                    text = if (vmState == "archived") " Restore & Start VM" else " Start VM Sekarang",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryForeground,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    // Symmetrical 3-column VM Power Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioInteractiveSurface(
                            onClick = onRestartSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vm_restart_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Filled.PowerSettingsNew, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                Text(
                                    text = " Restart VM",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = onArchiveSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.95f,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vm_archive_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Filled.Archive, null, tint = colors.foreground, modifier = Modifier.size(13.dp))
                                Text(
                                    text = " Archive",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = onStopSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.destructive.copy(alpha = 0.14f),
                            borderColor = colors.destructive.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vm_stop_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(13.dp))
                                Text(
                                    text = " Stop VM",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.destructive,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    StudioInteractiveSurface(
                        onClick = onDetachSandbox,
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(9.dp),
                        color = colors.secondary.copy(alpha = 0.6f),
                        borderColor = colors.border,
                        pressedScale = 0.96f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vm_detach_button"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Filled.LinkOff, null, tint = colors.mutedForeground, modifier = Modifier.size(13.dp))
                            Text(
                                text = " Putuskan Koneksi VM dari Workspace (Detach)",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    TunnelConfigDialog(
        visible = showTunnelConfigDialog,
        initialToken = cloudflareTunnelToken,
        initialCustomUrl = cloudflareTunnelUrl,
        initialAllowFallback = cloudflareTunnelFallback,
        onDismiss = { showTunnelConfigDialog = false },
        onSave = onUpdateTunnelConfig,
    )
}

@Composable
private fun HostingStatusBadge(
    text: String,
    accent: Color,
    testTag: String,
    fillWidth: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f)),
        modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier).testTag(testTag),
    ) {
        Box(
            modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 7.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LifecyclePresetRow(
    title: String,
    options: List<Pair<Int, String>>,
    selected: Int?,
    accent: Color,
    enabled: Boolean = true,
    testTagPrefix: String,
    onSelect: (Int) -> Unit,
) {
    val colors = LocalStudioColors.current
    val columns = when {
        options.size == 4 -> 2
        options.size >= 5 -> 3
        else -> options.size.coerceAtLeast(1)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = colors.mutedForeground,
        )
        StudioBalancedGrid(
            items = options,
            columns = columns,
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
        ) { (value, label) ->
            val active = selected == value
            StudioInteractiveSurface(
                onClick = { onSelect(value) },
                enabled = enabled,
                shape = RoundedCornerShape(8.dp),
                color = if (active) accent.copy(alpha = 0.16f) else colors.secondary,
                borderColor = if (active) accent.copy(alpha = 0.5f) else colors.border,
                pressedScale = 0.94f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("$testTagPrefix$value"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) accent else colors.foreground,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
