package com.stave.ui.notation

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.render.SystemPainter
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pixels per staff space at zoom 1: a comfortable reading size on a phone. */
private val BaseSpace = 9.dp
private const val MIN_ZOOM = 0.5f
private const val MAX_ZOOM = 3f

/**
 * One continuous system on paper: drag to scroll (with fling), pinch to zoom around the
 * fingers. The notes in view are exposed to TalkBack, each described like
 * "Measure 2, beat 3, quarter note, E 4", and TalkBack's scroll gestures move along the score.
 */
@Composable
fun ScoreView(layout: SystemLayout, paper: Color, ink: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val painter = remember(context) { SystemPainter(context) }
    val base = with(LocalDensity.current) { BaseSpace.toPx() }
    val margin = with(LocalDensity.current) { 16.dp.toPx() }
    var zoom by remember { mutableFloatStateOf(1f) }
    var scroll by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val flingJob = remember { arrayOfNulls<Job>(1) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        val space = base * zoom
        val maxScroll = (layout.width.toFloat() * space + 2 * margin - viewW).coerceAtLeast(0f)
        fun clamp(v: Float) = v.coerceIn(0f, maxScroll)
        scroll = clamp(scroll)
        // The system is centred vertically; things above the staff (tempo) are included.
        val systemH = ((layout.bottom - layout.top) * space).toFloat()
        val originY = (viewH - systemH) / 2f - (layout.top * space).toFloat()
        val originX = margin - scroll

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(layout, viewW) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        flingJob[0]?.cancel()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var pinched = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                // Pinch: zoom about the fingers' centre, keeping that point under them.
                                pinched = true
                                val factor = event.calculateZoom()
                                val c = event.calculateCentroid()
                                val newZoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                                val anchor = scroll + c.x - margin
                                scroll = anchor * (newZoom / zoom) - c.x + margin
                                zoom = newZoom
                            } else if (!pinched) {
                                val ch = pressed.first()
                                scroll -= ch.positionChange().x
                                tracker.addPosition(ch.uptimeMillis, ch.position)
                            }
                            scroll = scroll.coerceIn(0f, (layout.width.toFloat() * base * zoom + 2 * margin - viewW).coerceAtLeast(0f))
                            event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                        }
                        if (!pinched) {
                            val v = -tracker.calculateVelocity().x
                            flingJob[0] = scope.launch {
                                var last = 0f
                                AnimationState(0f, v).animateDecay(decay) {
                                    val next = clamp(scroll + (value - last))
                                    last = value
                                    if (next == scroll && value != 0f) cancelAnimation()
                                    scroll = next
                                }
                            }
                        }
                    }
                }
                .semantics {
                    contentDescription = "Score"
                    horizontalScrollAxisRange = ScrollAxisRange(value = { scroll }, maxValue = { maxScroll })
                    scrollBy { dx, _ -> scroll = clamp(scroll + dx); true }
                },
        ) {
            drawRect(paper)
            drawIntoCanvas { c ->
                painter.paint(c.nativeCanvas, layout, originX, originY, space, ink.toArgb(), visibleLeft = 0f, visibleRight = size.width)
            }
        }

        // TalkBack: one node per note or rest in view, in reading order.
        layout.hits.forEach { h ->
            val left = originX + (h.box.left * space).toFloat()
            val right = originX + (h.box.right * space).toFloat()
            if (right < 0 || left > viewW) return@forEach
            val top = originY + (h.box.top * space).toFloat()
            val density = LocalDensity.current
            with(density) {
                Box(
                    Modifier
                        .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(((right - left)).toDp(), ((h.box.height * space).toFloat()).toDp())
                        .semantics { contentDescription = h.description },
                )
            }
        }
    }
}
