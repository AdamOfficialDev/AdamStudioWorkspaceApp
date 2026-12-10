package com.adamstudio.workspace.domain

import android.util.Base64
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ArtifactEngine {
    private val previewableLangs = setOf("html", "htm", "svg", "markdown", "md", "mermaid")
    private val nodeBackendPattern = Regex(
        """\b(?:require\s*\(|module\.exports|process\.env|import\s+.+\s+from\s+['"]node:|express\s*\()"""
    )

    fun detectArtifactKind(language: String): String = when (language.lowercase()) {
        "html", "htm" -> "html"
        "svg" -> "svg"
        "markdown", "md" -> "markdown"
        "mermaid" -> "mermaid"
        else -> "code"
    }

    fun isArtifactCandidate(language: String, code: String): Boolean {
        val norm = language.lowercase()
        if (previewableLangs.contains(norm) && code.trim().length > 20) return true
        return code.split('\n').size >= 8
    }

    fun extractArtifactsFromMarkdown(messageId: String, markdown: String): List<ArtifactItem> {
        val regex = Regex("""```([\w-]*)\n([\s\S]*?)```""")
        val items = mutableListOf<ArtifactItem>()
        val htmlBlocks = mutableListOf<String>()
        val cssBlocks = mutableListOf<String>()
        val jsBlocks = mutableListOf<String>()
        var index = 0

        for (match in regex.findAll(markdown)) {
            val language = match.groupValues[1].ifBlank { "text" }.lowercase()
            val content = match.groupValues[2].removeSuffix("\n")

            if ((language == "html" || language == "htm") && content.isNotBlank()) {
                htmlBlocks.add(content)
            } else if (language == "css" && content.isNotBlank()) {
                cssBlocks.add(content)
            } else if ((language == "js" || language == "javascript") && content.isNotBlank()) {
                jsBlocks.add(content)
            }

            if (!isArtifactCandidate(language, content)) continue

            index += 1
            val kind = detectArtifactKind(language)
            val title = when (kind) {
                "html" -> "HTML App #$index"
                "svg" -> "SVG Graphic #$index"
                "markdown" -> "Document #$index"
                "mermaid" -> "Diagram #$index"
                else -> "${language.uppercase()} Module #$index"
            }

            items.add(
                ArtifactItem(
                    id = "$messageId-artifact-$index",
                    title = title,
                    language = language,
                    content = content,
                    kind = kind,
                )
            )
        }

        val browserJsBlocks = jsBlocks.filterNot { nodeBackendPattern.containsMatchIn(it) }
        val combinedHtml = htmlBlocks.joinToString("\n").trim()
        if (combinedHtml.length >= 20 && (cssBlocks.isNotEmpty() || browserJsBlocks.isNotEmpty())) {
            val combinedCss = cssBlocks.joinToString("\n\n")
            val combinedJs = browserJsBlocks.joinToString("\n\n")
            var output = combinedHtml
            if (combinedCss.isNotBlank()) {
                val styleTag = "<style>\n$combinedCss\n</style>"
                output = if (Regex("</head>", RegexOption.IGNORE_CASE).containsMatchIn(output)) {
                    output.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$styleTag\n</head>")
                } else {
                    "$styleTag\n$output"
                }
            }
            if (combinedJs.isNotBlank()) {
                val scriptTag = "<script>\n$combinedJs\n</script>"
                output = if (Regex("</body>", RegexOption.IGNORE_CASE).containsMatchIn(output)) {
                    output.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), "$scriptTag\n</body>")
                } else {
                    "$output\n$scriptTag"
                }
            }
            items.add(
                0,
                ArtifactItem(
                    id = "$messageId-artifact-bundle",
                    title = "Bundled Web App (HTML+CSS+JS)",
                    language = "html",
                    content = output,
                    kind = "html",
                )
            )
        }

        return items
    }

    fun buildPreviewHtml(artifact: ArtifactItem, isDarkBg: Boolean): String {
        val bridgeScript = """
<script>
(function() {
  function createMemoryStorage() {
    var store = Object.create(null);
    return {
      getItem: function(k) { return Object.prototype.hasOwnProperty.call(store, k) ? store[k] : null; },
      setItem: function(k, v) { store[String(k)] = String(v); },
      removeItem: function(k) { delete store[String(k)]; },
      clear: function() { store = Object.create(null); },
      key: function(i) { var keys = Object.keys(store); return keys[i] || null; },
      get length() { return Object.keys(store).length; }
    };
  }
  try { var t = window.localStorage; void t.length; } catch (_) {
    try { Object.defineProperty(window, 'localStorage', { configurable: true, value: createMemoryStorage() }); } catch (__) {}
  }
  try { var s = window.sessionStorage; void s.length; } catch (_) {
    try { Object.defineProperty(window, 'sessionStorage', { configurable: true, value: createMemoryStorage() }); } catch (__) {}
  }

  function postBridge(type, payload) {
    try {
      var msg = JSON.stringify({ type: type, payload: payload });
      if (window.AdamBridge && typeof window.AdamBridge.postMessage === 'function') {
        window.AdamBridge.postMessage(msg);
      } else if (window.AdamBridge && typeof window.AdamBridge.onMessage === 'function') {
        window.AdamBridge.onMessage(msg);
      }
    } catch (_) {}
  }

  ['log', 'warn', 'error'].forEach(function(fn) {
    var orig = console[fn];
    console[fn] = function() {
      try {
        var text = Array.prototype.slice.call(arguments).map(function(a) {
          if (typeof a === 'object') { try { return JSON.stringify(a); } catch(_) { return String(a); } }
          return String(a);
        }).join(' ');
        postBridge('console', { level: fn, message: text });
      } catch (_) {}
      if (orig) orig.apply(console, arguments);
    };
  });

  window.addEventListener('error', function(e) {
    postBridge('error', { message: e.message || 'Runtime error' });
  });

  window.__adamInspectEnabled = false;
  var boxEl = null;
  var labelEl = null;
  function ensureOverlay() {
    if (boxEl) return;
    boxEl = document.createElement('div');
    boxEl.setAttribute('data-adam-inspector', 'true');
    boxEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #3b82f6;background:rgba(59,130,246,0.14);border-radius:6px;display:none;';
    labelEl = document.createElement('div');
    labelEl.setAttribute('data-adam-inspector', 'true');
    labelEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;background:#3b82f6;color:#fff;font:600 10px/1.2 monospace;padding:3px 6px;border-radius:4px;display:none;';
    document.documentElement.appendChild(boxEl);
    document.documentElement.appendChild(labelEl);
  }
  function hideOverlay() {
    if (boxEl) boxEl.style.display = 'none';
    if (labelEl) labelEl.style.display = 'none';
  }
  function buildSelector(el) {
    if (!el || !el.tagName) return 'element';
    var sel = el.tagName.toLowerCase();
    if (el.id) sel += '#' + el.id;
    if (el.className && typeof el.className === 'string') {
      var cls = el.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
      if (cls.length) sel += '.' + cls.join('.');
    }
    return sel;
  }
  window.__setAdamInspector = function(enabled) {
    window.__adamInspectEnabled = Boolean(enabled);
    if (!enabled) hideOverlay();
  };
  document.addEventListener('click', function(e) {
    if (!window.__adamInspectEnabled) return;
    var target = e.target;
    if (!target || (target.getAttribute && target.getAttribute('data-adam-inspector'))) return;
    e.preventDefault();
    e.stopPropagation();
    ensureOverlay();
    var rect = target.getBoundingClientRect();
    boxEl.style.display = 'block';
    boxEl.style.left = rect.left + 'px';
    boxEl.style.top = rect.top + 'px';
    boxEl.style.width = rect.width + 'px';
    boxEl.style.height = rect.height + 'px';
    labelEl.style.display = 'block';
    labelEl.textContent = buildSelector(target);
    labelEl.style.left = Math.max(4, rect.left) + 'px';
    labelEl.style.top = (rect.top > 24 ? rect.top - 22 : rect.bottom + 4) + 'px';
    setTimeout(function() {
      hideOverlay();
      window.__adamInspectEnabled = false;
    }, 350);
    var text = (target.innerText || target.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 60);
    var htmlSnippet = (target.outerHTML || '').slice(0, 800);
    postBridge('element-selected', {
      tagName: target.tagName ? target.tagName.toLowerCase() : 'element',
      selector: buildSelector(target),
      textSnippet: text,
      outerHtml: htmlSnippet
    });
  }, true);
})();
</script>""".trimIndent()

        val bg = if (isDarkBg) "#0A0A0D" else "#FFFFFF"
        val fg = if (isDarkBg) "#F5F5F5" else "#17171C"

        return when (artifact.kind) {
            "svg" -> """<!doctype html><html><head><meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<style>html,body{margin:0;height:100%;display:grid;place-items:center;background:$bg;color:$fg;}svg{max-width:92vw;max-height:92vh;height:auto;}</style>
$bridgeScript</head><body>${artifact.content}</body></html>"""

            "mermaid" -> """<!doctype html><html><head><meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<script type="module">
import mermaid from 'https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs';
mermaid.initialize({ startOnLoad: true, theme: '${if (isDarkBg) "dark" else "default"}' });
</script>
<style>html,body{margin:0;padding:16px;min-height:100%;background:$bg;color:$fg;font-family:system-ui,sans-serif;display:flex;justify-content:center;align-items:flex-start;}</style>
$bridgeScript</head><body><pre class="mermaid">${artifact.content.replace("<", "&lt;").replace(">", "&gt;")}</pre></body></html>"""

            "markdown" -> {
                val escaped = org.json.JSONObject.quote(artifact.content)
                """<!doctype html><html><head><meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<script src="https://cdn.jsdelivr.net/npm/marked/marked.min.js"></script>
<style>body{margin:0;padding:18px;background:$bg;color:$fg;font-family:system-ui,-apple-system,sans-serif;line-height:1.6;}pre{background:rgba(128,128,128,0.14);padding:12px;border-radius:8px;overflow:auto;}code{font-family:monospace;}</style>
$bridgeScript</head><body><div id="md"></div><script>
try { document.getElementById('md').innerHTML = marked.parse($escaped); }
catch(e) { document.getElementById('md').textContent = $escaped; }
</script></body></html>"""
            }

            else -> {
                val content = artifact.content
                if (Regex("<html[\\s>]|<!doctype", RegexOption.IGNORE_CASE).containsMatchIn(content)) {
                    if (Regex("<head[^>]*>", RegexOption.IGNORE_CASE).containsMatchIn(content)) {
                        content.replaceFirst(Regex("<head([^>]*)>", RegexOption.IGNORE_CASE), "<head$1>\n$bridgeScript")
                    } else {
                        "$bridgeScript\n$content"
                    }
                } else {
                    """<!doctype html><html><head><meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<style>body{margin:0;padding:16px;font-family:system-ui,-apple-system,sans-serif;background:$bg;color:$fg;}</style>
$bridgeScript</head><body>$content</body></html>"""
                }
            }
        }
    }

    fun getExtensionForLanguage(language: String): String = when (language.lowercase()) {
        "html", "htm" -> "html"
        "svg" -> "svg"
        "markdown", "md" -> "md"
        "mermaid" -> "mmd"
        "typescript", "ts" -> "ts"
        "tsx" -> "tsx"
        "javascript", "js" -> "js"
        "jsx" -> "jsx"
        "python", "py" -> "py"
        "json" -> "json"
        "css" -> "css"
        "sql" -> "sql"
        "bash", "sh" -> "sh"
        "kotlin", "kt" -> "kt"
        else -> "txt"
    }
}

