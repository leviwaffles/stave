package com.stave.notation.engrave

import com.stave.notation.model.Part
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreStyle
import com.stave.notation.model.Staff
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A system on a page: its top staff line starts at ([x], [y]) in page spaces. */
data class PlacedSystem(val layout: SystemLayout, val page: Int, val x: Double, val y: Double)

/** One page: its size in staff spaces, its systems, and page-level text (title, page number). */
data class Page(val index: Int, val width: Double, val height: Double, val systems: List<PlacedSystem>, val items: List<Drawable>)

/** A score laid out on pages. */
data class PagedScore(val pages: List<Page>, val style: ScoreStyle) {
    val systems: List<PlacedSystem> get() = pages.flatMap { it.systems }
}

/** Where line breaking chose to break: each line's first and last bar and its stretch. */
data class Line(val from: Int, val to: Int, val stretch: Double)

/**
 * Page view: breaks the music into systems that fill the page width (a Knuth–Plass-style search
 * over every possible set of breaks, so no line is much tighter or looser than the others, and
 * manual system and page breaks are kept), then stacks the systems down pages under a title.
 */
class PageLayout(private val engraver: StaffLayout) {
    private companion object {
        /** The stretch lines aim for: a little looser than the tightest spacing. */
        const val IDEAL = 1.3
        const val IDEAL_COST = (IDEAL - 1) * (IDEAL - 1) * 100
    }


    /**
     * The full score, or with [part] that part on its own: its staves only, laid out with its own
     * page style and line and page breaks (from the score's part layouts).
     */
    fun layout(score: Score, part: Part? = null): PagedScore {
        val staves = part?.staves ?: score.allStaves.map { it.second }
        val own = part?.let { score.partLayouts[it.id.value.toString()] }
        val chosen = own?.style ?: score.style
        val breaks = Breaks(
            system = { m -> if (part != null) m in (own?.systemBreaks ?: emptySet()) else score.measures[m].systemBreak },
            page = { m -> if (part != null) m in (own?.pageBreaks ?: emptySet()) else score.measures[m].pageBreak },
        )
        fun systemsFor(style: ScoreStyle): List<SystemLayout> {
            val width = style.pageWidth - 2 * style.margin
            return breakLines(score, staves, width, breaks, style.justifyLast).map { line -> justify(score, staves, line, width) }
        }
        // Start from the size that fitted last time, so an edit lays the lines out once, not twice.
        val fitKey = chosen to staves.map { it.id }
        var style = engraver.fittedStyles[fitKey] ?: chosen
        var systems = systemsFor(style)
        // A system taller than the page (a big orchestra) would run off it: shrink the staff size
        // until the tallest fits, as engravers do. The score keeps its chosen size.
        val tallest = systems.maxOfOrNull { it.bottom - it.top } ?: 0.0
        // Room on page 1, under the title (heights in spaces barely change with the staff size).
        fun room(st: ScoreStyle) = st.pageHeight - st.margin - 2.5 - titleFrame(score, st, part?.name).second - 1.0
        if (tallest > room(style)) {
            var mm = floor(style.staffSpaceMm * 20) / 20
            while (mm > 0.8 && tallest > room(style.copy(staffSpaceMm = mm))) mm -= 0.05
            style = style.copy(staffSpaceMm = mm.coerceAtLeast(0.8))
            systems = systemsFor(style)
        }
        engraver.fittedStyles[fitKey] = style
        return paginate(score, systems, style, breaks, part?.name)
    }

    /** Manual breaks after bar m: the score's own, or a part's. */
    class Breaks(val system: (Int) -> Boolean, val page: (Int) -> Boolean)

    // ---------------------------------------------------------------- line breaking

    /**
     * Natural width of each bar (at normal spacing) and how much it grows per unit of extra
     * stretch, measured from two continuous layouts. Bars are cached, so this is cheap after the
     * first time.
     */
    private class Widths(val natural: DoubleArray, val flex: DoubleArray, val lead: DoubleArray)

    private fun barWidths(score: Score, staves: List<Staff>): Widths = engraver.barWidths(score, staves).let { (n, f, l) -> Widths(n, f, l) }

