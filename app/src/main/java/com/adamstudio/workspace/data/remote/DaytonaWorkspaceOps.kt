package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

private val skipSyncPrefixes = listOf(".adam-")
private val skipSyncExact = setOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb", ".DS_Store")
private val binaryExtensions = setOf(
    "png", "jpg", "jpeg", "webp", "gif", "ico", "bmp", "tiff",
    "woff", "woff2", "ttf", "otf", "eot",
    "pdf", "zip", "gz", "tar", "7z", "rar",
    "mp3", "mp4", "wav", "ogg", "webm", "wasm", "exe", "bin",
)

private fun isSyncableTextPath(path: String): Boolean {
    val clean = path.trim().trimStart('/')
    if (clean.isBlank()) return false
    if (skipSyncPrefixes.any { clean.startsWith(it) }) return false
    val name = clean.substringAfterLast('/')
    if (name in skipSyncExact) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext !in binaryExtensions
}

internal suspend fun DaytonaClient.syncFilesImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    allowEmpty: Boolean = false,
    appDir: String = "\$HOME/adam-app",
    projectId: String = "",
    apiKey: String,
    apiUrl: String? = null,
): String {
    val delClean = deletedPaths.map { it.replace('\\', '/').trimStart('/') }.filter { it.isNotBlank() && !it.contains("..") }
    if (files.isEmpty() && delClean.isEmpty() && !allowEmpty) {
        throw IllegalStateException("Tidak ada file untuk disinkronkan ke Daytona.")
    }

    val prepCmd = if (projectId.isNotBlank()) {
        val pidB64 = toB64(projectId)
        listOf(
            "mkdir -p $appDir",
            "NEW_PID=\"\$(printf '%s' '$pidB64' | base64 -d)\"",
            "OLD_PID=\"\$(cat $appDir/.adam-project-id 2>/dev/null || echo '')\"",
            "if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$NEW_PID\" ]; then find $appDir -mindepth 1 -maxdepth 1 ! -name 'node_modules' -exec rm -rf {} +; fi",
            "printf '%s' \"\$NEW_PID\" > $appDir/.adam-project-id",
        ).joinToString(" && ")
    } else {
        "mkdir -p $appDir"
    }

    val cmds = mutableListOf(prepCmd)
    delClean.forEach { cmds.add("rm -f \"$appDir/$it\"") }
    for ((rawPath, content) in files) {
        val cleanPath = rawPath.replace('\\', '/').trimStart('/')
        if (cleanPath.isBlank() || cleanPath.contains("..")) continue
        val ext = cleanPath.substringAfterLast('.', "").lowercase()
        val b64 = if (ext in setOf("png", "jpg", "jpeg", "webp", "gif") &&
            content.startsWith("data:image/", ignoreCase = true) &&
            content.contains(";base64,", ignoreCase = true)
        ) {
            content.substringAfter(";base64,", "").replace(Regex("\\s+"), "")
        } else {
            toB64(content)
        }
        val target = "$appDir/$cleanPath"
        val dir = if (target.contains('/')) target.substringBeforeLast('/') else appDir
        if (b64.length <= 20_000) {
            cmds.add("mkdir -p \"$dir\" && printf '%s' '$b64' | base64 -d > \"$target\"")
        } else {
            val tmp = "/tmp/adam-up-${(10000..99999).random()}.b64"
            cmds.add("mkdir -p \"$dir\" && rm -f $tmp")
            var off = 0
            while (off < b64.length) {
                val chunk = b64.substring(off, minOf(b64.length, off + 18_000))
                cmds.add("printf '%s' '$chunk' >> $tmp")
                off += 18_000
            }
            cmds.add("base64 -d $tmp > \"$target\" && rm -f $tmp")
        }
    }

    var currentBatch = StringBuilder()
    var lastTb = toolboxBaseUrl
    for (cmd in cmds) {
        if (currentBatch.isNotEmpty() && currentBatch.length + cmd.length > 26_000) {
            val res = execCommand(sandboxId, lastTb, currentBatch.toString(), apiKey = apiKey, apiUrl = apiUrl)
            lastTb = res.toolboxBaseUrl
            if (res.exitCode != 0) throw IllegalStateException("Gagal sync ke Daytona: ${res.output}")
            currentBatch = StringBuilder(cmd)
        } else {
            if (currentBatch.isNotEmpty()) currentBatch.append(" && ")
            currentBatch.append(cmd)
        }
    }
    if (currentBatch.isNotEmpty()) {
        val res = execCommand(sandboxId, lastTb, currentBatch.toString(), apiKey = apiKey, apiUrl = apiUrl)
        lastTb = res.toolboxBaseUrl
        if (res.exitCode != 0) throw IllegalStateException("Gagal sync ke Daytona: ${res.output}")
    }
    return lastTb ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
}

