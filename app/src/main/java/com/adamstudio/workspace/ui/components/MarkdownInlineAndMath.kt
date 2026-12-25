package com.adamstudio.workspace.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.ArtifactEngine
import androidx.core.graphics.createBitmap
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import ru.noties.jlatexmath.JLatexMathDrawable

private data class RenderedLatexBitmap(
    val bitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val byteSize: Int,
)

private const val MAX_LATEX_CACHE_BYTES = 6 * 1024 * 1024
private val latexBitmapCache = object : LruCache<String, RenderedLatexBitmap>(MAX_LATEX_CACHE_BYTES) {
    override fun sizeOf(key: String, value: RenderedLatexBitmap): Int = value.byteSize.coerceAtLeast(1)
}

private fun renderLatexBitmap(
    tex: String,
    textSizePx: Float,
    colorArgb: Int,
    paddingPx: Int = 4,
    centered: Boolean = true,
): RenderedLatexBitmap? {
    val clean = tex.trim()
    if (clean.isBlank()) return null
    val bucketSize = textSizePx.coerceAtLeast(12f).toInt()
    val cacheKey = "${clean.hashCode()}|${clean.length}|$bucketSize|$colorArgb|$paddingPx|$centered|$clean"
    latexBitmapCache.get(cacheKey)?.let { return it }
    val maxW = if (centered) 2400 else 1600
    val maxH = if (centered) 1200 else 600
    return runCatching {
        val drawable = JLatexMathDrawable.builder(clean)
            .textSize(textSizePx.coerceAtLeast(12f))
            .color(colorArgb)
            .padding(paddingPx)
            .background(android.graphics.Color.TRANSPARENT)
            .align(if (centered) JLatexMathDrawable.ALIGN_CENTER else JLatexMathDrawable.ALIGN_LEFT)
            .build()
        val w = drawable.intrinsicWidth.coerceIn(1, maxW)
        val h = drawable.intrinsicHeight.coerceIn(1, maxH)
        val bmp = createBitmap(w, h)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        RenderedLatexBitmap(
            bitmap = bmp.asImageBitmap(),
            widthPx = w,
            heightPx = h,
            byteSize = bmp.allocationByteCount,
        ).also { latexBitmapCache.put(cacheKey, it) }
    }.getOrNull()
}

