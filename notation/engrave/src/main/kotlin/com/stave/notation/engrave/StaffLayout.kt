package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.EngravingDefaults
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.engrave.smufl.Point
import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.shownTransposition
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Mark
import com.stave.notation.model.DrumHead
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Family
import com.stave.notation.model.Interval
import com.stave.notation.model.Part
import com.stave.notation.model.Tablature
import com.stave.notation.model.partOf
import com.stave.notation.model.written
import com.stave.notation.model.writtenKey
import java.util.SortedMap
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Marking
import com.stave.notation.model.Spanner
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Note
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.Slur
import com.stave.notation.model.Staff
import com.stave.notation.model.StemDirection
import com.stave.notation.model.Tempo
import com.stave.notation.model.Tie
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.TimeSymbol
import com.stave.notation.model.Tuplet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Engraving settings that the style dialog will expose later; all in staff spaces. */
data class LayoutStyle(
    /** Space after a quarter note. */
    val quarterSpace: Double = 3.0,
    /** How space grows with duration: each doubling multiplies it by 2^ratio. */
    val spacingRatio: Double = 0.6,
    val minNoteGap: Double = 0.5,
    val stemLength: Double = 3.5,
    val barStart: Double = 1.2,
    val barEnd: Double = 0.9,
    /** Grace notes are drawn at this fraction of normal size. */
    val graceSize: Double = 0.62,
)

/**
 * Lays out one staff of a score as a single continuous system (the view used for entry on a
 * phone). Pure geometry: given the same score it always returns the same display list.
 *
 * Each bar is done in two passes: first the rhythm decides beam groups and stem directions, and
 * the notes are spaced and placed; then stems, flags, beams and tuplet marks are drawn from the
 * placed notes. Ties and slurs, which can span bars, are drawn once every note is placed.
 */
class StaffLayout(private val style: LayoutStyle = LayoutStyle()) {

    /** One staff on its own (thumbnails, tests, single-staff scores). */
    fun layout(score: Score, staff: Staff, from: Int = 0, to: Int = score.measureCount - 1, stretch: Double = 1.0): SystemLayout =
        layout(score, listOf(staff), from, to, stretch)

    /**
     * Lays out bars [from]..[to] of [staves] (all of them, or one part's) as one system. Every
     * staff shares the same note positions, so beats line up down the page. A system starting
     * after bar 1 opens with the clef and key in force (and a time signature only if it changes
     * there); one ending before the last bar closes with courtesy signatures. [stretch] widens
     * the note spacing (justifying a line in page view); continuous view uses the whole score at 1.0.
     */
    fun layout(
        score: Score,
        staves: List<Staff> = score.allStaves.map { it.second },
        from: Int = 0,
        to: Int = score.measureCount - 1,
        stretch: Double = 1.0,
    ): SystemLayout = system(score, staves, from, to, stretch, head = true, tail = true, extents = null, keep = true)

    /**
     * One line, from the cache when nothing it shows has changed (after an edit only the line or
     * segment that was edited is laid out again). [head]: it opens with clef, key and names (not a
     * continuing segment of continuous view); [tail]: it closes the line (courtesy signatures).
     * [extents]: stack the staves for these per-staff ink extents (top, bottom, ...) instead of
     * their own, so the segments of continuous view line up.
     */
    private fun system(
        score: Score, staves: List<Staff>, from: Int, to: Int, stretch: Double,
        head: Boolean, tail: Boolean, extents: List<Double>?, keep: Boolean,
    ): SystemLayout {
        val key = systemKey(score, staves, from, to, stretch, head, tail, extents)
        synchronized(systems) { systems[key] }?.let { return it }
        return layoutSystem(score, staves, from, to, stretch, head = head, tail = tail, extents = extents).also { if (keep) synchronized(systems) { systems[key] = it } }
    }

    private fun systemKey(score: Score, staves: List<Staff>, from: Int, to: Int, stretch: Double, head: Boolean, tail: Boolean, extents: List<Double>?): SystemKey {
        val index = spanIndex(score, staves)
        val content = ArrayList<Any?>(staves.size * (to - from + 1))
        staves.forEach { s -> for (m in from..to) content += s.measures[m] }
        return SystemKey(
            from, to, stretch, head, tail, extents,
            Same(content), Same(score.measures.subList(from, minOf(to + 2, score.measureCount))),
            staves.map { s -> (from..minOf(to + 1, score.measureCount - 1)).map { s.clefAt(it) } }, staves.map { score.partOf(it.id)?.copy(staves = emptyList()) },
            score.keyAt(from), score.timeAt(from), score.tempoAt(from), Same(index.spannersIn(from, to)), Same(index.markingsIn(from, to)),
            to + 1 < score.measureCount, score.concertPitch,
        )
    }

    // Bars, bar infos, spanners and marks compare by identity: an edit replaces only what it changed.
    private data class SystemKey(
        val from: Int, val to: Int, val stretch: Double, val head: Boolean, val tail: Boolean, val extents: List<Double>?,
        val content: Same, val infos: Same, val clefs: List<List<Clef>>, val parts: List<Part?>,
        val key: KeySignature, val time: TimeSignature, val tempo: Tempo?,
        val spanners: Same, val markings: Same, val hasNext: Boolean, val concert: Boolean,
    )

    // Caches are limited by how much they hold, not how many entries: a line of an orchestral score
    // is many times a solo line, and counting entries let page view of a big score run out of memory.
    /** Page view: the staff size each page style was shrunk to so its systems fit (see [PageLayout]). */
    internal val fittedStyles = java.util.concurrent.ConcurrentHashMap<Pair<com.stave.notation.model.ScoreStyle, List<ElementId>>, com.stave.notation.model.ScoreStyle>()

    private val systems = BudgetCache<SystemKey, SystemLayout>(LINE_ITEM_BUDGET) { it.items.size + it.hits.size }

    // ---------------------------------------------------------------- continuous view

    /** Each staff's bar index, kept while its bars are unchanged (an edit changes one staff). */
    private val staffBars = BudgetCache<Same, StaffBars>(512) { 1 }
    private val spanIndexes = BudgetCache<Same, SpanIndex>(8) { 1 }

    private fun spanIndex(score: Score, staves: List<Staff>): SpanIndex {
        val bars = staves.map { s ->
            val k = Same(listOf(s.measures))
            synchronized(staffBars) { staffBars[k] } ?: StaffBars(s).also { synchronized(staffBars) { staffBars[k] = it } }
        }
        val key = Same(listOf<Any?>(score.spanners, score.markings, score.measures) + bars)
        return synchronized(spanIndexes) { spanIndexes[key] } ?: SpanIndex(score, bars).also { synchronized(spanIndexes) { spanIndexes[key] = it } }
    }

    /** The staff extents continuous view's segments last shared, per set of staves. */
    private val sharedExtents = java.util.concurrent.ConcurrentHashMap<List<ElementId>, List<Double>>()

    /**
     * Continuous view: the whole score as one line. A long score is laid out in segments of about
     * [SEGMENT_BARS] bars, so an edit lays out only its own segment again. Segments split only at
     * bar lines nothing crosses (no tie, slur, hairpin, ending or lyric line), and all stack their
     * staves for the same extents, so the staves run straight across.
     */
    fun continuous(score: Score, staves: List<Staff> = score.allStaves.map { it.second }): ContinuousLayout {
        val n = score.measureCount
        if (n <= 2 * SEGMENT_BARS) {
            val l = layout(score, staves)
            return ContinuousLayout(listOf(PlacedSegment(l, 0.0)), l.width, l.top, l.bottom)
        }
        val crossing = spanIndex(score, staves).crossing
        // Each segment ends at the first bar line from its grid point on that nothing crosses, so
        // an edit moves at most the bar lines near it.
        val ranges = ArrayList<IntRange>()
        var start = 0
        var grid = SEGMENT_BARS - 1
        while (start < n) {
            var end = maxOf(grid, start)
            while (end < n - 1 && crossing[end]) end++
            if (end >= n - 1 - SEGMENT_BARS / 2) end = n - 1
            ranges += start..end
            start = end + 1
            while (grid < start) grid += SEGMENT_BARS
        }
        val key = staves.map { it.id }
        fun lay(extents: List<Double>?, keep: Boolean) = ranges.map { r ->
            system(score, staves, r.first, r.last, 1.0, head = r.first == 0, tail = r.last == n - 1, extents = extents, keep = keep)
        }
        val known = sharedExtents[key]
        var segments = lay(known, keep = known != null)
        // The extents to share: the furthest any segment's ink reaches on each staff.
        val natural = segments.first().bandExtents.indices.map { i ->
            if (i % 2 == 0) segments.minOf { it.bandExtents.getOrElse(i) { 0.0 } } else segments.maxOf { it.bandExtents.getOrElse(i) { 0.0 } }
        }
        // Shared extents only grow while the score is open: a note reaching further out re-stacks
        // every segment once, but taking it away again doesn't (the staves just keep their room).
        val grown = if (known == null || known.size != natural.size) natural
            else natural.indices.map { i -> if (i % 2 == 0) minOf(natural[i], known[i]) else maxOf(natural[i], known[i]) }
        if (grown != known) {
            sharedExtents[key] = grown
            segments = lay(grown, keep = true)
        }
        var x = 0.0
        val placed = segments.map { s -> PlacedSegment(s, x).also { x += s.width - 0.2 } }
        return ContinuousLayout(placed, x + 0.2, segments.minOf { it.top }, segments.maxOf { it.bottom })
    }

    /** A staff in a system being laid out: its part, place in the part, and its own drawing. */
    private class StaffCtx(val score: Score, val staff: Staff, val part: Part, val index: Int, val inPart: Int) {
        val out = Builder()
        /** The part without its staves, for cache keys (its staves change with every edit). */
        val bare: Part by lazy { part.copy(staves = emptyList()) }
        fun clef(m: Int): Clef = if (part.percussion) Clef.PERCUSSION else staff.clefAt(m)
        fun key(m: Int): KeySignature = score.writtenKey(part, m)
    }

    private fun contexts(score: Score, staves: List<Staff>): List<StaffCtx> = staves.mapIndexed { i, s ->
        val part = score.partOf(s.id) ?: score.parts.first()
        StaffCtx(score, s, part, i, part.staves.indexOfFirst { it.id == s.id }.coerceAtLeast(0))
    }

    /** Draws something on every staff at [x] and returns the furthest any of them reached. */
    private inline fun aligned(ctxs: List<StaffCtx>, x: Double, draw: (StaffCtx) -> Double): Double = ctxs.maxOf { draw(it) }.let { max(it, x) }

    /**
     * How wide the line from bar [from] to [to] is at [stretch], without drawing it: for justifying
     * page view's lines, which tries a few stretches before laying out the one it keeps.
     */
    fun width(score: Score, staves: List<Staff> = score.allStaves.map { it.second }, from: Int, to: Int, stretch: Double): Double {
        val key = systemKey(score, staves, from, to, stretch, head = true, tail = true, extents = null)
        synchronized(lineWidths) { lineWidths[key] }?.let { return it }
        return layoutSystem(score, staves, from, to, stretch, measureOnly = true).width.also { synchronized(lineWidths) { lineWidths[key] = it } }
    }

    /** Line widths at the stretches justifying tried, so an edit measures only its own line again. */
    private val lineWidths = BudgetCache<SystemKey, Double>(WIDTH_BUDGET) { 1 }

