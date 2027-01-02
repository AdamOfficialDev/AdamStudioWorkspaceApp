package com.adamstudio.workspace.ui.screen

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.components.ChatComposer
import com.adamstudio.workspace.ui.components.ChatMessageList
import com.adamstudio.workspace.ui.components.SidebarContent
import com.adamstudio.workspace.ui.components.StudioHeader
import com.adamstudio.workspace.ui.components.StudioPremiumLaunchSplash
import com.adamstudio.workspace.ui.components.WelcomeScreen
import com.adamstudio.workspace.ui.dialogs.McpApprovalDialog
import com.adamstudio.workspace.ui.dialogs.StudioDialogHost
import com.adamstudio.workspace.ui.sheets.ActiveLiveMiniBanner
import com.adamstudio.workspace.ui.sheets.AgentRunInspectorSheet
import com.adamstudio.workspace.ui.sheets.ArtifactPanelSheet
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.sheets.WorkspacePanelSheet
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets

@Composable
internal fun AdamStudioRootScreen(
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
    val mcpConnectors by viewModel.mcpConnectors.collectAsStateWithLifecycle()
    val mcpTestingConnectorId by viewModel.mcpTestingConnectorId.collectAsStateWithLifecycle()
    val mcpPendingApproval by viewModel.mcpPendingApproval.collectAsStateWithLifecycle()
    val liveSessionState by viewModel.liveSessionState.collectAsStateWithLifecycle()
    val liveSessionSheetOpen by viewModel.liveSessionSheetOpen.collectAsStateWithLifecycle()
    val isLiveActiveOrConnecting = liveSessionState.connectionState == LiveConnectionState.LIVE ||
        liveSessionState.connectionState == LiveConnectionState.CONNECTING ||
        liveSessionState.connectionState == LiveConnectionState.RECONNECTING
    val activeMcpCount = remember(mcpConnectors) { mcpConnectors.count { it.enabled } }
    val jumpToMessageId by viewModel.jumpToMessageId.collectAsStateWithLifecycle()
    val highlightedMessageId by viewModel.highlightedMessageId.collectAsStateWithLifecycle()

    var pendingLiveActionAfterMic by remember { mutableStateOf<String?>(null) }
    var overlayPermissionGranted by remember {
        mutableStateOf(runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false))
    }
    var showOverlayPermissionDialog by remember { mutableStateOf(false) }
    var showAccessibilityDisclosureDialog by remember { mutableStateOf(false) }
    var continueScreenShareAfterOverlay by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayPermissionGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
                viewModel.refreshLiveAccessibilityStatus()
                viewModel.refreshLiveCapabilitiesStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(liveSessionSheetOpen) {
        if (liveSessionSheetOpen) {
            overlayPermissionGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
            viewModel.refreshLiveAccessibilityStatus()
            viewModel.refreshLiveCapabilitiesStatus()
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        viewModel.onLiveMediaProjectionResult(result.resultCode, result.data, micAvailable = hasMic)
    }

    val launchScreenShareConsent: () -> Unit = {
        val mgr = context.getSystemService(MediaProjectionManager::class.java)
        if (mgr == null) {
            viewModel.showToast("MediaProjection tidak tersedia pada perangkat ini.")
        } else {
            runCatching {
                mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
            }.onFailure { err ->
                viewModel.showToast(err.message ?: "Gagal membuka dialog berbagi layar")
            }
        }
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        overlayPermissionGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val shouldContinue = continueScreenShareAfterOverlay
        continueScreenShareAfterOverlay = false
        if (shouldContinue) {
            if (!overlayPermissionGranted) {
                viewModel.showToast("Overlay belum diizinkan — berbagi layar tetap berjalan lewat notifikasi.")
            }
            launchScreenShareConsent()
        } else if (overlayPermissionGranted) {
            viewModel.showToast("Overlay melayang aktif!")
        }
    }

    val startScreenShareWithOverlayCheck: () -> Unit = {
        val canDraw = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        overlayPermissionGranted = canDraw
        if (settings.liveAutoOverlay && !canDraw) {
            continueScreenShareAfterOverlay = true
            showOverlayPermissionDialog = true
        } else {
            launchScreenShareConsent()
        }
    }

    val liveMicPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingLiveActionAfterMic
        pendingLiveActionAfterMic = null
        if (!granted) {
            if (settings.liveTransportMode == com.adamstudio.workspace.data.model.LiveTransportMode.WEBSOCKET) {
                viewModel.showToast("Izin mikrofon ditolak — melanjutkan dalam mode teks & layar (WebSocket).")
                if (action == "screen") {
                    startScreenShareWithOverlayCheck()
                } else {
                    viewModel.startLiveSession(micAvailable = false)
                }
            } else {
                viewModel.showToast("Izin mikrofon diperlukan untuk mode WebRTC. Beralih ke WebSocket untuk mode tanpa mic.")
            }
            return@rememberLauncherForActivityResult
        }
        if (action == "screen") {
            startScreenShareWithOverlayCheck()
        } else {
            viewModel.startLiveSession(micAvailable = true)
        }
    }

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

    val startLiveWithPermissions: (Boolean) -> Unit = { withScreenShare ->
        requestNotificationPermissionIfNeeded()
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            if (withScreenShare) startScreenShareWithOverlayCheck() else viewModel.startLiveSession()
        } else {
            pendingLiveActionAfterMic = if (withScreenShare) "screen" else "voice"
            liveMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val jarvisRuntimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshLiveCapabilitiesStatus()
        if (granted) {
            viewModel.showToast("Izin indera J.A.R.V.I.S. aktif!")
        } else {
            viewModel.showToast("Izin ditolak — kamu bisa aktifkan kapan saja di Info Aplikasi.")
        }
    }

    val jarvisLocationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        viewModel.refreshLiveCapabilitiesStatus()
        val granted = result.values.any { it }
        if (granted) {
            viewModel.showToast("Izin lokasi GPS J.A.R.V.I.S. aktif!")
        } else {
            viewModel.showToast("Izin lokasi ditolak.")
        }
    }

    val jarvisSpecialSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshLiveCapabilitiesStatus()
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
    val activeKeyCount = remember(settings.apiKey) { StudioFormatUtils.countApiKeys(settings.apiKey) }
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
                        StreamScopedStudioHeader(
                            viewModel = viewModel,
                            zenMode = zenMode,
                            showDrawerButton = !showPermanentSidebar,
                            activeConversation = activeConversation,
                            currentModelInfo = currentModelInfo,
                            thinkingLevel = settings.thinkingLevel,
                            contextTelemetry = contextTelemetry,
                            artifactsCount = allArtifacts.size,
                            keyPoolSummary = keyPoolSummary,
                            activeKeyCount = activeKeyCount,
                            skin = settings.skin,
                            demoMode = settings.demoMode,
                            activeConnectorsCount = activeMcpCount,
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

                        if (isLiveActiveOrConnecting && !liveSessionSheetOpen) {
                            ActiveLiveMiniBanner(
                                state = liveSessionState,
                                onOpenSheet = viewModel::openLiveSessionSheet,
                                onStop = viewModel::stopLiveSession,
                            )
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            val conv = activeConversation
                            if (conv == null || conv.messages.isEmpty()) {
                                val thinkingCaps = ModelCatalog.getModelThinkingCapabilities(effectiveModelId)
                                val welcomeSessionKey = activeSessionKey
                                val welcomeConvId = conv?.id
                                WelcomeScreen(
                                    currentModelInfo = currentModelInfo,
                                    thinkingEnabled = thinkingCaps.supported && settings.includeThoughts && settings.thinkingLevel != ThinkingLevel.OFF,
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
                                StreamScopedChatMessageList(
                                    viewModel = viewModel,
                                    messages = conv.messages,
                                    convWorkspace = conv.workspace,
                                    playingTtsMessageId = playingTtsId,
                                    conversationId = convId,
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
                                isStreaming = composerConvId != null && activeStreamingConvIds.contains(composerConvId),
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
                                liveSessionActive = isLiveActiveOrConnecting,
                                onOpenLiveSession = viewModel::openLiveSessionSheet,
                            )
                        }
                    }
                }
            }

            if (showPermanentSidebar) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.width(296.dp).fillMaxHeight()) {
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
                    gesturesEnabled = !zenMode && activeArtifact == null && !workspaceSheetOpen && activeRunInspectorMessageId == null && !liveSessionSheetOpen,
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
                val fallbackWs = activeConversation?.workspace ?: WorkspaceEngine.createEmptyWorkspace()
                StreamScopedWorkspaceResolver(
                    viewModel = viewModel,
                    wsConvId = wsConvId,
                    fallbackWorkspace = fallbackWs,
                ) { activeWs ->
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
                        onOpenGitHubPush = { viewModel.openDialog(StudioDialog.GitHubPush) },
                        onCommitLocalSnapshot = viewModel::commitLocalWorkspaceSnapshot,
                        onLoadLocalGitHistory = viewModel::loadLocalGitHistory,
                        onLoadLocalGitCommitDiff = viewModel::loadLocalGitCommitDiff,
                        onRestoreLocalGitCommit = viewModel::restoreLocalGitCommit,
                        onRunCommand = viewModel::runDaytonaCommand,
                        onDeployPreview = { port -> viewModel.deployDaytonaPreview(port) },
                        onDeployPreviewMode = { port, preferBundle -> viewModel.deployDaytonaPreview(port, preferBundle) },
                        onRenderRemotionMp4 = { viewModel.renderRemotionVideo() },
                        onRenderRemotionWithOptions = { compId, codec, renderType, scale, muted, frameRange, propsJson ->
                            viewModel.renderRemotionVideo(compId, codec, renderType, scale, muted, frameRange, propsJson)
                        },
                        onQuickGenerateRemotionAudio = { kind, style, voiceText, voiceName, durationSec, deliveryStyle ->
                            viewModel.generateQuickRemotionAudio(kind, style, voiceText, voiceName, durationSec, deliveryStyle)
                        },
                        onOpenRenderedMedia = { render ->
                            val localPath = render.localFilePath?.takeIf { File(it).exists() }
                            when {
                                localPath != null && render.renderType == "still" -> viewModel.openDialog(
                                    StudioDialog.ImagePreview("", render.mimeType, "${render.fileName} (${render.compositionId})", localPath, canSaveToWorkspace = false, attachment = null)
                                )
                                localPath != null -> viewModel.openDialog(
                                    StudioDialog.MediaPreview("", render.mimeType, "${render.fileName} (${render.compositionId})", localPath, isVideo = true)
                                )
                                !render.previewDownloadUrl.isNullOrBlank() -> runCatching {
                                    uriHandler.openUri(render.previewDownloadUrl)
                                }.onFailure { viewModel.showToast("Tidak dapat membuka tautan unduhan") }
                                else -> viewModel.showToast("File render lokal belum tersedia — silakan render ulang di VM")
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
            }

            // Fullscreen Background Run Inspector Sheet
            activeRunInspectorMessageId?.let { inspectorMsgId ->
                val inspectorKey = activeSessionKey
                val inspectorConvId = activeConversationId
                val targetMessage = activeConversation?.messages?.find { it.id == inspectorMsgId }
                StreamScopedRunInspectorResolver(
                    viewModel = viewModel,
                    inspectorConvId = inspectorConvId,
                    inspectorMsgId = inspectorMsgId,
                ) { liveStream ->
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
                    val liveAttempt = liveStream?.currentAttempt ?: (liveAttemptLogs.maxOfOrNull { it.attempt } ?: 1)
                    val liveRound = liveStream?.currentRound ?: ((liveAttemptLogs.lastOrNull()?.round ?: 0) + 1)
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
                            onSendSteering = { directive -> viewModel.steerActiveRun(directive, inspectorConvId) },
                        )
                    }
                }
                }
            }

            StreamScopedDialogHost(
                activeDialog = activeDialog,
                viewModel = viewModel,
                settings = settings,
                conversations = conversations,
                activeConversation = activeConversation,
                activeConversationId = activeConversationId,
                effectiveModelId = effectiveModelId,
                effectiveBuilderMode = effectiveBuilderMode,
                keyPoolSummary = keyPoolSummary,
                contextTelemetry = contextTelemetry,
                contextCompacting = contextCompacting,
                contextCompactProgress = contextCompactProgress,
                scope = scope,
                mcpConnectors = mcpConnectors,
                mcpTestingConnectorId = mcpTestingConnectorId,
                onExportBytes = onExportBytes,
                onPickTextFileForImport = onPickTextFileForImport,
                onPickBackupJsonForRestore = onPickBackupJsonForRestore,
            )

            mcpPendingApproval?.let { approval ->
                McpApprovalDialog(
                    approval = approval,
                    onDecision = viewModel::resolveMcpApproval,
                )
            }

            if (liveSessionSheetOpen) {
                val liveTrackerSnapshot by viewModel.universalTrackerSnapshot.collectAsStateWithLifecycle()
                LiveSessionSheet(
                    state = liveSessionState,
                    hasApiKey = activeKeyCount > 0,
                    onMinimize = viewModel::closeLiveSessionSheet,
                    onStartLive = { startLiveWithPermissions(false) },
                    onStopLive = viewModel::stopLiveSession,
                    onRequestScreenShare = { startLiveWithPermissions(true) },
                    onStopScreenShare = viewModel::stopLiveScreenSharingOnly,
                    onToggleMute = viewModel::toggleLiveMicMute,
                    onSendText = viewModel::sendLiveText,
                    onSelectModel = viewModel::selectLiveModel,
                    onSelectTransportMode = viewModel::selectLiveTransportMode,
                    onSelectVoice = viewModel::selectLiveVoice,
                    onSelectVoiceEffect = viewModel::selectLiveVoiceEffect,
                    onSelectPersonaStyle = viewModel::selectLivePersonaStyle,
                    onSelectInteractionMode = viewModel::selectLiveInteractionMode,
                    onClearTranscripts = viewModel::clearLiveTranscripts,
                    onOpenSettings = {
                        viewModel.closeLiveSessionSheet()
                        viewModel.openDialog(StudioDialog.Settings(0))
                    },
                    trackerUnreadIssueCount = liveTrackerSnapshot.summary.unreadIssueCount,
                    onOpenUniversalTracker = {
                        viewModel.openDialog(StudioDialog.UniversalTracker)
                    },
                    autoOverlayEnabled = settings.liveAutoOverlay,
                    hasOverlayPermission = overlayPermissionGranted,
                    onToggleAutoOverlay = viewModel::setLiveAutoOverlay,
                    onRequestOverlayPermission = {
                        continueScreenShareAfterOverlay = false
                        runCatching {
                            overlayPermissionLauncher.launch(LiveOverlayController.buildOverlayPermissionIntent(context))
                        }.onFailure {
                            viewModel.showToast("Tidak dapat membuka pengaturan overlay perangkat.")
                        }
                    },
                    onEnterOverlayHomeMode = {
                        val canDraw = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
                        overlayPermissionGranted = canDraw
                        if (!canDraw) {
                            continueScreenShareAfterOverlay = false
                            showOverlayPermissionDialog = true
                        } else {
                            viewModel.enterLiveOverlayHomeMode()
                        }
                    },
                    onToggleDeviceControl = viewModel::setLiveDeviceControlEnabled,
                    onToggleCursorEnabled = viewModel::setLiveCursorEnabled,
                    onToggleDebugCrosshairEnabled = viewModel::setLiveDebugCrosshairEnabled,
                    onRecalibrateCursor = viewModel::recalibrateLiveCursor,
                    onClearCoordinateLog = viewModel::clearLiveCoordinateLog,
                    onRequestAccessibilityPermission = {
                        showAccessibilityDisclosureDialog = true
                    },
                    onSelectFps = viewModel::selectLiveFps,
                    onSelectJpegQuality = viewModel::selectLiveJpegQuality,
                    onSelectMaxEdgePx = viewModel::selectLiveMaxFrameEdgePx,
                    onUpdateSystemInstruction = viewModel::updateLiveSystemInstruction,
                    onSelectWebRtcAudioMode = viewModel::selectLiveWebRtcAudioMode,
                    onToggleWebRtcAntiClip = viewModel::setLiveWebRtcAntiClipEnabled,
                    onSwitchToWebSocket = viewModel::switchLiveToWebSocketAndReconnect,
                    onApprovePendingAction = viewModel::approveLivePendingAction,
                    onDenyPendingAction = viewModel::denyLivePendingAction,
                    onToggleMemoryEnabled = viewModel::setLiveMemoryEnabled,
                    onClearJarvisMemories = viewModel::clearJarvisMemories,
                    onToggleNotificationAccessEnabled = viewModel::setLiveNotificationAccessEnabled,
                    onToggleProactiveNotifAlerts = viewModel::setLiveProactiveNotifAlerts,
                    onToggleConfirmSensitiveActions = viewModel::setLiveConfirmSensitiveActions,
                    onToggleWorkspaceBridgeEnabled = viewModel::setLiveWorkspaceBridgeEnabled,
                    onToggleCameraLookEnabled = viewModel::setLiveCameraLookEnabled,
                    onTogglePersonalSensesEnabled = viewModel::setLivePersonalSensesEnabled,
                    onRequestNotificationAccessPermission = {
                        val rebindSent = com.adamstudio.workspace.service.LiveNotificationBridge
                            .requestRebindIfEnabled(context, force = true)
                        viewModel.refreshLiveCapabilitiesStatus()
                        if (rebindSent) {
                            viewModel.showToast("Mencoba menyambung ulang Akses Notifikasi. Jika belum aktif, matikan lalu nyalakan lagi di Pengaturan.")
                        }
                        runCatching {
                            jarvisSpecialSettingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }.onFailure {
                            viewModel.showToast("Tidak dapat membuka pengaturan Akses Notifikasi perangkat.")
                        }
                    },
                    onRequestDndPolicyPermission = {
                        runCatching {
                            jarvisSpecialSettingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }.onFailure {
                            viewModel.showToast("Tidak dapat membuka pengaturan Jangan Ganggu perangkat.")
                        }
                    },
                    onRequestWriteSettingsPermission = {
                        runCatching {
                            jarvisSpecialSettingsLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
                            )
                        }.onFailure {
                            runCatching {
                                jarvisSpecialSettingsLauncher.launch(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                                )
                            }.onFailure {
                                viewModel.showToast("Tidak dapat membuka pengaturan Ubah Pengaturan Sistem.")
                            }
                        }
                    },
                    onRequestCameraPermission = {
                        jarvisRuntimePermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onRequestContactsPermission = {
                        jarvisRuntimePermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    },
                    onRequestCalendarPermission = {
                        jarvisRuntimePermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                    },
                    onRequestLocationPermission = {
                        jarvisLocationPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onUpdateUiSubAgentModel = viewModel::updateLiveUiSubAgentModel,
                    onSelectUiSubAgentThinkingLevel = viewModel::selectLiveUiSubAgentThinkingLevel,
                    onSelectDuplexThinkingLevel = viewModel::selectLiveDuplexThinkingLevel,
                )
            }

            if (showAccessibilityDisclosureDialog) {
                AlertDialog(
                    onDismissRequest = { showAccessibilityDisclosureDialog = false },
                    title = {
                        Text(
                            if (liveSessionState.isAccessibilitySettingOnButUnbound) {
                                "Hubungkan Ulang Aksesibilitas"
                            } else {
                                stringResource(R.string.live_accessibility_dialog_title)
                            },
                        )
                    },
                    text = {
                        Text(
                            if (liveSessionState.isAccessibilitySettingOnButUnbound) {
                                "Toggle 'Adam Studio · Kontrol Live' terlihat masih aktif di Pengaturan, tetapi koneksi layanannya diputus oleh sistem Android (sering terjadi di HyperOS/MIUI, penghemat baterai, atau setelah update aplikasi).\n\nSolusi:\n1. Buka Pengaturan Aksesibilitas.\n2. Matikan lalu nyalakan ulang 'Adam Studio · Kontrol Live'.\n3. Atur baterai Adam Studio ke 'Tidak ada pembatasan' & aktifkan Autostart bila tersedia."
                            } else {
                                stringResource(R.string.live_accessibility_dialog_desc)
                            },
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showAccessibilityDisclosureDialog = false
                                runCatching {
                                    context.startActivity(LiveDeviceControlBridge.buildAccessibilitySettingsIntent())
                                }.onFailure {
                                    viewModel.showToast("Tidak dapat membuka Pengaturan Aksesibilitas.")
                                }
                            },
                        ) {
                            Text("Buka Pengaturan")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showAccessibilityDisclosureDialog = false }) {
                            Text("Batal")
                        }
                    },
                )
            }

            if (showOverlayPermissionDialog) {
                AlertDialog(
                    onDismissRequest = {
                        showOverlayPermissionDialog = false
                        continueScreenShareAfterOverlay = false
                    },
                    title = { Text(stringResource(R.string.live_overlay_permission_title)) },
                    text = { Text(stringResource(R.string.live_overlay_permission_desc)) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showOverlayPermissionDialog = false
                                runCatching {
                                    overlayPermissionLauncher.launch(LiveOverlayController.buildOverlayPermissionIntent(context))
                                }.onFailure {
                                    val cont = continueScreenShareAfterOverlay
                                    continueScreenShareAfterOverlay = false
                                    if (cont) launchScreenShareConsent()
                                }
                            },
                        ) {
                            Text("Izinkan Overlay")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                showOverlayPermissionDialog = false
                                val cont = continueScreenShareAfterOverlay
                                continueScreenShareAfterOverlay = false
                                if (cont) launchScreenShareConsent()
                            },
                        ) {
                            Text(if (continueScreenShareAfterOverlay) "Lanjut Tanpa Overlay" else "Batal")
                        }
                    },
                )
            }
        }

        StudioPremiumLaunchSplash(
            visible = showLaunchSplash,
            onSkip = { showLaunchSplash = false },
        )
    }
}

