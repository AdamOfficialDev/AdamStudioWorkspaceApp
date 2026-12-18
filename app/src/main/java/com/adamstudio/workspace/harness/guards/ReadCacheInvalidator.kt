package com.adamstudio.workspace.harness.guards

import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.AgentToolResult
import org.json.JSONObject

internal object GranularReadCacheHelper {
    private val globalWorkspaceReadTools = setOf(
        "code_locate",
        "code_trace_feature",
        "workspace_list_files",
        "workspace_search",
        "workspace_self_review",
        "workspace_verify_project",
        "workspace_snapshot",
        "workspace_diff",
        "project_memory",
        "project_memory_read",
    )

    private val pathScopedWorkspaceReadTools = setOf(
        "code_outline",
        "code_read_lines",
        "code_read_symbol",
        "workspace_file_outline",
        "workspace_read_file",
        "workspace_read_files",
    )

    fun extractMutatedPaths(toolName: String, args: JSONObject, result: AgentToolResult): Set<String>? {
        return when (toolName) {
            "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) setOf(p) else null
            }
            "generate_web_asset" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("path").ifBlank { args.optString("targetPath") },
                )
                if (p.isNotBlank()) setOf(p) else null
            }
            "generate_remotion_audio" -> {
                val out = linkedSetOf<String>()
                val p = WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("path").ifBlank { args.optString("targetPath") },
                )
                if (p.isNotBlank()) out.add(p)
                val cap = WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("captionsPath"),
                )
                if (cap.isNotBlank()) out.add(cap)
                if (out.isNotEmpty()) out else null
            }
            "delegate_subagent" -> {
                val out = linkedSetOf<String>()
                result.json.optJSONArray("stagedFiles")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                if (out.isEmpty() && result.json.optBoolean("workspaceUpdated", false)) {
                    null
                } else {
                    out
                }
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val out = linkedSetOf<String>()
                args.optString("path").trim().takeIf { it.isNotBlank() }?.let { raw ->
                    val p = WorkspaceEngine.normalizeWorkspacePath(raw)
                    if (p.isNotBlank()) out.add(p)
                }
                args.optJSONArray("files")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                val resultArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                resultArr?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(
                            arr.optJSONObject(i)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) out.add(p)
                    }
                }
                out.ifEmpty { null }
            }
            "sandbox_install_packages" -> {
                val manifest = WorkspaceEngine.normalizeWorkspacePath(
                    result.json.optString("manifestPath"),
                )
                if (manifest.isNotBlank()) setOf(manifest) else null
            }
            "workspace_snapshot" -> {
                if (isWorkspaceSnapshotRollback(args)) null else emptySet()
            }
            "project_memory" -> {
                val action = args.optString("action").trim().lowercase()
                if (action == "update" || args.optString("note").isNotBlank()) null else emptySet()
            }
            "sandbox_server" -> {
                val action = args.optString("action").trim().lowercase()
                if (action == "status") emptySet() else null
            }
            "workspace_init_project", "workspace_rollback", "sandbox_clone_github", "sandbox_run_command",
            "sandbox_sync_vm", "sandbox_git", "sandbox_env", "sandbox_e2e_verify",
            "sandbox_process_control", "sandbox_start_preview", "project_memory_update" -> null
            else -> emptySet()
        }
    }

    fun invalidate(
        readCache: MutableMap<String, JSONObject>,
        mutatedPaths: Set<String>?,
    ) {
        if (mutatedPaths == null) {
            readCache.clear()
            return
        }
        if (mutatedPaths.isEmpty()) return
        val keysToRemove = readCache.keys.filter { cacheKey ->
            val toolName = cacheKey.substringBefore("::")
            when (toolName) {
                in globalWorkspaceReadTools -> true
                in pathScopedWorkspaceReadTools -> {
                    val argsRaw = cacheKey.substringAfter("::", "")
                    mutatedPaths.any { p -> argsRaw.contains(p) }
                }
                else -> false
            }
        }
        keysToRemove.forEach { readCache.remove(it) }
    }
}
