package com.adamstudio.workspace.ui.viewmodel.coordinators

import android.app.Application
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

internal class StreamSessionHandle(
    val conversationId: String,
    val generation: Long,
    @Volatile var activeMessageId: String? = null,
    @Volatile var job: Job? = null,
    @Volatile var stopImmediateHook: (() -> Unit)? = null,
    @Volatile var checkpointFlusher: (suspend () -> Unit)? = null,
    @Volatile var markClarificationSubmittedHook: ((String, String) -> Unit)? = null,
    val pendingSteeringQueue: ConcurrentLinkedQueue<String> = ConcurrentLinkedQueue(),
)

/**
 * Narrow host contract exposed by [com.adamstudio.workspace.ui.viewmodel.StudioViewModel]
 * to its focused coordinators. Keeps session isolation, mutex-guarded persistence,
 * and UI feedback centralized without circular ViewModel extension sprawl.
 */
internal interface StudioCoordinatorHost {
    val application: Application
    val scope: CoroutineScope
    val streamScope: CoroutineScope get() = scope
    val persistenceFallbackScope: CoroutineScope
    val repository: StudioRepository
    val settingsStore: SettingsStore
    val sessionRegistry: StudioSessionRegistry
    val convMutationLocks: ConcurrentHashMap<String, Mutex>

    val settings: StateFlow<AppSettings>
    val conversations: StateFlow<List<Conversation>>
    val activeConversation: StateFlow<Conversation?>
    val activeConversationId: StateFlow<String?>
    val activeModelId: StateFlow<String>

    fun currentSessionKey(): String
    fun markUserChangedSession()
    fun syncActiveSessionUiState()

    suspend fun updateConversationById(
        convId: String,
        fallback: Conversation? = null,
        transform: (Conversation) -> Conversation,
    ): Conversation?

    fun mutateComposerStateFor(
        sessionKey: String,
        transform: (SessionComposerState) -> SessionComposerState,
    ): SessionComposerState

    fun showToast(msg: String)
    fun openDialog(dialog: StudioDialog?)
    fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?)
    fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean)
    fun refreshKeyPoolStatus(probe: Boolean)
    fun updateSettings(next: AppSettings)
    fun cancelRecording()
    fun activeMcpConnectors(): List<McpConnectorConfig> = emptyList()
    suspend fun requestMcpToolApproval(request: McpPendingApproval): Boolean = false
}