    private fun layoutSystem(
        score: Score, staves: List<Staff>, from: Int, to: Int, stretch: Double, measureOnly: Boolean = false,
        head: Boolean = true, tail: Boolean = true, extents: List<Double>? = null,
    ): SystemLayout {
        val ctxs = contexts(score, staves)
        var x = 0.0
        if (head) {
            x = 0.6
            x = aligned(ctxs, x) { c -> drawClef(c.out, c.clef(from), 0.6) } + 1.0
            x = aligned(ctxs, x) { c -> if (c.part.percussion) x else drawKey(c.out, c.key(from), c.clef(from), x) }
            val openingTime = if (from == 0) score.timeAt(0) else score.measures[from].time
            if (openingTime != null) { val tx = x; x = aligned(ctxs, x) { c -> drawTime(c.out, openingTime, tx) } + 0.4 }
        }
        // A continuing segment treats its first bar like any bar inside a line.
        val inside = { m: Int -> m > from || !head }
        val openingTempo = if (from == 0) score.tempoAt(0) ?: NO_TEMPO else score.measures[from].tempo
        openingTempo?.let { ctxs[0].out.tempos += it to (x + style.barStart) }

        val spans = ArrayList<MeasureSpan>()
        val barStarts = ArrayList<Double>()
        for (m in from..to) {
            val info = score.measures[m]
            val start = x
            if (inside(m) && ctxs.any { it.clef(m) != it.clef(m - 1) }) {
                val cx = x
                x = aligned(ctxs, x) { c -> if (c.clef(m) != c.clef(m - 1)) drawClef(c.out, c.clef(m), cx + 0.5, CHANGE_SIZE) + 0.3 else cx }
            }
            if (inside(m) && info.key != null) { val kx = x; x = aligned(ctxs, x) { c -> if (c.part.percussion) kx else drawKey(c.out, c.key(m), c.clef(m), kx + 0.8, previous = c.key(m - 1)) } }
            if (inside(m) && info.time != null) { val tx = x; x = aligned(ctxs, x) { c -> drawTime(c.out, info.time!!, tx + 0.8) } }
            if (info.startRepeat) { val rx = x; x = aligned(ctxs, x) { c -> drawStartRepeat(c.out, rx + if (m == from && head) 0.6 else 0.0) } - 0.6 }
            if (m > from && info.tempo != null) ctxs[0].out.tempos += info.tempo!! to (x + style.barStart)
            val contentLeft = x
            x = if (measureOnly) x + barWidth(score, ctxs, m, stretch) else placeBar(score, ctxs, m, x, stretch)
            // At the end of a line, a clef changing in the next bar is announced before the bar line.
            if (tail && m == to && m + 1 < score.measureCount && ctxs.any { it.clef(m + 1) != it.clef(m) }) {
                val cx = x
                x = aligned(ctxs, x) { c -> if (c.clef(m + 1) != c.clef(m)) drawClef(c.out, c.clef(m + 1), cx, CHANGE_SIZE) + 0.4 else cx }
            }
            val contentRight = x
            barStarts += x
            val bx = x
            x = aligned(ctxs, x) { c -> drawBarline(c.out, info.endBarline, bx) }
            spans += MeasureSpan(m, start, x, contentLeft, contentRight)
        }
        // Courtesy key and time signatures after the last bar line of a line.
        if (tail && to + 1 < score.measureCount) {
            val next = score.measures[to + 1]
            if (next.key != null) { val kx = x; x = aligned(ctxs, x) { c -> if (c.part.percussion) kx else drawKey(c.out, c.key(to + 1), c.clef(to + 1), kx + 0.8, previous = c.key(to)) - 0.4 } }
            if (next.time != null) { val tx = x; x = aligned(ctxs, x) { c -> drawTime(c.out, next.time!!, tx + 0.8) } }
        }
        val width = x + 0.2
        if (measureOnly) return SystemLayout(emptyList(), emptyList(), emptyList(), width + if (!head || (ctxs.size == 1 && ctxs[0].part.tab == null)) 0.0 else nameIndent(staffNames(ctxs.map { it.part }.distinctBy { it.id }, from)), top = 0.0, bottom = 0.0)
        val t = EngravingDefaults.staffLineThickness
        val built = ctxs.map { c ->
            drawTiesAndSlurs(c.out, score, from..to, spans)
            Notations(c.out, score, c.staff, spans, from..to, top = c.index == 0).draw()
            c.out.build((0 until 5).map { LineItem(0.0, it.toDouble(), width - 0.2, it.toDouble(), t) }, spans, width)
        }
        return SystemStack(score, ctxs, built, spans, barStarts, width, from, head, extents).assemble()
    }

    /**
     * Stacks the staves of a system: each far enough below the one above to clear what sticks
     * out, with a tablature staff under any part that has one. Adds what belongs to the whole
     * system: instrument names, braces, brackets, bar lines joined through groups, and the line
     * at the left that ties the staves together.
     */
    private inner class SystemStack(
        val score: Score,
        val ctxs: List<StaffCtx>,
        val built: List<SystemLayout>,
        val spans: List<MeasureSpan>,
        val barStarts: List<Double>,
        val width: Double,
        val from: Int,
        val head: Boolean = true,
        val extents: List<Double>? = null,
    ) {
        fun assemble(): SystemLayout {
            if (ctxs.size == 1 && ctxs[0].part.tab == null) {
                val s = built[0]
                return s.copy(staves = listOf(StaffBand(ctxs[0].staff.id, ctxs[0].part.id, 0.0)), tints = ctxs[0].out.tints.toMap(), bandExtents = listOf(s.top, s.bottom))
            }
            // Bands: each staff, and a tab staff after a part's last staff when it has tablature.
            class Band(val layout: SystemLayout, val ctx: StaffCtx, val tab: Boolean, var y: Double = 0.0)
            val bands = ArrayList<Band>()
            ctxs.forEachIndexed { i, c ->
                bands += Band(built[i], c, false)
                val tab = c.part.tab
                if (tab != null && c.inPart == c.part.staves.lastIndex) bands += Band(tabLayout(c, tab), c, true)
            }
            // Shared extents (the segments of continuous view) or each staff's own.
            val shared = extents?.takeIf { it.size == bands.size * 2 }
            fun topOf(i: Int) = shared?.get(2 * i) ?: bands[i].layout.top
            fun bottomOf(i: Int) = shared?.get(2 * i + 1) ?: bands[i].layout.bottom
            for (i in 1 until bands.size) {
                val p = bands[i - 1]; val b = bands[i]
                val samePart = p.ctx.part.id == b.ctx.part.id
                val pHeight = if (p.tab) p.layout.staves.firstOrNull()?.height ?: 4.0 else 4.0
                val minimum = p.y + pHeight + if (b.tab) 4.0 else if (samePart) 6.5 else 7.0
                b.y = max(minimum, p.y + bottomOf(i - 1) - topOf(i) + 1.0)
            }
            // Names and the brace/bracket area at the left.
            // Names only when several parts share the system; a part on its own carries its name at the top.
            val nameSize = NAME_SIZE
            val partsShown = ctxs.map { it.part }.distinctBy { it.id }
            // A continuing segment has no names, braces or brackets: they are at the start of the line.
            val names = if (head) staffNames(partsShown, from) else emptyMap()
            val indent = if (head) nameIndent(names) else 0.0
            val items = ArrayList<Drawable>()
            val hits = ArrayList<HitTarget>()
            val tints = HashMap<ElementId, Tint>()
            val staffBands = ArrayList<StaffBand>()
            bands.forEach { b ->
                val dy = b.y
                // Cross-staff chords were drawn for their own staff's clef positions on the other staff:
                // move their ink to where that staff sits.
                val moved = HashMap<ElementId, Double>()
                if (!b.tab) b.ctx.out.crossStaff.forEach { (chordId, move) ->
                    val target = bands.firstOrNull { !it.tab && it.ctx.part.id == b.ctx.part.id && it.ctx.inPart == b.ctx.inPart + move }
                    if (target != null) {
                        val extra = target.y - b.y
                        moved[chordId] = extra
                        b.ctx.out.chordGeoms[chordId]?.notes?.forEach { n -> moved[n.id] = extra }
                    }
                }
                b.layout.items.forEach { d -> items += d.shifted(indent).shiftedY(dy + (d.owner?.let { moved[it] } ?: 0.0)) }
                b.layout.hits.forEach { h -> hits += h.copy(box = h.box.offset(indent, dy + (moved[h.id] ?: 0.0))) }
                tints.putAll(b.ctx.out.tints)
                staffBands += StaffBand(if (b.tab) ElementId(-b.ctx.staff.id.value) else b.ctx.staff.id, b.ctx.part.id, dy, tab = b.tab, height = b.layout.staves.firstOrNull()?.height ?: 4.0)
            }
            val thin = EngravingDefaults.thinBarlineThickness
            val top = bands.first().y
            val last = bands.last()
            val bottom = last.y + (staffBands.last().height)
            // The line at the start of the system.
            if (head && bands.size > 1) items += LineItem(indent, top, indent, bottom, thin, null)
            // Bar lines run through each part's staves, and through bracketed groups of parts.
            val groups = groupsOf(partsShown)
            for (i in 0 until bands.size - 1) {
                val a = bands[i]; val b = bands[i + 1]
                val joined = a.ctx.part.id == b.ctx.part.id || groups.any { g -> a.ctx.part.id in g && b.ctx.part.id in g }
                if (!joined) continue
                val y1 = a.y + (staffBands[i].height); val y2 = b.y
                spans.forEachIndexed { k, span ->
                    val type = score.measures[span.index].endBarline
                    drawBarlineSegment(items, type, indent + barStarts[k], y1, y2)
                }
            }
            // Braces for keyboard-style parts, brackets for groups, and the names.
            partsShown.forEach { p ->
                val pBands = staffBands.filter { it.part == p.id && !it.tab }
                if (pBands.isEmpty()) return@forEach
                val y1 = pBands.first().y; val y2 = pBands.last().y + 4.0
                if (head && pBands.size > 1) {
                    val size = (y2 - y1) / 4.0
                    items += GlyphItem(Glyph.BRACE, indent - Glyph.BRACE.width * size - 0.35, y2, size)
                }
                val name = names[p.id].orEmpty()
                if (name.isNotEmpty()) {
                    val allBands = staffBands.filter { it.part == p.id }
                    val mid = (allBands.first().y + allBands.last().y + allBands.last().height) / 2
                    items += TextItem(name, indent - 2.2 - name.length * nameSize * 0.6 - (if (pBands.size > 1) 1.0 else 0.0), mid + nameSize * 0.3, nameSize, TextFace.PLAIN)
                }
            }
            if (head) groups.forEach { g ->
                val gBands = staffBands.filter { it.part in g && !it.tab }
                if (gBands.size < 2) return@forEach
                val y1 = gBands.first().y - 0.6; val y2 = gBands.last().y + 4.6
                val bx = indent - 1.3
                items += LineItem(bx, y1, bx, y2, 0.5, null)
                items += GlyphItem(Glyph.BRACKET_TOP, bx - 0.25, y1 + 0.02)
                items += GlyphItem(Glyph.BRACKET_BOTTOM, bx - 0.25, y2 - 0.02)
            }
            if (bands.any { it.tab }) tints[PAPER_ID] = Tint.PAPER
            val allTop = minOf(bands.minOf { it.y + it.layout.top }, top - 1.0)
            val allBottom = bands.maxOf { it.y + it.layout.bottom }
            return SystemLayout(
                items, hits,
                spans.map { it.copy(left = it.left + indent, right = it.right + indent, contentLeft = it.contentLeft + indent, contentRight = it.contentRight + indent) },
                width + indent,
                built[0].columns.map { it.copy(x = it.x + indent) },
                allTop, allBottom, staffBands, tints,
                bands.flatMap { listOf(it.layout.top, it.layout.bottom) },
            )
        }

        /** Neighbouring parts of one family (two or more) share a bracket. */
        private fun groupsOf(parts: List<Part>): List<Set<ElementId>> {
            val out = ArrayList<Set<ElementId>>()
            var run = ArrayList<Part>()
            fun flush() { if (run.size >= 2 && run.first().family != Family.OTHER && run.first().family != Family.KEYBOARDS) out += run.map { it.id }.toSet(); run = ArrayList() }
            parts.forEach { p -> if (run.isNotEmpty() && run.last().family != p.family) flush(); run += p }
            flush()
            return out
        }
    }

