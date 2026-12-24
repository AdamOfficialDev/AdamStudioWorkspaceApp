package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.ArtifactItem
import org.json.JSONObject

object ArtifactEngine {
    private val previewableLangs = setOf("html", "htm", "svg", "markdown", "md", "mermaid", "reanimate", "remotion")
    private val nodeBackendPattern = Regex(
        """\b(?:require\s*\(|module\.exports|process\.env|import\s+.+\s+from\s+['"]node:|express\s*\()"""
    )
    private val remotionSignalPattern = Regex(
        """from\s+['"](?:remotion|@remotion/[^'"]+)['"]|useCurrentFrame\s*\(|useVideoConfig\s*\(|<AbsoluteFill\b|<Composition\b|registerRoot\s*\("""
    )
    private val markdownCodeFenceRegex = Regex("""```([\w-]*)\n([\s\S]*?)```""")
    private val closingHeadRegex = Regex("</head>", RegexOption.IGNORE_CASE)
    private val closingBodyRegex = Regex("</body>", RegexOption.IGNORE_CASE)

    fun isRemotionCode(language: String, code: String): Boolean {
        val norm = language.lowercase()
        if (norm == "reanimate" || norm == "remotion") return true
        if (norm in setOf("tsx", "jsx", "ts", "js", "typescript", "javascript")) {
            return remotionSignalPattern.containsMatchIn(code)
        }
        return false
    }

    fun detectArtifactKind(language: String): String = detectArtifactKind(language, "")

    fun detectArtifactKind(language: String, code: String): String {
        val norm = language.lowercase()
        if (isRemotionCode(norm, code)) return "reanimate"
        return when (norm) {
            "html", "htm" -> "html"
            "svg" -> "svg"
            "markdown", "md" -> "markdown"
            "mermaid" -> "mermaid"
            else -> "code"
        }
    }

    private fun hasAtLeastLines(text: String, targetLines: Int): Boolean {
        if (targetLines <= 1) return true
        var lines = 1
        var idx = text.indexOf('\n')
        while (idx >= 0) {
            lines += 1
            if (lines >= targetLines) return true
            idx = text.indexOf('\n', idx + 1)
        }
        return false
    }

    fun isArtifactCandidate(language: String, code: String): Boolean {
        val norm = language.lowercase()
        if ((previewableLangs.contains(norm) || isRemotionCode(norm, code)) && code.trim().length > 20) return true
        return hasAtLeastLines(code, 8)
    }

