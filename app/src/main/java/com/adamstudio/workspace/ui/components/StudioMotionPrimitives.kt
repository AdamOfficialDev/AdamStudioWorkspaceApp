package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
    listState: LazyListState,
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
