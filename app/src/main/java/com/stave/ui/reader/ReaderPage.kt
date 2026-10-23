package com.stave.ui.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.stave.data.render.PageRenderer
import com.stave.domain.model.Page
import com.stave.domain.model.ScoreLink
import com.stave.domain.reader.DisplayMode
import com.stave.domain.reader.ReaderView
import com.stave.ui.navigation.sharedElement
import com.stave.ui.theme.StaveTheme
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Paper color behind pages for each display mode. */
fun DisplayMode.background(): Color = when (this) {
    DisplayMode.NORMAL -> Color(0xFFFFFFFF)
    DisplayMode.DARK -> Color(0xFF000000)
    DisplayMode.SEPIA -> Color(0xFFF4ECD8)
}

/** Dark inverts (white paper becomes black, ink becomes soft white); sepia warms the paper. */
fun DisplayMode.filter(): ColorFilter? = when (this) {
    DisplayMode.NORMAL -> null
    DisplayMode.DARK -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(
            -0.92f, 0f, 0f, 0f, 235f,
            0f, -0.92f, 0f, 0f, 235f,
            0f, 0f, -0.92f, 0f, 235f,
            0f, 0f, 0f, 1f, 0f,
        )),
    )
    DisplayMode.SEPIA -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(
            0.96f, 0f, 0f, 0f, 0f,
            0f, 0.92f, 0f, 0f, 0f,
            0f, 0f, 0.80f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )),
    )
}

/** What a page needs from the reader around it. */
class PageEnv(
    val renderer: PageRenderer,
    val widthPx: Int,
    val display: DisplayMode,
    val links: List<ScoreLink>,
    /** Placing a new link: taps on a page report a position instead of turning. */
    val placing: Boolean,
    val onPlace: (page: Int, x: Float, y: Float) -> Unit,
    val onLink: (ScoreLink) -> Unit,
    /** Thumbnail shown under page 0 while it renders, and the key it shares with the library. */
    val placeholder: String?,
    val sharedKey: String?,
    /** Annotation marks to draw, and drawing input while annotating. */
    val marks: MarkHooks? = null,
)

private sealed interface Render {
    data object Pending : Render
    data object Failed : Render
    data class Done(val bitmap: Bitmap) : Render
}

/** Draws whatever a [ReaderView] shows: one page, a two-page spread, or a half-page turn. */
@Composable
fun ViewContent(view: ReaderView, pages: List<Page>, env: PageEnv, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(env.display.background()), contentAlignment = Alignment.Center) {
        when (view) {
            is ReaderView.Single -> pages.getOrNull(view.page)?.let { OnePage(view.page, it, env, Modifier.fillMaxSize().padding(4.dp)) }
            is ReaderView.Spread -> Row(Modifier.fillMaxSize().padding(4.dp)) {
                pages.getOrNull(view.left)?.let { OnePage(view.left, it, env, Modifier.weight(1f).fillMaxHeight(), Alignment.CenterEnd) }
                val right = view.right?.let { pages.getOrNull(it) }
                if (right != null) OnePage(view.right, right, env, Modifier.weight(1f).fillMaxHeight(), Alignment.CenterStart)
                else Box(Modifier.weight(1f))
            }
            is ReaderView.Half -> HalfTurn(view, pages, env)
        }
    }
}

/**
 * The top half of the next page over the bottom half of this one, with a thin rule between,
 * so you can read ahead while finishing the current page.
 */
