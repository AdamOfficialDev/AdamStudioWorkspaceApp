package com.adamstudio.workspace.data.remote

import android.util.Base64
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GitHubProjectFile
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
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
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

data class GitHubRepoSummary(
    val fullName: String,
    val owner: String,
    val repo: String,
    val defaultBranch: String,
    val isPrivate: Boolean,
    val description: String?,
    val updatedAt: String?,
)

data class GitHubDiffSummary(
    val ok: Boolean,
    val owner: String,
    val repo: String,
    val defaultBranch: String,
    val targetBranch: String,
    val branchExists: Boolean,
    val isEmptyRepo: Boolean,
    val baseCommitSha: String?,
    val baseTreeSha: String?,
    val addedPaths: List<String>,
    val modifiedPaths: List<String>,
    val deletedPaths: List<String>,
    val unchangedCount: Int,
    val missingWorkflowScope: Boolean,
    val addedFiles: List<Pair<String, String>>,
    val modifiedFiles: List<Pair<String, String>>,
    val fileDiffs: List<UnifiedFileDiff> = emptyList(),
)

data class GitHubPushResult(
    val ok: Boolean,
    val message: String,
    val commitSha: String? = null,
    val commitUrl: String? = null,
    val branch: String? = null,
)

class GitHubClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
) {
    private val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val ignoredRegex = Regex(
        """(^|/)(node_modules|\.git|dist|build|\.next|\.vercel|coverage|\.gradle|__pycache__)/|(package-lock\.json|pnpm-lock\.yaml|yarn\.lock|bun\.lockb)$|\.(png|jpe?g|gif|webp|ico|woff2?|ttf|eot|pdf|zip|gz|tar|mp4|webm|mp3|wav|exe|dll|so|dylib)$""",
        RegexOption.IGNORE_CASE,
    )
    private val zipHardSkipRegex = Regex(
        """(^|/)(node_modules|\.git|dist|build|\.next|\.vercel|coverage|\.gradle|__pycache__)/|(package-lock\.json|pnpm-lock\.yaml|yarn\.lock|bun\.lockb)$|\.(ico|woff2?|ttf|eot|pdf|zip|gz|tar|7z|rar|mp4|webm|mp3|wav|ogg|exe|dll|so|dylib|wasm|bin)$""",
        RegexOption.IGNORE_CASE,
    )
    private val imageAssetExtensions = setOf("png", "jpg", "jpeg", "webp", "gif")
    private val priorityCloneRegex = Regex(
        """^([^/]+/)?(package\.json|tsconfig.*\.json|vite\.config\..*|next\.config\..*|astro\.config\..*|tailwind\.config\..*|postcss\.config\..*|index\.html|requirements\.txt|pyproject\.toml|\.env\.example|(src|app|pages|components|lib|hooks|api|server|frontend|client|backend|web)/)""",
        RegexOption.IGNORE_CASE,
    )
    private val rawFileCache = ConcurrentHashMap<String, Pair<Long, String>>()

    fun getCachedFilesForRepo(owner: String, repo: String, branch: String): Map<String, String> {
        val prefix = "$owner/$repo/$branch/"
        val out = LinkedHashMap<String, String>()
        rawFileCache.forEach { (k, pair) ->
            if (k.startsWith(prefix)) {
                out[k.removePrefix(prefix)] = pair.second
            }
        }
        return out
    }

    private fun putRawCache(cacheKey: String, content: String) {
        if (content.length > 600_000) return
        if (rawFileCache.size >= 40) {
            val oldest = rawFileCache.entries.minByOrNull { it.value.first }?.key
            if (oldest != null) rawFileCache.remove(oldest)
        }
        rawFileCache[cacheKey] = System.currentTimeMillis() to content
    }

    private fun buildRequest(url: String, token: String, accept: String = "application/vnd.github+json"): Request.Builder {
        return Request.Builder()
            .url(url)
            .addHeader("Accept", accept)
            .addHeader("User-Agent", "Adam-Studio-Android")
            .addHeader("X-GitHub-Api-Version", "2022-11-28")
            .apply {
                if (token.isNotBlank()) addHeader("Authorization", "Bearer ${token.trim()}")
            }
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun encPath(path: String): String =
        path.trimStart('/').split('/').joinToString("/") { enc(it).replace("+", "%20") }

    suspend fun listRepos(token: String): Result<List<GitHubRepoSummary>> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("GitHub PAT wajib diisi untuk daftar repository pribadi."))
        suspendRunCatching {
            val allRepos = ArrayList<GitHubRepoSummary>(128)
            val seenFullNames = HashSet<String>(128)
            val maxPages = 20
            var nextUrl: String? =
                "https://api.github.com/user/repos?sort=updated&affiliation=owner,collaborator,organization_member&per_page=100&page=1"
            var pageCount = 0

            while (nextUrl != null && pageCount < maxPages) {
                coroutineContext.ensureActive()
                pageCount += 1
                val req = buildRequest(nextUrl, token).get().build()
                val (pageItems, headerNextUrl) = httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("GitHub API ${resp.code}: $raw")
                    val arr = json.parseToJsonElement(raw).jsonArray
                    val parsed = arr.mapNotNull { el ->
                        val obj = el as? JsonObject ?: return@mapNotNull null
                        val fullName = obj["full_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val ownerObj = obj["owner"] as? JsonObject
                        GitHubRepoSummary(
                            fullName = fullName,
                            owner = ownerObj?.get("login")?.jsonPrimitive?.contentOrNull ?: fullName.substringBefore('/'),
                            repo = obj["name"]?.jsonPrimitive?.contentOrNull ?: fullName.substringAfter('/'),
                            defaultBranch = obj["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main",
                            isPrivate = obj["private"]?.jsonPrimitive?.booleanOrNull == true,
                            description = obj["description"]?.jsonPrimitive?.contentOrNull,
                            updatedAt = obj["updated_at"]?.jsonPrimitive?.contentOrNull,
                        )
                    }
                    val linkNext = parseNextLinkUrl(resp.header("Link"))
                    parsed to linkNext
                }

                pageItems.forEach { item ->
                    if (seenFullNames.add(item.fullName)) {
                        allRepos.add(item)
                    }
                }

                nextUrl = when {
                    headerNextUrl != null -> headerNextUrl
                    respHasFullPageWithoutLink(pageItems.size, nextUrl) ->
                        "https://api.github.com/user/repos?sort=updated&affiliation=owner,collaborator,organization_member&per_page=100&page=${pageCount + 1}"
                    else -> null
                }
            }

            allRepos
        }
    }

    suspend fun listBranches(
        token: String,
        owner: String,
        repo: String,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT wajib diisi terlebih dahulu."))
        }
        suspendRunCatching {
            val req = buildRequest(
                "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/branches?per_page=100",
                token,
            ).get().build()
            httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 404 || resp.code == 409) {
                    return@executeCancellable emptyList()
                }
                if (!resp.isSuccessful) error("Gagal memuat branch ($owner/$repo): ${resp.code}")
                val arr = json.parseToJsonElement(raw).jsonArray
                arr.mapNotNull { el ->
                    (el as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    suspend fun createRepo(
        token: String,
        name: String,
        isPrivate: Boolean,
        description: String? = null,
    ): Result<GitHubRepoSummary> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT wajib diisi untuk membuat repository."))
        }
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Nama repository tidak boleh kosong."))
        }
        suspendRunCatching {
            val payload = JSONObject()
                .put("name", cleanName)
                .put("private", isPrivate)
                .put("auto_init", false)
            description?.trim()?.takeIf { it.isNotBlank() }?.let { payload.put("description", it) }

            val req = buildRequest("https://api.github.com/user/repos", token)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        val obj = json.parseToJsonElement(raw).jsonObject
                        val firstErr = (obj["errors"] as? JsonArray)?.firstOrNull() as? JsonObject
                        firstErr?.get("message")?.jsonPrimitive?.contentOrNull
                            ?: obj["message"]?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    error(errMsg?.takeIf { it.isNotBlank() } ?: "Gagal membuat repository (${resp.code})")
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val fullName = obj["full_name"]?.jsonPrimitive?.contentOrNull ?: cleanName
                val ownerObj = obj["owner"] as? JsonObject
                GitHubRepoSummary(
                    fullName = fullName,
                    owner = ownerObj?.get("login")?.jsonPrimitive?.contentOrNull ?: fullName.substringBefore('/'),
                    repo = obj["name"]?.jsonPrimitive?.contentOrNull ?: cleanName,
                    defaultBranch = obj["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main",
                    isPrivate = obj["private"]?.jsonPrimitive?.booleanOrNull == true,
                    description = obj["description"]?.jsonPrimitive?.contentOrNull,
                    updatedAt = obj["updated_at"]?.jsonPrimitive?.contentOrNull,
                )
            }
        }
    }

    private fun parseNextLinkUrl(linkHeader: String?): String? {
        if (linkHeader.isNullOrBlank()) return null
        val match = Regex("""<([^>]+)>\s*;\s*rel="next"""").find(linkHeader)
        return match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun respHasFullPageWithoutLink(itemCount: Int, currentUrl: String?): Boolean {
        return itemCount >= 100 && currentUrl != null
    }

    suspend fun getRepoTree(
        owner: String,
        repo: String,
        branch: String?,
        token: String,
    ): Result<GitHubProjectContext> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val metaReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}", token).get().build()
            val (defaultBranch, isPrivate) = httpClient.newCall(metaReq).executeCancellable(activeCalls) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Gagal mengakses $owner/$repo (${resp.code})")
                val obj = json.parseToJsonElement(raw).jsonObject
                (obj["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main") to
                    (obj["private"]?.jsonPrimitive?.booleanOrNull == true)
            }
            val targetBranch = branch?.takeIf { it.isNotBlank() } ?: defaultBranch
            val treeReq = buildRequest(
                "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/trees/${enc(targetBranch)}?recursive=1",
                token,
            ).get().build()
            val (treePaths, emptyRepo) = httpClient.newCall(treeReq).executeCancellable(activeCalls) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 409 || (resp.code == 404 && raw.contains("empty", ignoreCase = true))) {
                    emptyList<String>() to true
                } else if (!resp.isSuccessful) {
                    error("Gagal membaca tree branch $targetBranch (${resp.code})")
                } else {
                    val arr = json.parseToJsonElement(raw).jsonObject["tree"]?.jsonArray ?: JsonArray(emptyList())
                    arr.mapNotNull { el ->
                        val obj = el as? JsonObject ?: return@mapNotNull null
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        if (type == "blob" && !ignoredRegex.containsMatchIn(path)) path else null
                    } to false
                }
            }
            val sha = if (emptyRepo) null else fetchLatestCommitSha(owner, repo, targetBranch, token)
            GitHubProjectContext(
                owner = owner,
                repo = repo,
                branch = targetBranch,
                commitSha = sha,
                isPrivate = isPrivate,
                totalFiles = treePaths.size,
                treePaths = treePaths.take(2500),
                pinnedFiles = emptyList(),
                agenticToolsEnabled = true,
                attachedAt = System.currentTimeMillis(),
                lastSyncedAt = System.currentTimeMillis(),
            )
        }
    }

    suspend fun fetchRawFile(
        owner: String,
        repo: String,
        branch: String,
        filePath: String,
        token: String,
        maxChars: Int = 0,
    ): String? = withContext(Dispatchers.IO) {
        val cleanPath = filePath.trim().trimStart('/')
        val cacheKey = "$owner/$repo/$branch/$cleanPath"
        rawFileCache[cacheKey]?.let { (_, cachedText) ->
            rawFileCache[cacheKey] = System.currentTimeMillis() to cachedText
            return@withContext if (maxChars > 0 && cachedText.length > maxChars) cachedText.take(maxChars) else cachedText
        }
        val encodedPath = encPath(cleanPath)
        val url = "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/contents/$encodedPath?ref=${enc(branch)}"
        suspendRunCatching {
            val req = buildRequest(url, token, accept = "application/vnd.github.raw+json").get().build()
            httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                if (!resp.isSuccessful) return@executeCancellable null
                val text = resp.body?.string() ?: return@executeCancellable null
                putRawCache(cacheKey, text)
                if (maxChars > 0 && text.length > maxChars) text.take(maxChars) else text
            }
        }.getOrNull()
    }

    suspend fun fetchLatestCommitSha(owner: String, repo: String, branch: String, token: String): String? =
        withContext(Dispatchers.IO) {
            suspendRunCatching {
                val req = buildRequest(
                    "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/commits/${enc(branch)}",
                    token,
                    accept = "application/vnd.github.sha",
                ).get().build()
                httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                    if (!resp.isSuccessful) return@executeCancellable null
                    val raw = resp.body?.string()?.trim().orEmpty()
                    if (Regex("^[0-9a-f]{40}$", RegexOption.IGNORE_CASE).matches(raw)) raw else null
                }
            }.getOrNull()
        }

    suspend fun readFiles(
        owner: String,
        repo: String,
        branch: String,
        paths: List<String>,
        token: String,
    ): List<GitHubProjectFile> = withContext(Dispatchers.IO) {
        paths.take(20).mapNotNull { path ->
            val content = fetchRawFile(owner, repo, branch, path, token, maxChars = 60_000) ?: return@mapNotNull null
            GitHubProjectFile(path = path, content = content, tokens = StudioFormatUtils.estimateTokens(content))
        }
    }

    internal fun extractCloneableEntriesFromZipBytes(
        zipBytes: ByteArray,
        maxFiles: Int = 1500,
        maxTotalBytes: Int = 25_000_000,
    ): List<Pair<String, String>> {
        val priorityOut = mutableListOf<Pair<String, String>>()
        val regularOut = mutableListOf<Pair<String, String>>()
        val regularByteSizes = mutableListOf<Int>()
        var priorityBytes = 0
        var regularBytes = 0
        val buffer = ByteArray(8192)
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val rawName = entry.name.replace('\\', '/')
                val relPath = rawName.substringAfter('/', "").trimStart('/')
                if (relPath.isBlank() || relPath.contains("..") || zipHardSkipRegex.containsMatchIn(relPath)) {
                    zis.closeEntry()
                    continue
                }
                val ext = relPath.substringAfterLast('.', "").lowercase()
                val isImage = ext in imageAssetExtensions
                val maxEntryBytes = if (isImage) 250_000 else 450_000
                val baos = ByteArrayOutputStream()
                var oversized = false
                while (true) {
                    val read = zis.read(buffer)
                    if (read <= 0) break
                    if (baos.size() + read > maxEntryBytes) {
                        oversized = true
                        break
                    }
                    baos.write(buffer, 0, read)
                }
                zis.closeEntry()
                if (oversized) continue

                val bytes = baos.toByteArray()
                val content = if (isImage) {
                    val mimeExt = if (ext == "jpg") "jpeg" else ext
                    "data:image/$mimeExt;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                } else {
                    val probeLen = minOf(bytes.size, 2048)
                    var hasNullByte = false
                    for (i in 0 until probeLen) {
                        if (bytes[i] == 0.toByte()) {
                            hasNullByte = true
                            break
                        }
                    }
                    if (hasNullByte) continue
                    String(bytes, StandardCharsets.UTF_8)
                }
                val approx = bytes.size
                val isPriority = priorityCloneRegex.containsMatchIn(relPath)
                if (isPriority) {
                    while (regularOut.isNotEmpty() && (
                            priorityBytes + regularBytes + approx > maxTotalBytes ||
                                (maxFiles > 0 && priorityOut.size + regularOut.size >= maxFiles)
                            )
                    ) {
                        regularOut.removeAt(regularOut.lastIndex)
                        regularBytes -= regularByteSizes.removeAt(regularByteSizes.lastIndex)
                    }
                    val fitsBytes = priorityOut.isEmpty() || (priorityBytes + regularBytes + approx <= maxTotalBytes)
                    val fitsCount = maxFiles <= 0 || priorityOut.size < maxFiles
                    if (fitsBytes && fitsCount) {
                        priorityOut.add(relPath to content)
                        priorityBytes += approx
                    }
                } else {
                    val fitsBytes = (priorityBytes + regularBytes + approx <= maxTotalBytes)
                    val fitsCount = maxFiles <= 0 || (priorityOut.size + regularOut.size < maxFiles)
                    if (fitsBytes && fitsCount) {
                        regularOut.add(relPath to content)
                        regularByteSizes.add(approx)
                        regularBytes += approx
                    }
                }
            }
        }
        val combined = ArrayList<Pair<String, String>>(priorityOut.size + regularOut.size).apply {
            addAll(priorityOut)
            addAll(regularOut)
        }
        val capped = if (maxFiles > 0 && combined.size > maxFiles) combined.take(maxFiles) else combined
        return capped.sortedWith(
            compareBy<Pair<String, String>> { if (priorityCloneRegex.containsMatchIn(it.first)) 0 else 1 }
                .thenBy { it.first }
        )
    }

    private suspend fun cloneViaZipball(
        owner: String,
        repo: String,
        branch: String,
        token: String,
        maxFiles: Int,
        maxTotalBytes: Int,
    ): List<Pair<String, String>>? = suspendRunCatching {
        val url = "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/zipball/${enc(branch)}"
        val req = buildRequest(url, token).get().build()
        httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
            if (!resp.isSuccessful) return@executeCancellable null
            val bodyStream = resp.body?.byteStream() ?: return@executeCancellable null
            val priorityOut = mutableListOf<Pair<String, String>>()
            val regularOut = mutableListOf<Pair<String, String>>()
            val regularByteSizes = mutableListOf<Int>()
            var priorityBytes = 0
            var regularBytes = 0
            val buffer = ByteArray(8192)
            ZipInputStream(bodyStream).use { zis ->
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val rawName = entry.name.replace('\\', '/')
                    val relPath = rawName.substringAfter('/', "").trimStart('/')
                    if (relPath.isBlank() || relPath.contains("..") || zipHardSkipRegex.containsMatchIn(relPath)) {
                        zis.closeEntry()
                        continue
                    }
                    val ext = relPath.substringAfterLast('.', "").lowercase()
                    val isImage = ext in imageAssetExtensions
                    val maxEntryBytes = if (isImage) 250_000 else 450_000
                    val baos = ByteArrayOutputStream()
                    var oversized = false
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = zis.read(buffer)
                        if (read <= 0) break
                        if (baos.size() + read > maxEntryBytes) {
                            oversized = true
                            break
                        }
                        baos.write(buffer, 0, read)
                    }
                    zis.closeEntry()
                    if (oversized) continue

                    val bytes = baos.toByteArray()
                    val content = if (isImage) {
                        val mimeExt = if (ext == "jpg") "jpeg" else ext
                        "data:image/$mimeExt;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                    } else {
                        val probeLen = minOf(bytes.size, 2048)
                        var hasNullByte = false
                        for (i in 0 until probeLen) {
                            if (bytes[i] == 0.toByte()) {
                                hasNullByte = true
                                break
                            }
                        }
                        if (hasNullByte) continue
                        String(bytes, StandardCharsets.UTF_8)
                    }
                    putRawCache("$owner/$repo/$branch/$relPath", content)
                    val approx = bytes.size
                    val isPriority = priorityCloneRegex.containsMatchIn(relPath)
                    if (isPriority) {
                        while (regularOut.isNotEmpty() && (
                                priorityBytes + regularBytes + approx > maxTotalBytes ||
                                    (maxFiles > 0 && priorityOut.size + regularOut.size >= maxFiles)
                                )
                        ) {
                            regularOut.removeAt(regularOut.lastIndex)
                            regularBytes -= regularByteSizes.removeAt(regularByteSizes.lastIndex)
                        }
                        val fitsBytes = priorityOut.isEmpty() || (priorityBytes + regularBytes + approx <= maxTotalBytes)
                        val fitsCount = maxFiles <= 0 || priorityOut.size < maxFiles
                        if (fitsBytes && fitsCount) {
                            priorityOut.add(relPath to content)
                            priorityBytes += approx
                        }
                    } else {
                        val fitsBytes = (priorityBytes + regularBytes + approx <= maxTotalBytes)
                        val fitsCount = maxFiles <= 0 || (priorityOut.size + regularOut.size < maxFiles)
                        if (fitsBytes && fitsCount) {
                            regularOut.add(relPath to content)
                            regularByteSizes.add(approx)
                            regularBytes += approx
                        }
                    }
                }
            }
            val combined = ArrayList<Pair<String, String>>(priorityOut.size + regularOut.size).apply {
                addAll(priorityOut)
                addAll(regularOut)
            }
            val capped = if (maxFiles > 0 && combined.size > maxFiles) combined.take(maxFiles) else combined
            capped.sortedWith(
                compareBy<Pair<String, String>> { if (priorityCloneRegex.containsMatchIn(it.first)) 0 else 1 }
                    .thenBy { it.first }
            )
        }
    }.getOrNull()

    suspend fun cloneRepoFiles(
        owner: String,
        repo: String,
        branch: String,
        token: String,
        maxFiles: Int = 1500,
        prefix: String = "",
    ): Result<List<Pair<String, String>>> = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val treeCtx = getRepoTree(owner, repo, branch, token).getOrThrow()
            if (treeCtx.treePaths.isEmpty()) return@suspendRunCatching emptyList()
            val cleanPrefix = prefix.trim().trimStart('/').lowercase()
            val maxTotalBytes = 25_000_000
            if (cleanPrefix.isEmpty()) {
                val zipped = cloneViaZipball(
                    owner = owner,
                    repo = repo,
                    branch = treeCtx.branch,
                    token = token,
                    maxFiles = maxFiles,
                    maxTotalBytes = maxTotalBytes,
                )
                if (!zipped.isNullOrEmpty()) return@suspendRunCatching zipped
            }

            val filtered = treeCtx.treePaths.filter {
                cleanPrefix.isEmpty() || it.lowercase().startsWith(cleanPrefix)
            }
            val sorted = filtered.sortedWith(
                compareBy<String> { if (priorityCloneRegex.containsMatchIn(it)) 0 else 1 }.thenBy { it }
            )
            val targets = if (maxFiles > 0) sorted.take(maxFiles) else sorted
            var totalBytes = 0
            val out = mutableListOf<Pair<String, String>>()
            for (batch in targets.chunked(8)) {
                coroutineContext.ensureActive()
                val fetchedBatch = coroutineScope {
                    batch.map { path ->
                        async {
                            val content = fetchRawFile(owner, repo, treeCtx.branch, path, token, maxChars = 450_000)
                            if (content != null) path to content else null
                        }
                    }.awaitAll().filterNotNull()
                }
                for ((path, content) in fetchedBatch) {
                    val approx = content.toByteArray(StandardCharsets.UTF_8).size
                    if (out.isNotEmpty() && totalBytes + approx > maxTotalBytes) {
                        return@suspendRunCatching out
                    }
                    out.add(path to content)
                    totalBytes += approx
                }
            }
            out
        }
    }

    suspend fun searchCode(
        project: GitHubProjectContext,
        query: String,
        token: String,
    ): List<Map<String, Any>> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val fullQuery = "$q repo:${project.owner}/${project.repo}"
        val req = buildRequest(
            "https://api.github.com/search/code?q=${enc(fullQuery)}&per_page=10",
            token,
        ).get().build()
        val apiPaths = mutableListOf<String>()
        suspendRunCatching {
            httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                if (!resp.isSuccessful) return@executeCancellable
                val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["items"]?.jsonArray
                arr?.forEach { item ->
                    val obj = item as? JsonObject ?: return@forEach
                    val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    apiPaths.add(path)
                }
            }
        }

        // Enrich top candidate paths concurrently so line numbers & enclosing symbols are immediately known
        val loadedForLocate = LinkedHashMap<String, String>()
        project.pinnedFiles.forEach { loadedForLocate[it.path] = it.content }
        getCachedFilesForRepo(project.owner, project.repo, project.branch).forEach { (p, c) ->
            loadedForLocate.putIfAbsent(p, c)
        }
        val toFetch = apiPaths.filter { !loadedForLocate.containsKey(it) }.take(4)
        if (toFetch.isNotEmpty()) {
            coroutineScope {
                toFetch.map { p ->
                    async {
                        val content = fetchRawFile(project.owner, project.repo, project.branch, p, token)
                        if (content != null) p to content else null
                    }
                }.awaitAll().filterNotNull().forEach { (p, c) ->
                    loadedForLocate[p] = c
                }
            }
        }

        val report = WorkspaceToolHelpers.locateInFiles(
            query = q,
            files = loadedForLocate,
            treePaths = project.treePaths,
            kind = "all",
            maxHits = 14,
        )

        val matches = mutableListOf<Map<String, Any>>()
        report.lineHits.forEach { hit ->
            val item = mutableMapOf<String, Any>(
                "path" to hit.path,
                "line" to hit.line,
                "snippet" to hit.snippet,
                "source" to if (hit.path in apiPaths) "github_search_exact" else "cached_exact",
            )
            hit.enclosingSymbol?.let { item["enclosingSymbol"] = it }
            matches.add(item)
        }
        apiPaths.filter { p -> matches.none { it["path"] == p } }.forEach { p ->
            matches.add(mapOf("path" to p, "source" to "github_search"))
        }
        if (matches.isEmpty()) {
            report.fileHits.forEach { p ->
                matches.add(mapOf("path" to p, "source" to "path_match"))
            }
        }
        matches
    }

    fun computeGitBlobSha1(content: String): String {
        val contentBytes = content.toByteArray(StandardCharsets.UTF_8)
        val headerBytes = "blob ${contentBytes.size}\u0000".toByteArray(StandardCharsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").apply {
            update(headerBytes)
            update(contentBytes)
        }.digest()
        return digest.joinToString("") { "%02x".format(it) }
    }

    suspend fun analyzeWorkspaceDiff(
        token: String,
        owner: String,
        repo: String,
        branch: String?,
        files: List<Pair<String, String>>,
        deletedPaths: List<String> = emptyList(),
        includeWorkflows: Boolean = true,
        createBranch: Boolean = true,
    ): Result<GitHubDiffSummary> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("GitHub PAT wajib diisi terlebih dahulu."))
        suspendRunCatching {
            val validFiles = files.map { it.first.trimStart('/').trim() to it.second }.filter { (p, _) ->
                p.isNotBlank() && !p.startsWith(".git/") && !p.startsWith("node_modules/") && !p.startsWith("dist/") &&
                    (includeWorkflows || !p.lowercase().startsWith(".github/workflows/"))
            }
            val validDeleted = deletedPaths.map { it.trimStart('/').trim() }.distinct().filter { p ->
                p.isNotBlank() && !p.contains("..") && !p.startsWith(".git/") && !p.startsWith("node_modules/") && !p.startsWith("dist/") &&
                    (includeWorkflows || !p.lowercase().startsWith(".github/workflows/"))
            }
            if (validFiles.isEmpty() && validDeleted.isEmpty()) {
                error("Tidak ada file workspace yang valid untuk dibandingkan.")
            }

            val repoReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}", token).get().build()
            var oauthScopes: List<String> = emptyList()
            val defaultBranch = httpClient.newCall(repoReq).executeCancellable(activeCalls) { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Repository $owner/$repo tidak dapat diakses (${resp.code})")
                oauthScopes = resp.header("x-oauth-scopes")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                json.parseToJsonElement(raw).jsonObject["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main"
            }
            val targetBranch = branch?.trim()?.ifBlank { null } ?: defaultBranch

            var baseCommitSha: String? = null
            var baseTreeSha: String? = null
            var branchExists = false
            var isEmptyRepo = false

            val refReq = buildRequest(
                "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/ref/heads/${enc(targetBranch)}",
                token,
            ).get().build()
            val (refOk, refCode, refRaw) = httpClient.newCall(refReq).executeCancellable(activeCalls) { resp ->
                Triple(resp.isSuccessful, resp.code, resp.body?.string().orEmpty())
            }
            if (refOk) {
                branchExists = true
                baseCommitSha = (json.parseToJsonElement(refRaw).jsonObject["object"] as? JsonObject)?.get("sha")?.jsonPrimitive?.contentOrNull
            } else if (refCode == 409 || refRaw.contains("empty", ignoreCase = true)) {
                isEmptyRepo = true
            } else if (refCode == 404) {
                val defRefReq = buildRequest(
                    "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/ref/heads/${enc(defaultBranch)}",
                    token,
                ).get().build()
                val (dOk, dCode, dRaw) = httpClient.newCall(defRefReq).executeCancellable(activeCalls) { dResp ->
                    Triple(dResp.isSuccessful, dResp.code, dResp.body?.string().orEmpty())
                }
                if (dOk) {
                    if (!createBranch) error("Branch '$targetBranch' belum ada di repository.")
                    baseCommitSha = (json.parseToJsonElement(dRaw).jsonObject["object"] as? JsonObject)?.get("sha")?.jsonPrimitive?.contentOrNull
                } else if (dCode == 409 || dRaw.contains("empty", ignoreCase = true)) {
                    isEmptyRepo = true
                } else {
                    // Verify whether the repository genuinely has 0 commits
                    val commitsReq = buildRequest(
                        "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/commits?per_page=1",
                        token,
                    ).get().build()
                    val (cOk, cCode, cRaw) = httpClient.newCall(commitsReq).executeCancellable(activeCalls) { cResp ->
                        Triple(cResp.isSuccessful, cResp.code, cResp.body?.string().orEmpty())
                    }
                    val noCommits = cCode == 409 ||
                        cRaw.contains("empty", ignoreCase = true) ||
                        (cOk && runCatching { json.parseToJsonElement(cRaw).jsonArray.isEmpty() }.getOrDefault(false))
                    if (noCommits) {
                        isEmptyRepo = true
                    } else {
                        if (!createBranch) error("Branch '$targetBranch' belum ada di repository.")
                        val fallbackSha = runCatching {
                            (json.parseToJsonElement(cRaw).jsonArray.firstOrNull() as? JsonObject)
                                ?.get("sha")?.jsonPrimitive?.contentOrNull
                        }.getOrNull()
                        if (fallbackSha != null) {
                            baseCommitSha = fallbackSha
                        } else {
                            isEmptyRepo = true
                        }
                    }
                }
            } else {
                error("Gagal memeriksa branch $targetBranch ($refCode)")
            }

            val remoteBlobMap = HashMap<String, String>()
            baseCommitSha?.let { sha ->
                val commitReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/commits/$sha", token).get().build()
                baseTreeSha = httpClient.newCall(commitReq).executeCancellable(activeCalls) { cResp ->
                    val cRaw = cResp.body?.string().orEmpty()
                    if (!cResp.isSuccessful) error("Gagal membaca base commit tree.")
                    (json.parseToJsonElement(cRaw).jsonObject["tree"] as? JsonObject)?.get("sha")?.jsonPrimitive?.contentOrNull
                }
                baseTreeSha?.let { treeSha ->
                    val treeReq = buildRequest(
                        "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/trees/$treeSha?recursive=1",
                        token,
                    ).get().build()
                    httpClient.newCall(treeReq).executeCancellable(activeCalls) { tResp ->
                        if (tResp.isSuccessful) {
                            val arr = json.parseToJsonElement(tResp.body?.string().orEmpty()).jsonObject["tree"]?.jsonArray
                            arr?.forEach { el ->
                                val o = el as? JsonObject ?: return@forEach
                                if (o["type"]?.jsonPrimitive?.contentOrNull == "blob") {
                                    val p = o["path"]?.jsonPrimitive?.contentOrNull
                                    val s = o["sha"]?.jsonPrimitive?.contentOrNull
                                    if (!p.isNullOrBlank() && !s.isNullOrBlank()) remoteBlobMap[p] = s
                                }
                            }
                        }
                    }
                }
            }

            val added = mutableListOf<Pair<String, String>>()
            val modified = mutableListOf<Pair<String, String>>()
            var unchangedCount = 0

            for (pair in validFiles) {
                if (isEmptyRepo) {
                    added.add(pair)
                    continue
                }
                val remoteSha = remoteBlobMap[pair.first]
                if (remoteSha == null) {
                    added.add(pair)
                } else if (computeGitBlobSha1(pair.second) != remoteSha) {
                    modified.add(pair)
                } else {
                    unchangedCount++
                }
            }

            val validPathSet = validFiles.map { it.first }.toSet()
            val deleted = if (isEmptyRepo) emptyList() else validDeleted.filter { !validPathSet.contains(it) && remoteBlobMap.containsKey(it) }
            val hasWorkflow = (added + modified).any { it.first.lowercase().startsWith(".github/workflows/") } ||
                deleted.any { it.lowercase().startsWith(".github/workflows/") }
            val missingWorkflow = hasWorkflow && oauthScopes.isNotEmpty() && !oauthScopes.contains("workflow")

            val computedFileDiffs = buildList {
                for ((path, content) in modified.take(20)) {
                    val remoteOriginal = if (content.length <= 85_000) {
                        fetchRawFile(owner, repo, targetBranch, path, token).orEmpty()
                    } else {
                        ""
                    }
                    add(
                        WorkspaceGitEngine.generateUnifiedFileDiff(
                            path = path,
                            originalText = remoteOriginal,
                            modifiedText = content,
                            status = "modified",
                        )
                    )
                }
                for ((path, content) in added.take(15)) {
                    add(
                        WorkspaceGitEngine.generateUnifiedFileDiff(
                            path = path,
                            originalText = "",
                            modifiedText = content.take(40_000),
                            status = "added",
                            maxDisplayLines = 80,
                        )
                    )
                }
                for (delPath in deleted.take(10)) {
                    add(
                        UnifiedFileDiff(
                            path = delPath,
                            status = "deleted",
                            addedLines = 0,
                            removedLines = 1,
                            diffLines = listOf("- File $delPath akan dihapus dari repository"),
                        )
                    )
                }
            }

            GitHubDiffSummary(
                ok = true,
                owner = owner,
                repo = repo,
                defaultBranch = defaultBranch,
                targetBranch = targetBranch,
                branchExists = branchExists,
                isEmptyRepo = isEmptyRepo,
                baseCommitSha = baseCommitSha,
                baseTreeSha = baseTreeSha,
                addedPaths = added.map { it.first },
                modifiedPaths = modified.map { it.first },
                deletedPaths = deleted,
                unchangedCount = unchangedCount,
                missingWorkflowScope = missingWorkflow,
                addedFiles = added,
                modifiedFiles = modified,
                fileDiffs = computedFileDiffs,
            )
        }
    }

    suspend fun pushWorkspace(
        token: String,
        owner: String,
        repo: String,
        branch: String?,
        commitMessage: String,
        files: List<Pair<String, String>>,
        deletedPaths: List<String> = emptyList(),
        includeWorkflows: Boolean = true,
        createBranch: Boolean = true,
    ): GitHubPushResult = withContext(Dispatchers.IO) {
        val diffRes = analyzeWorkspaceDiff(token, owner, repo, branch, files, deletedPaths, includeWorkflows, createBranch)
        val diff = diffRes.getOrElse { return@withContext GitHubPushResult(false, it.message ?: "Gagal analisis diff") }
        val changed = diff.addedFiles + diff.modifiedFiles
        if (changed.isEmpty() && diff.deletedPaths.isEmpty()) {
            return@withContext GitHubPushResult(true, "Tidak ada perubahan untuk di-commit ke ${diff.targetBranch}.")
        }
        if (diff.missingWorkflowScope) {
            return@withContext GitHubPushResult(false, "PAT GitHub belum memiliki scope 'workflow' untuk mengubah .github/workflows/. Aktifkan scope workflow atau matikan opsi Sertakan Workflows.")
        }

        val mediaJson = "application/json".toMediaType()
        return@withContext suspendRunCatching {
            var effectiveBranchExists = diff.branchExists
            var effectiveBaseCommitSha = diff.baseCommitSha
            var effectiveBaseTreeSha = diff.baseTreeSha
            var filesToCommit = changed

            // GitHub Git Data API (/git/blobs, /git/trees, /git/commits) returns 409 on an unborn/empty repo.
            // Initialize empty repositories via the Contents API first so subsequent Git Data API calls succeed cleanly.
            if (diff.isEmptyRepo && filesToCommit.isNotEmpty()) {
                val seedFile = filesToCommit.firstOrNull { it.first.equals("README.md", ignoreCase = true) }
                    ?: filesToCommit.firstOrNull { !it.first.lowercase().startsWith(".github/workflows/") }
                    ?: filesToCommit.first()
                val remaining = filesToCommit.filterNot { it.first == seedFile.first }
                val isSingleFile = remaining.isEmpty() && diff.deletedPaths.isEmpty()
                val seedMessage = if (isSingleFile) {
                    commitMessage.ifBlank { "feat: initial commit from Adam Studio Android" }
                } else {
                    "chore(studio): initialize repository on ${diff.targetBranch}"
                }

                val seedB64 = Base64.encodeToString(seedFile.second.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val seedBody = JSONObject()
                    .put("message", seedMessage)
                    .put("content", seedB64)
                    .put("branch", diff.targetBranch)
                    .toString()
                    .toRequestBody(mediaJson)
                val seedReq = buildRequest(
                    "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/contents/${encPath(seedFile.first)}",
                    token,
                ).put(seedBody).build()

                val (initCommitSha, initTreeSha) = httpClient.newCall(seedReq).executeCancellable(activeCalls) { r ->
                    val raw = r.body?.string().orEmpty()
                    if (!r.isSuccessful) error("Gagal inisialisasi repository kosong (${seedFile.first}): $raw")
                    val rootObj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    val commitObj = rootObj?.get("commit") as? JsonObject
                    val cSha = commitObj?.get("sha")?.jsonPrimitive?.contentOrNull
                    val tSha = (commitObj?.get("tree") as? JsonObject)?.get("sha")?.jsonPrimitive?.contentOrNull
                    cSha to tSha
                }

                if (isSingleFile) {
                    return@suspendRunCatching GitHubPushResult(
                        ok = true,
                        message = "Repository kosong berhasil diinisialisasi & push 1 file ke ${diff.targetBranch}.",
                        commitSha = initCommitSha,
                        commitUrl = initCommitSha?.let { "https://github.com/$owner/$repo/commit/$it" },
                        branch = diff.targetBranch,
                    )
                }

                var resolvedTreeSha = initTreeSha
                if (resolvedTreeSha == null && !initCommitSha.isNullOrBlank()) {
                    val cReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/commits/$initCommitSha", token).get().build()
                    resolvedTreeSha = httpClient.newCall(cReq).executeCancellable(activeCalls) { cr ->
                        if (!cr.isSuccessful) null
                        else (json.parseToJsonElement(cr.body?.string().orEmpty()).jsonObject["tree"] as? JsonObject)
                            ?.get("sha")?.jsonPrimitive?.contentOrNull
                    }
                }

                effectiveBranchExists = true
                effectiveBaseCommitSha = initCommitSha
                effectiveBaseTreeSha = resolvedTreeSha
                filesToCommit = remaining
            }

            val treeItems = JSONArray()
            for ((path, content) in filesToCommit) {
                coroutineContext.ensureActive()
                val b64 = Base64.encodeToString(content.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val blobBody = JSONObject().put("content", b64).put("encoding", "base64").toString().toRequestBody(mediaJson)
                val blobReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/blobs", token).post(blobBody).build()
                val blobSha = httpClient.newCall(blobReq).executeCancellable(activeCalls) { r ->
                    val raw = r.body?.string().orEmpty()
                    if (!r.isSuccessful) error("Gagal create blob $path: $raw")
                    json.parseToJsonElement(raw).jsonObject["sha"]?.jsonPrimitive?.contentOrNull ?: error("Blob SHA kosong")
                }
                treeItems.put(JSONObject().put("path", path).put("mode", "100644").put("type", "blob").put("sha", blobSha))
            }
            for (del in diff.deletedPaths) {
                treeItems.put(JSONObject().put("path", del).put("mode", "100644").put("type", "blob").put("sha", JSONObject.NULL))
            }

            val treeJson = JSONObject().put("tree", treeItems)
            if (effectiveBaseTreeSha != null) treeJson.put("base_tree", effectiveBaseTreeSha)
            val treeReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/trees", token)
                .post(treeJson.toString().toRequestBody(mediaJson)).build()
            val newTreeSha = httpClient.newCall(treeReq).executeCancellable(activeCalls) { r ->
                val raw = r.body?.string().orEmpty()
                if (!r.isSuccessful) error("Gagal membuat tree GitHub: $raw")
                json.parseToJsonElement(raw).jsonObject["sha"]?.jsonPrimitive?.contentOrNull ?: error("Tree SHA kosong")
            }

            val commitJson = JSONObject()
                .put("message", commitMessage.ifBlank { "chore(studio): update workspace files" })
                .put("tree", newTreeSha)
            if (effectiveBaseCommitSha != null) commitJson.put("parents", JSONArray().put(effectiveBaseCommitSha))

            val commitReq = buildRequest("https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/commits", token)
                .post(commitJson.toString().toRequestBody(mediaJson)).build()
            val newCommitSha = httpClient.newCall(commitReq).executeCancellable(activeCalls) { r ->
                val raw = r.body?.string().orEmpty()
                if (!r.isSuccessful) error("Gagal membuat commit GitHub: $raw")
                json.parseToJsonElement(raw).jsonObject["sha"]?.jsonPrimitive?.contentOrNull ?: error("Commit SHA kosong")
            }

            if (effectiveBranchExists) {
                val patchBody = JSONObject().put("sha", newCommitSha).put("force", false).toString().toRequestBody(mediaJson)
                val refReq = buildRequest(
                    "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/refs/heads/${enc(diff.targetBranch)}",
                    token,
                ).patch(patchBody).build()
                httpClient.newCall(refReq).executeCancellable(activeCalls) { r ->
                    if (!r.isSuccessful) error("Gagal update ref branch ${diff.targetBranch}: ${r.body?.string()}")
                }
            } else {
                val createBody = JSONObject().put("ref", "refs/heads/${diff.targetBranch}").put("sha", newCommitSha).toString().toRequestBody(mediaJson)
                val refReq = buildRequest(
                    "https://api.github.com/repos/${enc(owner)}/${enc(repo)}/git/refs",
                    token,
                ).post(createBody).build()
                httpClient.newCall(refReq).executeCancellable(activeCalls) { r ->
                    if (!r.isSuccessful) error("Gagal membuat branch ${diff.targetBranch}: ${r.body?.string()}")
                }
            }

            val pushSummary = if (diff.isEmptyRepo) {
                "Repository kosong diinisialisasi & ${changed.size} file berhasil di-push ke ${diff.targetBranch}."
            } else {
                "Berhasil push ${changed.size} perubahan (+${diff.addedPaths.size}, ~${diff.modifiedPaths.size}, -${diff.deletedPaths.size}) ke ${diff.targetBranch}."
            }
            GitHubPushResult(
                ok = true,
                message = pushSummary,
                commitSha = newCommitSha,
                commitUrl = "https://github.com/$owner/$repo/commit/$newCommitSha",
                branch = diff.targetBranch,
            )
        }.getOrElse { e ->
            GitHubPushResult(ok = false, message = e.message ?: "Gagal push ke GitHub")
        }
    }

    fun buildProjectSystemSection(project: GitHubProjectContext?): String {
        if (project == null) return ""
        val lines = mutableListOf(
            "[KONTEKS REPOSITORY GITHUB TERHUBUNG]",
            "Repository: ${project.owner}/${project.repo} (branch: ${project.branch}${project.commitSha?.let { ", commit: ${it.take(8)}" } ?: ""})",
            "Total file terlacak: ${project.totalFiles}",
        )
        if (project.treePaths.isNotEmpty()) {
            lines.add("Daftar path file (sampel hingga 150):\n" + project.treePaths.take(150).joinToString("\n"))
        }
        if (project.pinnedFiles.isNotEmpty()) {
            lines.add("\n[PINNED FILES]")
            for (pf in project.pinnedFiles.take(8)) {
                lines.add("--- ${pf.path} ---\n${pf.content.take(12000)}")
            }
        }
        return lines.joinToString("\n")
    }
}
