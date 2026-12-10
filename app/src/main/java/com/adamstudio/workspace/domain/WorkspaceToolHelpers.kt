package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.WorkspaceFile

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
                if (!segment.contains(search)) {
                    return Result.failure(IllegalArgumentException("Teks search tidak ditemukan pada rentang baris $startLine-$endLine."))
                }
                segment.replaceFirst(search, replace)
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
        if (!original.contains(search)) {
            return Result.failure(IllegalArgumentException("Teks target tidak ditemukan di file."))
        }
        return Result.success(original.replaceFirst(search, replace))
    }

    fun verifyWorkspaceProject(files: Map<String, WorkspaceFile>): Pair<Boolean, Map<String, Any>> {
        val paths = files.keys.toList()
        val issues = mutableListOf<String>()
        if (paths.isEmpty()) {
            issues.add("Workspace masih kosong (belum ada file).")
        } else {
            val entry = WorkspaceEngine.pickEntryPath(files)
            if (entry.isBlank()) issues.add("Entry file tidak ditemukan.")
            val todoRegex = Regex("""//\s*TODO|\.\.\.\s*rest of code""", RegexOption.IGNORE_CASE)
            for ((path, file) in files) {
                if (todoRegex.containsMatchIn(file.content)) {
                    issues.add("$path mengandung placeholder TODO/kode disingkat.")
                }
            }
        }
        return (issues.isEmpty()) to mapOf(
            "ok" to issues.isEmpty(),
            "fileCount" to paths.size,
            "entryPath" to WorkspaceEngine.pickEntryPath(files),
            "issues" to issues,
        )
    }
}
