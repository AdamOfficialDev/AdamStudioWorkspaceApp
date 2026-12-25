package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Immutable
data class IdeSyntaxTheme(
    val keyword: Color,
    val type: Color,
    val function: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val tag: Color,
    val attribute: Color,
    val property: Color,
    val annotation: Color,
    val operator: Color,
    val added: Color,
    val removed: Color,
    val defaultText: Color,
)

@Composable
fun rememberIdeSyntaxTheme(colors: StudioColors = LocalStudioColors.current): IdeSyntaxTheme {
    return remember(colors) {
        val cyanTeal = lerp(colors.primary, colors.emerald, 0.42f)
        val warmAmber = lerp(colors.amber, colors.primary, 0.12f)
        IdeSyntaxTheme(
            keyword = colors.violet,
            type = cyanTeal,
            function = colors.primary,
            string = colors.emerald,
            number = warmAmber,
            comment = colors.mutedForeground.copy(alpha = 0.78f),
            tag = colors.primary,
            attribute = warmAmber,
            property = lerp(colors.primary, colors.foreground, 0.22f),
            annotation = warmAmber,
            operator = colors.foreground.copy(alpha = 0.72f),
            added = colors.emerald,
            removed = colors.destructive,
            defaultText = colors.foreground,
        )
    }
}

private val CODE_KEYWORDS = setOf(
    "abstract", "actual", "as", "async", "await", "break", "by", "case", "catch",
    "class", "companion", "const", "continue", "crossinline", "data", "declare",
    "def", "default", "defer", "del", "delete", "do", "elif", "else", "enum",
    "except", "expect", "export", "extends", "external", "final", "finally",
    "for", "from", "fun", "function", "global", "go", "if", "implements",
    "import", "in", "infix", "init", "inline", "inner", "instanceof", "interface",
    "internal", "is", "keyof", "lambda", "lateinit", "let", "match", "mod",
    "module", "mut", "namespace", "new", "noinline", "nonlocal", "object", "open",
    "operator", "out", "override", "package", "pass", "private", "protected",
    "pub", "public", "raise", "readonly", "reified", "require", "return", "sealed",
    "static", "struct", "super", "suspend", "switch", "tailrec", "this", "throw",
    "throws", "trait", "try", "type", "typealias", "typeof", "use", "using",
    "val", "var", "vararg", "void", "when", "while", "with", "yield",
)

private val SQL_KEYWORDS = setOf(
    "select", "from", "where", "insert", "into", "values", "update", "set",
    "delete", "create", "table", "alter", "drop", "index", "join", "inner",
    "left", "right", "full", "outer", "on", "group", "by", "order", "asc",
    "desc", "having", "limit", "offset", "as", "and", "or", "not", "in",
    "is", "null", "distinct", "count", "sum", "avg", "min", "max", "union",
    "case", "when", "then", "else", "end", "primary", "key", "foreign",
    "references", "constraint", "explain", "analyze", "returning", "with",
)

private val BUILTIN_LITERALS = setOf(
    "true", "false", "null", "nil", "none", "undefined", "nan", "infinity",
    "True", "False", "None", "NaN", "Infinity", "Unit", "it", "self",
)

private val PRIMITIVE_TYPES = setOf(
    "any", "bigint", "bool", "boolean", "byte", "char", "dict", "double",
    "float", "int", "integer", "list", "long", "never", "number", "short",
    "str", "string", "tuple", "unknown", "varchar", "text", "jsonb", "uuid",
)

private fun isIdentStart(c: Char): Boolean = c.isLetter() || c == '_' || c == '$'
private fun isIdentPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

/**
 * Fast single-pass IDE syntax highlighter preserving exact text length (`result.text == code`).
 */
