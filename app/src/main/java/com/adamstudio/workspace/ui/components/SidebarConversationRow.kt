package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity

@Composable
internal fun SidebarConversationRow(
    conv: Conversation,
    isActive: Boolean,
    isStreaming: Boolean = false,
    searchQuery: String,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRenameClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val haptic = LocalHapticFeedback.current
    var actionsExpanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val snippet = remember(conv, searchQuery) {
        if (searchQuery.isBlank()) null else StudioFormatUtils.extractSearchSnippet(conv, searchQuery)
    }
    val isHarnessBuilder = remember(conv) { StudioFormatUtils.convIsHarnessBuilder(conv) }
    val isEmergent = remember(conv) { StudioFormatUtils.convIsEmergent(conv) }
    val isReanimate = remember(conv) { StudioFormatUtils.convIsReanimate(conv) }
    val rowAccent = when {
        isHarnessBuilder -> colors.amber
        isEmergent -> colors.emerald
        isReanimate -> colors.violet
        else -> colors.primary
    }
    val modeBadge = when {
        isHarnessBuilder -> "HRN"
        isEmergent -> "E1"
        isReanimate -> "REM"
        conv.githubProject != null -> "GIT"
        else -> null
    }
    val fileCount = conv.workspace?.files?.size ?: 0
    val metadataLine = remember(conv, modeBadge, fileCount) {
        buildList {
            if (fileCount > 0) add("${fileCount}f")
            add(StudioFormatUtils.shortModelTag(conv.model))
            add("${conv.messages.size} pesan")
            conv.githubProject?.repo?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (conv.compactedContext != null) add("Mem")
        }.joinToString(" · ")
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rowScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_row_scale",
    )
    val rowBg by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = if (colors.isDark) 0.14f else 0.10f)
            actionsExpanded -> colors.secondary.copy(alpha = 0.78f)
            pressed -> colors.secondary.copy(alpha = 0.56f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_bg",
    )
    val rowBorder by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = if (colors.isDark) 0.34f else 0.26f)
            isStreaming -> rowAccent.copy(alpha = 0.24f)
            actionsExpanded -> colors.border.copy(alpha = 0.62f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_border",
    )
    val accentHeight by animateDpAsState(
        targetValue = when {
            isActive -> 26.dp
            isStreaming -> 14.dp
            else -> 0.dp
        },
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_accent_h",
    )

    val rowShape = RoundedCornerShape(13.dp)
    val activeBrush = remember(isActive, isStreaming, rowAccent, rowBg, colors.isDark) {
        when {
            isActive -> Brush.horizontalGradient(
                colors = listOf(
                    rowAccent.copy(alpha = if (colors.isDark) 0.19f else 0.13f),
                    rowAccent.copy(alpha = if (colors.isDark) 0.05f else 0.03f),
                ),
            )
            isStreaming -> Brush.horizontalGradient(
                colors = listOf(
                    rowAccent.copy(alpha = if (colors.isDark) 0.10f else 0.07f),
                    Color.Transparent,
                ),
            )
            else -> Brush.horizontalGradient(colors = listOf(rowBg, rowBg))
        }
    }

    val modeIconTint = when {
        isActive || isStreaming || isHarnessBuilder || isEmergent || isReanimate -> rowAccent
        conv.githubProject != null -> colors.primary
        else -> colors.mutedForeground
    }
    val iconWellBg = when {
        isActive || isStreaming -> rowAccent.copy(alpha = if (colors.isDark) 0.20f else 0.15f)
        modeBadge != null -> modeIconTint.copy(alpha = if (colors.isDark) 0.12f else 0.10f)
        else -> colors.secondary.copy(alpha = if (colors.isDark) 0.52f else 0.68f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .scale(rowScale)
            .clip(rowShape)
            .background(activeBrush)
            .border(0.85.dp, rowBorder, rowShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag("sidebar_conv_${conv.id}"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Smooth glowing left accent indicator bar
                Box(
                    modifier = Modifier
                        .padding(start = 3.dp)
                        .width(3.dp)
                        .height(accentHeight)
                        .background(rowAccent, CircleShape),
                )

                // Tonal leading mode icon well for instant visual scanning
                Box(
                    modifier = Modifier
                        .padding(start = 7.dp)
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(iconWellBg)
                        .border(
                            width = 0.65.dp,
                            color = if (isActive || isStreaming) {
                                rowAccent.copy(alpha = 0.34f)
                            } else {
                                colors.border.copy(alpha = if (colors.isDark) 0.26f else 0.36f)
                            },
                            shape = RoundedCornerShape(9.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            isHarnessBuilder -> Icons.Filled.AccountTree
                            isEmergent -> Icons.Filled.RocketLaunch
                            isReanimate -> Icons.Filled.MovieCreation
                            conv.githubProject != null -> Icons.Filled.Code
                            else -> Icons.Filled.ChatBubbleOutline
                        },
                        contentDescription = null,
                        tint = modeIconTint,
                        modifier = Modifier.size(15.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(
                            start = 10.dp,
                            end = 2.dp,
                            top = (density.rowPaddingV).coerceAtLeast(6.dp),
                            bottom = (density.rowPaddingV).coerceAtLeast(6.dp),
                        ),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (conv.pinned) {
                            Icon(
                                imageVector = Icons.Filled.PushPin,
                                contentDescription = "Tersemat",
                                tint = colors.amber,
                                modifier = Modifier.size(11.dp),
                            )
                        }
                        Text(
                            text = conv.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontSize = 13.5.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isActive) colors.foreground else colors.foreground.copy(alpha = 0.90f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isStreaming) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = rowAccent.copy(alpha = 0.16f),
                                border = BorderStroke(0.65.dp, rowAccent.copy(alpha = 0.36f)),
                                modifier = Modifier.testTag("sidebar_conv_streaming_${conv.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    PulsingStatusDot(color = rowAccent, active = true, size = 5.5.dp)
                                    Text(
                                        text = "LIVE",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = rowAccent,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = StudioFormatUtils.formatRelativeShort(conv.updatedAt),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = colors.mutedForeground.copy(alpha = 0.78f),
                                maxLines = 1,
                            )
                        }
                    }

                    if (snippet != null) {
                        val annotated = buildAnnotatedString {
                            append(snippet.before)
                            withStyle(SpanStyle(color = colors.amber, fontWeight = FontWeight.Bold)) {
                                append(snippet.match)
                            }
                            append(snippet.after)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.5.sp,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (modeBadge != null) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(rowAccent.copy(alpha = if (colors.isDark) 0.16f else 0.12f))
                                        .padding(horizontal = 4.5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = modeBadge,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.4.sp,
                                        color = rowAccent,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                text = metadataLine,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.8.sp,
                                color = if (isActive) {
                                    rowAccent.copy(alpha = 0.88f)
                                } else {
                                    colors.mutedForeground.copy(alpha = 0.78f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Trailing more trigger with full 48dp accessible touch target
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actionsExpanded = !actionsExpanded
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (actionsExpanded) rowAccent.copy(alpha = 0.16f) else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (actionsExpanded) Icons.Filled.Close else Icons.Filled.MoreHoriz,
                            contentDescription = "Aksi sesi",
                            tint = if (actionsExpanded) rowAccent else colors.mutedForeground.copy(alpha = 0.78f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Inline Expandable Quick-Action Tray
            AnimatedVisibility(
                visible = actionsExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.36f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.background.copy(alpha = if (colors.isDark) 0.52f else 0.65f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.PushPin,
                            label = if (conv.pinned) "Lepas" else "Pin",
                            accent = if (conv.pinned) colors.amber else colors.foreground,
                            active = conv.pinned,
                            onClick = {
                                actionsExpanded = false
                                onTogglePin()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.Edit,
                            label = "Ubah",
                            accent = colors.primary,
                            active = false,
                            onClick = {
                                actionsExpanded = false
                                onRenameClick()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.Delete,
                            label = "Hapus",
                            accent = colors.destructive,
                            active = false,
                            onClick = {
                                actionsExpanded = false
                                confirmDelete = true
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        StudioAnimatedDialogShell(
            onDismiss = { confirmDelete = false },
            maxWidth = 420.dp,
            maxHeight = 320.dp,
            accentColor = colors.destructive,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Delete,
                title = "Hapus Percakapan?",
                subtitle = "Aksi ini tidak dapat dibatalkan.",
                badgeText = "PERMANEN",
                accent = colors.destructive,
                onDismiss = { confirmDelete = false },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Sesi \"${conv.title}\" beserta seluruh pesan dan file workspace lokalnya akan dihapus permanen.",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 18.sp,
                        color = colors.foreground.copy(alpha = 0.9f),
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { confirmDelete = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Hapus",
                        icon = Icons.Filled.Delete,
                        accent = colors.destructive,
                        contentColor = Color.White,
                        onClick = {
                            confirmDelete = false
                            onDelete()
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarRowQuickActionPill(
    icon: ImageVector,
    label: String,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "sb_row_action_scale",
    )
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .scale(scale)
            .clip(RoundedCornerShape(9.dp))
            .background(
                when {
                    active -> accent.copy(alpha = 0.14f)
                    pressed -> colors.secondary
                    else -> Color.Transparent
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (active || accent == colors.destructive) accent else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