@Composable
private fun HalfTurn(view: ReaderView.Half, pages: List<Page>, env: PageEnv) {
    val accent = StaveTheme.colors.accent
    BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
        val bottom = pages.getOrNull(view.bottom)
        val top = pages.getOrNull(view.top)
        if (bottom != null) OnePage(view.bottom, bottom, env, Modifier.fillMaxSize())
        if (top != null) {
            val fullHeight = maxHeight
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.5f).clipToBounds().background(env.display.background())) {
                // The next page at full height, pinned to the top and clipped to the upper half,
                // so it lines up exactly with where it will sit after the turn.
                Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(fullHeight)) {
                    OnePage(view.top, top, env, Modifier.fillMaxSize())
                }
            }
            Canvas(Modifier.fillMaxWidth().fillMaxHeight(0.5f)) {
                // On the inverted dark page the accent can vanish into black; use soft white there.
                val rule = if (env.display == DisplayMode.DARK) Color.White.copy(alpha = 0.55f) else accent.copy(alpha = 0.7f)
                drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun OnePage(index: Int, page: Page, env: PageEnv, modifier: Modifier, align: Alignment = Alignment.Center) {
    val result by produceState<Render>(env.renderer.cached(page, env.widthPx)?.let(Render::Done) ?: Render.Pending, page, env.widthPx) {
        value = (env.renderer.cached(page, env.widthPx) ?: env.renderer.render(page, env.widthPx))?.let(Render::Done) ?: Render.Failed
    }
    val bitmap = (result as? Render.Done)?.bitmap
    Box(modifier.semantics { contentDescription = "Page ${index + 1}" }, contentAlignment = align) {
        val aspect = bitmap?.let { it.width.toFloat() / it.height } ?: PAGE_ASPECT
        // Sized to the page itself, so taps and markers map straight to page fractions.
        Box(
            Modifier
                .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                .then(if (index == 0 && env.sharedKey != null) Modifier.sharedElement(env.sharedKey) else Modifier)
                .linkTaps(index, env)
                .then(if (env.marks?.session != null) Modifier.annotateInput(index, page.crop, env.marks) else Modifier),
        ) {
            if (index == 0 && env.placeholder != null && bitmap == null) {
                AsyncImage(File(env.placeholder), null, contentScale = ContentScale.Fit, colorFilter = env.display.filter(), modifier = Modifier.fillMaxSize())
            }
            if (bitmap != null) {
                val image = remember(bitmap) { bitmap.asImageBitmap() }
                Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, colorFilter = env.display.filter(), modifier = Modifier.fillMaxSize())
            }
            env.marks?.let { MarkLayer(index, page.crop, env.display, it) }
            LinkMarkers(env.links.filter { it.fromPage == index })
        }
        if (result is Render.Failed) {
            Text(
                "This page couldn't be displayed. The file may be damaged.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(32.dp),
            )
        }
    }
}

/**
 * Taps on the page itself: place a link while placing, or follow a marker. Anything else is
 * left unconsumed for the reader's tap zones.
 */
private fun Modifier.linkTaps(index: Int, env: PageEnv) = pointerInput(index, env.placing, env.links) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // Only a still, single-finger tap counts; anything else belongs to zoom, pan or turning.
        var up: PointerInputChange? = null
        while (up == null) {
            val e = awaitPointerEvent()
            if (e.changes.size > 1) return@awaitEachGesture
            val c = e.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
            if (!c.pressed) up = c
        }
        val fx = up.position.x / size.width
        val fy = up.position.y / size.height
        if (env.placing) {
            up.consume()
            env.onPlace(index, fx.coerceIn(0f, 1f), fy.coerceIn(0f, 1f))
            return@awaitEachGesture
        }
        // Markers are small; accept taps within about 28dp.
        val reachX = 28.dp.toPx() / size.width
        val reachY = 28.dp.toPx() / size.height
        val hit = env.links.filter { it.fromPage == index }
            .minByOrNull { abs(it.fromX - fx) / reachX + abs(it.fromY - fy) / reachY }
            ?.takeIf { abs(it.fromX - fx) < reachX && abs(it.fromY - fy) < reachY }
        if (hit != null) {
            up.consume()
            env.onLink(hit)
        }
    }
}

@Composable
private fun LinkMarkers(links: List<ScoreLink>) {
    if (links.isEmpty()) return
    val accent = StaveTheme.colors.accent
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        links.forEach { link ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = accent,
                contentColor = StaveTheme.colors.onAccent,
                shadowElevation = 2.dp,
                modifier = Modifier
                    .offset { IntOffset((link.fromX * w).roundToInt(), (link.fromY * h).roundToInt()) }
                    .graphicsLayer { translationX = -size.width / 2; translationY = -size.height / 2 }
                    .semantics { contentDescription = "Jump: ${link.label} to page ${link.toPage + 1}" },
            ) {
                Text(link.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}

/** Letter/A4 proportions until the real page has rendered. */
const val PAGE_ASPECT = 0.77f
