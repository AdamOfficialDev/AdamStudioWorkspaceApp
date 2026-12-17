package com.adamstudio.workspace.data.remote

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64

private val SAFE_ENV_TARGET_RX = Regex("""^(?:[A-Za-z0-9_.-]+/)*\.env(?:\.[A-Za-z0-9_.-]+)?$""")
private val SAFE_ENV_KEY_RX = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
private val SAFE_PKG_SPEC_RX = Regex("""^[A-Za-z0-9@._/=\[\]<>~!^+-]+$""")
private val SAFE_GIT_BRANCH_RX = Regex("""^[A-Za-z0-9._/-]{1,120}$""")
private val SAFE_SQLITE_PATH_RX = Regex("""^[A-Za-z0-9_./-]+\.(?:db|sqlite|sqlite3)$""", RegexOption.IGNORE_CASE)
private val SAFE_PRAGMA_RX = Regex(
    """^PRAGMA\s+(?:TABLE_INFO|TABLE_XINFO|TABLE_LIST|INDEX_LIST|INDEX_INFO|FOREIGN_KEY_LIST)(?:\s*\([^)]*\))?$""",
    RegexOption.IGNORE_CASE,
)
private val FORBIDDEN_SQL_KEYWORD_RX = Regex(
    """\b(?:INSERT|UPDATE|DELETE|DROP|ALTER|REPLACE|CREATE|ATTACH|DETACH|VACUUM|REINDEX|ANALYZE|LOAD_EXTENSION|SAVEPOINT|RELEASE|ROLLBACK|COMMIT|BEGIN)\b""",
    RegexOption.IGNORE_CASE,
)

internal fun sanitizeSafeEnvTarget(raw: String): String? {
    val trimmed = raw.trim().replace('\\', '/')
    if (trimmed.isEmpty()) return ".env"
    if (trimmed.startsWith("/") || trimmed.contains("..") || trimmed.contains("//")) return null
    if (trimmed.any { it.isWhitespace() || it == '\u0000' }) return null
    return if (SAFE_ENV_TARGET_RX.matches(trimmed)) trimmed else null
}

internal fun isValidEnvKey(key: String): Boolean = SAFE_ENV_KEY_RX.matches(key.trim())

internal fun maskEnvValue(value: String): String = when {
    value.isEmpty() -> "(empty)"
    value.length <= 4 -> "****"
    else -> value.take(2) + "****"
}

internal fun validatePackageSpecs(packages: List<String>): Result<List<String>> {
    if (packages.isEmpty()) {
        return Result.failure(IllegalArgumentException("Daftar packages tidak boleh kosong."))
    }
    if (packages.size > 25) {
        return Result.failure(IllegalArgumentException("Maksimal 25 paket dalam 1 pemanggilan."))
    }
    val cleaned = LinkedHashSet<String>()
    for (raw in packages) {
        val spec = raw.trim()
        if (spec.isEmpty() || spec.length > 120) {
            return Result.failure(IllegalArgumentException("Nama paket tidak valid: '$raw'."))
        }
        if (spec.startsWith("-") || spec.contains("..") || !SAFE_PKG_SPEC_RX.matches(spec)) {
            return Result.failure(IllegalArgumentException("Spesifikasi paket mengandung karakter/flag terlarang: '$spec'."))
        }
        cleaned.add(spec)
    }
    return Result.success(cleaned.toList())
}

internal fun validateGitBranch(raw: String): String? {
    val b = raw.trim()
    if (b.isEmpty()) return null
    if (b.startsWith("-") || b.startsWith("/") || b.endsWith("/") || b.endsWith(".lock")) return null
    if (b.contains("..") || b.contains("@{") || b.contains("//")) return null
    return if (SAFE_GIT_BRANCH_RX.matches(b)) b else null
}

internal fun validateGitRelPaths(paths: List<String>): Result<List<String>> {
    val out = LinkedHashSet<String>()
    for (raw in paths) {
        val p = raw.trim().replace('\\', '/')
        if (p.isEmpty() || p.startsWith("/") || p.startsWith("-")) {
            return Result.failure(IllegalArgumentException("Path Git tidak valid: '$raw'."))
        }
        if (p.split('/').any { it == ".." || it.isBlank() }) {
            return Result.failure(IllegalArgumentException("Path traversal tidak diizinkan: '$raw'."))
        }
        if (p.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return Result.failure(IllegalArgumentException("Karakter kontrol tidak diizinkan pada path: '$raw'."))
        }
        out.add(p)
    }
    return Result.success(out.toList())
}

