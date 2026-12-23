package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Luxury obsidian-glass modal shell with ambient top aura, gradient hairline rim, spring slide+scale entrance, and IME padding.
 */
@Composable
fun StudioAnimatedDialogShell(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 560.dp,
    maxHeight: Dp = 680.dp,
    accentColor: Color = LocalStudioColors.current.primary,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current
    val animProgress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        launch {
            animProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.88f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    val p = animProgress.value
    val scale = 0.95f + (0.05f * p)
    val alpha = p.coerceIn(0f, 1f)
    val slideOffsetPx = with(density) { (22.dp * (1f - p)).toPx() }
    val shellShape = RoundedCornerShape(26.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f * alpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                contentAlignment = contentAlignment,
            ) {
                Surface(
                    shape = shellShape,
                    color = colors.popover,
                    border = BorderStroke(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.28f),
                                colors.border.copy(alpha = 0.9f),
                                colors.border.copy(alpha = 0.55f),
                            ),
                        ),
                    ),
                    shadowElevation = 28.dp,
                    modifier = modifier
                        .widthIn(max = maxWidth)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationY = slideOffsetPx
                            this.alpha = alpha
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            accentColor.copy(alpha = 0.13f),
                                            accentColor.copy(alpha = 0.04f),
                                            Color.Transparent,
                                        ),
                                        center = Offset(size.width * 0.5f, 0f),
                                        radius = size.width * 0.72f,
                                    ),
                                    radius = size.width * 0.72f,
                                    center = Offset(size.width * 0.5f, 0f),
                                )
                            },
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            StudioGradientHairline(accent = accentColor, alpha = 0.85f, height = 1.5.dp)
                            content()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Editorial modal header with layered icon badge, title, status pill, and tactile circular close button.
 */
