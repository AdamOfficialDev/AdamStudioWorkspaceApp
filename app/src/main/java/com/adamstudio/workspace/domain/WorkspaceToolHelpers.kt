package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.WorkspaceFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Shared token prefix regex used by both WorkspaceToolHelpers (quoted literals)
 * and HarnessSpecAuditGuard (unquoted config/env/source scanning).
 */
internal const val SECRET_TOKEN_PATTERN: String =
    """AIza[0-9A-Za-z\-_]{30,}|ghp_[0-9A-Za-z]{24,}|github_pat_[0-9A-Za-z_]{20,}|AKIA[0-9A-Z]{16}|sk-(?:proj-|live-|ant-)?[0-9A-Za-z_\-]{20,}|(?:sk|rk)_live_[0-9A-Za-z_\-]{20,}|xox[baprs]-[0-9A-Za-z\-]{20,}"""

data class CodeSymbolSpan(
    val path: String,
    val name: String,
    val kind: String,
    val signature: String,
    val startLine: Int,
    val endLine: Int,
)

data class CodeLocateHit(
    val path: String,
    val line: Int,
    val enclosingSymbol: String?,
    val snippet: String,
    val score: Int,
)

data class CodeLocateReport(
    val symbolHits: List<CodeSymbolSpan>,
    val lineHits: List<CodeLocateHit>,
    val fileHits: List<String>,
)

data class LineReadSlice(
    val content: String,
    val startLine: Int,
    val endLine: Int,
    val totalLines: Int,
    val truncated: Boolean,
    val outlineMap: List<String>,
)

data class TsConfigAliasConfig(
    val baseUrl: String? = null,
    val paths: Map<String, List<String>> = emptyMap(),
)

object WorkspaceToolHelpers {
    private val declSymbolPattern = Regex(
        """^(?:export\s+(?:default\s+)?)?(?:public\s+|private\s+|protected\s+|internal\s+|open\s+|override\s+|final\s+|abstract\s+|static\s+|suspend\s+|async\s+|pub\s+)*(?:(data\s+class|sealed\s+class|enum\s+class|class|interface|object|struct|trait|enum|type|fun|function|def|fn|const|let|var)\s+)([A-Za-z_][A-Za-z0-9_$]*)"""
    )
    private val arrowConstPattern = Regex(
        """^(?:export\s+(?:default\s+)?)?(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_$]*)\s*=\s*(?:async\s+)?(?:\([^)]*\)|[A-Za-z_][A-Za-z0-9_$]*)\s*=>"""
    )
    private val jsMethodPattern = Regex(
        """^(?:public\s+|private\s+|protected\s+|static\s+|async\s+)*([A-Za-z_][A-Za-z0-9_$]*)\s*\([^;{}]*\)\s*(?::\s*[^{]+)?\{"""
    )
    private val goFuncPattern = Regex("""^func\s+(?:\([^)]*\)\s*)?([A-Za-z_][A-Za-z0-9_]*)""")
    private val headingPattern = Regex("""^(#{1,4})\s+(.+)$""")
    private val skipMethodKeywords = setOf("if", "for", "while", "switch", "catch", "when", "return", "else", "try", "synchronized")

    private val binaryRasterExtRegex = Regex("""\.(?:png|jpe?g|webp|gif|avif|bmp|ico|wav|mp3|ogg|m4a|aac|flac)$""", RegexOption.IGNORE_CASE)
    private val binaryDataUriLineRegex = Regex("""data:(?:image/(?:png|jpe?g|webp|gif|avif|bmp|ico)|audio/(?:wav|x-wav|wave|mp3|mpeg|ogg|mp4|m4a|aac|flac|webm));base64,[A-Za-z0-9+/=]{24,}""", RegexOption.IGNORE_CASE)

    fun isBinaryDataUriAsset(path: String, content: String): Boolean {
        if (binaryRasterExtRegex.containsMatchIn(path.trim())) return true
        var idx = 0
        val len = content.length
        while (idx < len && idx < 64 && content[idx].isWhitespace()) idx++
        if (idx >= len) return false
        val isRasterImg = content.regionMatches(idx, "data:image/", 0, 11, ignoreCase = true) &&
            !content.regionMatches(idx, "data:image/svg+xml", 0, 18, ignoreCase = true)
        val isAudio = content.regionMatches(idx, "data:audio/", 0, 11, ignoreCase = true)
        return isRasterImg || isAudio
    }

