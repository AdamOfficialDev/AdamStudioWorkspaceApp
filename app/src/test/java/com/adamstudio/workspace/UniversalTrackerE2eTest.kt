package com.adamstudio.workspace

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.local.UniversalTrackerRedactor
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerReport
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.data.model.TrackerSummary
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.ui.dialogs.UniversalTrackerDialog
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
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
class UniversalTrackerE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true }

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

    private fun newTempDir(): File = Files.createTempDirectory("adam_tracker_test_").toFile()

    @Test
    fun redactor_stripsAllKnownSecretFormats() {
        val raw = """
            url=https://generativelanguage.googleapis.com/v1beta/models?key=AIzaSySecretKey1234567890&auth_token=tok_abc999
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.supersecret.sig
            gh=ghp_1234567890abcdefghij123456 pat=github_pat_1234567890abcdefghijklmno
            {"api_key":"secret_val_1","password":"my_password","ok":true}
            x-goog-api-key: AIzaSyHeaderKey1234567890
        """.trimIndent()

        val redacted = UniversalTrackerRedactor.redactText(raw)
        assertFalse(redacted.contains("AIzaSySecretKey1234567890"))
        assertFalse(redacted.contains("tok_abc999"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(redacted.contains("ghp_1234567890abcdefghij123456"))
        assertFalse(redacted.contains("github_pat_1234567890abcdefghijklmno"))
        assertFalse(redacted.contains("secret_val_1"))
        assertFalse(redacted.contains("my_password"))
        assertFalse(redacted.contains("AIzaSyHeaderKey1234567890"))
        assertTrue(redacted.contains("[REDACTED]"))

        val details = UniversalTrackerRedactor.redactDetails(
            mapOf("apiKey" to "raw_secret", "model" to "gemini-live-duplex-1"),
        )
        assertEquals("[REDACTED]", details["apiKey"])
        assertEquals("gemini-live-duplex-1", details["model"])
    }

    @Test
    fun diskRotation_andCrashPersistence_surviveReload() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(
                storageDir = dir,
                maxFileBytes = 900L,
                maxMemoryEvents = 25,
            )
            repeat(18) { idx ->
                tracker.info(
                    feature = TrackerFeature.LIVE,
                    event = "tick_$idx",
                    message = "Event payload number $idx with extra text to trigger JSONL file rotation cleanly.",
                )
            }
            tracker.flushSyncForTesting()
            val currentFile = File(dir, UniversalTracker.EVENTS_FILE_NAME)
            val backupFile = File(dir, UniversalTracker.EVENTS_BACKUP_FILE_NAME)
            assertTrue("Current JSONL must exist", currentFile.exists())
            assertTrue("Backup JSONL must be created on rotation", backupFile.exists())

            tracker.recordUncaughtCrashSync(
                threadName = "main",
                throwable = IllegalStateException("Boom AIzaSyCrashSecret12345678"),
            )

            val reloaded = UniversalTracker(storageDir = dir, maxFileBytes = 900L, maxMemoryEvents = 25)
            val snap = reloaded.snapshot.value
            assertNotNull("Last crash must persist across reload", snap.lastCrash)
            assertEquals("java.lang.IllegalStateException", snap.lastCrash?.exceptionClass)
            assertFalse(snap.lastCrash?.message.orEmpty().contains("AIzaSyCrashSecret12345678"))
            assertTrue(snap.summary.fatalCount >= 1)
            assertTrue(snap.events.size <= 25)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun httpInterceptor_logs4xx5xxAndIoError_withoutConsumingBodyOrLeakingSecrets() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir)
            val errorJson = """{"error":"bad key","api_key":"AIzaSyBodySecret12345678"}"""
            val okClient = OkHttpClient.Builder()
                .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.DAYTONA))
                .addInterceptor { chain ->
                    val req = chain.request()
                    if (req.url.encodedPath.contains("boom-io")) {
                        throw IOException("Network down")
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(500)
                        .message("Internal Error")
                        .body(errorJson.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()

            val resp = okClient.newCall(
                Request.Builder().url("https://api.daytona.io/v1/sandboxes?token=secret_tok_123").build(),
            ).execute()
            assertEquals(500, resp.code)
            assertEquals(errorJson, resp.body?.string())

            var ioThrown = false
            try {
                okClient.newCall(Request.Builder().url("https://api.daytona.io/v1/boom-io").build()).execute()
            } catch (_: IOException) {
                ioThrown = true
            }
            assertTrue(ioThrown)

            val events = tracker.snapshot.value.events
            assertEquals(2, events.size)
            assertEquals("http_500", events[0].event)
            assertEquals(500, events[0].httpStatus)
            assertFalse(events[0].details["url"].orEmpty().contains("secret_tok_123"))
            assertFalse(events[0].rawPreview.orEmpty().contains("AIzaSyBodySecret12345678"))
            assertEquals("http_io_error", events[1].event)
            assertEquals(TrackerFeature.DAYTONA, events[1].feature)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun errorNotification_isThrottledPerFeatureAndEvent() {
        var nowMs = 1_000L
        val tracker = UniversalTracker(
            storageDir = null,
            errorNotifyThrottleMs = 10_000L,
            timeProvider = { nowMs },
        )
        val notified = AtomicInteger(0)
        tracker.onErrorNotified = { notified.incrementAndGet() }

        tracker.error(TrackerFeature.MCP, "mcp_fail", "fail 1")
        nowMs += 2_000L
        tracker.error(TrackerFeature.MCP, "mcp_fail", "fail 2 (throttled)")
        assertEquals(1, notified.get())

        nowMs += 1_000L
        tracker.error(TrackerFeature.GIT, "git_fail", "distinct event fires")
        assertEquals(2, notified.get())

        nowMs += 11_000L
        tracker.error(TrackerFeature.MCP, "mcp_fail", "fail 3 after window")
        assertEquals(3, notified.get())
    }

    @Test
    fun liveUnknownEvents_recordRedactedRawPreviewInTracker() {
        UniversalTracker.shared.clear()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val wsClient = GeminiLiveClient(OkHttpClient())
        val webrtcClient = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))

        val unknownWsJson = """{"type":"interaction.experimental_ping","secret":"AIzaSyWsSecret12345678","note":"hi"}"""
        wsClient.handleRawPayload(unknownWsJson, LiveProtocolMode.LIVE_INTERACTIONS, NoOpLiveCallbacks())

        val unknownRtcJson = """{"type":"mystery.rtc.event","token":"tok_rtc_secret_999"}"""
        webrtcClient.handleServerEventJson(unknownRtcJson, NoOpLiveCallbacks())

        val events = UniversalTracker.shared.snapshot.value.events
        val wsEv = events.firstOrNull { it.event == "unk_ws_event" }
        val rtcEv = events.firstOrNull { it.event == "unk_webrtc_event" }
        assertNotNull("Unknown WS event must be logged", wsEv)
        assertNotNull("Unknown WebRTC event must be logged", rtcEv)
        assertFalse(wsEv?.rawPreview.orEmpty().contains("AIzaSyWsSecret12345678"))
        assertTrue(wsEv?.rawPreview.orEmpty().contains("interaction.experimental_ping"))
        assertFalse(rtcEv?.rawPreview.orEmpty().contains("tok_rtc_secret_999"))
        assertTrue(UniversalTracker.shared.snapshot.value.summary.unknownEventCount >= 2)
    }

    @Test
    fun exportReportJson_andWriteShareFile_produceValidSchema() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tracker = UniversalTracker(storageDir = null)
        tracker.info(TrackerFeature.CHAT, "chat_ok", "ok")
        tracker.error(TrackerFeature.HOSTING, "host_fail", "port failed")
        tracker.recordUncaughtCrashSync("worker", RuntimeException("crash test"))

        val rawJson = tracker.exportReportJson(context)
        val decoded = json.decodeFromString<TrackerReport>(rawJson)
        assertEquals(1, decoded.schemaVersion)
        assertNotNull(decoded.lastCrash)
        assertTrue(decoded.summary.errorCount >= 1)
        assertTrue(decoded.summary.fatalCount >= 1)

        val summary = tracker.exportSummaryText(context)
        assertTrue(summary.contains("Universal Tracker"))
        assertTrue(summary.contains("host_fail"))

        val shareFile = tracker.writeShareFile(context)
        assertTrue(shareFile.exists())
        assertTrue(shareFile.length() > 50L)
        shareFile.delete()
    }

    @Test
    fun universalTrackerDialog_filtersExpandsAndClears() {
        val ev1 = TrackerEvent(
            id = "e1",
            timestampMs = 1_700_000_001_000L,
            level = TrackerLevel.ERROR,
            feature = TrackerFeature.LIVE,
            event = "unk_webrtc_event",
            message = "Unknown event dari server Duplex",
            rawPreview = """{"type":"weird.evt"}""",
        )
        val ev2 = TrackerEvent(
            id = "e2",
            timestampMs = 1_700_000_002_000L,
            level = TrackerLevel.INFO,
            feature = TrackerFeature.CHAT,
            event = "chat_info",
            message = "Streaming selesai normal",
        )
        val snapshot = TrackerSnapshot(
            events = listOf(ev1, ev2),
            summary = TrackerSummary(
                totalEvents = 2,
                infoCount = 1,
                errorCount = 1,
                unknownEventCount = 1,
                unreadIssueCount = 1,
                byFeature = mapOf("LIVE" to 1, "CHAT" to 1),
            ),
            lastCrash = TrackerLastCrash(
                timestampMs = 1_700_000_000_000L,
                threadName = "main",
                exceptionClass = "java.lang.RuntimeException",
                message = "Sample persisted crash",
            ),
            diskSizeBytes = 4_096L,
        )

        var viewedCalled = false
        var downloadCalled = false
        var clearedCalled = false

        composeTestRule.setContent {
            AdamStudioTheme {
                UniversalTrackerDialog(
                    snapshot = snapshot,
                    onMarkViewed = { viewedCalled = true },
                    onExportJson = { downloadCalled = true },
                    onBuildSummaryText = { "summary" },
                    onWriteShareFile = { null },
                    onClearLogs = { clearedCalled = true },
                    onShowToast = {},
                    onDismiss = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("universal_tracker_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tracker_last_crash_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unknown event dari server Duplex").assertIsDisplayed()
        assertTrue(viewedCalled)

        composeTestRule.onNodeWithTag("tracker_event_row_e1").performClick()
        composeTestRule.onNodeWithText("Preview:\n{\"type\":\"weird.evt\"}").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tracker_filter_level_WARN").performClick()
        composeTestRule.onNodeWithTag("tracker_empty_state").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tracker_filter_level_ALL").performClick()
        composeTestRule.onNodeWithTag("tracker_download_button").performClick()
        assertTrue(downloadCalled)

        composeTestRule.onNodeWithTag("tracker_clear_button").performClick()
        composeTestRule.onNodeWithTag("tracker_clear_confirm_button").performClick()
        assertTrue(clearedCalled)
    }

    @Test
    fun liveSessionSheet_showsTrackerBadgeAndInvokesCallback() {
        var openedTracker = false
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
                    trackerUnreadIssueCount = 3,
                    onOpenUniversalTracker = { openedTracker = true },
                )
            }
        }

        composeTestRule.onNodeWithTag("live_open_tracker_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_tracker_unread_badge", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_open_tracker_button").performClick()
        assertTrue(openedTracker)
    }
}
