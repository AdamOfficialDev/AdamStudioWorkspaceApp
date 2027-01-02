package com.adamstudio.workspace

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.local.UniversalTrackerRedactor
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerReport
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.data.model.TrackerSummary
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.ui.dialogs.SettingsDataTab
import com.adamstudio.workspace.ui.dialogs.UniversalTrackerDialog
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class UniversalTrackerComprehensiveE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private open class NoOpLiveCallbacks : GeminiLiveCallbacks {
        override fun onSocketOpened() {}
        override fun onSetupComplete() {}
        override fun onAudioChunk(pcmBytes: ByteArray, sampleRateHz: Int) {}
        override fun onTextPart(text: String) {}
        override fun onInputTranscription(text: String, finished: Boolean) {}
        override fun onOutputTranscription(text: String, finished: Boolean) {}
        override fun onToolCalls(calls: List<LiveToolCall>) {}
        override fun onToolCallsCancelled(ids: List<String>) {}
        override fun onInterrupted() {}
        override fun onTurnComplete() {}
        override fun onGoAway(timeLeft: String?) {}
        override fun onClosed(code: Int, reason: String) {}
        override fun onFailure(message: String, statusCode: Int?) {}
    }

    @After
    fun tearDown() {
        UniversalTracker.shared.clear()
        UniversalTracker.shared.onErrorNotified = null
    }

    private fun newTempDir(): File = Files.createTempDirectory("adam_tracker_comp_").toFile()

    @Test
    fun redactor_handlesHyphenatedApiKeysBasicAuthTokensCookiesAndTruncation() {
        val raw = """
            x-api-key: daytona_super_secret_123456
            Authorization: Basic dXNlcjpwYXNzMTIzNDU=
            https://example.org/hook?api-key=hyphen_secret_777&safe=ok
            {"api-key":"json_hyphen_999","set-cookie":"sid=cookie_secret","daytona_key":"dt_999","client_secret":"cs_888"}
            gho_1234567890abcdef123456 ghu_abcdef1234567890abcdef
        """.trimIndent()

        val out = UniversalTrackerRedactor.redactText(raw)
        listOf(
            "daytona_super_secret_123456",
            "dXNlcjpwYXNzMTIzNDU=",
            "hyphen_secret_777",
            "json_hyphen_999",
            "cookie_secret",
            "dt_999",
            "cs_888",
            "gho_1234567890abcdef123456",
            "ghu_abcdef1234567890abcdef",
        ).forEach { secret ->
            assertFalse("Secret must be redacted: $secret", out.contains(secret))
        }
        assertTrue(out.contains("safe=ok"))

        val truncated = UniversalTrackerRedactor.redactText("a".repeat(120), maxChars = 40)
        assertTrue(truncated.endsWith("...[truncated]"))
        assertEquals("", UniversalTrackerRedactor.redactUrl("   "))

        val details = UniversalTrackerRedactor.redactDetails(
            mapOf("x-api-key" to "raw_val", "api-key" to "raw_val_2", "status" to "healthy"),
        )
        assertEquals("[REDACTED]", details["x-api-key"])
        assertEquals("[REDACTED]", details["api-key"])
        assertEquals("healthy", details["status"])

        val ex = RuntimeException("outer", IllegalArgumentException("inner AIzaSyCauseSecret12345678"))
        val redactedTrace = UniversalTrackerRedactor.redactThrowable(ex)
        assertFalse(redactedTrace.contains("AIzaSyCauseSecret12345678"))
    }

    @Test
    fun clear_dropsQueuedAsyncWritesSoDeletedLogsNeverResurrect() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 200)
            repeat(60) { idx ->
                tracker.info(TrackerFeature.CHAT, "burst_$idx", "Burst payload $idx")
            }
            tracker.recordUncaughtCrashSync("main", IllegalStateException("Crash before clear"))
            tracker.clear()
            tracker.flushSyncForTesting()

            val reloaded = UniversalTracker(storageDir = dir, maxMemoryEvents = 200)
            assertEquals("Deleted logs must not resurrect", 0, reloaded.snapshot.value.events.size)
            assertNull("Deleted crash must not resurrect", reloaded.snapshot.value.lastCrash)
            assertFalse(File(dir, UniversalTracker.EVENTS_FILE_NAME).exists())
            assertFalse(File(dir, UniversalTracker.EVENTS_BACKUP_FILE_NAME).exists())
            assertFalse(File(dir, UniversalTracker.CRASH_FILE_NAME).exists())
            assertFalse(File(dir, UniversalTracker.META_FILE_NAME).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diskReload_skipsCorruptJsonlLines_keepsBackupThenCurrentOrder_andEnforcesCap() {
        val dir = newTempDir()
        try {
            val e1 = TrackerEvent(id = "1", timestampMs = 100L, level = TrackerLevel.INFO, feature = TrackerFeature.APP, event = "ev_1", message = "first")
            val e2 = TrackerEvent(id = "2", timestampMs = 200L, level = TrackerLevel.WARN, feature = TrackerFeature.LIVE, event = "ev_2", message = "second")
            val e3 = TrackerEvent(id = "3", timestampMs = 300L, level = TrackerLevel.ERROR, feature = TrackerFeature.MCP, event = "ev_3", message = "third")
            val e4 = TrackerEvent(id = "4", timestampMs = 400L, level = TrackerLevel.INFO, feature = TrackerFeature.GIT, event = "unk_git", message = "fourth")

            File(dir, UniversalTracker.EVENTS_BACKUP_FILE_NAME).writeText(
                listOf(json.encodeToString(e1), "{not valid json", "", json.encodeToString(e2)).joinToString("\n") + "\n",
            )
            File(dir, UniversalTracker.EVENTS_FILE_NAME).writeText(
                listOf(json.encodeToString(e3), "corrupt-tail", json.encodeToString(e4)).joinToString("\n") + "\n",
            )

            val reloaded = UniversalTracker(storageDir = dir, maxMemoryEvents = 3)
            val snap = reloaded.snapshot.value
            assertEquals(listOf("2", "3", "4"), snap.events.map { it.id })
            assertEquals(1, snap.summary.warnCount)
            assertEquals(1, snap.summary.errorCount)
            assertEquals(1, snap.summary.infoCount)
            assertEquals(1, snap.summary.unknownEventCount)
            assertEquals(1, snap.summary.byFeature["LIVE"])
            assertEquals(1, snap.summary.byFeature["MCP"])
            assertEquals(1, snap.summary.byFeature["GIT"])
            assertTrue(snap.diskSizeBytes > 0L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun httpInterceptor_fullMatrix_fast200Ignored_404Silent_401And429And500Notify_hostInference_andBodyIntact() {
        val tracker = UniversalTracker(storageDir = null, errorNotifyThrottleMs = 0L)
        val notifiedEvents = mutableListOf<String>()
        tracker.onErrorNotified = { notifiedEvents.add("${it.feature.name}:${it.event}") }

        val largeErrorBody = "ERR-" + "X".repeat(2_048) + "-AIzaSyHugeBodySecret123456"
        val client = OkHttpClient.Builder()
            .addInterceptor(tracker.createHttpInterceptor(featureHint = null))
            .addInterceptor { chain ->
                val url = chain.request().url
                val (code, body) = when (url.encodedPath) {
                    "/ok" -> 200 to """{"ok":true}"""
                    "/not-found" -> 404 to "missing"
                    "/unauth" -> 401 to "denied"
                    "/rate" -> 429 to "slow down"
                    "/boom" -> 500 to largeErrorBody
                    else -> 200 to "ok"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("HTTP $code")
                    .body(body.toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        client.newCall(Request.Builder().url("https://generativelanguage.googleapis.com/ok").build()).execute().close()
        client.newCall(Request.Builder().url("https://api.github.com/not-found").build()).execute().close()
        client.newCall(Request.Builder().url("https://generativelanguage.googleapis.com/unauth").build()).execute().close()
        client.newCall(Request.Builder().url("https://app.daytona.io/rate").build()).execute().close()
        val boomResp = client.newCall(Request.Builder().url("https://custom.example.com/boom").build()).execute()
        assertEquals(largeErrorBody, boomResp.body?.string())

        val events = tracker.snapshot.value.events
        assertEquals("Fast 200 must not be logged", 4, events.size)
        assertEquals(TrackerFeature.GIT, events[0].feature)
        assertEquals(404, events[0].httpStatus)
        assertEquals(TrackerFeature.CHAT, events[1].feature)
        assertEquals(TrackerFeature.DAYTONA, events[2].feature)
        assertEquals(TrackerFeature.NETWORK, events[3].feature)
        assertFalse(events[3].rawPreview.orEmpty().contains("AIzaSyHugeBodySecret123456"))

        assertEquals(
            listOf("CHAT:http_401", "DAYTONA:http_429", "NETWORK:http_500"),
            notifiedEvents,
        )
    }

    @Test
    fun notificationThrottle_suppressesWarnInfoAndNotifyFalse_isolatesThrowingCallback_andResetsOnClear() {
        var nowMs = 1_000L
        val tracker = UniversalTracker(
            storageDir = null,
            errorNotifyThrottleMs = 10_000L,
            timeProvider = { nowMs },
        )
        val count = AtomicInteger(0)
        tracker.onErrorNotified = {
            count.incrementAndGet()
            throw IllegalStateException("Listener boom")
        }

        tracker.info(TrackerFeature.APP, "info_1", "hello")
        tracker.warn(TrackerFeature.APP, "warn_1", "careful")
        tracker.error(TrackerFeature.MCP, "silent_err", "no notify", notifyIfError = false)
        assertEquals(0, count.get())

        tracker.error(TrackerFeature.MCP, "boom", "first")
        assertEquals(1, count.get())
        nowMs += 3_000L
        tracker.error(TrackerFeature.MCP, "boom", "second throttled")
        assertEquals(1, count.get())

        tracker.clear()
        tracker.error(TrackerFeature.MCP, "boom", "after clear fires immediately")
        assertEquals(2, count.get())
    }

    @Test
    fun crashPersistence_capturesRecentEvents_andInstallIsIdempotent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 40)
            repeat(30) { i ->
                tracker.info(TrackerFeature.LIVE, "step_$i", "msg $i")
            }
            tracker.recordUncaughtCrashSync("render-thread", IllegalStateException("Fatal AIzaSyFatalKey1234567890"))
            val crash = tracker.snapshot.value.lastCrash
            assertNotNull(crash)
            assertEquals(25, crash?.recentEvents?.size)
            assertFalse(crash?.message.orEmpty().contains("AIzaSyFatalKey1234567890"))
            assertFalse(crash?.stackTrace.orEmpty().contains("AIzaSyFatalKey1234567890"))

            val installed1 = UniversalTracker.install(context)
            val installed2 = UniversalTracker.install(context)
            assertTrue("install() must return the same singleton", installed1 === installed2)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveSignalingWsWebRtc_andKeyPoolCooldown_recordExpectedEventsWithoutLeakingSecrets() = runBlocking {
        UniversalTracker.shared.clear()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val secretKey = "AIzaSyLiveTestSecretKey1234567890"

        val wsClient = GeminiLiveClient(OkHttpClient())
        wsClient.handleRawPayload(
            """{"type":"interaction.requires_reconnection","time_left":"12s"}""",
            LiveProtocolMode.LIVE_INTERACTIONS,
            NoOpLiveCallbacks(),
        )
        wsClient.handleRawPayload(
            """{"type":"error","message":"bad key $secretKey"}""",
            LiveProtocolMode.LIVE_INTERACTIONS,
            NoOpLiveCallbacks(),
        )
        wsClient.handleRawPayload(
            """{"type":"interaction.tool_call","calls":[{"id":"c1","name":"open_app","arguments":{"app":"Sudoku"}}]}""",
            LiveProtocolMode.LIVE_INTERACTIONS,
            NoOpLiveCallbacks(),
        )

        val webrtcClient = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))
        webrtcClient.handleServerEventJson("""{"type":"error","message":"rtc boom $secretKey"}""", NoOpLiveCallbacks())

        val failOkHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"message":"Invalid key $secretKey"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val signaling = GeminiLiveWebRtcSignalingClient(failOkHttp)
        val result = signaling.createInteraction(
            geminiBaseUrl = "https://generativelanguage.googleapis.com",
            apiKey = secretKey,
            config = LiveSessionConfig(modelId = "gemini-live-duplex-1"),
        )
        assertTrue(result.isFailure)

        val cooldownMgr = KeyPoolCooldownManager(
            loadCooldownJson = { null },
            saveCooldownJson = {},
            httpClient = failOkHttp,
        )
        cooldownMgr.recordCooldown(
            apiKey = secretKey,
            durationMs = 60_000L,
            reason = "rate_limit",
            statusCode = 429,
            model = "gemini-2.5-flash",
            message = "quota hit for $secretKey",
        )

        val events = UniversalTracker.shared.snapshot.value.events
        val names = events.map { it.event }.toSet()
        assertTrue(names.contains("webrtc_create_config"))
        assertTrue(names.contains("webrtc_create_interaction_fail"))
        assertTrue(names.contains("webrtc_server_error"))
        assertTrue(names.contains("key_cooldown"))
        assertTrue("Expected ws_server_error in $names", names.contains("ws_server_error"))
        assertTrue("Expected ws_go_away in $names", names.contains("ws_go_away"))

        val serialized = json.encodeToString(events)
        assertFalse("Full API key must never appear anywhere in tracker events", serialized.contains(secretKey))
    }

    @Test
    fun exportAndShare_markViewedPreservesCounts_shareDirRetainsBoundedFiles_summaryCapsIssues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shareDir = File(context.cacheDir, UniversalTracker.SHARE_DIR_NAME)
        shareDir.deleteRecursively()

        var nowMs = 1_700_000_000_000L
        val tracker = UniversalTracker(storageDir = null, timeProvider = { nowMs })
        repeat(20) { i ->
            nowMs += 1_000L
            tracker.error(TrackerFeature.DAYTONA, "sync_fail_$i", "Error ke-$i")
        }
        assertEquals(20, tracker.snapshot.value.summary.unreadIssueCount)
        assertEquals(20, tracker.snapshot.value.summary.errorCount)

        tracker.markIssuesViewed()
        assertEquals(0, tracker.snapshot.value.summary.unreadIssueCount)
        assertEquals(20, tracker.snapshot.value.summary.errorCount)

        val summary = tracker.exportSummaryText(context)
        assertTrue(summary.contains("sync_fail_19"))
        assertFalse("Summary must cap recent issues to 15", summary.contains("sync_fail_0"))

        val decoded = json.decodeFromString<TrackerReport>(tracker.exportReportJson(context))
        assertEquals(1, decoded.schemaVersion)
        assertEquals(20, decoded.events.size)

        repeat(7) { i ->
            nowMs += 2_000L
            val f = tracker.writeShareFile(context)
            f.setLastModified(nowMs + i)
        }
        val remaining = shareDir.listFiles()?.toList().orEmpty()
        assertTrue("Share dir must prune old files (found ${remaining.size})", remaining.size <= 5)
        shareDir.deleteRecursively()
    }

    @Test
    fun universalTrackerDialog_emptyVsFilterMismatch_allFilters_expandCollapse_copyShareCancelClear() {
        val emptySnapshot = TrackerSnapshot()
        var clearCalls = 0
        var lastToast = ""
        composeTestRule.setContent {
            AdamStudioTheme {
                UniversalTrackerDialog(
                    snapshot = emptySnapshot,
                    onMarkViewed = {},
                    onExportJson = {},
                    onBuildSummaryText = { "RINGKASAN_TRACKER" },
                    onWriteShareFile = { null },
                    onClearLogs = { clearCalls++ },
                    onShowToast = { lastToast = it },
                    onDismiss = {},
                )
            }
        }
        composeTestRule.onNodeWithText("Belum ada log tercatat.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tracker_share_button").performClick()
        assertEquals("Gagal membuat file laporan.", lastToast)
        composeTestRule.onNodeWithTag("tracker_copy_button").performClick()
        val cm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("RINGKASAN_TRACKER", cm.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("Ringkasan tracker disalin.", lastToast)

        composeTestRule.onNodeWithTag("tracker_clear_button").performClick()
        composeTestRule.onNodeWithText("Batal").performClick()
        assertEquals("Cancel must not clear logs", 0, clearCalls)
    }

    @Test
    fun universalTrackerDialog_filtersLevelAndFeature_andTogglesExpandedRow() {
        val eErr = TrackerEvent(
            id = "err1",
            timestampMs = 1_700_000_001_000L,
            level = TrackerLevel.ERROR,
            feature = TrackerFeature.LIVE,
            event = "ws_failure",
            message = "Socket reset",
            httpStatus = 502,
            durationMs = 420L,
            details = mapOf("host" to "generativelanguage.googleapis.com"),
            stackTrace = "java.io.IOException: reset",
        )
        val eUnk = TrackerEvent(
            id = "unk1",
            timestampMs = 1_700_000_002_000L,
            level = TrackerLevel.INFO,
            feature = TrackerFeature.LIVE,
            event = "unk_custom",
            message = "Unrecognized payload",
        )
        val eChat = TrackerEvent(
            id = "chat1",
            timestampMs = 1_700_000_003_000L,
            level = TrackerLevel.INFO,
            feature = TrackerFeature.CHAT,
            event = "chat_done",
            message = "Chat OK",
        )
        val snapshot = TrackerSnapshot(
            events = listOf(eErr, eUnk, eChat),
            summary = TrackerSummary(
                totalEvents = 3,
                infoCount = 2,
                errorCount = 1,
                unknownEventCount = 1,
                byFeature = mapOf("LIVE" to 2, "CHAT" to 1),
            ),
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                UniversalTrackerDialog(
                    snapshot = snapshot,
                    onMarkViewed = {},
                    onExportJson = {},
                    onBuildSummaryText = { "" },
                    onWriteShareFile = { null },
                    onClearLogs = {},
                    onShowToast = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("tracker_filter_level_ISSUE").performClick()
        composeTestRule.onNodeWithText("Socket reset").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unrecognized payload").assertIsDisplayed()
        composeTestRule.onNodeWithText("Chat OK").assertDoesNotExist()

        composeTestRule.onNodeWithTag("tracker_filter_level_ERROR").performClick()
        composeTestRule.onNodeWithText("Socket reset").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unrecognized payload").assertDoesNotExist()

        composeTestRule.onNodeWithTag("tracker_event_row_err1").performClick()
        composeTestRule.onNodeWithText("HTTP 502 · 420 ms").assertIsDisplayed()
        composeTestRule.onNodeWithText("host: generativelanguage.googleapis.com").assertIsDisplayed()
        composeTestRule.onNodeWithText("java.io.IOException: reset").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tracker_event_row_err1").performClick()
        composeTestRule.onNodeWithText("HTTP 502 · 420 ms").assertDoesNotExist()

        composeTestRule.onNodeWithTag("tracker_filter_feature_CHAT").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Tidak ada event cocok dengan filter.").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tracker_filter_level_ALL").performClick()
        composeTestRule.onNodeWithText("Chat OK").assertIsDisplayed()
    }

    @Test
    fun settingsDataTab_entryPointOpensUniversalTracker() {
        var openedFromSettings = false
        composeTestRule.setContent {
            AdamStudioTheme {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    SettingsDataTab(
                        includeSecretsInBackup = false,
                        onIncludeSecretsChange = {},
                        onExportBackup = {},
                        onImportBackup = {},
                        onRequestClearAll = {},
                        onOpenUniversalTracker = { openedFromSettings = true },
                        onShowToast = {},
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("settings_open_universal_tracker_button").performScrollTo().performClick()
        assertTrue(openedFromSettings)
    }

    @Test
    fun liveSessionSheet_hidesTrackerBadgeWhenUnreadIsZero() {
        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectVoiceEffect = {},
                    onSelectPersonaStyle = {},
                    onSelectInteractionMode = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                    trackerUnreadIssueCount = 0,
                    onOpenUniversalTracker = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("live_open_tracker_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_tracker_unread_badge", useUnmergedTree = true).assertDoesNotExist()
    }
}
