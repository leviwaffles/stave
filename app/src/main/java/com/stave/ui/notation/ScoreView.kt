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
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SnapshotMutationPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.stave.notation.engrave.ContinuousLayout
import com.stave.notation.engrave.HitTarget
import com.stave.notation.engrave.Page
import com.stave.notation.engrave.PagedScore
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.model.ElementId
import com.stave.notation.model.Fraction
import com.stave.notation.render.SystemPainter
import com.stave.ui.notation.editor.InputMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pixels per staff space at zoom 1 in continuous view: a comfortable reading size on a phone. */
private val BaseSpace = 9.dp
private const val PAGE_GAP = 6.0

/** A system placed in the scene, its top staff line at ([x], [y]) staff spaces. */
class PlacedLine(val layout: SystemLayout, val x: Double, val y: Double) {
    val first: Int get() = layout.measures.firstOrNull()?.index ?: 0
    val last: Int get() = layout.measures.lastOrNull()?.index ?: 0
}

/** A page in the scene, its top-left corner at ([x], [y]). */
class PlacedPage(val page: Page, val x: Double, val y: Double)

/**
 * What the score view shows, in staff spaces: one long system (continuous view) or pages stacked
 * one under another (page view). Everything else (drawing, touch, the cursor) works the same.
 */
class ScoreScene private constructor(val lines: List<PlacedLine>, val pages: List<PlacedPage>, val width: Double, val height: Double) {
    val paged: Boolean get() = pages.isNotEmpty()

    /** The line a touch at scene ([x], [y]) means: the one whose band holds it, else the nearest on that page. */
    fun lineAt(x: Double, y: Double): PlacedLine? {
        // Continuous view: the segment under the finger (they all share the same height).
        if (pages.isEmpty() && lines.size > 1) return lines.lastOrNull { x >= it.x } ?: lines.first()
        val page = pages.firstOrNull { y >= it.y && y <= it.y + it.page.height }
        val candidates = if (page == null) lines else lines.filter { it.y >= page.y && it.y <= page.y + page.page.height }
        return candidates.minByOrNull { l ->
            val top = l.y + l.layout.top - 0.5; val bottom = l.y + l.layout.bottom + 0.5
            if (y in top..bottom) 0.0 else minOf(abs(y - top), abs(y - bottom))
        }
    }

    /** The line holding bar [measure] (past the end: the last line). */
    fun lineFor(measure: Int): PlacedLine? = lines.firstOrNull { measure in it.first..it.last } ?: lines.lastOrNull()

    companion object {
        /** Continuous view: the line's segments end to end, their staves level. */
        fun continuous(line: ContinuousLayout) =
            ScoreScene(line.segments.map { PlacedLine(it.layout, it.x, -line.top) }, emptyList(), line.width, line.bottom - line.top)

        /** One system on its own (tests and previews). */
        fun continuous(layout: SystemLayout) = ScoreScene(listOf(PlacedLine(layout, 0.0, -layout.top)), emptyList(), layout.width, layout.bottom - layout.top)

        fun pages(paged: PagedScore): ScoreScene {
            val pages = ArrayList<PlacedPage>()
            val lines = ArrayList<PlacedLine>()
            var y = 0.0
            paged.pages.forEach { p ->
                pages += PlacedPage(p, 0.0, y)
                p.systems.forEach { s -> lines += PlacedLine(s.layout, s.x, y + s.y) }
                y += p.height + PAGE_GAP
            }
            val width = paged.pages.maxOfOrNull { it.width } ?: 1.0
            return ScoreScene(lines, pages, width, (y - PAGE_GAP).coerceAtLeast(1.0))
        }
    }
}

/** What touching the score does while editing; null for reading. */
/** Where playback is ([at], from the start of the score) and where each bar starts. */
class Playhead(val at: Fraction, val starts: List<Fraction>)

