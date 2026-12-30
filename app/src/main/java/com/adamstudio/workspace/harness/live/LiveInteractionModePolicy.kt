package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.model.LiveInteractionMode
import org.json.JSONObject

/**
 * Pure speech-gating policy for [LiveInteractionMode.OBROLAN] vs [LiveInteractionMode.KENDALI].
 *
 * In [LiveInteractionMode.KENDALI] (silent execution mode), device commands run quietly without
 * unsolicited narration ("Baik bos", "Sudah dibuka", watcher announcements). Spoken audio is
 * allowed ONLY when:
 * - the user explicitly asks a question or requests a spoken reply,
 * - a read/query tool returns information the user needs to hear,
 * - a tool fails or requires missing permissions/settings, or
 * - sensitive-action user approval is required.
 */
object LiveInteractionModePolicy {

    private val QUESTION_OR_SPEECH_PHRASES = listOf(
        "apa ",
        "apakah",
        "siapa",
        "kapan",
        "di mana",
        "dimana",
        "berapa",
        "gimana",
        "bagaimana",
        "kenapa",
        "mengapa",
        "menurut",
        "pendapat",
        "saran",
        "jelaskan",
        "ceritakan",
        "bacakan",
        "baca ",
        "kasih tahu",
        "beri tahu",
        "jawab",
        "ngobrol",
        "curhat",
        "tanya",
        "diskusi",
        "maksudnya",
        "rekomendasi",
        "ringkas",
        "rangkum",
        "what ",
        "why ",
        "how ",
        "who ",
        "where ",
        "when ",
        "which ",
        "tell me",
        "explain",
        "read ",
        "summarize",
        "can you answer",
        "should i",
    )

    private val COMMAND_LEAD_VERBS = listOf(
        "buka ",
        "bukain ",
        "tutup ",
        "close ",
        "open ",
        "set ",
        "setel ",
        "pasang ",
        "atur ",
        "buat ",
        "bikin ",
        "kirim ",
        "send ",
        "scroll ",
        "gulir ",
        "gulirin ",
        "geser ",
        "geserin ",
        "swipe ",
        "klik ",
        "ketuk ",
        "tap ",
        "tekan ",
        "pencet ",
        "nyalakan ",
        "matikan ",
        "aktifkan ",
        "nonaktifkan ",
        "turn on",
        "turn off",
        "cari ",
        "cariin ",
        "search ",
        "simpan ",
        "save ",
        "bookmark",
        "like ",
        "suka ",
        "share ",
        "bagikan ",
        "komentar",
        "skip ",
        "lewati ",
        "balas ",
        "reply ",
        "hapus ",
        "clear ",
        "lanjut ",
        "lanjutkan ",
        "next",
        "berhenti ",
        "stop ",
        "pause ",
        "jeda ",
        "putar ",
        "play ",
        "mute",
        "unmute",
        "kembali",
        "home",
        "back",
    )

    private val QUESTION_REPLY_TOOLS = setOf(
        "get_device_state",
        "extract_screen_digest",
        "delegate_web_research",
        "find_contact",
        "get_upcoming_events",
        "get_current_location",
        "get_notifications",
        "capture_camera_look",
        "list_apps",
        "list_watch_rules",
    )

    private val READ_ONLY_NAV_TOOLS = setOf(
        "observe_screen",
        "get_screen_elements",
        "extract_screen_digest",
        "list_watch_rules",
    )

    fun isExplicitQuestionOrSpeechRequest(rawText: String): Boolean {
        val clean = rawText.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean.contains('?')) return true
        // Exact single-word Indonesian/English interrogatives
        if (clean in setOf("apa", "gimana", "bagaimana", "kenapa", "mengapa", "siapa", "kapan", "dimana", "berapa", "what", "why", "how", "who", "where", "when")) {
            return true
        }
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
        if (canonicalTool == "jarvis_memory" && argsJson.optString("action").equals("recall", ignoreCase = true)) {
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
