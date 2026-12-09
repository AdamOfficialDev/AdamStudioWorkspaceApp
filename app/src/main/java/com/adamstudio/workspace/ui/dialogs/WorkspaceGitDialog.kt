package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Commit
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch

@Composable
fun UnifiedFileDiffListCard(
    diffs: List<UnifiedFileDiff>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    var expandedPath by remember(diffs) { mutableStateOf(diffs.firstOrNull()?.path) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        diffs.forEach { fileDiff ->
            val expanded = expandedPath == fileDiff.path
            val badgeTint = when (fileDiff.status) {
                "added" -> colors.emerald
                "deleted" -> colors.destructive
                else -> colors.amber
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.background.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedPath = if (expanded) null else fileDiff.path
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Difference,
                            contentDescription = null,
                            tint = badgeTint,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = fileDiff.path,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (fileDiff.addedLines > 0) {
                            Text(
                                text = "+${fileDiff.addedLines}",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.emerald,
                            )
                        }
                        if (fileDiff.removedLines > 0) {
                            Text(
                                text = "-${fileDiff.removedLines}",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.destructive,
                            )
                        }
                        Icon(
                            imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    AnimatedVisibility(visible = expanded && fileDiff.diffLines.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.codeBackground)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(1.5.dp),
                        ) {
                            fileDiff.diffLines.forEach { line ->
                                val (lineBg, lineFg) = when {
                                    line.startsWith("+") -> colors.emerald.copy(alpha = 0.14f) to colors.emerald
                                    line.startsWith("-") -> colors.destructive.copy(alpha = 0.14f) to colors.destructive
                                    line.startsWith("@@") -> colors.primary.copy(alpha = 0.12f) to colors.primary
                                    else -> Color.Transparent to colors.mutedForeground
                                }
                                Text(
                                    text = line.ifEmpty { " " },
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                    color = lineFg,
                                    modifier = Modifier
                                        .background(lineBg, RoundedCornerShape(3.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LocalGitSnapshotsDialog(
    onCommitSnapshot: suspend (String) -> Result<LocalGitCommitInfo>,
    onLoadHistory: suspend () -> List<LocalGitCommitInfo>,
    onLoadCommitDiff: suspend (String) -> List<UnifiedFileDiff>,
    onRestoreCommit: suspend (String) -> Result<Int>,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()

    var commitMsg by remember { mutableStateOf("") }
    var commits by remember { mutableStateOf<List<LocalGitCommitInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedCommitId by remember { mutableStateOf<String?>(null) }
    var selectedDiffs by remember { mutableStateOf<List<UnifiedFileDiff>>(emptyList()) }
    var loadingDiff by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        loading = true
        commits = onLoadHistory()
        loading = false
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 680.dp,
        accentColor = colors.emerald,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.History,
            title = "Local Git Time-Travel (JGit)",
            subtitle = "Simpan snapshot commit lokal, inspeksi diff per baris, atau rollback kapan saja.",
            badgeText = "${commits.size} commits",
            accent = colors.emerald,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioSectionSurface(accent = colors.emerald) {
                StudioInputField(
                    value = commitMsg,
                    onValueChange = { commitMsg = it },
                    label = "Pesan Snapshot Baru",
                    placeholder = "checkpoint: sebelum refactor layout",
                    leadingIcon = Icons.Filled.Commit,
                    singleLine = true,
                    accent = colors.emerald,
                    inputTestTag = "local_git_commit_input",
                )
                StudioPrimaryButton(
                    text = "Buat Commit Snapshot",
                    icon = Icons.Filled.Commit,
                    loading = busy,
                    enabled = !busy,
                    accent = colors.emerald,
                    onClick = {
                        scope.launch {
                            busy = true
                            errorMsg = null
                            onCommitSnapshot(commitMsg.trim())
                                .onSuccess { info ->
                                    commitMsg = ""
                                    commits = onLoadHistory()
                                    selectedCommitId = info.commitId
                                    loadingDiff = true
                                    selectedDiffs = onLoadCommitDiff(info.commitId)
                                    loadingDiff = false
                                }
                                .onFailure { err ->
                                    errorMsg = err.message
                                }
                            busy = false
                        }
                    },
                    modifier = Modifier.testTag("local_git_commit_button"),
                )
            }

            errorMsg?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.destructive,
                )
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.emerald, modifier = Modifier.size(24.dp))
                }
            } else if (commits.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Belum ada commit snapshot Git lokal untuk sesi ini. Tekan 'Buat Commit Snapshot' untuk merekam kondisi workspace saat ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(commits, key = { it.commitId }) { c ->
                        val isSelected = selectedCommitId == c.commitId
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = if (isSelected) colors.emerald.copy(alpha = 0.1f) else colors.card,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) colors.emerald.copy(alpha = 0.5f) else colors.border,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(13.dp))
                                .clickable {
                                    if (isSelected) {
                                        selectedCommitId = null
                                        selectedDiffs = emptyList()
                                    } else {
                                        selectedCommitId = c.commitId
                                        scope.launch {
                                            loadingDiff = true
                                            selectedDiffs = onLoadCommitDiff(c.commitId)
                                            loadingDiff = false
                                        }
                                    }
                                },
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = colors.emerald.copy(alpha = 0.15f),
                                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                                    ) {
                                        Text(
                                            text = c.shortId,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.emerald,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = c.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = StudioFormatUtils.formatRelativeShort(c.timestampMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                    StudioInteractiveSurface(
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                onRestoreCommit(c.commitId)
                                                    .onSuccess { onDismiss() }
                                                    .onFailure { errorMsg = it.message }
                                                busy = false
                                            }
                                        },
                                        enabled = !busy,
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.amber.copy(alpha = 0.15f),
                                        borderColor = colors.amber.copy(alpha = 0.45f),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Restore, null, tint = colors.amber, modifier = Modifier.size(13.dp))
                                            Text(
                                                text = "Restore",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.amber,
                                            )
                                        }
                                    }
                                }

                                if (isSelected) {
                                    if (loadingDiff) {
                                        CircularProgressIndicator(
                                            color = colors.emerald,
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else if (selectedDiffs.isNotEmpty()) {
                                        UnifiedFileDiffListCard(diffs = selectedDiffs)
                                    } else {
                                        Text(
                                            text = "Tidak ada perubahan file yang tercatat pada commit ini.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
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
