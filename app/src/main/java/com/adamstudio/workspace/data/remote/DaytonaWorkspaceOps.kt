package com.adamstudio.workspace.data.remote

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.coroutineContext

private val skipSyncPrefixes = listOf(".adam-", ".remotion/")
private val skipSyncExact = setOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml", "bun.lockb", ".DS_Store")
private val noiseBundleOrCacheRegex = Regex(
    """(?:^|/)\.remotion/|\.(?:js|mjs|cjs|css)\.map$|(?:^|/)\d+\.bundle\.js$""",
    RegexOption.IGNORE_CASE,
)
private val binaryExtensions = setOf(
    "png", "jpg", "jpeg", "webp", "gif", "ico", "bmp", "tiff",
    "woff", "woff2", "ttf", "otf", "eot",
    "pdf", "zip", "gz", "tar", "7z", "rar",
    "mp3", "mp4", "wav", "ogg", "webm", "mov", "mkv", "m4v", "avi", "mpeg", "mpg", "3gp", "wasm", "exe", "bin",
)
private val prioritySyncRegex = Regex(
    """^(package\.json|tsconfig.*\.json|vite\.config\..*|next\.config\..*|tailwind\.config\..*|postcss\.config\..*|index\.html|src/|app/|pages/|components/|lib/|hooks/|api/|server/)""",
    RegexOption.IGNORE_CASE,
)

internal fun isNoiseBundleOrCachePath(path: String): Boolean {
    val clean = path.trim().trimStart('/')
    if (clean.isBlank()) return false
    return noiseBundleOrCacheRegex.containsMatchIn(clean)
}

internal fun isSyncableTextPath(path: String): Boolean {
    val clean = path.trim().trimStart('/')
    if (clean.isBlank()) return false
    if (skipSyncPrefixes.any { clean.startsWith(it) }) return false
    if (isNoiseBundleOrCachePath(clean)) return false
    val name = clean.substringAfterLast('/')
    if (name in skipSyncExact) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext !in binaryExtensions
}

internal fun gzipCompressToBase64(bytes: ByteArray): String {
    val baos = ByteArrayOutputStream()
    GZIPOutputStream(baos).use { it.write(bytes) }
    return Base64.getEncoder().encodeToString(baos.toByteArray())
}

internal fun gunzipFromBase64(b64: String): ByteArray {
    val compressed = Base64.getMimeDecoder().decode(b64.replace(Regex("\\s+"), ""))
    return GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
}

private suspend fun DaytonaClient.warmSyncedFileHashesFromVm(
    sandboxId: String,
    toolboxBaseUrl: String?,
    appDir: String,
    projectId: String,
    candidatePaths: List<String>,
    apiKey: String,
    apiUrl: String?,
): Pair<Boolean, String?> {
    val cleanCandidates = candidatePaths
        .map { it.replace('\\', '/').trimStart('/') }
        .filter { it.isNotBlank() && !it.contains("..") }
        .distinct()
    if (cleanCandidates.isEmpty()) return false to toolboxBaseUrl

    val pidB64 = toB64(projectId)
    val candidatesGzB64 = gzipCompressToBase64(JSONArray(cleanCandidates).toString().toByteArray(StandardCharsets.UTF_8))
    val pyScript = """
import base64, gzip, hashlib, json, os
app_dir = os.environ.get('ADAM_APP_DIR') or os.path.expanduser(${JSONObject.quote(appDir.replace("\$HOME", "~"))})
expected_pid = base64.b64decode('$pidB64').decode('utf-8')
if not os.path.isdir(app_dir):
    print('__ADAM_HASH_NOAPP__')
    raise SystemExit(0)
pid_file = os.path.join(app_dir, '.adam-project-id')
old_pid = ''
if os.path.isfile(pid_file):
    try:
        old_pid = open(pid_file, 'r', encoding='utf-8', errors='ignore').read().strip()
    except Exception:
        pass
if expected_pid and old_pid and old_pid != expected_pid:
    print('__ADAM_HASH_MISMATCH__')
    raise SystemExit(0)
if expected_pid and not old_pid:
    try:
        with open(pid_file, 'w', encoding='utf-8') as pf:
            pf.write(expected_pid)
    except Exception:
        pass
candidates = json.loads(gzip.decompress(base64.b64decode('$candidatesGzB64')).decode('utf-8'))
hashes = {}
for rel in candidates:
    rel = (rel or '').replace('\\\\', '/').lstrip('/')
    if not rel or '..' in rel.split('/'):
        continue
    full = os.path.join(app_dir, rel)
    if not os.path.isfile(full):
        continue
    try:
        if os.path.getsize(full) > 2000000:
            continue
        with open(full, 'rb') as f:
            hashes[rel] = hashlib.sha256(f.read()).hexdigest()
    except Exception:
        pass
raw_gz = gzip.compress(json.dumps(hashes, separators=(',', ':')).encode('utf-8'))
print('__ADAM_HASHES_START__')
print(base64.b64encode(raw_gz).decode('ascii'))
print('__ADAM_HASHES_END__')
""".trimIndent()
    val cmd = "export ADAM_APP_DIR=\"$appDir\"; command -v python3 >/dev/null 2>&1 || exit 127; printf '%s' '${toB64(pyScript)}' | base64 -d | python3 -"
    val res = runCatching {
        execCommand(sandboxId, toolboxBaseUrl, cmd, timeoutSec = 30, apiKey = apiKey, apiUrl = apiUrl)
    }.getOrNull() ?: return false to toolboxBaseUrl
    val nextTb = res.toolboxBaseUrl
    if (res.exitCode != 0 || !res.output.contains("__ADAM_HASHES_START__")) {
        return false to nextTb
    }
    val b64 = res.output
        .substringAfter("__ADAM_HASHES_START__")
        .substringBefore("__ADAM_HASHES_END__")
        .trim()
    val decoded = runCatching {
        val obj = JSONObject(String(gunzipFromBase64(b64), StandardCharsets.UTF_8))
        val map = LinkedHashMap<String, String>(obj.length())
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k)
        }
        map
    }.getOrNull() ?: return false to nextTb
    syncedFileHashes[sandboxId] = projectId to decoded
    return true to nextTb
}

internal fun pickVmSyncSentinels(paths: Iterable<String>): List<String> {
    val cleanPaths = paths.map { it.replace('\\', '/').trimStart('/') }.filter { it.isNotBlank() && !it.contains("..") }
    if (cleanPaths.isEmpty()) return emptyList()
    val rootManifests = setOf("package.json", "requirements.txt", "pyproject.toml", "index.html")
    val out = LinkedHashSet<String>()
    cleanPaths.filter { it in rootManifests }.sorted().forEach { if (out.size < 4) out.add(it) }
    cleanPaths.filter { p ->
        p.count { it == '/' } == 1 &&
            p.substringAfter('/') in setOf("package.json", "requirements.txt", "pyproject.toml", "index.html")
    }.sorted().forEach { if (out.size < 4) out.add(it) }
    if (out.isEmpty()) {
        cleanPaths.firstOrNull()?.let { out.add(it) }
    }
    return out.toList()
}

internal data class DaytonaSyncOutcome(
    val toolboxBaseUrl: String,
    val deltaPaths: List<String>,
    val deletedPathsCount: Int,
)

private val SERVER_OR_CONFIG_PATH_RX = Regex(
    """^(?:server|backend|api)/|\.(?:py|mjs|cjs)$|(^|/)package\.json$|(^|/)\.env|^vite\.config|^next\.config|^tsconfig""",
    RegexOption.IGNORE_CASE,
)

internal fun touchesBackendOrServerConfig(
    paths: List<String>,
    deletedPaths: List<String> = emptyList(),
): Boolean = (paths + deletedPaths).any { raw ->
    val clean = raw.replace('\\', '/').trimStart('/')
    clean.isNotBlank() && SERVER_OR_CONFIG_PATH_RX.containsMatchIn(clean)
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
    partialSync: Boolean = false,
    apiKey: String,
    apiUrl: String? = null,
): String = syncFilesWithOutcomeImpl(
    sandboxId = sandboxId,
    toolboxBaseUrl = toolboxBaseUrl,
    files = files,
    deletedPaths = deletedPaths,
    allowEmpty = allowEmpty,
    appDir = appDir,
    projectId = projectId,
    forceFull = forceFull,
    partialSync = partialSync,
    apiKey = apiKey,
    apiUrl = apiUrl,
).toolboxBaseUrl

internal fun isBinaryMediaDataUri(cleanPath: String, content: String): Boolean {
    val ext = cleanPath.substringAfterLast('.', "").lowercase()
    val isImg = ext in setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "ico") &&
        content.startsWith("data:image/", ignoreCase = true)
    val isAudio = ext in setOf("wav", "mp3", "ogg", "m4a", "aac", "flac", "webm") &&
        content.startsWith("data:audio/", ignoreCase = true)
    return (isImg || isAudio) && content.contains(";base64,", ignoreCase = true)
}

