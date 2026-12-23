package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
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
    val totalAutoAllowedCount = remember(connectors) {
        connectors.sumOf { cfg ->
            if (!cfg.confirmWriteActions) 0 else cfg.discoveredTools.count {
                !isMcpToolLikelyReadOnly(it) && it.name in cfg.alwaysAllowedTools
            }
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
        maxWidth = 600.dp,
        maxHeight = 760.dp,
        accentColor = accent,
    ) {
        ConnectorsResponsiveHeader(
            isEditing = editingDraft != null,
            isEditingExisting = editingIsExisting,
            accent = accent,
            onBackFromEditor = { editingDraft = null },
            onDismiss = onDismiss,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                    ConnectorsOverviewStatsBar(
                        activeCount = activeCount,
                        totalCount = connectors.size,
                        activeToolCount = activeToolCount,
                        autoAllowedCount = totalAutoAllowedCount,
                    )

                    ConnectorsQuickAddBar(
                        onAddComposio = { openPresetEditor(McpConnectorPresets.PRESET_COMPOSIO) },
                        onAddZapier = { openPresetEditor(McpConnectorPresets.PRESET_ZAPIER) },
                        onAddCustom = { openPresetEditor(McpConnectorPresets.PRESET_CUSTOM) },
                    )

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
private fun ConnectorsResponsiveHeader(
    isEditing: Boolean,
    isEditingExisting: Boolean,
    accent: Color,
    onBackFromEditor: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (isEditing) {
            IconButton(
                onClick = onBackFromEditor,
                modifier = Modifier
                    .background(colors.secondary, CircleShape)
                    .border(1.dp, colors.border, CircleShape)
                    .testTag("connectors_header_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali ke daftar konektor",
                    tint = colors.foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(
                        Brush.linearGradient(
                            listOf(accent.copy(alpha = 0.24f), colors.primary.copy(alpha = 0.1f)),
                        ),
                        RoundedCornerShape(14.dp),
                    )
                    .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Hub,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = if (isEditing) {
                        if (isEditingExisting) "Edit Konektor MCP" else "Tambah Konektor MCP"
                    } else {
                        "Connectors (MCP)"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.14f),
                    border = BorderStroke(0.8.dp, accent.copy(alpha = 0.36f)),
                ) {
                    Text(
                        text = "HTTP",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = if (isEditing) {
                    "Streamable HTTP endpoint & autentikasi AES-256 lokal."
                } else {
                    "Hubungkan Composio, Zapier, atau server Remote MCP lainnya."
                },
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = colors.mutedForeground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("connectors_close_button"),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(colors.secondary, CircleShape)
                    .border(1.dp, colors.border, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Tutup",
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ConnectorsOverviewStatsBar(
    activeCount: Int,
    totalCount: Int,
    activeToolCount: Int,
    autoAllowedCount: Int,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ConnectorMetricTile(
            label = "Aktif",
            value = "$activeCount/$totalCount",
            tint = if (activeCount > 0) colors.emerald else colors.mutedForeground,
            showPulse = activeCount > 0,
            modifier = Modifier.weight(1f),
        )
        ConnectorMetricTile(
            label = "Tools",
            value = activeToolCount.toString(),
            tint = if (activeToolCount > 0) colors.primary else colors.mutedForeground,
            showPulse = false,
            modifier = Modifier.weight(1f),
        )
        ConnectorMetricTile(
            label = "Auto-Izin",
            value = autoAllowedCount.toString(),
            tint = if (autoAllowedCount > 0) colors.amber else colors.mutedForeground,
            showPulse = false,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ConnectorMetricTile(
    label: String,
    value: String,
    tint: Color,
    showPulse: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.background.copy(alpha = if (colors.isDark) 0.56f else 0.92f),
        border = BorderStroke(1.dp, if (showPulse) tint.copy(alpha = 0.34f) else colors.border.copy(alpha = 0.8f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (showPulse) {
                    PulsingStatusDot(color = tint, active = true, size = 6.dp)
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.5.sp,
                    color = colors.mutedForeground,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = value,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun ConnectorsQuickAddBar(
    onAddComposio: () -> Unit,
    onAddZapier: () -> Unit,
    onAddCustom: () -> Unit,
) {
    val colors = LocalStudioColors.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val isCompact = maxWidth < 340.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isCompact) {
                StudioPrimaryButton(
                    text = "Composio",
                    icon = Icons.Filled.Add,
                    accent = colors.emerald,
                    onClick = onAddComposio,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("connectors_add_composio"),
                )
                StudioSecondaryButton(
                    text = "Custom MCP",
                    icon = Icons.Filled.Add,
                    onClick = onAddCustom,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("connectors_add_custom"),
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
                        onClick = onAddComposio,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("connectors_add_composio"),
                    )
                    StudioSecondaryButton(
                        text = "Custom MCP",
                        icon = Icons.Filled.Add,
                        onClick = onAddCustom,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("connectors_add_custom"),
                    )
                }
            }
            StudioInteractiveSurface(
                onClick = onAddZapier,
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                borderColor = colors.border,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("connectors_add_zapier"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        tint = colors.amber,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Preset Zapier MCP",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                        maxLines = 1,
                        softWrap = false,
                    )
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
    StudioSectionSurface(modifier = Modifier.fillMaxWidth(), accent = colors.emerald) {
        Column(
            modifier = Modifier.padding(2.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(colors.emerald.copy(alpha = 0.24f), colors.primary.copy(alpha = 0.12f)),
                            ),
                            RoundedCornerShape(15.dp),
                        )
                        .border(1.dp, colors.emerald.copy(alpha = 0.45f), RoundedCornerShape(15.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Extension,
                        contentDescription = null,
                        tint = colors.emerald,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Composio MCP (Direkomendasikan)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                    )
                    Text(
                        text = "Satu koneksi untuk Gmail, Google Sheets, YouTube, Canva, Notion, dan ribuan aplikasi lain.",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 17.sp,
                        color = colors.mutedForeground,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.background.copy(alpha = if (colors.isDark) 0.6f else 0.92f),
                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "MULAI CEPAT (~3 MENIT)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = colors.emerald,
                    )
                    OnboardingStepRow("1", "Login ke app.composio.dev & hubungkan akun Gmail, Sheets, YouTube, atau Canva.")
                    OnboardingStepRow("2", "Salin Composio API Key (atau consumer key ck_...).")
                    OnboardingStepRow("3", "Klik Hubungkan Composio, tempel key, lalu Tes & Simpan.")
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

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stacked = maxWidth < 310.dp
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudioSecondaryButton(
                            text = "Zapier MCP",
                            icon = Icons.Filled.Bolt,
                            onClick = onAddZapier,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("connectors_add_zapier"),
                        )
                        StudioSecondaryButton(
                            text = "Custom MCP",
                            icon = Icons.Filled.Add,
                            onClick = onAddCustom,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("connectors_add_custom"),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioSecondaryButton(
                            text = "Zapier MCP",
                            icon = Icons.Filled.Bolt,
                            onClick = onAddZapier,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("connectors_add_zapier"),
                        )
                        StudioSecondaryButton(
                            text = "Custom MCP",
                            icon = Icons.Filled.Add,
                            onClick = onAddCustom,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("connectors_add_custom"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingStepRow(stepNumber: String, text: String) {
    val colors = LocalStudioColors.current
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .background(colors.emerald.copy(alpha = 0.16f), CircleShape)
                .border(1.dp, colors.emerald.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stepNumber,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = colors.emerald,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 17.sp,
            color = colors.foreground.copy(alpha = 0.88f),
            modifier = Modifier.weight(1f),
        )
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
    var confirmDelete by remember(connector.id) { mutableStateOf(false) }

    val statusColor = when {
        !connector.enabled -> colors.mutedForeground
        !connector.lastError.isNullOrBlank() -> colors.destructive
        connector.lastConnectedAt != null -> colors.emerald
        else -> colors.amber
    }
    val enabledToolsCount = remember(connector.discoveredTools, connector.maxExposedTools) {
        connector.discoveredTools.count { it.enabled }.coerceAtMost(connector.maxExposedTools)
    }
    val autoCount = remember(connector.discoveredTools, connector.alwaysAllowedTools) {
        connector.discoveredTools.count { !isMcpToolLikelyReadOnly(it) && it.name in connector.alwaysAllowedTools }
    }
    val readCount = remember(connector.discoveredTools) {
        connector.discoveredTools.count { isMcpToolLikelyReadOnly(it) }
    }
    val actionCount = remember(connector.discoveredTools, connector.alwaysAllowedTools) {
        connector.discoveredTools.count { !isMcpToolLikelyReadOnly(it) && it.name !in connector.alwaysAllowedTools }
    }
    val isLiveHealthy = connector.enabled && connector.lastConnectedAt != null && connector.lastError.isNullOrBlank()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.88f else 1f),
        border = BorderStroke(
            width = 1.dp,
            color = when {
                !connector.enabled -> colors.border.copy(alpha = 0.65f)
                !connector.lastError.isNullOrBlank() -> colors.destructive.copy(alpha = 0.45f)
                isLiveHealthy -> colors.emerald.copy(alpha = 0.3f)
                else -> colors.border
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            // Card Identity Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(statusColor.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .border(1.dp, statusColor.copy(alpha = 0.36f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when (connector.presetId) {
                            McpConnectorPresets.PRESET_ZAPIER -> Icons.Filled.Bolt
                            McpConnectorPresets.PRESET_COMPOSIO -> Icons.Filled.Hub
                            else -> Icons.Filled.Extension
                        },
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(19.dp),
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
                        PulsingStatusDot(
                            color = statusColor,
                            active = isLiveHealthy,
                            size = 7.dp,
                        )
                        Text(
                            text = connector.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (connector.enabled) colors.foreground else colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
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

            // Balanced Badge Grid (equal widths, zero orphans, single-line text)
            val cardBadges = buildList {
                add(
                    ConnectorBadgeSpec(
                        text = when {
                            !connector.enabled -> "Nonaktif"
                            !connector.lastError.isNullOrBlank() -> "Error"
                            connector.lastConnectedAt != null -> "$enabledToolsCount/${connector.discoveredTools.size} tools"
                            else -> "Belum dites"
                        },
                        tint = statusColor,
                        bold = true,
                    ),
                )
                if (connector.apiKey.isNotBlank()) {
                    add(
                        ConnectorBadgeSpec(
                            text = "AES-256",
                            tint = colors.mutedForeground,
                            icon = Icons.Filled.Lock,
                        ),
                    )
                }
                if (connector.confirmWriteActions) {
                    add(
                        ConnectorBadgeSpec(
                            text = "Izin tulis",
                            tint = colors.amber,
                            icon = Icons.Filled.Security,
                        ),
                    )
                    if (autoCount > 0) {
                        add(
                            ConnectorBadgeSpec(
                                text = "$autoCount auto-izin",
                                tint = colors.primary,
                                icon = Icons.Filled.VerifiedUser,
                            ),
                        )
                    }
                }
                connector.lastProtocolVersion.takeIf { it.isNotBlank() }?.let { ver ->
                    add(
                        ConnectorBadgeSpec(
                            text = "MCP $ver",
                            tint = colors.mutedForeground,
                            monospace = true,
                        ),
                    )
                }
            }
            val badgeColumns = when (cardBadges.size) {
                1 -> 1
                2, 4 -> 2
                else -> 3
            }
            StudioBalancedGrid(
                items = cardBadges,
                columns = badgeColumns,
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) { badge ->
                ConnectorStatusBadge(
                    text = badge.text,
                    tint = badge.tint,
                    icon = badge.icon,
                    bold = badge.bold,
                    monospace = badge.monospace,
                    fillWidth = true,
                )
            }

            // Error Callout Banner
            connector.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.34f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = colors.destructive,
                            modifier = Modifier.size(16.dp).padding(top = 1.dp),
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = colors.destructive,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Card Footer Action Bar
            HorizontalDivider(color = colors.border.copy(alpha = 0.45f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioInteractiveSurface(
                    onClick = { expanded = !expanded },
                    shape = RoundedCornerShape(10.dp),
                    color = if (expanded) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = if (colors.isDark) 0.55f else 0.9f),
                    borderColor = if (expanded) colors.primary.copy(alpha = 0.45f) else colors.border,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 48.dp)
                        .testTag("connector_expand_tools_${connector.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (connector.discoveredTools.isEmpty()) "Belum ada tools" else "Daftar Tools (${connector.discoveredTools.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (expanded) colors.primary else colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (expanded) "Tutup daftar tools" else "Buka daftar tools",
                            tint = if (expanded) colors.primary else colors.mutedForeground,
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
                                modifier = Modifier.size(19.dp),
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
                        onClick = { confirmDelete = !confirmDelete },
                        modifier = Modifier.testTag("connector_delete_${connector.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Hapus konektor",
                            tint = colors.destructive,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            // Inline Delete Confirmation Guard
            AnimatedVisibility(
                visible = confirmDelete,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Hapus \"${connector.name}\" beserta API key terenkripsinya?",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StudioSecondaryButton(
                                text = "Batal",
                                onClick = { confirmDelete = false },
                                modifier = Modifier.weight(1f),
                            )
                            StudioPrimaryButton(
                                text = "Hapus",
                                icon = Icons.Filled.DeleteOutline,
                                accent = colors.destructive,
                                contentColor = Color.White,
                                onClick = {
                                    confirmDelete = false
                                    onDelete()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("connector_confirm_delete_${connector.id}"),
                            )
                        }
                    }
                }
            }

            // Expandable Tool Management Drawer
            AnimatedVisibility(
                visible = expanded && connector.discoveredTools.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f))

                    if (showFilterControls) {
                        StudioInputField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            inputTestTag = "connector_tool_search_input_${connector.id}",
                            label = "Cari tool",
                            placeholder = "Misal: gmail, sheet, send…",
                            leadingIcon = Icons.Filled.Search,
                            singleLine = true,
                            showClearButton = true,
                            accent = colors.primary,
                            modifier = Modifier.testTag("connector_tool_search_${connector.id}"),
                        )
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val filterCols = if (maxWidth < 310.dp) 2 else 4
                            StudioBalancedGrid(
                                items = ConnectorToolFilter.entries,
                                columns = filterCols,
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 6.dp,
                            ) { filter ->
                                val selected = activeFilter == filter
                                val chipColor = when (filter) {
                                    ConnectorToolFilter.ALL -> colors.primary
                                    ConnectorToolFilter.READ -> colors.emerald
                                    ConnectorToolFilter.ACTION -> colors.amber
                                    ConnectorToolFilter.AUTO -> colors.primary
                                }
                                val bucketCount = when (filter) {
                                    ConnectorToolFilter.ALL -> connector.discoveredTools.size
                                    ConnectorToolFilter.READ -> readCount
                                    ConnectorToolFilter.ACTION -> actionCount
                                    ConnectorToolFilter.AUTO -> autoCount
                                }
                                StudioInteractiveSurface(
                                    onClick = { activeFilter = filter },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (selected) chipColor.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.7f),
                                    borderColor = if (selected) chipColor.copy(alpha = 0.58f) else colors.border,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("connector_filter_${connector.id}_${filter.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Text(
                                            text = filter.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) chipColor else colors.foreground,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = bucketCount.toString(),
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            color = if (selected) chipColor else colors.mutedForeground,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (filteredTools.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.background.copy(alpha = 0.5f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SearchOff,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Tidak ada tool yang cocok dengan filter.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.mutedForeground,
                                )
                            }
                        }
                    } else {
                        filteredTools.forEach { tool ->
                            val isRead = isMcpToolLikelyReadOnly(tool)
                            val isAutoTrusted = !isRead && tool.name in connector.alwaysAllowedTools
                            val (serviceLabel, actionLabel) = remember(tool.name) { formatMcpToolDisplayTitle(tool.name) }
                            val badgeColor = when {
                                isRead -> colors.emerald
                                isAutoTrusted -> colors.primary
                                else -> colors.amber
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.background.copy(alpha = if (colors.isDark) 0.5f else 0.85f),
                                border = BorderStroke(1.dp, if (tool.enabled) badgeColor.copy(alpha = 0.22f) else colors.border.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 11.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "$serviceLabel · $actionLabel",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (tool.enabled) colors.foreground else colors.mutedForeground,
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
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = badgeColor,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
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
                                        if (tool.description.isNotBlank()) {
                                            Text(
                                                text = tool.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontSize = 11.sp,
                                                lineHeight = 14.5.sp,
                                                color = colors.mutedForeground.copy(alpha = 0.85f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (!isRead && connector.confirmWriteActions) {
                                            Spacer(Modifier.height(2.dp))
                                            StudioInteractiveSurface(
                                                onClick = { onToggleToolAlwaysAllowed(tool.name, !isAutoTrusted) },
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (isAutoTrusted) colors.primary.copy(alpha = 0.14f) else colors.cardElevated,
                                                borderColor = if (isAutoTrusted) colors.primary.copy(alpha = 0.45f) else colors.border,
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("connector_trust_${tool.name}"),
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (isAutoTrusted) Icons.Filled.VerifiedUser else Icons.Filled.Security,
                                                        contentDescription = null,
                                                        tint = if (isAutoTrusted) colors.primary else colors.amber,
                                                        modifier = Modifier.size(12.dp),
                                                    )
                                                    Text(
                                                        text = if (isAutoTrusted) "Auto-izin · ketuk utk tanya" else "Tanya dulu · ketuk utk auto",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = if (isAutoTrusted) colors.primary else colors.foreground,
                                                        maxLines = 1,
                                                        softWrap = false,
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
    }
}

private data class ConnectorBadgeSpec(
    val text: String,
    val tint: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val bold: Boolean = false,
    val monospace: Boolean = false,
)

@Composable
private fun ConnectorStatusBadge(
    text: String,
    tint: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    bold: Boolean = false,
    monospace: Boolean = false,
    fillWidth: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.13f),
        border = BorderStroke(0.7.dp, tint.copy(alpha = 0.28f)),
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
    ) {
        Row(
            modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = if (monospace) JetBrainsMonoFontFamily else MaterialTheme.typography.labelSmall.fontFamily,
                fontSize = if (monospace) 10.sp else 10.5.sp,
                fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
