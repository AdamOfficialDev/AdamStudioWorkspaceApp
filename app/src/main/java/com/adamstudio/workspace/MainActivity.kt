package com.adamstudio.workspace

import android.Manifest
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.window.core.layout.WindowSizeClass
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.ui.components.ChatComposer
import com.adamstudio.workspace.ui.components.ChatMessageList
import com.adamstudio.workspace.ui.components.SidebarContent
import com.adamstudio.workspace.ui.components.StudioHeader
import com.adamstudio.workspace.ui.components.StudioPremiumLaunchSplash
import com.adamstudio.workspace.ui.components.WelcomeScreen
import com.adamstudio.workspace.ui.dialogs.BookmarksDialog
import com.adamstudio.workspace.ui.dialogs.CommandPaletteDialog
import com.adamstudio.workspace.ui.dialogs.ContextManagerDialog
import com.adamstudio.workspace.ui.dialogs.GitHubConnectorDialog
import com.adamstudio.workspace.ui.dialogs.GitHubPushDialog
import com.adamstudio.workspace.ui.dialogs.ImagePreviewDialog
import com.adamstudio.workspace.ui.dialogs.ImportChatDialog
import com.adamstudio.workspace.ui.dialogs.MediaPreviewDialog
import com.adamstudio.workspace.ui.dialogs.ModelSelectorDialog
import com.adamstudio.workspace.ui.dialogs.PdfPreviewDialog
import com.adamstudio.workspace.ui.dialogs.SettingsDialog
import com.adamstudio.workspace.ui.dialogs.ShortcutsDialog
import com.adamstudio.workspace.ui.sheets.AgentRunInspectorSheet
import com.adamstudio.workspace.ui.sheets.ArtifactPanelSheet
import com.adamstudio.workspace.ui.sheets.WorkspacePanelSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

private const val MAX_IMPORT_DOCUMENT_BYTES = 50L * 1024L * 1024L

private class ImportFileTooLargeException : IllegalStateException(
    "File terlalu besar (maksimal 50 MB)",
)

internal fun readInputStreamUtf8Bounded(input: InputStream, maxBytes: Long = MAX_IMPORT_DOCUMENT_BYTES): String {
    val buffer = ByteArray(16 * 1024)
    val out = ByteArrayOutputStream()
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw ImportFileTooLargeException()
        out.write(buffer, 0, read)
    }
    return String(out.toByteArray(), StandardCharsets.UTF_8)
}

class MainActivity : FragmentActivity() {
    private val viewModel: StudioViewModel by viewModels()

    private var pendingImportCallback: ((String) -> Unit)? = null
    private var pendingRestoreBackup = false

    private val pickVisualMediaLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris)
        }
    }

    private val openDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris)
        }
    }

    private val createExportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val bytes = viewModel.pendingExportBytes
        viewModel.pendingExportBytes = null
        if (uri != null && bytes != null) {
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = contentResolver.openOutputStream(uri)
                            ?: error("Tidak dapat membuka file tujuan")
                        stream.use { it.write(bytes) }
                    }
                }
                result.onSuccess {
                    viewModel.showToast("File berhasil disimpan")
                }.onFailure { err ->
                    viewModel.showToast(err.message ?: "Gagal menyimpan file")
                }
            }
        }
    }

    private val openSingleImportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) {
            pendingRestoreBackup = false
            pendingImportCallback = null
            return@registerForActivityResult
        }
        val isBackup = pendingRestoreBackup
        val cb = pendingImportCallback
        pendingRestoreBackup = false
        pendingImportCallback = null

        lifecycleScope.launch {
            val readResult = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = contentResolver.openInputStream(uri)
                        ?: error("Gagal membaca file terpilih")
                    stream.use { readInputStreamUtf8Bounded(it) }
                }
            }
            val raw = readResult.getOrElse { err ->
                viewModel.showToast(err.message ?: "Gagal membaca file terpilih")
                return@launch
            }
            if (isBackup) {
                viewModel.importFullBackupJson(raw)
                    .onSuccess { count -> viewModel.showToast("Backup dipulihkan ($count percakapan)") }
                    .onFailure { err -> viewModel.showToast(err.message ?: "File backup tidak valid") }
            } else {
                cb?.invoke(raw)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        splashScreen.setOnExitAnimationListener { splashViewProvider ->
            val fadeOut = ObjectAnimator.ofFloat(splashViewProvider.view, View.ALPHA, 1f, 0f).apply {
                duration = 120L
                interpolator = AccelerateDecelerateInterpolator()
                doOnEnd { runCatching { splashViewProvider.remove() } }
            }
            runCatching { fadeOut.start() }.onFailure {
                runCatching { splashViewProvider.remove() }
            }
        }

        val isColdLaunch = savedInstanceState == null
        if (isColdLaunch) {
            viewModel.handleIncomingShareIntent(intent)
        }

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            AdamStudioTheme(skin = settings.skin, density = settings.density) {
                AdamStudioRootScreen(
                    viewModel = viewModel,
                    showLaunchOverlayOnStart = isColdLaunch,
                    onPickVisualMedia = {
                        pickVisualMediaLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        )
                    },
                    onPickDocuments = {
                        openDocumentsLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "audio/*",
                                "text/*",
                                "application/json",
                            )
                        )
                    },
                    onExportBytes = { suggestedName, bytes ->
                        viewModel.pendingExportBytes = bytes
                        createExportDocumentLauncher.launch(suggestedName)
                    },
                    onPickTextFileForImport = { cb ->
                        pendingRestoreBackup = false
                        pendingImportCallback = cb
                        openSingleImportDocumentLauncher.launch(arrayOf("application/json", "text/*"))
                    },
                    onPickBackupJsonForRestore = {
                        pendingRestoreBackup = true
                        pendingImportCallback = null
                        openSingleImportDocumentLauncher.launch(arrayOf("application/json", "text/*"))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingShareIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        viewModel.flushActiveStreamCheckpoint()
    }
}

