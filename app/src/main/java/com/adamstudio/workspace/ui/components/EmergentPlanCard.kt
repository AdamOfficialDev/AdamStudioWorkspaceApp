package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity

@Composable
fun EmergentPlanCard(
    plan: EmergentPlan,
    hasWorkspaceFiles: Boolean,
    onOpenIde: () -> Unit,
    isStreaming: Boolean = false,
    isInterrupted: Boolean = false,
    onContinuePlan: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current

    val isPlanIncomplete = plan.status.lowercase() in setOf("planning", "building", "verifying")
    val isLivePhase = isStreaming && isPlanIncomplete
    val isPausedPhase = !isStreaming && isInterrupted && isPlanIncomplete
    var userContractOverride by remember { mutableStateOf<Boolean?>(null) }
    val contractExpanded = userContractOverride ?: plan.tasks.isEmpty()

    val statusAccent by animateColorAsState(
        targetValue = when {
            isPausedPhase -> colors.amber
            plan.status.equals("ready", ignoreCase = true) -> colors.emerald
            plan.status.equals("verifying", ignoreCase = true) -> colors.amber
            plan.status.equals("building", ignoreCase = true) -> colors.primary
            plan.status.equals("error", ignoreCase = true) -> colors.destructive
            else -> colors.violet
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_status_accent",
    )
    val statusBadgeText = when {
        isPausedPhase -> "TERJEDA"
        plan.status.equals("ready", ignoreCase = true) -> "READY"
        plan.status.equals("verifying", ignoreCase = true) -> "VERIFYING"
        plan.status.equals("building", ignoreCase = true) -> "BUILDING"
        plan.status.equals("error", ignoreCase = true) -> "ERROR"
        else -> "PLANNING"
    }

    val totalTasks = plan.tasks.size
    val doneTasks = remember(plan.tasks) { plan.tasks.count { it.status == "completed" } }
    val rawProgress = remember(plan.tasks, plan.status) {
        when {
            plan.status.equals("ready", ignoreCase = true) -> 1f
            totalTasks > 0 -> {
                val weighted = plan.tasks.sumOf {
                    when (it.status) {
                        "completed" -> 1.0
                        "in_progress" -> 0.45
                        else -> 0.0
                    }
                }
                (weighted / totalTasks.toDouble()).toFloat().coerceIn(0.06f, 1f)
            }
            plan.status.equals("verifying", ignoreCase = true) -> 0.78f
            plan.status.equals("building", ignoreCase = true) -> 0.46f
            else -> 0.16f
        }
    }
    val progressAnim by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_progress",
    )
    val percentLabel = (progressAnim * 100f).toInt().coerceIn(0, 100)
    val activePhaseIdx = when (plan.status.lowercase()) {
        "ready" -> 3
        "verifying" -> 2
        "building" -> 1
        else -> 0
    }
    val updatedLabel = remember(plan.updatedAt) {
        if (plan.updatedAt > 0L) StudioFormatUtils.formatRelativeShort(plan.updatedAt) else null
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    statusAccent.copy(alpha = 0.52f),
                    colors.border,
                    colors.border.copy(alpha = 0.75f),
                ),
            ),
        ),
        shadowElevation = if (colors.isDark) 8.dp else 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                statusAccent.copy(alpha = 0.13f),
                                statusAccent.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.25f, 0f),
                            radius = size.width * 0.7f,
                        ),
                        radius = size.width * 0.7f,
                        center = Offset(size.width * 0.25f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = statusAccent, alpha = 0.9f, height = 1.5.dp)
                Column(
                    modifier = Modifier.padding(density.cardPadding + 1.dp),
                    verticalArrangement = Arrangement.spacedBy(density.itemSpacing),
                ) {
                    // 1. Full-Width Hero Header (never squeezed by action buttons)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(modifier = Modifier.size(42.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                statusAccent.copy(alpha = 0.24f),
                                                statusAccent.copy(alpha = 0.08f),
                                            ),
                                        ),
                                        RoundedCornerShape(13.dp),
                                    )
                                    .border(1.dp, statusAccent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (plan.status == "ready") Icons.Filled.CheckCircle else Icons.Filled.RocketLaunch,
                                    contentDescription = null,
                                    tint = statusAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (isLivePhase) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp),
                                ) {
                                    PulsingStatusDot(color = statusAccent, active = true, size = 7.dp)
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                                    Text(
                                        text = "EMERGENT PLAN",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = statusAccent,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = statusAccent.copy(alpha = 0.14f),
                                        border = BorderStroke(0.85.dp, statusAccent.copy(alpha = 0.36f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isLivePhase) {
                                                PulsingStatusDot(color = statusAccent, active = true, size = 5.dp)
                                            }
                                            Text(
                                                text = statusBadgeText,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = statusAccent,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                                if (!updatedLabel.isNullOrBlank()) {
                                    Text(
                                        text = updatedLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        color = colors.mutedForeground.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            Text(
                                text = plan.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // 1b. Dedicated Full-Width Action Bar (no title truncation on narrow viewports)
                    val showContinue = isPausedPhase && onContinuePlan != null
                    if (showContinue || hasWorkspaceFiles) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (showContinue && onContinuePlan != null) {
                                StudioInteractiveSurface(
                                    onClick = onContinuePlan,
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.emerald.copy(alpha = 0.15f),
                                    borderColor = colors.emerald.copy(alpha = 0.52f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("plan_card_continue_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Lanjutkan tahap build plan",
                                            tint = colors.emerald,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = "Lanjutkan",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.emerald,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            if (hasWorkspaceFiles) {
                                val ideGradientEnd = remember(colors.emerald, colors.primary) {
                                    lerp(colors.emerald, colors.primary, 0.28f)
                                }
                                StudioInteractiveSurface(
                                    onClick = onOpenIde,
                                    shape = RoundedCornerShape(11.dp),
                                    color = Color.Transparent,
                                    borderColor = colors.emerald.copy(alpha = 0.68f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .background(
                                            Brush.horizontalGradient(listOf(colors.emerald, ideGradientEnd)),
                                            RoundedCornerShape(11.dp),
                                        )
                                        .testTag("plan_card_open_ide_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Code,
                                            contentDescription = null,
                                            tint = colors.primaryForeground,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = "Buka IDE",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primaryForeground,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Summary Block
                    if (plan.summary.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(11.dp),
                            color = colors.background.copy(alpha = 0.52f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MarkdownInlineText(
                                text = plan.summary,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            )
                        }
                    }

                    // 3. Tech Stack Chips
                    if (plan.stack.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            plan.stack.forEachIndexed { idx, tech ->
                                val dotColor = when (idx % 3) {
                                    0 -> statusAccent
                                    1 -> colors.primary
                                    else -> colors.violet
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.background.copy(alpha = 0.78f),
                                    border = BorderStroke(1.dp, colors.border),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .background(dotColor, CircleShape),
                                        )
                                        Text(
                                            text = tech,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.foreground.copy(alpha = 0.9f),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3b. Collapsible Architecture Contract Accordion
                    EmergentPlanContractAccordion(
                        plan = plan,
                        expanded = contractExpanded,
                        onToggle = { userContractOverride = !contractExpanded },
                    )

                    // 4. Progress Track + Connected 4-Stage Pipeline Stepper
                    EmergentPlanPipelineSection(
                        plan = plan,
                        statusAccent = statusAccent,
                        isLivePhase = isLivePhase,
                        progressAnim = progressAnim,
                        percentLabel = percentLabel,
                        doneTasks = doneTasks,
                        totalTasks = totalTasks,
                        activePhaseIdx = activePhaseIdx,
                    )

                    // 5. Scrollable Task Timeline with Telemetry Strip & Left Accent Rail
                    EmergentPlanTaskTimeline(
                        plan = plan,
                        statusAccent = statusAccent,
                        isLivePhase = isLivePhase,
                        isPausedPhase = isPausedPhase,
                    )
                }
            }
        }
    }
}