class ScoreEditing(
    val mode: InputMode,
    /** Bar starts plus the score's end, to turn columns into positions. */
    val starts: List<Fraction>,
    /** Note input: the cursor's position, drawn as a soft column on [cursorStaff]. */
    val cursor: Fraction?,
    val cursorStaff: ElementId?,
    val onPlace: (ElementId?, Fraction, Int) -> Unit,
    val onPlacing: (ElementId?, Fraction, Int) -> Unit,
    val onSelect: (ElementId, Int) -> Unit,
    val onExtend: (ElementId) -> Unit,
    val onSelectMeasure: (ElementId?, Int) -> Unit,
    val onSelectStaff: (ElementId?) -> Unit,
    val onClear: () -> Unit,
    val onDragStart: (ElementId) -> Boolean,
    val onDrag: (Int) -> Unit,
    val onDragEnd: () -> Unit,
    /** The colour of the voice being written (the cursor takes it). */
    val voiceColor: Color? = null,
)

/** Where a finger is choosing to put a note: the snapped column and staff step on [line], and the finger. */
private data class Placing(val line: PlacedLine, val by: Double, val x: Double, val step: Int, val position: Fraction, val finger: Offset)

/**
 * The score on paper: drag to scroll (with fling), pinch to zoom around the fingers. In
 * continuous view it scrolls sideways; in page view down the pages (and sideways when zoomed in).
 * The notes in view are exposed to TalkBack ("Measure 2, beat 3, quarter note, E 4").
 *
 * While editing ([editing] set): in note input a tap on a staff writes a note there, and a
 * press-and-hold shows a magnifier first; the cursor is kept in view. In Select mode a tap selects
 * (an empty part of a bar selects the bar, a double tap the whole staff), press-and-hold then slide
 * selects a range, and dragging a selected note up or down moves it by step.
 */
