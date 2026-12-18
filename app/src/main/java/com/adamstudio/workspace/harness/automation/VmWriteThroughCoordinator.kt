package com.adamstudio.workspace.harness.automation

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessRuntime
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun syncWorkspaceWriteThroughToVm(
    runtime: HarnessRuntime,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onStatus: (String) -> Unit = {},
    forceFull: Boolean = false,
): Pair<VirtualWorkspace, String?> {
    if (settings.daytonaApiKey.isBlank()) {
        return ws.copy(vmBacked = false) to "DAYTONA_API_KEY belum diisi di Settings"
    }
    if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
        return ws to null
    }
    var resolvedSbId: String? = ws.daytonaSandboxId
    return try {
        val sbId = runtime.daytonaClient.ensureSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).getOrThrow().also { resolvedSbId = it }

        val hasRunnableManifest = WorkspaceEngine.detectPrimaryNodeRootDir(ws.files) != null ||
            WorkspaceEngine.detectPrimaryPythonRootDir(ws.files) != null
        val filesToSync = when {
            ws.files.isEmpty() -> emptyList()
            hasRunnableManifest -> WorkspaceEngine.scaffoldRunnableProjectFiles(
                rawFiles = ws.files,
                projectTitle = ws.plan?.title,
                port = ws.selectedPort,
            )
            else -> ws.files.values.map { it.path to it.content }
        }
        val needFull = forceFull || !ws.vmBacked || ws.daytonaSandboxId != sbId
        if (ws.daytonaSandboxId.isNullOrBlank()) {
            onStatus("Menyambungkan sandbox Daytona ($sbId) & menyinkronkan file…")
        }
        runtime.daytonaClient.syncFiles(
            sandboxId = sbId,
            files = filesToSync,
            deletedPaths = ws.deletedPaths,
            allowEmpty = ws.deletedPaths.isNotEmpty(),
            projectId = ws.projectId.orEmpty(),
            forceFull = needFull,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        val syncedPathSet = filesToSync.map { WorkspaceEngine.normalizeWorkspacePath(it.first) }.filter { it.isNotBlank() }
        val delSet = ws.deletedPaths.map { WorkspaceEngine.normalizeWorkspacePath(it) }.toSet()
        val updatedTree = ((ws.vmFileTree - delSet) + syncedPathSet).distinct().sorted()
        ws.copy(
            daytonaSandboxId = sbId,
            vmBacked = true,
            deletedPaths = emptyList(),
            vmFileTree = updatedTree,
            vmTotalFiles = maxOf(updatedTree.size, ws.vmTotalFiles),
        ) to null
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        resolvedSbId?.takeIf { it.isNotBlank() }?.let { runtime.daytonaClient.syncedFileHashes.remove(it) }
        ws.copy(
            daytonaSandboxId = resolvedSbId ?: ws.daytonaSandboxId,
            vmBacked = false,
        ) to (t.message?.take(180) ?: "Gagal write-through sync ke Daytona VM")
    }
}

internal object WorkspaceMutationResultHelper {
    suspend fun syncAndCommit(
        runtime: HarnessRuntime,
        rawNextWs: VirtualWorkspace,
        settings: AppSettings,
        deferVmSync: Boolean,
        onStatus: (String) -> Unit,
        onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    ): Pair<VirtualWorkspace, String?> {
        val (syncedWs, vmWarn) = if (deferVmSync) {
            rawNextWs to null
        } else {
            syncWorkspaceWriteThroughToVm(runtime, rawNextWs, settings, onStatus)
        }
        onWorkspaceUpdate(syncedWs)
        return syncedWs to vmWarn
    }

    fun attachImpactMetadata(
        resp: JSONObject,
        ws: VirtualWorkspace,
        writtenPaths: List<String>,
        precomputedImpacted: Set<String> = emptySet(),
        inlineWarnings: List<String> = emptyList(),
        deferVmSync: Boolean = false,
        vmSyncWarn: String? = null,
    ): JSONObject {
        val impactedMap = if (writtenPaths.isNotEmpty()) {
            WorkspaceToolHelpers.findFileDependents(ws.files, writtenPaths)
        } else {
            emptyMap()
        }
        val allImpacted = (impactedMap.values.flatten() + precomputedImpacted)
            .filterNot { it in writtenPaths }
            .distinct()
        val callerRefs = if (writtenPaths.isNotEmpty()) {
            WorkspaceToolHelpers.findDependentUsageLines(ws.files, writtenPaths)
        } else {
            emptyList()
        }
        val qaTargets = if (writtenPaths.isNotEmpty()) {
            WorkspaceToolHelpers.deriveDiffAwareQaTargets(writtenPaths, ws.files)
        } else {
            emptyList()
        }
        if (deferVmSync) resp.put("vmSyncDeferred", true)
        if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
        if (allImpacted.isNotEmpty()) resp.put("impactedFiles", JSONArray(allImpacted))
        if (callerRefs.isNotEmpty()) resp.put("callerUsages", JSONArray(callerRefs))
        if (qaTargets.isNotEmpty()) resp.put("qaTargets", JSONArray(qaTargets))
        if (inlineWarnings.isNotEmpty()) {
            resp.put("inlineWarnings", JSONArray(inlineWarnings.distinct().take(12)))
        }
        return resp
    }
}
