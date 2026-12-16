package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun collectTextAttachmentsMap(messages: List<ChatMessage>): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (m in messages) {
        m.attachments.orEmpty().forEach { att ->
            if (att.kind == "text" && !att.textContent.isNullOrBlank()) {
                val rawName = att.name.trim()
                if (rawName.isNotEmpty()) {
                    map[rawName] = att.textContent
                    val norm = WorkspaceEngine.normalizeWorkspacePath(rawName)
                    if (norm.isNotEmpty()) map[norm] = att.textContent
                }
            }
        }
    }
    return map
}

internal fun GeminiEngine.buildCombinedInMemoryFileMap(
    ws: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
): Map<String, String> {
    val combined = LinkedHashMap<String, String>()
    attachmentFiles.forEach { (k, v) -> combined[k] = v }
    githubProject?.pinnedFiles?.forEach { pf ->
        if (pf.content.isNotBlank()) combined[WorkspaceEngine.normalizeWorkspacePath(pf.path)] = pf.content
    }
    githubProject?.let { proj ->
        gitHubClient.getCachedFilesForRepo(proj.owner, proj.repo, proj.branch).forEach { (p, txt) ->
            combined[WorkspaceEngine.normalizeWorkspacePath(p)] = txt
        }
    }
    ws?.files?.forEach { (p, wf) ->
        combined[WorkspaceEngine.normalizeWorkspacePath(p)] = wf.content
    }
    return combined
}

internal suspend fun GeminiEngine.buildPreFlightCodeHints(
    prompt: String,
    workspace: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
): String {
    val inMemory = buildCombinedInMemoryFileMap(workspace, githubProject, attachmentFiles)
    val treePaths = ((workspace?.vmFileTree.orEmpty()) + (githubProject?.treePaths.orEmpty())).distinct()
    val candidates = WorkspaceToolHelpers.extractPreFlightQueryCandidates(prompt)
    val symbolLines = linkedSetOf<String>()
    val hitLines = linkedSetOf<String>()
    val fileLines = linkedSetOf<String>()
    val archMap = workspace?.files?.let { filesMap ->
        if (filesMap.isNotEmpty() || treePaths.isNotEmpty()) {
            WorkspaceToolHelpers.buildWorkspaceArchitectureMap(filesMap, treePaths, maxEntries = 20)
        } else {
            ""
        }
    }.orEmpty()

    if (candidates.isNotEmpty()) {
        withTimeoutOrNull(1800L) {
            for (cand in candidates.take(4)) {
                val localRep = WorkspaceToolHelpers.locateInFiles(
                    query = cand,
                    files = inMemory,
                    treePaths = treePaths,
                    kind = "all",
                    maxHits = 8,
                )
                localRep.symbolHits.take(4).forEach { sp ->
                    symbolLines.add("- ${sp.path}:L${sp.startLine}-L${sp.endLine} (${sp.kind} ${sp.name})")
                }
                localRep.lineHits.take(4).forEach { h ->
                    val enc = h.enclosingSymbol?.let { " di $it" }.orEmpty()
                    hitLines.add("- ${h.path}:L${h.line}$enc")
                }
                localRep.fileHits.take(4).forEach { f ->
                    fileLines.add("- $f")
                }
            }

            val sbId = workspace?.daytonaSandboxId
            val vmHasMore = !sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() &&
                (workspace.vmFileTree.size > workspace.files.size || symbolLines.isEmpty())
            if (vmHasMore) {
                val vmResults = coroutineScope {
                    candidates.take(2).map { cand ->
                        async {
                            daytonaClient.locateCodeInSandbox(
                                sandboxId = sbId,
                                query = cand,
                                kind = "all",
                                includeSnippet = false,
                                apiKey = settings.daytonaApiKey,
                                apiUrl = settings.daytonaApiUrl,
                            )
                        }
                    }.awaitAll()
                }
                vmResults.forEach { res ->
                    res.onSuccess { rawJson ->
                        runCatching {
                            val obj = JSONObject(rawJson)
                            val syms = obj.optJSONArray("symbolHits") ?: JSONArray()
                            for (i in 0 until minOf(syms.length(), 4)) {
                                val s = syms.optJSONObject(i) ?: continue
                                symbolLines.add(
                                    "- ${s.optString("path")}:L${s.optInt("startLine")}-L${s.optInt("endLine")} (${s.optString("kind")} ${s.optString("name")})"
                                )
                            }
                            val lh = obj.optJSONArray("lineHits") ?: JSONArray()
                            for (i in 0 until minOf(lh.length(), 4)) {
                                val h = lh.optJSONObject(i) ?: continue
                                val enc = h.optString("enclosingSymbol").takeIf { it.isNotBlank() }?.let { " di $it" }.orEmpty()
                                hitLines.add("- ${h.optString("path")}:L${h.optInt("line")}$enc")
                            }
                        }
                    }
                }
            }
        }
    }

    if (symbolLines.isEmpty() && hitLines.isEmpty() && fileLines.isEmpty() && archMap.isBlank()) return ""
    return buildString {
        if (archMap.isNotBlank()) {
            appendLine(archMap)
            appendLine()
        }
        if (symbolLines.isNotEmpty() || hitLines.isNotEmpty() || fileLines.isNotEmpty()) {
            appendLine("[PRE-FLIGHT CODE LOCATION HINTS — LOKASI BARIS TERVERIFIKASI]")
            appendLine("Kandidat simbol/fitur dari prompt user: ${candidates.joinToString(", ")}")
            if (symbolLines.isNotEmpty()) {
                appendLine("Simbol:")
                symbolLines.take(10).forEach { appendLine(it) }
            }
            if (hitLines.isNotEmpty()) {
                appendLine("Baris cocok:")
                hitLines.take(10).forEach { appendLine(it) }
            }
            if (fileLines.isNotEmpty()) {
                appendLine("File kandidat:")
                fileLines.take(8).forEach { appendLine(it) }
            }
            appendLine("Gunakan `code_trace_feature(query=...)` untuk memetakan graf ketergantungan lintas file, `workspace_read_files` (support `symbolName` & `outlineOnly`) untuk membaca simbol/outline di file ribuan baris, atau `code_locate` untuk mencari definisi & tree file.")
        }
    }.trim()
}

