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

/**
 * Subtle vertical edge fade overlays for message streams so scrolling content tucks smoothly
 * beneath top headers and floating bottom composers without hard clipping lines.
 */
fun Modifier.studioVerticalEdgeFade(
    edgeColor: Color,
    topHeight: Dp = 14.dp,
    bottomHeight: Dp = 18.dp,
): Modifier = drawWithContent {
    drawContent()
    if (topHeight > 0.dp) {
        val topPx = topHeight.toPx().coerceAtMost(size.height * 0.25f)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(edgeColor.copy(alpha = 0.85f), Color.Transparent),
                startY = 0f,
                endY = topPx,
            ),
            size = Size(size.width, topPx),
        )
    }
    if (bottomHeight > 0.dp) {
        val bottomPx = bottomHeight.toPx().coerceAtMost(size.height * 0.25f)
        val startY = (size.height - bottomPx).coerceAtLeast(0f)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(Color.Transparent, edgeColor.copy(alpha = 0.85f)),
                startY = startY,
                endY = size.height,
            ),
            topLeft = Offset(0f, startY),
            size = Size(size.width, bottomPx),
        )
    }
}

/**
 * Subtle right-edge fade hint indicating horizontally scrollable filter/tab rows have more items.
 */
fun Modifier.studioHorizontalEndFade(
    edgeColor: Color,
    fadeWidth: Dp = 24.dp,
): Modifier = drawWithContent {
    drawContent()
    val fadePx = fadeWidth.toPx().coerceAtMost(size.width * 0.3f)
    if (fadePx > 0f) {
        val startX = (size.width - fadePx).coerceAtLeast(0f)
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                colors = listOf(Color.Transparent, edgeColor),
                startX = startX,
                endX = size.width,
            ),
            topLeft = Offset(startX, 0f),
            size = Size(fadePx, size.height),
        )
    }
}