object WorkspaceEngine {
    fun detectLanguageFromPath(filePath: String): String {
        val lower = filePath.lowercase()
        return when {
            lower.endsWith(".tsx") -> "tsx"
            lower.endsWith(".ts") -> "typescript"
            lower.endsWith(".jsx") -> "jsx"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "javascript"
            lower.endsWith(".css") -> "css"
            lower.endsWith(".html") || lower.endsWith(".htm") -> "html"
            lower.endsWith(".json") -> "json"
            lower.endsWith(".md") -> "markdown"
            lower.endsWith(".svg") -> "svg"
            lower.endsWith(".kt") -> "kotlin"
            else -> "text"
        }
    }

    fun normalizeWorkspacePath(rawPath: String): String {
        return rawPath.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .trimStart('/')
            .replace(Regex("/{2,}"), "/")
    }

    fun generateWorkspaceProjectId(): String {
        return "ws-${System.currentTimeMillis().toString(36)}-${(1000..9999).random()}"
    }

    fun createEmptyWorkspace(): VirtualWorkspace {
        return VirtualWorkspace(
            projectId = generateWorkspaceProjectId(),
            files = emptyMap(),
            activePath = "",
            entryPath = "",
            lastBuildError = null,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun pickEntryPath(files: Map<String, WorkspaceFile>, currentEntry: String? = null): String {
        val keys = files.keys
        if (keys.isEmpty()) return ""
        if (!currentEntry.isNullOrBlank() && files.containsKey(currentEntry)) return currentEntry
        val priority = listOf(
            "src/App.tsx", "src/App.jsx", "App.tsx", "App.jsx",
            "src/main.tsx", "index.html", "app.js", "index.js",
        )
        priority.firstOrNull { files.containsKey(it) }?.let { return it }
        return keys.firstOrNull { Regex("\\.(html|tsx|jsx)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            ?: keys.first()
    }

    fun upsertWorkspaceFile(
        workspace: VirtualWorkspace?,
        filePath: String,
        content: String,
    ): VirtualWorkspace {
        val base = workspace ?: createEmptyWorkspace()
        val cleanPath = normalizeWorkspacePath(filePath)
        if (cleanPath.isBlank()) return base

        val file = WorkspaceFile(
            path = cleanPath,
            content = content,
            language = detectLanguageFromPath(cleanPath),
            updatedAt = System.currentTimeMillis(),
        )
        val nextFiles = base.files.toMutableMap().apply { put(cleanPath, file) }
        val nextDeleted = base.deletedPaths.filterNot { it == cleanPath }
        val nextVmTree = if (base.vmFileTree.isNotEmpty() && !base.vmFileTree.contains(cleanPath)) {
            (base.vmFileTree + cleanPath).sorted()
        } else {
            base.vmFileTree
        }
        return base.copy(
            projectId = base.projectId ?: generateWorkspaceProjectId(),
            files = nextFiles,
            activePath = if (base.activePath.isNotBlank() && nextFiles.containsKey(base.activePath)) base.activePath else cleanPath,
            entryPath = pickEntryPath(nextFiles, base.entryPath),
            lastBuildError = null,
            vmFileTree = nextVmTree,
            deletedPaths = nextDeleted,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun removeWorkspaceFile(workspace: VirtualWorkspace?, filePath: String): VirtualWorkspace {
        if (workspace == null) return createEmptyWorkspace()
        val cleanPath = normalizeWorkspacePath(filePath)
        val nextFiles = workspace.files.toMutableMap().apply { remove(cleanPath) }
        val isVm = workspace.vmBacked || workspace.vmFileTree.isNotEmpty()
        val nextDeleted = if (isVm) (workspace.deletedPaths + cleanPath).distinct() else workspace.deletedPaths
        val nextVmTree = workspace.vmFileTree.filterNot { it == cleanPath }
        return workspace.copy(
            files = nextFiles,
            activePath = if (workspace.activePath == cleanPath) nextFiles.keys.firstOrNull().orEmpty() else workspace.activePath,
            entryPath = pickEntryPath(nextFiles, workspace.entryPath),
            vmFileTree = nextVmTree,
            deletedPaths = nextDeleted,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun updateWorkspacePlan(workspace: VirtualWorkspace?, plan: EmergentPlan): VirtualWorkspace {
        val base = workspace ?: createEmptyWorkspace()
        return base.copy(
            projectId = base.projectId ?: generateWorkspaceProjectId(),
            plan = plan,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun compileWorkspaceToHtml(workspace: VirtualWorkspace): Pair<String, String> {
        val files = workspace.files
        val filePaths = files.keys.toList()
        if (filePaths.isEmpty()) {
            return ("<!doctype html><html><body style=\"font-family:system-ui;background:#09090b;color:#a1a1aa;display:grid;place-items:center;height:100vh;margin:0\"><p>Belum ada file di Emergent Workspace.</p></body></html>" to "html")
        }

        val hasReactModules = filePaths.any { Regex("\\.(tsx|jsx)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val cssFiles = filePaths.filter { it.lowercase().endsWith(".css") }
        val combinedCss = cssFiles.joinToString("\n\n") { p ->
            val cleaned = files[p]!!.content
                .replace(Regex("^@tailwind\\s+[^;]+;\\s*$", RegexOption.MULTILINE), "")
                .replace(Regex("^@import\\s+[\"']tailwindcss[^\"']*[\"'];?\\s*$", RegexOption.MULTILINE), "")
            "/* $p */\n$cleaned"
        }

        val bridgeScript = """<script>(function(){
function s(type, payload){try{var msg=JSON.stringify({type:type,payload:payload});if(window.AdamBridge&&typeof window.AdamBridge.postMessage==='function'){window.AdamBridge.postMessage(msg);}else if(window.AdamBridge&&typeof window.AdamBridge.onMessage==='function'){window.AdamBridge.onMessage(msg);}}catch(_){}}
['log','warn','error'].forEach(function(fn){
  var orig = console[fn];
  console[fn] = function(){
    try {
      var msg = Array.prototype.slice.call(arguments).map(function(a){
        if(typeof a === 'object'){try{return JSON.stringify(a);}catch(_){return String(a);}}
        return String(a);
      }).join(' ');
      s('console', {level:fn, message:msg});
    } catch(_){}
    if(orig) orig.apply(console, arguments);
  };
});
window.addEventListener('error',function(ev){s('build-error',{error:String(ev.error&&ev.error.stack||ev.message||'Runtime error')});});
window.addEventListener('unhandledrejection',function(ev){s('build-error',{error:String(ev.reason||'Unhandled rejection')});});
window.addEventListener('DOMContentLoaded',function(){s('build-ok',{});});
})();</script>"""

        if (!hasReactModules) {
            val htmlKey = if (files.containsKey("index.html")) "index.html" else filePaths.firstOrNull { it.lowercase().endsWith(".html") }
            val htmlFile = htmlKey?.let { files[it] }
            val jsFiles = filePaths.filter { Regex("\\.(js|mjs)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }

            if (htmlFile != null) {
                var doc = htmlFile.content
                val inlinedCss = mutableSetOf<String>()
                val inlinedJs = mutableSetOf<String>()

                doc = doc.replace(Regex("""<link[^>]+href=["']\.?/?([^"']+\.css)["'][^>]*>""", RegexOption.IGNORE_CASE)) { m ->
                    val clean = normalizeWorkspacePath(m.groupValues[1])
                    val target = files[clean] ?: return@replace m.value
                    inlinedCss.add(clean)
                    "<style>\n${target.content}\n</style>"
                }
                doc = doc.replace(Regex("""<script[^>]+src=["']\.?/?([^"']+\.m?js)["'][^>]*></script>""", RegexOption.IGNORE_CASE)) { m ->
                    val clean = normalizeWorkspacePath(m.groupValues[1])
                    val target = files[clean] ?: return@replace m.value
                    inlinedJs.add(clean)
                    val isMod = m.value.contains("module", ignoreCase = true) || clean.lowercase().endsWith(".mjs")
                    "<script${if (isMod) " type=\"module\"" else ""}>\n${target.content.replace("</script", "<\\/script", ignoreCase = true)}\n</script>"
                }
                doc = if (Regex("<head[^>]*>", RegexOption.IGNORE_CASE).containsMatchIn(doc)) {
                    doc.replaceFirst(Regex("<head([^>]*)>", RegexOption.IGNORE_CASE), "<head$1>\n$bridgeScript")
                } else {
                    "$bridgeScript\n$doc"
                }
                val remCss = cssFiles.filterNot { inlinedCss.contains(it) }.joinToString("\n\n") { "/* $it */\n${files[it]!!.content}" }
                val remJs = jsFiles.filterNot { inlinedJs.contains(it) }.joinToString("\n\n") { "// $it\n${files[it]!!.content.replace("</script", "<\\/script", ignoreCase = true)}" }
                if (remCss.isNotBlank()) {
                    doc = doc.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "<style>\n$remCss\n</style>\n</head>")
                }
                if (remJs.isNotBlank()) {
                    doc = doc.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), "<script>\n$remJs\n</script>\n</body>")
                }
                return doc to "html"
            }

            val combinedJs = jsFiles.joinToString("\n\n") { "// $it\n${files[it]!!.content.replace("</script", "<\\/script", ignoreCase = true)}" }
            val fallbackHtml = """<!doctype html><html lang="id"><head><meta charset="UTF-8" /><meta name="viewport" content="width=device-width, initial-scale=1.0" />
$bridgeScript
<script src="https://cdn.tailwindcss.com"></script>
<style>$combinedCss</style></head>
<body class="bg-zinc-950 text-zinc-100"><div id="app"></div>
<script>$combinedJs</script></body></html>"""
            return fallbackHtml to "html"
        }

        val moduleJson = org.json.JSONObject()
        for (p in filePaths) {
            if (Regex("\\.(tsx|ts|jsx|js)$", RegexOption.IGNORE_CASE).containsMatchIn(p)) {
                moduleJson.put(p, files[p]!!.content)
            }
        }
        val entryCandidate = listOf("src/App.tsx", "src/App.jsx", "App.tsx", "App.jsx", "src/main.tsx", "src/index.tsx")
            .firstOrNull { moduleJson.has(it) } ?: moduleJson.keys().asSequence().firstOrNull().orEmpty()

        val payloadJson = org.json.JSONObject()
            .put("modules", moduleJson)
            .put("entry", entryCandidate)
            .toString()
        val payloadB64 = Base64.encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

        val bootScript = """
(function(payloadB64){
  function postBridge(type, payload){
    try {
      var msg = JSON.stringify({type:type,payload:payload});
      if(window.AdamBridge && typeof window.AdamBridge.postMessage === 'function') window.AdamBridge.postMessage(msg);
      else if(window.AdamBridge && typeof window.AdamBridge.onMessage === 'function') window.AdamBridge.onMessage(msg);
    } catch(_){}
  }
  ['log','warn','error'].forEach(function(fn){
    var orig = console[fn];
    console[fn] = function(){
      try {
        var msg = Array.prototype.slice.call(arguments).map(function(a){
          if(typeof a === 'object'){try{return JSON.stringify(a);}catch(_){return String(a);}}
          return String(a);
        }).join(' ');
        postBridge('console', {level:fn, message:msg});
      } catch(_){}
      if(orig) orig.apply(console, arguments);
    };
  });
  function showBootError(err){
    var msg = (err && (err.stack || err.message)) ? String(err.stack || err.message) : String(err);
    postBridge('build-error',{error:msg});
    var rootEl = document.getElementById('root');
    if (rootEl) {
      rootEl.innerHTML = '<div style="margin:16px;padding:16px;font-family:monospace;background:#18181b;color:#fca5a5;border:1px solid rgba(239,68,68,.4);border-radius:12px;font-size:12px;white-space:pre-wrap;"><strong style="color:#f87171;display:block;margin-bottom:6px;">Preview Build / Runtime Error</strong>'+msg.replace(/</g,'&lt;')+'</div>';
    }
  }
  window.addEventListener('error', function(ev){ showBootError(ev.error || ev.message || 'Runtime error'); });
  window.addEventListener('unhandledrejection', function(ev){ showBootError(ev.reason || 'Unhandled rejection'); });
  try {
    if (!window.React || !window.ReactDOM) throw new Error('React CDN gagal dimuat. Cek koneksi internet.');
    if (!window.Babel) throw new Error('Babel compiler CDN gagal dimuat.');
    var bin = atob(payloadB64);
    var bytes = new Uint8Array(bin.length);
    for (var i=0;i<bin.length;i++) bytes[i] = bin.charCodeAt(i);
    var parsed = JSON.parse(new TextDecoder().decode(bytes));
    var RAW_MODULES = parsed.modules || {};
    var ENTRY_PATH = parsed.entry || '';
    var CACHE = {};
    var LucideProxy = new Proxy({}, {
      get: function(_t, prop) {
        if (prop === '__esModule') return true;
        return function LucideIcon(props) {
          var p = props || {};
          var size = p.size || 18;
          var strokeWidth = p.strokeWidth || 2;
          var className = p.className || '';
          var iconMap = (window.lucide && window.lucide.icons) ? window.lucide.icons : {};
          var name = String(prop);
          var def = iconMap[name] || iconMap[name.replace(/([a-z0-9])([A-Z])/g,'$1-$2').toLowerCase()];
          if (!Array.isArray(def)) {
            return window.React.createElement('span', { className: 'inline-block shrink-0 ' + className, style: { width: size, height: size } });
          }
          var children = def.map(function(node, idx){ return window.React.createElement(node[0], Object.assign({ key: idx }, node[1] || {})); });
          return window.React.createElement('svg', Object.assign({}, p, {
            xmlns: 'http://www.w3.org/2000/svg', width: size, height: size, viewBox: '0 0 24 24',
            fill: p.fill || 'none', stroke: p.stroke || 'currentColor', strokeWidth: strokeWidth,
            strokeLinecap: 'round', strokeLinejoin: 'round', className: className
          }), children);
        };
      }
    });
    var MotionTagProxy = new Proxy({}, {
      get: function(_t, tag) {
        if (tag === '__esModule') return true;
        return window.React.forwardRef(function MotionComp(props, ref) {
          var clean = {};
          var skip = {initial:1,animate:1,exit:1,transition:1,variants:1,whileHover:1,whileTap:1,whileInView:1,viewport:1,layout:1,layoutId:1};
          for (var k in (props || {})) { if (!skip[k]) clean[k] = props[k]; }
          if (ref) clean.ref = ref;
          return window.React.createElement(String(tag), clean, props && props.children);
        });
      }
    });
    var FramerShim = {
      __esModule: true,
      motion: MotionTagProxy,
      AnimatePresence: function(props){ return window.React.createElement(window.React.Fragment, null, props && props.children); },
      useAnimation: function(){ return { start: function(){}, stop: function(){}, set: function(){} }; },
      useInView: function(){ return true; }
    };
    function resolveModulePath(fromPath, request) {
      if (!request.startsWith('.') && !request.startsWith('@/')) return null;
      var resolved = request;
      if (request.startsWith('@/')) resolved = 'src/' + request.slice(2);
      else {
        var baseParts = fromPath.split('/').slice(0, -1);
        var segs = request.split('/');
        for (var i=0;i<segs.length;i++) {
          if (!segs[i] || segs[i] === '.') continue;
          if (segs[i] === '..') baseParts.pop();
          else baseParts.push(segs[i]);
        }
        resolved = baseParts.join('/');
      }
      var cands = [resolved, resolved+'.tsx', resolved+'.ts', resolved+'.jsx', resolved+'.js', resolved+'/index.tsx', resolved+'/index.ts', resolved+'/index.jsx', resolved+'/index.js'];
      for (var j=0;j<cands.length;j++) {
        if (Object.prototype.hasOwnProperty.call(RAW_MODULES, cands[j])) return cands[j];
      }
      return null;
    }
    function loadModule(modPath) {
      if (CACHE[modPath]) return CACHE[modPath].exports;
      var code = RAW_MODULES[modPath];
      if (typeof code !== 'string') throw new Error('Module tidak ditemukan: ' + modPath);
      var mod = { exports: {} };
      CACHE[modPath] = mod;
      var transformed = window.Babel.transform(code, {
        filename: modPath,
        presets: [['env', { modules: 'commonjs' }], ['react', { runtime: 'classic' }], ['typescript', { isTSX: true, allExtensions: true }]]
      }).code;
      function localRequire(req) {
        if (req === 'react') return window.React;
        if (req === 'react-dom' || req === 'react-dom/client') return window.ReactDOM;
        if (req === 'react/jsx-runtime' || req === 'react/jsx-dev-runtime') return { jsx: window.React.createElement, jsxs: window.React.createElement, Fragment: window.React.Fragment };
        if (req === 'lucide-react') return LucideProxy;
        if (req === 'framer-motion') return FramerShim;
        if (/\.(css|scss|less)$/.test(req)) return {};
        var target = resolveModulePath(modPath, req);
        if (target) return loadModule(target);
        if (req === 'clsx' || req === 'tailwind-merge') {
          var cnFn = function() { return Array.prototype.slice.call(arguments).filter(Boolean).join(' '); };
          return { cn: cnFn, twMerge: cnFn, clsx: cnFn, default: cnFn };
        }
        if (req === 'class-variance-authority') {
          return { cva: function(base){ return function(){ return base || ''; }; } };
        }
        throw new Error('Dependency "' + req + '" memerlukan Daytona Cloud VM (file: ' + modPath + ').');
      }
      var fn = new Function('require', 'module', 'exports', 'React', 'ReactDOM', transformed);
      fn(localRequire, mod, mod.exports, window.React, window.ReactDOM);
      return mod.exports;
    }
    if (!ENTRY_PATH || !RAW_MODULES[ENTRY_PATH]) throw new Error('Entry module tidak ditemukan.');
    var entryExports = loadModule(ENTRY_PATH);
    var AppComp = entryExports.default || entryExports.App || Object.values(entryExports).find(function(v){ return typeof v === 'function'; });
    var rootEl = document.getElementById('root');
    if (!AppComp) throw new Error('Komponen root tidak ditemukan di ' + ENTRY_PATH);
    var root = window.ReactDOM.createRoot(rootEl);
    root.render(window.React.createElement(AppComp));
    postBridge('build-ok',{});
  } catch (err) {
    showBootError(err);
  }
})(${org.json.JSONObject.quote(payloadB64)});
""".trimIndent()

        val reactHtml = """<!doctype html><html lang="id"><head><meta charset="UTF-8" /><meta name="viewport" content="width=device-width, initial-scale=1.0" />
<script src="https://cdn.tailwindcss.com"></script>
<script crossorigin src="https://cdn.jsdelivr.net/npm/react@18/umd/react.production.min.js"></script>
<script crossorigin src="https://cdn.jsdelivr.net/npm/react-dom@18/umd/react-dom.production.min.js"></script>
<script src="https://cdn.jsdelivr.net/npm/@babel/standalone@7/babel.min.js"></script>
<script src="https://cdn.jsdelivr.net/npm/lucide@latest/dist/umd/lucide.min.js"></script>
<style>html,body,#root{min-height:100%;height:100%;}body{margin:0;font-family:Inter,system-ui,-apple-system,sans-serif;}$combinedCss</style></head>
<body class="bg-zinc-950 text-zinc-100 antialiased"><div id="root"></div>
<script>$bootScript</script></body></html>"""
        return reactHtml to "react-tsx"
    }

    fun scaffoldRunnableProjectFiles(
        rawFiles: Map<String, WorkspaceFile>,
        projectTitle: String?,
        port: Int = 5173,
    ): List<Pair<String, String>> {
        val safePort = port.coerceIn(1024, 65535)
        val resultMap = LinkedHashMap<String, String>()
        rawFiles.values.forEach { resultMap[it.path] = it.content }
        val keys = resultMap.keys.toList()
        val hasReact = keys.any { Regex("\\.(tsx|jsx)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val slug = (projectTitle ?: "adam-emergent-app")
            .lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .trim('-')
            .ifBlank { "adam-emergent-app" }

        if (hasReact) {
            if (!resultMap.containsKey("package.json")) {
                resultMap["package.json"] = """
{
  "name": "$slug",
  "private": true,
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "dev": "vite --host 0.0.0.0 --port $safePort",
    "build": "tsc --noEmit && vite build",
    "preview": "vite preview --host 0.0.0.0 --port $safePort"
  },
  "dependencies": {
    "react": "^18.3.1",
    "react-dom": "^18.3.1",
    "lucide-react": "^0.469.0",
    "clsx": "^2.1.1",
    "tailwind-merge": "^2.5.4"
  },
  "devDependencies": {
    "@types/node": "^22.9.0",
    "@types/react": "^18.3.12",
    "@types/react-dom": "^18.3.1",
    "@vitejs/plugin-react": "^4.3.4",
    "autoprefixer": "^10.4.20",
    "postcss": "^8.4.49",
    "tailwindcss": "^3.4.15",
    "typescript": "^5.6.3",
    "vite": "^5.4.14"
  }
}
""".trimIndent() + "\n"
            }
            if (!resultMap.containsKey("vite.config.ts") && !resultMap.containsKey("vite.config.js")) {
                resultMap["vite.config.ts"] = """import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'path';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: {
    host: '0.0.0.0',
    port: $safePort,
    allowedHosts: true,
  },
  preview: {
    host: '0.0.0.0',
    port: $safePort,
    allowedHosts: true,
  },
});
"""
            }
            if (!resultMap.containsKey("tsconfig.json")) {
                resultMap["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2020",
    "useDefineForClassFields": true,
    "lib": ["ES2020", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "resolveJsonModule": true,
    "isolatedModules": true,
    "noEmit": true,
    "jsx": "react-jsx",
    "strict": false,
    "baseUrl": ".",
    "paths": {
      "@/*": ["./src/*"]
    }
  },
  "include": ["src", "App.tsx", "App.jsx"]
}
"""
            }
            if (!resultMap.containsKey("tailwind.config.js") && !resultMap.containsKey("tailwind.config.ts")) {
                resultMap["tailwind.config.js"] = """/** @type {import('tailwindcss').Config} */
export default {
  content: [
    "./index.html",
    "./*.{js,ts,jsx,tsx}",
    "./src/**/*.{js,ts,jsx,tsx}",
  ],
  theme: {
    extend: {},
  },
  plugins: [],
};
"""
            }
            if (!resultMap.containsKey("postcss.config.js") && !resultMap.containsKey("postcss.config.cjs")) {
                resultMap["postcss.config.js"] = """export default {
  plugins: {
    tailwindcss: {},
    autoprefixer: {},
  },
};
"""
            }
            if (!resultMap.containsKey("src/index.css") && !resultMap.containsKey("src/styles.css") && !resultMap.containsKey("index.css")) {
                resultMap["src/index.css"] = """@tailwind base;
@tailwind components;
@tailwind utilities;

:root {
  color-scheme: dark;
}

body {
  margin: 0;
  font-family: Inter, system-ui, -apple-system, sans-serif;
}
"""
            }
            if (!resultMap.containsKey("index.html")) {
                resultMap["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>${projectTitle ?: "Emergent App"}</title>
  </head>
  <body class="bg-zinc-950 text-zinc-100 antialiased">
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
"""
            }
            if (!resultMap.containsKey("src/main.tsx") && !resultMap.containsKey("src/main.jsx")) {
                val appImport = when {
                    resultMap.containsKey("src/App.tsx") || resultMap.containsKey("src/App.jsx") -> "./App"
                    else -> "../App"
                }
                val cssImport = when {
                    resultMap.containsKey("src/index.css") -> "import './index.css';\n"
                    resultMap.containsKey("src/styles.css") -> "import './styles.css';\n"
                    resultMap.containsKey("index.css") -> "import '../index.css';\n"
                    else -> ""
                }
                resultMap["src/main.tsx"] = """import React from 'react';
import ReactDOM from 'react-dom/client';
${cssImport}import App from '$appImport';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
"""
            }
        } else if (!resultMap.containsKey("package.json")) {
            resultMap["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
        }

        if (!resultMap.containsKey("README.md")) {
            resultMap["README.md"] = "# ${projectTitle ?: "Emergent App"}\n\nDibangun dengan Adam Studio Android (Emergent E1).\n\n```bash\nnpm install\nnpm run dev\n```\n"
        }

        return resultMap.entries.sortedBy { it.key }.map { it.key to it.value }
    }

    fun buildProjectZipBytes(
        files: Map<String, WorkspaceFile>,
        projectTitle: String?,
    ): ByteArray {
        val entries = scaffoldRunnableProjectFiles(files, projectTitle)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                val lowerExt = path.substringAfterLast('.', "").lowercase()
                val isImageDataUri = lowerExt in setOf("png", "jpg", "jpeg", "webp", "gif") &&
                    content.startsWith("data:image/", ignoreCase = true) &&
                    content.contains(";base64,", ignoreCase = true)
                val entryBytes = if (isImageDataUri) {
                    val b64Payload = content.substringAfter(";base64,", "")
                    runCatching { Base64.decode(b64Payload, Base64.DEFAULT) }
                        .getOrElse { content.toByteArray(StandardCharsets.UTF_8) }
                } else {
                    content.toByteArray(StandardCharsets.UTF_8)
                }
                zos.write(entryBytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    fun initProjectTemplate(
        ws: VirtualWorkspace,
        template: String,
        projectTitle: String?,
        port: Int = 5173,
        extraDependencies: List<String> = emptyList(),
        overwrite: Boolean = false,
    ): Pair<VirtualWorkspace, List<String>> {
        val safePort = port.coerceIn(1024, 65535)
        val normTemplate = template.trim().lowercase().ifBlank { "vite-react-ts" }
        val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Emergent App"
        val slug = title
            .lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .trim('-')
            .ifBlank { "adam-emergent-app" }

        val templateFiles = LinkedHashMap<String, String>()
        when (normTemplate) {
            "vite-vanilla-ts", "vite-ts", "vanilla-ts" -> {
                val pkg = org.json.JSONObject()
                    .put("name", slug)
                    .put("private", true)
                    .put("version", "0.1.0")
                    .put("type", "module")
                    .put(
                        "scripts",
                        org.json.JSONObject()
                            .put("dev", "vite --host 0.0.0.0 --port $safePort")
                            .put("build", "tsc && vite build")
                            .put("preview", "vite preview --host 0.0.0.0 --port $safePort"),
                    )
                    .put(
                        "devDependencies",
                        org.json.JSONObject()
                            .put("typescript", "^5.6.3")
                            .put("vite", "^5.4.14"),
                    )
                if (extraDependencies.isNotEmpty()) {
                    val deps = org.json.JSONObject()
                    extraDependencies.forEach { raw ->
                        val (name, ver) = parseNpmPackageSpec(raw)
                        if (name.isNotBlank()) deps.put(name, ver)
                    }
                    if (deps.length() > 0) pkg.put("dependencies", deps)
                }
                templateFiles["package.json"] = pkg.toString(2) + "\n"
                templateFiles["vite.config.ts"] = """import { defineConfig } from 'vite';

export default defineConfig({
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
"""
                templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2020",
    "useDefineForClassFields": true,
    "module": "ESNext",
    "lib": ["ES2020", "DOM", "DOM.Iterable"],
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "noEmit": true,
    "strict": true
  },
  "include": ["src"]
}
"""
                templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>$title</title>
  </head>
  <body>
    <div id="app"></div>
    <script type="module" src="/src/main.ts"></script>
  </body>
</html>
"""
                templateFiles["src/style.css"] = """* { box-sizing: border-box; }
body { margin: 0; font-family: Inter, system-ui, sans-serif; background: #09090b; color: #f4f4f5; }
"""
                templateFiles["src/main.ts"] = """import './style.css';

const app = document.querySelector<HTMLDivElement>('#app');
if (app) {
  app.innerHTML = `<main style="padding:2rem;"><h1>$title</h1></main>`;
}
"""
            }

            "nextjs-app", "nextjs", "next" -> {
                val deps = org.json.JSONObject()
                    .put("next", "^15.1.0")
                    .put("react", "^19.0.0")
                    .put("react-dom", "^19.0.0")
                    .put("lucide-react", "^0.469.0")
                extraDependencies.forEach { raw ->
                    val (name, ver) = parseNpmPackageSpec(raw)
                    if (name.isNotBlank()) deps.put(name, ver)
                }
                val pkg = org.json.JSONObject()
                    .put("name", slug)
                    .put("private", true)
                    .put("version", "0.1.0")
                    .put(
                        "scripts",
                        org.json.JSONObject()
                            .put("dev", "next dev -H 0.0.0.0 -p $safePort")
                            .put("build", "next build")
                            .put("start", "next start -H 0.0.0.0 -p $safePort"),
                    )
                    .put("dependencies", deps)
                    .put(
                        "devDependencies",
                        org.json.JSONObject()
                            .put("@types/node", "^22.9.0")
                            .put("@types/react", "^19.0.0")
                            .put("@types/react-dom", "^19.0.0")
                            .put("autoprefixer", "^10.4.20")
                            .put("postcss", "^8.4.49")
                            .put("tailwindcss", "^3.4.15")
                            .put("typescript", "^5.6.3"),
                    )
                templateFiles["package.json"] = pkg.toString(2) + "\n"
                templateFiles["next.config.mjs"] = """/** @type {import('next').NextConfig} */
const nextConfig = {};
export default nextConfig;
"""
                templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2017",
    "lib": ["dom", "dom.iterable", "esnext"],
    "allowJs": true,
    "skipLibCheck": true,
    "strict": false,
    "noEmit": true,
    "esModuleInterop": true,
    "module": "esnext",
    "moduleResolution": "bundler",
    "resolveJsonModule": true,
    "isolatedModules": true,
    "jsx": "preserve",
    "incremental": true,
    "plugins": [{ "name": "next" }],
    "paths": { "@/*": ["./src/*"] }
  },
  "include": ["next-env.d.ts", "**/*.ts", "**/*.tsx", ".next/types/**/*.ts"],
  "exclude": ["node_modules"]
}
"""
                templateFiles["tailwind.config.ts"] = """import type { Config } from 'tailwindcss';

const config: Config = {
  content: ['./src/**/*.{js,ts,jsx,tsx,mdx}'],
  theme: { extend: {} },
  plugins: [],
};
export default config;
"""
                templateFiles["postcss.config.js"] = """export default {
  plugins: { tailwindcss: {}, autoprefixer: {} },
};
"""
                templateFiles["src/app/globals.css"] = """@tailwind base;
@tailwind components;
@tailwind utilities;
"""
                templateFiles["src/app/layout.tsx"] = """import type { Metadata } from 'next';
import './globals.css';

export const metadata: Metadata = {
  title: '$title',
  description: 'Built with Adam Studio Workspace',
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="id" className="dark">
      <body className="bg-zinc-950 text-zinc-100 antialiased">{children}</body>
    </html>
  );
}
"""
                templateFiles["src/app/page.tsx"] = """export default function HomePage() {
  return (
    <main className="min-h-screen p-8">
      <h1 className="text-2xl font-bold">$title</h1>
    </main>
  );
}
"""
            }

            "node-express-api", "express", "node-api" -> {
                val deps = org.json.JSONObject()
                    .put("express", "^4.21.1")
                    .put("cors", "^2.8.5")
                extraDependencies.forEach { raw ->
                    val (name, ver) = parseNpmPackageSpec(raw)
                    if (name.isNotBlank()) deps.put(name, ver)
                }
                val pkg = org.json.JSONObject()
                    .put("name", slug)
                    .put("private", true)
                    .put("version", "0.1.0")
                    .put("type", "module")
                    .put(
                        "scripts",
                        org.json.JSONObject()
                            .put("dev", "tsx watch src/server.ts")
                            .put("build", "tsc")
                            .put("start", "node dist/server.js"),
                    )
                    .put("dependencies", deps)
                    .put(
                        "devDependencies",
                        org.json.JSONObject()
                            .put("@types/cors", "^2.8.17")
                            .put("@types/express", "^5.0.0")
                            .put("@types/node", "^22.9.0")
                            .put("tsx", "^4.19.2")
                            .put("typescript", "^5.6.3"),
                    )
                templateFiles["package.json"] = pkg.toString(2) + "\n"
                templateFiles["tsconfig.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "outDir": "dist",
    "rootDir": "src",
    "strict": true,
    "esModuleInterop": true,
    "skipLibCheck": true
  },
  "include": ["src"]
}
"""
                templateFiles["src/server.ts"] = """import express from 'express';
import cors from 'cors';

const app = express();
const port = Number(process.env.PORT || $safePort);

app.use(cors());
app.use(express.json());

app.get('/health', (_req, res) => {
  res.json({ ok: true, service: '$slug' });
});

app.listen(port, '0.0.0.0', () => {
  console.log('Server listening on http://0.0.0.0:' + port);
});
"""
            }

            "static-html", "html", "vanilla" -> {
                templateFiles["package.json"] = """{"name":"$slug","private":true,"version":"0.1.0","scripts":{"dev":"npx -y serve -l tcp://0.0.0.0:$safePort .","build":"echo 'Static HTML ready'"}}""" + "\n"
                templateFiles["index.html"] = """<!doctype html>
<html lang="id">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>$title</title>
    <link rel="stylesheet" href="./styles.css" />
  </head>
  <body>
    <main id="app">
      <h1>$title</h1>
    </main>
    <script src="./app.js"></script>
  </body>
</html>
"""
                templateFiles["styles.css"] = """* { box-sizing: border-box; }
body { margin: 0; font-family: Inter, system-ui, sans-serif; background: #09090b; color: #f4f4f5; }
"""
                templateFiles["app.js"] = """document.addEventListener('DOMContentLoaded', () => {
  console.log('$slug initialized');
});
"""
            }

            else -> {
                // Default: vite-react-ts with Tailwind & Lucide pre-wired
                val deps = org.json.JSONObject()
                    .put("react", "^18.3.1")
                    .put("react-dom", "^18.3.1")
                    .put("lucide-react", "^0.469.0")
                    .put("clsx", "^2.1.1")
                    .put("tailwind-merge", "^2.5.4")
                extraDependencies.forEach { raw ->
                    val (name, ver) = parseNpmPackageSpec(raw)
                    if (name.isNotBlank()) deps.put(name, ver)
                }
                val baseScaffold = scaffoldRunnableProjectFiles(
                    rawFiles = mapOf(
                        "src/App.tsx" to WorkspaceFile(
                            path = "src/App.tsx",
                            content = """import React from 'react';

export default function App() {
  return (
    <main className="min-h-screen bg-zinc-950 text-zinc-100 flex items-center justify-center p-6">
      <div className="text-center space-y-2">
        <h1 className="text-2xl font-bold">$title</h1>
        <p className="text-sm text-zinc-400">Vite + React + TypeScript workspace siap dikembangkan.</p>
      </div>
    </main>
  );
}
""",
                            language = "tsx",
                        ),
                    ),
                    projectTitle = title,
                    port = safePort,
                )
                baseScaffold.forEach { (p, c) -> templateFiles[p] = c }
                if (extraDependencies.isNotEmpty() && templateFiles.containsKey("package.json")) {
                    runCatching {
                        val pkgObj = org.json.JSONObject(templateFiles["package.json"]!!)
                        pkgObj.put("dependencies", deps)
                        templateFiles["package.json"] = pkgObj.toString(2) + "\n"
                    }
                }
            }
        }

        if (!templateFiles.containsKey("README.md")) {
            templateFiles["README.md"] = "# $title\n\nDibangun dengan Adam Studio Android.\n"
        }

        var nextWs = ws
        val addedPaths = mutableListOf<String>()
        for ((rawPath, content) in templateFiles) {
            val clean = normalizeWorkspacePath(rawPath)
            if (clean.isBlank()) continue
            if (overwrite || !nextWs.files.containsKey(clean)) {
                nextWs = upsertWorkspaceFile(nextWs, clean, content)
                addedPaths.add(clean)
            }
        }
        return nextWs to addedPaths
    }

    private fun parseNpmPackageSpec(spec: String): Pair<String, String> {
        val trimmed = spec.trim()
        if (trimmed.isBlank()) return "" to ""
        val atIdx = trimmed.lastIndexOf('@')
        return if (atIdx > 0) {
            trimmed.substring(0, atIdx).trim() to trimmed.substring(atIdx + 1).trim().ifBlank { "latest" }
        } else {
            trimmed to "latest"
        }
    }
}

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
