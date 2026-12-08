package com.adamstudio.workspace.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "adam_studio_prefs")

class SettingsStore(
    private val context: Context,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    },
) {
    private val KEY_SETTINGS = stringPreferencesKey("settings_json_v3")
    private val KEY_ACTIVE_CONV_ID = stringPreferencesKey("active_conversation_id")
    private val KEY_ACTIVE_MODEL_ID = stringPreferencesKey("active_model_id")
    private val KEY_COOLDOWNS_JSON = stringPreferencesKey("key_cooldowns_json_v1")

    val settingsFlow: Flow<AppSettings> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_SETTINGS]
        if (raw.isNullOrBlank()) {
            AppSettings()
        } else {
            runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
        }
    }

    val activeConversationIdFlow: Flow<String?> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_ACTIVE_CONV_ID]
    }

    val activeModelIdFlow: Flow<String> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_ACTIVE_MODEL_ID]?.takeIf { it.isNotBlank() } ?: ModelCatalog.DEFAULT_MODEL_ID
    }

    suspend fun getSettingsOnce(): AppSettings = settingsFlow.first()

    suspend fun saveSettings(settings: AppSettings) {
        val sanitized = settings.copy(
            contextRecentMessages = settings.contextRecentMessages.coerceIn(1, 500),
            contextCompactBatchSize = settings.contextCompactBatchSize.coerceIn(2, 100),
            contextKeepCodeBlocks = settings.contextKeepCodeBlocks.coerceIn(0, 20),
            autoContinueMaxRetries = settings.autoContinueMaxRetries.coerceIn(1, 20),
            maxOutputTokens = settings.maxOutputTokens.coerceIn(256, 65536),
        )
        context.studioDataStore.edit { prefs ->
            prefs[KEY_SETTINGS] = json.encodeToString(sanitized)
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
        context.studioDataStore.edit { prefs ->
            prefs[KEY_ACTIVE_MODEL_ID] = modelId.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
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
