package com.adamstudio.workspace.data.model

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
enum class McpAuthHeaderType(
    val id: String,
    val label: String,
    val headerName: String?,
) {
    X_API_KEY("x_api_key", "x-api-key", "x-api-key"),
    X_CONSUMER_API_KEY("x_consumer_api_key", "x-consumer-api-key", "x-consumer-api-key"),
    BEARER("bearer", "Bearer Token", "Authorization"),
    CUSTOM_HEADER("custom_header", "Custom Header", null),
    NONE("none", "Tanpa Auth", null),
}

@Serializable
data class McpDiscoveredTool(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = "{}",
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val enabled: Boolean = true,
)

@Serializable
data class McpConnectorConfig(
    val id: String,
    val name: String,
    val url: String,
    val presetId: String = McpConnectorPresets.PRESET_COMPOSIO,
    val authHeaderType: McpAuthHeaderType = McpAuthHeaderType.X_API_KEY,
    val customHeaderName: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
    val confirmWriteActions: Boolean = true,
    val alwaysAllowedTools: Set<String> = emptySet(),
    val maxExposedTools: Int = DEFAULT_MAX_EXPOSED_TOOLS,
    val lastConnectedAt: Long? = null,
    val lastServerName: String = "",
    val lastProtocolVersion: String = "",
    val lastError: String? = null,
    val discoveredTools: List<McpDiscoveredTool> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val DEFAULT_MAX_EXPOSED_TOOLS = 24
        const val MIN_EXPOSED_TOOLS = 1
        const val MAX_EXPOSED_TOOLS = 64
    }
}

data class McpConnectorPreset(
    val id: String,
    val label: String,
    val shortDesc: String,
    val defaultUrl: String,
    val defaultAuthType: McpAuthHeaderType,
    val apiKeyHint: String,
    val setupHint: String,
)

object McpConnectorPresets {
    const val PRESET_COMPOSIO = "composio"
    const val PRESET_ZAPIER = "zapier"
    const val PRESET_CUSTOM = "custom"

    val COMPOSIO = McpConnectorPreset(
        id = PRESET_COMPOSIO,
        label = "Composio",
        shortDesc = "Gmail, Sheets, YouTube, Canva & 2.000+ app",
        defaultUrl = "https://connect.composio.dev/mcp",
        defaultAuthType = McpAuthHeaderType.X_API_KEY,
        apiKeyHint = "Tempel Composio API Key (atau pilih x-consumer-api-key untuk key ck_...)",
        setupHint = "Buka dashboard Composio, hubungkan Gmail/Sheets/YouTube/Canva lewat OAuth di sana, lalu tempel API key di sini.",
    )

    val ZAPIER = McpConnectorPreset(
        id = PRESET_ZAPIER,
        label = "Zapier MCP",
        shortDesc = "Endpoint hosted Zapier (Bearer / token)",
        defaultUrl = "https://mcp.zapier.com/api/v1/connect",
        defaultAuthType = McpAuthHeaderType.BEARER,
        apiKeyHint = "Tempel Bearer token dari dashboard Zapier MCP",
        setupHint = "Aktifkan aksi yang diinginkan di zapier.com/mcp, lalu salin token koneksinya ke sini.",
    )

    val CUSTOM = McpConnectorPreset(
        id = PRESET_CUSTOM,
        label = "Custom MCP",
        shortDesc = "Remote Streamable HTTP MCP server bebas",
        defaultUrl = "",
        defaultAuthType = McpAuthHeaderType.BEARER,
        apiKeyHint = "Token/API Key (opsional jika server tanpa auth)",
        setupHint = "Masukkan URL endpoint MCP Streamable HTTP (https://.../mcp) milik layanan atau server sendiri.",
    )

    val ALL: List<McpConnectorPreset> = listOf(COMPOSIO, ZAPIER, CUSTOM)

    fun byId(id: String): McpConnectorPreset =
        ALL.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CUSTOM
}

data class McpConnectorTestResult(
    val ok: Boolean,
    val serverName: String = "",
    val protocolVersion: String = "",
    val tools: List<McpDiscoveredTool> = emptyList(),
    val errorMessage: String? = null,
)

data class McpCallResult(
    val ok: Boolean,
    val isError: Boolean = false,
    val text: String = "",
    val structuredJson: String? = null,
    val errorMessage: String? = null,
)

data class McpPendingApproval(
    val id: String,
    val connectorId: String,
    val connectorName: String,
    val toolName: String,
    val argsSummary: String,
    val argsJson: String,
)

enum class McpApprovalDecision {
    ALLOW_ONCE,
    ALLOW_ALWAYS,
    DENY,
}

private val READ_ONLY_NAME_TOKENS = setOf(
    "get", "list", "fetch", "find", "search", "read", "lookup",
    "query", "view", "check", "describe", "inspect", "count",
    "summarize", "summary", "stats", "info", "details", "status",
    "export", "preview",
)

