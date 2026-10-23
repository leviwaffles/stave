package com.stave.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.stave.domain.reader.ReaderView
import com.stave.domain.reader.TurnStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs

sealed interface TurnRequest {
    data object Next : TurnRequest
    data object Previous : TurnRequest
    data class To(val index: Int, val animate: Boolean = true) : TurnRequest
}

/** Pinch and double-tap zoom on the current view. Plain state so gestures update it per frame. */
@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    val zoomed get() = scale > 1.02f

    /** Pinch: zoom around the fingers' centre and follow their movement. */
    fun transform(zoomChange: Float, pan: Offset, centroid: Offset, size: IntSize) {
        val newScale = (scale * zoomChange).coerceIn(1f, MAX)
        val center = Offset(size.width / 2f, size.height / 2f)
        // Keep the content under the fingers in place while scaling.
        val o = centroid - center - (centroid - center - offset) * (newScale / scale) + pan
        scale = newScale
        offset = clamp(o, newScale, size)
    }

    fun panBy(delta: Offset, size: IntSize) {
        offset = clamp(offset + delta, scale, size)
    }

    /** Springs to [target] zoom, keeping [focus] (a screen point) still. */
    suspend fun animateTo(target: Float, focus: Offset, size: IntSize) {
        val s0 = scale
        val o0 = offset
        val center = Offset(size.width / 2f, size.height / 2f)
        val o1 = if (target <= 1f) Offset.Zero else clamp(focus - center - (focus - center - o0) * (target / s0), target, size)
        animate(0f, 1f, animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f)) { t, _ ->
            scale = s0 + (target - s0) * t
            offset = o0 + (o1 - o0) * t
        }
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    private fun clamp(o: Offset, s: Float, size: IntSize): Offset {
        val maxX = (s - 1f) * size.width / 2f
        val maxY = (s - 1f) * size.height / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    companion object {
        const val MAX = 4f
        const val DOUBLE_TAP = 2.5f
    }
}

fun Modifier.zoomLayer(zoom: ZoomState) = graphicsLayer {
    scaleX = zoom.scale
    scaleY = zoom.scale
    translationX = zoom.offset.x
    translationY = zoom.offset.y
}

/**
 * The reader's gestures, seen before the pages get them: two fingers zoom, one finger pans
 * when zoomed, a swipe turns (for styles without a pager), and a still tap goes to [onTap]
 * unless a link marker on the page took it.
 */
fun Modifier.readerGestures(
    zoom: ZoomState,
    swipeTurns: Boolean,
    onTap: (Offset, IntSize) -> Unit,
    onSwipe: (forward: Boolean) -> Unit,
    onPinchEnd: () -> Unit,
    /** Annotating: one finger draws on the page, so only two-finger zoom is handled here. */
    annotating: Boolean = false,
) = pointerInput(swipeTurns, annotating) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var multi = false
        var moved = false
        var dx = 0f
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = e.changes.count { it.pressed }
            if (pressed >= 2) multi = true
            if (multi) {
                if (pressed >= 2) {
                    zoom.transform(e.calculateZoom(), e.calculatePan(), e.calculateCentroid(useCurrent = true), size)
                    e.changes.forEach { it.consume() } // keep the pager from turning mid-pinch
                }
            } else if (!annotating) {
                val c = e.changes.firstOrNull { it.id == down.id } ?: e.changes.first()
                if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                if (moved && zoom.zoomed) {
                    zoom.panBy(c.positionChange(), size)
                    c.consume()
                } else if (moved) {
                    dx = c.position.x - down.position.x
                }
            }
            if (e.changes.none { it.pressed }) break
        }
        when {
            multi -> onPinchEnd()
            annotating -> Unit
            !moved -> {
                // Same event, last pass: did a link marker (or link placement) consume it?
                val final = awaitPointerEvent(PointerEventPass.Final)
                if (final.changes.none { it.isConsumed }) onTap(down.position, size)
            }
            swipeTurns && !zoom.zoomed && abs(dx) > size.width * 0.12f -> onSwipe(dx < 0)
        }
    }
}

