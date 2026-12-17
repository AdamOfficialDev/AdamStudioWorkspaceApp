package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

internal const val CODE_INTEL_VERSION = "v2"
internal const val TS_INTEL_VERSION = "ts-v2"

internal val adamTsIntelJs = """
const fs = require('fs');
const path = require('path');

const APP_ROOT = path.join(process.env.HOME || '/root', 'adam-app');
const SKIP_DIRS = new Set(['.git', 'node_modules', 'dist', 'build', '.next', '.nuxt', '.coverage', 'out']);
const TS_EXTS = new Set(['.ts', '.tsx', '.js', '.jsx', '.mts', '.cts', '.mjs', '.cjs']);

function loadTs() {
  const candidates = [
    path.join(APP_ROOT, 'node_modules', 'typescript'),
    '/tmp/adam-ts/node_modules/typescript',
    '/usr/local/lib/node_modules/typescript',
    '/usr/lib/node_modules/typescript',
    'typescript',
  ];
  for (const c of candidates) {
    try {
      return require(c);
    } catch {}
  }
  return null;
}

function collectTsFiles(dirFilter) {
  const root = dirFilter ? path.join(APP_ROOT, dirFilter.replace(/^\/+/, '')) : APP_ROOT;
  if (!fs.existsSync(root)) return [];
  const out = [];
  const walk = (cur) => {
    let entries;
    try { entries = fs.readdirSync(cur, { withFileTypes: true }); } catch { return; }
    for (const ent of entries) {
      if (ent.isDirectory()) {
        if (SKIP_DIRS.has(ent.name)) continue;
        walk(path.join(cur, ent.name));
      } else if (ent.isFile()) {
        const ext = path.extname(ent.name).toLowerCase();
        if (!TS_EXTS.has(ext)) continue;
        const full = path.join(cur, ent.name);
        try {
          const st = fs.statSync(full);
          if (st.size > 1500000) continue;
          const rel = path.relative(APP_ROOT, full).replace(/\\/g, '/');
          out.push({ rel, full });
        } catch {}
      }
    }
  };
  walk(root);
  return out;
}

function resolveRelImport(fromRel, spec, fileSet) {
  let base;
  if (spec.startsWith('@/')) {
    base = 'src/' + spec.slice(2);
  } else {
    const dir = fromRel.includes('/') ? fromRel.slice(0, fromRel.lastIndexOf('/')) : '';
    const joined = path.posix.normalize((dir ? dir + '/' : '') + spec);
    base = joined.replace(/^\.\//, '');
  }
  const cands = [
    base, base + '.tsx', base + '.ts', base + '.jsx', base + '.js',
    base + '.json', base + '.css',
    base + '/index.tsx', base + '/index.ts', base + '/index.jsx', base + '/index.js',
  ];
  return cands.find((c) => fileSet.has(c)) || null;
}

function extractAstInfo(ts, relPath, text) {
  const ext = path.extname(relPath).toLowerCase();
  const kindMap = {
    '.ts': ts.ScriptKind.TS,
    '.mts': ts.ScriptKind.TS,
    '.cts': ts.ScriptKind.TS,
    '.tsx': ts.ScriptKind.TSX,
    '.js': ts.ScriptKind.JS,
    '.mjs': ts.ScriptKind.JS,
    '.cjs': ts.ScriptKind.JS,
    '.jsx': ts.ScriptKind.JSX,
  };
  const sf = ts.createSourceFile(relPath, text, ts.ScriptTarget.Latest, true, kindMap[ext] || ts.ScriptKind.TSX);
  const symbols = [];
  const imports = [];
  const lines = text.split(/\r?\n/);

  const lineOf = (pos) => sf.getLineAndCharacterOfPosition(pos).line + 1;
  const hasExportMod = (node) => Boolean(node.modifiers && node.modifiers.some((m) => m.kind === ts.SyntaxKind.ExportKeyword));
  const sigAt = (startLine, fallbackName) => {
    const raw = (lines[startLine - 1] || fallbackName || '').trim();
    return raw.slice(0, 120);
  };

  function pushSym(name, symKind, node) {
    if (!name) return;
    const s = lineOf(node.getStart(sf));
    const e = Math.max(s, lineOf(node.getEnd()));
    symbols.push({
      path: relPath,
      name,
      kind: symKind,
      signature: sigAt(s, name),
      startLine: s,
      endLine: e,
      exported: hasExportMod(node),
    });
  }

  const API_ROUTE_RX = /(\/(?:api|v[1-9]\d*|auth|graphql)(?:\/[A-Za-z0-9_:${'$'}{}.,-]+)*)/g;
  const apiSet = new Set();
  function collectApiFromAstText(rawStr) {
    if (!rawStr || apiSet.size >= 24) return;
    let rm;
    API_ROUTE_RX.lastIndex = 0;
    while ((rm = API_ROUTE_RX.exec(rawStr)) !== null) {
      if (rm[1]) apiSet.add(rm[1]);
      if (apiSet.size >= 24) break;
    }
  }

  function visit(node, depth) {
    if (ts.isImportDeclaration(node) && node.moduleSpecifier && ts.isStringLiteral(node.moduleSpecifier)) {
      imports.push(node.moduleSpecifier.text);
    } else if (ts.isExportDeclaration(node) && node.moduleSpecifier && ts.isStringLiteral(node.moduleSpecifier)) {
      imports.push(node.moduleSpecifier.text);
    } else if (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) {
      collectApiFromAstText(node.text);
    } else if (ts.isTemplateExpression(node)) {
      try {
        const rawTpl = node.getText(sf);
        if (rawTpl && rawTpl.length >= 2) collectApiFromAstText(rawTpl.slice(1, -1));
      } catch {}
    } else if (ts.isFunctionDeclaration(node) && node.name) {
      const nm = node.name.text;
      const symKind = nm.startsWith('use') && nm.length > 3 ? 'hook' : (/^[A-Z]/.test(nm) ? 'component' : 'function');
      pushSym(nm, symKind, node);
    } else if (ts.isClassDeclaration(node) && node.name) {
      pushSym(node.name.text, 'class', node);
    } else if (ts.isInterfaceDeclaration(node) && node.name) {
      pushSym(node.name.text, 'interface', node);
    } else if (ts.isTypeAliasDeclaration(node) && node.name) {
      pushSym(node.name.text, 'type', node);
    } else if (ts.isEnumDeclaration(node) && node.name) {
      pushSym(node.name.text, 'enum', node);
    } else if (ts.isVariableStatement(node) && (depth <= 2 || hasExportMod(node))) {
      for (const decl of node.declarationList.declarations) {
        if (ts.isIdentifier(decl.name) && decl.initializer) {
          const nm = decl.name.text;
          const init = decl.initializer;
          if (ts.isArrowFunction(init) || ts.isFunctionExpression(init)) {
            const symKind = nm.startsWith('use') && nm.length > 3 ? 'hook' : (/^[A-Z]/.test(nm) ? 'component' : 'function');
            pushSym(nm, symKind, node);
          } else if (hasExportMod(node) || /^[A-Z]/.test(nm)) {
            pushSym(nm, 'const', node);
          }
        }
      }
    } else if ((ts.isMethodDeclaration(node) || ts.isMethodSignature(node)) && node.name && ts.isIdentifier(node.name)) {
      pushSym(node.name.text, 'method', node);
    }
    ts.forEachChild(node, (ch) => visit(ch, depth + 1));
  }
  visit(sf, 0);
  symbols.sort((a, b) => a.startLine - b.startLine);
  return { symbols: symbols.slice(0, 4000), imports, apiEndpoints: Array.from(apiSet), totalLines: lines.length, lines };
}

function handleQuery(ts, payload) {
  const query = String(payload.query || '').trim();
  const dirFilter = String(payload.dir || '').trim().replace(/^\/+/, '');
  const kind = String(payload.kind || 'all').trim().toLowerCase();
  const isRegex = Boolean(payload.isRegex);
  const includeSnippet = payload.includeSnippet !== false;
  const files = collectTsFiles(dirFilter);
  const qLow = query.toLowerCase();
  const rx = isRegex ? new RegExp(query, 'i') : null;

  const symbolHits = [];
  const lineHits = [];
  const fileHits = [];
  for (const f of files) {
    if (query && f.rel.toLowerCase().includes(qLow) && fileHits.length < 20) {
      fileHits.push(f.rel);
    }
    let text;
    try { text = fs.readFileSync(f.full, 'utf8'); } catch { continue; }
    const info = extractAstInfo(ts, f.rel, text);
    if (query && (kind === 'all' || kind === 'symbol' || kind === 'reference')) {
      for (const s of info.symbols) {
        if (symbolHits.length >= 24) break;
        if (s.name.toLowerCase().includes(qLow) || s.signature.toLowerCase().includes(qLow)) {
          symbolHits.push(s);
        }
      }
    }
    if (query && (kind === 'all' || kind === 'text' || kind === 'reference')) {
      let perFile = 0;
      for (let i = 0; i < info.lines.length; i++) {
        if (lineHits.length >= 24 || perFile >= 6) break;
        const ln = info.lines[i];
        const ok = rx ? rx.test(ln) : ln.toLowerCase().includes(qLow);
        if (ok) {
          const lno = i + 1;
          const enc = info.symbols
            .filter((s) => s.startLine <= lno && s.endLine >= lno)
            .sort((a, b) => (a.endLine - a.startLine) - (b.endLine - b.startLine))[0];
          const hit = {
            path: f.rel,
            line: lno,
            enclosingSymbol: enc ? (enc.name + ' (L' + enc.startLine + '-L' + enc.endLine + ')') : null,
          };
          if (includeSnippet) {
            const st = Math.max(0, lno - 3);
            const en = Math.min(info.lines.length, lno + 2);
            hit.snippet = info.lines.slice(st, en).map((t, k) => ((st + k + 1) === lno ? '>' : ' ') + (st + k + 1) + '| ' + t.slice(0, 160)).join('\n');
          }
          lineHits.push(hit);
          perFile += 1;
        }
      }
    }
  }
  console.log(JSON.stringify({
    ok: true,
    engine: 'typescript-ast',
    indexedFiles: files.length,
    symbolHits,
    lineHits,
    fileHits,
  }));
}

function handleOutline(ts, payload) {
  const rel = String(payload.path || '').trim().replace(/^\/+/, '');
  const q = String(payload.query || '').trim().toLowerCase();
  const full = path.join(APP_ROOT, rel);
  if (!fs.existsSync(full) || !fs.statSync(full).isFile()) {
    console.log(JSON.stringify({ ok: false, fallback: true }));
    return;
  }
  const text = fs.readFileSync(full, 'utf8');
  const info = extractAstInfo(ts, rel, text);
  const out = [];
  for (const s of info.symbols) {
    const tag = '[' + s.kind + (s.exported ? ':export' : '') + '] ';
    const lbl = (s.endLine > s.startLine ? ('L' + s.startLine + '-L' + s.endLine) : ('L' + s.startLine)) + ': ' + tag + s.signature;
    if (!q || lbl.toLowerCase().includes(q) || s.name.toLowerCase().includes(q)) {
      out.push(lbl);
    }
  }
  console.log(JSON.stringify({ ok: true, engine: 'typescript-ast', path: rel, totalLines: info.totalLines, symbols: out.slice(0, 300) }));
}

function handleReadSymbol(ts, payload) {
  const rel = String(payload.path || '').trim().replace(/^\/+/, '');
  const symQ = String(payload.symbolName || '').trim();
  const ctx = Math.max(0, Math.min(30, Number(payload.contextLines || 6)));
  const full = path.join(APP_ROOT, rel);
  if (!fs.existsSync(full) || !fs.statSync(full).isFile()) {
    console.log(JSON.stringify({ ok: false, fallback: true }));
    return;
  }
  const text = fs.readFileSync(full, 'utf8');
  const info = extractAstInfo(ts, rel, text);
  const ql = symQ.toLowerCase();
  let matched = info.symbols.find((s) => s.name.toLowerCase() === ql) ||
    info.symbols.find((s) => s.name.toLowerCase().startsWith(ql)) ||
    info.symbols.find((s) => s.name.toLowerCase().includes(ql) || s.signature.toLowerCase().includes(ql));
  if (!matched) {
    console.log(JSON.stringify({ ok: false, error: "Simbol '" + symQ + "' tidak ditemukan di " + rel, availableSymbols: info.symbols.slice(0, 30).map((s) => s.name + '@L' + s.startLine + '-' + s.endLine) }));
    return;
  }
  const sLine = Math.max(1, matched.startLine - ctx);
  const eLine = Math.min(info.totalLines, matched.endLine + ctx);
  const w = Math.max(3, String(info.totalLines).length);
  const body = info.lines.slice(sLine - 1, eLine).map((ln, idx) => String(sLine + idx).padStart(w, ' ') + '| ' + ln).join('\n').slice(0, 90000);
  const importsHeader = sLine > 15 ? info.lines.slice(0, 40).map((ln, idx) => ({ ln, n: idx + 1 })).filter((x) => /^\s*(import|export)\s+/.test(x.ln)).map((x) => x.n + '| ' + x.ln).join('\n') : '';
  console.log(JSON.stringify({
    ok: true,
    engine: 'typescript-ast',
    path: rel,
    symbol: matched.name,
    kind: matched.kind,
    symbolStartLine: matched.startLine,
    symbolEndLine: matched.endLine,
    startLine: sLine,
    endLine: eLine,
    totalLines: info.totalLines,
    importsHeader,
    content: body,
  }));
}

function handleTrace(ts, payload) {
  const query = String(payload.query || '').trim();
  const entryPath = String(payload.entryPath || '').trim().replace(/^\/+/, '');
  const depth = Math.max(1, Math.min(3, Number(payload.depth || 2)));
  const files = collectTsFiles('');
  const fileSet = new Set(files.map((f) => f.rel));
  const infoMap = new Map();
  const fwd = new Map();
  const rev = new Map();
  for (const f of files) {
    try {
      const text = fs.readFileSync(f.full, 'utf8');
      const info = extractAstInfo(ts, f.rel, text);
      infoMap.set(f.rel, info);
      const imps = [];
      for (const sp of info.imports) {
        if (sp.startsWith('.') || sp.startsWith('@/')) {
          const dst = resolveRelImport(f.rel, sp, fileSet);
          if (dst && dst !== f.rel && !imps.includes(dst)) imps.push(dst);
        }
      }
      fwd.set(f.rel, imps);
      for (const dst of imps) {
        if (!rev.has(dst)) rev.set(dst, []);
        rev.get(dst).push(f.rel);
      }
    } catch {}
  }
  const toks = (query.match(/[A-Za-z0-9_/-]{3,}/g) || []).map((t) => t.toLowerCase());
  const seeds = new Map();
  if (entryPath && fileSet.has(entryPath)) seeds.set(entryPath, 500);
  for (const f of files) {
    let sc = seeds.get(f.rel) || 0;
    const pl = f.rel.toLowerCase();
    for (const t of toks) if (pl.includes(t)) sc += 70;
    const info = infoMap.get(f.rel);
    if (info) {
      for (const s of info.symbols) {
        const nl = s.name.toLowerCase();
        for (const t of toks) {
          if (nl === t) sc += 110;
          else if (nl.includes(t)) sc += 50;
        }
      }
    }
    if (sc > 0) seeds.set(f.rel, sc);
  }
  const ordered = Array.from(seeds.entries()).sort((a, b) => b[1] - a[1]).slice(0, 6).map((x) => x[0]);
  const visited = new Map(ordered.map((p) => [p, 0]));
  const roles = new Map(ordered.map((p) => [p, 'primary']));
  const q = ordered.map((p) => [p, 0]);
  while (q.length > 0 && visited.size < 18) {
    const [cur, hop] = q.shift();
    if (hop >= depth) continue;
    for (const dst of (fwd.get(cur) || [])) {
      if (!visited.has(dst) && visited.size < 18) {
        visited.set(dst, hop + 1);
        roles.set(dst, 'dependency');
        q.push([dst, hop + 1]);
      }
    }
    for (const src of (rev.get(cur) || [])) {
      if (!visited.has(src) && visited.size < 18) {
        visited.set(src, hop + 1);
        roles.set(src, 'dependent');
        q.push([src, hop + 1]);
      }
    }
  }
  const nodes = [];
  const allApiLinks = new Set();
  for (const [p, hop] of visited.entries()) {
    const info = infoMap.get(p);
    const eps = info ? (info.apiEndpoints || []) : [];
    for (const ep of eps) allApiLinks.add(ep);
    nodes.push({
      path: p,
      role: roles.get(p) || 'related',
      hop,
      totalLines: info ? info.totalLines : 0,
      symbols: (info ? info.symbols : []).slice(0, 25).map((s) => ({ name: s.name, kind: s.kind, signature: s.signature, startLine: s.startLine, endLine: s.endLine })),
      imports: fwd.get(p) || [],
      importedBy: rev.get(p) || [],
      apiEndpoints: eps,
    });
  }
  console.log(JSON.stringify({ ok: true, engine: 'typescript-ast', query, entryFiles: ordered, apiLinks: Array.from(allApiLinks), nodes }));
}

(function main() {
  const mode = process.argv[2] || '';
  const payloadB64 = process.argv[3] || '';
  const ts = loadTs();
  if (!ts) {
    console.log(JSON.stringify({ ok: false, fallback: true, reason: 'typescript_not_found' }));
    return;
  }
  const payload = payloadB64 ? JSON.parse(Buffer.from(payloadB64, 'base64').toString('utf8')) : {};
  if (mode === 'query') handleQuery(ts, payload);
  else if (mode === 'outline') handleOutline(ts, payload);
  else if (mode === 'read_symbol') handleReadSymbol(ts, payload);
  else if (mode === 'trace') handleTrace(ts, payload);
  else console.log(JSON.stringify({ ok: false, fallback: true }));
})();
""".trimIndent()

