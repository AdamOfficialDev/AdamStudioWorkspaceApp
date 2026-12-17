package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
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
internal fun HeroSpecChip(
    label: String,
    accent: Color,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(50),
        color = colors.background.copy(alpha = 0.68f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(5.5.dp)
                    .background(accent, CircleShape),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = colors.mutedForeground,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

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
            letterSpacing = 0.9.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.mutedForeground,
        )
        Text(
            text = trailing,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = trailingAccent,
        )
    }
}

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
    val bgColor by animateColorAsState(
        targetValue = if (selected) lerp(colors.card, accent, 0.11f) else colors.card,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_card_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.78f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_card_border",
    )
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bgColor,
        borderColor = borderColor,
        pressedBorderColor = accent,
        borderWidth = if (selected) 1.5.dp else 1.dp,
        pressedScale = 0.965f,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = selected) {
                StudioGradientHairline(accent = accent, alpha = 0.8f)
            }
            Column(
                modifier = Modifier.padding(horizontal = LocalStudioDensity.current.cardPadding, vertical = LocalStudioDensity.current.cardPadding),
                verticalArrangement = Arrangement.spacedBy(LocalStudioDensity.current.compactPadding),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(
                                if (selected) accent else accent.copy(alpha = 0.13f),
                                RoundedCornerShape(11.dp),
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) Color.White.copy(alpha = 0.18f) else accent.copy(alpha = 0.28f),
                                shape = RoundedCornerShape(11.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (selected) colors.primaryForeground else accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (selected) accent.copy(alpha = 0.18f) else colors.secondary,
                        border = BorderStroke(
                            1.dp,
                            if (selected) accent.copy(alpha = 0.42f) else colors.border,
                        ),
                    ) {
                        Text(
                            text = if (selected) "AKTIF" else badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) accent else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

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
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = colors.card,
        borderColor = colors.border,
        pressedBorderColor = accent.copy(alpha = 0.6f),
        pressedScale = 0.965f,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LocalStudioDensity.current.cardPadding - 1.dp, vertical = LocalStudioDensity.current.compactPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(accent.copy(alpha = 0.13f), RoundedCornerShape(9.dp))
                    .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 10.5.sp,
                    color = colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = colors.mutedForeground.copy(alpha = 0.7f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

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
        item.category == "design" -> colors.primary
        item.category == "agentic" -> colors.violet
        else -> colors.primary
    }
    val icon = when {
        item.builderMode == BuilderMode.EMERGENT -> Icons.Filled.RocketLaunch
        item.builderMode == BuilderMode.REANIMATE || item.category == "reanimate" -> Icons.Filled.MovieCreation
        item.category == "design" -> Icons.Filled.Layers
        else -> Icons.Filled.Code
    }
    val categoryBadge = when (item.category) {
        "reanimate" -> "Reanimate"
        "design" -> "UI/Design"
        "build" -> "Build"
        "coding" -> "Coding"
        "agentic" -> "Agentic"
        else -> item.category
    }

    StudioInteractiveSurface(
        onClick = onSend,
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        borderColor = colors.border,
        pressedBorderColor = accent.copy(alpha = 0.65f),
        pressedScale = 0.975f,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("starter_card_${item.id}"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = accent, alpha = 0.28f, height = 1.dp)
            Column(
                modifier = Modifier.padding(LocalStudioDensity.current.cardPadding),
                verticalArrangement = Arrangement.spacedBy(LocalStudioDensity.current.compactPadding),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(accent.copy(alpha = 0.13f), RoundedCornerShape(12.dp))
                            .border(1.dp, accent.copy(alpha = 0.26f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.background.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Text(
                                    text = categoryBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            if (!item.badge.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = accent.copy(alpha = 0.13f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
                                ) {
                                    Text(
                                        text = item.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colors.secondary,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPrefill()
                                },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Edit di Composer",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.38f)),
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.NorthEast,
                                    contentDescription = "Kirim Prompt",
                                    tint = accent,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }

                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = colors.mutedForeground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
