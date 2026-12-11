package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun ThinkingCard(
    thought: String,
    isStreaming: Boolean,
    durationMs: Long? = null,
    messageId: String = "thought",
    onOpenArtifact: (ArtifactItem) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }
    var copiedThought by remember { mutableStateOf(false) }

    LaunchedEffect(copiedThought) {
        if (copiedThought) {
            delay(1800)
            copiedThought = false
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "thinking_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_chevron",
    )
    val borderTint by animateColorAsState(
        targetValue = when {
            isStreaming -> colors.primary.copy(alpha = 0.58f)
            expanded -> colors.primary.copy(alpha = 0.36f)
            else -> colors.border
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_border",
    )

    val badgeLabel = remember(durationMs, thought.length, isStreaming) {
        when {
            isStreaming -> "Live"
            durationMs != null && durationMs > 0L -> String.format(Locale.US, "%.1fs", durationMs / 1000.0)
            else -> "${StudioFormatUtils.formatCompactTokens(StudioFormatUtils.estimateTokens(thought))} tok"
        }
    }

    val thoughtScrollState = rememberScrollState()
    val canScrollUp by remember { derivedStateOf { thoughtScrollState.value > 4 } }
    val canScrollDown by remember { derivedStateOf { thoughtScrollState.value < thoughtScrollState.maxValue - 4 } }

    LaunchedEffect(thought.length, isStreaming, expanded) {
        if (expanded && isStreaming && thoughtScrollState.maxValue > 0) {
            delay(65)
            thoughtScrollState.scrollTo(thoughtScrollState.maxValue)
        }
    }

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderTint),
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(15.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = density.cardPadding - 2.dp, vertical = density.compactPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .background(colors.primary.copy(alpha = 0.14f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Psychology,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = if (isStreaming) "Reasoning Process…" else "Reasoning Process",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.background.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, if (isStreaming) colors.primary.copy(alpha = 0.35f) else colors.border),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (isStreaming) {
                                PulsingStatusDot(color = colors.primary, active = true, size = 5.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Schedule,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = if (isStreaming) colors.primary else colors.mutedForeground,
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (expanded) {
                        StudioAnimatedCopyPill(
                            copied = copiedThought,
                            idleLabel = "Salin",
                            copiedLabel = "Tersalin",
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("reasoning", thought.trim()))
                                copiedThought = true
                            },
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.size(26.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = "Toggle reasoning",
                                tint = colors.mutedForeground,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(chevronRot),
                            )
                        }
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
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp, max = 260.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .studioVerticalScrollbar(
                                        scrollState = thoughtScrollState,
                                        thumbColor = colors.primary,
                                        endPadding = 3.dp,
                                    )
                                    .verticalScroll(thoughtScrollState)
                                    .padding(start = 11.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 3.dp)
                                        .width(2.5.dp)
                                        .height(22.dp)
                                        .background(colors.primary.copy(alpha = 0.52f), CircleShape),
                                )
                                MarkdownRenderer(
                                    markdown = thought.trim(),
                                    messageId = "$messageId-thought",
                                    onOpenArtifact = onOpenArtifact,
                                    compact = true,
                                    baseColor = colors.mutedForeground,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            if (canScrollUp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(16.dp)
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
                                        .height(18.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, colors.background.copy(alpha = 0.92f)),
                                            ),
                                        ),
                                )
                            }
                        }
                    }

                    if (thoughtScrollState.maxValue > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Gulir panel untuk baca reasoning lengkap",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground.copy(alpha = 0.78f),
                            )
                            val pct by remember(thoughtScrollState) {
                                derivedStateOf {
                                    val max = thoughtScrollState.maxValue
                                    if (max <= 0) 0 else ((thoughtScrollState.value.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                                }
                            }
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.primary.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
            }
        }
    }
}
