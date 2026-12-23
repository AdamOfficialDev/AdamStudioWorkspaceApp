package com.adamstudio.workspace.ui.sheets.workspace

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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PowerOff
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

private enum class FleetFilterMode(val tag: String, val label: String) {
    ALL("all", "Semua"),
    RUNNING("running", "Aktif"),
    STOPPED("stopped", "Stopped/Archived"),
    PROJECT("project", "Project Ini"),
}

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
    onArchiveSandbox: ((String) -> Unit)? = null,
    onAttachSandbox: (String, Int) -> Unit,
    onDetachSandbox: (() -> Unit)? = null,
    onCloneSandbox: ((DaytonaSandboxSummary) -> Unit)? = null,
    onStopIdleSandboxes: ((List<String>) -> Unit)? = null,
    onRequestDeleteSandbox: (String) -> Unit,
    onOpenCreateCustomSandbox: () -> Unit = {},
) {
    val colors = LocalStudioColors.current
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(FleetFilterMode.ALL) }
    var confirmStopIdleIds by remember { mutableStateOf<List<String>?>(null) }

    val runningCount = remember(sandboxes) {
        sandboxes.count { it.state.equals("started", ignoreCase = true) || it.state.equals("running", ignoreCase = true) }
    }
    val archivedCount = remember(sandboxes) {
        sandboxes.count { it.state.equals("archived", ignoreCase = true) }
    }
    val stoppedCount = remember(sandboxes, runningCount, archivedCount) {
        (sandboxes.size - runningCount - archivedCount).coerceAtLeast(0)
    }
    val totalCpu = remember(sandboxes) { sandboxes.sumOf { it.cpu ?: 0 } }
    val totalRamGb = remember(sandboxes) { sandboxes.sumOf { it.memory ?: 0 } }
    val idleRunningIds = remember(sandboxes, workspace.daytonaSandboxId) {
        sandboxes
            .filter { sb ->
                val active = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                active && sb.id != workspace.daytonaSandboxId
            }
            .map { it.id }
    }

    val filteredSortedSandboxes = remember(sandboxes, searchQuery, filterMode, workspace.daytonaSandboxId, workspace.projectId) {
        val q = searchQuery.trim().lowercase()
        sandboxes
            .filter { sb ->
                val isRun = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                val isProj = !workspace.projectId.isNullOrBlank() && sb.labels["adamProjectId"] == workspace.projectId
                val matchesFilter = when (filterMode) {
                    FleetFilterMode.ALL -> true
                    FleetFilterMode.RUNNING -> isRun
                    FleetFilterMode.STOPPED -> !isRun
                    FleetFilterMode.PROJECT -> isProj
                }
                val matchesQuery = q.isEmpty() ||
                    sb.id.lowercase().contains(q) ||
                    sb.name.orEmpty().lowercase().contains(q) ||
                    sb.snapshot.orEmpty().lowercase().contains(q) ||
                    sb.state.lowercase().contains(q)
                matchesFilter && matchesQuery
            }
            .sortedWith(
                compareByDescending<DaytonaSandboxSummary> { it.id == workspace.daytonaSandboxId }
                    .thenByDescending { it.state.equals("started", ignoreCase = true) || it.state.equals("running", ignoreCase = true) }
                    .thenBy { it.state.equals("archived", ignoreCase = true) }
                    .thenBy { (it.name ?: it.id).lowercase() },
            )
    }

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

                // Balanced Action Buttons Row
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

                // Fleet Summary Bar + Bulk Stop Idle
                if (sandboxes.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("fleet_summary_bar"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val fleetMetrics = buildList {
                                add("$runningCount Aktif" to colors.emerald)
                                add("$stoppedCount Stopped" to colors.amber)
                                if (archivedCount > 0) {
                                    add("$archivedCount Archived" to colors.mutedForeground)
                                }
                                if (totalCpu > 0 || totalRamGb > 0) {
                                    add("${totalCpu} vCPU / ${totalRamGb} GB" to colors.primary)
                                }
                            }
                            StudioBalancedGrid(
                                items = fleetMetrics,
                                columns = 2,
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 6.dp,
                            ) { (label, accent) ->
                                FleetMetricPill(label, accent, fillWidth = true)
                            }
                            if (idleRunningIds.isNotEmpty() && onStopIdleSandboxes != null) {
                                StudioInteractiveSurface(
                                    onClick = { confirmStopIdleIds = idleRunningIds },
                                    enabled = !daytonaBusy && busySandboxIds.isEmpty(),
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.amber.copy(alpha = 0.14f),
                                    borderColor = colors.amber.copy(alpha = 0.42f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("fleet_stop_idle_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(Icons.Filled.PowerOff, null, tint = colors.amber, modifier = Modifier.size(13.dp))
                                        Text(
                                            text = " Stop ${idleRunningIds.size} VM Idle (Hemat Resource)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.amber,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    StudioInputField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = "Cari VM berdasarkan nama, ID, atau snapshot…",
                        monospace = true,
                        accent = colors.primary,
                        showClearButton = true,
                        inputTestTag = "fleet_search_input",
                    )

                    StudioBalancedGrid(
                        items = FleetFilterMode.entries,
                        columns = 2,
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
                    ) { mode ->
                        val selected = filterMode == mode
                        StudioInteractiveSurface(
                            onClick = { filterMode = mode },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                            borderColor = if (selected) colors.primary.copy(alpha = 0.5f) else colors.border,
                            pressedScale = 0.94f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("fleet_filter_${mode.tag}"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) colors.primary else colors.foreground,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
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
                } else if (filteredSortedSandboxes.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Tidak ada VM yang cocok dengan filter/pencarian saat ini.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        filteredSortedSandboxes.forEach { sb ->
                            val isCurrent = sb.id == workspace.daytonaSandboxId
                            val isProjectMatch = !workspace.projectId.isNullOrBlank() && sb.labels["adamProjectId"] == workspace.projectId
                            val isRunning = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                            val isArchived = sb.state.equals("archived", ignoreCase = true)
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
                                                color = when {
                                                    isRunning -> colors.emerald
                                                    isArchived -> colors.mutedForeground
                                                    else -> colors.amber
                                                },
                                                active = isRunning,
                                                size = 7.dp,
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = sb.name?.takeIf { it.isNotBlank() }?.let { "$it (${sb.id})" } ?: sb.id,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isCurrent) colors.emerald else colors.foreground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (isProjectMatch) {
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = colors.primary.copy(alpha = 0.14f),
                                                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.38f)),
                                                        modifier = Modifier.testTag("fleet_project_badge_${sb.id}"),
                                                    ) {
                                                        Text(
                                                            text = "Project Ini",
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.primary,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            val autoStopLabel = sb.autoStopInterval?.let {
                                                if (it == 0) "Always-On" else "${it}m stop"
                                            }
                                            val autoArchiveLabel = sb.autoArchiveInterval?.let {
                                                if (it == 0) "Max archive" else "${it}m arch"
                                            }
                                            val autoDeleteLabel = sb.autoDeleteInterval?.let {
                                                if (it < 0) "Never del" else "${it}m del"
                                            }
                                            val createdShort = sb.createdAt?.take(10)?.takeIf { it.length == 10 }
                                            val spec = listOfNotNull(
                                                sb.state.uppercase(),
                                                if (sb.isPublic) "PUBLIC" else "PRIVATE",
                                                autoStopLabel,
                                                autoArchiveLabel,
                                                autoDeleteLabel,
                                                sb.cpu?.let { "${it} vCPU" },
                                                sb.memory?.let { "${it} GB" },
                                                sb.disk?.let { "${it} GB Disk" },
                                                sb.snapshot?.takeIf { it.isNotBlank() },
                                                createdShort,
                                            ).joinToString(" • ")
                                            Text(
                                                text = spec,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                            )
                                        }
                                    }

                                    val vmActions: List<@Composable () -> Unit> = buildList {
                                        if (!isRunning) {
                                            add {
                                                StudioInteractiveSurface(
                                                    onClick = { onStartSandbox(sb.id) },
                                                    enabled = !isCardBusy && !daytonaBusy,
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.emerald.copy(alpha = 0.14f),
                                                    borderColor = colors.emerald.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("fleet_start_button_${sb.id}"),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = when {
                                                                isCardBusy -> "Starting…"
                                                                isArchived -> "Restore & Start"
                                                                else -> "Start"
                                                            },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.emerald,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                            }
                                            if (!isArchived && onArchiveSandbox != null) {
                                                add {
                                                    StudioInteractiveSurface(
                                                        onClick = { onArchiveSandbox(sb.id) },
                                                        enabled = !isCardBusy && !daytonaBusy,
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = colors.secondary,
                                                        borderColor = colors.border,
                                                        pressedScale = 0.94f,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .testTag("fleet_archive_button_${sb.id}"),
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                                        ) {
                                                            Icon(Icons.Filled.Archive, null, tint = colors.foreground, modifier = Modifier.size(12.dp))
                                                            Text(
                                                                text = "Archive",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = colors.foreground,
                                                                maxLines = 1,
                                                                softWrap = false,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (onStopSandbox != null) {
                                            add {
                                                StudioInteractiveSurface(
                                                    onClick = { onStopSandbox(sb.id) },
                                                    enabled = !isCardBusy && !daytonaBusy,
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.amber.copy(alpha = 0.14f),
                                                    borderColor = colors.amber.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("fleet_stop_button_${sb.id}"),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = if (isCardBusy) "Stopping…" else "Stop",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.amber,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (onCloneSandbox != null) {
                                            add {
                                                StudioInteractiveSurface(
                                                    onClick = { onCloneSandbox(sb) },
                                                    enabled = !isCardBusy,
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.secondary,
                                                    borderColor = colors.border,
                                                    pressedScale = 0.94f,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("fleet_clone_button_${sb.id}"),
                                                ) {
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                                    ) {
                                                        Icon(Icons.Filled.ContentCopy, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                                                        Text(
                                                            text = "Clone",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.foreground,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (!isCurrent) {
                                            add {
                                                StudioInteractiveSurface(
                                                    onClick = { onAttachSandbox(sb.id, selectedPort) },
                                                    enabled = !isCardBusy && !daytonaBusy,
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.primary.copy(alpha = 0.14f),
                                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("fleet_attach_button_${sb.id}"),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = "Hubungkan",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.primary,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            add {
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = colors.emerald.copy(alpha = 0.14f),
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = "Terhubung",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.emerald,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                            if (onDetachSandbox != null) {
                                                add {
                                                    StudioInteractiveSurface(
                                                        onClick = onDetachSandbox,
                                                        enabled = !isCardBusy && !daytonaBusy,
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = colors.secondary,
                                                        borderColor = colors.border,
                                                        pressedScale = 0.94f,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .testTag("fleet_detach_button_${sb.id}"),
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                                        ) {
                                                            Icon(Icons.Filled.LinkOff, null, tint = colors.mutedForeground, modifier = Modifier.size(12.dp))
                                                            Text(
                                                                text = "Putuskan",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = colors.mutedForeground,
                                                                maxLines = 1,
                                                                softWrap = false,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (vmActions.isNotEmpty()) {
                                            StudioBalancedGrid(
                                                items = vmActions,
                                                columns = if (vmActions.size == 1) 1 else 2,
                                                horizontalSpacing = 6.dp,
                                                verticalSpacing = 6.dp,
                                                modifier = Modifier.weight(1f),
                                            ) { action ->
                                                action()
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

    confirmStopIdleIds?.let { ids ->
        AlertDialog(
            onDismissRequest = { confirmStopIdleIds = null },
            containerColor = colors.popover,
            title = { Text("Hentikan ${ids.size} VM Idle?", color = colors.foreground) },
            text = {
                Text(
                    text = "VM yang sedang berjalan selain VM workspace aktif (${ids.joinToString(", ")}) akan dihentikan untuk menghemat resource.",
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStopIdleIds = null
                        onStopIdleSandboxes?.invoke(ids)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.amber),
                    modifier = Modifier.testTag("fleet_confirm_stop_idle_button"),
                ) {
                    Text("Stop Semua Idle", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopIdleIds = null }) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }
}

@Composable
private fun FleetMetricPill(
    text: String,
    accent: androidx.compose.ui.graphics.Color,
    fillWidth: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
    ) {
        Box(
            modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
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
                        value = workspace.projectId ?: "-",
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
                        value = workspace.daytonaPreviewUrl ?: "Belum di-deploy",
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
