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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.lerp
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
    val isEmergent = remember(conv) { StudioFormatUtils.convIsEmergent(conv) }
    val isReanimate = remember(conv) { StudioFormatUtils.convIsReanimate(conv) }
    val rowAccent = when {
        isEmergent -> colors.emerald
        isReanimate -> colors.violet
        else -> colors.primary
    }
    val fileCount = conv.workspace?.files?.size ?: 0

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rowScale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_row_scale",
    )
    val rowBg by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = 0.12f)
            actionsExpanded -> colors.background.copy(alpha = 0.85f)
            pressed -> colors.secondary.copy(alpha = 0.72f)
            else -> colors.background.copy(alpha = 0.42f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_bg",
    )
    val rowBorder by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = 0.48f)
            actionsExpanded -> colors.border
            else -> colors.border.copy(alpha = 0.45f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_border",
    )
    val accentHeight by animateDpAsState(
        targetValue = if (isActive) 24.dp else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_accent_h",
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = rowBg,
        border = BorderStroke(if (isActive) 1.2.dp else 1.dp, rowBorder),
        modifier = modifier
            .fillMaxWidth()
            .scale(rowScale)
            .clip(RoundedCornerShape(14.dp))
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
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .width(3.dp)
                            .height(accentHeight)
                            .background(
                                Brush.verticalGradient(
                                    listOf(rowAccent, lerp(rowAccent, colors.violet, 0.3f)),
                                ),
                                CircleShape,
                            ),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(
                            start = if (isActive) 8.dp else 10.dp,
                            end = 8.dp,
                            top = density.rowPaddingV,
                            bottom = density.rowPaddingV,
                        ),
                    verticalArrangement = Arrangement.spacedBy(density.compactPadding * 0.6f),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(
                                    rowAccent.copy(alpha = if (isActive) 0.18f else 0.11f),
                                    RoundedCornerShape(8.dp),
                                )
                                .border(
                                    1.dp,
                                    rowAccent.copy(alpha = if (isActive) 0.36f else 0.18f),
                                    RoundedCornerShape(8.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when {
                                    isEmergent -> Icons.Filled.RocketLaunch
                                    isReanimate -> Icons.Filled.MovieCreation
                                    conv.githubProject != null -> Icons.Filled.Code
                                    else -> Icons.Filled.ChatBubbleOutline
                                },
                                contentDescription = null,
                                tint = rowAccent,
                                modifier = Modifier.size(14.dp),
                            )
                        }

                        if (conv.pinned) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .background(colors.amber.copy(alpha = 0.16f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = "Tersemat",
                                    tint = colors.amber,
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }

                        Text(
                            text = conv.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontSize = 13.5.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isActive) colors.foreground else colors.foreground.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        if (isStreaming) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = rowAccent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, rowAccent.copy(alpha = 0.45f)),
                                modifier = Modifier.testTag("sidebar_conv_streaming_${conv.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .background(rowAccent, CircleShape),
                                    )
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
                        }

                        Text(
                            text = StudioFormatUtils.formatRelativeShort(conv.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                        )

                        val moreBg by animateColorAsState(
                            targetValue = if (actionsExpanded) rowAccent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.65f),
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "row_more_bg",
                        )
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(moreBg)
                                .border(
                                    1.dp,
                                    if (actionsExpanded) rowAccent.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.65f),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    actionsExpanded = !actionsExpanded
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (actionsExpanded) Icons.Filled.Close else Icons.Filled.MoreHoriz,
                                contentDescription = "Aksi sesi",
                                tint = if (actionsExpanded) rowAccent else colors.mutedForeground,
                                modifier = Modifier.size(15.dp),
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
                            color = colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 34.dp, end = 6.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .padding(start = 34.dp, end = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = colors.secondary.copy(alpha = 0.85f),
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                            ) {
                                Text(
                                    text = StudioFormatUtils.shortModelTag(conv.model),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                )
                            }

                            Text(
                                text = "${conv.messages.size}m",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                            )

                            if (isEmergent) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.emerald.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.30f)),
                                ) {
                                    Text(
                                        text = if (fileCount > 0) "E1·${fileCount}f" else "E1",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.emerald,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            } else if (isReanimate) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.violet.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.30f)),
                                ) {
                                    Text(
                                        text = "REM",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.violet,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }

                            conv.githubProject?.let { gh ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.violet.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.28f)),
                                ) {
                                    Text(
                                        text = gh.repo,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        color = colors.violet,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }

                            if (conv.compactedContext != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.amber.copy(alpha = 0.14f),
                                ) {
                                    Text(
                                        text = "Mem",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        color = colors.amber,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Inline Expandable Quick-Action Tray replacing stiff stock DropdownMenu
            AnimatedVisibility(
                visible = actionsExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.background.copy(alpha = 0.55f))
                            .padding(horizontal = 8.dp, vertical = density.rowPaddingV - 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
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
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (active) accent.copy(alpha = 0.16f) else colors.card,
        borderColor = if (active) accent.copy(alpha = 0.5f) else colors.border.copy(alpha = 0.85f),
        pressedScale = 0.94f,
        modifier = modifier.height(34.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(13.dp),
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