@Composable
private fun StreamScopedStudioHeader(
    viewModel: StudioViewModel,
    zenMode: Boolean,
    showDrawerButton: Boolean,
    activeConversation: com.adamstudio.workspace.data.model.Conversation?,
    currentModelInfo: ModelInfo,
    thinkingLevel: ThinkingLevel,
    contextTelemetry: ContextTelemetry,
    artifactsCount: Int,
    keyPoolSummary: com.adamstudio.workspace.data.model.KeyPoolStatusSummary?,
    activeKeyCount: Int,
    skin: ThemeSkin,
    demoMode: Boolean,
    activeConnectorsCount: Int,
    onOpenDrawer: () -> Unit,
    onToggleZenMode: () -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onTogglePinConversation: (String) -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit,
    onStopStream: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenLatestArtifact: () -> Unit,
    onCycleSkin: () -> Unit,
    onNewChat: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
) {
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val scopedStreamState = if (activeConversation?.id != null && streamState.conversationId == activeConversation.id) {
        streamState
    } else {
        ActiveStreamState()
    }
    StudioHeader(
        zenMode = zenMode,
        showDrawerButton = showDrawerButton,
        activeConversation = activeConversation,
        currentModelInfo = currentModelInfo,
        thinkingLevel = thinkingLevel,
        streamState = scopedStreamState,
        contextTelemetry = contextTelemetry,
        artifactsCount = artifactsCount,
        keyPoolSummary = keyPoolSummary,
        activeKeyCount = activeKeyCount,
        skin = skin,
        demoMode = demoMode,
        activeConnectorsCount = activeConnectorsCount,
        onOpenDrawer = onOpenDrawer,
        onToggleZenMode = onToggleZenMode,
        onRenameConversation = onRenameConversation,
        onTogglePinConversation = onTogglePinConversation,
        onExportMarkdown = onExportMarkdown,
        onExportJson = onExportJson,
        onStopStream = onStopStream,
        onOpenWorkspace = onOpenWorkspace,
        onOpenLatestArtifact = onOpenLatestArtifact,
        onCycleSkin = onCycleSkin,
        onNewChat = onNewChat,
        onOpenDialog = onOpenDialog,
    )
}

