package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.VirtualWorkspace
import java.nio.charset.StandardCharsets
import java.util.Base64

internal fun compileWorkspaceHtmlImpl(workspace: VirtualWorkspace): Pair<String, String> {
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
window.__adamInspectEnabled=false;
var boxEl=null,labelEl=null;
function ensureOverlay(){
  if(boxEl) return;
  boxEl=document.createElement('div');
  boxEl.setAttribute('data-adam-inspector','true');
  boxEl.style.cssText='position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #3b82f6;background:rgba(59,130,246,0.14);border-radius:6px;display:none;';
  labelEl=document.createElement('div');
  labelEl.setAttribute('data-adam-inspector','true');
  labelEl.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;background:#3b82f6;color:#fff;font:600 10px/1.2 monospace;padding:3px 6px;border-radius:4px;display:none;';
  document.documentElement.appendChild(boxEl);
  document.documentElement.appendChild(labelEl);
}
function hideOverlay(){if(boxEl)boxEl.style.display='none';if(labelEl)labelEl.style.display='none';}
function buildSel(el){
  if(!el||!el.tagName) return 'element';
  var sel=el.tagName.toLowerCase();
  if(el.id) sel+='#'+el.id;
  if(el.className&&typeof el.className==='string'){
    var cls=el.className.trim().split(/\s+/).filter(Boolean).slice(0,2);
    if(cls.length) sel+='.'+cls.join('.');
  }
  return sel;
}
window.__setAdamInspector=function(enabled){window.__adamInspectEnabled=Boolean(enabled);if(!enabled)hideOverlay();};
document.addEventListener('click',function(e){
  if(!window.__adamInspectEnabled) return;
  var t=e.target;
  if(!t||(t.getAttribute&&t.getAttribute('data-adam-inspector'))) return;
  e.preventDefault();e.stopPropagation();
  ensureOverlay();
  var r=t.getBoundingClientRect();
  boxEl.style.display='block';boxEl.style.left=r.left+'px';boxEl.style.top=r.top+'px';boxEl.style.width=r.width+'px';boxEl.style.height=r.height+'px';
  labelEl.style.display='block';labelEl.textContent=buildSel(t);labelEl.style.left=Math.max(4,r.left)+'px';labelEl.style.top=(r.top>24?r.top-22:r.bottom+4)+'px';
  setTimeout(function(){hideOverlay();window.__adamInspectEnabled=false;},350);
  s('element-selected',{tagName:t.tagName?t.tagName.toLowerCase():'element',selector:buildSel(t),textSnippet:(t.innerText||t.textContent||'').trim().replace(/\s+/g,' ').slice(0,60),outerHtml:(t.outerHTML||'').slice(0,800)});
},true);
})();</script>"""

    val adaptiveThemeCss = """:root{--bg:#f8fafc;--surface:#ffffff;--surface-elevated:#f1f5f9;--ink:#0f172a;--ink-muted:#475569;--accent:#0284c7;--border:rgba(15,23,42,.1);color-scheme:light dark;}@media (prefers-color-scheme:dark){:root{--bg:#0b0d12;--surface:#121621;--surface-elevated:#1a2030;--ink:#f4f6fb;--ink-muted:#9aa4b8;--accent:#38bdf8;--border:rgba(255,255,255,.1);}}"""

    fun buildAssetMap(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (p in filePaths) {
            val content = files[p]?.content ?: continue
            val lower = p.lowercase()
            val dataUri = when {
                lower.endsWith(".svg") && content.contains("<svg", ignoreCase = true) -> {
                    "data:image/svg+xml;charset=utf-8," + java.net.URLEncoder.encode(content, "UTF-8").replace("+", "%20")
                }
                content.startsWith("data:image/", ignoreCase = true) -> content
                else -> null
            } ?: continue
            val norm = WorkspaceEngine.normalizeWorkspacePath(p)
            out[norm] = dataUri
            out["/$norm"] = dataUri
            if (norm.startsWith("public/")) {
                val pubRel = norm.removePrefix("public/")
                out[pubRel] = dataUri
                out["/$pubRel"] = dataUri
            }
        }
        return out
    }

    val resolvedAssetUris = buildAssetMap()

    if (!hasReactModules) {
        val htmlKey = if (files.containsKey("index.html")) "index.html" else filePaths.firstOrNull { it.lowercase().endsWith(".html") }
        val htmlFile = htmlKey?.let { files[it] }
        val jsFiles = filePaths.filter { Regex("\\.(js|mjs)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }

        if (htmlFile != null) {
            var doc = htmlFile.content
            val inlinedCss = mutableSetOf<String>()
            val inlinedJs = mutableSetOf<String>()

            doc = doc.replace(Regex("""<link[^>]+href=["']\.?/?([^"']+\.css)["'][^>]*>""", RegexOption.IGNORE_CASE)) { m ->
                val clean = WorkspaceEngine.normalizeWorkspacePath(m.groupValues[1])
                val target = files[clean] ?: return@replace m.value
                inlinedCss.add(clean)
                "<style>\n${target.content}\n</style>"
            }
            doc = doc.replace(Regex("""<script[^>]+src=["']\.?/?([^"']+\.m?js)["'][^>]*></script>""", RegexOption.IGNORE_CASE)) { m ->
                val clean = WorkspaceEngine.normalizeWorkspacePath(m.groupValues[1])
                val target = files[clean] ?: return@replace m.value
                inlinedJs.add(clean)
                val isMod = m.value.contains("module", ignoreCase = true) || clean.lowercase().endsWith(".mjs")
                "<script${if (isMod) " type=\"module\"" else ""}>\n${target.content.replace("</script", "<\\/script", ignoreCase = true)}\n</script>"
            }
            if (resolvedAssetUris.isNotEmpty()) {
                doc = doc.replace(Regex("""(src|href)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)) { m ->
                    val rawRef = m.groupValues[2].trim()
                    val cleanRef = WorkspaceEngine.normalizeWorkspacePath(rawRef)
                    val resolved = resolvedAssetUris[rawRef] ?: resolvedAssetUris[cleanRef] ?: resolvedAssetUris["/$cleanRef"]
                    if (resolved != null) "${m.groupValues[1]}=\"$resolved\"" else m.value
                }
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
<link rel="preconnect" href="https://fonts.googleapis.com" />
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
<link href="https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
$bridgeScript
<script src="https://cdn.tailwindcss.com"></script>
<style>${adaptiveThemeCss}body{margin:0;font-family:'Plus Jakarta Sans',Inter,system-ui,sans-serif;background:var(--bg);color:var(--ink);}$combinedCss</style></head>
<body class="antialiased"><div id="app"></div>
<script>$combinedJs</script></body></html>"""
        return fallbackHtml to "html"
    }

    val moduleJson = org.json.JSONObject()
    val assetJson = org.json.JSONObject()
    for (p in filePaths) {
        if (Regex("\\.(tsx|ts|jsx|js|json)$", RegexOption.IGNORE_CASE).containsMatchIn(p)) {
            moduleJson.put(p, files[p]!!.content)
        }
    }
    resolvedAssetUris.forEach { (k, uri) -> assetJson.put(k, uri) }
    val entryCandidate = listOf("src/App.tsx", "src/App.jsx", "App.tsx", "App.jsx", "src/main.tsx", "src/index.tsx")
        .firstOrNull { moduleJson.has(it) } ?: moduleJson.keys().asSequence().firstOrNull().orEmpty()

    val payloadJson = org.json.JSONObject()
        .put("modules", moduleJson)
        .put("assets", assetJson)
        .put("entry", entryCandidate)
        .toString()
    val payloadB64 = Base64.getEncoder().encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8))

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
  window.__adamInspectEnabled = false;
  var _insBox = null, _insLabel = null;
  function _ensureIns(){
    if(_insBox) return;
    _insBox = document.createElement('div');
    _insBox.setAttribute('data-adam-inspector','true');
    _insBox.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #3b82f6;background:rgba(59,130,246,0.14);border-radius:6px;display:none;';
    _insLabel = document.createElement('div');
    _insLabel.setAttribute('data-adam-inspector','true');
    _insLabel.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;background:#3b82f6;color:#fff;font:600 10px/1.2 monospace;padding:3px 6px;border-radius:4px;display:none;';
    document.documentElement.appendChild(_insBox);
    document.documentElement.appendChild(_insLabel);
  }
  function _hideIns(){ if(_insBox)_insBox.style.display='none'; if(_insLabel)_insLabel.style.display='none'; }
  function _buildSel(el){
    if(!el||!el.tagName) return 'element';
    var sel = el.tagName.toLowerCase();
    if(el.id) sel += '#' + el.id;
    if(el.className && typeof el.className === 'string'){
      var cls = el.className.trim().split(/\s+/).filter(Boolean).slice(0,2);
      if(cls.length) sel += '.' + cls.join('.');
    }
    return sel;
  }
  window.__setAdamInspector = function(enabled){ window.__adamInspectEnabled = Boolean(enabled); if(!enabled) _hideIns(); };
  document.addEventListener('click', function(e){
    if(!window.__adamInspectEnabled) return;
    var t = e.target;
    if(!t || (t.getAttribute && t.getAttribute('data-adam-inspector'))) return;
    e.preventDefault(); e.stopPropagation();
    _ensureIns();
    var r = t.getBoundingClientRect();
    _insBox.style.display='block'; _insBox.style.left=r.left+'px'; _insBox.style.top=r.top+'px'; _insBox.style.width=r.width+'px'; _insBox.style.height=r.height+'px';
    _insLabel.style.display='block'; _insLabel.textContent=_buildSel(t); _insLabel.style.left=Math.max(4,r.left)+'px'; _insLabel.style.top=(r.top>24?r.top-22:r.bottom+4)+'px';
    setTimeout(function(){ _hideIns(); window.__adamInspectEnabled = false; }, 350);
    postBridge('element-selected', {
      tagName: t.tagName ? t.tagName.toLowerCase() : 'element',
      selector: _buildSel(t),
      textSnippet: (t.innerText || t.textContent || '').trim().replace(/\s+/g,' ').slice(0,60),
      outerHtml: (t.outerHTML || '').slice(0,800)
    });
  }, true);
  (async function bootPreview(){
    try {
      if (!window.React || !window.ReactDOM) throw new Error('React CDN gagal dimuat. Cek koneksi internet.');
      if (!window.Babel) throw new Error('Babel compiler CDN gagal dimuat.');
      var bin = atob(payloadB64);
      var bytes = new Uint8Array(bin.length);
      for (var i=0;i<bin.length;i++) bytes[i] = bin.charCodeAt(i);
      var parsed = JSON.parse(new TextDecoder().decode(bytes));
      var RAW_MODULES = parsed.modules || {};
      var RAW_ASSETS = parsed.assets || {};
      var ENTRY_PATH = parsed.entry || '';
      var CACHE = {};
      var ESM_CACHE = {};
      var pkgDeps = {};
      try {
        if (RAW_MODULES['package.json']) {
          var pj = JSON.parse(RAW_MODULES['package.json']);
          pkgDeps = Object.assign({}, pj.dependencies || {});
        }
      } catch(_){}
      function rewritePublicDomAssets(root){
        if (!root || !root.querySelectorAll) return;
        var imgs = root.querySelectorAll('img[src]');
        for (var i=0; i<imgs.length; i++) {
          var s = imgs[i].getAttribute('src') || '';
          var k = s.replace(/^\.\//, '');
          var hit = RAW_ASSETS[s] || RAW_ASSETS[k] || RAW_ASSETS['/' + k];
          if (hit && imgs[i].getAttribute('src') !== hit) imgs[i].setAttribute('src', hit);
        }
      }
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
            var p = props || {};
            var clean = {};
            var skip = {initial:1,animate:1,exit:1,transition:1,variants:1,whileHover:1,whileTap:1,whileInView:1,viewport:1,layout:1,layoutId:1};
            for (var k in p) { if (!skip[k]) clean[k] = p[k]; }
            var motionClasses = [];
            if (p.initial || p.animate || p.whileInView) motionClasses.push('adam-motion-enter');
            if (p.whileHover) motionClasses.push('adam-motion-hover');
            if (p.whileTap) motionClasses.push('adam-motion-tap');
            if (motionClasses.length) {
              clean.className = (clean.className ? String(clean.className) + ' ' : '') + motionClasses.join(' ');
            }
            if (ref) clean.ref = ref;
            return window.React.createElement(String(tag), clean, p.children);
          });
        }
      });
      var FramerShim = {
        __esModule: true,
        motion: MotionTagProxy,
        AnimatePresence: function(props){ return window.React.createElement(window.React.Fragment, null, props && props.children); },
        useAnimation: function(){ return { start: function(){}, stop: function(){}, set: function(){} }; },
        useInView: function(){ return true; },
        useScroll: function(){ return { scrollY: { get: function(){ return 0; } }, scrollYProgress: { get: function(){ return 0; } } }; },
        useTransform: function(v){ return v; }
      };
      var CORE_SHIMS = {
        'react':1,'react-dom':1,'react-dom/client':1,'react/jsx-runtime':1,'react/jsx-dev-runtime':1,
        'lucide-react':1,'framer-motion':1,'clsx':1,'tailwind-merge':1,'class-variance-authority':1
      };
      function resolveRelativeNormalized(fromPath, request) {
        if (request.startsWith('@/')) return 'src/' + request.slice(2);
        var baseParts = fromPath.split('/').slice(0, -1);
        var segs = request.split('/');
        for (var i=0;i<segs.length;i++) {
          if (!segs[i] || segs[i] === '.') continue;
          if (segs[i] === '..') baseParts.pop();
          else baseParts.push(segs[i]);
        }
        return baseParts.join('/');
      }
      function resolveModulePath(fromPath, request) {
        if (!request.startsWith('.') && !request.startsWith('@/')) return null;
        var resolved = resolveRelativeNormalized(fromPath, request);
        var cands = [resolved, resolved+'.tsx', resolved+'.ts', resolved+'.jsx', resolved+'.js', resolved+'.json', resolved+'/index.tsx', resolved+'/index.ts', resolved+'/index.jsx', resolved+'/index.js'];
        for (var j=0;j<cands.length;j++) {
          if (Object.prototype.hasOwnProperty.call(RAW_MODULES, cands[j])) return cands[j];
        }
        return null;
      }
      function extractPkgRoot(spec) {
        if (spec.startsWith('@')) {
          var parts = spec.split('/');
          return parts.length >= 2 ? parts[0] + '/' + parts[1] : spec;
        }
        return spec.split('/')[0];
      }
      var externalSpecSet = {};
      var importRe = /(?:import|export)\s+(?:[^'"]*?\s+from\s+)?['"]([^'"\n]+)['"]|require\(\s*['"]([^'"\n]+)['"]\s*\)/g;
      Object.keys(RAW_MODULES).forEach(function(mPath){
        if (/\.json$/i.test(mPath)) return;
        var src = RAW_MODULES[mPath] || '';
        var match;
        importRe.lastIndex = 0;
        while ((match = importRe.exec(src)) !== null) {
          var spec = (match[1] || match[2] || '').trim();
          if (!spec || spec.startsWith('.') || spec.startsWith('@/') || spec.startsWith('/') || spec.startsWith('http://') || spec.startsWith('https://') || spec.startsWith('node:')) continue;
          if (CORE_SHIMS[spec] || /\.(css|scss|less|svg|png|jpg|jpeg|webp)$/i.test(spec)) continue;
          externalSpecSet[spec] = 1;
        }
      });
      var externalSpecs = Object.keys(externalSpecSet);
      if (externalSpecs.length > 0) {
        await Promise.allSettled(externalSpecs.map(async function(spec){
          var rootPkg = extractPkgRoot(spec);
          var ver = pkgDeps[rootPkg] ? ('@' + String(pkgDeps[rootPkg]).replace(/^[\^~>=< ]+/, '')) : '';
          var subPath = spec.length > rootPkg.length ? spec.slice(rootPkg.length) : '';
          var esmUrl = 'https://esm.sh/' + rootPkg + ver + subPath + '?deps=react@18.3.1,react-dom@18.3.1';
          try {
            var loaded = await import(esmUrl);
            var wrapped = Object.assign({ __esModule: true }, loaded);
            if (loaded && loaded.default !== undefined) wrapped.default = loaded.default;
            ESM_CACHE[spec] = wrapped;
          } catch(_e){}
        }));
      }
      function loadModule(modPath) {
        if (CACHE[modPath]) return CACHE[modPath].exports;
        var code = RAW_MODULES[modPath];
        if (typeof code !== 'string') throw new Error('Module tidak ditemukan: ' + modPath);
        var mod = { exports: {} };
        CACHE[modPath] = mod;
        if (/\.json$/i.test(modPath)) {
          mod.exports = JSON.parse(code);
          return mod.exports;
        }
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
          if (/\.(svg|png|jpg|jpeg|webp)$/i.test(req)) {
            var assetRel = (req.startsWith('.') || req.startsWith('@/')) ? resolveRelativeNormalized(modPath, req) : req.replace(/^\/+/, '');
            var assetHit = RAW_ASSETS[assetRel] || RAW_ASSETS['/' + assetRel] || RAW_ASSETS['public/' + assetRel] || RAW_ASSETS[req];
            if (assetHit) return { __esModule: true, default: assetHit };
          }
          var target = resolveModulePath(modPath, req);
          if (target) return loadModule(target);
          if (req === 'clsx' || req === 'tailwind-merge') {
            var cnFn = function() { return Array.prototype.slice.call(arguments).filter(Boolean).join(' '); };
            return { cn: cnFn, twMerge: cnFn, clsx: cnFn, default: cnFn };
          }
          if (req === 'class-variance-authority') {
            return { cva: function(base){ return function(){ return base || ''; }; } };
          }
          if (ESM_CACHE[req]) return ESM_CACHE[req];
          throw new Error('Dependency "' + req + '" gagal dimuat (memerlukan koneksi esm.sh atau Daytona Cloud VM; file: ' + modPath + ').');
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
      setTimeout(function(){ rewritePublicDomAssets(rootEl); }, 40);
      try {
        var obs = new MutationObserver(function(){ rewritePublicDomAssets(rootEl); });
        obs.observe(rootEl, { childList: true, subtree: true });
      } catch(_){}
      postBridge('build-ok',{});
    } catch (err) {
      showBootError(err);
    }
  })();
})(${org.json.JSONObject.quote(payloadB64)});
""".trimIndent()

    val reactHtml = """<!doctype html><html lang="id"><head><meta charset="UTF-8" /><meta name="viewport" content="width=device-width, initial-scale=1.0" />