    fun extractArtifactsFromMarkdown(messageId: String, markdown: String): List<ArtifactItem> {
        val firstFence = markdown.indexOf("```")
        if (firstFence < 0 || markdown.indexOf("```", firstFence + 3) < 0) return emptyList()
        val items = mutableListOf<ArtifactItem>()
        val htmlBlocks = mutableListOf<String>()
        val cssBlocks = mutableListOf<String>()
        val jsBlocks = mutableListOf<String>()
        var index = 0

        for (match in markdownCodeFenceRegex.findAll(markdown)) {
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
            val kind = detectArtifactKind(language, content)
            val title = when (kind) {
                "reanimate" -> if (language in setOf("tsx", "jsx", "ts", "js", "remotion")) {
                    "Remotion Reel #$index"
                } else {
                    "Reanimate Motion #$index"
                }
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
                output = if (closingHeadRegex.containsMatchIn(output)) {
                    output.replaceFirst(closingHeadRegex, "$styleTag\n</head>")
                } else {
                    "$styleTag\n$output"
                }
            }
            if (combinedJs.isNotBlank()) {
                val scriptTag = "<script>\n$combinedJs\n</script>"
                output = if (closingBodyRegex.containsMatchIn(output)) {
                    output.replaceFirst(closingBodyRegex, "$scriptTag\n</body>")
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
    boxEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #8b5cf6;background:rgba(139,92,246,0.16);border-radius:6px;display:none;';
    labelEl = document.createElement('div');
    labelEl.setAttribute('data-adam-inspector', 'true');
    labelEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;background:#7c3aed;color:#fff;font:600 10px/1.2 monospace;padding:3px 6px;border-radius:4px;display:none;';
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
            "reanimate" -> buildReanimatePlayerHtml(artifact, isDarkBg, bridgeScript)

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
                val escaped = JSONObject.quote(artifact.content)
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

    private fun buildReanimatePlayerHtml(
        artifact: ArtifactItem,
        isDarkBg: Boolean,
        bridgeScript: String,
    ): String {
        val raw = artifact.content.trim()
        val isHtmlMotion = Regex("""^\s*(?:<!doctype|<html|<div|<style|<canvas|<svg)""", RegexOption.IGNORE_CASE).containsMatchIn(raw)
        if (isHtmlMotion) {
            val themeScript = "<script>(function(){try{var d=document.documentElement,dark=$isDarkBg;d.classList.toggle('dark',dark);d.classList.toggle('light',!dark);d.setAttribute('data-theme',dark?'dark':'light');}catch(_){}})();</script>"
            if (Regex("<html[\\s>]|<!doctype", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
                val headMatch = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(raw)
                return if (headMatch != null) {
                    raw.replaceRange(headMatch.range, "${headMatch.value}\n$themeScript\n$bridgeScript")
                } else {
                    "$themeScript\n$bridgeScript\n$raw"
                }
            }
        }

        val bg = if (isDarkBg) "#09090D" else "#F4F4F8"
        val panelBg = if (isDarkBg) "#12121A" else "#FFFFFF"
        val border = if (isDarkBg) "rgba(255,255,255,0.10)" else "rgba(15,23,42,0.10)"
        val text = if (isDarkBg) "#F8FAFC" else "#0F172A"
        val muted = if (isDarkBg) "#94A3B8" else "#64748B"
        val sourceJson = JSONObject.quote(artifact.content)

        return """<!doctype html>
<html>
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
<style>
  :root {
    --bg: $bg;
    --panel: $panelBg;
    --border: $border;
    --text: $text;
    --muted: $muted;
    --accent: #8b5cf6;
    --accentSoft: rgba(139,92,246,0.16);
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%; overflow: hidden;
    background: var(--bg); color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Inter", "Segoe UI", Roboto, sans-serif;
  }
  .studio-root {
    display: flex; flex-direction: column; width: 100%; height: 100%;
    background: radial-gradient(circle at 50% 18%, rgba(139,92,246,0.14), transparent 60%), var(--bg);
  }
  .hud-top {
    display: flex; align-items: center; justify-content: space-between; gap: 6px;
    padding: 8px 10px; background: var(--panel); border-bottom: 1px solid var(--border);
    overflow-x: auto; flex-shrink: 0;
  }
  .hud-group { display: flex; align-items: center; gap: 5px; flex-shrink: 0; }
  .pill {
    border: 1px solid var(--border); background: transparent; color: var(--muted);
    border-radius: 999px; padding: 5px 9px; font-size: 11px; font-weight: 600;
    cursor: pointer; white-space: nowrap; transition: all .15s ease;
  }
  .pill.active {
    background: var(--accentSoft); border-color: rgba(139,92,246,0.65); color: #c4b5fd;
  }
  .brand-dot {
    width: 7px; height: 7px; border-radius: 999px; background: var(--accent);
    box-shadow: 0 0 8px var(--accent); display: inline-block; margin-right: 4px;
  }
  .stage-area {
    flex: 1; min-height: 0; position: relative; display: flex;
    align-items: center; justify-content: center; padding: 10px;
    background-image: radial-gradient(rgba(148,163,184,0.16) 1px, transparent 1px);
    background-size: 18px 18px;
  }
  .video-frame {
    position: relative; overflow: hidden; border-radius: 18px;
    background: #050509; box-shadow: 0 18px 48px rgba(0,0,0,0.45), 0 0 0 1px rgba(255,255,255,0.12);
    transform-origin: center center;
  }
  .comp-mount {
    position: absolute; top: 0; left: 0; transform-origin: 0 0; overflow: hidden;
  }
  .safezone-overlay {
    position: absolute; inset: 0; pointer-events: none; z-index: 50; display: none;
  }
  .safezone-overlay.visible { display: block; }
  .sz-right {
    position: absolute; right: 10px; bottom: 84px; display: flex; flex-direction: column;
    align-items: center; gap: 12px; opacity: 0.78;
  }
  .sz-icon {
    width: 30px; height: 30px; border-radius: 999px;
    background: rgba(15,23,42,0.52); border: 1px solid rgba(255,255,255,0.28);
    display: grid; place-items: center; color: #fff; font-size: 13px;
  }
  .sz-bottom {
    position: absolute; left: 10px; right: 56px; bottom: 12px;
    padding: 8px 10px; border-radius: 10px;
    border: 1px dashed rgba(244,63,94,0.55); background: rgba(0,0,0,0.28);
    color: rgba(255,255,255,0.84); font-size: 10px; line-height: 1.35;
  }
  .sz-top {
    position: absolute; top: 10px; left: 12px; right: 12px; height: 24px;
    border-bottom: 1px dashed rgba(139,92,246,0.45);
    color: rgba(196,181,253,0.75); font-size: 9px; font-family: monospace;
    display: flex; align-items: center; justify-content: space-between;
  }
  .status-banner {
    position: absolute; top: 14px; left: 50%; transform: translateX(-50%);
    background: rgba(15,23,42,0.92); color: #e2e8f0; border: 1px solid rgba(139,92,246,0.5);
    padding: 6px 12px; border-radius: 999px; font-size: 11px; z-index: 80;
    display: none; white-space: nowrap;
  }
  .error-box {
    position: absolute; inset: 16px; padding: 14px; border-radius: 12px;
    background: rgba(24,10,16,0.94); border: 1px solid rgba(244,63,94,0.45);
    color: #fda4af; font-family: monospace; font-size: 11.5px; overflow: auto;
    white-space: pre-wrap; z-index: 70; display: none;
  }
  .transport {
    background: var(--panel); border-top: 1px solid var(--border);
    padding: 8px 10px 10px; display: flex; flex-direction: column; gap: 6px; flex-shrink: 0;
  }
  .scenes-row {
    display: flex; gap: 5px; overflow-x: auto; padding-bottom: 2px;
  }
  .scenes-row:empty { display: none; }
  .scene-chip {
    border: 1px solid var(--border); background: rgba(139,92,246,0.08);
    color: var(--text); border-radius: 8px; padding: 3px 8px; font-size: 10px;
    font-weight: 600; cursor: pointer; white-space: nowrap;
  }
  .scene-chip.active {
    background: var(--accent); border-color: var(--accent); color: #fff;
  }
  .controls-row {
    display: flex; align-items: center; gap: 8px;
  }
  .play-btn {
    width: 34px; height: 34px; border-radius: 999px; border: none;
    background: var(--accent); color: #fff; font-size: 13px; font-weight: 700;
    cursor: pointer; display: grid; place-items: center; flex-shrink: 0;
  }
  .mini-btn {
    height: 30px; min-width: 30px; padding: 0 8px; border-radius: 8px;
    border: 1px solid var(--border); background: transparent; color: var(--text);
    font-size: 11px; font-weight: 600; cursor: pointer; flex-shrink: 0;
  }
  .mini-btn.active { background: var(--accentSoft); border-color: var(--accent); color: #c4b5fd; }
  .scrubber {
    flex: 1; min-width: 60px; accent-color: #8b5cf6; cursor: pointer;
  }
  .time-readout {
    font-family: monospace; font-size: 10.5px; color: var(--muted); white-space: nowrap;
  }
</style>
$bridgeScript
</head>
<body>
<div class="studio-root">
  <div class="hud-top">
    <div class="hud-group">
      <span class="pill active" style="cursor:default;"><span class="brand-dot"></span>Reanimate</span>
      <button class="pill active" data-aspect="9:16">9:16</button>
      <button class="pill" data-aspect="16:9">16:9</button>
      <button class="pill" data-aspect="1:1">1:1</button>
      <button class="pill" data-aspect="4:5">4:5</button>
    </div>
    <div class="hud-group">
      <button class="pill active" id="btnAudio">Audio</button>
      <button class="pill" id="btnSafeZone">Safe Zone</button>
      <button class="pill" id="btnFps">30fps</button>
    </div>
  </div>

  <div class="stage-area" id="stageArea">
    <div class="status-banner" id="statusBanner"></div>
    <div class="video-frame" id="videoFrame">
      <div class="comp-mount" id="compMount"></div>
      <div class="safezone-overlay" id="safeZone">
        <div class="sz-top"><span>TIKTOK / REELS SAFE ZONE</span><span>HUD GUIDE</span></div>
        <div class="sz-right">
          <div class="sz-icon">&#9829;</div>
          <div class="sz-icon">&#9993;</div>
          <div class="sz-icon">&#9733;</div>
          <div class="sz-icon">&#8618;</div>
        </div>
        <div class="sz-bottom">Area Caption & Audio TikTok/Reels — hindari menaruh teks penting di zona merah ini.</div>
      </div>
      <div class="error-box" id="errorBox"></div>
    </div>
  </div>

  <div class="transport">
    <div class="scenes-row" id="scenesRow"></div>
    <div class="controls-row">
      <button class="play-btn" id="btnPlay" aria-label="Play or Pause">&#10074;&#10074;</button>
      <button class="mini-btn" id="btnRestart" aria-label="Restart">|&laquo;</button>
      <input type="range" class="scrubber" id="scrubber" min="0" max="179" value="0" />
      <span class="time-readout" id="timeReadout">F 000/180</span>
      <button class="mini-btn" id="btnSpeed">1x</button>
      <button class="mini-btn active" id="btnLoop">Loop</button>
    </div>
  </div>
</div>

<script src="https://cdn.jsdelivr.net/npm/react@18.3.1/umd/react.production.min.js" crossorigin></script>
<script src="https://cdn.jsdelivr.net/npm/react-dom@18.3.1/umd/react-dom.production.min.js" crossorigin></script>
<script src="https://cdn.jsdelivr.net/npm/@babel/standalone@7.26.4/babel.min.js" crossorigin></script>
<script>
(function() {
  var RAW_CODE = $sourceJson;
  var stageArea = document.getElementById('stageArea');
  var videoFrame = document.getElementById('videoFrame');
  var compMount = document.getElementById('compMount');
  var errorBox = document.getElementById('errorBox');
  var statusBanner = document.getElementById('statusBanner');
  var scenesRow = document.getElementById('scenesRow');
  var scrubber = document.getElementById('scrubber');
  var timeReadout = document.getElementById('timeReadout');
  var btnPlay = document.getElementById('btnPlay');
  var btnRestart = document.getElementById('btnRestart');
  var btnSpeed = document.getElementById('btnSpeed');
  var btnLoop = document.getElementById('btnLoop');
  var btnSafeZone = document.getElementById('btnSafeZone');
  var btnAudio = document.getElementById('btnAudio');
  var btnFps = document.getElementById('btnFps');
  var safeZone = document.getElementById('safeZone');

  var ASPECTS = {
    '9:16': { w: 1080, h: 1920 },
    '16:9': { w: 1920, h: 1080 },
    '1:1':  { w: 1080, h: 1080 },
    '4:5':  { w: 1080, h: 1350 }
  };

  var state = {
    frame: 0,
    fps: 30,
    durationInFrames: 180,
    aspect: '9:16',
    playing: true,
    loop: true,
    muted: false,
    speed: 1,
    scenes: []
  };

  function showError(msg) {
    errorBox.style.display = 'block';
    errorBox.textContent = msg;
    console.error(msg);
  }

  function flashBanner(msg) {
    statusBanner.textContent = msg;
    statusBanner.style.display = 'block';
    clearTimeout(flashBanner._t);
    flashBanner._t = setTimeout(function() { statusBanner.style.display = 'none'; }, 2200);
  }

  function extractStaticMeta(code) {
    var fpsMatch = code.match(/\bfps\s*[:=]\s*(\d+)/);
    var durMatch = code.match(/\bdurationInFrames\s*[:=]\s*(\d+)/);
    var aspectMatch = code.match(/defaultAspect\s*[:=]\s*['"](9:16|16:9|1:1|4:5)['"]/);
    var wMatch = code.match(/\bwidth\s*[:=]\s*(\d+)/);
    var hMatch = code.match(/\bheight\s*[:=]\s*(\d+)/);
    if (fpsMatch) state.fps = Math.max(12, Math.min(60, Number(fpsMatch[1]) || 30));
    if (durMatch) state.durationInFrames = Math.max(30, Math.min(3600, Number(durMatch[1]) || 180));
    if (aspectMatch && ASPECTS[aspectMatch[1]]) {
      state.aspect = aspectMatch[1];
    } else if (wMatch && hMatch) {
      var w = Number(wMatch[1]), h = Number(hMatch[1]);
      if (w > h) state.aspect = '16:9';
      else if (w === h) state.aspect = '1:1';
      else if (Math.abs(w / h - 0.8) < 0.05) state.aspect = '4:5';
      else state.aspect = '9:16';
    }
    var seqRegex = /<Sequence\b[^>]*\bfrom=\{(\d+)\}[^>]*>/g;
    var scenes = [];
    var m;
    while ((m = seqRegex.exec(code)) !== null) {
      var tag = m[0];
      var nameMatch = tag.match(/\bname=['"]([^'"]+)['"]/);
      var fromFrame = Number(m[1]) || 0;
      scenes.push({
        name: nameMatch ? nameMatch[1] : ('Scene ' + (scenes.length + 1)),
        from: fromFrame
      });
    }
    scenes.sort(function(a, b) { return a.from - b.from; });
    state.scenes = scenes;
  }

  function layoutStage() {
    var rect = stageArea.getBoundingClientRect();
    var dim = ASPECTS[state.aspect] || ASPECTS['9:16'];
    var availW = Math.max(120, rect.width - 20);
    var availH = Math.max(160, rect.height - 20);
    var scale = Math.min(availW / dim.w, availH / dim.h);
    var drawW = Math.round(dim.w * scale);
    var drawH = Math.round(dim.h * scale);
    videoFrame.style.width = drawW + 'px';
    videoFrame.style.height = drawH + 'px';
    compMount.style.width = dim.w + 'px';
    compMount.style.height = dim.h + 'px';
    compMount.style.transform = 'scale(' + scale + ')';
  }

  function syncHud() {
    scrubber.max = String(Math.max(1, state.durationInFrames - 1));
    scrubber.value = String(Math.floor(state.frame));
    var fStr = String(Math.floor(state.frame)).padStart(3, '0');
    var dStr = String(state.durationInFrames).padStart(3, '0');
    var sec = (state.frame / state.fps).toFixed(1);
    timeReadout.textContent = 'F ' + fStr + '/' + dStr + ' (' + sec + 's)';
    btnPlay.innerHTML = state.playing ? '&#10074;&#10074;' : '&#9654;';
    btnFps.textContent = state.fps + 'fps';
    document.querySelectorAll('[data-aspect]').forEach(function(btn) {
      btn.classList.toggle('active', btn.getAttribute('data-aspect') === state.aspect);
    });
    var chips = scenesRow.querySelectorAll('.scene-chip');
    var activeIdx = -1;
    state.scenes.forEach(function(sc, idx) {
      if (state.frame >= sc.from) activeIdx = idx;
    });
    chips.forEach(function(ch, idx) {
      ch.classList.toggle('active', idx === activeIdx);
    });
  }

  function buildSceneChips() {
    scenesRow.innerHTML = '';
    state.scenes.forEach(function(sc) {
      var btn = document.createElement('button');
      btn.className = 'scene-chip';
      btn.textContent = sc.name + ' (' + sc.from + 'f)';
      btn.onclick = function() {
        state.frame = sc.from;
        syncHud();
        if (window.__renderFrame) window.__renderFrame(state.frame);
      };
      scenesRow.appendChild(btn);
    });
  }

  document.querySelectorAll('[data-aspect]').forEach(function(btn) {
    btn.onclick = function() {
      state.aspect = btn.getAttribute('data-aspect');
      layoutStage();
      syncHud();
      if (window.__renderFrame) window.__renderFrame(state.frame);
    };
  });
  btnSafeZone.onclick = function() {
    var on = !safeZone.classList.contains('visible');
    safeZone.classList.toggle('visible', on);
    btnSafeZone.classList.toggle('active', on);
  };
  btnAudio.onclick = function() {
    state.muted = !state.muted;
    btnAudio.classList.toggle('active', !state.muted);
    btnAudio.textContent = state.muted ? 'Muted' : 'Audio';
  };
  btnFps.onclick = function() {
    state.fps = state.fps === 30 ? 60 : 30;
    syncHud();
  };
  btnPlay.onclick = function() {
    state.playing = !state.playing;
    syncHud();
  };
  btnRestart.onclick = function() {
    state.frame = 0;
    state.playing = true;
    syncHud();
    if (window.__renderFrame) window.__renderFrame(state.frame);
  };
  btnLoop.onclick = function() {
    state.loop = !state.loop;
    btnLoop.classList.toggle('active', state.loop);
  };
  var speeds = [1, 1.5, 2, 0.5];
  var speedIdx = 0;
  btnSpeed.onclick = function() {
    speedIdx = (speedIdx + 1) % speeds.length;
    state.speed = speeds[speedIdx];
    btnSpeed.textContent = state.speed + 'x';
  };
  scrubber.oninput = function() {
    state.playing = false;
    state.frame = Number(scrubber.value) || 0;
    syncHud();
    if (window.__renderFrame) window.__renderFrame(state.frame);
  };

  extractStaticMeta(RAW_CODE);
  buildSceneChips();
  layoutStage();
  syncHud();
  window.addEventListener('resize', layoutStage);

  if (!window.React || !window.ReactDOM || !window.Babel) {
    showError('Offline / CDN React+Babel belum termuat. Gunakan Demo Mode atau sambungkan internet untuk live preview TSX Remotion.');
    return;
  }

  var React = window.React;
  var ReactDOM = window.ReactDOM;
  var FrameCtx = React.createContext(0);
  var ConfigCtx = React.createContext({ id: 'Main', fps: 30, durationInFrames: 180, width: 1080, height: 1920 });

  function bezierCurve(x1, y1, x2, y2) {
    return function(t) {
      if (t <= 0) return 0;
      if (t >= 1) return 1;
      var u = 1 - t;
      return 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t;
    };
  }

  var Easing = {
    linear: function(t) { return t; },
    ease: bezierCurve(0.25, 0.1, 0.25, 1.0),
    quad: function(t) { return t * t; },
    cubic: function(t) { return t * t * t; },
    poly: function(n) { return function(t) { return Math.pow(t, n); }; },
    sin: function(t) { return 1 - Math.cos((t * Math.PI) / 2); },
    circle: function(t) { return 1 - Math.sqrt(Math.max(0, 1 - t * t)); },
    exp: function(t) { return Math.pow(2, 10 * (t - 1)); },
    bounce: function(t) {
      if (t < 1 / 2.75) return 7.5625 * t * t;
      if (t < 2 / 2.75) { t -= 1.5 / 2.75; return 7.5625 * t * t + 0.75; }
      if (t < 2.5 / 2.75) { t -= 2.25 / 2.75; return 7.5625 * t * t + 0.9375; }
      t -= 2.625 / 2.75; return 7.5625 * t * t + 0.984375;
    },
    back: function(s) {
      var k = s === undefined ? 1.70158 : s;
      return function(t) { return t * t * ((k + 1) * t - k); };
    },
    elastic: function(b) {
      var a = b === undefined ? 1 : b;
      return function(t) {
        if (t === 0 || t === 1) return t;
        return -Math.pow(2, 10 * (t - 1)) * Math.sin(((t - 1 - (Math.asin(1 / Math.max(1, a)) / (2 * Math.PI))) * 2 * Math.PI));
      };
    },
    bezier: bezierCurve,
    in: function(fn) { return fn; },
    out: function(fn) { return function(t) { return 1 - fn(1 - t); }; },
    inOut: function(fn) { return function(t) { return t < 0.5 ? fn(t * 2) / 2 : 1 - fn((1 - t) * 2) / 2; }; }
  };

  function interpolate(input, inputRange, outputRange, opts) {
    if (!inputRange || !outputRange || inputRange.length < 2 || outputRange.length < 2) return 0;
    var o = opts || {};
    var left = o.extrapolateLeft || 'extend';
    var right = o.extrapolateRight || 'extend';
    var easing = o.easing || Easing.linear;
    var idx = 0;
    for (var i = 0; i < inputRange.length - 1; i++) {
      idx = i;
      if (input <= inputRange[i + 1]) break;
    }
    var inMin = inputRange[idx], inMax = inputRange[idx + 1];
    var outMin = outputRange[idx], outMax = outputRange[idx + 1];
    if (inMax === inMin) return outMax;
    var progress = (input - inMin) / (inMax - inMin);
    if (progress < 0) {
      if (left === 'clamp') progress = 0;
      else if (left === 'identity') return input;
    }
    if (progress > 1) {
      if (right === 'clamp') progress = 1;
      else if (right === 'identity') return input;
    }
    var eased = progress >= 0 && progress <= 1 ? easing(progress) : progress;
    return outMin + eased * (outMax - outMin);
  }

  function parseColor(hex) {
    var h = String(hex || '#000000').replace('#', '');
    if (h.length === 3) h = h[0]+h[0]+h[1]+h[1]+h[2]+h[2];
    var n = parseInt(h.slice(0, 6), 16) || 0;
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
  }

  function interpolateColors(input, inputRange, outputRange) {
    var idx = 0;
    for (var i = 0; i < inputRange.length - 1; i++) {
      idx = i;
      if (input <= inputRange[i + 1]) break;
    }
    var t = interpolate(input, [inputRange[idx], inputRange[idx + 1]], [0, 1], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });
    var c1 = parseColor(outputRange[idx]), c2 = parseColor(outputRange[idx + 1]);
    var r = Math.round(c1[0] + (c2[0] - c1[0]) * t);
    var g = Math.round(c1[1] + (c2[1] - c1[1]) * t);
    var b = Math.round(c1[2] + (c2[2] - c1[2]) * t);
    return 'rgb(' + r + ',' + g + ',' + b + ')';
  }

  function spring(args) {
    var a = args || {};
    var frame = (a.frame || 0) - (a.delay || 0);
    if (frame <= 0) return a.from !== undefined ? a.from : 0;
    var fps = a.fps || 30;
    var cfg = a.config || {};
    var damping = cfg.damping !== undefined ? cfg.damping : 10;
    var stiffness = cfg.stiffness !== undefined ? cfg.stiffness : 100;
    var mass = cfg.mass !== undefined ? cfg.mass : 1;
    var overshoot = Boolean(cfg.overshootClamping);
    var from = a.from !== undefined ? a.from : 0;
    var to = a.to !== undefined ? a.to : 1;
    var pos = 0, vel = 0;
    var dt = 1 / fps;
    var steps = Math.min(Math.floor(frame), 600);
    var subSteps = 4;
    var h = dt / subSteps;
    for (var i = 0; i < steps * subSteps; i++) {
      var force = -stiffness * (pos - 1) - damping * vel;
      vel += (force / mass) * h;
      pos += vel * h;
      if (overshoot && pos > 1) { pos = 1; vel = 0; }
    }
    var frac = frame - steps;
    if (frac > 0) {
      var force2 = -stiffness * (pos - 1) - damping * vel;
      vel += (force2 / mass) * dt * frac;
      pos += vel * dt * frac;
    }
    return from + pos * (to - from);
  }

  function random(seed) {
    var s = String(seed || 'remotion');
    var h = 2166136261;
    for (var i = 0; i < s.length; i++) {
      h ^= s.charCodeAt(i);
      h = Math.imul(h, 16777619);
    }
    return ((h >>> 0) % 100000) / 100000;
  }

  function useCurrentFrame() { return React.useContext(FrameCtx); }
  function useVideoConfig() { return React.useContext(ConfigCtx); }

  function AbsoluteFill(props) {
    var st = Object.assign({
      position: 'absolute', top: 0, left: 0, right: 0, bottom: 0,
      width: '100%', height: '100%', display: 'flex', flexDirection: 'column'
    }, props.style || {});
    var cleanProps = Object.assign({}, props, { style: st });
    return React.createElement('div', cleanProps, props.children);
  }

  function Sequence(props) {
    var parentFrame = useCurrentFrame();
    var from = props.from || 0;
    var dur = props.durationInFrames !== undefined ? props.durationInFrames : Infinity;
    var rel = parentFrame - from;
    if (rel < 0 || rel >= dur) return null;
    var body = props.layout === 'none'
      ? props.children
      : React.createElement(AbsoluteFill, { style: props.style }, props.children);
    return React.createElement(FrameCtx.Provider, { value: rel }, body);
  }

  function Loop(props) {
    var frame = useCurrentFrame();
    var dur = Math.max(1, props.durationInFrames || 60);
    return React.createElement(FrameCtx.Provider, { value: ((frame % dur) + dur) % dur }, props.children);
  }

  function Freeze(props) {
    return React.createElement(FrameCtx.Provider, { value: props.frame || 0 }, props.children);
  }

  function Series(props) {
    var offset = 0;
    var items = React.Children.toArray(props.children).map(function(child, idx) {
      if (!React.isValidElement(child)) return child;
      var d = child.props.durationInFrames || 60;
      var off = child.props.offset || 0;
      var from = offset + off;
      offset = from + d;
      return React.createElement(Sequence, { key: idx, from: from, durationInFrames: d }, child.props.children);
    });
    return React.createElement(React.Fragment, null, items);
  }
  Series.Sequence = function(props) { return props.children; };

  function Img(props) { return React.createElement('img', props); }
  function staticFile(path) { return path; }
  function Audio(props) {
    var ref = React.useRef(null);
    var frame = useCurrentFrame();
    var cfg = useVideoConfig();
    var lastFrameRef = React.useRef(frame);
    React.useEffect(function() {
      var el = ref.current;
      if (!el) return;
      var vol = typeof props.volume === 'function' ? props.volume(frame) : (props.volume !== undefined ? props.volume : 1);
      el.volume = Math.max(0, Math.min(1, Number(vol) || 0));
      el.muted = Boolean(state.muted || props.muted);
    }, [frame, state.muted, props.muted]);
    React.useEffect(function() {
      var el = ref.current;
      if (!el || !el.src) return;
      el.playbackRate = state.speed || 1;
      if (state.playing) {
        var targetTime = frame / Math.max(1, cfg.fps || 30);
        if (Math.abs((el.currentTime || 0) - targetTime) > 0.45) {
          try { el.currentTime = targetTime; } catch(_) {}
        }
        if (el.paused) el.play().catch(function(){});
      } else if (!el.paused) {
        el.pause();
      }
    }, [state.playing, state.speed]);
    React.useEffect(function() {
      var el = ref.current;
      if (!el || !el.src) return;
      if (Math.abs(frame - lastFrameRef.current) > 4) {
        var targetTime = frame / Math.max(1, cfg.fps || 30);
        try { el.currentTime = targetTime; } catch(_) {}
      }
      lastFrameRef.current = frame;
    }, [frame, cfg.fps]);
    return React.createElement('audio', { ref: ref, src: props.src, loop: Boolean(props.loop), preload: 'auto', style: { display: 'none' } });
  }
  function TransitionSequenceWrapper(props) {
    var frame = useCurrentFrame();
    var style = {};
    var dur = props.durationInFrames || 60;
    if (props.inTrans && props.inDur > 0 && frame < props.inDur) {
      var pIn = Math.max(0, Math.min(1, frame / props.inDur));
      if (props.inTrans.type === 'slide') {
        style.transform = 'translateX(' + Math.round((1 - pIn) * 100) + '%)';
      } else if (props.inTrans.type === 'wipe') {
        style.clipPath = 'inset(0 ' + Math.round((1 - pIn) * 100) + '% 0 0)';
      } else {
        style.opacity = pIn;
      }
    } else if (props.outTrans && props.outDur > 0 && frame > dur - props.outDur) {
      var pOut = Math.max(0, Math.min(1, (dur - frame) / props.outDur));
      if (props.outTrans.type === 'slide') {
        style.transform = 'translateX(' + Math.round(-(1 - pOut) * 100) + '%)';
      } else if (props.outTrans.type === 'wipe') {
        style.clipPath = 'inset(0 0 0 ' + Math.round((1 - pOut) * 100) + '%)';
      } else {
        style.opacity = pOut;
      }
    }
    return React.createElement(AbsoluteFill, { style: style }, props.children);
  }
  function TransitionSeries(props) {
    var offset = 0;
    var entries = [];
    React.Children.forEach(props.children, function(child, idx) {
      if (!React.isValidElement(child)) return;
      if (child.props && child.props.durationInFrames !== undefined) {
        var d = child.props.durationInFrames || 60;
        entries.push({ key: 'ts_' + idx, from: offset, durationInFrames: d, children: child.props.children, inTrans: null, inDur: 0, outTrans: null, outDur: 0 });
        offset += d;
      } else if (child.props && child.props.timing && child.props.timing.durationInFrames) {
        var tDur = child.props.timing.durationInFrames;
        var pres = child.props.presentation || { type: 'fade' };
        if (entries.length > 0) {
          entries[entries.length - 1].outTrans = pres;
          entries[entries.length - 1].outDur = tDur;
        }
        offset = Math.max(0, offset - tDur);
        entries._pendingIn = { trans: pres, dur: tDur };
      }
      if (entries.length > 0 && entries._pendingIn && child.props && child.props.durationInFrames !== undefined) {
        entries[entries.length - 1].inTrans = entries._pendingIn.trans;
        entries[entries.length - 1].inDur = entries._pendingIn.dur;
        entries._pendingIn = null;
      }
    });
    return React.createElement(React.Fragment, null, entries.map(function(e) {
      return React.createElement(
        Sequence,
        { key: e.key, from: e.from, durationInFrames: e.durationInFrames },
        React.createElement(TransitionSequenceWrapper, e, e.children)
      );
    }));
  }
  TransitionSeries.Sequence = function(props) { return props.children; };
  TransitionSeries.Transition = function() { return null; };
  function linearTiming(cfg) { return cfg || { durationInFrames: 10 }; }
  function springTiming(cfg) { return cfg || { durationInFrames: 12 }; }
  function fade() { return { type: 'fade' }; }
  function slide() { return { type: 'slide' }; }
  function wipe() { return { type: 'wipe' }; }
  var registeredComp = null;
  function Composition(props) {
    if (props && props.component) registeredComp = props;
    return null;
  }
  function registerRoot(RootComp) {
    if (typeof RootComp === 'function') {
      registeredComp = registeredComp || { component: RootComp };
    }
  }

  function makeShapeStub(tag) {
    return function ShapeStub(props) {
      var p = props || {};
      var w = p.width || (p.radius ? p.radius * 2 : 120);
      var h = p.height || (p.radius ? p.radius * 2 : 120);
      return React.createElement('svg', { width: w, height: h, viewBox: '0 0 ' + w + ' ' + h, style: p.style },
        tag === 'circle'
          ? React.createElement('circle', { cx: w / 2, cy: h / 2, r: Math.min(w, h) / 2, fill: p.fill || '#8b5cf6', stroke: p.stroke, strokeWidth: p.strokeWidth || 0 })
          : React.createElement('rect', { x: 0, y: 0, width: w, height: h, rx: p.cornerRadius || 0, fill: p.fill || '#8b5cf6', stroke: p.stroke, strokeWidth: p.strokeWidth || 0 })
      );
    };
  }

  var RemotionModule = {
    AbsoluteFill: AbsoluteFill,
    Sequence: Sequence,
    Series: Series,
    TransitionSeries: TransitionSeries,
    linearTiming: linearTiming,
    springTiming: springTiming,
    fade: fade,
    slide: slide,
    wipe: wipe,
    Loop: Loop,
    Freeze: Freeze,
    Img: Img,
    Audio: Audio,
    Html5Audio: Audio,
    staticFile: staticFile,
    useCurrentFrame: useCurrentFrame,
    useVideoConfig: useVideoConfig,
    spring: spring,
    interpolate: interpolate,
    interpolateColors: interpolateColors,
    Easing: Easing,
    random: random,
    Composition: Composition,
    registerRoot: registerRoot,
    Rect: makeShapeStub('rect'),
    Circle: makeShapeStub('circle'),
    Triangle: makeShapeStub('rect'),
    Star: makeShapeStub('circle'),
    Polygon: makeShapeStub('rect'),
    Ellipse: makeShapeStub('circle'),
    Pie: makeShapeStub('circle'),
    getAudioData: function() { return Promise.resolve({ channelWaveforms: [new Float32Array(64)], durationInSeconds: 5, numberOfChannels: 1, sampleRate: 44100 }); },
    visualizeAudio: function(opts) {
      var n = (opts && opts.numberOfSamples) || 32;
      var f = (opts && opts.frame) || 0;
      var out = [];
      for (var i = 0; i < n; i++) out.push(0.2 + 0.5 * Math.abs(Math.sin(f * 0.25 + i * 0.6)));
      return out;
    },
    useWindowedAudioData: function() { return { audioData: null, dataOffsetInSeconds: 0 }; }
  };

  var LucideProxy = new Proxy({}, {
    get: function(_, name) {
      return function LucideFallback(props) {
        var sz = (props && props.size) || 24;
        var col = (props && props.color) || 'currentColor';
        return React.createElement('svg', {
          width: sz, height: sz, viewBox: '0 0 24 24', fill: 'none',
          stroke: col, strokeWidth: 2, strokeLinecap: 'round', strokeLinejoin: 'round',
          style: props && props.style
        }, React.createElement('circle', { cx: 12, cy: 12, r: 9 }),
           React.createElement('path', { d: 'M12 8v4l2.5 2.5' }));
      };
    }
  });

  var missingLocalImports = [];
  function compileRemotionModule(source) {
    var rewritten = source
      .replace(/^\s*import\s+['"][^'"]+['"]\s*;?/gm, '')
      .replace(/^\s*export\s+type\s+[\s\S]*?;\s*$/gm, '');
    var transformed = window.Babel.transform(rewritten, {
      presets: [
        ['env', { modules: 'commonjs' }],
        ['react', { runtime: 'classic' }],
        ['typescript', { allExtensions: true, isTSX: true }]
      ]
    }).code;

    var exportsObj = {};
    var moduleObj = { exports: exportsObj };
    function fakeRequire(id) {
      if (id === 'react') return React;
      if (id === 'react-dom') return ReactDOM;
      if (id === 'remotion' || id.indexOf('@remotion/') === 0) return RemotionModule;
      if (id === 'lucide-react') return LucideProxy;
      if (typeof id === 'string' && id.indexOf('.') === 0) {
        missingLocalImports.push(id);
        return new Proxy({}, {
          get: function(_, prop) {
            if (prop === '__esModule') return true;
            if (typeof prop === 'string' && /^[A-Z]/.test(prop)) {
              return function PlaceholderLocalComponent() { return null; };
            }
            return [];
          }
        });
      }
      return {};
    }
    var fn = new Function('require', 'module', 'exports', 'React', transformed);
    fn(fakeRequire, moduleObj, exportsObj, React);
    return moduleObj.exports;
  }

  try {
    var mod = compileRemotionModule(RAW_CODE);
    var Comp = mod.MainVideo || mod.MainComposition || mod.MyComposition || mod.Video || mod.default;
    if (!Comp) {
      var keys = Object.keys(mod);
      for (var k = 0; k < keys.length; k++) {
        if (typeof mod[keys[k]] === 'function') { Comp = mod[keys[k]]; break; }
      }
    }
    if (!Comp && registeredComp && registeredComp.component) {
      Comp = registeredComp.component;
    }
    if (mod.compositionConfig && typeof mod.compositionConfig === 'object') {
      var cc = mod.compositionConfig;
      if (cc.fps) state.fps = cc.fps;
      if (cc.durationInFrames) state.durationInFrames = cc.durationInFrames;
      if (cc.defaultAspect && ASPECTS[cc.defaultAspect]) state.aspect = cc.defaultAspect;
      if (Array.isArray(cc.scenes) && cc.scenes.length) {
        state.scenes = cc.scenes;
        buildSceneChips();
      }
      layoutStage();
      syncHud();
    }
    if (!Comp) {
      var multiHint = missingLocalImports.length
        ? '\n\nProyek multi-file terdeteksi (' + missingLocalImports.join(', ') + '). Buka Workspace Preview (Daytona) atau Render MP4 untuk bundle penuh.'
        : '';
      showError('Komponen Remotion (MainComposition / MainVideo / export default) tidak ditemukan.' + multiHint);
      return;
    }

    var defaultProps = Object.assign(
      {},
      (registeredComp && registeredComp.defaultProps) || {},
      mod.DEFAULT_VIDEO_PROPS || mod.defaultProps || {}
    );
    var root = ReactDOM.createRoot(compMount);
    window.__renderFrame = function(frameNum) {
      var dim = ASPECTS[state.aspect] || ASPECTS['9:16'];
      var cfg = {
        id: 'MainComposition',
        fps: state.fps,
        durationInFrames: state.durationInFrames,
        width: dim.w,
        height: dim.h
      };
      root.render(
        React.createElement(
          ConfigCtx.Provider,
          { value: cfg },
          React.createElement(
            FrameCtx.Provider,
            { value: Math.floor(frameNum) },
            React.createElement(Comp, defaultProps)
          )
        )
      );
    };

    var lastTs = performance.now();
    function tick(now) {
      var dt = Math.min(0.1, (now - lastTs) / 1000);
      lastTs = now;
      if (state.playing) {
        var next = state.frame + dt * state.fps * state.speed;
        if (next >= state.durationInFrames) {
          if (state.loop) {
            state.frame = next % state.durationInFrames;
          } else {
            state.frame = state.durationInFrames - 1;
            state.playing = false;
          }
        } else {
          state.frame = next;
        }
        syncHud();
        window.__renderFrame(state.frame);
      }
      requestAnimationFrame(tick);
    }

    window.__renderFrame(0);
    requestAnimationFrame(tick);
    if (missingLocalImports.length > 0) {
      flashBanner('Preview parsial (proyek multi-file) • Gunakan Render MP4 di Workspace untuk hasil penuh');
    } else {
      flashBanner('Remotion Player siap • ' + state.fps + 'fps');
    }
  } catch (err) {
    var errMultiHint = missingLocalImports.length
      ? '\n\nCatatan: file ini mengimpor modul lokal (' + missingLocalImports.join(', ') + '). Buka tab Preview di Workspace Panel atau Render MP4 via Daytona untuk menjalankan seluruh proyek.'
      : '';
    showError('Remotion Compile Error:\n' + (err && err.stack ? err.stack : String(err)) + errMultiHint);
  }
})();
</script>
</body>
</html>"""
    }

    fun getExtensionForLanguage(language: String): String = when (language.lowercase()) {
        "reanimate", "remotion" -> "tsx"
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
