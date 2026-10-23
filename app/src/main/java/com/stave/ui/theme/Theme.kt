package com.stave.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** Extra tokens Material's scheme has no slot for. */
@Immutable
data class StaveColors(
    val isDark: Boolean,
    /** Accent adjusted for legibility on the current background. */
    val accent: Color,
    val onAccent: Color,
    /** Background tint behind search matches. */
    val highlight: Color,
    /** Paper behind page thumbnails and pages (PDFs are drawn on white). */
    val paper: Color,
    val hairline: Color,
)

val LocalStaveColors = staticCompositionLocalOf {
    StaveColors(false, StavePalette.DefaultAccent, Color.White, Color(0x33051436), Color.White, Color(0x1F000000))
}

val StaveShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp),
)

private fun lightScheme(accent: Color): ColorScheme {
    val bg = StavePalette.Cream
    val onAccent = contentColorOn(accent)
    return lightColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = lerp(bg, accent, 0.12f),
        onPrimaryContainer = StavePalette.Ink,
        secondary = accent,
        onSecondary = onAccent,
        secondaryContainer = lerp(bg, accent, 0.12f),
        onSecondaryContainer = StavePalette.Ink,
        tertiary = accent,
        onTertiary = onAccent,
        background = bg,
        onBackground = StavePalette.Ink,
        surface = bg,
        onSurface = StavePalette.Ink,
        surfaceVariant = Color(0xFFEEEBE0),
        onSurfaceVariant = Color(0xFF55534C),
        surfaceTint = Color.Transparent, // no Material tonal tint: elevation is shadow only
        surfaceBright = bg,
        surfaceDim = Color(0xFFE6E3D7),
        surfaceContainerLowest = Color(0xFFFFFFFC),
        surfaceContainerLow = Color(0xFFF7F5EC),
        surfaceContainer = Color(0xFFF3F1E6),
        surfaceContainerHigh = Color(0xFFEEEBE0),
        surfaceContainerHighest = Color(0xFFE8E5D9),
        inverseSurface = Color(0xFF1E1E1C),
        inverseOnSurface = StavePalette.Cream,
        inversePrimary = ensureContrast(accent, Color(0xFF1E1E1C)),
        outline = Color(0xFFBEBBAF),
        outlineVariant = Color(0xFFE2DFD3),
        error = Color(0xFFA8322D),
        onError = Color.White,
        errorContainer = Color(0xFFF6E1DC),
        onErrorContainer = Color(0xFF5C1512),
        scrim = Color.Black,
    )
}

private fun darkScheme(accent: Color): ColorScheme {
    val bg = StavePalette.Night
    val onAccent = contentColorOn(accent)
    return darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = lerp(bg, accent, 0.22f),
        onPrimaryContainer = StavePalette.NightInk,
        secondary = accent,
        onSecondary = onAccent,
        secondaryContainer = lerp(bg, accent, 0.22f),
        onSecondaryContainer = StavePalette.NightInk,
        tertiary = accent,
        onTertiary = onAccent,
        background = bg,
        onBackground = StavePalette.NightInk,
        surface = bg,
        onSurface = StavePalette.NightInk,
        surfaceVariant = Color(0xFF242426),
        onSurfaceVariant = Color(0xFFB3B0A6),
        surfaceTint = Color.Transparent,
        surfaceBright = Color(0xFF2C2C2E),
        surfaceDim = bg,
        surfaceContainerLowest = Color(0xFF0A0A0B),
        surfaceContainerLow = Color(0xFF161618),
        surfaceContainer = Color(0xFF1B1B1D),
        surfaceContainerHigh = Color(0xFF212123),
        surfaceContainerHighest = Color(0xFF28282A),
        inverseSurface = StavePalette.NightInk,
        inverseOnSurface = bg,
        inversePrimary = ensureContrast(accent, StavePalette.NightInk),
        outline = Color(0xFF4C4B47),
        outlineVariant = Color(0xFF2C2C2B),
        error = Color(0xFFE59A90),
        onError = Color(0xFF3B0C08),
        errorContainer = Color(0xFF4D1D18),
        onErrorContainer = Color(0xFFF6E1DC),
        scrim = Color.Black,
    )
}

@Composable
fun StaveTheme(
    darkTheme: Boolean,
    accent: Color = StavePalette.DefaultAccent,
    content: @Composable () -> Unit,
) {
    val background = if (darkTheme) StavePalette.Night else StavePalette.Cream
    val legibleAccent = remember(accent, darkTheme) { ensureContrast(accent, background, 3f) }
    val scheme = remember(legibleAccent, darkTheme) {
        if (darkTheme) darkScheme(legibleAccent) else lightScheme(legibleAccent)
    }
    val extra = remember(legibleAccent, darkTheme) {
        StaveColors(
            isDark = darkTheme,
            accent = legibleAccent,
            onAccent = contentColorOn(legibleAccent),
            highlight = legibleAccent.copy(alpha = if (darkTheme) 0.38f else 0.2f),
            paper = if (darkTheme) Color(0xFFEDEBE3) else StavePalette.Paper,
            hairline = if (darkTheme) Color(0x24FFFFFF) else Color(0x1A000000),
        )
    }
    CompositionLocalProvider(LocalStaveColors provides extra) {
        MaterialTheme(colorScheme = scheme, typography = StaveTypography, shapes = StaveShapes) {
            // Screens draw on plain backgrounds, not Surfaces, so set the default text/icon color here.
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}

object StaveTheme {
    val colors: StaveColors
        @Composable get() = LocalStaveColors.current
}
