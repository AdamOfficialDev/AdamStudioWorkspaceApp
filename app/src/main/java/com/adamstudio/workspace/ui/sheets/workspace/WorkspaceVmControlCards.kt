package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DAYTONA_INTERNAL_PORTS
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.common.fill
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.patrykandpatrick.vico.core.cartesian.layer.LineCartesianLayer
import kotlinx.coroutines.delay

@Composable
internal fun DaytonaUnconfiguredBanner(
    onOpenDaytonaSettings: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.amber.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = colors.amber, alpha = 0.7f)
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Daytona Cloud VM Belum Terkonfigurasi",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                }
                Text(
                    text = "Tambahkan DAYTONA_API_KEY di Settings untuk menjalankan dev server React/Vite/Node.js langsung di Cloud VM, memakai terminal bash penuh, dan memonitor resource VM.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
                StudioInteractiveSurface(
                    onClick = onOpenDaytonaSettings,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.amber.copy(alpha = 0.18f),
                    borderColor = colors.amber.copy(alpha = 0.5f),
                    pressedScale = 0.96f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Settings, null, tint = colors.amber, modifier = Modifier.size(15.dp))
                        Text(
                            text = "Buka Settings API Key",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.amber,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DaytonaTelemetryDashboardCard(
    workspace: VirtualWorkspace,
    hasVmActive: Boolean,
    vmTelemetry: DaytonaVmTelemetry?,
    vmTelemetryHistory: List<DaytonaVmTelemetry>,
    vmTelemetryLoading: Boolean,
    vmTelemetryError: String?,
    daytonaBusy: Boolean,
    selectedPort: Int,
    showEnvEditor: Boolean,
    envText: String,
    envLoading: Boolean,
    envSaving: Boolean,
    envError: String?,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onStopSandbox: () -> Unit,
    onInspectVm: () -> Unit,
    onToggleEnvEditor: () -> Unit,
    onEnvTextChange: (String) -> Unit,
    onSaveEnv: () -> Unit,
    onRefreshEnv: () -> Unit = {},
    onCopyPortUrl: (Int) -> Unit = {},
    onOpenPortUrl: (Int) -> Unit = {},
    copiedPortUrl: Boolean = false,
    envSaved: Boolean = false,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = colors.emerald, alpha = 0.65f)
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        PulsingStatusDot(
                            color = if (hasVmActive) colors.emerald else colors.amber,
                            active = hasVmActive,
                            size = 7.dp,
                        )
                        Text(
                            text = "Daytona Cloud VM Telemetry",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (hasVmActive) {
                        StudioInteractiveSurface(
                            onClick = onInspectVm,
                            enabled = !vmTelemetryLoading && !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.emerald.copy(alpha = 0.14f),
                            borderColor = colors.emerald.copy(alpha = 0.42f),
                            pressedScale = 0.94f,
                            modifier = Modifier.testTag("telemetry_probe_vm_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (vmTelemetryLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.8.dp,
                                        color = colors.emerald,
                                    )
                                } else {
                                    Icon(Icons.Filled.MonitorHeart, null, tint = colors.emerald, modifier = Modifier.size(13.dp))
                                }
                                Text(
                                    text = "Probe VM",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.emerald,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                // Quick Action Cluster (symmetric balanced grid, zero orphans)
                val quickActions: List<@Composable () -> Unit> = buildList {
                    add {
                        StudioInteractiveSurface(
                            onClick = { onDeployPreview(selectedPort) },
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.emerald,
                            borderColor = colors.emerald,
                            pressedScale = 0.95f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("telemetry_deploy_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            ) {
                                Icon(Icons.Filled.PlayArrow, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                Text(
                                    text = if (hasVmActive) "Redeploy :$selectedPort" else "Deploy :$selectedPort",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryForeground,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    add {
                        StudioInteractiveSurface(
                            onClick = onSyncToDaytona,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("telemetry_sync_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            ) {
                                Icon(Icons.Filled.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "Sync VM",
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
                    if (hasVmActive) {
                        add {
                            StudioInteractiveSurface(
                                onClick = onPullFromDaytona,
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telemetry_pull_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.CloudDownload, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Pull VM",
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
                                onClick = onToggleEnvEditor,
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = if (showEnvEditor) colors.amber.copy(alpha = 0.16f) else colors.secondary,
                                borderColor = if (showEnvEditor) colors.amber.copy(alpha = 0.45f) else colors.border,
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telemetry_toggle_env_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = ".env",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                        add {
                            StudioInteractiveSurface(
                                onClick = onStopSandbox,
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.destructive.copy(alpha = 0.14f),
                                borderColor = colors.destructive.copy(alpha = 0.4f),
                                pressedScale = 0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telemetry_stop_button"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Stop VM",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.destructive,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
                StudioBalancedGrid(
                    items = quickActions,
                    columns = 2,
                    horizontalSpacing = 7.dp,
                    verticalSpacing = 7.dp,
                ) { action ->
                    action()
                }

                if (!vmTelemetryError.isNullOrBlank() && hasVmActive) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.destructive.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Probe VM gagal: $vmTelemetryError",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.destructive,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                if (vmTelemetry != null && vmTelemetry.sandboxId == workspace.daytonaSandboxId) {
                    val vmStateLower = vmTelemetry.state.lowercase()
                    if (vmStateLower in setOf("stopped", "archived")) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.amber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "VM berstatus ${vmTelemetry.state.uppercase()} — tekan Start di Fleet atau Deploy :$selectedPort untuk menyalakan kembali.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.amber,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    val memFraction = if (vmTelemetry.memoryTotalMb > 0) {
                        (vmTelemetry.memoryUsedMb.toFloat() / vmTelemetry.memoryTotalMb.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    val diskFraction = (vmTelemetry.diskUsedPct / 100f).coerceIn(0f, 1f)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.background.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Memory (RAM)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.mutedForeground,
                                    )
                                    Text(
                                        text = "${vmTelemetry.memoryUsedMb} / ${vmTelemetry.memoryTotalMb} MB",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.5.sp,
                                        color = colors.emerald,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { memFraction },
                                    color = colors.emerald,
                                    trackColor = colors.secondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Disk Storage",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.mutedForeground,
                                    )
                                    Text(
                                        text = "${vmTelemetry.diskSummary} (${vmTelemetry.diskUsedPct}%)",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.5.sp,
                                        color = colors.primary,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { diskFraction },
                                    color = if (vmTelemetry.diskUsedPct > 85) colors.destructive else colors.primary,
                                    trackColor = colors.secondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                )
                            }
                        }

                        DaytonaTelemetryVicoChartCard(
                            samples = vmTelemetryHistory.filter { it.sandboxId == workspace.daytonaSandboxId }
                                .ifEmpty { listOf(vmTelemetry) },
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WorkspaceTelemetryTile(
                                label = "Toolchain",
                                value = "Node ${vmTelemetry.nodeVersion}\nnpm ${vmTelemetry.npmVersion}",
                                accent = colors.foreground,
                                modifier = Modifier.weight(1f),
                            )
                            val serverLabel = if (vmTelemetry.devServerRunning) {
                                vmTelemetry.devServerPid?.let { "PID $it UP" } ?: "Port :$selectedPort UP"
                            } else {
                                "Server Stopped"
                            }
                            WorkspaceTelemetryTile(
                                label = "CPU Load & Server",
                                value = "Load: ${vmTelemetry.cpuLoad}\n$serverLabel",
                                accent = if (vmTelemetry.devServerRunning) colors.emerald else colors.amber,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WorkspaceTelemetryTile(
                                label = "Python & Git",
                                value = "Py ${vmTelemetry.pythonVersion}\nGit ${vmTelemetry.gitVersion}",
                                accent = colors.mutedForeground,
                                modifier = Modifier.weight(1f),
                            )
                            WorkspaceTelemetryTile(
                                label = "VM Workspace",
                                value = "${vmTelemetry.workspaceFileCount} file${vmTelemetry.gitBranch?.let { "\n$it (${vmTelemetry.gitDirtyCount} mod)" } ?: ""}",
                                accent = colors.primary,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        val appListeningPorts = vmTelemetry.listeningPorts.filter { it !in DAYTONA_INTERNAL_PORTS }
                        if (appListeningPorts.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Listening Ports",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.mutedForeground,
                                )
                                StudioBalancedGrid(
                                    items = appListeningPorts,
                                    columns = minOf(appListeningPorts.size.coerceAtLeast(1), 4),
                                    horizontalSpacing = 6.dp,
                                    verticalSpacing = 6.dp,
                                ) { port ->
                                    val isSelected = port == selectedPort
                                    Surface(
                                        onClick = { onSelectPort(port) },
                                        shape = RoundedCornerShape(7.dp),
                                        color = if (isSelected) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                                        border = BorderStroke(1.dp, if (isSelected) colors.emerald.copy(alpha = 0.45f) else colors.border),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("telemetry_port_chip_$port"),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = ":$port",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isSelected) colors.emerald else colors.foreground,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    StudioInteractiveSurface(
                                        onClick = { onCopyPortUrl(selectedPort) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (copiedPortUrl) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                                        borderColor = if (copiedPortUrl) colors.emerald.copy(alpha = 0.45f) else colors.border,
                                        pressedScale = 0.94f,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("telemetry_copy_port_url_button"),
                                    ) {
                                        Text(
                                            text = if (copiedPortUrl) "URL :$selectedPort Disalin!" else "Salin URL :$selectedPort",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = if (copiedPortUrl) colors.emerald else colors.foreground,
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 7.dp),
                                        )
                                    }
                                    StudioInteractiveSurface(
                                        onClick = { onOpenPortUrl(selectedPort) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                        pressedScale = 0.94f,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("telemetry_open_port_url_button"),
                                    ) {
                                        Text(
                                            text = "Buka Preview :$selectedPort",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 7.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = showEnvEditor && hasVmActive) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.codeBackground,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("telemetry_env_editor_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "~/adam-app/.env",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.amber,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (envSaved && !envSaving) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.emerald.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.4f)),
                                            modifier = Modifier.testTag("telemetry_env_saved_badge"),
                                        ) {
                                            Text(
                                                text = "Tersimpan",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.emerald,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (envLoading) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.amber)
                                    }
                                    StudioInteractiveSurface(
                                        onClick = onRefreshEnv,
                                        enabled = !envLoading && !envSaving && !daytonaBusy,
                                        shape = RoundedCornerShape(7.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                        modifier = Modifier.testTag("telemetry_env_refresh_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Refresh, contentDescription = "Muat ulang .env", tint = colors.amber, modifier = Modifier.size(12.dp))
                                            Text(
                                                text = "Muat Ulang",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.foreground,
                                            )
                                        }
                                    }
                                }
                            }
                            if (!envError.isNullOrBlank()) {
                                Text(
                                    text = envError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.destructive,
                                )
                            }
                            StudioInputField(
                                value = envText,
                                onValueChange = onEnvTextChange,
                                inputTestTag = "telemetry_env_input",
                                enabled = !envLoading && !envSaving && !daytonaBusy,
                                placeholder = "PORT=5173\nVITE_API_URL=https://...",
                                monospace = true,
                                singleLine = false,
                                minLines = 3,
                                maxLines = 8,
                                accent = colors.amber,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                StudioInteractiveSurface(
                                    onClick = onSaveEnv,
                                    enabled = !envSaving && !envLoading && !daytonaBusy,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.emerald,
                                    borderColor = colors.emerald,
                                    pressedScale = 0.95f,
                                    modifier = Modifier.testTag("telemetry_env_save_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(Icons.Filled.Save, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = if (envSaving) "Menyimpan…" else "Simpan ke VM",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primaryForeground,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceTelemetryTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.mutedForeground,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun DaytonaTelemetryVicoChartCard(
    samples: List<DaytonaVmTelemetry>,
) {
    val colors = LocalStudioColors.current
    val modelProducer = remember { CartesianChartModelProducer() }
    val chartSamples = remember(samples) {
        if (samples.size >= 2) samples else listOfNotNull(samples.firstOrNull(), samples.firstOrNull())
    }

    LaunchedEffect(chartSamples) {
        if (chartSamples.isEmpty()) return@LaunchedEffect
        val ramPcts = chartSamples.map { t ->
            if (t.memoryTotalMb > 0) ((t.memoryUsedMb.toFloat() / t.memoryTotalMb.toFloat()) * 100f).coerceIn(0f, 100f) else 0f
        }
        val diskPcts = chartSamples.map { t ->
            t.diskUsedPct.toFloat().coerceIn(0f, 100f)
        }
        modelProducer.runTransaction {
            lineSeries {
                series(ramPcts)
                series(diskPcts)
            }
        }
    }

    if (chartSamples.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Grafik Telemetri VM (Vico)",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PulsingStatusDot(color = colors.emerald, active = false, size = 6.dp)
                        Text("RAM %", fontFamily = JetBrainsMonoFontFamily, fontSize = 9.5.sp, color = colors.emerald)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PulsingStatusDot(color = colors.primary, active = false, size = 6.dp)
                        Text("Disk %", fontFamily = JetBrainsMonoFontFamily, fontSize = 9.5.sp, color = colors.primary)
                    }
                }
            }

            CartesianChartHost(
                chart = rememberCartesianChart(
                    rememberLineCartesianLayer(
                        lineProvider = LineCartesianLayer.LineProvider.series(
                            LineCartesianLayer.rememberLine(
                                fill = LineCartesianLayer.LineFill.single(fill(colors.emerald)),
                            ),
                            LineCartesianLayer.rememberLine(
                                fill = LineCartesianLayer.LineFill.single(fill(colors.primary)),
                            ),
                        ),
                    ),
                    startAxis = VerticalAxis.rememberStart(),
                    bottomAxis = HorizontalAxis.rememberBottom(),
                ),
                modelProducer = modelProducer,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp),
            )
        }
    }
}