@Composable
private fun AdamStudioRootScreen(
    viewModel: StudioViewModel,
    showLaunchOverlayOnStart: Boolean,
    onPickVisualMedia: () -> Unit,
    onPickDocuments: () -> Unit,
    onExportBytes: (String, ByteArray) -> Unit,
    onPickTextFileForImport: ((String) -> Unit) -> Unit,
    onPickBackupJsonForRestore: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var showLaunchSplash by rememberSaveable { mutableStateOf(showLaunchOverlayOnStart) }

    LaunchedEffect(showLaunchSplash) {
        if (showLaunchSplash) {
            delay(1450)
            showLaunchSplash = false
        }
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConversation by viewModel.activeConversation.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val activeSessionKey by viewModel.activeSessionKey.collectAsStateWithLifecycle()
    val activeStreamingConvIds by viewModel.activeStreamingConvIds.collectAsStateWithLifecycle()
    val activeModelId by viewModel.activeModelId.collectAsStateWithLifecycle()
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val keyPoolSummary by viewModel.keyPoolSummary.collectAsStateWithLifecycle()
    val builderModeDraft by viewModel.builderModeDraft.collectAsStateWithLifecycle()
    val composerDraft by viewModel.composerDraft.collectAsStateWithLifecycle()
    val prevDraft by viewModel.previousDraftBeforeEnhance.collectAsStateWithLifecycle()
    val isEnhancing by viewModel.isEnhancingPrompt.collectAsStateWithLifecycle()
    val attachments by viewModel.composerAttachments.collectAsStateWithLifecycle()
    val visualTarget by viewModel.visualTarget.collectAsStateWithLifecycle()
    val zenMode by viewModel.zenMode.collectAsStateWithLifecycle()
    val sidebarSearch by viewModel.sidebarSearch.collectAsStateWithLifecycle()
    val sidebarFilter by viewModel.sidebarFilter.collectAsStateWithLifecycle()
    val sidebarGroups by viewModel.sidebarGroups.collectAsStateWithLifecycle()
    val contextTelemetry by viewModel.contextTelemetry.collectAsStateWithLifecycle()
    val activeDialog by viewModel.activeDialog.collectAsStateWithLifecycle()
    val activeArtifact by viewModel.activeArtifact.collectAsStateWithLifecycle()
    val workspaceSheetOpen by viewModel.workspaceSheetOpen.collectAsStateWithLifecycle()
    val activeRunInspectorMessageId by viewModel.activeRunInspectorMessageId.collectAsStateWithLifecycle()
    val isRecordingAudio by viewModel.isRecordingAudio.collectAsStateWithLifecycle()
    val recordingSeconds by viewModel.recordingSeconds.collectAsStateWithLifecycle()
    val isTranscribing by viewModel.isTranscribing.collectAsStateWithLifecycle()
    val transcribeStatus by viewModel.transcribeStatus.collectAsStateWithLifecycle()
    val playingTtsId by viewModel.playingTtsMessageId.collectAsStateWithLifecycle()
    val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()
    val terminalEntries by viewModel.terminalEntries.collectAsStateWithLifecycle()
    val terminalCwd by viewModel.terminalCwd.collectAsStateWithLifecycle()
    val commandHistory by viewModel.commandHistory.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val vmTelemetry by viewModel.vmTelemetry.collectAsStateWithLifecycle()
    val vmTelemetryHistory by viewModel.vmTelemetryHistory.collectAsStateWithLifecycle()
    val vmTelemetryLoading by viewModel.vmTelemetryLoading.collectAsStateWithLifecycle()
    val vmTelemetryError by viewModel.vmTelemetryError.collectAsStateWithLifecycle()
    val daytonaBusy by viewModel.daytonaBusy.collectAsStateWithLifecycle()
    val daytonaCommandLabel by viewModel.daytonaCommandLabel.collectAsStateWithLifecycle()
    val contextCompacting by viewModel.contextCompacting.collectAsStateWithLifecycle()
    val contextCompactProgress by viewModel.contextCompactProgress.collectAsStateWithLifecycle()
    val jumpToMessageId by viewModel.jumpToMessageId.collectAsStateWithLifecycle()
    val highlightedMessageId by viewModel.highlightedMessageId.collectAsStateWithLifecycle()

    var askedNotificationPermissionThisSession by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            viewModel.showToast("Notifikasi proses AI dimatikan — progres tetap tersimpan lokal ke DB")
        }
    }
    val requestNotificationPermissionIfNeeded: () -> Unit = {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !askedNotificationPermissionThisSession &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationPermissionThisSession = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(toastMsg) {
        val msg = toastMsg
        if (!msg.isNullOrBlank()) {
            viewModel.consumeToast()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val effectiveModelId = activeConversation?.model ?: activeModelId
    val currentModelInfo = remember(effectiveModelId) { ModelCatalog.getModelInfo(effectiveModelId) }
    val effectiveBuilderMode = activeConversation?.builderMode ?: builderModeDraft
    val activeKeyCount = remember(settings.apiKey) {
        com.adamstudio.workspace.domain.StudioFormatUtils.countApiKeys(settings.apiKey)
    }
    val allArtifacts by viewModel.activeArtifacts.collectAsStateWithLifecycle()
    val workspaceTelemetrySummary by viewModel.workspaceTelemetrySummary.collectAsStateWithLifecycle()

    val windowSizeClass = currentWindowAdaptiveInfo(supportLargeAndXLargeWidth = true).windowSizeClass
    val isAdaptiveExpandedWidth = windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
        ) {
        val isWideTablet = isAdaptiveExpandedWidth || maxWidth >= 840.dp
        val showPermanentSidebar = isWideTablet && !zenMode

        @Composable
        fun RenderSidebar(closeDrawerAfterAction: Boolean) {
            SidebarContent(
                groups = sidebarGroups,
                activeConversationId = activeConversationId,
                activeStreamingConvIds = activeStreamingConvIds,
                searchQuery = sidebarSearch,
                activeFilter = sidebarFilter,
                skin = settings.skin,
                telemetrySummary = workspaceTelemetrySummary,
                keyPoolSummary = keyPoolSummary,
                activeKeyCount = activeKeyCount,
                onSearchChange = viewModel::updateSidebarSearch,
                onFilterChange = viewModel::updateSidebarFilter,
                onSelectConversation = { id ->
                    viewModel.selectConversation(id, sidebarSearch)
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                },
                onNewChat = {
                    viewModel.newConversation()
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                },
                onTogglePin = viewModel::togglePinConversation,
                onRename = viewModel::renameConversation,
                onDelete = viewModel::deleteConversation,
                onCycleSkin = viewModel::cycleThemeSkin,
                onOpenSettings = {
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                    viewModel.openDialog(StudioDialog.Settings(0))
                },
                onOpenImport = {
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                    viewModel.openDialog(StudioDialog.ImportChat)
                },
                onOpenCommandPalette = {
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                    viewModel.openDialog(StudioDialog.CommandPalette)
                },
                onOpenBookmarks = {
                    if (closeDrawerAfterAction) scope.launch { drawerState.close() }
                    viewModel.openDialog(StudioDialog.Bookmarks)
                },
                onCloseDrawer = if (closeDrawerAfterAction) {
                    { scope.launch { drawerState.close() } }
                } else {
                    null
                },
            )
        }

        @Composable
        fun MainStudioScaffold() {
            Scaffold(
                containerColor = colors.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    val scopedStreamState = if (activeConversation?.id != null && streamState.conversationId == activeConversation?.id) {
                        streamState
                    } else {
                        com.adamstudio.workspace.data.model.ActiveStreamState()
                    }
                    StudioHeader(
                        zenMode = zenMode,
                        showDrawerButton = !showPermanentSidebar,
                        activeConversation = activeConversation,
                        currentModelInfo = currentModelInfo,
                        thinkingLevel = settings.thinkingLevel,
                        streamState = scopedStreamState,
                        contextTelemetry = contextTelemetry,
                        artifactsCount = allArtifacts.size,
                        keyPoolSummary = keyPoolSummary,
                        activeKeyCount = activeKeyCount,
                        skin = settings.skin,
                        demoMode = settings.demoMode,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onToggleZenMode = viewModel::toggleZenMode,
                        onRenameConversation = viewModel::renameConversation,
                        onTogglePinConversation = viewModel::togglePinConversation,
                        onExportMarkdown = {
                            val md = viewModel.exportActiveConversationMarkdown()
                            val slug = (activeConversation?.title ?: "chat").replace(Regex("[^a-zA-Z0-9-_]+"), "_")
                            onExportBytes("$slug.md", md.toByteArray(StandardCharsets.UTF_8))
                        },
                        onExportJson = {
                            val json = viewModel.exportActiveConversationJson()
                            val slug = (activeConversation?.title ?: "chat").replace(Regex("[^a-zA-Z0-9-_]+"), "_")
                            onExportBytes("$slug.json", json.toByteArray(StandardCharsets.UTF_8))
                        },
                        onStopStream = { viewModel.stopStreaming(activeConversation?.id) },
                        onOpenWorkspace = { viewModel.setWorkspaceSheetOpen(true, activeSessionKey) },
                        onOpenLatestArtifact = viewModel::openLatestArtifact,
                        onCycleSkin = viewModel::cycleThemeSkin,
                        onNewChat = viewModel::newConversation,
                        onOpenDialog = viewModel::openDialog,
                    )

                    Box(modifier = Modifier.weight(1f)) {
                        val conv = activeConversation
                        if (conv == null || conv.messages.isEmpty()) {
                            val thinkingCaps = ModelCatalog.getModelThinkingCapabilities(effectiveModelId)
                            val welcomeSessionKey = activeSessionKey
                            val welcomeConvId = conv?.id
                            WelcomeScreen(
                                currentModelInfo = currentModelInfo,
                                thinkingEnabled = thinkingCaps.supported && settings.includeThoughts && settings.thinkingLevel != com.adamstudio.workspace.data.model.ThinkingLevel.OFF,
                                thinkingLevel = settings.thinkingLevel,
                                activeKeyCount = activeKeyCount,
                                keyPoolSummary = keyPoolSummary,
                                builderMode = effectiveBuilderMode,
                                onSelectBuilderMode = viewModel::switchBuilderMode,
                                onOpenWorkspace = { viewModel.setWorkspaceSheetOpen(true, welcomeSessionKey) },
                                onSendPrompt = { prompt ->
                                    requestNotificationPermissionIfNeeded()
                                    viewModel.sendMessage(overrideText = prompt, targetConversationId = welcomeConvId)
                                },
                                onPrefillPrompt = viewModel::setComposerDraftFromTemplate,
                                onOpenDialog = viewModel::openDialog,
                            )
                        } else {
                            val convId = conv.id
                            val activeWs = scopedStreamState.workspace?.takeIf { scopedStreamState.conversationId == convId }
                                ?: conv.workspace
                            val activeWsFiles = activeWs?.files?.isNotEmpty() == true
                            ChatMessageList(
                                messages = conv.messages,
                                streamState = scopedStreamState,
                                playingTtsMessageId = playingTtsId,
                                hasWorkspaceFiles = activeWsFiles,
                                conversationId = convId,
                                workspacePlan = activeWs?.plan,
                                jumpToMessageId = jumpToMessageId,
                                highlightedMessageId = highlightedMessageId,
                                onJumpHandled = viewModel::clearPendingJumpMessage,
                                onClearHighlight = viewModel::clearHighlightedMessage,
                                onSaveImageToWorkspace = { att -> viewModel.saveImageAttachmentToWorkspaceAssets(att, convId) },
                                onOpenArtifact = { art -> viewModel.openArtifact(art, convId) },
                                onOpenWorkspace = { viewModel.setWorkspaceSheetOpen(true, convId) },
                                onOpenRunInspector = { msgId -> viewModel.openRunInspector(msgId, convId) },
                                onSubmitClarification = { msgId, summary -> viewModel.submitEmergentClarification(msgId, summary, convId) },
                                onContinueMessage = { msgId -> viewModel.continueFromMessage(msgId, convId) },
                                onEditUserMessage = { msgId, text -> viewModel.editAndResendMessage(msgId, text, convId) },
                                onRegenerateAssistant = { msgId -> viewModel.regenerateFromAssistant(msgId, convId) },
                                onQuoteText = viewModel::quoteTextIntoComposer,
                                onToggleStar = { msgId -> viewModel.toggleStarMessage(convId, msgId) },
                                onToggleSpeak = viewModel::toggleSpeakMessage,
                                onOpenDialog = viewModel::openDialog,
                            )
                        }
                    }

                    val composerConvId = activeConversation?.id
                    key(activeSessionKey) {
                        ChatComposer(
                            draft = composerDraft,
                            previousDraftBeforeEnhance = prevDraft,
                            isEnhancingPrompt = isEnhancing,
                            attachments = attachments,
                            visualTarget = visualTarget,
                            modelId = effectiveModelId,
                            builderMode = effectiveBuilderMode,
                            isStreaming = scopedStreamState.isStreaming,
                            isRecordingAudio = isRecordingAudio,
                            recordingSeconds = recordingSeconds,
                            isTranscribing = isTranscribing,
                            transcribeStatus = transcribeStatus,
                            settings = settings,
                            onDraftChange = viewModel::updateComposerDraft,
                            onSend = {
                                requestNotificationPermissionIfNeeded()
                                viewModel.sendMessage(targetConversationId = composerConvId)
                            },
                            onStop = { viewModel.stopStreaming(composerConvId) },
                            onClearVisualTarget = viewModel::clearVisualTarget,
                            onRemoveAttachment = viewModel::removeAttachment,
                            onPickVisualMedia = onPickVisualMedia,
                            onPickDocuments = onPickDocuments,
                            onToggleVoiceInput = viewModel::toggleSpeechRecording,
                            onCancelRecording = viewModel::cancelRecording,
                            onEnhancePrompt = viewModel::enhanceDraftPrompt,
                            onUndoEnhance = viewModel::undoEnhancedPrompt,
                            onToggleBuilderMode = viewModel::switchBuilderMode,
                            onUpdateSettings = viewModel::updateSettings,
                            onSelectPersona = viewModel::selectPersona,
                            onOpenDialog = viewModel::openDialog,
                            onVoicePermissionDenied = { viewModel.showToast("Izin mikrofon ditolak") },
                        )
                    }
                }
            }
        }

        if (showPermanentSidebar) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .width(296.dp)
                        .fillMaxHeight(),
                ) {
                    RenderSidebar(closeDrawerAfterAction = false)
                }
                VerticalDivider(color = colors.border)
                Box(modifier = Modifier.weight(1f)) {
                    MainStudioScaffold()
                }
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                gesturesEnabled = !zenMode && activeArtifact == null && !workspaceSheetOpen && activeRunInspectorMessageId == null,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = colors.card,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier.width(316.dp),
                    ) {
                        RenderSidebar(closeDrawerAfterAction = true)
                    }
                },
            ) {
                MainStudioScaffold()
            }
        }

        // Fullscreen Artifact Live Canvas Sheet
        activeArtifact?.let { artifact ->
            val sheetKey = activeSessionKey
            val sheetConvId = activeConversationId
            key(sheetKey, artifact.id) {
                ArtifactPanelSheet(
                    artifact = artifact,
                    allArtifacts = allArtifacts,
                    onSelectArtifact = { item -> viewModel.openArtifact(item, sheetKey) },
                    onClose = { viewModel.closeArtifact(sheetKey) },
                    onAttachVisualTarget = { target -> viewModel.attachVisualTarget(target, sheetKey) },
                    onFixWithAi = { errMsg, ctxTitle -> viewModel.fixErrorWithAi(errMsg, ctxTitle, sheetConvId) },
                    onExportArtifact = { item, ext ->
                        val slug = item.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                        onExportBytes("$slug.$ext", item.content.toByteArray(StandardCharsets.UTF_8))
                    },
                    onToast = viewModel::showToast,
                    onSendToWorkspace = { item -> viewModel.sendArtifactToWorkspace(item, sheetConvId) },
                    onIterateWithAi = { item, instr -> viewModel.iterateArtifactWithAi(item, instr, sheetConvId) },
                    onSaveCode = { item, code -> viewModel.updateArtifactContent(item, code, sheetConvId) },
                )
            }
        }

        // Fullscreen Emergent Multi-File Workspace IDE Sheet
        if (workspaceSheetOpen) {
            val wsSheetKey = activeSessionKey
            val wsConvId = activeConversationId
            val activeWs = streamState.workspace?.takeIf { streamState.conversationId == wsConvId }
                ?: activeConversation?.workspace
                ?: com.adamstudio.workspace.domain.WorkspaceEngine.createEmptyWorkspace()
            key(wsSheetKey) {
                WorkspacePanelSheet(
                    workspace = activeWs,
                    terminalEntries = terminalEntries,
                    terminalCwd = terminalCwd,
                    commandHistory = commandHistory,
                    vmTelemetry = vmTelemetry,
                    vmTelemetryHistory = vmTelemetryHistory,
                    vmTelemetryLoading = vmTelemetryLoading,
                    vmTelemetryError = vmTelemetryError,
                    daytonaBusy = daytonaBusy,
                    daytonaCommandLabel = daytonaCommandLabel,
                    hasDaytonaKey = settings.daytonaApiKey.isNotBlank(),
                    onClose = { viewModel.setWorkspaceSheetOpen(false, wsSheetKey) },
                    onSelectActiveFile = viewModel::selectWorkspaceActiveFile,
                    onEditFile = viewModel::updateWorkspaceFileContent,
                    onCreateFile = viewModel::createWorkspaceFile,
                    onRenameFile = viewModel::renameWorkspaceFile,
                    onDeleteFile = viewModel::deleteWorkspaceFile,
                    onExportZip = {
                        val zip = viewModel.buildWorkspaceZipBytes()
                        if (zip == null) {
                            viewModel.showToast("Workspace masih kosong")
                        } else {
                            val slug = (activeWs.plan?.title ?: "emergent-app").lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-')
                            onExportBytes("$slug.zip", zip)
                        }
                    },
                    onOpenGitHubPush = {
                        viewModel.openDialog(StudioDialog.GitHubPush)
                    },
                    onCommitLocalSnapshot = viewModel::commitLocalWorkspaceSnapshot,
                    onLoadLocalGitHistory = viewModel::loadLocalGitHistory,
                    onLoadLocalGitCommitDiff = viewModel::loadLocalGitCommitDiff,
                    onRestoreLocalGitCommit = viewModel::restoreLocalGitCommit,
                    onRunCommand = viewModel::runDaytonaCommand,
                    onDeployPreview = { port -> viewModel.deployDaytonaPreview(port) },
                    onDeployPreviewMode = { port, preferBundle -> viewModel.deployDaytonaPreview(port, preferBundle) },
                    onRenderRemotionMp4 = { viewModel.renderRemotionVideo() },
                    onRenderRemotionWithOptions = { compId, codec, renderType, scale, muted, frameRange, propsJson ->
                        viewModel.renderRemotionVideo(
                            compositionId = compId,
                            codec = codec,
                            renderType = renderType,
                            scale = scale,
                            muted = muted,
                            frameRange = frameRange,
                            propsJson = propsJson,
                        )
                    },
                    onQuickGenerateRemotionAudio = { kind, style, voiceText, voiceName, durationSec ->
                        viewModel.generateQuickRemotionAudio(
                            kind = kind,
                            style = style,
                            voiceText = voiceText,
                            voiceName = voiceName,
                            durationSec = durationSec,
                        )
                    },
                    onOpenRenderedMedia = { render ->
                        val localPath = render.localFilePath?.takeIf { java.io.File(it).exists() }
                        when {
                            localPath != null && render.renderType == "still" -> {
                                viewModel.openDialog(
                                    StudioDialog.ImagePreview(
                                        dataBase64 = "",
                                        mimeType = render.mimeType,
                                        title = "${render.fileName} (${render.compositionId})",
                                        filePath = localPath,
                                        canSaveToWorkspace = false,
                                        attachment = null,
                                    ),
                                )
                            }
                            localPath != null -> {
                                viewModel.openDialog(
                                    StudioDialog.MediaPreview(
                                        dataBase64 = "",
                                        mimeType = render.mimeType,
                                        title = "${render.fileName} (${render.compositionId})",
                                        filePath = localPath,
                                        isVideo = true,
                                    ),
                                )
                            }
                            !render.previewDownloadUrl.isNullOrBlank() -> {
                                runCatching {
                                    uriHandler.openUri(render.previewDownloadUrl)
                                }.onFailure {
                                    viewModel.showToast("Tidak dapat membuka tautan unduhan")
                                }
                            }
                            else -> {
                                viewModel.showToast("File render lokal belum tersedia — silakan render ulang di VM")
                            }
                        }
                    },
                    onStopSandbox = viewModel::stopDaytonaSandbox,
                    onClearTerminal = viewModel::clearTerminal,
                    onFixWithAi = { errMsg, ctxTitle -> viewModel.fixErrorWithAi(errMsg, ctxTitle, wsConvId) },
                    onAskAiAboutFile = viewModel::askAiAboutWorkspaceFile,
                    onSyncToDaytona = viewModel::syncFilesToDaytona,
                    onPullFromDaytona = viewModel::pullFilesFromDaytona,
                    onFetchDevLogs = viewModel::fetchDaytonaDevLogs,
                    onInspectVm = { viewModel.inspectDaytonaVm(silent = false, targetConversationId = wsConvId) },
                    onOpenDaytonaSettings = {
                        viewModel.setWorkspaceSheetOpen(false, wsSheetKey)
                        viewModel.openDialog(StudioDialog.Settings(0))
                    },
                    onScaffoldConfigs = viewModel::scaffoldWorkspaceConfigs,
                    onListSandboxes = viewModel::listDaytonaSandboxes,
                    onAttachSandbox = viewModel::attachDaytonaSandbox,
                    onStartSandbox = viewModel::startDaytonaSandboxById,
                    onDeleteSandbox = viewModel::deleteDaytonaSandbox,
                    onReadVmEnv = viewModel::readDaytonaEnv,
                    onSaveVmEnv = viewModel::saveDaytonaEnv,
                    onDeployProductionHost = viewModel::deployProductionHost,
                    onRestartHostingService = viewModel::restartHostingService,
                    onStopHostingService = viewModel::stopHostingService,
                    onStartQuickTunnel = viewModel::startQuickTunnel,
                    onStopQuickTunnel = viewModel::stopQuickTunnel,
                    onCheckHostingHealth = viewModel::checkHostingHealth,
                    onUpdateAutoStop = viewModel::updateSandboxAutoStop,
                    onUpdateAutoArchive = viewModel::updateSandboxAutoArchive,
                    onUpdateAutoDelete = viewModel::updateSandboxAutoDelete,
                    onUpdateSandboxPublic = viewModel::updateSandboxPublic,
                    onStartActiveSandbox = viewModel::startActiveSandbox,
                    onRestartSandbox = viewModel::restartActiveSandbox,
                    onArchiveSandbox = viewModel::archiveActiveSandbox,
                    onDetachSandbox = viewModel::detachDaytonaSandbox,
                    onArchiveSandboxById = viewModel::archiveDaytonaSandboxById,
                    onStopIdleSandboxes = viewModel::stopIdleDaytonaSandboxes,
                    onGenerateSignedUrl = { port -> viewModel.generateSignedPreviewUrl(port) },
                    onResolvePortUrl = viewModel::resolveDaytonaPortUrl,
                    onCreateCustomSandbox = viewModel::createCustomDaytonaSandbox,
                    onSelectWorkspacePort = viewModel::selectWorkspacePort,
                    onListSandboxesResult = viewModel::listDaytonaSandboxesResult,
                    onStopSandboxById = viewModel::stopDaytonaSandboxById,
                    cloudflareTunnelToken = settings.cloudflareTunnelToken,
                    cloudflareTunnelUrl = settings.cloudflareTunnelUrl,
                    cloudflareTunnelFallback = settings.cloudflareTunnelFallback,
                    onUpdateTunnelConfig = viewModel::updateCloudflareTunnelConfig,
                    onAttachVisualTarget = { target -> viewModel.attachVisualTarget(target, wsSheetKey) },
                    onShowToast = viewModel::showToast,
                )
            }
        }

        // Fullscreen Background Run Inspector Sheet
        activeRunInspectorMessageId?.let { inspectorMsgId ->
            val inspectorKey = activeSessionKey
            val inspectorConvId = activeConversationId
            val targetMessage = activeConversation?.messages?.find { it.id == inspectorMsgId }
            val liveStream = streamState.takeIf {
                it.conversationId == inspectorConvId &&
                    it.messageId == inspectorMsgId &&
                    it.isStreaming
            }
            if (targetMessage == null && liveStream == null) {
                LaunchedEffect(inspectorKey, inspectorMsgId) {
                    viewModel.closeRunInspector(inspectorKey)
                }
            } else {
                val liveContent = liveStream?.content ?: targetMessage?.content.orEmpty()
                val liveThought = liveStream?.thought ?: targetMessage?.thought.orEmpty()
                val liveStatusText = liveStream?.statusText ?: targetMessage?.statusText.orEmpty()
                val liveToolEvents = liveStream?.toolEvents ?: targetMessage?.toolEvents.orEmpty()
                val liveAttemptLogs = liveStream?.attemptLogs ?: targetMessage?.attemptLogs.orEmpty()
                val liveAttempt = liveStream?.currentAttempt
                    ?: (liveAttemptLogs.maxOfOrNull { it.attempt } ?: 1)
                val liveRound = liveStream?.currentRound
                    ?: ((liveAttemptLogs.lastOrNull()?.round ?: 0) + 1)
                val liveDraft = liveStream?.liveRoundDraft.orEmpty()
                val liveStartedAt = liveStream?.startedAtMs ?: 0L
                val isLiveStreaming = liveStream != null || (targetMessage?.isStreaming == true)
                val activeWs = liveStream?.workspace ?: activeConversation?.workspace
                val hasWsFiles = activeWs?.files?.isNotEmpty() == true
                val modelLabel = targetMessage?.model?.takeIf { it.isNotBlank() } ?: effectiveModelId
                val resolvedDurationMs = targetMessage?.backgroundDurationMs ?: targetMessage?.metrics?.durationMs

                key(inspectorKey, inspectorMsgId) {
                    AgentRunInspectorSheet(
                        messageId = inspectorMsgId,
                        modelLabel = modelLabel,
                        isStreaming = isLiveStreaming,
                        isStopped = targetMessage?.stopped == true,
                        errorMessage = targetMessage?.error,
                        statusText = liveStatusText,
                        currentAttempt = liveAttempt,
                        currentRound = liveRound,
                        liveRoundDraft = liveDraft,
                        attemptLogs = liveAttemptLogs,
                        toolEvents = liveToolEvents,
                        thought = liveThought,
                        hasFinalContent = liveContent.isNotBlank(),
                        hasWorkspaceFiles = hasWsFiles,
                        startedAtMs = liveStartedAt,
                        durationMs = resolvedDurationMs,
                        onClose = { viewModel.closeRunInspector(inspectorKey) },
                        onStop = { viewModel.stopStreaming(inspectorConvId) },
                        onContinue = { viewModel.continueFromMessage(inspectorMsgId, inspectorConvId) },
                        onOpenWorkspace = {
                            viewModel.closeRunInspector(inspectorKey)
                            viewModel.setWorkspaceSheetOpen(true, inspectorKey)
                        },
                        onOpenArtifact = { art ->
                            viewModel.closeRunInspector(inspectorKey)
                            viewModel.openArtifact(art, inspectorKey)
                        },
                        onSendSteering = { directive ->
                            viewModel.steerActiveRun(directive, inspectorConvId)
                        },
                    )
                }
            }
        }

        // Active Dialogs
        when (val dlg = activeDialog) {
            StudioDialog.ModelSelector -> ModelSelectorDialog(
                activeModelId = effectiveModelId,
                customSavedModels = settings.customSavedModels,
                onSelectModel = viewModel::selectModel,
                onRemoveCustomModel = viewModel::removeCustomModel,
                onDismiss = { viewModel.openDialog(null) },
            )

            is StudioDialog.Settings -> SettingsDialog(
                initialTab = dlg.initialTab,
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

            is StudioDialog.ImagePreview -> ImagePreviewDialog(
                dataBase64 = dlg.dataBase64,
                title = dlg.title,
                filePath = dlg.filePath,
                galleryItems = dlg.galleryItems,
                initialIndex = dlg.initialIndex,
                canSaveToWorkspace = dlg.canSaveToWorkspace,
                fallbackAttachment = dlg.attachment,
                onSaveAttachmentToWorkspace = activeConversation?.id?.let { convId ->
                    { att -> viewModel.saveImageAttachmentToWorkspaceAssets(att, convId) }
                },
                onDismiss = { viewModel.openDialog(null) },
            )

            is StudioDialog.PdfPreview -> PdfPreviewDialog(
                dataBase64 = dlg.dataBase64,
                title = dlg.title,
                filePath = dlg.filePath,
                onDismiss = { viewModel.openDialog(null) },
            )

            is StudioDialog.MediaPreview -> MediaPreviewDialog(
                dataBase64 = dlg.dataBase64,
                mimeType = dlg.mimeType,
                title = dlg.title,
                filePath = dlg.filePath,
                isVideo = dlg.isVideo,
                onDismiss = { viewModel.openDialog(null) },
            )

            null -> Unit
        }
        }

        StudioPremiumLaunchSplash(
            visible = showLaunchSplash,
            onSkip = { showLaunchSplash = false },
        )
    }
}
