package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors

@Composable
internal fun WorkspaceFileTabsBar(
    isWideSplit: Boolean,
    showExplorerDrawer: Boolean,
    hasDaytonaKey: Boolean,
    hasVmActive: Boolean,
    daytonaBusy: Boolean,
    openTabs: SnapshotStateList<String>,
    sortedPaths: List<String>,
    activePath: String,
    onToggleExplorerDrawer: () -> Unit,
    onRequestCreateFile: (String) -> Unit,
    onScaffoldConfigs: () -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onSelectActiveFile: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.cardElevated)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!isWideSplit) {
            StudioInteractiveSurface(
                onClick = onToggleExplorerDrawer,
                shape = RoundedCornerShape(9.dp),
                color = if (showExplorerDrawer) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                borderColor = if (showExplorerDrawer) colors.emerald.copy(alpha = 0.5f) else colors.border,
                pressedScale = 0.94f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Filled.AccountTree,
                        contentDescription = "Toggle File Explorer",
                        tint = if (showExplorerDrawer) colors.emerald else colors.foreground,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Tree",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (showExplorerDrawer) colors.emerald else colors.foreground,
                    )
                }
            }
        }

        StudioInteractiveSurface(
            onClick = { onRequestCreateFile("src/components/Widget.tsx") },
            shape = RoundedCornerShape(9.dp),
            color = colors.primary.copy(alpha = 0.16f),
            borderColor = colors.primary.copy(alpha = 0.45f),
            pressedScale = 0.94f,
            modifier = Modifier.testTag("workspace_add_file_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Add, null, modifier = Modifier.size(14.dp), tint = colors.primary)
                Text(
                    text = "File",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                )
            }
        }

        StudioInteractiveSurface(
            onClick = onScaffoldConfigs,
            shape = RoundedCornerShape(9.dp),
            color = colors.secondary,
            borderColor = colors.border,
            pressedScale = 0.94f,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Build, null, modifier = Modifier.size(13.dp), tint = colors.amber)
                Text(
                    text = "Config",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.foreground,
                )
            }
        }

        if (hasDaytonaKey) {
            StudioInteractiveSurface(
                onClick = onSyncToDaytona,
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(9.dp),
                color = colors.emerald.copy(alpha = 0.13f),
                borderColor = colors.emerald.copy(alpha = 0.4f),
                pressedScale = 0.94f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.CloudUpload, null, modifier = Modifier.size(13.dp), tint = colors.emerald)
                    Text(
                        text = "Sync VM",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.emerald,
                    )
                }
            }

            if (hasVmActive) {
                StudioInteractiveSurface(
                    onClick = onPullFromDaytona,
                    enabled = !daytonaBusy,
                    shape = RoundedCornerShape(9.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.CloudDownload, null, modifier = Modifier.size(13.dp), tint = colors.foreground)
                        Text(
                            text = "Pull",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                    }
                }
            }
        }

        val tabsToShow = if (openTabs.isNotEmpty()) openTabs.toList() else sortedPaths.take(6)
        tabsToShow.forEach { path ->
            val selected = path == activePath
            val fileName = path.substringAfterLast('/')
            val dotColor = fileExtensionDotColor(path, colors)
            val tabBg by animateColorAsState(
                targetValue = if (selected) colors.secondary else colors.background,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "open_tab_bg",
            )
            val tabBorder by animateColorAsState(
                targetValue = if (selected) colors.emerald.copy(alpha = 0.65f) else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "open_tab_border",
            )
            StudioInteractiveSurface(
                onClick = { onSelectActiveFile(path) },
                shape = RoundedCornerShape(9.dp),
                color = tabBg,
                borderColor = tabBorder,
                pressedScale = 0.95f,
            ) {
                Row(
                    modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(dotColor, CircleShape),
                    )
                    Text(
                        text = fileName,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.emerald else colors.foreground,
                    )
                    if (openTabs.size > 1) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Tutup tab $fileName",
                            tint = colors.mutedForeground,
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .clickable {
                                    openTabs.remove(path)
                                    if (path == activePath) {
                                        openTabs.lastOrNull()?.let { onSelectActiveFile(it) }
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceFileBreadcrumbBar(
    activeFile: WorkspaceFile,
    useSoraEditor: Boolean,
    copiedActiveFile: Boolean,
    context: Context,
    onToggleEditor: () -> Unit,
    onAskAiAboutFile: (String) -> Unit,
    onStartRename: (String) -> Unit,
    onCopiedFile: () -> Unit,
    onRequestDelete: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(fileExtensionDotColor(activeFile.path, colors), CircleShape),
            )
            Text(
                text = activeFile.path,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.secondary,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Text(
                    text = "${activeFile.language.uppercase()} • ${activeFile.content.lines().size} ln",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.5.sp,
                    color = colors.mutedForeground,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StudioInteractiveSurface(
                onClick = onToggleEditor,
                shape = RoundedCornerShape(8.dp),
                color = if (useSoraEditor) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                borderColor = if (useSoraEditor) colors.emerald.copy(alpha = 0.4f) else colors.border,
                pressedScale = 0.92f,
            ) {
                Text(
                    text = if (useSoraEditor) "Sora" else "Lite",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (useSoraEditor) colors.emerald else colors.mutedForeground,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                )
            }

            StudioInteractiveSurface(
                onClick = { onAskAiAboutFile(activeFile.path) },
                shape = RoundedCornerShape(8.dp),
                color = colors.primary.copy(alpha = 0.14f),
                borderColor = colors.primary.copy(alpha = 0.36f),
                pressedScale = 0.92f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                    Text(
                        text = "AI",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = { onStartRename(activeFile.path) },
                shape = RoundedCornerShape(8.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.92f,
                modifier = Modifier.size(31.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.DriveFileRenameOutline,
                        contentDescription = "Ubah nama / pindah path",
                        tint = colors.foreground,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            StudioAnimatedCopyPill(
                copied = copiedActiveFile,
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(activeFile.path, activeFile.content))
                    onCopiedFile()
                },
            )

            StudioInteractiveSurface(
                onClick = { onRequestDelete(activeFile.path) },
                shape = RoundedCornerShape(8.dp),
                color = colors.destructive.copy(alpha = 0.12f),
                borderColor = colors.destructive.copy(alpha = 0.35f),
                pressedScale = 0.92f,
                modifier = Modifier.size(31.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "Hapus file",
                        tint = colors.destructive,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

internal fun fileExtensionDotColor(
    path: String,
    colors: StudioColors,
): Color {
    val lower = path.lowercase()
    return when {
        lower.endsWith(".tsx") || lower.endsWith(".ts") || lower.endsWith(".jsx") || lower.endsWith(".js") -> colors.primary
        lower.endsWith(".html") || lower.endsWith(".css") || lower.endsWith(".scss") -> colors.emerald
        lower.endsWith(".json") || lower.endsWith(".md") || lower.endsWith(".yml") -> colors.amber
        else -> colors.mutedForeground
    }
}
