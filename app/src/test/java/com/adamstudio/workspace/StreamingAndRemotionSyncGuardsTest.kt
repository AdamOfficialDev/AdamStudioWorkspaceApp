package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.buildVmTreeFindCommand
import com.adamstudio.workspace.data.remote.isNoiseBundleOrCachePath
import com.adamstudio.workspace.data.remote.isSyncableTextPath
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.ui.components.countCodeLines
import com.adamstudio.workspace.ui.components.extractFirstCodeLines
import com.adamstudio.workspace.ui.viewmodel.adaptiveStreamEmitIntervalMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingAndRemotionSyncGuardsTest {

    @Test
    fun adaptiveStreamEmitIntervalMs_scalesUpForLargeOutputs() {
        assertEquals(55L, adaptiveStreamEmitIntervalMs(0))
        assertEquals(55L, adaptiveStreamEmitIntervalMs(15_999))
        assertEquals(150L, adaptiveStreamEmitIntervalMs(16_000))
        assertEquals(150L, adaptiveStreamEmitIntervalMs(47_999))
        assertEquals(260L, adaptiveStreamEmitIntervalMs(48_000))
        assertEquals(260L, adaptiveStreamEmitIntervalMs(95_999))
        assertEquals(400L, adaptiveStreamEmitIntervalMs(96_000))
        assertEquals(400L, adaptiveStreamEmitIntervalMs(250_000))
    }

    @Test
    fun countAndExtractCodeLines_avoidFullSplitAndPreserveLineBoundaries() {
        assertEquals(1, countCodeLines(""))
        assertEquals(1, countCodeLines("single line"))
        assertEquals(2, countCodeLines("line1\nline2"))
        assertEquals(3, countCodeLines("a\nb\n"))

        val sample = (1..2660).joinToString("\n") { "line $it" }
        assertEquals(2660, countCodeLines(sample))

        val first24 = extractFirstCodeLines(sample, 24)
        assertEquals(24, countCodeLines(first24))
        assertTrue(first24.startsWith("line 1\n"))
        assertTrue(first24.endsWith("\nline 24"))
        assertFalse(first24.contains("line 25"))

        assertEquals("short", extractFirstCodeLines("short", 24))
        assertEquals("", extractFirstCodeLines(sample, 0))
    }

    @Test
    fun artifactCandidate_lineThresholdMatchesExactCount() {
        val sevenLines = (1..7).joinToString("\n") { "val x$it = $it" }
        val eightLines = (1..8).joinToString("\n") { "val x$it = $it" }
        assertFalse(ArtifactEngine.isArtifactCandidate("kotlin", sevenLines))
        assertTrue(ArtifactEngine.isArtifactCandidate("kotlin", eightLines))
        assertTrue(ArtifactEngine.isArtifactCandidate("html", "<html><body>hello world</body></html>"))
    }

    @Test
    fun buildVmTreeFindCommand_excludesRemotionCacheAndSourcemaps() {
        val cmd = buildVmTreeFindCommand("\$HOME/adam-app", "\$HOME/adam-app")
        assertTrue(cmd.contains("! -path '*/.remotion/*'"))
        assertTrue(cmd.contains("! -name '*.js.map'"))
        assertTrue(cmd.contains("! -name '*.mjs.map'"))
        assertTrue(cmd.contains("! -name '*.cjs.map'"))
        assertTrue(cmd.contains("! -name '*.css.map'"))
    }

    @Test
    fun syncAndTreeFilters_excludeBundleArtifactsButPreserveRealSource() {
        val excludedPaths = listOf(
            ".remotion/bundle/index.html",
            ".remotion/bundle/161.bundle.js",
            ".remotion/bundle/161.bundle.js.map",
            "161.bundle.js",
            "161.bundle.js.map",
            "304.bundle.js",
            "304.bundle.js.map",
            "63.bundle.js",
            "assets/app.js.map",
            "styles/main.css.map",
        )
        excludedPaths.forEach { path ->
            assertTrue("Expected noise path: $path", isNoiseBundleOrCachePath(path))
            assertFalse("Expected non-syncable path: $path", isSyncableTextPath(path))
        }

        val allowedPaths = listOf(
            "index.html",
            "package.json",
            "src/App.tsx",
            "src/remotion/Root.tsx",
            "src/remotion/PodcastReel.tsx",
            "src/utils/bundle.js",
        )
        allowedPaths.forEach { path ->
            assertFalse("Expected valid non-noise path: $path", isNoiseBundleOrCachePath(path))
            assertTrue("Expected syncable path: $path", isSyncableTextPath(path))
        }
    }
}
