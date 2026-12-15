package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal object GeminiWebResearchTools {

    private const val MAX_FETCH_BYTES = 512 * 1024
    private const val MAX_REDIRECTS = 3
    private val MEDIA_JSON = "application/json; charset=utf-8".toMediaType()

    private val BLOCKED_HOST_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".arpa",
        ".home",
        ".lan",
    )

    private val BLOCKED_EXACT_HOSTS = setOf(
        "localhost",
        "0.0.0.0",
        "metadata.google.internal",
        "metadata",
        "169.254.169.254",
    )

    fun isPublicRoutableAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        val bytes = addr.address
        when (addr) {
            is Inet4Address -> {
                if (bytes.size != 4) return false
                return isPublicIpv4Bytes(bytes[0], bytes[1], bytes[2], bytes[3])
            }
            is Inet6Address -> {
                if (bytes.size != 16) return false
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // ULA fc00::/7
                if ((b0 and 0xFE) == 0xFC) return false
                // Link-local fe80::/10
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
                // IPv4-mapped ::ffff:0:0/96 or IPv4-compatible ::w.x.y.z
                val isV4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                if (isV4Mapped) {
                    return isPublicIpv4Bytes(bytes[12], bytes[13], bytes[14], bytes[15])
                }
                val isZeroPrefix96 = (0..11).all { bytes[it].toInt() == 0 }
                if (isZeroPrefix96) {
                    // Covers ::, ::1, and IPv4-compatible addresses
                    if ((bytes[12].toInt() == 0 && bytes[13].toInt() == 0 && bytes[14].toInt() == 0 && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1))) {
                        return false
                    }
                    return isPublicIpv4Bytes(bytes[12], bytes[13], bytes[14], bytes[15])
                }
                // NAT64 64:ff9b::/96
                if (b0 == 0x00 && b1 == 0x64 && (bytes[2].toInt() and 0xFF) == 0xFF && (bytes[3].toInt() and 0xFF) == 0x9B &&
                    (4..11).all { bytes[it].toInt() == 0 }
                ) {
                    return isPublicIpv4Bytes(bytes[12], bytes[13], bytes[14], bytes[15])
                }
                // 6to4 2002::/16
                if (b0 == 0x20 && b1 == 0x02) {
                    return isPublicIpv4Bytes(bytes[2], bytes[3], bytes[4], bytes[5])
                }
                // Documentation 2001:db8::/32
                if (b0 == 0x20 && b1 == 0x01 && (bytes[2].toInt() and 0xFF) == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8) {
                    return false
                }
                return true
            }
            else -> return false
        }
    }

    private fun isPublicIpv4Bytes(raw0: Byte, raw1: Byte, raw2: Byte, raw3: Byte): Boolean {
        val b0 = raw0.toInt() and 0xFF
        val b1 = raw1.toInt() and 0xFF
        val b2 = raw2.toInt() and 0xFF
        val b3 = raw3.toInt() and 0xFF
        if (b0 == 0) return false // 0.0.0.0/8
        if (b0 == 10) return false // 10.0.0.0/8
        if (b0 == 127) return false // 127.0.0.0/8 loopback
        if (b0 == 169 && b1 == 254) return false // 169.254.0.0/16 link-local / cloud metadata
        if (b0 == 172 && b1 in 16..31) return false // 172.16.0.0/12
        if (b0 == 192 && b1 == 168) return false // 192.168.0.0/16
        if (b0 == 100 && b1 in 64..127) return false // 100.64.0.0/10 CGNAT
        if (b0 == 192 && b1 == 0 && b2 == 0) return false // 192.0.0.0/24
        if (b0 == 192 && b1 == 0 && b2 == 2) return false // TEST-NET-1
        if (b0 == 198 && b1 in 18..19) return false // 198.18.0.0/15 benchmark
        if (b0 == 198 && b1 == 51 && b2 == 100) return false // TEST-NET-2
        if (b0 == 203 && b1 == 0 && b2 == 113) return false // TEST-NET-3
        if (b0 >= 224) return false // multicast / reserved (240.0.0.0/4 & 255.255.255.255)
        val isAllZero = b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0
        return !isAllZero
    }

    fun validatePublicHttpUrl(
        rawUrl: String,
        dnsResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ): Result<HttpUrl> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL tidak boleh kosong."))
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Format URL tidak valid atau skema bukan http/https."))
        if (parsed.scheme !in setOf("http", "https")) {
            return Result.failure(IllegalArgumentException("Hanya skema http/https yang diizinkan."))
        }
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return Result.failure(IllegalArgumentException("URL dengan kredensial userinfo tidak diizinkan."))
        }
        val host = parsed.host.trim().trimEnd('.').lowercase()
        if (host.isEmpty() || host in BLOCKED_EXACT_HOSTS || BLOCKED_HOST_SUFFIXES.any { host.endsWith(it) }) {
            return Result.failure(IllegalArgumentException("Host internal atau lokal diblokir ($host)."))
        }
        val resolved = runCatching { dnsResolver(host) }.getOrElse { err ->
            return Result.failure(IllegalStateException("Gagal DNS resolve untuk $host: ${err.message ?: "unknown"}"))
        }
        if (resolved.isEmpty()) {
            return Result.failure(IllegalStateException("DNS tidak mengembalikan alamat IP untuk $host."))
        }
        for (addr in resolved) {
            if (!isPublicRoutableAddress(addr)) {
                return Result.failure(IllegalArgumentException("Alamat IP tujuan termasuk jaringan privat/lokal/metadata dan diblokir demi keamanan."))
            }
        }
        return Result.success(parsed)
    }

    fun extractReadableTextFromHtml(rawHtml: String): Pair<String, String> {
        val titleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(rawHtml)
        val rawTitle = titleMatch?.groupValues?.getOrNull(1).orEmpty()
        val title = decodeHtmlEntities(rawTitle.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(180)

        var text = rawHtml
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<(script|style|noscript|svg|template)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n")
            .replace(Regex("</?(h[1-6]|p|div|section|article|header|footer|main|aside|li|tr|pre|blockquote|hr|br)[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<td[^>]*>", RegexOption.IGNORE_CASE), " | ")
            .replace(Regex("<[^>]+>"), " ")

        text = decodeHtmlEntities(text)
        val cleanedLines = text.lineSequence()
            .map { it.replace(Regex("[\\t\\x0B\\f\\r ]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return title to cleanedLines.joinToString("\n")
    }

    private fun decodeHtmlEntities(input: String): String {
        val named = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&#x27;", "'")
            .replace("&#x2F;", "/")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&copy;", "©")
            .replace("&reg;", "®")
        return Regex("&#(x?[0-9a-fA-F]+);").replace(named) { m ->
            val raw = m.groupValues[1]
            val cp = runCatching {
                if (raw.startsWith("x", ignoreCase = true)) raw.substring(1).toInt(16) else raw.toInt(10)
            }.getOrNull()
            if (cp != null && cp in 32..0x10FFFF && cp !in 0xD800..0xDFFF) {
                String(Character.toChars(cp))
            } else {
                m.value
            }
        }
    }

    suspend fun fetchUrlCleanText(
        rawUrl: String,
        maxChars: Int = 10_000,
        offsetChars: Int = 0,
        httpClient: OkHttpClient,
        activeCalls: MutableSet<Call>,
        dnsResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ): AgentToolResult = withContext(Dispatchers.IO) {
        val safeMaxChars = maxChars.coerceIn(500, 12_000)
        val safeOffset = offsetChars.coerceAtLeast(0)
        val initialUrl = validatePublicHttpUrl(rawUrl, dnsResolver).getOrElse { err ->
            val msg = err.message ?: "URL tidak valid."
            return@withContext AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("url", rawUrl)
                    .put("error", msg)
                    .put("summary", "Diblokir: ${msg.take(65)}"),
            )
        }

        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val resolved = dnsResolver(hostname).toList()
                        if (resolved.isEmpty() || resolved.any { !isPublicRoutableAddress(it) }) {
                            throw java.net.UnknownHostException("Blocked non-public DNS resolution for $hostname")
                        }
                        return resolved
                    }
                },
            )
            .build()

        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val req = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", "AdamStudio-DocsReader/1.0")
                .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json,text/markdown;q=0.9,*/*;q=0.5")
                .build()

            val hopResult = suspendRunCatching {
                noRedirectClient.newCall(req).executeCancellable(activeCalls) { resp ->
                    val status = resp.code
                    if (status in setOf(301, 302, 303, 307, 308)) {
                        val location = resp.header("Location").orEmpty().trim()
                        if (location.isBlank()) {
                            return@executeCancellable Triple(status, null as HttpUrl?, "Redirect tanpa header Location.")
                        }
                        val resolvedTarget = currentUrl.resolve(location)
                            ?: return@executeCancellable Triple(status, null as HttpUrl?, "URL redirect tidak valid.")
                        return@executeCancellable Triple(status, resolvedTarget, null as String?)
                    }

                    if (!resp.isSuccessful) {
                        return@executeCancellable Triple(status, null as HttpUrl?, "HTTP $status ${resp.message}")
                    }

                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    val isReadable = contentType.isBlank() ||
                        contentType.contains("text/") ||
                        contentType.contains("json") ||
                        contentType.contains("xml") ||
                        contentType.contains("javascript") ||
                        contentType.contains("yaml")
                    if (!isReadable) {
                        return@executeCancellable Triple(
                            status,
                            null as HttpUrl?,
                            "Tipe konten biner ($contentType) tidak didukung untuk pembacaan teks.",
                        )
                    }

                    val body = resp.body ?: return@executeCancellable Triple(status, null as HttpUrl?, "Body respons kosong.")
                    val charset = body.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
                    val buf = ByteArray(8192)
                    val baos = ByteArrayOutputStream()
                    var totalRead = 0
                    body.byteStream().use { input ->
                        while (totalRead < MAX_FETCH_BYTES) {
                            val read = input.read(buf, 0, minOf(buf.size, MAX_FETCH_BYTES - totalRead))
                            if (read <= 0) break
                            baos.write(buf, 0, read)
                            totalRead += read
                        }
                    }
                    val rawStr = String(baos.toByteArray(), charset)
                    val isHtml = contentType.contains("html") ||
                        rawStr.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                        rawStr.trimStart().startsWith("<html", ignoreCase = true)
                    val (title, extracted) = if (isHtml) {
                        extractReadableTextFromHtml(rawStr)
                    } else {
                        "" to rawStr
                    }
                    val sliced = if (safeOffset >= extracted.length) {
                        ""
                    } else {
                        extracted.substring(safeOffset, minOf(extracted.length, safeOffset + safeMaxChars))
                    }
                    val isTruncated = safeOffset + sliced.length < extracted.length
                    return@executeCancellable Triple(
                        status,
                        currentUrl,
                        JSONObject()
                            .put("ok", true)
                            .put("url", initialUrl.toString())
                            .put("finalUrl", currentUrl.toString())
                            .put("statusCode", status)
                            .put("title", title)
                            .put("contentType", contentType.ifBlank { "text/plain" })
                            .put("totalChars", extracted.length)
                            .put("offsetChars", safeOffset)
                            .put("returnedChars", sliced.length)
                            .put("truncated", isTruncated)
                            .put("content", sliced)
                            .put(
                                "summary",
                                buildString {
                                    append("HTTP $status • ${sliced.length}/${extracted.length} kar.")
                                    if (title.isNotBlank()) append(" • ${title.take(40)}")
                                },
                            )
                            .toString(),
                    )
                }
            }.getOrElse { err ->
                val msg = err.message ?: "Gagal mengambil URL"
                return@withContext AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("url", currentUrl.toString())
                        .put("error", msg)
                        .put("summary", "Fetch gagal: ${msg.take(65)}"),
                )
            }

            val (status, nextUrl, payloadOrErr) = hopResult
            if (status in setOf(301, 302, 303, 307, 308)) {
                if (nextUrl == null) {
                    val msg = payloadOrErr ?: "Redirect tidak valid."
                    return@withContext AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("url", currentUrl.toString()).put("error", msg).put("summary", msg.take(70)),
                    )
                }
                if (hop == MAX_REDIRECTS) {
                    return@withContext AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("url", currentUrl.toString())
                            .put("error", "Terlalu banyak redirect (> $MAX_REDIRECTS).")
                            .put("summary", "Terlalu banyak redirect"),
                    )
                }
                currentUrl = validatePublicHttpUrl(nextUrl.toString(), dnsResolver).getOrElse { err ->
                    val msg = err.message ?: "Redirect tujuan diblokir."
                    return@withContext AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("url", nextUrl.toString())
                            .put("error", msg)
                            .put("summary", "Redirect diblokir"),
                    )
                }
                continue
            }

            if (nextUrl == null) {
                val msg = payloadOrErr ?: "Gagal membaca konten."
                return@withContext AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("url", currentUrl.toString()).put("statusCode", status).put("error", msg).put("summary", msg.take(70)),
                )
            }

            val okJson = JSONObject(payloadOrErr!!)
            return@withContext AgentToolResult(true, okJson)
        }

        AgentToolResult(false, JSONObject().put("ok", false).put("error", "Gagal menyelesaikan permintaan URL."))
    }

    suspend fun searchDocsWithGrounding(
        query: String,
        preferredModel: String,
        settings: AppSettings,
        keyPoolManager: KeyPoolCooldownManager,
        httpClient: OkHttpClient,
        activeCalls: MutableSet<Call>,
    ): AgentToolResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return@withContext AgentToolResult(false, JSONObject().put("ok", false).put("error", "Parameter query wajib diisi."))
        }
        val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
        if (apiKeys.isEmpty()) {
            return@withContext AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Gemini API Key belum diisi untuk melakukan pencarian web Google Search grounding.")
                    .put("summary", "API key kosong"),
            )
        }

        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(settings.geminiBaseUrl)
        val primarySearchModel = ModelCatalog.normalizeModelIdInput(preferredModel)
            .takeIf { it.isNotBlank() && !it.contains("image", ignoreCase = true) }
            ?: ModelCatalog.DEFAULT_MODEL_ID
        val modelCandidates = listOf(primarySearchModel)

        val searchPrompt = buildString {
            appendLine("Cari dokumentasi resmi, release notes, atau referensi teknis terkini untuk query berikut:")
            appendLine(cleanQuery)
            appendLine()
            appendLine("Berikan ringkasan teknis yang akurat, padat, mencakup versi/API/contoh penggunaan terbaru, dan sertakan referensi sumbernya.")
        }

        var lastError = "Pencarian dokumentasi gagal."
        for (modelId in modelCandidates) {
            val candidates = keyPoolManager.buildOrderedCandidates(apiKeys, targetModel = modelId)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(modelId, "UTF-8")}:generateContent"
            val effectiveSearchThinking = ModelCatalog.resolveValidThinkingLevel(modelId, settings.thinkingLevel)
            val genConfig = JSONObject().put("maxOutputTokens", settings.maxOutputTokens.coerceAtLeast(8192))
            if (effectiveSearchThinking != com.adamstudio.workspace.data.model.ThinkingLevel.OFF) {
                val apiLevel = ModelCatalog.THINKING_LEVEL_META[effectiveSearchThinking]?.apiValue ?: "MEDIUM"
                genConfig.put(
                    "thinkingConfig",
                    JSONObject()
                        .put("includeThoughts", false)
                        .put("thinkingLevel", apiLevel),
                )
            }
            for (cand in candidates.take(4)) {
                val payload = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", searchPrompt))),
                        ),
                    )
                    .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
                    .put("generationConfig", genConfig)

                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toString().toRequestBody(MEDIA_JSON))
                    .build()

                val parsedResult = suspendRunCatching {
                    httpClient.newCall(req).executeCancellable(activeCalls) { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            lastError = extractGeminiErrorMessage(raw, resp.code)
                            if (resp.code == 429 || resp.code >= 500) {
                                keyPoolManager.recordCooldown(cand.key, 15_000L, "web_search", resp.code, modelId, lastError, "global")
                            }
                            return@executeCancellable null
                        }
                        val root = JSONObject(raw)
                        val candidate0 = root.optJSONArray("candidates")?.optJSONObject(0) ?: return@executeCancellable null
                        val parts = candidate0.optJSONObject("content")?.optJSONArray("parts")
                        val answerSb = StringBuilder()
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val p = parts.optJSONObject(i) ?: continue
                                if (!p.optBoolean("thought", false)) {
                                    answerSb.append(p.optString("text"))
                                }
                            }
                        }
                        val answerText = answerSb.toString().trim()
                        val gm = candidate0.optJSONObject("groundingMetadata")
                        val sourcesArr = JSONArray()
                        val seenUrls = HashSet<String>()
                        val chunks = gm?.optJSONArray("groundingChunks")
                        if (chunks != null) {
                            for (i in 0 until chunks.length()) {
                                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                                val url = web.optString("uri").trim()
                                if (url.isNotBlank() && seenUrls.add(url)) {
                                    sourcesArr.put(
                                        JSONObject()
                                            .put("title", web.optString("title", url))
                                            .put("url", url),
                                    )
                                }
                            }
                        }
                        val queriesUsed = JSONArray()
                        gm?.optJSONArray("webSearchQueries")?.let { qs ->
                            for (i in 0 until qs.length()) {
                                val q = qs.optString(i).trim()
                                if (q.isNotBlank()) queriesUsed.put(q)
                            }
                        }
                        if (answerText.isBlank() && sourcesArr.length() == 0) {
                            null
                        } else {
                            JSONObject()
                                .put("ok", true)
                                .put("query", cleanQuery)
                                .put("modelUsed", modelId)
                                .put("answer", answerText.take(9000))
                                .put("sources", sourcesArr)
                                .put("queriesUsed", queriesUsed)
                                .put("summary", "Ditemukan ${sourcesArr.length()} sumber untuk \"${cleanQuery.take(40)}\"")
                        }
                    }
                }.onFailure { lastError = it.message ?: lastError }.getOrNull()

                if (parsedResult != null) {
                    return@withContext AgentToolResult(true, parsedResult)
                }
            }
        }

        AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("query", cleanQuery)
                .put("error", lastError)
                .put("summary", "Search gagal: ${lastError.take(65)}"),
        )
    }
}
