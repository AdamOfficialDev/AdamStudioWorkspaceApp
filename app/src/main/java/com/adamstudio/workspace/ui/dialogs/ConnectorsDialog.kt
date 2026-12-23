package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorPresets
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.extractMcpDisplayHost
import com.adamstudio.workspace.data.model.formatMcpToolDisplayTitle
import com.adamstudio.workspace.data.model.isMcpToolLikelyReadOnly
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun ConnectorsDialog(
    connectors: List<McpConnectorConfig>,
    testingConnectorId: String?,
    onSaveConnector: (McpConnectorConfig, onSaved: () -> Unit) -> Unit,
    onDeleteConnector: (String) -> Unit,
    onToggleConnector: (String, Boolean) -> Unit,
    onToggleTool: (String, String, Boolean) -> Unit,
    onToggleToolAlwaysAllowed: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onRefreshTools: (String) -> Unit,
    onTestAndDiscover: suspend (McpConnectorConfig, Boolean) -> McpConnectorTestResult,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var editingDraft by remember { mutableStateOf<McpConnectorConfig?>(null) }
    var editingIsExisting by remember { mutableStateOf(false) }

    val activeCount = remember(connectors) { connectors.count { it.enabled } }
    val activeToolCount = remember(connectors) {
        connectors.filter { it.enabled }.sumOf { cfg ->
            cfg.discoveredTools.count { it.enabled }.coerceAtMost(cfg.maxExposedTools)
        }
    }
    val accent = if (activeCount > 0) colors.emerald else colors.primary

    fun openPresetEditor(presetId: String) {
        val preset = McpConnectorPresets.byId(presetId)
        editingIsExisting = false
        editingDraft = McpConnectorConfig(
            id = StudioFormatUtils.generateId(),
            name = preset.label,
            url = preset.defaultUrl,
            presetId = preset.id,
            authHeaderType = preset.defaultAuthType,
            enabled = true,
            confirmWriteActions = true,
        )
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 580.dp,
        maxHeight = 720.dp,
        accentColor = accent,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Hub,
            title = if (editingDraft != null) {
                if (editingIsExisting) "Edit Konektor MCP" else "Tambah Konektor MCP"
            } else {
                "Connectors (MCP)"
            },
            subtitle = if (editingDraft != null) {
                "Konfigurasi endpoint Remote MCP Streamable HTTP & autentikasi terenkripsi."
            } else {
                "Hubungkan Composio (Gmail, Sheets, YouTube, Canva) atau server MCP lainnya."
            },
            badgeText = if (editingDraft == null && connectors.isNotEmpty()) {
                "$activeCount aktif · $activeToolCount tools"
            } else {
                "MCP"
            },
            accent = accent,
            onDismiss = onDismiss,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val activeDraft = editingDraft
            if (activeDraft != null) {
                ConnectorEditorSection(
                    initialDraft = activeDraft,
                    isEditingExisting = editingIsExisting,
                    isTesting = testingConnectorId != null,
                    onTestAndDiscover = { draft -> onTestAndDiscover(draft, editingIsExisting) },
                    onSave = { savedDraft ->
                        onSaveConnector(savedDraft) {
                            editingDraft = null
                        }
                    },
                    onCancel = { editingDraft = null },
                )
            } else {
                if (connectors.isEmpty()) {
                    ConnectorsEmptyOnboarding(
                        onConnectComposio = { openPresetEditor(McpConnectorPresets.PRESET_COMPOSIO) },
                        onAddZapier = { openPresetEditor(McpConnectorPresets.PRESET_ZAPIER) },
                        onAddCustom = { openPresetEditor(McpConnectorPresets.PRESET_CUSTOM) },
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioPrimaryButton(
                            text = "Composio",
                            icon = Icons.Filled.Add,
                            accent = colors.emerald,
                            onClick = { openPresetEditor(McpConnectorPresets.PRESET_COMPOSIO) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("connectors_add_composio"),
                        )
                        StudioSecondaryButton(
                            text = "Custom MCP",
                            icon = Icons.Filled.Add,
                            onClick = { openPresetEditor(McpConnectorPresets.PRESET_CUSTOM) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("connectors_add_custom"),
                        )
                    }

                    connectors.forEach { cfg ->
                        ConnectorCardItem(
                            connector = cfg,
                            isTesting = testingConnectorId == cfg.id,
                            onToggleEnabled = { onToggleConnector(cfg.id, it) },
                            onToggleTool = { toolName, enabled -> onToggleTool(cfg.id, toolName, enabled) },
                            onToggleToolAlwaysAllowed = { toolName, allow -> onToggleToolAlwaysAllowed(cfg.id, toolName, allow) },
                            onRefresh = { onRefreshTools(cfg.id) },
                            onEdit = {
                                editingIsExisting = true
                                editingDraft = cfg
                            },
                            onDelete = { onDeleteConnector(cfg.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectorsEmptyOnboarding(
    onConnectComposio: () -> Unit,
    onAddZapier: () -> Unit,
    onAddCustom: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(colors.emerald.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                        .border(1.dp, colors.emerald.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Extension,
                        contentDescription = null,
                        tint = colors.emerald,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Composio MCP (Direkomendasikan)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                    )
                    Text(
                        text = "Satu koneksi untuk Gmail, Google Sheets, YouTube, Canva, Notion, dan ribuan aplikasi lain.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.background.copy(alpha = if (colors.isDark) 0.65f else 0.9f),
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Cara cepat (~3 menit):",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                    )
                    Text(
                        text = "1. Login ke app.composio.dev & hubungkan akun Gmail / Sheets / YouTube / Canva.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                    Text(
                        text = "2. Salin Composio API Key (atau consumer key ck_...).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                    Text(
                        text = "3. Klik Hubungkan Composio di bawah, tempel key, lalu Tes & Simpan.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            StudioPrimaryButton(
                text = "Hubungkan Composio",
                icon = Icons.Filled.Hub,
                accent = colors.emerald,
                onClick = onConnectComposio,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("connectors_add_composio"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioSecondaryButton(
                    text = "Zapier MCP",
                    onClick = onAddZapier,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("connectors_add_zapier"),
                )
                StudioSecondaryButton(
                    text = "Custom MCP",
                    onClick = onAddCustom,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("connectors_add_custom"),
                )
            }
        }
    }
}

private enum class ConnectorToolFilter(val id: String, val label: String) {
    ALL("all", "Semua"),
    READ("read", "READ"),
    ACTION("action", "ACTION"),
    AUTO("auto", "AUTO"),
}

@Composable
private fun ConnectorCardItem(
    connector: McpConnectorConfig,
    isTesting: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleTool: (String, Boolean) -> Unit,
    onToggleToolAlwaysAllowed: (String, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var expanded by remember(connector.id) { mutableStateOf(false) }
    var searchQuery by remember(connector.id) { mutableStateOf("") }
    var activeFilter by remember(connector.id) { mutableStateOf(ConnectorToolFilter.ALL) }

    val statusColor = when {
        !connector.enabled -> colors.mutedForeground
        !connector.lastError.isNullOrBlank() -> colors.destructive
        connector.lastConnectedAt != null -> colors.emerald
        else -> colors.amber
    }
    val enabledToolsCount = remember(connector.discoveredTools, connector.maxExposedTools) {
        connector.discoveredTools.count { it.enabled }.coerceAtMost(connector.maxExposedTools)
    }

    StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PulsingStatusDot(
                    color = statusColor,
                    active = connector.enabled && connector.lastConnectedAt != null && connector.lastError.isNullOrBlank(),
                    size = 9.dp,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = connector.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = extractMcpDisplayHost(connector.url),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = connector.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.background,
                        checkedTrackColor = colors.emerald,
                    ),
                    modifier = Modifier.testTag("connector_toggle_${connector.id}"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColor.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = when {
                            !connector.enabled -> "Nonaktif"
                            !connector.lastError.isNullOrBlank() -> "Error"
                            connector.lastConnectedAt != null -> "$enabledToolsCount/${connector.discoveredTools.size} tools"
                            else -> "Belum dites"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }

                if (connector.confirmWriteActions) {
                    val autoCount = remember(connector.discoveredTools, connector.alwaysAllowedTools) {
                        connector.discoveredTools.count { !isMcpToolLikelyReadOnly(it) && it.name in connector.alwaysAllowedTools }
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.amber.copy(alpha = 0.12f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = colors.amber,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "Konfirmasi tulis",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.amber,
                            )
                        }
                    }
                    if (autoCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.primary.copy(alpha = 0.12f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VerifiedUser,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = "$autoCount auto-izin",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }
            }

            connector.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.destructive,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioInteractiveSurface(
                    onClick = { expanded = !expanded },
                    shape = RoundedCornerShape(10.dp),
                    color = colors.background.copy(alpha = if (colors.isDark) 0.5f else 0.85f),
                    borderColor = colors.border,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("connector_expand_tools_${connector.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (connector.discoveredTools.isEmpty()) "Belum ada tools" else "Daftar Tools (${connector.discoveredTools.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (expanded) "Tutup daftar tools" else "Buka daftar tools",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !isTesting,
                        modifier = Modifier.testTag("connector_refresh_${connector.id}"),
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primary)
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Segarkan daftar tool",
                                tint = colors.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("connector_edit_${connector.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Edit konektor",
                            tint = colors.foreground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("connector_delete_${connector.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Hapus konektor",
                            tint = colors.destructive,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded && connector.discoveredTools.isNotEmpty()) {
                val showFilterControls = connector.discoveredTools.size > 6
                val filteredTools = remember(
                    connector.discoveredTools,
                    connector.alwaysAllowedTools,
                    searchQuery,
                    activeFilter,
                    showFilterControls,
                ) {
                    val q = if (showFilterControls) searchQuery.trim().lowercase() else ""
                    connector.discoveredTools.filter { tool ->
                        val isRead = isMcpToolLikelyReadOnly(tool)
                        val isAuto = !isRead && tool.name in connector.alwaysAllowedTools
                        val matchesFilter = !showFilterControls || when (activeFilter) {
                            ConnectorToolFilter.ALL -> true
                            ConnectorToolFilter.READ -> isRead
                            ConnectorToolFilter.ACTION -> !isRead && !isAuto
                            ConnectorToolFilter.AUTO -> isAuto
                        }
                        if (!matchesFilter) return@filter false
                        if (q.isBlank()) return@filter true
                        val (svc, act) = formatMcpToolDisplayTitle(tool.name)
                        tool.name.lowercase().contains(q) ||
                            tool.description.lowercase().contains(q) ||
                            "$svc $act".lowercase().contains(q)
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                    if (showFilterControls) {
                        StudioInputField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            inputTestTag = "connector_tool_search_input_${connector.id}",
                            label = "Cari tool",
                            placeholder = "Misal: gmail, sheet, send…",
                            leadingIcon = Icons.Filled.Search,
                            singleLine = true,
                            accent = colors.primary,
                            modifier = Modifier.testTag("connector_tool_search_${connector.id}"),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ConnectorToolFilter.entries.forEach { filter ->
                                val selected = activeFilter == filter
                                val chipColor = when (filter) {
                                    ConnectorToolFilter.ALL -> colors.primary
                                    ConnectorToolFilter.READ -> colors.emerald
                                    ConnectorToolFilter.ACTION -> colors.amber
                                    ConnectorToolFilter.AUTO -> colors.primary
                                }
                                StudioInteractiveSurface(
                                    onClick = { activeFilter = filter },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) chipColor.copy(alpha = 0.16f) else colors.background,
                                    borderColor = if (selected) chipColor.copy(alpha = 0.55f) else colors.border,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("connector_filter_${connector.id}_${filter.id}"),
                                ) {
                                    Text(
                                        text = filter.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) chipColor else colors.foreground,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (filteredTools.isEmpty()) {
                        Text(
                            text = "Tidak ada tool yang cocok dengan filter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    filteredTools.forEach { tool ->
                        val isRead = isMcpToolLikelyReadOnly(tool)
                        val isAutoTrusted = !isRead && tool.name in connector.alwaysAllowedTools
                        val (serviceLabel, actionLabel) = remember(tool.name) { formatMcpToolDisplayTitle(tool.name) }
                        val badgeColor = when {
                            isRead -> colors.emerald
                            isAutoTrusted -> colors.primary
                            else -> colors.amber
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.background.copy(alpha = if (colors.isDark) 0.45f else 0.75f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "$serviceLabel · $actionLabel",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = badgeColor.copy(alpha = 0.14f),
                                    ) {
                                        Text(
                                            text = when {
                                                isRead -> "READ"
                                                isAutoTrusted -> "AUTO"
                                                else -> "ACTION"
                                            },
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeColor,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = tool.name,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!isRead && connector.confirmWriteActions) {
                                    StudioInteractiveSurface(
                                        onClick = { onToggleToolAlwaysAllowed(tool.name, !isAutoTrusted) },
                                        shape = RoundedCornerShape(7.dp),
                                        color = if (isAutoTrusted) colors.primary.copy(alpha = 0.13f) else colors.cardElevated,
                                        borderColor = if (isAutoTrusted) colors.primary.copy(alpha = 0.45f) else colors.border,
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("connector_trust_${tool.name}"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (isAutoTrusted) Icons.Filled.VerifiedUser else Icons.Filled.Security,
                                                contentDescription = null,
                                                tint = if (isAutoTrusted) colors.primary else colors.amber,
                                                modifier = Modifier.size(12.dp),
                                            )
                                            Text(
                                                text = if (isAutoTrusted) "Auto-izin (ketuk utk tanya)" else "Tanya dulu (ketuk utk auto)",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (isAutoTrusted) colors.primary else colors.foreground,
                                            )
                                        }
                                    }
                                }
                            }
                            Switch(
                                checked = tool.enabled,
                                onCheckedChange = { onToggleTool(tool.name, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.background,
                                    checkedTrackColor = colors.primary,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
