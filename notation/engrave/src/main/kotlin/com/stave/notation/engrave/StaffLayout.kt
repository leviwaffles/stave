package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.EngravingDefaults
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.Staff
import com.stave.notation.model.StemDirection
import com.stave.notation.model.Tempo
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.TimeSymbol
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
)

/**
 * Lays out one staff of a score as a single continuous system (the view used for entry on a
 * phone). Pure geometry: given the same score it always returns the same display list.
 */
class StaffLayout(private val style: LayoutStyle = LayoutStyle()) {

    fun layout(score: Score, staff: Staff = score.parts.first().staves.first()): SystemLayout {
        val out = Builder()
        var x = 0.6

        // System start: clef, key, meter.
        val clef = staff.clefAt(0)
        x = drawClef(out, clef, x) + 1.0
        x = drawKey(out, score.keyAt(0), clef, x)
        x = drawTime(out, score.timeAt(0), x) + 0.4
        drawTempo(out, score.tempoAt(0), x + style.barStart)

        val spans = ArrayList<MeasureSpan>()
        for (m in 0 until score.measureCount) {
            val info = score.measures[m]
            val start = x
            // Changes of key or meter at a later bar are shown at its start.
            if (m > 0 && info.key != null) x = drawKey(out, info.key!!, staff.clefAt(m), x + 0.8)
            if (m > 0 && info.time != null) x = drawTime(out, info.time!!, x + 0.8)
            if (m > 0 && info.tempo != null) drawTempo(out, info.tempo, x + style.barStart)
            x = layoutMeasure(out, score, staff, m, x)
            x = drawBarline(out, info.endBarline, x)
            spans += MeasureSpan(m, start, x)
        }
        val width = x + 0.2
        // Staff lines under everything.
        val t = EngravingDefaults.staffLineThickness
        val lines = (0 until 5).map { LineItem(0.0, it.toDouble(), width - 0.2, it.toDouble(), t) }
        return out.build(lines, spans, width)
    }

    // ---------------------------------------------------------------- measures and spacing

    private class Column(val position: Fraction, val events: MutableList<Pair<Int, Event>> = ArrayList()) {
        var leftExtent = 0.0
        var rightExtent = 1.2
    }

    private fun layoutMeasure(out: Builder, score: Score, staff: Staff, m: Int, startX: Double): Double {
        val content = staff.measures[m]
        val length = score.lengthOf(m)
        val time = score.timeAt(m)
        val clef = staff.clefAt(m)
        val key = score.keyAt(m)

        // A bar holding just one whole-bar rest in every voice gets a fixed width and a centred rest.
        val events = content.voices.mapIndexed { v, voice -> voice.timed().map { (pos, e) -> Triple(v, pos, e) } }.flatten()
        val visible = events.filter { (_, _, e) -> !(e is Rest && !e.visible) }
        if (visible.size == 1 && visible[0].third is Rest && visible[0].third.duration.length == length) {
            val rest = visible[0].third as Rest
            val width = 7.0
            val glyph = if (length >= Fraction.whole(2)) Glyph.REST_DOUBLE_WHOLE else Glyph.REST_WHOLE
            val gx = startX + width / 2 - glyph.width / 2
            val y = if (glyph == Glyph.REST_WHOLE) 1.0 else 2.0
            out.glyph(glyph, gx, y, rest.id)
            out.hit(rest.id, Box(gx - 0.3, 0.6, gx + glyph.width + 0.3, 2.6), "Measure ${m + 1}, ${if (length == Fraction.ONE) "whole" else "full"} bar rest", m)
            return startX + width
        }

        // Columns: every distinct onset in the bar, across voices.
        val columns = events.groupBy { it.second }.toSortedMap().map { (pos, list) ->
            Column(pos).apply { list.forEach { (v, _, e) -> this.events += v to e } }
        }
        val alterations = AccidentalState(key)
        val placed = columns.map { col -> col to col.events.map { (v, e) -> prepare(e, v, clef, alterations, content.voices.count { it.events.isNotEmpty() } > 1) } }
        placed.forEach { (col, preps) ->
            col.leftExtent = preps.maxOf { it.leftExtent }
            col.rightExtent = preps.maxOf { it.rightExtent }
        }

        // Duration-proportional spacing with minimum gaps (Gourlay-style).
        var x = startX + style.barStart
        placed.forEachIndexed { i, (col, preps) ->
            x += col.leftExtent
            preps.forEach { it.draw(out, x, m, time, col.position) }
            val next = placed.getOrNull(i + 1)?.first
            val gapTo = next?.position ?: length
            val ideal = spaceFor(gapTo - col.position)
            val minimum = col.rightExtent + (next?.leftExtent ?: 0.0) + style.minNoteGap
            x += max(ideal, minimum) - (next?.leftExtent ?: 0.0)
        }
        return x + style.barEnd - 0.4
    }