    /**
     * Tablature for a part, from where its notes were placed: a staff of one line per string with
     * the fret numbers, each note on the highest string that can play it at the lowest fret.
     */
    private fun tabLayout(c: StaffCtx, tab: Tablature): SystemLayout {
        val gap = 1.5
        val lines = tab.strings.size
        val height = (lines - 1) * gap
        val out = Builder()
        val src = c.out
        val width = src.items.filterIsInstance<LineItem>().maxOfOrNull { max(it.x1, it.x2) } ?: 10.0
        val t = EngravingDefaults.staffLineThickness
        val staffLines = (0 until lines).map { LineItem(0.0, it * gap, width, it * gap, t) }
        // Bravura draws each clef for its own string count: 6 lines, or 4 for a bass.
        val clef = if (lines <= 4) Glyph._4STRING_TAB_CLEF else Glyph._6STRING_TAB_CLEF
        out.glyph(clef, 0.8, height / 2, null, size = height / (if (lines <= 4) 4.0 else 6.0))
        val size = 1.25
        src.chordGeoms.values.filter { !it.grace }.forEach { g ->
            val frets = Tabs.frets(g.chord.notes.map { it.pitch.midi }, tab)
            frets.forEach { (string, fret) ->
                val text = "$fret"
                val w = text.length * size * 0.6
                val y = string * gap
                // A small white patch behind the number keeps the string from running through it.
                out.items += PolygonItem(listOf(g.x - 0.1 to y - 0.55, g.x + w + 0.1 to y - 0.55, g.x + w + 0.1 to y + 0.55, g.x - 0.1 to y + 0.55), PAPER_ID)
                out.items += TextItem(text, g.x + (g.w - w) / 2, y + size * 0.35, size, TextFace.PLAIN_BOLD, g.chord.id)
            }
        }
        // Bar lines at the same places as the staff above.
        src.items.filterIsInstance<LineItem>().filter { it.x1 == it.x2 && it.y1 == 0.0 && it.y2 == 4.0 && it.owner == null }.forEach { b ->
            out.items += LineItem(b.x1, 0.0, b.x2, height, b.thickness, null)
        }
        return SystemLayout(staffLines + out.items, emptyList(), emptyList(), width, emptyList(), -0.5, height + 0.5, listOf(StaffBand(c.staff.id, c.part.id, 0.0, tab = true, height = height)))
    }

    /** A bar line between two staves of a group (no repeat dots). */
    private fun drawBarlineSegment(items: MutableList<Drawable>, type: Barline, x: Double, y1: Double, y2: Double) {
        val thin = EngravingDefaults.thinBarlineThickness
        val thick = EngravingDefaults.thickBarlineThickness
        val sep = EngravingDefaults.barlineSeparation
        when (type) {
            Barline.NONE -> Unit
            Barline.DASHED -> Unit
            Barline.FINAL -> {
                items += LineItem(x, y1, x, y2, thin, null)
                val tx = x + thin / 2 + sep + thick / 2
                items += LineItem(tx, y1, tx, y2, thick, null)
            }
            Barline.DOUBLE -> {
                items += LineItem(x, y1, x, y2, thin, null)
                items += LineItem(x + sep + thin, y1, x + sep + thin, y2, thin, null)
            }
            Barline.REPEAT_END, Barline.REPEAT_BOTH -> {
                val thinX = x + 0.8
                items += LineItem(thinX, y1, thinX, y2, thin, null)
                val tx = thinX + thin / 2 + sep + thick / 2
                items += LineItem(tx, y1, tx, y2, thick, null)
            }
            else -> items += LineItem(x, y1, x, y2, thin, null)
        }
    }

    private fun clef(staff: Staff, m: Int) = staff.clefAt(m)

