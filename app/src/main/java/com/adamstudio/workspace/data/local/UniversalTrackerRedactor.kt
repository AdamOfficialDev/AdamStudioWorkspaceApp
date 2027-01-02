package com.adamstudio.workspace.data.local

/**
 * Redacts API keys, tokens, credentials, cookies, and sensitive JSON/query/inline fields
 * BEFORE any truncation so secrets straddling a character cap can never leak half-exposed.
 */
object UniversalTrackerRedactor {

    private const val REDACTED = "[REDACTED]"

    private val GOOGLE_API_KEY_REGEX = Regex("""AIza[0-9A-Za-z_\-]{12,}""")
    private val GITHUB_TOKEN_REGEX = Regex("""(?:gh[pousr]_[0-9A-Za-z]{16,}|github_pat_[0-9A-Za-z_]{20,})""")
    private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9\-._~+/=]{6,}""")
    private val BASIC_AUTH_REGEX = Regex("""(?i)\bBasic\s+[A-Za-z0-9+/=]{6,}""")

    // Full-value header redaction up to newline so multi-segment Cookie/Set-Cookie values are fully scrubbed.
    private val HEADER_SECRET_REGEX = Regex(
        """(?i)\b(x-goog-api-key|x-api-key|x-consumer-api-key|x-daytona-preview-token|authorization|proxy-authorization|set-cookie|cookie)\s*:\s*[^\r\n]+"""
    )

    private val QUERY_SECRET_REGEX = Regex(
        """(?i)([?&](?:key|api[-_]?key|apiKey|auth[-_]?token|access[-_]?token|refresh[-_]?token|id[-_]?token|tunnel[-_]?token|preview[-_]?token|daytona[-_]?token|daytona[-_]?key|token|secret|password|client[-_]?secret)=)([^&\s"']+)"""
    )

    private val INLINE_KV_SECRET_REGEX = Regex(
        """(?i)\b(api[-_]?key|auth[-_]?token|access[-_]?token|refresh[-_]?token|id[-_]?token|tunnel[-_]?token|preview[-_]?token|daytona[-_]?token|daytona[-_]?key|client[-_]?secret|github[-_]?token|password|secret|token)\s*=\s*([^\s&"',;]+)""",
    )

    // Handles escaped quotes inside JSON strings (e.g. \" inside error payloads).
    private val JSON_SECRET_REGEX = Regex(
        """(?i)("(?:api[-_]?key|apiKey|x-api-key|x-consumer-api-key|x-daytona-preview-token|x-goog-api-key|auth[-_]?token|access[-_]?token|refresh[-_]?token|id[-_]?token|tunnel[-_]?token|preview[-_]?token|daytona[-_]?token|daytona[-_]?key|token|secret|password|authorization|proxy-authorization|github[-_]?token|client[-_]?secret|cookie|set-cookie)"\s*:\s*)"((?:\\.|[^"\\])*)""""
    )

    private val SENSITIVE_DETAIL_KEY_REGEX = Regex(
        """(?i)(api[-_]?key|apikey|x-consumer-api-key|x-daytona-preview-token|x-goog-api-key|x-api-key|tunnel[-_]?token|preview[-_]?token|token|secret|password|authorization|set-cookie|cookie|credential)"""
    )

    fun redactText(input: String, maxChars: Int = 1_500): String {
        if (input.isEmpty()) return ""
        return runCatching {
            var out = input
            out = GOOGLE_API_KEY_REGEX.replace(out, REDACTED)
            out = GITHUB_TOKEN_REGEX.replace(out, REDACTED)
            out = BEARER_REGEX.replace(out, "Bearer $REDACTED")
            out = BASIC_AUTH_REGEX.replace(out, "Basic $REDACTED")
            out = HEADER_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}: $REDACTED" }
            out = QUERY_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}$REDACTED" }
            out = JSON_SECRET_REGEX.replace(out) { m -> """${m.groupValues[1]}"$REDACTED"""" }
            out = INLINE_KV_SECRET_REGEX.replace(out) { m -> "${m.groupValues[1]}=$REDACTED" }
            if (maxChars > 0 && out.length > maxChars) out.take(maxChars) + "...[truncated]" else out
        }.getOrDefault(REDACTED)
    }

    /**
     * Replaces explicit secret values (e.g. active API key / ephemeral auth token) and runs
     * all regex scrubbers BEFORE truncating to [maxChars].
     */
    fun redactExternalSecrets(
        input: String,
        secrets: Iterable<String>,
        maxChars: Int = 600,
    ): String {
        if (input.isEmpty()) return ""
        return runCatching {
            var out = input
            for (rawSecret in secrets) {
                val clean = rawSecret.trim()
                if (clean.length >= 4) {
                    out = out.replace(clean, REDACTED)
                }
            }
            redactText(out, maxChars = maxChars)
        }.getOrDefault(REDACTED)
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
        return runCatching {
            redactText(t.stackTraceToString(), maxChars = maxChars)
        }.getOrDefault("${t.javaClass.name}: ${redactText(t.message.orEmpty(), maxChars = maxChars)}")
    }
}
