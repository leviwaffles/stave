package com.stave.ui.onboarding

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.stave.data.settings.AppSettings
import com.stave.data.settings.ThemeMode
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.settings.AccentGrid
import com.stave.ui.settings.ThemePicker
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

private class WelcomePage(val title: String, val body: String, val art: DrawScope.(Color, Color) -> Unit)

private val pages = listOf(
    WelcomePage(
        "Your music, on paper",
        "Stave keeps your sheet music in one quiet library, ready on the stand whenever you are.",
    ) { accent, ink -> staff(ink); notes(accent) },
    WelcomePage(
        "Bring it in from anywhere",
        "PDFs, photos, the camera scanner, links, or capture the music from any app on screen. Photos and captures are cropped to the music for you.",
    ) { accent, ink -> frame(accent); staff(ink, scale = 0.6f) },
    WelcomePage(
        "Read, turn, mark up",
        "Tap the edges, swipe, use a pedal, or turn hands-free. Write on the music with pens, text and stamps, in layers you can hide.",
    ) { accent, ink -> staff(ink); pen(accent) },
    WelcomePage(
        "Practise and perform",
        "Setlists with pauses, a metronome, tuner and drone, recordings of your takes, and a log of the time you put in.",
    ) { accent, ink -> pulse(accent, ink) },
)

/**
 * The first-run welcome: four short pages, then a choice of look. Swipe or tap Next; Skip
 * leaves at any point. [onUpdate] changes settings live so the accent picked shows at once.
 */
@Composable
fun WelcomeScreen(settings: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit, onDone: () -> Unit) {
    val count = pages.size + 1
    val pager = rememberPagerState { count }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val accent = StaveTheme.colors.accent
    val last = pager.currentPage == count - 1
    // Back steps through the pages; on the first page it leaves the app as usual.
    androidx.activity.compose.BackHandler(enabled = pager.currentPage > 0) {
        scope.launch { pager.animateScrollToPage(pager.currentPage - 1, animationSpec = StaveMotion.calm()) }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Stave", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp).weight(1f))
            // Hidden (not removed) on the last page, so the title doesn't jump.
            TextButton(onClick = onDone, enabled = !last, modifier = Modifier.graphicsLayer { alpha = if (last) 0f else 1f }) { Text("Skip") }
        }
        HorizontalPager(pager, modifier = Modifier.weight(1f)) { i ->
            // Each page drifts and fades a little as it slides.
            val offset = (pager.currentPage - i + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = 1f - offset * 0.6f; translationY = offset * 40f },
                contentAlignment = Alignment.Center,
            ) {
                if (i < pages.size) PageContent(pages[i]) else LookPage(settings, onUpdate)
            }
        }
        // Position dots.
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
            repeat(count) { i ->
                val w by animateFloatAsState(if (pager.currentPage == i) 22f else 8f, StaveMotion.snappy(), label = "dot")
                Box(
                    Modifier.padding(horizontal = 3.dp).size(w.coerceAtLeast(4f).dp, 8.dp)
                        .background(if (pager.currentPage == i) accent else accent.copy(alpha = 0.25f), CircleShape),
                )
            }
        }
        Button(
            onClick = {
                haptics.confirm()
                if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1, animationSpec = StaveMotion.calm()) }
            },
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(52.dp),
        ) { Text(if (last) "Start" else "Next") }
    }
}

