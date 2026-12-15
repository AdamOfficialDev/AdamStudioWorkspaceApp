package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AgentAttemptLog
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun BackgroundRunCard(
    messageId: String,
    isStreaming: Boolean,
    hasFinalContent: Boolean,
    isStopped: Boolean,
    errorMessage: String?,
    statusText: String,
    currentAttempt: Int,
    currentRound: Int,
    liveRoundDraft: String,
    attemptLogs: List<AgentAttemptLog>,
    toolEvents: List<ToolTraceItem>,
    thought: String,
    startedAtMs: Long,
    durationMs: Long?,
    onOpenInspector: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current

    var liveElapsedMs by remember(isStreaming, startedAtMs) {
        mutableLongStateOf(
            if (isStreaming && startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else (durationMs ?: 0L),
        )
    }
    LaunchedEffect(isStreaming, startedAtMs) {
        if (isStreaming && startedAtMs > 0L) {
            while (true) {
                liveElapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                delay(1000L)
            }
        } else if (durationMs != null && durationMs > 0L) {
            liveElapsedMs = durationMs
        }
    }

    val errorCount = remember(toolEvents, attemptLogs) {
        val toolErrs = toolEvents.count { it.status == "error" }
        val logErrs = attemptLogs.count { !it.errorSummary.isNullOrBlank() || it.phase == "error" }
        maxOf(toolErrs, logErrs)
    }
    val runningTool = remember(toolEvents) { toolEvents.lastOrNull { it.status == "running" } }
    val doneToolCount = remember(toolEvents) { toolEvents.count { it.status != "running" } }
    val runningCount = remember(toolEvents) { toolEvents.count { it.status == "running" } }

    val isLiveWorking = isStreaming && !hasFinalContent
    val isCompletedClean = !isStreaming && errorMessage.isNullOrBlank() && !isStopped

    val accentColor by animateColorAsState(
        targetValue = when {
            isLiveWorking -> colors.primary
            !errorMessage.isNullOrBlank() -> colors.destructive
            isStopped && !hasFinalContent -> colors.amber
            isCompletedClean -> colors.emerald
            else -> colors.primary
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "bg_run_accent",
    )

    val attemptDisplayCount = maxOf(
        currentAttempt,
        attemptLogs.maxOfOrNull { it.attempt } ?: 1,
    )
    val roundDisplayCount = maxOf(
        attemptLogs.size + if (isLiveWorking) 1 else 0,
        if (toolEvents.isNotEmpty() || thought.isNotBlank()) 1 else 0,
    )

    val formattedElapsed = remember(liveElapsedMs, durationMs, isStreaming) {
        val ms = if (isStreaming) liveElapsedMs else (durationMs ?: liveElapsedMs)
        formatBackgroundDuration(ms)
    }

    // Compact summary pill once final answer is ready (or after streaming ends with content)
    if (!isLiveWorking) {
        val summaryTitle = when {
            !errorMessage.isNullOrBlank() -> "Proses latar belakang gagal"
            isStopped && !hasFinalContent -> "Proses latar belakang terjeda"
            else -> "Proses latar belakang selesai"
        }
        val summaryMeta = buildList {
            if (formattedElapsed.isNotBlank()) add(formattedElapsed)
            if (attemptDisplayCount > 1) add("$attemptDisplayCount percobaan")
            if (roundDisplayCount > 0) add("$roundDisplayCount tahap")
            if (toolEvents.isNotEmpty()) add("${toolEvents.size} tool")
        }.joinToString(" • ")

        StudioInteractiveSurface(
            onClick = onOpenInspector,
            shape = RoundedCornerShape(14.dp),
            color = colors.cardElevated.copy(alpha = 0.85f),
            borderColor = accentColor.copy(alpha = 0.36f),
            pressedBorderColor = accentColor.copy(alpha = 0.72f),
            pressedScale = 0.985f,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("background_run_card_$messageId"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = accentColor, alpha = 0.45f, height = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .background(accentColor.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                            .border(0.9.dp, accentColor.copy(alpha = 0.34f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when {
                                !errorMessage.isNullOrBlank() -> Icons.Filled.Error
                                isStopped && !hasFinalContent -> Icons.Filled.Schedule
                                else -> Icons.Filled.CheckCircle
                            },
                            contentDescription = summaryTitle,
                            tint = accentColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = summaryTitle,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (summaryMeta.isNotBlank()) {
                            Text(
                                text = summaryMeta,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accentColor.copy(alpha = 0.12f),
                        border = BorderStroke(0.9.dp, accentColor.copy(alpha = 0.32f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = "Lihat Proses",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp,
                                color = accentColor,
                            )
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    // Active Live Background Run Card (Emergent-style calm live activity surface)
    val liveHeadline = buildString {
        append("Bekerja di latar belakang")
        if (attemptDisplayCount > 1) {
            append(" • Percobaan $attemptDisplayCount")
        } else if (currentRound > 1) {
            append(" • Putaran $currentRound")
        }
    }
    val liveActivityLine = when {
        runningTool != null -> "${runningTool.name}(${runningTool.argsSummary.ifBlank { "…" }})"
        statusText.isNotBlank() -> statusText
        liveRoundDraft.isNotBlank() -> liveRoundDraft.trim().lineSequence().lastOrNull().orEmpty().take(90)
        else -> "Menganalisis & mengeksekusi langkah di latar belakang…"
    }

    StudioInteractiveSurface(
        onClick = onOpenInspector,
        shape = RoundedCornerShape(18.dp),
        color = colors.cardElevated,
        borderColor = accentColor.copy(alpha = 0.52f),
        pressedBorderColor = accentColor.copy(alpha = 0.85f),
        pressedScale = 0.985f,
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("background_run_card_$messageId"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.14f),
                                accentColor.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.2f, 0f),
                            radius = size.width * 0.72f,
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.2f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = accentColor, alpha = 0.85f, height = 1.5.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = density.cardPadding, vertical = density.compactPadding + 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(accentColor.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                .border(1.dp, accentColor.copy(alpha = 0.36f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = accentColor,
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
                                PulsingStatusDot(color = accentColor, active = true, size = 6.dp)
                                Text(
                                    text = liveHeadline,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                            Text(
                                text = liveActivityLine,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = if (runningTool != null) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                                fontSize = 11.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accentColor.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.42f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Lihat Proses",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accentColor,
                                )
                                Icon(
                                    imageVector = Icons.Filled.ChevronRight,
                                    contentDescription = "Buka aktivitas latar belakang",
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    // Bottom telemetry pills row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (formattedElapsed.isNotBlank()) {
                            BackgroundMetricBadge(
                                text = formattedElapsed,
                                accent = colors.mutedForeground,
                            )
                        }
                        if (toolEvents.isNotEmpty()) {
                            BackgroundMetricBadge(
                                text = "$doneToolCount/${toolEvents.size} tool",
                                accent = if (runningCount >= 2) colors.violet else colors.emerald,
                            )
                        }
                        if (attemptLogs.isNotEmpty()) {
                            BackgroundMetricBadge(
                                text = "${attemptLogs.size} log tahap",
                                accent = colors.primary,
                            )
                        }
                        if (errorCount > 0) {
                            BackgroundMetricBadge(
                                text = "$errorCount koreksi",
                                accent = colors.amber,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Icon(
                            imageVector = Icons.Filled.Build,
                            contentDescription = null,
                            tint = colors.mutedForeground.copy(alpha = 0.6f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundMetricBadge(
    text: String,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.3f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            color = accent,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
        )
    }
}

internal fun formatBackgroundDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val totalSec = (ms / 1000L).toInt()
    val mins = totalSec / 60
    val secs = totalSec % 60
    return if (mins > 0) {
        String.format(Locale.US, "%d:%02d", mins, secs)
    } else {
        "${secs}s"
    }
}