fun highlightCode(
    code: String,
    language: String,
    theme: IdeSyntaxTheme,
): AnnotatedString {
    if (code.isEmpty()) return AnnotatedString("")
    // Guard against pathological inputs while still keeping normal large files highlighted
    if (code.length > 65_000) return AnnotatedString(code)
    val builder = AnnotatedString.Builder(code)
    val n = minOf(code.length, 20_000)
    val lang = language.trim().lowercase()

    if (lang == "diff" || lang == "patch") {
        var lineStart = 0
        while (lineStart < n) {
            var lineEnd = code.indexOf('\n', lineStart)
            if (lineEnd < 0) lineEnd = n
            if (lineEnd > lineStart) {
                val first = code[lineStart]
                when {
                    code.startsWith("@@", lineStart) -> builder.addStyle(
                        SpanStyle(color = theme.keyword, fontWeight = FontWeight.SemiBold),
                        lineStart,
                        lineEnd,
                    )
                    first == '+' && !code.startsWith("+++", lineStart) -> builder.addStyle(
                        SpanStyle(color = theme.added),
                        lineStart,
                        lineEnd,
                    )
                    first == '-' && !code.startsWith("---", lineStart) -> builder.addStyle(
                        SpanStyle(color = theme.removed),
                        lineStart,
                        lineEnd,
                    )
                    code.startsWith("+++", lineStart) || code.startsWith("---", lineStart) -> builder.addStyle(
                        SpanStyle(color = theme.comment, fontWeight = FontWeight.Medium),
                        lineStart,
                        lineEnd,
                    )
                }
            }
            lineStart = lineEnd + 1
        }
        return builder.toAnnotatedString()
    }

    val isMarkup = lang in setOf("html", "htm", "xml", "svg", "jsx", "tsx", "vue", "svelte")
    val isCss = lang in setOf("css", "scss", "sass", "less")
    val isJson = lang in setOf("json", "jsonc", "json5")
    val isHashComment = lang in setOf("py", "python", "sh", "bash", "zsh", "shell", "yaml", "yml", "toml", "dockerfile", "rb", "ruby", "r", "env", "ini")
    val isSql = lang in setOf("sql", "postgres", "postgresql", "mysql", "sqlite")

    val kwStyle = SpanStyle(color = theme.keyword, fontWeight = FontWeight.SemiBold)
    val typeStyle = SpanStyle(color = theme.type, fontWeight = FontWeight.Medium)
    val fnStyle = SpanStyle(color = theme.function)
    val strStyle = SpanStyle(color = theme.string)
    val numStyle = SpanStyle(color = theme.number)
    val commentStyle = SpanStyle(color = theme.comment, fontStyle = FontStyle.Italic)
    val tagStyle = SpanStyle(color = theme.tag, fontWeight = FontWeight.SemiBold)
    val attrStyle = SpanStyle(color = theme.attribute)
    val propStyle = SpanStyle(color = theme.property)
    val annStyle = SpanStyle(color = theme.annotation)
    val opStyle = SpanStyle(color = theme.operator)

    var i = 0
    while (i < n) {
        val c = code[i]

        // 1. HTML / XML comments <!-- ... -->
        if (isMarkup && c == '<' && code.startsWith("<!--", i)) {
            val end = code.indexOf("-->", i + 4)
            val stop = if (end >= 0) end + 3 else n
            builder.addStyle(commentStyle, i, stop)
            i = stop
            continue
        }

        // 2. C-style line comments //
        if (!isHashComment && !isSql && c == '/' && i + 1 < n && code[i + 1] == '/') {
            val end = code.indexOf('\n', i + 2)
            val stop = if (end >= 0) end else n
            builder.addStyle(commentStyle, i, stop)
            i = stop
            continue
        }

        // 3. C-style block comments /* ... */
        if (c == '/' && i + 1 < n && code[i + 1] == '*') {
            val end = code.indexOf("*/", i + 2)
            val stop = if (end >= 0) end + 2 else n
            builder.addStyle(commentStyle, i, stop)
            i = stop
            continue
        }

        // 4. Hash comments (# in Python, Bash, YAML, etc.)
        if (isHashComment && c == '#') {
            val end = code.indexOf('\n', i + 1)
            val stop = if (end >= 0) end else n
            builder.addStyle(commentStyle, i, stop)
            i = stop
            continue
        }

        // 5. SQL line comments --
        if (isSql && c == '-' && i + 1 < n && code[i + 1] == '-') {
            val end = code.indexOf('\n', i + 2)
            val stop = if (end >= 0) end else n
            builder.addStyle(commentStyle, i, stop)
            i = stop
            continue
        }

        // 6. Strings ("...", '...', `...`, or triple """...""")
        if (c == '"' || c == '\'' || c == '`') {
            val isTriple = c != '`' && i + 2 < n && code[i + 1] == c && code[i + 2] == c
            var j = i + if (isTriple) 3 else 1
            while (j < n) {
                if (code[j] == '\\' && j + 1 < n) {
                    j += 2
                    continue
                }
                if (isTriple) {
                    if (j + 2 < n && code[j] == c && code[j + 1] == c && code[j + 2] == c) {
                        j += 3
                        break
                    }
                } else {
                    if (code[j] == c) {
                        j++
                        break
                    }
                    if (c != '`' && code[j] == '\n') {
                        break
                    }
                }
                j++
            }
            // In JSON, keys before ':' get property styling
            var isJsonKey = false
            if (isJson && c == '"') {
                var k = j
                while (k < n && (code[k] == ' ' || code[k] == '\t')) k++
                if (k < n && code[k] == ':') isJsonKey = true
            }
            builder.addStyle(if (isJsonKey) propStyle else strStyle, i, j)
            i = j
            continue
        }

        // 7. Markup tags <TagName attr="val">
        if (isMarkup && c == '<' && i + 1 < n && (code[i + 1].isLetter() || code[i + 1] == '/' || code[i + 1] == '!')) {
            var tagNameStart = i + 1
            if (tagNameStart < n && (code[tagNameStart] == '/' || code[tagNameStart] == '!')) {
                builder.addStyle(opStyle, i, tagNameStart + 1)
                tagNameStart++
            } else {
                builder.addStyle(opStyle, i, tagNameStart)
            }
            var j = tagNameStart
            while (j < n && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_' || code[j] == '.' || code[j] == ':')) {
                j++
            }
            if (j > tagNameStart) {
                val tagName = code.substring(tagNameStart, j)
                val isComponent = tagName.firstOrNull()?.isUpperCase() == true
                builder.addStyle(if (isComponent) typeStyle else tagStyle, tagNameStart, j)
            }
            // Highlight attributes inside tag until '>'
            while (j < n && code[j] != '>') {
                val ch = code[j]
                if (ch == '"' || ch == '\'') {
                    var qEnd = j + 1
                    while (qEnd < n && code[qEnd] != ch) {
                        if (code[qEnd] == '\\' && qEnd + 1 < n) qEnd += 2 else qEnd++
                    }
                    if (qEnd < n) qEnd++
                    builder.addStyle(strStyle, j, qEnd)
                    j = qEnd
                } else if (ch == '{') {
                    // Leave JSX expression brace & break out so inner code highlights normally
                    builder.addStyle(opStyle, j, j + 1)
                    j++
                    break
                } else if (ch.isLetter()) {
                    val aStart = j
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_' || code[j] == ':')) j++
                    var k = j
                    while (k < n && code[k] == ' ') k++
                    if (k < n && code[k] == '=') {
                        builder.addStyle(attrStyle, aStart, j)
                    }
                } else {
                    if (ch == '/' || ch == '=') builder.addStyle(opStyle, j, j + 1)
                    j++
                }
            }
            if (j < n && code[j] == '>') {
                builder.addStyle(opStyle, j, j + 1)
                j++
            }
            i = j
            continue
        }

        // 8. Annotations / Decorators (@Composable, @Override, etc.)
        if (c == '@' && i + 1 < n && isIdentStart(code[i + 1])) {
            var j = i + 2
            while (j < n && isIdentPart(code[j])) j++
            builder.addStyle(annStyle, i, j)
            i = j
            continue
        }

        // 9. Hex color literals (#RGB, #RRGGBB, #AARRGGBB)
        if (!isHashComment && c == '#' && i + 1 < n && (code[i + 1].isDigit() || code[i + 1] in 'a'..'f' || code[i + 1] in 'A'..'F')) {
            var j = i + 1
            while (j < n && (code[j].isDigit() || code[j] in 'a'..'f' || code[j] in 'A'..'F')) j++
            builder.addStyle(numStyle, i, j)
            i = j
            continue
        }

        // 10. Numeric literals
        if (c.isDigit() && (i == 0 || !isIdentPart(code[i - 1]))) {
            var j = i
            if (c == '0' && j + 1 < n && (code[j + 1] == 'x' || code[j + 1] == 'X' || code[j + 1] == 'b' || code[j + 1] == 'B')) {
                j += 2
                while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
            } else {
                while (j < n && (code[j].isDigit() || code[j] == '_')) j++
                if (j + 1 < n && code[j] == '.' && code[j + 1].isDigit()) {
                    j++
                    while (j < n && (code[j].isDigit() || code[j] == '_')) j++
                }
                // Optional CSS/Kotlin numeric unit suffix (dp, sp, px, rem, em, ms, f, L, %)
                if (j < n && (code[j].isLetter() || code[j] == '%')) {
                    if (code[j] == '%') {
                        j++
                    } else {
                        val uStart = j
                        while (j < n && code[j].isLetter()) j++
                        val unit = code.substring(uStart, j).lowercase()
                        if (unit !in setOf("dp", "sp", "px", "rem", "em", "vh", "vw", "ms", "s", "f", "l", "u", "deg", "fr")) {
                            j = uStart
                        }
                    }
                }
            }
            builder.addStyle(numStyle, i, j)
            i = j
            continue
        }

        // 11. Identifiers, Keywords, Types, Function Calls, Properties
        if (isIdentStart(c)) {
            var j = i + 1
            while (j < n && (isIdentPart(code[j]) || (isCss && code[j] == '-'))) j++
            val word = code.substring(i, j)
            val lower = word.lowercase()

            var nextNonSpace = j
            while (nextNonSpace < n && code[nextNonSpace] == ' ') nextNonSpace++
            val followedByParen = nextNonSpace < n && code[nextNonSpace] == '('
            val followedByColon = nextNonSpace < n && code[nextNonSpace] == ':' && (nextNonSpace + 1 >= n || code[nextNonSpace + 1] != ':')

            when {
                isSql && lower in SQL_KEYWORDS -> builder.addStyle(kwStyle, i, j)
                !isSql && word in CODE_KEYWORDS -> builder.addStyle(kwStyle, i, j)
                word in BUILTIN_LITERALS -> builder.addStyle(numStyle, i, j)
                isCss && followedByColon -> builder.addStyle(propStyle, i, j)
                followedByParen -> builder.addStyle(fnStyle, i, j)
                (word.first().isUpperCase() && word.any { it.isLowerCase() }) || lower in PRIMITIVE_TYPES ->
                    builder.addStyle(typeStyle, i, j)
                followedByColon && !isMarkup -> builder.addStyle(propStyle, i, j)
            }
            i = j
            continue
        }

        // 12. Operators & Brackets
        if (c in "{}()[]+-*/=<>&|!?:.,;") {
            builder.addStyle(opStyle, i, i + 1)
        }
        i++
    }

    return builder.toAnnotatedString()
}