@Composable
internal fun MarkdownMathBlockCard(
    tex: String,
    textColor: Color,
    compact: Boolean,
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current
    val colorArgb = textColor.toArgb()
    val mathPx = with(density) { (if (compact) 15.sp else 18.sp).toPx() }
    val rendered = remember(tex, colorArgb, mathPx) {
        renderLatexBitmap(
            tex = tex,
            textSizePx = mathPx,
            colorArgb = colorArgb,
            paddingPx = 10,
            centered = true,
        )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.22f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!compact) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.secondary.copy(alpha = 0.65f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "LaTeX Formula",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (rendered != null) {
                    val widthDp = with(density) { rendered.widthPx.toDp() }
                    val heightDp = with(density) { rendered.heightPx.toDp() }
                    Image(
                        bitmap = rendered.bitmap,
                        contentDescription = "Rumus matematika: $tex",
                        modifier = Modifier
                            .width(widthDp)
                            .height(heightDp),
                    )
                } else {
                    Text(
                        text = tex,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = colors.foreground,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MarkdownCodeFenceCard(
    messageId: String,
    language: String,
    code: String,
    index: Int,
    onOpenArtifact: (ArtifactItem) -> Unit,
    isStreaming: Boolean = false,
    precomputedTotalLines: Int? = null,
    precomputedPreviewCode: String? = null,
    precomputedCanOpenArtifact: Boolean? = null,
    precomputedArtifactKind: String? = null,
) {
    val canOpenArtifact = precomputedCanOpenArtifact ?: remember(language, code) {
        ArtifactEngine.isArtifactCandidate(language, code)
    }
    val kind = precomputedArtifactKind ?: remember(language, code) {
        ArtifactEngine.detectArtifactKind(language, code)
    }
    val previewable = kind == "reanimate" || kind == "html" || kind == "svg" || kind == "mermaid" || kind == "markdown"

    IdeCodeBlockCard(
        language = language,
        code = code,
        canOpenArtifact = canOpenArtifact,
        previewable = previewable,
        isStreaming = isStreaming,
        precomputedTotalLines = precomputedTotalLines,
        precomputedPreviewCode = precomputedPreviewCode,
        onOpenArtifact = {
            onOpenArtifact(
                ArtifactItem(
                    id = "$messageId-artifact-$index",
                    title = when (kind) {
                        "reanimate" -> "Reanimate Reel #$index"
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

private val PAIRED_INLINE_HTML_TAGS = setOf("strong", "b", "em", "i", "u", "s", "del", "strike", "code")
private val STRUCTURAL_HTML_TAG_NAMES = setOf(
    "p", "div", "ul", "ol", "li", "section", "article", "header",
    "footer", "aside", "main", "nav", "span", "font", "mark", "small", "sub", "sup",
)
private val CODE_TAG_INNER_REGEX = Regex("""^<code\b[^>]*>([\s\S]*?)</code>$""", RegexOption.IGNORE_CASE)
private val PAIRED_HTML_INNER_REGEX = Regex("""^<(strong|b|em|i|u|s|del|strike)\b[^>]*>([\s\S]*?)</\1>$""", RegexOption.IGNORE_CASE)
private val LINK_HTML_REGEX = Regex("""^<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>$""", RegexOption.IGNORE_CASE)
private val CURRENCY_ONLY_REGEX = Regex("""^[0-9,.\s+\-–—]+(?:[kmbKMB])?$""")
private val MARKDOWN_LINK_REGEX = Regex("""^\[([^\]]+)\]\(([^)\s]+)\)$""")
private const val MAX_INLINE_REGEX_SEGMENT_CHARS = 12_000
private const val MAX_INLINE_SPAN_CHARS = 512
private const val MAX_HTML_OPEN_TAG_CHARS = 256

private fun isAsciiAlphaNum(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

private fun isUrlTerminator(c: Char): Boolean = c.isWhitespace() || c == ')' || c == '>' || c == ']' || c == '"' || c == '\''

private class EmphasisCloseCache {
    private var lastSearchFrom = -1
    private var cachedClosePos = -1

    fun findNextValidClose(
        text: String,
        fromIndex: Int,
        delim: String,
        requireWordBoundaryAfter: Boolean,
        maxSpanChars: Int,
    ): Int {
        val len = text.length
        val dLen = delim.length
        if (cachedClosePos == Int.MAX_VALUE && fromIndex >= lastSearchFrom) return -1
        if (cachedClosePos >= fromIndex && cachedClosePos != Int.MAX_VALUE) {
            return if (cachedClosePos - fromIndex <= maxSpanChars) cachedClosePos else -1
        }
        var search = fromIndex
        lastSearchFrom = fromIndex
        while (search <= len - dLen) {
            val idx = text.indexOf(delim, search)
            if (idx < 0) {
                cachedClosePos = Int.MAX_VALUE
                return -1
            }
            val prevOk = idx > 0 && !text[idx - 1].isWhitespace()
            val afterPos = idx + dLen
            val afterOk = !requireWordBoundaryAfter || afterPos >= len || !isAsciiAlphaNum(text[afterPos])
            if (prevOk && afterOk) {
                cachedClosePos = idx
                return if (idx - fromIndex <= maxSpanChars) idx else -1
            }
            search = idx + 1
        }
        cachedClosePos = Int.MAX_VALUE
        return -1
    }
}

private fun findClosingHtmlTag(
    text: String,
    fromIndex: Int,
    tagLower: String,
    closeTagCache: MutableMap<String, Int>,
): IntRange? {
    val cached = closeTagCache[tagLower] ?: -1
    if (cached == Int.MAX_VALUE) return null
    val closeNeedle = "</$tagLower"
    val limit = minOf(text.length, fromIndex + MAX_INLINE_SPAN_CHARS)
    if (cached >= fromIndex) {
        val afterName = cached + closeNeedle.length
        return if (cached < limit && afterName < text.length && text[afterName] == '>') {
            cached..afterName
        } else {
            null
        }
    }
    var search = fromIndex
    while (search < text.length) {
        val idx = text.indexOf(closeNeedle, search, ignoreCase = true)
        if (idx < 0) {
            closeTagCache[tagLower] = Int.MAX_VALUE
            return null
        }
        val afterName = idx + closeNeedle.length
        if (afterName < text.length && text[afterName] == '>') {
            closeTagCache[tagLower] = idx
            return if (idx < limit) idx..afterName else null
        }
        search = afterName
    }
    closeTagCache[tagLower] = Int.MAX_VALUE
    return null
}

private fun findInlineMathParenClose(text: String, start: Int): Int {
    val len = text.length
    val limit = minOf(len, start + MAX_INLINE_SPAN_CHARS)
    var j = start + 2
    while (j < limit) {
        val ch = text[j]
        if (ch == '\n') return -1
        if (ch == '\\') {
            if (j + 1 >= len || text[j + 1] == '\n') return -1
            if (text[j + 1] == ')') {
                return if (j + 1 > start + 3) j + 1 else -1
            }
            j += 2
            continue
        }
        j++
    }
    return -1
}

private fun findInlineDollarClose(text: String, start: Int): Int {
    val len = text.length
    if (start > 0 && (text[start - 1] == '\\' || text[start - 1] == '$' || text[start - 1].isDigit())) return -1
    if (start + 1 >= len || text[start + 1].isWhitespace() || text[start + 1] == '$') return -1
    val limit = minOf(len, start + 182)
    var j = start + 1
    while (j < limit) {
        val ch = text[j]
        if (ch == '\n') return -1
        if (ch == '$') {
            val prevOk = !text[j - 1].isWhitespace()
            val nextOk = j + 1 >= len || !text[j + 1].isDigit()
            return if (prevOk && nextOk) j else -1
        }
        j++
    }
    return -1
}

private fun findMarkdownLinkEnd(text: String, start: Int): Int {
    val len = text.length
    val limit = minOf(len, start + MAX_INLINE_SPAN_CHARS)
    var closeBracket = -1
    var k = start + 1
    while (k < limit) {
        if (text[k] == ']') {
            closeBracket = k
            break
        }
        k++
    }
    if (closeBracket <= start + 1) return -1
    if (closeBracket + 1 >= len || text[closeBracket + 1] != '(') return -1
    var j = closeBracket + 2
    if (j >= len || text[j].isWhitespace() || text[j] == ')') return -1
    while (j < limit) {
        val ch = text[j]
        if (ch.isWhitespace()) return -1
        if (ch == ')') return j
        j++
    }
    return -1
}

internal fun findInlineTokenRanges(text: String): List<IntRange> {
    val len = text.length
    if (len == 0) return emptyList()
    val ranges = mutableListOf<IntRange>()
    val tripleStarCache = EmphasisCloseCache()
    val doubleStarCache = EmphasisCloseCache()
    val doubleUnderCache = EmphasisCloseCache()
    val doubleTildeCache = EmphasisCloseCache()
    val singleStarCache = EmphasisCloseCache()
    val singleUnderCache = EmphasisCloseCache()
    val closeTagCache = HashMap<String, Int>()
    var cachedGtPos = -1
    var cachedDoubleBacktick = -1
    var cachedSingleBacktick = -1

    var i = 0
    while (i < len) {
        val ch = text[i]
        var tokenEnd = -1

        when (ch) {
            '`' -> {
                if (i + 1 < len && text[i + 1] == '`') {
                    if (cachedDoubleBacktick != Int.MAX_VALUE) {
                        val close = if (cachedDoubleBacktick >= i + 2) {
                            cachedDoubleBacktick
                        } else {
                            val found = text.indexOf("``", i + 2)
                            cachedDoubleBacktick = if (found < 0) Int.MAX_VALUE else found
                            found
                        }
                        if (close > i + 2 && close - (i + 2) < MAX_INLINE_SPAN_CHARS) {
                            val nl = text.indexOf('\n', i + 2)
                            if (nl < 0 || close < nl) tokenEnd = close + 1
                        }
                    }
                } else if (cachedSingleBacktick != Int.MAX_VALUE) {
                    val close = if (cachedSingleBacktick >= i + 1) {
                        cachedSingleBacktick
                    } else {
                        val found = text.indexOf('`', i + 1)
                        cachedSingleBacktick = if (found < 0) Int.MAX_VALUE else found
                        found
                    }
                    if (close > i + 1 && close - (i + 1) < MAX_INLINE_SPAN_CHARS) {
                        val nl = text.indexOf('\n', i + 1)
                        if (nl < 0 || close < nl) tokenEnd = close
                    }
                }
            }

            '\\' -> {
                if (i + 1 < len && text[i + 1] == '(') {
                    val close = findInlineMathParenClose(text, i)
                    if (close > i) {
                        tokenEnd = close
                    }
                }
            }

            '$' -> {
                val close = findInlineDollarClose(text, i)
                if (close > i) {
                    tokenEnd = close
                }
            }

            '<' -> {
                if (cachedGtPos != Int.MAX_VALUE && i + 1 < len && (text[i + 1] == '/' || text[i + 1].isLetter())) {
                    val isClosingTag = text[i + 1] == '/'
                    val nameStart = if (isClosingTag) i + 2 else i + 1
                    var nameEnd = nameStart
                    while (nameEnd < len && text[nameEnd].isLetterOrDigit()) nameEnd++
                    if (nameEnd > nameStart) {
                        val gt = if (cachedGtPos >= nameEnd) {
                            cachedGtPos
                        } else {
                            val found = text.indexOf('>', nameEnd)
                            cachedGtPos = if (found < 0) Int.MAX_VALUE else found
                            found
                        }
                        if (gt >= 0 && gt - i <= MAX_HTML_OPEN_TAG_CHARS) {
                            val tagLower = text.substring(nameStart, nameEnd).lowercase()
                            val openTag = text.substring(i, gt + 1)
                            when {
                                !isClosingTag && tagLower == "br" && BR_TAG_REGEX.matches(openTag) -> {
                                    tokenEnd = gt
                                }
                                !isClosingTag && tagLower == "a" -> {
                                    val closeRange = findClosingHtmlTag(text, gt + 1, "a", closeTagCache)
                                    if (closeRange != null) {
                                        val candidate = text.substring(i, closeRange.last + 1)
                                        if (LINK_HTML_REGEX.matches(candidate)) {
                                            tokenEnd = closeRange.last
                                        }
                                    }
                                }
                                !isClosingTag && tagLower in PAIRED_INLINE_HTML_TAGS -> {
                                    val closeRange = findClosingHtmlTag(text, gt + 1, tagLower, closeTagCache)
                                    if (closeRange != null) {
                                        tokenEnd = closeRange.last
                                    }
                                }
                                tagLower in STRUCTURAL_HTML_TAG_NAMES && (STRUCTURAL_HTML_WRAPPER_REGEX.matches(openTag) || openTag.startsWith("<li", ignoreCase = true) || openTag.equals("</li>", ignoreCase = true)) -> {
                                    tokenEnd = gt
                                }
                            }
                        }
                    }
                }
            }

            '*' -> {
                when {
                    i + 2 < len && text[i + 1] == '*' && text[i + 2] == '*' -> {
                        if (i + 3 < len && !text[i + 3].isWhitespace()) {
                            val close = tripleStarCache.findNextValidClose(text, i + 3, "***", false, MAX_INLINE_SPAN_CHARS)
                            if (close >= i + 3) tokenEnd = close + 2
                        }
                    }
                    i + 1 < len && text[i + 1] == '*' -> {
                        if (i + 2 < len && !text[i + 2].isWhitespace()) {
                            val close = doubleStarCache.findNextValidClose(text, i + 2, "**", false, MAX_INLINE_SPAN_CHARS)
                            if (close >= i + 2) tokenEnd = close + 1
                        }
                    }
                    i + 1 < len && !text[i + 1].isWhitespace() && text[i + 1] != '*' -> {
                        val close = singleStarCache.findNextValidClose(text, i + 1, "*", false, MAX_INLINE_SPAN_CHARS)
                        if (close >= i + 1) {
                            val nl = text.indexOf('\n', i + 1)
                            if (nl < 0 || close < nl) tokenEnd = close
                        }
                    }
                }
            }

            '_' -> {
                val prevBoundaryOk = i == 0 || !isAsciiAlphaNum(text[i - 1])
                if (prevBoundaryOk) {
                    if (i + 1 < len && text[i + 1] == '_') {
                        if (i + 2 < len && !text[i + 2].isWhitespace()) {
                            val close = doubleUnderCache.findNextValidClose(text, i + 2, "__", true, MAX_INLINE_SPAN_CHARS)
                            if (close >= i + 2) tokenEnd = close + 1
                        }
                    } else if (i + 1 < len && !text[i + 1].isWhitespace() && text[i + 1] != '_') {
                        val close = singleUnderCache.findNextValidClose(text, i + 1, "_", true, MAX_INLINE_SPAN_CHARS)
                        if (close >= i + 1) {
                            val nl = text.indexOf('\n', i + 1)
                            if (nl < 0 || close < nl) tokenEnd = close
                        }
                    }
                }
            }

            '~' -> {
                if (i + 1 < len && text[i + 1] == '~' && i + 2 < len && !text[i + 2].isWhitespace()) {
                    val close = doubleTildeCache.findNextValidClose(text, i + 2, "~~", false, MAX_INLINE_SPAN_CHARS)
                    if (close >= i + 2) tokenEnd = close + 1
                }
            }

            '[' -> {
                val linkEnd = findMarkdownLinkEnd(text, i)
                if (linkEnd > i) tokenEnd = linkEnd
            }

            'h', 'H' -> {
                if (text.startsWith("https://", i, ignoreCase = true) || text.startsWith("http://", i, ignoreCase = true)) {
                    val schemeLen = if (text.startsWith("https://", i, ignoreCase = true)) 8 else 7
                    var j = i + schemeLen
                    while (j < len && !isUrlTerminator(text[j])) j++
                    if (j > i + schemeLen) tokenEnd = j - 1
                }
            }
        }

        if (tokenEnd >= i) {
            ranges.add(i..tokenEnd)
            i = tokenEnd + 1
        } else {
            i++
        }
    }
    return ranges
}

private fun extractInlineLatex(token: String): String? {
    return when {
        token.startsWith("\\(") && token.endsWith("\\)") && token.length > 4 -> {
            token.substring(2, token.length - 2).trim().takeIf { it.isNotEmpty() }
        }
        token.startsWith("$") && token.endsWith("$") && token.length > 2 -> {
            val inner = token.substring(1, token.length - 1).trim()
            if (inner.isEmpty() || inner.length > 180 || CURRENCY_ONLY_REGEX.matches(inner)) {
                null
            } else {
                inner
            }
        }
        else -> null
    }
}

private fun AnnotatedString.Builder.appendInlineMarkdown(
    text: String,
    colors: StudioColors,
    uriHandler: UriHandler,
    codeFontSize: TextUnit,
    inlineMathTextSizePx: Float,
    inlineMathColorArgb: Int,
    inlineMathCollector: MutableMap<String, RenderedLatexBitmap>,
    depth: Int = 0,
) {
    if (text.isEmpty()) return
    val hasMarkupHint = text.any { ch ->
        ch == '*' || ch == '_' || ch == '`' || ch == '<' || ch == '[' || ch == '&' || ch == '~' || ch == ':' || ch == '$' || ch == '\\'
    }
    if (!hasMarkupHint) {
        append(text)
        return
    }
    if (depth > 6 || text.length > MAX_INLINE_REGEX_SEGMENT_CHARS) {
        append(decodeHtmlEntities(text))
        return
    }

    val matchRanges = findInlineTokenRanges(text)

    var cursor = 0
    for (range in matchRanges) {
        if (range.first > cursor) {
            append(decodeHtmlEntities(text.substring(cursor, range.first)))
        }
        val token = text.substring(range.first, range.last + 1)
        val codeSpanStyle = SpanStyle(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = codeFontSize,
            background = colors.secondary,
            color = colors.primary,
        )
        val linkStyles = TextLinkStyles(
            style = SpanStyle(
                color = colors.primary,
                textDecoration = TextDecoration.Underline,
            ),
        )

        val inlineLatex = extractInlineLatex(token)

        when {
            // 1. Double-backtick inline code (verbatim)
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

            // 3. Inline LaTeX math ($...$ or \(...\))
            inlineLatex != null -> {
                val rendered = renderLatexBitmap(
                    tex = inlineLatex,
                    textSizePx = inlineMathTextSizePx,
                    colorArgb = inlineMathColorArgb,
                    paddingPx = 3,
                    centered = false,
                )
                if (rendered != null) {
                    val mathId = "math_${inlineMathCollector.size}"
                    inlineMathCollector[mathId] = rendered
                    appendInlineContent(mathId, "$$inlineLatex$")
                } else {
                    append(token)
                }
            }

            // 4. HTML <code>...</code>
            CODE_TAG_INNER_REGEX.matches(token) -> {
                val inner = CODE_TAG_INNER_REGEX.find(token)?.groupValues?.getOrNull(1).orEmpty()
                withStyle(codeSpanStyle) {
                    append("\u200A${decodeHtmlEntities(inner)}\u200A")
                }
            }

            // 5. HTML <br> / <br/>
            BR_TAG_REGEX.matches(token) -> {
                append('\n')
            }

            // 6. Stray structural HTML tags outside code
            STRUCTURAL_HTML_WRAPPER_REGEX.matches(token) || token.startsWith("<li", ignoreCase = true) || token.equals("</li>", ignoreCase = true) -> {
                // Skip structural HTML wrapper tags cleanly
            }

            // 7. HTML <a href="...">label</a>
            LINK_HTML_REGEX.matches(token) -> {
                val m = LINK_HTML_REGEX.find(token)
                val url = m?.groupValues?.getOrNull(1).orEmpty()
                val label = m?.groupValues?.getOrNull(2).orEmpty()
                withLink(
                    LinkAnnotation.Url(
                        url = url,
                        styles = linkStyles,
                        linkInteractionListener = { runCatching { uriHandler.openUri(url) } },
                    ),
                ) {
                    appendInlineMarkdown(
                        text = label,
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 8. Paired inline HTML formatting tags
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
                    appendInlineMarkdown(
                        text = inner,
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 9. Markdown ***bold italic***
            token.startsWith("***") && token.endsWith("***") && token.length > 6 -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(
                        text = token.substring(3, token.length - 3),
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 10. Markdown **bold** or __bold__
            (token.startsWith("**") && token.endsWith("**") && token.length > 4) ||
                (token.startsWith("__") && token.endsWith("__") && token.length > 4) -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendInlineMarkdown(
                        text = token.substring(2, token.length - 2),
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 11. Markdown ~~strikethrough~~
            token.startsWith("~~") && token.endsWith("~~") && token.length > 4 -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendInlineMarkdown(
                        text = token.substring(2, token.length - 2),
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 12. Markdown *italic* or _italic_
            (token.startsWith("*") && token.endsWith("*") && token.length > 2) ||
                (token.startsWith("_") && token.endsWith("_") && token.length > 2) -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(
                        text = token.substring(1, token.length - 1),
                        colors = colors,
                        uriHandler = uriHandler,
                        codeFontSize = codeFontSize,
                        inlineMathTextSizePx = inlineMathTextSizePx,
                        inlineMathColorArgb = inlineMathColorArgb,
                        inlineMathCollector = inlineMathCollector,
                        depth = depth + 1,
                    )
                }
            }

            // 13. Markdown [label](url)
            token.startsWith("[") -> {
                val m = MARKDOWN_LINK_REGEX.find(token)
                if (m != null) {
                    val label = m.groupValues[1]
                    val url = m.groupValues[2]
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = linkStyles,
                            linkInteractionListener = { runCatching { uriHandler.openUri(url) } },
                        ),
                    ) {
                        appendInlineMarkdown(
                            text = label,
                            colors = colors,
                            uriHandler = uriHandler,
                            codeFontSize = codeFontSize,
                            inlineMathTextSizePx = inlineMathTextSizePx,
                            inlineMathColorArgb = inlineMathColorArgb,
                            inlineMathCollector = inlineMathCollector,
                            depth = depth + 1,
                        )
                    }
                } else {
                    append(decodeHtmlEntities(token))
                }
            }

            // 14. Bare URL
            token.startsWith("http", ignoreCase = true) -> {
                withLink(
                    LinkAnnotation.Url(
                        url = token,
                        styles = linkStyles,
                        linkInteractionListener = { runCatching { uriHandler.openUri(token) } },
                    ),
                ) {
                    append(token)
                }
            }

            else -> append(decodeHtmlEntities(token))
        }
        cursor = range.last + 1
    }

    if (cursor < text.length) {
        append(decodeHtmlEntities(text.substring(cursor)))
    }
}

@Composable
fun MarkdownInlineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current
    val density = LocalDensity.current
    val codeFontSize = remember(style.fontSize) {
        if (style.fontSize != TextUnit.Unspecified && style.fontSize.value <= 13.5f) {
            11.5.sp
        } else {
            13.sp
        }
    }
    val inlineMathSizeSp = remember(style.fontSize) {
        if (style.fontSize != TextUnit.Unspecified) style.fontSize else 14.5.sp
    }
    val inlineMathPx = with(density) { inlineMathSizeSp.toPx() }
    val inlineMathColorArgb = color.toArgb()

    val (annotated, inlineMathMap) = remember(text, colors, codeFontSize, inlineMathPx, inlineMathColorArgb) {
        val collector = linkedMapOf<String, RenderedLatexBitmap>()
        val built = buildAnnotatedString {
            appendInlineMarkdown(
                text = text,
                colors = colors,
                uriHandler = uriHandler,
                codeFontSize = codeFontSize,
                inlineMathTextSizePx = inlineMathPx,
                inlineMathColorArgb = inlineMathColorArgb,
                inlineMathCollector = collector,
            )
        }
        built to collector
    }

    val inlineContent: Map<String, InlineTextContent> = remember(inlineMathMap, density) {
        inlineMathMap.mapValues { (id, rendered) ->
            val widthSp = with(density) { rendered.widthPx.toSp() }
            val heightSp = with(density) { rendered.heightPx.toSp() }
            InlineTextContent(
                placeholder = Placeholder(
                    width = widthSp,
                    height = heightSp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
            ) { altText ->
                Image(
                    bitmap = rendered.bitmap,
                    contentDescription = "Rumus $altText ($id)",
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    Text(
        text = annotated,
        inlineContent = inlineContent,
        style = style.copy(color = color),
        modifier = modifier,
    )
}
