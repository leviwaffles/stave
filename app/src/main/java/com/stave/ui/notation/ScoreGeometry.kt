package com.stave.ui.notation

import com.stave.notation.engrave.HitTarget
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.model.Fraction
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Between the drawing and the music: where the cursor goes for a position on the timeline, and
 * which position, staff step or element a touch at (x, y) staff spaces means. [starts] is the
 * start of every bar plus the end of the score ([com.stave.notation.model.Timeline.starts]).
 */
object ScoreGeometry {
    /** The x (in spaces) of the cursor at [at]: on the note there, or proportionally between notes. */
    fun cursorX(layout: SystemLayout, starts: List<Fraction>, at: Fraction): Double {
        val spans = layout.measures
        if (spans.isEmpty()) return 0.0
        // Spans are this line's bars, numbered from the start of the score.
        val m = starts.indexOfLast { it <= at }.coerceAtLeast(0)
        val span = spans.firstOrNull { it.index == m } ?: return if (m < spans.first().index) spans.first().contentLeft else spans.last().contentRight
        if (m + 1 >= starts.size) return span.contentRight
        val pos = at - starts[m]
        val cols = layout.columns.filter { it.measure == m }.sortedBy { it.position }
        cols.firstOrNull { it.position == pos }?.let { return it.x }
        val before = cols.lastOrNull { it.position < pos }
        val after = cols.firstOrNull { it.position > pos }
        val x0 = before?.x ?: span.contentLeft + 1.2
        val p0 = before?.position ?: Fraction.ZERO
        val x1 = after?.x ?: (span.contentRight - 0.5)
        val p1 = after?.position ?: (starts[m + 1] - starts[m])
        val t = if (p1 == p0) 0.0 else (pos - p0).toDouble() / (p1 - p0).toDouble()
        return x0 + (x1 - x0) * t
    }

    /** The rhythmic position a touch at [x] means: the nearest note or rest in that bar (the score's end past the last bar). */
    fun positionAt(layout: SystemLayout, starts: List<Fraction>, x: Double): Fraction {
        val spans = layout.measures
        if (spans.isEmpty()) return Fraction.ZERO
        if (x > spans.last().right) return starts[minOf(spans.last().index + 1, starts.size - 1)]
        val m = (spans.firstOrNull { x < it.right } ?: spans.last()).index
        val cols = layout.columns.filter { it.measure == m }
        val nearest = cols.minByOrNull { abs(it.x + 0.6 - x) } ?: return starts[m]
        return starts[m] + nearest.position
    }

    /** The column x a touch at [x] snaps to (for the ghost note). */
    fun snapX(layout: SystemLayout, starts: List<Fraction>, x: Double): Double = cursorX(layout, starts, positionAt(layout, starts, x))

    /** Staff step at [y]: 0 is the bottom line, 8 the top line; limited to four ledger lines each way. */
    fun stepAt(y: Double): Int = (8 - 2 * y).roundToInt().coerceIn(-8, 16)

    /** The y of staff step [step]. */
    fun yOf(step: Int): Double = 4.0 - step * 0.5

    /** The smallest note or rest whose box (grown a little for fingers) holds the point. */
    fun hitAt(layout: SystemLayout, x: Double, y: Double, slop: Double = 0.6): HitTarget? =
        layout.hits.filter { it.box.expand(slop).contains(x, y) }.minByOrNull { it.box.width * it.box.height }

    private fun Fraction.toDouble() = num.toDouble() / den
}