/**
 * Live VisualTransformation that applies IDE syntax highlighting on top of BasicTextField without altering offsets.
 */
class IdeSyntaxVisualTransformation(
    private val language: String,
    private val theme: IdeSyntaxTheme,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val highlighted = highlightCode(text.text, language, theme)
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
}

private fun buildLineNumbersText(lineCount: Int): String {
    if (lineCount <= 1) return "1"
    return buildString(lineCount * 4) {
        for (line in 1..lineCount) {
            if (line > 1) append('\n')
            append(line)
        }
    }
}

internal fun countCodeLines(code: String): Int {
    if (code.isEmpty()) return 1
    var count = 1
    var idx = code.indexOf('\n')
    while (idx >= 0) {
        count += 1
        idx = code.indexOf('\n', idx + 1)
    }
    return count
}

internal fun extractFirstCodeLines(code: String, maxLines: Int): String {
    if (maxLines <= 0 || code.isEmpty()) return ""
    var lines = 1
    var idx = code.indexOf('\n')
    while (idx >= 0) {
        if (lines >= maxLines) return code.substring(0, idx)
        lines += 1
        idx = code.indexOf('\n', idx + 1)
    }
    return code
}

/**
 * Rich IDE-grade code fence card for chat markdown with:
 * - Window chrome dots, language accent badge, line counter
 * - Word-wrap toggle, collapse/expand toggle for long blocks, Live Canvas/IDE CTA, Copy -> Copied pill
 * - Pinned line-number gutter + horizontal scroll (or synchronized wrapped lines)
 * - Selectable text with syntax highlighting
 */
