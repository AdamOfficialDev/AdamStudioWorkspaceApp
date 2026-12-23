package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.sanitizeSecretInMcpText
import com.adamstudio.workspace.data.model.shouldRequireMcpApproval
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessToolContext
import org.json.JSONObject

/**
 * Dynamic execution bridge for remote MCP tools resolved from [McpToolBinding].
 * Enforces human-in-the-loop approval for non-read-only tools when `confirmWriteActions` is enabled.
 */
internal object McpDynamicToolBridge {
    private const val MAX_RESULT_CHARS = 24_000

    fun findBinding(toolName: String, bindings: List<McpToolBinding>): McpToolBinding? =
        bindings.firstOrNull { it.geminiFunctionName == toolName }

    fun summarizeArgs(binding: McpToolBinding, args: JSONObject): String {
        val keyHint = buildArgPreview(args, binding.connector.apiKey)
        return if (keyHint.isNotBlank()) {
            "${binding.connector.name} · ${binding.tool.name} ($keyHint)"
        } else {
            "${binding.connector.name} · ${binding.tool.name}"
        }
    }

    suspend fun execute(
        binding: McpToolBinding,
        args: JSONObject,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val connector = binding.connector
        val needsApproval = shouldRequireMcpApproval(connector, binding.tool)

        if (needsApproval) {
            val approver = ctx.onRequestMcpApproval
            if (approver == null) {
                return AgentToolResult(
                    ok = false,
                    json = JSONObject()
                        .put("ok", false)
                        .put("approved", false)
                        .put("connector", connector.name)
                        .put("tool", binding.tool.name)
                        .put("error", "Aksi tulis MCP memerlukan konfirmasi user, tetapi UI konfirmasi tidak tersedia.")
                        .put("summary", "Ditolak: butuh konfirmasi user"),
                )
            }
            val safeArgsText = sanitizeSecretInMcpText(
                runCatching { args.toString(2) }.getOrElse { args.toString() }.take(3_000),
                connector.apiKey,
            )
            val request = McpPendingApproval(
                id = StudioFormatUtils.generateId(),
                connectorId = connector.id,
                connectorName = connector.name,
                toolName = binding.tool.name,
                argsSummary = buildArgPreview(args, connector.apiKey).ifBlank { "Tanpa argumen" },
                argsJson = safeArgsText,
            )
            ctx.onStatus("Menunggu konfirmasi untuk ${connector.name} · ${binding.tool.name}…")
            val approved = approver(request)
            if (!approved) {
                return AgentToolResult(
                    ok = false,
                    json = JSONObject()
                        .put("ok", false)
                        .put("approved", false)
                        .put("connector", connector.name)
                        .put("tool", binding.tool.name)
                        .put("error", "Pengguna menolak eksekusi aksi '${binding.tool.name}' pada konektor '${connector.name}'.")
                        .put("summary", "Ditolak oleh pengguna"),
                )
            }
        }

        ctx.onStatus("Menjalankan ${connector.name} · ${binding.tool.name}…")
        val callRes = ctx.runtime.mcpClient.callTool(
            connector = connector,
            toolName = binding.tool.name,
            arguments = args,
        )

        if (!callRes.ok || callRes.isError) {
            val safeErr = sanitizeSecretInMcpText(
                callRes.errorMessage ?: "Tool MCP gagal dieksekusi.",
                connector.apiKey,
            ).take(1_200)
            return AgentToolResult(
                ok = false,
                json = JSONObject()
                    .put("ok", false)
                    .put("connector", connector.name)
                    .put("tool", binding.tool.name)
                    .put("error", safeErr)
                    .put("summary", "Gagal: ${safeErr.take(90)}"),
            )
        }

        val rawText = sanitizeSecretInMcpText(callRes.text, connector.apiKey)
        val truncated = rawText.length > MAX_RESULT_CHARS
        val outputText = if (truncated) {
            rawText.take(MAX_RESULT_CHARS) + "\n\n[Output dipotong di $MAX_RESULT_CHARS karakter]"
        } else {
            rawText
        }
        return AgentToolResult(
            ok = true,
            json = JSONObject()
                .put("ok", true)
                .put("connector", connector.name)
                .put("tool", binding.tool.name)
                .put("result", outputText)
                .put("truncated", truncated)
                .put("summary", "${connector.name} · ${binding.tool.name} selesai"),
        )
    }

    private fun buildArgPreview(args: JSONObject, secret: String): String {
        val keys = args.keys()
        val parts = mutableListOf<String>()
        while (keys.hasNext() && parts.size < 3) {
            val k = keys.next()
            val v = args.opt(k)?.toString().orEmpty().replace(Regex("\\s+"), " ").take(36)
            parts.add("$k=$v")
        }
        return sanitizeSecretInMcpText(parts.joinToString(", "), secret).take(100)
    }
}
