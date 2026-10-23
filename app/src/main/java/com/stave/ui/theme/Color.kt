package com.stave.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** Fixed colors of the house design system. Accent is the only "brand" color and is chosen by the user. */
object StavePalette {
    val Cream = Color(0xFFFCFBF4)
    val Ink = Color(0xFF000000)
    val Night = Color(0xFF0F0F10)
    val NightInk = Color(0xFFF2F0E8)
    val Paper = Color(0xFFFFFFFF)

    val DefaultAccent = Color(0xFF051436)
}

/** A selectable accent. [name] is spoken by TalkBack in the picker. */
data class AccentChoice(val name: String, val color: Color)

val AccentChoices = listOf(
    AccentChoice("Navy", StavePalette.DefaultAccent),
    AccentChoice("Rose", Color(0xFFC77398)),
    AccentChoice("Cornflower", Color(0xFF6C8EBF)),
    AccentChoice("Teal", Color(0xFF4F9A94)),
    AccentChoice("Lavender", Color(0xFF9A86C2)),
    AccentChoice("Terracotta", Color(0xFFD9826B)),
    AccentChoice("Ochre", Color(0xFFB8923F)),
    AccentChoice("Slate", Color(0xFF6B7A8F)),
    AccentChoice("Plum", Color(0xFF8A4F7D)),
    AccentChoice("Charcoal", Color(0xFF36454F)),
    AccentChoice("Graphite", Color(0xFF333333)),
    AccentChoice("Forest", Color(0xFF2F4A3A)),
)

/** WCAG contrast ratio between two colors (1..21). */
fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

/**
 * Nudges [color] toward black (on light backgrounds) or white (on dark ones) until it reaches
 * [minRatio] against [background]. Keeps every accent legible: navy on near-black and ochre on
 * cream would otherwise fall below the 3:1 needed for icons and active states.
 */
fun ensureContrast(color: Color, background: Color, minRatio: Float = 3f): Color {
    if (contrastRatio(color, background) >= minRatio) return color
    val target = if (background.luminance() > 0.5f) Color.Black else Color.White
    var t = 0f
    var result = color
    while (t < 1f && contrastRatio(result, background) < minRatio) {
        t += 0.04f
        result = lerp(color, target, t)
    }
    return result
}

/** Black or white, whichever reads better on [background]. */
fun contentColorOn(background: Color): Color =
    if (contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)) Color.White else Color.Black
