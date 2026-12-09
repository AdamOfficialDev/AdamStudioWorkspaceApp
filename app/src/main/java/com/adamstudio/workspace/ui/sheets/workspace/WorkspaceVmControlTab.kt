package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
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
import kotlinx.coroutines.launch

@Composable
fun WorkspaceVmControlTab(
    workspace: VirtualWorkspace,
    vmTelemetry: DaytonaVmTelemetry?,
    vmTelemetryHistory: List<DaytonaVmTelemetry> = emptyList(),
    vmTelemetryLoading: Boolean,
    vmTelemetryError: String? = null,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    totalLines: Int,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onStopSandbox: () -> Unit,
    onInspectVm: () -> Unit,
    onOpenDaytonaSettings: () -> Unit,
    onListSandboxes: suspend () -> List<DaytonaSandboxSummary>,
    onAttachSandbox: (String, Int) -> Unit,
    onStartSandbox: suspend (String) -> Boolean,
    onDeleteSandbox: suspend (String) -> Boolean,
    onReadVmEnv: suspend () -> Result<String>,
    onSaveVmEnv: suspend (String) -> Result<Unit>,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()

    var sandboxes by remember { mutableStateOf<List<DaytonaSandboxSummary>>(emptyList()) }
    var loadingSandboxes by remember { mutableStateOf(false) }
    var sandboxesLoadedOnce by remember { mutableStateOf(false) }
    var confirmDeleteSandbox by remember { mutableStateOf<String?>(null) }

    var showEnvEditor by remember { mutableStateOf(false) }
    var envText by remember { mutableStateOf("") }
    var envLoading by remember { mutableStateOf(false) }
    var envSaving by remember { mutableStateOf(false) }
    var envError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .studioVerticalScrollbar(
                scrollState = scrollState,
                thumbColor = colors.emerald,
                trackColor = colors.border.copy(alpha = 0.3f),
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!hasDaytonaKey) {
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

        // Live Cloud VM Telemetry & Control Dashboard
        if (hasDaytonaKey) {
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
                                        )
                                    }
                                }
                            }
                        }

                        // Quick Action Cluster
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            StudioInteractiveSurface(
                                onClick = { onDeployPreview(selectedPort) },
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.emerald,
                                borderColor = colors.emerald,
                                pressedScale = 0.95f,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = if (hasVmActive) "Redeploy :$selectedPort" else "Deploy :$selectedPort",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryForeground,
                                    )
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = onSyncToDaytona,
                                enabled = !daytonaBusy,
                                shape = RoundedCornerShape(9.dp),
                                color = colors.primary.copy(alpha = 0.14f),
                                borderColor = colors.primary.copy(alpha = 0.4f),
                                pressedScale = 0.95f,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                    Text("Sync VM", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.primary)
                                }
                            }

                            if (hasVmActive) {
                                StudioInteractiveSurface(
                                    onClick = onPullFromDaytona,
                                    enabled = !daytonaBusy,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.95f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.CloudDownload, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                                        Text("Pull VM", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = {
                                        showEnvEditor = !showEnvEditor
                                        if (showEnvEditor && envText.isEmpty() && !envLoading) {
                                            scope.launch {
                                                envLoading = true
                                                envError = null
                                                onReadVmEnv()
                                                    .onSuccess { envText = it }
                                                    .onFailure { envError = it.message }
                                                envLoading = false
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (showEnvEditor) colors.amber.copy(alpha = 0.16f) else colors.secondary,
                                    borderColor = if (showEnvEditor) colors.amber.copy(alpha = 0.45f) else colors.border,
                                    pressedScale = 0.95f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                        Text(".env", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onStopSandbox,
                                    enabled = !daytonaBusy,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.destructive.copy(alpha = 0.14f),
                                    borderColor = colors.destructive.copy(alpha = 0.4f),
                                    pressedScale = 0.95f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                        Text("Stop VM", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.destructive)
                                    }
                                }
                            }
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
                            val memFraction = if (vmTelemetry.memoryTotalMb > 0) {
                                (vmTelemetry.memoryUsedMb.toFloat() / vmTelemetry.memoryTotalMb.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            val diskFraction = (vmTelemetry.diskUsedPct / 100f).coerceIn(0f, 1f)

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                // RAM & Disk Meters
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

                                if (vmTelemetry.listeningPorts.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "Listening Ports:",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
                                        )
                                        vmTelemetry.listeningPorts.forEach { port ->
                                            val isSelected = port == selectedPort
                                            Surface(
                                                onClick = { onSelectPort(port) },
                                                shape = RoundedCornerShape(7.dp),
                                                color = if (isSelected) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                                                border = BorderStroke(1.dp, if (isSelected) colors.emerald.copy(alpha = 0.45f) else colors.border),
                                            ) {
                                                Text(
                                                    text = ":$port",
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isSelected) colors.emerald else colors.foreground,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Collapsible VM .env Editor
                        AnimatedVisibility(visible = showEnvEditor && hasVmActive) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.codeBackground,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.fillMaxWidth(),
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
                                        if (envLoading) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.amber)
                                        }
                                    }
                                    if (!envError.isNullOrBlank()) {
                                        Text(
                                            text = envError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.destructive,
                                        )
                                    }
                                    StudioInputField(
                                        value = envText,
                                        onValueChange = { envText = it },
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
                                            onClick = {
                                                if (!envSaving) {
                                                    scope.launch {
                                                        envSaving = true
                                                        envError = null
                                                        onSaveVmEnv(envText).onFailure { envError = it.message }
                                                        envSaving = false
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(9.dp),
                                            color = colors.emerald,
                                            borderColor = colors.emerald,
                                            pressedScale = 0.95f,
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

            // Daytona Cloud VM Fleet Manager
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.card,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.55f)
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Filled.Cloud, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Daytona Cloud VM Fleet",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                            }
                            StudioInteractiveSurface(
                                onClick = {
                                    if (!loadingSandboxes) {
                                        scope.launch {
                                            loadingSandboxes = true
                                            sandboxes = runCatching { onListSandboxes() }.getOrDefault(emptyList())
                                            sandboxesLoadedOnce = true
                                            loadingSandboxes = false
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(9.dp),
                                color = colors.primary.copy(alpha = 0.14f),
                                borderColor = colors.primary.copy(alpha = 0.4f),
                                pressedScale = 0.94f,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (loadingSandboxes) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(12.dp),
                                            strokeWidth = 1.8.dp,
                                            color = colors.primary,
                                        )
                                    } else {
                                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                    }
                                    Text(
                                        text = if (sandboxesLoadedOnce) "Refresh VM" else "Muat Daftar VM",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                    )
                                }
                            }
                        }

                        if (!sandboxesLoadedOnce && sandboxes.isEmpty()) {
                            Text(
                                text = "Muat daftar sandbox Daytona Anda untuk menyambungkan ulang VM yang sudah ada, menyalakan VM yang berhenti, atau menghapus VM.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        } else if (sandboxes.isEmpty()) {
                            Text(
                                text = "Tidak ada sandbox aktif di akun Daytona Anda.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                sandboxes.forEach { sb ->
                                    val isCurrent = sb.id == workspace.daytonaSandboxId
                                    val isRunning = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = colors.background.copy(alpha = 0.75f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isCurrent) colors.emerald.copy(alpha = 0.55f) else colors.border,
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            PulsingStatusDot(
                                                color = if (isRunning) colors.emerald else colors.amber,
                                                active = isRunning,
                                                size = 7.dp,
                                            )
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = sb.id,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isCurrent) colors.emerald else colors.foreground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val spec = listOfNotNull(
                                                    sb.state.uppercase(),
                                                    sb.cpu?.let { "${it} vCPU" },
                                                    sb.memory?.let { "${it} GB" },
                                                    sb.disk?.let { "${it} GB Disk" },
                                                    sb.snapshot?.takeIf { it.isNotBlank() },
                                                ).joinToString(" • ")
                                                Text(
                                                    text = spec,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    color = colors.mutedForeground,
                                                )
                                            }
                                            if (!isRunning) {
                                                StudioInteractiveSurface(
                                                    onClick = {
                                                        scope.launch {
                                                            if (onStartSandbox(sb.id)) {
                                                                sandboxes = runCatching { onListSandboxes() }.getOrDefault(sandboxes)
                                                            }
                                                        }
                                                    },
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.emerald.copy(alpha = 0.14f),
                                                    borderColor = colors.emerald.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                ) {
                                                    Text(
                                                        text = "Start",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.emerald,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                                    )
                                                }
                                            }
                                            if (!isCurrent) {
                                                StudioInteractiveSurface(
                                                    onClick = { onAttachSandbox(sb.id, selectedPort) },
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.primary.copy(alpha = 0.14f),
                                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                ) {
                                                    Text(
                                                        text = "Hubungkan",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.primary,
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                    )
                                                }
                                            } else {
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.emerald.copy(alpha = 0.14f),
                                                ) {
                                                    Text(
                                                        text = "Terhubung",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.emerald,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                    )
                                                }
                                            }
                                            StudioInteractiveSurface(
                                                onClick = { confirmDeleteSandbox = sb.id },
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.destructive.copy(alpha = 0.12f),
                                                borderColor = colors.destructive.copy(alpha = 0.35f),
                                                pressedScale = 0.92f,
                                                modifier = Modifier.size(30.dp),
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        Icons.Filled.DeleteOutline,
                                                        contentDescription = "Hapus Sandbox",
                                                        tint = colors.destructive,
                                                        modifier = Modifier.size(15.dp),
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
        }

        // Emergent Blueprint & Environment Summary
        workspace.plan?.let { plan ->
            EmergentPlanCard(
                plan = plan,
                hasWorkspaceFiles = false,
                onOpenIde = {},
            )
        } ?: Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Belum ada Blueprint Emergent pada workspace ini. Aktifkan mode Emergent E1 lalu minta AI membangun aplikasi.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                modifier = Modifier.padding(14.dp),
            )
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = colors.emerald, alpha = 0.55f)
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.Memory, null, tint = colors.emerald, modifier = Modifier.size(17.dp))
                            Text(
                                text = "Environment Metadata",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                            )
                        }
                        Text(
                            text = "${workspace.files.size} file • $totalLines ln",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.mutedForeground,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WorkspaceTelemetryTile(
                            label = "Project ID",
                            value = workspace.projectId ?: "local-sandbox",
                            accent = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        WorkspaceTelemetryTile(
                            label = "Entry File",
                            value = workspace.entryPath.ifBlank { "-" },
                            accent = colors.primary,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WorkspaceTelemetryTile(
                            label = "Daytona Sandbox",
                            value = workspace.daytonaSandboxId ?: "Belum terhubung",
                            accent = if (hasVmActive) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.weight(1f),
                        )
                        WorkspaceTelemetryTile(
                            label = "Preview URL",
                            value = workspace.daytonaPreviewUrl ?: "In-App Sandbox",
                            accent = if (!workspace.daytonaPreviewUrl.isNullOrBlank()) colors.primary else colors.mutedForeground,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    confirmDeleteSandbox?.let { targetId ->
        AlertDialog(
            onDismissRequest = { confirmDeleteSandbox = null },
            containerColor = colors.popover,
            title = { Text("Hapus Daytona Sandbox?", color = colors.foreground) },
            text = {
                Text(
                    text = "Sandbox '$targetId' beserta isi VM-nya akan dihapus permanen dari akun Daytona Anda.",
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            if (onDeleteSandbox(targetId)) {
                                sandboxes = sandboxes.filterNot { it.id == targetId }
                            }
                            confirmDeleteSandbox = null
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSandbox = null }) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }
}

@Composable
private fun WorkspaceTelemetryTile(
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
private fun DaytonaTelemetryVicoChartCard(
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
