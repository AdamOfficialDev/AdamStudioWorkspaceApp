package com.adamstudio.workspace

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.ui.components.ThinkingCard
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.paletteForSkin
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h700dp-xhdpi")
class LightModeAndReasoningResponsiveTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun contrastRatio(a: Color, b: Color): Float {
        val l1 = a.luminance()
        val l2 = b.luminance()
        return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
    }

    @Test
    fun allThemePalettes_haveOpaqueSurfacesAndHighContrastText() {
        ThemeSkin.entries.forEach { skin ->
            val p = paletteForSkin(skin)
            assertEquals("$skin background must be opaque", 1f, p.background.alpha, 0.001f)
            assertEquals("$skin card must be opaque", 1f, p.card.alpha, 0.001f)
            assertEquals("$skin cardElevated must be opaque", 1f, p.cardElevated.alpha, 0.001f)
            assertEquals("$skin popover must be opaque", 1f, p.popover.alpha, 0.001f)
            assertEquals("$skin userBubbleStart must be opaque", 1f, p.userBubbleStart.alpha, 0.001f)
            assertEquals("$skin userBubbleEnd must be opaque", 1f, p.userBubbleEnd.alpha, 0.001f)

            assertTrue(
                "$skin foreground vs background contrast too low",
                contrastRatio(p.foreground, p.background) >= 7.0f,
            )
            assertTrue(
                "$skin foreground vs card contrast too low",
                contrastRatio(p.foreground, p.card) >= 7.0f,
            )
            assertTrue(
                "$skin foreground vs userBubbleStart contrast too low",
                contrastRatio(p.foreground, p.userBubbleStart) >= 7.0f,
            )
            assertTrue(
                "$skin foreground vs userBubbleEnd contrast too low",
                contrastRatio(p.foreground, p.userBubbleEnd) >= 7.0f,
            )
            assertTrue(
                "$skin mutedForeground vs card contrast too low",
                contrastRatio(p.mutedForeground, p.card) >= 4.5f,
            )
        }
    }

    @Test
    fun paperTheme_cardElevatedIsNeverDarkerThanBackground() {
        val paper = paletteForSkin(ThemeSkin.PAPER)
        assertTrue(
            "Paper cardElevated luminance should be >= background luminance",
            paper.cardElevated.luminance() >= paper.background.luminance(),
        )
        assertTrue(
            "Paper card luminance should be >= background luminance",
            paper.card.luminance() >= paper.background.luminance(),
        )
    }

    @Test
    fun thinkingCard_narrow320dpLightMode_copyTransitionKeepsHeaderAndBadgesSingleLine() {
        val thought = "Menjalankan respons simulasi di Demo Mode untuk \"hai\". " +
            "Menyiapkan jawaban terstruktur beserta contoh kode yang bisa langsung dibuka di panel Artifacts."

        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.PAPER) {
                ThinkingCard(
                    thought = thought,
                    isStreaming = false,
                    messageId = "m1",
                )
            }
        }

        composeTestRule.waitForIdle()
        // Expand card
        composeTestRule.onNodeWithText("Reasoning Process").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Salin").assertIsDisplayed()
        val tokenBadgeBefore = composeTestRule.onNodeWithText("tok", substring = true, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Token badge wrapped vertically before copy: height=${tokenBadgeBefore.height}",
            tokenBadgeBefore.height.value < 28f,
        )

        // Tap Salin -> Tersalin must not crush badge into multi-line vertical characters
        composeTestRule.onNodeWithText("Salin").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Tersalin").assertIsDisplayed()
        val tokenBadgeAfter = composeTestRule.onNodeWithText("tok", substring = true, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val copiedBounds = composeTestRule.onNodeWithText("Tersalin", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Token badge wrapped vertically after copy: height=${tokenBadgeAfter.height}",
            tokenBadgeAfter.height.value < 28f,
        )
        assertTrue(
            "Copied label wrapped vertically: height=${copiedBounds.height}",
            copiedBounds.height.value < 28f,
        )
    }
}
