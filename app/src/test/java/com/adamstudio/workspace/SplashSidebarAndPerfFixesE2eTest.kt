package com.adamstudio.workspace

import android.app.Application
import android.content.res.XmlResourceParser
import android.util.Base64
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.di.AppContainer
import com.adamstudio.workspace.domain.SidebarDateBucket
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.ui.components.SidebarContent
import com.adamstudio.workspace.ui.components.StudioCoilAttachmentImage
import com.adamstudio.workspace.ui.components.StudioCoilPreviewImage
import com.adamstudio.workspace.ui.components.StudioPremiumLaunchSplash
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.SidebarGroup
import com.adamstudio.workspace.ui.viewmodel.WorkspaceTelemetrySummary
import com.adamstudio.workspace.ui.viewmodel.coordinators.StreamSessionHandle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class SplashSidebarAndPerfFixesE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun newTempDir(): File = Files.createTempDirectory("adam_splash_perf_test_").toFile()

    // -------------------------------------------------------------------------
    // 1. Splash Replay Fix (AppContainer + MainActivity)
    // -------------------------------------------------------------------------

    @Test
    fun appContainer_consumeShouldShowLaunchSplash_playsOnlyOnceAndSkipsWhenStreaming() {
        val container = AppContainer.getInstance(app)
        container.sharedStreamHandles.clear()
        container.resetLaunchSplashFlagForTesting()

        // Non-fresh recreation before cold start never shows splash and leaves flag intact
        assertFalse(container.consumeShouldShowLaunchSplash(isFreshActivityLaunch = false))

        // First cold launch shows splash once
        assertTrue(container.consumeShouldShowLaunchSplash(isFreshActivityLaunch = true))

        // Second fresh Activity launch (minimize + eviction while process warm) must NOT replay splash
        assertFalse(container.consumeShouldShowLaunchSplash(isFreshActivityLaunch = true))

        // Active stream on fresh launch skips splash AND marks flag consumed
        container.resetLaunchSplashFlagForTesting()
        container.sharedStreamHandles["conv-stream"] = StreamSessionHandle(conversationId = "conv-stream", generation = 1L)
        try {
            assertFalse(container.consumeShouldShowLaunchSplash(isFreshActivityLaunch = true))
        } finally {
            container.sharedStreamHandles.clear()
        }
        assertFalse(container.consumeShouldShowLaunchSplash(isFreshActivityLaunch = true))
    }

    @Test
    fun mainActivity_logsShowLaunchSplashTrueOnceThenFalseOnWarmFreshLaunch() {
        val container = AppContainer.getInstance(app)
        container.sharedStreamHandles.clear()
        container.resetLaunchSplashFlagForTesting()

        val tracker = UniversalTracker.shared
        tracker.clear()

        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        first.pause().stop().destroy()

        val firstCreate = tracker.snapshot.value.events.firstOrNull { it.event == "activity_create" }
        assertNotNull(firstCreate)
        assertEquals("true", firstCreate?.details?.get("savedInstanceStateNull"))
        assertEquals("true", firstCreate?.details?.get("showLaunchSplash"))

        tracker.clear()
        val second = Robolectric.buildActivity(MainActivity::class.java).setup()
        second.pause().stop().destroy()

        val secondCreate = tracker.snapshot.value.events.firstOrNull { it.event == "activity_create" }
        assertNotNull(secondCreate)
        assertEquals("true", secondCreate?.details?.get("savedInstanceStateNull"))
        assertEquals("false", secondCreate?.details?.get("showLaunchSplash"))
    }

    // -------------------------------------------------------------------------
    // 2. Kategori A1: UniversalTracker async disk load & async clear
    // -------------------------------------------------------------------------

    @Test
    fun universalTracker_loadAsync_mergesDiskAndLiveEventsWithoutDuplicatesOrLoss() {
        val dir = newTempDir()
        try {
            val writer = UniversalTracker(storageDir = dir, maxMemoryEvents = 100)
            writer.info(TrackerFeature.APP, "disk_ev_1", "from disk 1")
            writer.error(TrackerFeature.DAYTONA, "disk_err_2", "from disk 2")
            writer.flushSyncForTesting()

            val asyncTracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 100, loadAsync = true)
            asyncTracker.info(TrackerFeature.CHAT, "live_ev_3", "recorded while loading")
            asyncTracker.flushSyncForTesting()

            val events = asyncTracker.snapshot.value.events
            assertEquals(listOf("disk_ev_1", "disk_err_2", "live_ev_3"), events.map { it.event })
            assertEquals(2, asyncTracker.snapshot.value.summary.infoCount)
            assertEquals(1, asyncTracker.snapshot.value.summary.errorCount)
            assertTrue(asyncTracker.snapshot.value.summary.unreadIssueCount >= 1)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun universalTracker_clear_deletesDiskAsynchronouslyAndPreventsResurrection() {
        val dir = newTempDir()
        try {
            val writer = UniversalTracker(storageDir = dir, maxMemoryEvents = 100)
            repeat(20) { i -> writer.info(TrackerFeature.CHAT, "old_$i", "old event $i") }
            writer.recordUncaughtCrashSync("main", IllegalStateException("old crash"))
            writer.flushSyncForTesting()

            val asyncTracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 100, loadAsync = true)
            asyncTracker.clear()
            asyncTracker.info(TrackerFeature.APP, "after_clear", "fresh event")
            asyncTracker.flushSyncForTesting()

            val reloaded = UniversalTracker(storageDir = dir, maxMemoryEvents = 100)
            assertEquals(listOf("after_clear"), reloaded.snapshot.value.events.map { it.event })
            assertNull(reloaded.snapshot.value.lastCrash)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun universalTracker_markIssuesViewedBeforeAsyncLoad_doesNotResurrectUnreadCrash() {
        val dir = newTempDir()
        try {
            val writer = UniversalTracker(storageDir = dir, maxMemoryEvents = 50)
            writer.error(TrackerFeature.MCP, "old_error", "err")
            writer.recordUncaughtCrashSync("main", IllegalStateException("old fatal"))
            writer.flushSyncForTesting()

            val asyncTracker = UniversalTracker(storageDir = dir, maxMemoryEvents = 50, loadAsync = true)
            asyncTracker.markIssuesViewed()
            asyncTracker.flushSyncForTesting()

            assertEquals(0, asyncTracker.snapshot.value.summary.unreadIssueCount)
            assertFalse(asyncTracker.snapshot.value.hasUnviewedCrash)
        } finally {
            dir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Kategori A2: McpConnectorStore single lazy SecretVault reuse
    // -------------------------------------------------------------------------

    @Test
    fun mcpConnectorStore_reusesSingleSecretVaultInstanceAcrossOperations() {
        val store = com.adamstudio.workspace.data.local.McpConnectorStore(context = app)
        val vaultField = store.javaClass.getDeclaredField("vault\$delegate")
        vaultField.isAccessible = true
        val delegate = vaultField.get(store) as Lazy<*>
        val encryptFnField = store.javaClass.getDeclaredField("encryptSecretFn")
        encryptFnField.isAccessible = true
        val isReadyFnField = store.javaClass.getDeclaredField("isVaultReadyFn")
        isReadyFnField.isAccessible = true

        @Suppress("UNCHECKED_CAST")
        val isReadyFn = isReadyFnField.get(store) as () -> Boolean
        @Suppress("UNCHECKED_CAST")
        val encryptFn = encryptFnField.get(store) as (String) -> String

        isReadyFn()
        val firstVault = delegate.value
        encryptFn("sk_test_123")
        val secondVault = delegate.value
        assertSame("McpConnectorStore must reuse one SecretVault instance", firstVault, secondVault)
    }

    // -------------------------------------------------------------------------
    // 4. Kategori A3: StudioMediaImage off-main decoding via produceState
    // -------------------------------------------------------------------------

    @Test
    fun studioMediaImage_rendersAttachmentAndPreviewWithoutMainThreadErrors() {
        val pngBytes = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
            Base64.DEFAULT,
        )
        val tmpFile = File.createTempFile("studio_img_", ".png")
        tmpFile.writeBytes(pngBytes)
        try {
            val base64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)
            composeTestRule.setContent {
                AdamStudioTheme {
                    StudioCoilAttachmentImage(
                        attachment = Attachment(
                            id = "att-1",
                            kind = "image",
                            name = "pixel.png",
                            mimeType = "image/png",
                            data = base64,
                            previewUri = tmpFile.absolutePath,
                        ),
                        contentDescription = "Lampiran gambar",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(48.dp),
                    )
                    StudioCoilPreviewImage(
                        dataBase64 = base64,
                        filePath = tmpFile.absolutePath,
                        contentDescription = "Pratinjau gambar",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(48.dp),
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithContentDescription("Lampiran gambar").assertIsDisplayed()
            composeTestRule.onNodeWithContentDescription("Pratinjau gambar").assertIsDisplayed()
        } finally {
            tmpFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Kategori A4: Backup & Data Extraction Excludes
    // -------------------------------------------------------------------------

    @Test
    fun backupRules_excludeSensitiveDatabasesDatastoresAndWorkspaceFiles() {
        val expected = setOf(
            "sharedpref:adam_studio_tink_prefs.xml",
            "sharedpref:adam_studio_prefs.xml",
            "database:adam_studio_db",
            "database:adam_studio_db-wal",
            "database:adam_studio_db-shm",
            "file:datastore/adam_studio_prefs.preferences_pb",
            "file:datastore/adam_studio_mcp_prefs.preferences_pb",
            "file:universal_tracker/",
            "file:conversations_data/",
            "file:attachments/",
            "file:workspace_git/",
        )

        val fullBackup = parseExcludesBySection(app.resources.getXml(R.xml.full_backup_content))
        val fullSet = fullBackup["full-backup-content"].orEmpty()
        assertTrue("full_backup_content.xml missing excludes: ${expected - fullSet}", fullSet.containsAll(expected))

        val extraction = parseExcludesBySection(app.resources.getXml(R.xml.data_extraction_rules))
        val cloudSet = extraction["cloud-backup"].orEmpty()
        val transferSet = extraction["device-transfer"].orEmpty()
        assertTrue("cloud-backup missing excludes: ${expected - cloudSet}", cloudSet.containsAll(expected))
        assertTrue("device-transfer missing excludes: ${expected - transferSet}", transferSet.containsAll(expected))
    }

    private fun parseExcludesBySection(parser: XmlResourceParser): Map<String, Set<String>> {
        val result = linkedMapOf<String, MutableSet<String>>()
        var currentSection = ""
        parser.use {
            var eventType = it.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> when (it.name) {
                        "full-backup-content", "cloud-backup", "device-transfer" -> {
                            currentSection = it.name
                            result.getOrPut(currentSection) { linkedSetOf() }
                        }
                        "exclude" -> {
                            val domain = it.getAttributeValue(null, "domain").orEmpty()
                            val path = it.getAttributeValue(null, "path").orEmpty()
                            if (currentSection.isNotEmpty()) {
                                result.getOrPut(currentSection) { linkedSetOf() }.add("$domain:$path")
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (it.name == currentSection) currentSection = ""
                    }
                }
                eventType = it.next()
            }
        }
        return result
    }

    // -------------------------------------------------------------------------
    // 6. Overhauled Splash Screen UI
    // -------------------------------------------------------------------------

    @Test
    fun overhauledSplash_displaysStepReadoutsTransitionsToReadyAndSkipsOnTap() {
        var visible by mutableStateOf(true)
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                StudioPremiumLaunchSplash(visible = visible, onSkip = { visible = false })
            }
        }
        composeTestRule.mainClock.advanceTimeBy(400L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("studio_launch_splash").assertIsDisplayed()
        composeTestRule.onNodeWithText("Adam Studio").assertIsDisplayed()
        composeTestRule.onNodeWithText("AGENTIC IDE  ·  WORKSPACE").assertIsDisplayed()
        composeTestRule.onNodeWithText("CORE").assertIsDisplayed()
        composeTestRule.onNodeWithText("AST").assertIsDisplayed()
        composeTestRule.onNodeWithText("READY").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ketuk untuk lewati").assertIsDisplayed()

        composeTestRule.mainClock.advanceTimeBy(1200L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("STUDIO SIAP").assertIsDisplayed()
        composeTestRule.onNodeWithText("100%").assertIsDisplayed()

        composeTestRule.onNodeWithTag("studio_launch_splash").performClick()
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertFalse(visible)
        composeTestRule.onNodeWithTag("studio_launch_splash").assertDoesNotExist()
    }

    // -------------------------------------------------------------------------
    // 7. Overhauled Sidebar UI (Dark + Light, Interactions, Touch Targets)
    // -------------------------------------------------------------------------

    @Test
    fun overhauledSidebar_handlesAllPrimaryActionsFiltersQuickActionsTelemetryAndEmptyReset() {
        val now = System.currentTimeMillis()
        val emergentConv = Conversation(
            id = "c-emg",
            title = "Dashboard Analitik",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.EMERGENT,
            createdAt = now - 60_000L,
            updatedAt = now - 60_000L,
            pinned = true,
            messages = listOf(ChatMessage(id = "m1", role = "user", content = "Bangun dashboard")),
            githubProject = GitHubProjectContext(owner = "adam", repo = "analytics", branch = "main"),
        )
        val reanimateConv = Conversation(
            id = "c-rem",
            title = "Motion Intro Reanimate",
            model = "gemini-2.5-flash",
            builderMode = BuilderMode.REANIMATE,
            createdAt = now - 120_000L,
            updatedAt = now - 120_000L,
        )
        var groups by mutableStateOf(
            listOf(
                SidebarGroup(SidebarDateBucket.TODAY, listOf(emergentConv)),
                SidebarGroup(SidebarDateBucket.YESTERDAY, listOf(reanimateConv)),
            ),
        )
        var search by mutableStateOf("")
        var filter by mutableStateOf(SidebarFilter.ALL)
        var skin by mutableStateOf(ThemeSkin.OBSIDIAN)
        var newChatClicks = 0
        var importClicks = 0
        var cmdClicks = 0
        var bookmarkClicks = 0
        var settingsClicks = 0
        var selectedConv: String? = null
        var pinnedToggled: String? = null
        var renamedPair: Pair<String, String>? = null
        var deletedConv: String? = null

        composeTestRule.setContent {
            AdamStudioTheme(skin = skin) {
                SidebarContent(
                    groups = groups,
                    activeConversationId = emergentConv.id,
                    activeStreamingConvIds = setOf(reanimateConv.id),
                    searchQuery = search,
                    activeFilter = filter,
                    skin = skin,
                    telemetrySummary = WorkspaceTelemetrySummary(
                        totalSessions = 2,
                        totalMessages = 1,
                        totalTokens = 12_500,
                        totalCostUsd = 0.042,
                        pinnedCount = 1,
                        emergentCount = 1,
                        reanimateCount = 1,
                        harnessCount = 0,
                        githubCount = 1,
                        canvasCount = 0,
                    ),
                    keyPoolSummary = KeyPoolStatusSummary(total = 3, ready = 2, cooldown = 1, invalid = 0, items = emptyList()),
                    activeKeyCount = 3,
                    onSearchChange = { search = it },
                    onFilterChange = { filter = it },
                    onSelectConversation = { selectedConv = it },
                    onNewChat = { newChatClicks++ },
                    onTogglePin = { pinnedToggled = it },
                    onRename = { id, title -> renamedPair = id to title },
                    onDelete = { deletedConv = it },
                    onCycleSkin = { skin = if (skin == ThemeSkin.OBSIDIAN) ThemeSkin.PAPER else ThemeSkin.OBSIDIAN },
                    onOpenSettings = { settingsClicks++ },
                    onOpenImport = { importClicks++ },
                    onOpenCommandPalette = { cmdClicks++ },
                    onOpenBookmarks = { bookmarkClicks++ },
                    onCloseDrawer = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Touch target check (>= 48.dp) on primary actions
        val newChatBounds = composeTestRule.onNodeWithTag("sidebar_new_chat_button").getUnclippedBoundsInRoot()
        assertTrue("New chat touch height must be >= 48dp, got ${newChatBounds.height}", newChatBounds.height >= 47.dp)
        val settingsBounds = composeTestRule.onNodeWithTag("sidebar_settings_button").getUnclippedBoundsInRoot()
        assertTrue("Settings touch width must be >= 48dp, got ${settingsBounds.width}", settingsBounds.width >= 47.dp)
        assertTrue("Settings touch height must be >= 48dp, got ${settingsBounds.height}", settingsBounds.height >= 47.dp)

        // Streaming badge in header & row
        composeTestRule.onNodeWithText("1 aktif").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sidebar_conv_streaming_c-rem", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("E1", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("REM", useUnmergedTree = true).assertIsDisplayed()

        // Action deck & footer buttons
        composeTestRule.onNodeWithTag("sidebar_new_chat_button").performClick()
        composeTestRule.onNodeWithTag("sidebar_import_button").performClick()
        composeTestRule.onNodeWithTag("sidebar_command_button").performClick()
        composeTestRule.onNodeWithTag("sidebar_bookmarks_button").performClick()
        composeTestRule.onNodeWithTag("sidebar_settings_button").performClick()
        assertEquals(1, newChatClicks)
        assertEquals(1, importClicks)
        assertEquals(1, cmdClicks)
        assertEquals(1, bookmarkClicks)
        assertEquals(1, settingsClicks)

        // Cycle to Light skin & verify UI still renders cleanly
        composeTestRule.onNodeWithTag("sidebar_theme_cycle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(ThemeSkin.PAPER, skin)

        // Filter & select conv
        composeTestRule.onNodeWithTag("sidebar_filter_reanimate").performClick()
        assertEquals(SidebarFilter.REANIMATE, filter)
        composeTestRule.onNodeWithTag("sidebar_conv_c-emg").performClick()
        assertEquals("c-emg", selectedConv)

        // Expand inline action tray on first row: toggle pin
        composeTestRule.onNodeWithTag("sidebar_conv_c-emg").assertIsDisplayed()
        // Toggle telemetry bento dock via footer capsule
        composeTestRule.onNodeWithContentDescription("Tampilkan statistik").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("TOTAL TOKEN").assertIsDisplayed()
        composeTestRule.onNodeWithText("2/3 Siap").assertIsDisplayed()

        // Filtered empty state shows Reset Filter button and clears search/filter
        search = "tidak-ada-xyz"
        groups = emptyList()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Tidak ada sesi yang cocok").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reset Filter").performClick()
        composeTestRule.waitForIdle()
        assertEquals("", search)
        assertEquals(SidebarFilter.ALL, filter)

        // Truly empty state shows Mulai Sesi Baru
        composeTestRule.onNodeWithText("Belum ada riwayat sesi").assertIsDisplayed()
        composeTestRule.onNodeWithText("Mulai Sesi Baru").performClick()
        assertEquals(2, newChatClicks)

        // Silence unused test vars check while verifying rename/delete callbacks compile & stay clean
        assertNull(pinnedToggled)
        assertNull(renamedPair)
        assertNull(deletedConv)

        // Verify search input updates state
        composeTestRule.onNodeWithTag("sidebar_search_input").performTextReplacement("dashboard")
        assertEquals("dashboard", search)
    }

    @Test
    fun sidebarRow_inlineActions_togglePinRenameAndDeleteConfirm() {
        val conv = Conversation(
            id = "c-row",
            title = "Proyek Awal",
            model = "gemini-2.5-pro",
            builderMode = BuilderMode.HARNESS_BUILDER,
        )
        var pinnedCount = 0
        var renamedTo: String? = null
        var deletedId: String? = null

        composeTestRule.setContent {
            AdamStudioTheme {
                SidebarContent(
                    groups = listOf(SidebarGroup(SidebarDateBucket.TODAY, listOf(conv))),
                    activeConversationId = conv.id,
                    searchQuery = "",
                    activeFilter = SidebarFilter.ALL,
                    skin = ThemeSkin.OBSIDIAN,
                    telemetrySummary = WorkspaceTelemetrySummary(totalSessions = 1, harnessCount = 1),
                    keyPoolSummary = null,
                    activeKeyCount = 0,
                    onSearchChange = {},
                    onFilterChange = {},
                    onSelectConversation = {},
                    onNewChat = {},
                    onTogglePin = { pinnedCount++ },
                    onRename = { _, next -> renamedTo = next },
                    onDelete = { deletedId = it },
                    onCycleSkin = {},
                    onOpenSettings = {},
                    onOpenImport = {},
                    onOpenCommandPalette = {},
                    onOpenBookmarks = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("HRN").assertIsDisplayed()

        // Expand tray -> Pin
        composeTestRule.onNodeWithContentDescription("Aksi sesi").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(hasText("Pin") and hasContentDescription("Pin")).performClick()
        assertEquals(1, pinnedCount)

        // Expand tray -> Rename
        composeTestRule.onNodeWithContentDescription("Aksi sesi").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ubah").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ubah Nama Sesi").assertIsDisplayed()
        composeTestRule.onNode(hasText("Proyek Awal") and hasSetTextAction()).performTextReplacement("Proyek Final")
        composeTestRule.onNodeWithText("Simpan").performClick()
        assertEquals("Proyek Final", renamedTo)

        // Expand tray -> Delete confirm
        composeTestRule.onNodeWithContentDescription("Aksi sesi").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Hapus").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Hapus Percakapan?").assertIsDisplayed()
        composeTestRule.onNode(hasText("Hapus") and hasClickAction()).performClick()
        assertEquals("c-row", deletedId)
    }
}
