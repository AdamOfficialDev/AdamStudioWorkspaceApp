package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.WorkspaceFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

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

    fun extractSymbolSpans(path: String, content: String): List<CodeSymbolSpan> {
        if (content.isBlank()) return emptyList()
        val lines = content.split('\n')
        val ext = path.substringAfterLast('.', "").lowercase()
        val isPython = ext == "py"
        val isMarkdown = ext == "md" || ext == "mdx"
        val spans = mutableListOf<CodeSymbolSpan>()

        fun leadingIndent(s: String): Int = s.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) s.length else it }

        fun findBraceBlockEnd(startIdx: Int): Int {
            var depth = 0
            var seenOpen = false
            val limit = minOf(lines.size - 1, startIdx + 600)
            for (j in startIdx..limit) {
                val ln = lines[j]
                var inStr: Char? = null
                var esc = false
                for (ch in ln) {
                    if (esc) {
                        esc = false
                        continue
                    }
                    if (ch == '\\' && inStr != null) {
                        esc = true
                        continue
                    }
                    if (inStr != null) {
                        if (ch == inStr) inStr = null
                        continue
                    }
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        inStr = ch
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
                }
                if (!seenOpen && j > startIdx + 2) break
            }
            return startIdx + 1
        }

        fun findPythonBlockEnd(startIdx: Int, baseIndent: Int): Int {
            var lastBody = startIdx + 1
            val limit = minOf(lines.size - 1, startIdx + 600)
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
        lines.forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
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
                        // Skip trivial local const/let/var deeply indented inside functions unless uppercase/hook/component
                        val isLocalVar = kw in setOf("const", "let", "var") && indent >= 4 &&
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
        return spans.take(350)
    }

    fun extractFileOutline(content: String, query: String = ""): List<String> {
        val q = query.trim().lowercase()
        val spans = extractSymbolSpans("", content)
        return spans.mapNotNull { sp ->
            val rangeLabel = if (sp.endLine > sp.startLine) "L${sp.startLine}-L${sp.endLine}" else "L${sp.startLine}"
            val label = "$rangeLabel: ${sp.signature}"
            if (q.isEmpty() || label.lowercase().contains(q) || sp.name.lowercase().contains(q)) label else null
        }.take(180)
    }

    fun formatLineNumberedSlice(
        content: String,
        startLine: Int? = null,
        endLine: Int? = null,
        maxChars: Int = 28_000,
        maxDefaultLines: Int = 260,
    ): LineReadSlice {
        val lines = content.split('\n')
        val total = lines.size
        val hasExplicitRange = startLine != null || endLine != null
        val s = if (startLine != null) (startLine - 1).coerceIn(0, maxOf(0, total - 1)) else 0
        val defaultEnd = if (!hasExplicitRange && total > maxDefaultLines) maxDefaultLines else total
        val e = if (endLine != null) endLine.coerceIn(s, total) else defaultEnd
        val width = total.toString().length.coerceAtLeast(3)

        val sb = StringBuilder()
        var actualEnd = s
        var truncated = !hasExplicitRange && total > maxDefaultLines
        for (i in s until e) {
            val formatted = "${(i + 1).toString().padStart(width, ' ')}| ${lines[i]}"
            if (sb.length + formatted.length + 1 > maxChars && sb.isNotEmpty()) {
                truncated = true
                break
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(formatted)
            actualEnd = i + 1
        }
        val outlineMap = if ((truncated || total > maxDefaultLines) && !hasExplicitRange) {
            extractFileOutline(content).take(90)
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

    fun locateInFiles(
        query: String,
        files: Map<String, String>,
        treePaths: List<String> = emptyList(),
        dir: String = "",
        kind: String = "all",
        isRegex: Boolean = false,
        maxHits: Int = 24,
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
                val lines = content.split('\n')
                val fileSpans = spansByPath[path].orEmpty()
                var hitsInThisFile = 0
                lines.forEachIndexed { idx, ln ->
                    if (hitsInThisFile >= 6 || lineHits.size >= maxHits * 2) return@forEachIndexed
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
            }.take(20)
        } else {
            emptyList()
        }

        return CodeLocateReport(
            symbolHits = symbolHits.sortedByDescending { it.first }.map { it.second }.take(maxHits),
            lineHits = lineHits.sortedByDescending { it.score }.take(maxHits),
            fileHits = fileHits,
        )
    }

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
        return candidates.take(4)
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

    private val offlinePreviewSupportedPackages = setOf(
        "react",
        "react-dom",
        "lucide-react",
        "framer-motion",
        "clsx",
        "tailwind-merge",
        "class-variance-authority",
        "tailwindcss",
    )

    internal val nodeBuiltinModules = setOf(
        "fs", "path", "os", "url", "http", "https", "crypto", "stream", "util",
        "events", "buffer", "child_process", "process", "assert", "zlib", "net", "tls",
    )

    internal val importSpecifierRegex = Regex(
        """(?:^|\n)\s*(?:import|export)\s+(?:[^'"]*?\s+from\s+)?['"]([^'"\n]+)['"]|import\(\s*['"]([^'"\n]+)['"]\s*\)|require\(\s*['"]([^'"\n]+)['"]\s*\)""",
    )

    internal fun resolveWorkspaceImportPath(fromPath: String, specifier: String, fileKeys: Set<String>): String? {
        val resolvedBase = if (specifier.startsWith("@/")) {
            "src/" + specifier.removePrefix("@/")
        } else {
            val parts = fromPath.split('/').dropLast(1).toMutableList()
            for (seg in specifier.split('/')) {
                when {
                    seg.isEmpty() || seg == "." -> Unit
                    seg == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts.add(seg)
                }
            }
            parts.joinToString("/")
        }
        val candidates = listOf(
            resolvedBase,
            "$resolvedBase.tsx",
            "$resolvedBase.ts",
            "$resolvedBase.jsx",
            "$resolvedBase.js",
            "$resolvedBase.json",
            "$resolvedBase.css",
            "$resolvedBase/index.tsx",
            "$resolvedBase/index.ts",
            "$resolvedBase/index.jsx",
            "$resolvedBase/index.js",
        )
        return candidates.firstOrNull { it in fileKeys }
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
            if (ch == '/' && regexAllowed && next != '/' && next != '*') {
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
        if (largestJsKb > 800.0) {
            budgetExceeded = true
            warnings.add(
                "Chunk JS utama '$largestJsChunk' sangat besar (${String.format(java.util.Locale.US, "%.1f", largestJsKb)} KB > 800 KB) — pecah dengan React.lazy() / code-splitting agar FCP & LCP cepat.",
            )
        } else if (largestJsKb > 350.0) {
            budgetExceeded = true
            warnings.add(
                "Chunk JS '$largestJsChunk' (${String.format(java.util.Locale.US, "%.1f", largestJsKb)} KB) melebihi target budget 350 KB — pertimbangkan lazy-loading rute/komponen berat.",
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
        val reverseEdges = linkedMapOf<String, MutableList<String>>()
        for ((consumerPath, file) in files) {
            if (!Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(consumerPath)) {
                continue
            }
            importSpecifierRegex.findAll(file.content).forEach { m ->
                val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                if (spec.startsWith(".") || spec.startsWith("@/")) {
                    val resolved = resolveWorkspaceImportPath(consumerPath, spec, allKeys)
                    if (resolved != null && resolved in changedSet && resolved != consumerPath) {
                        reverseEdges.getOrPut(resolved) { mutableListOf() }.add(consumerPath)
                    }
                }
            }
        }
        return reverseEdges.mapValues { (_, list) -> list.distinct().sorted().take(12) }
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
    private val imgSizeHintRegex = Regex("""\b(?:width|height)\s*=|\baspect-|\b[wh]-\d|\b[wh]-\[""", RegexOption.IGNORE_CASE)

    fun verifyWorkspaceProject(
        files: Map<String, WorkspaceFile>,
        daytonaActive: Boolean = false,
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
        val secretLiteralRegex = Regex("""(["'`])(?:AIza[0-9A-Za-z_-]{30,}|ghp_[0-9A-Za-z]{24,}|github_pat_[0-9A-Za-z_]{20,}|AKIA[0-9A-Z]{16}|sk-(?:proj-|live-)?[0-9A-Za-z_-]{20,}|(?:sk|rk)_live_[0-9A-Za-z_-]{20,})\1""")
        val emptyOnClickRegex = Regex("""onClick\s*=\s*\{\s*\(\s*\)\s*=>\s*\{\s*\}\s*\}""")
        val deadHrefRegex = Regex("""href\s*=\s*["']#["']""")
        val declaredPkgDeps = mutableSetOf<String>()
        files["package.json"]?.content?.let { pkgRaw ->
            runCatching {
                val pkgJson = Json.parseToJsonElement(pkgRaw).jsonObject
                listOf("dependencies", "devDependencies", "peerDependencies").forEach { key ->
                    (pkgJson[key] as? JsonObject)?.keys?.forEach { dep -> declaredPkgDeps.add(dep) }
                }
            }.onFailure {
                issues.add("package.json bukan JSON valid: ${it.message}")
            }
        }

        // SEO & HTML head hygiene check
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

        val fileKeys = files.keys
        val codeExtRegex = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE)
        val uiCodeCount = paths.count { Regex("""^src/.*\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        for ((path, file) in files) {
            val isMemoryOrDoc = path.startsWith(".adam/") || path.endsWith(".md", ignoreCase = true) || path == ".cursorrules"
            if (!isMemoryOrDoc && todoRegex.containsMatchIn(file.content)) {
                issues.add("$path mengandung placeholder TODO/FIXME atau kode disingkat.")
            }
            if (secretLiteralRegex.containsMatchIn(file.content)) {
                issues.add("$path mengandung literal API key/token sensitif yang ter-hardcode. Pindahkan ke environment variable (`process.env`).")
            }
            if (path.endsWith(".json", ignoreCase = true) && path != "package.json") {
                runCatching {
                    val elem = Json.parseToJsonElement(file.content)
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
                imgTagRegex.findAll(file.content).forEach { m ->
                    val attrs = m.groupValues[1]
                    if (!imgAltAttrRegex.containsMatchIn(attrs)) missingAltCount += 1
                    if (!imgSizeHintRegex.containsMatchIn(attrs)) unsizedImgCount += 1
                }
                if (missingAltCount > 0) {
                    warnings.add("$path memiliki $missingAltCount tag `<img>` tanpa atribut `alt` (aksesibilitas).")
                }
                if (unsizedImgCount > 0) {
                    warnings.add("$path memiliki $unsizedImgCount `<img>` tanpa ukuran/rasio aspek (`width`/`height` atau `aspect-*`) — berisiko CLS.")
                }
            }
            if (codeExtRegex.containsMatchIn(path)) {
                if (hasUnbalancedBraces(file.content)) {
                    issues.add("$path kemungkinan memiliki kurung kurawal `{ }` tidak seimbang / kode terpotong.")
                }

                if (Regex("""\.(tsx|jsx)$""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
                    val lineCount = file.content.count { it == '\n' } + 1
                    if (lineCount > 550 && uiCodeCount <= 2) {
                        warnings.add("$path terlalu panjang ($lineCount baris) dan menumpuk dalam sedikit file — pertimbangkan memecahnya ke `src/components/` & `src/hooks/`.")
                    }
                    val emptyClickCount = emptyOnClickRegex.findAll(file.content).count()
                    if (emptyClickCount >= 2) {
                        warnings.add("$path memiliki $emptyClickCount handler `onClick={() => {}}` kosong — pastikan semua tombol interaktif berfungsi nyata.")
                    }
                    val deadHrefCount = deadHrefRegex.findAll(file.content).count()
                    if (deadHrefCount >= 2) {
                        warnings.add("$path memiliki $deadHrefCount tautan placeholder `href=\"#\"` — arahkan ke route/section nyata atau aksi state.")
                    }
                }

                importSpecifierRegex.findAll(file.content).forEach { m ->
                    val spec = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }.trim()
                    if (spec.isBlank()) return@forEach
                    if (spec.startsWith(".") || spec.startsWith("@/")) {
                        val resolved = resolveWorkspaceImportPath(path, spec, fileKeys)
                        if (resolved == null) {
                            issues.add("$path mengimpor modul lokal '$spec' yang tidak ada di workspace.")
                        }
                    } else if (!spec.startsWith("http://") && !spec.startsWith("https://") && !spec.startsWith("node:")) {
                        val pkg = extractPackageName(spec)
                        if (pkg !in nodeBuiltinModules) {
                            if (!daytonaActive && pkg !in offlinePreviewSupportedPackages) {
                                issues.add(
                                    "$path mengimpor paket '$pkg' yang tidak didukung oleh Preview WebView Lokal (tanpa Daytona VM). Gunakan paket inti atau aktifkan Daytona VM.",
                                )
                            } else if (daytonaActive && declaredPkgDeps.isNotEmpty() && pkg !in declaredPkgDeps) {
                                warnings.add("$path mengimpor '$pkg' yang belum tercantum di package.json — pastikan sudah di-install.")
                            }
                        }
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
            "daytonaActive" to daytonaActive,
            "issues" to issues,
            "warnings" to warnings,
        )
    }
}
