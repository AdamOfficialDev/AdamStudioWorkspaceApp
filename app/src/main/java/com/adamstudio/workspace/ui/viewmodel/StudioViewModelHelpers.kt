package com.adamstudio.workspace.ui.viewmodel

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.domain.WorkspaceEngine

internal fun mergeRestoredSettingsPreservingSecrets(
    restored: AppSettings,
    current: AppSettings,
): AppSettings = restored.copy(
    apiKey = restored.apiKey.ifBlank { current.apiKey },
    githubToken = restored.githubToken.ifBlank { current.githubToken },
    daytonaApiKey = restored.daytonaApiKey.ifBlank { current.daytonaApiKey },
    cloudflareTunnelToken = restored.cloudflareTunnelToken.ifBlank { current.cloudflareTunnelToken },
)

internal fun adaptiveStreamEmitIntervalMs(bufferedChars: Int): Long = when {
    bufferedChars >= 96_000 -> 400L
    bufferedChars >= 48_000 -> 260L
    bufferedChars >= 16_000 -> 150L
    else -> 55L
}

internal fun effectiveBufferedCharsForEmit(
    contentLength: Int,
    liveRoundLength: Int,
    thoughtLength: Int,
    attemptNarrativeLength: Int,
): Int {
    val total = contentLength.toLong() +
        liveRoundLength.toLong() +
        thoughtLength.toLong() +
        attemptNarrativeLength.toLong()
    return total.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}

internal fun adaptiveCheckpointIntervalMs(totalPayloadChars: Int): Long = when {
    totalPayloadChars >= 160_000 -> 4_000L
    totalPayloadChars >= 64_000 -> 2_500L
    totalPayloadChars >= 32_000 -> 1_500L
    else -> 750L
}

internal fun adaptiveUrgentCheckpointDelayMs(totalPayloadChars: Int): Long = when {
    totalPayloadChars >= 160_000 -> 700L
    totalPayloadChars >= 64_000 -> 380L
    else -> 160L
}

internal fun estimateCheckpointPayloadChars(
    narrativeChars: Int,
    workspaceFilesChars: Int,
    toolEventsCount: Int,
    attachmentsCount: Int,
): Int {
    val total = narrativeChars.toLong().coerceAtLeast(0L) +
        workspaceFilesChars.toLong().coerceAtLeast(0L) +
        (toolEventsCount.toLong().coerceAtLeast(0L) * 400L) +
        (attachmentsCount.toLong().coerceAtLeast(0L) * 500L)
    return total.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}

internal fun computeVmConfirmedFilesForCache(
    vmAllPaths: List<String>,
    pulledFiles: List<Pair<String, String>>,
    workspaceFiles: Map<String, WorkspaceFile>,
): List<Pair<String, String>> {
    val pulledMap = LinkedHashMap<String, String>(pulledFiles.size)
    for ((rawPath, content) in pulledFiles) {
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (norm.isNotBlank() && !norm.contains("..")) {
            pulledMap[norm] = content
        }
    }
    val vmPathSet = vmAllPaths
        .map { WorkspaceEngine.normalizeWorkspacePath(it) }
        .filter { it.isNotBlank() && !it.contains("..") }
        .toSet()

    val confirmed = LinkedHashMap<String, String>(pulledMap.size + vmPathSet.size)
    confirmed.putAll(pulledMap)
    for (vmPath in vmPathSet) {
        if (!confirmed.containsKey(vmPath)) {
            val localFile = workspaceFiles[vmPath]
            if (localFile != null) {
                confirmed[vmPath] = localFile.content
            }
        }
    }
    return confirmed.entries.map { it.key to it.value }
}

internal fun mergeStreamingWorkspaceSnapshot(
    streamWs: VirtualWorkspace?,
    liveWs: VirtualWorkspace?,
): VirtualWorkspace? {
    if (streamWs == null) return liveWs
    if (liveWs == null) return streamWs

    val liveHasNewerDeploy = liveWs.deployNonce > streamWs.deployNonce
    val streamMissingSandbox = streamWs.daytonaSandboxId.isNullOrBlank() && !liveWs.daytonaSandboxId.isNullOrBlank()
    val streamMissingPreviewUrl = streamWs.daytonaPreviewUrl.isNullOrBlank() && !liveWs.daytonaPreviewUrl.isNullOrBlank()
    val sameSandboxLiveNewer = !streamWs.daytonaSandboxId.isNullOrBlank() &&
        streamWs.daytonaSandboxId == liveWs.daytonaSandboxId &&
        liveWs.updatedAt > streamWs.updatedAt
    val adoptLiveVmFields = liveHasNewerDeploy || streamMissingSandbox || streamMissingPreviewUrl || sameSandboxLiveNewer

    if (!adoptLiveVmFields) return streamWs

    val effectiveVmBacked = if (liveHasNewerDeploy || sameSandboxLiveNewer) {
        liveWs.vmBacked
    } else {
        liveWs.vmBacked || streamWs.vmBacked
    }
    val effectivePreviewUrl = if (liveHasNewerDeploy || (sameSandboxLiveNewer && liveWs.hostingMode == "stopped")) {
        liveWs.daytonaPreviewUrl
    } else {
        liveWs.daytonaPreviewUrl ?: streamWs.daytonaPreviewUrl
    }
    val effectivePreviewToken = if (liveHasNewerDeploy || (sameSandboxLiveNewer && liveWs.hostingMode == "stopped")) {
        liveWs.daytonaPreviewToken
    } else {
        liveWs.daytonaPreviewToken ?: streamWs.daytonaPreviewToken
    }

    return streamWs.copy(
        daytonaSandboxId = liveWs.daytonaSandboxId ?: streamWs.daytonaSandboxId,
        daytonaPreviewUrl = effectivePreviewUrl,
        daytonaPreviewToken = effectivePreviewToken,
        vmBacked = effectiveVmBacked,
        vmFileTree = if (liveWs.vmFileTree.isNotEmpty()) liveWs.vmFileTree else streamWs.vmFileTree,
        vmTotalFiles = maxOf(liveWs.vmTotalFiles, streamWs.vmTotalFiles),
        selectedPort = if (liveHasNewerDeploy || sameSandboxLiveNewer) liveWs.selectedPort else streamWs.selectedPort,
        deployNonce = maxOf(liveWs.deployNonce, streamWs.deployNonce),
        hostingMode = if (liveHasNewerDeploy || sameSandboxLiveNewer) liveWs.hostingMode else streamWs.hostingMode,
        hostingAlwaysOn = if (liveHasNewerDeploy || sameSandboxLiveNewer) liveWs.hostingAlwaysOn else streamWs.hostingAlwaysOn,
        hostingPublic = if (liveHasNewerDeploy || sameSandboxLiveNewer) liveWs.hostingPublic else streamWs.hostingPublic,
        hostingTunnelUrl = liveWs.hostingTunnelUrl ?: streamWs.hostingTunnelUrl,
    )
}
