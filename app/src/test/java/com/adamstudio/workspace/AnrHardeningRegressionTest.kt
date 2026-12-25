package com.adamstudio.workspace

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.SETTINGS_JSON_KEY
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.UNLOCK_100_CAPACITY_KEY
import com.adamstudio.workspace.data.local.observeSettingsFromPreferences
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.ui.components.IdeCodeBlockCard
import com.adamstudio.workspace.ui.components.MarkdownInlineText
import com.adamstudio.workspace.ui.components.MarkdownRenderer
import com.adamstudio.workspace.ui.components.ThinkingCard
import com.adamstudio.workspace.ui.components.adaptiveCodeHighlightDebounceMs
import com.adamstudio.workspace.ui.components.buildStreamingHighlightFallback
import com.adamstudio.workspace.ui.components.extractThoughtPreviewSnippet
import com.adamstudio.workspace.ui.components.findInlineTokenRanges
import com.adamstudio.workspace.ui.components.hasMarkdownCodeFenceMarker
import com.adamstudio.workspace.ui.components.shouldParseMarkdownAsync
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class AnrHardeningRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun settingsFlow_deduplicatesUnrelatedKeys_andDecodesOffMainThread() = runBlocking {
        val mainThread = Looper.getMainLooper().thread
        val convKey = stringPreferencesKey("active_conversation_id")
        val modelKey = stringPreferencesKey("active_model_id")
        val cooldownKey = stringPreferencesKey("key_cooldowns_json_v1")

        val prefsFlow = MutableStateFlow(
            mutablePreferencesOf(
                SETTINGS_JSON_KEY to """{"apiKey":"key-1"}""",
                UNLOCK_100_CAPACITY_KEY to true,
            ),
        )
        val decodeCount = AtomicInteger(0)
        val decodeThreads = CopyOnWriteArrayList<Thread>()

        val settingsFlow = observeSettingsFromPreferences(
            prefsFlow = prefsFlow,
            decodeAndDecrypt = { raw, unlocked ->
                decodeCount.incrementAndGet()
                decodeThreads.add(Thread.currentThread())
                val key = if (raw?.contains("key-2") == true) "key-2" else "key-1"
                AppSettings(apiKey = key, maxOutputTokens = if (unlocked) 65536 else 24576)
            },
            ioDispatcher = Dispatchers.IO,
        )

        val collectorExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "settings-collector-test")
        }
        val collectorDispatcher = collectorExecutor.asCoroutineDispatcher()
        val collectorThreadRef = AtomicReference<Thread?>()
        val emitted = CopyOnWriteArrayList<AppSettings>()
        val collectJob = launch(collectorDispatcher) {
            collectorThreadRef.set(Thread.currentThread())
            settingsFlow.take(3).toList(emitted)
        }

        try {
            // Wait until first emission is collected
            withTimeout(3_000) {
                while (emitted.size < 1) kotlinx.coroutines.delay(10)
            }
            assertEquals(1, decodeCount.get())
            assertEquals("key-1", emitted[0].apiKey)

            // Unrelated preference writes must NOT re-decode or re-emit
            prefsFlow.value = mutablePreferencesOf(
                SETTINGS_JSON_KEY to """{"apiKey":"key-1"}""",
                UNLOCK_100_CAPACITY_KEY to true,
                convKey to "conv-abc",
            )
            prefsFlow.value = mutablePreferencesOf(
                SETTINGS_JSON_KEY to """{"apiKey":"key-1"}""",
                UNLOCK_100_CAPACITY_KEY to true,
                convKey to "conv-xyz",
                modelKey to "gemini-2.5-pro",
                cooldownKey to """{"k":1}""",
            )
            kotlinx.coroutines.delay(80)
            assertEquals(1, decodeCount.get())
            assertEquals(1, emitted.size)

            // Updating SETTINGS_JSON_KEY triggers exactly one decode off main thread
            prefsFlow.value = mutablePreferencesOf(
                SETTINGS_JSON_KEY to """{"apiKey":"key-2"}""",
                UNLOCK_100_CAPACITY_KEY to true,
                convKey to "conv-xyz",
            )
            withTimeout(3_000) {
                while (emitted.size < 2) kotlinx.coroutines.delay(10)
            }
            assertEquals(2, decodeCount.get())
            assertEquals("key-2", emitted[1].apiKey)

            // Updating UNLOCK_100_CAPACITY_KEY triggers exactly one decode
            prefsFlow.value = mutablePreferencesOf(
                SETTINGS_JSON_KEY to """{"apiKey":"key-2"}""",
                UNLOCK_100_CAPACITY_KEY to false,
                convKey to "conv-xyz",
            )
            withTimeout(3_000) {
                collectJob.join()
            }
            assertEquals(3, decodeCount.get())
            assertEquals(24576, emitted[2].maxOutputTokens)
            val collectorThread = collectorThreadRef.get()
            assertTrue(
                "Expected all settings decode/decrypt calls on Dispatchers.IO (off Main and collector threads), got: $decodeThreads",
                decodeThreads.isNotEmpty() && decodeThreads.all { it !== mainThread && it !== collectorThread },
            )
        } finally {
            collectJob.cancel()
            collectorExecutor.shutdownNow()
        }
    }

    @Test
    fun settingsStore_realPersistence_roundTripsSettingsAndActiveConversationId() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = SettingsStore(app)
        val initial = AppSettings(
            apiKey = "test-api-key",
            maxOutputTokens = 32768,
        )
        store.saveSettings(initial)
        store.saveActiveConversationId("conv-first-chat")

        val loaded = store.settingsFlow.first()
        assertEquals("test-api-key", loaded.apiKey)
        assertEquals(32768, loaded.maxOutputTokens)
        assertEquals("conv-first-chat", store.activeConversationIdFlow.first())
    }

    @Test
    fun markdownAsyncParsingPredicate_handlesStreamingFencesAndProse() {
        assertTrue(hasMarkdownCodeFenceMarker("```html\n<h1>Hi</h1>"))
        assertTrue(hasMarkdownCodeFenceMarker("~~~html\n<h1>Hi</h1>"))
        assertTrue(hasMarkdownCodeFenceMarker("<PRE><code>hi</code></PRE>"))
        assertFalse(hasMarkdownCodeFenceMarker("Contoh mini Ruang Catatan HTML5 tanpa blok kode."))

        assertTrue(shouldParseMarkdownAsync("Contoh:\n```html\n<div>hi</div>", isStreaming = true))
        assertTrue(shouldParseMarkdownAsync("Contoh:\n~~~js\nconst a = 1", isStreaming = true))
        assertTrue(shouldParseMarkdownAsync("Contoh:\n<pre><code>x</code></pre>", isStreaming = true))
        assertFalse(shouldParseMarkdownAsync("Contoh mini Ruang Catatan HTML5.", isStreaming = true))
        assertFalse(shouldParseMarkdownAsync("```html\n<div>hi</div>\n```", isStreaming = false))
        assertTrue(shouldParseMarkdownAsync("a".repeat(4_000), isStreaming = false))
    }

    @Test
    fun syntaxHighlightHelpers_preserveSpansOnAppend_andDebounceWhenStreaming() {
        assertEquals(0L, adaptiveCodeHighlightDebounceMs(codeLength = 50_000, isStreaming = false))
        assertEquals(0L, adaptiveCodeHighlightDebounceMs(codeLength = 400, isStreaming = true))
        assertEquals(60L, adaptiveCodeHighlightDebounceMs(codeLength = 800, isStreaming = true))
        assertEquals(100L, adaptiveCodeHighlightDebounceMs(codeLength = 2_500, isStreaming = true))
        assertEquals(160L, adaptiveCodeHighlightDebounceMs(codeLength = 8_000, isStreaming = true))

        val initialFallback = buildStreamingHighlightFallback("<div>", null)
        assertEquals("<div>", initialFallback.text)

        val coloredPrev = buildAnnotatedString {
            withStyle(SpanStyle(color = Color.Cyan, fontWeight = FontWeight.Bold)) {
                append("<div>")
            }
        }
        assertSame(coloredPrev, buildStreamingHighlightFallback("<div>", coloredPrev))

        val appended = buildStreamingHighlightFallback("<div>hello</div>", coloredPrev)
        assertEquals("<div>hello</div>", appended.text)
        assertEquals(1, appended.spanStyles.size)
        assertEquals(0, appended.spanStyles.first().start)
        assertEquals(5, appended.spanStyles.first().end)
        assertEquals(Color.Cyan, appended.spanStyles.first().item.color)

        val replaced = buildStreamingHighlightFallback("<span>new</span>", coloredPrev)
        assertEquals("<span>new</span>", replaced.text)
        assertTrue(replaced.spanStyles.isEmpty())
    }

    @Test
    fun findInlineTokenRanges_tokenizesAllConstructs_andSkipsSnakeCase() {
        val sample = listOf(
            "``verbatim``",
            "`code`",
            "\\(x+1\\)",
            "\$x^2\$",
            "<strong>bold</strong>",
            "<code>c</code>",
            "<a href=\"https://example.com\">link</a>",
            "<br/>",
            "<div>",
            "<section>",
            "***bi***",
            "**strong**",
            "__under__",
            "~~strike~~",
            "*em*",
            "_ital_",
            "[label](https://ex.com)",
            "https://bare.url/path",
            "snake_case_identifier",
        ).joinToString(" ")

        val tokens = findInlineTokenRanges(sample).map { sample.substring(it) }
        val expected = listOf(
            "``verbatim``",
            "`code`",
            "\\(x+1\\)",
            "\$x^2\$",
            "<strong>bold</strong>",
            "<code>c</code>",
            "<a href=\"https://example.com\">link</a>",
            "<br/>",
            "<div>",
            "<section>",
            "***bi***",
            "**strong**",
            "__under__",
            "~~strike~~",
            "*em*",
            "_ital_",
            "[label](https://ex.com)",
            "https://bare.url/path",
        )
        assertEquals(expected, tokens)
        assertFalse(tokens.any { it.contains("snake") || it.contains("identifier") })
    }

    @Test
    fun findInlineTokenRanges_pathologicalInputs_finishQuicklyWithoutBacktracking() {
        val inputs = listOf(
            "**a ".repeat(2_000),
            "<strong>".repeat(1_500) + "</strong>",
            "<a href=\"#\">".repeat(1_000) + ">",
            "**a ".repeat(2_000) + "x**",
            "~~a ".repeat(2_000),
            "`a ".repeat(2_000) + "`",
            "[unclosed ".repeat(1_000) + "]",
            "\$unclosed\n".repeat(1_000),
            "\\(unclosed\n".repeat(1_000),
        )
        val startNs = System.nanoTime()
        inputs.forEach { payload ->
            findInlineTokenRanges(payload)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(
            "Expected linear-time inline tokenizer (< 500ms total on JVM), took ${elapsedMs}ms",
            elapsedMs < 500L,
        )
    }

    @Test
    fun extractThoughtPreviewSnippet_stripsPrefixesPairedMarkersAndTrailingStars() {
        assertEquals("Drafting HTML5 structure", extractThoughtPreviewSnippet("**Drafting HTML5 structure**"))
        assertEquals("Drafting HTML5 structure", extractThoughtPreviewSnippet("Drafting HTML5 structure**"))
        assertEquals("Plan", extractThoughtPreviewSnippet("### **Plan**"))
        assertEquals("Step 1: index.html", extractThoughtPreviewSnippet("- **Step 1**: `index.html`"))
        assertEquals("Unclosed header", extractThoughtPreviewSnippet("**Unclosed header"))
        assertEquals("Bullet item", extractThoughtPreviewSnippet("* Bullet item"))
        assertEquals("Numbered note", extractThoughtPreviewSnippet("1. **Numbered note**"))
    }

    @Test
    fun markdownRenderer_streamingShortHtmlTransition_keepsIntroAndRendersCodeCard() {
        var currentMarkdown by mutableStateOf("Ini aplikasi mini Ruang Catatan HTML5.")
        var streaming by mutableStateOf(true)

        composeTestRule.setContent {
            AdamStudioTheme {
                MarkdownRenderer(
                    markdown = currentMarkdown,
                    messageId = "msg-first-html5",
                    onOpenArtifact = {},
                    isStreaming = streaming,
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ruang Catatan HTML5", substring = true).assertIsDisplayed()

        // Transition into an unclosed < 4,000 char HTML code block while streaming
        currentMarkdown = buildString {
            appendLine("Ini aplikasi mini Ruang Catatan HTML5.")
            appendLine()
            appendLine("```html")
            appendLine("<!DOCTYPE html>")
            appendLine("<html><body><h1>Ruang Catatan</h1>")
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("DOCTYPE", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Ruang Catatan HTML5", substring = true).assertIsDisplayed()

        // Settle the closed HTML5 fence
        currentMarkdown += "\n</body></html>\n```"
        streaming = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Ruang Catatan HTML5", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("DOCTYPE", substring = true).assertIsDisplayed()
    }

    @Test
    fun ideCodeBlockCard_streamingWrapToggleAndCopy_workCleanly() {
        val htmlCode = buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"id\">")
            appendLine("<body>")
            appendLine("  <h1>Ruang Catatan HTML5</h1>")
            appendLine("</body>")
            append("</html>")
        }
        var streaming by mutableStateOf(true)

        composeTestRule.setContent {
            AdamStudioTheme {
                IdeCodeBlockCard(
                    language = "html",
                    code = htmlCode,
                    canOpenArtifact = true,
                    previewable = true,
                    isStreaming = streaming,
                    onOpenArtifact = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Ruang Catatan HTML5", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // Toggle word-wrap on while streaming
        composeTestRule.onNodeWithContentDescription("Aktifkan word wrap").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Ruang Catatan HTML5", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // Settle and verify copy copies full code
        streaming = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Copy", substring = true).performClick()
        composeTestRule.waitForIdle()

        val cm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(htmlCode, cm.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun markdownInlineText_andThinkingCard_renderCleanlyWithoutTrailingStars() {
        composeTestRule.setContent {
            AdamStudioTheme {
                Column {
                    ThinkingCard(
                        thought = "Drafting HTML5 structure**\nMenyiapkan elemen semantic HTML5.",
                        isStreaming = false,
                        durationMs = 1500L,
                        messageId = "thought-html5",
                    )
                    MarkdownInlineText(
                        text = "Gunakan **HTML5**, `index.html`, <strong>CSS</strong>, <a href=\"https://example.com\">Docs</a>, dan snake_case_name.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Drafting HTML5 structure", substring = true).assertIsDisplayed()
        assertTrue(
            "Collapsed thought preview must not show trailing **",
            composeTestRule.onAllNodesWithText("Drafting HTML5 structure**", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        composeTestRule.onNodeWithText("snake_case_name", substring = true).assertIsDisplayed()
    }

    @Test
    fun findInlineTokenRanges_edgeCases_crossLineStructuralTagsAndDistantDelimiters() {
        val crossLine = "*a\nb* c *d*"
        assertEquals(listOf("*d*"), findInlineTokenRanges(crossLine).map { crossLine.substring(it) })

        val nested = "**a *b* c**"
        assertEquals(listOf("**a *b* c**"), findInlineTokenRanges(nested).map { nested.substring(it) })

        val spacedStars = "a * b * c"
        assertTrue(findInlineTokenRanges(spacedStars).isEmpty())

        val structuralSample = listOf(
            "<section>", "</section>", "<article>", "<header>", "<footer>",
            "<aside>", "<main>", "<nav>", "<font color=\"red\">", "<li>", "</li>",
        ).joinToString(" ")
        val structuralTokens = findInlineTokenRanges(structuralSample).map { structuralSample.substring(it) }
        assertEquals(11, structuralTokens.size)

        val distantInputs = listOf(
            "<strong>".repeat(1_200) + "a".repeat(1_000) + "</strong>",
            "<a href=\"#\">".repeat(800) + "x".repeat(800) + ">",
            "`".repeat(2_000) + "x".repeat(600) + "`",
            "``".repeat(1_000) + "x".repeat(600) + "``",
        )
        val startNs = System.nanoTime()
        distantInputs.forEach { payload -> findInlineTokenRanges(payload) }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(
            "Expected linear-time handling of distant closing delimiters (< 500ms), took ${elapsedMs}ms",
            elapsedMs < 500L,
        )
    }

    @Test
    fun markdownRenderer_switchingMessageId_clearsStaleCodeBlock() {
        var messageId by mutableStateOf("msg-code")
        var markdown by mutableStateOf(
            "Pengantar HTML5\n\n```html\n<!DOCTYPE html>\n<html><body>Hi</body></html>\n```",
        )

        composeTestRule.setContent {
            AdamStudioTheme {
                MarkdownRenderer(
                    markdown = markdown,
                    messageId = messageId,
                    onOpenArtifact = {},
                    isStreaming = true,
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("DOCTYPE", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // Switch to a different short plain message — no stale code block may remain
        messageId = "msg-plain"
        markdown = "Pesan baru tanpa kode sama sekali."
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Pesan baru tanpa kode sama sekali.").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "Expected previous code card to be cleared after switching messageId",
            composeTestRule.onAllNodesWithText("DOCTYPE", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun ideCodeBlockCard_largeCodeOverSyncThreshold_highlightsAndTogglesWrapCleanly() {
        val largeHtml = buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html><body>")
            repeat(60) { idx ->
                appendLine("  <p class=\"item-$idx\">Baris catatan HTML5 nomor $idx untuk uji async.</p>")
            }
            append("</body></html>")
        }
        assertTrue("Fixture must exceed 1,200 chars sync threshold", largeHtml.length > 1_200)
        var streaming by mutableStateOf(false)

        composeTestRule.setContent {
            AdamStudioTheme {
                IdeCodeBlockCard(
                    language = "html",
                    code = largeHtml,
                    canOpenArtifact = true,
                    previewable = true,
                    isStreaming = streaming,
                    onOpenArtifact = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Baris catatan HTML5 nomor 0", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Toggle wrap ON (triggers async wrapped line highlighting)
        composeTestRule.onNodeWithContentDescription("Aktifkan word wrap").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Baris catatan HTML5 nomor 0", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Transition settled -> streaming -> settled and toggle wrap back OFF
        streaming = true
        composeTestRule.waitForIdle()
        streaming = false
        composeTestRule.onNodeWithContentDescription("Matikan wrap").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("DOCTYPE", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun thinkingCard_streamingToSettledTransition_collapsesToCleanSnippet() {
        var streaming by mutableStateOf(true)
        composeTestRule.setContent {
            AdamStudioTheme {
                ThinkingCard(
                    thought = "### **Drafting HTML5 structure**\nDetail langkah kedua.",
                    isStreaming = streaming,
                    durationMs = if (streaming) null else 2100L,
                    messageId = "thought-transition",
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("LIVE").assertIsDisplayed()

        streaming = false
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Drafting HTML5 structure", substring = true).assertIsDisplayed()
        assertTrue(
            "Collapsed thought preview must not leak markdown stars or heading hashes",
            composeTestRule.onAllNodesWithText("**", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun extractThoughtPreviewSnippet_edgeCases_handlesBlankShortAndBlockquote() {
        assertEquals("", extractThoughtPreviewSnippet(""))
        assertEquals("", extractThoughtPreviewSnippet("   \n\n  "))
        assertEquals("Draft plan", extractThoughtPreviewSnippet("ok\n* \n> **Draft plan**"))
    }

    @Test
    fun markdownInlineText_stripsHtmlAndRendersFormattedTextCleanly() {
        composeTestRule.setContent {
            AdamStudioTheme {
                MarkdownInlineText(
                    text = "<section>Gunakan **HTML5**, <strong>CSS</strong>, dan <a href=\"https://example.com\">Docs</a>.</section>",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("HTML5", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("CSS", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Docs", substring = true).assertIsDisplayed()
        assertTrue(
            "Raw HTML tags must not leak into rendered inline text",
            composeTestRule.onAllNodesWithText("<section>", substring = true).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText("<strong>", substring = true).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText("<a href=", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }
}
