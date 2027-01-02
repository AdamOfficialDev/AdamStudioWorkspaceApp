package com.adamstudio.workspace

import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.adamstudio.workspace.data.local.HistoricalExitRecord
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.local.UniversalTrackerExitReporter
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.ui.dialogs.SettingsDataTab
import com.adamstudio.workspace.ui.dialogs.UniversalTrackerDialog
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class UniversalTrackerExitReporterE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun newTempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "ut-exit-test-${UUID.randomUUID()}").apply { mkdirs() }

    @Test
    fun anrExit_recordsFatalWithRedactedBoundedTrace_persistsAndDedupsAcrossReload() {
        val dir = newTempDir()
        try {
            val hugeTrace = buildString {
                append("DALVIK THREADS (12):\n")
                append("\"main\" prio=5 tid=1 Blocked api_key=AIzaSyAnrSecretValue123456\n")
                repeat(400) { idx ->
                    append("  at com.adamstudio.workspace.Work.step$idx(Work.kt:$idx)\n")
                }
            }
            val snippet = UniversalTrackerExitReporter.readBoundedAnrTrace(
                ByteArrayInputStream(hugeTrace.toByteArray(Charsets.UTF_8)),
            )
            assertNotNull(snippet)
            assertTrue(
                "Trace snippet must be bounded (got ${snippet!!.length})",
                snippet.length <= UniversalTrackerExitReporter.MAX_ANR_TRACE_CHARS + 20,
            )
            assertTrue("Long ANR trace must indicate truncation", snippet.endsWith("...[truncated]"))
            assertFalse("Trace snippet must redact secrets", snippet.contains("AIzaSyAnrSecretValue123456"))
            assertTrue(snippet.contains("[REDACTED]"))

            val tracker = UniversalTracker(storageDir = dir)
            val exits = listOf(
                HistoricalExitRecord(
                    timestampMs = 1_700_000_050_000L,
                    pid = 4242,
                    reason = UniversalTrackerExitReporter.REASON_ANR,
                    status = 0,
                    importance = 100,
                    pssKb = 256L * 1024L,
                    rssKb = 512L * 1024L,
                    processName = "com.aistudio.adamstudio.kxmzpq",
                    description = "Input dispatching timed out token=tok_secret_999",
                    traceSnippet = snippet,
                ),
            )

            val firstCount = UniversalTrackerExitReporter.processRecords(tracker, exits)
            assertEquals(1, firstCount)
            tracker.flushSyncForTesting()

            val snap = tracker.snapshot.value
            val anrEvent = snap.events.single { it.event == "exit_anr" }
            assertEquals(TrackerLevel.FATAL, anrEvent.level)
            assertEquals(1_700_000_050_000L, anrEvent.timestampMs)
            assertEquals("ANR", anrEvent.details["exitReason"])
            assertEquals("256.0", anrEvent.details["pssMb"])
            assertEquals("512.0", anrEvent.details["rssMb"])
            assertFalse(anrEvent.message.contains("tok_secret_999"))
            assertTrue(snap.hasUnviewedCrash)
            assertEquals(1, snap.summary.unreadIssueCount)
            assertEquals("ApplicationExitInfo.ANR", snap.lastCrash?.exceptionClass)
            assertNotNull(anrEvent.stackTrace)

            // Reload simulating next process launch and re-feed the exact same OS exit list.
            val reloaded = UniversalTracker(storageDir = dir)
            val secondCount = UniversalTrackerExitReporter.processRecords(reloaded, exits)
            assertEquals("Already-processed ANR must not be re-logged after restart", 0, secondCount)
            assertEquals(1, reloaded.snapshot.value.summary.fatalCount)
            assertTrue(reloaded.snapshot.value.hasUnviewedCrash)
            assertEquals(1_700_000_050_000L, reloaded.lastProcessedExitTimestampMs())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeCrash_lowMemory_signaled_andNormalExits_areClassifiedAccurately() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir)
            val records = listOf(
                HistoricalExitRecord(
                    timestampMs = 10_000L,
                    pid = 101,
                    reason = UniversalTrackerExitReporter.REASON_USER_REQUESTED,
                    status = 0,
                    importance = 400,
                    pssKb = 64_000L,
                    rssKb = 96_000L,
                    processName = "com.adamstudio",
                    description = "remove task",
                ),
                HistoricalExitRecord(
                    timestampMs = 20_000L,
                    pid = 102,
                    reason = UniversalTrackerExitReporter.REASON_EXIT_SELF,
                    status = 0,
                    importance = 100,
                    pssKb = 32_000L,
                    rssKb = 48_000L,
                    processName = "com.adamstudio",
                    description = "clean exit",
                ),
                HistoricalExitRecord(
                    timestampMs = 30_000L,
                    pid = 103,
                    reason = UniversalTrackerExitReporter.REASON_LOW_MEMORY,
                    status = 0,
                    importance = 300,
                    pssKb = 450_000L,
                    rssKb = 620_000L,
                    processName = "com.adamstudio",
                    description = "lmk kill",
                ),
                HistoricalExitRecord(
                    timestampMs = 40_000L,
                    pid = 104,
                    reason = UniversalTrackerExitReporter.REASON_SIGNALED,
                    status = 9, // SIGKILL
                    importance = 200,
                    pssKb = 200_000L,
                    rssKb = 300_000L,
                    processName = "com.adamstudio",
                    description = "killed by signal 9",
                ),
                HistoricalExitRecord(
                    timestampMs = 50_000L,
                    pid = 105,
                    reason = UniversalTrackerExitReporter.REASON_CRASH_NATIVE,
                    status = 11, // SIGSEGV
                    importance = 100,
                    pssKb = 180_000L,
                    rssKb = 240_000L,
                    processName = "com.adamstudio",
                    description = "Native SIGSEGV in libfoo.so",
                ),
            )

            val recorded = UniversalTrackerExitReporter.processRecords(tracker, records)
            assertEquals(5, recorded)
            val snap = tracker.snapshot.value

            val byName = snap.events.associateBy { it.event }
            assertEquals(TrackerLevel.INFO, byName["exit_user_requested"]?.level)
            assertEquals(TrackerLevel.INFO, byName["exit_self"]?.level)
            assertEquals(TrackerLevel.ERROR, byName["exit_low_memory"]?.level)
            assertEquals(TrackerLevel.ERROR, byName["exit_signaled"]?.level)
            assertEquals(TrackerLevel.FATAL, byName["exit_crash_native"]?.level)

            // Only ERROR + FATAL count as unread issues (LOW_MEMORY + SIGKILL + CRASH_NATIVE = 3).
            assertEquals(3, snap.summary.unreadIssueCount)
            assertTrue(snap.hasUnviewedCrash)
            assertEquals("ApplicationExitInfo.CRASH_NATIVE", snap.lastCrash?.exceptionClass)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reasonCrash_deduplicatesMatchingUncaughtCrash_butRecordsUnrecordedCrash() {
        val dir = newTempDir()
        try {
            val clock = 500_000L
            val tracker = UniversalTracker(storageDir = dir, timeProvider = { clock })
            tracker.recordUncaughtCrashSync(
                threadName = "main",
                throwable = IllegalStateException("Already captured"),
            )
            assertEquals(1, tracker.snapshot.value.summary.fatalCount)
            assertEquals(1, tracker.snapshot.value.summary.unreadIssueCount)

            val records = listOf(
                // Within ±15s of uncaught_crash -> must be deduplicated
                HistoricalExitRecord(
                    timestampMs = clock + 1_200L,
                    pid = 201,
                    reason = UniversalTrackerExitReporter.REASON_CRASH,
                    status = 0,
                    importance = 100,
                    pssKb = 100_000L,
                    rssKb = 150_000L,
                    processName = "com.adamstudio",
                    description = "Duplicate JVM crash",
                ),
                // Much later crash with no matching uncaught_crash -> must be recorded
                HistoricalExitRecord(
                    timestampMs = clock + 120_000L,
                    pid = 202,
                    reason = UniversalTrackerExitReporter.REASON_CRASH,
                    status = 0,
                    importance = 100,
                    pssKb = 110_000L,
                    rssKb = 160_000L,
                    processName = "com.adamstudio",
                    description = "Early crash before handler",
                ),
            )

            val recorded = UniversalTrackerExitReporter.processRecords(tracker, records)
            assertEquals(1, recorded)
            val snap = tracker.snapshot.value
            assertEquals(2, snap.summary.fatalCount)
            assertTrue(snap.events.any { it.event == "exit_crash_unrecorded" })
            assertEquals(clock + 120_000L, tracker.lastProcessedExitTimestampMs())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fatalSigsegvSignaled_andAnrDialogBadge_surfaceVisibly() {
        val dir = newTempDir()
        try {
            val tracker = UniversalTracker(storageDir = dir)
            UniversalTrackerExitReporter.processRecords(
                tracker,
                listOf(
                    HistoricalExitRecord(
                        timestampMs = 99_000L,
                        pid = 301,
                        reason = UniversalTrackerExitReporter.REASON_SIGNALED,
                        status = 11, // SIGSEGV
                        importance = 100,
                        pssKb = 90_000L,
                        rssKb = 120_000L,
                        processName = "com.adamstudio",
                        description = "SIGSEGV",
                    ),
                ),
            )
            val snap = tracker.snapshot.value
            assertEquals(TrackerLevel.FATAL, snap.events.single().level)
            assertEquals("exit_signaled_fatal", snap.events.single().event)
            assertTrue(snap.hasUnviewedCrash)

            composeRule.setContent {
                AdamStudioTheme {
                    UniversalTrackerDialog(
                        snapshot = snap,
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
            composeRule.onNodeWithTag("tracker_last_crash_banner").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tracker_last_crash_details", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun settingsDataTab_showsCrashBadgeForUnviewedHistoricalAnr() {
        composeRule.setContent {
            AdamStudioTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier.verticalScroll(
                        androidx.compose.foundation.rememberScrollState(),
                    ),
                ) {
                    SettingsDataTab(
                        includeSecretsInBackup = false,
                        onIncludeSecretsChange = {},
                        onExportBackup = {},
                        onImportBackup = {},
                        onRequestClearAll = {},
                        onOpenUniversalTracker = {},
                        trackerUnreadIssueCount = 1,
                        trackerHasUnviewedCrash = true,
                        onShowToast = {},
                    )
                }
            }
        }
        composeRule.onNodeWithTag("settings_tracker_unread_badge", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("CRASH").assertIsDisplayed()
    }
}
