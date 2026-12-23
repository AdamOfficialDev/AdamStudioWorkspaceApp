package com.adamstudio.workspace.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.ThemeSkin

@Immutable
data class StudioColors(
    val skin: ThemeSkin,
    val isDark: Boolean,
    val background: Color,
    val foreground: Color,
    val card: Color,
    val cardElevated: Color,
    val popover: Color,
    val primary: Color,
    val primaryForeground: Color,
    val secondary: Color,
    val muted: Color,
    val mutedForeground: Color,
    val accent: Color,
    val border: Color,
    val destructive: Color,
    val emerald: Color,
    val amber: Color,
    val violet: Color,
    val codeBackground: Color,
    val userBubbleStart: Color,
    val userBubbleEnd: Color,
)

@Immutable
data class StudioDensityMetrics(
    val mode: DensityMode,
    val itemSpacing: Dp,
    val cardPadding: Dp,
    val compactPadding: Dp,
    val headerHeightTight: Dp = 50.dp,
    val headerHeightNormal: Dp = 54.dp,
    val headerPaddingH: Dp = 12.dp,
    val listPaddingH: Dp = 14.dp,
    val listPaddingV: Dp = 12.dp,
    val messageSpacing: Dp = 18.dp,
    val bubblePaddingH: Dp = 15.dp,
    val bubblePaddingV: Dp = 13.dp,
    val sectionSpacing: Dp = 18.dp,
    val rowPaddingV: Dp = 9.dp,
)

private val ObsidianPalette = StudioColors(
    skin = ThemeSkin.OBSIDIAN,
    isDark = true,
    background = Color(0xFF09090D),
    foreground = Color(0xFFF3F4F6),
    card = Color(0xFF111116),
    cardElevated = Color(0xFF16161C),
    popover = Color(0xFF131318),
    primary = Color(0xFF4C8DF6),
    primaryForeground = Color(0xFF0A101D),
    secondary = Color(0xFF191920),
    muted = Color(0xFF18181F),
    mutedForeground = Color(0xFF8E919C),
    accent = Color(0xFF202028),
    border = Color(0xFF22222A),
    destructive = Color(0xFFEF4444),
    emerald = Color(0xFF34D399),
    amber = Color(0xFFFBBF24),
    violet = Color(0xFFA78BFA),
    codeBackground = Color(0xFF0B0C10),
    userBubbleStart = Color(0xFF1A1E2B),
    userBubbleEnd = Color(0xFF13141B),
)

private val ClaudeDuskPalette = StudioColors(
    skin = ThemeSkin.CLAUDE,
    isDark = true,
    background = Color(0xFF181512),
    foreground = Color(0xFFF1ECE4),
    card = Color(0xFF201D1A),
    cardElevated = Color(0xFF27231F),
    popover = Color(0xFF24211E),
    primary = Color(0xFFD97757),
    primaryForeground = Color(0xFF171411),
    secondary = Color(0xFF2B2723),
    muted = Color(0xFF282420),
    mutedForeground = Color(0xFFA89E94),
    accent = Color(0xFF35302B),
    border = Color(0xFF36302B),
    destructive = Color(0xFFDF3636),
    emerald = Color(0xFF34D399),
    amber = Color(0xFFFBBF24),
    violet = Color(0xFFC084FC),
    codeBackground = Color(0xFF14110E),
    userBubbleStart = Color(0xFF2C2722),
    userBubbleEnd = Color(0xFF221E1A),
)

private val CyberAuroraPalette = StudioColors(
    skin = ThemeSkin.AURORA,
    isDark = true,
    background = Color(0xFF0A0E1A),
    foreground = Color(0xFFEEF2F6),
    card = Color(0xFF101523),
    cardElevated = Color(0xFF161D2F),
    popover = Color(0xFF131A2B),
    primary = Color(0xFF12D3F8),
    primaryForeground = Color(0xFF0B111E),
    secondary = Color(0xFF1A2130),
    muted = Color(0xFF181F2D),
    mutedForeground = Color(0xFF979FAE),
    accent = Color(0xFF21293A),
    border = Color(0xFF222A3C),
    destructive = Color(0xFFE83A4B),
    emerald = Color(0xFF2DD4BF),
    amber = Color(0xFFFBBF24),
    violet = Color(0xFF818CF8),
    codeBackground = Color(0xFF070B14),
    userBubbleStart = Color(0xFF182235),
    userBubbleEnd = Color(0xFF111725),
)

