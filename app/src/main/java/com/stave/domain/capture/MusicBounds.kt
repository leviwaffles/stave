package com.stave.domain.capture

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds where the sheet music is in a screenshot or photo, so it can be cropped automatically.
 *
 * Staves are the anchor: five evenly spaced horizontal lines are distinctive and hard to mistake
 * for app chrome or a table top. The image is cut into vertical strips and lines are found in
 * each strip separately, which tolerates a photo taken slightly askew. From the staves the box
 * grows outward to take in the title, lyrics and markings, and stops at anything that isn't
 * paper (a toolbar, the edge of the sheet) or after a long empty stretch.
 *
 * Works on luminance (0..255), row by row, [width] x [height]. Callers scale to [WORK_WIDTH] first.
 */
object MusicBounds {
    private const val STRIPS = 16

    /** Width to scale images to before [detect]: staff lines stay a few pixels apart even when the page fills only part of a photo. */
    const val WORK_WIDTH = 1000

    /** The music's box as fractions of the image, or null if no staves were found. */
    fun detect(lum: IntArray, width: Int, height: Int): Selection? {
        if (width < 40 || height < 40 || lum.size < width * height) return null
        val ink = inkMask(lum, width, height)

        // 1. Staves in each strip.
        val stripW = width / STRIPS
        val staves = ArrayList<Staff>()
        for (k in 0 until STRIPS) {
            val x0 = k * stripW
            val x1 = if (k == STRIPS - 1) width else x0 + stripW
            staves += stavesInStrip(ink, width, height, x0, x1)
        }
        if (staves.isEmpty()) return null
        // A real staff runs across the page, so it turns up in several strips at the same height.
        // Matches in only one or two strips are notes, text or chrome that happened to line up.
        val use = staves.filter { s -> staves.count { o -> overlaps(o, s) }.let { it >= 4 } }
        if (use.isEmpty()) return null

        val spacing = use.map { it.spacing }.sorted()[use.size / 2]
        var left = use.minOf { it.x0 }
        var right = use.maxOf { it.x1 }
        var top = use.minOf { it.top }
        var bottom = use.maxOf { it.bottom }

        // 2. Exact staff ends: follow the lines out of the outermost strips.
        val lineRows = use.flatMap { it.lines }.distinct()
        left = min(left, lineRows.minOf { y -> followLine(ink, width, height, y, left, -1) })
        right = max(right, lineRows.maxOf { y -> followLine(ink, width, height, y, right - 1, +1) + 1 })

        // 3. Grow to take in what goes with the music.
        val paper = paperTone(lum, width, use)
        val sp = spacing.toInt().coerceAtLeast(2)
        top = grow(top, -1, maxGap = 7 * sp, limit = 0) { y -> rowInfo(lum, ink, width, y, left, right, paper) }
        bottom = grow(bottom, +1, maxGap = 5 * sp, limit = height - 1) { y -> rowInfo(lum, ink, width, y, left, right, paper) }
        left = grow(left, -1, maxGap = 3 * sp, limit = 0) { x -> columnInfo(lum, ink, width, x, top, bottom, paper) }
        right = grow(right, +1, maxGap = 3 * sp, limit = width - 1) { x -> columnInfo(lum, ink, width, x, top, bottom, paper) }

        // 4. A little breathing room for low notes and markings at the edges.
        val m = sp * 3 / 2
        val l = (left - m).coerceAtLeast(0)
        val t = (top - m).coerceAtLeast(0)
        val r = (right + m).coerceAtMost(width)
        val b = (bottom + m).coerceAtMost(height)
        if (r - l < width * CaptureGeometry.MIN_SIZE || b - t < height * CaptureGeometry.MIN_SIZE) return null
        return Selection(l / width.toFloat(), t / height.toFloat(), r / width.toFloat(), b / height.toFloat())
    }

    private class Staff(val x0: Int, val x1: Int, val lines: List<Int>) {
        val top get() = lines.first()
        val bottom get() = lines.last()
        val spacing get() = (bottom - top) / (lines.size - 1f)
    }

    private fun overlaps(a: Staff, b: Staff) = a.top <= b.bottom + a.spacing && b.top <= a.bottom + b.spacing