private val MUTATING_NAME_TOKENS = setOf(
    "send", "create", "update", "delete", "remove", "drop", "destroy",
    "post", "put", "patch", "write", "append", "insert", "replace",
    "modify", "edit", "draft", "reply", "forward", "archive", "trash",
    "move", "copy", "share", "invite", "publish", "upload", "clear",
    "execute", "run", "invoke", "trigger", "manage", "connect",
    "disconnect", "revoke", "cancel", "approve", "reject", "batch",
)

/**
 * Conservative read-only classification for MCP tools.
 * Explicit MCP annotations (`destructiveHint`, `readOnlyHint`) always take precedence.
 * When ambiguous, defaults to `false` so `confirmWriteActions` can safely gate execution.
 */
fun isMcpToolLikelyReadOnly(tool: McpDiscoveredTool): Boolean {
    if (tool.destructiveHint == true) return false
    if (tool.readOnlyHint == true) return true
    if (tool.readOnlyHint == false) return false

    val tokens = tool.name
        .lowercase(Locale.US)
        .split(Regex("[^a-z0-9]+"))
        .filter { it.isNotBlank() }
    if (tokens.isEmpty()) return false
    if (tokens.any { it in MUTATING_NAME_TOKENS }) return false
    return tokens.any { it in READ_ONLY_NAME_TOKENS }
}

/**
 * Redacts the configured secret value from error messages, logs, or tool responses.
 */
fun sanitizeSecretInMcpText(text: String, secret: String): String {
    val cleanSecret = secret.trim()
    if (cleanSecret.length < 4 || text.isBlank()) return text
    return text.replace(cleanSecret, "[REDACTED]")
}

/**
 * Returns true when executing [tool] on [connector] should pause for manual user confirmation.
 * Honors `confirmWriteActions`, conservative read-only classification, and per-tool `alwaysAllowedTools`.
 */
fun shouldRequireMcpApproval(connector: McpConnectorConfig, tool: McpDiscoveredTool): Boolean {
    if (!connector.confirmWriteActions) return false
    if (isMcpToolLikelyReadOnly(tool)) return false
    if (tool.name in connector.alwaysAllowedTools) return false
    return true
}

/**
 * Returns true for gateway meta-tools (like Composio's multi-execute router) whose inner action
 * can perform either reads or mutations depending on the arguments.
 */
fun isMcpMetaExecutionTool(toolName: String): Boolean {
    val upper = toolName.uppercase(Locale.US)
    return upper.contains("MULTI_EXECUTE") ||
        upper.contains("MANAGE_CONNECTIONS") ||
        upper.contains("REMOTE_WORKBENCH") ||
        upper.contains("RUN_COMPOSIO")
}

private val KNOWN_SERVICE_PREFIXES = listOf(
    "GOOGLESHEETS" to "Google Sheets",
    "GOOGLEDRIVE" to "Google Drive",
    "GOOGLEDOCS" to "Google Docs",
    "GOOGLECALENDAR" to "Google Calendar",
    "GOOGLEMAIL" to "Gmail",
    "GMAIL" to "Gmail",
    "YOUTUBE" to "YouTube",
    "CANVA" to "Canva",
    "NOTION" to "Notion",
    "SLACK" to "Slack",
    "GITHUB" to "GitHub",
    "LINEAR" to "Linear",
    "FIGMA" to "Figma",
    "DISCORD" to "Discord",
    "TELEGRAM" to "Telegram",
    "COMPOSIO" to "Composio",
)

/**
 * Formats a raw MCP tool ID (e.g. `GMAIL_FETCH_EMAILS`) into a readable `(service, action)` pair.
 */
fun formatMcpToolDisplayTitle(rawToolName: String): Pair<String, String> {
    val clean = rawToolName.trim()
    if (clean.isBlank()) return "MCP" to "Tool"
    val upper = clean.uppercase(Locale.US)
    val matched = KNOWN_SERVICE_PREFIXES.firstOrNull { (prefix, _) ->
        upper == prefix || upper.startsWith("${prefix}_") || upper.startsWith("${prefix}-")
    }
    if (matched != null) {
        val rest = clean.drop(matched.first.length).trimStart('_', '-', '.', ' ')
        val action = rest
            .split(Regex("[_\\-.\\s]+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.lowercase(Locale.US).replaceFirstChar { ch -> ch.titlecase(Locale.US) }
            }
            .ifBlank { "Action" }
        return matched.second to action
    }
    val parts = clean.split(Regex("[_\\-.\\s]+")).filter { it.isNotBlank() }
    return if (parts.size >= 2) {
        val svc = parts.first().lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
        val act = parts.drop(1).joinToString(" ") { p ->
            p.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
        }
        svc to act
    } else {
        "MCP" to clean.replaceFirstChar { it.titlecase(Locale.US) }
    }
}

/**
 * Extracts a compact display host from an MCP URL for UI badges without exposing query tokens.
 */
fun extractMcpDisplayHost(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return "-"
    return runCatching {
        val uri = java.net.URI(trimmed)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching trimmed.take(40)
        val path = uri.path?.takeIf { it.isNotBlank() && it != "/" }.orEmpty()
        (host + path).take(48)
    }.getOrElse {
        trimmed.substringBefore('?').substringBefore('#').take(48)
    }
}
