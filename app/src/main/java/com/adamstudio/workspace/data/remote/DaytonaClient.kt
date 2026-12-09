package com.adamstudio.workspace.data.remote

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class DaytonaExecResult(
    val exitCode: Int,
    val output: String,
    val toolboxBaseUrl: String,
)

data class DaytonaDeployResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaCloneResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val files: List<Pair<String, String>> = emptyList(),
    val allPaths: List<String> = emptyList(),
    val totalFiles: Int = 0,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaSandboxSummary(
    val id: String,
    val state: String,
    val cpu: Int? = null,
    val memory: Int? = null,
    val disk: Int? = null,
    val snapshot: String? = null,
    val isPublic: Boolean = false,
    val autoStopInterval: Int? = null,
    val createdAt: String? = null,
)

data class DaytonaVmTelemetry(
    val sandboxId: String,
    val state: String = "started",
    val cwd: String = "~/adam-app",
    val nodeVersion: String = "-",
    val npmVersion: String = "-",
    val pythonVersion: String = "-",
    val gitVersion: String = "-",
    val cpuLoad: String = "-",
    val memoryUsedMb: Int = 0,
    val memoryTotalMb: Int = 0,
    val diskUsedPct: Int = 0,
    val diskSummary: String = "-",
    val devServerRunning: Boolean = false,
    val devServerPid: String? = null,
    val listeningPorts: List<Int> = emptyList(),
    val workspaceFileCount: Int = 0,
    val gitBranch: String? = null,
    val gitDirtyCount: Int = 0,
    val probedAt: Long = System.currentTimeMillis(),
)

class DaytonaClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(190, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaJson = "application/json".toMediaType()

    private fun normalizeBaseUrl(rawUrl: String?): String =
        (rawUrl?.trim()?.ifBlank { null } ?: "https://app.daytona.io/api").trimEnd('/')

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun toB64(text: String): String =
        Base64.encodeToString(text.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

    private suspend fun daytonaRequest(
        url: String,
        apiKey: String,
        method: String = "GET",
        bodyJson: String? = null,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Accept", "application/json")
        when (method) {
            "POST" -> reqBuilder.post((bodyJson ?: "{}").toRequestBody(mediaJson))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.get()
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            resp.code to resp.body?.string().orEmpty()
        }
    }

    private fun extractErrorMessage(raw: String, code: Int): String {
        runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            return obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
                ?: obj["detail"]?.jsonPrimitive?.contentOrNull
                ?: "Daytona API error HTTP $code"
        }
        return raw.ifBlank { "Daytona API error HTTP $code" }
    }

    suspend fun ensureSandbox(
        sandboxId: String?,
        projectId: String = "",
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = runCatching {
        val base = normalizeBaseUrl(apiUrl)
        var existingId: String? = null
        var existingState = ""

        if (!sandboxId.isNullOrBlank()) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val obj = json.parseToJsonElement(raw).jsonObject
                existingId = obj["id"]?.jsonPrimitive?.contentOrNull ?: sandboxId
                existingState = obj["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
            } else if (code != 404) {
                error(extractErrorMessage(raw, code))
            }
        }

        if (existingId == null) {
            val labels = JSONObject().put("app", "adam-studio").put("source", "adam-studio")
            if (projectId.isNotBlank()) labels.put("adamProjectId", projectId)
            val candidates = listOf(
                JSONObject().put("snapshot", "daytona-medium").put("public", true).put("autoStopInterval", 15).put("labels", labels),
                JSONObject().put("language", "typescript").put("public", true).put("autoStopInterval", 15).put("labels", labels),
            )
            var createdId: String? = null
            var lastErr = "Gagal membuat Daytona sandbox."
            for (cand in candidates) {
                val (code, raw) = daytonaRequest("$base/sandbox", apiKey, method = "POST", bodyJson = cand.toString())
                if (code in 200..299) {
                    createdId = json.parseToJsonElement(raw).jsonObject["id"]?.jsonPrimitive?.contentOrNull
                    if (!createdId.isNullOrBlank()) break
                } else {
                    lastErr = extractErrorMessage(raw, code)
                    if (code != 400 && code != 422) error(lastErr)
                }
            }
            existingId = createdId ?: error(lastErr)
        } else if (existingState.lowercase() in setOf("stopped", "archived", "stopping")) {
            val (code, raw) = daytonaRequest(
                "$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}/start",
                apiKey,
                method = "POST",
            )
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

        repeat(30) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                if (st == "started" || st == "running") return@runCatching existingId
                if (st == "error" || st == "destroyed" || st == "build_failed") error("Daytona sandbox state: $st")
            }
            delay(1400)
        }
        error("Timeout menunggu Daytona sandbox aktif.")
    }

    suspend fun resolveToolboxBaseUrl(sandboxId: String, apiKey: String, apiUrl: String? = null): String {
        val base = normalizeBaseUrl(apiUrl)
        val encId = URLEncoder.encode(sandboxId, "UTF-8")
        runCatching {
            val (code, raw) = daytonaRequest("$base/sandbox/$encId/toolbox-proxy-url", apiKey)
            if (code in 200..299) {
                val obj = json.parseToJsonElement(raw).jsonObject
                val rawUrl = (obj["url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["toolboxProxyUrl"]?.jsonPrimitive?.contentOrNull).orEmpty().trimEnd('/')
                if (rawUrl.isNotBlank()) {
                    return when {
                        rawUrl.contains(sandboxId) -> rawUrl
                        rawUrl.endsWith("/toolbox") -> "$rawUrl/$encId"
                        else -> "$rawUrl/$encId"
                    }
                }
            }
        }
        return "$base/toolbox/$encId/toolbox"
    }

    suspend fun execCommand(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        command: String,
        cwd: String? = null,
        timeoutSec: Int = 120,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaExecResult {
        val base = normalizeBaseUrl(apiUrl)
        val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, base)
        val wrapped = if (!cwd.isNullOrBlank()) {
            "bash -lc ${shellQuote("mkdir -p $cwd && cd $cwd && $command")}"
        } else {
            "bash -lc ${shellQuote(command)}"
        }
        val body = JSONObject().put("command", wrapped).put("timeout", timeoutSec).toString()
        val endpoints = listOf(
            "$tb/process/execute",
            "$base/toolbox/${URLEncoder.encode(sandboxId, "UTF-8")}/toolbox/process/execute",
        ).distinct()

        var lastError = "Gagal mengeksekusi perintah di Daytona Toolbox."
        for (ep in endpoints) {
            val (code, raw) = daytonaRequest(ep, apiKey, method = "POST", bodyJson = body)
            if (code in 200..299) {
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val exitCode = obj?.get("exitCode")?.jsonPrimitive?.intOrNull ?: 0
                val output = obj?.get("result")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("output")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("stdout")?.jsonPrimitive?.contentOrNull
                    ?: raw
                return DaytonaExecResult(exitCode = exitCode, output = output, toolboxBaseUrl = tb)
            }
            lastError = extractErrorMessage(raw, code)
            if (code != 404) throw IllegalStateException(lastError)
        }
        throw IllegalStateException(lastError)
    }

    suspend fun syncFiles(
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
            val b64 = toB64(content)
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

    suspend fun getPreviewUrl(sandboxId: String, port: Int = 5173, apiKey: String, apiUrl: String? = null): Pair<String, String?> {
        val base = normalizeBaseUrl(apiUrl)
        val (code, raw) = daytonaRequest(
            "$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/ports/$port/preview-url",
            apiKey,
        )
        if (code !in 200..299) error(extractErrorMessage(raw, code))
        val obj = json.parseToJsonElement(raw).jsonObject
        val url = (obj["url"]?.jsonPrimitive?.contentOrNull
            ?: obj["previewUrl"]?.jsonPrimitive?.contentOrNull).orEmpty()
        val token = obj["token"]?.jsonPrimitive?.contentOrNull
            ?: obj["accessToken"]?.jsonPrimitive?.contentOrNull
        if (url.isBlank()) error("Daytona preview URL kosong untuk port $port.")
        return url to token
    }

    suspend fun deployAndPreview(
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

    suspend fun readDevLogs(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
    ): DaytonaExecResult {
        val cmd = "if [ -f /tmp/adam-dev.log ]; then tail -n 80 /tmp/adam-dev.log; else echo 'Belum ada log dev server di /tmp/adam-dev.log'; fi"
        return execCommand(sandboxId, null, cmd, apiKey = apiKey, apiUrl = apiUrl)
    }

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

    suspend fun pullTreeAndFiles(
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

    suspend fun pullWorkspaceFiles(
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

    suspend fun initTemplateInSandbox(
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

    suspend fun cloneGitHubIntoSandbox(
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
            val listRes = listTree(sbId, tb, apiKey = apiKey, apiUrl = apiUrl)
            val allPaths = listRes.first
            val pickedPaths = allPaths.take(maxWorkspaceFiles)
            val loaded = mutableListOf<Pair<String, String>>()
            for (p in pickedPaths) {
                val content = readFile(sbId, tb, p, apiKey = apiKey, apiUrl = apiUrl).getOrNull()?.first ?: continue
                if (content.length <= 120_000) loaded.add(p to content)
            }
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

    suspend fun listTree(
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

    suspend fun readFile(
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

    suspend fun searchFiles(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        pattern: String,
        dir: String = "",
        isRegex: Boolean = false,
        apiKey: String,
        apiUrl: String? = null,
    ): List<String> {
        val appDir = "\$HOME/adam-app"
        val searchRoot = if (dir.isNotBlank()) "$appDir/${dir.trim().trim('/')}" else appDir
        val flag = if (isRegex) "-rnE" else "-rnF"
        val cmd = "grep $flag --exclude-dir=.git --exclude-dir=node_modules --exclude-dir=dist ${shellQuote(pattern)} $searchRoot 2>/dev/null | sed 's|^'\"$appDir\"'/||' | head -n 60"
        val res = execCommand(sandboxId, toolboxBaseUrl, cmd, apiKey = apiKey, apiUrl = apiUrl)
        return res.output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    suspend fun listSandboxes(apiKey: String, apiUrl: String? = null): List<DaytonaSandboxSummary> {
        val base = normalizeBaseUrl(apiUrl)
        val (code, raw) = daytonaRequest("$base/sandbox", apiKey)
        if (code !in 200..299) return emptyList()
        return runCatching {
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                DaytonaSandboxSummary(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                    state = obj["state"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                    cpu = obj["cpu"]?.jsonPrimitive?.intOrNull,
                    memory = obj["memory"]?.jsonPrimitive?.intOrNull,
                    disk = obj["disk"]?.jsonPrimitive?.intOrNull,
                    snapshot = obj["snapshot"]?.jsonPrimitive?.contentOrNull
                        ?: obj["snapshotName"]?.jsonPrimitive?.contentOrNull,
                    isPublic = obj["public"]?.jsonPrimitive?.booleanOrNull ?: false,
                    autoStopInterval = obj["autoStopInterval"]?.jsonPrimitive?.intOrNull,
                    createdAt = obj["createdAt"]?.jsonPrimitive?.contentOrNull,
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun startSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean {
        val base = normalizeBaseUrl(apiUrl)
        val (code, _) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/start", apiKey, method = "POST")
        return code in 200..299
    }

    suspend fun stopSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean {
        val base = normalizeBaseUrl(apiUrl)
        val (code, _) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}/stop", apiKey, method = "POST")
        return code in 200..299
    }

    suspend fun deleteSandbox(sandboxId: String, apiKey: String, apiUrl: String? = null): Boolean {
        val base = normalizeBaseUrl(apiUrl)
        val (code, _) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey, method = "DELETE")
        return code in 200..299
    }

    suspend fun execShellWithCwd(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        command: String,
        currentCwd: String = "~/adam-app",
        timeoutSec: Int = 120,
        apiKey: String,
        apiUrl: String? = null,
    ): Pair<DaytonaExecResult, String> {
        val resolvedDir = when {
            currentCwd.startsWith("~/") -> "\$HOME/${currentCwd.removePrefix("~/")}"
            currentCwd == "~" -> "\$HOME"
            currentCwd.isBlank() -> "\$HOME/adam-app"
            else -> currentCwd
        }
        val marker = "__ADAM_PWD_MARKER__"
        val script = """
mkdir -p "${'$'}HOME/adam-app"
cd "$resolvedDir" 2>/dev/null || cd "${'$'}HOME/adam-app"
$command
__EC=$?
printf '\n%s%s\n' '$marker' "${'$'}(pwd)"
exit ${'$'}__EC
""".trimIndent()
        val res = execCommand(
            sandboxId = sandboxId,
            toolboxBaseUrl = toolboxBaseUrl,
            command = script,
            cwd = null,
            timeoutSec = timeoutSec,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        val idx = res.output.lastIndexOf(marker)
        return if (idx >= 0) {
            val cleanOut = res.output.substring(0, idx).trimEnd('\n', '\r')
            val rawPwd = res.output.substring(idx + marker.length).lineSequence().firstOrNull()?.trim().orEmpty()
            val prettyPwd = normalizePrettyPwd(rawPwd, currentCwd)
            res.copy(output = cleanOut) to prettyPwd
        } else {
            res to currentCwd
        }
    }

    private fun normalizePrettyPwd(rawPwd: String, fallback: String): String {
        if (rawPwd.isBlank()) return fallback
        val m = Regex("^/(?:home|root)(?:/[^/]+)?(/.*)?$").find(rawPwd)
        if (m != null) {
            val suffix = m.groupValues[1]
            return if (suffix.isEmpty()) "~" else "~$suffix"
        }
        return rawPwd
    }

    suspend fun inspectVmTelemetry(
        sandboxId: String,
        toolboxBaseUrl: String? = null,
        currentCwd: String = "~/adam-app",
        targetPort: Int = 5173,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<DaytonaVmTelemetry> = runCatching {
        val base = normalizeBaseUrl(apiUrl)
        var sandboxState = "started"
        var metaMemGb: Int? = null
        runCatching {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(sandboxId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val obj = json.parseToJsonElement(raw).jsonObject
                sandboxState = obj["state"]?.jsonPrimitive?.contentOrNull ?: "started"
                metaMemGb = obj["memory"]?.jsonPrimitive?.intOrNull
            }
        }
        val probeCmd = """
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}PATH"
if [ -s "${'$'}HOME/.nvm/nvm.sh" ]; then . "${'$'}HOME/.nvm/nvm.sh" >/dev/null 2>&1 || true; fi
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

    suspend fun readEnvFile(
        sandboxId: String,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<String> = runCatching {
        val cmd = "if [ -f \"\$HOME/adam-app/.env\" ]; then cat \"\$HOME/adam-app/.env\"; else echo ''; fi"
        val res = execCommand(sandboxId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
        if (res.exitCode != 0) error(res.output.ifBlank { "Gagal membaca .env dari VM" })
        res.output
    }

    suspend fun writeEnvFile(
        sandboxId: String,
        envContent: String,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<Unit> = runCatching {
        val b64 = toB64(envContent)
        val cmd = "mkdir -p \"\$HOME/adam-app\" && printf '%s' '$b64' | base64 -d > \"\$HOME/adam-app/.env\""
        val res = execCommand(sandboxId, null, cmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
        if (res.exitCode != 0) error(res.output.ifBlank { "Gagal menyimpan .env ke VM" })
    }
}
