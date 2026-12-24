package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.StarterPromptItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity

@Composable
internal fun WelcomeSectionLabel(
    title: String,
    trailing: String,
    trailingAccent: Color,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.5.sp,
            letterSpacing = 0.9.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.mutedForeground,
        )
        Text(
            text = trailing,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = trailingAccent,
        )
    }
}

/**
 * Segmented mode selector tab inside the unified studio mode dock (Chat | E1 | Reanimate).
 */
@Composable
internal fun WorkspaceModeCard(
    title: String,
    subtitle: String,
    badge: String,
    selected: Boolean,
    accent: Color,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "mode_triad_scale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> accent.copy(alpha = if (colors.isDark) 0.18f else 0.13f)
            pressed -> colors.secondary.copy(alpha = 0.72f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_triad_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.55f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_triad_border",
    )
    val iconColor by animateColorAsState(
        targetValue = if (selected) accent else colors.mutedForeground,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_triad_icon",
    )

    Surface(
        shape = RoundedCornerShape(13.dp),
        color = bgColor,
        border = if (selected) BorderStroke(1.dp, borderColor) else null,
        modifier = modifier
            .heightIn(min = 48.dp)
            .scale(scale)
            .clip(RoundedCornerShape(13.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(
                        color = if (selected) accent.copy(alpha = 0.20f) else colors.secondary.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = "$subtitle ($badge)",
                    tint = iconColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.foreground else colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Architectural horizontal quick-launch bento tile (IDE, GitHub, Impor, Perintah) with 48dp+ target.
 */
@Composable
internal fun WorkspaceUtilityTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "utility_dock_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            pressed -> if (colors.isDark) accent.copy(alpha = 0.14f) else colors.secondary
            colors.isDark -> colors.card.copy(alpha = 0.84f)
            else -> colors.card
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "utility_dock_bg",
    )

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = bg,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    when {
                        pressed -> accent.copy(alpha = 0.65f)
                        colors.isDark -> Color.White.copy(alpha = 0.10f)
                        else -> colors.border
                    },
                    if (pressed) accent.copy(alpha = 0.4f) else colors.border,
                ),
            ),
        ),
        shadowElevation = 0.dp,
        modifier = modifier
            .heightIn(min = 54.dp)
            .scale(scale)
            .clip(RoundedCornerShape(15.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(accent.copy(alpha = 0.13f), RoundedCornerShape(10.dp))
                    .border(0.75.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = subtitle,
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.5.sp,
                    color = colors.mutedForeground.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Editorial starter blueprint card with spacious 2-line description, crisp mode tag, and 48dp prefill button.
 */
@Composable
internal fun StarterPromptCard(
    item: StarterPromptItem,
    onSend: () -> Unit,
    onPrefill: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val accent = when {
        item.builderMode == BuilderMode.EMERGENT -> colors.emerald
        item.builderMode == BuilderMode.REANIMATE || item.category == "reanimate" -> colors.violet
        item.builderMode == BuilderMode.HARNESS_BUILDER -> colors.amber
        item.category == "agentic" -> colors.violet
        else -> colors.primary
    }
    val icon = when {
        item.builderMode == BuilderMode.EMERGENT -> Icons.Filled.RocketLaunch
        item.builderMode == BuilderMode.REANIMATE || item.category == "reanimate" -> Icons.Filled.MovieCreation
        item.builderMode == BuilderMode.HARNESS_BUILDER -> Icons.Filled.AccountTree
        item.category == "design" -> Icons.Filled.Layers
        else -> Icons.Filled.Code
    }
    val modeLabel = when (item.builderMode) {
        BuilderMode.EMERGENT -> "E1"
        BuilderMode.REANIMATE -> "REM"
        BuilderMode.HARNESS_BUILDER -> "HRN"
        BuilderMode.CHAT -> when (item.category) {
            "design" -> "Desain"
            "build" -> "Build"
            "coding" -> "Kode"
            "agentic" -> "Agen"
            else -> "Chat"
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.982f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "starter_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            pressed -> colors.secondary
            colors.isDark -> colors.card.copy(alpha = 0.82f)
            else -> colors.card
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "starter_bg",
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    when {
                        pressed -> accent.copy(alpha = 0.58f)
                        colors.isDark -> Color.White.copy(alpha = 0.08f)
                        else -> colors.border
                    },
                    if (pressed) accent.copy(alpha = 0.38f) else colors.border,
                ),
            ),
        ),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSend()
            }
            .testTag("starter_card_${item.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = LocalStudioDensity.current.cardPadding - 1.dp,
                    end = 6.dp,
                    top = LocalStudioDensity.current.compactPadding + 2.dp,
                    bottom = LocalStudioDensity.current.compactPadding + 2.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(accent.copy(alpha = 0.13f), RoundedCornerShape(11.dp))
                    .border(0.75.dp, accent.copy(alpha = 0.24f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = accent.copy(alpha = 0.13f),
                    ) {
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                        )
                    }
                }
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = 16.5.sp,
                    color = colors.mutedForeground.copy(alpha = 0.88f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Accessible 48dp prefill/edit action + subtle launch arrow stacked cleanly
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPrefill()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .background(colors.secondary.copy(alpha = 0.72f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Ubah di kolom ketik",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(13.5.dp),
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Filled.NorthEast,
                    contentDescription = "Kirim prompt",
                    tint = accent.copy(alpha = 0.85f),
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(15.dp),
                )
            }
        }
    }
}
