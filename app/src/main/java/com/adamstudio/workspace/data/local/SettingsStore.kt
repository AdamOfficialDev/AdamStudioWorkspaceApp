package com.adamstudio.workspace.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "adam_studio_prefs")

internal val SETTINGS_JSON_KEY = stringPreferencesKey("settings_json_v3")
internal val UNLOCK_100_CAPACITY_KEY = booleanPreferencesKey("unlock_100_capacity_v1")

internal fun observeSettingsFromPreferences(
    prefsFlow: Flow<Preferences>,
    decodeAndDecrypt: (raw: String?, unlockedMigrated: Boolean) -> AppSettings,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<AppSettings> = prefsFlow
    .map { prefs -> prefs[SETTINGS_JSON_KEY] to (prefs[UNLOCK_100_CAPACITY_KEY] == true) }
    .distinctUntilChanged()
    .map { (raw, unlockedMigrated) -> decodeAndDecrypt(raw, unlockedMigrated) }
    .flowOn(ioDispatcher)

class SettingsStore(
    private val context: Context,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    },
) {
    private val vault = SecretVault(context)

    val isEncryptionReady: Boolean
        get() = vault.isEncryptionReady

    private val KEY_SETTINGS = SETTINGS_JSON_KEY
    private val KEY_ACTIVE_CONV_ID = stringPreferencesKey("active_conversation_id")
    private val KEY_ACTIVE_MODEL_ID = stringPreferencesKey("active_model_id")
    private val KEY_COOLDOWNS_JSON = stringPreferencesKey("key_cooldowns_json_v1")
    private val KEY_UNLOCK_100_V1 = UNLOCK_100_CAPACITY_KEY

    val settingsFlow: Flow<AppSettings> = observeSettingsFromPreferences(
        prefsFlow = context.studioDataStore.data,
        decodeAndDecrypt = ::decodeAndDecryptSettings,
        ioDispatcher = Dispatchers.IO,
    )

    private fun decodeAndDecryptSettings(raw: String?, unlockedMigrated: Boolean): AppSettings {
        if (raw.isNullOrBlank()) return AppSettings()
        val decoded = runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
        val decrypted = decoded.copy(
            apiKey = vault.decrypt(decoded.apiKey),
            githubToken = vault.decrypt(decoded.githubToken),
            daytonaApiKey = vault.decrypt(decoded.daytonaApiKey),
            cloudflareTunnelToken = vault.decrypt(decoded.cloudflareTunnelToken),
            autoFallbackOnOverload = false,
            imageModelId = ModelCatalog.normalizeModelIdInput(decoded.imageModelId)
                .ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID },
            ttsModelId = ModelCatalog.normalizeModelIdInput(decoded.ttsModelId)
                .ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
        )
        return if (!unlockedMigrated) {
            decrypted.copy(
                autoFallbackOnOverload = false,
                enableTieredModelRouting = false,
                maxOutputTokens = if (decrypted.maxOutputTokens <= 24576) 65536 else decrypted.maxOutputTokens,
            )
        } else {
            decrypted
        }
    }

    val activeConversationIdFlow: Flow<String?> = context.studioDataStore.data
        .map { prefs -> prefs[KEY_ACTIVE_CONV_ID] }
        .distinctUntilChanged()

    val activeModelIdFlow: Flow<String> = context.studioDataStore.data
        .map { prefs ->
            prefs[KEY_ACTIVE_MODEL_ID]?.takeIf { it.isNotBlank() } ?: ModelCatalog.DEFAULT_MODEL_ID
        }
        .distinctUntilChanged()

    suspend fun migratePlaintextSecretsIfNeeded() {
        val prefs = context.studioDataStore.data.first()
        val raw = prefs[KEY_SETTINGS]
        val unlockDone = prefs[KEY_UNLOCK_100_V1] == true
        if (raw.isNullOrBlank()) {
            if (!unlockDone) {
                context.studioDataStore.edit { it[KEY_UNLOCK_100_V1] = true }
            }
            return
        }
        val stored = runCatching { json.decodeFromString<AppSettings>(raw) }.getOrNull() ?: return
        val needsSecretMigration = vault.isEncryptionReady && listOf(
            stored.apiKey,
            stored.githubToken,
            stored.daytonaApiKey,
            stored.cloudflareTunnelToken,
        ).any { it.isNotBlank() && !it.startsWith(SecretVault.CIPHER_PREFIX) }
        if (!needsSecretMigration && unlockDone) return
        if (!vault.isEncryptionReady && !unlockDone) {
            val updated = stored.copy(
                autoFallbackOnOverload = false,
                enableTieredModelRouting = false,
                maxOutputTokens = if (stored.maxOutputTokens <= 24576) 65536 else stored.maxOutputTokens,
            )
            context.studioDataStore.edit { p ->
                p[KEY_SETTINGS] = json.encodeToString(updated)
                p[KEY_UNLOCK_100_V1] = true
            }
            return
        }
        val decrypted = stored.copy(
            apiKey = vault.decrypt(stored.apiKey),
            githubToken = vault.decrypt(stored.githubToken),
            daytonaApiKey = vault.decrypt(stored.daytonaApiKey),
            cloudflareTunnelToken = vault.decrypt(stored.cloudflareTunnelToken),
            autoFallbackOnOverload = false,
            enableTieredModelRouting = if (!unlockDone) false else stored.enableTieredModelRouting,
            maxOutputTokens = if (!unlockDone && stored.maxOutputTokens <= 24576) 65536 else stored.maxOutputTokens,
        )
        runCatching { saveSettings(decrypted) }
    }

    private fun protectSecretField(incoming: String, existingRaw: String): String {
        if (incoming.isBlank()) {
            return if (!vault.isEncryptionReady && existingRaw.startsWith(SecretVault.CIPHER_PREFIX)) {
                existingRaw
            } else {
                ""
            }
        }
        if (incoming.startsWith(SecretVault.CIPHER_PREFIX)) return incoming
        if (!vault.isEncryptionReady && existingRaw == incoming) {
            return existingRaw
        }
        return vault.encrypt(incoming)
    }

    suspend fun saveSettings(settings: AppSettings) {
        val cleanCustomModels = settings.customSavedModels
            .map { ModelCatalog.normalizeModelIdInput(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
        val cleanCustomImageModels = settings.customSavedImageModels
            .map { ModelCatalog.normalizeModelIdInput(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
        val cleanCustomTtsModels = settings.customSavedTtsModels
            .map { ModelCatalog.normalizeModelIdInput(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
        val sanitized = settings.copy(
            autoFallbackOnOverload = false,
            fallbackModel = "",
            tieredFastModel = ModelCatalog.normalizeModelIdInput(settings.tieredFastModel),
            tieredWorkerModel = ModelCatalog.normalizeModelIdInput(settings.tieredWorkerModel),
            liveUiSubAgentModel = ModelCatalog.normalizeModelIdInput(settings.liveUiSubAgentModel),
            customSavedModels = cleanCustomModels,
            imageModelId = ModelCatalog.normalizeModelIdInput(settings.imageModelId)
                .ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID },
            ttsModelId = ModelCatalog.normalizeModelIdInput(settings.ttsModelId)
                .ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
            customSavedImageModels = cleanCustomImageModels,
            customSavedTtsModels = cleanCustomTtsModels,
            contextRecentMessages = settings.contextRecentMessages.coerceIn(1, 500),
            contextCompactBatchSize = settings.contextCompactBatchSize.coerceIn(2, 100),
            contextKeepCodeBlocks = settings.contextKeepCodeBlocks.coerceIn(0, 20),
            autoContinueMaxRetries = settings.autoContinueMaxRetries.coerceIn(1, 20),
            maxOutputTokens = settings.maxOutputTokens.coerceIn(256, 65536),
        )
        val existingRawSettings = context.studioDataStore.data.first()[KEY_SETTINGS]
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() }
        val encryptedForDisk = sanitized.copy(
            apiKey = protectSecretField(sanitized.apiKey, existingRawSettings?.apiKey.orEmpty()),
            githubToken = protectSecretField(sanitized.githubToken, existingRawSettings?.githubToken.orEmpty()),
            daytonaApiKey = protectSecretField(sanitized.daytonaApiKey, existingRawSettings?.daytonaApiKey.orEmpty()),
            cloudflareTunnelToken = protectSecretField(
                sanitized.cloudflareTunnelToken,
                existingRawSettings?.cloudflareTunnelToken.orEmpty(),
            ),
        )
        context.studioDataStore.edit { prefs ->
            prefs[KEY_SETTINGS] = json.encodeToString(encryptedForDisk)
            prefs[KEY_UNLOCK_100_V1] = true
        }
    }

    suspend fun saveActiveConversationId(id: String?) {
        context.studioDataStore.edit { prefs ->
            if (id.isNullOrBlank()) {
                prefs.remove(KEY_ACTIVE_CONV_ID)
            } else {
                prefs[KEY_ACTIVE_CONV_ID] = id
            }
        }
    }

    suspend fun saveActiveModelId(modelId: String) {
        val clean = ModelCatalog.normalizeModelIdInput(modelId).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        context.studioDataStore.edit { prefs ->
            prefs[KEY_ACTIVE_MODEL_ID] = clean
        }
    }

    suspend fun loadCooldownStateJson(): String? {
        return context.studioDataStore.data.first()[KEY_COOLDOWNS_JSON]
    }

    suspend fun saveCooldownStateJson(raw: String) {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_COOLDOWNS_JSON] = raw
        }
    }
}