private val PaperEditorialPalette = StudioColors(
    skin = ThemeSkin.PAPER,
    isDark = false,
    background = Color(0xFFF3F5F8),
    foreground = Color(0xFF0F172A),
    card = Color(0xFFFFFFFF),
    cardElevated = Color(0xFFFFFFFF),
    popover = Color(0xFFFFFFFF),
    primary = Color(0xFF1D4ED8),
    primaryForeground = Color(0xFFFFFFFF),
    secondary = Color(0xFFE9EEF5),
    muted = Color(0xFFEEF2F6),
    mutedForeground = Color(0xFF475569),
    accent = Color(0xFFE2E8F0),
    border = Color(0xFFD5DCE6),
    destructive = Color(0xFFB91C1C),
    emerald = Color(0xFF047857),
    amber = Color(0xFFB45309),
    violet = Color(0xFF6D28D9),
    codeBackground = Color(0xFFEEF2F7),
    userBubbleStart = Color(0xFFDBEAFE),
    userBubbleEnd = Color(0xFFEFF6FF),
)

fun paletteForSkin(skin: ThemeSkin): StudioColors = when (skin) {
    ThemeSkin.OBSIDIAN -> ObsidianPalette
    ThemeSkin.CLAUDE -> ClaudeDuskPalette
    ThemeSkin.AURORA -> CyberAuroraPalette
    ThemeSkin.PAPER -> PaperEditorialPalette
}

val LocalStudioColors = staticCompositionLocalOf { ObsidianPalette }
val LocalStudioDensity = staticCompositionLocalOf {
    StudioDensityMetrics(
        mode = DensityMode.COMFORTABLE,
        itemSpacing = 12.dp,
        cardPadding = 14.dp,
        compactPadding = 10.dp,
        headerHeightTight = 50.dp,
        headerHeightNormal = 54.dp,
        headerPaddingH = 12.dp,
        listPaddingH = 14.dp,
        listPaddingV = 12.dp,
        messageSpacing = 18.dp,
        bubblePaddingH = 15.dp,
        bubblePaddingV = 13.dp,
        sectionSpacing = 18.dp,
        rowPaddingV = 9.dp,
    )
}

private val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun AdamStudioTheme(
    skin: ThemeSkin = ThemeSkin.OBSIDIAN,
    density: DensityMode = DensityMode.COMFORTABLE,
    content: @Composable () -> Unit,
) {
    val palette = paletteForSkin(skin)
    val densityMetrics = if (density == DensityMode.COMPACT) {
        StudioDensityMetrics(
            mode = DensityMode.COMPACT,
            itemSpacing = 8.dp,
            cardPadding = 10.dp,
            compactPadding = 6.dp,
            headerHeightTight = 44.dp,
            headerHeightNormal = 48.dp,
            headerPaddingH = 9.dp,
            listPaddingH = 10.dp,
            listPaddingV = 8.dp,
            messageSpacing = 11.dp,
            bubblePaddingH = 11.dp,
            bubblePaddingV = 9.dp,
            sectionSpacing = 12.dp,
            rowPaddingV = 6.dp,
        )
    } else {
        StudioDensityMetrics(
            mode = DensityMode.COMFORTABLE,
            itemSpacing = 12.dp,
            cardPadding = 14.dp,
            compactPadding = 10.dp,
            headerHeightTight = 50.dp,
            headerHeightNormal = 54.dp,
            headerPaddingH = 12.dp,
            listPaddingH = 14.dp,
            listPaddingV = 12.dp,
            messageSpacing = 18.dp,
            bubblePaddingH = 15.dp,
            bubblePaddingV = 13.dp,
            sectionSpacing = 18.dp,
            rowPaddingV = 9.dp,
        )
    }

    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.primaryForeground,
            primaryContainer = palette.primary.copy(alpha = 0.16f),
            onPrimaryContainer = palette.foreground,
            secondary = palette.secondary,
            onSecondary = palette.foreground,
            secondaryContainer = palette.cardElevated,
            onSecondaryContainer = palette.foreground,
            tertiary = palette.violet,
            background = palette.background,
            onBackground = palette.foreground,
            surface = palette.card,
            onSurface = palette.foreground,
            surfaceVariant = palette.secondary,
            onSurfaceVariant = palette.mutedForeground,
            outline = palette.border,
            outlineVariant = palette.border.copy(alpha = 0.6f),
            error = palette.destructive,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = palette.primaryForeground,
            primaryContainer = palette.primary.copy(alpha = 0.12f),
            onPrimaryContainer = palette.primary,
            secondary = palette.secondary,
            onSecondary = palette.foreground,
            secondaryContainer = palette.cardElevated,
            onSecondaryContainer = palette.foreground,
            tertiary = palette.violet,
            background = palette.background,
            onBackground = palette.foreground,
            surface = palette.card,
            onSurface = palette.foreground,
            surfaceVariant = palette.secondary,
            onSurfaceVariant = palette.mutedForeground,
            outline = palette.border,
            outlineVariant = palette.border.copy(alpha = 0.7f),
            error = palette.destructive,
            onError = Color.White,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !palette.isDark
                controller.isAppearanceLightNavigationBars = !palette.isDark
            }
        }
    }

    CompositionLocalProvider(
        LocalStudioColors provides palette,
        LocalStudioDensity provides densityMetrics,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AdamStudioTypography,
            shapes = StudioShapes,
            content = content,
        )
    }
}