@Composable
fun ScoreView(
    scene: ScoreScene,
    paper: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    highlighted: Set<ElementId> = emptySet(),
    accent: Color = ink,
    editing: ScoreEditing? = null,
    desk: Color = paper,
    /** Playback's position: a line across the system, kept in view. */
    playhead: Playhead? = null,
) {
    val context = LocalContext.current
    val painter = remember(context) { SystemPainter(context) }
    val graphics = LocalGraphicsContext.current
    val pageNodes = remember(painter, graphics) { PageNodes(painter, graphics) }
    DisposableEffect(pageNodes) { onDispose { pageNodes.release() } }
    val density = LocalDensity.current
    val base = with(density) { BaseSpace.toPx() }
    val margin = with(density) { 16.dp.toPx() }
    var zoom by remember(scene.paged) { mutableFloatStateOf(1f) }
    var scrollX by remember(scene.paged) { mutableFloatStateOf(0f) }
    var scrollY by remember(scene.paged) { mutableFloatStateOf(0f) }
    var placing by remember { mutableStateOf<Placing?>(null) }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val flingJobs = remember { arrayOfNulls<Job>(2) }
    val edit by rememberUpdatedState(editing)
    val currentScene by rememberUpdatedState(scene)
    val lastTap = remember { longArrayOf(0L) }

    // Clipped: scrolled pages must not draw over the bars above and below.
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        // Page view starts with the page filling the width; continuous view at a reading size.
        val paged = scene.paged
        val minZoom = if (paged) 1f else 0.5f
        val maxZoom = if (paged) 4f else 3f
        fun spaceFor(z: Float) = if (paged) (viewW - 2 * margin) / currentScene.width.toFloat() * z else base * z
        val space = spaceFor(zoom)
        val contentW = scene.width.toFloat() * space + 2 * margin
        val contentH = scene.height.toFloat() * space + 2 * margin
        val maxX = (contentW - viewW).coerceAtLeast(0f)
        val maxY = (contentH - viewH).coerceAtLeast(0f)
        scrollX = scrollX.coerceIn(0f, maxX)
        scrollY = scrollY.coerceIn(0f, maxY)
        // Smaller than the view: centred.
        val originX = (if (contentW < viewW) (viewW - contentW) / 2 else -scrollX) + margin
        val originY = (if (contentH < viewH) (viewH - contentH) / 2 else -scrollY) + margin
        fun toX(px: Float) = ((px - originX) / space).toDouble()
        fun toY(py: Float) = ((py - originY) / space).toDouble()

        // The cursor, on whichever line holds its bar.
        val cursorLine = editing?.cursor?.let { at ->
            val bar = editing.starts.indexOfLast { it <= at }.coerceAtMost(editing.starts.size - 2).coerceAtLeast(0)
            scene.lineFor(bar)?.let { line -> line to ScoreGeometry.cursorX(line.layout, editing.starts, at) }
        }
        // Playback: a line across the whole system at the sounding position.
        val playLine = playhead?.let { ph ->
            val bar = ph.starts.indexOfLast { it <= ph.at }.coerceAtMost(ph.starts.size - 2).coerceAtLeast(0)
            scene.lineFor(bar)?.let { line -> line to ScoreGeometry.cursorX(line.layout, ph.starts, ph.at) }
        }
        // Follow it: turn the page (or scroll on) before it reaches the edge.
        LaunchedEffect(playLine?.first, (playLine?.second?.div(4))?.toInt(), viewW, viewH, paged) {
            val (line, x) = playLine ?: return@LaunchedEffect
            val px = margin + ((line.x + x) * space).toFloat() - scrollX
            if (maxX > 0 && (px < 0 || px > viewW * 0.8f)) {
                val target = (margin + ((line.x + x) * space).toFloat() - viewW * 0.15f).coerceIn(0f, maxX)
                launch { Animatable(scrollX).animateTo(target, com.stave.ui.theme.StaveMotion.snappy()) { scrollX = value.coerceIn(0f, maxX) } }
            }
            if (paged) {
                val top = margin + ((line.y + line.layout.top) * space).toFloat() - scrollY
                val bottom = margin + ((line.y + line.layout.bottom) * space).toFloat() - scrollY
                if (top < 0 || bottom > viewH) {
                    val target = (margin + ((line.y + line.layout.top) * space).toFloat() - viewH / 6f).coerceIn(0f, maxY)
                    Animatable(scrollY).animateTo(target, com.stave.ui.theme.StaveMotion.calm()) { scrollY = value.coerceIn(0f, maxY) }
                }
            }
        }

        // Keep it in view: when it drifts out of the middle of the screen, glide it back in.
        LaunchedEffect(cursorLine?.second, cursorLine?.first?.y, viewW, viewH, paged) {
            val (line, cx) = cursorLine ?: return@LaunchedEffect
            val px = margin + ((line.x + cx) * space).toFloat() - scrollX
            if (maxX > 0 && (px < viewW * 0.12f || px > viewW * 0.82f)) {
                val target = (margin + ((line.x + cx) * space).toFloat() - viewW / 3f).coerceIn(0f, maxX)
                launch { Animatable(scrollX).animateTo(target, com.stave.ui.theme.StaveMotion.calm()) { scrollX = value.coerceIn(0f, maxX) } }
            }
            if (paged) {
                val top = margin + ((line.y + line.layout.top) * space).toFloat() - scrollY
                val bottom = margin + ((line.y + line.layout.bottom) * space).toFloat() - scrollY
                if (top < 0 || bottom > viewH) {
                    val target = (margin + ((line.y + line.layout.top) * space).toFloat() - viewH / 4f).coerceIn(0f, maxY)
                    Animatable(scrollY).animateTo(target, com.stave.ui.theme.StaveMotion.calm()) { scrollY = value.coerceIn(0f, maxY) }
                }
            }
        }

        fun fling(vx: Float, vy: Float) {
            flingJobs[0] = scope.launch {
                var last = 0f
                AnimationState(0f, vx).animateDecay(decay) {
                    val next = (scrollX + (value - last)).coerceIn(0f, maxX); last = value
                    if (next == scrollX && value != 0f) cancelAnimation()
                    scrollX = next
                }
            }
            flingJobs[1] = scope.launch {
                var last = 0f
                AnimationState(0f, vy).animateDecay(decay) {
                    val next = (scrollY + (value - last)).coerceIn(0f, maxY); last = value
                    if (next == scrollY && value != 0f) cancelAnimation()
                    scrollY = next
                }
            }
        }

        val gestures = Gestures(
            getScroll = { scrollX to scrollY }, setScroll = { x, y -> scrollX = x; scrollY = y },
            getZoom = { zoom }, setZoom = { zoom = it.coerceIn(minZoom, maxZoom) },
            spaceFor = ::spaceFor, margin = margin, viewW = viewW, viewH = viewH,
            sceneW = { currentScene.width }, sceneH = { currentScene.height },
            fling = ::fling,
        )

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(scene, viewW, viewH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        flingJobs.forEach { it?.cancel() }
                        val e = edit
                        // Decide what the touch is: a tap, a hold, a scroll or a pinch.
                        val holdMs = if (e?.mode == InputMode.SELECT) 380L else 160L
                        var kind = "scroll"
                        if (e != null) {
                            kind = withTimeoutOrNull(holdMs) {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    if (ev.changes.count { it.pressed } >= 2) return@withTimeoutOrNull "pinch"
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull "tap"
                                    if (!ch.pressed) return@withTimeoutOrNull "tap"
                                    val d = ch.position - down.position
                                    // In page view a vertical swipe scrolls the pages; in continuous view it slides a note.
                                    if (d.getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull if (abs(d.y) > abs(d.x) * 1.2f) "vertical" else "scroll"
                                }
                                @Suppress("UNREACHABLE_CODE") "tap"
                            } ?: "hold"
                        }
                        val sx = toX(down.position.x)
                        val sy = toY(down.position.y)
                        val line = currentScene.lineAt(sx, sy)
                        val lx = line?.let { sx - it.x } ?: 0.0
                        val ly = line?.let { sy - it.y } ?: 0.0
                        // Which staff of the system the finger is on, and the step on that staff.
                        val band = line?.layout?.bandAt(ly)
                        val by = band?.y ?: 0.0
                        val bandStaff = band?.staff ?: e?.cursorStaff
                        val step = ScoreGeometry.stepAt(ly - by)
                        when {
                            e == null || kind == "scroll" || kind == "pinch" || line == null -> scrollZoom(gestures, down, kind == "pinch")
                            e.mode == InputMode.NOTE && kind == "tap" -> {
                                e.onPlace(bandStaff, ScoreGeometry.positionAt(line.layout, e.starts, lx), step)
                            }
                            e.mode == InputMode.NOTE && kind == "vertical" && paged -> scrollZoom(gestures, down, false)
                            e.mode == InputMode.NOTE -> {
                                // Hold (or a vertical slide): choose the spot under a magnifier, write on release.
                                fun update(p: Offset) {
                                    val px = toX(p.x) - line.x; val py = toY(p.y) - line.y - by
                                    val pos = ScoreGeometry.positionAt(line.layout, e.starts, px)
                                    val step = ScoreGeometry.stepAt(py)
                                    val old = placing
                                    placing = Placing(line, by, ScoreGeometry.cursorX(line.layout, e.starts, pos), step, pos, p)
                                    if (old == null || old.step != step || old.position != pos) e.onPlacing(bandStaff, pos, step)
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
                                if (!cancelled && p != null) e.onPlace(bandStaff, p.position, p.step)
                            }
                            kind == "tap" -> {
                                val now = down.uptimeMillis
                                val hit = ScoreGeometry.hitAt(line.layout, lx, ly)
                                val measure = line.layout.measures.firstOrNull { lx >= it.left && lx < it.right }?.index ?: -1
                                if (now - lastTap[0] < 320 && measure >= 0) {
                                    // A double tap selects the whole staff.
                                    e.onSelectStaff(bandStaff)
                                    lastTap[0] = 0
                                } else {
                                    lastTap[0] = now
                                    when {
                                        hit != null -> e.onSelect(hit.id, step)
                                        // An empty part of a bar selects the bar.
                                        measure >= 0 && ly - by > -3 && ly - by < 7 -> e.onSelectMeasure(bandStaff, measure)
                                        else -> e.onClear()
                                    }
                                }
                            }
                            kind == "vertical" -> {
                                val hit = ScoreGeometry.hitAt(line.layout, lx, ly)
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
                                } else scrollZoom(gestures, down, false)
                            }
                            else -> {
                                // Press-and-hold in Select mode: select there, then slide to extend.
                                val hit = ScoreGeometry.hitAt(line.layout, lx, ly)
                                if (hit != null) e.onSelect(hit.id, step)
                                var lastId = hit?.id
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    val cx = toX(ch.position.x); val cy = toY(ch.position.y)
                                    val l2 = currentScene.lineAt(cx, cy)
                                    val h = l2?.let { ScoreGeometry.hitAt(it.layout, cx - it.x, cy - it.y, slop = 1.5) }
                                    if (h != null && h.id != lastId) {
                                        if (lastId == null) e.onSelect(h.id, ScoreGeometry.stepAt(cy - l2.y)) else e.onExtend(h.id)
                                        lastId = lastId ?: h.id
                                    }
                                    ch.consume()
                                }
                            }
                        }
                    }
                }
                .semantics {
                    contentDescription = if (paged) "Score, ${scene.pages.size} page${if (scene.pages.size == 1) "" else "s"}" else "Score"
                    horizontalScrollAxisRange = ScrollAxisRange(value = { scrollX }, maxValue = { maxX })
                    if (paged) verticalScrollAxisRange = ScrollAxisRange(value = { scrollY }, maxValue = { maxY })
                    scrollBy { dx, dy -> scrollX = (scrollX + dx).coerceIn(0f, maxX); scrollY = (scrollY + dy).coerceIn(0f, maxY); true }
                },
        ) {
            drawRect(desk)
            val visTop = toY(0f); val visBottom = toY(size.height)
            // Pages: paper with a soft shadow, then their titles and page numbers.
            scene.pages.forEach { p ->
                if (p.y > visBottom || p.y + p.page.height < visTop) return@forEach
                val left = originX + (p.x * space).toFloat(); val top = originY + (p.y * space).toFloat()
                val w = (p.page.width * space).toFloat(); val h = (p.page.height * space).toFloat()
                drawRect(Color.Black.copy(alpha = 0.10f), Offset(left + 2, top + 3), Size(w, h))
                drawRect(paper, Offset(left, top), Size(w, h))
                with(pageNodes) { draw(p.page, left, top, space, PageLook(ink.toArgb(), paper.toArgb(), highlighted, accent.toArgb())) }
            }
            if (cursorLine != null) {
                val (line, cx0) = cursorLine
                // The cursor: a soft band where the next note goes, in the voice's colour.
                val cx = originX + ((line.x + cx0 + 0.6) * space).toFloat()
                val cby = editing.cursorStaff?.let { line.layout.band(it)?.y } ?: 0.0
                val top = originY + ((line.y + cby) * space).toFloat()
                val color = editing.voiceColor ?: accent
                drawRoundRect(color.copy(alpha = 0.22f), topLeft = Offset(cx - space * 1.0f, top - space * 1.6f), size = Size(space * 2.0f, space * 7.2f), cornerRadius = CornerRadius(space * 0.5f))
                drawRect(color, Offset(cx - space * 0.08f, top - space * 1.6f), Size(space * 0.16f, space * 0.7f))
            }
            // Continuous view: the line, drawn afresh each frame (only what is in view). Pages drew their own.
            if (!paged) scene.lines.forEach { line ->
                if (line.y + line.layout.bottom < visTop || line.y + line.layout.top > visBottom) return@forEach
                val ox = originX + (line.x * space).toFloat(); val oy = originY + (line.y * space).toFloat()
                drawIntoCanvas { c ->
                    painter.paint(c.nativeCanvas, line.layout, ox, oy, space, ink.toArgb(), highlighted, accent.toArgb(), visibleLeft = 0f, visibleRight = size.width, paper = paper.toArgb())
                }
            }
            playLine?.let { (line, x) ->
                val px = originX + ((line.x + x + 0.6) * space).toFloat()
                val top = originY + ((line.y + line.layout.top + 0.5) * space).toFloat()
                val bottom = originY + ((line.y + line.layout.bottom - 0.5) * space).toFloat()
                drawRect(accent.copy(alpha = 0.16f), Offset(px - space * 0.9f, top), Size(space * 1.8f, bottom - top))
                drawRect(accent, Offset(px - space * 0.1f, top), Size(space * 0.2f, bottom - top))
            }
            placing?.let { p ->
                val ox = originX + (p.line.x * space).toFloat(); val oy = originY + ((p.line.y + p.by) * space).toFloat()
                ghost(p, ox, oy, space, accent)
                loupe(p, painter, space, paper, ink, accent)
            }
        }

        // TalkBack: one node per note or rest in view. Kept apart so a scroll frame only moves them.
        // (When the content is smaller than the view the scroll is 0, so origin = base - scroll.)
        val baseX = originX + scrollX
        val baseY = originY + scrollY
        // Only with TalkBack (or another touch-exploration service) on: a page of an orchestral
        // score holds over a thousand notes, too many nodes to keep up to date while scrolling.
        if (rememberExploringByTouch()) AccessibleNotes(scene, { baseX - scrollX }, { baseY - scrollY }, space, viewW, viewH, editing, highlighted)
    }
}

