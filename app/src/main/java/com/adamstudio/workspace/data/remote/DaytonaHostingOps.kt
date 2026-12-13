package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

internal enum class WorkspaceRuntimeTopology {
    STATIC,
    VITE_SPA,
    FULLSTACK_VITE_EXPRESS,
    MULTI_FOLDER_FULLSTACK,
    NEXTJS,
    ASTRO,
    NODE_API,
    PYTHON_FASTAPI,
}

internal data class DetectedTopologySpec(
    val topology: WorkspaceRuntimeTopology,
    val frontendDir: String = ".",
    val backendDir: String? = null,
    val backendEntry: String? = null,
    val isPolyglotPythonBackend: Boolean = false,
    val hasFrontend: Boolean = true,
    val hasBackend: Boolean = false,
    val summary: String,
)

internal fun detectWorkspaceTopology(files: List<Pair<String, String>>): DetectedTopologySpec {
    val normFiles = files.map { it.first.replace('\\', '/').trimStart('/') to it.second }
    val fileMap = normFiles.toMap()
    val paths = normFiles.map { it.first }

    val rootPkg = fileMap["package.json"].orEmpty()
    val rootReq = fileMap["requirements.txt"].orEmpty()

    val feDir = listOf("frontend", "client", "web").firstOrNull { dir ->
        paths.any { it == "$dir/package.json" || it == "$dir/index.html" }
    }
    val beDir = listOf("backend", "server", "api").firstOrNull { dir ->
        paths.any {
            it == "$dir/package.json" ||
                it == "$dir/requirements.txt" ||
                it == "$dir/main.py" ||
                it == "$dir/app/main.py"
        }
    }

    if (feDir != null && beDir != null) {
        val bePkg = fileMap["$beDir/package.json"].orEmpty()
        val beReq = fileMap["$beDir/requirements.txt"].orEmpty()
        val isPyBe = beReq.isNotBlank() ||
            paths.any { it == "$beDir/main.py" || it == "$beDir/app/main.py" } ||
            (bePkg.isBlank() && paths.any { it.startsWith("$beDir/") && it.endsWith(".py", ignoreCase = true) })
        val beEntry = detectBackendEntry(paths, beDir, bePkg, isPyBe)
        val label = if (isPyBe) "Multi-folder ($feDir Vite + $beDir Python/FastAPI)" else "Multi-folder ($feDir + $beDir Node)"
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK,
            frontendDir = feDir,
            backendDir = beDir,
            backendEntry = beEntry,
            isPolyglotPythonBackend = isPyBe,
            hasFrontend = true,
            hasBackend = true,
            summary = label,
        )
    }

    val isPyRoot = rootPkg.isBlank() && (rootReq.isNotBlank() || paths.any { it.endsWith(".py", ignoreCase = true) })
    if (isPyRoot) {
        val entry = if ("app/main.py" in paths) "app.main:app" else "main:app"
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.PYTHON_FASTAPI,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = entry,
            isPolyglotPythonBackend = true,
            hasFrontend = false,
            hasBackend = true,
            summary = "Python FastAPI ($entry)",
        )
    }

    if (rootPkg.contains("\"next\"")) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.NEXTJS,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = paths.any { it.startsWith("app/api/") || it.startsWith("pages/api/") || it.startsWith("src/app/api/") },
            summary = "Next.js Fullstack",
        )
    }

    if (rootPkg.contains("\"astro\"")) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.ASTRO,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = rootPkg.contains("\"@astrojs/node\""),
            summary = "Astro App",
        )
    }

    val hasNodeServerDep = listOf(
        "\"express\"", "\"fastify\"", "\"hono\"", "\"koa\"", "\"@nestjs/core\"", "\"socket.io\"", "\"ws\"",
    ).any { rootPkg.contains(it) }
    val rootBeEntry = detectBackendEntry(paths, ".", rootPkg, isPython = false)
    val hasServerFiles = rootBeEntry != null || paths.any {
        it.startsWith("server/") || it.startsWith("backend/") || it.startsWith("api/")
    }
    val hasVite = rootPkg.contains("\"vite\"") || rootPkg.contains("vite")

    if (hasVite && (rootPkg.contains("concurrently") || hasNodeServerDep || hasServerFiles)) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = rootBeEntry ?: "server/index.js",
            hasFrontend = true,
            hasBackend = true,
            summary = "Fullstack Vite + Node API",
        )
    }

    if (!hasVite && (hasNodeServerDep || (rootPkg.isNotBlank() && rootBeEntry != null && !rootPkg.contains("\"react\"")))) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.NODE_API,
            frontendDir = ".",
            backendDir = ".",
            backendEntry = rootBeEntry ?: "index.js",
            hasFrontend = false,
            hasBackend = true,
            summary = "Node.js Backend API",
        )
    }

    val isServePkg = rootPkg.contains("\"npx -y serve") || rootPkg.contains("\"npx serve")
    if (!isServePkg && hasVite) {
        return DetectedTopologySpec(
            topology = WorkspaceRuntimeTopology.VITE_SPA,
            frontendDir = ".",
            hasFrontend = true,
            hasBackend = false,
            summary = "Vite React/SPA",
        )
    }

    return DetectedTopologySpec(
        topology = WorkspaceRuntimeTopology.STATIC,
        frontendDir = ".",
        hasFrontend = true,
        hasBackend = false,
        summary = "Static Web",
    )
}

