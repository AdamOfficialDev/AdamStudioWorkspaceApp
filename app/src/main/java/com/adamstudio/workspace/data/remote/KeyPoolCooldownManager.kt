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
    private var roundRobinCursor = (0..999).random()

    private fun keyFingerprint(apiKey: String): String {
        val k = apiKey.trim()
        return if (k.length <= 10) k else "${k.take(6)}..${k.takeLast(4)}"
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
            persistLocked()
        }
    }

    suspend fun clearAllCooldowns() {
        mutex.withLock {
            cooldownMap.clear()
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
            val start = roundRobinCursor % keys.size
            roundRobinCursor = (roundRobinCursor + 1) % keys.size
            val rotated = keys.drop(start) + keys.take(start)

            for (item in rotated) {
                val idx = keys.indexOf(item)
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
                            } else if (resp.code == 401 || resp.code == 403 || (resp.code == 400 && respBody.contains("key", true))) {
                                recordCooldown(key, 900_000L, "invalid_key", resp.code, probeModel, respBody.take(160), "global")
                            } else if (resp.code == 429) {
                                recordCooldown(key, 60_000L, "rate_limit", 429, probeModel, "Rate limit (429)", "model")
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