private val adamCodeIntelPy = """
import ast, base64, json, os, re, shutil, sqlite3, subprocess, sys

APP_ROOT = os.path.expanduser("~/adam-app")
DB_PATH = "/tmp/.adam_index.db"
SKIP_DIRS = {
    ".git", "node_modules", "dist", "build", ".next", ".nuxt",
    ".gradle", "__pycache__", ".venv", "venv", "target", "out", "coverage", ".idea"
}
SKIP_EXT = {
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico", ".bmp", ".svg",
    ".woff", ".woff2", ".ttf", ".otf", ".eot", ".pdf", ".zip", ".gz",
    ".tar", ".7z", ".mp3", ".mp4", ".wav", ".ogg", ".webm", ".wasm",
    ".jar", ".so", ".dll", ".exe", ".bin", ".lock", ".map"
}
SKIP_FILES = {"package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb"}

DECL_RE = re.compile(
    r'^\s*(?:export\s+(?:default\s+)?)?(?:public\s+|private\s+|protected\s+|internal\s+|open\s+|override\s+|final\s+|abstract\s+|static\s+|suspend\s+|async\s+|pub\s+)*'
    r'(data\s+class|sealed\s+class|enum\s+class|class|interface|object|struct|trait|enum|type|fun|function|def|fn|const|let|var)\s+([A-Za-z_][A-Za-z0-9_${'$'}]*)'
)
ARROW_RE = re.compile(
    r'^\s*(?:export\s+(?:default\s+)?)?(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_${'$'}]*)\s*=\s*(?:async\s+)?(?:\([^)]*\)|[A-Za-z_][A-Za-z0-9_${'$'}]*)\s*=>'
)
METHOD_RE = re.compile(r'^\s*(?:public\s+|private\s+|protected\s+|static\s+|async\s+)*([A-Za-z_][A-Za-z0-9_${'$'}]*)\s*\([^;{}]*\)\s*(?::\s*[^{]+)?\{')
GO_RE = re.compile(r'^\s*func\s+(?:\([^)]*\)\s*)?([A-Za-z_][A-Za-z0-9_]*)')
HEADING_RE = re.compile(r'^\s*(#{1,4})\s+(.+)$')
IMPORT_RE = re.compile(r'(?:^|\n)\s*(?:import|export)\s+(?:[^\x27"]*?\s+from\s+)?[\x27"]([^\x27"\n]+)[\x27"]|import\(\s*[\x27"]([^\x27"\n]+)[\x27"]\s*\)|require\(\s*[\x27"]([^\x27"\n]+)[\x27"]\s*\)')
API_ROUTE_RE = re.compile(r'[\x27"`](/(?:api|v[1-9]\d*|auth|graphql)(?:/[A-Za-z0-9_:${'$'}{}.,-]+)*)[\x27"`]')
SKIP_KW = {"if", "for", "while", "switch", "catch", "when", "return", "else", "try", "synchronized"}


def ensure_db():
    conn = sqlite3.connect(DB_PATH)
    conn.execute("CREATE TABLE IF NOT EXISTS files (path TEXT PRIMARY KEY, mtime INTEGER, size INTEGER, total_lines INTEGER DEFAULT 0)")
    try:
        conn.execute("ALTER TABLE files ADD COLUMN total_lines INTEGER DEFAULT 0")
    except Exception:
        pass
    conn.execute(
        "CREATE TABLE IF NOT EXISTS symbols ("
        "path TEXT, name TEXT, kind TEXT, signature TEXT, start_line INTEGER, end_line INTEGER)"
    )
    conn.execute("CREATE TABLE IF NOT EXISTS deps (src_path TEXT, dst_path TEXT)")
    conn.execute("CREATE TABLE IF NOT EXISTS routes (path TEXT, route TEXT)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_sym_name ON symbols(name)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_sym_path ON symbols(path)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_deps_src ON deps(src_path)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_deps_dst ON deps(dst_path)")
    return conn


def strip_comments_preserving_lines(source, is_py=False):
    out = []
    i = 0
    n = len(source)
    in_str = None
    in_block = False
    while i < n:
        c = source[i]
        nxt = source[i + 1] if i + 1 < n else ""
        if in_block:
            if c == "*" and nxt == "/":
                in_block = False
                i += 2
            else:
                if c == "\n":
                    out.append("\n")
                i += 1
            continue
        if in_str is not None:
            out.append(c)
            if c == "\\" and nxt:
                out.append(nxt)
                i += 2
                continue
            if c == in_str:
                in_str = None
            i += 1
            continue
        if not is_py and c == "/" and nxt == "*":
            in_block = True
            i += 2
            continue
        if not is_py and c == "/" and nxt == "/":
            while i < n and source[i] != "\n":
                i += 1
            continue
        if is_py and c == "#":
            while i < n and source[i] != "\n":
                i += 1
            continue
        if c in ("'", '"', "`"):
            in_str = c
        out.append(c)
        i += 1
    return "".join(out)


def find_brace_end(lines, start_idx):
    depth = 0
    seen = False
    in_str = None
    in_block = False
    limit = min(len(lines) - 1, start_idx + 20000)
    for j in range(start_idx, limit + 1):
        ln = lines[j]
        if in_str != "`":
            in_str = None
        esc = False
        k = 0
        while k < len(ln):
            ch = ln[k]
            nxt = ln[k + 1] if k + 1 < len(ln) else ""
            if in_block:
                if ch == "*" and nxt == "/":
                    in_block = False
                    k += 2
                else:
                    k += 1
                continue
            if esc:
                esc = False
                k += 1
                continue
            if ch == "\\" and in_str is not None:
                esc = True
                k += 1
                continue
            if in_str is not None:
                if ch == in_str:
                    in_str = None
                k += 1
                continue
            if ch == "/" and nxt == "*":
                in_block = True
                k += 2
                continue
            if ch == "/" and nxt == "/":
                break
            if ch in ("'", '"', "`"):
                in_str = ch
                k += 1
                continue
            if ch == "{":
                depth += 1
                seen = True
            elif ch == "}":
                depth -= 1
                if seen and depth <= 0:
                    return j + 1
            k += 1
        if not seen and not in_block and in_str is None and j > start_idx + 2:
            break
    return start_idx + 1


def extract_symbols(rel_path, text):
    ext = os.path.splitext(rel_path)[1].lower()
    lines = text.splitlines()
    out = []
    if ext == ".py":
        try:
            tree = ast.parse(text)
            for node in ast.walk(tree):
                if isinstance(node, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
                    s = getattr(node, "lineno", 1)
                    e = getattr(node, "end_lineno", s)
                    kind = "class" if isinstance(node, ast.ClassDef) else "function"
                    sig = lines[s - 1].strip()[:110] if 0 < s <= len(lines) else node.name
                    out.append((rel_path, node.name, kind, sig, s, max(s, e)))
            out.sort(key=lambda x: x[4])
            return out[:400]
        except Exception:
            pass

    is_md = ext in (".md", ".mdx")
    cf_lines = lines if is_md else strip_comments_preserving_lines(text, is_py=(ext == ".py")).splitlines()
    prev_ann = ""
    outer_in_bt = False
    for idx, raw in enumerate(lines):
        code_raw = cf_lines[idx] if idx < len(cf_lines) else raw
        started_in_bt = outer_in_bt
        if not is_md and ext != ".py":
            in_q = "`" if outer_in_bt else None
            esc = False
            for ch in code_raw:
                if esc:
                    esc = False
                    continue
                if ch == "\\" and in_q is not None:
                    esc = True
                    continue
                if in_q is not None:
                    if ch == in_q:
                        in_q = None
                elif ch in ("'", '"', "`"):
                    in_q = ch
            outer_in_bt = (in_q == "`")
        trimmed = code_raw.strip()
        if started_in_bt or not trimmed or trimmed.startswith("//") or trimmed.startswith("/*") or trimmed.startswith("*"):
            continue
        if trimmed.startswith("@"):
            prev_ann = trimmed
            continue
        lno = idx + 1
        name = None
        kind = "symbol"
        if is_md:
            m = HEADING_RE.match(code_raw)
            if m:
                kind = "heading"
                name = m.group(2).strip()
        else:
            am = ARROW_RE.match(code_raw)
            dm = None if am else DECL_RE.match(code_raw)
            gm = GO_RE.match(code_raw) if (not am and not dm and ext == ".go") else None
            mm = METHOD_RE.match(code_raw) if (not am and not dm and not gm and ext != ".py") else None
            if am:
                kind = "function"
                name = am.group(1)
            elif dm:
                kw = dm.group(1).lower()
                sym = dm.group(2)
                indent = len(raw) - len(raw.lstrip())
                if not (kw in ("const", "let", "var") and indent > 0 and not trimmed.startswith("export ") and not sym.startswith("use") and not sym[0].isupper()):
                    kind = "composable" if ("Composable" in prev_ann and kw in ("fun", "function")) else kw
                    name = sym
            elif gm:
                kind = "function"
                name = gm.group(1)
            elif mm:
                cand = mm.group(1)
                if cand not in SKIP_KW:
                    kind = "method"
                    name = cand
        if name:
            end_l = lno if is_md else max(lno, find_brace_end(lines, idx))
            sig = (("@Composable " if "Composable" in prev_ann else "") + trimmed)[:110]
            out.append((rel_path, name, kind, sig, lno, end_l))
        prev_ann = ""
    return out[:4000]


def resolve_import_path(from_path, spec, known_set):
    if spec.startswith("@/"):
        base = "src/" + spec[2:]
    else:
        parts = from_path.split("/")[:-1]
        for seg in spec.split("/"):
            if not seg or seg == ".":
                continue
            elif seg == "..":
                if parts:
                    parts.pop()
            else:
                parts.append(seg)
        base = "/".join(parts)
    for cand in (
        base, base + ".tsx", base + ".ts", base + ".jsx", base + ".js",
        base + ".json", base + ".css",
        base + "/index.tsx", base + "/index.ts", base + "/index.jsx", base + "/index.js",
    ):
        if cand in known_set:
            return cand
    return None


def iter_source_files():
    if not os.path.isdir(APP_ROOT):
        return
    for cur_root, dirs, files in os.walk(APP_ROOT):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        for fn in files:
            if fn in SKIP_FILES:
                continue
            ext = os.path.splitext(fn)[1].lower()
            if ext in SKIP_EXT:
                continue
            full = os.path.join(cur_root, fn)
            rel = os.path.relpath(full, APP_ROOT).replace("\\", "/")
            try:
                st = os.stat(full)
                if st.st_size > 2_000_000:
                    continue
                yield rel, full, int(st.st_mtime), int(st.st_size)
            except OSError:
                continue


def sync_index(conn):
    existing = {row[0]: (row[1], row[2]) for row in conn.execute("SELECT path, mtime, size FROM files")}
    all_entries = list(iter_source_files())
    seen = {rel for rel, _, _, _ in all_entries}
    updated = 0
    pending_imports = []
    for rel, full, mtime, size in all_entries:
        prev = existing.get(rel)
        if prev == (mtime, size):
            continue
        try:
            with open(full, "r", encoding="utf-8", errors="ignore") as f:
                text = f.read()
        except OSError:
            continue
        total_lines = len(text.splitlines())
        syms = extract_symbols(rel, text)
        conn.execute("DELETE FROM symbols WHERE path = ?", (rel,))
        if syms:
            conn.executemany(
                "INSERT INTO symbols(path, name, kind, signature, start_line, end_line) VALUES (?, ?, ?, ?, ?, ?)",
                syms,
            )
        conn.execute("DELETE FROM routes WHERE path = ?", (rel,))
        is_py_src = rel.lower().endswith(".py")
        clean_text = strip_comments_preserving_lines(text, is_py=is_py_src)
        rts = []
        if is_py_src:
            try:
                py_tree = ast.parse(text)
                py_rts = []
                for node in ast.walk(py_tree):
                    if isinstance(node, ast.Constant) and isinstance(node.value, str):
                        for rm in re.finditer(r'(/(?:api|v[1-9]\d*|auth|graphql)(?:/[A-Za-z0-9_:${'$'}{}.,-]+)*)', node.value):
                            py_rts.append(rm.group(1))
                rts = list(dict.fromkeys(py_rts))
            except Exception:
                rts = list(dict.fromkeys(m.group(1) for m in API_ROUTE_RE.finditer(clean_text)))
        else:
            rts = list(dict.fromkeys(m.group(1) for m in API_ROUTE_RE.finditer(clean_text)))
        if rts:
            conn.executemany("INSERT INTO routes(path, route) VALUES (?, ?)", [(rel, r) for r in rts[:30]])
        specs = []
        for m in IMPORT_RE.finditer(clean_text):
            sp = (m.group(1) or m.group(2) or m.group(3) or "").strip()
            if sp.startswith(".") or sp.startswith("@/"):
                specs.append(sp)
        pending_imports.append((rel, specs))
        conn.execute(
            "INSERT OR REPLACE INTO files(path, mtime, size, total_lines) VALUES (?, ?, ?, ?)",
            (rel, mtime, size, total_lines),
        )
        updated += 1
    for rel, specs in pending_imports:
        conn.execute("DELETE FROM deps WHERE src_path = ?", (rel,))
        edges = []
        for sp in specs:
            dst = resolve_import_path(rel, sp, seen)
            if dst and dst != rel:
                edges.append((rel, dst))
        if edges:
            conn.executemany("INSERT INTO deps(src_path, dst_path) VALUES (?, ?)", list(dict.fromkeys(edges)))
    removed = [p for p in existing if p not in seen]
    for p in removed:
        conn.execute("DELETE FROM symbols WHERE path = ?", (p,))
        conn.execute("DELETE FROM deps WHERE src_path = ? OR dst_path = ?", (p, p))
        conn.execute("DELETE FROM routes WHERE path = ?", (p,))
        conn.execute("DELETE FROM files WHERE path = ?", (p,))
    conn.commit()
    return len(seen), updated


def enclosing_symbol(conn, rel_path, line_no):
    row = conn.execute(
        "SELECT name, start_line, end_line FROM symbols "
        "WHERE path = ? AND start_line <= ? AND end_line >= ? "
        "ORDER BY (end_line - start_line) ASC LIMIT 1",
        (rel_path, line_no, line_no),
    ).fetchone()
    if row:
        return f"{row[0]} (L{row[1]}-L{row[2]})"
    return None


def read_snippet(rel_path, line_no):
    full = os.path.join(APP_ROOT, rel_path)
    try:
        with open(full, "r", encoding="utf-8", errors="ignore") as f:
            lines = f.read().splitlines()
        s = max(0, line_no - 3)
        e = min(len(lines), line_no + 2)
        return "\n".join(
            f"{'>' if (i + 1) == line_no else ' '}{i + 1}| {lines[i][:160]}"
            for i in range(s, e)
        )
    except OSError:
        return ""


def fast_text_search(query, dir_filter, is_regex, limit=25):
    search_root = os.path.join(APP_ROOT, dir_filter.strip("/")) if dir_filter else APP_ROOT
    if not os.path.exists(search_root):
        return []
    hits = []
    rg = shutil.which("rg")
    if rg:
        cmd = [rg, "-n", "--no-heading", "--with-filename", "-i", "--max-count", "6"]
        if not is_regex:
            cmd.append("-F")
        for d in SKIP_DIRS:
            cmd.extend(["-g", f"!{d}/**"])
        cmd.extend([query, search_root])
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=8)
        for ln in res.stdout.splitlines():
            parts = ln.split(":", 2)
            if len(parts) >= 3:
                rel = os.path.relpath(parts[0], APP_ROOT).replace("\\", "/")
                try:
                    lno = int(parts[1])
                    hits.append((rel, lno))
                except ValueError:
                    pass
            if len(hits) >= limit:
                break
        return hits

    q_low = query.lower()
    rx = re.compile(query, re.I) if is_regex else None
    for rel, full, _, _ in iter_source_files():
        if dir_filter and not rel.startswith(dir_filter.strip("/")):
            continue
        try:
            with open(full, "r", encoding="utf-8", errors="ignore") as f:
                c_in_file = 0
                for idx, ln in enumerate(f):
                    ok = bool(rx.search(ln)) if rx else (q_low in ln.lower())
                    if ok:
                        hits.append((rel, idx + 1))
                        c_in_file += 1
                        if c_in_file >= 6 or len(hits) >= limit:
                            break
        except OSError:
            continue
        if len(hits) >= limit:
            break
    return hits


def handle_query(payload):
    conn = ensure_db()
    total_files, _ = sync_index(conn)
    query = (payload.get("query") or "").strip()
    dir_filter = (payload.get("dir") or "").strip().lstrip("/")
    kind = (payload.get("kind") or "all").strip().lower()
    is_regex = bool(payload.get("isRegex", False))
    include_snippet = bool(payload.get("includeSnippet", True))

    symbol_hits = []
    if kind in ("all", "symbol") and query:
        like_q = f"%{query.lower()}%"
        rows = conn.execute(
            "SELECT path, name, kind, signature, start_line, end_line FROM symbols "
            "WHERE LOWER(name) LIKE ? OR LOWER(signature) LIKE ? "
            "ORDER BY CASE WHEN LOWER(name)=? THEN 0 WHEN LOWER(name) LIKE ? THEN 1 ELSE 2 END, start_line ASC LIMIT 24",
            (like_q, like_q, query.lower(), f"{query.lower()}%"),
        ).fetchall()
        for r in rows:
            if dir_filter and not r[0].startswith(dir_filter):
                continue
            symbol_hits.append({
                "path": r[0], "name": r[1], "kind": r[2],
                "signature": r[3], "startLine": r[4], "endLine": r[5]
            })

    line_hits = []
    if kind in ("all", "text") and query:
        for rel, lno in fast_text_search(query, dir_filter, is_regex, limit=20):
            item = {
                "path": rel,
                "line": lno,
                "enclosingSymbol": enclosing_symbol(conn, rel, lno),
            }
            if include_snippet:
                item["snippet"] = read_snippet(rel, lno)
            line_hits.append(item)

    file_hits = []
    if kind in ("all", "file") and query:
        ql = query.lower()
        rows = conn.execute("SELECT path FROM files").fetchall()
        for (p,) in rows:
            if (not dir_filter or p.startswith(dir_filter)) and ql in p.lower():
                file_hits.append(p)
                if len(file_hits) >= 20:
                    break

    print(json.dumps({
        "ok": True,
        "indexedFiles": total_files,
        "symbolHits": symbol_hits,
        "lineHits": line_hits,
        "fileHits": file_hits,
    }, ensure_ascii=False))


def handle_outline(payload):
    rel = (payload.get("path") or "").strip().lstrip("/")
    q = (payload.get("query") or "").strip().lower()
    full = os.path.join(APP_ROOT, rel)
    if not os.path.isfile(full):
        print(json.dumps({"ok": False, "error": f"File tidak ditemukan di VM: {rel}"}))
        return
    with open(full, "r", encoding="utf-8", errors="ignore") as f:
        text = f.read()
    syms = extract_symbols(rel, text)
    out = []
    for _, name, _, sig, s, e in syms:
        lbl = f"L{s}-L{e}: {sig}" if e > s else f"L{s}: {sig}"
        if not q or q in lbl.lower() or q in name.lower():
            out.append(lbl)
    print(json.dumps({"ok": True, "path": rel, "totalLines": len(text.splitlines()), "symbols": out[:300]}, ensure_ascii=False))


def handle_read_symbol(payload):
    rel = (payload.get("path") or "").strip().lstrip("/")
    sym_q = (payload.get("symbolName") or "").strip()
    ctx = max(0, min(30, int(payload.get("contextLines", 6) or 6)))
    full = os.path.join(APP_ROOT, rel)
    if not os.path.isfile(full):
        print(json.dumps({"ok": False, "error": f"File tidak ditemukan di VM: {rel}"}))
        return
    with open(full, "r", encoding="utf-8", errors="ignore") as f:
        text = f.read()
    lines = text.splitlines()
    syms = extract_symbols(rel, text)
    ql = sym_q.lower()
    matched = next((s for s in syms if s[1].lower() == ql), None)
    if matched is None:
        matched = next((s for s in syms if s[1].lower().startswith(ql)), None)
    if matched is None:
        matched = next((s for s in syms if ql in s[1].lower() or ql in s[3].lower()), None)
    if matched is None:
        print(json.dumps({"ok": False, "error": f"Simbol '{sym_q}' tidak ditemukan di {rel}", "availableSymbols": [f"{s[1]}@L{s[4]}-{s[5]}" for s in syms[:30]]}, ensure_ascii=False))
        return
    s_line = max(1, matched[4] - ctx)
    e_line = min(len(lines), matched[5] + ctx)
    width = max(3, len(str(len(lines))))
    slice_lines = [f"{str(i + 1).rjust(width)}| {lines[i]}" for i in range(s_line - 1, e_line)]
    body = "\n".join(slice_lines)[:90000]
    imports_hdr = "\n".join(f"{i + 1}| {ln}" for i, ln in enumerate(lines[:40]) if ln.lstrip().startswith(("import ", "from ", "package ")))
    print(json.dumps({
        "ok": True,
        "path": rel,
        "symbol": matched[1],
        "kind": matched[2],
        "symbolStartLine": matched[4],
        "symbolEndLine": matched[5],
        "startLine": s_line,
        "endLine": e_line,
        "totalLines": len(lines),
        "importsHeader": imports_hdr if s_line > 15 else "",
        "content": body,
    }, ensure_ascii=False))


def handle_trace(payload):
    conn = ensure_db()
    total_files, _ = sync_index(conn)
    query = (payload.get("query") or "").strip()
    entry_path = (payload.get("entryPath") or "").strip().lstrip("/")
    depth = max(1, min(3, int(payload.get("depth", 2) or 2)))
    toks = [t.lower() for t in re.findall(r"[A-Za-z0-9_/-]{3,}", query)]
    seeds = {}
    if entry_path:
        row = conn.execute("SELECT path FROM files WHERE path = ?", (entry_path,)).fetchone()
        if row:
            seeds[entry_path] = 500
    all_files = conn.execute("SELECT path, total_lines FROM files").fetchall()
    tlines = {p: (tl or 0) for p, tl in all_files}
    for (p, _) in all_files:
        sc = seeds.get(p, 0)
        pl = p.lower()
        for t in toks:
            if t in pl:
                sc += 70
        if sc > 0:
            seeds[p] = sc
    for t in toks[:6]:
        for (p, nm, s, e) in conn.execute(
            "SELECT path, name, start_line, end_line FROM symbols WHERE LOWER(name) LIKE ? LIMIT 30", (f"%{t}%",)
        ):
            seeds[p] = seeds.get(p, 0) + (110 if nm.lower() == t else 50)
        for (p, rt) in conn.execute("SELECT path, route FROM routes WHERE LOWER(route) LIKE ? LIMIT 20", (f"%{t}%",)):
            seeds[p] = seeds.get(p, 0) + 75
    ordered = [p for p, _ in sorted(seeds.items(), key=lambda x: -x[1])[:6]]
    visited = {p: 0 for p in ordered}
    roles = {p: "primary" for p in ordered}
    q = [(p, 0) for p in ordered]
    while q and len(visited) < 18:
        cur, hop = q.pop(0)
        if hop >= depth:
            continue
        for (dst,) in conn.execute("SELECT dst_path FROM deps WHERE src_path = ?", (cur,)):
            if dst not in visited and len(visited) < 18:
                visited[dst] = hop + 1
                roles[dst] = "dependency"
                q.append((dst, hop + 1))
        for (src,) in conn.execute("SELECT src_path FROM deps WHERE dst_path = ?", (cur,)):
            if src not in visited and len(visited) < 18:
                visited[src] = hop + 1
                roles[src] = "dependent"
                q.append((src, hop + 1))
    nodes = []
    for p, hop in visited.items():
        syms = [
            {"name": r[0], "kind": r[1], "signature": r[2], "startLine": r[3], "endLine": r[4]}
            for r in conn.execute("SELECT name, kind, signature, start_line, end_line FROM symbols WHERE path = ? LIMIT 25", (p,))
        ]
        imps = [r[0] for r in conn.execute("SELECT dst_path FROM deps WHERE src_path = ?", (p,))]
        imp_by = [r[0] for r in conn.execute("SELECT src_path FROM deps WHERE dst_path = ?", (p,))]
        rts = [r[0] for r in conn.execute("SELECT route FROM routes WHERE path = ?", (p,))]
        nodes.append({
            "path": p, "role": roles[p], "hop": hop, "totalLines": tlines.get(p, 0),
            "symbols": syms, "imports": imps, "importedBy": imp_by, "apiEndpoints": rts,
        })
    print(json.dumps({"ok": True, "indexedFiles": total_files, "entryFiles": ordered, "nodes": nodes}, ensure_ascii=False))


if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else "index"
    if mode == "index":
        c = ensure_db()
        total, upd = sync_index(c)
        print(json.dumps({"ok": True, "indexedFiles": total, "updatedFiles": upd}))
    elif mode == "query":
        data = json.loads(base64.b64decode(sys.argv[2]).decode("utf-8"))
        handle_query(data)
    elif mode == "outline":
        data = json.loads(base64.b64decode(sys.argv[2]).decode("utf-8"))
        handle_outline(data)
    elif mode == "read_symbol":
        data = json.loads(base64.b64decode(sys.argv[2]).decode("utf-8"))
        handle_read_symbol(data)
    elif mode == "trace":
        data = json.loads(base64.b64decode(sys.argv[2]).decode("utf-8"))
        handle_trace(data)
""".trimIndent()