internal suspend fun GeminiEngine.locateCodeUnified(
    query: String,
    dir: String,
    kind: String,
    isRegex: Boolean,
    includeSnippet: Boolean,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> {
    val q = query.trim()
    val normKind = kind.trim().lowercase().ifBlank { "all" }
    val combined = buildCombinedInMemoryFileMap(ws, githubProject, attachmentFiles)
    val treePaths = (ws.vmFileTree + githubProject?.treePaths.orEmpty()).distinct()
    if (normKind == "tree" || (q.isEmpty() && normKind == "file")) {
        val normDir = WorkspaceEngine.normalizeWorkspacePath(dir)
        val qLower = q.lowercase()
        val allPaths = (treePaths + combined.keys).distinct().sorted()
        val filtered = allPaths.filter { p ->
            (normDir.isEmpty() || p.startsWith(normDir)) && (qLower.isEmpty() || p.lowercase().contains(qLower))
        }.take(300)
        return true to JSONObject()
            .put("query", q)
            .put("kind", "tree")
            .put("files", JSONArray(filtered))
            .put("fileHits", JSONArray(filtered.take(25)))
            .put("total", filtered.size)
            .put("summary", "${filtered.size} file")
    }
    if (q.isEmpty()) return false to JSONObject().put("error", "Parameter query wajib diisi (atau gunakan kind='tree').")
    val localRep = WorkspaceToolHelpers.locateInFiles(
        query = q,
        files = combined,
        treePaths = treePaths,
        dir = dir,
        kind = kind,
        isRegex = isRegex,
        maxHits = 24,
    )

    val symSeen = LinkedHashSet<String>()
    val symArr = JSONArray()
    fun addSym(path: String, name: String, symKind: String, signature: String, startLine: Int, endLine: Int) {
        val key = "$path::$name::$startLine"
        if (symSeen.add(key) && symArr.length() < 30) {
            symArr.put(
                JSONObject()
                    .put("path", path)
                    .put("name", name)
                    .put("kind", symKind)
                    .put("signature", signature)
                    .put("startLine", startLine)
                    .put("endLine", endLine)
            )
        }
    }
    localRep.symbolHits.forEach { sp -> addSym(sp.path, sp.name, sp.kind, sp.signature, sp.startLine, sp.endLine) }

    val lineSeen = LinkedHashSet<String>()
    val lineArr = JSONArray()
    fun addLineHit(path: String, line: Int, enclosing: String?, snippet: String?) {
        val key = "$path::$line"
        if (lineSeen.add(key) && lineArr.length() < 30) {
            val obj = JSONObject().put("path", path).put("line", line)
            if (!enclosing.isNullOrBlank()) obj.put("enclosingSymbol", enclosing)
            if (includeSnippet && !snippet.isNullOrBlank()) obj.put("snippet", snippet)
            lineArr.put(obj)
        }
    }
    localRep.lineHits.forEach { h -> addLineHit(h.path, h.line, h.enclosingSymbol, if (includeSnippet) h.snippet else null) }

    val fileSeen = LinkedHashSet<String>(localRep.fileHits)
    var indexedVmFiles = 0

    val sbId = ws.daytonaSandboxId
    if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
        daytonaClient.locateCodeInSandbox(
            sandboxId = sbId,
            query = q,
            dir = dir,
            kind = kind,
            isRegex = isRegex,
            includeSnippet = includeSnippet,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).onSuccess { raw ->
            runCatching {
                val vmObj = JSONObject(raw)
                indexedVmFiles = vmObj.optInt("indexedFiles", 0)
                val vmSyms = vmObj.optJSONArray("symbolHits") ?: JSONArray()
                for (i in 0 until vmSyms.length()) {
                    val s = vmSyms.optJSONObject(i) ?: continue
                    addSym(
                        s.optString("path"),
                        s.optString("name"),
                        s.optString("kind"),
                        s.optString("signature"),
                        s.optInt("startLine"),
                        s.optInt("endLine"),
                    )
                }
                val vmLines = vmObj.optJSONArray("lineHits") ?: JSONArray()
                for (i in 0 until vmLines.length()) {
                    val h = vmLines.optJSONObject(i) ?: continue
                    addLineHit(
                        h.optString("path"),
                        h.optInt("line"),
                        h.optString("enclosingSymbol").ifBlank { null },
                        if (includeSnippet) h.optString("snippet").ifBlank { null } else null,
                    )
                }
                val vmFiles = vmObj.optJSONArray("fileHits") ?: JSONArray()
                for (i in 0 until vmFiles.length()) {
                    vmFiles.optString(i).takeIf { it.isNotBlank() }?.let { fileSeen.add(it) }
                }
            }
        }
    }

    if (symArr.length() == 0 && lineArr.length() == 0 && githubProject != null) {
        val ghHits = gitHubClient.searchCode(githubProject, q, settings.githubToken)
        for (h in ghHits) {
            val path = h["path"]?.toString().orEmpty()
            val lno = (h["line"] as? Number)?.toInt() ?: 0
            if (path.isNotBlank() && lno > 0) {
                addLineHit(
                    path = path,
                    line = lno,
                    enclosing = h["enclosingSymbol"]?.toString(),
                    snippet = if (includeSnippet) h["snippet"]?.toString() else null,
                )
            } else if (path.isNotBlank()) {
                fileSeen.add(path)
            }
        }
    }

    val totalHits = symArr.length() + lineArr.length() + fileSeen.size
    val out = JSONObject()
        .put("query", q)
        .put("symbolHits", symArr)
        .put("lineHits", lineArr)
        .put("fileHits", JSONArray(fileSeen.take(25)))
        .put("summary", "${symArr.length()} simbol, ${lineArr.length()} baris, ${fileSeen.size} file")
    if (indexedVmFiles > 0) out.put("indexedVmFiles", indexedVmFiles)
    if (totalHits == 0) out.put("note", "Tidak ditemukan kecocokan untuk '$q'.")
    return true to out
}