    private fun spaceFor(d: Fraction): Double {
        val quarters = d.num.toDouble() / d.den * 4
        return style.quarterSpace * quarters.pow(style.spacingRatio)
    }

    // ---------------------------------------------------------------- one event

    /** A positioned-later event: how far it reaches left (accidentals) and right (heads, dots, flags). */
    private interface Prepared {
        val leftExtent: Double
        val rightExtent: Double
        fun draw(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction)
    }

    private fun prepare(e: Event, voice: Int, clef: Clef, state: AccidentalState, multiVoice: Boolean): Prepared = when (e) {
        is Rest -> prepareRest(e, voice, multiVoice)
        is Chord -> prepareChord(e, voice, clef, state, multiVoice)
    }

    private fun prepareRest(r: Rest, voice: Int, multiVoice: Boolean) = object : Prepared {
        val glyph = restGlyph(r.duration.type)
        override val leftExtent = 0.0
        override val rightExtent = glyph.width + if (r.duration.dots > 0) 0.4 + r.duration.dots * 0.5 else 0.0
        override fun draw(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction) {
            if (!r.visible) return
            // Voices 1/3 rest higher and 2/4 lower when voices share the staff.
            val shift = if (!multiVoice) 0.0 else if (voice % 2 == 0) -1.0 else 1.0
            val y = (when (r.duration.type) { DurationType.WHOLE -> 1.0; else -> 2.0 }) + shift
            out.glyph(glyph, x, y, r.id)
            repeat(r.duration.dots) { d -> out.glyph(Glyph.AUGMENTATION_DOT, x + glyph.width + 0.3 + d * 0.5, y - 0.5, r.id) }
            out.hit(r.id, Box(x - 0.3, 0.5 + shift, x + rightExtent + 0.3, 3.5 + shift), describe(measure, time, position, "${r.duration.spoken.removeSuffix(" note")} rest"), measure)
        }
    }