    fun breakLines(score: Score, staves: List<Staff>, width: Double, breaks: Breaks = Breaks({ score.measures[it].systemBreak }, { score.measures[it].pageBreak }), justifyLast: Boolean = score.style.justifyLast): List<Line> {
        val n = score.measureCount
        val widths = barWidths(score, staves)
        val natural = widths.natural; val flex = widths.flex; val lead = widths.lead
        val header = DoubleArray(n) { engraver.headerWidth(score, staves, it) }
        val best = DoubleArray(n + 1) { Double.MAX_VALUE }
        val from = IntArray(n + 1)
        best[0] = 0.0
        for (j in 1..n) {
            // Lines i..j-1 (0-based bars), trying shorter lines first and stopping once too wide.
            var w = 0.0
            var f = 0.0
            for (i in j - 1 downTo 0) {
                w += natural[i]; f += flex[i]
                // A manual break inside the line makes it impossible.
                if (i < j - 1 && (breaks.system(i) || breaks.page(i))) break
                val total = header[i] + w - lead[i]
                val stretch = 1 + (width - total) / f
                val single = i == j - 1
                if (stretch < 0.82 && !single) break
                val last = j == n
                // Lines read best a little looser than the tightest spacing; squeezing is worse than stretching.
                val cost = when {
                    stretch < 1 -> (1 - stretch) * (1 - stretch) * 600 + IDEAL_COST
                    last && !justifyLast -> {
                        // A ragged last line is fine, unless it's nearly empty.
                        val fill = total / width
                        if (fill < 0.6) (0.6 - fill) * (0.6 - fill) * 300 else 0.0
                    }
                    else -> (stretch - IDEAL) * (stretch - IDEAL) * 100
                } + 1.0 // each line costs a little, so fewer lines win ties
                if (best[i] + cost < best[j]) { best[j] = best[i] + cost; from[j] = i }
            }
        }
        val lines = ArrayList<Line>()
        var j = n
        while (j > 0) {
            val i = from[j]
            val w = header[i] - lead[i] + (i until j).sumOf { natural[it] }
            val f = (i until j).sumOf { flex[it] }
            val ragged = j == n && !justifyLast && w < width
            lines += Line(i, j - 1, if (ragged) 1.0 else max(0.6, 1 + (width - w) / f))
            j = i
        }
        return lines.reversed()
    }

    /** Lays out one line, nudging the stretch so the system ends exactly at the right margin. */
    private fun justify(score: Score, staves: List<Staff>, line: Line, width: Double): SystemLayout {
        // Find the stretch by measuring, then draw the line once at the stretch chosen. Widths at
        // stretch 1 and 2 are known from line breaking, so start between them, then home in.
        val w1 = engraver.width(score, staves, line.from, line.to, 1.0)
        if (line.stretch == 1.0 && w1 < width) return engraver.layout(score, staves, line.from, line.to, 1.0) // a ragged last line
        val w2 = engraver.width(score, staves, line.from, line.to, 2.0)
        var stretch = if (w2 - w1 > 0.01) max(0.5, 1 + (width - w1) / (w2 - w1)) else line.stretch
        var w = engraver.width(score, staves, line.from, line.to, stretch)
        var prev = if (abs(stretch - 1) < abs(stretch - 2)) 1.0 to w1 else 2.0 to w2
        for (attempt in 0 until 3) {
            if (abs(width - w) < 0.15) break
            val (ps, pw) = prev
            if (abs(w - pw) < 1e-6 || abs(stretch - ps) < 1e-6) break
            prev = stretch to w
            stretch = max(0.5, stretch + (width - w) * (stretch - ps) / (w - pw))
            w = engraver.width(score, staves, line.from, line.to, stretch)
        }
        return engraver.layout(score, staves, line.from, line.to, stretch)
    }

    // ---------------------------------------------------------------- pages

    private fun charW(size: Double) = size * 0.6

    private fun centred(text: String, pageWidth: Double, y: Double, size: Double, face: TextFace) =
        TextItem(text, (pageWidth - text.length * charW(size)) / 2, y, size, face)