internal suspend fun DaytonaClient.syncFilesWithOutcomeImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    allowEmpty: Boolean = false,
    appDir: String = "\$HOME/adam-app",
    projectId: String = "",
    forceFull: Boolean = false,
    partialSync: Boolean = false,
    apiKey: String,
    apiUrl: String? = null,
): DaytonaSyncOutcome {
    fun commitSyncedHashes(hashes: Map<String, String>, deleted: List<String>) {
        if (!partialSync) {
            syncedFileHashes[sandboxId] = projectId to hashes
            lastConfirmedSyncAt[sandboxId] = projectId to System.currentTimeMillis()
            return
        }
        val existing = syncedFileHashes[sandboxId]
        if (existing != null && (projectId.isBlank() || existing.first == projectId)) {
            val merged = LinkedHashMap(existing.second)
            merged.putAll(hashes)
            deleted.forEach { merged.remove(it) }
            val effectivePid = projectId.ifBlank { existing.first }
            syncedFileHashes[sandboxId] = effectivePid to merged
            lastConfirmedSyncAt[sandboxId] = effectivePid to System.currentTimeMillis()
        }
    }

    val explicitDeleted = deletedPaths.map { it.replace('\\', '/').trimStart('/') }.filter { it.isNotBlank() && !it.contains("..") }
    if (files.isEmpty() && explicitDeleted.isEmpty() && !allowEmpty) {
        throw IllegalStateException("Tidak ada file untuk disinkronkan ke Daytona.")
    }

    var lastTb = toolboxBaseUrl
    var warmedFromVm = false
    if (!partialSync && !forceFull && syncedFileHashes[sandboxId] == null && files.size >= 2) {
        val (warmOk, warmedTb) = warmSyncedFileHashesFromVm(
            sandboxId = sandboxId,
            toolboxBaseUrl = lastTb,
            appDir = appDir,
            projectId = projectId,
            candidatePaths = files.map { it.first },
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        warmedFromVm = warmOk
        if (!warmedTb.isNullOrBlank()) lastTb = warmedTb
    }

    var (deltaFiles, delClean, nextHashes) = computeDeltaSyncPlan(
        sandboxId = sandboxId,
        projectId = projectId,
        files = files,
        deletedPaths = explicitDeleted,
        forceFull = forceFull,
        partialSync = partialSync,
    )

    val confirmedRecently = lastConfirmedSyncAt[sandboxId]?.let { (pid, ts) ->
        (projectId.isBlank() || pid == projectId) && (System.currentTimeMillis() - ts < 30_000L)
    } == true

    val sentinels = if (!partialSync && !forceFull && !warmedFromVm && !confirmedRecently && nextHashes.isNotEmpty()) {
        pickVmSyncSentinels(nextHashes.keys)
    } else {
        emptyList()
    }
    val deltaPathSet = deltaFiles.map { it.first }.toSet()
    val missingSentinelCandidate = sentinels.any { it !in deltaPathSet }
    val needSentinelCheck = sentinels.isNotEmpty() && (
        (deltaFiles.isEmpty() && delClean.isEmpty()) ||
            (syncedFileHashes[sandboxId]?.first == projectId && missingSentinelCandidate)
        )

    if (needSentinelCheck) {
        val sentinelChecks = sentinels.joinToString(" || ") { rel ->
            "[ ! -f \"$appDir/\"${shellQuote(rel)} ]"
        }
        val pidClause = if (projectId.isNotBlank()) {
            val pidB64 = toB64(projectId)
            "EXPECTED_PID=\"\$(printf '%s' '$pidB64' | base64 -d 2>/dev/null || echo '')\" && " +
                "[ -f \"$appDir/.adam-project-id\" ] && " +
                "VM_PID=\"\$(cat \"$appDir/.adam-project-id\" 2>/dev/null || echo '')\" && " +
                "[ -n \"\$VM_PID\" ] && [ \"\$VM_PID\" != \"\$EXPECTED_PID\" ]"
        } else {
            "false"
        }
        val probeCmd = "if [ ! -d \"$appDir\" ]; then echo '__ADAM_VM_MISSING__'; " +
            "elif $pidClause; then echo '__ADAM_VM_MISSING__'; " +
            "elif $sentinelChecks; then echo '__ADAM_VM_MISSING__'; " +
            "else echo '__ADAM_VM_OK__'; fi"
        val probeRes = runCatching {
            execCommand(sandboxId, lastTb, probeCmd, timeoutSec = 15, apiKey = apiKey, apiUrl = apiUrl)
        }.getOrNull()
        if (probeRes != null && probeRes.toolboxBaseUrl.isNotBlank()) {
            lastTb = probeRes.toolboxBaseUrl
        }
        if (probeRes == null || probeRes.output.contains("__ADAM_VM_MISSING__")) {
            syncedFileHashes.remove(sandboxId)
            lastConfirmedSyncAt.remove(sandboxId)
            val fullPlan = computeDeltaSyncPlan(
                sandboxId = sandboxId,
                projectId = projectId,
                files = files,
                deletedPaths = explicitDeleted,
                forceFull = true,
            )
            deltaFiles = fullPlan.first
            delClean = fullPlan.second
            nextHashes = fullPlan.third
        }
    }

    if (deltaFiles.isEmpty() && delClean.isEmpty()) {
        commitSyncedHashes(nextHashes, delClean)
        val tbOut = lastTb ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
        return DaytonaSyncOutcome(tbOut, emptyList(), 0)
    }

    val needPrep = !partialSync && (forceFull || syncedFileHashes[sandboxId]?.first != projectId)
    val cmds = mutableListOf<String>()
    if (needPrep) {
        val prepCmd = if (projectId.isNotBlank()) {
            val pidB64 = toB64(projectId)
            listOf(
                "mkdir -p \"$appDir\"",
                "NEW_PID=\"\$(printf '%s' '$pidB64' | base64 -d)\"",
                "OLD_PID=\"\$(cat \"$appDir/.adam-project-id\" 2>/dev/null || echo '')\"",
                "if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$NEW_PID\" ]; then find \"$appDir\" -mindepth 1 -maxdepth 1 ! -name 'node_modules' -exec rm -rf {} +; rm -rf \"$appDir/node_modules/.vite\"; fi",
                "printf '%s' \"\$NEW_PID\" > \"$appDir/.adam-project-id\"",
            ).joinToString(" && ")
        } else {
            "mkdir -p \"$appDir\""
        }
        cmds.add(prepCmd)
    }

    delClean.forEach { cmds.add("rm -f \"$appDir/\"${shellQuote(it)}") }

    val totalDeltaChars = deltaFiles.sumOf { it.second.length }
    val hasBinaryDataUri = deltaFiles.any { (cleanPath, content) ->
        isBinaryMediaDataUri(cleanPath, content)
    }
    var compressedSucceeded = false
    if (hasBinaryDataUri || deltaFiles.size >= 2 || totalDeltaChars > 1200) {
        val expandedAppDir = appDir.replace("\$HOME", "~")
        val bundleChunks = mutableListOf<JSONArray>()
        var currentArr = JSONArray()
        var currentChunkChars = 0
        for ((cleanPath, content) in deltaFiles) {
            val entry = JSONObject().put("p", cleanPath)
            val estChars: Int
            if (isBinaryMediaDataUri(cleanPath, content)) {
                val rawB64 = content.substringAfter(";base64,", "").replace(Regex("\\s+"), "")
                entry.put("b", rawB64)
                estChars = rawB64.length + cleanPath.length + 16
            } else {
                entry.put("c", content)
                estChars = content.length + cleanPath.length + 16
            }
            if (currentArr.length() > 0 && (currentArr.length() >= 60 || currentChunkChars + estChars > 160_000)) {
                bundleChunks.add(currentArr)
                currentArr = JSONArray()
                currentChunkChars = 0
            }
            currentArr.put(entry)
            currentChunkChars += estChars
        }
        if (currentArr.length() > 0) bundleChunks.add(currentArr)

        val pyApplyScript = """
import base64, gzip, json, os, sys
app_dir = os.environ.get('ADAM_APP_DIR') or os.path.expanduser(${JSONObject.quote(expandedAppDir)})
items = json.loads(gzip.decompress(base64.b64decode(sys.stdin.read().strip())).decode('utf-8'))
for it in items:
    rel = it['p'].replace('\\\\', '/').lstrip('/')
    if not rel or '..' in rel.split('/'):
        continue
    target = os.path.join(app_dir, rel)
    os.makedirs(os.path.dirname(target) or app_dir, exist_ok=True)
    if 'b' in it:
        data = base64.b64decode(it['b'])
    else:
        data = it['c'].encode('utf-8')
    with open(target, 'wb') as f:
        f.write(data)
""".trimIndent()
        val pyApplyB64 = toB64(pyApplyScript)
        compressedSucceeded = true
        for (chunkArr in bundleChunks) {
            coroutineContext.ensureActive()
            val gzB64 = gzipCompressToBase64(chunkArr.toString().toByteArray(StandardCharsets.UTF_8))
            val prepPrefix = if (cmds.isNotEmpty() && cmds.sumOf { it.length } + gzB64.length < 95_000) {
                val joined = cmds.joinToString(" && ")
                cmds.clear()
                "$joined && "
            } else {
                ""
            }
            if (gzB64.length <= 90_000) {
                if (cmds.isNotEmpty()) {
                    val prepRes = execCommand(sandboxId, lastTb, cmds.joinToString(" && "), apiKey = apiKey, apiUrl = apiUrl)
                    lastTb = prepRes.toolboxBaseUrl
                    if (prepRes.exitCode != 0) throw IllegalStateException("Gagal sync ke Daytona: ${prepRes.output}")
                    cmds.clear()
                }
                val uploadCmd = "${prepPrefix}export ADAM_APP_DIR=\"$appDir\"; command -v python3 >/dev/null 2>&1 || exit 127; printf '%s' '$pyApplyB64' | base64 -d > /tmp/adam-apply.py && printf '%s' '$gzB64' | python3 /tmp/adam-apply.py && rm -f /tmp/adam-apply.py"
                val res = execCommand(sandboxId, lastTb, uploadCmd, apiKey = apiKey, apiUrl = apiUrl)
                lastTb = res.toolboxBaseUrl
                if (res.exitCode == 127) {
                    compressedSucceeded = false
                    break
                }
                if (res.exitCode != 0) {
                    throw IllegalStateException("Gagal sync ke Daytona: ${res.output}")
                }
            } else {
                val tmpGz = "/tmp/adam-up-${(10000..99999).random()}.gz.b64"
                val initPrefix = if (cmds.isNotEmpty()) {
                    val joined = cmds.joinToString(" && ")
                    cmds.clear()
                    "$joined && "
                } else {
                    prepPrefix
                }
                val initRes = execCommand(
                    sandboxId,
                    lastTb,
                    "${initPrefix}command -v python3 >/dev/null 2>&1 || exit 127; rm -f $tmpGz && : > $tmpGz",
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                )
                lastTb = initRes.toolboxBaseUrl
                if (initRes.exitCode == 127) {
                    compressedSucceeded = false
                    break
                }
                if (initRes.exitCode != 0) {
                    throw IllegalStateException("Gagal sync ke Daytona: ${initRes.output}")
                }
                var off = 0
                while (off < gzB64.length) {
                    coroutineContext.ensureActive()
                    val piece = gzB64.substring(off, minOf(gzB64.length, off + 85_000))
                    val appendRes = execCommand(
                        sandboxId,
                        lastTb,
                        "printf '%s' '$piece' >> $tmpGz",
                        apiKey = apiKey,
                        apiUrl = apiUrl,
                    )
                    lastTb = appendRes.toolboxBaseUrl
                    if (appendRes.exitCode != 0) {
                        runCatching { execCommand(sandboxId, lastTb, "rm -f $tmpGz", apiKey = apiKey, apiUrl = apiUrl) }
                        throw IllegalStateException("Gagal sync chunk ke Daytona: ${appendRes.output}")
                    }
                    off += 85_000
                }
                val applyRes = execCommand(
                    sandboxId,
                    lastTb,
                    "export ADAM_APP_DIR=\"$appDir\"; printf '%s' '$pyApplyB64' | base64 -d > /tmp/adam-apply.py && python3 /tmp/adam-apply.py < $tmpGz && rm -f $tmpGz /tmp/adam-apply.py",
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                )
                lastTb = applyRes.toolboxBaseUrl
                if (applyRes.exitCode != 0) {
                    runCatching { execCommand(sandboxId, lastTb, "rm -f $tmpGz /tmp/adam-apply.py", apiKey = apiKey, apiUrl = apiUrl) }
                    throw IllegalStateException("Gagal menerapkan sync ke Daytona: ${applyRes.output}")
                }
            }
        }
    }

    if (!compressedSucceeded) {
        if (cmds.isEmpty()) {
            cmds.add("mkdir -p \"$appDir\"")
        }
        for ((cleanPath, content) in deltaFiles) {
            val b64 = if (isBinaryMediaDataUri(cleanPath, content)) {
                content.substringAfter(";base64,", "").replace(Regex("\\s+"), "")
            } else {
                toB64(content)
            }
            val targetExpr = "\"$appDir/\"${shellQuote(cleanPath)}"
            val relDir = if (cleanPath.contains('/')) cleanPath.substringBeforeLast('/') else ""
            val dirExpr = if (relDir.isNotBlank()) "\"$appDir/\"${shellQuote(relDir)}" else "\"$appDir\""
            if (b64.length <= 75_000) {
                cmds.add("mkdir -p $dirExpr && printf '%s' '$b64' | base64 -d > $targetExpr")
            } else {
                val tmp = "/tmp/adam-up-${(10000..99999).random()}.b64"
                cmds.add("mkdir -p $dirExpr && rm -f $tmp")
                var off = 0
                while (off < b64.length) {
                    val chunk = b64.substring(off, minOf(b64.length, off + 75_000))
                    cmds.add("printf '%s' '$chunk' >> $tmp")
                    off += 75_000
                }
                cmds.add("base64 -d $tmp > $targetExpr && rm -f $tmp")
            }
        }
    }

    var currentBatch = StringBuilder()
    for (cmd in cmds) {
        coroutineContext.ensureActive()
        if (currentBatch.isNotEmpty() && currentBatch.length + cmd.length > 85_000) {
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
    commitSyncedHashes(nextHashes, delClean)
    val tbOut = lastTb ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    return DaytonaSyncOutcome(
        toolboxBaseUrl = tbOut,
        deltaPaths = deltaFiles.map { it.first },
        deletedPathsCount = delClean.size,
    )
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

internal fun collectCriticalVmPaths(
    spec: DetectedTopologySpec,
    files: List<Pair<String, String>>,
): List<String> {
    val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
    val critical = LinkedHashSet<String>()
    if ("package.json" in normPaths) critical.add("package.json")
    if (spec.frontendDir != "." && "${spec.frontendDir}/package.json" in normPaths) {
        critical.add("${spec.frontendDir}/package.json")
    }
    if ("requirements.txt" in normPaths) critical.add("requirements.txt")
    val beDir = spec.backendDir
    if (!beDir.isNullOrBlank() && beDir != ".") {
        if ("$beDir/package.json" in normPaths) critical.add("$beDir/package.json")
        if ("$beDir/requirements.txt" in normPaths) critical.add("$beDir/requirements.txt")
    }
    val feHtml = if (spec.frontendDir == ".") "index.html" else "${spec.frontendDir}/index.html"
    if (feHtml in normPaths) critical.add(feHtml)
    return critical.toList()
}

internal fun isFatalUnrecoverableBuildFailure(output: String): Boolean {
    if (output.isBlank()) return false
    if (output.contains("__ADAM_MISSING_ENTRY__")) return true
    if (output.contains("Could not resolve entry module", ignoreCase = true)) return true
    if (Regex("""ENOENT.*\b(package\.json|index\.html)\b""", RegexOption.IGNORE_CASE).containsMatchIn(output)) return true
    return false
}

internal suspend fun DaytonaClient.ensureCriticalVmFilesSynced(
    sandboxId: String,
    toolboxBaseUrl: String?,
    spec: DetectedTopologySpec,
    files: List<Pair<String, String>>,
    deletedPaths: List<String> = emptyList(),
    appDir: String = "\$HOME/adam-app",
    projectId: String = "",
    apiKey: String,
    apiUrl: String?,
): Triple<Boolean, String, String> {
    val criticalPaths = collectCriticalVmPaths(spec, files)
    var nextTb = toolboxBaseUrl
    if (criticalPaths.isEmpty()) {
        return Triple(true, nextTb ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl), "")
    }
    val quotedList = criticalPaths.joinToString(" ") { shellQuote(it) }
    val checkCmd = """
MISSING=""
for rel in $quotedList; do
  if [ ! -f "$appDir/${'$'}rel" ]; then
    MISSING="${'$'}{MISSING}${'$'}{MISSING:+, }${'$'}rel"
  fi
done
if [ -n "${'$'}MISSING" ]; then
  echo "__ADAM_VM_CRITICAL_MISSING__:${'$'}MISSING"
else
  echo "__ADAM_VM_CRITICAL_OK__"
fi
""".trimIndent()

    val res1 = runCatching {
        execCommand(sandboxId, nextTb, checkCmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    }.getOrNull()
    if (res1 != null && res1.toolboxBaseUrl.isNotBlank()) {
        nextTb = res1.toolboxBaseUrl
    }
    val needsRecovery = res1 == null || res1.exitCode != 0 || res1.output.contains("__ADAM_VM_CRITICAL_MISSING__")
    if (!needsRecovery) {
        return Triple(true, nextTb ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl), "")
    }

    syncedFileHashes.remove(sandboxId)
    nextTb = syncFiles(
        sandboxId = sandboxId,
        toolboxBaseUrl = nextTb,
        files = files,
        deletedPaths = deletedPaths,
        allowEmpty = deletedPaths.isNotEmpty(),
        appDir = appDir,
        projectId = projectId,
        forceFull = true,
        apiKey = apiKey,
        apiUrl = apiUrl,
    )
    val res2 = runCatching {
        execCommand(sandboxId, nextTb, checkCmd, timeoutSec = 20, apiKey = apiKey, apiUrl = apiUrl)
    }.getOrNull()
    if (res2 != null && res2.toolboxBaseUrl.isNotBlank()) {
        nextTb = res2.toolboxBaseUrl
    }
    val stillMissing = res2 == null || res2.exitCode != 0 || res2.output.contains("__ADAM_VM_CRITICAL_MISSING__")
    if (stillMissing) {
        val missingList = res2?.output
            ?.substringAfter("__ADAM_VM_CRITICAL_MISSING__:", "")
            ?.lineSequence()
            ?.firstOrNull()
            ?.trim()
            ?.ifBlank { null }
            ?: criticalPaths.joinToString(", ")
        return Triple(
            false,
            nextTb,
            "Sinkronisasi VM tidak lengkap: file penting tidak ditemukan di $appDir ($missingList). Jalankan Sync atau Pull lalu Deploy ulang.",
        )
    }
    return Triple(true, nextTb, "Auto-recovery: file proyek penting disinkronkan ulang ke Daytona VM.")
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
        val spec = detectWorkspaceTopology(files)
        val (criticalOk, verifiedTb, criticalNote) = ensureCriticalVmFilesSynced(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            spec = spec,
            files = files,
            deletedPaths = deletedPaths,
            appDir = appDir,
            projectId = projectId,
            apiKey = apiKey,
            apiUrl = apiUrl,
        )
        tb = verifiedTb
        if (!criticalOk) {
            return DaytonaDeployResult(
                ok = false,
                sandboxId = sbId,
                message = "Sinkronisasi file VM gagal (${spec.summary}).",
                output = criticalNote,
            )
        }
        val pkgContent = files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == "package.json" }?.second.orEmpty()
        val normPaths = files.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
        val apiPort = detectPreferredBackendPort(files, spec, port)

        val (instOk, installOutput) = installDependenciesForTopology(sbId, tb, spec, files, apiKey, apiUrl)
        if (!instOk) {
            return DaytonaDeployResult(
                ok = false,
                sandboxId = sbId,
                message = "Install dependencies gagal di Daytona (${spec.summary}).",
                output = listOf(criticalNote, installOutput).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }

        val pathBootstrap = VM_PATH_BOOTSTRAP
        val feDirExpr = if (spec.frontendDir == ".") appDir else "$appDir/${spec.frontendDir}"
        val isViteSpaOnly = spec.topology == WorkspaceRuntimeTopology.VITE_SPA
        var usePreviewBundleServer = false
        var buildNote = criticalNote
        if (isViteSpaOnly && preferBundle) {
            val srcSignature = contentSha256Hex(
                files.sortedBy { it.first }.joinToString("\n") { "${it.first}:${contentSha256Hex(it.second)}" }
            )
            val fePkgPath = if (spec.frontendDir == ".") "package.json" else "${spec.frontendDir}/package.json"
            val feHtmlPath = if (spec.frontendDir == ".") "index.html" else "${spec.frontendDir}/index.html"
            val fePkgContent = files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == fePkgPath }?.second.orEmpty()
            val feBuildScript = runCatching {
                JSONObject(fePkgContent).optJSONObject("scripts")?.optString("build").orEmpty().trim()
            }.getOrDefault("")
            val hasCustomNonViteBuild = feBuildScript.isNotBlank() &&
                !Regex("""\bvite\b""", RegexOption.IGNORE_CASE).containsMatchIn(feBuildScript)
            val runBuildBranch = if (hasCustomNonViteBuild) {
                "npm run build 2>&1"
            } else {
                """
if [ ! -f ./node_modules/vite/bin/vite.js ] && [ ! -f ../node_modules/vite/bin/vite.js ]; then
  NODE_ENV=development npm install --no-save --include=dev --no-audit --no-fund --legacy-peer-deps vite@^6.2.0 2>&1 || true
fi
if [ -f ./node_modules/vite/bin/vite.js ]; then
  node ./node_modules/vite/bin/vite.js build --logLevel warn 2>&1
elif [ -L ./node_modules/.bin/vite ] && [ -x ./node_modules/.bin/vite ]; then
  ./node_modules/.bin/vite build --logLevel warn 2>&1
elif [ -f ../node_modules/vite/bin/vite.js ]; then
  node ../node_modules/vite/bin/vite.js build --logLevel warn 2>&1
elif [ -L ../node_modules/.bin/vite ] && [ -x ../node_modules/.bin/vite ]; then
  ../node_modules/.bin/vite build --logLevel warn 2>&1
else
  npx --yes vite@^6.2.0 build --logLevel warn 2>&1
fi
""".trimIndent()
            }
            val pkgGuard = if (fePkgPath in normPaths) {
                "if [ ! -f package.json ]; then echo \"__ADAM_MISSING_ENTRY__: package.json tidak ditemukan di $feDirExpr\"; exit 1; fi"
            } else {
                ":"
            }
            val htmlGuard = if (feHtmlPath in normPaths) {
                "if [ ! -f index.html ]; then echo \"__ADAM_MISSING_ENTRY__: index.html tidak ditemukan di $feDirExpr\"; exit 1; fi"
            } else {
                ":"
            }
            val buildCmd = """
$pathBootstrap
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_update_notifier=false
cd $feDirExpr || exit 1
$pkgGuard
$htmlGuard
OLD_DIST_HASH="$(cat .adam-dist-hash 2>/dev/null || echo '')"
if [ -f dist/index.html ] && [ "${'$'}OLD_DIST_HASH" = "$srcSignature" ]; then
  echo "__ADAM_VITE_PREVIEW__ (cache valid)"
  exit 0
fi
$runBuildBranch
BUILD_EC=${'$'}?
if [ "${'$'}BUILD_EC" -eq 0 ]; then
  printf '%s' "$srcSignature" > .adam-dist-hash
  echo "__ADAM_VITE_PREVIEW__"
fi
""".trimIndent()
            val buildRes = execCommandResilient(sbId, tb, buildCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
            tb = buildRes.toolboxBaseUrl
            if (buildRes.output.contains("__ADAM_VITE_PREVIEW__")) {
                usePreviewBundleServer = true
                buildNote = listOf(criticalNote, "Mode Fast Bundle (vite build + preview)")
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
            } else {
                val cleanedLines = buildRes.output
                    .lineSequence()
                    .map { it.trimEnd() }
                    .filter { line ->
                        val trimmed = line.trim()
                        trimmed.isNotEmpty() &&
                            !trimmed.startsWith("npm notice", ignoreCase = true) &&
                            trimmed != "__ADAM_VITE_DEV_FALLBACK__" &&
                            trimmed != "__ADAM_VITE_PREVIEW__"
                    }
                    .map { line -> line.replace("__ADAM_MISSING_ENTRY__:", "").trimStart() }
                    .toList()
                val conciseSummary = cleanedLines.take(8).joinToString("\n").take(500)
                if (isFatalUnrecoverableBuildFailure(buildRes.output)) {
                    return DaytonaDeployResult(
                        ok = false,
                        sandboxId = sbId,
                        message = "Deploy gagal: entry/manifest proyek (index.html / package.json) tidak ditemukan di Daytona VM.",
                        output = listOf(criticalNote, installOutput, conciseSummary).filter { it.isNotBlank() }.joinToString("\n"),
                    )
                }
                val fallbackSummary = if (conciseSummary.isNotBlank()) {
                    "Fast Bundle dilewati (beralih ke Live Dev Server):\n$conciseSummary"
                } else {
                    "Fast Bundle dilewati — menjalankan Live Dev Server."
                }
                buildNote = listOf(criticalNote, fallbackSummary).filter { it.isNotBlank() }.joinToString("\n")
            }
        }

        val fePrefix = if (spec.frontendDir == ".") "" else "${spec.frontendDir}/"
        val feViteConfig = listOf("vite.config.ts", "vite.config.js", "vite.config.mts", "vite.config.mjs")
            .firstNotNullOfOrNull { cfg -> files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == "$fePrefix$cfg" }?.second }
            .orEmpty()
        val hasViteProxyConfigured = feViteConfig.contains("proxy")
        val defaultViteProxySnippet = if (spec.hasBackend && spec.hasFrontend && !hasViteProxyConfigured) {
            "proxy: { " +
                "'/api': { target: 'http://127.0.0.1:$apiPort', changeOrigin: true }, " +
                "'/ws': { target: 'http://127.0.0.1:$apiPort', ws: true, changeOrigin: true }, " +
                "'/socket.io': { target: 'http://127.0.0.1:$apiPort', ws: true, changeOrigin: true }, " +
                "'/auth': { target: 'http://127.0.0.1:$apiPort', changeOrigin: true }, " +
                "'/graphql': { target: 'http://127.0.0.1:$apiPort', changeOrigin: true }, " +
                "'/health': { target: 'http://127.0.0.1:$apiPort', changeOrigin: true } " +
                "}, "
        } else {
            ""
        }

        val vitePreviewNodeRunner = "import { pathToFileURL } from 'node:url'; import path from 'node:path'; import fs from 'node:fs'; " +
            "const viteMod = fs.existsSync('node_modules/vite/dist/node/index.js') ? 'node_modules/vite/dist/node/index.js' : '../node_modules/vite/dist/node/index.js'; " +
            "const { preview } = await import(pathToFileURL(path.resolve(viteMod)).href); " +
            "const s = await preview({ preview: { host: '0.0.0.0', port: $port, strictPort: true, allowedHosts: true } }); " +
            "s.printUrls?.(); console.log('Preview ready on :$port');"

        val viteDevNodeRunner = "import { pathToFileURL } from 'node:url'; import path from 'node:path'; import fs from 'node:fs'; " +
            "const viteMod = fs.existsSync('node_modules/vite/dist/node/index.js') ? 'node_modules/vite/dist/node/index.js' : '../node_modules/vite/dist/node/index.js'; " +
            "const { createServer } = await import(pathToFileURL(path.resolve(viteMod)).href); " +
            "const s = await createServer({ server: { host: '0.0.0.0', port: $port, strictPort: true, allowedHosts: true, $defaultViteProxySnippet} }); " +
            "await s.listen(); s.printUrls?.();"

        val beDirExpr = when (val b = spec.backendDir) {
            null, "." -> appDir
            else -> "$appDir/$b"
        }
        val beEntry = spec.backendEntry ?: "server/index.js"
        val beStartDev = when {
            spec.isPolyglotPythonBackend ->
                "cd $beDirExpr && if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $beEntry --host 127.0.0.1 --port $apiPort --reload; " +
                    "else exec python3 -m uvicorn $beEntry --host 127.0.0.1 --port $apiPort --reload; fi"
            beEntry.endsWith(".ts", ignoreCase = true) || beEntry.endsWith(".mts", ignoreCase = true) ->
                "cd $beDirExpr && export PORT=$apiPort API_PORT=$apiPort && sh -c 'if [ -x ./node_modules/.bin/tsx ]; then exec ./node_modules/.bin/tsx \"\$1\"; elif [ -x ../node_modules/.bin/tsx ]; then exec ../node_modules/.bin/tsx \"\$1\"; elif command -v tsx >/dev/null 2>&1; then exec tsx \"\$1\"; else exec npx --yes tsx \"\$1\"; fi' _ $beEntry"
            else -> {
                val bePkgPath = if (spec.backendDir == null || spec.backendDir == ".") "package.json" else "${spec.backendDir}/package.json"
                val bePkg = files.firstOrNull { it.first.replace('\\', '/').trimStart('/') == bePkgPath }?.second.orEmpty()
                if (bePkg.contains("\"dev\"") && spec.backendDir != null && spec.backendDir != ".") {
                    "cd $beDirExpr && export PORT=$apiPort API_PORT=$apiPort && exec npm run dev"
                } else {
                    "cd $beDirExpr && export PORT=$apiPort API_PORT=$apiPort && exec node $beEntry"
                }
            }
        }
        val feDevCmd = "cd $feDirExpr && export npm_config_update_notifier=false && export API_PORT=$apiPort BACKEND_PORT=$apiPort && " +
            "if [ -f ./node_modules/vite/dist/node/index.js ] || [ -f ../node_modules/vite/dist/node/index.js ]; then exec node --input-type=module -e ${shellQuote(viteDevNodeRunner)}; " +
            "elif [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; " +
            "elif [ -f ./node_modules/vite/bin/vite.js ]; then exec node ./node_modules/vite/bin/vite.js --host 0.0.0.0 --port $port --strictPort; " +
            "elif [ -x ../node_modules/.bin/vite ]; then exec ../node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; " +
            "elif [ -f ../node_modules/vite/bin/vite.js ]; then exec node ../node_modules/vite/bin/vite.js --host 0.0.0.0 --port $port --strictPort; " +
            "else exec npx --yes vite@^6.2.0 --host 0.0.0.0 --port $port; fi"

        val rawRunExpr = when (spec.topology) {
            WorkspaceRuntimeTopology.PYTHON_FASTAPI -> {
                val pyModule = if ("app/main.py" in normPaths) "app.main:app" else "main:app"
                "if [ -x ./.venv/bin/uvicorn ]; then exec ./.venv/bin/uvicorn $pyModule --host 0.0.0.0 --port $port; " +
                    "else exec python3 -m uvicorn $pyModule --host 0.0.0.0 --port $port; fi"
            }
            WorkspaceRuntimeTopology.STATIC ->
                "if command -v python3 >/dev/null 2>&1; then exec python3 -m http.server $port --bind 0.0.0.0; else exec npx -y serve -l tcp://0.0.0.0:$port .; fi"
            WorkspaceRuntimeTopology.VITE_SPA -> if (usePreviewBundleServer) {
                "cd $feDirExpr && export npm_config_update_notifier=false && " +
                    "if [ -f ./node_modules/vite/dist/node/index.js ] || [ -f ../node_modules/vite/dist/node/index.js ]; then exec node --input-type=module -e ${shellQuote(vitePreviewNodeRunner)}; " +
                    "elif [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite preview --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -f ./node_modules/vite/bin/vite.js ]; then exec node ./node_modules/vite/bin/vite.js preview --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -d dist ] && command -v python3 >/dev/null 2>&1; then exec python3 -m http.server $port -d dist --bind 0.0.0.0; " +
                    "elif [ -x ../node_modules/.bin/vite ]; then exec ../node_modules/.bin/vite preview --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -f ../node_modules/vite/bin/vite.js ]; then exec node ../node_modules/vite/bin/vite.js preview --host 0.0.0.0 --port $port --strictPort; " +
                    "else exec npx --yes vite@^6.2.0 preview --host 0.0.0.0 --port $port --strictPort; fi"
            } else {
                "cd $feDirExpr && export npm_config_update_notifier=false && " +
                    "if [ -f ./node_modules/vite/dist/node/index.js ] || [ -f ../node_modules/vite/dist/node/index.js ]; then exec node --input-type=module -e ${shellQuote(viteDevNodeRunner)}; " +
                    "elif [ -x ./node_modules/.bin/vite ]; then exec ./node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -f ./node_modules/vite/bin/vite.js ]; then exec node ./node_modules/vite/bin/vite.js --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -x ../node_modules/.bin/vite ]; then exec ../node_modules/.bin/vite --host 0.0.0.0 --port $port --strictPort; " +
                    "elif [ -f ../node_modules/vite/bin/vite.js ]; then exec node ../node_modules/vite/bin/vite.js --host 0.0.0.0 --port $port --strictPort; " +
                    "else exec npx --yes vite@^6.2.0 --host 0.0.0.0 --port $port; fi"
            }
            WorkspaceRuntimeTopology.NEXTJS ->
                "if [ -x ./node_modules/.bin/next ]; then exec ./node_modules/.bin/next dev -H 0.0.0.0 -p $port; else exec npx --yes next dev -H 0.0.0.0 -p $port; fi"
            WorkspaceRuntimeTopology.ASTRO ->
                "if [ -x ./node_modules/.bin/astro ]; then exec ./node_modules/.bin/astro dev --host 0.0.0.0 --port $port; else exec npx --yes astro dev --host 0.0.0.0 --port $port; fi"
            WorkspaceRuntimeTopology.FULLSTACK_VITE_EXPRESS,
            WorkspaceRuntimeTopology.MULTI_FOLDER_FULLSTACK ->
                "($beStartDev) & BE_PID=\$!; ($feDevCmd) & FE_PID=\$!; trap 'pkill -P \$BE_PID \$FE_PID >/dev/null 2>&1 || true; kill \$BE_PID \$FE_PID >/dev/null 2>&1 || true' TERM INT; wait \$FE_PID; EC=\$?; pkill -P \$BE_PID >/dev/null 2>&1 || true; kill \$BE_PID >/dev/null 2>&1 || true; exit \$EC"
            WorkspaceRuntimeTopology.NODE_API -> if (pkgContent.contains("\"dev\"")) {
                "export PORT=$port HOST=0.0.0.0 API_PORT=$port && exec npm run dev"
            } else if (beEntry.endsWith(".ts", ignoreCase = true) || beEntry.endsWith(".mts", ignoreCase = true)) {
                "export PORT=$port HOST=0.0.0.0 && if [ -x ./node_modules/.bin/tsx ]; then exec ./node_modules/.bin/tsx $beEntry; elif command -v tsx >/dev/null 2>&1; then exec tsx $beEntry; else exec npx --yes tsx $beEntry; fi"
            } else {
                "export PORT=$port HOST=0.0.0.0 && exec node $beEntry"
            }
        }
        val runExpr = buildSafeEnvLoaderSnippet(spec.backendDir) + "\n" + rawRunExpr

        val probeExpr = buildLocalHttpProbe(port)
        val warmupExpr = if (isViteSpaOnly && !usePreviewBundleServer) {
            "if command -v curl >/dev/null 2>&1; then curl -fsS -m 10 http://127.0.0.1:$port/src/main.tsx >/dev/null 2>&1 || curl -fsS -m 10 http://127.0.0.1:$port/src/main.jsx >/dev/null 2>&1 || true; fi"
        } else {
            ":"
        }

        val startCmd = """
$pathBootstrap
cd $appDir
mkdir -p $appDir/.adam-host
touch $appDir/.adam-host/stop.flag
echo "dev" > $appDir/.adam-host/mode
for pf in $appDir/.adam-host/supervisor.pid $appDir/.adam-host/app.pid /tmp/adam-dev.pid; do
  if [ -f "${'$'}pf" ]; then
    OLD_PID="$(cat "${'$'}pf" 2>/dev/null || true)"
    if [ -n "${'$'}OLD_PID" ]; then
      pkill -TERM -P "${'$'}OLD_PID" >/dev/null 2>&1 || true
      kill -TERM -"${'$'}OLD_PID" "${'$'}OLD_PID" >/dev/null 2>&1 || true
      sleep 0.2
      pkill -KILL -P "${'$'}OLD_PID" >/dev/null 2>&1 || true
      kill -KILL -"${'$'}OLD_PID" "${'$'}OLD_PID" >/dev/null 2>&1 || true
    fi
    rm -f "${'$'}pf"
  fi
done
if command -v fuser >/dev/null 2>&1; then
  fuser -k $port/tcp >/dev/null 2>&1 || true
  ${if (spec.hasBackend && spec.hasFrontend) "fuser -k $apiPort/tcp >/dev/null 2>&1 || true" else ""}
elif command -v lsof >/dev/null 2>&1; then
  lsof -ti tcp:$port | xargs -r kill -9 >/dev/null 2>&1 || true
  ${if (spec.hasBackend && spec.hasFrontend) "lsof -ti tcp:$apiPort | xargs -r kill -9 >/dev/null 2>&1 || true" else ""}
elif command -v ss >/dev/null 2>&1; then
  ss -tlnp 2>/dev/null | grep -E ":$port\b${if (spec.hasBackend && spec.hasFrontend) "|:$apiPort\b" else ""}" | sed -n 's/.*pid=\([0-9]\+\).*/\1/p' | xargs -r kill -9 >/dev/null 2>&1 || true
fi
rm -f /tmp/adam-dev.log
if command -v setsid >/dev/null 2>&1; then
  setsid nohup bash -lc ${shellQuote(runExpr)} > /tmp/adam-dev.log 2>&1 < /dev/null &
else
  nohup bash -lc ${shellQuote(runExpr)} > /tmp/adam-dev.log 2>&1 < /dev/null &
fi
DEV_PID=$!
echo "${'$'}DEV_PID" > /tmp/adam-dev.pid
for i in $(seq 1 75); do
  if ! kill -0 ${'$'}DEV_PID 2>/dev/null; then
    echo "Server process exited unexpectedly:"
    cat /tmp/adam-dev.log 2>/dev/null || true
    exit 1
  fi
  if ($probeExpr) >/dev/null 2>&1; then
    $warmupExpr
    if ! kill -0 ${'$'}DEV_PID 2>/dev/null; then
      echo "Server process exited unexpectedly:"
      cat /tmp/adam-dev.log 2>/dev/null || true
      exit 1
    fi
    echo "READY port=$port pid=${'$'}DEV_PID stack=${spec.summary} mode=${if (usePreviewBundleServer) "bundle" else "dev"}"
    tail -n 12 /tmp/adam-dev.log 2>/dev/null || true
    exit 0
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
                message = "Dev server gagal start di port $port (${spec.summary}).",
                output = listOf(installOutput, buildNote, startRes.output).filter { it.isNotBlank() }.joinToString("\n"),
            )
        }
        val (previewUrl, previewToken) = getPreviewUrl(sbId, port, apiKey, apiUrl)
        DaytonaDeployResult(
            ok = true,
            sandboxId = sbId,
            previewUrl = previewUrl,
            previewToken = previewToken,
            message = if (usePreviewBundleServer) {
                "Daytona Fast Bundle aktif di :$port (${spec.summary})"
            } else {
                "Daytona Live Dev aktif di :$port (${spec.summary})"
            },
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
    val cmd = """
        LOG_SHOWN=0
        if [ -f /tmp/adam-dev.log ]; then
          tail -n 80 /tmp/adam-dev.log
          LOG_SHOWN=1
        elif [ -f "${'$'}HOME/adam-app/.adam-host/host.log" ]; then
          tail -n 80 "${'$'}HOME/adam-app/.adam-host/host.log"
          LOG_SHOWN=1
        fi
        if [ -f /tmp/adam-tunnel.log ]; then
          echo ""
          echo "=== Cloudflare Tunnel Log ==="
          tail -n 20 /tmp/adam-tunnel.log
          LOG_SHOWN=1
        fi
        if [ "${'$'}LOG_SHOWN" -eq 0 ]; then
          echo 'Belum ada log dev server di /tmp/adam-dev.log atau ~/.adam-app/.adam-host/host.log'
        fi
    """.trimIndent()
    return execCommand(sandboxId, null, cmd, apiKey = apiKey, apiUrl = apiUrl)
}

private suspend fun DaytonaClient.pullFilesBatchFromVm(
    sandboxId: String,
    toolboxBaseUrl: String?,
    paths: List<String>,
    knownFileHashes: Map<String, String> = emptyMap(),
    apiKey: String,
    apiUrl: String?,
): Pair<List<Pair<String, String>>, String> {
    if (paths.isEmpty()) return emptyList<Pair<String, String>>() to (toolboxBaseUrl ?: "")
    var curTb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val out = mutableListOf<Pair<String, String>>()
    val chunkSize = if (knownFileHashes.isNotEmpty()) 250 else 80

    for (chunk in paths.chunked(chunkSize)) {
        coroutineContext.ensureActive()
        val specsJson = JSONArray().apply {
            chunk.forEach { p ->
                put(JSONObject().put("p", p).put("h", knownFileHashes[p] ?: ""))
            }
        }.toString()
        val specsGzB64 = gzipCompressToBase64(specsJson.toByteArray(StandardCharsets.UTF_8))
        val pyScript = """
import base64, gzip, hashlib, json, os
app_dir = os.environ.get('ADAM_APP_DIR') or os.path.expanduser('~/adam-app')
specs = json.loads(gzip.decompress(base64.b64decode('$specsGzB64')).decode('utf-8'))
changed = []
for item in specs:
    rel = (item.get('p') or '').replace('\\\\', '/').lstrip('/')
    known_h = item.get('h') or ''
    if not rel or '..' in rel.split('/'):
        continue
    full = os.path.join(app_dir, rel)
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
        if known_h and hashlib.sha256(raw).hexdigest() == known_h:
            continue
        changed.append({'p': rel, 'b': base64.b64encode(raw).decode('ascii')})
    except Exception:
        pass
if not changed:
    print('__ADAM_BATCH_EMPTY__')
else:
    gz = gzip.compress(json.dumps(changed, separators=(',', ':')).encode('utf-8'))
    print('__ADAM_BATCH_GZ_START__')
    print(base64.b64encode(gz).decode('ascii'))
    print('__ADAM_BATCH_GZ_END__')
""".trimIndent()
        val pyB64 = toB64(pyScript)
        val cmd = "export ADAM_APP_DIR=\"\$HOME/adam-app\"; command -v python3 >/dev/null 2>&1 || exit 127; printf '%s' '$pyB64' | base64 -d | python3 -"
        val res = runCatching {
            execCommand(sandboxId, curTb, cmd, timeoutSec = 90, apiKey = apiKey, apiUrl = apiUrl)
        }.getOrNull()

        if (res != null && res.exitCode == 0 && res.output.contains("__ADAM_BATCH_EMPTY__")) {
            curTb = res.toolboxBaseUrl
        } else if (res != null && res.exitCode == 0 && res.output.contains("__ADAM_BATCH_GZ_START__")) {
            curTb = res.toolboxBaseUrl
            val bodyB64 = res.output
                .substringAfter("__ADAM_BATCH_GZ_START__")
                .substringBefore("__ADAM_BATCH_GZ_END__")
                .trim()
            runCatching {
                val arr = JSONArray(String(gunzipFromBase64(bodyB64), StandardCharsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val p = obj.optString("p")
                    val b = obj.optString("b")
                    if (p.isNotBlank()) {
                        val decoded = if (b.isBlank()) "" else String(Base64.getMimeDecoder().decode(b), StandardCharsets.UTF_8)
                        out.add(p to decoded)
                    }
                }
            }
        } else if (res != null && res.exitCode == 0 && res.output.contains("__ADAM_BATCH_START__")) {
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
                if (content.length <= 200_000) {
                    val expectedH = knownFileHashes[p]
                    if (expectedH.isNullOrBlank() || contentSha256Hex(content) != expectedH) {
                        out.add(p to content)
                    }
                }
            }
        }
    }
    return out to curTb
}

internal suspend fun DaytonaClient.pullTreeAndFilesImpl(
    sandboxId: String,
    toolboxBaseUrl: String? = null,
    maxFiles: Int = 500,
    knownFileHashes: Map<String, String> = emptyMap(),
    apiKey: String,
    apiUrl: String? = null,
): Result<Pair<List<String>, List<Pair<String, String>>>> = suspendRunCatching {
    val tb = toolboxBaseUrl ?: resolveToolboxBaseUrl(sandboxId, apiKey, apiUrl)
    val (paths, nextTb) = listTree(sandboxId, tb, apiKey = apiKey, apiUrl = apiUrl)
    val syncable = paths
        .filter(::isSyncableTextPath)
        .sortedWith(compareBy<String> { if (prioritySyncRegex.containsMatchIn(it)) 0 else 1 }.thenBy { it })
    val targets = if (maxFiles > 0) syncable.take(maxFiles) else syncable
    val (pulled, _) = pullFilesBatchFromVm(sandboxId, nextTb, targets, knownFileHashes, apiKey, apiUrl)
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
    overwrite: Boolean = false,
    designArchetype: String = "neutral",
    htmlLang: String = "id",
    apiKey: String,
    apiUrl: String? = null,
    onProgress: ((String) -> Unit)? = null,
): DaytonaCloneResult {
    val safeLang = com.adamstudio.workspace.domain.resolveHtmlLang(htmlLang)
    var ensuredSbId: String? = sandboxId
    return suspendRunCatching {
        val sbId = ensureSandbox(sandboxId, projectId, apiKey, apiUrl).getOrThrow().also { ensuredSbId = it }
        var tb = resolveToolboxBaseUrl(sbId, apiKey, apiUrl)
        val safePort = port.coerceIn(1024, 65535)
        val safeApiPort = if (safePort == 3001) 3002 else 3001
        val normTemplate = com.adamstudio.workspace.domain.WorkspaceEngine.normalizeTemplateId(template)
        val preset = com.adamstudio.workspace.domain.resolveDesignArchetypePreset(designArchetype)
        val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Emergent App"
        val slug = title.lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').ifBlank { "adam-emergent-app" }
        val safeExtraDeps = extraDependencies
            .map { it.trim() }
            .filter { it.matches(Regex("^[a-zA-Z0-9@/._^~>=<!-]+$")) }
        val extraDepsMapJson = JSONObject().apply {
            safeExtraDeps.forEach { raw ->
                val (name, ver) = com.adamstudio.workspace.domain.WorkspaceEngine.parseNpmPackageSpec(raw)
                if (name.isNotBlank()) put(name, ver)
            }
        }
        val extraDepsMapB64 = toB64(extraDepsMapJson.toString())
        val slugB64 = toB64(slug)
        val titleB64 = toB64(title)
        val pidB64 = toB64(projectId)
        val overwriteFlag = if (overwrite) "1" else "0"
        val installFlag = if (installDeps) "1" else "0"

        val patchPkgJs = """
const fs=require('fs');
const extra=JSON.parse(Buffer.from('$extraDepsMapB64','base64').toString('utf8'));
const slug=Buffer.from('$slugB64','base64').toString('utf8');
const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));
pkg.name=slug;
pkg.dependencies=Object.assign({},pkg.dependencies||{},extra);
fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');
""".trimIndent().replace("\n", "")
        val patchPkgB64 = toB64(patchPkgJs)

        val patchTsAliasJs = """
const fs=require('fs');
for (const f of ['tsconfig.app.json','tsconfig.json']) {
  if (!fs.existsSync(f)) continue;
  try {
    const raw=fs.readFileSync(f,'utf8').replace(/\/\*[\s\S]*?\*\//g,'').replace(/^\s*\/\/.*$/gm,'');
    const cfg=JSON.parse(raw);
    if (cfg.compilerOptions) {
      cfg.compilerOptions.baseUrl='.';
      cfg.compilerOptions.paths=Object.assign({},cfg.compilerOptions.paths||{},{'@/*':['./src/*']});
      fs.writeFileSync(f,JSON.stringify(cfg,null,2)+'\n');
    }
  } catch(_) {}
}
""".trimIndent().replace("\n", "")
        val patchTsAliasB64 = toB64(patchTsAliasJs)

        val patchViteHtmlB64 = toB64(
            com.adamstudio.workspace.domain.modernIndexHtml(
                title = title,
                description = "$title — aplikasi web modern dengan UI presisi, UX responsif, dan performa tinggi.",
                mountId = if (normTemplate == "vite-vanilla-ts") "app" else "root",
                entryScriptTag = """<script type="module" src="/src/${if (normTemplate == "vite-vanilla-ts") "main.ts" else "main.tsx"}"></script>""",
                designArchetype = preset.id,
                htmlLang = safeLang,
            )
        )
        val faviconSvgB64 = toB64(
            com.adamstudio.workspace.domain.defaultFaviconSvg(title, preset.id),
        )

        val modernCssTwB64 = toB64(
            com.adamstudio.workspace.domain.modernBaseStylesCss(
                includeTailwindDirectives = true,
                useTailwindV4 = true,
                designArchetype = preset.id,
            ),
        )
        val modernCssPlainB64 = toB64(
            com.adamstudio.workspace.domain.modernBaseStylesCss(
                includeTailwindDirectives = false,
                designArchetype = preset.id,
            ),
        )
        val viteConfigReactB64 = toB64(
            com.adamstudio.workspace.domain.modernViteReactConfigTs(safePort, apiProxyPort = null),
        )
        val viteConfigProxyB64 = toB64(
            com.adamstudio.workspace.domain.modernViteReactConfigTs(safePort, apiProxyPort = safeApiPort),
        )
        val uiKitB64Entries = buildList {
            add("src/lib/cn.ts" to toB64(com.adamstudio.workspace.domain.modernCnHelperTs()))
            add("src/hooks/useTheme.ts" to toB64(com.adamstudio.workspace.domain.modernThemeHookTs()))
            com.adamstudio.workspace.domain.modernUiPrimitivesMap().forEach { (p, c) ->
                add(p to toB64(c))
            }
        }
        val writeUiKitSnippet = buildString {
            appendLine("mkdir -p src/lib src/components/ui src/hooks public")
            appendLine("printf '%s' '$faviconSvgB64' | base64 -d > public/favicon.svg")
            uiKitB64Entries.forEach { (relPath, b64) ->
                appendLine("printf '%s' '$b64' | base64 -d > \"$relPath\"")
            }
        }.trimEnd()

        val gitignoreB64 = toB64("node_modules/\ndist/\nbuild/\n.next/\nout/\n.venv/\n__pycache__/\n.env\n.env.local\n.DS_Store\n")

        val commonHeader = """
set -e
export CI=true
export PATH="/usr/local/bin:${'$'}HOME/.local/bin:${'$'}HOME/.volta/bin:${'$'}HOME/.fnm/current/bin:${'$'}HOME/.npm-global/bin:${'$'}PATH"
if ! command -v node >/dev/null 2>&1; then
  for _nvm in "${'$'}HOME/.nvm/nvm.sh" "/usr/local/nvm/nvm.sh" "/root/.nvm/nvm.sh"; do
    if [ -s "${'$'}_nvm" ]; then . "${'$'}_nvm" >/dev/null 2>&1 || true; break; fi
  done
fi
APP_DIR="${'$'}HOME/adam-app"
STAGE_PARENT="${'$'}HOME/.adam-stages"
STAGE_NAME="adam-stage-${'$'}$"
STAGE_DIR="${'$'}STAGE_PARENT/${'$'}STAGE_NAME"
cleanup() { rm -rf "${'$'}STAGE_DIR"; }
trap cleanup EXIT
rm -rf "${'$'}STAGE_DIR"
mkdir -p "${'$'}APP_DIR" "${'$'}STAGE_PARENT"
cd "${'$'}STAGE_PARENT"
""".trimIndent()

        val finalizeStage = buildScaffoldFinalizeStageSnippet(overwrite = overwrite, pidB64 = pidB64)

        val npmInstallSnippet = buildSmartNpmInstallSnippet(installDeps = installDeps)

        val script = when (normTemplate) {
            "vite-vanilla-ts" -> """
$commonHeader
npx --yes create-vite@6 "${'$'}STAGE_NAME" --template vanilla-ts </dev/null
if [ ! -d "${'$'}STAGE_DIR" ]; then echo "create-vite gagal membuat ${'$'}STAGE_DIR"; exit 1; fi
cd "${'$'}STAGE_DIR"
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));pkg.scripts=Object.assign({},pkg.scripts,{dev:'vite --host 0.0.0.0 --port $safePort',build:'tsc --noEmit && vite build',preview:'vite preview --host 0.0.0.0 --port $safePort'});pkg.devDependencies=Object.assign({},pkg.devDependencies||{},{'@types/node':'^22.10.0'});fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$patchTsAliasB64' | base64 -d | node --input-type=commonjs -
cat > vite.config.ts <<'EOF'
import { defineConfig } from 'vite';
import path from 'path';