private fun normalizePrettyPwd(rawPwd: String, fallback: String): String {
    if (rawPwd.isBlank()) return fallback
    val m = Regex("^/(?:home/[^/]+|root)(/.*)?$").find(rawPwd)
    if (m != null) {
        val suffix = m.groupValues[1]
        return if (suffix.isEmpty()) "~" else "~$suffix"
    }
    return rawPwd
}

private const val FAST_META_PREFIX = "__ADAM_META__="

internal fun isStreamingShellCommand(command: String): Boolean {
    val clean = command.trim()
    if (clean.isEmpty()) return false
    val segments = clean.split(Regex("(?:&&|\\|\\||;|\\||\\n)+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    val versionFlagRegex = Regex("^(?:node|npm|npx|yarn|pnpm|bun|python|python3|pip|pip3|gradle|./gradlew|go|cargo|docker)\\s+(?:-v|-V|--version)\\b")
    val heavyCmdRegex = Regex(
        "^(?:npm|npx|yarn|pnpm|bun|vite|next|astro|tsc|pytest|pip|pip3|python|python3|node|\\./gradlew|gradle|cargo|docker|apt|apt-get|sleep|watch)\\b|" +
            "^go\\s+(?:build|test|run|mod)\\b|" +
            "^git\\s+(?:clone|pull|fetch|push|submodule)\\b|" +
            "^tail\\s+[^\\n]*-f\\b",
        RegexOption.IGNORE_CASE,
    )
    return segments.any { seg ->
        if (versionFlagRegex.containsMatchIn(seg)) return@any false
        heavyCmdRegex.containsMatchIn(seg)
    }
}

internal fun parseFastExecMetaOutput(
    rawOutput: String,
    fallbackExitCode: Int,
    currentCwd: String,
): Pair<DaytonaExecResult, String> {
    val lines = rawOutput.lines().toMutableList()
    val metaIdx = lines.indexOfLast { it.startsWith(FAST_META_PREFIX) }
    if (metaIdx < 0) {
        return DaytonaExecResult(
            exitCode = fallbackExitCode,
            output = rawOutput.trimEnd('\r', '\n'),
            toolboxBaseUrl = "",
        ) to currentCwd
    }
    val metaLine = lines[metaIdx].removePrefix(FAST_META_PREFIX)
    lines.removeAt(metaIdx)
    val pipeIdx = metaLine.indexOf('|')
    val parsedExit = if (pipeIdx >= 0) {
        metaLine.substring(0, pipeIdx).trim().toIntOrNull() ?: fallbackExitCode
    } else {
        metaLine.trim().toIntOrNull() ?: fallbackExitCode
    }
    val rawPwd = if (pipeIdx >= 0) metaLine.substring(pipeIdx + 1).trim() else ""
    val nextCwd = normalizePrettyPwd(rawPwd, currentCwd)
    val cleanedOutput = lines.joinToString("\n").trimEnd('\r', '\n')
    return DaytonaExecResult(
        exitCode = parsedExit,
        output = cleanedOutput,
        toolboxBaseUrl = "",
    ) to nextCwd
}

internal suspend fun DaytonaClient.execShellWithCwdStreamingImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    command: String,
    currentCwd: String = "~/adam-app",
    timeoutSec: Int = 240,
    apiKey: String,
    apiUrl: String? = null,
    onProgressOutput: (String) -> Unit = {},
): Pair<DaytonaExecResult, String> {
    val resolvedDir = when {
        currentCwd.startsWith("~/") -> "\$HOME/${currentCwd.removePrefix("~/")}"
        currentCwd == "~" -> "\$HOME"
        currentCwd.isBlank() -> "\$HOME/adam-app"
        else -> currentCwd
    }
    val pathBootstrap = """
        export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
        if ! command -v node >/dev/null 2>&1 && [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
    """.trimIndent()

    // Fast-path: execute quick commands (ls, pwd, git status, cat, cd, version checks) in 1 HTTP roundtrip
    if (!isStreamingShellCommand(command)) {
        val fastScriptB64 = toB64(
            """
            $pathBootstrap
            mkdir -p "${'$'}HOME/adam-app"
            cd "$resolvedDir" 2>/dev/null || cd "${'$'}HOME/adam-app"
            {
              $command
            } 2>&1
            __EC=${'$'}?
            printf '\n${FAST_META_PREFIX}%s|%s\n' "${'$'}__EC" "${'$'}(pwd)"
            """.trimIndent()
        )
        val fastRes = execCommand(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = "echo '$fastScriptB64' | base64 -d | bash",
            timeoutSec = minOf(timeoutSec.coerceIn(10, 45), 25),
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        val (parsedExec, nextCwd) = parseFastExecMetaOutput(
            rawOutput = fastRes.output,
            fallbackExitCode = fastRes.exitCode,
            currentCwd = currentCwd,
        )
        return parsedExec.copy(toolboxBaseUrl = fastRes.toolboxBaseUrl) to nextCwd
    }

    val runId = "${System.currentTimeMillis()}_${(1000..9999).random()}"
    val logFile = "/tmp/adam-cmd-$runId.log"
    val ecFile = "/tmp/adam-cmd-$runId.ec"
    val pwdFile = "/tmp/adam-cmd-$runId.pwd"
    val pidFile = "/tmp/adam-cmd-$runId.pid"

    val wrappedCmdB64 = toB64(
        """
        $pathBootstrap
        mkdir -p "${'$'}HOME/adam-app"
        cd "$resolvedDir" 2>/dev/null || cd "${'$'}HOME/adam-app"
        {
          $command
        } >"$logFile" 2>&1
        __EC=${'$'}?
        pwd > "$pwdFile"
        printf '%s' "${'$'}__EC" > "$ecFile"
        """.trimIndent()
    )

    val launcherCmd = """
        rm -f "$logFile" "$ecFile" "$pwdFile" "$pidFile"
        echo '$wrappedCmdB64' | base64 -d > "/tmp/adam-cmd-$runId.sh"
        nohup bash "/tmp/adam-cmd-$runId.sh" >/dev/null 2>&1 </dev/null &
        echo ${'$'}! > "$pidFile"
    """.trimIndent()

    val launchRes = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = toolboxBaseUrl,
        command = launcherCmd,
        timeoutSec = 25,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    var tb = launchRes.toolboxBaseUrl
    val startedMs = System.currentTimeMillis()
    val maxWaitMs = timeoutSec.coerceIn(30, 600) * 1000L
    var lastEmitted = ""
    var lastByteOffset = 0L
    val rollingLog = StringBuilder()
    var finalExitCode = 1
    var completedNormally = false
    var nextCwd = currentCwd
    var pollIndex = 0

    try {
        while (System.currentTimeMillis() - startedMs < maxWaitMs) {
            val pollDelayMs = when (pollIndex) {
                0 -> 350L
                1 -> 700L
                2 -> 1400L
                else -> 2400L
            }
            delay(pollDelayMs)
            pollIndex += 1
            val pollCmd = buildStreamingPollCommand(
                ecFile = ecFile,
                pwdFile = pwdFile,
                logFile = logFile,
                lastByteOffset = lastByteOffset,
            )
            val pollRes = execCommand(
                sandboxId = sandboxId,
                toolboxBaseUrl = tb,
                command = pollCmd,
                timeoutSec = 25,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
            tb = pollRes.toolboxBaseUrl
            val parsed = parseStreamingPollOutput(
                rawOut = pollRes.output,
                currentOffset = lastByteOffset,
                rollingLog = rollingLog,
                fallbackCwd = currentCwd,
            )
            lastByteOffset = parsed.nextOffset
            if (parsed.visibleTail.isNotBlank() && parsed.visibleTail != lastEmitted) {
                lastEmitted = parsed.visibleTail
                onProgressOutput(parsed.visibleTail)
            }
            if (parsed.doneExitCode != null) {
                finalExitCode = parsed.doneExitCode
                completedNormally = true
                nextCwd = parsed.nextCwd
                return DaytonaExecResult(
                    exitCode = finalExitCode,
                    output = parsed.visibleTail,
                    toolboxBaseUrl = tb,
                ) to nextCwd
            }
        }
        return DaytonaExecResult(
            exitCode = 124,
            output = (lastEmitted.ifBlank { "" } + "\n[Timeout setelah ${timeoutSec}s menunggu perintah selesai]").trim(),
            toolboxBaseUrl = tb,
        ) to nextCwd
    } finally {
        val cleanupCmd = "rm -f \"$logFile\" \"$ecFile\" \"$pwdFile\" \"$pidFile\" \"/tmp/adam-cmd-$runId.sh\""
        if (completedNormally) {
            withContext(NonCancellable) {
                withTimeoutOrNull(4_000L) {
                    runCatching {
                        execCommand(
                            sandboxId = sandboxId,
                            toolboxBaseUrl = tb,
                            command = cleanupCmd,
                            timeoutSec = 10,
                            apiKey = apiKey,
                            apiUrl = apiUrl,
                        )
                    }
                }
            }
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    execCommand(
                        sandboxId = sandboxId,
                        toolboxBaseUrl = tb,
                        command = cleanupCmd,
                        timeoutSec = 15,
                        apiKey = apiKey,
                        apiUrl = apiUrl,
                    )
                }
            }
        }
    }
}

internal fun buildStreamingPollCommand(
    ecFile: String,
    pwdFile: String,
    logFile: String,
    lastByteOffset: Long,
): String {
    val safeOffset = lastByteOffset.coerceAtLeast(0L)
    val tailStartByte = safeOffset + 1L
    return """
        DONE_FLAG=0
        if [ -f "$ecFile" ]; then
          DONE_FLAG=1
          echo "__ADAM_DONE__=$(cat "$ecFile" 2>/dev/null)"
          echo "__ADAM_PWD__=$(cat "$pwdFile" 2>/dev/null)"
        else
          echo "__ADAM_RUN__"
        fi
        if [ -f "$logFile" ]; then
          CUR_SIZE=${'$'}(wc -c < "$logFile" 2>/dev/null | tr -d ' ' || echo 0)
          if [ "${'$'}CUR_SIZE" -gt "$safeOffset" ]; then
            DELTA_BYTES=${'$'}((CUR_SIZE - $safeOffset))
            if [ "${'$'}DONE_FLAG" -eq 1 ] && [ "${'$'}DELTA_BYTES" -gt 24576 ]; then
              echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
              echo "__ADAM_LOG_RESET__"
              tail -n 140 "$logFile" 2>/dev/null
            elif [ "${'$'}DELTA_BYTES" -gt 24576 ]; then
              NEXT_OFF=${'$'}(($safeOffset + 24576))
              echo "__ADAM_OFFSET__=${'$'}NEXT_OFF"
              echo "__ADAM_LOG_DELTA__"
              tail -c +$tailStartByte "$logFile" 2>/dev/null | head -c 24576
            else
              echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
              echo "__ADAM_LOG_DELTA__"
              tail -c +$tailStartByte "$logFile" 2>/dev/null
            fi
          elif [ "${'$'}CUR_SIZE" -lt "$safeOffset" ] && [ "${'$'}CUR_SIZE" -gt 0 ]; then
            echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
            echo "__ADAM_LOG_RESET__"
            tail -n 140 "$logFile" 2>/dev/null
          else
            echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
            echo "__ADAM_NO_CHANGE__"
          fi
        else
          echo "__ADAM_OFFSET__=0"
          echo "__ADAM_NO_CHANGE__"
        fi
    """.trimIndent()
}

internal data class StreamingPollUpdate(
    val nextOffset: Long,
    val visibleTail: String,
    val doneExitCode: Int?,
    val nextCwd: String,
)

internal fun parseStreamingPollOutput(
    rawOut: String,
    currentOffset: Long,
    rollingLog: StringBuilder,
    fallbackCwd: String,
): StreamingPollUpdate {
    val resetMarker = "__ADAM_LOG_RESET__\n"
    val deltaMarker = "__ADAM_LOG_DELTA__\n"
    val legacyMarker = "__ADAM_LOG_START__\n"
    val noChangeMarker = "__ADAM_NO_CHANGE__"

    val header: String
    val mode: String
    val payload: String
    when {
        rawOut.contains(resetMarker) -> {
            val idx = rawOut.indexOf(resetMarker)
            header = rawOut.substring(0, idx)
            mode = "reset"
            payload = rawOut.substring(idx + resetMarker.length)
        }
        rawOut.contains(deltaMarker) -> {
            val idx = rawOut.indexOf(deltaMarker)
            header = rawOut.substring(0, idx)
            mode = "delta"
            payload = rawOut.substring(idx + deltaMarker.length)
        }
        rawOut.contains(noChangeMarker) -> {
            val idx = rawOut.indexOf(noChangeMarker)
            header = rawOut.substring(0, idx)
            mode = "none"
            payload = ""
        }
        rawOut.contains(legacyMarker) -> {
            val idx = rawOut.indexOf(legacyMarker)
            header = rawOut.substring(0, idx)
            mode = "reset"
            payload = rawOut.substring(idx + legacyMarker.length)
        }
        else -> {
            header = rawOut
            mode = "none"
            payload = ""
        }
    }

    val nextOffset = header.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_OFFSET__=") }
        ?.removePrefix("__ADAM_OFFSET__=")
        ?.trim()
        ?.toLongOrNull()
        ?: currentOffset

    when (mode) {
        "reset" -> {
            rollingLog.clear()
            rollingLog.append(payload)
        }
        "delta" -> {
            rollingLog.append(payload)
            if (rollingLog.length > 36_000) {
                val trimStart = rollingLog.length - 28_000
                rollingLog.delete(0, trimStart)
            }
        }
    }

    val lines = rollingLog.toString().trimEnd('\n', '\r').lines()
    val tailText = if (lines.size > 140) lines.takeLast(140).joinToString("\n") else rollingLog.toString().trimEnd('\n', '\r')
    val doneLine = header.lineSequence().firstOrNull { it.startsWith("__ADAM_DONE__=") }
    val doneExit = doneLine?.removePrefix("__ADAM_DONE__=")?.trim()?.toIntOrNull()
    val rawPwd = header.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_PWD__=") }
        ?.removePrefix("__ADAM_PWD__=")
        ?.trim()
        .orEmpty()
    val nextCwd = if (doneLine != null) normalizePrettyPwd(rawPwd, fallbackCwd) else fallbackCwd

    return StreamingPollUpdate(
        nextOffset = nextOffset,
        visibleTail = tailText,
        doneExitCode = doneExit,
        nextCwd = nextCwd,
    )
}

internal fun buildResilientBgLaunchCommand(
    runId: String,
    command: String,
    cwd: String?,
): String {
    val scriptFile = "/tmp/adam-bg-$runId.sh"
    val logFile = "/tmp/adam-bg-$runId.log"
    val ecFile = "/tmp/adam-bg-$runId.ec"
    val pidFile = "/tmp/adam-bg-$runId.pid"
    val innerScript = buildString {
        if (!cwd.isNullOrBlank()) {
            appendLine("mkdir -p \"$cwd\" && cd \"$cwd\" || exit 1")
        }
        appendLine("{")
        appendLine(command)
        appendLine("} >\"$logFile\" 2>&1")
        appendLine("__EC=${'$'}?")
        appendLine("printf '%s' \"${'$'}__EC\" > \"$ecFile\"")
    }.trimEnd()
    val safeTag = runId.replace(Regex("[^A-Za-z0-9_]"), "_")
    val eofMarker = "__ADAM_BG_EOF_${safeTag}__"
    val writeScriptStep = if (innerScript.length < 115_000 && !innerScript.contains(eofMarker)) {
        "cat <<'$eofMarker' > \"$scriptFile\"\n$innerScript\n$eofMarker"
    } else {
        val b64 = Base64.getEncoder().encodeToString(innerScript.toByteArray(StandardCharsets.UTF_8))
        "echo '$b64' | base64 -d > \"$scriptFile\""
    }
    return """
        rm -f "$logFile" "$ecFile" "$pidFile" "$scriptFile"
        $writeScriptStep
        nohup bash "$scriptFile" >/dev/null 2>&1 </dev/null &
        __ADAM_BG_PID=${'$'}!
        echo "${'$'}__ADAM_BG_PID" > "$pidFile"
        echo "__ADAM_BG_LAUNCHED__=$runId:${'$'}__ADAM_BG_PID"
    """.trimIndent()
}

internal fun buildResilientBgPollCommand(
    ecFile: String,
    logFile: String,
    lastByteOffset: Long,
): String {
    val safeOffset = lastByteOffset.coerceAtLeast(0L)
    val tailStartByte = safeOffset + 1L
    return """
        DONE_FLAG=0
        if [ -f "$ecFile" ]; then
          DONE_FLAG=1
          echo "__ADAM_DONE__=${'$'}(cat "$ecFile" 2>/dev/null)"
        else
          echo "__ADAM_RUN__"
        fi
        if [ -f "$logFile" ]; then
          CUR_SIZE=${'$'}(wc -c < "$logFile" 2>/dev/null | tr -d ' ' || echo 0)
          echo "__ADAM_TOTAL__=${'$'}CUR_SIZE"
          if [ "${'$'}CUR_SIZE" -gt "$safeOffset" ]; then
            DELTA_BYTES=${'$'}((CUR_SIZE - $safeOffset))
            if [ "${'$'}DELTA_BYTES" -gt 131072 ]; then
              NEXT_OFF=${'$'}(($safeOffset + 131072))
              echo "__ADAM_OFFSET__=${'$'}NEXT_OFF"
              echo "__ADAM_LOG_DELTA__"
              tail -c +$tailStartByte "$logFile" 2>/dev/null | head -c 131072
            else
              echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
              echo "__ADAM_LOG_DELTA__"
              tail -c +$tailStartByte "$logFile" 2>/dev/null
            fi
          elif [ "${'$'}CUR_SIZE" -lt "$safeOffset" ] && [ "${'$'}CUR_SIZE" -gt 0 ]; then
            echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
            echo "__ADAM_LOG_RESET__"
            tail -c 131072 "$logFile" 2>/dev/null
          else
            echo "__ADAM_OFFSET__=${'$'}CUR_SIZE"
            echo "__ADAM_NO_CHANGE__"
          fi
        else
          echo "__ADAM_TOTAL__=0"
          echo "__ADAM_OFFSET__=0"
          echo "__ADAM_NO_CHANGE__"
        fi
    """.trimIndent()
}

internal data class ResilientBgPollUpdate(
    val nextOffset: Long,
    val totalBytes: Long,
    val doneExitCode: Int?,
    val deltaAdded: Boolean,
)

internal fun parseResilientBgPollOutput(
    rawOut: String,
    currentOffset: Long,
    fullOutput: StringBuilder,
    maxOutputChars: Int = 4_000_000,
): ResilientBgPollUpdate {
    val resetMarker = "__ADAM_LOG_RESET__\n"
    val deltaMarker = "__ADAM_LOG_DELTA__\n"
    val noChangeMarker = "__ADAM_NO_CHANGE__"

    val header: String
    val mode: String
    val payload: String
    when {
        rawOut.contains(resetMarker) -> {
            val idx = rawOut.indexOf(resetMarker)
            header = rawOut.substring(0, idx)
            mode = "reset"
            payload = rawOut.substring(idx + resetMarker.length)
        }
        rawOut.contains(deltaMarker) -> {
            val idx = rawOut.indexOf(deltaMarker)
            header = rawOut.substring(0, idx)
            mode = "delta"
            payload = rawOut.substring(idx + deltaMarker.length)
        }
        rawOut.contains(noChangeMarker) -> {
            val idx = rawOut.indexOf(noChangeMarker)
            header = rawOut.substring(0, idx)
            mode = "none"
            payload = ""
        }
        else -> {
            header = rawOut
            mode = "none"
            payload = ""
        }
    }

    val nextOffset = header.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_OFFSET__=") }
        ?.removePrefix("__ADAM_OFFSET__=")
        ?.trim()
        ?.toLongOrNull()
        ?: currentOffset
    val totalBytes = header.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_TOTAL__=") }
        ?.removePrefix("__ADAM_TOTAL__=")
        ?.trim()
        ?.toLongOrNull()
        ?: nextOffset

    var deltaAdded = false
    when (mode) {
        "reset" -> {
            fullOutput.clear()
            fullOutput.append(payload.takeLast(maxOutputChars))
            deltaAdded = payload.isNotEmpty()
        }
        "delta" -> {
            if (payload.isNotEmpty()) {
                fullOutput.append(payload)
                if (fullOutput.length > maxOutputChars) {
                    fullOutput.delete(0, fullOutput.length - maxOutputChars)
                }
                deltaAdded = true
            }
        }
    }

    val doneExit = header.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_DONE__=") }
        ?.removePrefix("__ADAM_DONE__=")
        ?.trim()
        ?.toIntOrNull()

    return ResilientBgPollUpdate(
        nextOffset = nextOffset,
        totalBytes = totalBytes,
        doneExitCode = doneExit,
        deltaAdded = deltaAdded,
    )
}

internal suspend fun DaytonaClient.execCommandResilientImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    command: String,
    cwd: String? = null,
    timeoutSec: Int = 240,
    apiKey: String,
    apiUrl: String? = null,
    onProgressOutput: ((String) -> Unit)? = null,
): DaytonaExecResult {
    val runId = "${System.currentTimeMillis()}_${(1000..9999).random()}"
    val scriptFile = "/tmp/adam-bg-$runId.sh"
    val logFile = "/tmp/adam-bg-$runId.log"
    val ecFile = "/tmp/adam-bg-$runId.ec"
    val pidFile = "/tmp/adam-bg-$runId.pid"

    val launcherCmd = buildResilientBgLaunchCommand(
        runId = runId,
        command = command,
        cwd = cwd,
    )
    val launchRes = if (launcherCmd.length <= 115_000) {
        execCommand(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = launcherCmd,
            cwd = null,
            timeoutSec = 25,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
    } else {
        val innerScript = buildString {
            if (!cwd.isNullOrBlank()) {
                appendLine("mkdir -p \"$cwd\" && cd \"$cwd\" || exit 1")
            }
            appendLine("{")
            appendLine(command)
            appendLine("} >\"$logFile\" 2>&1")
            appendLine("__EC=${'$'}?")
            appendLine("printf '%s' \"${'$'}__EC\" > \"$ecFile\"")
        }.trimEnd()
        val innerB64 = Base64.getEncoder().encodeToString(innerScript.toByteArray(StandardCharsets.UTF_8))
        val b64File = "${scriptFile}.b64"
        var curTb = toolboxBaseUrl
        val prepRes = execCommand(
            sandboxId = sandboxId,
            toolboxBaseUrl = curTb,
            command = "rm -f \"$logFile\" \"$ecFile\" \"$pidFile\" \"$scriptFile\" \"$b64File\" && : > \"$b64File\"",
            cwd = null,
            timeoutSec = 20,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        curTb = prepRes.toolboxBaseUrl
        if (prepRes.exitCode != 0) {
            return prepRes
        }
        var off = 0
        while (off < innerB64.length) {
            coroutineContext.ensureActive()
            val chunk = innerB64.substring(off, minOf(innerB64.length, off + 24_000))
            val appendRes = execCommand(
                sandboxId = sandboxId,
                toolboxBaseUrl = curTb,
                command = "printf '%s' '$chunk' >> \"$b64File\"",
                cwd = null,
                timeoutSec = 20,
                apiKey = apiKey,
                apiUrl = apiUrl,
            )
            curTb = appendRes.toolboxBaseUrl
            if (appendRes.exitCode != 0) {
                runCatching {
                    execCommand(sandboxId, curTb, "rm -f \"$b64File\"", timeoutSec = 10, apiKey = apiKey, apiUrl = apiUrl)
                }
                return appendRes
            }
            off += 24_000
        }
        val finalLaunch = """
            base64 -d "$b64File" > "$scriptFile" && rm -f "$b64File"
            nohup bash "$scriptFile" >/dev/null 2>&1 </dev/null &
            __ADAM_BG_PID=${'$'}!
            echo "${'$'}__ADAM_BG_PID" > "$pidFile"
            echo "__ADAM_BG_LAUNCHED__=$runId:${'$'}__ADAM_BG_PID"
        """.trimIndent()
        execCommand(
            sandboxId = sandboxId,
            toolboxBaseUrl = curTb,
            command = finalLaunch,
            cwd = null,
            timeoutSec = 25,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
    }
    // Preserve direct synchronous output (e.g. fast-fail or synchronous test mocks)
    if (!launchRes.output.contains("__ADAM_BG_LAUNCHED__=")) {
        return launchRes
    }

    var tb = launchRes.toolboxBaseUrl
    val startedMs = System.currentTimeMillis()
    val maxWaitMs = timeoutSec.coerceIn(30, 600) * 1000L
    var lastByteOffset = 0L
    val fullOutput = StringBuilder()
    var doneExitCode: Int? = null
    var pollIndex = 0
    var consecutivePollErrors = 0
    var drainRemaining = false

    try {
        while (System.currentTimeMillis() - startedMs < maxWaitMs) {
            if (!drainRemaining) {
                val pollDelayMs = when (pollIndex) {
                    0 -> 350L
                    1 -> 700L
                    2 -> 1400L
                    else -> 2400L
                }
                delay(pollDelayMs)
            }
            pollIndex += 1
            val pollCmd = buildResilientBgPollCommand(
                ecFile = ecFile,
                logFile = logFile,
                lastByteOffset = lastByteOffset,
            )
            val pollRes = try {
                execCommand(
                    sandboxId = sandboxId,
                    toolboxBaseUrl = tb,
                    command = pollCmd,
                    cwd = null,
                    timeoutSec = 25,
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                ).also { consecutivePollErrors = 0 }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = e.message.orEmpty().lowercase()
                val isFatalAuthOrSandbox = msg.contains("401") || msg.contains("403") || msg.contains("404") || msg.contains("unauthorized")
                consecutivePollErrors += 1
                if (isFatalAuthOrSandbox || consecutivePollErrors > 4) {
                    throw e
                }
                delay(1500L)
                continue
            }
            tb = pollRes.toolboxBaseUrl
            val update = parseResilientBgPollOutput(
                rawOut = pollRes.output,
                currentOffset = lastByteOffset,
                fullOutput = fullOutput,
            )
            lastByteOffset = update.nextOffset
            if (update.deltaAdded && onProgressOutput != null) {
                onProgressOutput(fullOutput.toString())
            }
            if (update.doneExitCode != null) {
                if (update.nextOffset < update.totalBytes && fullOutput.length < 4_000_000) {
                    drainRemaining = true
                    continue
                }
                doneExitCode = update.doneExitCode
                return DaytonaExecResult(
                    exitCode = update.doneExitCode,
                    output = fullOutput.toString().trimEnd('\r', '\n'),
                    toolboxBaseUrl = tb,
                )
            }
        }
        return DaytonaExecResult(
            exitCode = 124,
            output = (fullOutput.toString().trimEnd('\r', '\n') + "\n[Timeout setelah ${timeoutSec}s menunggu perintah selesai di VM]").trim(),
            toolboxBaseUrl = tb,
        )
    } finally {
        val killIfIncomplete = if (doneExitCode == null) {
            "if [ -f \"$pidFile\" ]; then P=\$(cat \"$pidFile\" 2>/dev/null || true); if [ -n \"\$P\" ]; then pkill -TERM -P \"\$P\" >/dev/null 2>&1 || true; kill -TERM -\"\$P\" \"\$P\" >/dev/null 2>&1 || true; sleep 0.2; pkill -KILL -P \"\$P\" >/dev/null 2>&1 || true; kill -KILL -\"\$P\" \"\$P\" >/dev/null 2>&1 || true; fi; fi; "
        } else {
            ""
        }
        val cleanupCmd = "${killIfIncomplete}rm -f \"$logFile\" \"$ecFile\" \"$pidFile\" \"$scriptFile\""
        if (doneExitCode != null) {
            withContext(NonCancellable) {
                withTimeoutOrNull(4_000L) {
                    runCatching {
                        execCommand(
                            sandboxId = sandboxId,
                            toolboxBaseUrl = tb,
                            command = cleanupCmd,
                            cwd = null,
                            timeoutSec = 10,
                            apiKey = apiKey,
                            apiUrl = apiUrl,
                        )
                    }
                }
            }
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    execCommand(
                        sandboxId = sandboxId,
                        toolboxBaseUrl = tb,
                        command = cleanupCmd,
                        cwd = null,
                        timeoutSec = 15,
                        apiKey = apiKey,
                        apiUrl = apiUrl,
                    )
                }
            }
        }
    }
}

internal val DAYTONA_INTERNAL_PORTS = setOf(2280, 2281, 2222)

internal suspend fun DaytonaClient.inspectVmTelemetryImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    currentCwd: String = "~/adam-app",
    targetPort: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Result<DaytonaVmTelemetry> = suspendRunCatching {
    val base = normalizeBaseUrl(apiUrl)
    var sandboxState = "started"
    var metaMemGb: Int? = null
    var metaPublic = true
    var metaAutoStop: Int? = null
    var metaAutoArchive: Int? = null
    var metaAutoDelete: Int? = null
    val (metaCode, metaRaw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
    if (metaCode == 404) {
        error("Sandbox $sandboxId tidak ditemukan atau sudah dihapus.")
    }
    if (metaCode in 200..299) {
        runCatching {
            val obj = json.parseToJsonElement(metaRaw).jsonObject
            sandboxState = obj["state"]?.jsonPrimitive?.contentOrNull ?: "started"
            metaMemGb = obj["memory"]?.jsonPrimitive?.intOrNull
                ?: (obj["resources"] as? kotlinx.serialization.json.JsonObject)?.get("memory")?.jsonPrimitive?.intOrNull
            metaPublic = obj["public"]?.jsonPrimitive?.booleanOrNull ?: true
            metaAutoStop = obj["autoStopInterval"]?.jsonPrimitive?.intOrNull
            metaAutoArchive = obj["autoArchiveInterval"]?.jsonPrimitive?.intOrNull
            metaAutoDelete = obj["autoDeleteInterval"]?.jsonPrimitive?.intOrNull
        }
    } else if (metaCode in 400..599) {
        error(extractErrorMessage(metaRaw, metaCode))
    }
    if (sandboxState.lowercase() !in setOf("started", "running")) {
        return@suspendRunCatching DaytonaVmTelemetry(
            sandboxId = sandboxId,
            state = sandboxState,
            cwd = currentCwd,
            memoryTotalMb = (metaMemGb ?: 0) * 1024,
            devServerRunning = false,
            isPublic = metaPublic,
            autoStopInterval = metaAutoStop,
            autoArchiveInterval = metaAutoArchive,
            autoDeleteInterval = metaAutoDelete,
            hostingMode = if (sandboxState.equals("stopped", true) || sandboxState.equals("archived", true)) "stopped" else null,
            hostingSupervisorAlive = false,
        )
    }
    val probeCmd = """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if ! command -v node >/dev/null 2>&1 && [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
APP_DIR="${'$'}HOME/adam-app"
mkdir -p "${'$'}APP_DIR"
NODE_V="${'$'}(node -v 2>/dev/null || echo '-')"
NPM_V="${'$'}(npm -v 2>/dev/null || echo '-')"
PY_V="${'$'}(python3 --version 2>/dev/null | awk '{print ${'$'}2}' || echo '-')"
GIT_V="${'$'}(git --version 2>/dev/null | awk '{print ${'$'}3}' || echo '-')"
LOAD_V="${'$'}(awk '{print ${'$'}1" "${'$'}2" "${'$'}3}' /proc/loadavg 2>/dev/null || echo '-')"
MEM_LINE="${'$'}(free -m 2>/dev/null | awk '/^Mem:/ {printf "%d:%d", ${'$'}3, ${'$'}2}')"
if [ -z "${'$'}MEM_LINE" ] || [ "${'$'}MEM_LINE" = "0:0" ]; then
  MEM_LINE="${'$'}(awk '/^MemTotal:/{t=${'$'}2} /^MemAvailable:/{a=${'$'}2} /^MemFree:/{f=${'$'}2} END{if(t>0){avail=(a>0?a:f); used=int((t-avail)/1024); tot=int(t/1024); printf "%d:%d", used, tot}else{print "0:0"}}' /proc/meminfo 2>/dev/null)"
fi
[ -z "${'$'}MEM_LINE" ] && MEM_LINE="0:0"
DISK_LINE="${'$'}(df -Ph "${'$'}APP_DIR" 2>/dev/null | tail -n 1 | awk '{printf "%s|%s/%s", ${'$'}5, ${'$'}3, ${'$'}2}')"
[ -z "${'$'}DISK_LINE" ] && DISK_LINE="0%|-"
DEV_PID="${'$'}(cat /tmp/adam-dev.pid 2>/dev/null || echo '')"
DEV_ALIVE="0"
if [ -n "${'$'}DEV_PID" ] && kill -0 "${'$'}DEV_PID" 2>/dev/null; then DEV_ALIVE="1"; fi
HOST_DIR="${'$'}APP_DIR/.adam-host"
HOST_MODE="${'$'}(cat "${'$'}HOST_DIR/mode" 2>/dev/null || echo '')"
SUP_PID="${'$'}(cat "${'$'}HOST_DIR/supervisor.pid" 2>/dev/null || echo '')"
SUP_ALIVE="0"
if [ -n "${'$'}SUP_PID" ] && kill -0 "${'$'}SUP_PID" 2>/dev/null; then SUP_ALIVE="1"; fi
HOST_RESTARTS="${'$'}(cat "${'$'}HOST_DIR/restarts.count" 2>/dev/null || echo '0')"
TUNNEL_URL="${'$'}(cat "${'$'}HOST_DIR/tunnel.url" 2>/dev/null || echo '')"
TUNNEL_PROV="${'$'}(cat "${'$'}HOST_DIR/tunnel.provider" 2>/dev/null || echo '')"
case "${'$'}TUNNEL_URL" in
  https://api.trycloudflare.com*|https://www.trycloudflare.com*) TUNNEL_URL="" ;;
esac
if [ -n "${'$'}TUNNEL_URL" ]; then
  TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || echo '')"
  if [ -z "${'$'}TP" ] || ! kill -0 "${'$'}TP" 2>/dev/null; then
    TUNNEL_URL=""
    TUNNEL_PROV=""
    rm -f "${'$'}HOST_DIR/tunnel.url" "${'$'}HOST_DIR/tunnel.provider"
  fi
fi
PORTS="${'$'}(ss -tln 2>/dev/null | awk 'NR>1 {print ${'$'}4}' | sed -E 's/.*:([0-9]+)$/\1/' | sort -nu | tr '\n' ',')"
if [ -z "${'$'}PORTS" ] && command -v netstat >/dev/null 2>&1; then
  PORTS="${'$'}(netstat -tln 2>/dev/null | awk 'NR>2 {print ${'$'}4}' | sed -E 's/.*:([0-9]+)$/\1/' | sort -nu | tr '\n' ',')"
fi
if [ -z "${'$'}PORTS" ] && command -v python3 >/dev/null 2>&1; then
  PORTS="${'$'}(python3 -c 'import glob; ports=set(); [ports.add(int(l.split()[1].split(":")[1],16)) for f in glob.glob("/proc/net/tcp*") for l in open(f).readlines()[1:] if len(l.split())>3 and l.split()[3]=="0A"]; print(",".join(str(p) for p in sorted(ports)))' 2>/dev/null || true)"
fi
FCOUNT="${'$'}(find "${'$'}APP_DIR" -maxdepth 4 -type f ! -path '*/node_modules/*' ! -path '*/.git/*' 2>/dev/null | wc -l | tr -d ' ')"
GBRANCH="${'$'}(git -C "${'$'}APP_DIR" rev-parse --abbrev-ref HEAD 2>/dev/null || echo '')"
GDIRTY="${'$'}(git -C "${'$'}APP_DIR" status --porcelain 2>/dev/null | wc -l | tr -d ' ')"
echo "NODE=${'$'}NODE_V"
echo "NPM=${'$'}NPM_V"
echo "PY=${'$'}PY_V"
echo "GIT=${'$'}GIT_V"
echo "LOAD=${'$'}LOAD_V"
echo "MEM=${'$'}MEM_LINE"
echo "DISK=${'$'}DISK_LINE"
echo "DEVPID=${'$'}DEV_PID"
echo "DEVALIVE=${'$'}DEV_ALIVE"
echo "HOSTMODE=${'$'}HOST_MODE"
echo "SUPALIVE=${'$'}SUP_ALIVE"
echo "SUPPID=${'$'}SUP_PID"
echo "HOSTRESTARTS=${'$'}HOST_RESTARTS"
echo "TUNNELURL=${'$'}TUNNEL_URL"
echo "TUNNELPROVIDER=${'$'}TUNNEL_PROV"
echo "PORTS=${'$'}PORTS"
echo "FCOUNT=${'$'}FCOUNT"
echo "GBRANCH=${'$'}GBRANCH"
echo "GDIRTY=${'$'}GDIRTY"
""".trimIndent()
    val res = execCommand(sandboxId, toolboxBaseUrl, probeCmd, timeoutSec = 25, apiKey = apiKey, apiUrl = apiUrl)
    val map = mutableMapOf<String, String>()
    res.output.lineSequence().forEach { line ->
        val eq = line.indexOf('=')
        if (eq > 0) {
            map[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
    }
    if (map.isEmpty()) {
        error("Probe telemetry VM gagal (exit ${res.exitCode}): ${res.output.ifBlank { "output kosong" }.take(220)}")
    }
    val memParts = (map["MEM"] ?: "0:0").split(':')
    val memUsed = memParts.getOrNull(0)?.toIntOrNull() ?: 0
    val memTotalRaw = memParts.getOrNull(1)?.toIntOrNull() ?: 0
    val memTotal = if (memTotalRaw > 0) memTotalRaw else (metaMemGb?.takeIf { it > 0 }?.times(1024) ?: 0)
    val diskParts = (map["DISK"] ?: "0%|-").split('|')
    val diskPct = diskParts.getOrNull(0)?.replace("%", "")?.trim()?.toIntOrNull() ?: 0
    val diskSum = diskParts.getOrNull(1)?.ifBlank { "-" } ?: "-"
    val ports = (map["PORTS"] ?: "")
        .split(',')
        .mapNotNull { it.trim().toIntOrNull() }
        .filter { it in 1024..65535 && it !in DAYTONA_INTERNAL_PORTS }
        .distinct()
        .sorted()
    val pidAlive = map["DEVALIVE"] == "1"
    val supAlive = map["SUPALIVE"] == "1"
    val portAlive = ports.contains(targetPort)
    val serverRunning = pidAlive || supAlive || portAlive
    val effectivePid = map["DEVPID"]?.takeIf { it.isNotBlank() && pidAlive }
        ?: map["SUPPID"]?.takeIf { it.isNotBlank() && supAlive }

    DaytonaVmTelemetry(
        sandboxId = sandboxId,
        state = sandboxState,
        cwd = currentCwd,
        nodeVersion = map["NODE"]?.ifBlank { "-" } ?: "-",
        npmVersion = map["NPM"]?.ifBlank { "-" } ?: "-",
        pythonVersion = map["PY"]?.ifBlank { "-" } ?: "-",
        gitVersion = map["GIT"]?.ifBlank { "-" } ?: "-",
        cpuLoad = map["LOAD"]?.ifBlank { "-" } ?: "-",
        memoryUsedMb = memUsed,
        memoryTotalMb = memTotal,
        diskUsedPct = diskPct.coerceIn(0, 100),
        diskSummary = diskSum,
        devServerRunning = serverRunning,
        devServerPid = effectivePid,
        listeningPorts = ports,
        workspaceFileCount = map["FCOUNT"]?.toIntOrNull() ?: 0,
        gitBranch = map["GBRANCH"]?.takeIf { it.isNotBlank() },
        gitDirtyCount = map["GDIRTY"]?.toIntOrNull() ?: 0,
        isPublic = metaPublic,
        autoStopInterval = metaAutoStop,
        autoArchiveInterval = metaAutoArchive,
        autoDeleteInterval = metaAutoDelete,
        hostingMode = map["HOSTMODE"]?.takeIf { it.isNotBlank() },
        hostingSupervisorAlive = supAlive,
        hostingRestartCount = map["HOSTRESTARTS"]?.toIntOrNull() ?: 0,
        hostingTunnelUrl = sanitizeExternalTunnelUrl(map["TUNNELURL"]),
        hostingTunnelProvider = map["TUNNELPROVIDER"]?.takeIf { it.isNotBlank() },
    )
}

internal suspend fun DaytonaClient.readEnvFileImpl(
    sandboxId: String,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val cmd = "if [ -f \"\$HOME/adam-app/.env\" ]; then cat \"\$HOME/adam-app/.env\"; fi"
    val res = execCommand(activeId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal membaca .env dari VM" })
    res.output.trimEnd('\r', '\n')
}

internal suspend fun DaytonaClient.writeEnvFileImpl(
    sandboxId: String,
    envContent: String,
    apiKey: String,
    apiUrl: String? = null,
): Result<Unit> = suspendRunCatching {
    val activeId = ensureSandbox(sandboxId, "", apiKey, apiUrl).getOrThrow()
    val b64 = toB64(envContent)
    val cmd = "mkdir -p \"\$HOME/adam-app\" && printf '%s' '$b64' | base64 -d > \"\$HOME/adam-app/.env\""
    val res = execCommand(activeId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal menyimpan .env ke VM" })
}

internal suspend fun DaytonaClient.ensureCodeIntelScript(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    apiKey: String,
    apiUrl: String? = null,
): String {
    val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val scriptB64 = toB64(adamCodeIntelPy)
    val tsScriptB64 = toB64(adamTsIntelJs)
    val cmd = """
if [ -f /tmp/.adam_code_intel.py ] && [ "${'$'}(cat /tmp/.adam_code_intel.ver 2>/dev/null || echo '')" = "$CODE_INTEL_VERSION" ]; then
  echo "OK"
else
  printf '%s' '$scriptB64' | base64 -d > /tmp/.adam_code_intel.py && printf '%s' '$CODE_INTEL_VERSION' > /tmp/.adam_code_intel.ver && echo "INSTALLED"
fi
if [ -f /tmp/.adam_ts_intel.cjs ] && [ "${'$'}(cat /tmp/.adam_ts_intel.ver 2>/dev/null || echo '')" = "$TS_INTEL_VERSION" ]; then
  echo "TS_OK"
else
  printf '%s' '$tsScriptB64' | base64 -d > /tmp/.adam_ts_intel.cjs && printf '%s' '$TS_INTEL_VERSION' > /tmp/.adam_ts_intel.ver && echo "TS_INSTALLED"
fi
""".trimIndent()
    val res = execCommand(sandboxId, tb, cmd, timeoutSec = 25, apiKey = apiKey, apiUrl = apiUrl)
    return res.toolboxBaseUrl
}

internal suspend fun DaytonaClient.indexWorkspaceCodeImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val tb = ensureCodeIntelScript(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
    val res = execCommand(sandboxId, tb, "python3 /tmp/.adam_code_intel.py index", timeoutSec = 30, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal indexing Python di VM" })
    res.output
}

private fun buildHybridCodeIntelCmd(mode: String, payloadB64: String, preferTsAst: Boolean): String {
    val pyFallback = "python3 /tmp/.adam_code_intel.py $mode '$payloadB64'"
    if (!preferTsAst) return pyFallback
    return """
$DAYTONA_PATH_BOOTSTRAP
if command -v node >/dev/null 2>&1 && [ -f /tmp/.adam_ts_intel.cjs ]; then
  TS_OUT="${'$'}(node /tmp/.adam_ts_intel.cjs $mode '$payloadB64' 2>/dev/null || true)"
  case "${'$'}TS_OUT" in
    *'"ok":true'*)
      printf '%s\n' "${'$'}TS_OUT"
      exit 0
      ;;
  esac
fi
$pyFallback
""".trimIndent()
}

internal suspend fun DaytonaClient.locateCodeInSandboxImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    query: String,
    dir: String = "",
    kind: String = "all",
    isRegex: Boolean = false,
    includeSnippet: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val tb = ensureCodeIntelScript(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
    val payloadJson = JSONObject()
        .put("query", query)
        .put("dir", dir)
        .put("kind", kind)
        .put("isRegex", isRegex)
        .put("includeSnippet", includeSnippet)
        .toString()
    val payloadB64 = toB64(payloadJson)
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = tb,
        command = buildHybridCodeIntelCmd("query", payloadB64, preferTsAst = true),
        timeoutSec = 25,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal query code intel di VM" })
    res.output.trim()
}

internal suspend fun DaytonaClient.outlineFileInSandboxImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    filePath: String,
    query: String = "",
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val tb = ensureCodeIntelScript(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
    val payloadJson = JSONObject()
        .put("path", filePath)
        .put("query", query)
        .toString()
    val payloadB64 = toB64(payloadJson)
    val isTsLike = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(filePath)
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = tb,
        command = buildHybridCodeIntelCmd("outline", payloadB64, preferTsAst = isTsLike),
        timeoutSec = 20,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal outline file di VM" })
    res.output.trim()
}

internal suspend fun DaytonaClient.readSymbolInSandboxImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    filePath: String,
    symbolName: String,
    contextLines: Int = 6,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val tb = ensureCodeIntelScript(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
    val payloadJson = JSONObject()
        .put("path", filePath)
        .put("symbolName", symbolName)
        .put("contextLines", contextLines)
        .toString()
    val payloadB64 = toB64(payloadJson)
    val isTsLike = Regex("""\.(tsx?|jsx?|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE).containsMatchIn(filePath)
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = tb,
        command = buildHybridCodeIntelCmd("read_symbol", payloadB64, preferTsAst = isTsLike),
        timeoutSec = 25,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal read_symbol di VM" })
    res.output.trim()
}

internal suspend fun DaytonaClient.traceFeatureInSandboxImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    query: String,
    entryPath: String = "",
    depth: Int = 2,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val tb = ensureCodeIntelScript(sandboxId, toolboxBaseUrl, apiKey, apiUrl)
    val payloadJson = JSONObject()
        .put("query", query)
        .put("entryPath", entryPath)
        .put("depth", depth)
        .toString()
    val payloadB64 = toB64(payloadJson)
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = tb,
        command = buildHybridCodeIntelCmd("trace", payloadB64, preferTsAst = true),
        timeoutSec = 25,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal trace feature di VM" })
    res.output.trim()
}
