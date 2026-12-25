package com.adamstudio.workspace.ui.components

import com.adamstudio.workspace.domain.ArtifactEngine

internal const val LARGE_CODE_COLLAPSE_THRESHOLD_LINES = 140
internal const val LARGE_CODE_PREVIEW_LINES = 24
internal const val MEDIUM_CODE_COLLAPSE_THRESHOLD_LINES = 16
internal const val MEDIUM_CODE_PREVIEW_LINES = 12

internal fun buildCodeFenceBlock(language: String, code: String, index: Int): MdBlock.CodeFence {
    val totalLines = countCodeLines(code)
    val previewCap = if (totalLines > LARGE_CODE_COLLAPSE_THRESHOLD_LINES) {
        LARGE_CODE_PREVIEW_LINES
    } else if (totalLines > MEDIUM_CODE_COLLAPSE_THRESHOLD_LINES) {
        MEDIUM_CODE_PREVIEW_LINES
    } else {
        0
    }
    val previewCode = if (previewCap > 0 && totalLines > previewCap) {
        extractFirstCodeLines(code, previewCap)
    } else {
        code
    }
    val canOpenArtifact = ArtifactEngine.isArtifactCandidate(language, code)
    val artifactKind = ArtifactEngine.detectArtifactKind(language, code)
    return MdBlock.CodeFence(
        language = language,
        code = code,
        index = index,
        totalLines = totalLines,
        previewCode = previewCode,
        canOpenArtifact = canOpenArtifact,
        artifactKind = artifactKind,
    )
}

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class BulletItem(val text: String, val indexLabel: String, val indentLevel: Int = 0) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class CodeFence(
        val language: String,
        val code: String,
        val index: Int,
        val totalLines: Int = countCodeLines(code),
        val previewCode: String = if (totalLines > LARGE_CODE_COLLAPSE_THRESHOLD_LINES) {
            extractFirstCodeLines(code, LARGE_CODE_PREVIEW_LINES)
        } else if (totalLines > MEDIUM_CODE_COLLAPSE_THRESHOLD_LINES) {
            extractFirstCodeLines(code, MEDIUM_CODE_PREVIEW_LINES)
        } else {
            code
        },
        val canOpenArtifact: Boolean = ArtifactEngine.isArtifactCandidate(language, code),
        val artifactKind: String = ArtifactEngine.detectArtifactKind(language, code),
    ) : MdBlock
    data class MathBlock(val tex: String) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

