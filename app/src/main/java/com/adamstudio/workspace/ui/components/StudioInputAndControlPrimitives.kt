package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlin.math.roundToInt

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
    enabled: Boolean = true,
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
                        enabled = enabled,
                        singleLine = singleLine,
                        minLines = minLines,
                        maxLines = if (singleLine) 1 else maxOf(maxLines, 24),
                        visualTransformation = visualTransformation,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = if (monospace) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                            fontSize = if (monospace) 12.sp else 13.sp,
                            lineHeight = 19.sp,
                            color = if (enabled) colors.foreground else colors.mutedForeground,
                        ),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focused = it.isFocused }
                            .let { m -> if (!inputTestTag.isNullOrBlank()) m.testTag(inputTestTag) else m },
                    )
                }
                if (showClearButton && value.isNotEmpty() && enabled) {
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
    enabled: Boolean = true,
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
            .clickable(enabled = enabled) {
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
                color = if (enabled) colors.foreground else colors.mutedForeground,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    color = colors.mutedForeground.copy(alpha = if (enabled) 1f else 0.7f),
                )
            }
        }
        Box(
            modifier = Modifier
                .width(44.dp)
                .height(25.dp)
                .clip(CircleShape)
                .background(if (enabled) trackColor else trackColor.copy(alpha = 0.5f))
                .border(1.dp, trackBorder, CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                    .size(19.dp)
                    .background(Color.White.copy(alpha = if (enabled) 1f else 0.7f), CircleShape),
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
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