    /**
     * For line breaking: each bar's width at normal spacing (with any clef, key or time change at
     * its start, and its bar line), how much it grows per unit of extra stretch, and how much of it
     * is those changes. Bars come from the cache, so this is cheap.
     */
    fun barWidths(score: Score, staves: List<Staff> = score.allStaves.map { it.second }): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val n = score.measureCount
        val natural = DoubleArray(n); val flex = DoubleArray(n); val lead = DoubleArray(n)
        val ctxs = contexts(score, staves)
        for (m in 0 until n) {
            val info = score.measures[m]
            var x = 0.0
            val scratch = Builder()
            if (m > 0) x = ctxs.maxOf { c -> if (c.clef(m) != c.clef(m - 1)) drawClef(scratch, c.clef(m), 0.5, CHANGE_SIZE) + 0.3 else 0.0 }
            if (m > 0 && info.key != null) { val kx = x; x = ctxs.maxOf { c -> if (c.part.percussion) kx else drawKey(scratch, c.key(m), c.clef(m), kx + 0.8, previous = c.key(m - 1)) } }
            if (m > 0 && info.time != null) x = drawTime(scratch, info.time!!, x + 0.8)
            if (info.startRepeat) x = drawStartRepeat(scratch, x) - 0.6
            lead[m] = x
            val one = barWidth(score, ctxs, m, 1.0)
            val two = barWidth(score, ctxs, m, 2.0)
            val bar = drawBarline(scratch, info.endBarline, 0.0)
            natural[m] = x + one + bar
            flex[m] = max(0.5, two - one)
        }
        return Triple(natural, flex, lead)
    }

    /** How wide the start of a line beginning at bar [m] is: names, clef, key and time. */
    fun headerWidth(score: Score, staves: List<Staff> = score.allStaves.map { it.second }, m: Int): Double {
        // Line breaking asks for every bar after each edit: remember them by what they depend on.
        val bare = bareParts(score)
        val parts = staves.map { bare[it.id] }
        val clefs = staves.mapIndexed { i, s -> if (parts[i]?.percussion == true) Clef.PERCUSSION else s.clefAt(m) }
        val time = if (m == 0) score.timeAt(0) else score.measures[m].time
        val key = listOf(m == 0, clefs, score.keyAt(m), time, parts, score.concertPitch)
        synchronized(headers) { headers[key] }?.let { return it }
        return measureHeader(score, staves, m).also { synchronized(headers) { headers[key] = it } }
    }

    private val headers = BudgetCache<List<Any?>, Double>(WIDTH_BUDGET) { 1 }
    private var bareFor: Pair<Any, Map<ElementId, Part>>? = null

    /** Each staff's part without its staves, worked out once per version of the score's parts. */
    private fun bareParts(score: Score): Map<ElementId, Part> = synchronized(headers) {
        bareFor?.takeIf { it.first === score.parts }?.second
            ?: score.parts.flatMap { p -> val b = p.copy(staves = emptyList()); p.staves.map { it.id to b } }.toMap().also { bareFor = score.parts to it }
    }

    private fun measureHeader(score: Score, staves: List<Staff>, m: Int): Double {
        val ctxs = contexts(score, staves)
        val out = Builder()
        var x = ctxs.maxOf { c -> drawClef(out, c.clef(m), 0.6) } + 1.0
        x = ctxs.maxOf { c -> if (c.part.percussion) x else drawKey(out, c.key(m), c.clef(m), x) }
        val time = if (m == 0) score.timeAt(0) else score.measures[m].time
        if (time != null) x = drawTime(out, time, x) + 0.4
        if (ctxs.size > 1 || ctxs.any { it.part.tab != null }) {
            val names = ctxs.map { it.part }.distinctBy { it.id }.let { ps -> if (ps.size == 1) emptyList() else ps.map { p -> if (m == 0) p.name else p.abbreviation.ifBlank { p.name } } }
            val longest = names.maxOfOrNull { it.length } ?: 0
            x += (if (longest > 0) longest * 1.7 * 0.6 + 1.2 else 0.0) + 2.4
        }
        return x
    }

    // ================================================================ cached bars

    /** One staff's share of a bar, drawn as if the bar started at x = 0. */
    private class StaffBlock(
        val items: List<Drawable>,
        val hits: List<HitTarget>,
        val chords: List<ChordGeom>,
        val eventX: Map<ElementId, Double>,
        val eventRight: Map<ElementId, Double>,
        val marks: Map<ElementId, Pair<Double, Double>>,
        val tints: Map<ElementId, Tint>,
        val cross: Map<ElementId, Int>,
    )

    /** A bar across every staff of a system: its width, note positions, and each staff's drawing. */
    private class MeasureBlock(val width: Double, val columns: List<ColumnX>, val staves: List<StaffBlock>)

    /** What a bar's layout depends on; scores share unchanged bars, so these compare quickly. */
    private data class MeasureKey(
        val measure: Int,
        val content: Same,
        val length: Fraction,
        val time: TimeSignature,
        val clefs: List<Clef>,
        val keys: List<KeySignature>,
        val parts: List<Part>,
        val stretch: Double,
    )

    private val blocks = BudgetCache<MeasureKey, MeasureBlock>(STAFF_BAR_BUDGET) { it.staves.size }

    private fun measureKey(score: Score, ctxs: List<StaffCtx>, m: Int, stretch: Double) = MeasureKey(
        m, Same(ctxs.map { it.staff.measures[m] }), score.lengthOf(m), score.timeAt(m), ctxs.map { it.clef(m) }, ctxs.map { it.key(m) },
        ctxs.map { it.bare }, stretch,
    )

    /** Bar widths alone, for line breaking and justifying, so trying stretches doesn't fill [blocks]. */
    private val widths = BudgetCache<MeasureKey, Double>(WIDTH_BUDGET) { 1 }
    /** Bars prepared for measuring (never drawn from: drawing changes what was prepared). */
    private val prepared = BudgetCache<MeasureKey, List<BarPrep>>(RECENT_BUDGET) { it.size }

    /** Bars just measured at a trial stretch: the stretch finally chosen is drawn from these. */
    private val recent = BudgetCache<MeasureKey, MeasureBlock>(RECENT_BUDGET) { it.staves.size }

    private fun barWidth(score: Score, ctxs: List<StaffCtx>, m: Int, stretch: Double): Double {
        val key = measureKey(score, ctxs, m, stretch)
        synchronized(blocks) { blocks[key] }?.let { return it.width }
        synchronized(widths) { widths[key] }?.let { return it }
        // Prepare the bar once (kept for the next stretch tried) and space it at this stretch and
        // at 1 and 2 (line breaking's two), without drawing. Spacing only reads what was prepared.
        val prepKey = measureKey(score, ctxs, m, 0.0)
        val preps = synchronized(prepared) { prepared[prepKey] }
            ?: ctxs.map { c -> prepareBar(score, c, m, HashMap()) }.also { synchronized(prepared) { prepared[prepKey] = it } }
        var asked = 0.0
        for (s in linkedSetOf(stretch, 1.0, 2.0)) {
            val w = spacing(preps, m, score.lengthOf(m), s, ArrayList(), HashMap())
            synchronized(widths) { widths[measureKey(score, ctxs, m, s)] = w }
            if (s == stretch) asked = w
        }
        return asked
    }

    private fun barBlock(score: Score, ctxs: List<StaffCtx>, m: Int, stretch: Double, keep: Boolean = true): MeasureBlock {
        val key = measureKey(score, ctxs, m, stretch)
        synchronized(blocks) { blocks[key] }?.let { return it }
        // Measured while justifying: drawn now at the stretch chosen, so keep it after all.
        synchronized(recent) { recent[key] }?.let { if (keep) synchronized(blocks) { blocks[key] = it }; return it }
        val outs = ctxs.map { Builder() }
        val preps = ctxs.mapIndexed { i, c -> prepareBar(score, c, m, outs[i].tints) }
        val columns = ArrayList<ColumnX>()
        val width = spaceBar(preps, outs, m, score.lengthOf(m), score.timeAt(m), stretch, columns)
        val block = MeasureBlock(width, columns, outs.map { b ->
            StaffBlock(b.items.toList(), b.hits.toList(), b.chordGeoms.values.toList(), HashMap(b.eventX), HashMap(b.eventRight), HashMap(b.markExtents), HashMap(b.tints), HashMap(b.crossStaff))
        })
        if (keep) synchronized(blocks) { blocks[key] = block } else synchronized(recent) { recent[key] = block }
        return block
    }

    /** Places a cached bar at [x] on every staff; returns where the bar's music ends. */
    private fun placeBar(score: Score, ctxs: List<StaffCtx>, m: Int, x: Double, stretch: Double): Double {
        val block = barBlock(score, ctxs, m, stretch)
        ctxs.forEachIndexed { i, c ->
            val out = c.out
            val sb = block.staves[i]
            sb.items.forEach { out.items += it.shifted(x) }
            sb.hits.forEach { out.hits += it.copy(box = it.box.offset(x, 0.0)) }
            sb.chords.forEach { g ->
                val moved = g.shifted(x)
                out.chordGeoms[moved.chord.id] = moved
                moved.notes.forEachIndexed { k, n -> out.noteGeoms[n.id] = moved to k }
            }
            sb.eventX.forEach { (id, v) -> out.eventX[id] = v + x }
            sb.eventRight.forEach { (id, v) -> out.eventRight[id] = v + x }
            out.markExtents.putAll(sb.marks)
            out.tints.putAll(sb.tints)
            out.crossStaff.putAll(sb.cross)
            if (i == 0) block.columns.forEach { out.columns += it.copy(x = it.x + x) }
        }
        return x + block.width
    }

    // ================================================================ one bar

    private class Column(val position: Fraction) {
        val events = ArrayList<Prepared>()
        val leftExtent get() = events.maxOfOrNull { it.leftExtent } ?: 0.0
        val rightExtent get() = events.maxOfOrNull { it.rightExtent + it.dx } ?: 1.2
    }

    /** One staff's bar, ready to place: its events grouped by onset, beam groups, or a lone bar rest. */
    private inner class BarPrep(
        val ctx: StaffCtx,
        val m: Int,
        val time: TimeSignature,
        val wholeRest: Rest?,
        val beamGroups: List<List<Chord>>,
        val columns: SortedMap<Fraction, Column>,
        val voices: List<List<Pair<Fraction, Event>>>,
    )

    /** What a staff shows for a sounding pitch: written pitch for transposing parts, nothing changed otherwise. */
    private fun shown(c: StaffCtx, chord: Chord): Chord {
        val score = c.score
        if (score.shownTransposition(c.part) == Interval.UNISON) return chord
        return chord.copy(notes = chord.notes.map { n -> n.copy(pitch = score.written(c.part, n.pitch)) })
    }

    private fun prepareBar(score: Score, c: StaffCtx, m: Int, tints: MutableMap<ElementId, Tint>): BarPrep {
        val content = c.staff.measures[m]
        val length = score.lengthOf(m)
        val time = score.timeAt(m)
        val clef = c.clef(m)
        val key = c.key(m)
        val multiVoice = content.voices.count { v -> v.events.any { !(it is Rest && !it.visible) } } > 1
        val visible = content.voices.flatMap { it.events }.filter { !(it is Rest && !it.visible) }
        val voices = content.voices.map { v -> v.timed().map { (p, e) -> p to (if (e is Chord) shown(c, e) else e) } }
        if (visible.size == 1 && visible[0] is Rest && visible[0].duration.length == length) {
            return BarPrep(c, m, time, visible[0] as Rest, emptyList(), sortedMapOf(), voices)
        }
        // Out-of-range notes are marked for colouring (ranges are sounding pitches).
        val comfortable = c.part.comfortable; val professional = c.part.professional
        if (comfortable != null && professional != null && !c.part.percussion) {
            content.voices.forEach { v -> v.events.filterIsInstance<Chord>().forEach { ch -> ch.notes.forEach { n ->
                when {
                    n.pitch.midi !in professional -> tints[n.id] = Tint.OUT_OF_RANGE
                    n.pitch.midi !in comfortable -> tints[n.id] = Tint.CAUTION
                }
            } } }
        }
        // 1. Rhythm only: beam groups and stem directions, per voice (cross-staff chords take flags).
        val stemOf = HashMap<ElementId, Boolean>()
        val beamGroups = ArrayList<List<Chord>>()
        voices.forEachIndexed { v, timed ->
            beamGroupsOf(timed.filter { (_, e) -> !(e is Chord && e.staffMove != 0) }, time).forEach { group ->
                val up = group.firstOrNull { it.stem != StemDirection.AUTO }?.let { it.stem == StemDirection.UP }
                    ?: if (multiVoice) v % 2 == 0 else if (c.part.percussion) drumStemUp(group) else groupStemUp(group, clef)
                group.forEach { stemOf[it.id] = up }
                if (group.size >= 2) beamGroups += group
            }
        }
        // 2. Columns: each distinct onset across voices; grace notes ride with the next note.
        val alterations = AccidentalState(key, silent = c.part.percussion)
        val columns = sortedMapOf<Fraction, Column>()
        voices.forEachIndexed { v, timed ->
            val pendingGrace = ArrayList<Chord>()
            var lastPrepared: Prepared? = null
            timed.forEach { (pos, e) ->
                if (e is Chord && e.grace == GraceType.AFTER) { lastPrepared?.afterGraces?.add(e); return@forEach }
                if (e is Chord && e.grace != null) { pendingGrace += e; return@forEach }
                val prep = when (e) {
                    is Rest -> prepareRest(e, v, multiVoice)
                    is Chord -> {
                        // A cross-staff chord is drawn by the other staff's clef (and moved there later).
                        val chordClef = if (e.staffMove != 0) c.part.staves.getOrNull(c.inPart + e.staffMove)?.clefAt(m) ?: clef else clef
                        if (e.staffMove != 0) c.out.crossStaff[e.id] = e.staffMove
                        prepareChord(e, v, chordClef, alterations, stemOf[e.id] ?: autoStem(e, chordClef, multiVoice, v), multiVoice = multiVoice, drums = c.part.percussion)
                    }
                }
                prep.voice = v
                prep.graces += pendingGrace
                pendingGrace.clear()
                columns.getOrPut(pos) { Column(pos) }.events += prep
                lastPrepared = prep
            }
        }
        columns.values.flatMap { it.events }.forEach { it.measureGraces(clef, alterations) }
        if (multiVoice) columns.values.forEach { resolveVoices(it) }
        return BarPrep(c, m, time, null, beamGroups, columns, voices)
    }

    private fun drumStemUp(group: List<Chord>) = group.all { ch -> ch.notes.all { DrumMap.sound(it.pitch.midi)?.stemUp ?: true } }

    /**
     * Spaces a bar across staves (every onset on any staff gets a column, as wide as its widest
     * event) and draws each staff's events at those places into [outs]. Returns the bar's width.
     */
    private fun spaceBar(preps: List<BarPrep>, outs: List<Builder>, m: Int, length: Fraction, time: TimeSignature, stretch: Double, columns: MutableList<ColumnX>): Double {
        val xs = HashMap<Fraction, Double>()
        val endX = spacing(preps, m, length, stretch, columns, xs)
        preps.forEachIndexed { i, prep -> drawBar(outs[i], prep, xs, endX, length) }
        return endX
    }

    /** Where each onset goes across every staff, and where the bar's music ends (nothing drawn). */
    private fun spacing(preps: List<BarPrep>, m: Int, length: Fraction, stretch: Double, columns: MutableList<ColumnX>, xs: MutableMap<Fraction, Double>): Double {
        val active
 = preps.filter { it.wholeRest == null }
        var x = style.barStart
        val endX: Double
        if (active.isEmpty()) {
            endX = 7.0 * stretch
            columns += ColumnX(m, Fraction.ZERO, style.barStart)
        } else {
            val positions = active.flatMap { it.columns.keys }.toSortedSet().toList()
            positions.forEachIndexed { i, p ->
                x += active.maxOf { it.columns[p]?.leftExtent ?: 0.0 }
                xs[p] = x
                columns += ColumnX(m, p, x)
                val next = positions.getOrNull(i + 1)
                val ideal = spaceFor((next ?: length) - p) * stretch
                val right = active.maxOf { it.columns[p]?.rightExtent ?: 0.0 }
                val nextLeft = next?.let { n -> active.maxOf { it.columns[n]?.leftExtent ?: 0.0 } } ?: 0.0
                val minimum = right + nextLeft + style.minNoteGap
                x += max(ideal, minimum) - nextLeft
            }
            endX = x + style.barEnd - 0.4
        }
        return endX
    }

    /** Draws one staff's bar at the shared column places (or its bar rest in the middle of the bar). */
    private fun drawBar(out: Builder, prep: BarPrep, xs: Map<Fraction, Double>, endX: Double, length: Fraction) {
        val m = prep.m; val time = prep.time
        prep.wholeRest?.let { rest ->
            val glyph = if (length >= Fraction.whole(2)) Glyph.REST_DOUBLE_WHOLE else Glyph.REST_WHOLE
            val gx = endX / 2 - glyph.width / 2
            out.glyph(glyph, gx, if (glyph == Glyph.REST_WHOLE) 1.0 else 2.0, rest.id)
            restMarks(out, rest, gx, glyph.width, 1.0)
            out.hit(rest.id, Box(gx - 0.3, 0.6, gx + glyph.width + 0.3, 2.6), "Measure ${m + 1}, ${if (length == Fraction.ONE) "whole" else "full"} bar rest" + spokenMarks(rest), m)
            out.eventX[rest.id] = gx
            out.eventRight[rest.id] = gx + glyph.width
            return
        }
        val geoms = ArrayList<ChordGeom>()
        prep.columns.values.forEach { col ->
            val x = xs[col.position] ?: return@forEach
            col.events.forEach { p -> p.place(out, x + p.dx, m, time, col.position)?.let { geoms += it } }
        }
        // Stems, flags and beams from the placed notes.
        val byId = geoms.associateBy { it.chord.id }
        val beamed = HashSet<ElementId>()
        prep.beamGroups.forEach { group ->
            val gs = group.mapNotNull { byId[it.id] }
            if (gs.size >= 2) { drawBeamGroup(out, gs); gs.forEach { beamed += it.chord.id } }
        }
        geoms.filter { it.chord.id !in beamed && it.chord.duration.type.hasStem }.forEach { drawStemAndFlag(out, it) }
        geoms.forEach { out.chordGeoms[it.chord.id] = it; it.notes.forEachIndexed { i, n -> out.noteGeoms[n.id] = it to i } }
        drawTuplets(out, prep.voices, geoms, prep.beamGroups)
        geoms.filter { !it.grace }.forEach { drawChordMarks(out, it) }
    }

    /**
     * Two voices on the same beat: when the lower voice's notes come within a second of the upper
     * voice's, the lower voice moves right by a notehead; a rest moves clear above (voice 1) or
     * below (voice 2) the other voice's notes.
     */
    private fun resolveVoices(col: Column) {
        val chords = col.events.filterIsInstance<ChordPrep>()
        val upper = chords.filter { it.voice % 2 == 0 }
        val lower = chords.filter { it.voice % 2 == 1 }
        upper.firstOrNull()?.let { hi ->
            lower.forEach { lo -> if (lo.steps.max() >= hi.steps.min() - 1) lo.dx = hi.w + 0.15 }
        }
        col.events.filter { it.restDefault != null }.forEach { rest ->
            val others = chords.filter { it.voice % 2 != rest.voice % 2 }
            if (others.isEmpty()) return@forEach
            val default = rest.restDefault!!
            rest.restY = if (rest.voice % 2 == 0) {
                val top = 4.0 - others.maxOf { it.steps.max() } * 0.5
                min(default, kotlin.math.floor(top - 2.0))
            } else {
                val bottom = 4.0 - others.minOf { it.steps.min() } * 0.5
                max(default, kotlin.math.ceil(bottom + 2.0))
            }
        }
    }

    private fun spaceFor(d: Fraction): Double {
        val quarters = d.num.toDouble() / d.den * 4
        return style.quarterSpace * quarters.pow(style.spacingRatio)
    }

    // ================================================================ beaming

    /**
     * Groups of consecutive eighths-or-shorter chords that beam together: within one beam group
     * of the meter (or one tuplet), broken by rests and longer notes. Singles come back too (they
     * still need a consistent stem direction) but only groups of two or more get a beam.
     */
    private fun beamGroupsOf(timed: List<Pair<Fraction, Event>>, time: TimeSignature): List<List<Chord>> {
        val bounds = time.beamGroups() + time.measureLength
        fun window(pos: Fraction, e: Event): String {
            e.duration.tuplet?.let { t -> return "t" + generateSequence(t) { it.parent }.last().id }
            val i = bounds.indexOfLast { it <= pos }
            // A note past the end of the meter's bar (an overfull bar) beams with nothing.
            if (i < 0 || i >= bounds.size - 1) return "x$pos"
            // A note running past its window's end can't share a beam with the next window.
            return if (pos + e.timeLength > bounds[i + 1]) "x$pos" else "w$i"
        }
        val beats = time.beatBoundaries() + time.measureLength
        val groups = ArrayList<List<Chord>>()
        var current = ArrayList<Pair<Fraction, Chord>>()
        var key: String? = null
        fun flush() {
            if (current.isEmpty()) return
            // Sixteenths and shorter beam by the beat even where eighths would beam further.
            if (key?.startsWith("w") == true && current.any { it.second.duration.type.flags >= 2 }) {
                current.groupBy { (pos, _) -> beats.indexOfLast { it <= pos } }.values.forEach { g -> groups += g.map { it.second } }
            } else groups += current.map { it.second }
            current = ArrayList()
        }
        for ((pos, e) in timed) {
            if (e.isGrace) continue
            val beamable = e is Chord && e.duration.type.flags > 0
            val k = window(pos, e)
            if (beamable && k == key) {
                current += pos to (e as Chord)
            } else {
                flush()
                key = null
                if (beamable) { current += pos to (e as Chord); key = k } else if (e is Chord) groups += listOf(e)
            }
        }
        flush()
        return groups
    }

    private fun steps(c: Chord, clef: Clef) = c.notes.map { clef.staffStep(it.pitch) }

    /** A group's stems point away from whichever note is furthest from the middle line. */
    private fun groupStemUp(group: List<Chord>, clef: Clef): Boolean {
        group.singleOrNull()?.let { c -> when (c.stem) { StemDirection.UP -> return true; StemDirection.DOWN -> return false; else -> Unit } }
        val all = group.flatMap { steps(it, clef) }
        return (all.max() - 4) < (4 - all.min())
    }

    private fun autoStem(c: Chord, clef: Clef, multiVoice: Boolean, voice: Int) = when {
        c.stem == StemDirection.UP -> true
        c.stem == StemDirection.DOWN -> false
        multiVoice -> voice % 2 == 0
        else -> groupStemUp(listOf(c), clef)
    }

    private fun drawStemAndFlag(out: Builder, g: ChordGeom) {
        val t = EngravingDefaults.stemThickness * g.size
        val extra = max(0, g.chord.duration.type.flags - 2) * 0.75 * g.size
        val length = (if (g.grace) 2.6 else style.stemLength) * (if (g.grace) 1.0 else 1.0)
        if (g.stemUp) {
            val to = if (g.grace) g.ys.min() - length * g.size else min(g.ys.min() - length - extra, 2.0)
            out.line(g.stemX, g.stemStart, g.stemX, to, t, g.chord.id)
            g.stemEnd = to
            flagGlyph(g.chord.duration.type, up = true)?.let { f ->
                val fa = f.anchor("stemUpNW") ?: Point(0.0, 0.0)
                out.glyph(f, g.stemX - t / 2 - fa.x * g.size, to + fa.y * g.size, g.chord.id, g.size)
            }
        } else {
            val to = if (g.grace) g.ys.max() + length * g.size else max(g.ys.max() + style.stemLength + extra, 2.0)
            out.line(g.stemX, g.stemStart, g.stemX, to, t, g.chord.id)
            g.stemEnd = to
            flagGlyph(g.chord.duration.type, up = false)?.let { f ->
                val fa = f.anchor("stemDownSW") ?: Point(0.0, 0.0)
                out.glyph(f, g.stemX - t / 2 - fa.x * g.size, to + fa.y * g.size, g.chord.id, g.size)
            }
        }
        if (g.chord.grace == GraceType.ACCIACCATURA) {
            // The slash through an acciaccatura's stem and flag.
            val sy = g.stemStart + (g.stemEnd - g.stemStart) * 0.55
            out.line(g.stemX - 0.55 * g.size, sy + 0.45 * g.size, g.stemX + 0.75 * g.size, sy - 0.55 * g.size, 0.1, g.chord.id)
        }
        g.updateBox()
    }

    /**
     * One beam group: a beam from the first stem to the last, sloped with the melody (at most
     * one space, flat when an inner note is more extreme than both ends), moved so every stem is
     * long enough; then secondary beams for 16ths and shorter, as hooks for lone short notes.
     */
    private fun drawBeamGroup(out: Builder, gs: List<ChordGeom>) {
        val up = gs.first().stemUp
        val thick = EngravingDefaults.beamThickness
        val gap = EngravingDefaults.beamSpacing + thick
        val maxLevels = gs.maxOf { it.chord.duration.type.flags }
        val first = gs.first(); val last = gs.last()
        fun outer(g: ChordGeom) = if (up) g.ys.min() else g.ys.max()
        val dx = last.stemX - first.stemX
        var slope = if (dx <= 0) 0.0 else (outer(last) - outer(first)) / dx
        val inner = gs.drop(1).dropLast(1)
        val innerExtreme = inner.any { g -> if (up) outer(g) < min(outer(first), outer(last)) else outer(g) > max(outer(first), outer(last)) }
        if (innerExtreme) slope = 0.0
        slope = slope.coerceIn(-1.0 / max(dx, 1.0), 1.0 / max(dx, 1.0)) * min(dx, 4.0) / max(min(dx, 4.0), 1.0)
        // Slants rise in whole quarter spaces.
        if (dx > 0) slope = kotlin.math.round(slope * dx * 4) / 4 / dx
        // Start from the ideal stem length at the first chord, then shift so every stem reaches.
        val minStem = style.stemLength - 0.25 + (maxLevels - 1) * gap * 0.5
        var y0 = if (up) outer(first) - style.stemLength else outer(first) + style.stemLength
        fun beamY(x: Double) = y0 + slope * (x - first.stemX)
        gs.forEach { g ->
            val need = if (up) outer(g) - minStem else outer(g) + minStem
            val at = beamY(g.stemX)
            if (up && at > need) y0 -= at - need
            if (!up && at < need) y0 += need - at
        }
        // Beams reach at least the middle line.
        if (up && beamY((first.stemX + last.stemX) / 2) > 2.0) y0 -= beamY((first.stemX + last.stemX) / 2) - 2.0
        if (!up && beamY((first.stemX + last.stemX) / 2) < 2.0) y0 += 2.0 - beamY((first.stemX + last.stemX) / 2)
        // Inside the staff the beam sits on, straddles or hangs from a line, never leaving a thin white
        // wedge against one. It only ever moves outward, so stems never get shorter.
        y0 = if (up) kotlin.math.floor(y0 * 4) / 4 else kotlin.math.ceil(y0 * 4) / 4
        if (y0 > -0.5 && y0 < 4.5) {
            val frac = y0 - kotlin.math.floor(y0)
            if (up && abs(frac - 0.25) < 1e-6) y0 -= 0.25
            if (!up && abs(frac - 0.75) < 1e-6) y0 += 0.25
        }

        val t = EngravingDefaults.stemThickness
        gs.forEach { g ->
            val end = beamY(g.stemX)
            out.line(g.stemX, g.stemStart, g.stemX, end, t, g.chord.id)
            g.stemEnd = end
            g.updateBox(extraBeams = (maxLevels - 1) * gap)
        }
        fun beam(x1: Double, x2: Double, level: Int, owner: ElementId) {
            val off = level * gap * (if (up) 1 else -1)
            val a = beamY(x1) + off; val b = beamY(x2) + off
            val th = if (up) thick else -thick
            out.items += PolygonItem(listOf(x1 to a, x2 to b, x2 to b + th, x1 to a + th), owner)
        }
        val half = t / 2
        beam(first.stemX - half, last.stemX + half, 0, first.chord.id)
        for (level in 1 until maxLevels) {
            var i = 0
            while (i < gs.size) {
                if (gs[i].chord.duration.type.flags <= level) { i++; continue }
                var j = i
                while (j + 1 < gs.size && gs[j + 1].chord.duration.type.flags > level) j++
                if (j > i) {
                    beam(gs[i].stemX - half, gs[j].stemX + half, level, gs[i].chord.id)
                } else {
                    // A lone shorter note gets a hook pointing into the group.
                    val forward = i == 0 || (i < gs.size - 1 && gs[i - 1].chord.duration.type.flags < gs[i + 1].chord.duration.type.flags)
                    val len = 1.1
                    if (forward) beam(gs[i].stemX - half, gs[i].stemX + len, level, gs[i].chord.id)
                    else beam(gs[i].stemX - len, gs[i].stemX + half, level, gs[i].chord.id)
                }
                i = j + 1
            }
        }
        out.beams[first.chord.id] = BeamInfo(up, gs.map { it.chord.id }.toSet(), first.stemX, last.stemX, ::beamY)
    }

    internal class BeamInfo(val up: Boolean, val chords: Set<ElementId>, val x1: Double, val x2: Double, val y: (Double) -> Double)

    // ================================================================ tuplets

    /**
     * The tuplet number over (or under) each group: just the number when one beam covers exactly
     * the group, otherwise a bracket with the number in a gap in the middle.
     */
    private fun drawTuplets(out: Builder, voices: List<List<Pair<Fraction, Event>>>, geoms: List<ChordGeom>, beamGroups: List<List<Chord>>) {
        val geomById = geoms.associateBy { it.chord.id }
        voices.forEach { timed ->
            timed.filter { !it.second.isGrace }.groupBy { (_, e) -> e.duration.tuplet?.let { t -> generateSequence(t) { it.parent }.last() } }
                .filterKeys { it != null }
                .forEach { (tuplet, members) ->
                    tuplet as Tuplet
                    val ids = members.map { it.second.id }
                    val xs = ids.mapNotNull { out.eventX[it] }
                    if (xs.isEmpty()) return@forEach
                    val left = xs.min() - 0.2
                    val right = (ids.mapNotNull { out.eventRight[it] }.maxOrNull() ?: xs.max()) + 0.2
                    val digits = tuplet.actual.toString().map { Glyph.valueOf("TUPLET$it") }
                    val numW = digits.sumOf { it.width }
                    val chords = members.mapNotNull { it.second as? Chord }
                    val beam = beamGroups.firstOrNull { g -> g.map { it.id }.toSet() == ids.toSet() }
                    val gs = chords.mapNotNull { geomById[it.id] }
                    if (beam != null && gs.isNotEmpty()) {
                        val up = gs.first().stemUp
                        val info = out.beams[beam.first().id]
                        val mid = (gs.first().stemX + gs.last().stemX) / 2
                        val by = info?.y?.invoke(mid) ?: (if (up) gs.minOf { it.stemEnd } else gs.maxOf { it.stemEnd })
                        val y = if (up) by - 0.9 else by + 1.9
                        var nx = mid - numW / 2
                        digits.forEach { out.glyph(it, nx, y, null); nx += it.width }
                    } else {
                        // Bracket above everything in its span.
                        val top = out.items.filter { it !is TextItem }.mapNotNull { inkBox(it) }
                            .filter { it.right > left && it.left < right }.minOfOrNull { it.top } ?: 0.0
                        val y = minOf(-1.0, top - 1.2)
                        val cx = (left + right) / 2
                        val gapL = cx - numW / 2 - 0.25; val gapR = cx + numW / 2 + 0.25
                        val th = EngravingDefaults.tupletBracketThickness
                        out.line(left, y + 0.6, left, y, th, null)
                        out.line(left, y, gapL, y, th, null)
                        out.line(gapR, y, right, y, th, null)
                        out.line(right, y, right, y + 0.6, th, null)
                        var nx = cx - numW / 2
                        digits.forEach { out.glyph(it, nx, y + 0.5, null); nx += it.width }
                    }
                }
        }
    }

    // ================================================================ ties and slurs

    /**
     * Ties hug the noteheads on the side away from the stem; slurs arch over or under the phrase,
     * clear of the notes, stems and articulations under them. A tie or slur running past the end
     * of this system (or coming in from the one before) is drawn to (or from) the system's edge.
     */
    private fun drawTiesAndSlurs(out: Builder, score: Score, range: IntRange, spans: List<MeasureSpan>) {
        val lineStart = (spans.firstOrNull()?.contentLeft ?: 0.0) - 0.6
        val lineEnd = (spans.lastOrNull()?.right ?: 0.0) - 0.2
        fun afterLine(note: ElementId, byNote: Boolean): Boolean =
            ((if (byNote) score.locateNote(note) else score.locate(note))?.measure ?: -1) > range.last
        fun beforeLine(note: ElementId, byNote: Boolean): Boolean =
            ((if (byNote) score.locateNote(note) else score.locate(note))?.measure ?: Int.MAX_VALUE) < range.first
        score.spanners.forEach { s ->
            when (s) {
                is Tie -> {
                    val a = out.noteGeoms[s.from]
                    val b = out.noteGeoms[s.to]
                    if (a == null && b == null) return@forEach
                    if (a == null && !beforeLine(s.from, true)) return@forEach
                    if (b == null && !afterLine(s.to, true)) return@forEach
                    val (g, gi) = a ?: b!!
                    // In a chord, upper notes tie upward and lower notes downward.
                    val down = s.above?.let { !it } ?: if (g.notes.size == 1) g.stemUp else gi < g.notes.size / 2
                    val dir = if (down) 1.0 else -1.0
                    val x1 = a?.let { (ga, ai) -> ga.headX[ai] + ga.w + 0.15 } ?: lineStart
                    val x2 = b?.let { (gb, bi) -> gb.headX[bi] - 0.15 } ?: lineEnd
                    val y1 = (a?.let { (ga, ai) -> ga.ys[ai] } ?: g.ys[gi]) + dir * 0.4
                    val y2 = (b?.let { (gb, bi) -> gb.ys[bi] } ?: g.ys[gi]) + dir * 0.4
                    val len = x2 - x1
                    if (len <= 0.1) return@forEach
                    out.items += CurveItem(x1, y1, x2, y2, dir * (0.45 + min(len * 0.06, 0.7)), 0.17, s.id)
                }
                is Slur -> {
                    val a = out.chordGeoms[s.from]
                    val b = out.chordGeoms[s.to]
                    if (a == null && b == null) return@forEach
                    if (a == null && !beforeLine(s.from, false)) return@forEach
                    if (b == null && !afterLine(s.to, false)) return@forEach
                    if (a != null && b != null && b.x <= a.x) return@forEach
                    val above = s.above ?: !((a?.stemUp ?: true) && (b?.stemUp ?: true))
                    val dir = if (above) -1.0 else 1.0
                    fun end(g: ChordGeom, start: Boolean): Pair<Double, Double> {
                        val (x, y) = when {
                            above && g.stemUp -> (g.stemX + (if (start) 0.0 else -0.2)) to g.stemEnd - 0.4
                            above -> (g.x + g.w / 2) to g.ys.min() - 0.8
                            !g.stemUp -> (g.stemX + (if (start) 0.2 else 0.0)) to g.stemEnd + 0.4
                            else -> (g.x + g.w / 2) to g.ys.max() + 0.8
                        }
                        // Outside any articulation on the slur's side.
                        val marks = out.markExtents[g.chord.id]
                        return x to when {
                            marks == null -> y
                            above -> min(y, marks.first - 0.25)
                            else -> max(y, marks.second + 0.25)
                        }
                    }
                    val (x1, y1) = a?.let { end(it, true) } ?: (lineStart to end(b!!, false).second)
                    val (x2, y2) = b?.let { end(it, false) } ?: (lineEnd to end(a!!, true).second)
                    if (x2 - x1 < 0.3) return@forEach
                    var height = dir * (0.6 + min((x2 - x1) * 0.05, 1.6))
                    // Clear whatever lies between the ends: notes, stems, beams, articulations.
                    val inner = out.chordGeoms.values.filter { it.x > x1 + 0.1 && it.x + it.w < x2 - 0.1 && it !== a && it !== b }
                    inner.forEach { g ->
                        val tt = ((g.x + g.w / 2) - x1) / (x2 - x1)
                        if (tt <= 0 || tt >= 1) return@forEach
                        val line = y1 + (y2 - y1) * tt
                        val marks = out.markExtents[g.chord.id]
                        val extreme = if (above) {
                            minOf(g.ys.min(), if (g.stemUp) g.stemEnd else g.ys.min(), marks?.first ?: Double.MAX_VALUE) - 0.5
                        } else {
                            maxOf(g.ys.max(), if (!g.stemUp) g.stemEnd else g.ys.max(), marks?.second ?: -Double.MAX_VALUE) + 0.5
                        }
                        val need = (extreme - line) / (3 * tt * (1 - tt))
                        if (above && need < height) height = need
                        if (!above && need > height) height = need
                    }
                    // Very tall arcs read badly: past a point, raise the ends instead.
                    val limit = 2.5
                    if (abs(height) > limit) {
                        val lift = (abs(height) - limit) * 0.75 * dir
                        out.items += CurveItem(x1, y1 + lift, x2, y2 + lift, dir * limit, 0.22, s.id)
                    } else {
                        out.items += CurveItem(x1, y1, x2, y2, height, 0.22, s.id)
                    }
                }
                is Hairpin -> Unit // drawn with the dynamics
            }
        }
    }

    // ================================================================ events

    /** An event ready to place: how far it reaches left and right, and how to draw it at x. */
    private abstract inner class Prepared {
        /** Which voice this event is in, a sideways shift when voices collide, and a rest's moved height. */
        var voice = 0
        var dx = 0.0
        var restY: Double? = null
        open val restDefault: Double? = null
        val graces = ArrayList<Chord>()
        val afterGraces = ArrayList<Chord>()
        private var graceWidth = 0.0
        private var afterWidth = 0.0
        private val gracePreps = ArrayList<ChordPrep>()
        private val afterPreps = ArrayList<ChordPrep>()
        abstract val baseLeft: Double
        abstract val baseRight: Double
        val leftExtent get() = baseLeft + graceWidth
        val rightExtent get() = baseRight + afterWidth

        /** Grace notes take their place (and their accidentals) before or after the main event. */
        fun measureGraces(clef: Clef, state: AccidentalState) {
            graces.forEach { g -> gracePreps += prepareChord(g, 0, clef, state, true, style.graceSize) }
            afterGraces.forEach { g -> afterPreps += prepareChord(g, 0, clef, state, true, style.graceSize) }
            graceWidth = gracePreps.sumOf { it.leftExtent + it.rightExtent + 0.25 }
            afterWidth = afterPreps.sumOf { it.leftExtent + it.rightExtent + 0.25 }
        }

        fun place(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction): ChordGeom? {
            var gx = x - baseLeft - graceWidth
            gracePreps.forEach { p ->
                gx += p.leftExtent
                p.drawAt(out, gx, measure, time, position)?.let { drawStemAndFlag(out, it); out.chordGeoms[it.chord.id] = it; it.notes.forEachIndexed { i, n -> out.noteGeoms[n.id] = it to i } }
                gx += p.rightExtent + 0.25
            }
            val main = drawAt(out, x, measure, time, position)
            var ax = x + baseRight + 0.25
            afterPreps.forEach { p ->
                ax += p.leftExtent
                p.drawAt(out, ax, measure, time, position)?.let { drawStemAndFlag(out, it); out.chordGeoms[it.chord.id] = it; it.notes.forEachIndexed { i, n -> out.noteGeoms[n.id] = it to i } }
                ax += p.rightExtent + 0.25
            }
            return main
        }

        abstract fun drawAt(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction): ChordGeom?
    }

    private fun prepareRest(r: Rest, voice: Int, multiVoice: Boolean) = object : Prepared() {
        val glyph = restGlyph(r.duration.type)
        override val restDefault: Double = (if (r.duration.type == DurationType.WHOLE) 1.0 else 2.0) + (if (!multiVoice) 0.0 else if (voice % 2 == 0) -1.0 else 1.0)
        override val baseLeft = 0.0
        override val baseRight = glyph.width + (if (r.duration.dots > 0) 0.4 + r.duration.dots * 0.5 else 0.0) + (if (Mark.BREATH in r.marks) 1.1 else 0.0)
        override fun drawAt(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction): ChordGeom? {
            out.eventX[r.id] = x
            out.eventRight[r.id] = x + glyph.width
            if (!r.visible) return null
            val y = restY ?: restDefault
            val shift = y - (if (r.duration.type == DurationType.WHOLE) 1.0 else 2.0)
            out.glyph(glyph, x, y, r.id)
            repeat(r.duration.dots) { d -> out.glyph(Glyph.AUGMENTATION_DOT, x + glyph.width + 0.3 + d * 0.5, y - 0.5, r.id) }
            restMarks(out, r, x, glyph.width, y - 1.5)
            out.hit(r.id, Box(x - 0.3, 0.5 + shift, x + baseRight + 0.3, 3.5 + shift), describe(measure, time, position, "${r.duration.spoken.removeSuffix(" note")} rest" + spokenMarks(r)), measure)
            return null
        }
    }

    private open inner class ChordPrep(
        val c: Chord,
        val notes: List<Note>,
        val steps: List<Int>,
        val stemUp: Boolean,
        val head: Glyph,
        val size: Double,
        val side: IntArray,
        val accColumns: Map<Int, Triple<Int, Glyph, Int>>,
        val accWidth: Double,
        val grace: Boolean,
        voiceIndex: Int = 0,
        val multiVoice: Boolean = false,
        val heads: List<Glyph> = List(notes.size) { head },
    ) : Prepared() {
        init { voice = voiceIndex }
        val w = head.width * size
        private val leftShift = if (side.any { it == -1 }) w else 0.0
        private val rightShift = if (side.any { it == 1 }) w else 0.0
        private val dotsWidth = if (c.duration.dots > 0) 0.4 + c.duration.dots * 0.5 else 0.0
        private val flagWidth = if (stemUp && c.duration.type.flags > 0) 1.1 * size else 0.0
        // Room for an arpeggio before, a breath mark after, and the widest syllable under it.
        private val lyricHalf = c.lyrics.maxOfOrNull { lyricWidth(it.text) / 2 + (if (it.continues) 0.5 else 0.0) } ?: 0.0
        override val baseLeft = max(accWidth + leftShift + (if (accWidth > 0) 0.1 else 0.0) + (if (Mark.ARPEGGIO in c.marks) 0.9 else 0.0), lyricHalf - w / 2)
        override val baseRight = max(w + rightShift + max(dotsWidth, flagWidth) + (if (Mark.BREATH in c.marks) 1.1 else 0.0), lyricHalf + w / 2 + 0.2)

        override fun drawAt(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction): ChordGeom {
            val ys = steps.map { 4.0 - it * 0.5 }
            val headX = notes.indices.map { i -> x + side[i] * w }
            val ext = EngravingDefaults.legerLineExtension * size
            val ledgerLeft = x - leftShift - ext
            val ledgerRight = x + w + rightShift + ext
            val low = steps.min(); val high = steps.max()
            var s = -2
            while (s >= low) { out.line(ledgerLeft, 4.0 - s * 0.5, ledgerRight, 4.0 - s * 0.5, EngravingDefaults.legerLineThickness, c.id); s -= 2 }
            s = 10
            while (s <= high) { out.line(ledgerLeft, 4.0 - s * 0.5, ledgerRight, 4.0 - s * 0.5, EngravingDefaults.legerLineThickness, c.id); s += 2 }
            notes.forEachIndexed { i, n -> out.glyph(heads[i], headX[i], ys[i], n.id, size) }

            var colX = x - leftShift - 0.12
            accColumns.values.groupBy { it.first }.toSortedMap().forEach { (_, list) ->
                val colWidth = list.maxOf { it.second.width } * size
                list.forEach { (_, g, i) -> out.glyph(g, colX - colWidth + (colWidth - g.width * size), ys[i], notes[i].id, size) }
                colX -= colWidth + 0.15
            }
            if (c.duration.dots > 0) {
                val dotX = x + w + rightShift + 0.3
                notes.indices.map { i -> if (steps[i] % 2 == 0) ys[i] - 0.5 else ys[i] }.distinct().forEach { dy ->
                    repeat(c.duration.dots) { d -> out.glyph(Glyph.AUGMENTATION_DOT, dotX + d * 0.5, dy, c.id, size) }
                }
            }
            out.eventX[c.id] = x
            out.eventRight[c.id] = x + w + rightShift
            val anchor = if (stemUp) head.anchor("stemUpSE") ?: Point(head.width, 0.17) else head.anchor("stemDownNW") ?: Point(0.0, -0.17)
            val t = EngravingDefaults.stemThickness * size
            val stemX = if (stemUp) x + anchor.x * size - t / 2 else x + anchor.x * size + t / 2
            val stemStart = if (stemUp) ys.max() - anchor.y * size else ys.min() - anchor.y * size
            val geom = ChordGeom(c, notes, ys, headX, x, w, size, stemUp, stemX, stemStart, grace, leftExtent, rightExtent, voice, multiVoice)
            val what = (if (grace) "grace note, " else c.duration.spoken + ", ") + notes.reversed().joinToString(", ") { it.pitch.spoken } + spokenMarks(c) +
                c.lyrics.joinToString("") { ", lyric \"${it.text}${if (it.continues) "-" else ""}\"" } + (if (voice > 0) ", voice ${voice + 1}" else "")
            out.hit(c.id, geom.box, describe(measure, time, position, what), measure)
            geom.onBoxChange = { b -> out.updateHit(c.id, b) }
            return geom
        }
    }

    private fun prepareChord(c: Chord, voice: Int, clef: Clef, state: AccidentalState, stemUp: Boolean, size: Double = 1.0, multiVoice: Boolean = false, drums: Boolean = false): ChordPrep {
        val notes = c.sorted
        // Drums sit where the drum map puts them, with its noteheads (x for cymbals and hi-hat).
        val steps = notes.map { n -> (if (drums) DrumMap.sound(n.pitch.midi)?.step else null) ?: clef.staffStep(n.pitch) }
        val up = if (c.grace != null) true else stemUp
        val head = noteheadGlyph(c.duration.type)
        val heads = notes.map { n -> if (drums) drumHead(DrumMap.sound(n.pitch.midi)?.head, head) else head }
        val side = IntArray(notes.size)
        val order = if (up) notes.indices else notes.indices.reversed()
        var prev: Int? = null
        for (i in order) {
            val p = prev
            if (p != null && abs(steps[i] - steps[p]) == 1 && side[p] == 0) side[i] = if (up) 1 else -1
            prev = i
        }
        val shown = notes.map { n -> state.accidentalFor(n) }
        val columns = AccidentalColumns.place(steps.zip(shown).mapIndexedNotNull { i, (s, a) -> a?.let { Triple(i, s, it) } })
        val accWidth = if (columns.isEmpty()) 0.0 else columns.values.groupBy { it.first }.entries.sumOf { (_, list) -> list.maxOf { it.second.width } * size + 0.15 }
        return ChordPrep(c, notes, steps, up, head, size, side, columns, accWidth, c.grace != null, voice, multiVoice, heads)
    }

    private fun describe(measure: Int, time: TimeSignature, position: Fraction, what: String): String {
        val beatLen = Fraction.of(1, time.denominator)
        val beat = position / beatLen
        val beatText = if (beat.den == 1L) "${beat.num + 1}" else "%.2f".format(java.util.Locale.ROOT, beat.num.toDouble() / beat.den + 1).trimEnd('0').trimEnd('.')
        return "Measure ${measure + 1}, beat $beatText, $what"
    }

    // ================================================================ signatures and barlines

    private fun drawClef(out: Builder, clef: Clef, x: Double, size: Double = 1.0): Double {
        val glyph = when (clef) {
            Clef.TREBLE -> Glyph.G_CLEF
            Clef.TREBLE_8VB -> Glyph.G_CLEF8VB
            Clef.TREBLE_8VA -> Glyph.G_CLEF8VA
            Clef.BASS -> Glyph.F_CLEF
            Clef.BASS_8VB -> Glyph.F_CLEF8VB
            Clef.ALTO, Clef.TENOR -> Glyph.C_CLEF
            Clef.PERCUSSION -> Glyph.UNPITCHED_PERCUSSION_CLEF1
            Clef.TAB -> Glyph._6STRING_TAB_CLEF
        }
        val y = when (clef) {
            Clef.PERCUSSION, Clef.TAB -> 2.0
            else -> 4.0 - (clef.line - 1)
        }
        out.glyph(glyph, x, y, null, size)
        return x + glyph.width * size
    }

    /**
     * A key signature. At a change, accidentals of the [previous] key that no longer apply are
     * cancelled with naturals first (all of them when sharps turn to flats or back).
     */
    private fun drawKey(out: Builder, key: KeySignature, clef: Clef, startX: Double, previous: KeySignature? = null): Double {
        if (clef == Clef.PERCUSSION || clef == Clef.TAB) return startX
        var x = startX
        if (previous != null && previous.fifths != 0 && previous != key) {
            val sameSide = previous.fifths * key.fifths > 0
            val cancelled = KeyPositions.steps(previous.fifths > 0, clef).take(abs(previous.fifths)).drop(if (sameSide) abs(key.fifths) else 0)
            cancelled.forEach { s ->
                out.glyph(Glyph.ACCIDENTAL_NATURAL, x, 4.0 - s * 0.5, null)
                x += Glyph.ACCIDENTAL_NATURAL.width + 0.08
            }
            if (cancelled.isNotEmpty()) x += 0.4
        }
        if (key.fifths == 0) return if (x > startX) x + 0.2 else startX
        val positions = KeyPositions.steps(key.fifths > 0, clef).take(abs(key.fifths))
        val glyph = if (key.fifths > 0) Glyph.ACCIDENTAL_SHARP else Glyph.ACCIDENTAL_FLAT
        positions.forEach { s ->
            out.glyph(glyph, x, 4.0 - s * 0.5, null)
            x += glyph.width + 0.08
        }
        return x + 0.6
    }

    private fun drawTime(out: Builder, time: TimeSignature, x: Double): Double = when (time.symbol) {
        TimeSymbol.COMMON -> { out.glyph(Glyph.TIME_SIG_COMMON, x, 2.0, null); x + Glyph.TIME_SIG_COMMON.width }
        TimeSymbol.CUT -> { out.glyph(Glyph.TIME_SIG_CUT_COMMON, x, 2.0, null); x + Glyph.TIME_SIG_CUT_COMMON.width }
        TimeSymbol.NORMAL -> {
            val top = time.numerators.flatMapIndexed { i, n -> (if (i > 0) listOf(Glyph.TIME_SIG_PLUS) else emptyList()) + digits(n) }
            val bottom = digits(time.denominator)
            val topW = top.sumOf { it.width }
            val bottomW = bottom.sumOf { it.width }
            val width = max(topW, bottomW)
            var tx = x + (width - topW) / 2
            top.forEach { out.glyph(it, tx, 1.0, null); tx += it.width }
            var bx = x + (width - bottomW) / 2
            bottom.forEach { out.glyph(it, bx, 3.0, null); bx += it.width }
            x + width
        }
    }

    private fun drawBarline(out: Builder, type: Barline, x: Double): Double {
        val thin = EngravingDefaults.thinBarlineThickness
        val thick = EngravingDefaults.thickBarlineThickness
        val sep = EngravingDefaults.barlineSeparation
        return when (type) {
            Barline.FINAL -> {
                out.line(x, 0.0, x, 4.0, thin, null)
                val tx = x + thin / 2 + sep + thick / 2
                out.line(tx, 0.0, tx, 4.0, thick, null)
                tx + thick / 2
            }
            Barline.DOUBLE -> {
                out.line(x, 0.0, x, 4.0, thin, null)
                out.line(x + sep + thin, 0.0, x + sep + thin, 4.0, thin, null)
                x + sep + thin * 1.5
            }
            Barline.NONE -> x
            Barline.DASHED -> {
                var y = 0.0
                while (y < 4.0) { out.line(x, y, x, min(y + 0.5, 4.0), thin, null); y += 0.8 }
                x + thin / 2
            }
            Barline.REPEAT_END, Barline.REPEAT_BOTH -> {
                // Dots, thin, thick (and for back-to-back repeats, the start-repeat mirror after it).
                repeatDots(out, x - 0.1)
                val thinX = x + 0.4 + 0.4
                out.line(thinX, 0.0, thinX, 4.0, thin, null)
                val tx = thinX + thin / 2 + sep + thick / 2
                out.line(tx, 0.0, tx, 4.0, thick, null)
                if (type == Barline.REPEAT_BOTH) drawStartRepeat(out, tx + thick / 2, withThick = false) else tx + thick / 2
            }
            else -> { out.line(x, 0.0, x, 4.0, thin, null); x + thin / 2 }
        }
    }

    /** Thick, thin, then the two dots that open a repeated section; returns where the music may start. */
    private fun drawStartRepeat(out: Builder, x: Double, withThick: Boolean = true): Double {
        val thin = EngravingDefaults.thinBarlineThickness
        val thick = EngravingDefaults.thickBarlineThickness
        val sep = EngravingDefaults.barlineSeparation
        var at = x
        if (withThick) { out.line(at + thick / 2, 0.0, at + thick / 2, 4.0, thick, null); at += thick + sep }
        else at += sep
        out.line(at + thin / 2, 0.0, at + thin / 2, 4.0, thin, null)
        at += thin + 0.35
        repeatDots(out, at)
        return at + Glyph.REPEAT_DOT.width + 0.6
    }

    private fun repeatDots(out: Builder, x: Double) {
        out.glyph(Glyph.REPEAT_DOT, x, 1.5, null)
        out.glyph(Glyph.REPEAT_DOT, x, 2.5, null)
    }

    // ================================================================ glyph choices

    private fun digits(n: Int): List<Glyph> = n.toString().map { Glyph.valueOf("TIME_SIG$it") }

    private fun drumHead(h: DrumHead?, normal: Glyph) = when (h) {
        DrumHead.X -> Glyph.NOTEHEAD_XBLACK
        DrumHead.CIRCLE_X -> Glyph.NOTEHEAD_CIRCLE_X
        DrumHead.DIAMOND -> Glyph.NOTEHEAD_DIAMOND_BLACK
        DrumHead.TRIANGLE -> Glyph.NOTEHEAD_TRIANGLE_UP_BLACK
        else -> normal
    }

    private fun noteheadGlyph(t: DurationType) = when (t) {
        DurationType.BREVE -> Glyph.NOTEHEAD_DOUBLE_WHOLE
        DurationType.WHOLE -> Glyph.NOTEHEAD_WHOLE
        DurationType.HALF -> Glyph.NOTEHEAD_HALF
        else -> Glyph.NOTEHEAD_BLACK
    }

    private fun restGlyph(t: DurationType) = when (t) {
        DurationType.BREVE -> Glyph.REST_DOUBLE_WHOLE
        DurationType.WHOLE -> Glyph.REST_WHOLE
        DurationType.HALF -> Glyph.REST_HALF
        DurationType.QUARTER -> Glyph.REST_QUARTER
        DurationType.EIGHTH -> Glyph.REST8TH
        DurationType.N16 -> Glyph.REST16TH
        DurationType.N32 -> Glyph.REST32ND
        DurationType.N64 -> Glyph.REST64TH
        DurationType.N128 -> Glyph.REST128TH
    }

    private fun flagGlyph(t: DurationType, up: Boolean): Glyph? = when (t) {
        DurationType.EIGHTH -> if (up) Glyph.FLAG8TH_UP else Glyph.FLAG8TH_DOWN
        DurationType.N16 -> if (up) Glyph.FLAG16TH_UP else Glyph.FLAG16TH_DOWN
        DurationType.N32 -> if (up) Glyph.FLAG32ND_UP else Glyph.FLAG32ND_DOWN
        DurationType.N64 -> if (up) Glyph.FLAG64TH_UP else Glyph.FLAG64TH_DOWN
        DurationType.N128 -> if (up) Glyph.FLAG128TH_UP else Glyph.FLAG128TH_DOWN
        else -> null
    }

    companion object {
        private val NO_TEMPO = Tempo(100, text = "\u0000")

        /** Clefs changing mid-score are drawn smaller. */
        const val CHANGE_SIZE = 0.8

        /** Lyrics, in spaces per em, and how wide a syllable is (IBM Plex Mono: 0.6 em per character). */
        const val LYRIC_SIZE = 1.7
        fun lyricWidth(text: String) = text.length * LYRIC_SIZE * 0.6

        fun metGlyph(t: DurationType) = when (t) {
            DurationType.BREVE, DurationType.WHOLE -> Glyph.MET_NOTE_WHOLE
            DurationType.HALF -> Glyph.MET_NOTE_HALF_UP
            DurationType.QUARTER -> Glyph.MET_NOTE_QUARTER_UP
            DurationType.EIGHTH -> Glyph.MET_NOTE8TH_UP
            DurationType.N16 -> Glyph.MET_NOTE16TH_UP
            DurationType.N32 -> Glyph.MET_NOTE32ND_UP
            DurationType.N64 -> Glyph.MET_NOTE64TH_UP
            DurationType.N128 -> Glyph.MET_NOTE128TH_UP
        }

        fun accidentalGlyph(alter: Int) = when (alter) {
            -2 -> Glyph.ACCIDENTAL_DOUBLE_FLAT
            -1 -> Glyph.ACCIDENTAL_FLAT
            1 -> Glyph.ACCIDENTAL_SHARP
            2 -> Glyph.ACCIDENTAL_DOUBLE_SHARP
            else -> Glyph.ACCIDENTAL_NATURAL
        }

        fun inkBox(d: Drawable): Box? = when (d) {
            is GlyphItem -> d.bounds
            is LineItem -> Box(min(d.x1, d.x2), min(d.y1, d.y2), max(d.x1, d.x2), max(d.y1, d.y2))
            is PolygonItem -> Box(d.points.minOf { it.first }, d.points.minOf { it.second }, d.points.maxOf { it.first }, d.points.maxOf { it.second })
            is CurveItem -> Box(min(d.x1, d.x2), min(min(d.y1, d.y2), min(d.y1, d.y2) + d.height * 0.75), max(d.x1, d.x2), max(max(d.y1, d.y2), max(d.y1, d.y2) + d.height * 0.75))
            is TextItem -> Box(d.x, d.y - d.size * 0.75, d.x + d.text.length * d.size * 0.6, d.y + d.size * 0.25)
        }
    }

    // ================================================================ output

    /** A placed chord: everything later passes need (stems, beams, ties, slurs, hit box). */
    internal class ChordGeom(
        val chord: Chord,
        val notes: List<Note>,
        val ys: List<Double>,
        val headX: List<Double>,
        val x: Double,
        val w: Double,
        val size: Double,
        val stemUp: Boolean,
        val stemX: Double,
        val stemStart: Double,
        val grace: Boolean,
        private val left: Double,
        private val right: Double,
        val voice: Int = 0,
        val multiVoice: Boolean = false,
    ) {
        var stemEnd: Double = if (stemUp) ys.min() else ys.max()
        var onBoxChange: (Box) -> Unit = {}
        var box: Box = Box(x - left, ys.min() - 0.5, x + right, ys.max() + 0.5).expand(0.2)
            private set

        /** This chord moved [dx] to the right (a cached bar placed further along the line). */
        fun shifted(dx: Double): ChordGeom {
            val g = ChordGeom(chord, notes, ys, headX.map { it + dx }, x + dx, w, size, stemUp, stemX + dx, stemStart, grace, left, right, voice, multiVoice)
            g.stemEnd = stemEnd
            g.box = box.offset(dx, 0.0)
            return g
        }

        fun updateBox(extraBeams: Double = 0.0) {
            val top = min(ys.min() - 0.5, stemEnd - (if (stemUp) extraBeams + 0.3 else 0.0))
            val bottom = max(ys.max() + 0.5, stemEnd + (if (!stemUp) extraBeams + 0.3 else 0.0))
            box = Box(x - left, top, x + right, bottom).expand(0.2)
            onBoxChange(box)
        }
    }

    internal class Builder {
        val items = ArrayList<Drawable>()
        val hits = ArrayList<HitTarget>()
        val columns = ArrayList<ColumnX>()
        val tempos = ArrayList<Pair<Tempo, Double>>()
        val chordGeoms = LinkedHashMap<ElementId, ChordGeom>()
        val noteGeoms = HashMap<ElementId, Pair<ChordGeom, Int>>()
        val eventX = HashMap<ElementId, Double>()
        val eventRight = HashMap<ElementId, Double>()
        val beams = HashMap<ElementId, BeamInfo>()
        /** How far above and below the notes each chord's articulations reach (slurs go outside them). */
        val markExtents = HashMap<ElementId, Pair<Double, Double>>()
        /** Notes to colour (out of range), and cross-staff chords with the staff they move to. */
        val tints = HashMap<ElementId, Tint>()
        val crossStaff = HashMap<ElementId, Int>()

        fun glyph(g: Glyph, x: Double, y: Double, owner: ElementId?, size: Double = 1.0) { items += GlyphItem(g, x, y, size, owner) }
        fun line(x1: Double, y1: Double, x2: Double, y2: Double, t: Double, owner: ElementId?) { items += LineItem(x1, y1, x2, y2, t, owner) }
        fun text(s: String, x: Double, y: Double, size: Double, face: TextFace) { items += TextItem(s, x, y, size, face) }
        fun hit(id: ElementId, box: Box, description: String, measure: Int) { hits += HitTarget(id, box, description, measure) }
        fun updateHit(id: ElementId, box: Box) {
            val i = hits.indexOfFirst { it.id == id }
            if (i >= 0) hits[i] = hits[i].copy(box = box)
        }

        /**
         * Tempo mark at [x]: words, then the beat note and "= bpm". It sits above the highest ink
         * under it (high notes, ledger lines, beams), and never lower than just above the staff.
         */
        private fun placeTempo(tempo: Tempo, x: Double) {
            if (tempo.text == "\u0000") return
            val size = 1.8
            val charW = size * 0.62 // IBM Plex Mono advances 0.6 em per character
            val wordsW = if (tempo.text.isBlank()) 0.0 else tempo.text.length * charW + 0.9
            val note = metGlyph(tempo.beat.type)
            val width = wordsW + note.width * 0.85 + tempo.beat.dots * 0.6 + (tempo.bpm.toString().length + 3) * charW
            val inkTop = items.mapNotNull { inkBox(it) }.filter { it.right > x - 0.5 && it.left < x + width + 0.5 }.minOfOrNull { it.top } ?: 0.0
            val baseline = minOf(-1.6, inkTop - 1.2)
            var tx = x
            if (tempo.text.isNotBlank()) { text(tempo.text, tx, baseline, size, TextFace.PLAIN_BOLD); tx += wordsW }
            glyph(note, tx, baseline - 0.2, null, size = 0.85)
            tx += note.width * 0.85
            repeat(tempo.beat.dots) { glyph(Glyph.MET_AUGMENTATION_DOT, tx + 0.2, baseline - 0.2, null, size = 0.85); tx += 0.6 }
            text(" = ${tempo.bpm}", tx, baseline, size, TextFace.PLAIN)
        }

        fun build(staffLines: List<LineItem>, spans: List<MeasureSpan>, width: Double): SystemLayout {
            tempos.forEach { (t, x) -> placeTempo(t, x) }
            var top = 0.0
            var bottom = 4.0
            items.forEach { d ->
                when (d) {
                    is TextItem -> { top = min(top, d.y - d.size); bottom = max(bottom, d.y + d.size * 0.3) }
                    else -> inkBox(d)?.let { top = min(top, it.top); bottom = max(bottom, it.bottom) }
                }
            }
            return SystemLayout(staffLines + items, hits, spans, width, columns.toList(), top, bottom)
        }
    }
}