internal const val MAX_WRAPPED_CODE_ROWS = 400
private const val SYNC_HIGHLIGHT_MAX_CHARS = 1_200

internal fun adaptiveCodeHighlightDebounceMs(codeLength: Int, isStreaming: Boolean): Long {
    if (!isStreaming) return 0L
    return when {
        codeLength >= 8_000 -> 160L
        codeLength >= 2_500 -> 100L
        codeLength >= 800 -> 60L
        else -> 0L
    }
}

internal fun buildStreamingHighlightFallback(
    visibleCode: String,
    previous: AnnotatedString?,
): AnnotatedString {
    if (previous == null) return AnnotatedString(visibleCode)
    if (previous.text == visibleCode) return previous
    if (visibleCode.length > previous.length && visibleCode.startsWith(previous.text)) {
        return buildAnnotatedString {
            append(previous)
            append(visibleCode, previous.length, visibleCode.length)
        }
    }
    return AnnotatedString(visibleCode)
}

@Composable
fun IdeCodeBlockCard(
    language: String,
    code: String,
    canOpenArtifact: Boolean,
    previewable: Boolean,
    onOpenArtifact: () -> Unit,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
    precomputedTotalLines: Int? = null,
    precomputedPreviewCode: String? = null,
) {
    val colors = LocalStudioColors.current
    val syntaxTheme = rememberIdeSyntaxTheme(colors)
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    var copied by remember { mutableStateOf(false) }
    var wrapLines by remember { mutableStateOf(false) }
    val totalLines = precomputedTotalLines ?: remember(code) { countCodeLines(code) }
    val isLongBlock = totalLines > MEDIUM_CODE_COLLAPSE_THRESHOLD_LINES
    var collapsed by remember(totalLines > LARGE_CODE_COLLAPSE_THRESHOLD_LINES) {
        mutableStateOf(totalLines > LARGE_CODE_COLLAPSE_THRESHOLD_LINES)
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val previewLineCap = if (totalLines > LARGE_CODE_COLLAPSE_THRESHOLD_LINES) {
        LARGE_CODE_PREVIEW_LINES
    } else {
        MEDIUM_CODE_PREVIEW_LINES
    }
    val visibleCode = if (collapsed && totalLines > previewLineCap) {
        precomputedPreviewCode ?: remember(code, previewLineCap) {
            extractFirstCodeLines(code, previewLineCap)
        }
    } else {
        code
    }
    val visibleLineCount = if (collapsed && totalLines > previewLineCap) previewLineCap else totalLines

    val shouldHighlightAsync = isStreaming || visibleCode.length > SYNC_HIGHLIGHT_MAX_CHARS
    var lastHighlighted by remember(language, syntaxTheme) { mutableStateOf<AnnotatedString?>(null) }
    val syncHighlighted = remember(shouldHighlightAsync, if (shouldHighlightAsync) "" else visibleCode, language, syntaxTheme) {
        if (!shouldHighlightAsync) highlightCode(visibleCode, language, syntaxTheme) else null
    }
    val asyncHighlighted by produceState(
        initialValue = syncHighlighted ?: buildStreamingHighlightFallback(visibleCode, lastHighlighted),
        key1 = visibleCode,
        key2 = Triple(language, syntaxTheme, isStreaming),
        key3 = shouldHighlightAsync,
    ) {
        if (shouldHighlightAsync) {
            val prev = lastHighlighted
            if (prev == null || prev.text != visibleCode) {
                value = buildStreamingHighlightFallback(visibleCode, prev)
                val debounceMs = adaptiveCodeHighlightDebounceMs(visibleCode.length, isStreaming)
                if (debounceMs > 0L && prev != null) {
                    delay(debounceMs)
                }
                val result = runCatching {
                    withContext(Dispatchers.Default) {
                        highlightCode(visibleCode, language, syntaxTheme)
                    }
                }.getOrElse { AnnotatedString(visibleCode) }
                lastHighlighted = result
                value = result
            } else {
                value = prev
            }
        }
    }
    val highlighted = syncHighlighted ?: asyncHighlighted
    SideEffect {
        if (syncHighlighted != null) {
            lastHighlighted = syncHighlighted
        }
    }
    val lineNumbersText = remember(visibleLineCount) {
        buildLineNumbersText(visibleLineCount)
    }

    val langDotColor = when {
        previewable -> colors.emerald
        language in setOf("kt", "kotlin", "ts", "tsx", "js", "jsx", "py", "python") -> colors.primary
        language in setOf("json", "yaml", "yml", "toml", "sql") -> colors.violet
        else -> colors.amber
    }

    val sizeAnimModifier = if (isStreaming || totalLines > 140) {
        Modifier
    } else {
        Modifier.animateContentSize(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = colors.codeBackground,
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier
            .fillMaxWidth()
            .then(sizeAnimModifier),
    ) {
        Column {
            // IDE Window Top Chrome
            StudioGradientHairline(accent = langDotColor, alpha = 0.5f, height = 1.dp)
            val showWindowDots = totalLines < 1000
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp),
                ) {
                    if (showWindowDots) {
                        // Subtle IDE window dots
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(7.dp).background(colors.destructive.copy(alpha = 0.72f), CircleShape))
                            Box(Modifier.size(7.dp).background(colors.amber.copy(alpha = 0.72f), CircleShape))
                            Box(Modifier.size(7.dp).background(colors.emerald.copy(alpha = 0.72f), CircleShape))
                        }
                        Spacer(Modifier.width(2.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = langDotColor.copy(alpha = 0.13f),
                        border = BorderStroke(1.dp, langDotColor.copy(alpha = 0.3f)),
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            text = language.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = langDotColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = "$totalLines ln",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("code_block_line_count"),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Word Wrap Toggle Pill
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (wrapLines) colors.primary.copy(alpha = 0.15f) else colors.secondary.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, if (wrapLines) colors.primary.copy(alpha = 0.4f) else colors.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                wrapLines = !wrapLines
                            },
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.WrapText,
                                contentDescription = if (wrapLines) "Matikan wrap" else "Aktifkan word wrap",
                                tint = if (wrapLines) colors.primary else colors.mutedForeground,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }

                    if (isLongBlock) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.secondary.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    collapsed = !collapsed
                                },
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (collapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                                    contentDescription = if (collapsed) "Perluas kode" else "Ringkas kode",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }

                    if (canOpenArtifact) {
                        StudioInteractiveSurface(
                            onClick = onOpenArtifact,
                            shape = RoundedCornerShape(8.dp),
                            color = colors.primary.copy(alpha = 0.15f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.93f,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = if (previewable) Icons.Filled.PlayArrow else Icons.Filled.Layers,
                                    contentDescription = "Open in Canvas",
                                    tint = colors.primary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = if (previewable) "Canvas" else "IDE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                            }
                        }
                    }

                    StudioAnimatedCopyPill(
                        copied = copied,
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("code", code))
                            copied = true
                        },
                    )
                }
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.75f))

            // Code Body with Pinned Gutter + Syntax Highlighting (single-pass layout without IntrinsicSize.Min)
            val useSingleTextFallback = wrapLines && visibleLineCount > MAX_WRAPPED_CODE_ROWS
            if (!wrapLines || useSingleTextFallback) {
                var gutterWidthPx by remember { mutableFloatStateOf(0f) }
                val gutterBgColor = colors.cardElevated.copy(alpha = 0.48f)
                val dividerColor = colors.border.copy(alpha = 0.65f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            if (gutterWidthPx > 0f) {
                                drawRect(
                                    color = gutterBgColor,
                                    topLeft = Offset.Zero,
                                    size = Size(gutterWidthPx, size.height),
                                )
                                val strokePx = 1.dp.toPx()
                                drawLine(
                                    color = dividerColor,
                                    start = Offset(gutterWidthPx, 0f),
                                    end = Offset(gutterWidthPx, size.height),
                                    strokeWidth = strokePx,
                                )
                            }
                        },
                ) {
                    // Pinned Line-Number Gutter
                    Box(
                        modifier = Modifier
                            .onSizeChanged { gutterWidthPx = it.width.toFloat() }
                            .padding(start = 10.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
                    ) {
                        Text(
                            text = lineNumbersText,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                            textAlign = TextAlign.End,
                            color = colors.mutedForeground.copy(alpha = 0.52f),
                        )
                    }
                    Spacer(Modifier.width(1.dp))
                    // Horizontally scrollable highlighted code
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                    ) {
                        if (isStreaming) {
                            Text(
                                text = highlighted,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                softWrap = false,
                                color = colors.foreground,
                            )
                        } else {
                            SelectionContainer {
                                Text(
                                    text = highlighted,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    lineHeight = 19.sp,
                                    softWrap = false,
                                    color = colors.foreground,
                                )
                            }
                        }
                    }
                }
            } else {
                // Wrapped line-by-line mode keeping each line number aligned even on long wrapped lines
                val wrappedLineList = remember(visibleCode) { visibleCode.lines() }
                val syncWrappedLines = remember(shouldHighlightAsync, if (shouldHighlightAsync) emptyList() else wrappedLineList, language, syntaxTheme) {
                    if (!shouldHighlightAsync) {
                        wrappedLineList.map { line -> highlightCode(line, language, syntaxTheme) }
                    } else {
                        null
                    }
                }
                val asyncWrappedLines by produceState(
                    initialValue = syncWrappedLines ?: wrappedLineList.map { AnnotatedString(it) },
                    key1 = wrappedLineList,
                    key2 = Triple(language, syntaxTheme, isStreaming),
                    key3 = shouldHighlightAsync,
                ) {
                    if (shouldHighlightAsync) {
                        val debounceMs = adaptiveCodeHighlightDebounceMs(visibleCode.length, isStreaming)
                        if (debounceMs > 0L) delay(debounceMs)
                        val result = runCatching {
                            withContext(Dispatchers.Default) {
                                wrappedLineList.map { line -> highlightCode(line, language, syntaxTheme) }
                            }
                        }.getOrElse { wrappedLineList.map { AnnotatedString(it) } }
                        value = result
                    }
                }
                val highlightedLines = syncWrappedLines ?: asyncWrappedLines
                val gutterChars = totalLines.toString().length.coerceAtLeast(2)
                val wrappedContent: @Composable () -> Unit = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    ) {
                        highlightedLines.forEachIndexed { idx, lineText ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = "${idx + 1}".padStart(gutterChars, ' '),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    lineHeight = 19.sp,
                                    textAlign = TextAlign.End,
                                    color = colors.mutedForeground.copy(alpha = 0.52f),
                                    modifier = Modifier
                                        .background(colors.cardElevated.copy(alpha = 0.4f))
                                        .padding(start = 10.dp, end = 8.dp),
                                )
                                Text(
                                    text = if (lineText.isEmpty()) AnnotatedString(" ") else lineText,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    lineHeight = 19.sp,
                                    color = colors.foreground,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 10.dp),
                                )
                            }
                        }
                    }
                }
                if (isStreaming) {
                    wrappedContent()
                } else {
                    SelectionContainer { wrappedContent() }
                }
            }

            AnimatedVisibility(
                visible = collapsed && isLongBlock,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    colors.codeBackground.copy(alpha = 0.25f),
                                    colors.cardElevated,
                                ),
                            ),
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            collapsed = false
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Icons.Filled.ExpandMore, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                        Text(
                            text = "Tampilkan semua ($totalLines baris)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Live IDE Code Editor with pinned line-number gutter, syntax-highlighted VisualTransformation,
 * horizontal scrolling without line-number drift, and bottom IDE status bar.
 */
@Composable
fun IdeCodeEditor(
    value: String,
    onValueChange: (String) -> Unit,
    language: String,
    editorTestTag: String,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalStudioColors.current.primary,
) {
    val colors = LocalStudioColors.current
    val syntaxTheme = rememberIdeSyntaxTheme(colors)
    val visualTransformation = remember(language, syntaxTheme) {
        IdeSyntaxVisualTransformation(language, syntaxTheme)
    }
    val lineCount = remember(value) {
        if (value.isEmpty()) 1 else value.count { it == '\n' } + 1
    }
    val lineNumbersText = remember(lineCount) {
        buildLineNumbersText(lineCount)
    }
    val gutterWidth = remember(lineCount) {
        val digits = lineCount.toString().length.coerceAtLeast(2)
        (22 + digits * 8).dp
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.codeBackground),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val minCodeWidth = (maxWidth - gutterWidth - 1.dp).coerceAtLeast(180.dp)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .height(IntrinsicSize.Min),
            ) {
                // Pinned Left Gutter
                Box(
                    modifier = Modifier
                        .width(gutterWidth)
                        .fillMaxHeight()
                        .background(colors.cardElevated.copy(alpha = 0.5f))
                        .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 24.dp),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Text(
                        text = lineNumbersText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.5.sp,
                        lineHeight = 19.5.sp,
                        textAlign = TextAlign.End,
                        color = colors.mutedForeground.copy(alpha = 0.55f),
                    )
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.border.copy(alpha = 0.7f)),
                )

                // Horizontally Scrollable Editable Syntax Canvas
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        visualTransformation = visualTransformation,
                        textStyle = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 12.5.sp,
                            lineHeight = 19.5.sp,
                            color = colors.foreground,
                        ),
                        cursorBrush = SolidColor(accentColor),
                        modifier = Modifier
                            .widthIn(min = minCodeWidth)
                            .fillMaxHeight()
                            .testTag(editorTestTag),
                    )
                }
            }
        }

        // Bottom IDE Status Bar
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(accentColor, CircleShape),
                )
                Text(
                    text = language.ifBlank { "text" }.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                )
            }
            Text(
                text = "$lineCount ln • ${value.length} ch • UTF-8",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = colors.mutedForeground,
            )
        }
    }
}
