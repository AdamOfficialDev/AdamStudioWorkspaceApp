package com.adamstudio.workspace.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.adamstudio.workspace.data.model.McpConnectorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.mcpConnectorsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "adam_studio_mcp_prefs",
)

/**
 * Encrypted local store for remote MCP connector definitions (e.g., Composio, Zapier MCP, Custom).
 * Uses a dedicated DataStore and reuses the existing [SecretVault] without modifying it or AppSettings.
 */
class McpConnectorStore(
    private val context: Context,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    },
    encryptSecret: ((String) -> String)? = null,
    decryptSecret: ((String) -> String)? = null,
    isVaultReady: (() -> Boolean)? = null,
) {
    private val vault: SecretVault by lazy {
        SecretVault(context.applicationContext ?: context)
    }
    private val encryptSecretFn: (String) -> String = encryptSecret ?: { vault.encrypt(it) }
    private val decryptSecretFn: (String) -> String = decryptSecret ?: { vault.decrypt(it) }
    private val isVaultReadyFn: () -> Boolean = isVaultReady ?: { vault.isEncryptionReady }

    private val keyConnectorsJson = stringPreferencesKey("mcp_connectors_json_v1")

    val connectorsFlow: Flow<List<McpConnectorConfig>> = context.mcpConnectorsDataStore.data
        .map { prefs -> prefs[keyConnectorsJson] }
        .distinctUntilChanged()
        .map { raw -> decodeAndDecrypt(raw) }
        .flowOn(Dispatchers.IO)

    suspend fun loadConnectors(): List<McpConnectorConfig> = connectorsFlow.first()

    suspend fun saveConnectors(connectors: List<McpConnectorConfig>) {
        val existingRawById = decodeRaw(context.mcpConnectorsDataStore.data.first()[keyConnectorsJson])
            .associateBy { it.id }
        val sanitized = connectors.map { cfg ->
            val clampedMax = cfg.maxExposedTools.coerceIn(
                McpConnectorConfig.MIN_EXPOSED_TOOLS,
                McpConnectorConfig.MAX_EXPOSED_TOOLS,
            )
            val existingRawKey = existingRawById[cfg.id]?.apiKey.orEmpty()
            cfg.copy(
                name = cfg.name.trim(),
                url = cfg.url.trim(),
                customHeaderName = cfg.customHeaderName.trim(),
                apiKey = protectSecretField(cfg.apiKey.trim(), existingRawKey),
                maxExposedTools = clampedMax,
                updatedAt = System.currentTimeMillis(),
            )
        }
        context.mcpConnectorsDataStore.edit { prefs ->
            prefs[keyConnectorsJson] = json.encodeToString(sanitized)
        }
    }

    suspend fun upsertConnector(connector: McpConnectorConfig): List<McpConnectorConfig> {
        val current = loadConnectors().toMutableList()
        val idx = current.indexOfFirst { it.id == connector.id }
        if (idx >= 0) {
            current[idx] = connector
        } else {
            current.add(0, connector)
        }
        saveConnectors(current)
        return current
    }

    suspend fun deleteConnector(connectorId: String): List<McpConnectorConfig> {
        val next = loadConnectors().filterNot { it.id == connectorId }
        saveConnectors(next)
        return next
    }

    suspend fun setConnectorEnabled(connectorId: String, enabled: Boolean): List<McpConnectorConfig> {
        val next = loadConnectors().map { cfg ->
            if (cfg.id == connectorId) cfg.copy(enabled = enabled) else cfg
        }
        saveConnectors(next)
        return next
    }

    suspend fun setToolEnabled(
        connectorId: String,
        toolName: String,
        enabled: Boolean,
    ): List<McpConnectorConfig> {
        val next = loadConnectors().map { cfg ->
            if (cfg.id != connectorId) {
                cfg
            } else {
                cfg.copy(
                    discoveredTools = cfg.discoveredTools.map { tool ->
                        if (tool.name == toolName) tool.copy(enabled = enabled) else tool
                    },
                )
            }
        }
        saveConnectors(next)
        return next
    }

    suspend fun setToolAlwaysAllowed(
        connectorId: String,
        toolName: String,
        alwaysAllow: Boolean,
    ): List<McpConnectorConfig> {
        val next = loadConnectors().map { cfg ->
            if (cfg.id != connectorId) {
                cfg
            } else {
                val updated = cfg.alwaysAllowedTools.toMutableSet()
                if (alwaysAllow) updated.add(toolName) else updated.remove(toolName)
                cfg.copy(alwaysAllowedTools = updated)
            }
        }
        saveConnectors(next)
        return next
    }

    internal fun decodeRaw(raw: String?): List<McpConnectorConfig> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<McpConnectorConfig>>(raw) }.getOrDefault(emptyList())
    }

    internal fun decodeAndDecrypt(raw: String?): List<McpConnectorConfig> {
        return decodeRaw(raw).map { cfg ->
            cfg.copy(apiKey = decryptSecretFn(cfg.apiKey))
        }
    }

    private fun protectSecretField(incoming: String, existingRaw: String): String {
        if (incoming.isBlank()) {
            return if (!isVaultReadyFn() && existingRaw.startsWith(SecretVault.CIPHER_PREFIX)) {
                existingRaw
            } else {
                ""
            }
        }
        if (incoming.startsWith(SecretVault.CIPHER_PREFIX)) return incoming
        if (!isVaultReadyFn() && existingRaw == incoming) {
            return existingRaw
        }
        return encryptSecretFn(incoming)
    }
}
