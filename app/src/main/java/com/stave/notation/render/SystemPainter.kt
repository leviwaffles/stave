package com.stave.notation.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.notation.engrave.CurveItem
import com.stave.notation.engrave.Drawable
import com.stave.notation.engrave.Page
import com.stave.notation.engrave.GlyphItem
import com.stave.notation.engrave.LineItem
import com.stave.notation.engrave.PolygonItem
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.engrave.TextFace
import com.stave.notation.engrave.TextItem
import com.stave.notation.engrave.Tint
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.ElementId
import kotlin.math.roundToInt

/**
 * Paints an engraved system onto an Android canvas: used by the on-screen score (through
 * Compose's native canvas) and for library thumbnails. Glyph outlines come from Bravura and are
 * cached per glyph and size, so a scroll redraws paths rather than re-shaping text.
 */
class SystemPainter(context: Context) {
    private companion object {
        const val CAUTION = 0xFFD9822B.toInt()
        const val OUT_OF_RANGE = 0xFFD0342C.toInt()
    }

    private val music: Typeface = ResourcesCompat.getFont(context, R.font.bravura) ?: Typeface.DEFAULT
    private val text: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_regular) ?: Typeface.MONOSPACE
    private val textBold: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_semibold) ?: Typeface.MONOSPACE
    private val textItalic: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_italic) ?: Typeface.MONOSPACE

    private val shaper = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = music }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()

    /** Glyph outlines keyed by codepoint and size (in tenths of a pixel). */
    private val paths = object : LruCache<Long, Path>(600) {}

    private fun path(glyph: Glyph, emPx: Float): Path {
        val key = glyph.codepoint.toLong() shl 32 or (emPx * 10).roundToInt().toLong()
        paths.get(key)?.let { return it }
        shaper.textSize = emPx
        val p = Path()
        val s = glyph.text
        shaper.getTextPath(s, 0, s.length, 0f, 0f, p)
        paths.put(key, p)
        return p
    }

    /**
     * Draws [layout] with its staff top-left at ([originX], [originY]) pixels and [space] pixels
     * per staff space. Only items whose x falls in [visibleLeft]..[visibleRight] (pixels) are drawn.
     * Items owned by an id in [highlighted] use [highlight] instead of [ink].
     */
    fun paint(
        canvas: Canvas,
        layout: SystemLayout,
        originX: Float,
        originY: Float,
        space: Float,
        ink: Int,
        highlighted: Set<ElementId> = emptySet(),
        highlight: Int = ink,
        visibleLeft: Float = Float.NEGATIVE_INFINITY,
        visibleRight: Float = Float.POSITIVE_INFINITY,
        paper: Int = android.graphics.Color.WHITE,
    ) = paintItems(canvas, layout.items, originX, originY, space, ink, highlighted, highlight, visibleLeft, visibleRight, layout.tints, paper)

    /**
     * One page: white paper, its systems and its text (title, page number), with the page's
     * top-left corner at ([originX], [originY]) pixels.
     */
    fun paintPage(canvas: Canvas, page: Page, originX: Float, originY: Float, space: Float, ink: Int, paper: Int, highlighted: Set<ElementId> = emptySet(), highlight: Int = ink, printed: Boolean = false) {
        fill.color = paper
        canvas.drawRect(originX, originY, originX + (page.width * space).toFloat(), originY + (page.height * space).toFloat(), fill)
        paintItems(canvas, page.items, originX, originY, space, ink)
        page.systems.forEach { s ->
            // Printed: no range colours, but the paper patches behind tab numbers stay.
            val tints = if (printed) s.layout.tints.filterValues { it == Tint.PAPER } else s.layout.tints
            paintItems(canvas, s.layout.items, originX + (s.x * space).toFloat(), originY + (s.y * space).toFloat(), space, ink, highlighted, highlight, tints = tints, paper = paper)
        }
    }

    fun paintItems(
        canvas: Canvas,
        drawables: List<Drawable>,
        originX: Float,
        originY: Float,
        space: Float,
        ink: Int,
        highlighted: Set<ElementId> = emptySet(),
        highlight: Int = ink,
        visibleLeft: Float = Float.NEGATIVE_INFINITY,
        visibleRight: Float = Float.POSITIVE_INFINITY,
        tints: Map<ElementId, Tint> = emptyMap(),
        paper: Int = android.graphics.Color.WHITE,
    ) {
        val em = space * 4
        // Culling margin: the widest things (clefs, text) reach a few spaces from their x.
        val left = (visibleLeft - originX) / space - 12
        val right = (visibleRight - originX) / space + 4
        for (item in drawables) {
            val owner = item.owner
            // Selection wins; then range warnings (orange: hard for most players, red: out of range).
            val color = when {
                owner == null -> ink
                owner in highlighted -> highlight
                else -> when (tints[owner]) {
                    Tint.CAUTION -> CAUTION
                    Tint.OUT_OF_RANGE -> OUT_OF_RANGE
                    Tint.PAPER -> paper
                    null -> ink
                }
            }
            when (item) {
                is GlyphItem -> {
                    if (item.x < left || item.x > right) continue
                    fill.color = color
                    canvas.save()
                    canvas.translate(originX + (item.x * space).toFloat(), originY + (item.y * space).toFloat())
                    canvas.drawPath(path(item.glyph, (em * item.size).toFloat()), fill)
                    canvas.restore()
                }
                is LineItem -> {
                    if (maxOf(item.x1, item.x2) < left || minOf(item.x1, item.x2) > right) continue
                    stroke.color = color
                    stroke.strokeWidth = (item.thickness * space).toFloat().coerceAtLeast(1f)
                    canvas.drawLine(
                        originX + (item.x1 * space).toFloat(), originY + (item.y1 * space).toFloat(),
                        originX + (item.x2 * space).toFloat(), originY + (item.y2 * space).toFloat(), stroke,
                    )
                }
                is PolygonItem -> {
                    if (item.points.maxOf { it.first } < left || item.points.minOf { it.first } > right) continue
                    fill.color = color
                    shape.rewind()
                    item.points.forEachIndexed { i, (x, y) ->
                        val px = originX + (x * space).toFloat(); val py = originY + (y * space).toFloat()
                        if (i == 0) shape.moveTo(px, py) else shape.lineTo(px, py)
                    }
                    shape.close()
                    canvas.drawPath(shape, fill)
                }
                is CurveItem -> {
                    if (maxOf(item.x1, item.x2) < left || minOf(item.x1, item.x2) > right) continue
                    fill.color = color
                    drawCurve(item, originX, originY, space)
                    canvas.drawPath(shape, fill)
                }
                is TextItem -> {
                    if (item.x > right || item.x + item.text.length * item.size < left) continue
                    words.color = color
                    words.textSize = (item.size * space).toFloat()
                    words.typeface = when (item.face) {
                        TextFace.MUSIC -> music
                        TextFace.PLAIN -> text
                        TextFace.PLAIN_BOLD -> textBold
                        TextFace.PLAIN_ITALIC -> textItalic
                    }
                    canvas.drawText(item.text, originX + (item.x * space).toFloat(), originY + (item.y * space).toFloat(), words)
                }
            }
        }
    }

    /**
     * A tie or slur as a filled crescent: an outer cubic from end to end with its controls a third
     * of the way in, raised by the curve's height, and an inner one back, raised a little less, so
     * the ink is [CurveItem.thickness] thick in the middle and tapers to a point at each end.
     */
    private fun drawCurve(c: CurveItem, ox: Float, oy: Float, space: Float) {
        fun px(x: Double) = ox + (x * space).toFloat()
        fun py(y: Double) = oy + (y * space).toFloat()
        val dx = c.x2 - c.x1; val dy = c.y2 - c.y1
        val inner = c.height - Math.signum(c.height) * c.thickness * 4 / 3
        shape.rewind()
        shape.moveTo(px(c.x1), py(c.y1))
        shape.cubicTo(px(c.x1 + dx / 3), py(c.y1 + dy / 3 + c.height), px(c.x1 + 2 * dx / 3), py(c.y1 + 2 * dy / 3 + c.height), px(c.x2), py(c.y2))
        shape.cubicTo(px(c.x1 + 2 * dx / 3), py(c.y1 + 2 * dy / 3 + inner), px(c.x1 + dx / 3), py(c.y1 + dy / 3 + inner), px(c.x1), py(c.y1))
        shape.close()
    }
}
