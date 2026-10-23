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

/** A straight line [thickness] spaces wide, with butt ends. */
data class LineItem(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val thickness: Double, override val owner: ElementId? = null) : Drawable

/** Words: tempo text, titles. [y] is the baseline; [size] is the em size in spaces. */
data class TextItem(val text: String, val x: Double, val y: Double, val size: Double, val face: TextFace, override val owner: ElementId? = null) : Drawable

/** Something the user can tap, with a plain-language description for TalkBack. */
data class HitTarget(val id: ElementId, val box: Box, val description: String, val measure: Int)

/** One measure's horizontal extent, for scrolling to it and announcing "Measure 4". */
data class MeasureSpan(val index: Int, val left: Double, val right: Double)

/** A laid-out system: everything to draw, what can be tapped, and the measures it holds. */
data class SystemLayout(
    val items: List<Drawable>,
    val hits: List<HitTarget>,
    val measures: List<MeasureSpan>,
    val width: Double,
    /** Ink extents above and below the staff (top is negative when things stick out above). */
    val top: Double,
    val bottom: Double,
)
