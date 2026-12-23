package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay

@Composable
fun ToolTraceCard(
    events: List<ToolTraceItem>,
    isInspectorExpanded: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val haptic = LocalHapticFeedback.current
    val runningCount = remember(events) { events.count { it.status == "running" } }
    val hasRunning = runningCount > 0
    val errorCount = remember(events) { events.count { it.status == "error" } }
    val cacheHits = remember(events) { events.count { it.cached } }
    val totalDurationMs = remember(events) { events.mapNotNull { it.durationMs }.sum() }

    var expanded by remember(hasRunning, isInspectorExpanded) { mutableStateOf(hasRunning || isInspectorExpanded) }
    var activeFilter by remember { mutableStateOf(ToolTraceFilter.ALL) }
    val expandedDiffIds = remember { mutableStateMapOf<String, Boolean>() }
    val expandedResultIds = remember { mutableStateMapOf<String, Boolean>() }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "tool_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_chevron",
    )

    val activeEvent = remember(events) { events.lastOrNull { it.status == "running" } ?: events.lastOrNull() }
    val activeMeta = activeEvent?.let { rememberToolVisualMeta(it.name) }
    val cardAccent = when {
        errorCount > 0 && !hasRunning -> colors.destructive
        hasRunning && activeMeta != null -> activeMeta.accent
        else -> colors.emerald
    }
    val borderTint by animateColorAsState(
        targetValue = when {
            hasRunning -> cardAccent.copy(alpha = 0.48f)
            errorCount > 0 -> colors.destructive.copy(alpha = 0.38f)
            expanded -> cardAccent.copy(alpha = 0.28f)
            else -> colors.border.copy(alpha = 0.52f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_border",
    )

    val isGitHubTrace = remember(events) {
        events.any { it.name.contains("github", ignoreCase = true) || it.name.contains("repo", ignoreCase = true) }
    }
    val doneCount = remember(events) { events.count { it.status != "running" } }

    val metaByEventId = events.associate { it.id to rememberToolVisualMeta(it.name) }

    val breakdownSummary = remember(events, metaByEventId) {
        val reads = events.count { metaByEventId[it.id]?.category == ToolTraceCategory.READ }
        val writes = events.count { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
        val checks = events.count { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
        listOfNotNull(
            reads.takeIf { it > 0 }?.let { "$it baca" },
            writes.takeIf { it > 0 }?.let { "$it edit" },
            checks.takeIf { it > 0 }?.let { "$it verif/VM" },
        ).joinToString(" • ")
    }

    val filteredEvents = remember(events, activeFilter, metaByEventId) {
        when (activeFilter) {
            ToolTraceFilter.ALL -> events
            ToolTraceFilter.EDIT -> events.filter { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
            ToolTraceFilter.VERIFY -> events.filter { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
            ToolTraceFilter.ERROR -> events.filter { it.status == "error" }
        }
    }

    val traceScrollState = rememberScrollState()
    val canScrollUp by remember { derivedStateOf { traceScrollState.value > 4 } }
    val canScrollDown by remember { derivedStateOf { traceScrollState.value < traceScrollState.maxValue - 4 } }

    LaunchedEffect(events.size, activeEvent?.status, expanded) {
        if (expanded && hasRunning && activeFilter == ToolTraceFilter.ALL && traceScrollState.maxValue > 0) {
            delay(65)
            traceScrollState.animateScrollTo(traceScrollState.maxValue)
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (colors.isDark) colors.card.copy(alpha = 0.68f) else colors.card,
        border = BorderStroke(if (colors.isDark) 0.75.dp else 1.dp, borderTint),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(14.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (hasRunning) {
                StudioGradientHairline(
                    accent = cardAccent,
                    alpha = 0.6f,
                    height = 1.dp,
                )
            }

            // Header clickable row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = density.cardPadding - 2.dp, vertical = density.compactPadding)
                    .testTag("tool_trace_header_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .background(cardAccent.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                            .border(1.dp, cardAccent.copy(alpha = 0.3f), RoundedCornerShape(9.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = cardAccent,
                            )
                        } else {
                            Icon(
                                imageVector = if (isGitHubTrace) Icons.Filled.FolderOpen else (activeMeta?.icon ?: Icons.Filled.Terminal),
                                contentDescription = null,
                                tint = cardAccent,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = when {
                                    runningCount >= 2 -> "Eksekusi Paralel…"
                                    hasRunning && activeMeta != null -> "${activeMeta.verb}…"
                                    isGitHubTrace -> "GitHub Workspace Trace"
                                    else -> "Aktivitas Workspace & Agent"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            TraceMetricPill(
                                text = "$doneCount/${events.size}",
                                accent = cardAccent,
                            )
                            if (runningCount >= 2) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.violet.copy(alpha = 0.14f),
                                    border = BorderStroke(0.9.dp, colors.violet.copy(alpha = 0.35f)),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        PulsingStatusDot(color = colors.violet, active = true, size = 4.5.dp)
                                        Text(
                                            text = "PARALEL ${runningCount}x",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 8.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.violet,
                                        )
                                    }
                                }
                            }
                            if (totalDurationMs > 0L && !hasRunning) {
                                TraceMetricPill(
                                    text = formatToolDuration(totalDurationMs),
                                    accent = colors.mutedForeground,
                                )
                            }
                            if (cacheHits > 0) {
                                TraceMetricPill(
                                    text = "$cacheHits cache",
                                    accent = colors.primary,
                                )
                            }
                        }

                        val subtext = when {
                            hasRunning && activeEvent != null ->
                                "${activeEvent.name}(${activeEvent.argsSummary.ifBlank { "…" }})"
                            errorCount > 0 ->
                                "$errorCount step bermasalah • ${breakdownSummary.ifBlank { "${events.size} panggilan tool" }}"
                            breakdownSummary.isNotBlank() -> breakdownSummary
                            else -> "${events.size} panggilan tool selesai"
                        }
                        Text(
                            text = subtext,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = if (hasRunning) JetBrainsMonoFontFamily else MaterialTheme.typography.labelSmall.fontFamily,
                            fontSize = 10.5.sp,
                            color = if (errorCount > 0 && !hasRunning) colors.destructive else colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

                Surface(
                    shape = CircleShape,
                    color = colors.secondary,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.size(26.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "Toggle tool trace",
                            tint = colors.mutedForeground,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRot),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = density.compactPadding,
                            end = density.compactPadding,
                            bottom = density.compactPadding,
                        ),
                    verticalArrangement = Arrangement.spacedBy(density.compactPadding * 0.6f),
                ) {
                    // Filter Chips Bar when multiple steps or errors exist
                    if (events.size >= 4 || errorCount > 0) {
                        val filters = buildList {
                            add(ToolTraceFilter.ALL)
                            if (events.any { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }) {
                                add(ToolTraceFilter.EDIT)
                            }
                            if (events.any { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }) {
                                add(ToolTraceFilter.VERIFY)
                            }
                            if (errorCount > 0) {
                                add(ToolTraceFilter.ERROR)
                            }
                        }
                        if (filters.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                filters.forEach { filter ->
                                    val selected = activeFilter == filter
                                    val chipAccent = if (filter == ToolTraceFilter.ERROR) colors.destructive else cardAccent
                                    val chipCount = when (filter) {
                                        ToolTraceFilter.ALL -> events.size
                                        ToolTraceFilter.EDIT -> events.count { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
                                        ToolTraceFilter.VERIFY -> events.count { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
                                        ToolTraceFilter.ERROR -> errorCount
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (selected) chipAccent.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.65f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) chipAccent.copy(alpha = 0.55f) else colors.border.copy(alpha = 0.75f),
                                        ),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable(role = Role.Tab) { activeFilter = filter }
                                            .testTag(filter.testTag),
                                    ) {
                                        Text(
                                            text = "${filter.label} ($chipCount)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) chipAccent else colors.mutedForeground,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isInspectorExpanded) {
                                        Modifier.heightIn(max = 2000.dp)
                                    } else {
                                        Modifier.heightIn(max = 260.dp)
                                    },
                                ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .studioVerticalScrollbar(
                                        scrollState = traceScrollState,
                                        thumbColor = cardAccent,
                                        endPadding = 3.dp,
                                    )
                                    .verticalScroll(traceScrollState)
                                    .padding(
                                        start = 8.dp,
                                        end = if (traceScrollState.maxValue > 0) 12.dp else 8.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                filteredEvents.forEachIndexed { idx, ev ->
                                    val meta = metaByEventId[ev.id] ?: rememberToolVisualMeta(ev.name)
                                    val isRunningStep = ev.status == "running"
                                    val isErrorStep = ev.status == "error"
                                    val stepColor = when {
                                        isRunningStep -> meta.accent
                                        isErrorStep -> colors.destructive
                                        else -> meta.accent
                                    }
                                    val isResultExpanded = expandedResultIds[ev.id] == true
                                    val hasLongResult = (ev.resultSummary?.length ?: 0) > 85 ||
                                        (ev.resultSummary?.contains('\n') == true)

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(IntrinsicSize.Min),
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        // Timeline Rail + Node
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .width(20.dp)
                                                .fillMaxHeight(),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(top = 6.dp)
                                                    .size(20.dp)
                                                    .background(stepColor.copy(alpha = 0.14f), CircleShape)
                                                    .border(0.8.dp, stepColor.copy(alpha = 0.32f), CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                when {
                                                    isRunningStep -> CircularProgressIndicator(
                                                        modifier = Modifier.size(12.dp),
                                                        strokeWidth = 1.8.dp,
                                                        color = meta.accent,
                                                    )
                                                    isErrorStep -> Icon(
                                                        imageVector = Icons.Filled.Error,
                                                        contentDescription = null,
                                                        tint = colors.destructive,
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                    else -> Icon(
                                                        imageVector = meta.icon,
                                                        contentDescription = null,
                                                        tint = meta.accent,
                                                        modifier = Modifier.size(12.dp),
                                                    )
                                                }
                                            }
                                            if (idx < filteredEvents.lastIndex) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(1.5.dp)
                                                        .weight(1f)
                                                        .padding(top = 3.dp)
                                                        .background(stepColor.copy(alpha = 0.25f), CircleShape),
                                                )
                                            }
                                        }

                                        // Step Card
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = when {
                                                isRunningStep -> meta.accent.copy(alpha = 0.09f)
                                                isErrorStep -> colors.destructive.copy(alpha = 0.08f)
                                                else -> colors.card.copy(alpha = 0.78f)
                                            },
                                            border = BorderStroke(
                                                width = 0.9.dp,
                                                color = when {
                                                    isRunningStep -> meta.accent.copy(alpha = 0.45f)
                                                    isErrorStep -> colors.destructive.copy(alpha = 0.4f)
                                                    else -> colors.border.copy(alpha = 0.65f)
                                                },
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .then(
                                                    if (hasLongResult) {
                                                        Modifier
                                                            .clickable {
                                                                expandedResultIds[ev.id] = !isResultExpanded
                                                            }
                                                            .testTag("tool_result_toggle_${ev.id}")
                                                    } else {
                                                        Modifier
                                                    },
                                                ),
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(
                                                    horizontal = density.compactPadding,
                                                    vertical = density.rowPaddingV - 1.dp,
                                                ),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                        modifier = Modifier.weight(1f),
                                                    ) {
                                                        Surface(
                                                            shape = RoundedCornerShape(5.dp),
                                                            color = stepColor.copy(alpha = 0.15f),
                                                            border = BorderStroke(0.8.dp, stepColor.copy(alpha = 0.35f)),
                                                        ) {
                                                            Text(
                                                                text = meta.badge,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 8.5.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = stepColor,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                                            )
                                                        }
                                                        if (ev.cached) {
                                                            Surface(
                                                                shape = RoundedCornerShape(4.dp),
                                                                color = colors.primary.copy(alpha = 0.14f),
                                                                border = BorderStroke(0.7.dp, colors.primary.copy(alpha = 0.35f)),
                                                            ) {
                                                                Text(
                                                                    text = "CACHE",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    fontFamily = JetBrainsMonoFontFamily,
                                                                    fontSize = 8.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = colors.primary,
                                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                                )
                                                            }
                                                        }
                                                        Text(
                                                            text = ev.argsSummary.ifBlank { ev.name },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = colors.foreground,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }

                                                    ev.durationMs?.let { ms ->
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(
                                                            text = formatToolDuration(ms),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 9.5.sp,
                                                            color = colors.mutedForeground,
                                                        )
                                                    }
                                                }

                                                if (ev.argsSummary.isNotBlank()) {
                                                    Text(
                                                        text = "#${idx + 1} • ${ev.name}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.5.sp,
                                                        color = colors.mutedForeground.copy(alpha = 0.8f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }

                                                ev.resultSummary?.takeIf { it.isNotBlank() }?.let { res ->
                                                    Text(
                                                        text = res,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontSize = 11.sp,
                                                            lineHeight = 15.sp,
                                                        ),
                                                        color = if (isErrorStep) colors.destructive else colors.mutedForeground,
                                                        maxLines = if (isResultExpanded) Int.MAX_VALUE else 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    if (hasLongResult) {
                                                        Text(
                                                            text = if (isResultExpanded) "Ringkas output" else "Ketuk untuk output penuh",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 9.sp,
                                                            color = stepColor.copy(alpha = 0.85f),
                                                        )
                                                    }
                                                }

                                                val diffLines = ev.diffLines.orEmpty()
                                                if (diffLines.isNotEmpty()) {
                                                    val isDiffExpanded = expandedDiffIds[ev.id] == true
                                                    Spacer(Modifier.height(2.dp))
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        StudioInteractiveSurface(
                                                            onClick = { expandedDiffIds[ev.id] = !isDiffExpanded },
                                                            shape = RoundedCornerShape(7.dp),
                                                            color = colors.secondary,
                                                            borderColor = if (isDiffExpanded) colors.primary.copy(alpha = 0.45f) else colors.border,
                                                            pressedScale = 0.96f,
                                                            modifier = Modifier.testTag("tool_diff_toggle_${ev.id}"),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                            ) {
                                                                Icon(
                                                                    imageVector = if (isDiffExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                                                    contentDescription = "Toggle diff file",
                                                                    tint = colors.primary,
                                                                    modifier = Modifier.size(13.dp),
                                                                )
                                                                Text(
                                                                    text = if (isDiffExpanded) "Tutup Diff" else "Lihat Diff",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    fontSize = 10.sp,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = colors.foreground,
                                                                )
                                                                if (ev.diffAdded > 0) {
                                                                    Text(
                                                                        text = "+${ev.diffAdded}",
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 9.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = colors.emerald,
                                                                    )
                                                                }
                                                                if (ev.diffRemoved > 0) {
                                                                    Text(
                                                                        text = "-${ev.diffRemoved}",
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 9.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = colors.destructive,
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }

                                                    AnimatedVisibility(
                                                        visible = isDiffExpanded,
                                                        enter = fadeIn(tween(140)) + expandVertically(),
                                                        exit = fadeOut(tween(100)) + shrinkVertically(),
                                                    ) {
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = colors.codeBackground,
                                                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 4.dp),
                                                        ) {
                                                            Column(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .horizontalScroll(rememberScrollState())
                                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                                verticalArrangement = Arrangement.spacedBy(1.dp),
                                                            ) {
                                                                diffLines.forEach { dLine ->
                                                                    val lineBg = when {
                                                                        dLine.startsWith("+") -> colors.emerald.copy(alpha = 0.14f)
                                                                        dLine.startsWith("-") -> colors.destructive.copy(alpha = 0.15f)
                                                                        dLine.startsWith("@@") -> colors.primary.copy(alpha = 0.10f)
                                                                        else -> Color.Transparent
                                                                    }
                                                                    val lineFg = when {
                                                                        dLine.startsWith("+") -> colors.emerald
                                                                        dLine.startsWith("-") -> colors.destructive
                                                                        dLine.startsWith("@@") -> colors.primary
                                                                        else -> colors.mutedForeground
                                                                    }
                                                                    Text(
                                                                        text = dLine,
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 10.sp,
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
                                }
                            }

                            if (canScrollUp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(14.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(colors.background.copy(alpha = 0.9f), Color.Transparent),
                                            ),
                                        ),
                                )
                            }
                            if (canScrollDown) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(16.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, colors.background.copy(alpha = 0.92f)),
                                            ),
                                        ),
                                )
                            }
                        }
                    }

                    if (traceScrollState.maxValue > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Gulir untuk melihat semua ${filteredEvents.size} step",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground.copy(alpha = 0.8f),
                            )
                            val pct by remember(traceScrollState) {
                                derivedStateOf {
                                    val max = traceScrollState.maxValue
                                    if (max <= 0) 0 else ((traceScrollState.value.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                                }
                            }
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = cardAccent.copy(alpha = 0.9f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TraceMetricPill(
    text: String,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(0.9.dp, accent.copy(alpha = 0.28f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
        )
    }
}
