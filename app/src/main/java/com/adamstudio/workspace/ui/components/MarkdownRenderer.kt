package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val ASYNC_MARKDOWN_PARSE_THRESHOLD = 4_000
private const val STREAMING_CODE_FENCE_DEBOUNCE_MS = 80L
private const val LARGE_STREAM_PARSE_DEBOUNCE_CHARS = 24_000
private const val LARGE_STREAM_PARSE_DEBOUNCE_MS = 90L
private const val HUGE_STREAM_PARSE_DEBOUNCE_CHARS = 48_000
private const val HUGE_STREAM_PARSE_DEBOUNCE_MS = 180L
private const val MASSIVE_STREAM_PARSE_DEBOUNCE_CHARS = 96_000
private const val MASSIVE_STREAM_PARSE_DEBOUNCE_MS = 300L
private const val SIGNATURE_WINDOW_CHARS = 64

internal fun adaptiveMarkdownParseDebounceMs(markdownLength: Int): Long = when {
    markdownLength >= MASSIVE_STREAM_PARSE_DEBOUNCE_CHARS -> MASSIVE_STREAM_PARSE_DEBOUNCE_MS
    markdownLength >= HUGE_STREAM_PARSE_DEBOUNCE_CHARS -> HUGE_STREAM_PARSE_DEBOUNCE_MS
    markdownLength >= LARGE_STREAM_PARSE_DEBOUNCE_CHARS -> LARGE_STREAM_PARSE_DEBOUNCE_MS
    else -> 0L
}

internal fun hasMarkdownCodeFenceMarker(markdown: String): Boolean =
    markdown.contains("```") || markdown.contains("~~~") || markdown.contains("<pre", ignoreCase = true)

internal fun shouldParseMarkdownAsync(markdown: String, isStreaming: Boolean): Boolean =
    markdown.length >= ASYNC_MARKDOWN_PARSE_THRESHOLD || (isStreaming && hasMarkdownCodeFenceMarker(markdown))

private data class MarkdownSignatureKey(
    val length: Int,
    val headHash: Int,
    val midHash: Int,
    val tailHash: Int,
    val settledHash: Int,
    val isStreaming: Boolean,
)

private fun hashWindow(text: String, start: Int, end: Int): Int {
    var h = 1
    for (i in start until end) {
        h = 31 * h + text[i].code
    }
    return h
}

private fun markdownSignatureKey(text: String, isStreaming: Boolean): MarkdownSignatureKey {
    val len = text.length
    val headEnd = minOf(len, SIGNATURE_WINDOW_CHARS)
    val tailStart = maxOf(0, len - SIGNATURE_WINDOW_CHARS)
    val midStart = maxOf(0, (len / 2) - (SIGNATURE_WINDOW_CHARS / 2))
    val midEnd = minOf(len, midStart + SIGNATURE_WINDOW_CHARS)
    return MarkdownSignatureKey(
        length = len,
        headHash = hashWindow(text, 0, headEnd),
        midHash = hashWindow(text, midStart, midEnd),
        tailHash = hashWindow(text, tailStart, len),
        settledHash = if (isStreaming) 0 else text.hashCode(),
        isStreaming = isStreaming,
    )
}