    /** Title, subtitle, composer and the like at the top of page 1; returns them and where the music may start. */
    private fun titleFrame(score: Score, style: ScoreStyle, partName: String?): Pair<List<Drawable>, Double> {
        val info = score.info
        val items = ArrayList<Drawable>()
        val w = style.pageWidth
        val left = style.margin
        val right = w - style.margin
        var y = style.margin
        if (info.title.isBlank() && info.subtitle.isBlank() && info.composer.isBlank()) return items to y
        if (info.title.isNotBlank()) { y += 4.6; items += centred(info.title, w, y, 5.2, TextFace.PLAIN_BOLD); y += 1.2 }
        if (info.subtitle.isNotBlank()) { y += 2.6; items += centred(info.subtitle, w, y, 2.8, TextFace.PLAIN); y += 0.8 }
        var side = y + 2.6
        if (info.composer.isNotBlank()) {
            items += TextItem(info.composer, right - info.composer.length * charW(2.3), side, 2.3, TextFace.PLAIN)
            side += 2.6
        }
        if (info.arranger.isNotBlank()) {
            val t = "arr. ${info.arranger}"
            items += TextItem(t, right - t.length * charW(2.0), side, 2.0, TextFace.PLAIN_ITALIC)
            side += 2.4
        }
        if (info.lyricist.isNotBlank()) items += TextItem(info.lyricist, left, y + 2.6, 2.0, TextFace.PLAIN_ITALIC)
        // A part shows its instrument at the top left.
        if (partName != null) items += TextItem(partName, left, style.margin + 2.4, 2.4, TextFace.PLAIN_BOLD)
        return items to max(side, y + 2.6) + 2.0
    }

    /**
     * Stacks systems down pages: each clear of the one before by the style's gap (more when
     * things stick out), a new page when the next system doesn't fit or after a page break. Pages
     * that aren't the last spread their systems out a little to fill the height.
     */
    private fun paginate(score: Score, systems: List<SystemLayout>, style: ScoreStyle, breaks: Breaks, partName: String?): PagedScore {
        val w = style.pageWidth; val h = style.pageHeight; val m = style.margin
        val bottomLimit = h - m - 1.5
        val pages = ArrayList<Page>()
        val (titleItems, titleBottom) = titleFrame(score, style, partName)
        var current = ArrayList<PlacedSystem>()
        var pageItems = ArrayList<Drawable>(titleItems)
        var cursor = titleBottom
        var prev: Pair<SystemLayout, Double>? = null

        fun closePage(last: Boolean) {
            val index = pages.size
            // Spread systems on full pages (not the last), up to a few spaces per gap.
            val placed = if (!last && current.size > 1) {
                val lastSystem = current.last()
                val spare = bottomLimit - (lastSystem.y + lastSystem.layout.bottom)
                val each = min(max(0.0, spare) / (current.size - 1), 6.0)
                current.mapIndexed { i, s -> s.copy(y = s.y + each * i) }
            } else current.toList()
            // Bar numbers at the start of every system but the first.
            placed.forEach { s ->
                val first = s.layout.measures.firstOrNull()?.index ?: 0
                if (first > 0) pageItems += TextItem("${first + 1}", s.x, s.y - 1.4, 1.3, TextFace.PLAIN_ITALIC)
            }
            if (index > 0) pageItems += TextItem("${index + 1}", w - m - "${index + 1}".length * charW(2.0), m - 2.0, 2.0, TextFace.PLAIN)
            if (index == 0 && score.info.copyright.isNotBlank()) pageItems += centred(score.info.copyright, w, h - m + 3.0, 1.6, TextFace.PLAIN)
            pages += Page(index, w, h, placed, pageItems)
            current = ArrayList(); pageItems = ArrayList(); cursor = m; prev = null
        }

        systems.forEachIndexed { i, sys ->
            var y = max(cursor - sys.top, cursor + 1.0)
            prev?.let { (p, py) -> y = max(py + 4 + style.systemGap, py + p.bottom + 1.5 - sys.top) }
            if (y + sys.bottom > bottomLimit && current.isNotEmpty()) {
                closePage(false)
                y = cursor - sys.top
            }
            current += PlacedSystem(sys, pages.size, m, y)
            prev = sys to y
            cursor = y + sys.bottom + 1.0
            val lastBar = sys.measures.lastOrNull()?.index ?: 0
            if (breaks.page(lastBar) && i < systems.lastIndex) closePage(false)
        }
        if (current.isNotEmpty() || pages.isEmpty()) closePage(true)
        return PagedScore(pages, style)
    }
}