/** Scrolling (with fling, both ways) and pinch zoom about the fingers, from [down] until they lift. */
private class Gestures(
    val getScroll: () -> Pair<Float, Float>,
    val setScroll: (Float, Float) -> Unit,
    val getZoom: () -> Float,
    val setZoom: (Float) -> Unit,
    val spaceFor: (Float) -> Float,
    val margin: Float,
    val viewW: Float,
    val viewH: Float,
    val sceneW: () -> Double,
    val sceneH: () -> Double,
    val fling: (Float, Float) -> Unit,
) {
    private fun clampX(x: Float, z: Float) = x.coerceIn(0f, (sceneW().toFloat() * spaceFor(z) + 2 * margin - viewW).coerceAtLeast(0f))
    private fun clampY(y: Float, z: Float) = y.coerceIn(0f, (sceneH().toFloat() * spaceFor(z) + 2 * margin - viewH).coerceAtLeast(0f))

    fun clampedX(x: Float, z: Float) = clampX(x, z)
    fun clampedY(y: Float, z: Float) = clampY(y, z)
}

private suspend fun AwaitPointerEventScope.scrollZoom(g: Gestures, down: PointerInputChange, startPinched: Boolean) = with(g) {
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var pinched = startPinched
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            var (sx, sy) = getScroll()
            if (pressed.size >= 2) {
                // Pinch: zoom about the fingers' centre, keeping that point under them.
                pinched = true
                val zoom = getZoom()
                val c = event.calculateCentroid()
                setZoom(zoom * event.calculateZoom())
                val nz = getZoom()
                val ratio = spaceFor(nz) / spaceFor(zoom)
                sx = (sx + c.x - margin) * ratio - c.x + margin
                sy = (sy + c.y - margin) * ratio - c.y + margin
                setScroll(clampedX(sx, nz), clampedY(sy, nz))
            } else if (!pinched) {
                val ch = pressed.first()
                val d = ch.positionChange()
                tracker.addPosition(ch.uptimeMillis, ch.position)
                setScroll(clampedX(sx - d.x, getZoom()), clampedY(sy - d.y, getZoom()))
            }
            event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
        }
        if (!pinched) {
            val v = tracker.calculateVelocity()
            fling(-v.x, -v.y)
        }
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
 * A magnifier above the finger: the line at twice the size around the chosen spot, with the
 * ghost note, so the finger never hides the line or space being chosen.
 */
