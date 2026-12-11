package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

internal sealed interface ExplorerNode {
    val fullPath: String
    val name: String
    val depth: Int

    data class FolderNode(
        override val fullPath: String,
        override val name: String,
        override val depth: Int,
        val fileCount: Int,
    ) : ExplorerNode

    data class FileNode(
        override val fullPath: String,
        override val name: String,
        override val depth: Int,
        val isEntry: Boolean,
        val lineCount: Int,
    ) : ExplorerNode
}

internal data class WorkspaceSearchHit(
    val path: String,
    val lineNum: Int,
    val preview: String,
)

@Composable
internal fun WorkspaceExplorerPanel(
    sortedPaths: List<String>,
    activePath: String,
    searchModeContent: Boolean,
    fileSearchQuery: String,
    contentSearchHits: List<WorkspaceSearchHit>,
    treeNodes: List<ExplorerNode>,
    expandedFolders: SnapshotStateMap<String, Boolean>,
    modifier: Modifier = Modifier,
    onToggleSearchMode: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onRequestCreateFile: (String) -> Unit,
    onSelectActiveFile: (String) -> Unit,
    onCloseIfDrawer: () -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val treeScrollState = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.card),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Filled.AccountTree, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                Text(
                    text = "Explorer (${sortedPaths.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                StudioInteractiveSurface(
                    onClick = onToggleSearchMode,
                    shape = RoundedCornerShape(7.dp),
                    color = if (searchModeContent) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = if (searchModeContent) colors.primary.copy(alpha = 0.45f) else colors.border,
                    pressedScale = 0.93f,
                ) {
                    Text(
                        text = if (searchModeContent) "Grep" else "Path",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (searchModeContent) colors.primary else colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
                StudioInteractiveSurface(
                    onClick = { onRequestCreateFile("src/components/NewComponent.tsx") },
                    shape = RoundedCornerShape(7.dp),
                    color = colors.emerald.copy(alpha = 0.15f),
                    borderColor = colors.emerald.copy(alpha = 0.4f),
                    pressedScale = 0.93f,
                ) {
                    Box(modifier = Modifier.padding(4.dp)) {
                        Icon(Icons.Filled.Add, "Tambah file", tint = colors.emerald, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            StudioInputField(
                value = fileSearchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = if (searchModeContent) "Cari teks di kode…" else "Filter path file…",
                leadingIcon = Icons.Filled.Search,
                monospace = true,
                singleLine = true,
                accent = colors.emerald,
            )
        }

        HorizontalDivider(color = colors.border)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(treeScrollState)
                .studioVerticalScrollbar(
                    scrollState = treeScrollState,
                    thumbColor = colors.emerald,
                    trackColor = colors.border.copy(alpha = 0.35f),
                )
                .padding(vertical = 4.dp),
        ) {
            if (searchModeContent) {
                if (fileSearchQuery.trim().length < 2) {
                    Text(
                        text = "Ketik minimal 2 karakter untuk mencari di semua isi file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(12.dp),
                    )
                } else if (contentSearchHits.isEmpty()) {
                    Text(
                        text = "Tidak ada kecocokan untuk \"$fileSearchQuery\".",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    contentSearchHits.forEach { hit ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectActiveFile(hit.path)
                                    onCloseIfDrawer()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "${hit.path}:${hit.lineNum}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = hit.preview,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HorizontalDivider(color = colors.border.copy(alpha = 0.45f))
                    }
                }
            } else {
                treeNodes.forEach { node ->
                    when (node) {
                        is ExplorerNode.FolderNode -> {
                            val expanded = fileSearchQuery.isNotBlank() || (expandedFolders[node.fullPath] ?: true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expandedFolders[node.fullPath] = !expanded }
                                    .padding(
                                        start = (8 + node.depth * 14).dp,
                                        end = 8.dp,
                                        top = 6.dp,
                                        bottom = 6.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    if (expanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(14.dp),
                                )
                                Icon(
                                    if (expanded) Icons.Filled.FolderOpen else Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = colors.amber,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = node.name,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${node.fileCount}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                )
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = "Buat file di ${node.fullPath}",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable {
                                            onRequestCreateFile("${node.fullPath}/NewFile.tsx")
                                        },
                                )
                            }
                        }

                        is ExplorerNode.FileNode -> {
                            val selected = node.fullPath == activePath
                            val dotColor = fileExtensionDotColor(node.fullPath, colors)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (selected) colors.emerald.copy(alpha = 0.14f) else Color.Transparent,
                                    )
                                    .clickable {
                                        onSelectActiveFile(node.fullPath)
                                        onCloseIfDrawer()
                                    }
                                    .padding(
                                        start = (14 + node.depth * 14).dp,
                                        end = 10.dp,
                                        top = 6.dp,
                                        bottom = 6.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.5.dp)
                                        .background(dotColor, CircleShape),
                                )
                                Text(
                                    text = node.name,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) colors.emerald else colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (node.isEntry) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = colors.primary.copy(alpha = 0.16f),
                                    ) {
                                        Text(
                                            text = "ENTRY",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "${node.lineCount}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        color = colors.mutedForeground.copy(alpha = 0.7f),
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

@Composable
internal fun WorkspaceFileDialogs(
    confirmDeletePath: String?,
    renameTargetPath: String?,
    renameDraft: String,
    onDismissDelete: () -> Unit,
    onConfirmDelete: (String) -> Unit,
    onDismissRename: () -> Unit,
    onRenameDraftChange: (String) -> Unit,
    onConfirmRename: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    confirmDeletePath?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissDelete,
            containerColor = colors.popover,
            title = { Text("Hapus File?", color = colors.foreground) },
            text = {
                Text(
                    text = "File '$target' akan dihapus dari workspace lokal dan ditandai untuk dihapus saat sync ke Daytona VM.",
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmDelete(target)
                        onDismissDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }

    renameTargetPath?.let { oldPath ->
        StudioAnimatedDialogShell(
            onDismiss = onDismissRename,
            maxWidth = 440.dp,
            maxHeight = 320.dp,
            accentColor = colors.primary,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.DriveFileRenameOutline,
                title = "Pindah / Ubah Nama File",
                subtitle = "Tentukan path relatif baru di virtual workspace.",
                accent = colors.primary,
                onDismiss = onDismissRename,
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = renameDraft,
                    onValueChange = onRenameDraftChange,
                    label = "Path Baru",
                    placeholder = oldPath,
                    leadingIcon = Icons.Filled.DriveFileRenameOutline,
                    monospace = true,
                    singleLine = true,
                    accent = colors.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = onDismissRename,
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Simpan",
                        accent = colors.primary,
                        enabled = WorkspaceEngine.normalizeWorkspacePath(renameDraft).let { it.isNotEmpty() && it != oldPath },
                        onClick = {
                            onConfirmRename(oldPath, renameDraft)
                            onDismissRename()
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}

internal fun buildExplorerNodes(
    paths: List<String>,
    workspace: VirtualWorkspace,
    expandedFolders: Map<String, Boolean>,
    forceExpandAll: Boolean,
): List<ExplorerNode> {
    if (paths.isEmpty()) return emptyList()

    val folderFileCounts = mutableMapOf<String, Int>()
    val allFolders = sortedSetOf<String>()
    for (path in paths) {
        val parts = path.split('/')
        var prefix = ""
        for (i in 0 until parts.size - 1) {
            prefix = if (prefix.isEmpty()) parts[i] else "$prefix/${parts[i]}"
            allFolders.add(prefix)
            folderFileCounts[prefix] = (folderFileCounts[prefix] ?: 0) + 1
        }
    }

    val out = mutableListOf<ExplorerNode>()

    fun walk(parentFolder: String, depth: Int) {
        val childFolders = allFolders.filter { folder ->
            if (parentFolder.isEmpty()) {
                !folder.contains('/')
            } else {
                folder.startsWith("$parentFolder/") && !folder.removePrefix("$parentFolder/").contains('/')
            }
        }.sorted()

        for (folder in childFolders) {
            out.add(
                ExplorerNode.FolderNode(
                    fullPath = folder,
                    name = folder.substringAfterLast('/'),
                    depth = depth,
                    fileCount = folderFileCounts[folder] ?: 0,
                )
            )
            val expanded = forceExpandAll || (expandedFolders[folder] ?: true)
            if (expanded) {
                walk(folder, depth + 1)
            }
        }

        val childFiles = paths.filter { path ->
            if (parentFolder.isEmpty()) {
                !path.contains('/')
            } else {
                path.startsWith("$parentFolder/") && !path.removePrefix("$parentFolder/").contains('/')
            }
        }.sorted()

        for (filePath in childFiles) {
            val file = workspace.files[filePath]
            out.add(
                ExplorerNode.FileNode(
                    fullPath = filePath,
                    name = filePath.substringAfterLast('/'),
                    depth = depth,
                    isEntry = filePath == workspace.entryPath,
                    lineCount = file?.content?.lines()?.size ?: 0,
                )
            )
        }
    }

    walk("", 0)
    return out
}