private val astEligibleFileRegex = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs|py)$""", RegexOption.IGNORE_CASE)

internal suspend fun GeminiEngine.outlineFileUnified(
    rawPath: String,
    query: String,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> {
    val p = WorkspaceEngine.normalizeWorkspacePath(rawPath)
    val isAttachment = rawPath.trim() in attachmentFiles || p in attachmentFiles
    val localText = ws.files[p]?.content
        ?: attachmentFiles[rawPath.trim()]
        ?: attachmentFiles[p]
    val localLineCount = localText?.let { it.count { ch -> ch == '\n' } + 1 }
    val sbId = ws.daytonaSandboxId

    if (!isAttachment && ws.vmBacked && !sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() && astEligibleFileRegex.containsMatchIn(p)) {
        val vmAstRes = daytonaClient.outlineFileInSandbox(
            sandboxId = sbId,
            filePath = p,
            query = query,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        vmAstRes.getOrNull()?.let { rawJson ->
            runCatching {
                val obj = JSONObject(rawJson)
                val eng = obj.optString("engine")
                val totalLines = obj.optInt("totalLines", 0)
                val lineMatch = localLineCount == null || totalLines == localLineCount
                if (obj.optBoolean("ok", false) && (eng == "typescript-ast" || eng == "python-ast") && lineMatch) {
                    val syms = obj.optJSONArray("symbols") ?: JSONArray()
                    return true to JSONObject()
                        .put("path", p)
                        .put("engine", eng)
                        .put("totalLines", totalLines)
                        .put("symbols", syms)
                        .put("summary", "${syms.length()} simbol AST ($totalLines baris)")
                }
            }
        }
    }

    if (localText != null) {
        val symbols = WorkspaceToolHelpers.extractFileOutline(localText, query)
        val totalLines = localLineCount ?: (localText.count { it == '\n' } + 1)
        return true to JSONObject()
            .put("path", p.ifBlank { rawPath })
            .put("totalLines", totalLines)
            .put("symbols", JSONArray(symbols))
            .put("summary", "${symbols.size} simbol ($totalLines baris)")
    }

    if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
        val vmRes = daytonaClient.outlineFileInSandbox(
            sandboxId = sbId,
            filePath = p,
            query = query,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        vmRes.getOrNull()?.let { rawJson ->
            runCatching {
                val obj = JSONObject(rawJson)
                if (obj.optBoolean("ok", false)) {
                    val syms = obj.optJSONArray("symbols") ?: JSONArray()
                    val totalLines = obj.optInt("totalLines", 0)
                    return true to JSONObject()
                        .put("path", p)
                        .put("totalLines", totalLines)
                        .put("symbols", syms)
                        .put("summary", "${syms.length()} simbol VM ($totalLines baris)")
                }
            }
        }
    }

    val ghText = githubProject?.let {
        gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
    } ?: return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
    val symbols = WorkspaceToolHelpers.extractFileOutline(ghText, query)
    val totalLines = ghText.count { it == '\n' } + 1
    return true to JSONObject()
        .put("path", p)
        .put("totalLines", totalLines)
        .put("symbols", JSONArray(symbols))
        .put("summary", "${symbols.size} simbol ($totalLines baris)")
}

internal suspend fun GeminiEngine.readLinesUnified(
    rawPath: String,
    startLine: Int?,
    endLine: Int?,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
    maxChars: Int = 72_000,
    maxDefaultLines: Int = 1500,
): Pair<Boolean, JSONObject> {
    val p = WorkspaceEngine.normalizeWorkspacePath(rawPath)
    val localText = ws.files[p]?.content
        ?: attachmentFiles[rawPath.trim()]
        ?: attachmentFiles[p]
    if (localText != null) {
        val slice = WorkspaceToolHelpers.formatLineNumberedSlice(
            content = localText,
            startLine = startLine,
            endLine = endLine,
            maxChars = maxChars,
            maxDefaultLines = maxDefaultLines,
        )
        val out = JSONObject()
            .put("path", p.ifBlank { rawPath })
            .put("startLine", slice.startLine)
            .put("endLine", slice.endLine)
            .put("totalLines", slice.totalLines)
            .put("truncated", slice.truncated)
            .put("content", slice.content)
            .put("summary", "${p.ifBlank { rawPath }} (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
        if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
        return true to out
    }

    val sbId = ws.daytonaSandboxId
    if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
        val hasExplicitRange = startLine != null || endLine != null
        val reqStart = startLine?.coerceAtLeast(1) ?: 1
        val reqEnd = endLine ?: if (!hasExplicitRange) maxDefaultLines else null
        val vmRead = daytonaClient.readFile(
            sandboxId = sbId,
            filePath = p,
            startLine = reqStart,
            endLine = reqEnd,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        vmRead.getOrNull()?.let { (rawSlice, totalLines) ->
            val effectiveMaxChars = if (hasExplicitRange) maxOf(maxChars, 110_000) else maxChars
            val rawLines = rawSlice.trimEnd('\n').let { if (it.isEmpty()) emptyList() else it.split('\n') }
            val width = maxOf(3, totalLines.toString().length)
            val sb = StringBuilder()
            var actualEnd = reqStart - 1
            var truncated = !hasExplicitRange && totalLines > maxDefaultLines
            for ((idx, ln) in rawLines.withIndex()) {
                val lineNo = reqStart + idx
                val formatted = "${lineNo.toString().padStart(width, ' ')}| $ln"
                if (sb.length + formatted.length + 1 > effectiveMaxChars && sb.isNotEmpty()) {
                    truncated = true
                    break
                }
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(formatted)
                actualEnd = lineNo
            }
            val out = JSONObject()
                .put("path", p)
                .put("startLine", if (totalLines == 0) 0 else reqStart)
                .put("endLine", maxOf(actualEnd, if (totalLines == 0) 0 else reqStart))
                .put("totalLines", totalLines)
                .put("truncated", truncated)
                .put("content", sb.toString())
                .put("summary", "$p (L$reqStart-L${maxOf(actualEnd, reqStart)}/$totalLines)")
            if ((truncated || totalLines > maxDefaultLines) && !hasExplicitRange) {
                daytonaClient.outlineFileInSandbox(
                    sandboxId = sbId,
                    filePath = p,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).onSuccess { outlineRaw ->
                    runCatching {
                        val syms = JSONObject(outlineRaw).optJSONArray("symbols")
                        if (syms != null && syms.length() > 0) {
                            val limited = JSONArray()
                            for (i in 0 until minOf(syms.length(), 120)) limited.put(syms.getString(i))
                            out.put("outlineMap", limited)
                        }
                    }
                }
            }
            return true to out
        }
    }

    val ghText = githubProject?.let {
        gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
    } ?: return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
    val slice = WorkspaceToolHelpers.formatLineNumberedSlice(
        content = ghText,
        startLine = startLine,
        endLine = endLine,
        maxChars = maxChars,
        maxDefaultLines = maxDefaultLines,
    )
    val out = JSONObject()
        .put("path", p)
        .put("startLine", slice.startLine)
        .put("endLine", slice.endLine)
        .put("totalLines", slice.totalLines)
        .put("truncated", slice.truncated)
        .put("content", slice.content)
        .put("summary", "$p (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
    if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
    return true to out
}

internal suspend fun GeminiEngine.readSymbolUnified(
    rawPath: String,
    symbolName: String,
    contextLines: Int = 6,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> {
    val p = WorkspaceEngine.normalizeWorkspacePath(rawPath)
    val q = symbolName.trim()
    if (p.isBlank() || q.isBlank()) {
        return false to JSONObject().put("error", "Parameter 'path' dan 'symbolName' wajib diisi.")
    }

    val isAttachment = rawPath.trim() in attachmentFiles || p in attachmentFiles
    val localText = ws.files[p]?.content
        ?: attachmentFiles[rawPath.trim()]
        ?: attachmentFiles[p]
    val localLineCount = localText?.let { it.count { ch -> ch == '\n' } + 1 }
    val sbId = ws.daytonaSandboxId

    if (!isAttachment && ws.vmBacked && !sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() && astEligibleFileRegex.containsMatchIn(p)) {
        val vmAstRes = daytonaClient.readSymbolInSandbox(
            sandboxId = sbId,
            filePath = p,
            symbolName = q,
            contextLines = contextLines,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        vmAstRes.getOrNull()?.let { rawJson ->
            runCatching {
                val obj = JSONObject(rawJson)
                val eng = obj.optString("engine")
                val totalLines = obj.optInt("totalLines", 0)
                val lineMatch = localLineCount == null || totalLines == localLineCount
                if (obj.optBoolean("ok", false) && (eng == "typescript-ast" || eng == "python-ast") && lineMatch) {
                    obj.put("summary", "${obj.optString("symbol")} di $p (L${obj.optInt("symbolStartLine")}-L${obj.optInt("symbolEndLine")}/$totalLines)")
                    return true to obj
                }
            }
        }
    }

    if (localText != null) {
        val symRes = WorkspaceToolHelpers.readSymbolSlice(p, localText, q, contextLines)
            ?: run {
                val available = WorkspaceToolHelpers.extractSymbolSpans(p, localText)
                    .take(30)
                    .map { "${it.name}@L${it.startLine}-${it.endLine}" }
                return false to JSONObject()
                    .put("error", "Simbol '$q' tidak ditemukan di $p")
                    .put("availableSymbols", JSONArray(available))
            }
        val out = JSONObject()
            .put("path", p)
            .put("symbol", symRes.symbol.name)
            .put("kind", symRes.symbol.kind)
            .put("symbolStartLine", symRes.symbol.startLine)
            .put("symbolEndLine", symRes.symbol.endLine)
            .put("startLine", symRes.slice.startLine)
            .put("endLine", symRes.slice.endLine)
            .put("totalLines", symRes.slice.totalLines)
            .put("truncated", symRes.slice.truncated)
            .put("content", symRes.slice.content)
            .put("summary", "${symRes.symbol.name} di $p (L${symRes.symbol.startLine}-L${symRes.symbol.endLine}/${symRes.slice.totalLines})")
        if (symRes.importsHeader.isNotBlank()) out.put("importsHeader", symRes.importsHeader)
        return true to out
    }
    if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
        val vmRes = daytonaClient.readSymbolInSandbox(
            sandboxId = sbId,
            filePath = p,
            symbolName = q,
            contextLines = contextLines,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        var needReadFileFallback = vmRes.isFailure
        vmRes.getOrNull()?.let { rawJson ->
            runCatching {
                val obj = JSONObject(rawJson)
                if (obj.optBoolean("ok", false)) {
                    obj.put("summary", "${obj.optString("symbol")} di $p (L${obj.optInt("symbolStartLine")}-L${obj.optInt("symbolEndLine")}/${obj.optInt("totalLines")})")
                    return true to obj
                }
                if (obj.optBoolean("fallback", false)) {
                    needReadFileFallback = true
                } else {
                    return false to obj
                }
            }.onFailure { needReadFileFallback = true }
        }
        if (needReadFileFallback) {
            daytonaClient.readFile(
                sandboxId = sbId,
                filePath = p,
                startLine = 1,
                endLine = null,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).getOrNull()?.let { (vmContent, _) ->
                val symRes = WorkspaceToolHelpers.readSymbolSlice(p, vmContent, q, contextLines)
                    ?: run {
                        val available = WorkspaceToolHelpers.extractSymbolSpans(p, vmContent)
                            .take(30)
                            .map { "${it.name}@L${it.startLine}-${it.endLine}" }
                        return false to JSONObject()
                            .put("error", "Simbol '$q' tidak ditemukan di $p")
                            .put("availableSymbols", JSONArray(available))
                    }
                val out = JSONObject()
                    .put("path", p)
                    .put("symbol", symRes.symbol.name)
                    .put("kind", symRes.symbol.kind)
                    .put("symbolStartLine", symRes.symbol.startLine)
                    .put("symbolEndLine", symRes.symbol.endLine)
                    .put("startLine", symRes.slice.startLine)
                    .put("endLine", symRes.slice.endLine)
                    .put("totalLines", symRes.slice.totalLines)
                    .put("truncated", symRes.slice.truncated)
                    .put("content", symRes.slice.content)
                    .put("summary", "${symRes.symbol.name} di $p (L${symRes.symbol.startLine}-L${symRes.symbol.endLine}/${symRes.slice.totalLines})")
                if (symRes.importsHeader.isNotBlank()) out.put("importsHeader", symRes.importsHeader)
                return true to out
            }
        }
    }

    val ghText = githubProject?.let {
        gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
    }
    if (ghText != null) {
        val symRes = WorkspaceToolHelpers.readSymbolSlice(p, ghText, q, contextLines)
            ?: run {
                val available = WorkspaceToolHelpers.extractSymbolSpans(p, ghText)
                    .take(30)
                    .map { "${it.name}@L${it.startLine}-${it.endLine}" }
                return false to JSONObject()
                    .put("error", "Simbol '$q' tidak ditemukan di $p")
                    .put("availableSymbols", JSONArray(available))
            }
        val out = JSONObject()
            .put("path", p)
            .put("symbol", symRes.symbol.name)
            .put("kind", symRes.symbol.kind)
            .put("symbolStartLine", symRes.symbol.startLine)
            .put("symbolEndLine", symRes.symbol.endLine)
            .put("startLine", symRes.slice.startLine)
            .put("endLine", symRes.slice.endLine)
            .put("totalLines", symRes.slice.totalLines)
            .put("truncated", symRes.slice.truncated)
            .put("content", symRes.slice.content)
            .put("summary", "${symRes.symbol.name} di $p (L${symRes.symbol.startLine}-L${symRes.symbol.endLine}/${symRes.slice.totalLines})")
        if (symRes.importsHeader.isNotBlank()) out.put("importsHeader", symRes.importsHeader)
        return true to out
    }

    return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
}

internal suspend fun GeminiEngine.traceFeatureUnified(
    query: String,
    entryPath: String?,
    depth: Int,
    includeCode: Boolean,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> {
    val q = query.trim()
    val cleanEntry = entryPath?.let { WorkspaceEngine.normalizeWorkspacePath(it) }?.takeIf { it.isNotBlank() }
    if (q.isEmpty() && cleanEntry == null) {
        return false to JSONObject().put("error", "Isi minimal parameter 'query' atau 'entryPath'.")
    }
    val combined = buildCombinedInMemoryFileMap(ws, githubProject, attachmentFiles)
    val treePaths = (ws.vmFileTree + githubProject?.treePaths.orEmpty()).distinct()
    val localTrace = WorkspaceToolHelpers.traceFeatureGraph(
        query = q,
        files = combined,
        treePaths = treePaths,
        entryPath = cleanEntry,
        depth = depth,
        includeCode = includeCode,
    )

    val entryFilesSet = linkedSetOf<String>().apply { addAll(localTrace.entryFiles) }
    val mergedApiLinks = linkedSetOf<String>().apply { addAll(localTrace.apiLinks) }
    val nodesArr = JSONArray()
    localTrace.nodes.forEach { n ->
        val symsArr = JSONArray().apply {
            n.matchedSymbols.forEach { sp ->
                put(
                    JSONObject()
                        .put("name", sp.name)
                        .put("kind", sp.kind)
                        .put("startLine", sp.startLine)
                        .put("endLine", sp.endLine),
                )
            }
        }
        nodesArr.put(
            JSONObject()
                .put("path", n.path)
                .put("role", n.role)
                .put("hop", n.hop)
                .put("totalLines", n.totalLines)
                .put("symbols", symsArr)
                .put("imports", JSONArray(n.imports))
                .put("importedBy", JSONArray(n.importedBy))
                .put("referenceLines", JSONArray(n.referenceLines))
                .put("apiEndpoints", JSONArray(n.apiEndpoints)),
        )
    }

    val bundledArr = JSONArray()
    val bundledPathSet = linkedSetOf<String>()
    localTrace.bundledFiles.forEach { (p, slice) ->
        bundledPathSet.add(WorkspaceEngine.normalizeWorkspacePath(p))
        bundledArr.put(
            JSONObject()
                .put("path", p)
                .put("startLine", slice.startLine)
                .put("endLine", slice.endLine)
                .put("totalLines", slice.totalLines)
                .put("truncated", slice.truncated)
                .put("content", slice.content),
        )
    }

    var vmExtraNodes = 0
    var vmAstEngine: String? = null
    val vmNodePathsForBundle = mutableListOf<String>()
    val sbId = ws.daytonaSandboxId
    if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() &&
        (ws.vmBacked || ws.vmFileTree.size > ws.files.size || localTrace.nodes.isEmpty())
    ) {
        daytonaClient.traceFeatureInSandbox(
            sandboxId = sbId,
            query = q,
            entryPath = cleanEntry.orEmpty(),
            depth = depth,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).onSuccess { raw ->
            runCatching {
                val vmObj = JSONObject(raw)
                val eng = vmObj.optString("engine")
                val isAstEngine = eng == "typescript-ast" || eng == "python-ast"
                if (isAstEngine) vmAstEngine = eng
                vmObj.optJSONArray("entryFiles")?.let { efArr ->
                    for (i in 0 until efArr.length()) {
                        efArr.optString(i).trim().takeIf { it.isNotBlank() }?.let { entryFilesSet.add(it) }
                    }
                }
                vmObj.optJSONArray("apiLinks")?.let { alArr ->
                    for (i in 0 until alArr.length()) {
                        alArr.optString(i).trim().takeIf { it.isNotBlank() }?.let { mergedApiLinks.add(it) }
                    }
                }
                val pathToIdx = HashMap<String, Int>()
                for (i in 0 until nodesArr.length()) {
                    val np = WorkspaceEngine.normalizeWorkspacePath(nodesArr.optJSONObject(i)?.optString("path").orEmpty())
                    if (np.isNotBlank()) pathToIdx[np] = i
                }
                val vmNodes = vmObj.optJSONArray("nodes") ?: JSONArray()
                for (i in 0 until vmNodes.length()) {
                    val vn = vmNodes.optJSONObject(i) ?: continue
                    val vp = WorkspaceEngine.normalizeWorkspacePath(vn.optString("path"))
                    vn.optJSONArray("apiEndpoints")?.let { epArr ->
                        for (eIdx in 0 until epArr.length()) {
                            epArr.optString(eIdx).trim().takeIf { it.isNotBlank() }?.let { mergedApiLinks.add(it) }
                        }
                    }
                    if (vp.isNotBlank()) {
                        vmNodePathsForBundle.add(vp)
                        val existingIdx = pathToIdx[vp]
                        if (existingIdx != null && isAstEngine) {
                            val curNode = nodesArr.optJSONObject(existingIdx)
                            if (curNode != null) {
                                vn.optJSONArray("symbols")?.takeIf { it.length() > 0 }?.let { curNode.put("symbols", it) }
                                vn.optJSONArray("imports")?.let { curNode.put("imports", it) }
                                vn.optJSONArray("importedBy")?.let { curNode.put("importedBy", it) }
                                vn.optJSONArray("apiEndpoints")?.let { curNode.put("apiEndpoints", it) }
                                curNode.put("astBacked", true)
                            }
                        } else if (existingIdx == null && nodesArr.length() < 24) {
                            pathToIdx[vp] = nodesArr.length()
                            nodesArr.put(vn)
                            vmExtraNodes += 1
                        }
                    }
                }
            }
        }
    }

    if (includeCode && vmNodePathsForBundle.isNotEmpty() && bundledArr.length() < 8) {
        for (vp in vmNodePathsForBundle.distinct()) {
            if (bundledArr.length() >= 8) break
            if (vp in bundledPathSet) continue
            val (readOk, readObj) = readLinesUnified(
                rawPath = vp,
                startLine = 1,
                endLine = 220,
                ws = ws,
                attachmentFiles = attachmentFiles,
                githubProject = githubProject,
                settings = settings,
                maxChars = 16_000,
                maxDefaultLines = 220,
            )
            if (readOk) {
                bundledPathSet.add(vp)
                bundledArr.put(
                    JSONObject()
                        .put("path", vp)
                        .put("startLine", readObj.optInt("startLine", 1))
                        .put("endLine", readObj.optInt("endLine", 1))
                        .put("totalLines", readObj.optInt("totalLines", 1))
                        .put("truncated", readObj.optBoolean("truncated", false))
                        .put("content", readObj.optString("content")),
                )
            }
        }
    }

    val out = JSONObject()
        .put("ok", true)
        .put("query", q)
        .put("entryFiles", JSONArray(entryFilesSet))
        .put("nodes", nodesArr)
        .put("apiLinks", JSONArray(mergedApiLinks))
        .put("bundledFiles", bundledArr)
        .put(
            "summary",
            "Traced ${nodesArr.length()} file terkait (${bundledArr.length()} dibundle kontennya" +
                (if (vmExtraNodes > 0) ", +$vmExtraNodes dari VM" else "") +
                (if (vmAstEngine != null) ", $vmAstEngine" else "") + ")",
        )
    if (vmAstEngine != null) out.put("engine", vmAstEngine)
    return true to out
}
