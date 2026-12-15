package com.adamstudio.workspace.ui.viewmodel

import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolates all session-scoped UI and runtime state by session key
 * (`conversation.id` for saved sessions, or a unique `__new_<seq>` key for each fresh New Chat).
 * Ensures zero cross-session leaks across Composer, STT, Artifacts, Workspace IDE, Daytona VM,
 * Context Compaction, and concurrent multi-session AI streaming.
 */
class StudioSessionRegistry {
    private val newSessionSeq = AtomicLong(1L)

    val activeConversationId = MutableStateFlow<String?>(null)
    val activeNewSessionKey = MutableStateFlow("__new_1")

    val composerStates = ConcurrentHashMap<String, SessionComposerState>()
    val transcribingStatusBySession = ConcurrentHashMap<String, String>()

    val terminalEntriesByConv = ConcurrentHashMap<String, List<TerminalEntry>>()
    val terminalCwdByConv = ConcurrentHashMap<String, String>()
    val commandHistoryByConv = ConcurrentHashMap<String, List<String>>()
    val vmTelemetryByConv = ConcurrentHashMap<String, DaytonaVmTelemetry>()
    val vmTelemetryHistoryByConv = ConcurrentHashMap<String, List<DaytonaVmTelemetry>>()
    val vmTelemetryErrorByConv = ConcurrentHashMap<String, String>()

    val daytonaBusyLabelByConv = ConcurrentHashMap<String, String>()
    val vmTelemetryLoadingKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val contextCompactProgressByConv = ConcurrentHashMap<String, String>()
    val workspaceSheetOpenKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val activeArtifactByConv = ConcurrentHashMap<String, ArtifactItem>()
    val activeRunInspectorMsgIdByConv = ConcurrentHashMap<String, String>()

    val streamStatesByConv = MutableStateFlow<Map<String, ActiveStreamState>>(emptyMap())

    fun currentSessionKey(): String = activeConversationId.value ?: activeNewSessionKey.value

    fun selectConversation(convId: String?) {
        activeConversationId.value = convId
    }

    fun startFreshNewSession(): String {
        val nextKey = "__new_${newSessionSeq.incrementAndGet()}"
        activeNewSessionKey.value = nextKey
        activeConversationId.value = null
        return nextKey
    }

    fun getComposerState(sessionKey: String): SessionComposerState =
        composerStates[sessionKey] ?: SessionComposerState()

    fun mutateComposerState(
        sessionKey: String,
        transform: (SessionComposerState) -> SessionComposerState,
    ): SessionComposerState {
        return composerStates.compute(sessionKey) { _, prev ->
            transform(prev ?: SessionComposerState())
        } ?: SessionComposerState()
    }

    fun isStreaming(convId: String?): Boolean {
        if (convId.isNullOrBlank()) return false
        return streamStatesByConv.value[convId]?.isStreaming == true
    }

    fun updateStreamState(convId: String, state: ActiveStreamState) {
        streamStatesByConv.update { current ->
            current + (convId to state)
        }
    }

    fun markStreamStopped(convId: String) {
        streamStatesByConv.update { current ->
            val prev = current[convId]
            if (prev != null && prev.isStreaming) {
                current + (convId to prev.copy(isStreaming = false, statusText = "Dihentikan"))
            } else {
                current
            }
        }
    }

    fun clearStreamStateIfMatches(convId: String, messageId: String) {
        streamStatesByConv.update { current ->
            val prev = current[convId]
            if (prev != null && prev.messageId == messageId) {
                current - convId
            } else {
                current
            }
        }
    }

    fun isDaytonaBusy(sessionKey: String): Boolean = daytonaBusyLabelByConv.containsKey(sessionKey)

    fun setDaytonaBusy(sessionKey: String, busy: Boolean, label: String = "") {
        if (busy) {
            daytonaBusyLabelByConv[sessionKey] = label
        } else {
            daytonaBusyLabelByConv.remove(sessionKey)
        }
    }

    fun isVmTelemetryLoading(sessionKey: String): Boolean = vmTelemetryLoadingKeys.contains(sessionKey)

    fun setVmTelemetryLoading(sessionKey: String, loading: Boolean) {
        if (loading) {
            vmTelemetryLoadingKeys.add(sessionKey)
        } else {
            vmTelemetryLoadingKeys.remove(sessionKey)
        }
    }

    fun isContextCompacting(sessionKey: String): Boolean = contextCompactProgressByConv.containsKey(sessionKey)

    fun setContextCompacting(sessionKey: String, compacting: Boolean, progress: String = "") {
        if (compacting) {
            contextCompactProgressByConv[sessionKey] = progress
        } else {
            contextCompactProgressByConv.remove(sessionKey)
        }
    }

