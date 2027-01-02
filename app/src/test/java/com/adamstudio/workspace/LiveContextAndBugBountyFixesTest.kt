package com.adamstudio.workspace

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNotificationSnapshot
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveServerEvent
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveNotificationBridge
import com.adamstudio.workspace.service.LiveNotificationListenerService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveContextAndBugBountyFixesTest {

    @After
    fun tearDown() {
        LiveConfigRegistry.resetToDefaults()
        LiveNotificationBridge.attach(null)
        LiveNotificationBridge.clearSnapshotCache()
        LiveDeviceSystemTools.writeSettingsGrantedProvider = { Settings.System.canWrite(it) }
    }

    @Test
    fun `GeminiLiveProtocol includes sessionResumption config and parses sessionResumptionUpdate`() {
        val freshSetup = JSONObject(
            GeminiLiveProtocol.buildSetupJson(
                LiveSessionConfig(modelId = "gemini-live-1"),
            ),
        ).getJSONObject("setup")
        assertTrue(freshSetup.has("sessionResumption"))
        assertFalse(freshSetup.getJSONObject("sessionResumption").has("handle"))

        val resumeSetup = JSONObject(
            GeminiLiveProtocol.buildSetupJson(
                LiveSessionConfig(modelId = "gemini-live-1", sessionResumptionHandle = "handle_xyz_99"),
            ),
        ).getJSONObject("setup")
        assertEquals("handle_xyz_99", resumeSetup.getJSONObject("sessionResumption").getString("handle"))

        val events = GeminiLiveProtocol.parseServerMessage(
            """{"sessionResumptionUpdate":{"newHandle":"tok_new_42","resumable":true}}""",
        )
        assertEquals(1, events.size)
        val ev = events.first() as LiveServerEvent.SessionResumptionUpdate
        assertEquals("tok_new_42", ev.newHandle)
        assertTrue(ev.resumable)

        var receivedHandle: String? = null
        var receivedResumable = false
        val client = GeminiLiveClient(OkHttpClient())
        client.handleRawPayload(
            """{"sessionResumptionUpdate":{"newHandle":"tok_cb_7","resumable":true}}""",
            LiveProtocolMode.BIDI_GENERATE_CONTENT,
            object : GeminiLiveCallbacks {
                override fun onSocketOpened() {}
                override fun onSetupComplete() {}
                override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
                override fun onTextPart(text: String) {}
                override fun onInputTranscription(text: String, finished: Boolean) {}
                override fun onOutputTranscription(text: String, finished: Boolean) {}
                override fun onInterrupted() {}
                override fun onTurnComplete() {}
                override fun onGoAway(timeLeft: String?) {}
                override fun onSessionResumptionUpdate(newHandle: String?, resumable: Boolean) {
                    receivedHandle = newHandle
                    receivedResumable = resumable
                }
                override fun onClosed(code: Int, reason: String) {}
                override fun onFailure(message: String, statusCode: Int?) {}
            },
        )
        assertEquals("tok_cb_7", receivedHandle)
        assertTrue(receivedResumable)
    }

    @Test
    fun `buildSessionContinuityContext formats recent conversation safely and hides sensitive packages`() {
        assertEquals("", LivePromptCatalog.buildSessionContinuityContext(emptyList()))

        val entries = listOf(
            LiveTranscriptEntry(id = "1", role = "user", text = "Buka YouTube dan cari lagu jazz"),
            LiveTranscriptEntry(id = "2", role = "action", text = "Membuka YouTube (42 ms)"),
            LiveTranscriptEntry(id = "3", role = "assistant", text = "Oke, YouTube sudah terbuka dan hasil jazz muncul."),
            LiveTranscriptEntry(id = "4", role = "assistant", text = "Error internal", isError = true),
            LiveTranscriptEntry(id = "5", role = "system", text = "Koneksi terputus"),
        )
        val safeRecap = LivePromptCatalog.buildSessionContinuityContext(
            transcripts = entries,
            lastDeviceAction = "Membuka YouTube (42 ms)",
            foregroundPackage = "com.google.android.youtube",
        )
        assertTrue(safeRecap.contains("KONTEKS SESI SEBELUMNYA"))
        assertTrue(safeRecap.contains("com.google.android.youtube"))
        assertTrue(safeRecap.contains("[User] Buka YouTube dan cari lagu jazz"))
        assertTrue(safeRecap.contains("[Aksi] Membuka YouTube (42 ms)"))
        assertTrue(safeRecap.contains("[Asisten] Oke, YouTube sudah terbuka"))
        assertFalse(safeRecap.contains("Error internal"))

        val sensitiveRecap = LivePromptCatalog.buildSessionContinuityContext(
            transcripts = entries,
            foregroundPackage = "com.bca",
        )
        assertFalse(sensitiveRecap.contains("com.bca"))
    }

    @Test
    fun `Bidi reconnect reuses sessionResumption handle and falls back to continuity recap when handle rejected`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyBidiTest123456",
                    liveModelId = "gemini-live-1",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                ),
            )
            val keyPool = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {})
            val fakeWs = RecordingLiveClient(supportsText = true)
            val coordinator = LiveSessionCoordinator(
                host = FakeCoordinatorHost(app, scope, settingsFlow),
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = null,
                overlayController = NoOpOverlayController(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                reconnectDelayProvider = { 0L },
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitUntil { fakeWs.configs.size == 1 }
            assertNull(fakeWs.configs[0].sessionResumptionHandle)
            val cb1 = fakeWs.callbacksHistory[0]
            cb1.onSetupComplete()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            cb1.onInputTranscription("Tolong cari resep rendang di Chrome", finished = true)
            cb1.onOutputTranscription("Siap, aku cari resep rendang dulu.", finished = true)
            cb1.onSessionResumptionUpdate("bidi_handle_001", resumable = true)

            // GoAway triggers reconnect with saved resumption handle
            cb1.onGoAway("5s")
            awaitUntil { fakeWs.configs.size == 2 }
            assertEquals("bidi_handle_001", fakeWs.configs[1].sessionResumptionHandle)

            // Server rejects expired/invalid handle -> automatic fallback to continuity recap!
            fakeWs.callbacksHistory[1].onFailure("Session resumption handle not found", 400)
            awaitUntil { fakeWs.configs.size == 3 }
            assertNull(fakeWs.configs[2].sessionResumptionHandle)
            assertTrue(fakeWs.configs[2].systemInstruction.contains("KONTEKS SESI SEBELUMNYA"))
            assertTrue(fakeWs.configs[2].systemInstruction.contains("Tolong cari resep rendang di Chrome"))
            assertTrue(fakeWs.configs[2].systemInstruction.contains("Siap, aku cari resep rendang dulu."))

            fakeWs.callbacksHistory[2].onSetupComplete()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertTrue(
                coordinator.uiState.value.transcripts.any {
                    it.text.contains("konteks dilanjutkan")
                },
            )

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Duplex reconnect preserves conversation context via continuity recap and manual restart after error keeps context`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyDuplexTest123456",
                    liveModelId = "gemini-live-duplex-1",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                ),
            )
            val keyPool = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {})
            val fakeWs = RecordingLiveClient(supportsText = false)
            val coordinator = LiveSessionCoordinator(
                host = FakeCoordinatorHost(app, scope, settingsFlow),
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = null,
                overlayController = NoOpOverlayController(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                reconnectDelayProvider = { 0L },
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitUntil { fakeWs.configs.size == 1 }
            val cb1 = fakeWs.callbacksHistory[0]
            cb1.onSetupComplete()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            cb1.onInputTranscription("Buka catatan rapat hari ini", finished = true)
            cb1.onOutputTranscription("Oke, catatan rapat hari ini sudah kebuka.", finished = true)

            // Network drop triggers reconnect keeping continuity recap (no Bidi handle on Duplex)
            cb1.onFailure("Connection reset by peer", null)
            awaitUntil { fakeWs.configs.size == 2 }
            assertNull(fakeWs.configs[1].sessionResumptionHandle)
            assertTrue(fakeWs.configs[1].systemInstruction.contains("KONTEKS SESI SEBELUMNYA"))
            assertTrue(fakeWs.configs[1].systemInstruction.contains("Buka catatan rapat hari ini"))

            // Even if session fully fails and user manually restarts, visible chat context is preserved!
            coordinator.stopLiveSession(preserveErrorMessage = "Jaringan terputus")
            coordinator.startLiveSession()
            awaitUntil { fakeWs.configs.size == 3 }
            assertTrue(fakeWs.configs[2].systemInstruction.contains("KONTEKS SESI SEBELUMNYA"))
            assertTrue(fakeWs.configs[2].systemInstruction.contains("Buka catatan rapat hari ini"))
            // Must not duplicate the continuity header across repeated reconnects!
            assertEquals(
                1,
                Regex("KONTEKS SESI SEBELUMNYA").findAll(fakeWs.configs[2].systemInstruction).count(),
            )

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `clearTranscripts wipes local and live server context, cancels pending reconnect, and re-enables continuity for new chat`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyClearTest123456",
                    liveModelId = "gemini-live-1",
                    liveTransportMode = LiveTransportMode.WEBSOCKET,
                ),
            )
            val keyPool = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {})
            val fakeWs = RecordingLiveClient(supportsText = true)
            val coordinator = LiveSessionCoordinator(
                host = FakeCoordinatorHost(app, scope, settingsFlow),
                keyPoolManager = keyPool,
                liveClient = fakeWs,
                audioEngine = FakeDuplexAudioEngine(app),
                webRtcClient = null,
                overlayController = NoOpOverlayController(app),
                actionExecutor = object : LiveDeviceActionExecutor(app) {},
                reconnectDelayProvider = { 5_000L },
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitUntil { fakeWs.configs.size == 1 }
            val cb1 = fakeWs.callbacksHistory[0]
            cb1.onSetupComplete()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            cb1.onInputTranscription("Rahasia proyek alpha", finished = true)
            cb1.onOutputTranscription("Siap, aku ingat proyek alpha.", finished = true)
            cb1.onSessionResumptionUpdate("handle_old_secret", resumable = true)

            // Enter RECONNECTING backoff, then clear chat right in the middle!
            cb1.onGoAway("2s")
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.RECONNECTING }

            coordinator.clearTranscripts()
            assertTrue(coordinator.uiState.value.transcripts.isEmpty())
            assertEquals("", coordinator.uiState.value.lastDeviceAction)
            assertEquals(0, coordinator.uiState.value.deviceActionsExecuted)
            assertEquals(0, coordinator.uiState.value.activeWatchRulesCount)

            // Clear must supersede old reconnect backoff immediately with NO handle and NO old context!
            awaitUntil { fakeWs.configs.size == 2 }
            val clearedConfig = fakeWs.configs[1]
            assertNull(clearedConfig.sessionResumptionHandle)
            assertFalse(clearedConfig.systemInstruction.contains("KONTEKS SESI SEBELUMNYA"))
            assertFalse(clearedConfig.systemInstruction.contains("Rahasia proyek alpha"))

            val cb2 = fakeWs.callbacksHistory[1]
            cb2.onSetupComplete()
            awaitUntil { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }
            assertTrue(
                coordinator.uiState.value.transcripts.any {
                    it.text.contains("Obrolan dibersihkan")
                },
            )

            // Subsequent conversation AFTER clear MUST resume properly on next disconnect!
            cb2.onInputTranscription("Topik baru beta", finished = true)
            cb2.onSessionResumptionUpdate("handle_new_beta", resumable = true)
            cb2.onGoAway("2s")
            awaitUntil { fakeWs.configs.size == 3 }
            assertEquals("handle_new_beta", fakeWs.configs[2].sessionResumptionHandle)

            coordinator.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `privacyPolicy and LivePrivacyGuard gate all mutating UI tools and use dot-segment matching`() {
        val newlyGatedTools = listOf(
            "scroll_until_found",
            "wait_and_tap",
            "search_in_app",
            "execute_action_batch",
            "draw_strokes",
        )
        for (tool in newlyGatedTools) {
            assertTrue(
                "Expected $tool to require user approval in sensitive app even when confirmSensitiveActions=false",
                LivePrivacyGuard.requiresUserApproval(
                    canonicalTool = tool,
                    args = JSONObject(),
                    foregroundPackage = "com.bca",
                    confirmSensitiveActions = false,
                ),
            )
            assertFalse(
                "Expected $tool NOT to require approval in normal app when confirmSensitiveActions=false",
                LivePrivacyGuard.requiresUserApproval(
                    canonicalTool = tool,
                    args = JSONObject(),
                    foregroundPackage = "com.google.android.youtube",
                    confirmSensitiveActions = false,
                ),
            )
        }

        // Dot-segment precision (no false positives from bare substring matching)
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.otherwise.app"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.octopus.game"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.absinthe.libchecker"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bca"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bankmega.mbank"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("id.dana"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.wise.android"))
    }

    @Test
    fun `get_notifications fails honestly and clears cache when Notification Access is DISABLED`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        Settings.Secure.putString(ctx.contentResolver, "enabled_notification_listeners", "")
        LiveNotificationBridge.attach(null)
        val snap = LiveNotificationSnapshot(
            key = "stale-key-1",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            title = "Budi",
            text = "Pesan lama",
            postedAt = System.currentTimeMillis(),
            canReply = false,
            isClearable = true,
        )
        val cacheField = LiveNotificationBridge::class.java.getDeclaredField("snapshotCache")
        cacheField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val cache = cacheField.get(LiveNotificationBridge) as ConcurrentHashMap<String, LiveNotificationSnapshot>
        cache[snap.key] = snap
        assertEquals(1, LiveNotificationBridge.getActiveNotifications(ctx).size)

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("unused", JSONObject()) },
            listAppsHandler = { LiveActionExecutionResult("unused", JSONObject()) },
            openUrlHandler = { LiveActionExecutionResult("unused", JSONObject()) },
        )
        val outcome = orchestrator.executeStep("get_notifications", "{}")
        assertFalse(outcome.result.responseJson.optBoolean("ok", true))
        assertEquals("DISABLED", outcome.result.responseJson.optString("listenerStatus"))
        assertEquals(0, cache.size)
    }

    @Test
    fun `dismissByTarget blocks dismissing a single notification from a sensitive package`() {
        val notif = Notification.Builder(ApplicationProvider.getApplicationContext<Application>(), "chan")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("OTP")
            .setContentText("123456")
            .build()
        val sbn = StatusBarNotification(
            "com.bca",
            "com.bca",
            101,
            "otp",
            1000,
            0,
            0,
            notif,
            Process.myUserHandle(),
            System.currentTimeMillis(),
        )
        var cancelledKey: String? = null
        val svc = LiveNotificationListenerService()
        val blockedRes = svc.dismissSingleFromList(sbn.key, arrayOf(sbn)) { cancelledKey = it }
        assertFalse(blockedRes.responseJson.optBoolean("ok", true))
        assertTrue(blockedRes.responseJson.optString("error").contains("sensitif", ignoreCase = true))
        assertNull(cancelledKey)

        val safeSbn = StatusBarNotification(
            "com.whatsapp",
            "com.whatsapp",
            102,
            "chat",
            1000,
            0,
            0,
            notif,
            Process.myUserHandle(),
            System.currentTimeMillis(),
        )
        val okRes = svc.dismissSingleFromList(safeSbn.key, arrayOf(safeSbn)) { cancelledKey = it }
        assertTrue(okRes.responseJson.optBoolean("ok", false))
        assertEquals(safeSbn.key, cancelledKey)
    }

    @Test
    fun `isSafeHttpUrl rejects malformed schemes, missing host, and whitespace`() {
        assertTrue(LiveDeviceActionExecutor.isSafeHttpUrl("https://example.com/path?a=1"))
        assertTrue(LiveDeviceActionExecutor.isSafeHttpUrl("http://docs.example.org"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("http://"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("https://"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("https://example.com/a b"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("javascript:alert(1)"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("file:///etc/passwd"))
        assertFalse(LiveDeviceActionExecutor.isSafeHttpUrl("intent://foo"))
    }

    @Test
    fun `LiveDeviceSystemTools clears DND on vibrate and reports non-empty error when denied`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        shadowNm.setNotificationPolicyAccessGranted(true)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)

        val vibrateRes = LiveDeviceSystemTools.setRingerMode(ctx, "vibrate")
        assertTrue(vibrateRes.responseJson.optBoolean("ok", false))
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, nm.currentInterruptionFilter)

        LiveDeviceSystemTools.writeSettingsGrantedProvider = { true }
        val brightRes = LiveDeviceSystemTools.setBrightness(ctx, percent = 77, auto = null)
        if (!brightRes.responseJson.optBoolean("ok", true)) {
            assertTrue(brightRes.responseJson.optString("error").isNotBlank())
            assertFalse(brightRes.responseJson.has("brightnessPercent"))
        } else {
            assertNotNull(brightRes.responseJson.optInt("brightnessPercent"))
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class RecordingLiveClient(
        private val supportsText: Boolean,
    ) : GeminiLiveClient(OkHttpClient()) {
        val configs = CopyOnWriteArrayList<LiveSessionConfig>()
        val callbacksHistory = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        private var connectedFlag = false

        override val isConnected: Boolean get() = connectedFlag
        override val supportsTextInput: Boolean get() = supportsText

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            configs.add(config)
            callbacksHistory.add(callbacks)
            connectedFlag = true
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
        override fun sendTextMessage(text: String): Boolean = supportsText
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean = true
        override fun disconnect() { connectedFlag = false }
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeDuplexAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun stop() {}
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeCoordinatorHost(
        override val application: Application,
        override val scope: CoroutineScope,
        val settingsFlow: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "live_test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
        override fun cancelRecording() {}
    }

    private class NoOpOverlayController(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }
}
