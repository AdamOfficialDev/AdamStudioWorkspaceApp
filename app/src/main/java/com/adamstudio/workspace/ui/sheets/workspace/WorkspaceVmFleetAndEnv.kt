package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DaytonaVmFleetCard(
    workspace: VirtualWorkspace,
    sandboxes: List<DaytonaSandboxSummary>,
    loadingSandboxes: Boolean,
    sandboxesLoadedOnce: Boolean,
    sandboxesError: String? = null,
    busySandboxIds: Set<String> = emptySet(),
    daytonaBusy: Boolean = false,
    selectedPort: Int,
    onRefreshSandboxes: () -> Unit,
    onStartSandbox: (String) -> Unit,
    onStopSandbox: ((String) -> Unit)? = null,
    onAttachSandbox: (String, Int) -> Unit,
    onRequestDeleteSandbox: (String) -> Unit,
    onOpenCreateCustomSandbox: () -> Unit = {},
) {
    val colors = LocalStudioColors.current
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Header Title Row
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
                        Icon(Icons.Filled.Cloud, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Daytona Cloud VM Fleet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (sandboxesLoadedOnce) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = colors.secondary,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Text(
                                text = "${sandboxes.size} VM",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }

                // Balanced Action Buttons Row (never squeezes or wraps button labels)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StudioInteractiveSurface(
                        onClick = onOpenCreateCustomSandbox,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.emerald.copy(alpha = 0.14f),
                        borderColor = colors.emerald.copy(alpha = 0.42f),
                        pressedScale = 0.96f,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 38.dp)
                            .testTag("fleet_create_custom_vm_button"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Filled.Add, null, modifier = Modifier.size(14.dp), tint = colors.emerald)
                            Text(
                                text = " VM Custom",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.emerald,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    StudioInteractiveSurface(
                        onClick = onRefreshSandboxes,
                        enabled = !loadingSandboxes,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                        borderColor = colors.primary.copy(alpha = 0.4f),
                        pressedScale = 0.96f,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 38.dp)
                            .testTag("fleet_refresh_button"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (loadingSandboxes) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 1.8.dp,
                                    color = colors.primary,
                                )
                            } else {
                                Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp), tint = colors.primary)
                            }
                            Text(
                                text = if (sandboxesLoadedOnce) " Refresh VM" else " Muat Daftar VM",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                if (!sandboxesError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.destructive.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.42f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("fleet_error_banner"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Gagal memuat Fleet VM: $sandboxesError",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.destructive,
                                modifier = Modifier.weight(1f),
                            )
                            StudioInteractiveSurface(
                                onClick = onRefreshSandboxes,
                                enabled = !loadingSandboxes,
                                shape = RoundedCornerShape(8.dp),
                                color = colors.destructive.copy(alpha = 0.16f),
                                borderColor = colors.destructive.copy(alpha = 0.45f),
                                pressedScale = 0.94f,
                                modifier = Modifier.testTag("fleet_retry_button"),
                            ) {
                                Text(
                                    text = "Coba Lagi",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.destructive,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                if (!sandboxesLoadedOnce && sandboxes.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Muat daftar sandbox Daytona Anda untuk menyambungkan ulang VM yang sudah ada, menyalakan VM yang berhenti, atau menghapus VM.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else if (sandboxes.isEmpty() && sandboxesError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Tidak ada sandbox aktif di akun Daytona Anda.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else if (sandboxes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        sandboxes.forEach { sb ->
                            val isCurrent = sb.id == workspace.daytonaSandboxId
                            val isRunning = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                            val isCardBusy = sb.id in busySandboxIds
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.background.copy(alpha = 0.75f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) colors.emerald.copy(alpha = 0.55f) else colors.border,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("fleet_sandbox_card_${sb.id}"),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(11.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (isCardBusy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(12.dp),
                                                strokeWidth = 1.8.dp,
                                                color = colors.primary,
                                            )
                                        } else {
                                            PulsingStatusDot(
                                                color = if (isRunning) colors.emerald else colors.amber,
                                                active = isRunning,
                                                size = 7.dp,
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = sb.name?.takeIf { it.isNotBlank() }?.let { "$it (${sb.id})" } ?: sb.id,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isCurrent) colors.emerald else colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val autoStopLabel = sb.autoStopInterval?.let {
                                                if (it == 0) "Always-On" else "${it}m stop"
                                            }
                                            val spec = listOfNotNull(
                                                sb.state.uppercase(),
                                                if (sb.isPublic) "PUBLIC" else "PRIVATE",
                                                autoStopLabel,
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
                                    }

                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (!isRunning) {
                                            StudioInteractiveSurface(
                                                onClick = { onStartSandbox(sb.id) },
                                                enabled = !isCardBusy && !daytonaBusy,
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.emerald.copy(alpha = 0.14f),
                                                borderColor = colors.emerald.copy(alpha = 0.4f),
                                                pressedScale = 0.94f,
                                                modifier = Modifier.testTag("fleet_start_button_${sb.id}"),
                                            ) {
                                                Text(
                                                    text = if (isCardBusy) "Starting…" else "Start",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.emerald,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        } else if (onStopSandbox != null) {
                                            StudioInteractiveSurface(
                                                onClick = { onStopSandbox(sb.id) },
                                                enabled = !isCardBusy && !daytonaBusy,
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.amber.copy(alpha = 0.14f),
                                                borderColor = colors.amber.copy(alpha = 0.4f),
                                                pressedScale = 0.94f,
                                                modifier = Modifier.testTag("fleet_stop_button_${sb.id}"),
                                            ) {
                                                Text(
                                                    text = if (isCardBusy) "Stopping…" else "Stop",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.amber,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                        if (!isCurrent) {
                                            StudioInteractiveSurface(
                                                onClick = { onAttachSandbox(sb.id, selectedPort) },
                                                enabled = !isCardBusy && !daytonaBusy,
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.primary.copy(alpha = 0.14f),
                                                borderColor = colors.primary.copy(alpha = 0.4f),
                                                pressedScale = 0.94f,
                                                modifier = Modifier.testTag("fleet_attach_button_${sb.id}"),
                                            ) {
                                                Text(
                                                    text = "Hubungkan",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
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
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                        StudioInteractiveSurface(
                                            onClick = { onRequestDeleteSandbox(sb.id) },
                                            enabled = !isCardBusy && !(daytonaBusy && isCurrent),
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.destructive.copy(alpha = 0.12f),
                                            borderColor = colors.destructive.copy(alpha = 0.35f),
                                            pressedScale = 0.92f,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("fleet_delete_button_${sb.id}"),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Filled.DeleteOutline,
                                                    contentDescription = "Hapus Sandbox",
                                                    tint = colors.destructive,
                                                    modifier = Modifier.size(18.dp),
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
}

@Composable
internal fun WorkspaceEnvironmentMetadataCard(
    workspace: VirtualWorkspace,
    hasVmActive: Boolean,
    totalLines: Int,
) {
    val colors = LocalStudioColors.current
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

@Composable
internal fun ConfirmDeleteSandboxDialog(
    targetId: String?,
    deleting: Boolean = false,
    onDismiss: () -> Unit,
    onConfirmDelete: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    targetId?.let { id ->
        AlertDialog(
            onDismissRequest = { if (!deleting) onDismiss() },
            containerColor = colors.popover,
            title = { Text("Hapus Daytona Sandbox?", color = colors.foreground) },
            text = {
                Text(
                    text = "Sandbox '$id' beserta isi VM-nya akan dihapus permanen dari akun Daytona Anda.",
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmDelete(id) },
                    enabled = !deleting,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                ) {
                    Text(if (deleting) "Menghapus…" else "Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss, enabled = !deleting) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }
}