internal fun sanitizeSecretOutput(text: String, secret: String): String {
    var cleaned = sanitizeSecretInOutput(text, secret)
    cleaned = cleaned.replace(
        Regex("""(AUTHORIZATION:\s*basic\s+)[A-Za-z0-9+/=]+""", RegexOption.IGNORE_CASE),
        "$1***",
    )
    val trimmed = secret.trim()
    if (trimmed.length >= 4) {
        val b64UserToken = Base64.getEncoder().encodeToString("x-access-token:$trimmed".toByteArray(StandardCharsets.UTF_8))
        val b64ColonToken = Base64.getEncoder().encodeToString(":$trimmed".toByteArray(StandardCharsets.UTF_8))
        cleaned = cleaned
            .replace(b64UserToken, "***")
            .replace(b64ColonToken, "***")
    }
    return cleaned
}

internal fun validateReadOnlySqliteQuery(rawSql: String): Result<String> {
    var clean = rawSql.trim()
    if (clean.endsWith(";")) {
        clean = clean.dropLast(1).trimEnd()
    }
    if (clean.isEmpty()) {
        return Result.failure(IllegalArgumentException("Query SQL kosong."))
    }
    if (clean.contains(";")) {
        return Result.failure(IllegalArgumentException("Multi-statement SQL (;) ditolak demi keamanan."))
    }
    if (clean.contains("--") || clean.contains("/*") || clean.contains("*/")) {
        return Result.failure(IllegalArgumentException("Komentar SQL (-- atau /*) tidak diizinkan pada inspeksi read-only."))
    }
    if (FORBIDDEN_SQL_KEYWORD_RX.containsMatchIn(clean)) {
        return Result.failure(IllegalArgumentException("Operasi tulis/DDL SQL ditolak — sandbox_db_inspect hanya mendukung query read-only."))
    }
    val upper = clean.uppercase()
    val allowedStart = upper.startsWith("SELECT ") ||
        upper.startsWith("SELECT\n") ||
        upper.startsWith("SELECT\t") ||
        upper.startsWith("WITH ") ||
        upper.startsWith("WITH\n") ||
        upper.startsWith("WITH\t") ||
        upper.startsWith("EXPLAIN ") ||
        upper.startsWith("EXPLAIN\n") ||
        upper.startsWith("PRAGMA ") ||
        upper.startsWith("PRAGMA\t")
    if (!allowedStart) {
        return Result.failure(IllegalArgumentException("Hanya query SELECT, WITH ... SELECT, EXPLAIN, atau PRAGMA aman yang diizinkan."))
    }
    if (upper.startsWith("PRAGMA") && !SAFE_PRAGMA_RX.matches(clean)) {
        return Result.failure(IllegalArgumentException("Hanya PRAGMA table_info/table_xinfo/table_list/index_list/index_info/foreign_key_list yang diizinkan."))
    }
    return Result.success(clean)
}

internal fun sanitizeSqliteRelPath(raw: String): String? {
    val trimmed = raw.trim().replace('\\', '/')
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("/") || trimmed.contains("//") || trimmed.split('/').any { it == ".." }) {
        return null
    }
    return if (SAFE_SQLITE_PATH_RX.matches(trimmed)) trimmed else null
}

