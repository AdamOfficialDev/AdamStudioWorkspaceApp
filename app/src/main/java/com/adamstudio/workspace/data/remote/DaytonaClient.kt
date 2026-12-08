package com.adamstudio.workspace.data.remote

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
        } else if (existingState == "stopped" || existingState == "archived") {
            val (code, raw) = daytonaRequest(
                "$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}/start",
                apiKey,
                method = "POST",
            )
            if (code !in 200..299) error(extractErrorMessage(raw, code))
        }

        repeat(25) {
            val (code, raw) = daytonaRequest("$base/sandbox/${URLEncoder.encode(existingId, "UTF-8")}", apiKey)
            if (code in 200..299) {
                val st = json.parseToJsonElement(raw).jsonObject["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (st == "started") return@runCatching existingId
                if (st == "error" || st == "destroyed") error("Daytona sandbox state: $st")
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
                    return if (rawUrl.contains(sandboxId)) rawUrl else "$rawUrl/$encId"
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
                    "if command -v python3 >/dev/null 2>&1; then python3 -m http.server $port --bind 0.0.0.0; else npx -y serve -l tcp://0.0.0.0:$port .; fi"
                pkgContent.contains("vite") ->
                    "if [ -x ./node_modules/.bin/vite ]; then ./node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; else npx vite --host 0.0.0.0 --port $port; fi"
                pkgContent.contains("\"next\"") ->
                    "npx next dev -H 0.0.0.0 -p $port"
                pkgContent.contains("\"astro\"") ->
                    "npx astro dev --host 0.0.0.0 --port $port"
                else ->
                    "PORT=$port HOST=0.0.0.0 npm run dev"
            }

            val startCmd = """
cd $appDir
pkill -f "vite.*$port" >/dev/null 2>&1 || true
pkill -f "http.server $port" >/dev/null 2>&1 || true
pkill -f "serve.*$port" >/dev/null 2>&1 || true
if command -v fuser >/dev/null 2>&1; then fuser -k $port/tcp >/dev/null 2>&1 || true; fi
rm -f /tmp/adam-dev.log
nohup bash -lc ${shellQuote(runExpr)} > /tmp/adam-dev.log 2>&1 < /dev/null &
DEV_PID=$!
for i in $(seq 1 30); do
  if curl -s -o /dev/null http://127.0.0.1:$port; then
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

    suspend fun pullWorkspaceFiles(
        sandboxId: String,
        maxFiles: Int = 35,
        apiKey: String,
        apiUrl: String? = null,
    ): Result<List<Pair<String, String>>> = runCatching {
        val tb = resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
        val (paths, nextTb) = listTree(sandboxId, tb, apiKey = apiKey, apiUrl = apiUrl)
        val out = mutableListOf<Pair<String, String>>()
        for (p in paths.filterNot { it.startsWith(".adam-") || it == "package-lock.json" }.take(maxFiles)) {
            val content = readFile(sandboxId, nextTb, p, apiKey = apiKey, apiUrl = apiUrl).getOrNull()?.first ?: continue
            if (content.length <= 150_000) out.add(p to content)
        }
        out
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
                )
            }
        }.getOrDefault(emptyList())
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
}
