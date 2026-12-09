package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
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
 * Tactile spring-animated Surface that responds smoothly to press with scale + border highlight + optional haptic.
 */
@Composable
fun StudioInteractiveSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(14.dp),
    color: Color = LocalStudioColors.current.card,
    borderColor: Color = LocalStudioColors.current.border,
    pressedBorderColor: Color = LocalStudioColors.current.primary.copy(alpha = 0.5f),
    borderWidth: Dp = 1.dp,
    pressedScale: Float = 0.965f,
    shadowElevation: Dp = 0.dp,
    hapticEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "interactive_scale",
    )
    val animatedBorder by animateColorAsState(
        targetValue = if (pressed && enabled) pressedBorderColor else borderColor,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "interactive_border",
    )

    Surface(
        shape = shape,
        color = color,
        border = BorderStroke(borderWidth, animatedBorder),
        shadowElevation = shadowElevation,
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
            ) {
                if (hapticEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        content = content,
    )
}

/**
 * Subtle top horizontal gradient accent hairline for cards, popovers, and modal shells.
 */
@Composable
fun StudioGradientHairline(
    accent: Color = LocalStudioColors.current.primary,
    alpha: Float = 0.65f,
    height: Dp = 1.5.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = alpha),
                        Color.Transparent,
                    ),
                ),
            ),
    )
}

/**
 * Breathing live status indicator dot for streaming, Daytona VM, Inspector, and Key Pool ready states.
 */
