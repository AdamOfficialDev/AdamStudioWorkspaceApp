package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.local.McpConnectorStore
import com.adamstudio.workspace.data.model.McpApprovalDecision
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.sanitizeSecretInMcpText
import com.adamstudio.workspace.data.remote.McpStreamableHttpClient
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Focused coordinator owning remote MCP connector state, discovery tests, persistence,
 * and human-in-the-loop write-action approvals.
 */
internal class McpConnectorCoordinator(
    private val host: StudioCoordinatorHost,
    private val connectorStore: McpConnectorStore,
    private val mcpClient: McpStreamableHttpClient,
) {
    val connectors: StateFlow<List<McpConnectorConfig>> = connectorStore.connectorsFlow
        .stateIn(host.scope, SharingStarted.Eagerly, emptyList())

    private val _testingConnectorId = MutableStateFlow<String?>(null)
    val testingConnectorId: StateFlow<String?> = _testingConnectorId.asStateFlow()

    private val _pendingApproval = MutableStateFlow<McpPendingApproval?>(null)
    val pendingApproval: StateFlow<McpPendingApproval?> = _pendingApproval.asStateFlow()

    private val pendingQueue = ArrayDeque<Pair<McpPendingApproval, CompletableDeferred<Boolean>>>()
    private val deferredById = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val approvalMutex = Mutex()

    fun saveConnector(draft: McpConnectorConfig, onSaved: (() -> Unit)? = null) {
        val cleanName = draft.name.trim()
        val cleanUrl = draft.url.trim()
        if (cleanName.isBlank()) {
            host.showToast("Nama konektor tidak boleh kosong.")
            return
        }
        val urlErr = McpStreamableHttpClient.validateEndpointUrl(cleanUrl)
        if (urlErr != null) {
            host.showToast(urlErr)
            return
        }
        val headerErr = McpStreamableHttpClient.validateHeaderConfig(draft)
        if (headerErr != null) {
            host.showToast(headerErr)
            return
        }

        host.scope.launch {
            withContext(Dispatchers.IO) {
                mcpClient.clearSession(draft.id)
                val existing = connectors.value.firstOrNull { it.id == draft.id }
                val cleanHeader = draft.customHeaderName.trim()
                val cleanKey = draft.apiKey.trim()
                val urlChanged = existing != null && existing.url.trim() != cleanUrl
                val connectionChanged = existing != null && (
                    urlChanged ||
                        existing.authHeaderType != draft.authHeaderType ||
                        existing.customHeaderName.trim() != cleanHeader ||
                        existing.apiKey.trim() != cleanKey
                    )
                val normalized = draft.copy(
                    id = draft.id.ifBlank { StudioFormatUtils.generateId() },
                    name = cleanName,
                    url = cleanUrl,
                    customHeaderName = cleanHeader,
                    apiKey = cleanKey,
                    alwaysAllowedTools = if (urlChanged) emptySet() else draft.alwaysAllowedTools,
                    lastConnectedAt = if (connectionChanged) null else draft.lastConnectedAt,
                    lastError = if (connectionChanged) null else draft.lastError,
                )
                connectorStore.upsertConnector(normalized)
            }
            host.showToast("Konektor '$cleanName' disimpan.")
            onSaved?.invoke()
        }
    }

    fun deleteConnector(connectorId: String) {
        host.scope.launch {
            val targetName = connectors.value.firstOrNull { it.id == connectorId }?.name.orEmpty()
            withContext(Dispatchers.IO) {
                mcpClient.clearSession(connectorId)
                connectorStore.deleteConnector(connectorId)
            }
            host.showToast(
                if (targetName.isNotBlank()) "Konektor '$targetName' dihapus." else "Konektor dihapus.",
            )
        }
    }

    fun setConnectorEnabled(connectorId: String, enabled: Boolean) {
        host.scope.launch {
            withContext(Dispatchers.IO) {
                connectorStore.setConnectorEnabled(connectorId, enabled)
            }
        }
    }

    fun setToolEnabled(connectorId: String, toolName: String, enabled: Boolean) {
        host.scope.launch {
            withContext(Dispatchers.IO) {
                connectorStore.setToolEnabled(connectorId, toolName, enabled)
            }
        }
    }

    fun setToolAlwaysAllowed(connectorId: String, toolName: String, alwaysAllow: Boolean) {
        host.scope.launch {
            withContext(Dispatchers.IO) {
                connectorStore.setToolAlwaysAllowed(connectorId, toolName, alwaysAllow)
            }
            host.showToast(
                if (alwaysAllow) {
                    "$toolName diizinkan otomatis untuk selanjutnya."
                } else {
                    "Izin otomatis $toolName dicabut."
                },
            )
        }
    }

    suspend fun testAndDiscover(
        draft: McpConnectorConfig,
        persistResultIfExists: Boolean,
    ): McpConnectorTestResult {
        _testingConnectorId.value = draft.id.ifBlank { "__draft__" }
        return try {
            val result = mcpClient.testAndDiscover(draft)
            val existing = connectors.value.firstOrNull { it.id == draft.id }
            if (persistResultIfExists && existing != null) {
                val urlChanged = existing.url.trim() != draft.url.trim()
                val preservedTrust = if (urlChanged) emptySet() else existing.alwaysAllowedTools
                val updated = if (result.ok) {
                    draft.copy(
                        alwaysAllowedTools = preservedTrust,
                        lastConnectedAt = System.currentTimeMillis(),
                        lastServerName = result.serverName,
                        lastProtocolVersion = result.protocolVersion,
                        lastError = null,
                        discoveredTools = result.tools,
                    )
                } else {
                    draft.copy(
                        alwaysAllowedTools = preservedTrust,
                        lastError = sanitizeSecretInMcpText(
                            result.errorMessage ?: "Gagal terhubung ke server MCP.",
                            draft.apiKey,
                        ),
                    )
                }
                withContext(Dispatchers.IO) {
                    connectorStore.upsertConnector(updated)
                }
            }
            if (result.ok) {
                com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.MCP,
                    event = "mcp_discover_ok",
                    message = "Konektor '${draft.name}' terhubung (${result.tools.size} tool).",
                )
                host.showToast("Terhubung! ${result.tools.size} tool MCP ditemukan.")
            } else {
                val safeErr = sanitizeSecretInMcpText(result.errorMessage ?: "Tes koneksi MCP gagal.", draft.apiKey)
                com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.MCP,
                    event = "mcp_discover_fail",
                    message = "Konektor '${draft.name}' gagal: $safeErr",
                )
                host.showToast(safeErr.take(110))
            }
            result
        } finally {
            _testingConnectorId.value = null
        }
    }

    fun refreshConnectorTools(connectorId: String) {
        val existing = connectors.value.firstOrNull { it.id == connectorId } ?: return
        host.scope.launch {
            testAndDiscover(existing, persistResultIfExists = true)
        }
    }

    suspend fun requestApproval(request: McpPendingApproval): Boolean {
        // Read the committed DataStore snapshot so back-to-back calls right after "Selalu Izinkan"
        // (or right after revoking trust) never see a stale StateFlow emission.
        val liveConnector = withContext(Dispatchers.IO) {
            connectorStore.loadConnectors().firstOrNull { it.id == request.connectorId }
        } ?: connectors.value.firstOrNull { it.id == request.connectorId }
        if (liveConnector != null && (!liveConnector.confirmWriteActions || request.toolName in liveConnector.alwaysAllowedTools)) {
            return true
        }
        val deferred = CompletableDeferred<Boolean>()
        deferredById[request.id] = deferred
        approvalMutex.withLock {
            if (_pendingApproval.value == null) {
                _pendingApproval.value = request
            } else {
                pendingQueue.addLast(request to deferred)
            }
        }
        return try {
            deferred.await()
        } catch (t: Throwable) {
            resolveApprovalInternal(request.id, McpApprovalDecision.DENY)
            throw t
        }
    }

    fun resolveApproval(approvalId: String, decision: McpApprovalDecision) {
        host.scope.launch {
            resolveApprovalInternal(approvalId, decision)
        }
    }

    private suspend fun resolveApprovalInternal(approvalId: String, decision: McpApprovalDecision) {
        val targetReq = approvalMutex.withLock {
            if (_pendingApproval.value?.id == approvalId) {
                _pendingApproval.value
            } else {
                pendingQueue.firstOrNull { it.first.id == approvalId }?.first
            }
        }
        val approved = decision != McpApprovalDecision.DENY
        if (decision == McpApprovalDecision.ALLOW_ALWAYS && targetReq != null) {
            withContext(Dispatchers.IO) {
                connectorStore.setToolAlwaysAllowed(targetReq.connectorId, targetReq.toolName, alwaysAllow = true)
            }
            host.showToast("${targetReq.toolName} diizinkan otomatis untuk selanjutnya.")
        }
        deferredById.remove(approvalId)?.complete(approved)
        approvalMutex.withLock {
            pendingQueue.removeAll { it.first.id == approvalId }
            if (_pendingApproval.value?.id == approvalId) {
                val next = pendingQueue.removeFirstOrNull()
                _pendingApproval.value = next?.first
            }
        }
    }

    fun cancelPendingApprovals() {
        val keys = deferredById.keys.toList()
        keys.forEach { key -> deferredById.remove(key)?.complete(false) }
        pendingQueue.clear()
        _pendingApproval.value = null
    }
}