export default defineConfig({
  resolve: { alias: { '@': path.resolve(__dirname, './src') } },
  server: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
  preview: { host: '0.0.0.0', port: $safePort, allowedHosts: true },
});
EOF
mkdir -p public
printf '%s' '$faviconSvgB64' | base64 -d > public/favicon.svg
printf '%s' '$patchViteHtmlB64' | base64 -d > index.html
printf '%s' '$modernCssPlainB64' | base64 -d > src/style.css
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
$npmInstallSnippet
$finalizeStage
""".trimIndent()

            "nextjs-app" -> {
                val skipInstFlag = if (installDeps) "" else "--skip-install"
                """
$commonHeader
npx --yes create-next-app@15.1.7 "${'$'}STAGE_NAME" --ts --tailwind --eslint --app --src-dir --import-alias "@/*" --use-npm --no-git --yes $skipInstFlag </dev/null
if [ ! -d "${'$'}STAGE_DIR" ]; then echo "create-next-app gagal membuat ${'$'}STAGE_DIR"; exit 1; fi
cd "${'$'}STAGE_DIR"
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));const tw=String((pkg.devDependencies||{}).tailwindcss||(pkg.dependencies||{}).tailwindcss||'');const twm=/(^|[^0-9])4\./.test(tw)?'^3.0.1':'^2.6.0';pkg.dependencies=Object.assign({},pkg.dependencies||{},{'lucide-react':'^0.475.0',clsx:'^2.1.1','tailwind-merge':twm});fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
node --input-type=commonjs -e "const fs=require('fs');const title=Buffer.from('$titleB64','base64').toString('utf8');const p='src/app/layout.tsx';if(fs.existsSync(p)){let s=fs.readFileSync(p,'utf8');s=s.replace(/title:\s*['\"][^'\"]*['\"]/,'title: '+JSON.stringify(title)).replace(/lang=['\"][^'\"]*['\"]/,'lang=\"$safeLang\"');if(!s.includes('suppressHydrationWarning')){s=s.replace(/<html\b/,'<html suppressHydrationWarning');}fs.writeFileSync(p,s);}"
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
$writeUiKitSnippet
if [ "$installFlag" = "1" ] && [ -s package.json ]; then
  unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
  export npm_config_update_notifier=false
  if [ ! -d node_modules ] || [ ! -d node_modules/.bin ] || [ ! -d node_modules/lucide-react ] || [ ! -d node_modules/clsx ] || [ ! -d node_modules/tailwind-merge ] || [ "$(printf '%s' '$extraDepsMapB64' | base64 -d)" != "{}" ]; then
    (NODE_ENV=development npm install --include=dev --no-audit --no-fund --prefer-offline 2>&1 || NODE_ENV=development npm install --include=dev --no-audit --no-fund --legacy-peer-deps 2>&1) || exit 1
  fi
