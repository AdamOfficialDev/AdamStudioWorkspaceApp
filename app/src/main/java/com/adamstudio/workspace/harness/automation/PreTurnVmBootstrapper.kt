package com.adamstudio.workspace.harness.automation

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessRuntime

internal data class PreTurnVmSetupResult(
    val workspace: VirtualWorkspace?,
    val failureReason: String? = null,
)

internal object PreTurnVmBootstrapper {

    suspend fun preparePreTurnSandboxAndClone(
        runtime: HarnessRuntime,
        isEmergent: Boolean,
        daytonaActive: Boolean,
        isPureQuestionOnlyTurn: Boolean,
        currentWorkspace: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        settings: AppSettings,
        checkpointStore: WorkspaceCheckpointStore,
        syncCheckpoints: (VirtualWorkspace?) -> VirtualWorkspace?,
        callbacks: GeminiStreamCallbacks,
    ): PreTurnVmSetupResult {
        if (!isEmergent || !daytonaActive || currentWorkspace == null) {
            return PreTurnVmSetupResult(workspace = currentWorkspace, failureReason = null)
        }

        var workingWs = currentWorkspace
        var preTurnVmSetupFailureReason: String? = null

        if (githubProject != null && workingWs.files.isEmpty()) {
            val traceId = StudioFormatUtils.generateId()
            val startedAt = System.currentTimeMillis()
            callbacks.onStatus("Menyiapkan VM & meng-clone ${githubProject.owner}/${githubProject.repo}…")
            callbacks.onToolEvent(
                ToolTraceItem(
                    id = traceId,
                    name = "sandbox_clone_github",
                    argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                    status = "running",
                    startedAt = startedAt,
                ),
            )
            val cloneOut = runtime.daytonaClient.cloneGitHubIntoSandbox(
                sandboxId = workingWs.daytonaSandboxId,
                projectId = workingWs.projectId.orEmpty(),
                owner = githubProject.owner,
                repo = githubProject.repo,
                branch = githubProject.branch,
                githubToken = settings.githubToken,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val duration = System.currentTimeMillis() - startedAt
            if (cloneOut.ok) {
                val baseWs = workingWs.copy(
                    daytonaSandboxId = cloneOut.sandboxId,
                    vmBacked = true,
                    vmTotalFiles = cloneOut.totalFiles,
                )
                val clonedWs = WorkspaceEngine.mergeWorkspaceFiles(
                    workspace = baseWs,
                    entries = cloneOut.files,
                    clearDeletedPaths = true,
                    replaceProjectFiles = true,
                ).copy(vmFileTree = cloneOut.allPaths)
                checkpointStore.saveCheckpoint("github-clone", clonedWs, autoCreated = true)
                val syncedCloned = syncCheckpoints(clonedWs) ?: clonedWs
                workingWs = syncedCloned
                callbacks.onWorkspaceChanged(syncedCloned)
                callbacks.onToolEvent(
                    ToolTraceItem(
                        id = traceId,
                        name = "sandbox_clone_github",
                        argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                        status = "done",
                        resultSummary = "VM Clone ${cloneOut.files.size}/${cloneOut.totalFiles} file",
                        durationMs = duration,
                    ),
                )
            } else {
                val failMsg = (cloneOut.message ?: "Clone VM gagal").take(180)
                preTurnVmSetupFailureReason = "Clone repo GitHub ke Daytona VM gagal ($failMsg)"
                callbacks.onToolEvent(
                    ToolTraceItem(
                        id = traceId,
                        name = "sandbox_clone_github",
                        argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                        status = "error",
                        resultSummary = failMsg.take(140),
                        durationMs = duration,
                    ),
                )
            }
        } else if (!isPureQuestionOnlyTurn || workingWs.files.isNotEmpty() || workingWs.deletedPaths.isNotEmpty()) {
            if (workingWs.daytonaSandboxId.isNullOrBlank()) {
                callbacks.onStatus("Menyiapkan Daytona VM (daytona-large)…")
                runtime.daytonaClient.ensureSandbox(
                    sandboxId = null,
                    projectId = workingWs.projectId.orEmpty(),
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).onSuccess { sbId ->
                    var provisionedWs = workingWs.copy(daytonaSandboxId = sbId)
                    if (provisionedWs.files.isNotEmpty() || provisionedWs.deletedPaths.isNotEmpty()) {
                        val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                            runtime = runtime,
                            ws = provisionedWs.copy(vmBacked = false),
                            settings = settings,
                            onStatus = { callbacks.onStatus(it) },
                            forceFull = true,
                        )
                        if (!vmWarn.isNullOrBlank()) {
                            preTurnVmSetupFailureReason = "Sinkronisasi awal file ke VM gagal ($vmWarn)"
                            callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                        }
                        provisionedWs = syncedWs
                    }
                    val syncedCp = syncCheckpoints(provisionedWs) ?: provisionedWs
                    workingWs = syncedCp
                    callbacks.onWorkspaceChanged(syncedCp)
                }.onFailure { err ->
                    val failDetail = err.message?.take(160) ?: "error"
                    preTurnVmSetupFailureReason = "Gagal menyiapkan Daytona VM pra-putaran ($failDetail)"
                    callbacks.onStatus("Gagal menyiapkan Daytona VM: ${failDetail.take(120)}")
                }
            } else if (!workingWs.vmBacked && (workingWs.files.isNotEmpty() || workingWs.deletedPaths.isNotEmpty())) {
                val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                    runtime = runtime,
                    ws = workingWs,
                    settings = settings,
                    onStatus = { callbacks.onStatus(it) },
                    forceFull = true,
                )
                if (!vmWarn.isNullOrBlank()) {
                    preTurnVmSetupFailureReason = "Sinkronisasi awal file ke VM gagal ($vmWarn)"
                    callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                }
                val syncedCp = syncCheckpoints(syncedWs) ?: syncedWs
                workingWs = syncedCp
                callbacks.onWorkspaceChanged(syncedCp)
            }
        }

        return PreTurnVmSetupResult(
            workspace = workingWs,
            failureReason = preTurnVmSetupFailureReason,
        )
    }
}