internal suspend fun DaytonaClient.getPreviewUrlImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Pair<String, String?> {
    val base = normalizeBaseUrl(apiUrl)
    val (code, raw) = daytonaRequest(
        "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/ports/$port/preview-url",
        apiKey,
    )
    if (code !in 200..299) error(extractErrorMessage(raw, code))
    val obj = JSONObject(raw)
    val url = (obj.optString("url").ifBlank { obj.optString("previewUrl") })
    val token = obj.optString("token").ifBlank { obj.optString("accessToken") }.ifBlank { null }
    if (url.isBlank()) error("Daytona preview URL kosong untuk port $port.")
    return url to token
}

internal suspend fun DaytonaClient.deployAndPreviewImpl(
    sandboxId: String?,
    projectId: String = "",
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaDeployResult {
    return runCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            tb = syncFiles(sbId, tb, files, deletedPaths, allowEmpty = deletedPaths.isNotEmpty(), projectId = projectId, apiKey = apiKey, apiUrl = apiUrl)
        }
        val appDir = "\$HOME/adam-app"
        val pkgContent = files.firstOrNull { it.first == "package.json" }?.second.orEmpty()
        val isStaticOnly = pkgContent.contains("\"npx -y serve") ||
            pkgContent.contains("\"npx serve") ||
            (!pkgContent.contains("vite") && !pkgContent.contains("next") && !pkgContent.contains("astro") && !pkgContent.contains("react") && files.any { it.first.endsWith(".html") })

        var installOutput = ""
        if (pkgContent.isNotBlank() && !isStaticOnly) {
            val installCmd = """
cd $appDir
if [ -f package.json ]; then
  NEW_HASH="$(sha256sum package.json 2>/dev/null | awk '{print $1}')"
  OLD_HASH="$(cat .adam-pkg-hash 2>/dev/null || echo '')"
  if [ ! -d node_modules ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    npm install --no-audit --no-fund --prefer-offline 2>&1 || npm install --no-audit --no-fund 2>&1
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  else
    echo "Dependencies sudah up-to-date (node_modules cache)."
  fi
fi
""".trimIndent()
            val instRes = execCommand(sbId, tb, installCmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
            tb = instRes.toolboxBaseUrl
            installOutput = instRes.output
            if (instRes.exitCode != 0) {
                return DaytonaDeployResult(false, sbId, message = "Install dependencies gagal di Daytona.", output = instRes.output)
            }
        }

        val runExpr = when {
            isStaticOnly ->
                "if command -v python3 >/dev/null 2>&1; then exec python3 -m http.server $port --bind 0.0.0.0; else exec npx -y serve -l tcp://0.0.0.0:$port .; fi"
            pkgContent.contains("vite") ->
                "if [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; else exec npx vite --host 0.0.0.0 --port $port; fi"
            pkgContent.contains("\"next\"") ->
                "exec npx next dev -H 0.0.0.0 -p $port"
            pkgContent.contains("\"astro\"") ->
                "exec npx astro dev --host 0.0.0.0 --port $port"
            else ->
                "PORT=$port HOST=0.0.0.0 exec npm run dev"
        }

        val probeExpr = "if command -v curl >/dev/null 2>&1; then curl -fsS -o /dev/null http://127.0.0.1:$port; " +
            "elif command -v wget >/dev/null 2>&1; then wget -qO- http://127.0.0.1:$port >/dev/null 2>&1; " +
            "elif command -v node >/dev/null 2>&1; then node -e \"fetch('http://127.0.0.1:$port').then(r=>process.exit(r.ok||r.status<500?0:1)).catch(()=>process.exit(1))\"; " +
            "else python3 -c \"import urllib.request; urllib.request.urlopen('http://127.0.0.1:$port')\"; fi"

        val startCmd = """
cd $appDir
if [ -f /tmp/adam-dev.pid ]; then
  OLD_PID="$(cat /tmp/adam-dev.pid 2>/dev/null || true)"
  if [ -n "${'$'}OLD_PID" ]; then kill "${'$'}OLD_PID" >/dev/null 2>&1 || true; sleep 0.3; kill -9 "${'$'}OLD_PID" >/dev/null 2>&1 || true; fi
  rm -f /tmp/adam-dev.pid
fi
if command -v fuser >/dev/null 2>&1; then fuser -k $port/tcp >/dev/null 2>&1 || true; fi
rm -f /tmp/adam-dev.log
if command -v setsid >/dev/null 2>&1; then
  setsid nohup bash -lc ${shellQuote(runExpr)} > /tmp/adam-dev.log 2>&1 < /dev/null &
else
  nohup bash -lc ${shellQuote(runExpr)} > /tmp/adam-dev.log 2>&1 < /dev/null &
fi
DEV_PID=$!
echo "${'$'}DEV_PID" > /tmp/adam-dev.pid
for i in $(seq 1 35); do
  if ($probeExpr) >/dev/null 2>&1; then
    echo "READY port=$port pid=${'$'}DEV_PID"
    tail -n 12 /tmp/adam-dev.log 2>/dev/null || true
    exit 0
  fi
  if ! kill -0 ${'$'}DEV_PID 2>/dev/null; then
    echo "Server process exited unexpectedly:"
    cat /tmp/adam-dev.log 2>/dev/null || true
    exit 1
  fi
  sleep 1
done
echo "Timeout waiting for port $port:"
cat /tmp/adam-dev.log 2>/dev/null | tail -n 35
exit 1
""".trimIndent()
        val startRes = execCommand(sbId, tb, startCmd, timeoutSec = 75, apiKey = apiKey, apiUrl = apiUrl)
        if (startRes.exitCode != 0) {
            return DaytonaDeployResult(
                ok = false,
                sandboxId = sbId,
                message = "Dev server gagal start di port $port.",
                output = listOf(installOutput, startRes.output).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }
        val (previewUrl, previewToken) = getPreviewUrl(sbId, port, apiKey, apiUrl)
        DaytonaDeployResult(
            ok = true,
            sandboxId = sbId,
            previewUrl = previewUrl,
            previewToken = previewToken,
            message = "Daytona Preview aktif di :$port",
            output = listOf(installOutput, startRes.output).filter { it.isNotBlank() }.joinToString("\n"),
        )
    }.getOrElse { e ->
        DaytonaDeployResult(false, sandboxId, message = e.message ?: "Gagal deploy Daytona")
    }
}

internal suspend fun DaytonaClient.readDevLogsImpl(
    sandboxId: String,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaExecResult {
    val cmd = "if [ -f /tmp/adam-dev.log ]; then tail -n 80 /tmp/adam-dev.log; else echo 'Belum ada log dev server di /tmp/adam-dev.log'; fi"
    return execCommand(sandboxId, null, cmd, apiKey = apiKey, apiUrl = apiUrl)
}

internal suspend fun DaytonaClient.pullTreeAndFilesImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    maxFiles: Int = 45,
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<List<String>, List<Pair<String, String>>>> = runCatching {
    val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val (paths, nextTb) = listTree(sandboxId, tb, apiKey = apiKey, apiUrl = apiUrl)
    val out = mutableListOf<Pair<String, String>>()
    for (p in paths.filter(::isSyncableTextPath).take(maxFiles)) {
        val content = readFile(sandboxId, nextTb, p, apiKey = apiKey, apiUrl = apiUrl).getOrNull()?.first ?: continue
        if (content.length <= 150_000) out.add(p to content)
    }
    paths to out
}

internal suspend fun DaytonaClient.pullWorkspaceFilesImpl(
    sandboxId: String,
    maxFiles: Int = 40,
    apiKey: String,
    apiUrl: String? = null,
): Result<List<Pair<String, String>>> =
    pullTreeAndFiles(
        sandboxId = sandboxId,
        maxFiles = maxFiles,
        apiKey = apiKey,
        apiUrl = apiUrl,
    ).map { it.second }

internal suspend fun DaytonaClient.initTemplateInSandboxImpl(
    sandboxId: String?,
    projectId: String = "",
    template: String,
    projectTitle: String?,
    port: Int = 5173,
    extraDependencies: List<String> = emptyList(),
    installDeps: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaCloneResult {
    return runCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safePort = port.coerceIn(1024, 65535)
        val normTemplate = template.trim().lowercase().ifBlank { "vite-react-ts" }
        val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Emergent App"
        val slug = title.lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').ifBlank { "adam-emergent-app" }
        val safeExtraDeps = extraDependencies
            .map { it.trim() }
            .filter { it.matches(Regex("^[a-zA-Z0-9@/._^~-]+$")) }
        val extraDepsJoined = safeExtraDeps.joinToString(" ") { shellQuote(it) }
        val pidB64 = toB64(projectId)

        val script = when (normTemplate) {
            "vite-vanilla-ts", "vite-ts", "vanilla-ts" -> {
                val installExtra = if (installDeps && extraDepsJoined.isNotBlank()) "npm install --no-audit --no-fund $extraDepsJoined" else ":"
                val installBase = if (installDeps) "npm install --no-audit --no-fund && $installExtra" else ":"
                """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
APP_DIR="${'$'}HOME/adam-app"
mkdir -p "${'$'}APP_DIR"
TMP_DIR="/tmp/adam-vite-${'$'}$"
rm -rf "${'$'}TMP_DIR"
npx --yes create-vite@latest "${'$'}TMP_DIR" --template vanilla-ts
cp -rn "${'$'}TMP_DIR"/. "${'$'}APP_DIR/"
rm -rf "${'$'}TMP_DIR"
cd "${'$'}APP_DIR"
if [ -n "$pidB64" ]; then printf '%s' '$pidB64' | base64 -d > .adam-project-id; fi
cat > vite.config.ts <<'EOF'
import { defineConfig } from 'vite';

export default defineConfig({
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
EOF
$installBase
if [ -f package.json ]; then sha256sum package.json | awk '{print ${'$'}1}' > .adam-pkg-hash; fi
""".trimIndent()
            }

            "nextjs-app", "nextjs", "next" -> {
                val installExtra = if (installDeps && extraDepsJoined.isNotBlank()) "npm install --no-audit --no-fund $extraDepsJoined" else ":"
                """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
APP_DIR="${'$'}HOME/adam-app"
mkdir -p "${'$'}APP_DIR"
TMP_DIR="/tmp/adam-next-${'$'}$"
rm -rf "${'$'}TMP_DIR"
npx --yes create-next-app@latest "${'$'}TMP_DIR" --ts --tailwind --eslint --app --src-dir --import-alias "@/*" --use-npm --no-git --yes
cp -rn "${'$'}TMP_DIR"/. "${'$'}APP_DIR/"
rm -rf "${'$'}TMP_DIR"
cd "${'$'}APP_DIR"
if [ -n "$pidB64" ]; then printf '%s' '$pidB64' | base64 -d > .adam-project-id; fi
$installExtra
if [ -f package.json ]; then sha256sum package.json | awk '{print ${'$'}1}' > .adam-pkg-hash; fi
""".trimIndent()
            }

            "node-express-api", "express", "node-api" -> {
                val depsLine = ("express cors $extraDepsJoined").trim()
                val installCmd = if (installDeps) {
                    "npm install --no-audit --no-fund $depsLine && npm install -D --no-audit --no-fund typescript tsx @types/express @types/cors @types/node"
                } else {
                    ":"
                }
                """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
APP_DIR="${'$'}HOME/adam-app"
mkdir -p "${'$'}APP_DIR/src"
cd "${'$'}APP_DIR"
if [ -n "$pidB64" ]; then printf '%s' '$pidB64' | base64 -d > .adam-project-id; fi
if [ ! -f package.json ]; then npm init -y; fi
node -e "const fs=require('fs');const p=JSON.parse(fs.readFileSync('package.json','utf8'));p.name=${shellQuote(slug)};p.type='module';p.scripts=Object.assign({},p.scripts,{dev:'tsx watch src/server.ts',build:'tsc',start:'node dist/server.js'});fs.writeFileSync('package.json',JSON.stringify(p,null,2)+'\n');"
$installCmd
if [ ! -f tsconfig.json ]; then
cat > tsconfig.json <<'EOF'
{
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
EOF
fi
if [ ! -f src/server.ts ]; then
cat > src/server.ts <<'EOF'
import express from 'express';
import cors from 'cors';

const app = express();
const port = Number(process.env.PORT || $safePort);

app.use(cors());
app.use(express.json());
app.get('/health', (_req, res) => res.json({ ok: true }));
app.listen(port, '0.0.0.0', () => console.log('Listening on ' + port));
EOF
fi
if [ -f package.json ]; then sha256sum package.json | awk '{print ${'$'}1}' > .adam-pkg-hash; fi
""".trimIndent()
            }

            else -> {
                val installAll = if (installDeps) {
                    val userPackages = ("lucide-react clsx tailwind-merge $extraDepsJoined").trim()
                    "npm install --no-audit --no-fund && npm install --no-audit --no-fund $userPackages && npm install -D --no-audit --no-fund tailwindcss@^3.4.15 postcss@^8.4.49 autoprefixer@^10.4.20 && npx tailwindcss init -p"
                } else {
                    ":"
                }
                """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
APP_DIR="${'$'}HOME/adam-app"
mkdir -p "${'$'}APP_DIR"
TMP_DIR="/tmp/adam-vite-${'$'}$"
rm -rf "${'$'}TMP_DIR"
npx --yes create-vite@latest "${'$'}TMP_DIR" --template react-ts
cp -rn "${'$'}TMP_DIR"/. "${'$'}APP_DIR/"
rm -rf "${'$'}TMP_DIR"
cd "${'$'}APP_DIR"
if [ -n "$pidB64" ]; then printf '%s' '$pidB64' | base64 -d > .adam-project-id; fi
cat > vite.config.ts <<'EOF'
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'path';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: { '@': path.resolve(__dirname, './src') },
  },
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
EOF
$installAll
cat > tailwind.config.js <<'EOF'
/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{js,ts,jsx,tsx}'],
  theme: { extend: {} },
  plugins: [],
};
EOF
cat > src/index.css <<'EOF'
@tailwind base;
@tailwind components;
@tailwind utilities;
EOF
if [ -f package.json ]; then sha256sum package.json | awk '{print ${'$'}1}' > .adam-pkg-hash; fi
""".trimIndent()
            }
        }

        val execRes = execCommand(sbId, tb, script, timeoutSec = 210, apiKey = apiKey, apiUrl = apiUrl)
        tb = execRes.toolboxBaseUrl
        if (execRes.exitCode != 0) {
            return DaytonaCloneResult(
                ok = false,
                sandboxId = sbId,
                message = "Scaffolding CLI di Daytona gagal (exit ${execRes.exitCode}).",
                output = execRes.output,
            )
        }
        val (allPaths, pulledFiles) = pullTreeAndFiles(sbId, tb, maxFiles = 45, apiKey = apiKey, apiUrl = apiUrl).getOrThrow()
        DaytonaCloneResult(
            ok = true,
            sandboxId = sbId,
            files = pulledFiles,
            allPaths = allPaths,
            totalFiles = allPaths.size,
            message = "Scaffolded $normTemplate di Daytona (${pulledFiles.size} file tersinkron)",
            output = execRes.output,
        )
    }.getOrElse { e ->
        DaytonaCloneResult(false, sandboxId, message = e.message ?: "Gagal scaffolding di Daytona")
    }
}

internal suspend fun DaytonaClient.cloneGitHubIntoSandboxImpl(
    sandboxId: String?,
    projectId: String = "",
    owner: String,
    repo: String,
    branch: String = "main",
    githubToken: String = "",
    maxWorkspaceFiles: Int = 40,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaCloneResult {
    return runCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow()
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val appDir = "\$HOME/adam-app"
        val authUrl = if (githubToken.isNotBlank()) {
            "https://x-access-token:${githubToken.trim()}@github.com/$owner/$repo.git"
        } else {
            "https://github.com/$owner/$repo.git"
        }
        val cloneCmd = """
rm -rf $appDir && mkdir -p $appDir && git clone --depth 1 --branch ${shellQuote(branch)} ${shellQuote(authUrl)} $appDir
""".trimIndent()
        val cloneRes = execCommand(sbId, tb, cloneCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
        tb = cloneRes.toolboxBaseUrl
        if (cloneRes.exitCode != 0) {
            return DaytonaCloneResult(false, sbId, message = "Git clone gagal.", output = cloneRes.output)
        }
        val listRes = listTree(sandboxId = sbId, toolboxBaseUrl = tb, apiKey = apiKey, apiUrl = apiUrl)
        val allPaths = listRes.first
        val pickedPaths = allPaths.take(maxWorkspaceFiles)
        val loaded = mutableListOf<Pair<String, String>>()
        for (p in pickedPaths) {
            val content = readFile(sbId, tb, p, apiKey = apiKey, apiUrl = apiUrl).getOrNull()?.first ?: continue
            if (content.length <= 120_000) loaded.add(p to content)
        }
        // Build SQLite symbol index in VM immediately after clone so huge repos are instantly searchable
        runCatching { indexWorkspaceCode(sbId, tb, apiKey = apiKey, apiUrl = apiUrl) }
        DaytonaCloneResult(
            ok = true,
            sandboxId = sbId,
            files = loaded,
            allPaths = allPaths,
            totalFiles = allPaths.size,
            message = "Cloned $owner/$repo (${allPaths.size} file)",
            output = cloneRes.output,
        )
    }.getOrElse { e ->
        DaytonaCloneResult(false, sandboxId, message = e.message ?: "Gagal clone ke Daytona")
    }
}

internal suspend fun DaytonaClient.listTreeImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    dir: String = "",
    query: String = "",
    apiKey: String,
    apiUrl: String? = null,
): Pair<List<String>, String> {
    val appDir = "\$HOME/adam-app"
    val cleanDir = dir.trim().trim('/')
    val root = if (cleanDir.isNotBlank()) "$appDir/$cleanDir" else appDir
    val cmd = "find $root -type f ! -path '*/.git/*' ! -path '*/node_modules/*' ! -path '*/dist/*' 2>/dev/null | sed 's|^'\"$appDir\"'/||' | sort | head -n 2000"
    val res = execCommand(sandboxId, toolboxBaseUrl, cmd, apiKey = apiKey, apiUrl = apiUrl)
    val qLower = query.trim().lowercase()
    val paths = res.output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && (qLower.isEmpty() || it.lowercase().contains(qLower)) }
        .toList()
    return paths to res.toolboxBaseUrl
}

internal suspend fun DaytonaClient.readFileImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    filePath: String,
    startLine: Int? = null,
    endLine: Int? = null,
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<String, Int>> = runCatching {
    val clean = filePath.replace('\\', '/').trimStart('/')
    val target = "\$HOME/adam-app/$clean"
    val sliceExpr = if (startLine != null || endLine != null) {
        val s = maxOf(1, startLine ?: 1)
        val e = endLine ?: 999999
        "sed -n '${s},${e}p' \"$target\""
    } else {
        "cat \"$target\""
    }
    val cmd = "if [ ! -f \"$target\" ]; then echo '__ADAM_NOT_FOUND__'; exit 1; fi; wc -l < \"$target\"; echo '__ADAM_SPLIT__'; $sliceExpr"
    val res = execCommand(sandboxId, toolboxBaseUrl, cmd, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0 || res.output.contains("__ADAM_NOT_FOUND__")) {
        error("File tidak ditemukan di Daytona VM: $clean")
    }
    val parts = res.output.split("__ADAM_SPLIT__\n", limit = 2)
    val totalLines = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
    val content = parts.getOrNull(1) ?: ""
    content to totalLines
}
