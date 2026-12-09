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
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class BulletItem(val text: String, val indexLabel: String, val indentLevel: Int = 0) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class CodeFence(val language: String, val code: String, val index: Int) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

private val HTML_ENTITY_MAP = mapOf(
    "&lt;" to "<",
    "&gt;" to ">",
    "&amp;" to "&",
    "&quot;" to "\"",
    "&#34;" to "\"",
    "&#39;" to "'",
    "&apos;" to "'",
    "&nbsp;" to " ",
    "&mdash;" to "—",
    "&ndash;" to "–",
    "&hellip;" to "…",
    "&bull;" to "•",
    "&copy;" to "©",
    "&reg;" to "®",
    "&trade;" to "™",
)

private val HTML_ENTITY_REGEX = Regex("""&(lt|gt|amp|quot|apos|nbsp|mdash|ndash|hellip|bull|copy|reg|trade|#34|#39|#\d+|#x[0-9a-fA-F]+);""")

internal fun decodeHtmlEntities(input: String): String {
    if (!input.contains('&')) return input
    return HTML_ENTITY_REGEX.replace(input) { match ->
        val raw = match.value
        HTML_ENTITY_MAP[raw.lowercase()] ?: when {
            raw.startsWith("&#x", ignoreCase = true) -> {
                raw.substring(3, raw.length - 1).toIntOrNull(16)?.let { code ->
                    if (code in 32..0x10FFFF) String(Character.toChars(code)) else raw
                } ?: raw
            }
            raw.startsWith("&#") -> {
                raw.substring(2, raw.length - 1).toIntOrNull()?.let { code ->
                    if (code in 32..0x10FFFF) String(Character.toChars(code)) else raw
                } ?: raw
            }
            else -> raw
        }
    }
}

