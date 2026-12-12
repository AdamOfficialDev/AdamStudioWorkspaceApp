package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.net.URLEncoder

private const val CODE_INTEL_VERSION = "v1"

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
SKIP_KW = {"if", "for", "while", "switch", "catch", "when", "return", "else", "try", "synchronized"}


def ensure_db():
    conn = sqlite3.connect(DB_PATH)
    conn.execute("CREATE TABLE IF NOT EXISTS files (path TEXT PRIMARY KEY, mtime INTEGER, size INTEGER)")
    conn.execute(
        "CREATE TABLE IF NOT EXISTS symbols ("
        "path TEXT, name TEXT, kind TEXT, signature TEXT, start_line INTEGER, end_line INTEGER)"
    )
    conn.execute("CREATE INDEX IF NOT EXISTS idx_sym_name ON symbols(name)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_sym_path ON symbols(path)")
    return conn


def find_brace_end(lines, start_idx):
    depth = 0
    seen = False
    limit = min(len(lines) - 1, start_idx + 600)
    for j in range(start_idx, limit + 1):
        ln = lines[j]
        in_str = None
        esc = False
        for ch in ln:
            if esc:
                esc = False
                continue
            if ch == "\\" and in_str is not None:
                esc = True
                continue
            if in_str is not None:
                if ch == in_str:
                    in_str = None
                continue
            if ch in ("'", '"', "`"):
                in_str = ch
                continue
            if ch == "{":
                depth += 1
                seen = True
            elif ch == "}":
                depth -= 1
                if seen and depth <= 0:
                    return j + 1
        if not seen and j > start_idx + 2:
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
    prev_ann = ""
    for idx, raw in enumerate(lines):
        trimmed = raw.strip()
        if not trimmed or trimmed.startswith("//") or trimmed.startswith("/*") or trimmed.startswith("*"):
            continue
        if trimmed.startswith("@"):
            prev_ann = trimmed
            continue
        lno = idx + 1
        name = None
        kind = "symbol"
        if is_md:
            m = HEADING_RE.match(raw)
            if m:
                kind = "heading"
                name = m.group(2).strip()
        else:
            am = ARROW_RE.match(raw)
            dm = None if am else DECL_RE.match(raw)
            gm = GO_RE.match(raw) if (not am and not dm and ext == ".go") else None
            mm = METHOD_RE.match(raw) if (not am and not dm and not gm and ext != ".py") else None
            if am:
                kind = "function"
                name = am.group(1)
            elif dm:
                kw = dm.group(1).lower()
                sym = dm.group(2)
                indent = len(raw) - len(raw.lstrip())
                if not (kw in ("const", "let", "var") and indent >= 4 and not sym.startswith("use") and not sym[0].isupper()):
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
    return out[:400]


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
                if st.st_size > 1_600_000:
                    continue
                yield rel, full, int(st.st_mtime), int(st.st_size)
            except OSError:
                continue


def sync_index(conn):
    existing = {row[0]: (row[1], row[2]) for row in conn.execute("SELECT path, mtime, size FROM files")}
    seen = set()
    updated = 0
    for rel, full, mtime, size in iter_source_files():
        seen.add(rel)
        prev = existing.get(rel)
        if prev == (mtime, size):
            continue
        try:
            with open(full, "r", encoding="utf-8", errors="ignore") as f:
                text = f.read()
        except OSError:
            continue
        syms = extract_symbols(rel, text)
        conn.execute("DELETE FROM symbols WHERE path = ?", (rel,))
        if syms:
            conn.executemany(
                "INSERT INTO symbols(path, name, kind, signature, start_line, end_line) VALUES (?, ?, ?, ?, ?, ?)",
                syms,
            )
        conn.execute("INSERT OR REPLACE INTO files(path, mtime, size) VALUES (?, ?, ?)", (rel, mtime, size))
        updated += 1
    removed = [p for p in existing if p not in seen]
    for p in removed:
        conn.execute("DELETE FROM symbols WHERE path = ?", (p,))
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
    print(json.dumps({"ok": True, "path": rel, "totalLines": len(text.splitlines()), "symbols": out[:180]}, ensure_ascii=False))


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
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                execCommand(
                    sandboxId = sandboxId,
                    toolboxBaseUrl = tb,
                    command = "rm -f \"$logFile\" \"$ecFile\" \"$pwdFile\" \"$pidFile\" \"/tmp/adam-cmd-$runId.sh\"",
                    timeoutSec = 15,
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                )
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
    suspendRunCatching {
        val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
        if (code in 200..299) {
            val obj = json.parseToJsonElement(raw).jsonObject
            sandboxState = obj["state"]?.jsonPrimitive?.contentOrNull ?: "started"
            metaMemGb = obj["memory"]?.jsonPrimitive?.intOrNull
        }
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
        .filter { it in 1024..65535 }
        .distinct()
        .sorted()
    val pidAlive = map["DEVALIVE"] == "1"
    val portAlive = ports.contains(targetPort)
    val serverRunning = pidAlive || portAlive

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
        devServerPid = map["DEVPID"]?.takeIf { it.isNotBlank() && pidAlive },
        listeningPorts = ports,
        workspaceFileCount = map["FCOUNT"]?.toIntOrNull() ?: 0,
        gitBranch = map["GBRANCH"]?.takeIf { it.isNotBlank() },
        gitDirtyCount = map["GDIRTY"]?.toIntOrNull() ?: 0,
    )
}

internal suspend fun DaytonaClient.readEnvFileImpl(
    sandboxId: String,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val cmd = "if [ -f \"\$HOME/adam-app/.env\" ]; then cat \"\$HOME/adam-app/.env\"; else echo ''; fi"
    val res = execCommand(sandboxId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal membaca .env dari VM" })
    res.output
}

internal suspend fun DaytonaClient.writeEnvFileImpl(
    sandboxId: String,
    envContent: String,
    apiKey: String,
    apiUrl: String? = null,
): Result<Unit> = suspendRunCatching {
    val b64 = toB64(envContent)
    val cmd = "mkdir -p \"\$HOME/adam-app\" && printf '%s' '$b64' | base64 -d > \"\$HOME/adam-app/.env\""
    val res = execCommand(sandboxId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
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
    val cmd = """
if [ -f /tmp/.adam_code_intel.py ] && [ "${'$'}(cat /tmp/.adam_code_intel.ver 2>/dev/null || echo '')" = "$CODE_INTEL_VERSION" ]; then
  echo "OK"
else
  printf '%s' '$scriptB64' | base64 -d > /tmp/.adam_code_intel.py && printf '%s' '$CODE_INTEL_VERSION' > /tmp/.adam_code_intel.ver && echo "INSTALLED"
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
        command = "python3 /tmp/.adam_code_intel.py query '$payloadB64'",
        timeoutSec = 25,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal query Python indexer di VM" })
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
    val res = execCommand(
        sandboxId = sandboxId,
        toolboxBaseUrl = tb,
        command = "python3 /tmp/.adam_code_intel.py outline '$payloadB64'",
        timeoutSec = 20,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    if (res.exitCode != 0) error(res.output.ifBlank { "Gagal outline file di VM" })
    res.output.trim()
}
