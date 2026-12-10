package com.adamstudio.workspace.ui.components

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class BulletItem(val text: String, val indexLabel: String, val indentLevel: Int = 0) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class CodeFence(val language: String, val code: String, val index: Int) : MdBlock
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

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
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

        // 3. Block LaTeX Math ($$...$$ or \[...\])
        val singleDollarMath = SINGLE_LINE_DOLLAR_MATH_REGEX.find(trimmed)
        if (singleDollarMath != null) {
            flushPara()
            blocks.add(MdBlock.MathBlock(singleDollarMath.groupValues[1].trim()))
            i++
            continue
        }
        val singleBracketMath = SINGLE_LINE_BRACKET_MATH_REGEX.find(trimmed)
        if (singleBracketMath != null) {
            flushPara()
            blocks.add(MdBlock.MathBlock(singleBracketMath.groupValues[1].trim()))
            i++
            continue
        }
        if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
            val isBracket = trimmed.startsWith("\\[")
            val closeDelim = if (isBracket) "\\]" else "$$"
            val openTail = trimmed.drop(2)
            flushPara()
            val mathLines = mutableListOf<String>()
            if (openTail.isNotBlank()) mathLines.add(openTail)
            i++
            while (i < lines.size) {
                val curTrimmed = lines[i].trim()
                val closeIdx = curTrimmed.indexOf(closeDelim)
                if (closeIdx >= 0) {
                    val beforeClose = curTrimmed.substring(0, closeIdx)
                    if (beforeClose.isNotBlank()) mathLines.add(beforeClose)
                    i++
                    break
                } else {
                    mathLines.add(lines[i])
                    i++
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