private val STRUCTURAL_HTML_WRAPPER_REGEX = Regex("""</?(?:p|div|ul|ol|section|article|header|footer|aside|main|nav|span|font|mark|small|sub|sup)\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val HR_TAG_REGEX = Regex("""^<hr\s*/?>$""", RegexOption.IGNORE_CASE)
private val HTML_HEADING_LINE_REGEX = Regex("""^<h([1-6])\b[^>]*>(.+?)</h\1>$""", setOf(RegexOption.IGNORE_CASE))
private val HTML_LI_LINE_REGEX = Regex("""^<li\b[^>]*>(.+?)</li>$""", RegexOption.IGNORE_CASE)
private val HTML_BLOCKQUOTE_LINE_REGEX = Regex("""^<blockquote\b[^>]*>(.+?)</blockquote>$""", RegexOption.IGNORE_CASE)
private val PRE_OPEN_REGEX = Regex("""^<pre\b[^>]*>(?:\s*<code\b([^>]*)>)?""", RegexOption.IGNORE_CASE)
private val PRE_LANG_CLASS_REGEX = Regex("""(?:language-|lang-)([a-zA-Z0-9_+#.-]+)""", RegexOption.IGNORE_CASE)
private val PRE_CLOSE_REGEX = Regex("""(?:</code>\s*)?</pre>""", RegexOption.IGNORE_CASE)

private fun parseFenceHeader(trimmed: String): Pair<Char, String>? {
    if (trimmed.startsWith("```")) {
        return '`' to trimmed.dropWhile { it == '`' }.trim().lowercase().ifBlank { "text" }
    }
    if (trimmed.startsWith("~~~")) {
        return '~' to trimmed.dropWhile { it == '~' }.trim().lowercase().ifBlank { "text" }
    }
    return null
}

private fun isClosingFence(trimmed: String, openerChar: Char): Boolean {
    return (openerChar == '`' && trimmed.startsWith("```") && trimmed.dropWhile { it == '`' }.isBlank()) ||
        (openerChar == '~' && trimmed.startsWith("~~~") && trimmed.dropWhile { it == '~' }.isBlank())
}

private fun sanitizeBlockHtmlLine(line: String): String {
    if (!line.contains('<')) return line
    // Leave inline backtick code segments untouched while stripping structural HTML wrappers outside them
    val parts = StringBuilder()
    var i = 0
    while (i < line.length) {
        if (line[i] == '`') {
            val close = line.indexOf('`', i + 1)
            if (close > i) {
                parts.append(line, i, close + 1)
                i = close + 1
                continue
            }
        }
        val nextTick = line.indexOf('`', i)
        val seg = if (nextTick < 0) line.substring(i) else line.substring(i, nextTick)
        val cleaned = BR_TAG_REGEX.replace(seg, "\n")
            .let { STRUCTURAL_HTML_WRAPPER_REGEX.replace(it, "") }
        parts.append(cleaned)
        if (nextTick < 0) break
        i = nextTick
    }
    return parts.toString()
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MdBlock>()
    val paraBuf = mutableListOf<String>()
    var inCode = false
    var fenceChar = '`'
    var codeLang = ""
    val codeBuf = mutableListOf<String>()
    var fenceCounter = 0

    fun flushPara() {
        if (paraBuf.isNotEmpty()) {
            val joined = paraBuf.joinToString("\n").trim()
            if (joined.isNotEmpty()) {
                blocks.add(MdBlock.Paragraph(joined))
            }
            paraBuf.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // 1. Markdown code fences (``` or ~~~)
        if (!inCode) {
            val fence = parseFenceHeader(trimmed)
            if (fence != null) {
                flushPara()
                inCode = true
                fenceChar = fence.first
                codeLang = fence.second
                codeBuf.clear()
                i++
                continue
            }
        } else if (isClosingFence(trimmed, fenceChar)) {
            fenceCounter += 1
            blocks.add(MdBlock.CodeFence(codeLang, codeBuf.joinToString("\n"), fenceCounter))
            inCode = false
            codeLang = ""
            codeBuf.clear()
            i++
            continue
        }

        if (inCode) {
            codeBuf.add(line)
            i++
            continue
        }

        // 2. HTML <pre><code>...</code></pre> blocks rendered as native IDE CodeFence
        val preMatch = PRE_OPEN_REGEX.find(trimmed)
        if (preMatch != null) {
            flushPara()
            val attrs = preMatch.groupValues.getOrNull(1).orEmpty()
            val lang = PRE_LANG_CLASS_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.lowercase() ?: "text"
            val afterOpen = trimmed.substring(preMatch.range.last + 1)
            val preLines = mutableListOf<String>()
            val sameLineClose = PRE_CLOSE_REGEX.find(afterOpen)
            if (sameLineClose != null) {
                val inner = afterOpen.substring(0, sameLineClose.range.first)
                if (inner.isNotBlank()) preLines.add(inner)
                i++
            } else {
                if (afterOpen.isNotEmpty()) preLines.add(afterOpen)
                i++
                while (i < lines.size) {
                    val cur = lines[i]
                    val closeMatch = PRE_CLOSE_REGEX.find(cur)
                    if (closeMatch != null) {
                        val tail = cur.substring(0, closeMatch.range.first)
                        if (tail.isNotEmpty()) preLines.add(tail)
                        i++
                        break
                    } else {
                        preLines.add(cur)
                        i++
                    }
                }
            }
            fenceCounter += 1
            val decodedCode = decodeHtmlEntities(preLines.joinToString("\n"))
            blocks.add(MdBlock.CodeFence(lang, decodedCode, fenceCounter))
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___" || HR_TAG_REGEX.matches(trimmed)) {
            flushPara()
            blocks.add(MdBlock.Divider)
            i++
            continue
        }

        val hMatch = Regex("^(#{1,4})\\s+(.+)$").find(trimmed)
        if (hMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(hMatch.groupValues[1].length, sanitizeBlockHtmlLine(hMatch.groupValues[2])))
            i++
            continue
        }

        val htmlHMatch = HTML_HEADING_LINE_REGEX.find(trimmed)
        if (htmlHMatch != null) {
            flushPara()
            val lvl = htmlHMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 4) ?: 2
            blocks.add(MdBlock.Heading(lvl, htmlHMatch.groupValues[2].trim()))
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushPara()
            val qLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                qLines.add(sanitizeBlockHtmlLine(lines[i].trim().removePrefix(">").trimStart()))
                i++
            }
            blocks.add(MdBlock.Blockquote(qLines.joinToString("\n")))
            continue
        }

        val htmlBqMatch = HTML_BLOCKQUOTE_LINE_REGEX.find(trimmed)
        if (htmlBqMatch != null) {
            flushPara()
            blocks.add(MdBlock.Blockquote(sanitizeBlockHtmlLine(htmlBqMatch.groupValues[1])))
            i++
            continue
        }

        // Table detection
        if (trimmed.startsWith("|") && i + 1 < lines.size && Regex("^\\|?[\\s:-]+\\|[\\s|:-]*$").matches(lines[i + 1].trim())) {
            flushPara()
            val headers = trimmed.trim('|').split('|').map { sanitizeBlockHtmlLine(it.trim()) }
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().startsWith("|")) {
                val cells = lines[i].trim().trim('|').split('|').map { sanitizeBlockHtmlLine(it.trim()) }
                rows.add(cells)
                i++
            }
            blocks.add(MdBlock.Table(headers, rows))
            continue
        }

        val htmlLiMatch = HTML_LI_LINE_REGEX.find(trimmed)
        if (htmlLiMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(htmlLiMatch.groupValues[1]), "•"))
            i++
            continue
        }

        val indentSpaces = line.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 4 else 1 }
        val indentLevel = (indentSpaces / 2).coerceIn(0, 3)

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            val marker = if (indentLevel > 0) "◦" else "•"
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(bulletMatch.groupValues[1]), marker, indentLevel))
            i++
            continue
        }

        val numMatch = Regex("^(\\d+\\.)\\s+(.+)$").find(trimmed)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(numMatch.groupValues[2]), numMatch.groupValues[1], indentLevel))
            i++
            continue
        }

        val sanitizedLine = sanitizeBlockHtmlLine(line)
        if (sanitizedLine.isNotBlank()) {
            paraBuf.add(sanitizedLine)
        }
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
    compact: Boolean = false,
    baseColor: Color? = null,
) {
    val colors = LocalStudioColors.current
    val textColor = baseColor ?: colors.foreground
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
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
        blocks.forEachIndexed { idx, block ->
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
    val canOpenArtifact = remember(language, code) {
        ArtifactEngine.isArtifactCandidate(language, code)
    }
    val kind = remember(language) { ArtifactEngine.detectArtifactKind(language) }
    val previewable = kind == "html" || kind == "svg" || kind == "mermaid" || kind == "markdown"

    IdeCodeBlockCard(
        language = language,
        code = code,
        canOpenArtifact = canOpenArtifact,
        previewable = previewable,
        onOpenArtifact = {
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
                ),
            )
        },
    )
}