fi
$finalizeStage
""".trimIndent()
            }

            "fullstack-vite-express" -> """
$commonHeader
npx --yes create-vite@6 "${'$'}STAGE_NAME" --template react-ts </dev/null
if [ ! -d "${'$'}STAGE_DIR" ]; then echo "create-vite gagal membuat ${'$'}STAGE_DIR"; exit 1; fi
cd "${'$'}STAGE_DIR"
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));pkg.scripts=Object.assign({},pkg.scripts,{dev:'concurrently -k -n api,web \"npm:dev:api\" \"npm:dev:web\"','dev:web':'vite --host 0.0.0.0 --port $safePort','dev:api':'tsx watch server/index.ts',build:'tsc -p tsconfig.app.json --noEmit && vite build',start:'node --import tsx server/index.ts'});pkg.dependencies=Object.assign({},pkg.dependencies||{},{'lucide-react':'^0.475.0',clsx:'^2.1.1','tailwind-merge':'^3.0.1',express:'^4.21.1',cors:'^2.8.5'});pkg.devDependencies=Object.assign({},pkg.devDependencies||{},{'@tailwindcss/vite':'^4.1.0','@types/node':'^22.10.0','@types/express':'^4.17.21','@types/cors':'^2.8.17',concurrently:'^9.1.0',tsx:'^4.19.2',tailwindcss:'^4.1.0'});fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$patchTsAliasB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$viteConfigProxyB64' | base64 -d > vite.config.ts
printf '%s' '$modernCssTwB64' | base64 -d > src/index.css
$writeUiKitSnippet
mkdir -p server
cat > server/index.ts <<'EOF'
import express from 'express';
import cors from 'cors';