@Composable
fun StudioDialogHeader(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    badgeText: String? = null,
    accent: Color = LocalStudioColors.current.primary,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.22f),
                                accent.copy(alpha = 0.09f),
                            ),
                        ),
                        RoundedCornerShape(14.dp),
                    )
                    .border(1.dp, accent.copy(alpha = 0.34f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!badgeText.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accent.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = colors.mutedForeground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        val closeInteraction = remember { MutableInteractionSource() }
        val closePressed by closeInteraction.collectIsPressedAsState()
        val closeScale by animateFloatAsState(
            targetValue = if (closePressed) 0.86f else 1f,
            animationSpec = spring(stiffness = Spring.StiffnessMedium),
            label = "close_scale",
        )
        Surface(
            shape = CircleShape,
            color = colors.secondary,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .scale(closeScale)
                .size(36.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = closeInteraction,
                    indication = null,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onDismiss()
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Tutup",
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

data class StudioTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector? = null,
    val badge: String? = null,
    val testTag: String? = null,
)

/**
 * Obsidian segmented pill tab bar with animated pill colors, bottom glow bar, and non-clipping compact stacked mode.
 */
@Composable
fun StudioSegmentedTabBar(
    tabs: List<StudioTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = LocalStudioColors.current.primary,
    fillEvenly: Boolean = false,
    compactStacked: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val evenly = fillEvenly || compactStacked

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.background.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        val scrollState = rememberScrollState()
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val containerWidth = maxWidth
            val rowModifier = if (evenly) {
                Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
            } else {
                Modifier
                    .horizontalScroll(scrollState)
                    .widthIn(min = containerWidth)
                    .padding(4.dp)
            }
            Row(
                modifier = rowModifier,
                horizontalArrangement = if (evenly) {
                    Arrangement.spacedBy(4.dp)
                } else {
                    Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val selected = selectedIndex == tab.index
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val scale by animateFloatAsState(
                        targetValue = if (pressed) 0.94f else 1f,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                        label = "seg_tab_scale",
                    )
                    val bg by animateColorAsState(
                        targetValue = if (selected) accent.copy(alpha = 0.16f) else Color.Transparent,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "seg_tab_bg",
                    )
                    val border by animateColorAsState(
                        targetValue = if (selected) accent.copy(alpha = 0.58f) else Color.Transparent,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "seg_tab_border",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (selected) colors.foreground else colors.mutedForeground,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "seg_tab_fg",
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (selected) accent else colors.mutedForeground,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "seg_tab_icon",
                    )

                    val tabWeight = if (evenly && !compactStacked) {
                        1f + if (tab.label.length >= 8 && !tab.badge.isNullOrBlank()) 0.22f else 0f
                    } else {
                        1f
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = bg,
                        border = if (selected) BorderStroke(1.dp, border) else null,
                        modifier = Modifier
                            .let { if (evenly) it.weight(tabWeight) else it }
                            .heightIn(min = 36.dp)
                            .scale(scale)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(tab.index)
                            }
                            .let { m -> if (!tab.testTag.isNullOrBlank()) m.testTag(tab.testTag) else m },
                    ) {
                        if (compactStacked) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    modifier = Modifier.height(18.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                                ) {
                                        if (tab.icon != null) {
                                            Icon(
                                                imageVector = tab.icon,
                                                contentDescription = null,
                                                tint = iconTint,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        if (!tab.badge.isNullOrBlank()) {
                                            if (tab.badge == "•") {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.5.dp)
                                                        .background(colors.amber, CircleShape),
                                                )
                                            } else {
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = if (selected) accent.copy(alpha = 0.22f) else colors.muted,
                                                    border = if (selected) BorderStroke(0.7.dp, accent.copy(alpha = 0.36f)) else null,
                                                ) {
                                                    Text(
                                                        text = tab.badge,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 8.5.sp,
                                                        lineHeight = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (selected) accent else colors.mutedForeground,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    modifier = Modifier
                                        .width(if (selected) 16.dp else 0.dp)
                                        .height(2.dp)
                                        .background(
                                            if (selected) accent else Color.Transparent,
                                            CircleShape,
                                        ),
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .let { if (evenly) it.fillMaxWidth() else it }
                                    .padding(horizontal = if (evenly) 6.dp else 7.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(
                                    if (evenly) 4.dp else 3.5.dp,
                                    Alignment.CenterHorizontally,
                                ),
                            ) {
                                if (tab.icon != null) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = null,
                                        tint = iconTint,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    // Never attach Modifier.weight inside horizontalScroll (!evenly),
                                    // otherwise unbounded maxWidth causes Compose to measure label width as 0px.
                                    modifier = if (evenly) Modifier.weight(1f, fill = false) else Modifier,
                                )
                                if (!tab.badge.isNullOrBlank()) {
                                    val isLiveBadge = tab.badge.equals("Live", ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = when {
                                            isLiveBadge -> accent.copy(alpha = 0.16f)
                                            selected -> accent.copy(alpha = 0.22f)
                                            else -> colors.muted
                                        },
                                        border = when {
                                            isLiveBadge -> BorderStroke(0.8.dp, accent.copy(alpha = 0.42f))
                                            selected -> BorderStroke(0.7.dp, accent.copy(alpha = 0.36f))
                                            else -> null
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            if (isLiveBadge) {
                                                PulsingStatusDot(color = accent, active = true, size = 4.5.dp)
                                            }
                                            Text(
                                                text = tab.badge,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = if (isLiveBadge) 9.sp else 9.5.sp,
                                                lineHeight = 11.sp,
                                                fontWeight = if (isLiveBadge) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected || isLiveBadge) accent else colors.mutedForeground,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Clip,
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
}

/**
 * Smooth horizontal scroll row with edge-fade gradient cues and a sleek live position track
 * whenever items overflow horizontally.
 */
@Composable
fun StudioHorizontalScrollRow(
    modifier: Modifier = Modifier,
    accent: Color = LocalStudioColors.current.primary,
    itemSpacing: Dp = 8.dp,
    fadeWidth: Dp = 20.dp,
    showScrollIndicator: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = LocalStudioColors.current
    val scrollState = rememberScrollState()
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { viewportWidthPx = it.width }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val maxScroll = scrollState.maxValue
                    if (maxScroll <= 0) return@drawWithContent
                    val fadePx = fadeWidth.toPx().coerceAtMost(size.width * 0.2f)
                    if (scrollState.value > 0) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color.Black),
                                startX = 0f,
                                endX = fadePx,
                            ),
                            topLeft = Offset.Zero,
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    if (scrollState.value < maxScroll) {
                        val rightStart = (size.width - fadePx).coerceAtLeast(0f)
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Black, Color.Transparent),
                                startX = rightStart,
                                endX = size.width,
                            ),
                            topLeft = Offset(rightStart, 0f),
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )

        if (showScrollIndicator && scrollState.maxValue > 0 && viewportWidthPx > 0) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colors.background.copy(alpha = 0.82f))
                    .border(0.5.dp, colors.border.copy(alpha = 0.7f), CircleShape),
            ) {
                val trackPx = with(LocalDensity.current) { maxWidth.toPx() }
                val totalContentPx = (viewportWidthPx + scrollState.maxValue).toFloat().coerceAtLeast(1f)
                val minThumbPx = with(LocalDensity.current) { 30.dp.toPx() }.coerceAtMost(trackPx)
                val thumbPx = ((viewportWidthPx.toFloat() / totalContentPx) * trackPx)
                    .coerceIn(minThumbPx, trackPx)
                val thumbWidthDp = with(LocalDensity.current) { thumbPx.toDp() }

                Box(
                    modifier = Modifier
                        .offset {
                            val maxVal = scrollState.maxValue.coerceAtLeast(1)
                            val scrollFraction = (scrollState.value.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                            val thumbOffsetPx = (scrollFraction * (trackPx - thumbPx)).roundToInt()
                            IntOffset(thumbOffsetPx, 0)
                        }
                        .width(thumbWidthDp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(
                            if (scrollState.isScrollInProgress) accent else accent.copy(alpha = 0.65f),
                        ),
                )
            }
        }
    }
}
