package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveWorkspaceDelegate
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Isolated bridge connecting Live J.A.R.V.I.S. (`delegate_workspace_task`) to Adam Studio's
 * multi-session workspaces without interfering with active Chat/Emergent/Reanimate UI or streams.
 */
internal class LiveWorkspaceBridge(
    private val host: StudioCoordinatorHost,
    private val isConversationStreaming: (String) -> Boolean,
    private val onStartTaskInProject: (prompt: String, targetConversationId: String, overrideConversation: Conversation?) -> Unit,
    private val onSteerRunningProject: (directive: String, targetConversationId: String) -> Boolean,
) : LiveWorkspaceDelegate {

    private fun resolveTargetConversation(projectQuery: String): Conversation? {
        val list = host.conversations.value
        val q = projectQuery.trim()
        if (q.isEmpty()) {
            return host.activeConversation.value
                ?: list.maxByOrNull { it.updatedAt }
        }
        return list.firstOrNull { it.id.equals(q, ignoreCase = true) }
            ?: list.firstOrNull { it.title.equals(q, ignoreCase = true) }
            ?: list.firstOrNull { it.title.contains(q, ignoreCase = true) }
            ?: list.firstOrNull { it.workspace?.projectId?.equals(q, ignoreCase = true) == true }
    }

    override fun getWorkspaceStatusJson(): JSONObject {
        val active = host.activeConversation.value
        val all = host.conversations.value
        val streamingIds = all.filter { isConversationStreaming(it.id) }.map { it.id }
        return JSONObject()
            .put("ok", true)
            .put("totalProjects", all.size)
            .put("streamingCount", streamingIds.size)
            .put("streamingIds", JSONArray(streamingIds))
            .put("draftBuilderMode", host.sessionRegistry.getComposerState(host.currentSessionKey()).builderMode.name)
            .apply {
                if (active != null) {
                    val ws = active.workspace
                    put(
                        "activeProject",
                        JSONObject()
                            .put("id", active.id)
                            .put("title", active.title)
                            .put("builderMode", active.builderMode.name)
                            .put("model", active.model)
                            .put("isStreaming", isConversationStreaming(active.id))
                            .put("fileCount", ws?.files?.size ?: 0)
                            .put("entryPath", ws?.entryPath.orEmpty())
                            .put("hasLastBuildError", !ws?.lastBuildError.isNullOrBlank())
                            .put("lastBuildError", ws?.lastBuildError.orEmpty().take(300)),
                    )
                }
            }
    }

    /**
     * Compact, token-efficient summary of the active workspace injected into the Live session
     * system context so Adam can immediately discuss active files, build errors, or running tasks.
     */
    fun buildLiveTelemetryContext(): String {
        val active = host.activeConversation.value ?: return ""
        val ws = active.workspace
        val streaming = isConversationStreaming(active.id)
        return buildString {
            append("- Project: ").append(active.title.take(60))
                .append(" [mode=").append(active.builderMode.name)
                .append(", streaming=").append(if (streaming) "ACTIVE" else "IDLE").append("]\n")
            if (ws != null) {
                val activeFile = ws.activePath.ifBlank { ws.entryPath }.ifBlank { "-" }
                append("- Workspace Files: ").append(ws.files.size)
                    .append(" · Active File: ").append(activeFile.take(80)).append('\n')
                val err = ws.lastBuildError?.trim().orEmpty()
                if (err.isNotEmpty()) {
                    append("- Last Build Error: ").append(err.replace('\n', ' ').take(220)).append('\n')
                }
            }
        }.trimEnd()
    }

    override fun listProjectsJson(query: String, limit: Int): JSONObject {
        val q = query.trim().lowercase()
        val max = limit.coerceIn(1, LiveConfigRegistry.tuning.workspaceMaxProjects)
        val filtered = host.conversations.value
            .sortedByDescending { it.updatedAt }
            .filter { conv ->
                q.isEmpty() ||
                    conv.title.lowercase().contains(q) ||
                    conv.builderMode.name.lowercase().contains(q) ||
                    conv.githubProject?.let { "${it.owner}/${it.repo}".lowercase().contains(q) } == true
            }
            .take(max)

        val arr = JSONArray()
        filtered.forEach { conv ->
            arr.put(
                JSONObject()
                    .put("id", conv.id)
                    .put("title", conv.title)
                    .put("builderMode", conv.builderMode.name)
                    .put("messageCount", conv.messages.size)
                    .put("fileCount", conv.workspace?.files?.size ?: 0)
                    .put("isStreaming", isConversationStreaming(conv.id))
                    .put("updatedAt", conv.updatedAt),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("count", arr.length())
            .put("projects", arr)
    }

    override fun openProject(projectQuery: String): JSONObject {
        val target = resolveTargetConversation(projectQuery)
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Proyek '$projectQuery' tidak ditemukan di ${LiveConfigRegistry.appName}.")
        host.markUserChangedSession()
        host.sessionRegistry.selectConversation(target.id)
        host.syncActiveSessionUiState()
        return JSONObject()
            .put("ok", true)
            .put("id", target.id)
            .put("title", target.title)
            .put("builderMode", target.builderMode.name)
            .put("fileCount", target.workspace?.files?.size ?: 0)
    }

    override fun inspectProjectFilesJson(projectQuery: String, prefix: String): JSONObject {
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tidak ditemukan.")
        val ws = conv.workspace
            ?: return JSONObject()
                .put("ok", true)
                .put("projectId", conv.id)
                .put("title", conv.title)
                .put("fileCount", 0)
                .put("files", JSONArray())
                .put("note", "Proyek ini dalam mode ${conv.builderMode.name} dan belum memiliki VirtualWorkspace.")

        val cleanPrefix = prefix.trim().trimStart('/').lowercase()
        val matching = ws.files.values
            .filter { cleanPrefix.isEmpty() || it.path.lowercase().startsWith(cleanPrefix) }
            .sortedBy { it.path }
        val arr = JSONArray()
        matching.take(80).forEach { file ->
            arr.put(
                JSONObject()
                    .put("path", file.path)
                    .put("language", file.language)
                    .put("chars", file.content.length),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("projectId", conv.id)
            .put("title", conv.title)
            .put("entryPath", ws.entryPath)
            .put("fileCount", matching.size)
            .put("files", arr)
    }

    override fun readProjectFileJson(
        projectQuery: String,
        filePath: String,
        startLine: Int?,
        endLine: Int?,
    ): JSONObject {
        val cleanPath = WorkspaceEngine.normalizeWorkspacePath(filePath)
        if (cleanPath.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Parameter file_path wajib diisi dengan path yang aman.")
        }
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tidak ditemukan.")
        val ws = conv.workspace
            ?: return JSONObject().put("ok", false).put("error", "Proyek '${conv.title}' tidak memiliki workspace file.")
        val file = ws.files[cleanPath]
            ?: ws.files.entries.firstOrNull { it.key.equals(cleanPath, ignoreCase = true) }?.value
            ?: return JSONObject().put("ok", false).put("error", "File '$cleanPath' tidak ditemukan di proyek '${conv.title}'.")

        val lines = file.content.lines()
        val from = (startLine ?: 1).coerceIn(1, lines.size.coerceAtLeast(1))
        val to = (endLine ?: minOf(lines.size, from + LiveConfigRegistry.tuning.workspaceMaxLines - 1))
            .coerceIn(from, lines.size.coerceAtLeast(from))
        val excerpt = if (lines.isEmpty()) "" else lines.subList(from - 1, to).joinToString("\n").take(LiveConfigRegistry.tuning.workspaceMaxChars)

        return JSONObject()
            .put("ok", true)
            .put("projectId", conv.id)
            .put("path", file.path)
            .put("totalLines", lines.size)
            .put("startLine", from)
            .put("endLine", to)
            .put("content", excerpt)
    }

    override fun searchProjectCodeJson(projectQuery: String, searchQuery: String): JSONObject {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Parameter query wajib diisi untuk mencari kode.")
        }
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tidak ditemukan.")
        val ws = conv.workspace
            ?: return JSONObject().put("ok", false).put("error", "Proyek '${conv.title}' tidak memiliki workspace file.")

        val matches = JSONArray()
        for (file in ws.files.values.sortedBy { it.path }) {
            if (matches.length() >= 30) break
            val lines = file.content.lines()
            for ((idx, line) in lines.withIndex()) {
                if (line.contains(q, ignoreCase = true)) {
                    matches.put(
                        JSONObject()
                            .put("path", file.path)
                            .put("line", idx + 1)
                            .put("snippet", line.trim().take(160)),
                    )
                    if (matches.length() >= 30) break
                }
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("projectId", conv.id)
            .put("query", q)
            .put("matchCount", matches.length())
            .put("matches", matches)
    }

    override suspend fun createProject(
        title: String,
        builderModeRaw: String,
        initialPrompt: String,
        autoStart: Boolean,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { initialPrompt.trim().take(44) }.ifBlank { "Proyek Baru ${LiveConfigRegistry.assistantName}" }
        val mode = when (builderModeRaw.trim().uppercase()) {
            "REANIMATE" -> BuilderMode.REANIMATE
            "CHAT" -> BuilderMode.CHAT
            else -> BuilderMode.EMERGENT
        }
        val now = System.currentTimeMillis()
        val conv = Conversation(
            id = "ws-jarvis-${now.toString(36)}-${(1000..9999).random()}",
            title = cleanTitle.take(64),
            model = host.activeModelId.value,
            personaId = host.settings.value.activePersonaId,
            builderMode = mode,
            workspace = if (mode.usesEmergentHarness) WorkspaceEngine.createEmptyWorkspace() else null,
            createdAt = now,
            updatedAt = now,
        )
        host.repository.saveConversation(conv)
        withContext(Dispatchers.Main.immediate) {
            host.markUserChangedSession()
            host.sessionRegistry.selectConversation(conv.id)
            host.mutateComposerStateFor(conv.id) { it.copy(builderMode = mode) }
            host.syncActiveSessionUiState()
        }

        val cleanPrompt = initialPrompt.trim()
        var started = false
        if (autoStart && cleanPrompt.isNotEmpty()) {
            withContext(Dispatchers.Main.immediate) {
                onStartTaskInProject(cleanPrompt, conv.id, conv)
            }
            started = true
        }
        return JSONObject()
            .put("ok", true)
            .put("id", conv.id)
            .put("title", conv.title)
            .put("builderMode", conv.builderMode.name)
            .put("taskStarted", started)
    }

    override suspend fun sendTaskToProject(
        projectQuery: String,
        prompt: String,
        openSheet: Boolean,
    ): JSONObject {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Parameter prompt wajib diisi.")
        }
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tujuan tidak ditemukan.")

        val wasStreaming = isConversationStreaming(conv.id)
        val routed = withContext(Dispatchers.Main.immediate) {
            if (openSheet && conv.workspace != null) {
                host.setWorkspaceSheetOpenFor(conv.id, true)
            }
            if (wasStreaming) {
                onSteerRunningProject(cleanPrompt, conv.id)
                "steered"
            } else {
                onStartTaskInProject(cleanPrompt, conv.id, conv)
                "started"
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("projectId", conv.id)
            .put("title", conv.title)
            .put("delivery", routed)
    }

    override suspend fun createCheckpoint(projectQuery: String, label: String): JSONObject {
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tidak ditemukan.")
        val ws = conv.workspace
            ?: return JSONObject().put("ok", false).put("error", "Proyek '${conv.title}' tidak memiliki workspace.")
        val commitMsg = label.trim().ifBlank { "${LiveConfigRegistry.assistantName} checkpoint" }
        val result = withContext(Dispatchers.IO) {
            WorkspaceGitEngine.commitWorkspaceSnapshot(host.application.filesDir, conv.id, ws.files, commitMsg)
        }
        return result.fold(
            onSuccess = { info ->
                JSONObject()
                    .put("ok", true)
                    .put("projectId", conv.id)
                    .put("commitId", info.commitId)
                    .put("shortId", info.shortId)
                    .put("message", info.message)
                    .put("fileCount", ws.files.size)
            },
            onFailure = { err ->
                JSONObject()
                    .put("ok", false)
                    .put("error", err.message ?: "Gagal menyimpan checkpoint.")
            },
        )
    }

    override suspend fun listCheckpointsJson(projectQuery: String): JSONObject {
        val conv = resolveTargetConversation(projectQuery)
            ?: return JSONObject().put("ok", false).put("error", "Proyek tidak ditemukan.")
        val commits = WorkspaceGitEngine.getCommitHistory(host.application.filesDir, conv.id)
        val arr = JSONArray()
        commits.take(15).forEach { c ->
            arr.put(
                JSONObject()
                    .put("commitId", c.commitId)
                    .put("shortId", c.shortId)
                    .put("message", c.message)
                    .put("timestampMs", c.timestampMs),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("projectId", conv.id)
            .put("count", arr.length())
            .put("checkpoints", arr)
    }
}