@Composable
private fun StreamScopedChatMessageList(
    viewModel: StudioViewModel,
    messages: List<com.adamstudio.workspace.data.model.ChatMessage>,
    convWorkspace: com.adamstudio.workspace.data.model.VirtualWorkspace?,
    playingTtsMessageId: String?,
    conversationId: String,
    jumpToMessageId: String?,
    highlightedMessageId: String?,
    onJumpHandled: () -> Unit,
    onClearHighlight: () -> Unit,
    onSaveImageToWorkspace: (com.adamstudio.workspace.data.model.Attachment) -> Unit,
    onOpenArtifact: (com.adamstudio.workspace.data.model.ArtifactItem) -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenRunInspector: (String) -> Unit,
    onSubmitClarification: (String, String) -> Unit,
    onContinueMessage: (String) -> Unit,
    onEditUserMessage: (String, String) -> Unit,
    onRegenerateAssistant: (String) -> Unit,
    onQuoteText: (String, Boolean) -> Unit,
    onToggleStar: (String) -> Unit,
    onToggleSpeak: (String, String) -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
) {
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val scopedStreamState = if (streamState.conversationId == conversationId) {
        streamState
    } else {
        ActiveStreamState()
    }
    val activeWs = scopedStreamState.workspace?.takeIf { scopedStreamState.conversationId == conversationId }
        ?: convWorkspace
    val activeWsFiles = activeWs?.files?.isNotEmpty() == true
    ChatMessageList(
        messages = messages,
        streamState = scopedStreamState,
        playingTtsMessageId = playingTtsMessageId,
        hasWorkspaceFiles = activeWsFiles,
        conversationId = conversationId,
        workspacePlan = activeWs?.plan,
        jumpToMessageId = jumpToMessageId,
        highlightedMessageId = highlightedMessageId,
        onJumpHandled = onJumpHandled,
        onClearHighlight = onClearHighlight,
        onSaveImageToWorkspace = onSaveImageToWorkspace,
        onOpenArtifact = onOpenArtifact,
        onOpenWorkspace = onOpenWorkspace,
        onOpenRunInspector = onOpenRunInspector,
        onSubmitClarification = onSubmitClarification,
        onContinueMessage = onContinueMessage,
        onEditUserMessage = onEditUserMessage,
        onRegenerateAssistant = onRegenerateAssistant,
        onQuoteText = onQuoteText,
        onToggleStar = onToggleStar,
        onToggleSpeak = onToggleSpeak,
        onOpenDialog = onOpenDialog,
    )
}