private fun DrawScope.loupe(p: Placing, painter: SystemPainter, space: Float, paper: Color, ink: Color, accent: Color) {
    val w = 150.dp.toPx(); val h = 96.dp.toPx()
    val left = (p.finger.x - w / 2).coerceIn(4f, size.width - w - 4f)
    val top = (p.finger.y - h - 56.dp.toPx()).coerceAtLeast(4f)
    val big = space * 2f
    val focusX = (p.x + 0.6).toFloat()
    val focusY = ScoreGeometry.yOf(p.step).toFloat()
    val ox = left + w / 2 - focusX * big
    val oy = top + h / 2 - focusY * big
    clipRect(left, top, left + w, top + h) {
        drawRect(paper, Offset(left, top), Size(w, h))
        drawIntoCanvas { c -> painter.paint(c.nativeCanvas, p.line.layout, ox, oy - (p.by * big).toFloat(), big, ink.toArgb()) }
        ghost(p, ox, oy, big, accent)
    }
    drawRoundRect(accent, Offset(left, top), Size(w, h), CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx()))
}

private class NoteNode(val hit: HitTarget, val x: Double, val y: Double)

/**
 * One TalkBack node per note or rest in view, in reading order; while editing, selectable. Which
 * notes are in view is worked out apart from drawing, so a scroll frame rebuilds nothing unless a
 * note comes into or goes out of view; the nodes themselves are moved in the layout pass.
 */