const app = express();
const apiPort = Number(process.env.API_PORT || $safeApiPort);
app.use(cors());
app.use(express.json({ limit: '2mb' }));
app.get('/api/health', (_req, res) => { res.json({ ok: true, service: '$slug', port: apiPort }); });
app.listen(apiPort, '0.0.0.0', () => console.log('API listening on :' + apiPort));
EOF
printf '%s' '$patchViteHtmlB64' | base64 -d > index.html
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
$npmInstallSnippet
$finalizeStage
""".trimIndent()

            "fullstack-vite-sqlite" -> """
$commonHeader
npx --yes create-vite@6 "${'$'}STAGE_NAME" --template react-ts </dev/null
if [ ! -d "${'$'}STAGE_DIR" ]; then echo "create-vite gagal membuat ${'$'}STAGE_DIR"; exit 1; fi
cd "${'$'}STAGE_DIR"
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));pkg.scripts=Object.assign({},pkg.scripts,{dev:'concurrently -k -n api,web \"npm:dev:api\" \"npm:dev:web\"','dev:web':'vite --host 0.0.0.0 --port $safePort','dev:api':'tsx watch server/index.ts',test:'vitest run',build:'tsc -p tsconfig.app.json --noEmit && vite build',start:'node --import tsx server/index.ts'});pkg.dependencies=Object.assign({},pkg.dependencies||{},{'lucide-react':'^0.475.0',clsx:'^2.1.1','tailwind-merge':'^3.0.1',express:'^4.21.1',cors:'^2.8.5','better-sqlite3':'^11.7.0'});pkg.devDependencies=Object.assign({},pkg.devDependencies||{},{'@tailwindcss/vite':'^4.1.0','@types/node':'^22.10.0','@types/express':'^4.17.21','@types/cors':'^2.8.17','@types/better-sqlite3':'^7.6.12',concurrently:'^9.1.0',tsx:'^4.19.2',vitest:'^2.1.8',tailwindcss:'^4.1.0'});fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$patchTsAliasB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$viteConfigProxyB64' | base64 -d > vite.config.ts
printf '%s' '$modernCssTwB64' | base64 -d > src/index.css
$writeUiKitSnippet
mkdir -p server
cat > server/db.ts <<'EOF'
import Database from 'better-sqlite3';
import path from 'path';