    /**
     * Ink: noticeably darker than its surroundings. Comparing with a local mean (from an
     * integral image) copes with uneven light in photos.
     */
    private fun inkMask(lum: IntArray, w: Int, h: Int): BooleanArray {
        val integral = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) {
                row += lum[y * w + x]
                integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + row
            }
        }
        val r = max(4, w / 24)
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - r); val y1 = min(h, y + r + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - r); val x1 = min(w, x + r + 1)
                val sum = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1] - integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0]
                val mean = sum / ((y1 - y0) * (x1 - x0))
                val v = lum[y * w + x]
                out[y * w + x] = v < mean - 18 && v < 200
            }
        }
        return out
    }

    /** Rows in a strip that are mostly ink (staff lines), grouped into evenly spaced fives. */
    private fun stavesInStrip(ink: BooleanArray, w: Int, h: Int, x0: Int, x1: Int): List<Staff> {
        val span = x1 - x0
        // A row counts as a line if, with the two rows below (a photo taken askew), it's mostly ink.
        val isLine = BooleanArray(h) { y ->
            var n = 0
            for (x in x0 until x1) if (ink[y * w + x] || (y + 1 < h && ink[(y + 1) * w + x]) || (y + 2 < h && ink[(y + 2) * w + x])) n++
            n >= span * 0.88
        }
        val lines = ArrayList<Int>()
        var y = 0
        while (y < h) {
            if (!isLine[y]) { y++; continue }
            val start = y
            while (y < h && isLine[y]) y++
            // Thick bands (beams, black bars, photo edges) aren't staff lines.
            if (y - start <= max(3, h / 150)) lines += (start + y - 1) / 2
        }
        val found = ArrayList<Staff>()
        var i = 0
        while (i + 4 < lines.size) {
            val five = lines.subList(i, i + 5)
            val gaps = (0 until 4).map { five[it + 1] - five[it] }
            val ok = gaps.min() >= 3 && gaps.max() <= h / 14 && gaps.max() <= gaps.min() * 1.4f + 1 &&
                // Between staff lines the paper shows through; between lines of text it doesn't.
                (0 until 4).all { k -> (five[k] + 2 until five[k + 1] - 1).any { r -> inkShare(ink, w, x0, x1, r) < 0.35f } }
            if (ok) {
                found += Staff(x0, x1, five.toList())
                i += 5
            } else {
                i++
            }
        }
        return found
    }

    private fun inkShare(ink: BooleanArray, w: Int, x0: Int, x1: Int, y: Int): Float {
        var n = 0
        for (x in x0 until x1) if (ink[y * w + x]) n++
        return n / (x1 - x0).toFloat()
    }

    /** Follows a staff line from (x, y) in [dir] while it continues (allowing small gaps and drift). */
    private fun followLine(ink: BooleanArray, w: Int, h: Int, y0: Int, x0: Int, dir: Int): Int {
        var x = x0
        var y = y0
        var gap = 0
        var last = x0
        while (x in 0 until w && gap <= 3) {
            val hit = (-1..1).firstOrNull { d -> val yy = y + d; yy in 0 until h && ink[yy * w + x] }
            if (hit != null) { y += hit; last = x; gap = 0 } else gap++
            x += dir
        }
        return last
    }

    /** The paper's brightness, sampled between the staves' lines. */
    private fun paperTone(lum: IntArray, w: Int, staves: List<Staff>): Int {
        val samples = ArrayList<Int>()
        staves.forEach { s ->
            s.lines.zipWithNext { a, b -> (a + b) / 2 }.forEach { y ->
                var x = s.x0
                while (x < s.x1) { samples += lum[y * w + x]; x += 3 }
            }
        }
        return samples.sorted().let { it[it.size * 3 / 4] }
    }

    private enum class Line { INK, EMPTY, NOT_PAPER }

    private fun classify(values: IntArray, inks: Int, paper: Int): Line {
        val sorted = values.sorted()
        val median = sorted[sorted.size / 2]
        // A toolbar, a dark edge or the table: its usual tone isn't the paper's.
        if (abs(median - paper) > 28) return Line.NOT_PAPER
        return if (inks >= max(2, values.size / 250)) Line.INK else Line.EMPTY
    }

    private fun rowInfo(lum: IntArray, ink: BooleanArray, w: Int, y: Int, x0: Int, x1: Int, paper: Int): Line {
        val values = IntArray(x1 - x0) { lum[y * w + x0 + it] }
        var inks = 0
        for (x in x0 until x1) if (ink[y * w + x]) inks++
        return classify(values, inks, paper)
    }

    private fun columnInfo(lum: IntArray, ink: BooleanArray, w: Int, x: Int, y0: Int, y1: Int, paper: Int): Line {
        val values = IntArray(y1 - y0 + 1) { lum[(y0 + it) * w + x] }
        var inks = 0
        for (y in y0..y1) if (ink[y * w + x]) inks++
        return classify(values, inks, paper)
    }

    /**
     * Walks from [from] in [dir] while there's paper, remembering the last line with ink.
     * Stops after [maxGap] empty lines in a row, at anything that isn't paper, or at [limit].
     */
    private fun grow(from: Int, dir: Int, maxGap: Int, limit: Int, info: (Int) -> Line): Int {
        var edge = from
        var gap = 0
        var p = from + dir
        while (if (dir < 0) p >= limit else p <= limit) {
            when (info(p)) {
                Line.NOT_PAPER -> break
                Line.INK -> { edge = p; gap = 0 }
                Line.EMPTY -> if (++gap > maxGap) break
            }
            p += dir
        }
        return edge
    }
}
