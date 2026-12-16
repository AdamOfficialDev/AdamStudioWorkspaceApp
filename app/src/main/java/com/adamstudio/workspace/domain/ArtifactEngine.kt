package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.ArtifactItem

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
                    val themeScript = "<script>(function(){try{var d=document.documentElement,dark=$isDarkBg;d.classList.toggle('dark',dark);d.classList.toggle('light',!dark);d.setAttribute('data-theme',dark?'dark':'light');d.style.colorScheme=dark?'dark':'light';}catch(_){}})();</script>"
                    val headMatch = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(content)
                    if (headMatch != null) {
                        content.replaceRange(headMatch.range, "${headMatch.value}\n$themeScript\n$bridgeScript")
                    } else {
                        "$themeScript\n$bridgeScript\n$content"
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