export interface ItemRow {
  id: number;
  title: string;
  done: number;
  created_at: string;
}

export function createDb(dbPath = process.env.SQLITE_PATH || path.join(process.cwd(), 'data.sqlite')) {
  const db = new Database(dbPath);
  db.pragma('journal_mode = WAL');
  db.exec(`
    CREATE TABLE IF NOT EXISTS items (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      title TEXT NOT NULL,
      done INTEGER NOT NULL DEFAULT 0,
      created_at TEXT NOT NULL DEFAULT (datetime('now'))
    );
  `);
  return db;
}
EOF
cat > server/index.ts <<'EOF'
import express from 'express';
import cors from 'cors';
import { createDb, ItemRow } from './db';

export function buildApp(dbPath?: string) {
  const db = createDb(dbPath);
  const app = express();
  app.use(cors());
  app.use(express.json({ limit: '2mb' }));

  app.get('/api/health', (_req, res) => { res.json({ ok: true, service: '$slug', db: 'sqlite' }); });
  app.get('/api/items', (_req, res) => {
    const items = db.prepare('SELECT id, title, done, created_at FROM items ORDER BY id DESC').all() as ItemRow[];
    res.json({ items });
  });
  app.post('/api/items', (req, res) => {
    const title = String(req.body?.title || '').trim();
    if (!title) { res.status(400).json({ error: 'Title wajib diisi' }); return; }
    const info = db.prepare('INSERT INTO items (title) VALUES (?)').run(title);
    const created = db.prepare('SELECT id, title, done, created_at FROM items WHERE id = ?').get(info.lastInsertRowid) as ItemRow;
    res.status(201).json({ item: created });
  });
  app.delete('/api/items/:id', (req, res) => {
    const id = Number(req.params.id);
    if (!Number.isFinite(id)) { res.status(400).json({ error: 'ID tidak valid' }); return; }
    db.prepare('DELETE FROM items WHERE id = ?').run(id);
    res.json({ ok: true, id });
  });
  return { app, db };
}

const isMain = process.argv[1]?.endsWith('index.ts') || process.argv[1]?.endsWith('index.js');
if (isMain) {
  const apiPort = Number(process.env.API_PORT || $safeApiPort);
  const { app } = buildApp();
  app.listen(apiPort, '0.0.0.0', () => console.log('SQLite API listening on :' + apiPort));
}
EOF
cat > server/app.test.ts <<'EOF'
import { describe, it, expect } from 'vitest';
import { buildApp } from './index';

describe('SQLite DB CRUD', () => {
  it('creates and lists items in memory sqlite', () => {
    const { db } = buildApp(':memory:');
    db.prepare('INSERT INTO items (title) VALUES (?)').run('Smoke test item');
    const rows = db.prepare('SELECT title FROM items').all() as Array<{ title: string }>;
    expect(rows.length).toBe(1);
    expect(rows[0].title).toBe('Smoke test item');
    db.close();
  });
});
EOF
printf '%s' '$patchViteHtmlB64' | base64 -d > index.html
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
$npmInstallSnippet
$finalizeStage
""".trimIndent()

            "node-express-api" -> """
