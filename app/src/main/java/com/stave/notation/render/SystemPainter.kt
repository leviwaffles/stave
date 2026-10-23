package com.stave.notation.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.notation.engrave.GlyphItem
import com.stave.notation.engrave.LineItem
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.engrave.TextFace
import com.stave.notation.engrave.TextItem
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.ElementId
import kotlin.math.roundToInt

/**
 * Paints an engraved system onto an Android canvas: used by the on-screen score (through
 * Compose's native canvas) and for library thumbnails. Glyph outlines come from Bravura and are
 * cached per glyph and size, so a scroll redraws paths rather than re-shaping text.
 */
class SystemPainter(context: Context) {
    private val music: Typeface = ResourcesCompat.getFont(context, R.font.bravura) ?: Typeface.DEFAULT
    private val text: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_regular) ?: Typeface.MONOSPACE
    private val textBold: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_semibold) ?: Typeface.MONOSPACE
    private val textItalic: Typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_italic) ?: Typeface.MONOSPACE

    private val shaper = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = music }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG)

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
    ) {
        val em = space * 4
        // Culling margin: the widest things (clefs, text) reach a few spaces from their x.
        val left = (visibleLeft - originX) / space - 12
        val right = (visibleRight - originX) / space + 4
        for (item in layout.items) {
            val color = if (item.owner != null && item.owner in highlighted) highlight else ink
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
}
