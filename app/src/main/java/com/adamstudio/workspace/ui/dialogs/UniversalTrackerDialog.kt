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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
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
    FATAL("Fatal", "FATAL"),
    ERROR("Error", "ERROR"),
    UNKNOWN("Unknown", "UNKNOWN"),
    WARN("Warn", "WARN"),
    INFO("Info", "INFO"),
}

private data class KeyedTrackerEvent(
    val key: String,
    val event: TrackerEvent,
)

private val trackerRowDateFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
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
    onShareReportAsync: (() -> Unit)? = null,
    onCopySummaryAsync: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current

    var levelFilter by remember { mutableStateOf(TrackerLevelFilter.ALL) }
    var featureFilter by remember { mutableStateOf<TrackerFeature?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var expandedEventKey by remember { mutableStateOf<String?>(null) }
    var crashExpanded by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onMarkViewed()
    }

    val keyedFilteredEvents = remember(snapshot.events, levelFilter, featureFilter, searchQuery) {
        val needle = searchQuery.trim().lowercase(Locale.ROOT)
        val filtered = snapshot.events
            .asReversed()
            .filter { ev ->
                val matchesFeature = featureFilter == null || ev.feature == featureFilter
                val matchesLevel = when (levelFilter) {
                    TrackerLevelFilter.ALL -> true
                    TrackerLevelFilter.ISSUE -> ev.level == TrackerLevel.FATAL ||
                        ev.level == TrackerLevel.ERROR ||
                        ev.level == TrackerLevel.WARN ||
                        UniversalTracker.isUnknownEvent(ev)
                    TrackerLevelFilter.FATAL -> ev.level == TrackerLevel.FATAL
                    TrackerLevelFilter.ERROR -> ev.level == TrackerLevel.ERROR || ev.level == TrackerLevel.FATAL
                    TrackerLevelFilter.UNKNOWN -> UniversalTracker.isUnknownEvent(ev)
                    TrackerLevelFilter.WARN -> ev.level == TrackerLevel.WARN
                    TrackerLevelFilter.INFO -> ev.level == TrackerLevel.INFO
                }
                val matchesQuery = needle.isEmpty() ||
                    ev.event.lowercase(Locale.ROOT).contains(needle) ||
                    ev.message.lowercase(Locale.ROOT).contains(needle) ||
                    ev.feature.label.lowercase(Locale.ROOT).contains(needle) ||
                    ev.sessionId.lowercase(Locale.ROOT).contains(needle) ||
                    ev.requestId.orEmpty().lowercase(Locale.ROOT).contains(needle) ||
                    ev.rawPreview.orEmpty().lowercase(Locale.ROOT).contains(needle) ||
                    ev.details.entries.any { (k, v) ->
                        k.lowercase(Locale.ROOT).contains(needle) || v.lowercase(Locale.ROOT).contains(needle)
                    }
                matchesFeature && matchesLevel && matchesQuery
            }

        val seenCounts = HashMap<String, Int>(filtered.size)
        filtered.mapIndexed { idx, ev ->
            val baseKey = ev.id.ifBlank { "fb-${ev.timestampMs}-${ev.event}-$idx" }
            val count = (seenCounts[baseKey] ?: 0) + 1
            seenCounts[baseKey] = count
            val uniqueKey = if (count == 1) baseKey else "$baseKey#$count"
            KeyedTrackerEvent(key = uniqueKey, event = ev)
        }
    }

    val hasCritical = snapshot.summary.errorCount + snapshot.summary.fatalCount > 0 || snapshot.lastCrash != null

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 600.dp,
        maxHeight = 790.dp,
        accentColor = if (hasCritical) colors.destructive else colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.BugReport,
            title = "Universal Tracker",
            subtitle = "Black-box lokal (otomatis menyensor API Key & token).",
            badgeText = "${snapshot.summary.totalEvents} log",
            accent = if (hasCritical) colors.destructive else colors.primary,
            onDismiss = onDismiss,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .padding(horizontal = 16.dp)
                .testTag("universal_tracker_dialog"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.background.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("tracker_summary_strip"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SummaryCounter(
                    label = "ERROR",
                    value = snapshot.summary.errorCount + snapshot.summary.fatalCount,
                    color = colors.destructive,
                    selected = levelFilter == TrackerLevelFilter.ERROR,
                    onClick = {
                        levelFilter = if (levelFilter == TrackerLevelFilter.ERROR) TrackerLevelFilter.ALL else TrackerLevelFilter.ERROR
                    },
                    modifier = Modifier.testTag("tracker_summary_counter_ERROR"),
                )
                SummaryCounter(
                    label = "WARN",
                    value = snapshot.summary.warnCount,
                    color = colors.amber,
                    selected = levelFilter == TrackerLevelFilter.WARN,
                    onClick = {
                        levelFilter = if (levelFilter == TrackerLevelFilter.WARN) TrackerLevelFilter.ALL else TrackerLevelFilter.WARN
                    },
                    modifier = Modifier.testTag("tracker_summary_counter_WARN"),
                )
                SummaryCounter(
                    label = "UNK",
                    value = snapshot.summary.unknownEventCount,
                    color = colors.violet,
                    selected = levelFilter == TrackerLevelFilter.UNKNOWN,
                    onClick = {
                        levelFilter = if (levelFilter == TrackerLevelFilter.UNKNOWN) TrackerLevelFilter.ALL else TrackerLevelFilter.UNKNOWN
                    },
                    modifier = Modifier.testTag("tracker_summary_counter_UNK"),
                )
                SummaryCounter(
                    label = "INFO",
                    value = snapshot.summary.infoCount,
                    color = colors.emerald,
                    selected = levelFilter == TrackerLevelFilter.INFO,
                    onClick = {
                        levelFilter = if (levelFilter == TrackerLevelFilter.INFO) TrackerLevelFilter.ALL else TrackerLevelFilter.INFO
                    },
                    modifier = Modifier.testTag("tracker_summary_counter_INFO"),
                )
                val sizeKb = (snapshot.diskSizeBytes / 1024L).coerceAtLeast(0L)
                Text(
                    text = "${sizeKb} KB",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground,
                )
            }

            if (snapshot.summary.droppedEventsCount > 0L) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracker_dropped_banner"),
                ) {
                    Text(
                        text = "${snapshot.summary.droppedEventsCount} log lama dilewati saat burst untuk menjaga performa HP.",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = colors.amber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            snapshot.lastCrash?.let { crash ->
                LastCrashBanner(
                    crash = crash,
                    expanded = crashExpanded,
                    onToggle = { crashExpanded = !crashExpanded },
                    onCopyCrash = {
                        copyTextToClipboard(context, "Adam Studio Crash", formatCrashClipboardText(crash))
                        onShowToast("Detail crash terakhir disalin.")
                    },
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = "Cari event, pesan, requestId, session…",
                        fontSize = 12.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = "Cari log",
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = "Hapus pencarian",
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                    color = colors.foreground,
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.primary.copy(alpha = 0.7f),
                    unfocusedBorderColor = colors.border.copy(alpha = 0.65f),
                    focusedContainerColor = colors.background.copy(alpha = 0.65f),
                    unfocusedContainerColor = colors.background.copy(alpha = 0.5f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tracker_search_input"),
            )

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
                            TrackerLevelFilter.FATAL, TrackerLevelFilter.ERROR -> colors.destructive
                            TrackerLevelFilter.WARN -> colors.amber
                            TrackerLevelFilter.ISSUE, TrackerLevelFilter.UNKNOWN -> colors.violet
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

            if (keyedFilteredEvents.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp)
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
                    items(keyedFilteredEvents, key = { it.key }) { item ->
                        val ev = item.event
                        TrackerEventRow(
                            event = ev,
                            expanded = expandedEventKey == item.key,
                            onToggle = {
                                expandedEventKey = if (expandedEventKey == item.key) null else item.key
                            },
                            onCopyEvent = {
                                copyTextToClipboard(context, "Adam Studio Tracker Event", formatEventClipboardText(ev))
                                onShowToast("Detail event disalin.")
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
                    if (onShareReportAsync != null) {
                        onShareReportAsync()
                    } else {
                        shareTrackerReportFile(context, onWriteShareFile(), onShowToast)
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
                    if (onCopySummaryAsync != null) {
                        onCopySummaryAsync()
                    } else {
                        copyTextToClipboard(context, "Adam Studio Tracker", onBuildSummaryText())
                        onShowToast("Ringkasan tracker disalin.")
                    }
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

internal fun shareTrackerReportFile(
    context: Context,
    file: File?,
    onShowToast: (String) -> Unit,
) {
    if (file == null) {
        onShowToast("Gagal membuat file laporan.")
        return
    }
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

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

@Composable
private fun LastCrashBanner(
    crash: TrackerLastCrash,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopyCrash: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.destructive.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tracker_last_crash_banner")
            .clickable(onClick = onToggle),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = "Crash terakhir",
                    tint = colors.destructive,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Crash Terakhir (${formatTrackerTime(crash.timestampMs)}) • thread=${crash.threadName}",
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
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Tutup detail crash" else "Lihat detail crash",
                    tint = colors.destructive,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.card.copy(alpha = 0.9f), RoundedCornerShape(8.dp))
                        .padding(8.dp)
                        .testTag("tracker_last_crash_details"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Stack Trace & Breadcrumbs (${crash.recentEvents.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.destructive,
                        )
                        TextButton(
                            onClick = onCopyCrash,
                            modifier = Modifier.testTag("tracker_copy_crash_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Salin detail crash",
                                tint = colors.destructive,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text("Salin Crash", fontSize = 11.sp, color = colors.destructive)
                        }
                    }
                    if (crash.stackTrace.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = crash.stackTrace,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.sp,
                                color = colors.destructive.copy(alpha = 0.95f),
                            )
                        }
                    }
                    if (crash.recentEvents.isNotEmpty()) {
                        HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                for (ev in crash.recentEvents.asReversed().take(8)) {
                                    Text(
                                        text = "${formatTrackerTime(ev.timestampMs)} ${ev.level.label} ${ev.feature.label}/${ev.event}: ${ev.message}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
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
private fun SummaryCounter(
    label: String,
    value: Int,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) color.copy(alpha = 0.18f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, color.copy(alpha = 0.5f)) else null,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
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
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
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
    onCopyEvent: () -> Unit,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val metaLine = buildString {
                            if (event.sessionId.isNotBlank()) append("sid:${event.sessionId}")
                            event.requestId?.takeIf { it.isNotBlank() }?.let {
                                if (isNotEmpty()) append(" · ")
                                append("req:$it")
                            }
                        }
                        Text(
                            text = metaLine.ifBlank { "Detail Event" },
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onCopyEvent,
                            modifier = Modifier.testTag("tracker_copy_event_button_${event.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Salin event",
                                tint = colors.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text("Salin", fontSize = 10.sp, color = colors.primary)
                        }
                    }
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                                    text = st,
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
    val fmt = trackerRowDateFormat.get() ?: SimpleDateFormat("HH:mm:ss", Locale.US)
    return fmt.format(Date(timestampMs))
}

private fun formatEventClipboardText(ev: TrackerEvent): String = buildString {
    appendLine("[${formatTrackerTime(ev.timestampMs)}] ${ev.level.label} ${ev.feature.label}/${ev.event}")
    if (ev.sessionId.isNotBlank()) appendLine("sessionId: ${ev.sessionId}")
    ev.requestId?.takeIf { it.isNotBlank() }?.let { appendLine("requestId: $it") }
    if (ev.httpStatus != null || ev.durationMs != null) {
        appendLine("http=${ev.httpStatus ?: "-"} durationMs=${ev.durationMs ?: "-"}")
    }
    appendLine("message: ${ev.message}")
    if (ev.details.isNotEmpty()) {
        ev.details.forEach { (k, v) -> appendLine("$k: $v") }
    }
    ev.rawPreview?.takeIf { it.isNotBlank() }?.let { appendLine("preview:\n$it") }
    ev.stackTrace?.takeIf { it.isNotBlank() }?.let { appendLine("stackTrace:\n$it") }
}.trim()

private fun formatCrashClipboardText(crash: TrackerLastCrash): String = buildString {
    appendLine("=== Adam Studio Crash Terakhir ===")
    appendLine("Waktu: ${formatTrackerTime(crash.timestampMs)}")
    appendLine("Thread: ${crash.threadName}")
    appendLine("${crash.exceptionClass}: ${crash.message}")
    if (crash.stackTrace.isNotBlank()) {
        appendLine(crash.stackTrace)
    }
    if (crash.recentEvents.isNotEmpty()) {
        appendLine("--- Event Sebelum Crash ---")
        crash.recentEvents.asReversed().take(15).forEach { ev ->
            appendLine("[${formatTrackerTime(ev.timestampMs)}] ${ev.level.label} ${ev.feature.label}/${ev.event}: ${ev.message}")
        }
    }
}.trim()
