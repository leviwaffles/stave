package com.stave.ui.notation

import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.model.ElementId
import com.stave.notation.model.Fraction
import com.stave.notation.render.SystemPainter
import com.stave.ui.notation.editor.InputMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pixels per staff space at zoom 1: a comfortable reading size on a phone. */
private val BaseSpace = 9.dp
private const val MIN_ZOOM = 0.5f
private const val MAX_ZOOM = 3f

/** What touching the score does while editing; null for reading. */
class ScoreEditing(
    val mode: InputMode,
    /** Bar starts plus the score's end, to turn columns into positions. */
    val starts: List<Fraction>,
    /** Note input: the cursor's position, drawn as a soft column. */
    val cursor: Fraction?,
    val onPlace: (Fraction, Int) -> Unit,
    val onPlacing: (Fraction, Int) -> Unit,
    val onSelect: (ElementId, Int) -> Unit,
    val onExtend: (ElementId) -> Unit,
    val onSelectMeasure: (Int) -> Unit,
    val onSelectStaff: () -> Unit,
    /** The colour of the voice being written (the cursor takes it). */
    val voiceColor: Color? = null,
    val onClear: () -> Unit,
    val onDragStart: (ElementId) -> Boolean,
    val onDrag: (Int) -> Unit,
    val onDragEnd: () -> Unit,
)

/** Where a finger is choosing to put a note: the snapped column and staff step, and the finger itself. */
private data class Placing(val x: Double, val step: Int, val position: Fraction, val finger: Offset)

/**
 * One continuous system on paper: drag to scroll (with fling), pinch to zoom around the
 * fingers. The notes in view are exposed to TalkBack, each described like
 * "Measure 2, beat 3, quarter note, E 4", and TalkBack's scroll gestures move along the score.
 *
 * While editing ([editing] set): in note input a tap on the staff writes a note there, and a
 * press-and-hold shows a magnifier with the note's place before it's written; the cursor is
 * kept in view. In Select mode a tap selects (a double tap selects the bar), press-and-hold then
 * slide selects a range, and dragging a selected note up or down moves it by step.
 */
