package com.adamstudio.workspace.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

@Composable
fun StudioHeader(
    zenMode: Boolean,
    showDrawerButton: Boolean,
    activeConversation: Conversation?,
    currentModelInfo: ModelInfo,
    thinkingLevel: ThinkingLevel,
    streamState: ActiveStreamState,
    contextTelemetry: ContextTelemetry,
    artifactsCount: Int,
    keyPoolSummary: KeyPoolStatusSummary?,
    activeKeyCount: Int,
    skin: ThemeSkin,
    onOpenDrawer: () -> Unit,
    onToggleZenMode: () -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onTogglePinConversation: (String) -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit,
    onStopStream: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenLatestArtifact: () -> Unit,
    onCycleSkin: () -> Unit,
    onNewChat: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
) {
    val colors = LocalStudioColors.current
    var showSessionMenu by remember { mutableStateOf(false) }
    var showContextMenu by remember { mutableStateOf(false) }
    var showHubMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember(activeConversation?.id) {
        mutableStateOf(activeConversation?.title.orEmpty())
    }

    val workspaceFilesCount = activeConversation?.workspace?.files?.size ?: 0
    val githubProject = activeConversation?.githubProject

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card.copy(alpha = 0.96f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!zenMode && showDrawerButton) {
                IconButton(
                    onClick = onOpenDrawer,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("drawer_menu_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Menu,
                        contentDescription = stringResource(R.string.action_open_drawer),
                        tint = colors.foreground,
                    )
                }
            }

            // Session Capsule Pill
            Box(modifier = Modifier.weight(1f)) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.background.copy(alpha = 0.72f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .widthIn(max = 260.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable {
                            if (activeConversation != null) showSessionMenu = true
                            else onOpenDialog(StudioDialog.ModelSelector)
                        }
                        .testTag("header_session_capsule"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (activeConversation?.pinned == true) Icons.Filled.PushPin else Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = if (activeConversation?.pinned == true) colors.amber else colors.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = activeConversation?.title ?: "Adam Studio",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (activeConversation?.builderMode == BuilderMode.EMERGENT) {
                            Text(
                                text = "IDE",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.emerald,
                                fontFamily = JetBrainsMonoFontFamily,
                                modifier = Modifier
                                    .background(colors.emerald.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }

                if (activeConversation != null) {
                    DropdownMenu(
                        expanded = showSessionMenu,
                        onDismissRequest = { showSessionMenu = false },
                        modifier = Modifier
                            .widthIn(min = 250.dp, max = 300.dp)
                            .background(colors.popover),
                    ) {
                        val totalPrompt = activeConversation.messages.sumOf { it.usage?.promptTokenCount ?: 0 }
                        val totalOut = activeConversation.messages.sumOf { it.usage?.candidatesTokenCount ?: 0 }
                        val totalCost = activeConversation.messages.sumOf {
                            ModelCatalog.estimateCostNumber(it.model ?: activeConversation.model, it.usage)
                        }
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(
                                text = activeConversation.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.foreground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.muted, RoundedCornerShape(10.dp))
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                StatMiniCol("Pesan", "${activeConversation.messages.size}")
                                StatMiniCol("Token", StudioFormatUtils.formatCompactTokens(totalPrompt + totalOut))
                                StatMiniCol("Est. Biaya", if (totalCost <= 0) "$0.00" else "$${"%.4f".format(totalCost)}")
                            }
                        }
                        HorizontalDivider(color = colors.border)
                        DropdownMenuItem(
                            text = { Text("Ubah Judul Sesi") },
                            leadingIcon = { Icon(Icons.Filled.Edit, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showSessionMenu = false
                                renameDraft = activeConversation.title
                                showRenameDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (activeConversation.pinned) "Lepas Pin" else "Sematkan Sesi") },
                            leadingIcon = { Icon(Icons.Filled.PushPin, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showSessionMenu = false
                                onTogglePinConversation(activeConversation.id)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Export Markdown (.md)") },
                            leadingIcon = { Icon(Icons.Filled.FileUpload, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showSessionMenu = false
                                onExportMarkdown()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Export JSON (.json)") },
                            leadingIcon = { Icon(Icons.Filled.Code, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showSessionMenu = false
                                onExportJson()
                            },
                        )
                    }
                }
            }

            // Streaming pill with equalizer & stop button
            if (streamState.isStreaming) {
                StreamEqualizerStopPill(
                    tps = streamState.metrics?.tokensPerSec,
                    statusText = streamState.statusText,
                    onStop = onStopStream,
                )
            }

            // Emergent IDE quick trigger pill
            if (workspaceFilesCount > 0) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.emerald.copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenWorkspace() }
                        .testTag("header_open_ide_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Code,
                            contentDescription = stringResource(R.string.action_open_ide),
                            tint = colors.emerald,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "$workspaceFilesCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = colors.emerald,
                        )
                    }
                }
            }

            // Canvas quick pill
            if (artifactsCount > 0) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.primary.copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenLatestArtifact() }
                        .testTag("header_open_canvas_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Layers,
                            contentDescription = "Open Artifact Canvas",
                            tint = colors.primary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "$artifactsCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.primary,
                        )
                    }
                }
            }

            // Context Telemetry Gauge Ring
            if (activeConversation != null) {
                Box {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = when {
                            contextTelemetry.isOverFreeTier -> colors.amber.copy(alpha = 0.14f)
                            contextTelemetry.isCompacted -> colors.emerald.copy(alpha = 0.14f)
                            else -> colors.secondary
                        },
                        modifier = Modifier
                            .height(34.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable { showContextMenu = true }
                            .testTag("header_context_ring_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            ContextGaugeRing(
                                pct = contextTelemetry.usagePct,
                                warning = contextTelemetry.isOverFreeTier,
                                compacted = contextTelemetry.isCompacted,
                            )
                            Text(
                                text = StudioFormatUtils.formatCompactTokens(contextTelemetry.tokenEstimate),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = if (contextTelemetry.isOverFreeTier) colors.amber else colors.mutedForeground,
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showContextMenu,
                        onDismissRequest = { showContextMenu = false },
                        modifier = Modifier
                            .widthIn(min = 260.dp, max = 310.dp)
                            .background(colors.popover),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Context Telemetry", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${contextTelemetry.usagePct}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.primary,
                                )
                            }
                            Text(
                                text = "${contextTelemetry.modeLabel} • ${contextTelemetry.tokenEstimate} / ${StudioFormatUtils.formatCompactTokens(contextTelemetry.contextLimit)} tok",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                            LinearProgressIndicator(
                                progress = { (contextTelemetry.usagePct / 100f).coerceIn(0.02f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50)),
                                color = when {
                                    contextTelemetry.isOverFreeTier -> colors.amber
                                    contextTelemetry.isCompacted -> colors.emerald
                                    else -> colors.primary
                                },
                                trackColor = colors.muted,
                            )
                            if (contextTelemetry.isOverFreeTier) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "Melebihi batas 250k TPM Free Tier. Aktifkan Smart Rolling atau ringkas konteks.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.amber,
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    showContextMenu = false
                                    onOpenDialog(StudioDialog.ContextManager)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Buka Context Manager")
                            }
                        }
                    }
                }
            }

            // Studio Command Hub (3-dot overflow)
            Box {
                IconButton(
                    onClick = { showHubMenu = true },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("header_studio_hub_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "Menu Studio",
                        tint = colors.foreground,
                    )
                }

                DropdownMenu(
                    expanded = showHubMenu,
                    onDismissRequest = { showHubMenu = false },
                    modifier = Modifier
                        .widthIn(min = 250.dp, max = 300.dp)
                        .background(colors.popover),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text(
                            text = currentModelInfo.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.foreground,
                        )
                        val readyText = when {
                            keyPoolSummary != null && keyPoolSummary.total > 0 ->
                                "${keyPoolSummary.ready}/${keyPoolSummary.total} Keys Ready"
                            activeKeyCount > 0 -> "$activeKeyCount Key Tersedia"
                            else -> "API Key Belum Diisi"
                        }
                        Text(
                            text = "$readyText • Think: ${thinkingLevel.id}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                            fontFamily = JetBrainsMonoFontFamily,
                        )
                    }
                    HorizontalDivider(color = colors.border)
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_new_chat)) },
                        leadingIcon = { Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onNewChat() },
                    )
                    DropdownMenuItem(
                        text = { Text("Pilih Model AI") },
                        leadingIcon = { Icon(Icons.Filled.Memory, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.ModelSelector) },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(if (githubProject != null) "GitHub: ${githubProject.repo}" else "Hubungkan GitHub")
                        },
                        leadingIcon = { Icon(Icons.Filled.Source, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.GitHubConnector) },
                    )
                    DropdownMenuItem(
                        text = { Text("Impor Chat (.json / .md)") },
                        leadingIcon = { Icon(Icons.Filled.FileUpload, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.ImportChat) },
                    )
                    if (activeConversation != null) {
                        DropdownMenuItem(
                            text = { Text("Context Window Manager") },
                            leadingIcon = { Icon(Icons.Filled.Terminal, null, modifier = Modifier.size(18.dp)) },
                            onClick = { showHubMenu = false; onOpenDialog(StudioDialog.ContextManager) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Pesan Ditandai (Bookmarks)") },
                        leadingIcon = { Icon(Icons.Filled.Bookmark, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.Bookmarks) },
                    )
                    DropdownMenuItem(
                        text = { Text("Command Palette") },
                        leadingIcon = { Icon(Icons.Filled.Search, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.CommandPalette) },
                    )
                    DropdownMenuItem(
                        text = { Text("Tema: ${skin.label}") },
                        leadingIcon = { Icon(Icons.Filled.Palette, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onCycleSkin() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (zenMode) "Keluar Zen Focus" else "Zen Focus Mode") },
                        leadingIcon = {
                            Icon(
                                if (zenMode) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = { showHubMenu = false; onToggleZenMode() },
                    )
                    DropdownMenuItem(
                        text = { Text("Tips & Pintasan") },
                        leadingIcon = { Icon(Icons.Filled.Keyboard, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.Shortcuts) },
                    )
                    HorizontalDivider(color = colors.border)
                    DropdownMenuItem(
                        text = { Text("Pengaturan & API Keys") },
                        leadingIcon = { Icon(Icons.Filled.Settings, null, modifier = Modifier.size(18.dp)) },
                        onClick = { showHubMenu = false; onOpenDialog(StudioDialog.Settings()) },
                    )
                }
            }
        }

        if (streamState.isStreaming) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = colors.primary,
                trackColor = colors.border,
            )
        } else {
            HorizontalDivider(color = colors.border.copy(alpha = 0.7f), thickness = 1.dp)
        }
    }

    if (showRenameDialog && activeConversation != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = colors.card,
            title = { Text("Ubah Judul Sesi") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Judul") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameConversation(activeConversation.id, renameDraft)
                        showRenameDialog = false
                    },
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Batal") }
            },
        )
    }
}