@Composable
private fun AccessibleNotes(
    scene: ScoreScene,
    originX: () -> Float,
    originY: () -> Float,
    space: Float,
    viewW: Float,
    viewH: Float,
    editing: ScoreEditing?,
    highlighted: Set<ElementId>,
) {
    val density = LocalDensity.current
    val nodes by remember(scene, space, viewW, viewH) {
        derivedStateOf(NodesInView) {
            val left = (-originX() / space).toDouble(); val right = left + viewW / space
            val top = (-originY() / space).toDouble(); val bottom = top + viewH / space
            buildList {
                scene.lines.forEach { line ->
                    if (line.x + line.layout.width < left || line.x > right) return@forEach
                    if (line.y + line.layout.bottom < top || line.y + line.layout.top > bottom) return@forEach
                    line.layout.hits.forEach { h ->
                        if (line.x + h.box.right < left || line.x + h.box.left > right) return@forEach
                        if (line.y + h.box.bottom < top || line.y + h.box.top > bottom) return@forEach
                        add(NoteNode(h, line.x + h.box.left, line.y + h.box.top))
                    }
                }
            }
        }
    }
    nodes.forEach { n ->
        val h = n.hit
        key(h.id) {
            with(density) {
                Box(
                    Modifier
                        .offset { IntOffset((originX() + n.x * space).roundToInt(), (originY() + n.y * space).roundToInt()) }
                        .size(((h.box.right - h.box.left) * space).toFloat().toDp(), ((h.box.bottom - h.box.top) * space).toFloat().toDp())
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

/** The same notes in view, whatever the scroll: compared by which hit targets they are. */
private object NodesInView : SnapshotMutationPolicy<List<NoteNode>> {
    override fun equivalent(a: List<NoteNode>, b: List<NoteNode>) =
        a.size == b.size && a.indices.all { a[it].hit === b[it].hit }
}

/** Whether a screen reader that explores by touch (TalkBack) is on; follows it being switched. */
@Composable
private fun rememberExploringByTouch(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** How a page is coloured: when any of it changes, the page is recorded again. */
private data class PageLook(val ink: Int, val paper: Int, val highlighted: Set<ElementId>, val accent: Int)

/**
 * Page view's pages, each recorded once into a graphics layer, so a scroll frame only moves them:
 * re-issuing a full page of an orchestral score every frame was too slow. Zooming replays the
 * recording scaled, and records afresh once the scale has moved well away from it.
 */
private class PageNodes(private val painter: SystemPainter, private val graphics: GraphicsContext) {
    private class Entry(val page: Page, val look: PageLook, val space: Float, val layer: GraphicsLayer)

    private val entries = object : LinkedHashMap<Int, Entry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Entry>): Boolean {
            if (size <= 8) return false
            graphics.releaseGraphicsLayer(eldest.value.layer)
            return true
        }
    }

    fun DrawScope.draw(page: Page, left: Float, top: Float, space: Float, look: PageLook) {
        var e = entries[page.index]
        val ratio = e?.let { space / it.space } ?: 1f
        if (e == null || e.page !== page || e.look != look || ratio < 0.7f || ratio > 1.4f) {
            val layer = e?.layer ?: graphics.createGraphicsLayer()
            val size = IntSize((page.width * space).toInt() + 1, (page.height * space).toInt() + 1)
            layer.record(this, layoutDirection, size) {
                drawIntoCanvas { c -> painter.paintPage(c.nativeCanvas, page, 0f, 0f, space, look.ink, look.paper, look.highlighted, look.accent) }
            }
            e = Entry(page, look, space, layer)
            entries[page.index] = e
        }
        val s = space / e.space
        translate(left, top) { scale(s, s, pivot = Offset.Zero) { drawLayer(e.layer) } }
    }

    fun release() { entries.values.forEach { graphics.releaseGraphicsLayer(it.layer) }; entries.clear() }
}