internal sealed interface RenderChunk {
    data class SelectableGroup(val blocks: List<Pair<Int, MdBlock>>) : RenderChunk
    data class StandaloneCode(val block: MdBlock.CodeFence) : RenderChunk
    data class StandaloneMath(val block: MdBlock.MathBlock) : RenderChunk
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

internal val STRUCTURAL_HTML_WRAPPER_REGEX = Regex("""</?(?:p|div|ul|ol|section|article|header|footer|aside|main|nav|span|font|mark|small|sub|sup)\b[^>]*>""", RegexOption.IGNORE_CASE)
internal val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val HR_TAG_REGEX = Regex("""^<hr\s*/?>$""", RegexOption.IGNORE_CASE)
private val HTML_HEADING_LINE_REGEX = Regex("""^<h([1-6])\b[^>]*>(.+?)</h\1>$""", setOf(RegexOption.IGNORE_CASE))
private val HTML_LI_LINE_REGEX = Regex("""^<li\b[^>]*>(.+?)</li>$""", RegexOption.IGNORE_CASE)
private val HTML_BLOCKQUOTE_LINE_REGEX = Regex("""^<blockquote\b[^>]*>(.+?)</blockquote>$""", RegexOption.IGNORE_CASE)
private val PRE_OPEN_REGEX = Regex("""^<pre\b[^>]*>(?:\s*<code\b([^>]*)>)?""", RegexOption.IGNORE_CASE)
private val PRE_LANG_CLASS_REGEX = Regex("""(?:language-|lang-)([a-zA-Z0-9_+#.-]+)""", RegexOption.IGNORE_CASE)
private val PRE_CLOSE_REGEX = Regex("""(?:</code>\s*)?</pre>""", RegexOption.IGNORE_CASE)
private val SINGLE_LINE_DOLLAR_MATH_REGEX = Regex("""^\$\$(.+?)\$\$$""")
private val SINGLE_LINE_BRACKET_MATH_REGEX = Regex("""^\\\[(.+?)\\\]$""")
private val HEADING_LINE_REGEX = Regex("""^(#{1,4})\s+(.+)$""")
private val TABLE_SEPARATOR_REGEX = Regex("""^\|?[\s:-]+\|[\s|:-]*$""")
private val BULLET_LINE_REGEX = Regex("""^[-*•]\s+(.+)$""")
private val NUMBERED_LINE_REGEX = Regex("""^(\d+\.)\s+(.+)$""")

private fun parseFenceHeader(trimmed: String): Pair<Char, String>? {
    if (trimmed.startsWith("```")) {
        return '`' to trimmed.dropWhile { it == '`' }.trim().lowercase().ifBlank { "text" }
    }
    if (trimmed.startsWith("~~~")) {
        return '~' to trimmed.dropWhile { it == '~' }.trim().lowercase().ifBlank { "text" }
    }
    return null
}

private fun isClosingFenceAt(raw: String, start: Int, end: Int, openerChar: Char): Boolean {
    var i = start
    while (i < end && raw[i].isWhitespace()) i++
    var runLen = 0
    while (i < end && raw[i] == openerChar) {
        runLen++
        i++
    }
    if (runLen < 3) return false
    while (i < end) {
        if (!raw[i].isWhitespace()) return false
        i++
    }
    return true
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

private fun nextLineBounds(raw: String, start: Int): Pair<Int, Int> {
    val nl = raw.indexOf('\n', start)
    val lineEnd = if (nl < 0) raw.length else nl
    val contentEnd = if (lineEnd > start && raw[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
    val nextStart = if (nl < 0) raw.length else nl + 1
    return contentEnd to nextStart
}

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    if (raw.isEmpty()) return emptyList()
    val blocks = mutableListOf<MdBlock>()
    val paraBuf = mutableListOf<String>()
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

    var pos = 0
    val len = raw.length
    while (pos < len) {
        val (lineEnd, nextPos) = nextLineBounds(raw, pos)
        val line = raw.substring(pos, lineEnd)
        val trimmed = line.trim()

        // 1. Markdown code fences (``` or ~~~) — scan closing fence by index without allocating line lists
        val fence = parseFenceHeader(trimmed)
        if (fence != null) {
            flushPara()
            val openerChar = fence.first
            val codeLang = fence.second
            val codeStart = nextPos
            var scanPos = nextPos
            var closedAt = -1
            var afterClose = len
            while (scanPos < len) {
                val (cEnd, cNext) = nextLineBounds(raw, scanPos)
                if (isClosingFenceAt(raw, scanPos, cEnd, openerChar)) {
                    closedAt = scanPos
                    afterClose = cNext
                    break
                }
                scanPos = cNext
            }
            val rawCodeSlice = when {
                closedAt >= codeStart -> {
                    val sliceEnd = when {
                        closedAt > codeStart && raw[closedAt - 1] == '\n' && closedAt - 1 > codeStart && raw[closedAt - 2] == '\r' -> closedAt - 2
                        closedAt > codeStart && raw[closedAt - 1] == '\n' -> closedAt - 1
                        else -> closedAt
                    }
                    raw.substring(codeStart, sliceEnd)
                }
                codeStart < len -> raw.substring(codeStart)
                else -> ""
            }
            val normalizedCode = if (rawCodeSlice.indexOf('\r') >= 0) {
                rawCodeSlice.replace("\r\n", "\n")
            } else {
                rawCodeSlice
            }
            if (closedAt >= 0 || normalizedCode.isNotEmpty()) {
                fenceCounter += 1
                blocks.add(buildCodeFenceBlock(codeLang, normalizedCode, fenceCounter))
            }
            pos = afterClose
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
                pos = nextPos
            } else {
                if (afterOpen.isNotEmpty()) preLines.add(afterOpen)
                pos = nextPos
                while (pos < len) {
                    val (cEnd, cNext) = nextLineBounds(raw, pos)
                    val cur = raw.substring(pos, cEnd)
                    val closeMatch = if (cur.contains('<')) PRE_CLOSE_REGEX.find(cur) else null
                    if (closeMatch != null) {
                        val tail = cur.substring(0, closeMatch.range.first)
                        if (tail.isNotEmpty()) preLines.add(tail)
                        pos = cNext
                        break
                    } else {
                        preLines.add(cur)
                        pos = cNext
                    }
                }
            }
            fenceCounter += 1
            val decodedCode = decodeHtmlEntities(preLines.joinToString("\n"))
            blocks.add(buildCodeFenceBlock(lang, decodedCode, fenceCounter))
            continue
        }

        // 3. Block LaTeX Math ($$...$$ or \[...\])
        val singleDollarMath = SINGLE_LINE_DOLLAR_MATH_REGEX.find(trimmed)
        if (singleDollarMath != null) {
            flushPara()
            blocks.add(MdBlock.MathBlock(singleDollarMath.groupValues[1].trim()))
            pos = nextPos
            continue
        }
        val singleBracketMath = SINGLE_LINE_BRACKET_MATH_REGEX.find(trimmed)
        if (singleBracketMath != null) {
            flushPara()
            blocks.add(MdBlock.MathBlock(singleBracketMath.groupValues[1].trim()))
            pos = nextPos
            continue
        }
        if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
            val isBracket = trimmed.startsWith("\\[")
            val closeDelim = if (isBracket) "\\]" else "$$"
            val openTail = trimmed.drop(2)
            flushPara()
            val mathLines = mutableListOf<String>()
            if (openTail.isNotBlank()) mathLines.add(openTail)
            pos = nextPos
            while (pos < len) {
                val (cEnd, cNext) = nextLineBounds(raw, pos)
                val curLine = raw.substring(pos, cEnd)
                val curTrimmed = curLine.trim()
                val closeIdx = curTrimmed.indexOf(closeDelim)
                if (closeIdx >= 0) {
                    val beforeClose = curTrimmed.substring(0, closeIdx)
                    if (beforeClose.isNotBlank()) mathLines.add(beforeClose)
                    pos = cNext
                    break
                } else {
                    mathLines.add(curLine)
                    pos = cNext
                }
            }
            val joinedMath = mathLines.joinToString("\n").trim()
            if (joinedMath.isNotEmpty()) {
                blocks.add(MdBlock.MathBlock(joinedMath))
            }
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            pos = nextPos
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___" || HR_TAG_REGEX.matches(trimmed)) {
            flushPara()
            blocks.add(MdBlock.Divider)
            pos = nextPos
            continue
        }

        val hMatch = HEADING_LINE_REGEX.find(trimmed)
        if (hMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(hMatch.groupValues[1].length, sanitizeBlockHtmlLine(hMatch.groupValues[2])))
            pos = nextPos
            continue
        }

        val htmlHMatch = HTML_HEADING_LINE_REGEX.find(trimmed)
        if (htmlHMatch != null) {
            flushPara()
            val lvl = htmlHMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 4) ?: 2
            blocks.add(MdBlock.Heading(lvl, htmlHMatch.groupValues[2].trim()))
            pos = nextPos
            continue
        }

