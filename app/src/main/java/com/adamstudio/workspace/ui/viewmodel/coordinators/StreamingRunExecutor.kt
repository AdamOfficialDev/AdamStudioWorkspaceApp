package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.remote.GeminiEngine
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Executes a single multi-round / multi-attempt Gemini streaming run inside a coroutine,
 * delegating mutable execution state to [StreamingRunSession].
 */
internal class StreamingRunExecutor(
    private val host: StudioCoordinatorHost,
    private val geminiEngine: GeminiEngine,
    private val ttsController: StudioTtsController,
    private val streamHandles: ConcurrentHashMap<String, StreamSessionHandle>,
    private val refreshNotification: (detailHint: String?, force: Boolean) -> Unit,
    private val onAutoSyncNeeded: suspend (targetConvId: String, triggerReason: String) -> Unit,
    private val offlineTtsFallbackProvider: (suspend (File, String) -> ByteArray?)? = null,
) {

    suspend fun execute(
        handle: StreamSessionHandle,
        baseConv: Conversation,
        continueFromMsg: ChatMessage?,
        isNewConversation: Boolean,
        assistantMsgId: String,
        placeholderAssistant: ChatMessage,
        initialConv: Conversation,
    ) {
        StreamingRunSession(
            host = host,
            geminiEngine = geminiEngine,
            ttsController = ttsController,
            streamHandles = streamHandles,
            refreshNotification = refreshNotification,
            onAutoSyncNeeded = onAutoSyncNeeded,
            handle = handle,
            baseConv = baseConv,
            continueFromMsg = continueFromMsg,
            isNewConversation = isNewConversation,
            assistantMsgId = assistantMsgId,
            placeholderAssistant = placeholderAssistant,
            initialConv = initialConv,
            offlineTtsFallbackProvider = offlineTtsFallbackProvider,
        ).run()
    }
}
