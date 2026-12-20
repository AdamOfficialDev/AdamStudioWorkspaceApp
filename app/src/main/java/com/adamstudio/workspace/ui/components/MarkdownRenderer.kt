package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ASYNC_MARKDOWN_PARSE_THRESHOLD = 4_000

@Composable
fun MarkdownRenderer(
    markdown: String,
    messageId: String,
    onOpenArtifact: (ArtifactItem) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    baseColor: Color? = null,
) {
    val colors = LocalStudioColors.current
    val textColor = baseColor ?: colors.foreground
    val shouldParseAsync = markdown.length >= ASYNC_MARKDOWN_PARSE_THRESHOLD
    var lastChunks by remember(messageId) { mutableStateOf<List<RenderChunk>>(emptyList()) }
    val syncChunks = remember(markdown, shouldParseAsync) {
        if (!shouldParseAsync) {
            groupBlocksIntoRenderChunks(parseMarkdownBlocks(markdown))
        } else {
            null
        }
    }
    val asyncChunks by produceState(
        initialValue = syncChunks ?: lastChunks,
        key1 = messageId,
        key2 = if (shouldParseAsync) markdown else "",
        key3 = shouldParseAsync,
    ) {
        if (shouldParseAsync) {
            value = withContext(Dispatchers.Default) {
                groupBlocksIntoRenderChunks(parseMarkdownBlocks(markdown))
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

    Column(
        modifier = modifier.fillMaxWidth(),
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
                    // Wrap non-code blocks in SelectionContainer without nesting inside IdeCodeBlockCard
                    SelectionContainer {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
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
                                            modifier = Modifier
                                                .fillMaxWidth()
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
                                                modifier = Modifier.weight(1f),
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
                                        Surface(
                                            shape = RoundedCornerShape(11.dp),
                                            color = colors.cardElevated,
                                            border = BorderStroke(1.dp, colors.border),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                        ) {
                                            Column {
                                                Row(
                                                    modifier = Modifier
                                                        .background(colors.secondary)
                                                        .padding(horizontal = 11.dp, vertical = 8.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                ) {
                                                    block.headers.forEach { h ->
                                                        MarkdownInlineText(
                                                            text = h,
                                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                            color = colors.foreground,
                                                            modifier = Modifier.widthIn(min = 96.dp, max = 210.dp),
                                                        )
                                                    }
                                                }
                                                block.rows.forEachIndexed { rowIdx, row ->
                                                    HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                                                    Row(
                                                        modifier = Modifier
                                                            .background(if (rowIdx % 2 == 1) colors.background.copy(alpha = 0.35f) else Color.Transparent)
                                                            .padding(horizontal = 11.dp, vertical = 7.dp),
                                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                    ) {
                                                        block.headers.indices.forEach { colIdx ->
                                                            MarkdownInlineText(
                                                                text = row.getOrElse(colIdx) { "" },
                                                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                                                color = colors.foreground,
                                                                modifier = Modifier.widthIn(min = 96.dp, max = 210.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    is MdBlock.CodeFence, is MdBlock.MathBlock -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
