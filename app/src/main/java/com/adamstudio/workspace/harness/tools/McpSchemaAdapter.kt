package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpDiscoveredTool
import com.adamstudio.workspace.data.model.isMcpToolLikelyReadOnly
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

internal data class McpToolBinding(
    val geminiFunctionName: String,
    val connector: McpConnectorConfig,
    val tool: McpDiscoveredTool,
    val isReadOnly: Boolean,
)

/**
 * Pure adapter that converts discovered MCP tools into Gemini-compatible function declarations
 * with deterministic collision-free names and sanitized JSON schemas.
 */
internal object McpSchemaAdapter {
    private const val MAX_FUNCTION_NAME_LEN = 64
    private const val MAX_DESCRIPTION_LEN = 900
    private const val MAX_SCHEMA_DEPTH = 6

    private val UNSUPPORTED_SCHEMA_KEYS = setOf(
        "\$schema",
        "\$id",
        "\$defs",
        "definitions",
        "\$ref",
        "additionalProperties",
        "unevaluatedProperties",
        "patternProperties",
        "const",
        "default",
        "examples",
        "title",
        "minLength",
        "maxLength",
        "minimum",
        "maximum",
        "exclusiveMinimum",
        "exclusiveMaximum",
        "multipleOf",
        "pattern",
        "format",
        "minItems",
        "maxItems",
        "uniqueItems",
    )

    fun buildBindings(connectors: List<McpConnectorConfig>): List<McpToolBinding> {
        val result = mutableListOf<McpToolBinding>()
        val usedNames = HashSet<String>()

        for (connector in connectors) {
            if (!connector.enabled) continue
            if (connector.url.isBlank()) continue
            val limit = connector.maxExposedTools.coerceIn(
                McpConnectorConfig.MIN_EXPOSED_TOOLS,
                McpConnectorConfig.MAX_EXPOSED_TOOLS,
            )
            var countForConnector = 0
            for (tool in connector.discoveredTools) {
                if (!tool.enabled) continue
                if (tool.name.isBlank()) continue
                if (countForConnector >= limit) break

                val candidateName = toGeminiFunctionName(connector.id, tool.name, usedNames)
                usedNames.add(candidateName)
                result.add(
                    McpToolBinding(
                        geminiFunctionName = candidateName,
                        connector = connector,
                        tool = tool,
                        isReadOnly = isMcpToolLikelyReadOnly(tool),
                    ),
                )
                countForConnector++
            }
        }
        return result
    }

    fun toGeminiFunctionName(
        connectorId: String,
        originalToolName: String,
        existingNames: Set<String> = emptySet(),
    ): String {
        val sanitizedTool = originalToolName
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .ifBlank { "tool" }
        val hashSuffix = shortHash("$connectorId::$originalToolName")
        val prefix = "mcp_"
        val maxBody = MAX_FUNCTION_NAME_LEN - prefix.length - 1 - hashSuffix.length
        val body = sanitizedTool.take(maxBody.coerceAtLeast(8)).trimEnd('_')
        var candidate = "$prefix${body}_$hashSuffix"
        var salt = 1
        while (candidate in existingNames) {
            val extra = "_${salt++}"
            val trimmedBody = body.take((maxBody - extra.length).coerceAtLeast(4)).trimEnd('_')
            candidate = "$prefix${trimmedBody}$extra"
        }
        return candidate.take(MAX_FUNCTION_NAME_LEN)
    }

    fun buildDeclaration(binding: McpToolBinding): JSONObject {
        val descPrefix = "[MCP: ${binding.connector.name} / ${binding.tool.name}]"
        val cleanDesc = binding.tool.description.trim().replace(Regex("\\s+"), " ")
        val modeTag = if (binding.isReadOnly) "[READ]" else "[ACTION — bisa memerlukan konfirmasi user]"
        val fullDesc = "$descPrefix $modeTag $cleanDesc".trim().take(MAX_DESCRIPTION_LEN)
        val params = sanitizeInputSchemaForGemini(binding.tool.inputSchemaJson)
        return JSONObject()
            .put("name", binding.geminiFunctionName)
            .put("description", fullDesc)
            .put("parameters", params)
    }