@Composable
fun ScoreView(
    layout: SystemLayout,
    paper: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    highlighted: Set<ElementId> = emptySet(),
    accent: Color = ink,
    editing: ScoreEditing? = null,
) {
    val context = LocalContext.current
    val painter = remember(context) { SystemPainter(context) }
    val density = LocalDensity.current
    val base = with(density) { BaseSpace.toPx() }
    val margin = with(density) { 16.dp.toPx() }
    var zoom by remember { mutableFloatStateOf(1f) }
    var scroll by remember { mutableFloatStateOf(0f) }
    var placing by remember { mutableStateOf<Placing?>(null) }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val flingJob = remember { arrayOfNulls<Job>(1) }
    val edit by rememberUpdatedState(editing)
    val lastTap = remember { longArrayOf(0L) }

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
        fun toX(px: Float) = ((px - originX) / space).toDouble()
        fun toY(py: Float) = ((py - originY) / space).toDouble()

        // Keep the cursor in view: when it leaves the middle of the screen, glide it to a third of the way in.
        val cursorX = editing?.cursor?.let { ScoreGeometry.cursorX(layout, editing.starts, it) }
        LaunchedEffect(cursorX, viewW) {
            if (cursorX == null) return@LaunchedEffect
            val px = margin + (cursorX * space).toFloat() - scroll
            if (px < viewW * 0.12f || px > viewW * 0.82f) {
                val target = clamp(margin + (cursorX * space).toFloat() - viewW / 3f)
                val anim = Animatable(scroll)
                anim.animateTo(target, com.stave.ui.theme.StaveMotion.calm()) { scroll = clamp(value) }
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(layout, viewW, viewH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        flingJob[0]?.cancel()
                        val e = edit
                        // Decide what the touch is: a tap, a hold, a scroll or a pinch.
                        val holdMs = if (e?.mode == InputMode.SELECT) 380L else 160L
                        var kind = "hold"
                        if (e != null) {
                            kind = withTimeoutOrNull(holdMs) {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    if (ev.changes.count { it.pressed } >= 2) return@withTimeoutOrNull "pinch"
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull "tap"
                                    if (!ch.pressed) return@withTimeoutOrNull "tap"
                                    val d = ch.position - down.position
                                    if (d.getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull if (abs(d.y) > abs(d.x) * 1.2f) "vertical" else "scroll"
                                }
                                @Suppress("UNREACHABLE_CODE") "tap"
                            } ?: "hold"
                        } else kind = "scroll"

                        val sx = toX(down.position.x)
                        val sy = toY(down.position.y)
                        when {
                            e == null || kind == "scroll" || kind == "pinch" -> scrollAndZoom(down, kind == "pinch", { scroll }, { scroll = it }, { zoom }, { zoom = it }, layout, base, margin, viewW) { v ->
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
                            e.mode == InputMode.NOTE && kind == "tap" -> {
                                val pos = ScoreGeometry.positionAt(layout, e.starts, sx)
                                e.onPlace(pos, ScoreGeometry.stepAt(sy))
                            }
                            e.mode == InputMode.NOTE -> {
                                // Hold (or a vertical slide): choose the spot under a magnifier, write on release.
                                fun update(p: Offset) {
                                    val x = toX(p.x); val y = toY(p.y)
                                    val pos = ScoreGeometry.positionAt(layout, e.starts, x)
                                    val step = ScoreGeometry.stepAt(y)
                                    val old = placing
                                    placing = Placing(ScoreGeometry.cursorX(layout, e.starts, pos), step, pos, p)
                                    if (old == null || old.step != step || old.position != pos) e.onPlacing(pos, step)
                                }
                                update(down.position)
                                var cancelled = false
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.count { it.pressed } >= 2) { cancelled = true; break }
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    update(ch.position)
                                    ch.consume()
                                }
                                val p = placing
                                placing = null
                                if (!cancelled && p != null) e.onPlace(p.position, p.step)
                            }
                            kind == "tap" -> {
                                val now = down.uptimeMillis
                                val hit = ScoreGeometry.hitAt(layout, sx, sy)
                                val measure = layout.measures.indexOfFirst { sx >= it.left && sx < it.right }
                                if (now - lastTap[0] < 320 && measure >= 0) {
                                    // A double tap selects the whole staff.
                                    e.onSelectStaff()
                                    lastTap[0] = 0
                                } else {
                                    lastTap[0] = now
                                    when {
                                        hit != null -> e.onSelect(hit.id, ScoreGeometry.stepAt(sy))
                                        // An empty part of a bar selects the bar.
                                        measure >= 0 && sy > -3 && sy < 7 -> e.onSelectMeasure(measure)
                                        else -> e.onClear()
                                    }
                                }
                            }
                            kind == "vertical" -> {
                                val hit = ScoreGeometry.hitAt(layout, sx, sy)
                                if (hit != null && e.onDragStart(hit.id)) {
                                    val half = space * 0.5f
                                    var steps = 0
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        val s = (-(ch.position.y - down.position.y) / half).roundToInt()
                                        if (s != steps) { steps = s; e.onDrag(s) }
                                        ch.consume()
                                    }
                                    e.onDragEnd()
                                } else {
                                    scrollAndZoom(down, false, { scroll }, { scroll = it }, { zoom }, { zoom = it }, layout, base, margin, viewW) { }
                                }
                            }
                            else -> {
                                // Press-and-hold in Select mode: select there, then slide to extend.
                                val hit = ScoreGeometry.hitAt(layout, sx, sy)
                                if (hit != null) e.onSelect(hit.id, ScoreGeometry.stepAt(sy))
                                var lastId = hit?.id
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    val h = ScoreGeometry.hitAt(layout, toX(ch.position.x), toY(ch.position.y), slop = 1.5)
                                    if (h != null && h.id != lastId) {
                                        if (lastId == null) e.onSelect(h.id, ScoreGeometry.stepAt(toY(ch.position.y))) else e.onExtend(h.id)
                                        lastId = lastId ?: h.id
                                    }
                                    ch.consume()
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
            if (cursorX != null) {
                // The cursor: a soft band where the next note goes.
                val cx = originX + ((cursorX + 0.6) * space).toFloat()
                drawRoundRect(
                    (editing.voiceColor ?: accent).copy(alpha = 0.22f),
                    topLeft = Offset(cx - space * 1.0f, originY - space * 1.6f),
                    size = Size(space * 2.0f, space * 7.2f),
                    cornerRadius = CornerRadius(space * 0.5f),
                )
                drawRect(editing.voiceColor ?: accent, Offset(cx - space * 0.08f, originY - space * 1.6f), Size(space * 0.16f, space * 0.7f))
            }
            drawIntoCanvas { c ->
                painter.paint(c.nativeCanvas, layout, originX, originY, space, ink.toArgb(), highlighted, accent.toArgb(), visibleLeft = 0f, visibleRight = size.width)
            }
            placing?.let { p ->
                ghost(p, originX, originY, space, accent)
                loupe(p, layout, painter, originX, originY, space, paper, ink, accent)
            }
        }

        // TalkBack: one node per note or rest in view, in reading order; while editing, selectable.
        layout.hits.forEach { h ->
            val left = originX + (h.box.left * space).toFloat()
            val right = originX + (h.box.right * space).toFloat()
            if (right < 0 || left > viewW) return@forEach
            val top = originY + (h.box.top * space).toFloat()
            with(density) {
                Box(
                    Modifier
                        .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(((right - left)).toDp(), ((h.box.height * space).toFloat()).toDp())
                        .semantics {
                            contentDescription = h.description
                            val e = editing
                            if (e != null) {
                                selected = h.id in highlighted
                                onClick(label = "Select") { e.onSelect(h.id, 4); true }
                            }
                        },
                )
            }
        }
    }
}

/** Scrolling (one finger, with fling) and pinch zoom, from [down] until the fingers lift. */
private suspend fun AwaitPointerEventScope.scrollAndZoom(
    down: PointerInputChange,
    startPinched: Boolean,
    getScroll: () -> Float, setScroll: (Float) -> Unit,
    getZoom: () -> Float, setZoom: (Float) -> Unit,
    layout: SystemLayout, base: Float, margin: Float, viewW: Float,
    fling: (Float) -> Unit,
) {
    val tracker = VelocityTracker()
    tracker.addPosition(down.uptimeMillis, down.position)
    var pinched = startPinched
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) break
        var scroll = getScroll()
        if (pressed.size >= 2) {
            // Pinch: zoom about the fingers' centre, keeping that point under them.
            pinched = true
            val zoom = getZoom()
            val factor = event.calculateZoom()
            val c = event.calculateCentroid()
            val newZoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
            val anchor = scroll + c.x - margin
            scroll = anchor * (newZoom / zoom) - c.x + margin
            setZoom(newZoom)
        } else if (!pinched) {
            val ch = pressed.first()
            scroll -= ch.positionChange().x
            tracker.addPosition(ch.uptimeMillis, ch.position)
        }
        setScroll(scroll.coerceIn(0f, (layout.width.toFloat() * base * getZoom() + 2 * margin - viewW).coerceAtLeast(0f)))
        event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
    }
    if (!pinched) fling(-tracker.calculateVelocity().x)
}