/**
 * Which notes need an accidental: the key's alterations apply to every octave; an accidental
 * applies to that letter and octave until the end of the bar.
 */
internal class AccidentalState(private val key: KeySignature, private val silent: Boolean = false) {
    private val inBar = HashMap<Pair<Int, Int>, Int>()

    fun accidentalFor(n: Note): Glyph? {
        if (silent) return null
        val p = n.pitch
        val slot = p.step.index to p.octave
        val current = inBar[slot] ?: key.alterFor(p.step)
        inBar[slot] = p.alter
        return if (p.alter != current || n.courtesy) StaffLayout.accidentalGlyph(p.alter) else null
    }
}

/**
 * Stacks a chord's accidentals into columns so none collide: placed outermost-first in zig-zag
 * order (top, bottom, next from top, …), each into the nearest column where it clears the
 * others by at least six staff steps (a sixth).
 */
internal object AccidentalColumns {
    fun place(accs: List<Triple<Int, Int, Glyph>>): Map<Int, Triple<Int, Glyph, Int>> {
        if (accs.isEmpty()) return emptyMap()
        val byStep = accs.sortedByDescending { it.second }
        val order = ArrayList<Triple<Int, Int, Glyph>>()
        var lo = 0; var hi = byStep.size - 1; var top = true
        while (lo <= hi) { order += if (top) byStep[lo++] else byStep[hi--]; top = !top }
        val columns = ArrayList<MutableList<Int>>()
        val result = HashMap<Int, Triple<Int, Glyph, Int>>()
        order.forEach { (i, step, glyph) ->
            val col = columns.indexOfFirst { c -> c.all { abs(it - step) >= 6 } }.let { if (it >= 0) it else { columns += ArrayList<Int>(); columns.size - 1 } }
            columns[col] += step
            result[i] = Triple(col, glyph, i)
        }
        return result
    }
}

