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

private val INLINE_TOKEN_REGEX = Regex(
    pattern = """(``[^`\n]+``|`[^`\n]+`|\\\((?:[^\\\n]|\\[^)\n])+?\\\)|(?<![\\$\d])\$(?!\s)([^$\n]+?)(?<!\s)\$(?!\d)|<(strong|b|em|i|u|s|del|strike|code)\b[^>]*>[\s\S]*?</\3>|<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>|<br\s*/?>|</?(?:p|div|span|mark|small|sub|sup|ul|ol|li)\b[^>]*>|\*\*\*(\S(?:[\s\S]*?\S)?)\*\*\*|\*\*(\S(?:[\s\S]*?\S)?)\*\*|(?<![a-zA-Z0-9])__(\S(?:[\s\S]*?\S)?)__(?![a-zA-Z0-9])|~~(\S(?:[\s\S]*?\S)?)~~|\*(\S(?:[^*\n]*?\S)?)\*|(?<![a-zA-Z0-9])_(\S(?:[^_\n]*?\S)?)_(?![a-zA-Z0-9])|\[([^\]]+)\]\(([^)\s]+)\)|https?://[^\s)>\]"']+)""",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val CODE_TAG_INNER_REGEX = Regex("""^<code\b[^>]*>([\s\S]*?)</code>$""", RegexOption.IGNORE_CASE)
private val PAIRED_HTML_INNER_REGEX = Regex("""^<(strong|b|em|i|u|s|del|strike)\b[^>]*>([\s\S]*?)</\1>$""", RegexOption.IGNORE_CASE)
private val LINK_HTML_REGEX = Regex("""^<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>$""", RegexOption.IGNORE_CASE)
private val CURRENCY_ONLY_REGEX = Regex("""^[0-9,.\s+\-–—]+(?:[kmbKMB])?$""")
private val MARKDOWN_LINK_REGEX = Regex("""^\[([^\]]+)\]\(([^)\s]+)\)$""")
private const val MAX_INLINE_REGEX_SEGMENT_CHARS = 12_000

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

    val matches = runCatching { INLINE_TOKEN_REGEX.findAll(text).toList() }.getOrNull()
    if (matches == null) {
        append(decodeHtmlEntities(text))
        return
    }

    var cursor = 0
    for (match in matches) {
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
        cursor = match.range.last + 1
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
