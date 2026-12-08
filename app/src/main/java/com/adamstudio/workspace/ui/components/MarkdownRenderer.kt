package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class BulletItem(val text: String, val indexLabel: String) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class CodeFence(val language: String, val code: String, val index: Int) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MdBlock>()
    val paraBuf = mutableListOf<String>()
    var inCode = false
    var codeLang = ""
    val codeBuf = mutableListOf<String>()
    var fenceCounter = 0

    fun flushPara() {
        if (paraBuf.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paraBuf.joinToString("\n")))
            paraBuf.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.startsWith("```")) {
            if (!inCode) {
                flushPara()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim().lowercase().ifBlank { "text" }
                codeBuf.clear()
            } else {
                fenceCounter += 1
                blocks.add(MdBlock.CodeFence(codeLang, codeBuf.joinToString("\n"), fenceCounter))
                inCode = false
                codeLang = ""
                codeBuf.clear()
            }
            i++
            continue
        }

        if (inCode) {
            codeBuf.add(line)
            i++
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            flushPara()
            blocks.add(MdBlock.Divider)
            i++
            continue
        }

        val hMatch = Regex("^(#{1,4})\\s+(.+)$").find(trimmed)
        if (hMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(hMatch.groupValues[1].length, hMatch.groupValues[2]))
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushPara()
            val qLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                qLines.add(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            blocks.add(MdBlock.Blockquote(qLines.joinToString("\n")))
            continue
        }

        // Table detection
        if (trimmed.startsWith("|") && i + 1 < lines.size && Regex("^\\|?[\\s:-]+\\|[\\s|:-]*$").matches(lines[i + 1].trim())) {
            flushPara()
            val headers = trimmed.trim('|').split('|').map { it.trim() }
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().startsWith("|")) {
                val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                rows.add(cells)
                i++
            }
            blocks.add(MdBlock.Table(headers, rows))
            continue
        }

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(bulletMatch.groupValues[1], "•"))
            i++
            continue
        }

        val numMatch = Regex("^(\\d+\\.)\\s+(.+)$").find(trimmed)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(numMatch.groupValues[2], numMatch.groupValues[1]))
            i++
            continue
        }

        paraBuf.add(line)
        i++
    }

    if (inCode && codeBuf.isNotEmpty()) {
        fenceCounter += 1
        blocks.add(MdBlock.CodeFence(codeLang, codeBuf.joinToString("\n"), fenceCounter))
    }
    flushPara()
    return blocks
}

@Composable
fun MarkdownRenderer(
    markdown: String,
    messageId: String,
    onOpenArtifact: (ArtifactItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    }
                    InlineFormattedText(
                        text = block.text,
                        style = style,
                        color = colors.foreground,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }

                is MdBlock.Paragraph -> {
                    InlineFormattedText(
                        text = block.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.foreground,
                    )
                }

                is MdBlock.BulletItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = block.indexLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.primary,
                            fontWeight = FontWeight.Bold,
                        )
                        InlineFormattedText(
                            text = block.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MdBlock.Blockquote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.primary.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(22.dp)
                                .background(colors.primary, RoundedCornerShape(2.dp)),
                        )
                        Spacer(Modifier.width(10.dp))
                        InlineFormattedText(
                            text = block.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.mutedForeground,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MdBlock.Divider -> {
                    HorizontalDivider(color = colors.border)
                }

                is MdBlock.Table -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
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
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                block.headers.forEach { h ->
                                    Text(
                                        text = h,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.foreground,
                                        modifier = Modifier.width(115.dp),
                                    )
                                }
                            }
                            block.rows.forEach { row ->
                                HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    block.headers.indices.forEach { colIdx ->
                                        Text(
                                            text = row.getOrElse(colIdx) { "" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.foreground,
                                            modifier = Modifier.width(115.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                is MdBlock.CodeFence -> {
                    MarkdownCodeFenceCard(
                        messageId = messageId,
                        language = block.language,
                        code = block.code,
                        index = block.index,
                        onOpenArtifact = onOpenArtifact,
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownCodeFenceCard(
    messageId: String,
    language: String,
    code: String,
    index: Int,
    onOpenArtifact: (ArtifactItem) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val canOpenArtifact = remember(language, code) {
        ArtifactEngine.isArtifactCandidate(language, code)
    }
    val kind = remember(language) { ArtifactEngine.detectArtifactKind(language) }
    val previewable = kind == "html" || kind == "svg" || kind == "mermaid" || kind == "markdown"

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.codeBackground,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.mutedForeground,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (canOpenArtifact) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.primary.copy(alpha = 0.16f))
                                .clickable {
                                    onOpenArtifact(
                                        ArtifactItem(
                                            id = "$messageId-artifact-$index",
                                            title = when (kind) {
                                                "html" -> "HTML Preview #$index"
                                                "svg" -> "SVG Graphic #$index"
                                                "mermaid" -> "Mermaid Diagram #$index"
                                                "markdown" -> "Markdown Doc #$index"
                                                else -> "${language.uppercase()} #$index"
                                            },
                                            language = language,
                                            content = code,
                                            kind = kind,
                                        )
                                    )
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (previewable) Icons.Filled.PlayArrow else Icons.Filled.Layers,
                                contentDescription = "Open in Canvas",
                                tint = colors.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (previewable) "Live Canvas" else "IDE",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("code", code))
                                copied = true
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentDescription = "Copy code",
                            tint = if (copied) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = if (copied) "Copied" else "Copy",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (copied) colors.emerald else colors.mutedForeground,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = code,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.foreground,
                )
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun InlineFormattedText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current

    val annotated: AnnotatedString = remember(text, colors) {
        buildAnnotatedString {
            val tokenRegex = Regex("""(\*\*[^*]+\*\*|`[^`]+`|\[[^\]]+\]\([^)]+\)|\*[^*]+\*|https?://[^\s)>]+)""")
            var cursor = 0
            for (match in tokenRegex.findAll(text)) {
                if (match.range.first > cursor) {
                    append(text.substring(cursor, match.range.first))
                }
                val token = match.value
                when {
                    token.startsWith("**") && token.endsWith("**") && token.length > 4 -> {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(token.substring(2, token.length - 2))
                        }
                    }
                    token.startsWith("*") && token.endsWith("*") && token.length > 2 -> {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(token.substring(1, token.length - 1))
                        }
                    }
                    token.startsWith("`") && token.endsWith("`") && token.length > 2 -> {
                        withStyle(
                            SpanStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 13.sp,
                                background = colors.secondary,
                                color = colors.foreground.copy(alpha = 0.94f),
                            )
                        ) {
                            append(" ${token.substring(1, token.length - 1)} ")
                        }
                    }
                    token.startsWith("[") -> {
                        val m = Regex("""\[([^\]]+)\]\(([^)]+)\)""").find(token)
                        if (m != null) {
                            val label = m.groupValues[1]
                            val url = m.groupValues[2]
                            pushStringAnnotation("URL", url)
                            withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) {
                                append(label)
                            }
                            pop()
                        } else {
                            append(token)
                        }
                    }
                    token.startsWith("http") -> {
                        pushStringAnnotation("URL", token)
                        withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) {
                            append(token)
                        }
                        pop()
                    }
                    else -> append(token)
                }
                cursor = match.range.last + 1
            }
            if (cursor < text.length) {
                append(text.substring(cursor))
            }
        }
    }

    ClickableText(
        text = annotated,
        style = style.copy(color = color),
        modifier = modifier,
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let { ann ->
                runCatching { uriHandler.openUri(ann.item) }
            }
        },
    )
}
