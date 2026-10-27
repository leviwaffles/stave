package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.EngravingDefaults
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.engrave.smufl.Point
import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Mark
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

    /**
     * Lays out bars [from]..[to] as one system. A system starting after bar 1 opens with the clef
     * and key in force (and a time signature only if it changes there); one ending before the last
     * bar closes with courtesy signatures for changes in the next bar. [stretch] widens the note
     * spacing (justifying a line in page view); continuous view uses the whole score at 1.0.
     */
    fun layout(
        score: Score,
        staff: Staff = score.parts.first().staves.first(),
        from: Int = 0,
        to: Int = score.measureCount - 1,
        stretch: Double = 1.0,
    ): SystemLayout {
        // A whole line comes from the cache when nothing it shows has changed (page view after an
        // edit re-lays out only the line that was edited, and lines whose breaks moved).
        val key = SystemKey(
            from, to, stretch, staff.measures.subList(from, to + 1), score.measures.subList(from, minOf(to + 2, score.measureCount)),
            (from..minOf(to + 1, score.measureCount - 1)).map { staff.clefAt(it) },
            score.keyAt(from), score.timeAt(from), score.tempoAt(from), score.spanners, score.markings, to + 1 < score.measureCount,
        )
        synchronized(systems) { systems[key] }?.let { return it }
        return layoutSystem(score, staff, from, to, stretch).also { synchronized(systems) { systems[key] = it } }
    }

    private data class SystemKey(
        val from: Int, val to: Int, val stretch: Double,
        val content: List<MeasureContent>, val infos: List<MeasureInfo>, val clefs: List<Clef>,
        val key: KeySignature, val time: TimeSignature, val tempo: Tempo?,
        val spanners: List<Spanner>, val markings: List<Marking>, val hasNext: Boolean,
    )

    private val systems = object : LinkedHashMap<SystemKey, SystemLayout>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SystemKey, SystemLayout>?) = size > 300
    }

    private fun layoutSystem(score: Score, staff: Staff, from: Int, to: Int, stretch: Double): SystemLayout {
        val out = Builder()
        var x = 0.6

        val clef = staff.clefAt(from)
        x = drawClef(out, clef, x) + 1.0
        x = drawKey(out, score.keyAt(from), clef, x)
        val openingTime = if (from == 0) score.timeAt(0) else score.measures[from].time
        if (openingTime != null) x = drawTime(out, openingTime, x) + 0.4
        val openingTempo = if (from == 0) score.tempoAt(0) ?: NO_TEMPO else score.measures[from].tempo
        openingTempo?.let { out.tempos += it to (x + style.barStart) }

        val spans = ArrayList<MeasureSpan>()
        for (m in from..to) {
            val info = score.measures[m]
            val start = x
            if (m > from && staff.clefAt(m) != staff.clefAt(m - 1)) x = drawClef(out, staff.clefAt(m), x + 0.5, CHANGE_SIZE) + 0.3
            if (m > from && info.key != null) x = drawKey(out, info.key!!, staff.clefAt(m), x + 0.8, previous = score.keyAt(m - 1))
            if (m > from && info.time != null) x = drawTime(out, info.time!!, x + 0.8)
            if (info.startRepeat) x = drawStartRepeat(out, x + if (m == from) 0.6 else 0.0) - 0.6
            if (m > from && info.tempo != null) out.tempos += info.tempo!! to (x + style.barStart)
            val contentLeft = x
            x = placeMeasure(out, score, staff, m, x, stretch)
            // At the end of a line, a clef changing in the next bar is announced before the bar line.
            if (m == to && m + 1 < score.measureCount && staff.clefAt(m + 1) != clef(staff, m)) {
                x = drawClef(out, staff.clefAt(m + 1), x, CHANGE_SIZE) + 0.4
            }
            val contentRight = x
            x = drawBarline(out, info.endBarline, x)
            spans += MeasureSpan(m, start, x, contentLeft, contentRight)
        }
        // Courtesy key and time signatures after the last bar line of a line.
        if (to + 1 < score.measureCount) {
            val next = score.measures[to + 1]
            if (next.key != null) x = drawKey(out, next.key!!, staff.clefAt(to + 1), x + 0.8, previous = score.keyAt(to)) - 0.4
            if (next.time != null) x = drawTime(out, next.time!!, x + 0.8)
        }
        drawTiesAndSlurs(out, score, from..to, spans)
        Notations(out, score, staff, spans, from..to).draw()
        val width = x + 0.2
        val t = EngravingDefaults.staffLineThickness
        val lines = (0 until 5).map { LineItem(0.0, it.toDouble(), width - 0.2, it.toDouble(), t) }
        return out.build(lines, spans, width)
    }

    private fun clef(staff: Staff, m: Int) = staff.clefAt(m)

    /**
     * For line breaking: each bar's width at normal spacing (with any clef, key or time change at
     * its start, and its bar line), how much it grows per unit of extra stretch, and how much of it
     * is those changes. Bars come from the cache, so this is cheap.
     */
    fun barWidths(score: Score, staff: Staff): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val n = score.measureCount
        val natural = DoubleArray(n); val flex = DoubleArray(n); val lead = DoubleArray(n)
        val scratch = Builder()
        for (m in 0 until n) {
            val info = score.measures[m]
            var x = 0.0
            if (m > 0 && staff.clefAt(m) != staff.clefAt(m - 1)) x = drawClef(scratch, staff.clefAt(m), x + 0.5, CHANGE_SIZE) + 0.3
            if (m > 0 && info.key != null) x = drawKey(scratch, info.key!!, staff.clefAt(m), x + 0.8, previous = score.keyAt(m - 1))
            if (m > 0 && info.time != null) x = drawTime(scratch, info.time!!, x + 0.8)
            if (info.startRepeat) x = drawStartRepeat(scratch, x) - 0.6
            lead[m] = x
            val one = barBlock(score, staff, m, 1.0).width
            val two = barBlock(score, staff, m, 2.0).width
            val bar = drawBarline(scratch, info.endBarline, 0.0)
            natural[m] = x + one + bar
            flex[m] = max(0.5, two - one)
            scratch.items.clear()
        }
        return Triple(natural, flex, lead)
    }

    /** How wide the clef, key and time at the start of a line beginning at bar [m] are. */
    fun headerWidth(score: Score, staff: Staff, m: Int): Double {
        val out = Builder()
        var x = drawClef(out, staff.clefAt(m), 0.6) + 1.0
        x = drawKey(out, score.keyAt(m), staff.clefAt(m), x)
        val time = if (m == 0) score.timeAt(0) else score.measures[m].time
        if (time != null) x = drawTime(out, time, x) + 0.4
        return x
    }

    // ================================================================ cached bars

    /** Everything one bar's layout produced, drawn as if the bar started at x = 0. */
    private class MeasureBlock(
        val width: Double,
        val items: List<Drawable>,
        val hits: List<HitTarget>,
        val columns: List<ColumnX>,
        val chords: List<ChordGeom>,
        val eventX: Map<ElementId, Double>,
        val eventRight: Map<ElementId, Double>,
        val marks: Map<ElementId, Pair<Double, Double>>,
    )

    /** What a bar's layout depends on; scores share unchanged bars, so these compare quickly. */
    private data class MeasureKey(
        val measure: Int,
        val content: MeasureContent,
        val length: Fraction,
        val time: TimeSignature,
        val clef: Clef,
        val key: KeySignature,
        val stretch: Double,
    )

    private val blocks = object : LinkedHashMap<MeasureKey, MeasureBlock>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MeasureKey, MeasureBlock>?) = size > 4_000
    }

    /**
     * One bar at [x]: laid out once (at x = 0) and then reused, shifted into place, for as long as
     * the bar and its context don't change. This is what keeps layout after an edit fast.
     */
    private fun barBlock(score: Score, staff: Staff, m: Int, stretch: Double): MeasureBlock {
        val key = MeasureKey(m, staff.measures[m], score.lengthOf(m), score.timeAt(m), staff.clefAt(m), score.keyAt(m), stretch)
        return synchronized(blocks) { blocks[key] } ?: run {
            val b = Builder()
            val width = layoutMeasure(b, score, staff, m, 0.0, stretch)
            MeasureBlock(width, b.items.toList(), b.hits.toList(), b.columns.toList(), b.chordGeoms.values.toList(), HashMap(b.eventX), HashMap(b.eventRight), HashMap(b.markExtents))
                .also { synchronized(blocks) { blocks[key] = it } }
        }
    }

    private fun placeMeasure(out: Builder, score: Score, staff: Staff, m: Int, x: Double, stretch: Double): Double {
        val block = barBlock(score, staff, m, stretch)
        block.items.forEach { out.items += it.shifted(x) }
        block.hits.forEach { out.hits += it.copy(box = it.box.offset(x, 0.0)) }
        block.columns.forEach { out.columns += it.copy(x = it.x + x) }
        block.chords.forEach { g ->
            val moved = g.shifted(x)
            out.chordGeoms[moved.chord.id] = moved
            moved.notes.forEachIndexed { i, n -> out.noteGeoms[n.id] = moved to i }
        }
        block.eventX.forEach { (id, v) -> out.eventX[id] = v + x }
        block.eventRight.forEach { (id, v) -> out.eventRight[id] = v + x }
        out.markExtents.putAll(block.marks)
        return x + block.width
    }

    // ================================================================ one bar

    private class Column(val position: Fraction) {
        val events = ArrayList<Prepared>()
        val leftExtent get() = events.maxOfOrNull { it.leftExtent } ?: 0.0
        val rightExtent get() = events.maxOfOrNull { it.rightExtent + it.dx } ?: 1.2
    }

    private fun layoutMeasure(out: Builder, score: Score, staff: Staff, m: Int, startX: Double, stretch: Double = 1.0): Double {
        val content = staff.measures[m]
        val length = score.lengthOf(m)
        val time = score.timeAt(m)
        val clef = staff.clefAt(m)
        val key = score.keyAt(m)
        val multiVoice = content.voices.count { v -> v.events.any { !(it is Rest && !it.visible) } } > 1

        // A bar holding one whole-bar rest is a fixed width with the rest centred.
        val visible = content.voices.flatMap { it.events }.filter { !(it is Rest && !it.visible) }
        if (visible.size == 1 && visible[0] is Rest && visible[0].duration.length == length) {
            val rest = visible[0] as Rest
            val width = 7.0 * stretch
            val glyph = if (length >= Fraction.whole(2)) Glyph.REST_DOUBLE_WHOLE else Glyph.REST_WHOLE
            val gx = startX + width / 2 - glyph.width / 2
            out.glyph(glyph, gx, if (glyph == Glyph.REST_WHOLE) 1.0 else 2.0, rest.id)
            restMarks(out, rest, gx, glyph.width, 1.0)
            out.hit(rest.id, Box(gx - 0.3, 0.6, gx + glyph.width + 0.3, 2.6), "Measure ${m + 1}, ${if (length == Fraction.ONE) "whole" else "full"} bar rest" + spokenMarks(rest), m)
            out.columns += ColumnX(m, Fraction.ZERO, startX + style.barStart)
            out.eventX[rest.id] = gx
            out.eventRight[rest.id] = gx + glyph.width
            return startX + width
        }

        // 1. Rhythm only: beam groups and stem directions, per voice.
        val stemOf = HashMap<ElementId, Boolean>()
        val beamGroups = ArrayList<List<Chord>>()
        content.voices.forEachIndexed { v, voice ->
            beamGroupsOf(voice.timed(), time).forEach { group ->
                // A stem direction set by hand on any chord of the group wins.
                val up = group.firstOrNull { it.stem != StemDirection.AUTO }?.let { it.stem == StemDirection.UP }
                    ?: if (multiVoice) v % 2 == 0 else groupStemUp(group, clef)
                group.forEach { stemOf[it.id] = up }
                if (group.size >= 2) beamGroups += group
            }
        }

        // 2. Columns: each distinct onset across voices; grace notes ride with the next note.
        val alterations = AccidentalState(key)
        val columns = sortedMapOf<Fraction, Column>()
        val geoms = ArrayList<ChordGeom>()
        content.voices.forEachIndexed { v, voice ->
            val pendingGrace = ArrayList<Chord>()
            var lastPrepared: Prepared? = null
            voice.timed().forEach { (pos, e) ->
                if (e is Chord && e.grace == GraceType.AFTER) { lastPrepared?.afterGraces?.add(e); return@forEach }
                if (e is Chord && e.grace != null) { pendingGrace += e; return@forEach }
                val prep = when (e) {
                    is Rest -> prepareRest(e, v, multiVoice)
                    is Chord -> prepareChord(e, v, clef, alterations, stemOf[e.id] ?: autoStem(e, clef, multiVoice, v), multiVoice = multiVoice)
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

        // 3. Space and place.
        val ordered = columns.values.toList()
        var x = startX + style.barStart
        ordered.forEachIndexed { i, col ->
            x += col.leftExtent
            out.columns += ColumnX(m, col.position, x)
            col.events.forEach { prep -> prep.place(out, x + prep.dx, m, time, col.position)?.let { geoms += it } }
            val next = ordered.getOrNull(i + 1)
            val ideal = spaceFor((next?.position ?: length) - col.position) * stretch
            val minimum = col.rightExtent + (next?.leftExtent ?: 0.0) + style.minNoteGap
            x += max(ideal, minimum) - (next?.leftExtent ?: 0.0)
        }

        // 4. Stems, flags and beams from the placed notes.
        val byId = geoms.associateBy { it.chord.id }
        val beamed = HashSet<ElementId>()
        beamGroups.forEach { group ->
            val gs = group.mapNotNull { byId[it.id] }
            if (gs.size >= 2) { drawBeamGroup(out, gs); gs.forEach { beamed += it.chord.id } }
        }
        geoms.filter { it.chord.id !in beamed && it.chord.duration.type.hasStem }.forEach { drawStemAndFlag(out, it) }
        geoms.forEach { out.chordGeoms[it.chord.id] = it; it.notes.forEachIndexed { i, n -> out.noteGeoms[n.id] = it to i } }

        // 5. Tuplet numbers and brackets.
        drawTuplets(out, content.voices.map { it.timed() }, geoms, beamGroups)

        // 6. Articulations, ornaments, tremolos and arpeggios, now that stems and beams are known.
        geoms.filter { !it.grace }.forEach { drawChordMarks(out, it) }

        return x + style.barEnd - 0.4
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
            notes.forEachIndexed { i, n -> out.glyph(head, headX[i], ys[i], n.id, size) }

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

    private fun prepareChord(c: Chord, voice: Int, clef: Clef, state: AccidentalState, stemUp: Boolean, size: Double = 1.0, multiVoice: Boolean = false): ChordPrep {
        val notes = c.sorted
        val steps = notes.map { clef.staffStep(it.pitch) }
        val up = if (c.grace != null) true else stemUp
        val head = noteheadGlyph(c.duration.type)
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
        return ChordPrep(c, notes, steps, up, head, size, side, columns, accWidth, c.grace != null, voice, multiVoice)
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
internal class AccidentalState(private val key: KeySignature) {
    private val inBar = HashMap<Pair<Int, Int>, Int>()

    fun accidentalFor(n: Note): Glyph? {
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