    private fun prepareChord(c: Chord, voice: Int, clef: Clef, state: AccidentalState, multiVoice: Boolean): Prepared {
        val notes = c.sorted
        val steps = notes.map { clef.staffStep(it.pitch) }
        val stemUp = when (c.stem) {
            StemDirection.UP -> true
            StemDirection.DOWN -> false
            StemDirection.AUTO -> if (multiVoice) voice % 2 == 0 else (steps.max() - 4) < (4 - steps.min())
        }
        val head = noteheadGlyph(c.duration.type)
        val w = head.width

        // Seconds in a chord: the second note of each pair goes to the other side of the stem.
        val side = IntArray(notes.size) // 0 = normal, +1 = right of stem, -1 = left of stem
        val order = if (stemUp) notes.indices else notes.indices.reversed()
        var prev: Int? = null
        for (i in order) {
            val p = prev
            if (p != null && abs(steps[i] - steps[p]) == 1 && side[p] == 0) side[i] = if (stemUp) 1 else -1
            prev = i
        }

        // Accidentals, decided in order through the bar (each note updates what follows).
        val shown = notes.map { n -> state.accidentalFor(n) }
        val columns = AccidentalColumns.place(steps.zip(shown).mapIndexedNotNull { i, (s, a) -> a?.let { Triple(i, s, it) } })
        val accWidth = if (columns.isEmpty()) 0.0 else columns.values.groupBy { it.first }.entries.sumOf { (_, list) -> list.maxOf { it.second.width } + 0.15 }
        val leftShift = if (side.any { it == -1 }) w else 0.0
        val dotsWidth = if (c.duration.dots > 0) 0.4 + c.duration.dots * 0.5 else 0.0
        val flagWidth = if (stemUp && c.duration.type.flags > 0) 1.1 else 0.0
        val rightShift = if (side.any { it == 1 }) w else 0.0

        return object : Prepared {
            override val leftExtent = accWidth + leftShift + if (accWidth > 0) 0.1 else 0.0
            override val rightExtent = w + rightShift + max(dotsWidth, flagWidth)

            override fun draw(out: Builder, x: Double, measure: Int, time: TimeSignature, position: Fraction) {
                val t = EngravingDefaults.stemThickness
                val ys = steps.map { 4.0 - it * 0.5 }
                val headX = notes.indices.map { i -> x + side[i] * w }
                // Ledger lines (wide enough for displaced heads too).
                val ledgerLeft = x - (if (side.any { it == -1 }) w else 0.0) - EngravingDefaults.legerLineExtension
                val ledgerRight = x + w + (if (side.any { it == 1 }) w else 0.0) + EngravingDefaults.legerLineExtension
                val low = steps.min(); val high = steps.max()
                var s = -2
                while (s >= low) { out.line(ledgerLeft, 4.0 - s * 0.5, ledgerRight, 4.0 - s * 0.5, EngravingDefaults.legerLineThickness, c.id); s -= 2 }
                s = 10
                while (s <= high) { out.line(ledgerLeft, 4.0 - s * 0.5, ledgerRight, 4.0 - s * 0.5, EngravingDefaults.legerLineThickness, c.id); s += 2 }

                notes.forEachIndexed { i, n -> out.glyph(head, headX[i], ys[i], n.id) }

                // Accidentals: columns leftward from the heads, outermost column furthest away.
                var colX = x - leftShift - 0.12
                columns.values.groupBy { it.first }.toSortedMap().forEach { (_, list) ->
                    val colWidth = list.maxOf { it.second.width }
                    list.forEach { (_, g, i) -> out.glyph(g, colX - colWidth + (colWidth - g.width), ys[i], notes[i].id) }
                    colX -= colWidth + 0.15
                }

                // Stem and flag.
                var stemTop = ys.min(); var stemBottom = ys.max()
                if (c.duration.type.hasStem) {
                    val extra = max(0, c.duration.type.flags - 2) * 0.75
                    if (stemUp) {
                        val anchor = head.anchor("stemUpSE") ?: com.stave.notation.engrave.smufl.Point(w, 0.17)
                        val sx = x + anchor.x - t / 2
                        val from = ys.max() - anchor.y
                        val to = min(ys.min() - style.stemLength - extra, 2.0)
                        out.line(sx, from, sx, to, t, c.id)
                        stemTop = to
                        flagGlyph(c.duration.type, up = true)?.let { f ->
                            val fa = f.anchor("stemUpNW") ?: com.stave.notation.engrave.smufl.Point(0.0, 0.0)
                            out.glyph(f, sx - t / 2 - fa.x, to + fa.y, c.id)
                        }
                    } else {
                        val anchor = head.anchor("stemDownNW") ?: com.stave.notation.engrave.smufl.Point(0.0, -0.17)
                        val sx = x + anchor.x + t / 2
                        val from = ys.min() - anchor.y
                        val to = max(ys.max() + style.stemLength + extra, 2.0)
                        out.line(sx, from, sx, to, t, c.id)
                        stemBottom = to
                        flagGlyph(c.duration.type, up = false)?.let { f ->
                            val fa = f.anchor("stemDownSW") ?: com.stave.notation.engrave.smufl.Point(0.0, 0.0)
                            out.glyph(f, sx - t / 2 - fa.x, to + fa.y, c.id)
                        }
                    }
                }

                // Dots, nudged into spaces.
                if (c.duration.dots > 0) {
                    val dotX = x + w + rightShift + 0.3
                    notes.indices.map { i -> if (steps[i] % 2 == 0) ys[i] - 0.5 else ys[i] }.distinct().forEach { dy ->
                        repeat(c.duration.dots) { d -> out.glyph(Glyph.AUGMENTATION_DOT, dotX + d * 0.5, dy, c.id) }
                    }
                }

                val box = Box(x - leftExtent, min(stemTop, ys.min() - 0.5), x + rightExtent, max(stemBottom, ys.max() + 0.5)).expand(0.2)
                val what = c.duration.spoken + ", " + notes.reversed().joinToString(", ") { it.pitch.spoken }
                out.hit(c.id, box, describe(measure, time, position, what), measure)
            }
        }
    }

    private fun describe(measure: Int, time: TimeSignature, position: Fraction, what: String): String {
        val beatLen = Fraction.of(1, time.denominator)
        val beat = position / beatLen
        val beatText = if (beat.den == 1L) "${beat.num + 1}" else "%.2f".format(java.util.Locale.ROOT, beat.num.toDouble() / beat.den + 1).trimEnd('0').trimEnd('.')
        return "Measure ${measure + 1}, beat $beatText, $what"
    }

    // ---------------------------------------------------------------- signatures and barlines

    private fun drawClef(out: Builder, clef: Clef, x: Double): Double {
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
        out.glyph(glyph, x, y, null)
        return x + glyph.width
    }

    private fun drawKey(out: Builder, key: KeySignature, clef: Clef, startX: Double): Double {
        if (key.fifths == 0 || clef == Clef.PERCUSSION || clef == Clef.TAB) return startX
        val positions = KeyPositions.steps(key.fifths > 0, clef).take(abs(key.fifths))
        val glyph = if (key.fifths > 0) Glyph.ACCIDENTAL_SHARP else Glyph.ACCIDENTAL_FLAT
        var x = startX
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
            // Numerators (with + between additive groups) over the denominator, centred on each other.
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

    /** Tempo marks are placed once the music is drawn, so they can clear whatever is below them. */
    private fun drawTempo(out: Builder, tempo: Tempo?, x: Double) {
        if (tempo != null) out.tempos += tempo to x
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
            else -> { out.line(x, 0.0, x, 4.0, thin, null); x + thin / 2 }
        }
    }

