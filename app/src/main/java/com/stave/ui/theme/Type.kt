package com.stave.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.stave.R

val PlexMono = FontFamily(
    Font(R.font.ibmplexmono_light, FontWeight.Light),
    Font(R.font.ibmplexmono_regular, FontWeight.Normal),
    Font(R.font.ibmplexmono_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.ibmplexmono_medium, FontWeight.Medium),
    Font(R.font.ibmplexmono_semibold, FontWeight.SemiBold),
    Font(R.font.ibmplexmono_bold, FontWeight.Bold),
)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) = TextStyle(
    fontFamily = PlexMono,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = spacing.em,
)

// Monospace runs wide, so sizes sit a step below Material defaults to keep lines calm.
val StaveTypography = Typography(
    displayLarge = style(48, 56, FontWeight.Light, -0.02f),
    displayMedium = style(40, 48, FontWeight.Light, -0.02f),
    displaySmall = style(32, 40, FontWeight.Light, -0.01f),
    headlineLarge = style(28, 36, FontWeight.Medium, -0.01f),
    headlineMedium = style(24, 32, FontWeight.Medium, -0.01f),
    headlineSmall = style(20, 28, FontWeight.Medium),
    titleLarge = style(19, 26, FontWeight.Medium),
    titleMedium = style(15, 22, FontWeight.Medium),
    titleSmall = style(13, 20, FontWeight.Medium),
    bodyLarge = style(15, 22),
    bodyMedium = style(13, 19),
    bodySmall = style(12, 17),
    labelLarge = style(13, 18, FontWeight.Medium),
    labelMedium = style(12, 16, FontWeight.Medium),
    labelSmall = style(11, 15, FontWeight.Medium),
)