    fun sanitizeInputSchemaForGemini(rawSchemaJson: String): JSONObject {
        val parsed = runCatching {
            if (rawSchemaJson.isBlank()) JSONObject() else JSONObject(rawSchemaJson)
        }.getOrDefault(JSONObject())

        val cleaned = sanitizeSchemaNode(parsed, depth = 0, isRoot = true)
        if (cleaned.optString("type").uppercase(Locale.US) != "OBJECT") {
            return JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject())
        }
        if (!cleaned.has("properties")) {
            cleaned.put("properties", JSONObject())
        }
        return cleaned
    }

    private fun sanitizeSchemaNode(node: JSONObject, depth: Int, isRoot: Boolean = false): JSONObject {
        if (depth >= MAX_SCHEMA_DEPTH) {
            return JSONObject().put("type", if (isRoot) "OBJECT" else "STRING")
        }

        // Resolve anyOf / oneOf by choosing the first non-null schema branch
        val unionArr = node.optJSONArray("anyOf") ?: node.optJSONArray("oneOf")
        val source = if (unionArr != null && unionArr.length() > 0 && !node.has("properties")) {
            var nullable = false
            var picked: JSONObject? = null
            for (i in 0 until unionArr.length()) {
                val branch = unionArr.optJSONObject(i) ?: continue
                if (branch.optString("type").equals("null", ignoreCase = true)) {
                    nullable = true
                } else if (picked == null) {
                    picked = branch
                }
            }
            val merged = JSONObject((picked ?: JSONObject().put("type", "string")).toString())
            if (!merged.has("description") && node.has("description")) {
                merged.put("description", node.optString("description"))
            }
            if (nullable) merged.put("nullable", true)
            merged
        } else {
            node
        }

        val out = JSONObject()
        var nullable = source.optBoolean("nullable", false)

        val rawType = source.opt("type")
        val resolvedType = when (rawType) {
            is JSONArray -> {
                var pickedType: String? = null
                for (i in 0 until rawType.length()) {
                    val t = rawType.optString(i).trim()
                    if (t.equals("null", ignoreCase = true)) {
                        nullable = true
                    } else if (pickedType == null && t.isNotBlank()) {
                        pickedType = t
                    }
                }
                pickedType
            }
            is String -> rawType.trim().takeIf { it.isNotBlank() }
            else -> null
        }

        val inferredType = when {
            resolvedType != null -> normalizeGeminiType(resolvedType)
            source.has("properties") || isRoot -> "OBJECT"
            source.has("items") -> "ARRAY"
            else -> "STRING"
        }
        out.put("type", inferredType)

        if (nullable && !isRoot) {
            out.put("nullable", true)
        }

        val desc = source.optString("description").trim()
        if (desc.isNotBlank()) {
            out.put("description", desc.take(400))
        }

        source.optJSONArray("enum")?.let { enumArr ->
            if (enumArr.length() > 0 && inferredType == "STRING") {
                val cleanEnum = JSONArray()
                for (i in 0 until enumArr.length()) {
                    val v = enumArr.opt(i)
                    if (v != null && v != JSONObject.NULL) {
                        cleanEnum.put(v.toString())
                    }
                    if (cleanEnum.length() >= 32) break
                }
                if (cleanEnum.length() > 0) out.put("enum", cleanEnum)
            }
        }

        if (inferredType == "OBJECT") {
            val rawProps = source.optJSONObject("properties")
            val cleanProps = JSONObject()
            if (rawProps != null) {
                val keys = rawProps.keys()
                var propCount = 0
                while (keys.hasNext() && propCount < 40) {
                    val key = keys.next()
                    if (key in UNSUPPORTED_SCHEMA_KEYS) continue
                    val propSchema = rawProps.optJSONObject(key) ?: continue
                    cleanProps.put(key, sanitizeSchemaNode(propSchema, depth + 1, isRoot = false))
                    propCount++
                }
            }
            out.put("properties", cleanProps)

            source.optJSONArray("required")?.let { reqArr ->
                val cleanReq = JSONArray()
                for (i in 0 until reqArr.length()) {
                    val reqName = reqArr.optString(i).trim()
                    if (reqName.isNotBlank() && cleanProps.has(reqName)) {
                        cleanReq.put(reqName)
                    }
                }
                if (cleanReq.length() > 0) out.put("required", cleanReq)
            }
        } else if (inferredType == "ARRAY") {
            val itemsNode = source.optJSONObject("items")
            val cleanItems = if (itemsNode != null) {
                sanitizeSchemaNode(itemsNode, depth + 1, isRoot = false)
            } else {
                JSONObject().put("type", "STRING")
            }
            out.put("items", cleanItems)
        }

        return out
    }

    private fun normalizeGeminiType(raw: String): String = when (raw.lowercase(Locale.US)) {
        "object" -> "OBJECT"
        "array" -> "ARRAY"
        "string" -> "STRING"
        "integer", "int", "long" -> "INTEGER"
        "number", "float", "double" -> "NUMBER"
        "boolean", "bool" -> "BOOLEAN"
        else -> "STRING"
    }

    fun buildPromptSection(
        connectors: List<McpConnectorConfig>,
        bindings: List<McpToolBinding>,
    ): String {
        if (bindings.isEmpty()) return ""
        val byConnector = bindings.groupBy { it.connector.id }
        val lines = mutableListOf<String>()
        lines.add("[KONEKTOR MCP EKSTERNAL AKTIF]")
        lines.add("- Kamu terhubung ke layanan eksternal berikut lewat protokol MCP:")
        for (cfg in connectors) {
            val cBindings = byConnector[cfg.id].orEmpty()
            if (cBindings.isEmpty()) continue
            val toolPreview = cBindings.take(12).joinToString(", ") { "`${it.geminiFunctionName}` (${it.tool.name})" }
            val extra = if (cBindings.size > 12) " (+${cBindings.size - 12} lainnya)" else ""
            lines.add("  • ${cfg.name}: $toolPreview$extra")
        }
        lines.add("- Selalu panggil tool MCP yang sesuai untuk membaca atau bertindak pada layanan eksternal (email, spreadsheet, YouTube, Canva, dll.).")
        lines.add("- DILARANG mengarang isi email, baris spreadsheet, atau hasil aksi eksternal tanpa output nyata dari tool.")
        lines.add("- Jika pengguna menolak konfirmasi aksi tulis (`approved=false`), hormati keputusan tersebut dan jangan mencoba ulang aksi yang sama.")
        return lines.joinToString("\n")
    }

    private fun shortHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(3).joinToString("") { "%02x".format(it) }
    }
}
