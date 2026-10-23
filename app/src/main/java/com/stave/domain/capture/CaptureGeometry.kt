package com.stave.domain.capture

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A selection on the captured frame, as fractions (0..1) of its width and height. */
data class Selection(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    companion object {
        val Full = Selection(0f, 0f, 1f, 1f)

        /** The rectangle spanned by two drag points, in any order, clamped to the frame. */
        fun between(x0: Float, y0: Float, x1: Float, y1: Float) = Selection(
            min(x0, x1).coerceIn(0f, 1f), min(y0, y1).coerceIn(0f, 1f),
            max(x0, x1).coerceIn(0f, 1f), max(y0, y1).coerceIn(0f, 1f),
        )
    }
}

enum class SelectionHandle { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, LEFT, TOP, RIGHT, BOTTOM, MOVE }

object CaptureGeometry {
    /** Smallest selection side, as a fraction of the frame. */
    const val MIN_SIZE = 0.05f

    /**
     * Which handle a touch at (x, y) grabs, or null to start a new rectangle. [reachX] and
     * [reachY] are the touch tolerance as fractions of the frame.
     */
    fun handleAt(s: Selection, x: Float, y: Float, reachX: Float, reachY: Float): SelectionHandle? {
        fun nearX(v: Float) = abs(x - v) <= reachX
        fun nearY(v: Float) = abs(y - v) <= reachY
        val inX = x in s.left..s.right
        val inY = y in s.top..s.bottom
        return when {
            nearX(s.left) && nearY(s.top) -> SelectionHandle.TOP_LEFT
            nearX(s.right) && nearY(s.top) -> SelectionHandle.TOP_RIGHT
            nearX(s.left) && nearY(s.bottom) -> SelectionHandle.BOTTOM_LEFT
            nearX(s.right) && nearY(s.bottom) -> SelectionHandle.BOTTOM_RIGHT
            nearX(s.left) && inY -> SelectionHandle.LEFT
            nearX(s.right) && inY -> SelectionHandle.RIGHT
            nearY(s.top) && inX -> SelectionHandle.TOP
            nearY(s.bottom) && inX -> SelectionHandle.BOTTOM
            inX && inY -> SelectionHandle.MOVE
            else -> null
        }
    }

    /** Moves [handle] by (dx, dy), keeping the selection inside the frame and at least [MIN_SIZE]. */
    fun drag(s: Selection, handle: SelectionHandle, dx: Float, dy: Float): Selection {
        fun l(v: Float) = v.coerceIn(0f, s.right - MIN_SIZE)
        fun r(v: Float) = v.coerceIn(s.left + MIN_SIZE, 1f)
        fun t(v: Float) = v.coerceIn(0f, s.bottom - MIN_SIZE)
        fun b(v: Float) = v.coerceIn(s.top + MIN_SIZE, 1f)
        return when (handle) {
            SelectionHandle.TOP_LEFT -> s.copy(left = l(s.left + dx), top = t(s.top + dy))
            SelectionHandle.TOP_RIGHT -> s.copy(right = r(s.right + dx), top = t(s.top + dy))
            SelectionHandle.BOTTOM_LEFT -> s.copy(left = l(s.left + dx), bottom = b(s.bottom + dy))
            SelectionHandle.BOTTOM_RIGHT -> s.copy(right = r(s.right + dx), bottom = b(s.bottom + dy))
            SelectionHandle.LEFT -> s.copy(left = l(s.left + dx))
            SelectionHandle.RIGHT -> s.copy(right = r(s.right + dx))
            SelectionHandle.TOP -> s.copy(top = t(s.top + dy))
            SelectionHandle.BOTTOM -> s.copy(bottom = b(s.bottom + dy))
            SelectionHandle.MOVE -> {
                val mx = dx.coerceIn(-s.left, 1f - s.right)
                val my = dy.coerceIn(-s.top, 1f - s.bottom)
                Selection(s.left + mx, s.top + my, s.right + mx, s.bottom + my)
            }
        }
    }

    /** Pixel rectangle (x, y, w, h) of [s] in a [width] x [height] frame, never empty. */
    fun pixels(s: Selection, width: Int, height: Int): IntArray {
        val x = (s.left * width).toInt().coerceIn(0, width - 1)
        val y = (s.top * height).toInt().coerceIn(0, height - 1)
        val w = (s.width * width).toInt().coerceIn(1, width - x)
        val h = (s.height * height).toInt().coerceIn(1, height - y)
        return intArrayOf(x, y, w, h)
    }

    /** Where the bubble settles: the nearer side edge, inside the screen vertically. */
    fun snap(x: Int, y: Int, bubble: Int, screenW: Int, screenH: Int, margin: Int): Pair<Int, Int> {
        val targetX = if (x + bubble / 2 < screenW / 2) margin else screenW - bubble - margin
        return targetX to y.coerceIn(margin, max(margin, screenH - bubble - margin))
    }

    /**
     * True when a frame is (nearly) one flat color: what apps that block screen capture
     * (FLAG_SECURE) hand over instead of their content. Samples a grid of [pixels].
     */
    fun looksBlank(pixels: IntArray, width: Int, height: Int): Boolean {
        if (pixels.isEmpty()) return true
        val first = pixels[(height / 2) * width + width / 2]
        var differing = 0
        var samples = 0
        val step = max(1, min(width, height) / 40)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val p = pixels[y * width + x]
                samples++
                if (channelDiff(p, first) > 24) differing++
                x += step
            }
            y += step
        }
        return differing < samples / 200 + 1
    }

    private fun channelDiff(a: Int, b: Int): Int =
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) + abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))
}