<link rel="preconnect" href="https://fonts.googleapis.com" />
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
<link href="https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
<script src="https://cdn.tailwindcss.com"></script>
<script crossorigin src="https://cdn.jsdelivr.net/npm/react@18/umd/react.production.min.js"></script>
<script crossorigin src="https://cdn.jsdelivr.net/npm/react-dom@18/umd/react-dom.production.min.js"></script>
<script src="https://cdn.jsdelivr.net/npm/@babel/standalone@7/babel.min.js"></script>
<script src="https://cdn.jsdelivr.net/npm/lucide@latest/dist/umd/lucide.min.js"></script>
<style>${adaptiveThemeCss}html,body,#root{min-height:100%;height:100%;}body{margin:0;font-family:'Plus Jakarta Sans',Inter,system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--ink);}@keyframes adamFadeUp{from{opacity:.01;transform:translateY(8px);}to{opacity:1;transform:translateY(0);}}.adam-motion-enter{animation:adamFadeUp .38s cubic-bezier(.16,1,.3,1) both;}.adam-motion-hover{transition:transform .2s ease,opacity .2s ease;}.adam-motion-hover:hover{transform:translateY(-2px);}.adam-motion-tap:active{transform:scale(.98);}@media (prefers-reduced-motion:reduce){.adam-motion-enter,.adam-motion-hover,.adam-motion-tap{animation:none!important;transition:none!important;}}$combinedCss</style></head>
<body class="antialiased"><div id="root"></div>
<script>$bootScript</script></body></html>"""
    return reactHtml to "react-tsx"
}
