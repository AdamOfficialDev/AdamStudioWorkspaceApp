package com.adamstudio.workspace.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TrackerLevelFilter(val label: String, val tag: String) {
    ALL("Semua", "ALL"),
    ISSUE("Isu", "ISSUE"),
    ERROR("Error", "ERROR"),
    WARN("Warn", "WARN"),
    INFO("Info", "INFO"),
}

@Composable
fun UniversalTrackerDialog(
    snapshot: TrackerSnapshot,
    onMarkViewed: () -> Unit,
    onExportJson: () -> Unit,
    onBuildSummaryText: () -> String,
    onWriteShareFile: () -> File?,
    onClearLogs: () -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current

    var levelFilter by remember { mutableStateOf(TrackerLevelFilter.ALL) }
    var featureFilter by remember { mutableStateOf<TrackerFeature?>(null) }
    var expandedEventId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onMarkViewed()
    }

    val filteredEvents = remember(snapshot.events, levelFilter, featureFilter) {
        snapshot.events
            .asReversed()
            .filter { ev ->
                val matchesFeature = featureFilter == null || ev.feature == featureFilter
                val matchesLevel = when (levelFilter) {
                    TrackerLevelFilter.ALL -> true
                    TrackerLevelFilter.ISSUE -> ev.level == TrackerLevel.FATAL ||
                        ev.level == TrackerLevel.ERROR ||
                        ev.level == TrackerLevel.WARN ||
                        ev.event.contains("unknown", ignoreCase = true) ||
                        ev.event.startsWith("unk_")
                    TrackerLevelFilter.ERROR -> ev.level == TrackerLevel.ERROR || ev.level == TrackerLevel.FATAL
                    TrackerLevelFilter.WARN -> ev.level == TrackerLevel.WARN
                    TrackerLevelFilter.INFO -> ev.level == TrackerLevel.INFO
                }
                matchesFeature && matchesLevel
            }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 600.dp,
        maxHeight = 760.dp,
        accentColor = if (snapshot.summary.errorCount + snapshot.summary.fatalCount > 0) colors.destructive else colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.BugReport,
            title = "Universal Tracker",
            subtitle = "Black-box lokal (otomatis menyensor API Key & token).",
            badgeText = "${snapshot.summary.totalEvents} log",
            accent = if (snapshot.summary.errorCount + snapshot.summary.fatalCount > 0) colors.destructive else colors.primary,
            onDismiss = onDismiss,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .padding(horizontal = 16.dp)
                .testTag("universal_tracker_dialog"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.background.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("tracker_summary_strip"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SummaryCounter("ERROR", snapshot.summary.errorCount + snapshot.summary.fatalCount, colors.destructive)
                SummaryCounter("WARN", snapshot.summary.warnCount, colors.amber)
                SummaryCounter("UNK", snapshot.summary.unknownEventCount, colors.violet)
                SummaryCounter("INFO", snapshot.summary.infoCount, colors.emerald)
                val sizeKb = (snapshot.diskSizeBytes / 1024L).coerceAtLeast(0L)
                Text(
                    text = "${sizeKb} KB",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.mutedForeground,
                )
            }

            snapshot.lastCrash?.let { crash ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracker_last_crash_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Crash terakhir",
                            tint = colors.destructive,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Crash Terakhir (${formatTrackerTime(crash.timestampMs)})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.destructive,
                            )
                            Text(
                                text = "${crash.exceptionClass}: ${crash.message}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = colors.foreground,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (filter in TrackerLevelFilter.entries) {
                    val selected = levelFilter == filter
                    FilterPill(
                        label = filter.label,
                        selected = selected,
                        accent = when (filter) {
                            TrackerLevelFilter.ERROR -> colors.destructive
                            TrackerLevelFilter.WARN -> colors.amber
                            TrackerLevelFilter.ISSUE -> colors.violet
                            else -> colors.primary
                        },
                        onClick = { levelFilter = filter },
                        modifier = Modifier.testTag("tracker_filter_level_${filter.tag}"),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterPill(
                    label = "Semua Fitur",
                    selected = featureFilter == null,
                    accent = colors.primary,
                    onClick = { featureFilter = null },
                    modifier = Modifier.testTag("tracker_filter_feature_ALL"),
                )
                for (feature in TrackerFeature.entries) {
                    val count = snapshot.summary.byFeature[feature.name] ?: 0
                    val selected = featureFilter == feature
                    FilterPill(
                        label = if (count > 0) "${feature.label} ($count)" else feature.label,
                        selected = selected,
                        accent = colors.primary,
                        onClick = { featureFilter = if (selected) null else feature },
                        modifier = Modifier.testTag("tracker_filter_feature_${feature.name}"),
                    )
                }
            }

            if (filteredEvents.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp)
                        .background(colors.background.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .testTag("tracker_empty_state"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = null,
                            tint = colors.mutedForeground.copy(alpha = 0.6f),
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = if (snapshot.events.isEmpty()) {
                                "Belum ada log tercatat."
                            } else {
                                "Tidak ada event cocok dengan filter."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 160.dp, max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filteredEvents, key = { it.id.ifBlank { "${it.timestampMs}-${it.event}" } }) { ev ->
                        TrackerEventRow(
                            event = ev,
                            expanded = expandedEventId == ev.id,
                            onToggle = {
                                expandedEventId = if (expandedEventId == ev.id) null else ev.id
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = colors.border.copy(alpha = 0.72f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackerActionButton(
                label = "Download",
                icon = Icons.Filled.Download,
                accent = colors.primary,
                onClick = onExportJson,
                modifier = Modifier
                    .weight(1f)
                    .testTag("tracker_download_button"),
            )
            TrackerActionButton(
                label = "Bagikan",
                icon = Icons.Filled.Share,
                accent = colors.emerald,
                onClick = {
                    val file = onWriteShareFile()
                    if (file == null) {
                        onShowToast("Gagal membuat file laporan.")
                    } else {
                        runCatching {
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "Adam Studio Universal Tracker")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, "Bagikan Laporan Tracker"))
                        }.onFailure {
                            onShowToast("Tidak dapat membuka menu berbagi.")
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("tracker_share_button"),
            )
            TrackerActionButton(
                label = "Salin",
                icon = Icons.Filled.ContentCopy,
                accent = colors.violet,
                onClick = {
                    val summary = onBuildSummaryText()
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Adam Studio Tracker", summary))
                    onShowToast("Ringkasan tracker disalin.")
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("tracker_copy_button"),
            )
            TrackerActionButton(
                label = "Hapus",
                icon = Icons.Filled.DeleteSweep,
                accent = colors.destructive,
                onClick = { confirmClear = true },
                modifier = Modifier
                    .weight(1f)
                    .testTag("tracker_clear_button"),
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Bersihkan Log Tracker?") },
            text = { Text("Semua riwayat event dan catatan crash terakhir lokal akan dihapus.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClearLogs()
                        onShowToast("Log Universal Tracker dibersihkan.")
                    },
                    modifier = Modifier.testTag("tracker_clear_confirm_button"),
                ) {
                    Text("Hapus", color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Batal")
                }
            },
        )
    }
}

@Composable
private fun SummaryCounter(label: String, value: Int, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(color, CircleShape),
        )
        Text(
            text = "$label $value",
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accent.copy(alpha = 0.20f) else colors.background.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, if (selected) accent.copy(alpha = 0.65f) else colors.border.copy(alpha = 0.6f)),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) accent else colors.mutedForeground,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TrackerEventRow(
    event: TrackerEvent,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val levelColor = when (event.level) {
        TrackerLevel.FATAL, TrackerLevel.ERROR -> colors.destructive
        TrackerLevel.WARN -> colors.amber
        TrackerLevel.INFO -> colors.emerald
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.65f),
        border = BorderStroke(
            1.dp,
            if (expanded) levelColor.copy(alpha = 0.55f) else colors.border.copy(alpha = 0.5f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tracker_event_row_${event.id}")
            .clickable(onClick = onToggle),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = formatTrackerTime(event.timestampMs),
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground,
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = levelColor.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = event.level.label,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = levelColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = "${event.feature.label} · ${event.event}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.foreground.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Tutup detail" else "Lihat detail",
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = event.message,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 12.sp,
                color = colors.foreground,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .background(colors.card.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (event.httpStatus != null || event.durationMs != null) {
                        Text(
                            text = buildString {
                                event.httpStatus?.let { append("HTTP $it") }
                                if (event.httpStatus != null && event.durationMs != null) append(" · ")
                                event.durationMs?.let { append("${it} ms") }
                            },
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.primary,
                        )
                    }
                    if (event.details.isNotEmpty()) {
                        for ((k, v) in event.details) {
                            Text(
                                text = "$k: $v",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                            )
                        }
                    }
                    event.rawPreview?.takeIf { it.isNotBlank() }?.let { raw ->
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Preview:\n$raw",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.amber,
                        )
                    }
                    event.stackTrace?.takeIf { it.isNotBlank() }?.let { st ->
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = st.take(1200),
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = colors.destructive.copy(alpha = 0.9f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
            )
        }
    }
}

private fun formatTrackerTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return "--:--:--"
    return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
}
