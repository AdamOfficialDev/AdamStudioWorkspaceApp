package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import com.adamstudio.workspace.harness.web.GeminiWebResearchTools
import org.json.JSONArray
import org.json.JSONObject

internal object GitHubListFilesTool : HarnessTool {
    override val name: String = "github_list_files"

    override fun isExposed(caps: HarnessCapabilities): Boolean =
        caps.hasGitHubTools && !(caps.isEmergent && caps.daytonaActive)

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "github_list_files",
        "Daftar file di GitHub repo terhubung.",
        """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val proj = ctx.githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
        val prefix = args.optString("prefix").trim().lowercase()
        val list = proj.treePaths.filter { prefix.isEmpty() || it.lowercase().contains(prefix) }.take(200)
        return AgentToolResult(true, JSONObject().put("files", JSONArray(list)).put("summary", "${list.size} file repo"))
    }
}

internal object GitHubReadFileTool : HarnessTool {
    override val name: String = "github_read_file"

    override fun isExposed(caps: HarnessCapabilities): Boolean =
        caps.hasGitHubTools && !(caps.isEmergent && caps.daytonaActive)

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "github_read_file",
        "Membaca isi file bernomor baris dari GitHub repo (otomatis outlineMap bila besar).",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
        return if (args.has("startLine") || args.has("endLine")) {
            val s = if (args.has("startLine")) args.optInt("startLine") else 1
            val e = if (args.has("endLine")) args.optInt("endLine").toString() else "end"
            "$p:$s-$e"
        } else {
            p
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val proj = ctx.githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
        val p = args.optString("path")
        val content = ctx.runtime.gitHubClient.fetchRawFile(proj.owner, proj.repo, proj.branch, p, ctx.settings.githubToken)
            ?: return AgentToolResult(false, JSONObject().put("error", "File tidak ditemukan di GitHub: $p"))
        val startLine = if (args.has("startLine")) args.optInt("startLine") else null
        val endLine = if (args.has("endLine")) args.optInt("endLine") else null
        val slice = WorkspaceToolHelpers.formatLineNumberedSlice(content, startLine, endLine)
        val out = JSONObject()
            .put("path", p)
            .put("startLine", slice.startLine)
            .put("endLine", slice.endLine)
            .put("totalLines", slice.totalLines)
            .put("truncated", slice.truncated)
            .put("content", slice.content)
            .put("summary", "$p (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
        if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
        return AgentToolResult(true, out)
    }
}

internal object GitHubSearchCodeTool : HarnessTool {
    override val name: String = "github_search_code"

    override fun isExposed(caps: HarnessCapabilities): Boolean =
        caps.hasGitHubTools && !(caps.isEmergent && caps.daytonaActive)

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "github_search_code",
        "Mencari kode di GitHub repo terhubung dengan nomor baris & enclosing symbol.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = true

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val proj = ctx.githubProject ?: return AgentToolResult(false, JSONObject().put("error", "GitHub repo belum terhubung."))
        val results = ctx.runtime.gitHubClient.searchCode(proj, args.optString("query"), ctx.settings.githubToken)
        return AgentToolResult(true, JSONObject().put("results", JSONArray(results)).put("summary", "${results.size} hasil"))
    }
}

internal object WebResearchTool : HarnessTool {
    override val name: String = "web_research"
    override val aliases: Set<String> = setOf("web_search_docs", "web_fetch_url")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "web_research",
        "Riset web live: `action='search'` untuk mencari dokumentasi library/framework atau referensi error melalui Google Search grounding; `action='fetch'` untuk mengekstrak teks bersih dari halaman dokumentasi URL publik (HTTP/HTTPS).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["search","fetch"],"description":"'search' untuk mencari dokumentasi live; 'fetch' untuk membaca isi URL publik."},"query":{"type":"STRING","description":"Wajib jika action='search': kata kunci spesifik (mis. 'tailwindcss v4 vite plugin config')."},"url":{"type":"STRING","description":"Wajib jika action='fetch': URL publik http/https."},"maxChars":{"type":"INTEGER","description":"Untuk action='fetch': batas karakter (500-12000, default 10000)."},"offsetChars":{"type":"INTEGER","description":"Untuk action='fetch': offset karakter paginasi (default 0)."}},"required":["action"]}""",
    )

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean = true
    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "web_search_docs" -> "\"${args.optString("query").take(45)}\""
        "web_fetch_url" -> args.optString("url").take(50).ifBlank { toolName }
        else -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("url").isNotBlank()) "fetch" else "search"
            }
            if (act == "fetch") {
                args.optString("url").take(50).ifBlank { toolName }
            } else {
                "\"${args.optString("query").take(45)}\""
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        return when (toolName) {
            "web_search_docs" -> {
                val query = args.optString("query").trim()
                ctx.onStatus("Mencari dokumentasi live: ${query.take(45)}…")
                GeminiWebResearchTools.searchDocsWithGrounding(
                    query = query,
                    preferredModel = ctx.preferredModel,
                    settings = ctx.settings,
                    keyPoolManager = ctx.runtime.keyPoolManager,
                    httpClient = ctx.runtime.quickClient,
                    activeCalls = ctx.runtime.activeCalls,
                )
            }
            "web_fetch_url" -> {
                val rawUrl = args.optString("url").trim()
                val maxChars = args.optInt("maxChars", 10_000)
                val offsetChars = args.optInt("offsetChars", 0)
                ctx.onStatus("Membaca halaman dokumentasi: ${rawUrl.take(48)}…")
                GeminiWebResearchTools.fetchUrlCleanText(
                    rawUrl = rawUrl,
                    maxChars = maxChars,
                    offsetChars = offsetChars,
                    httpClient = ctx.runtime.quickClient,
                    activeCalls = ctx.runtime.activeCalls,
                )
            }
            else -> {
                val act = args.optString("action").trim().lowercase().ifBlank {
                    if (args.optString("url").isNotBlank()) "fetch" else "search"
                }
                when (act) {
                    "fetch" -> {
                        val rawUrl = args.optString("url").trim()
                        val maxChars = args.optInt("maxChars", 10_000)
                        val offsetChars = args.optInt("offsetChars", 0)
                        ctx.onStatus("Membaca halaman dokumentasi: ${rawUrl.take(48)}…")
                        GeminiWebResearchTools.fetchUrlCleanText(
                            rawUrl = rawUrl,
                            maxChars = maxChars,
                            offsetChars = offsetChars,
                            httpClient = ctx.runtime.quickClient,
                            activeCalls = ctx.runtime.activeCalls,
                        )
                    }
                    "search" -> {
                        val query = args.optString("query").trim()
                        ctx.onStatus("Mencari dokumentasi live: ${query.take(45)}…")
                        GeminiWebResearchTools.searchDocsWithGrounding(
                            query = query,
                            preferredModel = ctx.preferredModel,
                            settings = ctx.settings,
                            keyPoolManager = ctx.runtime.keyPoolManager,
                            httpClient = ctx.runtime.quickClient,
                            activeCalls = ctx.runtime.activeCalls,
                        )
                    }
                    else -> AgentToolResult(false, JSONObject().put("error", "Action web_research tidak dikenal: '$act'. Gunakan 'search' atau 'fetch'."))
                }
            }
        }
    }
}