internal suspend fun DaytonaClient.manageSandboxEnvImpl(
    sandboxId: String?,
    projectId: String = "",
    action: String,
    targetFile: String = ".env",
    vars: Map<String, String> = emptyMap(),
    keys: List<String> = emptyList(),
    apiKey: String,
    apiUrl: String? = null,
): Result<JSONObject> = suspendRunCatching {
    val act = action.trim().lowercase()
    if (act !in setOf("list", "set", "unset")) {
        error("Action sandbox_env tidak valid: '$action'. Gunakan list, set, atau unset.")
    }
    val safeTarget = sanitizeSafeEnvTarget(targetFile)
        ?: error("Path targetFile env tidak valid: '$targetFile'. Hanya path relatif .env yang diizinkan.")

    val cleanVars = LinkedHashMap<String, String>()
    if (act == "set") {
        if (vars.isEmpty()) error("Objek 'vars' wajib diisi untuk action='set'.")
        for ((k, v) in vars) {
            val trimmedKey = k.trim()
            if (!isValidEnvKey(trimmedKey)) {
                error("Nama variabel env tidak valid: '$k'.")
            }
            if (v.contains('\n') || v.contains('\r') || v.contains('\u0000')) {
                error("Nilai variabel '$trimmedKey' tidak boleh mengandung newline atau null byte.")
            }
            cleanVars[trimmedKey] = v
        }
    }

    val cleanKeys = LinkedHashSet<String>()
    if (act == "unset") {
        if (keys.isEmpty()) error("Daftar 'keys' wajib diisi untuk action='unset'.")
        for (k in keys) {
            val trimmedKey = k.trim()
            if (!isValidEnvKey(trimmedKey)) {
                error("Nama variabel env tidak valid: '$k'.")
            }
            cleanKeys.add(trimmedKey)
        }
    }

    val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
    val payloadObj = JSONObject()
        .put("action", act)
        .put("targetFile", safeTarget)
        .put("vars", JSONObject(cleanVars))
        .put("keys", JSONArray(cleanKeys.toList()))
    val payloadB64 = toB64(payloadObj.toString())

    val pyScript = """
import base64, json, os, re

app_dir = os.path.expanduser('~/adam-app')
os.makedirs(app_dir, exist_ok=True)
cfg = json.loads(base64.b64decode('$payloadB64').decode('utf-8'))
action = cfg['action']
rel = cfg['targetFile']
full = os.path.realpath(os.path.join(app_dir, rel))
root_real = os.path.realpath(app_dir)
if not (full == root_real or full.startswith(root_real + os.sep)):
    raise ValueError('Env path keluar dari ~/adam-app')

def mask_val(v):
    if v == '':
        return '(empty)'
    if len(v) <= 4:
        return '****'
    return v[:2] + '****'

def format_env_val(v):
    if v == '' or any(ch in v for ch in (' ', '\t', '#', '"', "'", '$', '`', '\\', '\n', '\r')):
        escaped = (
            v.replace('\\', '\\\\')
            .replace('"', '\\"')
            .replace('$', '\\$')
            .replace('`', '\\`')
        )
        return f'"{escaped}"'
    return v

lines = []
exists = os.path.isfile(full)
if exists:
    with open(full, 'r', encoding='utf-8', errors='replace') as f:
        lines = f.read().splitlines()

key_rx = re.compile(r'^(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$')

def unquote(raw):
    s = raw.strip()
    if len(s) >= 2 and ((s[0] == '"' and s[-1] == '"') or (s[0] == "'" and s[-1] == "'")):
        return s[1:-1]
    return s

modified = []
if action == 'set':
    updates = cfg.get('vars') or {}
    seen = set()
    next_lines = []
    for line in lines:
        m = key_rx.match(line.strip())
        if m and m.group(1) in updates:
            k = m.group(1)
            next_lines.append(f'{k}={format_env_val(updates[k])}')
            seen.add(k)
            modified.append(k)
        else:
            next_lines.append(line)
    for k, v in updates.items():
        if k not in seen:
            next_lines.append(f'{k}={format_env_val(v)}')
            modified.append(k)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, 'w', encoding='utf-8') as f:
        f.write('\n'.join(next_lines) + ('\n' if next_lines else ''))
    lines = next_lines
    exists = True
elif action == 'unset':
    to_remove = set(cfg.get('keys') or [])
    next_lines = []
    for line in lines:
        m = key_rx.match(line.strip())
        if m and m.group(1) in to_remove:
            modified.append(m.group(1))
        else:
            next_lines.append(line)
    if exists:
        with open(full, 'w', encoding='utf-8') as f:
            f.write('\n'.join(next_lines) + ('\n' if next_lines else ''))
    lines = next_lines

entries = []
for line in lines:
    stripped = line.strip()
    if not stripped or stripped.startswith('#'):
        continue
    m = key_rx.match(stripped)
    if m:
        k = m.group(1)
        v = unquote(m.group(2))
        entries.append({'key': k, 'maskedValue': mask_val(v)})

print('__ADAM_ENV_JSON__' + json.dumps({
    'ok': True,
    'action': action,
    'targetFile': rel,
    'exists': exists,
    'count': len(entries),
    'modifiedKeys': modified,
    'entries': entries,
}, separators=(',', ':')))
""".trimIndent()

    val cmd = "command -v python3 >/dev/null 2>&1 || { echo 'python3 tidak tersedia'; exit 127; }; printf '%s' '${toB64(pyScript)}' | base64 -d | python3 -"
    val exec = execCommand(sbId, null, cmd, timeoutSec = 30, apiKey = apiKey, apiUrl = apiUrl)
    val jsonLine = exec.output.lineSequence().firstOrNull { it.startsWith("__ADAM_ENV_JSON__") }
        ?.removePrefix("__ADAM_ENV_JSON__")
    if (exec.exitCode != 0 || jsonLine.isNullOrBlank()) {
        error(exec.output.takeLast(400).ifBlank { "Gagal mengelola file env ($safeTarget)" })
    }
    val parsed = JSONObject(jsonLine).put("sandboxId", sbId)
    val count = parsed.optInt("count", 0)
    val modCount = parsed.optJSONArray("modifiedKeys")?.length() ?: 0
    val summary = when (act) {
        "list" -> "$safeTarget: $count variabel (masked)"
        "set" -> "$safeTarget: $modCount variabel diperbarui (masked)"
        else -> "$safeTarget: $modCount variabel dihapus"
    }
    parsed.put("summary", summary)
}

