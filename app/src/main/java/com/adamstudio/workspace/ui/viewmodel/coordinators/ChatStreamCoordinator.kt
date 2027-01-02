package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.service.AgentForegroundService
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Coordinates multi-session chat streaming lifecycle, live steering injection,
 * emergent clarification resubmission, background notifications, and stop/resume control.
 */
internal class ChatStreamCoordinator(
    private val host: StudioCoordinatorHost,
    private val geminiEngine: GeminiEngine,
    private val daytonaClient: DaytonaClient,
    private val gitHubClient: GitHubClient,
    ttsController: StudioTtsController,
    onAutoSyncNeeded: suspend (targetConvId: String, triggerReason: String) -> Unit,
    private val streamHandles: ConcurrentHashMap<String, StreamSessionHandle> = ConcurrentHashMap(),
    private val streamGeneration: AtomicLong = AtomicLong(0L),
    offlineTtsFallbackProvider: (suspend (File, String) -> ByteArray?)? = null,
) {
    @Volatile
    private var lastGlobalNotifUpdateAt = 0L

    private val runExecutor = StreamingRunExecutor(
        host = host,
        geminiEngine = geminiEngine,
        ttsController = ttsController,
        streamHandles = streamHandles,
        refreshNotification = { detail, force -> refreshForegroundServiceNotification(detailHint = detail, force = force) },
        onAutoSyncNeeded = onAutoSyncNeeded,
        offlineTtsFallbackProvider = offlineTtsFallbackProvider,
    )

    fun isConversationStreaming(convId: String): Boolean =
        host.sessionRegistry.isStreaming(convId) || streamHandles.containsKey(convId)

    fun sendMessage(
        overrideText: String? = null,
        targetConversationId: String? = null,
        overrideConversation: Conversation? = null,
    ) {
        val originSessionKey = targetConversationId ?: host.currentSessionKey()
        val existingConv = overrideConversation
            ?: targetConversationId?.let { tid -> host.conversations.value.find { it.id == tid } }
            ?: host.activeConversation.value?.takeIf { it.id == originSessionKey }

        val originComposer = host.sessionRegistry.getComposerState(originSessionKey)
        val text = (overrideText ?: originComposer.draft).trim()
        val atts = if (overrideText == null) originComposer.attachments else emptyList()
        val vTarget = if (overrideText == null) originComposer.visualTarget else null

        if (existingConv != null && isConversationStreaming(existingConv.id)) {
            if (text.isNotBlank() && atts.isEmpty() && vTarget == null) {
                val handle = streamHandles[existingConv.id]
                if (handle != null) {
                    handle.pendingSteeringQueue.offer(text)
                    if (overrideText == null) {
                        host.mutateComposerStateFor(originSessionKey) { cur ->
                            cur.copy(draft = "", previousDraftBeforeEnhance = null)
                        }
                    }
                    host.showToast("Arahan live steering masuk antrean (${handle.pendingSteeringQueue.size})")
                }
            }
            return
        }
        if (text.isBlank() && atts.isEmpty()) return

        if (overrideText == null) {
            host.mutateComposerStateFor(originSessionKey) { cur ->
                cur.copy(draft = "", previousDraftBeforeEnhance = null, attachments = emptyList(), visualTarget = null)
            }
        }

        if (existingConv != null && atts.isEmpty() && vTarget == null && isContinuationPromptText(text)) {
            val lastAssistant = existingConv.messages.lastOrNull { it.role == "assistant" }
            val activePlan = lastAssistant?.plan ?: existingConv.workspace?.plan
            val hasIncompletePlan = activePlan != null && activePlan.tasks.any { it.status != "completed" }
            val wasInterrupted = lastAssistant != null && (lastAssistant.stopped || !lastAssistant.error.isNullOrBlank())
            if (lastAssistant != null && (wasInterrupted || hasIncompletePlan)) {
                val syncedTarget = if (lastAssistant.plan == null && activePlan != null) {
                    lastAssistant.copy(plan = activePlan)
                } else {
                    lastAssistant
                }
                val syncedConv = if (syncedTarget !== lastAssistant) {
                    existingConv.copy(messages = existingConv.messages.map { if (it.id == syncedTarget.id) syncedTarget else it })
                } else {
                    existingConv
                }
                startAssistantGeneration(syncedConv, continueFromMsg = syncedTarget, isNewConversation = false)
                return
            }
        }

        val currentCfg = host.settings.value
        val now = System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = StudioFormatUtils.generateId(),
            role = "user",
            content = text.ifBlank { "[Lampiran]" },
            attachments = atts.ifEmpty { null },
            visualTarget = vTarget,
            createdAt = now,
        )

        val isNewConv = existingConv == null
        val targetConv = existingConv ?: Conversation(
            id = StudioFormatUtils.generateId(),
            title = text.take(44).ifBlank { "Percakapan Baru" },
            model = host.activeModelId.value,
            personaId = currentCfg.activePersonaId,
            builderMode = originComposer.builderMode,
            workspace = if (originComposer.builderMode.usesEmergentHarness) WorkspaceEngine.createEmptyWorkspace() else null,
            createdAt = now,
            updatedAt = now,
        )

        if (isNewConv) {
            host.sessionRegistry.migrateSession(originSessionKey, targetConv.id)
            if (host.currentSessionKey() == originSessionKey) {
                host.markUserChangedSession()
                host.sessionRegistry.selectConversation(targetConv.id)
                host.syncActiveSessionUiState()
            }
        }

        val withUser = targetConv.copy(messages = targetConv.messages + userMsg, updatedAt = now)
        startAssistantGeneration(withUser, continueFromMsg = null, isNewConversation = isNewConv)
    }

    fun steerActiveRun(directive: String, targetConversationId: String? = host.activeConversationId.value): Boolean {
        val clean = directive.trim()
        val convId = targetConversationId ?: return false
        if (clean.isBlank()) return false
        val handle = streamHandles[convId] ?: return false
        if (!isConversationStreaming(convId)) return false
        handle.pendingSteeringQueue.offer(clean)
        host.showToast("Arahan live steering dikirim (${handle.pendingSteeringQueue.size})")
        return true
    }

    fun submitEmergentClarification(
        messageId: String,
        summaryText: String,
        targetConversationId: String? = host.activeConversationId.value,
    ) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        val conv = host.conversations.value.find { it.id == targetId } ?: return

        streamHandles[targetId]?.markClarificationSubmittedHook?.invoke(messageId, summaryText)
        host.sessionRegistry.streamStatesByConv.value[targetId]?.let { active ->
            if (active.messageId == messageId && active.clarification != null && !active.clarification.submitted) {
                host.sessionRegistry.updateStreamState(
                    targetId,
                    active.copy(clarification = active.clarification.copy(submitted = true, submittedSummary = summaryText)),
                )
            }
        }

        host.streamScope.launch {
            val activeHandle = streamHandles[targetId]
            if (activeHandle != null && activeHandle.activeMessageId == messageId) {
                if (streamHandles.remove(targetId, activeHandle)) {
                    StudioRepository.markConversationStreaming(targetId, false)
                }
                activeHandle.markClarificationSubmittedHook?.invoke(messageId, summaryText)
                activeHandle.stopImmediateHook?.invoke()
                activeHandle.job?.cancel()
                runCatching { activeHandle.job?.join() }
                host.sessionRegistry.clearStreamStateIfMatches(targetId, messageId)
            }

            val updatedConv = host.updateConversationById(targetId, fallback = conv) { latest ->
                val updatedMsgs = latest.messages.map { msg ->
                    if (msg.id == messageId && msg.clarification != null) {
                        msg.copy(
                            isStreaming = false,
                            stopped = false,
                            clarification = msg.clarification.copy(submitted = true, submittedSummary = summaryText),
                        )
                    } else {
                        msg
                    }
                }
                latest.copy(messages = updatedMsgs)
            }
            sendMessage(overrideText = summaryText, targetConversationId = targetId, overrideConversation = updatedConv)
        }
    }

    fun continueFromMessage(messageId: String, targetConversationId: String? = host.activeConversationId.value) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        if (isConversationStreaming(targetId)) return
        val conv = host.conversations.value.find { it.id == targetId } ?: return
        val target = conv.messages.find { it.id == messageId && it.role == "assistant" } ?: return
        startAssistantGeneration(conv, continueFromMsg = target, isNewConversation = false)
    }

    fun editAndResendMessage(messageId: String, editedText: String, targetConversationId: String? = host.activeConversationId.value) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        if (isConversationStreaming(targetId)) return
        val conv = host.conversations.value.find { it.id == targetId } ?: return
        val idx = conv.messages.indexOfFirst { it.id == messageId }
        if (idx < 0) return
        val oldMsg = conv.messages[idx]
        val nextMsgs = conv.messages.take(idx) + oldMsg.copy(content = editedText.trim(), createdAt = System.currentTimeMillis())
        startAssistantGeneration(conv.copy(messages = nextMsgs, updatedAt = System.currentTimeMillis()), continueFromMsg = null, isNewConversation = false)
    }

    fun regenerateFromAssistant(assistantMsgId: String, targetConversationId: String? = host.activeConversationId.value) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        if (isConversationStreaming(targetId)) return
        val conv = host.conversations.value.find { it.id == targetId } ?: return
        val idx = conv.messages.indexOfFirst { it.id == assistantMsgId }
        if (idx <= 0) return
        val trimmed = conv.messages.take(idx)
        startAssistantGeneration(conv.copy(messages = trimmed, updatedAt = System.currentTimeMillis()), continueFromMsg = null, isNewConversation = false)
    }

    fun fixErrorWithAi(errorMsg: String, contextTitle: String, targetConversationId: String? = host.activeConversationId.value) {
        val targetKey = targetConversationId ?: host.currentSessionKey()
        host.setActiveArtifactFor(targetKey, null)
        val prompt = "Terjadi runtime/build error pada `$contextTitle`:\n```\n${errorMsg.take(2500)}\n```\nTolong analisis penyebabnya dan berikan perbaikan lengkap."
        sendMessage(overrideText = prompt, targetConversationId = targetConversationId)
    }

    fun stopStreaming(conversationId: String? = host.activeConversationId.value) {
        val targetId = conversationId ?: return
        val handle = streamHandles[targetId] ?: return
        host.sessionRegistry.markStreamStopped(targetId)
        handle.stopImmediateHook?.invoke()
        handle.job?.cancel()
        refreshForegroundServiceNotification(force = true)
    }

    fun stopAllStreaming() {
        streamGeneration.incrementAndGet()
        val handles = streamHandles.values.toList()
        handles.forEach { handle ->
            host.sessionRegistry.markStreamStopped(handle.conversationId)
            handle.stopImmediateHook?.invoke()
        }
        geminiEngine.cancelActiveRequests()
        daytonaClient.cancelActiveRequests()
        gitHubClient.cancelActiveRequests()
        handles.forEach { it.job?.cancel() }
        streamHandles.clear()
        StudioRepository.clearAllActiveStreaming()
        AgentForegroundService.stop(host.application)
    }

    fun flushActiveStreamCheckpoint() {
        val flushers = streamHandles.values.toList().mapNotNull { it.checkpointFlusher }
        if (flushers.isEmpty()) return
        host.persistenceFallbackScope.launch {
            flushers.forEach { flusher -> runCatching { flusher() } }
        }
    }

    fun refreshForegroundServiceNotification(detailHint: String? = null, force: Boolean = false) {
        val activeStreams = host.sessionRegistry.streamStatesByConv.value.values.filter { it.isStreaming }
        if (activeStreams.isEmpty() && streamHandles.isEmpty()) {
            AgentForegroundService.stop(host.application)
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastGlobalNotifUpdateAt < 1600L) return
        lastGlobalNotifUpdateAt = nowMs

        val count = max(activeStreams.size, streamHandles.size)
        if (count <= 1) {
            val single = activeStreams.firstOrNull()
            val conv = single?.let { s -> host.conversations.value.find { it.id == s.conversationId } }
            val title = when (conv?.builderMode) {
                BuilderMode.EMERGENT -> "Emergent Agent • ${conv.title.take(28)}"
                BuilderMode.REANIMATE -> "Reanimate Studio • ${conv.title.take(28)}"
                BuilderMode.HARNESS_BUILDER -> "Harness Builder • ${conv.title.take(28)}"
                else -> "Adam Studio AI • ${(conv?.title ?: "Sesi Aktif").take(28)}"
            }
            val detail = detailHint ?: single?.statusText?.takeIf { it.isNotBlank() }
                ?: "Menyinkronkan respons & file workspace ke database lokal…"
            AgentForegroundService.startOrUpdate(host.application, title, detail)
        } else {
            val names = activeStreams.mapNotNull { s ->
                host.conversations.value.find { it.id == s.conversationId }?.title?.take(16)
            }.distinct().take(3).joinToString(", ")
            val detail = detailHint ?: if (names.isNotBlank()) "Aktif: $names" else "Menyinkronkan beberapa sesi secara paralel…"
            AgentForegroundService.startOrUpdate(host.application, "$count sesi AI berjalan paralel", detail)
        }
    }

    private fun startAssistantGeneration(
        baseConv: Conversation,
        continueFromMsg: ChatMessage?,
        isNewConversation: Boolean,
    ) {
        val targetConvId = baseConv.id
        streamHandles.remove(targetConvId)?.let { prevHandle ->
            prevHandle.stopImmediateHook?.invoke()
            prevHandle.job?.cancel()
        }
        val myGen = streamGeneration.incrementAndGet()
        val handle = StreamSessionHandle(conversationId = targetConvId, generation = myGen)
        streamHandles[targetConvId] = handle
        StudioRepository.markConversationStreaming(targetConvId, true)

        val assistantMsgId = continueFromMsg?.id ?: StudioFormatUtils.generateId()
        handle.activeMessageId = assistantMsgId
        val placeholderAssistant = continueFromMsg?.copy(isStreaming = true, stopped = false, error = null)
            ?: ChatMessage(
                id = assistantMsgId,
                role = "assistant",
                content = "",
                model = baseConv.model,
                isStreaming = true,
                createdAt = System.currentTimeMillis(),
            )
        val savedMessages = if (continueFromMsg != null) {
            baseConv.messages.map { if (it.id == assistantMsgId) placeholderAssistant else it }
        } else {
            baseConv.messages + placeholderAssistant
        }
        val initialConv = baseConv.copy(messages = savedMessages, updatedAt = System.currentTimeMillis())

        handle.job = host.streamScope.launch {
            runExecutor.execute(
                handle = handle,
                baseConv = baseConv,
                continueFromMsg = continueFromMsg,
                isNewConversation = isNewConversation,
                assistantMsgId = assistantMsgId,
                placeholderAssistant = placeholderAssistant,
                initialConv = initialConv,
            )
        }
    }

    private fun isContinuationPromptText(raw: String): Boolean {
        val cleaned = raw.trim().lowercase().trimEnd('.', '!', '?', ',')
        if (cleaned.isEmpty()) return false
        return cleaned in setOf(
            "continue", "please continue", "continue please", "go on", "keep going", "resume",
            "lanjut", "lanjutkan", "lanjutin", "teruskan", "silakan lanjut", "tolong lanjutkan",
            "gas lanjut", "lanjutkan saja", "lanjut dari terakhir", "continue building",
        ) || Regex("^(continue|lanjut|lanjutkan|resume)(\\s+(tahap|step|task|bagian|fase)\\s*\\d+.*)?$").matches(cleaned)
    }
}
