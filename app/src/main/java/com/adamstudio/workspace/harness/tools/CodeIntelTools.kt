package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import com.adamstudio.workspace.harness.prompt.buildCombinedInMemoryFileMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

private val astEligibleFileRegex = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs|py)$""", RegexOption.IGNORE_CASE)

internal object CodeIntelService {

    suspend fun locateCodeUnified(
        runtime: HarnessRuntime,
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
        val combined = buildCombinedInMemoryFileMap(runtime, ws, githubProject, attachmentFiles)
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
                        .put("endLine", endLine),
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
            runtime.daytonaClient.locateCodeInSandbox(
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
            val ghHits = runtime.gitHubClient.searchCode(githubProject, q, settings.githubToken)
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

    suspend fun outlineFileUnified(
        runtime: HarnessRuntime,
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
            val vmAstRes = runtime.daytonaClient.outlineFileInSandbox(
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
            val vmRes = runtime.daytonaClient.outlineFileInSandbox(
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
            runtime.gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
        } ?: return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
        val symbols = WorkspaceToolHelpers.extractFileOutline(ghText, query)
        val totalLines = ghText.count { it == '\n' } + 1
        return true to JSONObject()
            .put("path", p)
            .put("totalLines", totalLines)
            .put("symbols", JSONArray(symbols))
            .put("summary", "${symbols.size} simbol ($totalLines baris)")
    }

    suspend fun readLinesUnified(
        runtime: HarnessRuntime,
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
            val vmRead = runtime.daytonaClient.readFile(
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
                    runtime.daytonaClient.outlineFileInSandbox(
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
            runtime.gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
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

    suspend fun readSymbolUnified(
        runtime: HarnessRuntime,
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
            val vmAstRes = runtime.daytonaClient.readSymbolInSandbox(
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
            val vmRes = runtime.daytonaClient.readSymbolInSandbox(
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
                runtime.daytonaClient.readFile(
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
            runtime.gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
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

    suspend fun traceFeatureUnified(
        runtime: HarnessRuntime,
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
        val combined = buildCombinedInMemoryFileMap(runtime, ws, githubProject, attachmentFiles)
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
            runtime.daytonaClient.traceFeatureInSandbox(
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
                    runtime = runtime,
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
}

internal object CodeTraceFeatureTool : HarnessTool {
    override val name: String = "code_trace_feature"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.hasCodeIntelNow

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "code_trace_feature",
        "Graf pelacakan fitur lintas-file dalam 1 panggilan: memetakan entry file, import/dependent, pemanggil simbol (caller line numbers), tautan API endpoint frontend-backend, serta otomatis membundle isi kode relevan & slice simbol file besar.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fitur, domain, rute API, atau simbol yang ingin dilacak lintas file (mis. 'checkout', 'pricing', 'handleOrderSubmit')."},"entryPath":{"type":"STRING","description":"Opsional: path file awal jika sudah diketahui untuk ditelusuri graf dependency-nya."},"depth":{"type":"INTEGER","description":"Kedalaman graf import/dependent 1-3 (default 2)."},"includeCode":{"type":"BOOLEAN","description":"Default true: sertakan isi file terkait & slice simbol file besar langsung di respons."}},"required":["query"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val q = args.optString("query").trim()
        val entry = WorkspaceEngine.normalizeWorkspacePath(args.optString("entryPath"))
        return when {
            q.isNotBlank() && entry.isNotBlank() -> "\"${q.take(30)}\" @ $entry"
            q.isNotBlank() -> "\"${q.take(40)}\""
            entry.isNotBlank() -> entry
            else -> toolName
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val primaryQuery = if (args.has("query") && !args.isNull("query")) args.optString("query") else ""
        val query = primaryQuery.ifBlank {
            if (args.has("featureQuery") && !args.isNull("featureQuery")) args.optString("featureQuery") else ""
        }
        val entryPath = if (args.has("entryPath") && !args.isNull("entryPath")) args.optString("entryPath") else null
        val depth = if (args.has("depth") && !args.isNull("depth")) args.optInt("depth", 2) else 2
        val includeCode = args.optBoolean("includeCode", true)
        val (ok, obj) = CodeIntelService.traceFeatureUnified(
            runtime = ctx.runtime,
            query = query,
            entryPath = entryPath,
            depth = depth,
            includeCode = includeCode,
            ws = ws,
            attachmentFiles = ctx.attachmentFiles,
            githubProject = ctx.githubProject,
            settings = ctx.settings,
        )
        return AgentToolResult(ok, obj)
    }
}

internal object CodeLocateTool : HarnessTool {
    override val name: String = "code_locate"
    override val aliases: Set<String> = setOf("workspace_search", "workspace_list_files")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.hasCodeIntelNow

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "code_locate",
        "Cari lokasi simbol (class/fungsi/hook dengan Lstart-Lend), baris kode, atau nama file di repo GitHub, VM Daytona, workspace, dan lampiran; atau daftar seluruh struktur file (`kind='tree'`, `query` opsional).",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fungsi/class/variabel, potongan kode, regex, atau fragmen path file. Opsional jika kind='tree'."},"dir":{"type":"STRING","description":"Opsional: filter subfolder seperti src/components"},"kind":{"type":"STRING","enum":["all","symbol","text","file","tree"],"description":"Default 'all'. Gunakan 'symbol' untuk definisi fungsi/class, atau 'tree' untuk daftar struktur file workspace/VM."},"isRegex":{"type":"BOOLEAN"},"includeSnippet":{"type":"BOOLEAN"}},"required":[]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val kind = args.optString("kind", "all")
        val q = args.optString("query").ifBlank { args.optString("pattern") }
        val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
        return when {
            kind == "tree" || (q.isBlank() && dir.isNotBlank()) -> "tree ${dir.ifBlank { "/" }}"
            q.isBlank() -> "tree /"
            else -> "\"${q.take(45)}\""
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "workspace_list_files" -> {
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val query = args.optString("query").trim().lowercase()
                val baseList = (ws.vmFileTree + ws.files.keys).distinct().sorted()
                val filtered = baseList.filter { p ->
                    (dir.isEmpty() || p.startsWith(dir)) && (query.isEmpty() || p.lowercase().contains(query))
                }.take(300)
                AgentToolResult(true, JSONObject().put("files", JSONArray(filtered)).put("total", filtered.size).put("summary", "${filtered.size} file"))
            }
            "workspace_search" -> {
                val pattern = args.optString("pattern")
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val isRegex = args.optBoolean("isRegex", false)
                val (ok, obj) = CodeIntelService.locateCodeUnified(
                    runtime = ctx.runtime,
                    query = pattern,
                    dir = dir,
                    kind = "all",
                    isRegex = isRegex,
                    includeSnippet = true,
                    ws = ws,
                    attachmentFiles = ctx.attachmentFiles,
                    githubProject = ctx.githubProject,
                    settings = ctx.settings,
                )
                AgentToolResult(ok, obj)
            }
            else -> {
                val query = args.optString("query")
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val kind = args.optString("kind", "all").ifBlank { "all" }
                val isRegex = args.optBoolean("isRegex", false)
                val includeSnippet = args.optBoolean("includeSnippet", true)
                val (ok, obj) = CodeIntelService.locateCodeUnified(
                    runtime = ctx.runtime,
                    query = query,
                    dir = dir,
                    kind = kind,
                    isRegex = isRegex,
                    includeSnippet = includeSnippet,
                    ws = ws,
                    attachmentFiles = ctx.attachmentFiles,
                    githubProject = ctx.githubProject,
                    settings = ctx.settings,
                )
                AgentToolResult(ok, obj)
            }
        }
    }
}

internal object WorkspaceReadFilesTool : HarnessTool {
    override val name: String = "workspace_read_files"
    override val aliases: Set<String> = setOf(
        "code_outline",
        "workspace_file_outline",
        "code_read_lines",
        "workspace_read_file",
        "code_read_symbol",
    )

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.hasCodeIntelNow

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "workspace_read_files",
        "Baca hingga 16 file sekaligus dalam 1 batch paralel (file penuh <1.500 baris, rentang `startLine`/`endLine`, isi penuh satu `symbolName` di file 5.000+ baris, atau peta simbol `outlineOnly=true`).",
        """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"symbolName":{"type":"STRING","description":"Opsional: baca satu fungsi/komponen/class secara utuh beserta header imports tanpa paginasi."},"contextLines":{"type":"INTEGER","description":"Opsional bersama symbolName (default 6)."},"outlineOnly":{"type":"BOOLEAN","description":"Opsional: jika true, kembalikan daftar simbol + Lstart-Lend tanpa isi file penuh."},"query":{"type":"STRING","description":"Opsional filter nama simbol saat outlineOnly=true."}},"required":["path"]}}},"required":["files"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "code_outline", "workspace_file_outline" ->
            WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
        "code_read_symbol" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
            val sym = args.optString("symbolName").trim()
            if (sym.isNotBlank()) "$p#$sym" else p
        }
        "code_read_lines", "workspace_read_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
            if (args.has("startLine") || args.has("endLine")) {
                val s = if (args.has("startLine")) args.optInt("startLine") else 1
                val e = if (args.has("endLine")) args.optInt("endLine").toString() else "end"
                "$p:$s-$e"
            } else {
                p
            }
        }
        else -> {
            val arr = args.optJSONArray("files")
            if (arr != null && arr.length() > 0) {
                if (arr.length() == 1) {
                    val item = arr.optJSONObject(0)
                    val p = WorkspaceEngine.normalizeWorkspacePath(item?.optString("path").orEmpty()).ifBlank { toolName }
                    val sym = item?.optString("symbolName").orEmpty().trim()
                    val outlineOnly = item?.optBoolean("outlineOnly", false) == true
                    when {
                        outlineOnly -> "$p (outline)"
                        sym.isNotBlank() -> "$p#$sym"
                        item?.has("startLine") == true || item?.has("endLine") == true -> {
                            val s = if (item.has("startLine")) item.optInt("startLine") else 1
                            val e = if (item.has("endLine")) item.optInt("endLine").toString() else "end"
                            "$p:$s-$e"
                        }
                        else -> p
                    }
                } else {
                    "${arr.length()} file (batch)"
                }
            } else {
                val single = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                single.ifBlank { "0 file (batch)" }
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "code_outline", "workspace_file_outline" -> {
                val (ok, obj) = CodeIntelService.outlineFileUnified(
                    runtime = ctx.runtime,
                    rawPath = args.optString("path"),
                    query = args.optString("query"),
                    ws = ws,
                    attachmentFiles = ctx.attachmentFiles,
                    githubProject = ctx.githubProject,
                    settings = ctx.settings,
                )
                AgentToolResult(ok, obj)
            }
            "code_read_symbol" -> {
                val contextLines = if (args.has("contextLines")) args.optInt("contextLines", 6) else 6
                val (ok, obj) = CodeIntelService.readSymbolUnified(
                    runtime = ctx.runtime,
                    rawPath = args.optString("path"),
                    symbolName = args.optString("symbolName"),
                    contextLines = contextLines,
                    ws = ws,
                    attachmentFiles = ctx.attachmentFiles,
                    githubProject = ctx.githubProject,
                    settings = ctx.settings,
                )
                AgentToolResult(ok, obj)
            }
            "code_read_lines", "workspace_read_file" -> {
                val startLine = if (args.has("startLine")) args.optInt("startLine") else null
                val endLine = if (args.has("endLine")) args.optInt("endLine") else null
                val (ok, obj) = CodeIntelService.readLinesUnified(
                    runtime = ctx.runtime,
                    rawPath = args.optString("path"),
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = ctx.attachmentFiles,
                    githubProject = ctx.githubProject,
                    settings = ctx.settings,
                )
                AgentToolResult(ok, obj)
            }
            else -> executeBatchRead(args, ws, ctx)
        }
    }

    private suspend fun executeBatchRead(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val reqArr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
            if (args.optString("path").isNotBlank()) put(args)
        }
        val maxReadBatch = 16
        val maxTotalBatchChars = 180_000
        val validItems = mutableListOf<JSONObject>()
        val skippedPaths = mutableListOf<String>()
        for (i in 0 until reqArr.length()) {
            val item = reqArr.optJSONObject(i) ?: continue
            val rawP = item.optString("path")
            if (rawP.isBlank()) continue
            if (validItems.size >= maxReadBatch) {
                skippedPaths.add(WorkspaceEngine.normalizeWorkspacePath(rawP).ifBlank { rawP })
            } else {
                validItems.add(item)
            }
        }
        val perItemCharCap = if (validItems.size <= 1) 72_000 else (maxTotalBatchChars / validItems.size.coerceAtLeast(1)).coerceIn(12_000, 48_000)
        val rawResults = coroutineScope {
            validItems.map { item ->
                async(Dispatchers.IO) {
                    val rawP = item.optString("path")
                    val outlineOnly = item.optBoolean("outlineOnly", false)
                    val sym = item.optString("symbolName").trim()
                    when {
                        outlineOnly -> CodeIntelService.outlineFileUnified(
                            runtime = ctx.runtime,
                            rawPath = rawP,
                            query = item.optString("query"),
                            ws = ws,
                            attachmentFiles = ctx.attachmentFiles,
                            githubProject = ctx.githubProject,
                            settings = ctx.settings,
                        )
                        sym.isNotBlank() -> CodeIntelService.readSymbolUnified(
                            runtime = ctx.runtime,
                            rawPath = rawP,
                            symbolName = sym,
                            contextLines = if (item.has("contextLines") && !item.isNull("contextLines")) item.optInt("contextLines", 6) else 6,
                            ws = ws,
                            attachmentFiles = ctx.attachmentFiles,
                            githubProject = ctx.githubProject,
                            settings = ctx.settings,
                        )
                        else -> CodeIntelService.readLinesUnified(
                            runtime = ctx.runtime,
                            rawPath = rawP,
                            startLine = if (item.has("startLine") && !item.isNull("startLine")) item.optInt("startLine") else null,
                            endLine = if (item.has("endLine") && !item.isNull("endLine")) item.optInt("endLine") else null,
                            ws = ws,
                            attachmentFiles = ctx.attachmentFiles,
                            githubProject = ctx.githubProject,
                            settings = ctx.settings,
                            maxChars = perItemCharCap,
                            maxDefaultLines = 1500,
                        )
                    }
                }
            }.awaitAll()
        }
        if (validItems.size == 1 && rawResults.isNotEmpty() && !rawResults[0].first) {
            return AgentToolResult(rawResults[0].first, rawResults[0].second)
        }
        val outArr = JSONArray()
        val errorArr = JSONArray()
        var totalCharsRead = 0
        rawResults.forEachIndexed { idx, (ok, obj) ->
            val rawP = validItems[idx].optString("path")
            val normP = WorkspaceEngine.normalizeWorkspacePath(rawP).ifBlank { rawP }
            if (ok) {
                val contentLen = obj.optString("content").length
                if (totalCharsRead >= maxTotalBatchChars && outArr.length() > 0) {
                    skippedPaths.add(normP)
                } else {
                    totalCharsRead += contentLen
                    outArr.put(obj)
                }
            } else {
                errorArr.put(JSONObject().put("path", normP).put("error", obj.optString("error", "Gagal membaca $normP")))
            }
        }
        val resp = JSONObject()
            .put("files", outArr)
            .put(
                "summary",
                when {
                    skippedPaths.isNotEmpty() -> "Dibaca ${outArr.length()} file (${skippedPaths.size} dilewati: batas batch)"
                    errorArr.length() > 0 && outArr.length() == 0 -> "Gagal membaca ${errorArr.length()} file"
                    else -> "Dibaca ${outArr.length()} file"
                },
            )
        if (errorArr.length() > 0) resp.put("errors", errorArr)
        if (skippedPaths.isNotEmpty()) {
            resp.put("truncated", true)
            resp.put("skippedPaths", JSONArray(skippedPaths))
            resp.put("warning", "Maksimal $maxReadBatch file / ~180k kar. per pemanggilan `workspace_read_files`. Panggil lagi untuk ${skippedPaths.size} file tersisa: ${skippedPaths.joinToString(", ")}")
        }
        return AgentToolResult(outArr.length() > 0 || validItems.isEmpty(), resp)
    }
}
