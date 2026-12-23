package com.adamstudio.workspace.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun ArtifactConsolePane(
    activeArtifact: ArtifactItem,
    consoleLogs: SnapshotStateList<ArtifactConsoleEntry>,
    consoleFilter: ConsoleFilter,
    onConsoleFilterChange: (ConsoleFilter) -> Unit,
    copiedLogs: Boolean,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val filteredLogs = remember(consoleLogs.toList(), consoleFilter) {
        val key = consoleFilter.levelKey
        if (key == null) consoleLogs.toList() else consoleLogs.filter { it.level == key }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StudioBalancedGrid(
                items = ConsoleFilter.entries,
                columns = 4,
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) { cf ->
                val selected = consoleFilter == cf
                val chipTint = when (cf) {
                    ConsoleFilter.ERROR -> colors.destructive
                    ConsoleFilter.WARN -> colors.amber
                    ConsoleFilter.LOG -> colors.emerald
                    ConsoleFilter.ALL -> colors.primary
                }
                val count = if (cf.levelKey == null) consoleLogs.size else consoleLogs.count { it.level == cf.levelKey }
                StudioInteractiveSurface(
                    onClick = { onConsoleFilterChange(cf) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) chipTint.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = if (selected) chipTint.copy(alpha = 0.5f) else colors.border,
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("artifact_console_filter_${cf.name.lowercase()}"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (count > 0) "${cf.label} ($count)" else cf.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) chipTint else colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (consoleLogs.isEmpty()) "0 log" else "${filteredLogs.size}/${consoleLogs.size} log ditampilkan",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground,
                    maxLines = 1,
                    softWrap = false,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (consoleLogs.isNotEmpty()) {
                        StudioAnimatedCopyPill(
                            copied = copiedLogs,
                            idleLabel = "Copy Log",
                            copiedLabel = "Copied",
                            onClick = onCopyLogs,
                        )
                    }
                    StudioInteractiveSurface(
                        onClick = onClearLogs,
                        enabled = consoleLogs.isNotEmpty(),
                        shape = RoundedCornerShape(8.dp),
                        color = colors.secondary,
                        borderColor = colors.border,
                        pressedScale = 0.94f,
                        modifier = Modifier.testTag("artifact_console_clear"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (consoleLogs.isNotEmpty()) colors.foreground else colors.mutedForeground.copy(alpha = 0.5f),
                            )
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (consoleLogs.isNotEmpty()) colors.foreground else colors.mutedForeground.copy(alpha = 0.5f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
        if (filteredLogs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(colors.secondary, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Terminal, null, tint = colors.mutedForeground, modifier = Modifier.size(22.dp))
                    }
                    Text(
                        text = if (consoleLogs.isEmpty()) {
                            "Belum ada log console dari preview."
                        } else {
                            "Tidak ada log untuk filter ${consoleFilter.label}."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.codeBackground)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filteredLogs, key = { it.id }) { entry ->
                    val tint = when (entry.level) {
                        "error" -> colors.destructive
                        "warn" -> colors.amber
                        else -> colors.emerald
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = tint.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = entry.level.uppercase(),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = tint,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = entry.message,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                color = colors.foreground,
                                modifier = Modifier.weight(1f),
                            )
                            if (entry.level == "error") {
                                StudioInteractiveSurface(
                                    onClick = { onFixWithAi(entry.message, activeArtifact.title) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = colors.primary.copy(alpha = 0.16f),
                                    borderColor = colors.primary.copy(alpha = 0.45f),
                                    pressedScale = 0.93f,
                                ) {
                                    Text(
                                        text = "Fix AI",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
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
