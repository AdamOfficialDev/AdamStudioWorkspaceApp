package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DAYTONA_INTERNAL_PORTS
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry

internal enum class TerminalFilterKind(val label: String) {
    ALL("Semua"),
    SUCCESS("Sukses"),
    ERROR("Error"),
    INFO("Info"),
}

internal enum class QuickCommandCategory(val label: String) {
    SCRIPTS("Scripts"),
    VM_PORTS("VM & Ports"),
    GIT("Git"),
    SYSTEM("System"),
}

@Composable
internal fun WorkspaceTerminalSessionStrip(
    workspace: VirtualWorkspace,
    terminalCwd: String,
    vmTelemetry: DaytonaVmTelemetry?,
    daytonaBusy: Boolean,
    hasVmActive: Boolean,
    selectedPort: Int,
    copiedSandboxId: Boolean,
    context: Context,
    onCopiedSandboxId: () -> Unit,
    onRunCommand: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        color = colors.card,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                onClick = {
                    workspace.daytonaSandboxId?.let { sb ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("daytona-sandbox-id", sb))
                        onCopiedSandboxId()
                    }
                },
                enabled = hasVmActive,
                shape = RoundedCornerShape(8.dp),
                color = if (hasVmActive) colors.emerald.copy(alpha = 0.12f) else colors.secondary,
                border = BorderStroke(
                    1.dp,
                    if (hasVmActive) colors.emerald.copy(alpha = 0.36f) else colors.border,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PulsingStatusDot(
                        color = if (hasVmActive) colors.emerald else colors.amber,
                        active = hasVmActive,
                        size = 6.dp,
                    )
                    Text(
                        text = when {
                            copiedSandboxId -> "ID Disalin"
                            hasVmActive -> "VM ${workspace.daytonaSandboxId.orEmpty().take(10)}"
                            else -> "VM Idle"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (hasVmActive) colors.emerald else colors.mutedForeground,
                    )
                }
            }

            // Active CWD breadcrumb pill (tap to cd ~/adam-app)
            Surface(
                onClick = {
                    if (!daytonaBusy && terminalCwd != "~/adam-app") {
                        onRunCommand("cd ~/adam-app")
                    }
                },
                shape = RoundedCornerShape(8.dp),
                color = colors.secondary,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Text(
                    text = terminalCwd,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            if (vmTelemetry != null) {
                val badgeText = resolveTerminalServerBadgeText(vmTelemetry, selectedPort)
                val serverUp = badgeText != "Server OFF"
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (serverUp) colors.primary.copy(alpha = 0.14f) else colors.secondary,
                    border = BorderStroke(
                        1.dp,
                        if (serverUp) colors.primary.copy(alpha = 0.36f) else colors.border,
                    ),
                ) {
                    Text(
                        text = badgeText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (serverUp) colors.primary else colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }

                if (vmTelemetry.nodeVersion != "-") {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = "Node ${vmTelemetry.nodeVersion}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun resolveTerminalServerBadgeText(
    vmTelemetry: DaytonaVmTelemetry,
    selectedPort: Int,
): String {
    val appPorts = vmTelemetry.listeningPorts.filter { it !in DAYTONA_INTERNAL_PORTS }
    val portRunning = selectedPort in appPorts
    val serverUp = vmTelemetry.devServerRunning || portRunning
    if (!serverUp) return "Server OFF"
    val displayPort = when {
        portRunning -> selectedPort
        appPorts.isNotEmpty() -> appPorts.first()
        else -> null
    }
    return if (displayPort != null) "Server :$displayPort UP" else "Server UP"
}

@Composable
internal fun WorkspaceTerminalActionBar(
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    hasVmActive: Boolean,
    selectedPort: Int,
    showSearch: Boolean,
    copiedAllLogs: Boolean,
    filteredEntries: List<TerminalEntry>,
    context: Context,
    onDeployPreview: (Int) -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onFetchDevLogs: () -> Unit,
    onInspectVm: () -> Unit,
    onStopSandbox: () -> Unit,
    onToggleSearch: () -> Unit,
    onCopiedAllLogs: () -> Unit,
    onClearTerminal: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.cardElevated)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StudioInteractiveSurface(
            onClick = { onDeployPreview(selectedPort) },
            enabled = !daytonaBusy,
            shape = RoundedCornerShape(10.dp),
            color = if (!daytonaBusy) colors.emerald else colors.secondary,
            borderColor = if (!daytonaBusy) colors.emerald else colors.border,
            pressedScale = 0.95f,
            modifier = Modifier.testTag("workspace_deploy_daytona_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "Deploy :$selectedPort",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                )
            }
        }

        StudioInteractiveSurface(
            onClick = onSyncToDaytona,
            enabled = !daytonaBusy && hasDaytonaKey,
            shape = RoundedCornerShape(10.dp),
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
                Text(
                    text = "Sync",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                )
            }
        }

        if (hasVmActive) {
            StudioInteractiveSurface(
                onClick = onPullFromDaytona,
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(10.dp),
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
                    Text(
                        text = "Pull",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onFetchDevLogs,
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(10.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.95f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.Description, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Logs",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onInspectVm,
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(10.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.95f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.MonitorHeart, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Inspect",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onStopSandbox,
                shape = RoundedCornerShape(10.dp),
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
                    Text(
                        text = "Stop",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.destructive,
                    )
                }
            }
        }

        StudioInteractiveSurface(
            onClick = onToggleSearch,
            shape = RoundedCornerShape(9.dp),
            color = if (showSearch) colors.primary.copy(alpha = 0.16f) else colors.secondary,
            borderColor = if (showSearch) colors.primary.copy(alpha = 0.5f) else colors.border,
            pressedScale = 0.92f,
            modifier = Modifier.size(34.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = "Cari log terminal",
                    tint = if (showSearch) colors.primary else colors.mutedForeground,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        StudioInteractiveSurface(
            onClick = {
                val fullTranscript = filteredEntries.joinToString("\n\n") { entry ->
                    val header = if (!entry.command.isNullOrBlank()) "$ ${entry.command}" else "[${entry.kind.uppercase()}]"
                    "$header\n${entry.output}"
                }
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("daytona-terminal-log", fullTranscript))
                onCopiedAllLogs()
            },
            shape = RoundedCornerShape(9.dp),
            color = if (copiedAllLogs) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
            borderColor = if (copiedAllLogs) colors.emerald.copy(alpha = 0.4f) else colors.border,
            pressedScale = 0.92f,
            modifier = Modifier.size(34.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "Salin semua log",
                    tint = if (copiedAllLogs) colors.emerald else colors.mutedForeground,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        StudioInteractiveSurface(
            onClick = onClearTerminal,
            shape = RoundedCornerShape(9.dp),
            color = colors.secondary,
            borderColor = colors.border,
            pressedScale = 0.92f,
            modifier = Modifier.size(34.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.DeleteOutline,
                    contentDescription = "Bersihkan Terminal",
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun WorkspaceTerminalSearchPanel(
    visible: Boolean,
    searchQuery: String,
    filterKind: TerminalFilterKind,
    onSearchQueryChange: (String) -> Unit,
    onFilterKindChange: (TerminalFilterKind) -> Unit,
) {
    val colors = LocalStudioColors.current
    AnimatedVisibility(visible = visible) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StudioInputField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = "Cari perintah atau output di terminal…",
                leadingIcon = Icons.Filled.Search,
                monospace = true,
                singleLine = true,
                accent = colors.emerald,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TerminalFilterKind.entries.forEach { fk ->
                    val active = filterKind == fk
                    StudioInteractiveSurface(
                        onClick = { onFilterKindChange(fk) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (active) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                        borderColor = if (active) colors.emerald.copy(alpha = 0.5f) else colors.border,
                        pressedScale = 0.94f,
                    ) {
                        Text(
                            text = fk.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceTerminalQuickCommandsDeck(
    commandCategory: QuickCommandCategory,
    quickCommands: List<String>,
    daytonaBusy: Boolean,
    onSelectCategory: (QuickCommandCategory) -> Unit,
    onRunQuickCommand: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuickCommandCategory.entries.forEach { cat ->
                val active = commandCategory == cat
                Surface(
                    onClick = { onSelectCategory(cat) },
                    shape = RoundedCornerShape(6.dp),
                    color = if (active) colors.primary.copy(alpha = 0.16f) else Color.Transparent,
                ) {
                    Text(
                        text = cat.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) colors.primary else colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            quickCommands.forEach { cmd ->
                StudioInteractiveSurface(
                    onClick = { onRunQuickCommand(cmd) },
                    enabled = !daytonaBusy,
                    shape = RoundedCornerShape(8.dp),
                    color = colors.secondary.copy(alpha = 0.72f),
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                ) {
                    Text(
                        text = cmd,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        color = if (!daytonaBusy) colors.foreground else colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