@Composable
fun PulsingStatusDot(
    color: Color,
    active: Boolean = true,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    if (!active) {
        Box(
            modifier = modifier
                .size(size)
                .background(color, CircleShape),
        )
        return
    }
    val inf = rememberInfiniteTransition(label = "pulse_dot")
    val alpha by inf.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_alpha",
    )
    val scale by inf.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_scale",
    )
    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .alpha(alpha)
            .background(color, CircleShape),
    )
}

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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f * alpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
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
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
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
        val rowModifier = if (evenly) {
            Modifier
                .fillMaxWidth()
                .padding(4.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(4.dp)
        }
        Row(
            modifier = rowModifier,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                    targetValue = if (selected) accent.copy(alpha = 0.14f) else Color.Transparent,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "seg_tab_bg",
                )
                val border by animateColorAsState(
                    targetValue = if (selected) accent.copy(alpha = 0.52f) else Color.Transparent,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "seg_tab_border",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) colors.foreground else colors.mutedForeground,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "seg_tab_fg",
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bg,
                    border = if (selected) BorderStroke(1.dp, border) else null,
                    modifier = Modifier
                        .let { if (evenly) it.weight(1f) else it }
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
                            if (tab.icon != null) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = null,
                                    tint = if (selected) accent else colors.mutedForeground,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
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
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            if (tab.icon != null) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = null,
                                    tint = if (selected) accent else colors.mutedForeground,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!tab.badge.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (selected) accent.copy(alpha = 0.2f) else colors.muted,
                                ) {
                                    Text(
                                        text = tab.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = if (selected) accent else colors.mutedForeground,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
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

/**
 * Layered obsidian section container with top accent hairline and clean card padding.
 */
@Composable
fun StudioSectionSurface(
    modifier: Modifier = Modifier,
    accent: Color = LocalStudioColors.current.primary,
    borderColor: Color = LocalStudioColors.current.border,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = accent, alpha = 0.35f, height = 1.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

/**
 * Focus-reactive dark-luxury input field with recessed obsidian surface, optional tonal icon badge,
 * smooth internal vertical scrolling for multi-line text areas, and optional quick clear action.
 */
@Composable
fun StudioInputField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    inputTestTag: String? = null,
    label: String? = null,
    placeholder: String = "",
    leadingIcon: ImageVector? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    monospace: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    accent: Color = LocalStudioColors.current.primary,
    helperText: String? = null,
    showClearButton: Boolean = false,
    maxAreaHeight: Dp = 180.dp,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var focused by remember { mutableStateOf(false) }
    val areaScrollState = rememberScrollState()

    val border by animateColorAsState(
        targetValue = if (focused) accent.copy(alpha = 0.9f) else colors.border.copy(alpha = 0.92f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "studio_input_border",
    )
    val bg by animateColorAsState(
        targetValue = if (focused) colors.background else colors.background.copy(alpha = 0.68f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "studio_input_bg",
    )
    val iconContainerBg by animateColorAsState(
        targetValue = if (focused) accent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.72f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "studio_input_icon_bg",
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!label.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (focused) accent else colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!singleLine && value.isNotEmpty()) {
                    Text(
                        text = "${value.length} ch",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground.copy(alpha = 0.75f),
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = bg,
            border = BorderStroke(if (focused) 1.5.dp else 1.dp, border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 11.dp, vertical = if (singleLine) 9.dp else 10.dp),
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (leadingIcon != null) {
                    Box(
                        modifier = Modifier
                            .padding(top = if (singleLine) 0.dp else 1.dp)
                            .size(28.dp)
                            .background(iconContainerBg, RoundedCornerShape(8.dp))
                            .border(
                                1.dp,
                                if (focused) accent.copy(alpha = 0.36f) else colors.border.copy(alpha = 0.5f),
                                RoundedCornerShape(8.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = if (focused) accent else colors.mutedForeground,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                val textModifier = if (singleLine) {
                    Modifier.weight(1f)
                } else {
                    Modifier
                        .weight(1f)
                        .heightIn(
                            min = (minLines.coerceAtLeast(2) * 19 + 8).dp,
                            max = maxAreaHeight,
                        )
                        .studioVerticalScrollbar(
                            scrollState = areaScrollState,
                            thumbColor = accent,
                            width = 3.5.dp,
                            endPadding = 0.dp,
                        )
                        .verticalScroll(areaScrollState)
                        .padding(end = 6.dp)
                }
                Box(modifier = textModifier) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (monospace) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                                fontSize = if (monospace) 12.sp else 12.5.sp,
                                lineHeight = 18.sp,
                            ),
                            color = colors.mutedForeground.copy(alpha = 0.7f),
                            maxLines = if (singleLine) 1 else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = singleLine,
                        minLines = minLines,
                        maxLines = if (singleLine) 1 else maxOf(maxLines, 24),
                        visualTransformation = visualTransformation,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = if (monospace) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                            fontSize = if (monospace) 12.sp else 13.sp,
                            lineHeight = 19.sp,
                            color = colors.foreground,
                        ),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focused = it.isFocused }
                            .let { m -> if (!inputTestTag.isNullOrBlank()) m.testTag(inputTestTag) else m },
                    )
                }
                if (showClearButton && value.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(colors.secondary.copy(alpha = 0.85f))
                            .border(1.dp, colors.border.copy(alpha = 0.7f), CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onValueChange("")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Bersihkan teks",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                if (trailingContent != null) {
                    trailingContent()
                }
            }
        }
        if (!helperText.isNullOrBlank()) {
            Text(
                text = helperText,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = colors.mutedForeground,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/**
 * Sleek obsidian horizontal range slider with thin capsule gradient track, glowing circular thumb,
 * haptic step snaps, and optional min/max labels.
 */
@Composable
fun StudioSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    accent: Color = LocalStudioColors.current.primary,
    stepSize: Float? = null,
    minLabel: String? = null,
    maxLabel: String? = null,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var isDragging by remember { mutableStateOf(false) }

    val minVal = valueRange.start
    val maxVal = valueRange.endInclusive
    val span = (maxVal - minVal).coerceAtLeast(0.0001f)
    val fraction = ((value - minVal) / span).coerceIn(0f, 1f)

    val thumbSize by animateDpAsState(
        targetValue = if (isDragging) 21.dp else 17.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "slider_thumb_size",
    )
    val haloSize by animateDpAsState(
        targetValue = if (isDragging) 34.dp else 26.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "slider_halo_size",
    )

    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentValue by rememberUpdatedState(value)

    fun mapOffsetToValue(xPx: Float, widthPx: Float): Float {
        if (widthPx <= 0f) return currentValue
        val rawFraction = (xPx / widthPx).coerceIn(0f, 1f)
        val raw = minVal + rawFraction * span
        val snapped = if (stepSize != null && stepSize > 0f) {
            minVal + ((raw - minVal) / stepSize).roundToInt() * stepSize
        } else {
            raw
        }
        return snapped.coerceIn(minVal, maxVal)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .pointerInput(minVal, maxVal, stepSize) {
                    detectTapGestures { offset ->
                        val next = mapOffsetToValue(offset.x, size.width.toFloat())
                        if (next != currentValue) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnValueChange(next)
                        }
                    }
                }
                .pointerInput(minVal, maxVal, stepSize) {
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            isDragging = true
                            val next = mapOffsetToValue(startOffset.x, size.width.toFloat())
                            if (next != currentValue) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnValueChange(next)
                            }
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val next = mapOffsetToValue(change.position.x, size.width.toFloat())
                            if (next != currentValue) {
                                if (stepSize != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                currentOnValueChange(next)
                            }
                        },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val density = LocalDensity.current
            val trackWidthPx = with(density) { maxWidth.toPx() }
            val thumbHalfPx = with(density) { (haloSize / 2).toPx() }
            val usablePx = (trackWidthPx - thumbHalfPx * 2f).coerceAtLeast(1f)
            val centerOffsetPx = (thumbHalfPx + fraction * usablePx - thumbHalfPx).roundToInt()

            // Inactive track capsule
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(colors.background.copy(alpha = 0.88f))
                    .border(1.dp, colors.border.copy(alpha = 0.82f), CircleShape),
            ) {
                // Active gradient fill
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceAtLeast(0.015f))
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(accent.copy(alpha = 0.72f), accent),
                            ),
                        ),
                )
            }

            // Glowing circular thumb
            Box(
                modifier = Modifier
                    .offset { IntOffset(centerOffsetPx, 0) }
                    .size(haloSize),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(haloSize)
                        .background(
                            accent.copy(alpha = if (isDragging) 0.28f else 0.14f),
                            CircleShape,
                        ),
                )
                Box(
                    modifier = Modifier
                        .size(thumbSize)
                        .background(Color.White, CircleShape)
                        .border(2.5.dp, accent, CircleShape),
                )
            }
        }

        if (!minLabel.isNullOrBlank() || !maxLabel.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = minLabel.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground.copy(alpha = 0.8f),
                )
                Text(
                    text = maxLabel.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.mutedForeground.copy(alpha = 0.8f),
                )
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
                val scrollFraction = (scrollState.value.toFloat() / scrollState.maxValue.toFloat()).coerceIn(0f, 1f)
                val thumbOffsetPx = (scrollFraction * (trackPx - thumbPx)).roundToInt()
                val thumbWidthDp = with(LocalDensity.current) { thumbPx.toDp() }

                Box(
                    modifier = Modifier
                        .offset { IntOffset(thumbOffsetPx, 0) }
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

/**
 * Tactile gradient primary CTA button for modals and sheets.
 */
@Composable
fun StudioPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    accent: Color = LocalStudioColors.current.primary,
    contentColor: Color = LocalStudioColors.current.primaryForeground,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !loading) 0.965f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "primary_btn_scale",
    )
    val shape = RoundedCornerShape(14.dp)
    val endAccent = remember(accent, colors.violet) { lerp(accent, colors.violet, 0.22f) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .height(46.dp)
            .clip(shape)
            .background(
                if (enabled) {
                    Brush.horizontalGradient(colors = listOf(accent, endAccent))
                } else {
                    Brush.horizontalGradient(colors = listOf(colors.secondary, colors.secondary))
                },
            )
            .border(
                width = 1.dp,
                color = if (enabled) Color.White.copy(alpha = 0.16f) else colors.border,
                shape = shape,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !loading,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = if (enabled) contentColor else colors.mutedForeground,
                )
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) contentColor else colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) contentColor else colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Tactile bordered secondary action button for modals.
 */