/** The note-to-be: an accent notehead on the chosen line or space, with ledger lines off the staff. */
private fun DrawScope.ghost(p: Placing, originX: Float, originY: Float, space: Float, accent: Color) {
    val hx = originX + (p.x * space).toFloat()
    val hy = originY + (ScoreGeometry.yOf(p.step) * space).toFloat()
    ledgers(p.step, hx, originY, space, accent)
    rotate(-20f, Offset(hx + space * 0.59f, hy)) {
        drawOval(accent, Offset(hx, hy - space * 0.42f), Size(space * 1.18f, space * 0.84f))
    }
}

private fun DrawScope.ledgers(step: Int, hx: Float, originY: Float, space: Float, color: Color) {
    val ledgerSteps = if (step <= -2) (-2 downTo step step 2) else if (step >= 10) (10..step step 2) else IntProgression.fromClosedRange(0, -1, 1)
    for (s in ledgerSteps) {
        val y = originY + (ScoreGeometry.yOf(s) * space).toFloat()
        drawLine(color, Offset(hx - space * 0.4f, y), Offset(hx + space * 1.6f, y), strokeWidth = space * 0.16f)
    }
}

/**
 * A magnifier above the finger: the score at twice the size around the chosen spot, with the
 * ghost note, so the finger never hides the line or space being chosen.
 */
private fun DrawScope.loupe(p: Placing, layout: SystemLayout, painter: SystemPainter, originX: Float, originY: Float, space: Float, paper: Color, ink: Color, accent: Color) {
    val w = 150.dp.toPx(); val h = 96.dp.toPx()
    val left = (p.finger.x - w / 2).coerceIn(4f, size.width - w - 4f)
    val top = (p.finger.y - h - 56.dp.toPx()).coerceAtLeast(4f)
    val zoom = 2f
    val big = space * zoom
    val focusX = (p.x + 0.6).toFloat()
    val focusY = ScoreGeometry.yOf(p.step).toFloat()
    val ox = left + w / 2 - focusX * big
    val oy = top + h / 2 - focusY * big
    clipRect(left, top, left + w, top + h) {
        drawRect(paper, Offset(left, top), Size(w, h))
        drawIntoCanvas { c -> painter.paint(c.nativeCanvas, layout, ox, oy, big, ink.toArgb()) }
        ghost(p.copy(x = p.x), ox, oy, big, accent)
    }
    drawRoundRect(accent, Offset(left, top), Size(w, h), CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx()))
}
