package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.KeyCooldownModelInfo
import com.adamstudio.workspace.data.model.KeyPoolStatusItem
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

@Serializable
data class KeyCooldownEntry(
    val until: Long = 0L,
    val reason: String = "rate_limit",
    val statusCode: Int? = null,
    val model: String? = null,
    val message: String? = null,
    val models: Map<String, KeyCooldownEntry> = emptyMap(),
)

data class CandidateKey(
    val key: String,
    val index: Int,
    val label: String,
    val until: Long = 0L,
)

data class GeminiKeyFailurePolicy(
    val durationMs: Long,
    val reason: String,
    val scope: String,
    val statusCode: Int,
)

private val INVALID_KEY_400_REGEX = Regex(
    """api[_ ]?key[_ ]?(?:invalid|not[_ ]?valid|expired|missing)|invalid[_ ]+api[_ ]?key""",
    RegexOption.IGNORE_CASE,
)
private val BILLING_CAP_REGEX = Regex(
    """spend(?:ing)?[_ ]?cap|monthly[_ ]?(?:quota|limit|budget|cap)|billing[_ ]?(?:account|limit|cap|disabled|inactive|required|not[_ ]?enabled)|insufficient[_ ]?(?:funds|credits|balance)|credit[s]?[_ ]?(?:exhausted|depleted|balance|limit)|prepay(?:ment)?""",
    RegexOption.IGNORE_CASE,
)
private val HARD_QUOTA_REGEX = Regex(
    """per[_ ]?day|daily[_ ]?(?:quota|limit)|requestsperday|tokensperday|generate_content_free_tier_requests|free[_ ]?tier[_ ]?(?:requests|tokens)|quota[_ ]?(?:exceeded|exhausted)""",
    RegexOption.IGNORE_CASE,
)
private val PER_MINUTE_REGEX = Regex(
    """per[_ ]?minute|requestsperminute|tokensperminute|\brpm\b|\btpm\b""",
    RegexOption.IGNORE_CASE,
)
private val RETRY_DELAY_JSON_REGEX = Regex(
    """"retryDelay"\s*:\s*"(\d+(?:\.\d+)?)s"""",
    RegexOption.IGNORE_CASE,
)

internal const val COOLDOWN_RATE_LIMIT_MS = 60_000L
internal const val COOLDOWN_OVERLOAD_MS = 15_000L
internal const val COOLDOWN_INVALID_KEY_MS = 900_000L // 15 minutes
internal const val COOLDOWN_DAILY_QUOTA_MS = 3_600_000L // 1 hour
internal const val COOLDOWN_BILLING_LIMIT_MS = 21_600_000L // 6 hours