@Composable
fun StudioSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    tint: Color = LocalStudioColors.current.foreground,
    borderColor: Color = LocalStudioColors.current.border,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = colors.background.copy(alpha = 0.8f),
        borderColor = borderColor,
        pressedScale = 0.965f,
        modifier = modifier.height(44.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) tint else colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) tint else colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Sleek animated capsule switch inside a pressable row for Settings & Context modals.
 */
@Composable
fun StudioPremiumSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    accent: Color = LocalStudioColors.current.primary,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) accent else colors.secondary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "switch_track",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) accent.copy(alpha = 0.8f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "switch_border",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "switch_thumb_x",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.foreground,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    color = colors.mutedForeground,
                )
            }
        }
        Box(
            modifier = Modifier
                .width(44.dp)
                .height(25.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(1.dp, trackBorder, CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(19.dp)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

/**
 * Tactile Copy -> Copied animated pill button for code fences, artifact headers, and message actions.
 */
@Composable
fun StudioAnimatedCopyPill(
    copied: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    idleLabel: String = "Copy",
    copiedLabel: String = "Copied",
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "copy_scale",
    )
    val bg by animateColorAsState(
        targetValue = if (copied) colors.emerald.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.7f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "copy_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (copied) colors.emerald else colors.mutedForeground,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "copy_fg",
    )

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(1.dp, if (copied) colors.emerald.copy(alpha = 0.4f) else colors.border),
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AnimatedContent(
                targetState = copied,
                transitionSpec = {
                    (fadeIn(tween(120)) + scaleIn(initialScale = 0.75f))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.75f))
                },
                label = "copy_icon",
            ) { isCopied ->
                Icon(
                    imageVector = if (isCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                    contentDescription = idleLabel,
                    tint = fg,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = if (copied) copiedLabel else idleLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (copied) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
            )
        }
    }
}

/**
 * Visible vertical scrollbar track + rounded thumb for bounded scrollable panels
 * (e.g. ToolTraceCard step lists, EmergentPlanCard timeline, ThinkingCard).
 */