@Composable
private fun StreamScopedWorkspaceResolver(
    viewModel: StudioViewModel,
    wsConvId: String?,
    fallbackWorkspace: com.adamstudio.workspace.data.model.VirtualWorkspace,
    content: @Composable (com.adamstudio.workspace.data.model.VirtualWorkspace) -> Unit,
) {
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val activeWs = streamState.workspace?.takeIf { streamState.conversationId == wsConvId } ?: fallbackWorkspace
    content(activeWs)
}

@Composable
private fun StreamScopedRunInspectorResolver(
    viewModel: StudioViewModel,
    inspectorConvId: String?,
    inspectorMsgId: String,
    content: @Composable (ActiveStreamState?) -> Unit,
) {
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val liveStream = streamState.takeIf { it.conversationId == inspectorConvId && it.messageId == inspectorMsgId && it.isStreaming }
    content(liveStream)
}

@Composable
private fun StreamScopedDialogHost(
    activeDialog: StudioDialog?,
    viewModel: StudioViewModel,
    settings: com.adamstudio.workspace.data.model.AppSettings,
    conversations: List<com.adamstudio.workspace.data.model.Conversation>,
    activeConversation: com.adamstudio.workspace.data.model.Conversation?,
    activeConversationId: String?,
    effectiveModelId: String,
    effectiveBuilderMode: com.adamstudio.workspace.data.model.BuilderMode,
    keyPoolSummary: com.adamstudio.workspace.data.model.KeyPoolStatusSummary?,
    contextTelemetry: ContextTelemetry,
    contextCompacting: Boolean,
    contextCompactProgress: String,
    scope: kotlinx.coroutines.CoroutineScope,
    mcpConnectors: List<com.adamstudio.workspace.data.model.McpConnectorConfig>,
    mcpTestingConnectorId: String?,
    onExportBytes: (String, ByteArray) -> Unit,
    onPickTextFileForImport: ((String) -> Unit) -> Unit,
    onPickBackupJsonForRestore: () -> Unit,
) {
    if (activeDialog == null) return
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val trackerSnapshot by viewModel.universalTrackerSnapshot.collectAsStateWithLifecycle()
    StudioDialogHost(
        activeDialog = activeDialog,
        viewModel = viewModel,
        settings = settings,
        conversations = conversations,
        activeConversation = activeConversation,
        activeConversationId = activeConversationId,
        streamState = streamState,
        effectiveModelId = effectiveModelId,
        effectiveBuilderMode = effectiveBuilderMode,
        keyPoolSummary = keyPoolSummary,
        contextTelemetry = contextTelemetry,
        contextCompacting = contextCompacting,
        contextCompactProgress = contextCompactProgress,
        scope = scope,
        mcpConnectors = mcpConnectors,
        mcpTestingConnectorId = mcpTestingConnectorId,
        onExportBytes = onExportBytes,
        onPickTextFileForImport = onPickTextFileForImport,
        onPickBackupJsonForRestore = onPickBackupJsonForRestore,
        universalTrackerSnapshot = trackerSnapshot,
    )
}
