package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun GeminiEngine.executeWave2HarnessTool(
    name: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    preferredModel: String,
    checkpointStore: WorkspaceCheckpointStore?,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult? = when (name) {
    "workspace_checkpoint" -> {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Checkpoint tidak tersedia"),
            )
        val label = args.optString("label", "safe-checkpoint").trim().ifBlank { "safe-checkpoint" }
        val snap = store.saveCheckpoint(label = label, ws = ws, autoCreated = false)
        val allList = JSONArray().apply {
            store.listCheckpoints().forEach { s ->
                put(
                    JSONObject()
                        .put("id", s.id)
                        .put("label", s.label)
                        .put("fileCount", s.files.size)
                        .put("autoCreated", s.autoCreated),
                )
            }
        }
        AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("checkpointId", snap.id)
                .put("label", snap.label)
                .put("fileCount", snap.files.size)
                .put("checkpoints", allList)
                .put("summary", "Checkpoint '${snap.id}' (${snap.label}, ${snap.files.size} file) tersimpan"),
        )
    }

    "workspace_diff" -> {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Diff tidak tersedia"),
            )
        val against = args.optString("against", WorkspaceCheckpointStore.BASELINE_ID).ifBlank {
            WorkspaceCheckpointStore.BASELINE_ID
        }
        val filterPath = if (args.has("path") && !args.isNull("path")) {
            args.optString("path").trim().takeIf { it.isNotBlank() }
        } else {
            null
        }
        val diff = store.diffAgainst(target = against, currentWs = ws, filterPath = filterPath)
        AgentToolResult(diff.ok, diff.toJson())
    }

    "workspace_rollback" -> {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Rollback tidak tersedia"),
            )
        val targetId = args.optString("checkpointId", "last_checkpoint").ifBlank { "last_checkpoint" }
        val pathsFilter = args.optJSONArray("paths")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
            }
        }
        onStatus("Memulihkan workspace ke checkpoint '$targetId'…")
        val rollback = store.rollbackTo(target = targetId, currentWs = ws, pathsFilter = pathsFilter)
        if (rollback.ok && rollback.changed) {
            onWorkspaceUpdate(rollback.restoredWorkspace)
        }
        AgentToolResult(rollback.ok, rollback.toJson())
    }

    "project_memory_read" -> {
        val snap = ProjectMemoryEngine.readMemory(ws, githubProject)
        AgentToolResult(true, snap.toJson())
    }

    "project_memory_update" -> {
        val category = args.optString("category", "conventions").ifBlank { "conventions" }
        val note = if (args.has("note") && !args.isNull("note")) args.optString("note") else ""
        val verifiedCmd = if (args.has("verifiedCommand") && !args.isNull("verifiedCommand")) {
            args.optString("verifiedCommand").takeIf { it.isNotBlank() }
        } else {
            null
        }
        ProjectMemoryEngine.upsertProjectMemory(
            ws = ws,
            category = category,
            note = note,
            verifiedCommand = verifiedCmd,
        ).fold(
            onSuccess = { res ->
                onWorkspaceUpdate(res.updatedWorkspace)
                AgentToolResult(true, res.toJson())
            },
            onFailure = { err ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", err.message ?: "Gagal memperbarui project memory")
                        .put("summary", "Update memory gagal"),
                )
            },
        )
    }

    "workspace_self_review" -> {
        val report = WorkspaceSelfReviewEngine.analyze(
            ws = ws,
            daytonaActive = settings.daytonaApiKey.isNotBlank(),
        )
        AgentToolResult(report.ok, report.toJson())
    }

    "delegate_subagent" -> {
        val role = args.optString("role", "")
        val goal = args.optString("goal", "")
        val scopePaths = args.optJSONArray("scopePaths")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
            }
        }.orEmpty()
        val maxRounds = if (args.has("maxRounds") && !args.isNull("maxRounds")) args.optInt("maxRounds", 5) else 5
        runIsolatedSubAgent(
            role = role,
            goal = goal,
            scopePaths = scopePaths,
            maxRounds = maxRounds,
            preferredModel = preferredModel,
            workspace = ws,
            githubProject = githubProject,
            attachmentFiles = attachmentFiles,
            settings = settings,
            latestUserPrompt = latestUserPrompt,
            onUsage = onUsage,
            onStatus = onStatus,
        )
    }

    else -> null
}