    // ---------------------------------------------------------------- glyph choices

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
    }

    // ---------------------------------------------------------------- output

    private class Builder {
        val items = ArrayList<Drawable>()
        val hits = ArrayList<HitTarget>()
        fun glyph(g: Glyph, x: Double, y: Double, owner: ElementId?, size: Double = 1.0) { items += GlyphItem(g, x, y, size, owner) }
        fun line(x1: Double, y1: Double, x2: Double, y2: Double, t: Double, owner: ElementId?) { items += LineItem(x1, y1, x2, y2, t, owner) }
        fun text(s: String, x: Double, y: Double, size: Double, face: TextFace) { items += TextItem(s, x, y, size, face) }
        fun hit(id: ElementId, box: Box, description: String, measure: Int) { hits += HitTarget(id, box, description, measure) }

        val tempos = ArrayList<Pair<Tempo, Double>>()

        /**
         * Tempo mark at [x]: words, then the beat note and "= bpm". It sits above the highest ink
         * under it (high notes, ledger lines), and never lower than just above the staff.
         */
        private fun placeTempo(tempo: Tempo, x: Double) {
            val size = 1.8
            val charW = size * 0.62 // IBM Plex Mono advances 0.6 em per character
            val wordsW = if (tempo.text.isBlank()) 0.0 else tempo.text.length * charW + 0.9
            val note = metGlyph(tempo.beat.type)
            val width = wordsW + note.width * 0.85 + tempo.beat.dots * 0.6 + (tempo.bpm.toString().length + 3) * charW
            val inkTop = items.filter { it !is TextItem }.mapNotNull { inkSpan(it) }
                .filter { (l, r, _) -> r > x - 0.5 && l < x + width + 0.5 }.minOfOrNull { it.third } ?: 0.0
            val baseline = minOf(-1.6, inkTop - 1.2)
            var tx = x
            if (tempo.text.isNotBlank()) { text(tempo.text, tx, baseline, size, TextFace.PLAIN_BOLD); tx += wordsW }
            glyph(note, tx, baseline - 0.2, null, size = 0.85)
            tx += note.width * 0.85
            repeat(tempo.beat.dots) { glyph(Glyph.MET_AUGMENTATION_DOT, tx + 0.2, baseline - 0.2, null, size = 0.85); tx += 0.6 }
            text(" = ${tempo.bpm}", tx, baseline, size, TextFace.PLAIN)
        }

        /** (left, right, top) of a drawable's ink. */
        private fun inkSpan(d: Drawable): Triple<Double, Double, Double>? = when (d) {
            is GlyphItem -> d.bounds.let { Triple(it.left, it.right, it.top) }
            is LineItem -> Triple(minOf(d.x1, d.x2), maxOf(d.x1, d.x2), minOf(d.y1, d.y2))
            is TextItem -> null
        }

        fun build(staffLines: List<LineItem>, spans: List<MeasureSpan>, width: Double): SystemLayout {
            tempos.forEach { (t, x) -> placeTempo(t, x) }
            var top = 0.0
            var bottom = 4.0
            items.forEach { d ->
                when (d) {
                    is GlyphItem -> d.bounds.let { top = min(top, it.top); bottom = max(bottom, it.bottom) }
                    is LineItem -> { top = min(top, min(d.y1, d.y2)); bottom = max(bottom, max(d.y1, d.y2)) }
                    is TextItem -> { top = min(top, d.y - d.size); bottom = max(bottom, d.y + d.size * 0.3) }
                }
            }
            return SystemLayout(staffLines + items, hits, spans, width, top, bottom)
        }
    }
}

/**
 * Which notes need an accidental: the key's alterations apply to every octave; an accidental
 * applies to that letter and octave until the end of the bar.
 */
internal class AccidentalState(private val key: KeySignature) {
    private val inBar = HashMap<Pair<Int, Int>, Int>() // (step index, octave) -> alter in force

    fun accidentalFor(n: Note): Glyph? {
        val p: Pitch = n.pitch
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
    /** Input: (note index, staff step, glyph). Output: note index → (column, glyph, note index). */
    fun place(accs: List<Triple<Int, Int, Glyph>>): Map<Int, Triple<Int, Glyph, Int>> {
        if (accs.isEmpty()) return emptyMap()
        val byStep = accs.sortedByDescending { it.second }
        val order = ArrayList<Triple<Int, Int, Glyph>>()
        var lo = 0; var hi = byStep.size - 1; var top = true
        while (lo <= hi) { order += if (top) byStep[lo++] else byStep[hi--]; top = !top }
        val columns = ArrayList<MutableList<Int>>() // steps in each column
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