@Composable
fun MarkdownRenderer(
    markdown: String,
    messageId: String,
    onOpenArtifact: (ArtifactItem) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    baseColor: Color? = null,
    fillMaxWidth: Boolean = true,
    isStreaming: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val textColor = baseColor ?: colors.foreground
    val hasCodeFence = remember(markdown) { hasMarkdownCodeFenceMarker(markdown) }
    val shouldParseAsync = markdown.length >= ASYNC_MARKDOWN_PARSE_THRESHOLD || (isStreaming && hasCodeFence)
    val mdKey = if (shouldParseAsync) markdownSignatureKey(markdown, isStreaming) else null
    var lastChunks by remember(messageId) { mutableStateOf<List<RenderChunk>>(emptyList()) }
    val syncChunks = remember(shouldParseAsync, if (shouldParseAsync) "" else markdown) {
        if (!shouldParseAsync) {
            runCatching { groupBlocksIntoRenderChunks(parseMarkdownBlocks(markdown)) }
                .getOrElse { listOf(RenderChunk.SelectableGroup(listOf(0 to MdBlock.Paragraph(markdown)))) }
        } else {
            null
        }
    }
    val asyncChunks by produceState(
        initialValue = syncChunks ?: lastChunks,
        key1 = messageId,
        key2 = mdKey,
        key3 = shouldParseAsync,
    ) {
        if (shouldParseAsync) {
            val debounceMs = if (isStreaming && lastChunks.isNotEmpty()) {
                val tiered = adaptiveMarkdownParseDebounceMs(markdown.length)
                if (tiered > 0L) tiered else if (hasCodeFence) STREAMING_CODE_FENCE_DEBOUNCE_MS else 0L
            } else {
                0L
            }
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val parsed = runCatching {
                withContext(Dispatchers.Default) {
                    groupBlocksIntoRenderChunks(parseMarkdownBlocks(markdown))
                }
            }.getOrNull()
            if (parsed != null) {
                value = parsed
            } else if (lastChunks.isEmpty()) {
                value = listOf(RenderChunk.SelectableGroup(listOf(0 to MdBlock.Paragraph(markdown))))
            }
        }
    }
    val chunks = syncChunks ?: asyncChunks.ifEmpty { lastChunks }
    SideEffect {
        if (chunks.isNotEmpty()) lastChunks = chunks
    }
    val blockSpacing = if (compact) 6.dp else 9.dp
    val bodyStyle = if (compact) {
        MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp)
    } else {
        MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 22.sp)
    }

    val widthModifier = if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier.wrapContentWidth(Alignment.Start)

    Column(
        modifier = modifier.then(widthModifier),
        verticalArrangement = Arrangement.spacedBy(blockSpacing),
    ) {
        chunks.forEach { chunk ->
            when (chunk) {
                is RenderChunk.StandaloneCode -> {
                    MarkdownCodeFenceCard(
                        messageId = messageId,
                        language = chunk.block.language,
                        code = chunk.block.code,
                        index = chunk.block.index,
                        isStreaming = isStreaming,
                        precomputedTotalLines = chunk.block.totalLines,
                        precomputedPreviewCode = chunk.block.previewCode,
                        precomputedCanOpenArtifact = chunk.block.canOpenArtifact,
                        precomputedArtifactKind = chunk.block.artifactKind,
                        onOpenArtifact = onOpenArtifact,
                    )
                }

                is RenderChunk.StandaloneMath -> {
                    MarkdownMathBlockCard(
                        tex = chunk.block.tex,
                        textColor = textColor,
                        compact = compact,
                    )
                }

                is RenderChunk.SelectableGroup -> {
                    // Wrap non-code blocks in SelectionContainer only when settled to avoid layout thrash while streaming
                    val groupContent: @Composable () -> Unit = {
                        Column(
                            modifier = widthModifier,
                            verticalArrangement = Arrangement.spacedBy(blockSpacing),
                        ) {
                            chunk.blocks.forEach { (idx, block) ->
                                when (block) {
                                    is MdBlock.Heading -> {
                                        val style = if (compact) {
                                            when (block.level) {
                                                1 -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                else -> MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                            }
                                        } else {
                                            when (block.level) {
                                                1 -> MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                                2 -> MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                                else -> MaterialTheme.typography.labelLarge.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                        Column(
                                            modifier = Modifier.padding(top = if (idx == 0) 0.dp else if (compact) 3.dp else 6.dp, bottom = 1.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            MarkdownInlineText(
                                                text = block.text,
                                                style = style,
                                                color = if (compact) colors.foreground else textColor,
                                            )
                                            if (!compact && block.level <= 2) {
                                                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                                            }
                                        }
                                    }

                                    is MdBlock.Paragraph -> {
                                        MarkdownInlineText(
                                            text = block.text,
                                            style = bodyStyle,
                                            color = textColor,
                                        )
                                    }

                                    is MdBlock.BulletItem -> {
                                        val baseStart = if (compact) 4.dp else 6.dp
                                        val nestedStart = baseStart + (block.indentLevel * 14).dp
                                        Row(
                                            modifier = (if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                                                .padding(start = nestedStart),
                                            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            Text(
                                                text = block.indexLabel,
                                                style = bodyStyle,
                                                color = if (block.indentLevel > 0) colors.mutedForeground else colors.primary,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            MarkdownInlineText(
                                                text = block.text,
                                                style = bodyStyle,
                                                color = textColor,
                                                modifier = Modifier.weight(1f, fill = fillMaxWidth),
                                            )
                                        }
                                    }

                                    is MdBlock.Blockquote -> {
                                        Surface(
                                            shape = RoundedCornerShape(11.dp),
                                            color = colors.primary.copy(alpha = 0.07f),
                                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.2f)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .height(IntrinsicSize.Min)
                                                    .padding(
                                                        horizontal = if (compact) 10.dp else 12.dp,
                                                        vertical = if (compact) 7.dp else 9.dp,
                                                    ),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(3.dp)
                                                        .fillMaxHeight()
                                                        .background(colors.primary, RoundedCornerShape(2.dp)),
                                                )
                                                Spacer(Modifier.width(10.dp))
                                                MarkdownInlineText(
                                                    text = block.text,
                                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                                    color = colors.mutedForeground,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }

                                    is MdBlock.Divider -> {
                                        HorizontalDivider(
                                            color = colors.border.copy(alpha = 0.8f),
                                            modifier = Modifier.padding(vertical = 2.dp),
                                        )
                                    }

                                    is MdBlock.Table -> {
                                        MarkdownTableBlock(block = block, compact = compact)
                                    }

                                    is MdBlock.CodeFence, is MdBlock.MathBlock -> Unit
                                }
                            }
                        }
                    }
                    if (isStreaming) {
                        groupContent()
                    } else {
                        SelectionContainer { groupContent() }
                    }
                }
            }
        }
    }
}

private val TABLE_CODE_REGEX = Regex("`([^`]*)`")
private val TABLE_BOLD_REGEX = Regex("\\*\\*([^*]*)\\*\\*")
private val TABLE_UNDER_BOLD_REGEX = Regex("__([^_]*)__")
private val TABLE_ITALIC_REGEX = Regex("\\*([^*]*)\\*")
private val TABLE_LINK_REGEX = Regex("\\[([^\\]]+)]\\([^)]*\\)")

private fun stripTableMarkdownMarkers(raw: String): String {
    return raw
        .replace(TABLE_CODE_REGEX, "$1")
        .replace(TABLE_BOLD_REGEX, "$1")
        .replace(TABLE_UNDER_BOLD_REGEX, "$1")
        .replace(TABLE_ITALIC_REGEX, "$1")
        .replace(TABLE_LINK_REGEX, "$1")
        .trim()
}

@Composable
private fun MarkdownTableBlock(
    block: MdBlock.Table,
    compact: Boolean,
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val headerStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = if (compact) 11.5.sp else 12.5.sp,
    )
    val cellStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = if (compact) 11.5.sp else 12.5.sp,
        lineHeight = if (compact) 17.sp else 18.5.sp,
    )

    val naturalColWidths: List<Dp> = remember(block, density, headerStyle, cellStyle) {
        val hPadPx = with(density) { 24.dp.toPx() }
        val minColDp = 72.dp
        val maxColDp = 210.dp
        block.headers.mapIndexed { colIdx, header ->
            val headerW = textMeasurer.measure(stripTableMarkdownMarkers(header), style = headerStyle).size.width
            val maxRowW = block.rows.maxOfOrNull { row ->
                textMeasurer.measure(stripTableMarkdownMarkers(row.getOrElse(colIdx) { "" }), style = cellStyle).size.width
            } ?: 0
            val rawDp = with(density) { (maxOf(headerW, maxRowW) + hPadPx).toDp() }
            rawDp.coerceIn(minColDp, maxColDp)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val viewportWidth = maxWidth
        val colCount = naturalColWidths.size.coerceAtLeast(1)
        val dividerAllowance = 1.dp * (colCount - 1).coerceAtLeast(0)
        val naturalSum = naturalColWidths.fold(0.dp) { acc, w -> acc + w } + dividerAllowance
        val effectiveColWidths = remember(naturalColWidths, viewportWidth, naturalSum) {
            if (viewportWidth > 0.dp && naturalSum > 0.dp && naturalSum < viewportWidth) {
                val extraPerCol = (viewportWidth - naturalSum) / colCount
                naturalColWidths.map { it + extraPerCol }
            } else {
                naturalColWidths
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated,
            border = BorderStroke(
                width = 0.85.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (colors.isDark) 0.12f else 0.72f),
                        colors.border.copy(alpha = 0.65f),
                    ),
                ),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                // Header Row
                Row(
                    modifier = Modifier
                        .height(IntrinsicSize.Min)
                        .background(colors.secondary.copy(alpha = 0.88f)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    block.headers.forEachIndexed { colIdx, h ->
                        val w = effectiveColWidths.getOrElse(colIdx) { 120.dp }
                        Box(
                            modifier = Modifier
                                .width(w)
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            MarkdownInlineText(
                                text = h,
                                style = headerStyle,
                                color = colors.foreground,
                            )
                        }
                        if (colIdx < block.headers.lastIndex) {
                            VerticalDivider(
                                thickness = 0.75.dp,
                                color = colors.border.copy(alpha = 0.38f),
                            )
                        }
                    }
                }

                // Data Rows
                block.rows.forEachIndexed { rowIdx, row ->
                    HorizontalDivider(
                        thickness = 0.75.dp,
                        color = colors.border.copy(alpha = 0.45f),
                    )
                    Row(
                        modifier = Modifier
                            .height(IntrinsicSize.Min)
                            .background(
                                if (rowIdx % 2 == 1) {
                                    colors.background.copy(alpha = if (colors.isDark) 0.32f else 0.50f)
                                } else {
                                    Color.Transparent
                                },
                            ),
                        verticalAlignment = Alignment.Top,
                    ) {
                        block.headers.indices.forEach { colIdx ->
                            val w = effectiveColWidths.getOrElse(colIdx) { 120.dp }
                            Box(
                                modifier = Modifier
                                    .width(w)
                                    .padding(horizontal = 11.dp, vertical = 8.dp),
                                contentAlignment = Alignment.TopStart,
                            ) {
                                MarkdownInlineText(
                                    text = row.getOrElse(colIdx) { "" },
                                    style = cellStyle,
                                    color = colors.foreground.copy(alpha = 0.92f),
                                )
                            }
                            if (colIdx < block.headers.lastIndex) {
                                VerticalDivider(
                                    thickness = 0.75.dp,
                                    color = colors.border.copy(alpha = 0.24f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
