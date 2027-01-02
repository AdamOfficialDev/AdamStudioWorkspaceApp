package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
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
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.JarvisRoutineStep
import com.adamstudio.workspace.data.model.LiveCapabilitiesStatus
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNotificationSnapshot
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.harness.live.LiveToggleSnapshot
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveNotificationBridge
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveWorkspaceBridge
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveJarvisSubAgentsAndSensesE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        LiveNotificationBridge.setSnapshotForTesting(emptyList())
        LiveDeviceControlBridge.activeService = null
        LiveDeviceSystemTools.writeSettingsGrantedProvider = { android.provider.Settings.System.canWrite(it) }
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        hint: String = "",
        viewId: String = "",
        pkg: String = "com.google.android.youtube",
        rect: Rect = Rect(120, 200, 960, 320),
        clickable: Boolean = true,
        editable: Boolean = false,
        enabled: Boolean = true,
        scrollable: Boolean = false,
        screenW: Int = 1080,
        screenH: Int = 2400,
    ): IndexedScreenNode {
        return IndexedScreenNode(
            index = index,
            text = text,
            desc = desc,
            hint = hint,
            viewId = viewId,
            className = if (editable) "android.widget.EditText" else "android.widget.TextView",
            packageName = pkg,
            windowType = "app",
            rect = rect,
            xNorm = ((rect.centerX() * 1000f) / screenW).toInt(),
            yNorm = ((rect.centerY() * 1000f) / screenH).toInt(),
            observedScreenW = screenW,
            observedScreenH = screenH,
            clickable = clickable,
            longClickable = false,
            editable = editable,
            scrollable = scrollable,
            enabled = enabled,
        )
    }

    private class FakeAccessibilityService : LiveDeviceControlService() {
        var currentPkg: String = "com.google.android.youtube"
        var nodes: List<IndexedScreenNode> = emptyList()
        val typedHistory = mutableListOf<String>()
        val tappedIndices = mutableListOf<Int>()
        var splitTriggered = false
        var digestLines: List<String> = listOf("[0] Video Tutorial Compose", "[1] Komentar bagus")

        override fun getCurrentForegroundPackage(): String = currentPkg

        override fun getSnapshotNode(index: Int): IndexedScreenNode? = nodes.firstOrNull { it.index == index }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes

        override fun collectWatcherSnapshot(maxElements: Int): Pair<String, List<IndexedScreenNode>> =
            currentPkg to nodes

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val arr = JSONArray()
            nodes.take(maxElements).forEach { n ->
                arr.put(
                    JSONObject()
                        .put("i", n.index)
                        .put("t", n.text)
                        .put("h", n.hint)
                        .put("e", n.editable)
                        .put("c", n.clickable),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("keyboardOpen", false)
                .put("elementCount", arr.length())
                .put("elements", arr)
        }

        override fun executeGlobalAction(action: String): JSONObject {
            if (action == "split_screen") splitTriggered = true
            return JSONObject().put("ok", true).put("action", action)
        }

        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            tappedIndices.add(index)
            val node = getSnapshotNode(index)
            return if (node != null) {
                JSONObject().put("ok", true).put("index", index).put("matched", node.bestLabel).put("package", currentPkg)
            } else {
                JSONObject().put("ok", false).put("error", "Node #$index tidak ditemukan")
            }
        }

        override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject {
            val hit = nodes.firstOrNull { it.text.contains(query, ignoreCase = true) || it.desc.contains(query, ignoreCase = true) }
            return if (hit != null) {
                JSONObject().put("ok", true).put("matched", hit.bestLabel).put("package", currentPkg)
            } else {
                JSONObject().put("ok", false).put("error", "Elemen \"$query\" tidak ditemukan")
            }
        }

        override suspend fun typeTextIntoField(
            text: String,
            clearExisting: Boolean,
            pressEnter: Boolean,
            targetIndex: Int?,
        ): JSONObject {
            typedHistory.add(text)
            return JSONObject()
                .put("ok", true)
                .put("typed", text)
                .put("typedLength", text.length)
                .put("enterPressed", pressEnter)
        }

        override fun extractScreenDigest(maxItems: Int): JSONObject {
            if (LivePrivacyGuard.isSensitivePackage(currentPkg)) {
                return JSONObject()
                    .put("ok", true)
                    .put("package", currentPkg)
                    .put("privacyRedacted", true)
                    .put("items", JSONArray())
                    .put("digestText", "Layar aplikasi sensitif ($currentPkg) disembunyikan demi privasi.")
            }
            val arr = JSONArray()
            digestLines.take(maxItems).forEach { arr.put(JSONObject().put("text", it)) }
            return JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("itemCount", arr.length())
                .put("items", arr)
                .put("digestText", digestLines.take(maxItems).joinToString("\n"))
        }
    }

    private data class TestHostBundle(
        val host: StudioCoordinatorHost,
        val settingsState: MutableStateFlow<AppSettings>,
        val convsState: MutableStateFlow<List<Conversation>>,
    )

    private fun buildHost(
        app: Application,
        scope: CoroutineScope,
        repository: StudioRepository,
        settings: AppSettings = AppSettings(apiKey = "AIzaTestKey1234567890"),
    ): TestHostBundle {
        val settingsState = MutableStateFlow(settings)
        val convsState = MutableStateFlow<List<Conversation>>(emptyList())
        val activeConvId = MutableStateFlow<String?>(null)
        val activeConv = MutableStateFlow<Conversation?>(null)
        val activeModel = MutableStateFlow("gemini-2.5-flash")
        val sessionRegistry = StudioSessionRegistry()
        val settingsStore = SettingsStore(app)
        val locks = ConcurrentHashMap<String, Mutex>()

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
            override fun updateSettings(next: AppSettings) {
                settingsState.value = next
            }
            override fun cancelRecording() {}
            override fun activeMcpConnectors(): List<com.adamstudio.workspace.data.model.McpConnectorConfig> = emptyList()
            override suspend fun requestMcpToolApproval(request: com.adamstudio.workspace.data.model.McpPendingApproval): Boolean = false
        }
        return TestHostBundle(host, settingsState, convsState)
    }

    @Test
    fun `53 tools parity, legacy AppSettings JSON deserialization, and JarvisMemoryStore CRUD work cleanly`() = runTest {
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(53, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS.size)
        assertEquals(53, GeminiLiveProtocol.buildDeviceControlToolsJson().getJSONObject(0).getJSONArray("functionDeclarations").length())
        assertEquals(53, GeminiLiveInteractionsProtocol.buildToolsJsonArray().length())
        assertTrue(LiveToolRegistry.resolve("global_action")!!.description.contains("split_screen"))

        // Legacy JSON missing all Phase 2 J.A.R.V.I.S. fields must deserialize with safe defaults.
        val legacySettingsJson = """{"apiKey":"abc","livePersonaStyle":"JARVIS_ADAM"}"""
        val decodedSettings = json.decodeFromString<AppSettings>(legacySettingsJson)
        assertTrue(decodedSettings.liveMemoryEnabled)
        assertTrue(decodedSettings.liveNotificationAccessEnabled)
        assertFalse(decodedSettings.liveProactiveNotifAlerts)
        assertTrue(decodedSettings.liveConfirmSensitiveActions)
        assertTrue(decodedSettings.liveWorkspaceBridgeEnabled)
        assertTrue(decodedSettings.liveCameraLookEnabled)
        assertTrue(decodedSettings.livePersonalSensesEnabled)

        val store = JarvisMemoryStore(context = null)
        val first = store.saveMemory("nama_panggilan", "Bos Adam", "identity")
        store.saveMemory("nama_panggilan", "Adam", "identity")
        store.saveMemory("editor", "Jetpack Compose", "preference")
        val recalled = store.recallMemories(query = "adam")
        assertEquals(1, recalled.size)
        assertEquals("Adam", recalled.first().value)
        assertEquals(2, store.getSnapshot().memories.size)

        store.saveRoutine(
            name = "Mode Fokus",
            description = "Set silent + 30% brightness",
            steps = listOf(JarvisRoutineStep(tool = "wait_ms", argsJson = """{"ms":50}""")),
        )
        assertNotNull(store.findRoutine("mode fokus"))

        val promptCtx = store.formatPromptContext(store.getSnapshot())
        assertTrue(promptCtx.contains("LONG-TERM MEMORY ABOUT ADAM"))
        assertTrue(promptCtx.contains("nama_panggilan: Adam"))
        assertTrue(promptCtx.contains("Mode Fokus"))

        assertTrue(store.forgetMemory(first.key))
        assertTrue(store.deleteRoutine("Mode Fokus"))
        store.clearAll()
        assertEquals(0, store.getSnapshot().memories.size)
        assertEquals(0, store.getSnapshot().routines.size)
    }

    @Test
    fun `hardware tools, digest, split_screen, search_in_app, and personal senses handle success and guards`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var toggleSnapshot = LiveToggleSnapshot()
        val fakeSvc = FakeAccessibilityService().apply {
            currentPkg = "com.google.android.youtube"
            nodes = listOf(
                makeNode(0, text = "Search YouTube", hint = "Search", viewId = "com.google.android.youtube:id/search_edit_text", editable = true),
                makeNode(1, text = "Video Tutorial Compose", editable = false),
            )
        }

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                liveSettingsSnapshotProvider = { toggleSnapshot },
            ),
            openAppHandler = { appName ->
                LiveActionExecutionResult("Buka $appName", JSONObject().put("ok", true).put("appName", appName))
            },
            listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
        )

        // 1. split_screen + vibrate + open_quick_panel + set_ringer_mode + set_brightness
        val splitRes = orchestrator.executeStep("global_action", """{"action":"split_screen"}""")
        assertTrue(splitRes.result.responseJson.optBoolean("ok"))
        assertTrue(fakeSvc.splitTriggered)

        val vibInvalid = orchestrator.executeStep("vibrate_pattern", """{"pattern":"weird"}""")
        assertFalse(vibInvalid.result.responseJson.optBoolean("ok"))

        val ringerVib = orchestrator.executeStep("set_ringer_mode", """{"mode":"vibrate"}""")
        assertTrue(ringerVib.result.responseJson.optBoolean("ok"))

        val dndMissing = orchestrator.executeStep("set_ringer_mode", """{"mode":"dnd"}""")
        assertFalse(dndMissing.result.responseJson.optBoolean("ok"))
        assertEquals("ACCESS_NOTIFICATION_POLICY", dndMissing.result.responseJson.optString("permissionMissing"))

        LiveDeviceSystemTools.writeSettingsGrantedProvider = { false }
        val brightMissing = orchestrator.executeStep("set_brightness", """{"percent":70}""")
        assertFalse(brightMissing.result.responseJson.optBoolean("ok"))
        assertEquals("WRITE_SETTINGS", brightMissing.result.responseJson.optString("permissionMissing"))

        LiveDeviceSystemTools.writeSettingsGrantedProvider = { true }
        val brightOk = orchestrator.executeStep("set_brightness", """{"percent":70}""")
        assertTrue(brightOk.result.responseJson.optBoolean("ok"))
        assertEquals(70, brightOk.result.responseJson.optInt("brightnessPercent"))

        val panelInvalid = orchestrator.executeStep("open_quick_panel", """{"panel":"mars"}""")
        assertFalse(panelInvalid.result.responseJson.optBoolean("ok"))

        // 2. extract_screen_digest normal vs sensitive redaction
        val digestOk = orchestrator.executeStep("extract_screen_digest", """{}""")
        assertTrue(digestOk.result.responseJson.optBoolean("ok"))
        assertTrue(digestOk.result.responseJson.optString("digestText").contains("Video Tutorial Compose"))

        fakeSvc.currentPkg = "com.bca.mobile"
        val digestSensitive = orchestrator.executeStep("extract_screen_digest", """{}""")
        assertTrue(digestSensitive.result.responseJson.optBoolean("privacyRedacted"))
        assertEquals(0, digestSensitive.result.responseJson.optJSONArray("items")?.length() ?: -1)
        fakeSvc.currentPkg = "com.google.android.youtube"

        // 3. search_in_app
        val searchRes = orchestrator.executeStep("search_in_app", """{"app_name":"YouTube","query":"kucing lucu"}""")
        assertTrue(searchRes.result.responseJson.optBoolean("ok"))
        assertEquals(listOf("kucing lucu"), fakeSvc.typedHistory)

        // 4. Personal senses disabled guards + notifications bridge (with permission enabled)
        val prevListeners = android.provider.Settings.Secure.getString(
            app.contentResolver,
            "enabled_notification_listeners",
        )
        val listenerComp = android.content.ComponentName(
            app.packageName,
            com.adamstudio.workspace.service.LiveNotificationListenerService::class.java.name,
        ).flattenToString()
        android.provider.Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            listenerComp,
        )
        try {
            LiveNotificationBridge.setSnapshotForTesting(
                listOf(
                    LiveNotificationSnapshot(
                        key = "0|com.whatsapp|1|null|1000",
                        packageName = "com.whatsapp",
                        appLabel = "WhatsApp",
                        title = "Budi",
                        text = "Besok jam 9 jadi?",
                        canReply = true,
                    ),
                ),
            )
            val notifsOk = orchestrator.executeStep("get_notifications", """{"package_filter":"whatsapp"}""")
            assertTrue(notifsOk.result.responseJson.optBoolean("ok"))
            assertEquals(1, notifsOk.result.responseJson.optInt("count"))
        } finally {
            android.provider.Settings.Secure.putString(
                app.contentResolver,
                "enabled_notification_listeners",
                prevListeners.orEmpty(),
            )
        }

        toggleSnapshot = LiveToggleSnapshot(
            notificationAccessEnabled = false,
            personalSensesEnabled = false,
            cameraLookEnabled = false,
        )
        assertEquals(
            "liveNotificationAccessEnabled",
            orchestrator.executeStep("get_notifications", """{}""").result.responseJson.optString("disabledBySetting"),
        )
        assertEquals(
            "livePersonalSensesEnabled",
            orchestrator.executeStep("find_contact", """{"query":"Budi"}""").result.responseJson.optString("disabledBySetting"),
        )
        assertEquals(
            "livePersonalSensesEnabled",
            orchestrator.executeStep("get_current_location", """{}""").result.responseJson.optString("disabledBySetting"),
        )
        assertEquals(
            "liveCameraLookEnabled",
            orchestrator.executeStep("capture_camera_look", """{}""").result.responseJson.optString("disabledBySetting"),
        )

        // Re-enable personal senses -> missing permission should report permissionMissing honestly
        toggleSnapshot = LiveToggleSnapshot()
        assertEquals(
            "android.permission.READ_CONTACTS",
            orchestrator.executeStep("find_contact", """{"query":"Budi"}""").result.responseJson.optString("permissionMissing"),
        )
        assertEquals(
            "android.permission.READ_CALENDAR",
            orchestrator.executeStep("get_upcoming_events", """{}""").result.responseJson.optString("permissionMissing"),
        )
        assertEquals(
            "android.permission.CAMERA",
            orchestrator.executeStep("capture_camera_look", """{}""").result.responseJson.optString("permissionMissing"),
        )
    }

    @Test
    fun `all 5 J A R V I S sub-agents and LiveWorkspaceBridge isolate from existing Chat Emergent Reanimate sessions`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val filesDir = File(app.filesDir, "jarvis_ws_test_${System.nanoTime()}").apply { mkdirs() }
        val repo = StudioRepository(db.conversationDao(), filesDir)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val (host, _, convsField) = buildHost(app, scope, repo)

            // Existing unrelated Chat & Reanimate sessions that MUST NOT be disturbed.
            val untouchedChat = Conversation(
                id = "chat-untouched-1",
                title = "Chat Reguler User",
                model = "gemini-2.5-flash",
                builderMode = BuilderMode.CHAT,
                messages = listOf(ChatMessage(id = "m1", role = "user", content = "Halo", isStreaming = false)),
            )
            val untouchedReanimate = Conversation(
                id = "reanimate-untouched-2",
                title = "Animasi Produk",
                model = "gemini-2.5-flash",
                builderMode = BuilderMode.REANIMATE,
                workspace = VirtualWorkspace(
                    files = mapOf("src/remotion/Main.tsx" to WorkspaceFile("src/remotion/Main.tsx", "export const Main = () => null;", "tsx")),
                    entryPath = "src/remotion/Main.tsx",
                ),
            )
            convsField.value = listOf(untouchedChat, untouchedReanimate)
            repo.saveConversation(untouchedChat)
            repo.saveConversation(untouchedReanimate)

            val streamingIds = mutableSetOf<String>()
            val startedTasks = mutableListOf<Pair<String, String>>()
            val steeredTasks = mutableListOf<Pair<String, String>>()
            val bridge = LiveWorkspaceBridge(
                host = host,
                isConversationStreaming = { id -> id in streamingIds },
                onStartTaskInProject = { prompt, targetId, overrideConv ->
                    startedTasks.add(targetId to prompt)
                    if (overrideConv != null && convsField.value.none { it.id == overrideConv.id }) {
                        convsField.value = convsField.value + overrideConv
                    }
                },
                onSteerRunningProject = { directive, targetId ->
                    steeredTasks.add(targetId to directive)
                    true
                },
            )

            // Fake accessibility service for delegate_ui_mission
            val fakeSvc = FakeAccessibilityService().apply {
                currentPkg = "com.whatsapp"
                nodes = listOf(makeNode(0, text = "Budi", clickable = true))
                digestLines = listOf("[0] Budi")
            }

            val store = JarvisMemoryStore(context = null)
            var plannerCalls = 0
            val orchestrator = LiveHarnessOrchestrator(
                runtime = LiveHarnessRuntime(
                    context = app,
                    accessibilityProvider = { fakeSvc },
                    settleDelayFn = {},
                    requestImmediateFrame = {},
                    memoryStore = store,
                    workspaceDelegate = bridge,
                    liveSettingsSnapshotProvider = { LiveToggleSnapshot(confirmSensitiveActions = true) },
                    uiPlanner = {
                        plannerCalls += 1
                        if (plannerCalls == 1) {
                            Result.success("""{"done":false,"summary":"Buka chat Budi","tool":"tap_node","args":{"index":0}}""")
                        } else {
                            Result.success("""{"done":true,"summary":"Chat Budi sudah terbuka"}""")
                        }
                    },
                    webResearchExecutor = { action, queryOrUrl, _, _ ->
                        AgentToolResult(
                            ok = true,
                            json = JSONObject()
                                .put("ok", true)
                                .put("answer", if (action == "search") "Hasil riset: Kotlin Compose Stabil" else "")
                                .put("title", "Kotlin Docs")
                                .put("content", if (action == "fetch") "Jetpack Compose guide content for $queryOrUrl" else "")
                                .put("sources", JSONArray().put(JSONObject().put("title", "Android Developers"))),
                        )
                    },
                ),
                openAppHandler = { LiveActionExecutionResult("Buka $it", JSONObject().put("ok", true)) },
                listAppsHandler = { LiveActionExecutionResult("Apps", JSONObject().put("ok", true)) },
                openUrlHandler = { LiveActionExecutionResult("Url", JSONObject().put("ok", true)) },
            )

            // 1. Sub-agent 1: delegate_ui_mission happy path + sensitive banking abort
            val uiOk = orchestrator.executeStep("delegate_ui_mission", """{"goal":"Buka chat Budi","max_steps":4}""")
            assertTrue(uiOk.result.responseJson.optBoolean("ok"))
            assertTrue(uiOk.result.responseJson.optBoolean("completed"))
            assertEquals(1, uiOk.result.responseJson.optInt("stepsExecuted"))
            assertEquals(listOf(0), fakeSvc.tappedIndices)

            fakeSvc.currentPkg = "com.bca.mobile"
            val uiBankAbort = orchestrator.executeStep("delegate_ui_mission", """{"goal":"Transfer","max_steps":3}""")
            assertFalse(uiBankAbort.result.responseJson.optBoolean("ok"))
            assertTrue(uiBankAbort.result.responseJson.optBoolean("abortedBySensitiveScreen"))
            fakeSvc.currentPkg = "com.whatsapp"

            // 2. Sub-agent 2: delegate_web_research (search + fetch)
            val webSearch = orchestrator.executeStep("delegate_web_research", """{"action":"search","query_or_url":"Jetpack Compose news"}""")
            assertTrue(webSearch.result.responseJson.optBoolean("ok"))
            assertTrue(webSearch.result.responseJson.optString("spokenDigest").contains("Kotlin Compose Stabil"))

            val webFetch = orchestrator.executeStep("delegate_web_research", """{"action":"fetch","query_or_url":"https://developer.android.com"}""")
            assertTrue(webFetch.result.responseJson.optBoolean("ok"))
            assertTrue(webFetch.result.responseJson.optString("spokenDigest").contains("Kotlin Docs"))

            // 3. Sub-agent 3: delegate_workspace_task full lifecycle
            val wsCreate = orchestrator.executeStep(
                "delegate_workspace_task",
                """{"action":"create_project","title":"Jarvis Landing Page","builder_mode":"EMERGENT","prompt":"Buat landing page modern","auto_start":true}""",
            )
            assertTrue(wsCreate.result.responseJson.optBoolean("ok"))
            val createdId = wsCreate.result.responseJson.optString("id")
            assertTrue(wsCreate.result.responseJson.optBoolean("taskStarted"))
            assertEquals(createdId, startedTasks.single().first)

            // Attach a real source file into the newly created project to test inspect/read/search/checkpoint.
            val createdConv = convsField.value.first { it.id == createdId }.let { c ->
                c.copy(
                    workspace = VirtualWorkspace(
                        files = mapOf(
                            "src/App.tsx" to WorkspaceFile("src/App.tsx", "export function App() {\n  return <h1>Halo Bos Adam</h1>;\n}", "tsx"),
                        ),
                        entryPath = "src/App.tsx",
                    ),
                )
            }
            convsField.value = convsField.value.map { if (it.id == createdId) createdConv else it }
            runCurrent()

            val inspectRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"inspect_files","project_query":"Jarvis Landing"}""")
            assertEquals(1, inspectRes.result.responseJson.optInt("fileCount"))

            val readRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"read_file","project_query":"$createdId","file_path":"src/App.tsx"}""")
            assertTrue(readRes.result.responseJson.optString("content").contains("Halo Bos Adam"))

            val searchCodeRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"search_code","project_query":"$createdId","query":"Bos Adam"}""")
            assertEquals(1, searchCodeRes.result.responseJson.optInt("matchCount"))

            val cpRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"create_checkpoint","project_query":"$createdId","label":"Initial hero"}""")
            assertTrue(cpRes.result.responseJson.optBoolean("ok"))

            val listCpRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"list_checkpoints","project_query":"$createdId"}""")
            assertEquals(1, listCpRes.result.responseJson.optInt("count"))

            streamingIds.add(createdId)
            val steerRes = orchestrator.executeStep("delegate_workspace_task", """{"action":"send_task","project_query":"$createdId","prompt":"Ganti warna jadi emerald"}""")
            assertEquals("steered", steerRes.result.responseJson.optString("delivery"))
            assertEquals(createdId, steeredTasks.single().first)

            // Verify Chat & Reanimate sessions remained untouched in Room & state!
            assertEquals("Chat Reguler User", db.conversationDao().getByIdOnce("chat-untouched-1")?.title)
            assertEquals("Animasi Produk", db.conversationDao().getByIdOnce("reanimate-untouched-2")?.title)
            assertEquals(BuilderMode.REANIMATE, convsField.value.first { it.id == "reanimate-untouched-2" }.builderMode)

            // 4. Sub-agents 4 & 5: jarvis_memory + jarvis_routine (save, run, sensitive safety stop)
            val memSave = orchestrator.executeStep("jarvis_memory", """{"action":"save","key":"kota","value":"Jakarta","category":"location"}""")
            assertTrue(memSave.result.responseJson.optBoolean("ok"))
            val memRecall = orchestrator.executeStep("jarvis_memory", """{"action":"recall","query":"Jakarta"}""")
            assertEquals(1, memRecall.result.responseJson.optInt("count"))

            val routineSave = orchestrator.executeStep(
                "jarvis_routine",
                """{"action":"save","name":"Fokus Cepat","steps_json":"[{\"tool\":\"wait_ms\",\"args\":{\"ms\":30}},{\"tool\":\"set_ringer_mode\",\"args\":{\"mode\":\"vibrate\"}}]"}""",
            )
            assertTrue(routineSave.result.responseJson.optBoolean("ok"))
            val routineRun = orchestrator.executeStep("jarvis_routine", """{"action":"run","name":"Fokus Cepat"}""")
            assertTrue(routineRun.result.responseJson.optBoolean("ok"))
            assertEquals(2, routineRun.result.responseJson.optInt("stepsCompleted"))

            // Routine containing a sensitive reply_notification step MUST stop cleanly before executing
            store.saveRoutine(
                name = "Balas Otomatis",
                description = "Should stop on sensitive confirmation gate",
                steps = listOf(JarvisRoutineStep(tool = "reply_notification", argsJson = """{"notification_key":"k1","message":"ok"}""")),
            )
            val blockedRoutine = orchestrator.executeStep("jarvis_routine", """{"action":"run","name":"Balas Otomatis"}""")
            assertFalse(blockedRoutine.result.responseJson.optBoolean("ok"))
            assertTrue(blockedRoutine.result.responseJson.optString("error").contains("konfirmasi privasi"))
        } finally {
            scope.cancel()
            db.close()
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun `LiveSessionCoordinator injects J A R V I S memory into prompt, gates reply_notification, and streams proactive notifications`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val filesDir = File(app.filesDir, "jarvis_coord_test_${System.nanoTime()}").apply { mkdirs() }
        val repo = StudioRepository(db.conversationDao(), filesDir)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val (host, settingsState, _) = buildHost(
                app,
                scope,
                repo,
                AppSettings(
                    apiKey = "AIzaTestKey1234567890",
                    liveModelId = "gemini-live-1",
                    liveProactiveNotifAlerts = true,
                    liveConfirmSensitiveActions = true,
                ),
            )
            val memStore = JarvisMemoryStore(context = null)
            memStore.saveMemory("hobi", "Coding Kotlin", "profile")

            var capturedCallbacks: GeminiLiveCallbacks? = null
            var capturedConfig: LiveSessionConfig? = null
            val sentTexts = mutableListOf<String>()
            val toolResponses = mutableListOf<Pair<String, JSONObject>>()

            val mockTransport = object : LiveSessionTransport {
                override val isConnected: Boolean = true
                override val supportsTextInput: Boolean = true
                override val supportsRawVideoTrack: Boolean = false
                override val ownsAudioPipeline: Boolean = true
                override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                    capturedCallbacks = callbacks
                    capturedConfig = config
                }
                override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = true
                override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = true
                override fun sendTextMessage(text: String): Boolean {
                    sentTexts.add(text)
                    return true
                }
                override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
                    toolResponses.add(id to responseObj)
                    return true
                }
                override fun setMicMuted(muted: Boolean) {}
                override fun setVideoTrackEnabled(enabled: Boolean) {}
                override fun currentRouteLabel(): String = "Speaker"
                override fun disconnect() {}
            }

            val keyPoolManager = KeyPoolCooldownManager(host.settingsStore)
            val executor = LiveDeviceActionExecutor(
                context = app,
                settleDelayFn = {},
                onRequestImmediateFrame = {},
                memoryStore = memStore,
                liveSettingsSnapshotProvider = {
                    val s = settingsState.value
                    LiveToggleSnapshot(
                        memoryEnabled = s.liveMemoryEnabled,
                        notificationAccessEnabled = s.liveNotificationAccessEnabled,
                        proactiveNotifAlerts = s.liveProactiveNotifAlerts,
                        confirmSensitiveActions = s.liveConfirmSensitiveActions,
                        workspaceBridgeEnabled = s.liveWorkspaceBridgeEnabled,
                        cameraLookEnabled = s.liveCameraLookEnabled,
                        personalSensesEnabled = s.livePersonalSensesEnabled,
                    )
                },
            )
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = keyPoolManager,
                liveClient = object : GeminiLiveClient(OkHttpClient()) {},
                audioEngine = object : LiveDuplexAudioEngine(app) {
                    override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
                    override fun stop() {}
                    override fun interruptPlayback() {}
                    override fun setMicMuted(muted: Boolean) {}
                },
                webRtcClient = mockTransport,
                overlayController = object : LiveOverlayController(app) {
                    override fun canDrawOverlays(): Boolean = false
                },
                actionExecutor = executor,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
                jarvisMemoryStore = memStore,
            )

            settingsState.value = settingsState.value.copy(liveTransportMode = LiveTransportMode.WEBRTC)
            coordinator.startLiveSession(micAvailable = true)
            val deadline = System.currentTimeMillis() + 5_000L
            while (capturedConfig == null && System.currentTimeMillis() < deadline) {
                testScheduler.runCurrent()
                Thread.sleep(15L)
            }

            val cfg = requireNotNull(capturedConfig) { "capturedConfig should be populated after startLiveSession" }
            assertTrue(cfg.systemInstruction.contains("CURRENT LIVE CAPABILITIES"))
            assertTrue(cfg.systemInstruction.contains("Coding Kotlin"))
            assertTrue(cfg.systemInstruction.contains("53 TOOLS"))

            val cb = requireNotNull(capturedCallbacks) { "capturedCallbacks should be populated after connect" }
            cb.onSetupComplete()
            runCurrent()
            assertEquals(LiveConnectionState.LIVE, coordinator.uiState.value.connectionState)

            // Verify proactive incoming notification forwards to active live transport & transcript
            LiveNotificationBridge.emitIncomingForTesting(
                LiveNotificationSnapshot(
                    key = "wa-proactive-1",
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    title = "Budi",
                    text = "Meet jam 3 ya Bos",
                    canReply = true,
                ),
            )
            runCurrent()
            assertTrue(sentTexts.any { it.contains("[INCOMING_NOTIFICATION]") && it.contains("Meet jam 3 ya Bos") })
            assertTrue(coordinator.uiState.value.transcripts.any { it.text.contains("Notifikasi masuk (WhatsApp)") })

            // Verify sensitive confirmation gate blocks reply_notification until approved/denied
            assertTrue(
                LivePrivacyGuard.requiresUserApproval(
                    canonicalTool = "reply_notification",
                    args = JSONObject().put("notification_key", "k1").put("message", "Oke"),
                    foregroundPackage = "com.adamstudio.workspace",
                    confirmSensitiveActions = true,
                ),
            )
            assertFalse(
                LivePrivacyGuard.requiresUserApproval(
                    canonicalTool = "reply_notification",
                    args = JSONObject().put("notification_key", "k1").put("message", "Oke"),
                    foregroundPackage = "com.adamstudio.workspace",
                    confirmSensitiveActions = false,
                ),
            )
            // Banking apps stay strictly gated even when confirmSensitiveActions is false
            assertTrue(
                LivePrivacyGuard.requiresUserApproval(
                    canonicalTool = "tap_node",
                    args = JSONObject().put("index", 0),
                    foregroundPackage = "id.dana",
                    confirmSensitiveActions = false,
                ),
            )

            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "call-reply-1",
                        name = "reply_notification",
                        argsJson = """{"notification_key":"wa-1","message":"Siap bos"}""",
                    ),
                ),
            )
            val approvalDeadline = System.currentTimeMillis() + 5_000L
            while (coordinator.uiState.value.pendingActionApproval == null && System.currentTimeMillis() < approvalDeadline) {
                testScheduler.runCurrent()
                Thread.sleep(15L)
            }
            assertNotNull(coordinator.uiState.value.pendingActionApproval)
            coordinator.denyPendingAction()
            val responseDeadline = System.currentTimeMillis() + 5_000L
            while (toolResponses.none { it.first == "call-reply-1" && it.second.optBoolean("deniedByUser") } && System.currentTimeMillis() < responseDeadline) {
                testScheduler.runCurrent()
                Thread.sleep(15L)
            }
            assertTrue(toolResponses.any { it.first == "call-reply-1" && it.second.optBoolean("deniedByUser") })

            coordinator.stopLiveSession()
            runCurrent()
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
            coordinator.release()
        } finally {
            scope.cancel()
            db.close()
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun `LiveSessionSettingsPanel J A R V I S intelligence switches, clear memory button, and 7 sensor permission triggers work E2E`() {
        var memoryEnabled = true
        var clearedMemory = false
        var workspaceEnabled = true
        var notifEnabled = true
        var proactiveAlerts = true
        var personalSensesEnabled = true
        var cameraLookEnabled = true
        var confirmSensitive = true
        val requestedPerms = mutableListOf<String>()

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
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                        personaStyle = LivePersonaStyle.JARVIS_ADAM,
                        memoryEnabled = memoryEnabled,
                        notificationAccessEnabled = notifEnabled,
                        proactiveNotifAlerts = proactiveAlerts,
                        confirmSensitiveActions = confirmSensitive,
                        workspaceBridgeEnabled = workspaceEnabled,
                        cameraLookEnabled = cameraLookEnabled,
                        personalSensesEnabled = personalSensesEnabled,
                        capabilitiesStatus = LiveCapabilitiesStatus(
                            notificationListenerGranted = false,
                            contactsGranted = true,
                            calendarGranted = false,
                            locationGranted = true,
                            cameraGranted = false,
                            dndPolicyGranted = false,
                            writeSettingsGranted = false,
                        ),
                        savedMemoriesCount = 3,
                        savedRoutinesCount = 1,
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
                    onToggleMemoryEnabled = { memoryEnabled = it },
                    onClearJarvisMemories = { clearedMemory = true },
                    onToggleNotificationAccessEnabled = { notifEnabled = it },
                    onToggleProactiveNotifAlerts = { proactiveAlerts = it },
                    onToggleConfirmSensitiveActions = { confirmSensitive = it },
                    onToggleWorkspaceBridgeEnabled = { workspaceEnabled = it },
                    onToggleCameraLookEnabled = { cameraLookEnabled = it },
                    onTogglePersonalSensesEnabled = { personalSensesEnabled = it },
                    onRequestNotificationAccessPermission = { requestedPerms.add("notif") },
                    onRequestCameraPermission = { requestedPerms.add("camera") },
                    onRequestCalendarPermission = { requestedPerms.add("calendar") },
                    onRequestDndPolicyPermission = { requestedPerms.add("dnd") },
                    onRequestWriteSettingsPermission = { requestedPerms.add("write_settings") },
                )
            }
        }

        // Scroll to J.A.R.V.I.S. intelligence card and toggle switches + clear memory
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_memory_switch"))
        composeRule.onNodeWithText("SUB-AGENT & KECERDASAN J.A.R.V.I.S.").assertIsDisplayed()
        composeRule.onNodeWithText("3 memori · 1 rutin").assertIsDisplayed()

        composeRule.onNodeWithTag("live_memory_switch").performClick()
        composeRule.onNodeWithTag("live_clear_memory_button").performClick()
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_confirm_sensitive_switch"))
        composeRule.onNodeWithTag("live_workspace_bridge_switch").performClick()
        composeRule.onNodeWithTag("live_proactive_notif_switch").performClick()
        composeRule.onNodeWithTag("live_personal_senses_switch").performClick()
        composeRule.onNodeWithTag("live_camera_look_switch").performClick()
        composeRule.onNodeWithTag("live_confirm_sensitive_switch").performClick()

        // Scroll to Panca Indera Permissions card (2/7 active)
        composeRule.onNodeWithTag("live_settings_list").performScrollToNode(hasTestTag("live_perm_write_settings_button"))
        composeRule.onNodeWithText("IZIN PANCA INDERA ANDROID").assertIsDisplayed()
        composeRule.onNodeWithText("2/7 aktif").assertIsDisplayed()

        composeRule.onNodeWithTag("live_perm_notif_button").performClick()
        composeRule.onNodeWithTag("live_perm_camera_button").performClick()
        composeRule.onNodeWithTag("live_perm_calendar_button").performClick()
        composeRule.onNodeWithTag("live_perm_dnd_button").performClick()
        composeRule.onNodeWithTag("live_perm_write_settings_button").performClick()
        composeRule.waitForIdle()

        assertFalse(memoryEnabled)
        assertTrue(clearedMemory)
        assertFalse(workspaceEnabled)
        assertFalse(proactiveAlerts)
        assertFalse(personalSensesEnabled)
        assertFalse(cameraLookEnabled)
        assertFalse(confirmSensitive)
        assertEquals(listOf("notif", "camera", "calendar", "dnd", "write_settings"), requestedPerms)
    }
}
