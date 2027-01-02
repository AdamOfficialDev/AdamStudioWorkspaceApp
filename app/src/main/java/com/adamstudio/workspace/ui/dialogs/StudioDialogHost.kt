package com.adamstudio.workspace.ui.dialogs

import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import androidx.compose.runtime.Composable

@Composable
internal fun StudioDialogHost(
    activeDialog: StudioDialog?,
    viewModel: StudioViewModel,
    settings: AppSettings,
    conversations: List<Conversation>,
    activeConversation: Conversation?,
    activeConversationId: String?,
    streamState: ActiveStreamState,
    effectiveModelId: String,
    effectiveBuilderMode: BuilderMode,
    keyPoolSummary: KeyPoolStatusSummary?,
    contextTelemetry: ContextTelemetry,
    contextCompacting: Boolean,
    contextCompactProgress: String,
    scope: CoroutineScope,
    mcpConnectors: List<McpConnectorConfig> = emptyList(),
    mcpTestingConnectorId: String? = null,
    onExportBytes: (String, ByteArray) -> Unit,
    onPickTextFileForImport: ((String) -> Unit) -> Unit,
    onPickBackupJsonForRestore: () -> Unit,
    universalTrackerSnapshot: com.adamstudio.workspace.data.model.TrackerSnapshot = com.adamstudio.workspace.data.model.TrackerSnapshot(),
) {
    when (activeDialog) {
        StudioDialog.ModelSelector -> ModelSelectorDialog(
            activeModelId = effectiveModelId,
            customSavedModels = settings.customSavedModels,
            onSelectModel = viewModel::selectModel,
            onRemoveCustomModel = viewModel::removeCustomModel,
            activeImageModelId = settings.imageModelId,
            customSavedImageModels = settings.customSavedImageModels,
            onSelectImageModel = viewModel::selectImageModel,
            onRemoveCustomImageModel = viewModel::removeCustomImageModel,
            activeTtsModelId = settings.ttsModelId,
            customSavedTtsModels = settings.customSavedTtsModels,
            onSelectTtsModel = viewModel::selectTtsModel,
            onRemoveCustomTtsModel = viewModel::removeCustomTtsModel,
            onDismiss = { viewModel.openDialog(null) },
        )

        is StudioDialog.Settings -> SettingsDialog(
            initialTab = activeDialog.initialTab,
            settings = settings,
            activeModelId = effectiveModelId,
            keyPoolSummary = keyPoolSummary,
            isVaultEncryptionReady = viewModel.isVaultEncryptionReady,
            onSaveSettings = viewModel::updateSettings,
            onProbeKeys = { viewModel.refreshKeyPoolStatus(probe = true) },
            onClearKeyCooldowns = viewModel::clearAllKeyCooldowns,
            onExportBackup = { includeSecrets ->
                scope.launch {
                    val backupJson = withContext(Dispatchers.IO) { viewModel.exportFullBackupJson(includeSecrets) }
                    onExportBytes("adam-studio-backup.json", backupJson.toByteArray(StandardCharsets.UTF_8))
                }
            },
            onImportBackup = onPickBackupJsonForRestore,
            onClearAllConversations = viewModel::clearAllConversations,
            onOpenUniversalTracker = { viewModel.openDialog(StudioDialog.UniversalTracker) },
            trackerUnreadIssueCount = universalTrackerSnapshot.summary.unreadIssueCount,
            trackerHasUnviewedCrash = universalTrackerSnapshot.hasUnviewedCrash,
            onShowToast = viewModel::showToast,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.ContextManager -> ContextManagerDialog(
            conversation = activeConversation,
            settings = settings,
            telemetry = contextTelemetry,
            isCompacting = contextCompacting,
            compactProgress = contextCompactProgress,
            onUpdateConfig = viewModel::updateConversationContextConfig,
            onCompactWithAi = viewModel::compactActiveContextWithAi,
            onResetCompacted = viewModel::resetCompactedContext,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.GitHubConnector -> GitHubConnectorDialog(
            hasToken = settings.githubToken.isNotBlank(),
            connectedProject = activeConversation?.githubProject,
            onListRepos = viewModel::listUserGitHubRepos,
            onConnectRepo = viewModel::connectGitHubRepo,
            onPinFiles = viewModel::pinGitHubFilesToContext,
            onCloneToIde = viewModel::cloneGitHubRepoIntoEmergentWorkspace,
            onDisconnect = viewModel::disconnectGitHubRepo,
            onOpenSettingsKeys = { viewModel.openDialog(StudioDialog.Settings(0)) },
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.Connectors -> ConnectorsDialog(
            connectors = mcpConnectors,
            testingConnectorId = mcpTestingConnectorId,
            onSaveConnector = viewModel::saveMcpConnector,
            onDeleteConnector = viewModel::deleteMcpConnector,
            onToggleConnector = viewModel::setMcpConnectorEnabled,
            onToggleTool = viewModel::setMcpToolEnabled,
            onToggleToolAlwaysAllowed = viewModel::setMcpToolAlwaysAllowed,
            onRefreshTools = viewModel::refreshMcpConnectorTools,
            onTestAndDiscover = viewModel::testAndDiscoverMcpConnector,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.GitHubPush -> {
            val gh = activeConversation?.githubProject
            val activeWs = streamState.workspace?.takeIf { streamState.conversationId == activeConversationId }
                ?: activeConversation?.workspace
            GitHubPushDialog(
                hasToken = settings.githubToken.isNotBlank(),
                defaultRepoSlug = gh?.let { "${it.owner}/${it.repo}" }.orEmpty(),
                defaultBranch = gh?.branch ?: "main",
                workspaceFileCount = activeWs?.files?.size ?: 0,
                onAnalyzeDiff = viewModel::analyzeGitHubPushDiff,
                onGenerateCommit = viewModel::generateAiCommitMessage,
                onExecutePush = viewModel::executeGitHubPush,
                onListRepos = viewModel::listUserGitHubRepos,
                onListBranches = viewModel::listGitHubRepoBranches,
                onCreateRepo = viewModel::createUserGitHubRepo,
                onOpenSettingsKeys = { viewModel.openDialog(StudioDialog.Settings(0)) },
                onDismiss = { viewModel.openDialog(null) },
            )
        }

        StudioDialog.ImportChat -> ImportChatDialog(
            onPickImportFile = onPickTextFileForImport,
            onImportParsed = viewModel::createImportedConversation,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.Bookmarks -> BookmarksDialog(
            conversations = conversations,
            onSelectConversation = { id -> viewModel.selectConversation(id) },
            onUnstarMessage = viewModel::toggleStarMessage,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.CommandPalette -> CommandPaletteDialog(
            conversations = conversations,
            builderMode = effectiveBuilderMode,
            onNewChat = viewModel::newConversation,
            onToggleBuilderMode = viewModel::switchBuilderMode,
            onCycleSkin = viewModel::cycleThemeSkin,
            onToggleZen = viewModel::toggleZenMode,
            onOpenDialog = viewModel::openDialog,
            onSelectConversation = { id -> viewModel.selectConversation(id) },
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.Shortcuts -> ShortcutsDialog(
            onInsertSlashTemplate = viewModel::setComposerDraftFromTemplate,
            onDismiss = { viewModel.openDialog(null) },
        )

        StudioDialog.UniversalTracker -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            UniversalTrackerDialog(
                snapshot = universalTrackerSnapshot,
                onMarkViewed = viewModel::markUniversalTrackerViewed,
                onExportJson = {
                    scope.launch {
                        val reportJson = withContext(Dispatchers.IO) { viewModel.exportUniversalTrackerJson() }
                        onExportBytes("adam-studio-tracker.json", reportJson.toByteArray(StandardCharsets.UTF_8))
                    }
                },
                onBuildSummaryText = viewModel::exportUniversalTrackerSummary,
                onWriteShareFile = viewModel::writeUniversalTrackerShareFile,
                onShareReportAsync = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) { viewModel.writeUniversalTrackerShareFile() }
                        shareTrackerReportFile(context, file, viewModel::showToast)
                    }
                },
                onCopySummaryAsync = {
                    scope.launch {
                        val summary = withContext(Dispatchers.IO) { viewModel.exportUniversalTrackerSummary() }
                        copyTextToClipboard(context, "Adam Studio Tracker", summary)
                        viewModel.showToast("Ringkasan tracker disalin.")
                    }
                },
                onClearLogs = viewModel::clearUniversalTrackerLogs,
                onShowToast = viewModel::showToast,
                onDismiss = { viewModel.openDialog(null) },
            )
        }

        is StudioDialog.ImagePreview -> ImagePreviewDialog(
            dataBase64 = activeDialog.dataBase64,
            title = activeDialog.title,
            filePath = activeDialog.filePath,
            galleryItems = activeDialog.galleryItems,
            initialIndex = activeDialog.initialIndex,
            canSaveToWorkspace = activeDialog.canSaveToWorkspace,
            fallbackAttachment = activeDialog.attachment,
            onSaveAttachmentToWorkspace = activeConversation?.id?.let { convId ->
                { att -> viewModel.saveImageAttachmentToWorkspaceAssets(att, convId) }
            },
            onDismiss = { viewModel.openDialog(null) },
        )

        is StudioDialog.PdfPreview -> PdfPreviewDialog(
            dataBase64 = activeDialog.dataBase64,
            title = activeDialog.title,
            filePath = activeDialog.filePath,
            onDismiss = { viewModel.openDialog(null) },
        )

        is StudioDialog.MediaPreview -> MediaPreviewDialog(
            dataBase64 = activeDialog.dataBase64,
            mimeType = activeDialog.mimeType,
            title = activeDialog.title,
            filePath = activeDialog.filePath,
            isVideo = activeDialog.isVideo,
            onDismiss = { viewModel.openDialog(null) },
        )

        null -> Unit
    }
}
