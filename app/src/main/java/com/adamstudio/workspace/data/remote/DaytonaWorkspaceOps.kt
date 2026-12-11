package com.adamstudio.workspace.data.remote

import java.util.Base64
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext

private val skipSyncPrefixes = listOf(".adam-")
private val skipSyncExact = setOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb", ".DS_Store")
private val binaryExtensions = setOf(
    "png", "jpg", "jpeg", "webp", "gif", "ico", "bmp", "tiff",
    "woff", "woff2", "ttf", "otf", "eot",
    "pdf", "zip", "gz", "tar", "7z", "rar",
    "mp3", "mp4", "wav", "ogg", "webm", "wasm", "exe", "bin",
)
private val prioritySyncRegex = Regex(
    """^(package\.json|tsconfig.*\.json|vite\.config\..*|next\.config\..*|tailwind\.config\..*|postcss\.config\..*|index\.html|src/|app/|pages/|components/|lib/|hooks/|api/|server/)""",
    RegexOption.IGNORE_CASE,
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
    forceFull: Boolean = false,
    apiKey: String,
    apiUrl: String? = null,
): String {
    val explicitDeleted = deletedPaths.map { it.replace('\\', '/').trimStart('/') }.filter { it.isNotBlank() && !it.contains("..") }
    if (files.isEmpty() && explicitDeleted.isEmpty() && !allowEmpty) {
        throw IllegalStateException("Tidak ada file untuk disinkronkan ke Daytona.")
    }

    val (deltaFiles, delClean, nextHashes) = computeDeltaSyncPlan(
        sandboxId = sandboxId,
        projectId = projectId,
        files = files,
        deletedPaths = explicitDeleted,
        forceFull = forceFull,
    )
    if (deltaFiles.isEmpty() && delClean.isEmpty()) {
        syncedFileHashes[sandboxId] = projectId to nextHashes
        return toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    }

    val needPrep = forceFull || syncedFileHashes[sandboxId]?.first != projectId
    val cmds = mutableListOf<String>()
    if (needPrep) {
        val prepCmd = if (projectId.isNotBlank()) {
            val pidB64 = toB64(projectId)
            listOf(
                "mkdir -p \"$appDir\"",
                "NEW_PID=\"\$(printf '%s' '$pidB64' | base64 -d)\"",
                "OLD_PID=\"\$(cat \"$appDir/.adam-project-id\" 2>/dev/null || echo '')\"",
                "if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$NEW_PID\" ]; then find \"$appDir\" -mindepth 1 -maxdepth 1 ! -name 'node_modules' -exec rm -rf {} +; fi",
                "printf '%s' \"\$NEW_PID\" > \"$appDir/.adam-project-id\"",
            ).joinToString(" && ")
        } else {
            "mkdir -p \"$appDir\""
        }
        cmds.add(prepCmd)
    } else {
        cmds.add("mkdir -p \"$appDir\"")
    }

    delClean.forEach { cmds.add("rm -f \"$appDir/\"${shellQuote(it)}") }
    for ((cleanPath, content) in deltaFiles) {
        val ext = cleanPath.substringAfterLast('.', "").lowercase()
        val b64 = if (ext in setOf("png", "jpg", "jpeg", "webp", "gif") &&
            content.startsWith("data:image/", ignoreCase = true) &&
            content.contains(";base64,", ignoreCase = true)
        ) {
            content.substringAfter(";base64,", "").replace(Regex("\\s+"), "")
        } else {
            toB64(content)
        }
        val targetExpr = "\"$appDir/\"${shellQuote(cleanPath)}"
        val relDir = if (cleanPath.contains('/')) cleanPath.substringBeforeLast('/') else ""
        val dirExpr = if (relDir.isNotBlank()) "\"$appDir/\"${shellQuote(relDir)}" else "\"$appDir\""
        if (b64.length <= 20_000) {
            cmds.add("mkdir -p $dirExpr && printf '%s' '$b64' | base64 -d > $targetExpr")
        } else {
            val tmp = "/tmp/adam-up-${(10000..99999).random()}.b64"
            cmds.add("mkdir -p $dirExpr && rm -f $tmp")
            var off = 0
            while (off < b64.length) {
                val chunk = b64.substring(off, minOf(b64.length, off + 18_000))
                cmds.add("printf '%s' '$chunk' >> $tmp")
                off += 18_000
            }
            cmds.add("base64 -d $tmp > $targetExpr && rm -f $tmp")
        }
    }

    var currentBatch = StringBuilder()
    var lastTb = toolboxBaseUrl
    for (cmd in cmds) {
        coroutineContext.ensureActive()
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
        coroutineContext.ensureActive()
        val res = execCommand(sandboxId, lastTb, currentBatch.toString(), apiKey = apiKey, apiUrl = apiUrl)
        lastTb = res.toolboxBaseUrl
        if (res.exitCode != 0) throw IllegalStateException("Gagal sync ke Daytona: ${res.output}")
    }
    syncedFileHashes[sandboxId] = projectId to nextHashes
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
    preferBundle: Boolean = true,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaDeployResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        if (files.isNotEmpty() || deletedPaths.isNotEmpty()) {
            tb = syncFiles(sbId, tb, files, deletedPaths, allowEmpty = deletedPaths.isNotEmpty(), projectId = projectId, apiKey = apiKey, apiUrl = apiUrl)
        }
        val appDir = "\$HOME/adam-app"
        val pkgContent = files.firstOrNull { it.first == "package.json" }?.second.orEmpty()
        val isStaticOnly = pkgContent.contains("\"npx -y serve") ||
            pkgContent.contains("\"npx serve") ||
            (!pkgContent.contains("vite") && !pkgContent.contains("next") && !pkgContent.contains("astro") && !pkgContent.contains("react") && files.any { it.first.endsWith(".html") })

        val pathBootstrap = "export PATH=\"/usr/local/bin:\${'$'}HOME/.local/bin:\${'$'}PATH\"; " +
            "if ! command -v node >/dev/null 2>&1 && [ -s \"\${'$'}HOME/.nvm/nvm.sh\" ]; then . \"\${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"

        var installOutput = ""
        if (pkgContent.isNotBlank() && !isStaticOnly) {
            val installCmd = """
$pathBootstrap
cd $appDir
if [ -f package.json ]; then
  NEW_HASH="$(sha256sum package.json 2>/dev/null | awk '{print $1}')"
  OLD_HASH="$(cat .adam-pkg-hash 2>/dev/null || echo '')"
  if [ ! -d node_modules ] || [ "${'$'}NEW_HASH" != "${'$'}OLD_HASH" ]; then
    (npm install --no-audit --no-fund --prefer-offline 2>&1 || npm install --no-audit --no-fund --legacy-peer-deps 2>&1) || exit 1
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

        val isViteProject = pkgContent.contains("vite") && !pkgContent.contains("concurrently")
        var usePreviewBundleServer = false
        var buildNote = ""
        if (isViteProject && preferBundle) {
            val srcSignature = contentSha256Hex(
                files.sortedBy { it.first }.joinToString("\n") { "${it.first}:${contentSha256Hex(it.second)}" }
            )
            val buildCmd = """
$pathBootstrap
cd $appDir
OLD_DIST_HASH="$(cat .adam-dist-hash 2>/dev/null || echo '')"
if [ -f dist/index.html ] && [ "${'$'}OLD_DIST_HASH" = "$srcSignature" ]; then
  echo "__ADAM_VITE_PREVIEW__ (cache valid)"
  exit 0
fi
if [ -x ./node_modules/.bin/vite ]; then
  ./node_modules/.bin/vite build --logLevel warn 2>&1
else
  npx vite build --logLevel warn 2>&1
fi
BUILD_EC=${'$'}?
if [ "${'$'}BUILD_EC" -eq 0 ]; then
  printf '%s' "$srcSignature" > .adam-dist-hash
  echo "__ADAM_VITE_PREVIEW__"
else
  echo "__ADAM_VITE_DEV_FALLBACK__"
fi
""".trimIndent()
            val buildRes = execCommand(sbId, tb, buildCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
            tb = buildRes.toolboxBaseUrl
            if (buildRes.output.contains("__ADAM_VITE_PREVIEW__")) {
                usePreviewBundleServer = true
                buildNote = "Mode Fast Bundle (vite build + preview)"
            } else {
                buildNote = "Vite build fallback ke dev server:\n${buildRes.output.takeLast(600)}"
            }
        }

        val vitePreviewNodeRunner = "import { pathToFileURL } from 'node:url'; import path from 'node:path'; " +
            "const { preview } = await import(pathToFileURL(path.resolve('node_modules/vite/dist/node/index.js')).href); " +
            "const s = await preview({ preview: { host: '0.0.0.0', port: $port, strictPort: true, allowedHosts: true } }); " +
            "s.printUrls?.(); console.log('Preview ready on :$port');"

        val viteDevNodeRunner = "import { pathToFileURL } from 'node:url'; import path from 'node:path'; " +
            "const { createServer } = await import(pathToFileURL(path.resolve('node_modules/vite/dist/node/index.js')).href); " +
            "const s = await createServer({ server: { host: '0.0.0.0', port: $port, strictPort: true, allowedHosts: true } }); " +
            "await s.listen(); s.printUrls?.();"

        val runExpr = when {
            isStaticOnly ->
                "if command -v python3 >/dev/null 2>&1; then exec python3 -m http.server $port --bind 0.0.0.0; else exec npx -y serve -l tcp://0.0.0.0:$port .; fi"
            isViteProject && usePreviewBundleServer ->
                "if [ -f ./node_modules/vite/dist/node/index.js ]; then exec node --input-type=module -e ${shellQuote(vitePreviewNodeRunner)}; " +
                    "elif [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite preview --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -d dist ] && command -v python3 >/dev/null 2>&1; then exec python3 -m http.server $port -d dist --bind 0.0.0.0; " +
                    "else exec npx vite preview --host 0.0.0.0 --port $port --strictPort; fi"
            isViteProject ->
                "if [ -f ./node_modules/vite/dist/node/index.js ]; then exec node --input-type=module -e ${shellQuote(viteDevNodeRunner)}; " +
                    "elif [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; " +
                    "else exec npx vite --host 0.0.0.0 --port $port; fi"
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

        val warmupExpr = if (isViteProject && !usePreviewBundleServer) {
            "if command -v curl >/dev/null 2>&1; then curl -fsS -m 10 http://127.0.0.1:$port/src/main.tsx >/dev/null 2>&1 || curl -fsS -m 10 http://127.0.0.1:$port/src/main.jsx >/dev/null 2>&1 || true; fi"
        } else {
            ":"
        }

        val startCmd = """
$pathBootstrap
cd $appDir
if [ -f /tmp/adam-dev.pid ]; then
  OLD_PID="$(cat /tmp/adam-dev.pid 2>/dev/null || true)"
  if [ -n "${'$'}OLD_PID" ]; then kill "${'$'}OLD_PID" >/dev/null 2>&1 || true; sleep 0.2; kill -9 "${'$'}OLD_PID" >/dev/null 2>&1 || true; fi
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
for i in $(seq 1 75); do
  if ($probeExpr) >/dev/null 2>&1; then
    $warmupExpr
    echo "READY port=$port pid=${'$'}DEV_PID mode=${if (usePreviewBundleServer) "bundle" else "dev"}"
    tail -n 12 /tmp/adam-dev.log 2>/dev/null || true
    exit 0
  fi
  if ! kill -0 ${'$'}DEV_PID 2>/dev/null; then
    echo "Server process exited unexpectedly:"
    cat /tmp/adam-dev.log 2>/dev/null || true
    exit 1
  fi
  sleep 0.4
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
                output = listOf(installOutput, buildNote, startRes.output).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }
        val (previewUrl, previewToken) = getPreviewUrl(sbId, port, apiKey, apiUrl)
        DaytonaDeployResult(
            ok = true,
            sandboxId = sbId,
            previewUrl = previewUrl,
            previewToken = previewToken,
            message = if (usePreviewBundleServer) "Daytona Fast Bundle aktif di :$port" else "Daytona Live Dev aktif di :$port",
            output = listOf(installOutput, buildNote, startRes.output).filter { it.isNotBlank() }.joinToString("\n"),
        )
    }.getOrElse { e ->
        DaytonaDeployResult(false, ensuredSbId, message = e.message ?: "Gagal deploy Daytona")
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

private suspend fun DaytonaClient.pullFilesBatchFromVm(
    sandboxId: String,
    toolboxBaseUrl: String?,
    paths: List<String>,
    apiKey: String,
    apiUrl: String?,
): Pair<List<Pair<String, String>>, String> {
    if (paths.isEmpty()) return emptyList<Pair<String, String>>() to (toolboxBaseUrl ?: "")
    var curTb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val out = mutableListOf<Pair<String, String>>()

    for (chunk in paths.chunked(40)) {
        coroutineContext.ensureActive()
        val pathsJson = org.json.JSONArray(chunk).toString()
        val pathsB64 = toB64(pathsJson)
        val pyScript = """
import base64, json, os
app_dir = os.path.expanduser('~/adam-app')
paths = json.loads(base64.b64decode('$pathsB64').decode('utf-8'))
print('__ADAM_BATCH_START__')
for rel in paths:
    clean = rel.replace('\\\\', '/').lstrip('/')
    if not clean or '..' in clean.split('/'):
        continue
    full = os.path.join(app_dir, clean)
    if not os.path.isfile(full):
        continue
    try:
        size = os.path.getsize(full)
        if size > 200000:
            continue
        with open(full, 'rb') as f:
            raw = f.read()
        if b'\x00' in raw[:2048]:
            continue
        print(json.dumps({'p': clean, 'b': base64.b64encode(raw).decode('ascii')}))
    except Exception:
        pass
print('__ADAM_BATCH_END__')
""".trimIndent()
        val pyB64 = toB64(pyScript)
        val cmd = "command -v python3 >/dev/null 2>&1 || exit 127; printf '%s' '$pyB64' | base64 -d | python3 -"
        val res = runCatching {
            execCommand(sandboxId, curTb, cmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
        }.getOrNull()

        if (res != null && res.exitCode == 0 && res.output.contains("__ADAM_BATCH_START__")) {
            curTb = res.toolboxBaseUrl
            val body = res.output
                .substringAfter("__ADAM_BATCH_START__")
                .substringBefore("__ADAM_BATCH_END__")
            for (line in body.lineSequence()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("{")) continue
                runCatching {
                    val obj = JSONObject(trimmed)
                    val p = obj.optString("p")
                    val b = obj.optString("b")
                    if (p.isNotBlank()) {
                        val decoded = String(Base64.getMimeDecoder().decode(b), StandardCharsets.UTF_8)
                        out.add(p to decoded)
                    }
                }
            }
        } else {
            for (p in chunk) {
                coroutineContext.ensureActive()
                val content = readFile(sandboxId, curTb, p, apiKey = apiKey, apiUrl = apiUrl).getOrNull()?.first ?: continue
                if (content.length <= 200_000) out.add(p to content)
            }
        }
    }
    return out to curTb
}

internal suspend fun DaytonaClient.pullTreeAndFilesImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    maxFiles: Int = 500,
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<List<String>, List<Pair<String, String>>>> = suspendRunCatching {
    val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val (paths, nextTb) = listTree(sandboxId, tb, apiKey = apiKey, apiUrl = apiUrl)
    val syncable = paths
        .filter(::isSyncableTextPath)
        .sortedWith(compareBy<String> { if (prioritySyncRegex.containsMatchIn(it)) 0 else 1 }.thenBy { it })
    val targets = if (maxFiles > 0) syncable.take(maxFiles) else syncable
    val (pulled, _) = pullFilesBatchFromVm(sandboxId, nextTb, targets, apiKey, apiUrl)
    paths to pulled
}

internal suspend fun DaytonaClient.pullWorkspaceFilesImpl(
    sandboxId: String,
    maxFiles: Int = 500,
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
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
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
        val (allPaths, pulledFiles) = pullTreeAndFiles(sbId, tb, maxFiles = 500, apiKey = apiKey, apiUrl = apiUrl).getOrThrow()
        markSyncedFiles(sbId, projectId, pulledFiles)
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
        DaytonaCloneResult(false, ensuredSbId, message = e.message ?: "Gagal scaffolding di Daytona")
    }
}