private val INLINE_TOKEN_REGEX = Regex(
    pattern = """(``[^`\n]+``|`[^`\n]+`|<(strong|b|em|i|u|s|del|strike|code)\b[^>]*>[\s\S]*?</\2>|<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>|<br\s*/?>|</?(?:p|div|span|mark|small|sub|sup|ul|ol|li)\b[^>]*>|\*\*\*(\S(?:[\s\S]*?\S)?)\*\*\*|\*\*(\S(?:[\s\S]*?\S)?)\*\*|(?<![a-zA-Z0-9])__(\S(?:[\s\S]*?\S)?)__(?![a-zA-Z0-9])|~~(\S(?:[\s\S]*?\S)?)~~|\*(\S(?:[^*\n]*?\S)?)\*|(?<![a-zA-Z0-9])_(\S(?:[^_\n]*?\S)?)_(?![a-zA-Z0-9])|\[([^\]]+)\]\(([^)\s]+)\)|https?://[^\s)>\]"']+)""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val CODE_TAG_INNER_REGEX = Regex("""^<code\b[^>]*>([\s\S]*?)</code>$""", RegexOption.IGNORE_CASE)
private val PAIRED_HTML_INNER_REGEX = Regex("""^<(strong|b|em|i|u|s|del|strike)\b[^>]*>([\s\S]*?)</\1>$""", RegexOption.IGNORE_CASE)
private val LINK_HTML_REGEX = Regex("""^<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>$""", RegexOption.IGNORE_CASE)

private fun AnnotatedString.Builder.appendInlineMarkdown(
    text: String,
    colors: StudioColors,
    codeFontSize: TextUnit,
    depth: Int = 0,
) {
    if (text.isEmpty()) return
    val hasMarkupHint = text.any { ch ->
        ch == '*' || ch == '_' || ch == '`' || ch == '<' || ch == '[' || ch == '&' || ch == '~' || ch == ':'
    }
    if (!hasMarkupHint) {
        append(text)
        return
    }
    if (depth > 6) {
        append(decodeHtmlEntities(text))
        return
    }

    var cursor = 0
    for (match in INLINE_TOKEN_REGEX.findAll(text)) {
        if (match.range.first > cursor) {
            append(decodeHtmlEntities(text.substring(cursor, match.range.first)))
        }
        val token = match.value
        val codeSpanStyle = SpanStyle(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = codeFontSize,
            background = colors.secondary,
            color = colors.primary,
        )

        when {
            // 1. Double-backtick inline code (verbatim, no HTML decoding or markdown parsing)
            token.startsWith("``") && token.endsWith("``") && token.length > 4 -> {
                withStyle(codeSpanStyle) {
                    append("\u200A${token.substring(2, token.length - 2)}\u200A")
                }
            }

            // 2. Single-backtick inline code (verbatim)
            token.startsWith("`") && token.endsWith("`") && token.length > 2 -> {
                withStyle(codeSpanStyle) {
                    append("\u200A${token.substring(1, token.length - 1)}\u200A")
                }
            }

            // 3. HTML <code>...</code>
            CODE_TAG_INNER_REGEX.matches(token) -> {
                val inner = CODE_TAG_INNER_REGEX.find(token)?.groupValues?.getOrNull(1).orEmpty()
                withStyle(codeSpanStyle) {
                    append("\u200A${decodeHtmlEntities(inner)}\u200A")
                }
            }

            // 4. HTML <br> / <br/>
            BR_TAG_REGEX.matches(token) -> {
                append('\n')
            }

            // 5. Stray structural HTML tags outside code
            STRUCTURAL_HTML_WRAPPER_REGEX.matches(token) || token.startsWith("<li", ignoreCase = true) || token.equals("</li>", ignoreCase = true) -> {
                // Skip structural HTML wrapper tags cleanly
            }

            // 6. HTML <a href="...">label</a>
            LINK_HTML_REGEX.matches(token) -> {
                val m = LINK_HTML_REGEX.find(token)
                val url = m?.groupValues?.getOrNull(1).orEmpty()
                val label = m?.groupValues?.getOrNull(2).orEmpty()
                pushStringAnnotation("URL", url)
                withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) {
                    appendInlineMarkdown(label, colors, codeFontSize, depth + 1)
                }
                pop()
            }

            // 7. Paired inline HTML formatting tags (<strong>, <b>, <em>, <i>, <u>, <s>, <del>, <strike>)
            PAIRED_HTML_INNER_REGEX.matches(token) -> {
                val m = PAIRED_HTML_INNER_REGEX.find(token)
                val tag = m?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
                val inner = m?.groupValues?.getOrNull(2).orEmpty()
                val spanStyle = when (tag) {
                    "strong", "b" -> SpanStyle(fontWeight = FontWeight.Bold)
                    "em", "i" -> SpanStyle(fontStyle = FontStyle.Italic)
                    "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                    "s", "del", "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    else -> SpanStyle()
                }
                withStyle(spanStyle) {
                    appendInlineMarkdown(inner, colors, codeFontSize, depth + 1)
                }
            }

            // 8. Markdown ***bold italic***
            token.startsWith("***") && token.endsWith("***") && token.length > 6 -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(token.substring(3, token.length - 3), colors, codeFontSize, depth + 1)
                }
            }

            // 9. Markdown **bold** or __bold__
            (token.startsWith("**") && token.endsWith("**") && token.length > 4) ||
                (token.startsWith("__") && token.endsWith("__") && token.length > 4) -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendInlineMarkdown(token.substring(2, token.length - 2), colors, codeFontSize, depth + 1)
                }
            }

            // 10. Markdown ~~strikethrough~~
            token.startsWith("~~") && token.endsWith("~~") && token.length > 4 -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendInlineMarkdown(token.substring(2, token.length - 2), colors, codeFontSize, depth + 1)
                }
            }

            // 11. Markdown *italic* or _italic_
            (token.startsWith("*") && token.endsWith("*") && token.length > 2) ||
                (token.startsWith("_") && token.endsWith("_") && token.length > 2) -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(token.substring(1, token.length - 1), colors, codeFontSize, depth + 1)
                }
            }

            // 12. Markdown [label](url)
            token.startsWith("[") -> {
                val m = Regex("""^\[([^\]]+)\]\(([^)\s]+)\)$""").find(token)
                if (m != null) {
                    val label = m.groupValues[1]
                    val url = m.groupValues[2]
                    pushStringAnnotation("URL", url)
                    withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) {
                        appendInlineMarkdown(label, colors, codeFontSize, depth + 1)
                    }
                    pop()
                } else {
                    append(decodeHtmlEntities(token))
                }
            }

            // 13. Bare URL
            token.startsWith("http", ignoreCase = true) -> {
                pushStringAnnotation("URL", token)
                withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) {
                    append(token)
                }
                pop()
            }

            else -> append(decodeHtmlEntities(token))
        }
        cursor = match.range.last + 1
    }

    if (cursor < text.length) {
        append(decodeHtmlEntities(text.substring(cursor)))
    }
}

@Suppress("DEPRECATION")
@Composable
fun MarkdownInlineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current
    val codeFontSize = remember(style.fontSize) {
        if (style.fontSize != TextUnit.Unspecified && style.fontSize.value <= 13.5f) {
            11.5.sp
        } else {
            13.sp
        }
    }

    val annotated: AnnotatedString = remember(text, colors, codeFontSize) {
        buildAnnotatedString {
            appendInlineMarkdown(
                text = text,
                colors = colors,
                codeFontSize = codeFontSize,
            )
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
