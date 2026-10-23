package com.stave.data.annotations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.stave.domain.annotations.InkMark
import com.stave.domain.annotations.InkTool
import com.stave.domain.annotations.Mark
import com.stave.domain.annotations.ShapeKind
import com.stave.domain.annotations.ShapeMark
import com.stave.domain.annotations.Stamp
import com.stave.domain.annotations.StampMark
import com.stave.domain.annotations.TextMark
import com.stave.domain.model.PageCrop
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws marks with plain android.graphics, so exactly the same drawing appears on screen, in the
 * stamp palette and in exported PDFs. Marks are stored as whole-page fractions; [crop] maps them
 * onto a cropped view of [w] x [h] pixels. Not thread-safe: one instance per drawing thread.
 */
class MarkPainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val dynamics = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
    private val serif = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    private val path = Path()

    fun paint(canvas: Canvas, marks: List<Mark>, w: Float, h: Float, crop: PageCrop = PageCrop()) {
        val keepX = 1f - crop.left - crop.right
        val keepY = 1f - crop.top - crop.bottom
        val scale = w / keepX // pixels per whole-page width
        val map = Mapper(crop.left, crop.top, w / keepX, h / keepY)
        marks.forEach { m ->
            when (m) {
                is InkMark -> ink(canvas, m, map, scale)
                is ShapeMark -> shape(canvas, m, map, scale)
                is TextMark -> label(canvas, m, map, scale)
                is StampMark -> stamp(canvas, m.stamp, map.x(m.x), map.y(m.y), m.size * scale, m.color)
            }
        }
    }

    private class Mapper(val l: Float, val t: Float, val sx: Float, val sy: Float) {
        fun x(v: Float) = (v - l) * sx
        fun y(v: Float) = (v - t) * sy
    }

    private fun ink(c: Canvas, m: InkMark, map: Mapper, scale: Float) {
        if (m.count == 0) return
        val highlighter = m.tool == InkTool.HIGHLIGHTER
        stroke.color = m.color
        stroke.alpha = if (highlighter) 90 else 255
        stroke.strokeCap = if (highlighter) Paint.Cap.SQUARE else Paint.Cap.ROUND
        val base = m.width * scale
        if (m.count == 1) {
            fill.color = m.color
            fill.alpha = stroke.alpha
            c.drawCircle(map.x(m.x(0)), map.y(m.y(0)), base / 2, fill)
            return
        }
        val pressured = !highlighter && (0 until m.count).any { m.pressure(it) < 0.98f }
        if (pressured) {
            // A stylus: each segment's width follows the pressure under it.
            for (i in 1 until m.count) {
                stroke.strokeWidth = base * (0.35f + 0.9f * (m.pressure(i - 1) + m.pressure(i)) / 2f)
                c.drawLine(map.x(m.x(i - 1)), map.y(m.y(i - 1)), map.x(m.x(i)), map.y(m.y(i)), stroke)
            }
            return
        }
        // Smoothed: curves through the midpoints between samples.
        stroke.strokeWidth = base
        path.reset()
        path.moveTo(map.x(m.x(0)), map.y(m.y(0)))
        for (i in 1 until m.count - 1) {
            val mx = (map.x(m.x(i)) + map.x(m.x(i + 1))) / 2
            val my = (map.y(m.y(i)) + map.y(m.y(i + 1))) / 2
            path.quadTo(map.x(m.x(i)), map.y(m.y(i)), mx, my)
        }
        path.lineTo(map.x(m.x(m.count - 1)), map.y(m.y(m.count - 1)))
        c.drawPath(path, stroke)
    }

    private fun shape(c: Canvas, m: ShapeMark, map: Mapper, scale: Float) {
        stroke.color = m.color
        stroke.alpha = 255
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = m.width * scale
        val x0 = map.x(m.x0); val y0 = map.y(m.y0); val x1 = map.x(m.x1); val y1 = map.y(m.y1)
        when (m.kind) {
            ShapeKind.LINE -> c.drawLine(x0, y0, x1, y1, stroke)
            ShapeKind.ARROW -> {
                c.drawLine(x0, y0, x1, y1, stroke)
                val a = atan2(y1 - y0, x1 - x0)
                val head = maxOf(stroke.strokeWidth * 4, hypot(x1 - x0, y1 - y0) * 0.12f)
                c.drawLine(x1, y1, x1 - head * cos(a - 0.45f), y1 - head * sin(a - 0.45f), stroke)
                c.drawLine(x1, y1, x1 - head * cos(a + 0.45f), y1 - head * sin(a + 0.45f), stroke)
            }
            ShapeKind.RECTANGLE -> c.drawRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), stroke)
            ShapeKind.ELLIPSE -> c.drawOval(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), stroke)
            ShapeKind.CRESCENDO, ShapeKind.DECRESCENDO -> {
                // A hairpin along the drag: closed at the start for crescendo, at the end for decrescendo.
                val len = hypot(x1 - x0, y1 - y0)
                if (len < 1f) return
                val open = min(len * 0.22f, stroke.strokeWidth * 14)
                val nx = -(y1 - y0) / len * open / 2
                val ny = (x1 - x0) / len * open / 2
                if (m.kind == ShapeKind.CRESCENDO) {
                    c.drawLine(x0, y0, x1 + nx, y1 + ny, stroke)
                    c.drawLine(x0, y0, x1 - nx, y1 - ny, stroke)
                } else {
                    c.drawLine(x0 + nx, y0 + ny, x1, y1, stroke)
                    c.drawLine(x0 - nx, y0 - ny, x1, y1, stroke)
                }
            }
        }
    }

    private fun label(c: Canvas, m: TextMark, map: Mapper, scale: Float) {
        text.color = m.color
        text.alpha = 255
        text.typeface = sans
        text.textSize = m.size * scale
        c.drawText(m.text, map.x(m.x), map.y(m.y), text)
    }

    /** One stamp centred on (cx, cy), [size] pixels tall. Also used for the palette previews. */
    fun stamp(c: Canvas, s: Stamp, cx: Float, cy: Float, size: Float, color: Int) {
        stroke.color = color
        stroke.alpha = 255
        stroke.strokeCap = Paint.Cap.ROUND
        fill.color = color
        fill.alpha = 255
        when (s) {
            Stamp.FINGER_1, Stamp.FINGER_2, Stamp.FINGER_3, Stamp.FINGER_4, Stamp.FINGER_5 -> centredText(c, s.label, cx, cy, size, sans, color)
            Stamp.PP, Stamp.P, Stamp.MP, Stamp.MF, Stamp.F, Stamp.FF -> centredText(c, s.label, cx, cy, size * 1.15f, dynamics, color)
            Stamp.BREATH -> centredText(c, "’", cx, cy, size * 1.8f, serif, color)
            Stamp.UP_BOW -> {
                stroke.strokeWidth = size * 0.09f
                path.reset()
                path.moveTo(cx - size * 0.3f, cy - size * 0.4f)
                path.lineTo(cx, cy + size * 0.4f)
                path.lineTo(cx + size * 0.3f, cy - size * 0.4f)
                c.drawPath(path, stroke)
            }
            Stamp.DOWN_BOW -> {
                stroke.strokeWidth = size * 0.07f
                c.drawLine(cx - size * 0.35f, cy - size * 0.3f, cx - size * 0.35f, cy + size * 0.38f, stroke)
                c.drawLine(cx + size * 0.35f, cy - size * 0.3f, cx + size * 0.35f, cy + size * 0.38f, stroke)
                c.drawRect(cx - size * 0.38f, cy - size * 0.38f, cx + size * 0.38f, cy - size * 0.2f, fill)
            }
            Stamp.ACCENT -> {
                stroke.strokeWidth = size * 0.08f
                path.reset()
                path.moveTo(cx - size * 0.42f, cy - size * 0.24f)
                path.lineTo(cx + size * 0.42f, cy)
                path.lineTo(cx - size * 0.42f, cy + size * 0.24f)
                c.drawPath(path, stroke)
            }
            Stamp.FERMATA -> {
                stroke.strokeWidth = size * 0.08f
                c.drawArc(RectF(cx - size * 0.48f, cy - size * 0.3f, cx + size * 0.48f, cy + size * 0.6f), 180f, 180f, false, stroke)
                c.drawCircle(cx, cy + size * 0.12f, size * 0.08f, fill)
            }
            Stamp.GLASSES -> {
                // "Watch out": a pair of spectacles.
                stroke.strokeWidth = size * 0.07f
                val r = size * 0.2f
                c.drawCircle(cx - size * 0.27f, cy + size * 0.05f, r, stroke)
                c.drawCircle(cx + size * 0.27f, cy + size * 0.05f, r, stroke)
                c.drawArc(RectF(cx - size * 0.09f, cy - size * 0.06f, cx + size * 0.09f, cy + size * 0.1f), 200f, 140f, false, stroke)
                c.drawLine(cx - size * 0.47f, cy, cx - size * 0.5f, cy - size * 0.22f, stroke)
                c.drawLine(cx + size * 0.47f, cy, cx + size * 0.5f, cy - size * 0.22f, stroke)
            }
        }
    }

    private fun centredText(c: Canvas, s: String, cx: Float, cy: Float, size: Float, face: Typeface, color: Int) {
        text.color = color
        text.alpha = 255
        text.typeface = face
        text.textSize = size
        val fm = text.fontMetrics
        c.drawText(s, cx - text.measureText(s) / 2, cy - (fm.ascent + fm.descent) / 2, text)
    }
}
