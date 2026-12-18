package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import com.adamstudio.workspace.harness.guards.isWorkspaceSnapshotRollback
import org.json.JSONArray
import org.json.JSONObject

internal object WorkspaceSnapshotTool : HarnessTool {
    override val name: String = "workspace_snapshot"
    override val aliases: Set<String> = setOf("workspace_checkpoint", "workspace_diff", "workspace_rollback")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "workspace_snapshot",
        "Kelola snapshot in-memory aman sebelum/sesudah refactor besar: `checkpoint` (simpan snapshot), `diff` (tampilkan unified diff vs baseline/checkpoint), `rollback` (pulihkan seluruh atau subset `paths` ke checkpoint & sinkron ke Daytona VM).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["checkpoint","diff","rollback"]},"label":{"type":"STRING","description":"Untuk action='checkpoint': nama singkat snapshot (mis. 'before-auth-refactor')."},"against":{"type":"STRING","description":"Untuk action='diff': 'baseline', 'last_checkpoint', atau ID/label checkpoint (default 'baseline')."},"path":{"type":"STRING","description":"Untuk action='diff': filter path file/subfolder."},"checkpointId":{"type":"STRING","description":"Untuk action='rollback': ID/label checkpoint, 'last_checkpoint', atau 'last_verified_green'/'baseline'."},"target":{"type":"STRING","description":"Alias opsional untuk checkpointId."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Untuk action='rollback': daftar path selektif."}},"required":["action"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = when (toolName) {
        "workspace_diff" -> true
        "workspace_snapshot" -> {
            val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
            val hasLabel = args.has("label") && !args.isNull("label") && args.optString("label").isNotBlank()
            act == "diff" || (act.isBlank() && !hasLabel && !isWorkspaceSnapshotRollback(args))
        }
        else -> false
    }

    override fun isMutating(toolName: String, args: JSONObject): Boolean =
        toolName == "workspace_rollback" || (toolName == "workspace_snapshot" && isWorkspaceSnapshotRollback(args))

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = isMutating(toolName, args)

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "workspace_checkpoint" -> "cp: ${args.optString("label", "safe-checkpoint").ifBlank { "safe-checkpoint" }.take(35)}"
        "workspace_diff" -> {
            val tgt = args.optString("against", "baseline").ifBlank { "baseline" }
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            if (p.isNotBlank()) "vs $tgt ($p)" else "vs $tgt"
        }
        "workspace_rollback" ->
            args.optString("checkpointId").ifBlank { args.optString("target", "last_checkpoint") }.ifBlank { "last_checkpoint" }
        else -> {
            val act = args.optString("action", "diff").trim().lowercase()
            when (act) {
                "checkpoint" -> "cp: ${args.optString("label", "safe-checkpoint").ifBlank { "safe-checkpoint" }.take(35)}"
                "rollback" -> "rb: " + args.optString("checkpointId").ifBlank { args.optString("target", "last_checkpoint") }.ifBlank { "last_checkpoint" }
                else -> {
                    val tgt = args.optString("against", "baseline").ifBlank { "baseline" }
                    val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                    if (p.isNotBlank()) "diff vs $tgt ($p)" else "diff vs $tgt"
                }
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "workspace_checkpoint" -> handleCheckpoint(args, ws, ctx)
            "workspace_diff" -> handleDiff(args, ws, ctx)
            "workspace_rollback" -> handleRollback(args, ws, ctx)
            else -> {
                val action = args.optString("action").trim().lowercase().ifBlank {
                    when {
                        args.has("checkpointId") || args.has("target") -> "rollback"
                        args.has("label") -> "checkpoint"
                        else -> "diff"
                    }
                }
                when (action) {
                    "checkpoint" -> handleCheckpoint(args, ws, ctx)
                    "diff" -> handleDiff(args, ws, ctx)
                    "rollback" -> handleRollback(args, ws, ctx)
                    else -> AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("error", "Action workspace_snapshot tidak dikenal: '$action'. Gunakan checkpoint, diff, atau rollback."),
                    )
                }
            }
        }
    }

    private fun handleCheckpoint(args: JSONObject, ws: VirtualWorkspace, ctx: HarnessToolContext): AgentToolResult {
        val store = ctx.checkpointStore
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
        return AgentToolResult(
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

    private fun handleDiff(args: JSONObject, ws: VirtualWorkspace, ctx: HarnessToolContext): AgentToolResult {
        val store = ctx.checkpointStore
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
        return AgentToolResult(diff.ok, diff.toJson())
    }

    private suspend fun handleRollback(args: JSONObject, ws: VirtualWorkspace, ctx: HarnessToolContext): AgentToolResult {
        val store = ctx.checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Rollback tidak tersedia"),
            )
        val targetId = args.optString("checkpointId").trim()
            .ifBlank { args.optString("target").trim() }
            .ifBlank { "last_checkpoint" }
        val pathsFilter = args.optJSONArray("paths")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
            }
        }
        ctx.onStatus("Memulihkan workspace ke checkpoint '$targetId'…")
        val rollback = store.rollbackTo(target = targetId, currentWs = ws, pathsFilter = pathsFilter)
        val resJson = rollback.toJson()
        if (rollback.ok && rollback.changed) {
            val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                runtime = ctx.runtime,
                ws = rollback.restoredWorkspace.copy(vmBacked = false),
                settings = ctx.settings,
                onStatus = ctx.onStatus,
                forceFull = true,
            )
            ctx.onWorkspaceUpdate(syncedWs)
            resJson.put("vmSynced", syncedWs.vmBacked)
            if (vmWarn != null) resJson.put("vmSyncWarning", vmWarn)
        }
        return AgentToolResult(rollback.ok, resJson)
    }
}