/** Key signature accidental positions (staff steps from the bottom line) per clef. */
internal object KeyPositions {
    private val trebleSharps = listOf(8, 5, 9, 6, 3, 7, 4)
    private val trebleFlats = listOf(4, 7, 3, 6, 2, 5, 1)
    private val tenorSharps = listOf(2, 6, 3, 7, 4, 8, 5)
    private val tenorFlats = listOf(5, 8, 4, 7, 3, 6, 2)

    fun steps(sharps: Boolean, clef: Clef): List<Int> = when (clef) {
        Clef.TENOR -> if (sharps) tenorSharps else tenorFlats
        Clef.BASS, Clef.BASS_8VB -> (if (sharps) trebleSharps else trebleFlats).map { it - 2 }
        Clef.ALTO -> (if (sharps) trebleSharps else trebleFlats).map { it - 1 }
        else -> if (sharps) trebleSharps else trebleFlats
    }
}

/** Where guitar-style tablature plays each note: string (0 = highest) and fret. */
object Tabs {
    /**
     * Frets for a chord's notes ([midis]): highest note first, each on the highest free string
     * that can reach it, preferring low frets. Notes no string can play are left out.
     */
    fun frets(midis: List<Int>, tab: Tablature, maxFret: Int = 24): List<Pair<Int, Int>> {
        val open = tab.strings.map { it.midi + tab.capo }
        val used = HashSet<Int>()
        val out = ArrayList<Pair<Int, Int>>()
        midis.sortedDescending().forEach { midi ->
            val choice = open.indices.filter { it !in used && midi - open[it] in 0..maxFret }.minByOrNull { midi - open[it] }
            if (choice != null) { used += choice; out += choice to (midi - open[choice] + tab.capo) }
        }
        return out
    }
}