@Composable
private fun PageContent(p: WelcomePage) {
    val accent = StaveTheme.colors.accent
    val ink = MaterialTheme.colorScheme.onBackground
    Column(
        Modifier.widthIn(max = 480.dp).padding(horizontal = 32.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Decoration only: screen readers skip it.
        Canvas(Modifier.size(220.dp, 160.dp).clearAndSetSemantics { }) { p.art(this, accent, ink) }
        Spacer(Modifier.height(32.dp))
        Text(p.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(12.dp))
        Text(p.body, style = SubtleText.copy(textAlign = TextAlign.Center))
    }
}

@Composable
private fun LookPage(settings: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit) {
    val haptics = rememberHaptics()
    Column(
        Modifier.widthIn(max = 480.dp).padding(horizontal = 28.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Make it yours", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        Text("Pick a light or dark look and an accent colour. You can change these any time in Settings.", style = SubtleText.copy(textAlign = TextAlign.Center))
        Spacer(Modifier.height(24.dp))
        ThemePicker(settings.themeMode) { m: ThemeMode -> haptics.tap(); onUpdate { it.copy(themeMode = m) } }
        Spacer(Modifier.height(24.dp))
        AccentGrid(settings.accentArgb, enabled = true) { argb -> haptics.tap(); onUpdate { it.copy(accentArgb = argb, syncLauncherAccent = false) } }
    }
}

// ---- simple line drawings in the house style ----

private fun DrawScope.staff(ink: Color, scale: Float = 1f) {
    val w = size.width * scale
    val x0 = (size.width - w) / 2
    val gap = size.height * 0.09f * scale
    val top = size.height / 2 - gap * 2
    for (l in 0 until 5) drawLine(ink.copy(alpha = 0.7f), Offset(x0, top + l * gap), Offset(x0 + w, top + l * gap), strokeWidth = 2f)
}

private fun DrawScope.notes(accent: Color) {
    val gap = size.height * 0.09f
    val top = size.height / 2 - gap * 2
    listOf(0.22f to 3f, 0.4f to 2f, 0.58f to 1.5f, 0.76f to 2.5f).forEach { (fx, line) ->
        val c = Offset(size.width * fx, top + gap * line)
        drawOval(accent, topLeft = c - Offset(gap * 0.75f, gap * 0.5f), size = androidx.compose.ui.geometry.Size(gap * 1.5f, gap))
        drawLine(accent, c + Offset(gap * 0.7f, 0f), c + Offset(gap * 0.7f, -gap * 3.2f), strokeWidth = 3f)
    }
}

private fun DrawScope.frame(accent: Color) {
    val k = size.minDimension * 0.18f
    val l = size.width * 0.12f; val r = size.width * 0.88f; val t = size.height * 0.08f; val b = size.height * 0.92f
    val s = Stroke(width = 5f, cap = StrokeCap.Round)
    listOf(
        listOf(Offset(l, t + k), Offset(l, t), Offset(l + k, t)), listOf(Offset(r - k, t), Offset(r, t), Offset(r, t + k)),
        listOf(Offset(r, b - k), Offset(r, b), Offset(r - k, b)), listOf(Offset(l + k, b), Offset(l, b), Offset(l, b - k)),
    ).forEach { pts ->
        val path = androidx.compose.ui.graphics.Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
        drawPath(path, accent, style = s)
    }
}

private fun DrawScope.pen(accent: Color) {
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(size.width * 0.15f, size.height * 0.8f)
        cubicTo(size.width * 0.35f, size.height * 0.62f, size.width * 0.6f, size.height * 0.98f, size.width * 0.85f, size.height * 0.75f)
    }
    drawPath(path, accent, style = Stroke(width = 6f, cap = StrokeCap.Round))
    drawLine(accent, Offset(size.width * 0.62f, size.height * 0.2f), Offset(size.width * 0.88f, size.height * 0.2f), strokeWidth = 5f, cap = StrokeCap.Round)
    drawLine(accent, Offset(size.width * 0.62f, size.height * 0.2f), Offset(size.width * 0.88f, size.height * 0.12f), strokeWidth = 5f, cap = StrokeCap.Round)
}

private fun DrawScope.pulse(accent: Color, ink: Color) {
    val cy = size.height / 2
    listOf(0.2f, 0.4f, 0.6f, 0.8f).forEachIndexed { i, fx ->
        drawCircle(if (i == 0) accent else accent.copy(alpha = 0.35f), radius = if (i == 0) 18f else 13f, center = Offset(size.width * fx, cy))
    }
    drawLine(ink.copy(alpha = 0.4f), Offset(size.width * 0.1f, cy + 46f), Offset(size.width * 0.9f, cy + 46f), strokeWidth = 2f)
}
