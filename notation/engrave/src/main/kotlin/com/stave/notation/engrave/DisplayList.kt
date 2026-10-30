package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.ElementId

/*
 * The engraver's output: what to draw and where, in staff spaces (the distance between two
 * staff lines). x runs right and y runs DOWN from the top line of the staff, as on screen.
 * The renderer scales by its pixels-per-space and draws; it makes no layout decisions.
 */

/** An axis-aligned box in staff spaces. */
data class Box(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    fun contains(x: Double, y: Double) = x in left..right && y in top..bottom
    fun union(o: Box) = Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
    fun expand(d: Double) = Box(left - d, top - d, right + d, bottom + d)
    fun offset(dx: Double, dy: Double) = Box(left + dx, top + dy, right + dx, bottom + dy)
}

/** Which text face to use: music text (Bravura) or the app's text font. */
enum class TextFace { MUSIC, PLAIN, PLAIN_BOLD, PLAIN_ITALIC }

sealed interface Drawable {
    /** The element this piece belongs to, for selection highlighting (null for staff lines etc.). */
    val owner: ElementId?
}

/** A SMuFL glyph with its origin at (x, y). Size 1.0 is the normal staff size (1 em = 4 spaces). */
data class GlyphItem(val glyph: Glyph, val x: Double, val y: Double, val size: Double = 1.0, override val owner: ElementId? = null) : Drawable {
    /** Where the glyph's ink is, from Bravura's bounding box (SMuFL y-up flipped to y-down). */
    val bounds: Box get() = Box(x + glyph.sw.x * size, y - glyph.ne.y * size, x + glyph.ne.x * size, y - glyph.sw.y * size)
}

/** A filled polygon (beams), points in order. */
data class PolygonItem(val points: List<Pair<Double, Double>>, override val owner: ElementId? = null) : Drawable

/**
 * A tie or slur: a filled crescent from (x1, y1) to (x2, y2) bulging by [height] (negative = up),
 * [thickness] at its middle and thin at the ends.
 */
data class CurveItem(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val height: Double, val thickness: Double, override val owner: ElementId? = null) : Drawable

/** A straight line [thickness] spaces wide, with butt ends. */
data class LineItem(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val thickness: Double, override val owner: ElementId? = null) : Drawable

/** Words: tempo text, titles. [y] is the baseline; [size] is the em size in spaces. */
data class TextItem(val text: String, val x: Double, val y: Double, val size: Double, val face: TextFace, override val owner: ElementId? = null) : Drawable

/** Something the user can tap, with a plain-language description for TalkBack. */
data class HitTarget(val id: ElementId, val box: Box, val description: String, val measure: Int)

/**
 * One measure's horizontal extent, for scrolling to it and announcing "Measure 4".
 * [contentLeft]..[contentRight] is where its notes go (after any clef/key/time change).
 */
data class MeasureSpan(val index: Int, val left: Double, val right: Double, val contentLeft: Double = left, val contentRight: Double = right)

/** Where a rhythmic position in a bar is drawn: used to place the input cursor and to map taps to positions. */
data class ColumnX(val measure: Int, val position: com.stave.notation.model.Fraction, val x: Double)

/** A laid-out system: everything to draw, what can be tapped, and the measures it holds. */
data class SystemLayout(
    val items: List<Drawable>,
    val hits: List<HitTarget>,
    val measures: List<MeasureSpan>,
    val width: Double,
    /** Every drawn rhythmic position, in order. */
    val columns: List<ColumnX> = emptyList(),
    /** Ink extents above and below the staff (top is negative when things stick out above). */
    val top: Double,
    val bottom: Double,
    /** The staves in this system, top to bottom, with where each sits (empty: one staff at y = 0). */
    val staves: List<StaffBand> = emptyList(),
    /** Notes drawn in a warning colour (out of the instrument's range), and patches drawn in paper colour. */
    val tints: Map<ElementId, Tint> = emptyMap(),
    /** Each staff's own ink extents (top, bottom, ...), before any sharing: for lining up continuous view's segments. */
    val bandExtents: List<Double> = emptyList(),
) {
    /** The band for [staff], or the only staff. */
    fun band(staff: ElementId): StaffBand? = staves.firstOrNull { it.staff == staff }

    /** The staff band nearest y (in this system's spaces). */
    fun bandAt(y: Double): StaffBand? = staves.filter { !it.tab }.minByOrNull { b -> if (y in b.y - 2.5..b.y + b.height + 2.5) 0.0 else minOf(kotlin.math.abs(y - b.y), kotlin.math.abs(y - b.y - b.height)) }
}

/** A staff within a system: its top line at [y]; tablature staves are [height] tall with wider-spaced lines. */
data class StaffBand(val staff: ElementId, val part: ElementId, val y: Double, val tab: Boolean = false, val height: Double = 4.0)

/** Colours the painter applies by owner: range warnings, and white patches behind tab numbers. */
enum class Tint { CAUTION, OUT_OF_RANGE, PAPER }

/** Owner id for patches painted in the paper colour. */
val PAPER_ID = ElementId(Long.MIN_VALUE + 7)


/** The same drawing moved [dy] spaces down. */
fun Drawable.shiftedY(dy: Double): Drawable = if (dy == 0.0) this else when (this) {
    is GlyphItem -> copy(y = y + dy)
    is LineItem -> copy(y1 = y1 + dy, y2 = y2 + dy)
    is PolygonItem -> copy(points = points.map { (x, y) -> x to (y + dy) })
    is CurveItem -> copy(y1 = y1 + dy, y2 = y2 + dy)
    is TextItem -> copy(y = y + dy)
}

/** The same drawing moved [dx] spaces to the right. */
fun Drawable.shifted(dx: Double): Drawable = when (this) {
    is GlyphItem -> copy(x = x + dx)
    is LineItem -> copy(x1 = x1 + dx, x2 = x2 + dx)
    is PolygonItem -> copy(points = points.map { (x, y) -> (x + dx) to y })
    is CurveItem -> copy(x1 = x1 + dx, x2 = x2 + dx)
    is TextItem -> copy(x = x + dx)
}