$commonHeader
mkdir -p "${'$'}STAGE_DIR/src"
cd "${'$'}STAGE_DIR"
npm init -y >/dev/null 2>&1
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));pkg.type='module';pkg.scripts={dev:'tsx watch src/server.ts',build:'tsc',start:'node dist/server.js'};pkg.dependencies={express:'^4.21.1',cors:'^2.8.5'};pkg.devDependencies={'@types/cors':'^2.8.17','@types/express':'^4.17.21','@types/node':'^22.9.0',tsx:'^4.19.2',typescript:'^5.6.3'};fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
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
cat > src/server.ts <<'EOF'
import express from 'express';
import cors from 'cors';

const app = express();
const port = Number(process.env.PORT || $safePort);

app.use(cors());
app.use(express.json({ limit: '2mb' }));
app.get('/health', (_req, res) => { res.json({ ok: true, service: '$slug' }); });
app.listen(port, '0.0.0.0', () => console.log('Listening on ' + port));
EOF
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
$npmInstallSnippet
$finalizeStage
""".trimIndent()

            "python-fastapi" -> {
                val pyReqLines = (listOf("fastapi>=0.115.0", "uvicorn[standard]>=0.32.0", "pydantic>=2.9.0") + safeExtraDeps)
                    .distinct()
                    .joinToString("\n") + "\n"
                val pyReqB64 = toB64(pyReqLines)
                val pyMainB64 = toB64(
                    """from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

app = FastAPI(title="${title.replace("\"", "\\\"")}")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


@app.get("/health")
def health_check():
    return {"ok": True, "service": "$slug"}
"""
                )
                """
$commonHeader
mkdir -p "${'$'}STAGE_DIR/app"
cd "${'$'}STAGE_DIR"
printf '%s' '$pyReqB64' | base64 -d > requirements.txt
touch app/__init__.py
printf '%s' '$pyMainB64' | base64 -d > app/main.py
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
if [ "$installFlag" = "1" ]; then
  if command -v python3 >/dev/null 2>&1; then
    (python3 -m venv .venv && .venv/bin/pip install --no-cache-dir -r requirements.txt 2>&1) || pip3 install --no-cache-dir -r requirements.txt 2>&1 || exit 1
  else
    echo "python3 tidak ditemukan di Daytona VM" && exit 1
  fi
fi
$finalizeStage
""".trimIndent()
            }

            "remotion" -> {
                val remotionBaseFiles = com.adamstudio.workspace.domain.remotionTemplateFilesMap(
                    projectTitle = title,
                    port = safePort,
                    designArchetype = preset.id,
                    htmlLang = safeLang,
                    extraDependencies = emptyList(),
                )
                val remotionFiles = if (safeExtraDeps.isEmpty()) {
                    remotionBaseFiles
                } else {
                    com.adamstudio.workspace.domain.remotionTemplateFilesMap(
                        projectTitle = title,
                        port = safePort,
                        designArchetype = preset.id,
                        htmlLang = safeLang,
                        extraDependencies = safeExtraDeps,
                    )
                }
                val basePkgContent = remotionBaseFiles["package.json"].orEmpty()
                val fullPkgContent = remotionFiles["package.json"].orEmpty()
                val basePkgHash = if (basePkgContent.isNotBlank()) contentSha256Hex(basePkgContent) else ""
                val cacheKey = "remotion-${basePkgHash.take(12).ifBlank { "default" }}"
                val basePkgB64 = toB64(basePkgContent)
                val fullPkgB64 = toB64(fullPkgContent)
                val remotionInstallSnippet = buildRemotionCachedInstallSnippet(
                    installDeps = installDeps,
                    cacheKey = cacheKey,
                    basePkgHash = basePkgHash,
                    basePkgB64 = basePkgB64,
                    fullPkgB64 = fullPkgB64,
                    hasExtraDeps = safeExtraDeps.isNotEmpty(),
                )
                val writeRemotionSnippet = buildString {
                    appendLine("echo \"__ADAM_STAGE__: Menulis file konfigurasi Remotion…\"")
                    remotionFiles
                        .filter { (relPath, content) ->
                            !isBinaryMediaDataUri(relPath, content) &&
                                !relPath.startsWith("src/") &&
                                !relPath.startsWith("public/")
                        }
                        .forEach { (relPath, content) ->
                            val parentDir = relPath.substringBeforeLast('/', "")
                            if (parentDir.isNotBlank()) {
                                appendLine("mkdir -p \"$parentDir\"")
                            }
                            val b64 = toB64(content)
                            appendLine("printf '%s' '$b64' | base64 -d > \"$relPath\"")
                        }
                }.trimEnd()
                """
$commonHeader
mkdir -p "${'$'}STAGE_DIR"
cd "${'$'}STAGE_DIR"
$writeRemotionSnippet
$remotionInstallSnippet
echo "__ADAM_STAGE__: Menyelesaikan struktur workspace…"
$finalizeStage
""".trimIndent()
            }

            else -> """
$commonHeader
echo "__ADAM_STAGE__: Membuat kerangka proyek $normTemplate…"
npx --yes create-vite@6 "${'$'}STAGE_NAME" --template react-ts </dev/null
if [ ! -d "${'$'}STAGE_DIR" ]; then echo "create-vite gagal membuat ${'$'}STAGE_DIR"; exit 1; fi
cd "${'$'}STAGE_DIR"
node --input-type=commonjs -e "const fs=require('fs');const pkg=JSON.parse(fs.readFileSync('package.json','utf8'));pkg.scripts=Object.assign({},pkg.scripts,{dev:'vite --host 0.0.0.0 --port $safePort',build:'tsc -p tsconfig.app.json --noEmit && vite build',preview:'vite preview --host 0.0.0.0 --port $safePort'});pkg.dependencies=Object.assign({},pkg.dependencies||{},{'lucide-react':'^0.475.0',clsx:'^2.1.1','tailwind-merge':'^3.0.1'});pkg.devDependencies=Object.assign({},pkg.devDependencies||{},{'@tailwindcss/vite':'^4.1.0','@types/node':'^22.10.0',tailwindcss:'^4.1.0'});fs.writeFileSync('package.json',JSON.stringify(pkg,null,2)+'\n');"
printf '%s' '$patchPkgB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$patchTsAliasB64' | base64 -d | node --input-type=commonjs -
printf '%s' '$viteConfigReactB64' | base64 -d > vite.config.ts
printf '%s' '$modernCssTwB64' | base64 -d > src/index.css
$writeUiKitSnippet
printf '%s' '$patchViteHtmlB64' | base64 -d > index.html
printf '%s' '$gitignoreB64' | base64 -d > .gitignore
echo "__ADAM_STAGE__: Memasang dependensi npm…"
$npmInstallSnippet
echo "__ADAM_STAGE__: Menyelesaikan struktur workspace…"
$finalizeStage
""".trimIndent()
        }

        var lastProgressStage = ""
        var lastProgressEmitMs = 0L
        val execRes = execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = script,
            timeoutSec = 240,
            apiKey = apiKey,
            apiUrl = apiUrl,
            onProgressOutput = onProgress?.let { cb ->
                { liveOut ->
                    val stage = extractScaffoldProgressStage(liveOut)
                    val now = System.currentTimeMillis()
                    if (!stage.isNullOrBlank() && (stage != lastProgressStage || now - lastProgressEmitMs >= 1800L)) {
                        lastProgressStage = stage
                        lastProgressEmitMs = now
                        cb(stage)
                    }
                }
            },
        )
        tb = execRes.toolboxBaseUrl
        if (execRes.exitCode != 0) {
            val tail = extractScaffoldErrorSummary(execRes.output)
            return DaytonaCloneResult(
                ok = false,
                sandboxId = sbId,
                message = "Scaffolding CLI di Daytona gagal (exit ${execRes.exitCode})${tail?.let { ": $it" } ?: "."}",
                output = execRes.output,
            )
        }
        val remotionAllEntries = if (normTemplate == "remotion") {
            com.adamstudio.workspace.domain.remotionTemplateFilesMap(
                projectTitle = title,
                port = safePort,
                designArchetype = preset.id,
                htmlLang = safeLang,
                extraDependencies = safeExtraDeps,
            )
        } else {
            emptyMap()
        }
        val remotionSyncEntries = remotionAllEntries.filter { (p, c) ->
            isBinaryMediaDataUri(p, c) || p.startsWith("src/") || p.startsWith("public/")
        }
        val pushedLocalEntries = linkedMapOf<String, String>()
        if (normTemplate == "remotion") {
            remotionAllEntries.forEach { (p, c) ->
                if (!isBinaryMediaDataUri(p, c) && !p.startsWith("src/") && !p.startsWith("public/")) {
                    pushedLocalEntries[p] = c
                }
            }
        }
        if (remotionSyncEntries.isNotEmpty()) {
            onProgress?.invoke("Menyinkronkan src/ & aset audio Remotion…")
            val existingTree = if (overwrite) {
                emptySet()
            } else {
                val (paths, nextTb) = listTree(sbId, tb, apiKey = apiKey, apiUrl = apiUrl)
                tb = nextTb
                paths.toHashSet()
            }
            val entriesToPush = remotionSyncEntries.entries
                .filter { (p, _) -> overwrite || p !in existingTree }
                .map { it.key to it.value }
            if (entriesToPush.isNotEmpty()) {
                tb = syncFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    files = entriesToPush,
                    partialSync = true,
                    projectId = projectId,
                    apiKey = apiKey,
                    apiUrl = apiUrl,
                )
                entriesToPush.forEach { (p, c) ->
                    if (!isBinaryMediaDataUri(p, c)) {
                        pushedLocalEntries[p] = c
                    }
                }
            }
        }
        val knownHashesForPull = if (overwrite && pushedLocalEntries.isNotEmpty()) {
            pushedLocalEntries.mapValues { (p, c) -> contentSha256HexForSync(p, c) }
        } else {
            emptyMap()
        }
        onProgress?.invoke("Memverifikasi manifest & pohon file workspace…")
        val (allPaths, pulledFiles) = pullTreeAndFiles(
            sbId,
            tb,
            maxFiles = 500,
            knownFileHashes = knownHashesForPull,
            apiKey = apiKey,
            apiUrl = apiUrl,
        ).getOrThrow()
        val mergedPulled = LinkedHashMap<String, String>()
        pulledFiles.forEach { (p, c) -> mergedPulled[p] = c }
        if (overwrite && pushedLocalEntries.isNotEmpty()) {
            pushedLocalEntries.forEach { (p, c) ->
                if (!mergedPulled.containsKey(p)) {
                    mergedPulled[p] = c
                }
            }
        }
        val binaryAudioEntries = remotionSyncEntries.filter { (p, c) -> isBinaryMediaDataUri(p, c) }
        if (binaryAudioEntries.isNotEmpty()) {
            binaryAudioEntries.forEach { (p, c) ->
                if (!mergedPulled.containsKey(p)) {
                    mergedPulled[p] = c
                }
            }
        }
        val finalFiles = mergedPulled.entries.map { it.key to it.value }
        markSyncedFiles(sbId, projectId, finalFiles)
        DaytonaCloneResult(
            ok = true,
            sandboxId = sbId,
            files = finalFiles,
            allPaths = allPaths,
            totalFiles = allPaths.size,
            message = "Scaffolded $normTemplate di Daytona (${finalFiles.size} file tersinkron)",
            output = execRes.output,
        )
    }.getOrElse { e ->
        DaytonaCloneResult(false, ensuredSbId, message = e.message ?: "Gagal scaffolding di Daytona")
    }
}

internal fun extractScaffoldProgressStage(output: String): String? =
    output.lineSequence()
        .map { it.trim() }
        .lastOrNull { it.startsWith("__ADAM_STAGE__:") }
        ?.removePrefix("__ADAM_STAGE__:")
        ?.trim()
        ?.takeIf { it.isNotBlank() }

internal fun extractScaffoldErrorSummary(output: String): String? {
    val lines = output.lineSequence()
        .map { it.trim() }
        .filter { line ->
            line.isNotBlank() &&
                !line.startsWith("__ADAM_STAGE__:") &&
                !line.startsWith("npm notice", ignoreCase = true) &&
                !line.contains("A complete log of this run can be found", ignoreCase = true) &&
                !line.contains("debug-", ignoreCase = false)
        }
        .toList()
    val diagnosticRx = Regex(
        """(No matching version|ETARGET|E404|404 Not Found|ERESOLVE|notarget|ERR!|npm error (?!code\s+1$)|ERROR:)""",
        RegexOption.IGNORE_CASE,
    )
    return lines.firstOrNull { diagnosticRx.containsMatchIn(it) }?.take(180)
        ?: lines.lastOrNull()?.take(180)
}

internal fun buildScaffoldFinalizeStageSnippet(overwrite: Boolean, pidB64: String): String {
    val overwriteFlag = if (overwrite) "1" else "0"
    return """
