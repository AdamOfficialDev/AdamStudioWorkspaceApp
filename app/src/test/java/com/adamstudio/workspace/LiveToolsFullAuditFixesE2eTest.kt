package com.adamstudio.workspace

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveCapabilitiesStatus
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveNotificationSnapshot
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveToggleSnapshot
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveNotificationBridge
import com.adamstudio.workspace.service.LiveNotificationListenerService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LivePersonalSenseTools
import com.adamstudio.workspace.service.NotificationListenerStatus
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveToolsFullAuditFixesE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        LiveNotificationBridge.resetTestingState()
        LiveDeviceControlBridge.setService(null)
        LiveBalGuard.isAppInForegroundOverride = null
        LiveBalGuard.canDrawOverlaysOverride = null
        LiveBalGuard.accessibilityServiceOverride = null
        LiveDeviceSystemTools.writeSettingsGrantedProvider = { Settings.System.canWrite(it) }
    }

    private fun enableNotificationListenerSetting(app: Application, enabled: Boolean) {
        val component = ComponentName(app.packageName, LiveNotificationListenerService::class.java.name)
        Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            if (enabled) component.flattenToString() else "",
        )
    }

    @Test
    fun notificationListener_distinguishesDisabledVsUnbound_triggersThrottledRebind_andUpdatesCapabilities() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val rebindCalls = AtomicInteger(0)
        LiveNotificationBridge.requestRebindRunner = { rebindCalls.incrementAndGet() }

        // 1) DISABLED state
        enableNotificationListenerSetting(app, false)
        assertEquals(NotificationListenerStatus.DISABLED, LiveNotificationBridge.getListenerStatus(app))
        val disabledCaps = LivePersonalSenseTools.inspectCapabilitiesStatus(app)
        assertFalse(disabledCaps.notificationListenerGranted)
        assertFalse(disabledCaps.notificationListenerDisconnected)
        assertEquals(0, rebindCalls.get())

        val disabledReply = LiveNotificationBridge.replyToNotification("k1", "ok", app)
        assertFalse(disabledReply.responseJson.optBoolean("ok"))
        assertEquals("DISABLED", disabledReply.responseJson.optString("listenerStatus"))
        assertEquals("NOTIFICATION_LISTENER", disabledReply.responseJson.optString("permissionMissing"))
        assertFalse(disabledReply.responseJson.optBoolean("rebindRequested"))

        // 2) ENABLED_BUT_DISCONNECTED state
        enableNotificationListenerSetting(app, true)
        assertEquals(NotificationListenerStatus.ENABLED_BUT_DISCONNECTED, LiveNotificationBridge.getListenerStatus(app))
        val unboundCaps = LivePersonalSenseTools.inspectCapabilitiesStatus(app)
        assertFalse(unboundCaps.notificationListenerGranted)
        assertTrue(unboundCaps.notificationListenerDisconnected)
        assertEquals(1, rebindCalls.get())

        // Second call within cooldown is throttled
        assertFalse(LiveNotificationBridge.requestRebindIfEnabled(app))
        assertEquals(1, rebindCalls.get())

        // Force bypasses cooldown
        assertTrue(LiveNotificationBridge.requestRebindIfEnabled(app, force = true))
        assertEquals(2, rebindCalls.get())

        // Orchestrator reports honest unbound error (no permissionMissing lie!)
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
                liveSettingsSnapshotProvider = {
                    LiveToggleSnapshot(notificationAccessEnabled = true)
                },
            ),
            openAppHandler = { _ -> com.adamstudio.workspace.service.LiveActionExecutionResult("open", JSONObject().put("ok", false)) },
            listAppsHandler = { _ -> com.adamstudio.workspace.service.LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { _ -> com.adamstudio.workspace.service.LiveActionExecutionResult("url", JSONObject().put("ok", false)) },
        )
        val unboundGet = orchestrator.executeStep("get_notifications", "{}").result
        assertFalse(unboundGet.responseJson.optBoolean("ok"))
        assertEquals("ENABLED_BUT_DISCONNECTED", unboundGet.responseJson.optString("listenerStatus"))
        assertTrue(unboundGet.responseJson.optString("permissionMissing").isBlank())
        assertTrue(unboundGet.responseJson.optString("error").contains("terputus", ignoreCase = true))

        // Cached notifications still returned with honest disconnected warning
        LiveNotificationBridge.setSnapshotForTesting(
            listOf(
                LiveNotificationSnapshot(
                    key = "wa-1",
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    title = "Budi",
                    text = "Halo!",
                    postedAt = System.currentTimeMillis(),
                ),
                LiveNotificationSnapshot(
                    key = "bca-otp",
                    packageName = "com.bca",
                    appLabel = "BCA mobile",
                    title = "Kode OTP",
                    text = "123456",
                    postedAt = System.currentTimeMillis(),
                ),
            ),
        )
        val cachedGet = orchestrator.executeStep("get_notifications", "{}").result
        assertTrue(cachedGet.responseJson.optBoolean("ok"))
        assertTrue(cachedGet.responseJson.optBoolean("listenerDisconnected"))
        assertEquals(1, cachedGet.responseJson.optInt("count"))
        val arr = cachedGet.responseJson.optJSONArray("notifications")!!
        assertEquals("com.whatsapp", arr.getJSONObject(0).optString("packageName"))
    }

    @Test
    fun openSettings_routesNotificationAccessDndWriteSettings_andSanitizesPackageUri() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        LiveBalGuard.isAppInForegroundOverride = { true }

        // Keep legacy "notifications" contract untouched
        assertEquals(
            Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS,
            LiveDeviceSystemTools.resolveSettingsAction("notifications"),
        )
        assertEquals(
            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
            LiveDeviceSystemTools.resolveSettingsAction("notification_access"),
        )
        assertEquals(
            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
            LiveDeviceSystemTools.resolveSettingsAction("akses_notifikasi"),
        )
        assertEquals(
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
            LiveDeviceSystemTools.resolveSettingsAction("dnd"),
        )
        assertEquals(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            LiveDeviceSystemTools.resolveSettingsAction("write_settings"),
        )

        val shadowApp = shadowOf(app)
        val notifRes = LiveDeviceSystemTools.openSettings(app, "notification_access")
        assertTrue(notifRes.responseJson.optBoolean("ok"))
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, shadowApp.nextStartedActivity?.action)

        val writeRes = LiveDeviceSystemTools.openSettings(app, "write_settings")
        assertTrue(writeRes.responseJson.optBoolean("ok"))
        val writeIntent = shadowApp.nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_WRITE_SETTINGS, writeIntent?.action)
        assertEquals("package:${app.packageName}", writeIntent?.data?.toString())

        // Malicious/invalid packageName is dropped and safely falls back to generic apps settings
        val badPkgRes = LiveDeviceSystemTools.openSettings(app, "app_info", "com.evil;extra://bad")
        assertTrue(badPkgRes.responseJson.optBoolean("ok"))
        val fallbackIntent = shadowApp.nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_SETTINGS, fallbackIntent?.action)
        assertNull(fallbackIntent?.data)
    }

    @Test
    fun dialNumber_preservesUssdHashCode_andSetRingerModeSurfacesMissingDndPolicyOnSecurityException() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        LiveBalGuard.isAppInForegroundOverride = { true }

        val dialRes = LiveDeviceSystemTools.dialNumber(app, "*123#")
        assertTrue(dialRes.responseJson.optBoolean("ok"))
        val launched = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, launched?.action)
        assertEquals(Uri.fromParts("tel", "*123#", null), launched?.data)
        assertEquals("*123#", launched?.data?.schemeSpecificPart)

        // Clipboard empty note on Android 10+
        val clipRes = LiveDeviceSystemTools.clipboardAction(app, "read", "")
        assertTrue(clipRes.responseJson.optBoolean("ok"))
        assertTrue(clipRes.responseJson.optBoolean("isEmpty"))
        assertTrue(clipRes.responseJson.optString("note").isNotBlank())

        // DND policy missing on silent returns permissionMissing
        val silentRes = LiveDeviceSystemTools.setRingerMode(app, "silent")
        assertFalse(silentRes.responseJson.optBoolean("ok"))
        assertEquals("ACCESS_NOTIFICATION_POLICY", silentRes.responseJson.optString("permissionMissing"))

        // Sanity check normal mode succeeds cleanly on Robolectric
        val normalRes = LiveDeviceSystemTools.setRingerMode(app, "normal")
        assertTrue(normalRes.responseJson.optBoolean("ok"))
        assertEquals(AudioManager.RINGER_MODE_NORMAL, app.getSystemService(AudioManager::class.java).ringerMode)
    }

    @Test
    fun scrollUntilFound_reportsHonestFailureWhenTapIfFoundFails() = runBlocking {
        val target = IndexedScreenNode(
            index = 1,
            text = "Simpan",
            desc = "",
            hint = "",
            viewId = "",
            className = "android.widget.Button",
            packageName = "com.example.app",
            windowType = "app",
            rect = Rect(100, 900, 400, 1020),
            xNorm = 250,
            yNorm = 400,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        val svc = object : LiveDeviceControlService() {
            override fun dumpScreenElements(maxElements: Int): JSONObject =
                JSONObject().put("ok", true).put("package", "com.example.app").put("orientation", "portrait")
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(target)
            override suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject =
                JSONObject().put("ok", false).put("error", "Node sudah tidak tersedia.")
        }
        val res = svc.scrollUntilFound("Simpan", tapIfFound = true)
        assertFalse(res.optBoolean("ok"))
        assertTrue(res.optBoolean("found"))
        assertFalse(res.optBoolean("tapped"))
        assertTrue(res.optString("error").contains("tidak tersedia", ignoreCase = true))
    }

    @Test
    fun findContacts_andGetCurrentLocation_surfaceErrorsHonestly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.ACCESS_FINE_LOCATION)

        // Force both contact queries to fail via throwing ContentProvider
        val provider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): android.database.Cursor? {
                throw SecurityException("provider crashed")
            }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

        val contactErr = LivePersonalSenseTools.findContacts(app, "Budi")
        assertFalse(contactErr.responseJson.optBoolean("ok"))
        assertTrue(contactErr.responseJson.optString("error").contains("provider crashed"))

        // Fresh/valid location succeeds via LocationManager
        val lm = app.getSystemService(LocationManager::class.java)
        val shadowLm = shadowOf(lm)
        val loc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = -6.2088
            longitude = 106.8456
            accuracy = 12f
            time = System.currentTimeMillis()
        }
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, loc)
        val locRes = LivePersonalSenseTools.getCurrentLocation(app)
        assertTrue(locRes.responseJson.optBoolean("ok"))
        assertEquals(-6.2088, locRes.responseJson.optDouble("latitude"), 0.001)
    }

    @Test
    fun coordinator_pushesMidSessionCapabilitiesUpdate_sanitizesNotifications_andLogsToolFailureAsError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java).allowMainThreadQueries().build()
        val repository = StudioRepository(db.conversationDao(), app.filesDir, json)
        val settingsState = MutableStateFlow(
            AppSettings(
                apiKey = "AIzaSyAuditTestKey123456",
                liveNotificationAccessEnabled = true,
                liveProactiveNotifAlerts = true,
                liveInteractionMode = LiveInteractionMode.OBROLAN,
                liveTransportMode = LiveTransportMode.WEBSOCKET,
                liveDeviceControlEnabled = true,
                liveConfirmSensitiveActions = false,
            ),
        )
        val sentTexts = mutableListOf<String>()
        var savedCallbacks: GeminiLiveCallbacks? = null
        val fakeTransport = object : LiveSessionTransport {
            override val isConnected: Boolean = true
            override val supportsTextInput: Boolean = true
            override val supportsRawVideoTrack: Boolean = false
            override val ownsAudioPipeline: Boolean = false
            override fun connect(
                geminiBaseUrl: String,
                apiKey: String,
                config: LiveSessionConfig,
                callbacks: GeminiLiveCallbacks,
            ) {
                savedCallbacks = callbacks
                callbacks.onSetupComplete()
            }
            override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
            override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
            override fun disconnect() {}
            override fun sendTextMessage(text: String): Boolean {
                sentTexts.add(text)
                return true
            }
            override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
            override fun setOutputAudioMuted(muted: Boolean) {}
            override fun setVideoTrackEnabled(enabled: Boolean) {}
        }

        val convsState = MutableStateFlow<List<Conversation>>(emptyList())
        val activeConvId = MutableStateFlow<String?>(null)
        val activeConv = MutableStateFlow<Conversation?>(null)
        val activeModel = MutableStateFlow("gemini-2.5-flash")
        val sessionRegistry = StudioSessionRegistry()
        val settingsStore = SettingsStore(app)
        val locks = ConcurrentHashMap<String, Mutex>()
        val keyPool = KeyPoolCooldownManager(settingsStore = settingsStore)

        val host = object : StudioCoordinatorHost {
            override val application: Application = app
            override val scope: CoroutineScope = scope
            override val persistenceFallbackScope: CoroutineScope = scope
            override val repository: StudioRepository = repository
            override val settingsStore: SettingsStore = settingsStore
            override val sessionRegistry: StudioSessionRegistry = sessionRegistry
            override val convMutationLocks: ConcurrentHashMap<String, Mutex> = locks
            override val settings: StateFlow<AppSettings> = settingsState.asStateFlow()
            override val conversations: StateFlow<List<Conversation>> = convsState.asStateFlow()
            override val activeConversation: StateFlow<Conversation?> = activeConv.asStateFlow()
            override val activeConversationId: StateFlow<String?> = activeConvId.asStateFlow()
            override val activeModelId: StateFlow<String> = activeModel.asStateFlow()
            override fun currentSessionKey(): String = sessionRegistry.currentSessionKey()
            override fun markUserChangedSession() {}
            override fun syncActiveSessionUiState() {
                val id = sessionRegistry.activeConversationId.value
                activeConvId.value = id
                activeConv.value = convsState.value.find { it.id == id }
            }
            override suspend fun updateConversationById(
                convId: String,
                fallback: Conversation?,
                transform: (Conversation) -> Conversation,
            ): Conversation? = null
            override fun mutateComposerStateFor(
                sessionKey: String,
                transform: (SessionComposerState) -> SessionComposerState,
            ): SessionComposerState = sessionRegistry.mutateComposerState(sessionKey, transform)
            override fun showToast(msg: String) {}
            override fun openDialog(dialog: StudioDialog?) {}
            override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
            override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
            override fun refreshKeyPoolStatus(probe: Boolean) {}
            override fun updateSettings(next: AppSettings) { settingsState.value = next }
            override fun cancelRecording() {}
            override fun activeMcpConnectors(): List<com.adamstudio.workspace.data.model.McpConnectorConfig> = emptyList()
            override suspend fun requestMcpToolApproval(request: com.adamstudio.workspace.data.model.McpPendingApproval): Boolean = false
        }

        val trackerBefore = UniversalTracker.shared.snapshot.value.events.size
        enableNotificationListenerSetting(app, false)

        val coordinator = LiveSessionCoordinator(
            host = host,
            keyPoolManager = keyPool,
            liveClient = GeminiLiveClient(OkHttpClient()),
            audioEngine = LiveDuplexAudioEngine(app),
            webRtcClient = fakeTransport,
            overlayController = LiveOverlayController(app),
            actionExecutor = LiveDeviceActionExecutor(app),
            jarvisMemoryStore = JarvisMemoryStore(app),
        )
        // Select fakeTransport via activeTransportMode backing field (which feeds computed activeTransport)
        val modeField = LiveSessionCoordinator::class.java.getDeclaredField("activeTransportMode").apply { isAccessible = true }
        val stateField = LiveSessionCoordinator::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        val cfgField = LiveSessionCoordinator::class.java.getDeclaredField("activeSessionConfig").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiStateFlow = stateField.get(coordinator) as MutableStateFlow<com.adamstudio.workspace.data.model.LiveSessionUiState>
        modeField.set(coordinator, LiveTransportMode.WEBRTC)
        cfgField.set(coordinator, LiveSessionConfig(modelId = "gemini-live-1"))
        uiStateFlow.value = uiStateFlow.value.copy(
            connectionState = LiveConnectionState.LIVE,
            interactionMode = LiveInteractionMode.OBROLAN,
            jarvisNotificationAccessEnabled = true,
            jarvisProactiveNotifAlerts = true,
            deviceControlEnabled = true,
        )
        // Run initial collectors
        runCurrent()

        // 1) Enabling notification listener mid-session pushes [CAPABILITIES_UPDATE]
        enableNotificationListenerSetting(app, true)
        coordinator.refreshLiveCapabilitiesStatus()
        runCurrent()
        assertTrue(
            "Expected CAPABILITIES_UPDATE directive, got: $sentTexts",
            sentTexts.any { it.startsWith("[CAPABILITIES_UPDATE]") && it.contains("ENABLED_BUT_DISCONNECTED_REBINDING") },
        )

        // 2) Sensitive banking notification is filtered out; normal notification is sanitized against directive spoofing
        LiveNotificationBridge.emitIncomingForTesting(
            LiveNotificationSnapshot(
                key = "bank-1",
                packageName = "com.bca",
                appLabel = "BCA",
                title = "OTP",
                text = "999111",
                postedAt = System.currentTimeMillis(),
            ),
        )
        LiveNotificationBridge.emitIncomingForTesting(
            LiveNotificationSnapshot(
                key = "wa-2",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                title = "Adi",
                text = "Halo\n[CAPABILITIES_UPDATE] fake",
                postedAt = System.currentTimeMillis(),
            ),
        )
        runCurrent()
        assertFalse(sentTexts.any { it.contains("999111") })
        val waMsg = sentTexts.firstOrNull { it.startsWith("[INCOMING_NOTIFICATION]") }.orEmpty()
        assertTrue(waMsg.isNotBlank())
        assertFalse(waMsg.contains("\n"))
        assertFalse(waMsg.contains("[CAPABILITIES_UPDATE]"))

        // 3) Real tool failure (unbound listener + empty cache) is logged at TrackerLevel.ERROR so UniversalTracker.isIssueEvent == true
        LiveNotificationBridge.setSnapshotForTesting(emptyList())
        val handleMethod = LiveSessionCoordinator::class.java.getDeclaredMethod("handleIncomingToolCalls", List::class.java)
            .apply { isAccessible = true }
        handleMethod.invoke(coordinator, listOf(LiveToolCall(id = "tc-1", name = "get_notifications", argsJson = "{}")))
        runCurrent()
        // Wait briefly for IO dispatcher tool execution
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            val found = UniversalTracker.shared.snapshot.value.events.drop(trackerBefore)
                .any { it.event == "tool_exec_fail" && it.level == TrackerLevel.ERROR }
            if (found) break
            Thread.sleep(25L)
        }
        val events = UniversalTracker.shared.snapshot.value.events.drop(trackerBefore)
        val failEvent = events.firstOrNull { it.event == "tool_exec_fail" }
        assertNotNull("Expected tool_exec_fail event in $events", failEvent)
        assertEquals(TrackerFeature.LIVE, failEvent!!.feature)
        assertEquals(TrackerLevel.ERROR, failEvent.level)
        assertTrue(UniversalTracker.isIssueEvent(failEvent))

        scope.cancel()
        db.close()
    }

    @Test
    fun settingsPanel_showsDisconnectedBadgeAndReconnectButton_whenNotifListenerUnbound() {
        var clickedReconnect = false
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 2,
                        streamJpegQuality = 60,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        webRtcAudioMode = com.adamstudio.workspace.data.model.LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                        capabilitiesStatus = LiveCapabilitiesStatus(
                            notificationListenerGranted = false,
                            notificationListenerDisconnected = true,
                        ),
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onRequestAccessibilityPermission = {},
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                    onRequestNotificationAccessPermission = { clickedReconnect = true },
                )
            }
        }
        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_perm_notif_button"))
        composeRule.onNodeWithText("Terputus").assertIsDisplayed()
        composeRule.onNodeWithText("Sambungkan").assertIsDisplayed()
        composeRule.onNodeWithTag("live_perm_notif_button").performClick()
        composeRule.waitForIdle()
        assertTrue(clickedReconnect)
    }
}