@Composable
private fun StatMiniCol(label: String, value: String) {
    val colors = LocalStudioColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
        Text(value, style = MaterialTheme.typography.labelMedium, fontFamily = JetBrainsMonoFontFamily, color = colors.foreground)
    }
}

@Composable
private fun ContextGaugeRing(pct: Int, warning: Boolean, compacted: Boolean) {
    val colors = LocalStudioColors.current
    val strokeColor = when {
        warning -> colors.amber
        compacted -> colors.emerald
        else -> colors.primary
    }
    val sweep = ((pct.coerceIn(5, 100)) / 100f) * 360f
    Canvas(modifier = Modifier.size(16.dp)) {
        drawArc(
            color = strokeColor.copy(alpha = 0.22f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
        )
        drawArc(
            color = strokeColor,
            startAngle = -90f,
            sweepAngle = sweep,
            useCenter = false,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun StreamEqualizerStopPill(
    tps: Double?,
    statusText: String,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val inf = rememberInfiniteTransition(label = "eq")
    val h1 by inf.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b1")
    val h2 by inf.animateFloat(0.95f, 0.3f, infiniteRepeatable(tween(510), RepeatMode.Reverse), label = "b2")
    val h3 by inf.animateFloat(0.45f, 0.9f, infiniteRepeatable(tween(370), RepeatMode.Reverse), label = "b3")

    Surface(
        shape = RoundedCornerShape(50),
        color = colors.primary.copy(alpha = 0.12f),
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.primary.copy(alpha = 0.38f)),
        modifier = Modifier
            .height(34.dp)
            .clickable { onStop() }
            .testTag("header_stop_stream_button"),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.height(12.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(h1, h2, h3).forEach { frac ->
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height((12 * frac).dp)
                            .background(colors.primary, CircleShape),
                    )
                }
            }
            if (tps != null && tps > 0.0 && statusText.isBlank()) {
                Text(
                    text = "${tps.toInt()}/s",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.primary,
                )
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(colors.destructive.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = stringResource(R.string.action_stop),
                    tint = colors.destructive,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}