if [ "$overwriteFlag" = "1" ]; then
  find "${'$'}APP_DIR" -mindepth 1 -maxdepth 1 ! -name '.adam-project-id' -exec rm -rf {} +
  if [ -d "${'$'}STAGE_DIR/node_modules" ]; then
    mv "${'$'}STAGE_DIR/node_modules" "${'$'}APP_DIR/node_modules"
  fi
  cp -af "${'$'}STAGE_DIR"/. "${'$'}APP_DIR/"
else
  if [ -d "${'$'}STAGE_DIR/node_modules" ] && [ ! -d "${'$'}APP_DIR/node_modules/.bin" ]; then
    rm -rf "${'$'}APP_DIR/node_modules"
    mv "${'$'}STAGE_DIR/node_modules" "${'$'}APP_DIR/node_modules"
  fi
  if command -v node >/dev/null 2>&1; then
    node --input-type=commonjs -e "const fs=require('fs'),p=require('path');function has(x){try{fs.lstatSync(x);return true;}catch{return false;}}function cp(s,d,root){fs.mkdirSync(d,{recursive:true});for(const e of fs.readdirSync(s,{withFileTypes:true})){if(root && e.name==='node_modules') continue;const a=p.join(s,e.name),b=p.join(d,e.name);if(e.isDirectory()){cp(a,b,false);}else if(e.isSymbolicLink()){if(!has(b))fs.symlinkSync(fs.readlinkSync(a),b);}else if(!has(b)){fs.copyFileSync(a,b);}}}cp(process.argv[1],process.argv[2],true);" "${'$'}STAGE_DIR" "${'$'}APP_DIR"
  else
    (cd "${'$'}STAGE_DIR" && find . -path './node_modules' -prune -o -type d -exec mkdir -p "${'$'}APP_DIR/{}" \; && find . -path './node_modules' -prune -o ! -type d -exec sh -c 'for f; do [ -e "${'$'}2/${'$'}f" ] || [ -L "${'$'}2/${'$'}f" ] || cp -Pp "${'$'}1/${'$'}f" "${'$'}2/${'$'}f"; done' _ "${'$'}STAGE_DIR" "${'$'}APP_DIR" {} +)
  fi
fi
cd "${'$'}APP_DIR"
if [ -n "$pidB64" ]; then printf '%s' '$pidB64' | base64 -d > .adam-project-id; fi
if [ -f package.json ]; then sha256sum package.json | awk '{print ${'$'}1}' > .adam-pkg-hash; fi
if [ -f requirements.txt ]; then sha256sum requirements.txt | awk '{print ${'$'}1}' > .adam-req-hash; fi
""".trimIndent()
}

internal fun buildSmartNpmInstallSnippet(installDeps: Boolean): String {
    if (!installDeps) return ""
    return """
unset NPM_CONFIG_PRODUCTION npm_config_production NPM_CONFIG_OMIT npm_config_omit
export npm_config_cache="${'$'}HOME/.npm"
export npm_config_update_notifier=false
export npm_config_progress=false
_ADAM_NPM_LOG="${'$'}(mktemp /tmp/adam-npm-XXXXXX.log 2>/dev/null || echo /tmp/adam-npm-$$.log)"
set +e
NODE_ENV=development npm install --include=dev --no-audit --no-fund --prefer-offline --progress=false >"${'$'}_ADAM_NPM_LOG" 2>&1
_ADAM_NPM_EC=${'$'}?
set -e
cat "${'$'}_ADAM_NPM_LOG"
if [ "${'$'}_ADAM_NPM_EC" -ne 0 ]; then
  if grep -Eqi "ERESOLVE|unable to resolve dependency tree|peer dep|conflict.*peer" "${'$'}_ADAM_NPM_LOG"; then
    echo "__ADAM_STAGE__: Retry npm install (--legacy-peer-deps karena konflik peer)…"
    NODE_ENV=development npm install --include=dev --no-audit --no-fund --legacy-peer-deps --progress=false 2>&1 || { rm -f "${'$'}_ADAM_NPM_LOG"; exit 1; }
  else
    rm -f "${'$'}_ADAM_NPM_LOG"
    exit "${'$'}_ADAM_NPM_EC"
  fi
fi
rm -f "${'$'}_ADAM_NPM_LOG"
""".trimIndent()
}

internal fun buildRemotionCachedInstallSnippet(
    installDeps: Boolean,
    cacheKey: String,
    basePkgHash: String,
    basePkgB64: String,
    fullPkgB64: String,
    hasExtraDeps: Boolean,
): String {
    if (!installDeps) return ""
    val smartInstall = buildSmartNpmInstallSnippet(installDeps = true)
    val extraStep = if (hasExtraDeps) {
        """
echo "__ADAM_STAGE__: Memasang extraDependencies Remotion…"
printf '%s' '$fullPkgB64' | base64 -d > package.json
$smartInstall
""".trimIndent()
    } else {
        ""
    }
    return """
_REM_CACHE="${'$'}HOME/.adam-cache/$cacheKey"
if [ -d "${'$'}_REM_CACHE/node_modules/.bin" ] && [ -e "${'$'}_REM_CACHE/node_modules/.bin/remotion" ]; then
  echo "__ADAM_STAGE__: Memulihkan node_modules Remotion dari cache VM…"
  (cp -al "${'$'}_REM_CACHE/node_modules" ./node_modules 2>/dev/null || (rm -rf ./node_modules && cp -a "${'$'}_REM_CACHE/node_modules" ./node_modules))
elif [ -e "${'$'}APP_DIR/node_modules/.bin/remotion" ] && [ -n "$basePkgHash" ] && [ -f "${'$'}APP_DIR/.adam-base-pkg-hash" ] && [ "${'$'}(cat "${'$'}APP_DIR/.adam-base-pkg-hash" 2>/dev/null)" = "$basePkgHash" ]; then
  echo "__ADAM_STAGE__: Memakai ulang node_modules Remotion di workspace…"
  (cp -al "${'$'}APP_DIR/node_modules" ./node_modules 2>/dev/null || (rm -rf ./node_modules && cp -a "${'$'}APP_DIR/node_modules" ./node_modules))
else
  echo "__ADAM_STAGE__: Memasang dependensi base Remotion (sekali, akan di-cache di VM)…"
  printf '%s' '$basePkgB64' | base64 -d > package.json
  $smartInstall
  if [ -e "./node_modules/.bin/remotion" ]; then
    mkdir -p "${'$'}_REM_CACHE"
    rm -rf "${'$'}_REM_CACHE/node_modules.tmp"
    if (cp -al ./node_modules "${'$'}_REM_CACHE/node_modules.tmp" 2>/dev/null || cp -a ./node_modules "${'$'}_REM_CACHE/node_modules.tmp" 2>/dev/null); then
      rm -rf "${'$'}_REM_CACHE/node_modules"
      mv "${'$'}_REM_CACHE/node_modules.tmp" "${'$'}_REM_CACHE/node_modules"
    else
      rm -rf "${'$'}_REM_CACHE/node_modules.tmp"
    fi
  fi
fi
if [ -n "$basePkgHash" ]; then printf '%s' '$basePkgHash' > .adam-base-pkg-hash; fi
$extraStep
""".trimIndent()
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
        ".venv", "__pycache__", ".pytest_cache", ".remotion",
    ).joinToString(" ") { "! -path '*/$it/*'" }
    val nameExcludes = listOf("*.js.map", "*.mjs.map", "*.cjs.map", "*.css.map")
        .joinToString(" ") { "! -name '$it'" }
    return "find $root -type f $excludes $nameExcludes 2>/dev/null | sed 's|^'\"$appDir\"'/||' | sort | head -n 2000"
}

internal fun isReadOnlySandboxCommand(command: String): Boolean {
    val clean = command.trim()
    if (clean.isEmpty()) return true
    if (clean.contains('\n')) return false
    val strippedQuotes = clean
        .replace(Regex("'[^']*'"), "''")
        .replace(Regex("\"[^\"]*\""), "\"\"")
    val noBenignRedirs = strippedQuotes
        .replace(Regex("(?:^|(?<=\\s))[012]?>&[012](?=\\s|$|;|&|\\|)"), "")
        .replace(Regex("(?:^|(?<=\\s))[012]?>\\s*/dev/null(?=\\s|$|;|&|\\|)"), "")
    if (Regex(">|\\|\\s*tee\\b|\\$\\(|`").containsMatchIn(noBenignRedirs)) {
        return false
    }
    val segments = clean.split(Regex("(?:&&|\\|\\||;|\\|)+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (segments.isEmpty()) return false

    val readOnlyPatterns = listOf(
        Regex("^(?:ls|ll|la|pwd|echo|printf|cat|head|tail|wc|file|stat|which|whereis|type|env|printenv|whoami|id|uname|date|ps|ss|netstat|lsof|df|du|free|uptime|grep|egrep|fgrep|rg|ag|tree|true|false)\\b"),
        Regex("^command\\s+-v\\b"),
        Regex("^find\\b(?!.*-(?:exec|execdir|delete|ok|okdir)\\b)"),
        Regex("^cd\\s+[^\\n]*$"),
        Regex("^(?:node|npm|npx|yarn|pnpm|bun|python|python3|git|tsc|eslint)\\s+(?:-v|-V|--version)\\b"),
        Regex("^git\\s+(?:status|log|diff|show|branch|tag|rev-parse|remote\\s+-v)\\b"),
        Regex("^npm\\s+(?:ls|list|outdated|view|info|audit|test|run\\s+(?:lint|typecheck|check|test))\\b"),
        Regex("^npx\\s+(?:--no-install\\s+)?(?:tsc\\s+--noEmit|eslint\\b|vitest\\s+run\\b|jest\\b|prettier\\s+--check\\b)"),
        Regex("^\\./node_modules/\\.bin/(?:tsc\\s+--noEmit|eslint\\b|vitest\\s+run\\b|jest\\b)"),
        Regex("^curl\\b(?!.*(?:-o\\s|--output\\b|-O\\b))"),
    )
    return segments.all { seg ->
        val cmdPart = seg.replace(Regex("^(?:[A-Za-z_][A-Za-z0-9_]*=\\S+\\s+)+"), "").trim()
        readOnlyPatterns.any { it.containsMatchIn(cmdPart) }
    }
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
        val cloneStep = if (branch.isBlank() || branch == "main") {
            "(git clone --depth 1 --branch ${shellQuote(branch.ifBlank { "main" })} ${shellQuote(authUrl)} $appDir || (rm -rf $appDir && mkdir -p $appDir && git clone --depth 1 ${shellQuote(authUrl)} $appDir))"
        } else {
            "git clone --depth 1 --branch ${shellQuote(branch)} ${shellQuote(authUrl)} $appDir"
        }
        val cloneCmd = "rm -rf $appDir && mkdir -p $appDir && $cloneStep$scrubRemoteCmd$pidCmd"
        val cloneRes = execCommandResilient(sbId, tb, cloneCmd, timeoutSec = 120, apiKey = apiKey, apiUrl = apiUrl)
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
        val (loaded, nextTb) = pullFilesBatchFromVm(sbId, tb, pickedPaths, apiKey = apiKey, apiUrl = apiUrl)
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
        .filter { it.isNotEmpty() && !isNoiseBundleOrCachePath(it) && (qLower.isEmpty() || it.lowercase().contains(qLower)) }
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