    internal fun stripCodeCommentsPreservingLines(source: String, isPython: Boolean = false): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inSingle = false
        var inDouble = false
        var inBacktick = false
        var inBlockComment = false
        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false
                    i += 2
                } else {
                    if (c == '\n') out.append('\n')
                    i += 1
                }
                continue
            }
            if (inSingle || inDouble || inBacktick) {
                out.append(c)
                if (c == '\\' && next != '\u0000') {
                    out.append(next)
                    i += 2
                    continue
                }
                if (inSingle && c == '\'') inSingle = false
                else if (inDouble && c == '"') inDouble = false
                else if (inBacktick && c == '`') inBacktick = false
                i += 1
                continue
            }
            if (!isPython && c == '/' && next == '*') {
                inBlockComment = true
                i += 2
                continue
            }
            if (!isPython && c == '/' && next == '/') {
                while (i < source.length && source[i] != '\n') i += 1
                continue
            }
            if (isPython && c == '#') {
                while (i < source.length && source[i] != '\n') i += 1
                continue
            }
            when (c) {
                '\'' -> inSingle = true
                '"' -> inDouble = true
                '`' -> inBacktick = true
            }
            out.append(c)
            i += 1
        }
        return out.toString()
    }

    fun extractSymbolSpans(path: String, content: String): List<CodeSymbolSpan> {
        if (content.isBlank() || isBinaryDataUriAsset(path, content)) return emptyList()
        val lines = content.split('\n')
        val ext = path.substringAfterLast('.', "").lowercase()
        val isPython = ext == "py"
        val isMarkdown = ext == "md" || ext == "mdx"
        val commentFreeLines = if (isMarkdown) lines else stripCodeCommentsPreservingLines(content, isPython = isPython).split('\n')
        val spans = mutableListOf<CodeSymbolSpan>()

        fun leadingIndent(s: String): Int = s.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) s.length else it }

        fun findBraceBlockEnd(startIdx: Int): Int {
            var depth = 0
            var seenOpen = false
            var inStr: Char? = null
            var inBlockComment = false
            val limit = minOf(lines.size - 1, startIdx + 20_000)
            for (j in startIdx..limit) {
                val ln = lines[j]
                if (inStr != '`') inStr = null
                var esc = false
                var k = 0
                while (k < ln.length) {
                    val ch = ln[k]
                    val next = if (k + 1 < ln.length) ln[k + 1] else '\u0000'
                    if (inBlockComment) {
                        if (ch == '*' && next == '/') {
                            inBlockComment = false
                            k += 2
                        } else {
                            k += 1
                        }
                        continue
                    }
                    if (esc) {
                        esc = false
                        k += 1
                        continue
                    }
                    if (ch == '\\' && inStr != null) {
                        esc = true
                        k += 1
                        continue
                    }
                    if (inStr != null) {
                        if (ch == inStr) inStr = null
                        k += 1
                        continue
                    }
                    if (ch == '/' && next == '*') {
                        inBlockComment = true
                        k += 2
                        continue
                    }
                    if (ch == '/' && next == '/') {
                        break
                    }
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        inStr = ch
                        k += 1
                        continue
                    }
                    if (ch == '{') {
                        depth += 1
                        seenOpen = true
                    } else if (ch == '}') {
                        depth -= 1
                        if (seenOpen && depth <= 0) {
                            return j + 1
                        }
                    }
                    k += 1
                }
                if (!seenOpen && !inBlockComment && inStr == null && j > startIdx + 3) break
            }
            return startIdx + 1
        }

        fun findPythonBlockEnd(startIdx: Int, baseIndent: Int): Int {
            var lastBody = startIdx + 1
            val limit = minOf(lines.size - 1, startIdx + 20_000)
            for (j in (startIdx + 1)..limit) {
                val raw = lines[j]
                if (raw.isBlank() || raw.trimStart().startsWith("#")) continue
                val ind = leadingIndent(raw)
                if (ind <= baseIndent) break
                lastBody = j + 1
            }
            return lastBody
        }

        var prevLineAnnotation = ""
        var outerInBacktick = false
        lines.forEachIndexed { idx, raw ->
            val codeRaw = commentFreeLines.getOrElse(idx) { raw }
            val startedInBacktick = outerInBacktick
            if (!isMarkdown && !isPython) {
                var inQ: Char? = if (outerInBacktick) '`' else null
                var esc = false
                for (ch in codeRaw) {
                    if (esc) {
                        esc = false
                        continue
                    }
                    if (ch == '\\' && inQ != null) {
                        esc = true
                        continue
                    }
                    if (inQ != null) {
                        if (ch == inQ) inQ = null
                    } else if (ch == '"' || ch == '\'' || ch == '`') {
                        inQ = ch
                    }
                }
                outerInBacktick = (inQ == '`')
            }
            val trimmed = codeRaw.trim()
            if (
                startedInBacktick ||
                trimmed.isEmpty() ||
                trimmed.startsWith("//") ||
                trimmed.startsWith("/*") ||
                trimmed.startsWith("*") ||
                ((trimmed.contains("data:image/", ignoreCase = true) || trimmed.contains("data:audio/", ignoreCase = true)) && binaryDataUriLineRegex.containsMatchIn(trimmed))
            ) {
                return@forEachIndexed
            }
            if (trimmed.startsWith("@")) {
                prevLineAnnotation = trimmed
                return@forEachIndexed
            }
            val lineNo = idx + 1
            var matchedName: String? = null
            var matchedKind = "symbol"

            if (isMarkdown) {
                headingPattern.find(trimmed)?.let { h ->
                    matchedKind = "heading"
                    matchedName = h.groupValues[2].trim()
                }
            } else {
                val arrowM = arrowConstPattern.find(trimmed)
                val declM = if (arrowM == null) declSymbolPattern.find(trimmed) else null
                val goM = if (arrowM == null && declM == null && ext == "go") goFuncPattern.find(trimmed) else null
                val methM = if (arrowM == null && declM == null && goM == null && !isPython) jsMethodPattern.find(trimmed) else null

                when {
                    arrowM != null -> {
                        matchedKind = "function"
                        matchedName = arrowM.groupValues[1]
                    }
                    declM != null -> {
                        val kw = declM.groupValues[1].lowercase()
                        val sym = declM.groupValues[2]
                        val indent = leadingIndent(raw)
                        // Skip local const/let/var indented inside functions (including 2-space JS/TS) unless exported/hook/component
                        val isLocalVar = kw in setOf("const", "let", "var") && indent > 0 &&
                            !trimmed.startsWith("export ") &&
                            !sym.startsWith("use") && sym.firstOrNull()?.isUpperCase() != true
                        if (!isLocalVar) {
                            matchedKind = when {
                                kw.contains("class") || kw in setOf("interface", "object", "struct", "trait", "enum", "type") -> kw
                                kw in setOf("fun", "function", "def", "fn") -> if (prevLineAnnotation.contains("Composable")) "composable" else "function"
                                else -> kw
                            }
                            matchedName = sym
                        }
                    }
                    goM != null -> {
                        matchedKind = "function"
                        matchedName = goM.groupValues[1]
                    }
                    methM != null -> {
                        val candidate = methM.groupValues[1]
                        if (candidate !in skipMethodKeywords) {
                            matchedKind = "method"
                            matchedName = candidate
                        }
                    }
                }
            }

            if (matchedName != null) {
                val endLine = when {
                    isMarkdown -> lineNo
                    isPython -> findPythonBlockEnd(idx, leadingIndent(raw))
                    else -> findBraceBlockEnd(idx)
                }.coerceAtLeast(lineNo)
                val sigPrefix = if (prevLineAnnotation.contains("Composable")) "@Composable " else ""
                spans.add(
                    CodeSymbolSpan(
                        path = path,
                        name = matchedName!!,
                        kind = matchedKind,
                        signature = (sigPrefix + trimmed).take(110),
                        startLine = lineNo,
                        endLine = endLine,
                    )
                )
            }
            prevLineAnnotation = ""
        }
        return spans.take(4000)
    }

    fun extractFileOutline(content: String, query: String = ""): List<String> {
        val q = query.trim().lowercase()
        val spans = extractSymbolSpans("", content)
        return spans.mapNotNull { sp ->
            val rangeLabel = if (sp.endLine > sp.startLine) "L${sp.startLine}-L${sp.endLine}" else "L${sp.startLine}"
            val label = "$rangeLabel: ${sp.signature}"
            if (q.isEmpty() || label.lowercase().contains(q) || sp.name.lowercase().contains(q)) label else null
        }.take(300)
    }

    fun formatLineNumberedSlice(
        content: String,
        startLine: Int? = null,
        endLine: Int? = null,
        maxChars: Int = 72_000,
        maxDefaultLines: Int = 1500,
    ): LineReadSlice {
        val lines = content.split('\n')
        val total = lines.size
        val hasExplicitRange = startLine != null || endLine != null
        val effectiveMaxChars = if (hasExplicitRange) maxOf(maxChars, 110_000) else maxChars
        val s = if (startLine != null) (startLine - 1).coerceIn(0, maxOf(0, total - 1)) else 0
        val defaultEnd = if (!hasExplicitRange && total > maxDefaultLines) maxDefaultLines else total
        val e = if (endLine != null) endLine.coerceIn(s, total) else defaultEnd
        val width = total.toString().length.coerceAtLeast(3)

        val sb = StringBuilder()
        var actualEnd = s
        var truncated = !hasExplicitRange && total > maxDefaultLines
        for (i in s until e) {
            val formatted = "${(i + 1).toString().padStart(width, ' ')}| ${lines[i]}"
            if (sb.length + formatted.length + 1 > effectiveMaxChars && sb.isNotEmpty()) {
                truncated = true
                break
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(formatted)
            actualEnd = i + 1
        }
        val outlineMap = if ((truncated || total > maxDefaultLines) && !hasExplicitRange) {
            extractFileOutline(content).take(120)
        } else {
            emptyList()
        }
        return LineReadSlice(
            content = sb.toString(),
            startLine = if (total == 0) 0 else s + 1,
            endLine = actualEnd,
            totalLines = total,
            truncated = truncated,
            outlineMap = outlineMap,
        )
    }

    data class SymbolReadResult(
        val symbol: CodeSymbolSpan,
        val slice: LineReadSlice,
        val importsHeader: String,
    )

    fun readSymbolSlice(
        path: String,
        content: String,
        symbolName: String,
        contextLines: Int = 6,
        maxChars: Int = 90_000,
    ): SymbolReadResult? {
        val q = symbolName.trim()
        if (q.isEmpty() || content.isBlank()) return null
        val qLower = q.lowercase()
        val spans = extractSymbolSpans(path, content)
        val matched = spans.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: spans.firstOrNull { it.name.lowercase().startsWith(qLower) }
            ?: spans.firstOrNull { it.name.lowercase().contains(qLower) || it.signature.lowercase().contains(qLower) }
            ?: return null

        val lines = content.split('\n')
        val pad = contextLines.coerceIn(0, 30)
        val reqStart = (matched.startLine - pad).coerceAtLeast(1)
        val reqEnd = (matched.endLine + pad).coerceAtMost(lines.size)
        val slice = formatLineNumberedSlice(
            content = content,
            startLine = reqStart,
            endLine = reqEnd,
            maxChars = maxChars,
            maxDefaultLines = (reqEnd - reqStart + 1).coerceAtLeast(200),
        )
        val importLines = lines.take(45).mapIndexedNotNull { idx, ln ->
            val t = ln.trim()
            if (t.startsWith("import ") || t.startsWith("export ") && t.contains(" from ") || t.startsWith("from ") || t.startsWith("package ")) {
                "${idx + 1}| $ln"
            } else {
                null
            }
        }
        val header = if (reqStart > 15 && importLines.isNotEmpty()) {
            importLines.take(25).joinToString("\n")
        } else {
            ""
        }
        return SymbolReadResult(symbol = matched, slice = slice, importsHeader = header)
    }

    fun locateInFiles(
        query: String,
        files: Map<String, String>,
        treePaths: List<String> = emptyList(),
        dir: String = "",
        kind: String = "all",
        isRegex: Boolean = false,
        maxHits: Int = 36,
    ): CodeLocateReport {
        val q = query.trim()
        if (q.isEmpty()) return CodeLocateReport(emptyList(), emptyList(), emptyList())
        val qLower = q.lowercase()
        val cleanDir = dir.trim().trimStart('/').lowercase()
        val regex = if (isRegex) runCatching { Regex(q, RegexOption.IGNORE_CASE) }.getOrNull() else null

        val symbolHits = mutableListOf<Pair<Int, CodeSymbolSpan>>()
        val lineHits = mutableListOf<CodeLocateHit>()

        val targetEntries = files.entries
            .filter { (p, _) -> cleanDir.isEmpty() || p.lowercase().startsWith(cleanDir) }

        val spansByPath = HashMap<String, List<CodeSymbolSpan>>()
        if (kind in setOf("all", "symbol", "text")) {
            for ((path, content) in targetEntries) {
                val spans = extractSymbolSpans(path, content)
                spansByPath[path] = spans
                if (kind == "all" || kind == "symbol") {
                    for (sp in spans) {
                        val nameLower = sp.name.lowercase()
                        val score = when {
                            nameLower == qLower -> 100
                            nameLower.startsWith(qLower) -> 80
                            nameLower.contains(qLower) -> 60
                            sp.signature.lowercase().contains(qLower) -> 40
                            regex != null && regex.containsMatchIn(sp.signature) -> 50
                            else -> 0
                        }
                        if (score > 0) symbolHits.add(score to sp)
                    }
                }
            }
        }

        if (kind == "all" || kind == "text") {
            val tokens = qLower.split(Regex("\\s+")).filter { it.length >= 2 }
            for ((path, content) in targetEntries) {
                if (lineHits.size >= maxHits * 2) break
                if (isBinaryDataUriAsset(path, content)) continue
                val lines = content.split('\n')
                val fileSpans = spansByPath[path].orEmpty()
                var hitsInThisFile = 0
                lines.forEachIndexed { idx, ln ->
                    if (hitsInThisFile >= 12 || lineHits.size >= maxHits * 2) return@forEachIndexed
                    if ((ln.contains("data:image/", ignoreCase = true) || ln.contains("data:audio/", ignoreCase = true)) && binaryDataUriLineRegex.containsMatchIn(ln)) return@forEachIndexed
                    val lnLower = ln.lowercase()
                    val directMatch = if (regex != null) regex.containsMatchIn(ln) else lnLower.contains(qLower)
                    val multiMatch = !directMatch && tokens.size > 1 && tokens.all { lnLower.contains(it) }
                    if (directMatch || multiMatch) {
                        val lineNo = idx + 1
                        val enclosing = fileSpans
                            .filter { lineNo in it.startLine..it.endLine }
                            .minByOrNull { it.endLine - it.startLine }
                            ?.let { "${it.name} (L${it.startLine}-L${it.endLine})" }
                        val sCtx = maxOf(0, idx - 2)
                        val eCtx = minOf(lines.size, idx + 3)
                        val snippet = (sCtx until eCtx).joinToString("\n") { li ->
                            val marker = if (li == idx) ">" else " "
                            "$marker${li + 1}| ${lines[li].take(160)}"
                        }
                        val score = (if (directMatch) 80 else 50) + (if (enclosing != null) 15 else 0)
                        lineHits.add(
                            CodeLocateHit(
                                path = path,
                                line = lineNo,
                                enclosingSymbol = enclosing,
                                snippet = snippet,
                                score = score,
                            )
                        )
                        hitsInThisFile += 1
                    }
                }
            }
        }

        val allPaths = (files.keys + treePaths).distinct()
        val fileHits = if (kind == "all" || kind == "file") {
            allPaths.filter { p ->
                (cleanDir.isEmpty() || p.lowercase().startsWith(cleanDir)) &&
                    p.lowercase().contains(qLower)
            }.take(30)
        } else {
            emptyList()
        }

        return CodeLocateReport(
            symbolHits = symbolHits.sortedByDescending { it.first }.map { it.second }.take(maxHits),
            lineHits = lineHits.sortedByDescending { it.score }.take(maxHits),
            fileHits = fileHits,
        )
    }

    private val naturalLanguageStopWords = setOf(
        "tolong", "buat", "buatkan", "bikin", "tambah", "tambahkan", "ubah", "ganti", "perbaiki",
        "fix", "update", "upgrade", "improve", "enhance", "refactor", "debug", "fitur", "feature",
        "halaman", "bagian", "section", "komponen", "component", "yang", "untuk", "dengan", "dari",
        "atau", "dan", "ini", "itu", "lebih", "detail", "bagus", "keren", "rapi", "lengkap",
        "jalan", "error", "bug", "rusak", "gagal", "tidak", "nggak", "bisa", "harus", "supaya",
        "agar", "pada", "dalam", "saat", "ketika", "semua", "file", "baris", "kode", "code",
        "aplikasi", "website", "please", "make", "more", "better", "complex", "using", "into",
        "about", "where", "there", "their", "this", "that", "with", "from", "have", "will",
        "coba", "dong", "nih", "sih", "aja", "lagi", "langsung", "semuanya", "sekalian",
        "ui", "ux", "css", "html", "react", "typescript", "javascript", "kotlin", "python",
        "android", "github", "daytona", "emergent", "studio", "compose", "material", "gemini",
        "firebase", "tailwind",
    )

    fun extractPreFlightQueryCandidates(prompt: String): List<String> {
        if (prompt.isBlank()) return emptyList()
        val candidates = linkedSetOf<String>()
        // 1. Backticked identifiers/paths
        Regex("`([^`\\n]{2,80})`").findAll(prompt).forEach { m ->
            val token = m.groupValues[1].trim().substringBefore(':').substringAfterLast('/')
            if (token.length >= 3) candidates.add(token)
        }
        // 2. Explicit file names with code extensions (including optional :line)
        Regex("""([A-Za-z0-9_./-]+\.(?:kt|kts|java|ts|tsx|js|jsx|py|go|rs|css|html|json|sql|md))(?::(\d+))?""")
            .findAll(prompt).forEach { m ->
                candidates.add(m.groupValues[1])
            }
        // 3. CamelCase / snake_case identifiers
        val stopWords = setOf(
            "Android", "GitHub", "Daytona", "Emergent", "Studio", "Compose",
            "Material", "Gemini", "Firebase", "Kotlin", "TypeScript", "JavaScript",
            "Python", "React", "Tailwind",
        )
        Regex("""\b([A-Z][a-zA-Z0-9]{3,}|[a-z]+[A-Z][a-zA-Z0-9]{2,}|[a-z]+_[a-z0-9_]{2,})\b""")
            .findAll(prompt).forEach { m ->
                val tok = m.groupValues[1]
                if (tok !in stopWords && tok.length <= 60) {
                    candidates.add(tok)
                }
            }
        // 4. Domain/feature keywords from natural language (Indonesian/English feature nouns, routes, e.g. checkout, cart, pricing)
        Regex("""/[A-Za-z0-9_/-]{2,40}""").findAll(prompt).forEach { m ->
            val seg = m.value.trimEnd('/', ',', '.', ')', ']', '`').substringAfterLast('/')
            if (seg.length >= 3 && seg.lowercase() !in naturalLanguageStopWords) {
                candidates.add(seg)
            }
        }
        Regex("""\b([a-zA-Z][a-zA-Z0-9_-]{3,28})\b""").findAll(prompt).forEach { m ->
            val tok = m.groupValues[1]
            val low = tok.lowercase()
            if (low !in naturalLanguageStopWords && candidates.none { it.equals(tok, ignoreCase = true) }) {
                candidates.add(low)
            }
        }
        return candidates.take(8)
    }

    data class FeatureTraceNode(
        val path: String,
        val role: String,
        val hop: Int,
        val totalLines: Int,
        val score: Int,
        val matchedSymbols: List<CodeSymbolSpan>,
        val imports: List<String>,
        val importedBy: List<String>,
        val referenceLines: List<String>,
        val apiEndpoints: List<String>,
    )

    data class FeatureTraceReport(
        val query: String,
        val entryFiles: List<String>,
        val nodes: List<FeatureTraceNode>,
        val apiLinks: List<String>,
        val bundledFiles: List<Pair<String, LineReadSlice>>,
    )

    private val traceApiRouteRegex = Regex("""['"`](/(?:api|v[1-9]\d*|auth|graphql)(?:/[A-Za-z0-9_:${'$'}{}.,-]+)*)['"`]""")

    fun traceFeatureGraph(
        query: String,
        files: Map<String, String>,
        treePaths: List<String> = emptyList(),
        entryPath: String? = null,
        depth: Int = 2,
        includeCode: Boolean = true,
        maxNodes: Int = 18,
    ): FeatureTraceReport {
        val cleanQuery = query.trim()
        val boundedDepth = depth.coerceIn(1, 3)
        val fileKeys = files.keys
        if (files.isEmpty()) {
            val matchingTree = if (cleanQuery.isNotBlank()) {
                treePaths.filter { it.contains(cleanQuery, ignoreCase = true) }.take(maxNodes)
            } else {
                treePaths.take(maxNodes)
            }
            return FeatureTraceReport(
                query = cleanQuery,
                entryFiles = matchingTree,
                nodes = emptyList(),
                apiLinks = emptyList(),
                bundledFiles = emptyList(),
            )
        }

        // Build adjacency lists (imports & importedBy), symbol maps, and API routes once in-memory
        val forwardImports = HashMap<String, MutableSet<String>>()
        val reverseDependents = HashMap<String, MutableSet<String>>()
        val spansByPath = HashMap<String, List<CodeSymbolSpan>>()
        val apisByPath = HashMap<String, List<String>>()
        val lineCountByPath = HashMap<String, Int>()
        val exportedNamesByPath = HashMap<String, Set<String>>()

        val tsAliases = extractTsConfigPathAliasesFromContents(files)

        for ((path, content) in files) {
            lineCountByPath[path] = content.count { it == '\n' } + 1
            val spans = extractSymbolSpans(path, content)
            spansByPath[path] = spans
            exportedNamesByPath[path] = spans.map { it.name }.filter { it.length >= 3 }.toSet()

            val isPyFile = path.endsWith(".py", ignoreCase = true)
            val commentFree = stripCodeCommentsPreservingLines(content, isPython = isPyFile)

            val routes = linkedSetOf<String>()
            traceApiRouteRegex.findAll(commentFree).forEach { m ->
                routes.add(m.groupValues[1])
            }
            if (routes.isNotEmpty()) apisByPath[path] = routes.toList()

            if (Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
                importSpecifierRegex.findAll(commentFree).forEach { m ->
                    val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                    if (isLocalOrAliasedImportSpecifier(spec, tsAliases) || tsAliases.baseUrl != null) {
                        val resolved = resolveWorkspaceImportPath(path, spec, fileKeys, tsAliases)
                        if (resolved != null && resolved != path) {
                            forwardImports.getOrPut(path) { linkedSetOf() }.add(resolved)
                            reverseDependents.getOrPut(resolved) { linkedSetOf() }.add(path)
                        }
                    }
                }
            } else if (isPyFile) {
                for (otherPath in fileKeys) {
                    if (otherPath == path || !otherPath.endsWith(".py", ignoreCase = true)) continue
                    val stem = otherPath.substringAfterLast('/').removeSuffix(".py")
                    if (stem.length >= 3 && (commentFree.contains("import $stem") || commentFree.contains("from $stem"))) {
                        forwardImports.getOrPut(path) { linkedSetOf() }.add(otherPath)
                        reverseDependents.getOrPut(otherPath) { linkedSetOf() }.add(path)
                    }
                }
            }
        }

        // Link frontend/backend files sharing API routes
        val routeToFiles = HashMap<String, MutableList<String>>()
        apisByPath.forEach { (p, routes) ->
            routes.forEach { r ->
                val stem = r.split('/').filter { it.isNotBlank() && !it.startsWith(":") && !it.startsWith("$") }.take(3).joinToString("/")
                if (stem.isNotBlank()) routeToFiles.getOrPut(stem) { mutableListOf() }.add(p)
            }
        }

        val queryTokens = buildList {
            if (cleanQuery.isNotBlank()) {
                val lower = cleanQuery.lowercase()
                add(lower)
                Regex("""[A-Za-z0-9_/-]{3,}""").findAll(cleanQuery).forEach { m ->
                    val t = m.value.lowercase().trim('/')
                    if (t !in naturalLanguageStopWords) add(t)
                }
            }
        }.distinct()

        // Seed scores for all candidate entry files
        val seedScores = HashMap<String, Int>()
        val normEntry = entryPath?.let { WorkspaceEngine.normalizeWorkspacePath(it) }?.takeIf { it.isNotBlank() }
        if (normEntry != null && files.containsKey(normEntry)) {
            seedScores[normEntry] = 500
        }
        if (queryTokens.isNotEmpty()) {
            for ((path, content) in files) {
                var sc = seedScores[path] ?: 0
                val pLow = path.lowercase()
                val symList = spansByPath[path].orEmpty()
                val apis = apisByPath[path].orEmpty()
                for (tok in queryTokens) {
                    if (pLow.contains(tok)) sc += if (tok.length >= 5) 90 else 65
                    symList.forEach { sp ->
                        val nLow = sp.name.lowercase()
                        when {
                            nLow == tok -> sc += 120
                            nLow.contains(tok) -> sc += 55
                        }
                    }
                    apis.forEach { ep ->
                        if (ep.lowercase().contains(tok)) sc += 80
                    }
                    if (sc == 0 && content.contains(tok, ignoreCase = true)) {
                        sc += 25
                    }
                }
                if (sc > 0) seedScores[path] = sc
            }
        }
        if (seedScores.isEmpty()) {
            WorkspaceEngine.pickEntryPath(files.mapValues { (k, v) -> WorkspaceFile(k, v, "") })
                .takeIf { it.isNotBlank() }
                ?.let { seedScores[it] = 100 }
        }

        val orderedSeeds = seedScores.entries.sortedByDescending { it.value }.map { it.key }.take(6)

        // BFS across forward imports, reverse dependents, and shared API links
        val visitedHop = LinkedHashMap<String, Int>()
        val roleByPath = HashMap<String, String>()
        val bfsQueue = ArrayDeque<Pair<String, Int>>()
        orderedSeeds.forEach { s ->
            visitedHop[s] = 0
            roleByPath[s] = "primary"
            bfsQueue.addLast(s to 0)
        }

        while (bfsQueue.isNotEmpty() && visitedHop.size < maxNodes) {
            val (cur, hop) = bfsQueue.removeFirst()
            if (hop >= boundedDepth) continue
            val nextHop = hop + 1
            for (dep in forwardImports[cur].orEmpty()) {
                if (!visitedHop.containsKey(dep) && visitedHop.size < maxNodes) {
                    visitedHop[dep] = nextHop
                    roleByPath[dep] = "dependency"
                    bfsQueue.addLast(dep to nextHop)
                }
            }
            for (caller in reverseDependents[cur].orEmpty()) {
                if (!visitedHop.containsKey(caller) && visitedHop.size < maxNodes) {
                    visitedHop[caller] = nextHop
                    roleByPath[caller] = "dependent"
                    bfsQueue.addLast(caller to nextHop)
                }
            }
            // Cross API route links
            apisByPath[cur].orEmpty().forEach { route ->
                val stem = route.split('/').filter { it.isNotBlank() && !it.startsWith(":") && !it.startsWith("$") }.take(3).joinToString("/")
                routeToFiles[stem].orEmpty().forEach { peer ->
                    if (peer != cur && !visitedHop.containsKey(peer) && visitedHop.size < maxNodes) {
                        visitedHop[peer] = nextHop
                        roleByPath[peer] = "api_peer"
                        bfsQueue.addLast(peer to nextHop)
                    }
                }
            }
        }

        // Collect exported symbols from primary/seed nodes to pinpoint exact call-site lines across neighbors
        val tracedSymbolNames = orderedSeeds
            .flatMap { exportedNamesByPath[it].orEmpty() }
            .filter { it.length >= 4 }
            .distinct()
            .take(18)

        val nodes = visitedHop.entries.map { (path, hop) ->
            val content = files[path].orEmpty()
            val spans = spansByPath[path].orEmpty()
            val matchedSyms = spans.filter { sp ->
                queryTokens.any { tok -> sp.name.lowercase().contains(tok) || sp.signature.lowercase().contains(tok) }
            }.ifEmpty { spans.take(15) }.take(25)

            val refLines = mutableListOf<String>()
            if (content.isNotBlank() && (queryTokens.isNotEmpty() || tracedSymbolNames.isNotEmpty())) {
                val lines = content.split('\n')
                val targetTerms = (queryTokens.filter { it.length >= 4 } + tracedSymbolNames).distinct().take(12)
                for (i in lines.indices) {
                    if (refLines.size >= 10) break
                    val ln = lines[i]
                    if (targetTerms.any { term -> ln.contains(term, ignoreCase = true) }) {
                        refLines.add("L${i + 1}: ${ln.trim().take(130)}")
                    }
                }
            }

            FeatureTraceNode(
                path = path,
                role = roleByPath[path] ?: "related",
                hop = hop,
                totalLines = lineCountByPath[path] ?: 0,
                score = seedScores[path] ?: (50 - hop * 15).coerceAtLeast(10),
                matchedSymbols = matchedSyms,
                imports = forwardImports[path].orEmpty().toList().sorted(),
                importedBy = reverseDependents[path].orEmpty().toList().sorted(),
                referenceLines = refLines,
                apiEndpoints = apisByPath[path].orEmpty(),
            )
        }.sortedWith(compareBy<FeatureTraceNode> { it.hop }.thenByDescending { it.score })

        val apiLinks = routeToFiles.entries
            .filter { (_, peers) -> peers.any { it in visitedHop } }
            .map { (stem, peers) -> "/$stem -> ${peers.sorted().joinToString(", ")}" }
            .take(15)

        // Smart code bundling: auto-include full content of small/medium nodes and focused symbol slices of huge (>1500 line) files
        val bundled = mutableListOf<Pair<String, LineReadSlice>>()
        if (includeCode) {
            var remainingBundleChars = 90_000
            for (node in nodes.take(8)) {
                if (remainingBundleChars < 2000) break
                val raw = files[node.path] ?: continue
                if (node.totalLines <= 1200 && raw.length <= minOf(40_000, remainingBundleChars)) {
                    val slice = formatLineNumberedSlice(
                        content = raw,
                        startLine = null,
                        endLine = null,
                        maxChars = minOf(40_000, remainingBundleChars),
                        maxDefaultLines = 1200,
                    )
                    bundled.add(node.path to slice)
                    remainingBundleChars -= slice.content.length
                } else {
                    // Massive file (>1200 lines): bundle the primary matched symbol slice if unambiguous
                    val primarySym = node.matchedSymbols.firstOrNull { sp ->
                        queryTokens.any { tok -> sp.name.lowercase().contains(tok) }
                    }
                    if (primarySym != null) {
                        val slice = formatLineNumberedSlice(
                            content = raw,
                            startLine = (primarySym.startLine - 4).coerceAtLeast(1),
                            endLine = (primarySym.endLine + 4).coerceAtMost(node.totalLines),
                            maxChars = minOf(36_000, remainingBundleChars),
                            maxDefaultLines = 1200,
                        )
                        bundled.add(node.path to slice)
                        remainingBundleChars -= slice.content.length
                    }
                }
            }
        }

        return FeatureTraceReport(
            query = cleanQuery,
            entryFiles = orderedSeeds,
            nodes = nodes,
            apiLinks = apiLinks,
            bundledFiles = bundled,
        )
    }

    fun buildWorkspaceArchitectureMap(
        files: Map<String, WorkspaceFile>,
        treePaths: List<String> = emptyList(),
        maxEntries: Int = 24,
    ): String {
        val allPaths = (files.keys + treePaths).distinct().sorted()
        if (allPaths.isEmpty()) return ""
        val sb = StringBuilder()
        sb.appendLine("[WORKSPACE ARCHITECTURE MAP — ${files.size} file dimuat / ${allPaths.size} total path]")
        val priorityPaths = allPaths.sortedBy { p ->
            when {
                p == "package.json" || p == "src/App.tsx" || p == "src/App.jsx" || p == "app/page.tsx" -> 0
                p.startsWith("server/") || p.startsWith("api/") || p.contains("route", ignoreCase = true) -> 1
                p.startsWith("src/hooks/") || p.startsWith("src/types/") || p.startsWith("src/store/") -> 2
                else -> 3
            }
        }.take(maxEntries)
        for (p in priorityPaths) {
            val wf = files[p]
            if (wf == null) {
                sb.appendLine("- $p (VM/Repo)")
            } else {
                val totalLines = wf.content.count { it == '\n' } + 1
                val topSyms = extractSymbolSpans(p, wf.content)
                    .take(5)
                    .joinToString(", ") { "${it.name}@L${it.startLine}-${it.endLine}" }
                val symInfo = if (topSyms.isNotBlank()) " | $topSyms" else ""
                sb.appendLine("- $p (${totalLines}L)$symInfo")
            }
        }
        if (allPaths.size > priorityPaths.size) {
            sb.appendLine("… (+${allPaths.size - priorityPaths.size} file lain; gunakan `code_trace_feature` atau `code_locate(kind=\"tree\")`)")
        }
        return sb.toString().trim()
    }

    data class PatchHunk(
        val startLine: Int? = null,
        val endLine: Int? = null,
        val search: String? = null,
        val replace: String,
    )

    private fun replaceTrimmedLineSpan(source: String, search: String, replace: String): String? {
        val normSource = source.replace("\r\n", "\n")
        val normSearch = search.replace("\r\n", "\n").trim('\n')
        if (normSearch.isBlank()) return null
        val srcLines = normSource.split('\n')
        val needleLines = normSearch.split('\n')
        if (needleLines.isEmpty() || needleLines.size > srcLines.size) return null

        val trimmedNeedles = needleLines.map { it.trim() }
        for (start in 0..(srcLines.size - needleLines.size)) {
            var allMatch = true
            for (offset in needleLines.indices) {
                if (srcLines[start + offset].trim() != trimmedNeedles[offset]) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) {
                val head = srcLines.take(start)
                val tail = srcLines.drop(start + needleLines.size)
                return (head + replace.replace("\r\n", "\n").split('\n') + tail).joinToString("\n")
            }
        }

        // Secondary fallback: collapse internal runs of whitespace per line, ONLY if match is strictly unique
        val collapsedNeedles = needleLines.map { it.trim().replace(Regex("\\s+"), " ") }
        if (collapsedNeedles.any { it.isNotEmpty() }) {
            val matches = mutableListOf<Int>()
            for (start in 0..(srcLines.size - needleLines.size)) {
                var allMatch = true
                for (offset in needleLines.indices) {
                    val sLine = srcLines[start + offset].trim().replace(Regex("\\s+"), " ")
                    if (sLine != collapsedNeedles[offset]) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) matches.add(start)
            }
            if (matches.size == 1) {
                val start = matches.first()
                val head = srcLines.take(start)
                val tail = srcLines.drop(start + needleLines.size)
                return (head + replace.replace("\r\n", "\n").split('\n') + tail).joinToString("\n")
            }
        }
        return null
    }

    private fun buildPatchFailureContextHint(
        original: String,
        startLine: Int?,
        endLine: Int?,
        search: String?,
    ): String {
        val lines = original.replace("\r\n", "\n").split('\n')
        if (lines.isEmpty()) return ""
        val (ctxStart0, ctxEndExcl) = if (startLine != null && endLine != null) {
            val s0 = (startLine - 4).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            val eEx = (endLine + 3).coerceIn(s0 + 1, lines.size)
            s0 to eEx
        } else {
            val anchorTokens = search.orEmpty()
                .replace("\r\n", "\n")
                .lineSequence()
                .map { it.trim() }
                .filter { it.length >= 4 }
                .take(4)
                .toList()
            var bestIdx = 0
            var bestScore = -1
            if (anchorTokens.isNotEmpty()) {
                lines.forEachIndexed { idx, ln ->
                    val trimmed = ln.trim()
                    if (trimmed.isEmpty()) return@forEachIndexed
                    var score = 0
                    anchorTokens.forEach { tok ->
                        if (trimmed.contains(tok)) score += 3
                        else {
                            val words = tok.split(Regex("[^A-Za-z0-9_]+")).filter { it.length >= 3 }
                            score += words.count { w -> trimmed.contains(w) }
                        }
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestIdx = idx
                    }
                }
            }
            if (bestScore <= 0) return ""
            val s0 = (bestIdx - 3).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            val eEx = (bestIdx + 10).coerceIn(s0 + 1, lines.size)
            s0 to eEx
        }
        val width = maxOf(2, lines.size.toString().length)
        val snippet = (ctxStart0 until ctxEndExcl).joinToString("\n") { idx ->
            "${(idx + 1).toString().padStart(width, ' ')}| ${lines[idx].take(180)}"
        }
        return "\nBaris aktual di file (L${ctxStart0 + 1}-L$ctxEndExcl/${lines.size}):\n$snippet"
    }

    fun applyPatch(
        original: String,
        startLine: Int?,
        endLine: Int?,
        search: String?,
        replace: String,
    ): Result<String> {
        val lines = original.split('\n').toMutableList()
        if (startLine != null && endLine != null) {
            val s = (startLine - 1).coerceIn(0, lines.size)
            val e = endLine.coerceIn(s, lines.size)
            val segment = lines.subList(s, e).joinToString("\n")
            val updatedSegment = if (!search.isNullOrEmpty()) {
                if (segment.contains(search)) {
                    segment.replaceFirst(search, replace)
                } else {
                    replaceTrimmedLineSpan(segment, search, replace)
                        ?: run {
                            val hint = buildPatchFailureContextHint(original, startLine, endLine, search)
                            return Result.failure(
                                IllegalArgumentException("Teks search tidak ditemukan pada rentang baris $startLine-$endLine.$hint"),
                            )
                        }
                }
            } else {
                replace
            }
            val head = lines.take(s)
            val tail = lines.drop(e)
            val combined = head + updatedSegment.split('\n') + tail
            return Result.success(combined.joinToString("\n"))
        }

        if (search.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("Parameter 'search' atau 'startLine'+'endLine' wajib diisi."))
        }
        if (original.contains(search)) {
            return Result.success(original.replaceFirst(search, replace))
        }
        val fuzzyReplaced = replaceTrimmedLineSpan(original, search, replace)
        if (fuzzyReplaced != null) {
            return Result.success(fuzzyReplaced)
        }
        val hint = buildPatchFailureContextHint(original, null, null, search)
        return Result.failure(IllegalArgumentException("Teks target tidak ditemukan di file.$hint"))
    }

    fun applyMultiPatch(
        original: String,
        hunks: List<PatchHunk>,
    ): Result<String> {
        if (hunks.isEmpty()) {
            return Result.failure(IllegalArgumentException("Daftar patch kosong."))
        }
        var current = original
        hunks.forEachIndexed { idx, hunk ->
            val res = applyPatch(
                original = current,
                startLine = hunk.startLine,
                endLine = hunk.endLine,
                search = hunk.search,
                replace = hunk.replace,
            )
            if (res.isFailure) {
                return Result.failure(
                    IllegalArgumentException("Patch #${idx + 1} gagal: ${res.exceptionOrNull()?.message ?: "tidak cocok"}"),
                )
            }
            current = res.getOrThrow()
        }
        return Result.success(current)
    }

    internal val nodeBuiltinModules = setOf(
        "fs", "path", "os", "url", "http", "https", "crypto", "stream", "util",
        "events", "buffer", "child_process", "process", "assert", "zlib", "net", "tls",
    )

    internal val importSpecifierRegex = Regex(
        """(?:^|\n)[^\S\n]*(?:import|export)[^\S\n]+(?:(?:type[^\S\n]+)?(?:\*(?:[^\S\n]+as[^\S\n]+[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)?|[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*(?:[^\S\n]*,[^\S\n]*(?:\{[^'"{};()=]*\}|\*(?:[^\S\n]+as[^\S\n]+[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)?))?|\{[^'"{};()=]*\})\s+from\s+)?['"]([^'"\n]+)['"]|import\(\s*['"]([^'"\n]+)['"]\s*\)|require\(\s*['"]([^'"\n]+)['"]\s*\)""",
    )

    private fun stripJsonTrailingCommas(jsonText: String): String {
        val out = StringBuilder(jsonText.length)
        var inDouble = false
        var esc = false
        var i = 0
        while (i < jsonText.length) {
            val ch = jsonText[i]
            if (inDouble) {
                out.append(ch)
                if (esc) {
                    esc = false
                } else if (ch == '\\') {
                    esc = true
                } else if (ch == '"') {
                    inDouble = false
                }
                i++
                continue
            }
            if (ch == '"') {
                inDouble = true
                out.append(ch)
                i++
                continue
            }
            if (ch == ',') {
                var j = i + 1
                while (j < jsonText.length && jsonText[j].isWhitespace()) j++
                if (j < jsonText.length && (jsonText[j] == '}' || jsonText[j] == ']')) {
                    i++
                    continue
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    internal fun extractTsConfigPathAliases(files: Map<String, WorkspaceFile>): TsConfigAliasConfig {
        if (files.isEmpty()) return TsConfigAliasConfig()
        val contents = HashMap<String, String>(files.size)
        files.forEach { (k, wf) -> contents[k] = wf.content }
        return extractTsConfigPathAliasesFromContents(contents)
    }

    internal fun extractTsConfigPathAliasesFromContents(files: Map<String, String>): TsConfigAliasConfig {
        if (files.isEmpty()) return TsConfigAliasConfig()
        val configCandidates = buildList {
            listOf("tsconfig.app.json", "tsconfig.json", "jsconfig.json").forEach {
                if (files.containsKey(it)) add(it)
            }
            files.keys
                .filter { p ->
                    val name = p.substringAfterLast('/')
                    p.contains('/') && (name == "tsconfig.app.json" || name == "tsconfig.json" || name == "jsconfig.json")
                }
                .sorted()
                .forEach { add(it) }
        }
        if (configCandidates.isEmpty()) return TsConfigAliasConfig()

        var resolvedBaseUrl: String? = null
        val mergedPaths = linkedMapOf<String, List<String>>()

        for (cfgPath in configCandidates) {
            val raw = files[cfgPath] ?: continue
            val withoutComments = stripCodeCommentsPreservingLines(raw, isPython = false)
            val cleanJson = stripJsonTrailingCommas(withoutComments)
            val jsonObj = runCatching { org.json.JSONObject(cleanJson) }.getOrNull() ?: continue
            val opts = jsonObj.optJSONObject("compilerOptions") ?: continue
            val cfgDir = if ('/' in cfgPath) cfgPath.substringBeforeLast('/') else ""

            val rawBaseUrl = opts.optString("baseUrl", "").trim()
            val normBaseUrl = if (rawBaseUrl.isNotEmpty()) {
                val stripped = rawBaseUrl.removePrefix("./").trim('/')
                val combined = when {
                    stripped == "." || stripped.isEmpty() -> cfgDir
                    cfgDir.isEmpty() -> stripped
                    else -> "$cfgDir/$stripped"
                }
                combined.trim('/')
            } else {
                cfgDir
            }

            if (rawBaseUrl.isNotEmpty() && resolvedBaseUrl == null) {
                resolvedBaseUrl = normBaseUrl
            }

            val pathsObj = opts.optJSONObject("paths")
            if (pathsObj != null) {
                val keyIter = pathsObj.keys()
                while (keyIter.hasNext()) {
                    val pattern = keyIter.next().trim()
                    if (pattern.isEmpty() || mergedPaths.containsKey(pattern)) continue
                    val arr = pathsObj.optJSONArray(pattern) ?: continue
                    val targets = buildList {
                        for (idx in 0 until arr.length()) {
                            val rawTarget = arr.optString(idx, "").trim()
                            if (rawTarget.isEmpty()) continue
                            val cleanTarget = rawTarget.removePrefix("./").trimStart('/')
                            val resolvedTarget = if (normBaseUrl.isNotEmpty() && !cleanTarget.startsWith("$normBaseUrl/")) {
                                "$normBaseUrl/$cleanTarget"
                            } else {
                                cleanTarget
                            }
                            add(resolvedTarget)
                        }
                    }.distinct()
                    if (targets.isNotEmpty()) {
                        mergedPaths[pattern] = targets
                    }
                }
            }
        }
        return TsConfigAliasConfig(baseUrl = resolvedBaseUrl, paths = mergedPaths)
    }

    internal fun matchesTsConfigPathAlias(
        specifier: String,
        tsAliases: TsConfigAliasConfig,
    ): Boolean {
        if (specifier.isBlank() || tsAliases.paths.isEmpty()) return false
        return tsAliases.paths.keys.any { pattern ->
            if ('*' in pattern) {
                val prefix = pattern.substringBefore('*')
                val suffix = pattern.substringAfter('*')
                specifier.startsWith(prefix) &&
                    specifier.endsWith(suffix) &&
                    specifier.length >= prefix.length + suffix.length
            } else {
                specifier == pattern
            }
        }
    }

    internal fun isLocalOrAliasedImportSpecifier(
        specifier: String,
        tsAliases: TsConfigAliasConfig = TsConfigAliasConfig(),
    ): Boolean {
        if (specifier.isBlank()) return false
        return specifier.startsWith(".") ||
            specifier.startsWith("@/") ||
            specifier.startsWith("~/") ||
            matchesTsConfigPathAlias(specifier, tsAliases)
    }

    internal fun resolveWorkspaceImportPath(
        fromPath: String,
        specifier: String,
        fileKeys: Set<String>,
        tsAliases: TsConfigAliasConfig = TsConfigAliasConfig(),
    ): String? {
        val topDir = if ('/' in fromPath) fromPath.substringBefore('/').takeIf { it.isNotBlank() && it != "src" } else null

        val aliasMatchedBases = buildList {
            for ((pattern, targets) in tsAliases.paths) {
                if ('*' in pattern) {
                    val prefix = pattern.substringBefore('*')
                    val suffix = pattern.substringAfter('*')
                    if (specifier.startsWith(prefix) && specifier.endsWith(suffix) && specifier.length >= prefix.length + suffix.length) {
                        val captured = specifier.substring(prefix.length, specifier.length - suffix.length).trimStart('/')
                        targets.forEach { target ->
                            val expanded = target.replace("*", captured).replace("//", "/").trimStart('/')
                            add(expanded)
                            if (topDir != null && !expanded.startsWith("$topDir/")) {
                                add("$topDir/$expanded")
                            }
                        }
                    }
                } else if (specifier == pattern) {
                    targets.forEach { target ->
                        val expanded = target.trimStart('/')
                        add(expanded)
                        if (topDir != null && !expanded.startsWith("$topDir/")) {
                            add("$topDir/$expanded")
                        }
                    }
                }
            }
        }.distinct()

        val resolvedBases = when {
            aliasMatchedBases.isNotEmpty() -> aliasMatchedBases
            specifier.startsWith("@/") || specifier.startsWith("~/") -> {
                val aliasTail = specifier.drop(2)
                buildList {
                    if (fromPath.contains("/src/")) {
                        add(fromPath.substringBefore("/src/") + "/src/$aliasTail")
                    }
                    if (topDir != null) {
                        add("$topDir/src/$aliasTail")
                    }
                    add("src/$aliasTail")
                    if (specifier.startsWith("~/")) {
                        add(aliasTail)
                    }
                }.distinct()
            }
            specifier.startsWith(".") -> {
                val parts = fromPath.split('/').dropLast(1).toMutableList()
                for (seg in specifier.split('/')) {
                    when {
                        seg.isEmpty() || seg == "." -> Unit
                        seg == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                        else -> parts.add(seg)
                    }
                }
                listOf(parts.joinToString("/"))
            }
            tsAliases.baseUrl != null && !specifier.startsWith("http://") && !specifier.startsWith("https://") && !specifier.startsWith("node:") -> {
                val cleanSpec = specifier.trimStart('/')
                buildList {
                    val base = tsAliases.baseUrl.trim('/')
                    if (base.isNotEmpty()) add("$base/$cleanSpec")
                    add(cleanSpec)
                    if (topDir != null) {
                        if (base.isNotEmpty() && !base.startsWith("$topDir/")) add("$topDir/$base/$cleanSpec")
                        add("$topDir/$cleanSpec")
                    }
                }.distinct()
            }
            else -> emptyList()
        }

        for (resolvedBase in resolvedBases) {
            val candidates = listOf(
                resolvedBase,
                "$resolvedBase.tsx",
                "$resolvedBase.ts",
                "$resolvedBase.jsx",
                "$resolvedBase.js",
                "$resolvedBase.mts",
                "$resolvedBase.cts",
                "$resolvedBase.mjs",
                "$resolvedBase.cjs",
                "$resolvedBase.json",
                "$resolvedBase.css",
                "$resolvedBase.scss",
                "$resolvedBase/index.tsx",
                "$resolvedBase/index.ts",
                "$resolvedBase/index.jsx",
                "$resolvedBase/index.js",
                "$resolvedBase/index.mts",
                "$resolvedBase/index.mjs",
            )
            candidates.firstOrNull { it in fileKeys }?.let { return it }
        }
        return null
    }

    internal fun extractPackageName(specifier: String): String {
        return if (specifier.startsWith("@")) {
            specifier.split('/').take(2).joinToString("/")
        } else {
            specifier.substringBefore('/')
        }
    }

    internal fun hasUnbalancedBraces(code: String): Boolean {
        var braces = 0
        var inStr: Char? = null
        var esc = false
        var inLineComment = false
        var inBlockComment = false
        var inRegex = false
        var inRegexClass = false
        var regexAllowed = true
        var wordBuf = StringBuilder()
        val regexPrefixWords = setOf("return", "throw", "case", "yield", "typeof", "delete", "void", "await", "in", "instanceof", "new", "else")
        var i = 0
        while (i < code.length) {
            val ch = code[i]
            val next = code.getOrNull(i + 1)
            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false
                    regexAllowed = true
                }
                i += 1
                continue
            }
            if (inBlockComment) {
                if (ch == '*' && next == '/') {
                    inBlockComment = false
                    i += 2
                    continue
                }
                i += 1
                continue
            }
            if (inRegex) {
                if (esc) {
                    esc = false
                } else if (ch == '\\') {
                    esc = true
                } else if (ch == '[' && !inRegexClass) {
                    inRegexClass = true
                } else if (ch == ']' && inRegexClass) {
                    inRegexClass = false
                } else if (ch == '/' && !inRegexClass) {
                    inRegex = false
                    regexAllowed = false
                } else if (ch == '\n') {
                    inRegex = false
                    regexAllowed = true
                }
                i += 1
                continue
            }
            if (inStr != null) {
                if (esc) {
                    esc = false
                } else if (ch == '\\') {
                    esc = true
                } else if (ch == inStr) {
                    inStr = null
                    regexAllowed = false
                }
                i += 1
                continue
            }
            if (ch.isLetterOrDigit() || ch == '_' || ch == '$') {
                wordBuf.append(ch)
                i += 1
                continue
            }
            if (wordBuf.isNotEmpty()) {
                val w = wordBuf.toString()
                wordBuf.clear()
                regexAllowed = w in regexPrefixWords
            }
            if (ch == '/' && next == '/') {
                inLineComment = true
                i += 2
                continue
            }
            if (ch == '/' && next == '*') {
                inBlockComment = true
                i += 2
                continue
            }
            if (ch == '/' && regexAllowed && code.getOrNull(i - 1) != '<' && next != '/' && next != '*') {
                inRegex = true
                inRegexClass = false
                i += 1
                continue
            }
            if (ch == '"' || ch == '\'' || ch == '`') {
                inStr = ch
            } else if (ch == '{') {
                braces += 1
                regexAllowed = true
            } else if (ch == '}') {
                braces -= 1
                if (braces < -2) return true
                regexAllowed = false
            } else if (!ch.isWhitespace()) {
                regexAllowed = ch in setOf('(', '[', '=', ',', ':', ';', '!', '&', '|', '?', '+', '-', '*', '%', '<', '>', '~', '^')
            }
            i += 1
        }
        return kotlin.math.abs(braces) > 1
    }

    data class CompilerDiagnostic(
        val file: String,
        val line: Int,
        val column: Int,
        val code: String?,
        val severity: String,
        val message: String,
    )

    data class ProductionBundleReport(
        val available: Boolean = false,
        val totalJsKb: Double = 0.0,
        val largestJsChunk: String = "",
        val largestJsKb: Double = 0.0,
        val totalCssKb: Double = 0.0,
        val assetCount: Int = 0,
        val budgetExceeded: Boolean = false,
        val heavyAssets: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
    )

    fun parseProductionBundleStats(output: String): ProductionBundleReport {
        val markerStart = "__ADAM_BUNDLE_STATS__"
        val markerEnd = "__ADAM_BUNDLE_STATS_END__"
        if (!output.contains(markerStart)) return ProductionBundleReport()
        val raw = output.substringAfter(markerStart).substringBefore(markerEnd).trim()
        val obj = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return ProductionBundleReport()
        val available = obj.optBoolean("available", false)
        if (!available) return ProductionBundleReport()
        val totalJsKb = obj.optDouble("totalJsKb", 0.0)
        val largestJsChunk = obj.optString("largestJsChunk", "")
        val largestJsKb = obj.optDouble("largestJsKb", 0.0)
        val totalCssKb = obj.optDouble("totalCssKb", 0.0)
        val assetCount = obj.optInt("assetCount", 0)
        val heavyArr = obj.optJSONArray("heavyAssets")
        val heavyAssets = buildList {
            if (heavyArr != null) {
                for (i in 0 until heavyArr.length()) {
                    heavyArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        val warnings = mutableListOf<String>()
        var budgetExceeded = false
        val isSplitVendorOrLazyChunk = Regex(
            """(^|/)(?:vendor|.*-vendor|chunk-|lazy-|recharts|motion|framer|radix|charts|three|editor|table|icons)[^/]*\.js$""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(largestJsChunk)
        if (largestJsKb > 800.0) {
            budgetExceeded = true
            warnings.add(
                "Chunk JS '$largestJsChunk' sangat besar (${String.format(java.util.Locale.US, "%.1f", largestJsKb)} KB > 800 KB) — pecah lagi dengan React.lazy() / dynamic import() agar initial load & LCP tetap instan.",
            )
        } else if (!isSplitVendorOrLazyChunk && largestJsKb > 450.0) {
            budgetExceeded = true
            warnings.add(
                "Initial/entry JS '$largestJsChunk' (${String.format(java.util.Locale.US, "%.1f", largestJsKb)} KB) melebihi target initial budget 450 KB — pisahkan fitur/halaman berat dengan React.lazy() agar first paint tetap kilat.",
            )
        }
        if (heavyAssets.isNotEmpty()) {
            warnings.add("Aset statis besar terdeteksi di bundle produksi (${heavyAssets.joinToString(", ")}) — pertimbangkan kompresi WebP/AVIF.")
        }
        return ProductionBundleReport(
            available = true,
            totalJsKb = totalJsKb,
            largestJsChunk = largestJsChunk,
            largestJsKb = largestJsKb,
            totalCssKb = totalCssKb,
            assetCount = assetCount,
            budgetExceeded = budgetExceeded,
            heavyAssets = heavyAssets,
            warnings = warnings,
        )
    }

    fun parseProjectDiagnostics(output: String): List<CompilerDiagnostic> {
        if (output.isBlank()) return emptyList()
        val results = mutableListOf<CompilerDiagnostic>()
        val seen = HashSet<String>()
        val tscParenRegex = Regex("""^([^\s(:][^\n(:]*?\.(?:tsx?|jsx?|mts|cts|mjs|css))\((\d+),(\d+)\):\s*(error|warning)\s+(TS\d+):\s*(.+)$""")
        val tscColonRegex = Regex("""^([^\s:][^\n:]*?\.(?:tsx?|jsx?|mts|cts|mjs|css)):(\d+):(\d+)\s*-\s*(error|warning)\s+(TS\d+):\s*(.+)$""")
        val eslintUnixExplicitRegex = Regex("""^([^\s:][^\n:]*?\.(?:tsx?|jsx?|mts|cts|mjs|cjs)):(\d+):(\d+):\s*(error|warning)\s+(.+)$""", RegexOption.IGNORE_CASE)
        val eslintUnixStdRegex = Regex("""^([^\s:][^\n:]*?\.(?:tsx?|jsx?|mts|cts|mjs|cjs)):(\d+):(\d+):\s*(.+?)\s+\[(Error|Warning)/([^\]]+)\]$""", RegexOption.IGNORE_CASE)
        val eslintTrailingRuleRegex = Regex("""^(.+?)\s+\[([^\]]+)\]$""")
        val eslintStylishHeaderRegex = Regex("""^(?:/[^\s]+|(?:\./)?src/[^\s]+|[^\s/][^\s]*)\.(?:tsx?|jsx?|mts|cts|mjs|cjs)$""")
        val eslintStylishRowRegex = Regex("""^(\d+):(\d+)\s+(error|warning)\s+(.+?)(?:\s{2,}([@a-zA-Z0-9_/-]+))?$""")
        val viteLocRegex = Regex("""^file:\s*([^\n:]+?):(\d+):(\d+)\s*$""")

        val lines = output.lineSequence().map { it.trimEnd() }.toList()
        var currentEslintFile: String? = null
        for (idx in lines.indices) {
            val line = lines[idx].trim()
            if (line.isEmpty()) {
                currentEslintFile = null
                continue
            }
            val m1 = tscParenRegex.find(line) ?: tscColonRegex.find(line)
            if (m1 != null) {
                val file = m1.groupValues[1].substringAfter("adam-app/")
                val ln = m1.groupValues[2].toIntOrNull() ?: 0
                val col = m1.groupValues[3].toIntOrNull() ?: 0
                val sev = m1.groupValues[4].lowercase()
                val code = m1.groupValues[5]
                val msg = m1.groupValues[6].trim()
                val key = "$file:$ln:$col:$code:$msg"
                if (seen.add(key)) {
                    results.add(CompilerDiagnostic(file, ln, col, code, sev, msg))
                }
                continue
            }
            val meStd = eslintUnixStdRegex.find(line)
            if (meStd != null) {
                val file = meStd.groupValues[1].substringAfter("adam-app/").removePrefix("./")
                val ln = meStd.groupValues[2].toIntOrNull() ?: 0
                val col = meStd.groupValues[3].toIntOrNull() ?: 0
                val msg = meStd.groupValues[4].trim()
                val sev = meStd.groupValues[5].lowercase()
                val rule = meStd.groupValues[6].trim().ifBlank { "ESLINT" }
                val key = "$file:$ln:$col:$rule:$msg"
                if (seen.add(key)) {
                    results.add(CompilerDiagnostic(file, ln, col, rule, sev, msg))
                }
                continue
            }
            val meUnix = eslintUnixExplicitRegex.find(line)
            if (meUnix != null) {
                val file = meUnix.groupValues[1].substringAfter("adam-app/").removePrefix("./")
                val ln = meUnix.groupValues[2].toIntOrNull() ?: 0
                val col = meUnix.groupValues[3].toIntOrNull() ?: 0
                val sev = meUnix.groupValues[4].lowercase()
                val rawMsg = meUnix.groupValues[5].trim()
                val trailingRule = eslintTrailingRuleRegex.find(rawMsg)
                val msg = trailingRule?.groupValues?.get(1)?.trim() ?: rawMsg
                val rule = trailingRule?.groupValues?.get(2)?.trim()?.ifBlank { "ESLINT" } ?: "ESLINT"
                val key = "$file:$ln:$col:$rule:$msg"
                if (seen.add(key)) {
                    results.add(CompilerDiagnostic(file, ln, col, rule, sev, msg))
                }
                continue
            }
            if (eslintStylishHeaderRegex.matches(line) && !line.contains(" ")) {
                currentEslintFile = line.substringAfter("adam-app/").removePrefix("./")
                continue
            }
            if (currentEslintFile != null) {
                val meRow = eslintStylishRowRegex.find(line)
                if (meRow != null) {
                    val ln = meRow.groupValues[1].toIntOrNull() ?: 0
                    val col = meRow.groupValues[2].toIntOrNull() ?: 0
                    val sev = meRow.groupValues[3].lowercase()
                    val msg = meRow.groupValues[4].trim()
                    val rule = meRow.groupValues[5].ifBlank { "ESLINT" }
                    val key = "$currentEslintFile:$ln:$col:$rule:$msg"
                    if (seen.add(key)) {
                        results.add(CompilerDiagnostic(currentEslintFile, ln, col, rule, sev, msg))
                    }
                    continue
                }
            }
            val mv = viteLocRegex.find(line)
            if (mv != null) {
                val file = mv.groupValues[1].substringAfter("adam-app/")
                val ln = mv.groupValues[2].toIntOrNull() ?: 0
                val col = mv.groupValues[3].toIntOrNull() ?: 0
                val prevMsg = lines.getOrNull(idx - 1)?.trim()?.takeIf { it.isNotBlank() } ?: "Build syntax error"
                val key = "$file:$ln:$col:VITE:$prevMsg"
                if (seen.add(key)) {
                    results.add(CompilerDiagnostic(file, ln, col, "BUILD", "error", prevMsg))
                }
            }
        }
        return results.take(40)
    }

    fun findFileDependents(
        files: Map<String, WorkspaceFile>,
        changedPaths: Collection<String>,
    ): Map<String, List<String>> {
        if (files.isEmpty() || changedPaths.isEmpty()) return emptyMap()
        val changedSet = changedPaths
            .map { WorkspaceEngine.normalizeWorkspacePath(it) }
            .filter { it.isNotBlank() }
            .toSet()
        if (changedSet.isEmpty()) return emptyMap()

        val allKeys = files.keys
        val tsAliases = extractTsConfigPathAliases(files)
        val reverseEdges = linkedMapOf<String, MutableList<String>>()
        for ((consumerPath, file) in files) {
            if (!Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(consumerPath)) {
                continue
            }
            val commentFree = stripCodeCommentsPreservingLines(file.content)
            importSpecifierRegex.findAll(commentFree).forEach { m ->
                val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                if (isLocalOrAliasedImportSpecifier(spec, tsAliases) || tsAliases.baseUrl != null) {
                    val resolved = resolveWorkspaceImportPath(consumerPath, spec, allKeys, tsAliases)
                    if (resolved != null && resolved in changedSet && resolved != consumerPath) {
                        reverseEdges.getOrPut(resolved) { mutableListOf() }.add(consumerPath)
                    }
                }
            }
        }
        return reverseEdges.mapValues { (_, list) -> list.distinct().sorted().take(24) }
    }

    fun findDependentUsageLines(
        files: Map<String, WorkspaceFile>,
        changedPaths: Collection<String>,
    ): List<String> {
        val depMap = findFileDependents(files, changedPaths)
        if (depMap.isEmpty()) return emptyList()
        val results = linkedSetOf<String>()
        for ((targetPath, consumers) in depMap) {
            val exportedSyms = files[targetPath]?.content?.let { extractSymbolSpans(targetPath, it) }
                ?.map { it.name }
                ?.filter { it.length >= 4 }
                ?.take(8)
                .orEmpty()
            val fileStem = targetPath.substringAfterLast('/').substringBeforeLast('.')
            for (consumer in consumers.take(8)) {
                val cLines = files[consumer]?.content?.split('\n') ?: continue
                val matchedLines = mutableListOf<Int>()
                cLines.forEachIndexed { idx, ln ->
                    if (matchedLines.size < 4 && (
                            (fileStem.length >= 3 && ln.contains(fileStem)) ||
                                exportedSyms.any { sym -> ln.contains(sym) }
                            )
                    ) {
                        matchedLines.add(idx + 1)
                    }
                }
                val lineLabel = if (matchedLines.isNotEmpty()) {
                    " (${matchedLines.joinToString(",") { "L$it" }})"
                } else {
                    ""
                }
                results.add("$consumer$lineLabel <- $targetPath")
            }
        }
        return results.take(20)
    }

    fun deriveDiffAwareQaTargets(
        touchedPaths: Collection<String>,
        files: Map<String, WorkspaceFile>,
    ): List<String> {
        if (touchedPaths.isEmpty()) return emptyList()
        val targets = linkedSetOf<String>()
        val dependents = findFileDependents(files, touchedPaths).values.flatten()
        val allRelevant = (touchedPaths + dependents).distinct()
        for (p in allRelevant) {
            val low = p.lowercase()
            when {
                low.contains("/pages/") || low.contains("/views/") || low.contains("app/") -> {
                    val seg = p.substringAfterLast('/').substringBeforeLast('.')
                        .removeSuffix("Page").removeSuffix("View")
                    if (seg.equals("App", ignoreCase = true) || seg.equals("page", ignoreCase = true) || seg.equals("index", ignoreCase = true)) {
                        targets.add("route:/")
                    } else if (seg.length >= 2) {
                        targets.add("route:/${seg.lowercase()}")
                    }
                }
                Regex("""\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(p) -> {
                    val comp = p.substringAfterLast('/').substringBeforeLast('.')
                    if (comp.length >= 3 && comp !in setOf("App", "main", "index")) {
                        targets.add("component:$comp")
                    }
                }
            }
        }
        return targets.take(8)
    }

    private val inlineTodoRegex = Regex("""(?:^|[\s;{])(?://|/\*)\s*(?:TODO|FIXME)\b|\.\.\.\s*rest of code""", RegexOption.IGNORE_CASE)
    private val inlineSecretRegex = Regex("""(["'`])(?:AIza[0-9A-Za-z_-]{30,}|ghp_[0-9A-Za-z]{24,}|github_pat_[0-9A-Za-z_]{20,}|AKIA[0-9A-Z]{16}|sk-(?:proj-|live-)?[0-9A-Za-z_-]{20,}|(?:sk|rk)_live_[0-9A-Za-z_-]{20,})\1""")

    fun checkSingleFileInlineSanity(path: String, content: String): List<String> {
        val norm = WorkspaceEngine.normalizeWorkspacePath(path)
        val issues = mutableListOf<String>()
        val isMemoryOrDoc = norm.startsWith(".adam/") || norm.endsWith(".md", ignoreCase = true) || norm == ".cursorrules"
        if (!isMemoryOrDoc && inlineTodoRegex.containsMatchIn(content)) {
            issues.add("$norm mengandung placeholder TODO/FIXME atau kode disingkat.")
        }
        if (inlineSecretRegex.containsMatchIn(content)) {
            issues.add("$norm mengandung literal API key/token sensitif ter-hardcode.")
        }
        if (norm.endsWith(".json", ignoreCase = true)) {
            runCatching {
                val elem = Json.parseToJsonElement(content)
                if (elem !is JsonObject && elem !is JsonArray) {
                    issues.add("$norm memiliki struktur JSON tidak valid.")
                }
            }.onFailure {
                issues.add("$norm memiliki sintaks JSON tidak valid: ${it.message?.take(80) ?: "parse error"}")
            }
        }
        if (Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(norm)) {
            if (hasUnbalancedBraces(content)) {
                issues.add("$norm memiliki kurung kurawal `{ }` tidak seimbang — kemungkinan kode terpotong.")
            }
        }
        return issues
    }

    private val imgTagRegex = Regex("""<img\b([^>]*?)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val imgAltAttrRegex = Regex("""\balt\s*=""", RegexOption.IGNORE_CASE)
    private val imgSrcAttrRegex = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val imgSizeHintRegex = Regex("""\b(?:width|height)\s*=|\baspect-|\b[wh]-\d|\b[wh]-\[""", RegexOption.IGNORE_CASE)
    private val userGradientNegationRegex = Regex(
        """\b(?:tanpa|no|not|avoid|hindari|jangan(?:\s+(?:pakai|gunakan|buat|ada))?|hilangkan|hapus|anti|zero|bukan|dilarang)\s+(?:warna\s+)?(?:gradien|gradasi|gradients?)\b|\bsolid[- ]only\b""",
        RegexOption.IGNORE_CASE,
    )
    private val userGradientRequestRegex = Regex(
        """\b(gradien|gradasi|gradients?|linear-gradient|radial-gradient|conic-gradient|mesh\s*gradient|rainbow)\b""",
        RegexOption.IGNORE_CASE,
    )
    internal val uiGradientUsageRegex = Regex(
        """(?:(?:repeating-)?(?:linear|radial|conic)-gradient\s*\(|\bbg-(?:gradient|linear|radial|conic)-[a-z0-9\[\]/_-]+|<linearGradient\b|<radialGradient\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val tailwindViaGradientRegex = Regex(
        """\bbg-(?:gradient|linear|radial|conic)-[^\n"']*\bvia-(?:[a-z]+(?:-\d+)?|\[[^\]]+\])""",
        RegexOption.IGNORE_CASE,
    )
    private val cssGradientStartRegex = Regex(
        """(?:repeating-)?(?:linear|radial|conic)-gradient\s*\(""",
        RegexOption.IGNORE_CASE,
    )
    private val keyframeStartRegex = Regex("""@keyframes\s+[^{]+\{""", RegexOption.IGNORE_CASE)
    private val layoutKeyframePropRegex = Regex(
        """(?:^|[;\s{])(?:width|height|top|left|right|bottom|margin(?:-[a-z]+)?|padding(?:-[a-z]+)?)\s*:""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )
    private val svgGradientBlockRegex = Regex(
        """<(?:linear|radial)Gradient\b[\s\S]*?</(?:linear|radial)Gradient>""",
        RegexOption.IGNORE_CASE,
    )

    internal fun hasLayoutKeyframeInCss(cssCorpus: String): Boolean {
        if (!cssCorpus.contains("@keyframes", ignoreCase = true)) return false
        val len = cssCorpus.length
        for (m in keyframeStartRegex.findAll(cssCorpus)) {
            var depth = 1
            var i = m.range.last + 1
            val blockStart = i
            while (i < len && depth > 0) {
                when (cssCorpus[i]) {
                    '{' -> depth++
                    '}' -> depth--
                }
                i++
            }
            val blockEnd = if (depth == 0) i - 1 else len
            if (blockEnd > blockStart && layoutKeyframePropRegex.containsMatchIn(cssCorpus.substring(blockStart, blockEnd))) {
                return true
            }
        }
        return false
    }

    fun isGradientForbiddenByUser(prompt: String): Boolean {
        if (prompt.isBlank()) return false
        return userGradientNegationRegex.containsMatchIn(prompt)
    }

    fun isGradientRequestedByUser(prompt: String): Boolean {
        if (prompt.isBlank()) return false
        val stripped = userGradientNegationRegex.replace(prompt, " ")
        return userGradientRequestRegex.containsMatchIn(stripped)
    }

    private fun isAchromaticCssStop(stopRaw: String): Boolean {
        val s = stopRaw.trim().lowercase()
        if (s.startsWith("transparent") || s.startsWith("black") || s.startsWith("white")) return true
        val rgbMatch = Regex("""^rgba?\(\s*(\d+(?:\.\d+)?)\s*[,\s]\s*(\d+(?:\.\d+)?)\s*[,\s]\s*(\d+(?:\.\d+)?)""").find(s)
        if (rgbMatch != null) {
            val r = rgbMatch.groupValues[1].toDoubleOrNull() ?: return false
            val g = rgbMatch.groupValues[2].toDoubleOrNull() ?: return false
            val b = rgbMatch.groupValues[3].toDoubleOrNull() ?: return false
            return (maxOf(r, g, b) - minOf(r, g, b)) <= 18.0
        }
        val hexMatch = Regex("""^#([0-9a-f]{3,8})\b""").find(s)
        if (hexMatch != null) {
            val h = hexMatch.groupValues[1]
            val (r, g, b) = when (h.length) {
                3, 4 -> Triple(
                    h.substring(0, 1).repeat(2).toInt(16),
                    h.substring(1, 2).repeat(2).toInt(16),
                    h.substring(2, 3).repeat(2).toInt(16),
                )
                6, 8 -> Triple(
                    h.substring(0, 2).toInt(16),
                    h.substring(2, 4).toInt(16),
                    h.substring(4, 6).toInt(16),
                )
                else -> return false
            }
            return (maxOf(r, g, b) - minOf(r, g, b)) <= 18
        }
        return false
    }

    private fun isNeutralTailwindViaScrim(snippet: String): Boolean {
        val viaMatch = Regex("""\bvia-(transparent|black|white|(?:slate|gray|zinc|neutral|stone)-\d+)(/\d+)?\b""", RegexOption.IGNORE_CASE).find(snippet)
            ?: return false
        val token = viaMatch.groupValues[1].lowercase()
        if (token in setOf("transparent", "black", "white")) return true
        return viaMatch.groupValues[2].isNotEmpty() || snippet.contains("transparent", ignoreCase = true)
    }

    internal fun countGarishMultiStopGradients(content: String): Int {
        var count = tailwindViaGradientRegex.findAll(content).count { match ->
            val end = minOf(content.length, match.range.last + 40)
            val window = content.substring(match.range.first, end)
            !isNeutralTailwindViaScrim(window)
        }
        var searchFrom = 0
        val contentLen = content.length
        while (searchFrom < contentLen) {
            val startMatch = cssGradientStartRegex.find(content, searchFrom) ?: break
            val openParenEnd = startMatch.range.last + 1
            var depth = 1
            var i = openParenEnd
            val args = mutableListOf<String>()
            val cur = StringBuilder()
            while (i < contentLen && depth > 0) {
                val ch = content[i]
                when (ch) {
                    '(' -> {
                        depth++
                        cur.append(ch)
                    }
                    ')' -> {
                        depth--
                        if (depth > 0) cur.append(ch)
                    }
                    ',' -> {
                        if (depth == 1) {
                            args.add(cur.toString().trim())
                            cur.clear()
                        } else {
                            cur.append(ch)
                        }
                    }
                    else -> cur.append(ch)
                }
                i++
            }
            if (depth == 0) {
                if (cur.isNotBlank()) args.add(cur.toString().trim())
                val firstLower = args.firstOrNull()?.lowercase().orEmpty()
                val hasDirectionArg = firstLower.startsWith("to ") ||
                    firstLower.startsWith("in ") ||
                    firstLower.endsWith("deg") ||
                    firstLower.endsWith("rad") ||
                    firstLower.endsWith("turn") ||
                    firstLower.startsWith("at ") ||
                    firstLower.startsWith("circle") ||
                    firstLower.startsWith("ellipse") ||
                    firstLower.startsWith("from ")
                val stops = if (hasDirectionArg) args.drop(1) else args
                if (stops.size >= 3 && !stops.all { isAchromaticCssStop(it) }) count += 1
            }
            searchFrom = maxOf(openParenEnd, i)
        }
        svgGradientBlockRegex.findAll(content).forEach { m ->
            val stopCount = Regex("""<stop\b""", RegexOption.IGNORE_CASE).findAll(m.value).count()
            if (stopCount >= 3) count += 1
        }
        return count
    }

    internal fun countColoredGradients(content: String): Int {
        var count = Regex(
            """\bbg-(?:gradient|linear|radial|conic)-[a-z0-9\[\]/_-]+""",
            RegexOption.IGNORE_CASE,
        ).findAll(content).count()
        var searchFrom = 0
        val contentLen = content.length
        while (searchFrom < contentLen) {
            val startMatch = cssGradientStartRegex.find(content, searchFrom) ?: break
            val openParenEnd = startMatch.range.last + 1
            var depth = 1
            var i = openParenEnd
            val args = mutableListOf<String>()
            val cur = StringBuilder()
            while (i < contentLen && depth > 0) {
                val ch = content[i]
                when (ch) {
                    '(' -> {
                        depth++
                        cur.append(ch)
                    }
                    ')' -> {
                        depth--
                        if (depth > 0) cur.append(ch)
                    }
                    ',' -> {
                        if (depth == 1) {
                            args.add(cur.toString().trim())
                            cur.clear()
                        } else {
                            cur.append(ch)
                        }
                    }
                    else -> cur.append(ch)
                }
                i++
            }
            if (depth == 0) {
                if (cur.isNotBlank()) args.add(cur.toString().trim())
                val firstLower = args.firstOrNull()?.lowercase().orEmpty()
                val hasDirectionArg = firstLower.startsWith("to ") ||
                    firstLower.startsWith("in ") ||
                    firstLower.endsWith("deg") ||
                    firstLower.endsWith("rad") ||
                    firstLower.endsWith("turn") ||
                    firstLower.startsWith("at ") ||
                    firstLower.startsWith("circle") ||
                    firstLower.startsWith("ellipse") ||
                    firstLower.startsWith("from ")
                val stops = if (hasDirectionArg) args.drop(1) else args
                if (stops.isNotEmpty() && !stops.all { isAchromaticCssStop(it) }) count += 1
            }
            searchFrom = maxOf(openParenEnd, i)
        }
        svgGradientBlockRegex.findAll(content).forEach { _ ->
            count += 1
        }
        return count
    }

    fun verifyWorkspaceProject(
        files: Map<String, WorkspaceFile>,
        extraKnownPaths: Collection<String> = emptyList(),
        allowGradients: Boolean = true,
        forbidGradients: Boolean = false,
        strictSolidRemotion: Boolean = false,
    ): Pair<Boolean, Map<String, Any>> {
        val paths = files.keys.toList()
        val issues = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (paths.isEmpty()) {
            issues.add("Workspace masih kosong (belum ada file).")
            return false to mapOf(
                "ok" to false,
                "fileCount" to 0,
                "entryPath" to "",
                "issues" to issues,
                "warnings" to warnings,
            )
        }

        val entry = WorkspaceEngine.pickEntryPath(files)
        if (entry.isBlank()) {
            issues.add("Entry file tidak ditemukan.")
        }

        val todoRegex = Regex("""(?:^|[\s;{])(?://|/\*)\s*(?:TODO|FIXME)\b|\.\.\.\s*rest of code""", RegexOption.IGNORE_CASE)
        val secretLiteralRegex = Regex("""(["'`])(?:${SECRET_TOKEN_PATTERN})\1""")
        val emptyOnClickRegex = Regex("""onClick\s*=\s*\{\s*\(\s*\)\s*=>\s*\{\s*\}\s*\}""")
        val deadHrefRegex = Regex("""href\s*=\s*["']#["']""")
        val declaredPkgDeps = mutableSetOf<String>()
        files.entries
            .filter { (p, _) -> p == "package.json" || (p.endsWith("/package.json") && p.count { it == '/' } == 1) }
            .forEach { (pkgPath, pkgFile) ->
                runCatching {
                    val pkgJson = Json.parseToJsonElement(pkgFile.content).jsonObject
                    listOf("dependencies", "devDependencies", "peerDependencies").forEach { key ->
                        (pkgJson[key] as? JsonObject)?.keys?.forEach { dep -> declaredPkgDeps.add(dep) }
                    }
                }.onFailure {
                    issues.add("$pkgPath bukan JSON valid: ${it.message}")
                }
            }

        val isRemotionProject = com.adamstudio.workspace.data.remote.hasRemotionProjectManifest(
            files = files,
            vmFileTree = extraKnownPaths.toList(),
        )

        // SEO & HTML head hygiene check (skip for Remotion internal player studio shell)
        if (!isRemotionProject) {
            files["index.html"]?.content?.let { htmlContent ->
                val isFullHtmlDoc = Regex("""<(?:!doctype|html|head)\b""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)
                if (isFullHtmlDoc) {
                    if (!Regex("""<html\b[^>]*\blang\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)) {
                        warnings.add("index.html belum menyertakan atribut `lang` pada `<html>` (penting untuk SEO & screen reader).")
                    }
                    if (!Regex("""<meta\b[^>]*\bname\s*=\s*["']description["']""", RegexOption.IGNORE_CASE).containsMatchIn(htmlContent)) {
                        warnings.add("index.html belum memiliki `<meta name=\"description\">` untuk SEO.")
                    }
                    val titleMatch = Regex("""<title>([^<]*)</title>""", RegexOption.IGNORE_CASE).find(htmlContent)
                    val titleText = titleMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    if (titleText.isBlank() || titleText.lowercase() in setOf("vite app", "react app", "document", "vite + react + ts")) {
                        warnings.add("index.html masih memakai `<title>` generik — sesuaikan dengan nama brand/website.")
                    }
                }
            }
        }

        val fileKeys = (files.keys + extraKnownPaths)
            .map { WorkspaceEngine.normalizeWorkspacePath(it) }
            .filter { it.isNotBlank() }
            .toSet()
        val tsAliases = extractTsConfigPathAliases(files)
        val codeExtRegex = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE)
        val uiCodeCount = paths.count { Regex("""^src/.*\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        for ((path, file) in files) {
            if (isBinaryDataUriAsset(path, file.content)) continue
            val isMemoryOrDoc = path.startsWith(".adam/") || path.endsWith(".md", ignoreCase = true) || path == ".cursorrules"
            val textWithoutDataUri = if (file.content.contains("data:image/", ignoreCase = true) || file.content.contains("data:audio/", ignoreCase = true)) {
                binaryDataUriLineRegex.replace(file.content, "data:media/binary-omitted")
            } else {
                file.content
            }
            if (!isMemoryOrDoc && todoRegex.containsMatchIn(textWithoutDataUri)) {
                issues.add("$path mengandung placeholder TODO/FIXME atau kode disingkat.")
            }
            if (secretLiteralRegex.containsMatchIn(textWithoutDataUri)) {
                issues.add("$path mengandung literal API key/token sensitif yang ter-hardcode. Pindahkan ke environment variable (`process.env`).")
            }
            if (path.endsWith(".json", ignoreCase = true) && path != "package.json") {
                val isJsoncConfig = path.substringAfterLast('/') in setOf("tsconfig.json", "tsconfig.app.json", "tsconfig.node.json", "jsconfig.json")
                runCatching {
                    val parsedJsonText = if (isJsoncConfig) {
                        stripJsonTrailingCommas(stripCodeCommentsPreservingLines(file.content, isPython = false))
                    } else {
                        file.content
                    }
                    val elem = Json.parseToJsonElement(parsedJsonText)
                    if (elem !is JsonObject && elem !is JsonArray) {
                        issues.add("$path memiliki struktur JSON tidak valid.")
                    }
                }.onFailure {
                    issues.add("$path memiliki sintaks JSON tidak valid.")
                }
            }
            if (path.endsWith(".html", ignoreCase = true) || Regex("""\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
                var missingAltCount = 0
                var unsizedImgCount = 0
                var uncroppedImgCount = 0
                val missingAssetRefs = linkedSetOf<String>()
                imgTagRegex.findAll(file.content).forEach { m ->
                    val attrs = m.groupValues[1]
                    if (!imgAltAttrRegex.containsMatchIn(attrs)) missingAltCount += 1
                    val hasSizeHint = imgSizeHintRegex.containsMatchIn(attrs)
                    if (!hasSizeHint) {
                        unsizedImgCount += 1
                    } else if (!Regex("""\b(?:object-cover|object-contain|object-scale-down|object-fit)\b""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)) {
                        uncroppedImgCount += 1
                    }
                    val rawSrc = imgSrcAttrRegex.find(attrs)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    if (rawSrc.isNotBlank() &&
                        !rawSrc.startsWith("http://", ignoreCase = true) &&
                        !rawSrc.startsWith("https://", ignoreCase = true) &&
                        !rawSrc.startsWith("data:", ignoreCase = true) &&
                        !rawSrc.startsWith("blob:", ignoreCase = true) &&
                        !rawSrc.contains("\${") &&
                        !rawSrc.startsWith("{")
                    ) {
                        val cleanRef = rawSrc.substringBefore('?').substringBefore('#').trim().trimStart('/')
                        if (cleanRef.startsWith("assets/", ignoreCase = true) ||
                            cleanRef.startsWith("images/", ignoreCase = true) ||
                            cleanRef.startsWith("media/", ignoreCase = true) ||
                            cleanRef.startsWith("public/assets/", ignoreCase = true)
                        ) {
                            val normDirect = WorkspaceEngine.normalizeWorkspacePath(cleanRef)
                            val normPublic = WorkspaceEngine.normalizeWorkspacePath(
                                if (cleanRef.startsWith("public/", ignoreCase = true)) cleanRef else "public/$cleanRef",
                            )
                            if (normDirect !in fileKeys && normPublic !in fileKeys) {
                                missingAssetRefs.add("$rawSrc -> $normPublic")
                            }
                        }
                    }
                }
                if (missingAltCount > 0) {
                    warnings.add("$path memiliki $missingAltCount tag `<img>` tanpa atribut `alt` (aksesibilitas).")
                }
                if (unsizedImgCount > 0) {
                    warnings.add("$path memiliki $unsizedImgCount `<img>` tanpa ukuran/rasio aspek (`width`/`height` atau `aspect-*`) — berisiko CLS.")
                }
                if (uncroppedImgCount > 0) {
                    warnings.add("$path memiliki $uncroppedImgCount `<img>` berukuran tetap tanpa `object-cover`/`object-contain` — berisiko distorsi rasio aspek.")
                }
                if (missingAssetRefs.isNotEmpty()) {
                    warnings.add(
                        "$path merujuk `<img src>` ke aset lokal yang belum ada di workspace (${missingAssetRefs.joinToString(", ")}) — pastikan path sesuai output `generate_web_asset` (mis. `.webp`).",
                    )
                }
            }
            if (codeExtRegex.containsMatchIn(path)) {
                val commentFreeCode = stripCodeCommentsPreservingLines(file.content)
                if (hasUnbalancedBraces(file.content)) {
                    issues.add("$path kemungkinan memiliki kurung kurawal `{ }` tidak seimbang / kode terpotong.")
                }

                if (Regex("""\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
                    val lineCount = file.content.count { it == '\n' } + 1
                    if (lineCount > 550 && uiCodeCount <= 2) {
                        warnings.add("$path terlalu panjang ($lineCount baris) dan menumpuk dalam sedikit file — pertimbangkan memecahnya ke `src/components/` & `src/hooks/`.")
                    }
                    val emptyClickCount = emptyOnClickRegex.findAll(commentFreeCode).count()
                    if (emptyClickCount >= 2) {
                        warnings.add("$path memiliki $emptyClickCount handler `onClick={() => {}}` kosong — pastikan semua tombol interaktif berfungsi nyata.")
                    }
                    val deadHrefCount = deadHrefRegex.findAll(commentFreeCode).count()
                    if (deadHrefCount >= 2) {
                        warnings.add("$path memiliki $deadHrefCount tautan placeholder `href=\"#\"` — arahkan ke route/section nyata atau aksi state.")
                    }
                    val isTestUiFile = Regex("""(\.test\.|\.spec\.|/__tests__/)""", RegexOption.IGNORE_CASE).containsMatchIn(path)
                    if (!isTestUiFile) {
                        val rawSelectCount = Regex("""<select\b""", RegexOption.IGNORE_CASE).findAll(commentFreeCode).count()
                        val hasCustomListbox = Regex("""role\s*=\s*["']listbox["']|aria-haspopup\s*=\s*["']listbox["']""", RegexOption.IGNORE_CASE).containsMatchIn(commentFreeCode)
                        if (rawSelectCount > 0 && !hasCustomListbox) {
                            warnings.add("$path memakai tag `<select>` HTML native ($rawSelectCount×) — ganti ke komponen popover/listbox kustom (`role=\"listbox\"`, keyboard Arrow/Escape) agar UI modern dan tidak kaku.")
                        }
                    }
                }

                val isToolingConfigFile = Regex(
                    """^(?:vite|vitest|tailwind|postcss|next|eslint)\.config\.(?:ts|js|mts|cts|mjs|cjs)$""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(path)
                importSpecifierRegex.findAll(commentFreeCode).forEach { m ->
                    val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                    if (spec.isBlank()) return@forEach
                    if (isLocalOrAliasedImportSpecifier(spec, tsAliases)) {
                        val resolved = resolveWorkspaceImportPath(path, spec, fileKeys, tsAliases)
                        if (resolved == null) {
                            issues.add("$path mengimpor modul lokal '$spec' yang tidak ada di workspace.")
                        }
                    } else if (!isToolingConfigFile && !spec.startsWith("http://") && !spec.startsWith("https://") && !spec.startsWith("node:")) {
                        val baseUrlResolved = if (tsAliases.baseUrl != null) {
                            resolveWorkspaceImportPath(path, spec, fileKeys, tsAliases)
                        } else {
                            null
                        }
                        if (baseUrlResolved == null) {
                            val pkg = extractPackageName(spec)
                            if (pkg !in nodeBuiltinModules && declaredPkgDeps.isNotEmpty() && pkg !in declaredPkgDeps) {
                                warnings.add("$path mengimpor '$pkg' yang belum tercantum di package.json — pastikan sudah di-install.")
                            }
                        }
                    }
                }
            }
        }

        // Check custom scrollbar, non-GPU keyframes, and sticky vs overflow-x-hidden in CSS & UI files
        val uiAndCssCorpus = files.entries
            .filter { (p, _) -> p.endsWith(".tsx", true) || p.endsWith(".jsx", true) || p.endsWith(".html", true) || p.endsWith(".css", true) || p.endsWith(".scss", true) }
            .joinToString("\n") { it.value.content }
        if (Regex("""\bsticky\b|position\s*:\s*sticky\b""", RegexOption.IGNORE_CASE).containsMatchIn(uiAndCssCorpus) &&
            Regex("""\boverflow-x-hidden\b|overflow-x\s*:\s*hidden\b""", RegexOption.IGNORE_CASE).containsMatchIn(uiAndCssCorpus)
        ) {
            warnings.add("Terdeteksi `overflow-x-hidden` bersama elemen `sticky` — gunakan `overflow-x-clip` (`overflow-x: clip`) agar `position: sticky` tetap bekerja normal.")
        }

        val cssEntries = files.entries.filter { (p, _) -> p.endsWith(".css", true) || p.endsWith(".scss", true) }
        if (cssEntries.isNotEmpty() && uiCodeCount > 0 && !isRemotionProject) {
            val cssCorpus = cssEntries.joinToString("\n") { it.value.content }
            val hasCustomScrollbarCss = cssCorpus.contains("scrollbar-width", ignoreCase = true) ||
                cssCorpus.contains("-webkit-scrollbar", ignoreCase = true)
            if (!hasCustomScrollbarCss) {
                warnings.add("Stylesheet proyek belum mendefinisikan custom thin scrollbar (`scrollbar-width: thin` / `::-webkit-scrollbar`) — pastikan panel scroll tidak memakai scrollbar OS default.")
            }
            if (hasLayoutKeyframeInCss(cssCorpus)) {
                warnings.add("Terdeteksi `@keyframes` menganimasikan properti layout (`width`/`height`/`top`/`left`/`margin`) — ubah ke `transform` & `opacity` agar animasi 60fps bebas jank.")
            }
        }

        if (isRemotionProject) {
            val remotionCodeFiles = files.entries.filter { (p, _) ->
                Regex("""^src/.*\.(?:tsx?|jsx?)$""", RegexOption.IGNORE_CASE).containsMatchIn(p)
            }
            val remotionCorpus = remotionCodeFiles.joinToString("\n") { it.value.content }
            if (!remotionCorpus.contains("registerRoot")) {
                issues.add("Proyek Remotion belum memanggil `registerRoot(...)` di entry file (misalnya `src/remotion/index.ts`).")
            }
            if (!Regex("""<Composition\b|\bComposition\s*\(""").containsMatchIn(remotionCorpus)) {
                issues.add("Proyek Remotion belum mendeklarasikan `<Composition ... />` di `src/remotion/Root.tsx`.")
            }
            val staticFileCallRegex = Regex("""staticFile\s*\(\s*["']([^"']+)["']\s*\)""")
            remotionCodeFiles.forEach { (remPath, remFile) ->
                staticFileCallRegex.findAll(remFile.content).forEach { m ->
                    val rawRef = m.groupValues[1].trim().trimStart('/')
                    if (rawRef.isBlank() || rawRef.startsWith("http://") || rawRef.startsWith("https://") || rawRef.startsWith("data:")) {
                        return@forEach
                    }
                    val normalizedPublic = WorkspaceEngine.normalizeWorkspacePath("public/$rawRef")
                    val normalizedDirect = WorkspaceEngine.normalizeWorkspacePath(rawRef)
                    if (normalizedPublic !in fileKeys && normalizedDirect !in fileKeys) {
                        issues.add("$remPath memanggil staticFile('$rawRef'), tetapi aset 'public/$rawRef' belum ada di workspace.")
                    }
                }
            }
        }
        val nonTestUiFiles = files.entries.filter { (p, _) ->
            (p.endsWith(".css", true) || p.endsWith(".scss", true) || p.endsWith(".html", true) ||
                p.endsWith(".tsx", true) || p.endsWith(".jsx", true)) &&
                !Regex("""(\.test\.|\.spec\.|/__tests__/)""", RegexOption.IGNORE_CASE).containsMatchIn(p)
        }
        if (forbidGradients || !allowGradients) {
            for ((uiPath, uiFile) in nonTestUiFiles) {
                val gradientHits = uiGradientUsageRegex.findAll(uiFile.content).count()
                if (gradientHits > 0) {
                    warnings.add("$uiPath menggunakan warna gradasi/gradient ($gradientHits×) — ganti seluruhnya ke warna solid modern yang bersih sesuai arahan user.")
                }
            }
        } else {
            for ((uiPath, uiFile) in nonTestUiFiles) {
                if (strictSolidRemotion && uiPath.startsWith("src/remotion/")) {
                    val coloredHits = countColoredGradients(uiFile.content)
                    if (coloredHits > 0) {
                        warnings.add("$uiPath memakai gradasi berwarna ($coloredHits×) — Mode Reanimate default solid-first (tanpa gradasi kecuali diminta eksplisit oleh user, dan maksimal 2 warna sekeluarga bila diminta).")
                    }
                } else {
                    val garishHits = countGarishMultiStopGradients(uiFile.content)
                    if (garishHits > 0) {
                        warnings.add("$uiPath memakai gradasi norak/multi-stop (>=3 warna, $garishHits×) — batasi maksimal 2 warna harmonis antara light & dark mode.")
                    }
                }
            }
        }

        // Verify React root component exports
        val reactEntry = listOf("src/App.tsx", "src/App.jsx", "App.tsx", "App.jsx")
            .firstOrNull { files.containsKey(it) }
        if (reactEntry != null) {
            val content = files[reactEntry]?.content.orEmpty()
            val hasExport = Regex("""export\s+default\b|export\s+(?:function|const|class)\s+App\b""").containsMatchIn(content)
            if (!hasExport) {
                issues.add("$reactEntry belum mengekspor komponen App (`export default` atau `export function App`).")
            }
        }

        return (issues.isEmpty()) to mapOf(
            "ok" to issues.isEmpty(),
            "fileCount" to paths.size,
            "entryPath" to entry,
            "issues" to issues,
            "warnings" to warnings,
        )
    }
}
