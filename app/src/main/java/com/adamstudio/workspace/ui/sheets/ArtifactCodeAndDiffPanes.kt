package com.adamstudio.workspace.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.DiffLine
import com.adamstudio.workspace.ui.components.IdeCodeEditor
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun ArtifactCodePane(
    artifact: ArtifactItem,
    editedContent: String,
    onEditedContentChange: (String) -> Unit,
    lineCount: Int,
    sizeKbText: String,
    hasUnsavedEdits: Boolean,
    isPreviewable: Boolean,
    copiedEditorCode: Boolean,
    onCopyCode: () -> Unit,
    onSaveCode: () -> Unit,
    onResetCode: () -> Unit,
    onOpenPreview: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = "$lineCount ln • $sizeKbText",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    AnimatedVisibility(visible = hasUnsavedEdits) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = colors.amber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                PulsingStatusDot(color = colors.amber, size = 6.dp)
                                Text(
                                    text = "Edited",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.amber,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                StudioAnimatedCopyPill(
                    copied = copiedEditorCode,
                    onClick = onCopyCode,
                )
            }
            AnimatedVisibility(visible = hasUnsavedEdits) {
                val editActions = buildList<@Composable () -> Unit> {
                    add {
                        StudioInteractiveSurface(
                            onClick = onSaveCode,
                            shape = RoundedCornerShape(8.dp),
                            color = colors.emerald,
                            borderColor = colors.emerald,
                            pressedScale = 0.94f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artifact_save_code_button"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Simpan",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryForeground,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    add {
                        StudioInteractiveSurface(
                            onClick = onResetCode,
                            shape = RoundedCornerShape(8.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.94f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artifact_reset_code_button"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Reset",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    if (isPreviewable) {
                        add {
                            StudioInteractiveSurface(
                                onClick = onOpenPreview,
                                shape = RoundedCornerShape(8.dp),
                                color = colors.primary,
                                borderColor = colors.primary,
                                pressedScale = 0.94f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("artifact_code_preview_button"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Preview",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryForeground,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
                StudioBalancedGrid(
                    items = editActions,
                    columns = editActions.size,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { action ->
                    action()
                }
            }
        }
        IdeCodeEditor(
            value = editedContent,
            onValueChange = onEditedContentChange,
            language = artifact.language,
            editorTestTag = "artifact_code_editor",
            accentColor = colors.primary,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun ArtifactDiffPane(
    baselineForDiff: String,
    diffLines: List<DiffLine>,
    diffChangesOnly: Boolean,
    onToggleDiffChangesOnly: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val addedCount = remember(diffLines) { diffLines.count { it.type == "add" } }
    val removedCount = remember(diffLines) { diffLines.count { it.type == "remove" } }
    val visibleDiffLines = remember(diffLines, diffChangesOnly) {
        if (diffChangesOnly) diffLines.filter { it.type != "context" } else diffLines
    }
    Column(modifier = Modifier.fillMaxSize()) {
        if (baselineForDiff.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.emerald.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "+$addedCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.emerald,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.destructive.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "-$removedCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.destructive,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onToggleDiffChangesOnly,
                    shape = RoundedCornerShape(8.dp),
                    color = if (diffChangesOnly) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = if (diffChangesOnly) colors.primary.copy(alpha = 0.5f) else colors.border,
                    pressedScale = 0.94f,
                ) {
                    Text(
                        text = if (diffChangesOnly) "Perubahan Saja" else "Semua Baris",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (diffChangesOnly) colors.primary else colors.foreground,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
            HorizontalDivider(color = colors.border)
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.codeBackground)
                .padding(vertical = 8.dp),
        ) {
            if (baselineForDiff.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Text(
                            text = "Edit kode di tab Code atau pilih versi kedua untuk melihat diff baris-per-baris.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else if (visibleDiffLines.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Text(
                            text = "Tidak ada perbedaan baris antara versi ini dan baseline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }
            items(visibleDiffLines) { line ->
                val bg = when (line.type) {
                    "add" -> colors.emerald.copy(alpha = 0.14f)
                    "remove" -> colors.destructive.copy(alpha = 0.16f)
                    else -> colors.codeBackground
                }
                val prefix = when (line.type) {
                    "add" -> "+"
                    "remove" -> "-"
                    else -> " "
                }
                val fg = when (line.type) {
                    "add" -> colors.emerald
                    "remove" -> colors.destructive
                    else -> colors.foreground
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 10.dp, vertical = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height(14.dp)
                            .background(
                                when (line.type) {
                                    "add" -> colors.emerald
                                    "remove" -> colors.destructive
                                    else -> colors.border.copy(alpha = 0.25f)
                                },
                                RoundedCornerShape(50),
                            ),
                    )
                    Text(
                        text = (line.newLineNum ?: line.oldLineNum ?: "").toString().padStart(3),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = colors.mutedForeground,
                    )
                    Text(
                        text = "$prefix ${line.line}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.sp,
                        color = fg,
                    )
                }
            }
        }
    }
}