/**
 * Shows [views] one at a time and turns between them in the chosen [style]. Slide is a pager
 * that follows your finger; fade, curl and instant are drawn here. Turns arrive as [requests]
 * (taps, pedals, swipes, jumps); [onSettled] reports the view once a turn finishes, and
 * [onOverflow] fires when asked to turn past either end.
 */
@Composable
fun PageTurner(
    views: List<ReaderView>,
    start: Int,
    style: TurnStyle,
    requests: Flow<TurnRequest>,
    zoom: ZoomState,
    onSettled: (Int) -> Unit,
    onOverflow: (forward: Boolean) -> Unit,
    swipeEnabled: Boolean = true,
    content: @Composable (ReaderView, Int) -> Unit,
) {
    val settled by rememberUpdatedState(onSettled)
    val overflow by rememberUpdatedState(onOverflow)
    if (style == TurnStyle.SLIDE) {
        val pager = rememberPagerState(start.coerceIn(0, (views.size - 1).coerceAtLeast(0))) { views.size }
        LaunchedEffect(pager) {
            snapshotFlow { pager.settledPage }.distinctUntilChanged().collect {
                zoom.reset()
                settled(it)
            }
        }
        LaunchedEffect(requests, pager) {
            requests.collect { r ->
                val target = when (r) {
                    TurnRequest.Next -> pager.currentPage + 1
                    TurnRequest.Previous -> pager.currentPage - 1
                    is TurnRequest.To -> r.index
                }
                when {
                    target < 0 -> overflow(false)
                    target > views.lastIndex -> overflow(true)
                    r is TurnRequest.To && !r.animate -> pager.scrollToPage(target)
                    else -> pager.animateScrollToPage(target, animationSpec = spring(dampingRatio = 1f, stiffness = 500f))
                }
            }
        }
        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1, // neighbours are laid out (and rendered) ahead of time
            userScrollEnabled = !zoom.zoomed && swipeEnabled,
            modifier = Modifier.fillMaxSize(),
        ) { i ->
            Box(Modifier.fillMaxSize().clipToBounds().then(if (i == pager.currentPage) Modifier.zoomLayer(zoom) else Modifier)) {
                content(views[i], i)
            }
        }
        return
    }

    var shown by remember { mutableIntStateOf(start.coerceIn(0, (views.size - 1).coerceAtLeast(0))) }
    var incoming by remember { mutableStateOf<Int?>(null) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { settled(shown) }
    LaunchedEffect(requests, style) {
        // Sequential on purpose: two quick pedal presses turn two pages, one after the other.
        requests.collect { r ->
            val target = when (r) {
                TurnRequest.Next -> shown + 1
                TurnRequest.Previous -> shown - 1
                is TurnRequest.To -> r.index
            }
            when {
                target < 0 -> overflow(false)
                target > views.lastIndex -> overflow(true)
                target == shown -> Unit
                style == TurnStyle.INSTANT || (r is TurnRequest.To && !r.animate) -> {
                    shown = target
                    zoom.reset()
                    settled(target)
                }
                else -> {
                    incoming = target
                    progress.snapTo(0f)
                    progress.animateTo(1f, spring(dampingRatio = 1f, stiffness = if (style == TurnStyle.CURL) 260f else 420f))
                    shown = target
                    incoming = null
                    zoom.reset()
                    settled(target)
                }
            }
        }
    }

    val density = LocalDensity.current.density
    val inc = incoming
    Box(Modifier.fillMaxSize()) {
        if (inc == null) {
            Box(Modifier.fillMaxSize().clipToBounds().zoomLayer(zoom)) { content(views[shown], shown) }
        } else if (style == TurnStyle.FADE) {
            content(views[shown], shown)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress.value }) { content(views[inc], inc) }
        } else {
            // Curl-style: the page swings away around its left edge (the spine), shading as it
            // turns, revealing the next page underneath. Going back, the previous page swings in.
            val forward = inc > shown
            val under = if (forward) inc else shown
            val over = if (forward) shown else inc
            content(views[under], under)
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        cameraDistance = 14f * density
                        val p = if (forward) progress.value else 1f - progress.value
                        rotationY = -90f * p
                        shadowElevation = 12f * p
                    },
            ) {
                content(views[over], over)
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        alpha = (if (forward) progress.value else 1f - progress.value) * 0.45f
                    }.background(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black))),
                )
            }
        }
    }
}