        if (trimmed.startsWith(">")) {
            flushPara()
            val qLines = mutableListOf<String>()
            while (pos < len) {
                val (cEnd, cNext) = nextLineBounds(raw, pos)
                val curTrimmed = raw.substring(pos, cEnd).trim()
                if (!curTrimmed.startsWith(">")) break
                qLines.add(sanitizeBlockHtmlLine(curTrimmed.removePrefix(">").trimStart()))
                pos = cNext
            }
            blocks.add(MdBlock.Blockquote(qLines.joinToString("\n")))
            continue
        }

        val htmlBqMatch = HTML_BLOCKQUOTE_LINE_REGEX.find(trimmed)
        if (htmlBqMatch != null) {
            flushPara()
            blocks.add(MdBlock.Blockquote(sanitizeBlockHtmlLine(htmlBqMatch.groupValues[1])))
            pos = nextPos
            continue
        }

        // Table detection
        if (trimmed.startsWith("|") && nextPos < len) {
            val (sepEnd, sepNext) = nextLineBounds(raw, nextPos)
            val sepTrimmed = raw.substring(nextPos, sepEnd).trim()
            if (TABLE_SEPARATOR_REGEX.matches(sepTrimmed)) {
                flushPara()
                val headers = trimmed.trim('|').split('|').map { sanitizeBlockHtmlLine(it.trim()) }
                pos = sepNext
                val rows = mutableListOf<List<String>>()
                while (pos < len) {
                    val (rEnd, rNext) = nextLineBounds(raw, pos)
                    val curTrimmed = raw.substring(pos, rEnd).trim()
                    if (!curTrimmed.startsWith("|")) break
                    val cells = curTrimmed.trim('|').split('|').map { sanitizeBlockHtmlLine(it.trim()) }
                    rows.add(cells)
                    pos = rNext
                }
                blocks.add(MdBlock.Table(headers, rows))
                continue
            }
        }

        val htmlLiMatch = HTML_LI_LINE_REGEX.find(trimmed)
        if (htmlLiMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(htmlLiMatch.groupValues[1]), "•"))
            pos = nextPos
            continue
        }

        val indentSpaces = line.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 4 else 1 }
        val indentLevel = (indentSpaces / 2).coerceIn(0, 3)

        val bulletMatch = BULLET_LINE_REGEX.find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            val marker = if (indentLevel > 0) "◦" else "•"
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(bulletMatch.groupValues[1]), marker, indentLevel))
            pos = nextPos
            continue
        }

        val numMatch = NUMBERED_LINE_REGEX.find(trimmed)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(sanitizeBlockHtmlLine(numMatch.groupValues[2]), numMatch.groupValues[1], indentLevel))
            pos = nextPos
            continue
        }

        val sanitizedLine = sanitizeBlockHtmlLine(line)
        if (sanitizedLine.isNotBlank()) {
            paraBuf.add(sanitizedLine)
        }
        pos = nextPos
    }

    flushPara()
    return blocks
}

internal fun groupBlocksIntoRenderChunks(blocks: List<MdBlock>): List<RenderChunk> {
    val chunks = mutableListOf<RenderChunk>()
    val selectableBuf = mutableListOf<Pair<Int, MdBlock>>()

    fun flushSelectable() {
        if (selectableBuf.isNotEmpty()) {
            chunks.add(RenderChunk.SelectableGroup(selectableBuf.toList()))
            selectableBuf.clear()
        }
    }

    blocks.forEachIndexed { idx, block ->
        when (block) {
            is MdBlock.CodeFence -> {
                flushSelectable()
                chunks.add(RenderChunk.StandaloneCode(block))
            }
            is MdBlock.MathBlock -> {
                flushSelectable()
                chunks.add(RenderChunk.StandaloneMath(block))
            }
            else -> selectableBuf.add(idx to block)
        }
    }
    flushSelectable()
    return chunks
}