internal fun sanitizeSecretInOutput(text: String, secret: String): String {
    var cleaned = text.replace(Regex("(x-access-token:)[^@\\s'\"]+", RegexOption.IGNORE_CASE), "$1***")
    val trimmed = secret.trim()
    if (trimmed.isNotEmpty()) {
        cleaned = cleaned.replace(trimmed, "***")
    }
    return cleaned
}

internal fun buildVmTreeFindCommand(root: String, appDir: String): String {
    val excludes = listOf(
        ".git", "node_modules", "dist", ".next", ".turbo",
        "coverage", "out", ".cache", "build", ".vite",
    ).joinToString(" ") { "! -path '*/$it/*'" }
    return "find $root -type f $excludes 2>/dev/null | sed 's|^'\"$appDir\"'/||' | sort | head -n 2000"
}

internal suspend fun DaytonaClient.cloneGitHubIntoSandboxImpl(
    sandboxId: String?,
    projectId: String = "",
    owner: String,
    repo: String,
    branch: String = "main",
    githubToken: String = "",
    maxWorkspaceFiles: Int = 500,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaCloneResult {
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val appDir = "\$HOME/adam-app"
        val cleanUrl = "https://github.com/$owner/$repo.git"
        val authUrl = if (githubToken.isNotBlank()) {
            "https://x-access-token:${githubToken.trim()}@github.com/$owner/$repo.git"
        } else {
            cleanUrl
        }
        val pidCmd = if (projectId.isNotBlank()) {
            " && printf '%s' '${toB64(projectId)}' | base64 -d > \"$appDir/.adam-project-id\""
        } else {
            ""
        }
        val scrubRemoteCmd = " && git -C $appDir remote set-url origin ${shellQuote(cleanUrl)}"
        val cloneCmd = "rm -rf $appDir && mkdir -p $appDir && git clone --depth 1 --branch ${shellQuote(branch)} ${shellQuote(authUrl)} $appDir$scrubRemoteCmd$pidCmd"
        val cloneRes = execCommand(sbId, tb, cloneCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
        tb = cloneRes.toolboxBaseUrl
        val safeOutput = sanitizeSecretInOutput(cloneRes.output, githubToken)
        if (cloneRes.exitCode != 0) {
            return DaytonaCloneResult(false, sbId, message = "Git clone gagal.", output = safeOutput)
        }
        val listRes = listTree(sandboxId = sbId, toolboxBaseUrl = tb, apiKey = apiKey, apiUrl = apiUrl)
        val allPaths = listRes.first
        tb = listRes.second
        val syncablePaths = allPaths
            .filter(::isSyncableTextPath)
            .sortedWith(compareBy<String> { if (prioritySyncRegex.containsMatchIn(it)) 0 else 1 }.thenBy { it })
        val pickedPaths = if (maxWorkspaceFiles > 0) syncablePaths.take(maxWorkspaceFiles) else syncablePaths
        val (loaded, nextTb) = pullFilesBatchFromVm(sbId, tb, pickedPaths, apiKey, apiUrl)
        tb = nextTb
        markSyncedFiles(sbId, projectId, loaded)
        // Build SQLite symbol index in VM immediately after clone so huge repos are instantly searchable
        suspendRunCatching { indexWorkspaceCode(sbId, tb, apiKey = apiKey, apiUrl = apiUrl) }
        DaytonaCloneResult(
            ok = true,
            sandboxId = sbId,
            files = loaded,
            allPaths = allPaths,
            totalFiles = allPaths.size,
            message = "Cloned $owner/$repo (${loaded.size}/${allPaths.size} file tersinkron)",
            output = safeOutput,
        )
    }.getOrElse { e ->
        val safeMsg = sanitizeSecretInOutput(e.message ?: "Gagal clone ke Daytona", githubToken)
        DaytonaCloneResult(false, ensuredSbId, message = safeMsg)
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
    val cmd = buildVmTreeFindCommand(root, appDir)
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
): Result<Pair<String, Int>> = suspendRunCatching {
    val clean = filePath.replace('\\', '/').trimStart('/')
    val quotedRel = shellQuote(clean)
    val targetExpr = "\"\$HOME/adam-app/\"$quotedRel"
    val sliceExpr = if (startLine != null || endLine != null) {
        val s = maxOf(1, startLine ?: 1)
        val e = endLine ?: 999999
        "sed -n '${s},${e}p' $targetExpr"
    } else {
        "cat $targetExpr"
    }
    val cmd = "if [ ! -f $targetExpr ]; then echo '__ADAM_NOT_FOUND__'; exit 1; fi; wc -l < $targetExpr; echo '__ADAM_SPLIT__'; $sliceExpr"
    val res = execCommand(sandboxId, toolboxBaseUrl, cmd, apiKey = apiKey, apiUrl = apiUrl)
    if (res.exitCode != 0 || res.output.contains("__ADAM_NOT_FOUND__")) {
        error("File tidak ditemukan di Daytona VM: $clean")
    }
    val parts = res.output.split("__ADAM_SPLIT__\n", limit = 2)
    val totalLines = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
    val content = parts.getOrNull(1) ?: ""
    content to totalLines
}
