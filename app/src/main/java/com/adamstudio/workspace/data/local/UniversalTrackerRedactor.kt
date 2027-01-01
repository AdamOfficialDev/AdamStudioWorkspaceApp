package com.adamstudio.workspace.data.local

/**
 * Redacts API keys, tokens, credentials, and sensitive JSON fields/query params
 * before any event touches in-memory buffers, JSONL logs, or exported reports.
 */
object UniversalTrackerRedactor {

    private const val REDACTED = "[REDACTED]"

    private val GOOGLE_API_KEY_REGEX = Regex("""AIza[0-9A-Za-z_\-]{12,}""")
    private val GITHUB_TOKEN_REGEX = Regex("""(?:gh[pousr]_[0-9A-Za-z]{16,}|github_pat_[0-9A-Za-z_]{20,})""")
    private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9\-._~+/=]{8,}""")
    private val HEADER_SECRET_REGEX = Regex("""(?i)\b(x-goog-api-key|x-api-key|authorization|proxy-authorization)\s*:\s*[^\r\n,;]+""")
    private val QUERY_SECRET_REGEX = Regex(
        """(?i)([?&](?:key|api[-_]?key|apiKey|auth_?token|access_?token|refresh_?token|token|secret|password|client_secret)=)([^&\s"']+)"""
    )
    private val JSON_SECRET_REGEX = Regex(
        """(?i)("(?:api[-_]?key|apiKey|x-api-key|auth_?token|access_?token|refresh_?token|id_?token|token|secret|password|authorization|x-goog-api-key|github_?token|daytona_?key|client_?secret|cookie|set-cookie)"\s*:\s*)"([^"]*)""""
    )

    private val SENSITIVE_DETAIL_KEY_REGEX = Regex(
        """(?i)(api[-_]?key|apikey|token|secret|password|authorization|cookie|credential|x-goog-api-key|x-api-key)"""
    )

    fun redactText(input: String, maxChars: Int = 1_500): String {
        if (input.isEmpty()) return ""
        var out = input
        out = GOOGLE_API_KEY_REGEX.replace(out, REDACTED)
        out = GITHUB_TOKEN_REGEX.replace(out, REDACTED)
        out = BEARER_REGEX.replace(out, "Bearer $REDACTED")
        out = HEADER_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}: $REDACTED" }
        out = QUERY_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}$REDACTED" }
        out = JSON_SECRET_REGEX.replace(out) { m -> """${m.groupValues[1]}"$REDACTED"""" }
        return if (out.length > maxChars) out.take(maxChars) + "...[truncated]" else out
    }

    fun redactUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        return redactText(rawUrl, maxChars = 400)
    }

    fun redactDetails(details: Map<String, String>): Map<String, String> {
        if (details.isEmpty()) return emptyMap()
        val sanitized = LinkedHashMap<String, String>(details.size)
        for ((k, v) in details) {
            val safeKey = k.take(80)
            sanitized[safeKey] = if (SENSITIVE_DETAIL_KEY_REGEX.containsMatchIn(safeKey)) {
                REDACTED
            } else {
                redactText(v, maxChars = 400)
            }
        }
        return sanitized
    }

    fun redactThrowable(t: Throwable, maxChars: Int = 4_000): String {
        return redactText(t.stackTraceToString(), maxChars = maxChars)
    }
}