internal suspend fun DaytonaClient.installPackagesInSandboxImpl(
    sandboxId: String?,
    projectId: String = "",
    manager: String,
    packages: List<String>,
    dev: Boolean = false,
    subdir: String = "",
    apiKey: String,
    apiUrl: String? = null,
): Result<JSONObject> = suspendRunCatching {
    val mgr = manager.trim().lowercase()
    if (mgr !in setOf("npm", "pip")) {
        error("Manager paket tidak didukung: '$manager'. Gunakan 'npm' atau 'pip'.")
    }
    val validPkgs = validatePackageSpecs(packages).getOrThrow()
    val cleanSubdir = sanitizeVmSubdir(subdir)
        ?: error("Subdir tidak valid: '$subdir'.")
    val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
    val relPrefix = if (cleanSubdir == ".") "" else "$cleanSubdir/"
    val targetCwd = if (cleanSubdir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$cleanSubdir"
    val quotedPkgs = validPkgs.joinToString(" ") { shellQuote(it) }

    val installCmd = if (mgr == "npm") {
        val devFlag = if (dev) "--save-dev " else ""
        """
$DAYTONA_PATH_BOOTSTRAP
mkdir -p "$targetCwd"
cd "$targetCwd"
if [ ! -f package.json ]; then npm init -y >/dev/null 2>&1 || exit 1; fi
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_update_notifier=false
NODE_ENV=development npm install ${devFlag}--no-audit --no-fund --prefer-offline -- $quotedPkgs 2>&1 || exit 2
sha256sum package.json 2>/dev/null | awk '{print $1}' > .adam-pkg-hash
echo "__ADAM_MANIFEST_START__"
cat package.json 2>/dev/null || true
echo "__ADAM_MANIFEST_END__"
""".trimIndent()
    } else {
        val pkgsJsonB64 = toB64(JSONArray(validPkgs).toString())
        val reqUpdatePy = """
import base64, json, os, re
pkgs = json.loads(base64.b64decode('$pkgsJsonB64').decode('utf-8'))
req_path = 'requirements.txt'
existing = []
if os.path.isfile(req_path):
    with open(req_path, 'r', encoding='utf-8', errors='replace') as f:
        existing = f.read().splitlines()
def base_name(spec):
    return re.split(r'[=<>!~\[;]', spec.strip(), maxsplit=1)[0].strip().lower().replace('_', '-')
known = {base_name(line): i for i, line in enumerate(existing) if line.strip() and not line.strip().startswith('#')}
for p in pkgs:
    b = base_name(p)
    if b in known:
        existing[known[b]] = p
    else:
        known[b] = len(existing)
        existing.append(p)
with open(req_path, 'w', encoding='utf-8') as f:
    f.write('\n'.join(existing) + ('\n' if existing else ''))
""".trimIndent()
        """
$DAYTONA_PATH_BOOTSTRAP
mkdir -p "$targetCwd"
cd "$targetCwd"
PY_SYS="${'$'}(command -v python3 || command -v python || true)"
if [ -z "${'$'}PY_SYS" ]; then echo "python3 tidak tersedia di VM"; exit 127; fi
if [ ! -x .venv/bin/pip ]; then
  "${'$'}PY_SYS" -m venv .venv 2>&1 || exit 1
fi
.venv/bin/pip install --disable-pip-version-check -- $quotedPkgs 2>&1 || exit 2
printf '%s' '${toB64(reqUpdatePy)}' | base64 -d | "${'$'}PY_SYS" -
echo "__ADAM_MANIFEST_START__"
cat requirements.txt 2>/dev/null || true
echo "__ADAM_MANIFEST_END__"
""".trimIndent()
    }

    val exec = execCommandResilient(sbId, null, installCmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
    val startMarker = "__ADAM_MANIFEST_START__\n"
    val endMarker = "\n__ADAM_MANIFEST_END__"
    val manifestContent = if (exec.output.contains(startMarker) && exec.output.contains(endMarker)) {
        exec.output.substringAfter(startMarker).substringBefore(endMarker)
    } else {
        null
    }
    val cleanOutput = exec.output.substringBefore(startMarker).trimEnd()
    val manifestPath = if (mgr == "npm") "${relPrefix}package.json" else "${relPrefix}requirements.txt"
    val ok = exec.exitCode == 0
    JSONObject()
        .put("ok", ok)
        .put("sandboxId", sbId)
        .put("manager", mgr)
        .put("subdir", cleanSubdir)
        .put("packages", JSONArray(validPkgs))
        .put("manifestPath", manifestPath)
        .put("manifestContent", manifestContent ?: "")
        .put("output", cleanOutput.takeLast(4000))
        .put(
            "summary",
            if (ok) "Berhasil install ${validPkgs.size} paket ($mgr) di $cleanSubdir"
            else "Gagal install paket $mgr (exit ${exec.exitCode})",
        )
}

internal suspend fun DaytonaClient.runSandboxGitImpl(
    sandboxId: String?,
    projectId: String = "",
    action: String,
    branch: String = "",
    create: Boolean = false,
    message: String = "",
    paths: List<String> = emptyList(),
    remote: String = "origin",
    limit: Int = 10,
    githubToken: String = "",
    apiKey: String,
    apiUrl: String? = null,
): Result<JSONObject> = suspendRunCatching {
    val act = action.trim().lowercase()
    if (act !in setOf("status", "diff", "log", "branch", "checkout", "commit", "push")) {
        error("Action sandbox_git tidak valid: '$action'.")
    }
    val validPaths = validateGitRelPaths(paths).getOrThrow()
    val cleanBranch = branch.trim()
    val validBranch = if (cleanBranch.isNotEmpty()) {
        validateGitBranch(cleanBranch) ?: error("Nama branch Git tidak valid: '$branch'.")
    } else {
        null
    }
    val validRemote = validateGitBranch(remote.ifBlank { "origin" }) ?: "origin"
    val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
    val appDir = "\$HOME/adam-app"
    val pathSuffix = if (validPaths.isNotEmpty()) " -- " + validPaths.joinToString(" ") { shellQuote(it) } else ""

    val gitCmd = when (act) {
        "status" -> "cd \"$appDir\" && git status --short --branch 2>&1"
        "diff" -> "cd \"$appDir\" && git diff --stat$pathSuffix 2>&1 && echo '---' && git diff$pathSuffix 2>&1 | head -n 250"
        "log" -> {
            val safeLimit = limit.coerceIn(1, 50)
            "cd \"$appDir\" && git log -n $safeLimit --oneline --decorate 2>&1"
        }
        "branch" -> {
            if (create && validBranch != null) {
                "cd \"$appDir\" && git branch ${shellQuote(validBranch)} 2>&1 && git branch -a 2>&1"
            } else {
                "cd \"$appDir\" && git branch -a 2>&1"
            }
        }
        "checkout" -> {
            val targetBranch = validBranch ?: error("Parameter 'branch' wajib diisi untuk action='checkout'.")
            val flag = if (create) "-b " else ""
            "cd \"$appDir\" && git checkout $flag${shellQuote(targetBranch)} 2>&1"
        }
        "commit" -> {
            val cleanMsg = message.trim()
            if (cleanMsg.isEmpty()) error("Parameter 'message' wajib diisi untuk action='commit'.")
            val msgB64 = toB64(cleanMsg)
            val stageCmd = if (validPaths.isNotEmpty()) {
                "git add -- " + validPaths.joinToString(" ") { shellQuote(it) }
            } else {
                "git add -A"
            }
            """
cd "$appDir"
$stageCmd 2>&1 || exit 2
printf '%s' '$msgB64' | base64 -d > /tmp/adam-git-msg.txt
git -c user.name="Adam Studio" -c user.email="agent@adamstudio.local" commit -F /tmp/adam-git-msg.txt 2>&1
RC=${'$'}?
rm -f /tmp/adam-git-msg.txt
exit ${'$'}RC
""".trimIndent()
        }
        "push" -> {
            val branchExpr = validBranch?.let { shellQuote(it) } ?: "\"\$(git rev-parse --abbrev-ref HEAD)\""
            val token = githubToken.trim()
            if (token.isNotEmpty()) {
                val authB64 = toB64("x-access-token:$token")
                """
cd "$appDir"
CUR_URL="${'$'}(git remote get-url ${shellQuote(validRemote)} 2>/dev/null || true)"
case "${'$'}CUR_URL" in
  https://*:*@github.com/*)
    CLEAN_URL="https://github.com/${'$'}{CUR_URL#*@github.com/}"
    git remote set-url ${shellQuote(validRemote)} "${'$'}CLEAN_URL"
    CUR_URL="${'$'}CLEAN_URL"
    ;;
esac
case "${'$'}CUR_URL" in
  https://github.com/*)
    git -c http.https://github.com/.extraheader="AUTHORIZATION: basic $authB64" push -u ${shellQuote(validRemote)} $branchExpr 2>&1
    ;;
  *)
    git push -u ${shellQuote(validRemote)} $branchExpr 2>&1
    ;;
esac
""".trimIndent()
            } else {
                "cd \"$appDir\" && git push -u ${shellQuote(validRemote)} $branchExpr 2>&1"
            }
        }
        else -> error("Action tidak dikenal: $act")
    }

    val fullCmd = "if [ ! -d \"$appDir/.git\" ]; then echo 'Direktori ~/adam-app belum menjadi repository Git (.git tidak ditemukan).'; exit 12; fi\n$gitCmd"
    val exec = execCommand(sbId, null, fullCmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
    val scrubbedOutput = sanitizeSecretOutput(exec.output, githubToken)
    val ok = exec.exitCode == 0
    JSONObject()
        .put("ok", ok)
        .put("sandboxId", sbId)
        .put("action", act)
        .put("exitCode", exec.exitCode)
        .put("output", scrubbedOutput.takeLast(5000))
        .put(
            "summary",
            if (ok) "git $act berhasil"
            else "git $act gagal (exit ${exec.exitCode})",
        )
}

internal suspend fun DaytonaClient.inspectSqliteDbImpl(
    sandboxId: String?,
    projectId: String = "",
    action: String,
    dbPath: String = "",
    sql: String = "",
    maxRows: Int = 50,
    apiKey: String,
    apiUrl: String? = null,
): Result<JSONObject> = suspendRunCatching {
    val act = action.trim().lowercase()
    if (act !in setOf("tables", "schema", "query")) {
        error("Action sandbox_db_inspect tidak valid: '$action'. Gunakan tables, schema, atau query.")
    }
    val safeDbRel = sanitizeSqliteRelPath(dbPath)
        ?: error("Path dbPath tidak valid: '$dbPath'. Hanya file .db/.sqlite/.sqlite3 relatif terhadap ~/adam-app yang diizinkan.")
    val validatedSql = if (act == "query") {
        validateReadOnlySqliteQuery(sql).getOrThrow()
    } else {
        ""
    }
    val safeMaxRows = maxRows.coerceIn(1, 200)
    val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
    val payloadB64 = toB64(
        JSONObject()
            .put("action", act)
            .put("dbPath", safeDbRel)
            .put("sql", validatedSql)
            .put("maxRows", safeMaxRows)
            .toString(),
    )

    val pyScript = """
import base64, json, os, sqlite3

app_dir = os.path.realpath(os.path.expanduser('~/adam-app'))
cfg = json.loads(base64.b64decode('$payloadB64').decode('utf-8'))
action = cfg['action']
rel_db = cfg.get('dbPath') or ''
sql = cfg.get('sql') or ''
max_rows = int(cfg.get('maxRows') or 50)

skip_dirs = {'.git', 'node_modules', '.venv', 'dist', 'build', '.next'}
exts = ('.db', '.sqlite', '.sqlite3')

target_abs = None
if rel_db:
    cand = os.path.realpath(os.path.join(app_dir, rel_db))
    if not (cand == app_dir or cand.startswith(app_dir + os.sep)):
        print('__ADAM_DB_JSON__' + json.dumps({'ok': False, 'error': 'dbPath keluar dari ~/adam-app'}))
        raise SystemExit(0)
    if os.path.isfile(cand):
        target_abs = cand
else:
    found = []
    if os.path.isdir(app_dir):
        for root, dirs, files in os.walk(app_dir):
            dirs[:] = sorted(d for d in dirs if d not in skip_dirs)
            for fn in sorted(files):
                if fn.lower().endswith(exts):
                    found.append(os.path.join(root, fn))
    if found:
        target_abs = found[0]

if not target_abs or not os.path.isfile(target_abs):
    print('__ADAM_DB_JSON__' + json.dumps({'ok': False, 'error': 'File database SQLite (.db/.sqlite/.sqlite3) tidak ditemukan di ~/adam-app'}))
    raise SystemExit(0)

rel_found = os.path.relpath(target_abs, app_dir).replace('\\', '/')
conn = sqlite3.connect(f'file:{target_abs}?mode=ro', uri=True)
try:
    conn.execute('PRAGMA query_only = ON')
    cur = conn.cursor()
    if action == 'tables':
        cur.execute("SELECT name, type FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name")
        tables = []
        for tname, ttype in cur.fetchall():
            safe_id = tname.replace('"', '""')
            try:
                cnt = conn.execute(f'SELECT COUNT(*) FROM "{safe_id}"').fetchone()[0]
            except Exception:
                cnt = None
            tables.append({'name': tname, 'type': ttype, 'rowCount': cnt})
        print('__ADAM_DB_JSON__' + json.dumps({'ok': True, 'dbPath': rel_found, 'tables': tables}, separators=(',', ':')))
    elif action == 'schema':
        cur.execute("SELECT name, type, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND sql IS NOT NULL ORDER BY type, name")
        objects = [{'name': r[0], 'type': r[1], 'sql': r[2]} for r in cur.fetchall()]
        print('__ADAM_DB_JSON__' + json.dumps({'ok': True, 'dbPath': rel_found, 'objects': objects}, separators=(',', ':')))
    else:
        cur.execute(sql)
        cols = [d[0] for d in (cur.description or [])]
        fetched = cur.fetchmany(max_rows + 1)
        truncated = len(fetched) > max_rows
        rows = [[v if isinstance(v, (int, float, bool, str)) or v is None else str(v) for v in row] for row in fetched[:max_rows]]
        print('__ADAM_DB_JSON__' + json.dumps({
            'ok': True,
            'dbPath': rel_found,
            'columns': cols,
            'rows': rows,
            'rowCount': len(rows),
            'truncated': truncated,
        }, separators=(',', ':')))
finally:
    conn.close()
""".trimIndent()

    val cmd = "command -v python3 >/dev/null 2>&1 || { echo 'python3 tidak tersedia'; exit 127; }; printf '%s' '${toB64(pyScript)}' | base64 -d | python3 -"
    val exec = execCommand(sbId, null, cmd, timeoutSec = 30, apiKey = apiKey, apiUrl = apiUrl)
    val jsonLine = exec.output.lineSequence().firstOrNull { it.startsWith("__ADAM_DB_JSON__") }
        ?.removePrefix("__ADAM_DB_JSON__")
    if (exec.exitCode != 0 || jsonLine.isNullOrBlank()) {
        error(exec.output.takeLast(400).ifBlank { "Gagal menginspeksi SQLite di VM." })
    }
    val parsed = JSONObject(jsonLine).put("sandboxId", sbId).put("action", act)
    val ok = parsed.optBoolean("ok", false)
    val summary = if (!ok) {
        parsed.optString("error", "Gagal membaca SQLite")
    } else when (act) {
        "tables" -> "${parsed.optString("dbPath")}: ${parsed.optJSONArray("tables")?.length() ?: 0} tabel"
        "schema" -> "${parsed.optString("dbPath")}: ${parsed.optJSONArray("objects")?.length() ?: 0} objek skema"
        else -> "${parsed.optString("dbPath")}: ${parsed.optInt("rowCount", 0)} baris"
    }
    parsed.put("summary", summary)
}