internal object ProjectMemoryTool : HarnessTool {
    override val name: String = "project_memory"
    override val aliases: Set<String> = setOf("project_memory_read", "project_memory_update")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "project_memory",
        "Baca atau perbarui Project Memory persisten (`ADAM.md`, `.adam/memory.json`, `CLAUDE.md`, `.cursorrules`): `action='read'` untuk membaca; `action='update'` untuk menyimpan keputusan arsitektur/konvensi/command/fix yang langsung tersinkron ke Daytona VM.",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["read","update"]},"category":{"type":"STRING","enum":["architecture","conventions","commands","known_issues"],"description":"Wajib untuk action='update'."},"note":{"type":"STRING","description":"Wajib untuk action='update': ringkasan faktual keputusan/konvensi/fix."},"verifiedCommand":{"type":"STRING","description":"Opsional untuk action='update': command build/test yang terverifikasi."}},"required":["action"]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = when (toolName) {
        "project_memory_read" -> true
        "project_memory" -> args.optString("action").trim().lowercase() != "update" && args.optString("note").isBlank()
        else -> false
    }

    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean =
        toolName == "project_memory_update" || (
            toolName == "project_memory" && (
                args.optString("action").trim().lowercase() == "update" ||
                    args.optString("note").isNotBlank()
                )
            )

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "project_memory_read" -> "ADAM.md / memory.json"
        "project_memory_update" -> args.optString("category", "conventions").ifBlank { "conventions" }
        else -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("note").isNotBlank()) "update" else "read"
            }
            if (act == "update") {
                "update (${args.optString("category", "conventions").ifBlank { "conventions" }})"
            } else {
                "read ADAM.md / memory.json"
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "project_memory_read" -> handleMemoryRead(ws, ctx)
            "project_memory_update" -> handleMemoryUpdate(args, ws, ctx)
            else -> {
                val action = args.optString("action").trim().lowercase().ifBlank {
                    if (args.has("note") && args.optString("note").isNotBlank()) "update" else "read"
                }
                when (action) {
                    "read" -> handleMemoryRead(ws, ctx)
                    "update" -> handleMemoryUpdate(args, ws, ctx)
                    else -> AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("error", "Action project_memory tidak dikenal: '$action'. Gunakan read atau update."),
                    )
                }
            }
        }
    }

    private fun handleMemoryRead(ws: VirtualWorkspace, ctx: HarnessToolContext): AgentToolResult {
        val snap = ProjectMemoryEngine.readMemory(ws, ctx.githubProject)
        return AgentToolResult(true, snap.toJson())
    }

    private suspend fun handleMemoryUpdate(args: JSONObject, ws: VirtualWorkspace, ctx: HarnessToolContext): AgentToolResult {
        val category = args.optString("category", "conventions").ifBlank { "conventions" }
        val note = if (args.has("note") && !args.isNull("note")) args.optString("note") else ""
        val verifiedCmd = if (args.has("verifiedCommand") && !args.isNull("verifiedCommand")) {
            args.optString("verifiedCommand").takeIf { it.isNotBlank() }
        } else {
            null
        }
        return ProjectMemoryEngine.upsertProjectMemory(
            ws = ws,
            category = category,
            note = note,
            verifiedCommand = verifiedCmd,
        ).fold(
            onSuccess = { res ->
                if (ctx.deferVmSync) {
                    ctx.onWorkspaceUpdate(res.updatedWorkspace)
                    AgentToolResult(
                        true,
                        res.toJson()
                            .put("vmSynced", false)
                            .put("vmSyncDeferred", true),
                    )
                } else {
                    val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                        runtime = ctx.runtime,
                        ws = res.updatedWorkspace,
                        settings = ctx.settings,
                        onStatus = ctx.onStatus,
                    )
                    ctx.onWorkspaceUpdate(syncedWs)
                    val outJson = res.toJson().put("vmSynced", syncedWs.vmBacked)
                    if (vmWarn != null) outJson.put("vmSyncWarning", vmWarn)
                    AgentToolResult(true, outJson)
                }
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
}