    fun isWorkspaceSheetOpen(sessionKey: String): Boolean = workspaceSheetOpenKeys.contains(sessionKey)

    fun setWorkspaceSheetOpen(sessionKey: String, open: Boolean) {
        if (open) {
            workspaceSheetOpenKeys.add(sessionKey)
        } else {
            workspaceSheetOpenKeys.remove(sessionKey)
        }
    }

    fun getActiveArtifact(sessionKey: String): ArtifactItem? = activeArtifactByConv[sessionKey]

    fun setActiveArtifact(sessionKey: String, artifact: ArtifactItem?) {
        if (artifact != null) {
            activeArtifactByConv[sessionKey] = artifact
        } else {
            activeArtifactByConv.remove(sessionKey)
        }
    }

    fun getActiveRunInspectorMessageId(sessionKey: String): String? =
        activeRunInspectorMsgIdByConv[sessionKey]

    fun setActiveRunInspectorMessageId(sessionKey: String, messageId: String?) {
        if (!messageId.isNullOrBlank()) {
            activeRunInspectorMsgIdByConv[sessionKey] = messageId
        } else {
            activeRunInspectorMsgIdByConv.remove(sessionKey)
        }
    }

    fun migrateSession(fromKey: String, toKey: String) {
        if (fromKey == toKey || fromKey.isBlank() || toKey.isBlank()) return
        composerStates.remove(fromKey)?.let { composerStates.putIfAbsent(toKey, it) }
        transcribingStatusBySession.remove(fromKey)?.let { transcribingStatusBySession.putIfAbsent(toKey, it) }
        terminalEntriesByConv.remove(fromKey)?.let { terminalEntriesByConv.putIfAbsent(toKey, it) }
        terminalCwdByConv.remove(fromKey)?.let { terminalCwdByConv.putIfAbsent(toKey, it) }
        commandHistoryByConv.remove(fromKey)?.let { commandHistoryByConv.putIfAbsent(toKey, it) }
        vmTelemetryByConv.remove(fromKey)?.let { vmTelemetryByConv.putIfAbsent(toKey, it) }
        vmTelemetryHistoryByConv.remove(fromKey)?.let { vmTelemetryHistoryByConv.putIfAbsent(toKey, it) }
        vmTelemetryErrorByConv.remove(fromKey)?.let { vmTelemetryErrorByConv.putIfAbsent(toKey, it) }
        daytonaBusyLabelByConv.remove(fromKey)?.let { daytonaBusyLabelByConv.putIfAbsent(toKey, it) }
        if (vmTelemetryLoadingKeys.remove(fromKey)) vmTelemetryLoadingKeys.add(toKey)
        contextCompactProgressByConv.remove(fromKey)?.let { contextCompactProgressByConv.putIfAbsent(toKey, it) }
        if (workspaceSheetOpenKeys.remove(fromKey)) workspaceSheetOpenKeys.add(toKey)
        activeArtifactByConv.remove(fromKey)?.let { activeArtifactByConv.putIfAbsent(toKey, it) }
        activeRunInspectorMsgIdByConv.remove(fromKey)?.let { activeRunInspectorMsgIdByConv.putIfAbsent(toKey, it) }
    }

    fun removeSession(sessionKey: String) {
        composerStates.remove(sessionKey)
        transcribingStatusBySession.remove(sessionKey)
        terminalEntriesByConv.remove(sessionKey)
        terminalCwdByConv.remove(sessionKey)
        commandHistoryByConv.remove(sessionKey)
        vmTelemetryByConv.remove(sessionKey)
        vmTelemetryHistoryByConv.remove(sessionKey)
        vmTelemetryErrorByConv.remove(sessionKey)
        daytonaBusyLabelByConv.remove(sessionKey)
        vmTelemetryLoadingKeys.remove(sessionKey)
        contextCompactProgressByConv.remove(sessionKey)
        workspaceSheetOpenKeys.remove(sessionKey)
        activeArtifactByConv.remove(sessionKey)
        activeRunInspectorMsgIdByConv.remove(sessionKey)
        streamStatesByConv.update { it - sessionKey }
    }

    fun clearAll() {
        composerStates.clear()
        transcribingStatusBySession.clear()
        terminalEntriesByConv.clear()
        terminalCwdByConv.clear()
        commandHistoryByConv.clear()
        vmTelemetryByConv.clear()
        vmTelemetryHistoryByConv.clear()
        vmTelemetryErrorByConv.clear()
        daytonaBusyLabelByConv.clear()
        vmTelemetryLoadingKeys.clear()
        contextCompactProgressByConv.clear()
        workspaceSheetOpenKeys.clear()
        activeArtifactByConv.clear()
        activeRunInspectorMsgIdByConv.clear()
        streamStatesByConv.value = emptyMap()
        startFreshNewSession()
    }
}
