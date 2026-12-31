package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveInteractionMode
import org.json.JSONObject

/**
 * Pure speech-gating policy for [LiveInteractionMode.OBROLAN] vs [LiveInteractionMode.KENDALI],
 * backed dynamically by [LiveConfigRegistry.lexiconConfig].
 */
object LiveInteractionModePolicy {

    private val QUESTION_OR_SPEECH_PHRASES: List<String>
        get() = LiveConfigRegistry.lexiconConfig.questionOrSpeechPhrases

    private val SINGLE_WORD_QUESTIONS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.singleWordQuestions.toSet()

    private val COMMAND_LEAD_VERBS: List<String>
        get() = LiveConfigRegistry.lexiconConfig.commandLeadVerbs

    private val QUESTION_REPLY_TOOLS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.questionReplyTools.toSet()

    private val READ_ONLY_NAV_TOOLS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.readOnlyNavTools.toSet()

    fun isExplicitQuestionOrSpeechRequest(rawText: String): Boolean {
        val clean = rawText.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean.contains('?')) return true
        if (clean in SINGLE_WORD_QUESTIONS) return true
        return QUESTION_OR_SPEECH_PHRASES.any { clean.contains(it) }
    }

    fun isPureDeviceCommand(rawText: String): Boolean {
        val clean = rawText.trim().lowercase()
        if (clean.isEmpty()) return false
        if (isExplicitQuestionOrSpeechRequest(clean)) return false
        return COMMAND_LEAD_VERBS.any { clean.startsWith(it) || clean.contains(" $it") }
    }

    fun shouldPreemptActiveMissionForTool(canonicalTool: String): Boolean {
        return canonicalTool.isNotBlank() && canonicalTool !in READ_ONLY_NAV_TOOLS
    }

    fun shouldSpeakForUserUtterance(mode: LiveInteractionMode, rawText: String): Boolean {
        if (mode == LiveInteractionMode.OBROLAN) return true
        val clean = rawText.trim()
        if (clean.isEmpty()) return false
        if (isExplicitQuestionOrSpeechRequest(clean)) return true
        if (isPureDeviceCommand(clean)) return false
        // In Mode Kendali, non-question casual statements default to silent listening until a question is asked.
        return false
    }

    fun shouldSpeakForToolResult(
        mode: LiveInteractionMode,
        canonicalTool: String,
        argsJson: JSONObject,
        responseJson: JSONObject,
        lastUserUtterance: String,
    ): Boolean {
        if (mode == LiveInteractionMode.OBROLAN) return true

        // Always allow voice when user explicitly asked a question / requested a spoken answer.
        if (isExplicitQuestionOrSpeechRequest(lastUserUtterance)) return true

        // Always speak if user input / permission / confirmation is required.
        val ok = responseJson.optBoolean("ok", false)
        val disabledBySetting = responseJson.optBoolean("disabledBySetting", false) ||
            responseJson.optString("disabledBySetting").trim().isNotEmpty()
        if (!ok) {
            if (responseJson.has("permissionMissing") ||
                disabledBySetting ||
                responseJson.optBoolean("abortedBySensitiveScreen", false) ||
                responseJson.optBoolean("abortedByUserAppSwitch", false) ||
                responseJson.optBoolean("deniedByUser", false) ||
                responseJson.optBoolean("requiresUserApproval", false)
            ) {
                return true
            }
            // Genuine execution failures (not intentional cancellation by user preemption) should be reported briefly.
            if (!responseJson.optBoolean("cancelledByUser", false)) {
                return true
            }
            return false
        }

        // Honest reporting rule: if an intent only opened a form (alarm/timer/calendar) without saving yet,
        // allow brief truthful clarification instead of staying silently ambiguous.
        if (responseJson.optBoolean("openedFormOnly", false) ||
            responseJson.optString("taskState") == "OPENED_FORM_ONLY"
        ) {
            return true
        }

        // Memory recall returns an answer requested by user.
        if (canonicalTool == LiveToolNames.JARVIS_MEMORY && argsJson.optString("action").equals("recall", ignoreCase = true)) {
            return true
        }
        // Only speak for query/info tools when the user didn't issue a pure silent action command.
        if (canonicalTool in QUESTION_REPLY_TOOLS && !isPureDeviceCommand(lastUserUtterance)) {
            return true
        }
        return false
    }

    fun shouldForwardWatcherEventToModel(
        mode: LiveInteractionMode,
        isNotifyOnly: Boolean,
    ): Boolean {
        if (mode == LiveInteractionMode.OBROLAN) return true
        // In Mode Kendali, suppress routine auto-skip/auto-tap chatter; only notify-on-appear alerts if explicitly asked.
        return isNotifyOnly
    }
}