internal fun detectBackendEntry(
    paths: List<String>,
    dir: String,
    pkgContent: String,
    isPython: Boolean,
): String? {
    val prefix = if (dir == ".") "" else "$dir/"
    if (isPython) {
        return when {
            "${prefix}app/main.py" in paths -> "app.main:app"
            "${prefix}main.py" in paths -> "main:app"
            "${prefix}server.py" in paths -> "server:app"
            else -> "main:app"
        }
    }
    val candidates = listOf(
        "server/index.ts", "server/index.mts", "server/index.js", "server/index.mjs",
        "server/app.ts", "server/app.js", "server/server.ts", "server/server.js",
        "src/server.ts", "src/server.js", "src/index.ts", "src/index.js",
        "server.ts", "server.mjs", "server.js", "app.ts", "app.js", "index.ts", "index.js",
    )
    for (c in candidates) {
        val full = "$prefix$c"
        if (full in paths) return c
    }
    if (dir != "." && pkgContent.isNotBlank()) {
        val mainMatch = Regex(""""main"\s*:\s*"([^"]+)"""").find(pkgContent)?.groupValues?.getOrNull(1)
        if (!mainMatch.isNullOrBlank()) return mainMatch
    }
    return null
}

internal const val VM_PATH_BOOTSTRAP =
    "export PATH=\"/usr/local/bin:\${HOME}/.local/bin:\${PATH}\"; " +
        "if ! command -v node >/dev/null 2>&1 && [ -s \"\${HOME}/.nvm/nvm.sh\" ]; then . \"\${HOME}/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"

internal suspend fun DaytonaClient.installDependenciesForTopology(
    sandboxId: String,
    toolboxBaseUrl: String,
    spec: DetectedTopologySpec,
    files: List<Pair<String, String>>,
    apiKey: String,
    apiUrl: String?,
): Pair<Boolean, String> {
    var tb = toolboxBaseUrl
    val logs = StringBuilder()
    val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()

    suspend fun installNodeDir(relDir: String, label: String): Boolean {
        val dirPath = if (relDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$relDir"
        val cmd = """
$VM_PATH_BOOTSTRAP
cd "$dirPath" || exit 1
if [ -f package.json ]; then
  NEW_HASH="${'$'}(sha256sum package.json 2>/dev/null | awk '{print ${'$'}1}')"
  OLD_HASH="${'$'}(cat .adam-pkg-hash 2>/dev/null || echo '')"
  if [ ! -d node_modules ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    (npm install --no-audit --no-fund --prefer-offline 2>&1 || npm install --no-audit --no-fund --legacy-peer-deps 2>&1) || exit 1
    printf '%s' "${'$'}NEW_HASH" > .adam-pkg-hash
  else
    echo "[$label] node_modules cache up-to-date."
  fi
fi
""".trimIndent()
        val res = execCommand(sandboxId, tb, cmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
        tb = res.toolboxBaseUrl
        if (res.output.isNotBlank()) logs.appendLine(res.output)
        return res.exitCode == 0
    }

    suspend fun installPythonDir(relDir: String, label: String): Boolean {
        val dirPath = if (relDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$relDir"
        val cmd = """
$VM_PATH_BOOTSTRAP
cd "$dirPath" || exit 1
if [ -f requirements.txt ]; then
  NEW_HASH="${'$'}(sha256sum requirements.txt 2>/dev/null | awk '{print ${'$'}1}')"
  OLD_HASH="${'$'}(cat .adam-req-hash 2>/dev/null || echo '')"
  if [ ! -d .venv ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    if command -v python3 >/dev/null 2>&1; then
      (python3 -m venv .venv && .venv/bin/pip install --no-cache-dir -r requirements.txt 2>&1) || pip3 install --no-cache-dir -r requirements.txt 2>&1 || exit 1
      printf '%s' "${'$'}NEW_HASH" > .adam-req-hash
    else
      echo "[$label] python3 tidak ditemukan di Daytona VM" && exit 1
    fi
  else
    echo "[$label] Python .venv cache up-to-date."
  fi
fi
""".trimIndent()
        val res = execCommand(sandboxId, tb, cmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
        tb = res.toolboxBaseUrl
        if (res.output.isNotBlank()) logs.appendLine(res.output)
        return res.exitCode == 0
    }

    when (spec.topology) {
        WorkspaceRuntimeTopology.STATIC -> Unit
        WorkspaceRuntimeTopology.PYTHON_FASTAPI -> {
            if ("requirements.txt" in normPaths && !installPythonDir(".", "python")) {
                return false to logs.toString()
            }
        }
        WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK -> {
            if ("package.json" in normPaths && !installNodeDir(".", "root")) {
                return false to logs.toString()
            }
            if ("${spec.frontendDir}/package.json" in normPaths && !installNodeDir(spec.frontendDir, spec.frontendDir)) {
                return false to logs.toString()
            }
            val beDir = spec.backendDir
            if (beDir != null) {
                if (spec.isPolyglotPythonBackend) {
                    if ("$beDir/requirements.txt" in normPaths && !installPythonDir(beDir, beDir)) {
                        return false to logs.toString()
                    }
                } else if ("$beDir/package.json" in normPaths && !installNodeDir(beDir, beDir)) {
                    return false to logs.toString()
                }
            }
        }
        else -> {
            if ("package.json" in normPaths && !installNodeDir(".", "root")) {
                return false to logs.toString()
            }
        }
    }
    return true to logs.toString()
}

private fun buildProxyServerMjs(): String = """
import http from 'node:http';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';

const port = Number(process.env.HOST_PORT || process.env.PORT || 5173);
const apiPort = process.env.API_PORT ? Number(process.env.API_PORT) : null;
const distDir = path.resolve(process.env.DIST_DIR || 'dist');

const mimeTypes = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
};

function isApiPath(urlPath) {
  if (!apiPort) return false;
  const p = (urlPath || '/').split('?')[0];
  return p === '/api' || p.startsWith('/api/') ||
    p === '/ws' || p.startsWith('/ws/') ||
    p.startsWith('/socket.io') ||
    p.startsWith('/auth/') ||
    p === '/graphql' || p.startsWith('/graphql/') ||
    p === '/health';
}

function proxyHttp(req, res) {
  const proxyReq = http.request({
    hostname: '127.0.0.1',
    port: apiPort,
    path: req.url,
    method: req.method,
    headers: { ...req.headers, host: `127.0.0.1:${'$'}{apiPort}` },
  }, (proxyRes) => {
    res.writeHead(proxyRes.statusCode || 502, proxyRes.headers);
    proxyRes.pipe(res, { end: true });
  });
  proxyReq.on('error', (err) => {
    if (!res.headersSent) {
      res.writeHead(502, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'Backend upstream unavailable', detail: err.message }));
    }
  });
  req.pipe(proxyReq, { end: true });
}

function serveStatic(req, res) {
  const urlPath = decodeURIComponent((req.url || '/').split('?')[0]);
  const cleanRel = urlPath.replace(/^\/+/, '');
  let target = path.resolve(distDir, cleanRel || 'index.html');
  if (!target.startsWith(distDir)) {
    res.writeHead(403);
    res.end('Forbidden');
    return;
  }
  if (fs.existsSync(target) && fs.statSync(target).isDirectory()) {
    target = path.join(target, 'index.html');
  }
  if (!fs.existsSync(target) || !fs.statSync(target).isFile()) {
    const ext = path.extname(urlPath);
    if (!ext || ext === '.html') {
      const fallback = path.join(distDir, 'index.html');
      if (fs.existsSync(fallback)) {
        target = fallback;
      }
    }
  }
  if (!fs.existsSync(target) || !fs.statSync(target).isFile()) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not Found');
    return;
  }
  const ext = path.extname(target).toLowerCase();
  const ctype = mimeTypes[ext] || 'application/octet-stream';
  const cacheCtl = ext === '.html' ? 'no-cache, no-store, must-revalidate' : 'public, max-age=31536000, immutable';
  res.writeHead(200, { 'Content-Type': ctype, 'Cache-Control': cacheCtl });
  fs.createReadStream(target).pipe(res);
}

const server = http.createServer((req, res) => {
  if (isApiPath(req.url)) return proxyHttp(req, res);
  if (apiPort && !fs.existsSync(path.join(distDir, 'index.html'))) return proxyHttp(req, res);
  return serveStatic(req, res);
});

server.on('upgrade', (req, socket, head) => {
  if (!apiPort) {
    socket.destroy();
    return;
  }
  const upstream = net.connect(apiPort, '127.0.0.1', () => {
    const hdrLines = [`${'$'}{req.method} ${'$'}{req.url} HTTP/${'$'}{req.httpVersion}`];
    for (const [k, v] of Object.entries(req.headers)) {
      if (v !== undefined) hdrLines.push(`${'$'}{k}: ${'$'}{Array.isArray(v) ? v.join(', ') : v}`);
    }
    upstream.write(hdrLines.join('\r\n') + '\r\n\r\n');
    if (head && head.length) upstream.write(head);
    upstream.pipe(socket);
    socket.pipe(upstream);
  });
  upstream.on('error', () => socket.destroy());
  socket.on('error', () => upstream.destroy());
});

server.listen(port, '0.0.0.0', () => {
  console.log(`Adam Production Host listening on 0.0.0.0:${'$'}{port}` + (apiPort ? ` (API proxy -> 127.0.0.1:${'$'}{apiPort})` : ''));
});
""".trimIndent()

internal suspend fun DaytonaClient.getSignedPreviewUrlImpl(
    sandboxId: String,
    port: Int = 5173,
    expiresInSeconds: Int = 3600,
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<String, String?>> = suspendRunCatching {
    val base = normalizeBaseUrl(apiUrl)
    val encId = URLEncoder.encode(sandboxId, "UTF-8")
    val safeExp = expiresInSeconds.coerceIn(60, 86_400)
    val body = JSONObject().put("expiresInSeconds", safeExp).toString()
    val candidates = listOf(
        "$base/sandbox/$encId/ports/$port/signed-preview-url" to body,
        "$base/sandbox/$encId/ports/$port/signed-preview-url?expiresInSeconds=$safeExp" to "{}",
    )
    for ((url, payload) in candidates) {
        val (code, raw) = daytonaRequest(url, apiKey, method = "POST", bodyJson = payload)
        if (code in 200..299) {
            val obj = JSONObject(raw)
            val signedUrl = obj.optString("url").ifBlank { obj.optString("previewUrl") }
            val token = obj.optString("token").ifBlank { obj.optString("accessToken") }.ifBlank { null }
            if (signedUrl.isNotBlank()) return@suspendRunCatching signedUrl to token
        } else if (code != 404 && code != 405 && code != 400 && code != 422) {
            error(extractErrorMessage(raw, code))
        }
    }
    // Fallback for self-hosted Daytona deployments without signed-preview-url endpoint
    getPreviewUrlImpl(sandboxId, port, apiKey, apiUrl)
}

internal suspend fun DaytonaClient.deployProductionHostImpl(
    sandboxId: String?,
    projectId: String = "",
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    port: Int = 5173,
    apiPort: Int? = null,
    alwaysOn: Boolean = true,
    makePublic: Boolean = true,
    startTunnel: Boolean = false,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaHostingStatus {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        if (alwaysOn) {
            setAutoStopInterval(sbId, 0, apiKey, apiUrl)
        }
        setSandboxPublic(sbId, makePublic, apiKey, apiUrl)

        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            tb = syncFiles(sbId, tb, files, deletedPaths, allowEmpty = deletedPaths.isNotEmpty(), projectId = projectId, apiKey = apiKey, apiUrl = apiUrl)
        }

        val spec = detectWorkspaceTopology(files)
        val effectiveApiPort = apiPort ?: if (port == 3001) 3002 else 3001
        val (instOk, installLog) = installDependenciesForTopology(sbId, tb, spec, files, apiKey, apiUrl)
        if (!instOk) {
            return@suspendRunCatching DaytonaHostingStatus(
                ok = false,
                sandboxId = sbId,
                mode = "production",
                port = port,
                stackSummary = spec.summary,
                alwaysOnEnabled = alwaysOn,
                isPublic = makePublic,
                message = "Install dependencies gagal saat menyiapkan Production Host.",
                output = installLog,
            )
        }

        val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
        val fePkg = files.firstOrNull {
            it.first.replace('\\', '/').trimStart('/') == (if (spec.frontendDir == ".") "package.json" else "${spec.frontendDir}/package.json")
        }?.second.orEmpty()
        val rootPkg = files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == "package.json" }?.second.orEmpty()

        val buildOutput = StringBuilder()
        if (spec.topology in setOf(
                WorkspaceRuntimeTopology.VITE_SPA,
                WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
                WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK,
                WorkspaceRuntimeTopology.NEXTJS,
                WorkspaceRuntimeTopology.ASTRO,
            )
        ) {
            val fePath = if (spec.frontendDir == ".") "\$HOME/adam-app" else "\$HOME/adam-app/${spec.frontendDir}"
            val buildSnippet = when {
                spec.topology == WorkspaceRuntimeTopology.NEXTJS ->
                    "if [ -f next.config.ts ] || [ -f next.config.mjs ] || [ -f next.config.js ]; then npx next build 2>&1; else npm run build 2>&1; fi"
                spec.topology == WorkspaceRuntimeTopology.ASTRO ->
                    "npx astro build 2>&1"
                fePkg.contains("\"build\"") ->
                    "npm run build 2>&1"
                else ->
                    "if [ -x ./node_modules/.bin/vite ]; then ./node_modules/.bin/vite build 2>&1; else npx vite build 2>&1; fi"
            }
            val buildCmd = """
$VM_PATH_BOOTSTRAP
cd "$fePath" || exit 1
$buildSnippet
""".trimIndent()
            val buildRes = execCommand(sbId, tb, buildCmd, timeoutSec = 240, apiKey = apiKey, apiUrl = apiUrl)
            tb = buildRes.toolboxBaseUrl
            buildOutput.appendLine(buildRes.output)
            if (buildRes.exitCode != 0) {
                return@suspendRunCatching DaytonaHostingStatus(
                    ok = false,
                    sandboxId = sbId,
                    mode = "production",
                    port = port,
                    stackSummary = spec.summary,
                    alwaysOnEnabled = alwaysOn,
                    isPublic = makePublic,
                    message = "Production build gagal. Perbaiki error build sebelum hosting.",
                    output = listOf(installLog, buildRes.output).filter { it.isNotBlank() }.joinToString("\n"),
                )
            }
        }

        val hostDir = "\$HOME/adam-app/.adam-host"
        val distDirRel = if (spec.topology == WorkspaceRuntimeTopology.STATIC) "." else if (spec.frontendDir == ".") "dist" else "${spec.frontendDir}/dist"
        val backendRunLine = buildBackendLaunchLine(spec, normPaths, effectiveApiPort)
        val serviceScript = buildProductionServiceScript(spec, port, effectiveApiPort, distDirRel, backendRunLine, rootPkg)
        val supervisorScript = """
#!/usr/bin/env bash
HOST_DIR="${'$'}HOME/adam-app/.adam-host"
mkdir -p "${'$'}HOST_DIR"
echo "${'$'}${'$'}" > "${'$'}HOST_DIR/supervisor.pid"
rm -f "${'$'}HOST_DIR/stop.flag"
[ -f "${'$'}HOST_DIR/restarts.count" ] || echo "0" > "${'$'}HOST_DIR/restarts.count"
while [ ! -f "${'$'}HOST_DIR/stop.flag" ]; do
  echo "[adam-host ${'$'}(date -u +%H:%M:%S)] Starting supervised service (${spec.summary}) on :$port"
  bash "${'$'}HOST_DIR/run-service.sh" &
  CHILD_PID=${'$'}!
  echo "${'$'}CHILD_PID" > "${'$'}HOST_DIR/app.pid"
  echo "${'$'}CHILD_PID" > /tmp/adam-dev.pid
  wait "${'$'}CHILD_PID"
  EC=${'$'}?
  if [ -f "${'$'}HOST_DIR/stop.flag" ]; then
    break
  fi
  CNT="${'$'}(cat "${'$'}HOST_DIR/restarts.count" 2>/dev/null || echo 0)"
  CNT=${'$'}((CNT + 1))
  echo "${'$'}CNT" > "${'$'}HOST_DIR/restarts.count"
  echo "[adam-host ${'$'}(date -u +%H:%M:%S)] Service exited (code=${'$'}EC). Auto-restarting (#${'$'}CNT)..."
  sleep 2
done
""".trimIndent()

        val startHostScript = """
#!/usr/bin/env bash
$VM_PATH_BOOTSTRAP
HOST_DIR="${'$'}HOME/adam-app/.adam-host"
mkdir -p "${'$'}HOST_DIR"
touch "${'$'}HOST_DIR/stop.flag"
for pf in "${'$'}HOST_DIR/supervisor.pid" "${'$'}HOST_DIR/app.pid" /tmp/adam-dev.pid; do
  if [ -f "${'$'}pf" ]; then
    OP="${'$'}(cat "${'$'}pf" 2>/dev/null || true)"
    if [ -n "${'$'}OP" ]; then
      pkill -TERM -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -TERM -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
      sleep 0.2
      pkill -KILL -P "${'$'}OP" >/dev/null 2>&1 || true
      kill -KILL -"${'$'}OP" "${'$'}OP" >/dev/null 2>&1 || true
    fi
    rm -f "${'$'}pf"
  fi
done
if command -v fuser >/dev/null 2>&1; then
  fuser -k $port/tcp >/dev/null 2>&1 || true
  ${if (spec.hasBackend && spec.hasFrontend) "fuser -k $effectiveApiPort/tcp >/dev/null 2>&1 || true" else ""}
elif command -v lsof >/dev/null 2>&1; then
  lsof -ti tcp:$port | xargs -r kill -9 >/dev/null 2>&1 || true
  ${if (spec.hasBackend && spec.hasFrontend) "lsof -ti tcp:$effectiveApiPort | xargs -r kill -9 >/dev/null 2>&1 || true" else ""}
fi
rm -f "${'$'}HOST_DIR/stop.flag" "${'$'}HOST_DIR/host.log" /tmp/adam-dev.log
echo "0" > "${'$'}HOST_DIR/restarts.count"
echo "production" > "${'$'}HOST_DIR/mode"
echo "$port" > "${'$'}HOST_DIR/port"
touch "${'$'}HOST_DIR/host.log"
ln -sf "${'$'}HOST_DIR/host.log" /tmp/adam-dev.log
if command -v setsid >/dev/null 2>&1; then
  setsid nohup bash "${'$'}HOST_DIR/supervisor.sh" >> "${'$'}HOST_DIR/host.log" 2>&1 < /dev/null &
else
  nohup bash "${'$'}HOST_DIR/supervisor.sh" >> "${'$'}HOST_DIR/host.log" 2>&1 < /dev/null &
fi
""".trimIndent()

        val probeExpr = buildLocalHttpProbe(port)
        val deployHostCmd = """
$VM_PATH_BOOTSTRAP
mkdir -p "$hostDir"
printf '%s' '${toB64(buildProxyServerMjs())}' | base64 -d > "$hostDir/proxy.mjs"
printf '%s' '${toB64(serviceScript)}' | base64 -d > "$hostDir/run-service.sh"
printf '%s' '${toB64(supervisorScript)}' | base64 -d > "$hostDir/supervisor.sh"
printf '%s' '${toB64(startHostScript)}' | base64 -d > "$hostDir/start-host.sh"
chmod +x "$hostDir/run-service.sh" "$hostDir/supervisor.sh" "$hostDir/start-host.sh"
bash "$hostDir/start-host.sh"
for i in ${'$'}(seq 1 80); do
  if ($probeExpr) >/dev/null 2>&1; then
    SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
    PORTS="${'$'}(ss -tln 2>/dev/null | awk 'NR>1 {print ${'$'}4}' | sed -E 's/.*:([0-9]+)$/\1/' | sort -nu | tr '\n' ',')"
    echo "__ADAM_HOST_READY__=1"
    echo "__ADAM_SUP_PID__=${'$'}SUP_PID"
    echo "__ADAM_PORTS__=${'$'}PORTS"
    tail -n 15 "$hostDir/host.log" 2>/dev/null || true
    exit 0
  fi
  sleep 0.4
done
echo "Timeout menunggu Production Host di :$port:"
tail -n 35 "$hostDir/host.log" 2>/dev/null || true
exit 1
""".trimIndent()

        val hostRes = execCommand(sbId, tb, deployHostCmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
        tb = hostRes.toolboxBaseUrl
        if (hostRes.exitCode != 0 || !hostRes.output.contains("__ADAM_HOST_READY__=1")) {
            return@suspendRunCatching DaytonaHostingStatus(
                ok = false,
                sandboxId = sbId,
                mode = "production",
                port = port,
                apiPort = if (spec.hasBackend && spec.hasFrontend) effectiveApiPort else null,
                stackSummary = spec.summary,
                alwaysOnEnabled = alwaysOn,
                isPublic = makePublic,
                message = "Production Host gagal start di port $port.",
                output = listOf(installLog, buildOutput.toString(), hostRes.output).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }

        val supPid = hostRes.output.lineSequence()
            .firstOrNull { it.startsWith("__ADAM_SUP_PID__=") }
            ?.removePrefix("__ADAM_SUP_PID__=")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val listeningPorts = hostRes.output.lineSequence()
            .firstOrNull { it.startsWith("__ADAM_PORTS__=") }
            ?.removePrefix("__ADAM_PORTS__=")
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.filter { it in 1024..65535 }
            ?.distinct()
            ?.sorted()
            ?: listOf(port)

        val (previewUrl, previewToken) = getPreviewUrl(sbId, port, apiKey, apiUrl)
        val tunnelUrl = if (startTunnel) {
            startQuickTunnelImpl(sbId, port, apiKey, apiUrl).getOrNull()
        } else {
            null
        }

        DaytonaHostingStatus(
            ok = true,
            sandboxId = sbId,
            mode = "production",
            port = port,
            apiPort = if (spec.hasBackend && spec.hasFrontend) effectiveApiPort else null,
            hostingUrl = previewUrl,
            previewToken = previewToken,
            tunnelUrl = tunnelUrl,
            supervisorAlive = true,
            pid = supPid,
            restartCount = 0,
            stackSummary = spec.summary,
            listeningPorts = listeningPorts,
            autoStartOnBoot = true,
            alwaysOnEnabled = alwaysOn,
            isPublic = makePublic,
            message = "Production Host aktif (${spec.summary}) di :$port",
            output = listOf(installLog, buildOutput.toString(), hostRes.output).filter { it.isNotBlank() }.joinToString("\n"),
        )
    }.getOrElse { e ->
        DaytonaHostingStatus(
            ok = false,
            sandboxId = ensuredSbId,
            mode = "production",
            port = port,
            alwaysOnEnabled = alwaysOn,
            isPublic = makePublic,
            message = e.message ?: "Gagal menjalankan Production Host di Daytona.",
        )
    }
}

private fun buildBackendLaunchLine(
    spec: DetectedTopologySpec,
    normPaths: Set<String>,
    apiPort: Int,
): String? {
    if (!spec.hasBackend) return null
    val beDir = spec.backendDir ?: "."
    val cdPart = if (beDir == ".") "cd \"\$HOME/adam-app\"" else "cd \"\$HOME/adam-app/$beDir\""
    if (spec.isPolyglotPythonBackend) {
        val pyMod = spec.backendEntry ?: "main:app"
        return "$cdPart && if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $pyMod --host 127.0.0.1 --port $apiPort; " +
            "else exec python3 -m uvicorn $pyMod --host 127.0.0.1 --port $apiPort; fi"
    }
    val entry = spec.backendEntry ?: "server/index.js"
    val isTs = entry.endsWith(".ts", ignoreCase = true) || entry.endsWith(".mts", ignoreCase = true)
    val prefix = if (beDir == ".") "" else "$beDir/"
    val hasPkgStart = "${prefix}package.json" in normPaths
    return when {
        isTs ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec npx tsx $entry"
        entry in listOf("server/index.js", "server/app.js", "server.js", "server.mjs", "index.js") ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec node $entry"
        hasPkgStart ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec npm run start"
        else ->
            "$cdPart && PORT=$apiPort API_PORT=$apiPort NODE_ENV=production exec node $entry"
    }
}

private fun buildProductionServiceScript(
    spec: DetectedTopologySpec,
    port: Int,
    apiPort: Int,
    distDirRel: String,
    backendRunLine: String?,
    rootPkg: String,
): String {
    val body = when (spec.topology) {
        WorkspaceRuntimeTopology.NEXTJS ->
            "cd \"\$HOME/adam-app\" && PORT=$port HOST=0.0.0.0 NODE_ENV=production exec npx next start -H 0.0.0.0 -p $port"
        WorkspaceRuntimeTopology.ASTRO -> """
cd "${'$'}HOME/adam-app"
if [ -f ./dist/server/entry.mjs ]; then
  PORT=$port HOST=0.0.0.0 NODE_ENV=production exec node ./dist/server/entry.mjs
else
  HOST_PORT=$port DIST_DIR="${'$'}HOME/adam-app/dist" exec node "${'$'}HOME/adam-app/.adam-host/proxy.mjs"
fi
""".trimIndent()
        WorkspaceRuntimeTopology.PYTHON_FASTAPI -> {
            val pyMod = spec.backendEntry ?: "main:app"
            "cd \"\$HOME/adam-app\" && if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $pyMod --host 0.0.0.0 --port $port; " +
                "else exec python3 -m uvicorn $pyMod --host 0.0.0.0 --port $port; fi"
        }
        WorkspaceRuntimeTopology.NODE_API -> {
            val beCmd = if (rootPkg.contains("\"start\"")) {
                "PORT=$port HOST=0.0.0.0 NODE_ENV=production exec npm run start"
            } else {
                backendRunLine?.replace("127.0.0.1", "0.0.0.0")?.replace("--port $apiPort", "--port $port")
                    ?.replace("PORT=$apiPort", "PORT=$port")
                    ?: "PORT=$port HOST=0.0.0.0 NODE_ENV=production exec npm run dev"
            }
            "cd \"\$HOME/adam-app\" && $beCmd"
        }
        WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
        WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK -> """
(${backendRunLine ?: "sleep infinity"}) &
BE_PID=${'$'}!
HOST_PORT=$port API_PORT=$apiPort DIST_DIR="${'$'}HOME/adam-app/$distDirRel" node "${'$'}HOME/adam-app/.adam-host/proxy.mjs" &
FE_PID=${'$'}!
trap 'kill ${'$'}BE_PID ${'$'}FE_PID >/dev/null 2>&1 || true; exit 0' TERM INT
wait -n "${'$'}BE_PID" "${'$'}FE_PID"
EC=${'$'}?
kill "${'$'}BE_PID" "${'$'}FE_PID" >/dev/null 2>&1 || true
exit ${'$'}EC
""".trimIndent()
        WorkspaceRuntimeTopology.VITE_SPA,
        WorkspaceRuntimeTopology.STATIC ->
            "cd \"\$HOME/adam-app\" && HOST_PORT=$port DIST_DIR=\"\$HOME/adam-app/$distDirRel\" exec node \"\$HOME/adam-app/.adam-host/proxy.mjs\""
    }

    return """
#!/usr/bin/env bash
$VM_PATH_BOOTSTRAP
set -a
[ -f "${'$'}HOME/adam-app/.env" ] && . "${'$'}HOME/adam-app/.env"
set +a
$body
""".trimIndent()
}

internal fun buildLocalHttpProbe(port: Int): String =
    "if command -v curl >/dev/null 2>&1; then " +
        "ST=\"\$(curl -sS -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:$port 2>/dev/null || echo 000)\"; " +
        "[ \"\$ST\" != \"000\" ] && [ \"\$ST\" -lt 500 ]; " +
        "elif command -v wget >/dev/null 2>&1; then wget -qO- http://127.0.0.1:$port >/dev/null 2>&1; " +
        "elif command -v node >/dev/null 2>&1; then node -e \"fetch('http://127.0.0.1:$port').then(r=>process.exit(r.ok||r.status<500?0:1)).catch(()=>process.exit(1))\"; " +
        "else python3 -c \"import urllib.request; urllib.request.urlopen('http://127.0.0.1:$port')\"; fi"

internal suspend fun DaytonaClient.restartHostingServiceImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaHostingStatus = suspendRunCatching {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val probeExpr = buildLocalHttpProbe(port)
    val cmd = """
$VM_PATH_BOOTSTRAP
if [ ! -x "$hostDir/start-host.sh" ]; then
  echo "__NO_HOST_CONFIG__"
  exit 2
fi
bash "$hostDir/start-host.sh"
for i in ${'$'}(seq 1 60); do
  if ($probeExpr) >/dev/null 2>&1; then
    SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
    echo "__ADAM_HOST_READY__=1"
    echo "__ADAM_SUP_PID__=${'$'}SUP_PID"
    exit 0
  fi
  sleep 0.4
done
echo "Timeout restart service di :$port"
tail -n 25 "$hostDir/host.log" 2>/dev/null || true
exit 1
""".trimIndent()
    val res = execCommand(sandboxId, null, cmd, timeoutSec = 60, apiKey = apiKey, apiUrl = apiUrl)
    if (res.output.contains("__NO_HOST_CONFIG__")) {
        return@suspendRunCatching DaytonaHostingStatus(
            ok = false,
            sandboxId = sandboxId,
            port = port,
            message = "Belum ada konfigurasi Production Host di VM. Jalankan Host Production dulu.",
        )
    }
    if (res.exitCode != 0 || !res.output.contains("__ADAM_HOST_READY__=1")) {
        return@suspendRunCatching DaytonaHostingStatus(
            ok = false,
            sandboxId = sandboxId,
            port = port,
            message = "Restart service hosting gagal di port $port.",
            output = res.output,
        )
    }
    val supPid = res.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_SUP_PID__=") }
        ?.removePrefix("__ADAM_SUP_PID__=")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val (url, token) = getPreviewUrl(sandboxId, port, apiKey, apiUrl)
    DaytonaHostingStatus(
        ok = true,
        sandboxId = sandboxId,
        mode = "production",
        port = port,
        hostingUrl = url,
        previewToken = token,
        supervisorAlive = true,
        pid = supPid,
        message = "Production Host berhasil di-restart di :$port",
        output = res.output,
    )
}.getOrElse { e ->
    DaytonaHostingStatus(ok = false, sandboxId = sandboxId, port = port, message = e.message ?: "Gagal restart hosting service")
}

internal suspend fun DaytonaClient.startQuickTunnelImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Result<String> = suspendRunCatching {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val cmd = """
$VM_PATH_BOOTSTRAP
mkdir -p "${'$'}HOME/.local/bin" "$hostDir"
if ! command -v cloudflared >/dev/null 2>&1; then
  ARCH="${'$'}(uname -m 2>/dev/null || echo x86_64)"
  case "${'$'}ARCH" in
    aarch64|arm64) CF_BIN="cloudflared-linux-arm64" ;;
    *) CF_BIN="cloudflared-linux-amd64" ;;
  esac
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "https://github.com/cloudflare/cloudflared/releases/latest/download/${'$'}CF_BIN" -o "${'$'}HOME/.local/bin/cloudflared" && chmod +x "${'$'}HOME/.local/bin/cloudflared"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "${'$'}HOME/.local/bin/cloudflared" "https://github.com/cloudflare/cloudflared/releases/latest/download/${'$'}CF_BIN" && chmod +x "${'$'}HOME/.local/bin/cloudflared"
  else
    echo "curl/wget tidak tersedia untuk mengunduh cloudflared" && exit 1
  fi
fi
if [ -f /tmp/adam-tunnel.pid ]; then
  TP="${'$'}(cat /tmp/adam-tunnel.pid 2>/dev/null || true)"
  [ -n "${'$'}TP" ] && kill "${'$'}TP" >/dev/null 2>&1 || true
  rm -f /tmp/adam-tunnel.pid
fi
rm -f /tmp/adam-tunnel.log "$hostDir/tunnel.url"
if command -v setsid >/dev/null 2>&1; then
  setsid nohup cloudflared tunnel --no-autoupdate --url "http://127.0.0.1:$port" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
else
  nohup cloudflared tunnel --no-autoupdate --url "http://127.0.0.1:$port" > /tmp/adam-tunnel.log 2>&1 < /dev/null &
fi
echo "${'$'}!" > /tmp/adam-tunnel.pid
for i in ${'$'}(seq 1 50); do
  URL="${'$'}(grep -oE 'https://[a-zA-Z0-9-]+\.trycloudflare\.com' /tmp/adam-tunnel.log 2>/dev/null | head -n 1 || true)"
  if [ -n "${'$'}URL" ]; then
    printf '%s' "${'$'}URL" > "$hostDir/tunnel.url"
    echo "__ADAM_TUNNEL_URL__=${'$'}URL"
    exit 0
  fi
  sleep 0.5
done
tail -n 25 /tmp/adam-tunnel.log 2>/dev/null || true
exit 1
""".trimIndent()
    val res = execCommand(sandboxId, null, cmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
    val url = res.output.lineSequence()
        .firstOrNull { it.startsWith("__ADAM_TUNNEL_URL__=") }
        ?.removePrefix("__ADAM_TUNNEL_URL__=")
        ?.trim()
    if (res.exitCode != 0 || url.isNullOrBlank()) {
        error("Gagal membuka Cloudflare Quick Tunnel: ${res.output.takeLast(300)}")
    }
    url
}

internal suspend fun DaytonaClient.resumeHostingOnBootIfConfiguredImpl(
    sandboxId: String,
    port: Int = 5173,
    apiKey: String,
    apiUrl: String? = null,
): Boolean {
    val hostDir = "\$HOME/adam-app/.adam-host"
    val probeExpr = buildLocalHttpProbe(port)
    val checkCmd = """
$VM_PATH_BOOTSTRAP
if [ ! -x "$hostDir/start-host.sh" ]; then
  echo "__NO_RESUME__"
  exit 0
fi
MODE="${'$'}(cat "$hostDir/mode" 2>/dev/null || echo 'production')"
if [ "${'$'}MODE" != "production" ]; then
  echo "__NO_RESUME__"
  exit 0
fi
SUP_PID="${'$'}(cat "$hostDir/supervisor.pid" 2>/dev/null || echo '')"
if [ -n "${'$'}SUP_PID" ] && kill -0 "${'$'}SUP_PID" 2>/dev/null && ($probeExpr) >/dev/null 2>&1; then
  echo "__ALREADY_RUNNING__"
  exit 0
fi
TARGET_PORT="${'$'}(cat "$hostDir/port" 2>/dev/null || echo '$port')"
bash "$hostDir/start-host.sh"
for i in ${'$'}(seq 1 50); do
  if ($probeExpr) >/dev/null 2>&1; then
    echo "__RESUMED__"
    exit 0
  fi
  sleep 0.4
done
exit 1
""".trimIndent()
    val res = runCatching { execCommand(sandboxId, null, checkCmd, timeoutSec = 50, apiKey = apiKey, apiUrl = apiUrl) }.getOrNull()
        ?: return false
    return res.output.contains("__RESUMED__") || res.output.contains("__ALREADY_RUNNING__")
}