fun Modifier.studioVerticalScrollbar(
    scrollState: ScrollState,
    thumbColor: Color,
    trackColor: Color = thumbColor.copy(alpha = 0.14f),
    width: Dp = 4.dp,
    endPadding: Dp = 2.dp,
    verticalPadding: Dp = 4.dp,
    minThumbHeight: Dp = 24.dp,
    alwaysVisibleWhenScrollable: Boolean = true,
): Modifier = drawWithContent {
    drawContent()
    val maxScroll = scrollState.maxValue
    if (maxScroll <= 0) return@drawWithContent
    if (!alwaysVisibleWhenScrollable && !scrollState.isScrollInProgress) return@drawWithContent

    val barWidthPx = width.toPx()
    val endPadPx = endPadding.toPx()
    val vPadPx = verticalPadding.toPx()
    val viewportHeight = size.height
    val trackHeight = (viewportHeight - vPadPx * 2f).coerceAtLeast(0f)
    if (trackHeight <= 0f) return@drawWithContent

    val totalContentHeight = viewportHeight + maxScroll.toFloat()
    val rawThumbHeight = (viewportHeight / totalContentHeight) * trackHeight
    val thumbHeight = rawThumbHeight.coerceIn(minThumbHeight.toPx().coerceAtMost(trackHeight), trackHeight)
    val scrollFraction = (scrollState.value.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
    val thumbTop = vPadPx + scrollFraction * (trackHeight - thumbHeight)
    val left = size.width - barWidthPx - endPadPx
    val radius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)

    drawRoundRect(
        color = trackColor,
        topLeft = Offset(left, vPadPx),
        size = Size(barWidthPx, trackHeight),
        cornerRadius = radius,
    )
    drawRoundRect(
        color = if (scrollState.isScrollInProgress) thumbColor else thumbColor.copy(alpha = 0.78f),
        topLeft = Offset(left, thumbTop),
        size = Size(barWidthPx, thumbHeight),
        cornerRadius = radius,
    )
}

/**
 * Visible vertical scrollbar track + thumb for LazyColumn lists (e.g. Daytona terminal output & file search).
 */
fun Modifier.studioLazyVerticalScrollbar(
    listState: androidx.compose.foundation.lazy.LazyListState,
    thumbColor: Color,
    trackColor: Color = thumbColor.copy(alpha = 0.14f),
    width: Dp = 4.dp,
    endPadding: Dp = 2.dp,
    verticalPadding: Dp = 4.dp,
    minThumbHeight: Dp = 24.dp,
): Modifier = drawWithContent {
    drawContent()
    val layoutInfo = listState.layoutInfo
    val totalCount = layoutInfo.totalItemsCount
    val visibleItems = layoutInfo.visibleItemsInfo
    if (totalCount <= 0 || visibleItems.isEmpty()) return@drawWithContent
    if (!listState.canScrollForward && !listState.canScrollBackward) return@drawWithContent

    val barWidthPx = width.toPx()
    val endPadPx = endPadding.toPx()
    val vPadPx = verticalPadding.toPx()
    val viewportHeight = size.height
    val trackHeight = (viewportHeight - vPadPx * 2f).coerceAtLeast(0f)
    if (trackHeight <= 0f) return@drawWithContent

    val avgItemSize = visibleItems.sumOf { it.size }.toFloat() / visibleItems.size.coerceAtLeast(1)
    val estimatedTotalPx = (avgItemSize * totalCount).coerceAtLeast(viewportHeight)
    val fractionVisible = (viewportHeight / estimatedTotalPx).coerceIn(0.08f, 1f)
    val thumbHeight = (fractionVisible * trackHeight)
        .coerceIn(minThumbHeight.toPx().coerceAtMost(trackHeight), trackHeight)

    val firstItem = visibleItems.first()
    val estimatedOffsetPx = (firstItem.index * avgItemSize - firstItem.offset).coerceAtLeast(0f)
    val maxOffsetPx = (estimatedTotalPx - viewportHeight).coerceAtLeast(1f)
    val scrollFraction = (estimatedOffsetPx / maxOffsetPx).coerceIn(0f, 1f)
    val thumbTop = vPadPx + scrollFraction * (trackHeight - thumbHeight)
    val left = size.width - barWidthPx - endPadPx
    val radius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)

    drawRoundRect(
        color = trackColor,
        topLeft = Offset(left, vPadPx),
        size = Size(barWidthPx, trackHeight),
        cornerRadius = radius,
    )
    drawRoundRect(
        color = if (listState.isScrollInProgress) thumbColor else thumbColor.copy(alpha = 0.78f),
        topLeft = Offset(left, thumbTop),
        size = Size(barWidthPx, thumbHeight),
        cornerRadius = radius,
    )
}