internal fun classifyGeminiKeyFailure(
    statusCode: Int,
    message: String,
    rawBody: String = "",
    retryAfterHeaderSec: Long? = null,
): GeminiKeyFailurePolicy? {
    val combined = if (rawBody.isBlank()) message else "$message\n$rawBody"
    val parsedRetrySec = retryAfterHeaderSec
        ?: RETRY_DELAY_JSON_REGEX.find(combined)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toLong()

    return when {
        statusCode == 402 -> GeminiKeyFailurePolicy(
            durationMs = COOLDOWN_BILLING_LIMIT_MS,
            reason = "billing_limit",
            scope = "global",
            statusCode = statusCode,
        )
        statusCode == 400 -> when {
            INVALID_KEY_400_REGEX.containsMatchIn(message) -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_INVALID_KEY_MS,
                reason = "invalid_key",
                scope = "global",
                statusCode = statusCode,
            )
            BILLING_CAP_REGEX.containsMatchIn(combined) -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_BILLING_LIMIT_MS,
                reason = "billing_limit",
                scope = "global",
                statusCode = statusCode,
            )
            HARD_QUOTA_REGEX.containsMatchIn(combined) -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_DAILY_QUOTA_MS,
                reason = "quota_exhausted",
                scope = "global",
                statusCode = statusCode,
            )
            else -> null
        }
        statusCode == 401 || statusCode == 403 -> when {
            BILLING_CAP_REGEX.containsMatchIn(combined) -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_BILLING_LIMIT_MS,
                reason = "billing_limit",
                scope = "global",
                statusCode = statusCode,
            )
            else -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_INVALID_KEY_MS,
                reason = "invalid_key",
                scope = "global",
                statusCode = statusCode,
            )
        }
        statusCode == 429 -> when {
            BILLING_CAP_REGEX.containsMatchIn(combined) -> GeminiKeyFailurePolicy(
                durationMs = COOLDOWN_BILLING_LIMIT_MS,
                reason = "billing_limit",
                scope = "global",
                statusCode = statusCode,
            )
            !PER_MINUTE_REGEX.containsMatchIn(combined) &&
                Regex("""per[_ ]?day|daily[_ ]?(?:quota|limit)|requestsperday|tokensperday|generate_content_free_tier_requests""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ->
                GeminiKeyFailurePolicy(
                    durationMs = COOLDOWN_DAILY_QUOTA_MS,
                    reason = "quota_exhausted",
                    scope = "model",
                    statusCode = statusCode,
                )
            else -> {
                val transientMs = if (parsedRetrySec != null && parsedRetrySec > 0L) {
                    (parsedRetrySec * 1_000L).coerceIn(30_000L, 600_000L)
                } else {
                    COOLDOWN_RATE_LIMIT_MS
                }
                GeminiKeyFailurePolicy(
                    durationMs = transientMs,
                    reason = "rate_limit",
                    scope = "model",
                    statusCode = statusCode,
                )
            }
        }
        statusCode in 500..599 -> GeminiKeyFailurePolicy(
            durationMs = COOLDOWN_OVERLOAD_MS,
            reason = "overload",
            scope = "global",
            statusCode = statusCode,
        )
        else -> null
    }
}


class KeyPoolCooldownManager(
    private val loadCooldownJson: suspend () -> String?,
    private val saveCooldownJson: suspend (String) -> Unit,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    constructor(
        settingsStore: SettingsStore,
        httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build(),
    ) : this(
        loadCooldownJson = { settingsStore.loadCooldownStateJson() },
        saveCooldownJson = { raw -> settingsStore.saveCooldownStateJson(raw) },
        httpClient = httpClient,
    )
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val cooldownMap = LinkedHashMap<String, KeyCooldownEntry>()
    private var hydrated = false
    private var stickyKeyFingerprint: String? = null

    private fun keyFingerprint(apiKey: String): String {
        val k = apiKey.trim()
        val digest = MessageDigest.getInstance("SHA-256").digest(k.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun maskKeyLabel(key: String, idx: Int): String {
        val clean = key.trim()
        if (clean.length <= 10) return "Key #${idx + 1}"
        return "Key #${idx + 1} • ${clean.take(4)}...${clean.takeLast(4)}"
    }

    suspend fun ensureHydrated() {
        mutex.withLock {
            if (hydrated) return
            val raw = loadCooldownJson()
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val saved = json.decodeFromString<Map<String, KeyCooldownEntry>>(raw)
                    val now = System.currentTimeMillis()
                    saved.forEach { (fp, entry) ->
                        val activeModels = entry.models.filterValues { it.until > now }
                        if (entry.until > now || activeModels.isNotEmpty()) {
                            cooldownMap[fp] = entry.copy(models = activeModels)
                        }
                    }
                }
            }
            hydrated = true
        }
    }

    private suspend fun persistLocked() {
        runCatching {
            saveCooldownJson(json.encodeToString(cooldownMap))
        }
    }

    suspend fun recordCooldown(
        apiKey: String,
        durationMs: Long,
        reason: String,
        statusCode: Int?,
        model: String?,
        message: String?,
        scope: String = "model", // "global" | "model"
    ) {
        ensureHydrated()
        val fp = keyFingerprint(apiKey)
        val until = System.currentTimeMillis() + durationMs
        mutex.withLock {
            val prev = cooldownMap[fp] ?: KeyCooldownEntry()
            val updated = if (scope == "model" && !model.isNullOrBlank()) {
                val nextModels = prev.models.toMutableMap()
                nextModels[model] = KeyCooldownEntry(
                    until = until,
                    reason = reason,
                    statusCode = statusCode,
                    model = model,
                    message = message,
                )
                prev.copy(models = nextModels)
            } else {
                prev.copy(
                    until = until,
                    reason = reason,
                    statusCode = statusCode,
                    model = model,
                    message = message,
                )
            }
            cooldownMap[fp] = updated
            if (stickyKeyFingerprint == fp) {
                stickyKeyFingerprint = null
            }
            persistLocked()
        }
        com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.KEYPOOL,
            event = "key_cooldown",
            message = "Key ${fp.take(6)} cooldown ${durationMs / 1000}s (${reason}${statusCode?.let { " HTTP $it" }.orEmpty()})",
            httpStatus = statusCode,
            details = mapOf(
                "fingerprint" to fp.take(6),
                "reason" to reason,
                "scope" to scope,
                "model" to model.orEmpty(),
                "durationSec" to (durationMs / 1000L).toString(),
                "detail" to message.orEmpty().take(200),
            ),
        )
    }

    suspend fun markKeyHealthy(apiKey: String) {
        val clean = apiKey.trim()
        if (clean.isBlank()) return
        ensureHydrated()
        val fp = keyFingerprint(clean)
        mutex.withLock {
            stickyKeyFingerprint = fp
        }
    }

    suspend fun recordLiveFailureIfApplicable(
        apiKey: String,
        model: String,
        statusCode: Int?,
        message: String,
    ): Boolean {
        val clean = apiKey.trim()
        if (clean.isBlank()) return false
        val inferredCode = statusCode ?: when {
            message.contains("resource exhausted", ignoreCase = true) ||
                message.contains("quota", ignoreCase = true) ||
                message.contains("rate limit", ignoreCase = true) -> 429
            message.contains("api key", ignoreCase = true) ||
                message.contains("unauthenticated", ignoreCase = true) ||
                message.contains("permission denied", ignoreCase = true) -> 403
            else -> return false
        }
        val policy = classifyGeminiKeyFailure(
            statusCode = inferredCode,
            message = message.take(240),
            rawBody = message,
        ) ?: return false
        recordCooldown(
            apiKey = clean,
            durationMs = policy.durationMs,
            reason = policy.reason,
            statusCode = policy.statusCode,
            model = model,
            message = message.take(160),
            scope = policy.scope,
        )
        return true
    }

    suspend fun clearAllCooldowns() {
        mutex.withLock {
            cooldownMap.clear()
            stickyKeyFingerprint = null
            hydrated = true
            persistLocked()
        }
    }

    data class KeyState(
        val isInvalid: Boolean,
        val cooling: Boolean,
        val until: Long,
        val remainingSec: Int,
        val reason: String?,
        val statusCode: Int?,
        val model: String?,
        val message: String?,
        val cooldownModels: List<KeyCooldownModelInfo>,
    )

    private fun getKeyStateLocked(apiKey: String, targetModel: String, now: Long): KeyState {
        val fp = keyFingerprint(apiKey)
        val entry = cooldownMap[fp]
            ?: return KeyState(false, false, 0L, 0, null, null, null, null, emptyList())
        val globalActive = entry.until > now
        val activeModels = entry.models.mapNotNull { (m, info) ->
            if (info.until > now) {
                KeyCooldownModelInfo(
                    model = m,
                    remainingSec = ceil((info.until - now) / 1000.0).toInt(),
                    reason = info.reason,
                    statusCode = info.statusCode,
                    message = info.message,
                )
            } else {
                null
            }
        }
        val targetModelInfo = if (targetModel.isNotBlank()) entry.models[targetModel]?.takeIf { it.until > now } else null
        val activeUntil = maxOf(if (globalActive) entry.until else 0L, targetModelInfo?.until ?: 0L)
        val isInvalid = globalActive && entry.reason == "invalid_key"
        val cooling = activeUntil > now
        val effective = targetModelInfo ?: entry.takeIf { globalActive }
        return KeyState(
            isInvalid = isInvalid,
            cooling = cooling,
            until = activeUntil,
            remainingSec = if (cooling) ceil((activeUntil - now) / 1000.0).toInt() else 0,
            reason = effective?.reason,
            statusCode = effective?.statusCode,
            model = effective?.model,
            message = effective?.message,
            cooldownModels = activeModels,
        )
    }

    suspend fun getKeyState(apiKey: String, targetModel: String = ""): KeyState {
        ensureHydrated()
        val now = System.currentTimeMillis()
        return mutex.withLock {
            getKeyStateLocked(apiKey, targetModel, now)
        }
    }

    suspend fun buildOrderedCandidates(
        keys: List<String>,
        excludeKeys: Set<String> = emptySet(),
        targetModel: String = "",
    ): List<CandidateKey> {
        if (keys.isEmpty()) return emptyList()
        ensureHydrated()
        val now = System.currentTimeMillis()
        val ready = mutableListOf<CandidateKey>()
        val cooling = mutableListOf<CandidateKey>()
        val invalid = mutableListOf<CandidateKey>()
        val excluded = mutableListOf<CandidateKey>()

        mutex.withLock {
            // Sticky-first ordering keeps the same project/key warm for Context Caching
            // and Files API uploads; only advances when the sticky key cools down/fails.
            for (idx in keys.indices) {
                val item = keys[idx]
                val label = maskKeyLabel(item, idx)
                val state = getKeyStateLocked(item, targetModel, now)
                val candidate = CandidateKey(key = item, index = idx, label = label, until = state.until)
                when {
                    excludeKeys.contains(item) -> excluded.add(candidate)
                    state.isInvalid -> invalid.add(candidate)
                    state.cooling -> cooling.add(candidate)
                    else -> ready.add(candidate)
                }
            }
            val stickyFp = stickyKeyFingerprint
            if (stickyFp != null) {
                val stickyPos = ready.indexOfFirst { keyFingerprint(it.key) == stickyFp }
                if (stickyPos > 0) {
                    val chosen = ready.removeAt(stickyPos)
                    ready.add(0, chosen)
                } else if (stickyPos < 0) {
                    stickyKeyFingerprint = ready.firstOrNull()?.let { keyFingerprint(it.key) }
                }
            } else {
                stickyKeyFingerprint = ready.firstOrNull()?.let { keyFingerprint(it.key) }
            }
        }
        cooling.sortBy { it.until }
        return ready + cooling + invalid + excluded
    }

    suspend fun getStatusSnapshot(
        rawKeys: String,
        targetModel: String = "",
        probe: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): KeyPoolStatusSummary {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawKeys)
        ensureHydrated()

        if (probe && keys.isNotEmpty()) {
            val probeModel = targetModel.ifBlank { "gemini-3.8-flash" }
            val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
            val endpoint = "$baseUrl/v1beta/models/${
                URLEncoder.encode(probeModel, "UTF-8")
            }:countTokens"
            val body = """{"contents":[{"role":"user","parts":[{"text":"ping"}]}]}"""
                .toRequestBody("application/json".toMediaType())

            withContext(Dispatchers.IO) {
                keys.forEach { key ->
                    runCatching {
                        val req = Request.Builder()
                            .url(endpoint)
                            .addHeader("Content-Type", "application/json")
                            .addHeader("x-goog-api-key", key)
                            .post(body)
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            val respBody = resp.body?.string().orEmpty()
                            if (resp.isSuccessful) {
                                // Clear active cooldown for this key/model
                                val fp = keyFingerprint(key)
                                mutex.withLock {
                                    cooldownMap.remove(fp)
                                    persistLocked()
                                }
                            } else {
                                val retryAfterSec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                                val policy = classifyGeminiKeyFailure(
                                    statusCode = resp.code,
                                    message = respBody.take(240),
                                    rawBody = respBody,
                                    retryAfterHeaderSec = retryAfterSec,
                                )
                                if (policy != null && policy.reason != "overload") {
                                    recordCooldown(
                                        apiKey = key,
                                        durationMs = policy.durationMs,
                                        reason = policy.reason,
                                        statusCode = resp.code,
                                        model = probeModel,
                                        message = respBody.take(160),
                                        scope = policy.scope,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val items = keys.mapIndexed { idx, key ->
            val st = getKeyState(key, targetModel)
            val status = when {
                st.isInvalid -> "invalid"
                st.cooling -> "cooldown"
                else -> "ready"
            }
            KeyPoolStatusItem(
                index = idx,
                label = maskKeyLabel(key, idx),
                status = status,
                cooldownRemainingSec = st.remainingSec,
                reason = st.reason,
                statusCode = st.statusCode,
                model = st.model,
                message = st.message,
                cooldownModels = st.cooldownModels,
            )
        }

        return KeyPoolStatusSummary(
            total = items.size,
            ready = items.count { it.status == "ready" },
            cooldown = items.count { it.status == "cooldown" },
            invalid = items.count { it.status == "invalid" },
            items = items,
            probed = probe,
        )
    }
}