/** About 50 MB of laid-out lines (drawing items and tap targets): every line of a big orchestral score in page view. */
private const val LINE_ITEM_BUDGET = 150_000L
/** About 40 MB of laid-out bars, counted one per staff: every bar of a 200-bar orchestral score, with room to spare. */
private const val STAFF_BAR_BUDGET = 6_000L
/** Bar widths at the stretches line breaking tries. */
private const val WIDTH_BUDGET = 4_000L

/** A least-recently-used cache that evicts by total [weight] rather than entry count. */
internal class BudgetCache<K, V>(private val budget: Long, private val weight: (V) -> Int) {
    private val map = LinkedHashMap<K, V>(64, 0.75f, true)
    private var total = 0L

    operator fun get(key: K): V? = map[key]

    operator fun set(key: K, value: V) {
        map.put(key, value)?.let { total -= weight(it) }
        total += weight(value)
        val it = map.entries.iterator()
        // Keep at least the newest entry, whatever it weighs.
        while (total > budget && map.size > 1 && it.hasNext()) {
            val e = it.next()
            if (e.key == key) continue
            total -= weight(e.value)
            it.remove()
        }
    }

    fun clear() { map.clear(); total = 0 }
}

private const val NAME_SIZE = 1.7

/** The name shown at the start of a line for each part: none for a part on its own, short after the first line. */
private fun staffNames(partsShown: List<Part>, from: Int): Map<ElementId, String> {
    return partsShown.associate { p -> p.id to (if (partsShown.size == 1) "" else if (from == 0) p.name else p.abbreviation.ifBlank { p.name }) }
}

/** Room at the start of a line for the names and the brace or bracket. */
private fun nameIndent(names: Map<ElementId, String>): Double {
    val longest = names.values.maxOfOrNull { it.length } ?: 0
    return (if (longest > 0) longest * NAME_SIZE * 0.6 + 1.2 else 0.0) + 2.4
}
/** Continuous view's segment length in bars (scores up to twice this are one segment). */
private const val SEGMENT_BARS = 8
/** Bars measured while justifying a line, counted one per staff (a few lines' worth of a big score). */
private const val RECENT_BUDGET = 800L
