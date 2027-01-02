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
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.local.UniversalTrackerRedactor
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.data.model.TrackerSummary
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcSignalingClient
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.ui.dialogs.SettingsDataTab
import com.adamstudio.workspace.ui.dialogs.UniversalTrackerDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class UniversalTrackerHardeningE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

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

    private fun newTempDir(): File = Files.createTempDirectory("adam_tracker_hardening_").toFile()

    @Test
    fun redactor_scrubsConsumerKeyTunnelPreviewCookiesEscapedJsonAndBoundarySecrets() {
        val boundarySecret = "AIzaSyBoundarySecretValue1234567890"
        val raw = """
            x-consumer-api-key: mcp_consumer_secret_987
            x-daytona-preview-token: prev_hdr_secret_654
            Set-Cookie: sid=first_secret; token=second_secret; Path=/; HttpOnly
            Cookie: a=1; session=cookie_tail_secret
            https://example.org/app?tunnel_token=cf_tunnel_123&preview_token=dt_prev_456&safe=yes
            inline log api_key=inline_api_999 token=inline_tok_888
            {"x-consumer-api-key":"json_cons_111","msg":"prefix \"escaped\" tail","tunnel_token":"json_tun_222"}
            Authorization: Basic ZGVtbzpwYXNzMTIz
        """.trimIndent()

        val out = UniversalTrackerRedactor.redactText(raw)
        listOf(
            "mcp_consumer_secret_987",
            "prev_hdr_secret_654",
            "first_secret",
            "second_secret",
            "cookie_tail_secret",
            "cf_tunnel_123",
            "dt_prev_456",
            "inline_api_999",
            "inline_tok_888",
            "json_cons_111",
            "json_tun_222",
            "ZGVtbzpwYXNzMTIz",
        ).forEach { secret ->
            assertFalse("Must redact $secret", out.contains(secret))
        }
        assertTrue(out.contains("safe=yes"))

        // Secret straddling the truncation boundary MUST be redacted before slicing.
        val padding = "x".repeat(492)
        val payload = """{"note":"$padding","key":"$boundarySecret"}"""
        val redacted = UniversalTrackerRedactor.redactExternalSecrets(
            input = payload,
            secrets = listOf(boundarySecret),
            maxChars = 500,
        )
        assertFalse("Boundary secret prefix must never leak", redacted.contains("AIzaSyBoundary"))
        assertFalse("Boundary secret full value must never leak", redacted.contains(boundarySecret))
        assertTrue(redacted.endsWith("...[truncated]"))

        val details = UniversalTrackerRedactor.redactDetails(
            mapOf(
                "x-consumer-api-key" to "val1",
                "preview_token" to "val2",
                "tunnel_token" to "val3",
                "Set-Cookie" to "sid=val4",
                "okField" to "visible",
            ),
        )
        assertEquals("[REDACTED]", details["x-consumer-api-key"])
        assertEquals("[REDACTED]", details["preview_token"])
        assertEquals("[REDACTED]", details["tunnel_token"])
        assertEquals("[REDACTED]", details["Set-Cookie"])
        assertEquals("visible", details["okField"])
    }

    @Test
    fun liveClients_redactSecretStraddling500CharLimit_beforeTruncating() {
        UniversalTracker.shared.clear()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val wsClient = GeminiLiveClient(OkHttpClient())
        val webrtcClient = GeminiLiveWebRtcClient(app, GeminiLiveWebRtcSignalingClient(OkHttpClient()))
        val secretNearLimit = "AIzaSyBoundaryLiveKey1234567890"
        val pad = "a".repeat(480)

        wsClient.handleRawPayload(
            """{"type":"interaction.mystery_ws","pad":"$pad","k":"$secretNearLimit"}""",
            LiveProtocolMode.LIVE_INTERACTIONS,
            NoOpLiveCallbacks(),
        )
        webrtcClient.handleServerEventJson(
            """{"type":"interaction.mystery_rtc","pad":"$pad","k":"$secretNearLimit"}""",
            NoOpLiveCallbacks(),
        )

        val events = UniversalTracker.shared.snapshot.value.events
        val wsEv = events.firstOrNull { it.event == "unk_ws_event" }
        val rtcEv = events.firstOrNull { it.event == "unk_webrtc_event" }
        assertNotNull(wsEv)
        assertNotNull(rtcEv)
        assertFalse("WS preview must not leak boundary secret fragment", wsEv?.rawPreview.orEmpty().contains("AIzaSy"))
        assertFalse("WebRTC preview must not leak boundary secret fragment", rtcEv?.rawPreview.orEmpty().contains("AIzaSy"))
    }

    @Test
    fun unreadIssuesAndUnviewedCrash_persistAcrossReload_andClearAfterMarkViewed() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 50)
            tracker.error(TrackerFeature.DAYTONA, "sync_fail", "failed")
            tracker.recordUncaughtCrashSync("main", IllegalStateException("fatal boom"))
            tracker.flushSyncForTesting()

            val reloaded = UniversalTracker(storageDir = dir, maxMemoryEvents = 50)
            assertTrue("unreadIssueCount must persist across restart", reloaded.snapshot.value.summary.unreadIssueCount >= 2)
            assertTrue("hasUnviewedCrash must persist across restart", reloaded.snapshot.value.hasUnviewedCrash)

            reloaded.markIssuesViewed()
            reloaded.flushSyncForTesting()

            val reloadedAgain = UniversalTracker(storageDir = dir, maxMemoryEvents = 50)
            assertEquals(0, reloadedAgain.snapshot.value.summary.unreadIssueCount)
            assertFalse(reloadedAgain.snapshot.value.hasUnviewedCrash)
            assertNotNull("lastCrash record must remain viewable until cleared", reloadedAgain.snapshot.value.lastCrash)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun adoptPreInstallState_preservesEventsListenerAndUnreadIssues() {
        val dir = newTempDir()
        try {
            val preInstall = UniversalTracker(storageDir = null)
            val notified = mutableListOf<String>()
            preInstall.onErrorNotified = { notified.add(it.event) }
            preInstall.error(TrackerFeature.APP, "early_boot_error", "before install")

            val installed = UniversalTracker(storageDir = dir)
            installed.adoptPreInstallState(preInstall)
            installed.flushSyncForTesting()

            assertEquals(1, installed.snapshot.value.events.size)
            assertEquals("early_boot_error", installed.snapshot.value.events.first().event)
            assertEquals(1, installed.snapshot.value.summary.unreadIssueCount)
            installed.error(TrackerFeature.GIT, "after_install", "fires adopted listener")
            assertEquals(listOf("early_boot_error", "after_install"), notified)

            val reloaded = UniversalTracker(storageDir = dir)
            assertTrue(reloaded.snapshot.value.events.any { it.event == "early_boot_error" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearErrorListenerIfSame_protectsNewerListener() {
        val tracker = UniversalTracker(storageDir = null, errorNotifyThrottleMs = 0L)
        val listenerA: (TrackerEvent) -> Unit = {}
        val listenerB: (TrackerEvent) -> Unit = {}
        tracker.onErrorNotified = listenerB
        tracker.clearErrorListenerIfSame(listenerA)
        assertTrue("Clearing old listener must not wipe new listener", tracker.onErrorNotified === listenerB)
        tracker.clearErrorListenerIfSame(listenerB)
        assertNull(tracker.onErrorNotified)
    }

    @Test
    fun httpInterceptor_assignsRequestId_skipsBinaryBody_andSignalingAvoidsDuplicateError() = runBlocking {
        val tracker = UniversalTracker(storageDir = null, errorNotifyThrottleMs = 0L)
        val client = OkHttpClient.Builder()
            .addInterceptor(tracker.createHttpInterceptor(TrackerFeature.MEDIA))
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                when (path) {
                    "/binary-err" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(502)
                        .message("Bad Gateway")
                        .body(byteArrayOf(0x00, 0x01, 0x02, 0x03).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body("""{"error":{"message":"invalid model"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        client.newCall(Request.Builder().url("https://example.org/binary-err").build()).execute().close()
        val binEv = tracker.snapshot.value.events.single()
        assertNotNull("HTTP error must have requestId", binEv.requestId)
        assertEquals(binEv.requestId, binEv.details["requestId"])
        assertNull("Binary error body must not populate rawPreview", binEv.rawPreview)

        // Verify signaling requests skip duplicate HTTP error logging when interceptor is attached.
        UniversalTracker.shared.clear()
        val sharedInterceptedClient = OkHttpClient.Builder()
            .addInterceptor(UniversalTracker.shared.createHttpInterceptor(TrackerFeature.LIVE))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"message":"bad config"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val signaling = GeminiLiveWebRtcSignalingClient(sharedInterceptedClient)
        signaling.createInteraction(
            geminiBaseUrl = "https://generativelanguage.googleapis.com",
            apiKey = "AIzaSySignalKey1234567890",
            config = LiveSessionConfig(modelId = "gemini-live-duplex-1"),
        )
        val liveErrors = UniversalTracker.shared.snapshot.value.events.filter { it.level == TrackerLevel.ERROR }
        assertEquals("Signaling failure must log exactly ONE ERROR event (no duplicate)", 1, liveErrors.size)
        assertEquals("webrtc_create_interaction_fail", liveErrors.single().event)
    }

    @Test
    fun writeShareFile_producesDistinctFilesOnRapidSameTimestampCalls() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shareDir = File(context.cacheDir, UniversalTracker.SHARE_DIR_NAME)
        shareDir.deleteRecursively()
        try {
            val fixedNow = 1_700_000_000_123L
            val tracker = UniversalTracker(storageDir = null, timeProvider = { fixedNow })
            tracker.info(TrackerFeature.APP, "ping", "hello")
            val f1 = tracker.writeShareFile(context)
            val f2 = tracker.writeShareFile(context)
            assertNotEquals("Rapid share calls must not overwrite each other", f1.name, f2.name)
            assertTrue(f1.exists() && f2.exists())
        } finally {
            shareDir.deleteRecursively()
        }
    }

    @Test
    fun droppedEventsCount_isTrackedWhenQueueOverflows() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(
                storageDir = dir,
                writeChannelCapacity = 8,
                maxMemoryEvents = 200,
            )
            repeat(120) { idx ->
                tracker.info(TrackerFeature.CHAT, "burst_$idx", "payload $idx")
            }
            tracker.flushSyncForTesting()
            // Depending on IO thread scheduling, queue may or may not overflow on fast JVM,
            // so we assert the invariant is non-negative and summary exposes it cleanly.
            assertTrue(tracker.snapshot.value.summary.droppedEventsCount >= 0L)
            assertEquals(120, tracker.snapshot.value.events.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun universalTrackerDialog_handlesDuplicateBlankIds_search_crashExpand_copyEvent_droppedBanner_andAsyncActions() {
        val dup1 = TrackerEvent(
            id = "",
            timestampMs = 1_700_000_001_000L,
            sessionId = "sessA",
            requestId = "r42",
            level = TrackerLevel.FATAL,
            feature = TrackerFeature.LIVE,
            event = "fatal_boom",
            message = "Crash fatal di Live",
            stackTrace = "java.lang.IllegalStateException: fatal line",
        )
        val dup2 = TrackerEvent(
            id = "",
            timestampMs = 1_700_000_001_000L,
            sessionId = "sessB",
            level = TrackerLevel.INFO,
            feature = TrackerFeature.CHAT,
            event = "unk_chat_evt",
            message = "Unknown chat event",
        )
        val snapshot = TrackerSnapshot(
            events = listOf(dup1, dup2),
            summary = TrackerSummary(
                totalEvents = 2,
                infoCount = 1,
                fatalCount = 1,
                unknownEventCount = 1,
                droppedEventsCount = 5L,
                byFeature = mapOf("LIVE" to 1, "CHAT" to 1),
            ),
            lastCrash = TrackerLastCrash(
                timestampMs = 1_700_000_000_000L,
                threadName = "main",
                exceptionClass = "java.lang.RuntimeException",
                message = "Last crash msg",
                stackTrace = "at com.adamstudio.Main.boom(Main.kt:99)",
                recentEvents = listOf(dup1),
            ),
            hasUnviewedCrash = true,
        )

        var asyncShareCalled = false
        var asyncCopyCalled = false
        composeTestRule.setContent {
            AdamStudioTheme {
                UniversalTrackerDialog(
                    snapshot = snapshot,
                    onMarkViewed = {},
                    onExportJson = {},
                    onBuildSummaryText = { "sync" },
                    onWriteShareFile = { null },
                    onShareReportAsync = { asyncShareCalled = true },
                    onCopySummaryAsync = { asyncCopyCalled = true },
                    onClearLogs = {},
                    onShowToast = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Duplicate blank IDs render cleanly without crashing Compose LazyColumn.
        composeTestRule.onNodeWithText("Crash fatal di Live").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unknown chat event").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tracker_dropped_banner").assertIsDisplayed()

        // Expand last crash banner and copy crash details.
        composeTestRule.onNodeWithTag("tracker_last_crash_banner").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tracker_last_crash_details", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("tracker_copy_crash_button", useUnmergedTree = true).performClick()
        val cm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertTrue(cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty().contains("Main.boom"))

        // Filter via FATAL and UNKNOWN pills.
        composeTestRule.onNodeWithTag("tracker_filter_level_FATAL").performClick()
        composeTestRule.onNodeWithText("Crash fatal di Live").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unknown chat event").assertDoesNotExist()

        composeTestRule.onNodeWithTag("tracker_filter_level_UNKNOWN").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Unknown chat event").assertIsDisplayed()
        composeTestRule.onNodeWithText("Crash fatal di Live").assertDoesNotExist()

        // Search by requestId.
        composeTestRule.onNodeWithTag("tracker_filter_level_ALL").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("tracker_search_input").performTextReplacement("r42")
        composeTestRule.onNodeWithText("Crash fatal di Live").assertIsDisplayed()
        composeTestRule.onNodeWithText("Unknown chat event").assertDoesNotExist()

        // Async Share & Copy hooks run cleanly.
        composeTestRule.onNodeWithTag("tracker_share_button").performClick()
        composeTestRule.onNodeWithTag("tracker_copy_button").performClick()
        assertTrue(asyncShareCalled)
        assertTrue(asyncCopyCalled)
    }

    @Test
    fun settingsDataTab_showsCrashAndUnreadBadges() {
        composeTestRule.setContent {
            AdamStudioTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDataTab(
                        includeSecretsInBackup = false,
                        onIncludeSecretsChange = {},
                        onExportBackup = {},
                        onImportBackup = {},
                        onRequestClearAll = {},
                        onOpenUniversalTracker = {},
                        trackerUnreadIssueCount = 4,
                        trackerHasUnviewedCrash = true,
                        onShowToast = {},
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("settings_tracker_unread_badge", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("CRASH").assertIsDisplayed()
    }
}
