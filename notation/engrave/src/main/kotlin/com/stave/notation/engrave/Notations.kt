package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.ChordSymbol
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Jump
import com.stave.notation.model.Mark
import com.stave.notation.model.Marker
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.Staff
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Barline
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Everything drawn around the notes: articulations and ornaments on chords, then (once the whole
 * system is placed) lyrics and dynamics below the staff, and chord symbols, text, rehearsal
 * marks, repeats' endings and jumps above it. Things above or below are stacked on a skyline:
 * each goes just clear of whatever ink is already under or over its stretch of the staff.
 */

internal typealias Builder = StaffLayout.Builder
internal typealias ChordGeom = StaffLayout.ChordGeom

/** ", staccato, fermata" for TalkBack descriptions. */
internal fun spokenMarks(e: Event): String {
    val parts = e.marks.map { it.spoken } + ((e as? com.stave.notation.model.Chord)?.tremolo?.takeIf { it > 0 }?.let { listOf("tremolo") } ?: emptyList())
    return parts.joinToString("") { ", $it" }
}

/** A glyph centred on ([cx], [cy]) at [size]. */
private fun Builder.centred(g: Glyph, cx: Double, cy: Double, owner: ElementId?, size: Double = 1.0) {
    glyph(g, cx - (g.ne.x + g.sw.x) / 2 * size, cy + (g.ne.y + g.sw.y) / 2 * size, owner, size)
}

private fun Glyph.height() = ne.y - sw.y

/** Fermata and breath mark on a rest drawn at [x] ([width] wide) whose ink starts at [top]. */
internal fun restMarks(out: Builder, r: Rest, x: Double, width: Double, top: Double) {
    if (Mark.FERMATA in r.marks) {
        val g = Glyph.FERMATA_ABOVE
        out.centred(g, x + width / 2, min(-0.9, top - 0.5) - g.height() / 2, r.id)
    }
    if (Mark.BREATH in r.marks) out.centred(Glyph.BREATH_MARK_COMMA, x + width + 0.7, -0.6, r.id)
}

private val CLOSE = listOf(Mark.STACCATO, Mark.STACCATISSIMO, Mark.TENUTO, Mark.ACCENT)
private val FAR = listOf(Mark.MARCATO, Mark.TRILL, Mark.MORDENT, Mark.MORDENT_LOWER, Mark.TURN, Mark.FERMATA)

private fun closeGlyph(m: Mark, above: Boolean) = when (m) {
    Mark.STACCATO -> if (above) Glyph.ARTIC_STACCATO_ABOVE else Glyph.ARTIC_STACCATO_BELOW
    Mark.STACCATISSIMO -> if (above) Glyph.ARTIC_STACCATISSIMO_ABOVE else Glyph.ARTIC_STACCATISSIMO_BELOW
    Mark.TENUTO -> if (above) Glyph.ARTIC_TENUTO_ABOVE else Glyph.ARTIC_TENUTO_BELOW
    else -> if (above) Glyph.ARTIC_ACCENT_ABOVE else Glyph.ARTIC_ACCENT_BELOW
}

private fun farGlyph(m: Mark, above: Boolean) = when (m) {
    Mark.MARCATO -> if (above) Glyph.ARTIC_MARCATO_ABOVE else Glyph.ARTIC_MARCATO_BELOW
    Mark.FERMATA -> if (above) Glyph.FERMATA_ABOVE else Glyph.FERMATA_BELOW
    Mark.TRILL -> Glyph.ORNAMENT_TRILL
    Mark.MORDENT -> Glyph.ORNAMENT_SHORT_TRILL
    Mark.MORDENT_LOWER -> Glyph.ORNAMENT_MORDENT
    else -> Glyph.ORNAMENT_TURN
}

/**
 * Articulations close to the notehead on the side away from the stem (in multi-voice music, on
 * the voice's own side), kept off staff lines; ornaments, marcato and fermata outside the staff;
 * tremolo strokes across the stem; an arpeggio line before the chord; a breath mark after it.
 */
internal fun drawChordMarks(out: Builder, g: ChordGeom) {
    val before = out.items.size
    drawMarksOf(out, g)
    val boxes = out.items.subList(before, out.items.size).mapNotNull { StaffLayout.inkBox(it) }
    if (boxes.isNotEmpty()) out.markExtents[g.chord.id] = boxes.minOf { it.top } to boxes.maxOf { it.bottom }
}

private fun drawMarksOf(out: Builder, g: ChordGeom) {
    val c = g.chord
    val above = if (g.multiVoice) g.voice % 2 == 0 else !g.stemUp
    val hasStem = c.duration.type.hasStem
    val stemSide = hasStem && above == g.stemUp
    val cx = if (stemSide) g.stemX else g.x + g.w / 2
    var edge = if (above) (if (stemSide) g.stemEnd else g.ys.min()) - 0.45 else (if (stemSide) g.stemEnd else g.ys.max()) + 0.45
    CLOSE.filter { it in c.marks }.forEach { m ->
        val glyph = closeGlyph(m, above)
        val h = glyph.height()
        var cy = if (above) edge - h / 2 - 0.1 else edge + h / 2 + 0.1
        // Inside the staff, small marks sit in spaces, never on lines.
        if (cy > -0.3 && cy < 4.3 && abs(cy - cy.roundToInt()) < 0.3) cy = if (above) floor(cy + 0.3) - 0.5 else floor(cy + 0.7) + 0.5
        out.centred(glyph, cx, cy, c.id)
        edge = if (above) cy - h / 2 - 0.15 else cy + h / 2 + 0.15
    }
    // Outside the staff: above for voice 1 (and single voices), below for voice 2.
    val farAbove = !g.multiVoice || g.voice % 2 == 0
    var far = if (farAbove) min(-0.6, min(edge, g.box.top + 0.2) - 0.3) else max(4.6, max(edge, g.box.bottom - 0.2) + 0.3)
    FAR.filter { it in c.marks }.forEach { m ->
        val glyph = farGlyph(m, farAbove)
        val h = glyph.height()
        val cy = if (farAbove) far - h / 2 else far + h / 2
        out.centred(glyph, g.x + g.w / 2, cy, c.id)
        far = if (farAbove) cy - h / 2 - 0.25 else cy + h / 2 + 0.25
    }
    if (c.tremolo in 1..3) {
        val glyph = when (c.tremolo) { 1 -> Glyph.TREMOLO1; 2 -> Glyph.TREMOLO2; else -> Glyph.TREMOLO3 }
        if (hasStem) {
            val near = if (g.stemUp) g.ys.min() - 0.6 else g.ys.max() + 0.6
            val y = (near + g.stemEnd) / 2
            out.centred(glyph, g.stemX, y, c.id)
        } else {
            out.centred(glyph, g.x + g.w / 2, if (g.ys.min() > 2) g.ys.min() - 1.6 else g.ys.max() + 1.6, c.id)
        }
    }
    if (Mark.ARPEGGIO in c.marks) {
        // A wavy vertical line just clear of the chord's left edge.
        val x = g.box.left + 0.45
        var y = g.ys.max() + 0.6
        val top = g.ys.min() - 0.6
        var right = false
        while (y > top) {
            val ny = max(top, y - 0.4)
            out.line(if (right) x + 0.3 else x, y, if (right) x else x + 0.3, ny, 0.13, c.id)
            right = !right
            y = ny
        }
    }
    if (Mark.BREATH in c.marks) out.centred(Glyph.BREATH_MARK_COMMA, g.box.right - 0.6, -0.6, c.id)
}

/** The marks around the music that need the whole system placed first. */
internal class Notations(
    private val out: Builder,
    private val score: Score,
    private val staff: Staff,
    private val spans: List<MeasureSpan>,
    private val range: IntRange = 0 until score.measureCount,
    /** The top staff of a system also carries tempo, rehearsal marks, endings and jumps. */
    private val top: Boolean = true,
) {
    /** Events in this system's bars. */
    private val eventIds: Set<ElementId> = range.flatMap { m -> staff.measures[m].voices.flatMap { v -> v.events.map { it.id } } }.toSet()
    private val allEvents: Set<ElementId> = staff.measures.flatMap { m -> m.voices.flatMap { v -> v.events.map { it.id } } }.toSet()
    private fun span(m: Int) = spans.firstOrNull { it.index == m }
    private val lineStart get() = (spans.firstOrNull()?.contentLeft ?: 0.0) - 0.3
    private val lineEnd get() = (spans.lastOrNull()?.right ?: 0.0) - 0.4

    fun draw() {
        drawLyrics()
        drawBelow()
        drawChordSymbols()
        drawTexts()
        if (top) drawMeasureMarks()
    }

    // ---------------------------------------------------------------- skyline

    private fun inkTop(x1: Double, x2: Double, default: Double = 0.0): Double =
        out.items.mapNotNull { StaffLayout.inkBox(it) }.filter { it.right > x1 && it.left < x2 }.minOfOrNull { it.top }?.let { min(it, default) } ?: default

    private fun inkBottom(x1: Double, x2: Double, default: Double = 4.0): Double =
        out.items.mapNotNull { StaffLayout.inkBox(it) }.filter { it.right > x1 && it.left < x2 }.maxOfOrNull { it.bottom }?.let { max(it, default) } ?: default

    private fun charW(size: Double) = size * 0.6

    private fun headCentre(id: ElementId): Double? {
        val l = out.eventX[id] ?: return null
        val r = out.eventRight[id] ?: return l
        return (l + r) / 2
    }

    // ---------------------------------------------------------------- lyrics

    private class Placed(val geom: ChordGeom, val verse: Int, val text: String, val continues: Boolean, val extender: Boolean, val left: Double, val right: Double)

    /** One line per verse, all at the same height across the system, under the lowest notes. */
    private fun drawLyrics() {
        val chords = out.chordGeoms.values.filter { !it.grace }.sortedBy { it.x }
        val withLyrics = chords.filter { it.chord.lyrics.isNotEmpty() }
        if (withLyrics.isEmpty()) return
        val first = max(4.0 + 2.6, inkBottom(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY) + 1.9)
        val size = StaffLayout.LYRIC_SIZE
        val placed = withLyrics.flatMap { g ->
            g.chord.lyrics.map { l ->
                val w = StaffLayout.lyricWidth(l.text)
                val cx = g.x + g.w / 2
                Placed(g, l.verse, l.text, l.continues, l.extender, cx - w / 2, cx + w / 2)
            }
        }
        placed.groupBy { it.verse }.forEach { (verse, list) ->
            val baseline = first + verse * (size + 0.6)
            val sorted = list.sortedBy { it.geom.x }
            sorted.forEachIndexed { i, p ->
                out.items += TextItem(p.text, p.left, baseline, size, TextFace.PLAIN, p.geom.chord.id)
                val next = sorted.getOrNull(i + 1)
                if (p.continues && next != null) {
                    // A hyphen centred in the gap to the next syllable.
                    val gapL = p.right + 0.15; val gapR = next.left - 0.15
                    if (gapR - gapL > 0.4) {
                        val len = min(0.7, (gapR - gapL) * 0.6)
                        val mid = (gapL + gapR) / 2
                        out.line(mid - len / 2, baseline - size * 0.28, mid + len / 2, baseline - size * 0.28, 0.12, p.geom.chord.id)
                    }
                }
                if (p.extender) {
                    // To the end of the last note before the next syllable (in the same voice).
                    val until = next?.geom?.x ?: Double.POSITIVE_INFINITY
                    val last = chords.filter { it.voice == p.geom.voice && it.x >= p.geom.x && it.x < until }.maxByOrNull { it.x }
                    val end = last?.let { out.eventRight[it.chord.id] } ?: p.right
                    if (end > p.right + 0.5) out.line(p.right + 0.2, baseline + 0.15, end, baseline + 0.15, 0.12, p.geom.chord.id)
                }
            }
        }
    }

    // ---------------------------------------------------------------- dynamics, hairpins, expressions

    private fun dynamicGlyph(t: DynamicType) = when (t) {
        DynamicType.PPPP -> Glyph.DYNAMIC_PPPP
        DynamicType.PPP -> Glyph.DYNAMIC_PPP
        DynamicType.PP -> Glyph.DYNAMIC_PP
        DynamicType.P -> Glyph.DYNAMIC_PIANO
        DynamicType.MP -> Glyph.DYNAMIC_MP
        DynamicType.MF -> Glyph.DYNAMIC_MF
        DynamicType.F -> Glyph.DYNAMIC_FORTE
        DynamicType.FF -> Glyph.DYNAMIC_FF
        DynamicType.FFF -> Glyph.DYNAMIC_FFF
        DynamicType.FFFF -> Glyph.DYNAMIC_FFFF
        DynamicType.FP -> Glyph.DYNAMIC_FORTE_PIANO
        DynamicType.SF -> Glyph.DYNAMIC_SFORZANDO1
        DynamicType.SFZ -> Glyph.DYNAMIC_SFORZATO
        DynamicType.SFFZ -> Glyph.DYNAMIC_SFORZATO_FF
        DynamicType.SFP -> Glyph.DYNAMIC_SFORZANDO_PIANO
        DynamicType.SFZP -> Glyph.DYNAMIC_SFORZATO_PIANO
        DynamicType.RF -> Glyph.DYNAMIC_RINFORZANDO1
        DynamicType.RFZ -> Glyph.DYNAMIC_RINFORZANDO2
        DynamicType.FZ -> Glyph.DYNAMIC_FORZANDO
        DynamicType.N -> Glyph.DYNAMIC_NIENTE
    }

    /** Dynamics, hairpins and expression text share one line below the staff (and any lyrics). */
    private fun drawBelow() {
        val dynamics = score.markings.filterIsInstance<Dynamic>().filter { it.event in eventIds }
        val hairpins = score.spanners.filterIsInstance<Hairpin>().filter { (it.from in eventIds || it.to in eventIds) && it.from in allEvents && it.to in allEvents }
        val expressions = score.markings.filterIsInstance<TextMark>().filter { it.event in eventIds && it.kind == TextKind.EXPRESSION }
        if (dynamics.isEmpty() && hairpins.isEmpty() && expressions.isEmpty()) return
        val baseline = max(4.0 + 3.0, inkBottom(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY) + 2.0)
        val extents = HashMap<ElementId, Pair<Double, Double>>()
        dynamics.forEach { d ->
            val cx = headCentre(d.event) ?: return@forEach
            val g = dynamicGlyph(d.level)
            val centre = g.anchor("opticalCenter")?.x ?: ((g.ne.x + g.sw.x) / 2)
            val x = cx - centre
            out.glyph(g, x, baseline, d.event)
            extents[d.event] = (x + g.sw.x) to (x + g.ne.x)
        }
        hairpins.forEach { h ->
            // A hairpin crossing a line break is drawn to (or from) the edge of this line.
            val start = extents[h.from]?.second?.plus(0.5) ?: out.eventX[h.from] ?: lineStart
            val end = extents[h.to]?.first?.minus(0.5) ?: out.eventRight[h.to]?.plus(0.4) ?: lineEnd
            if (end - start < 1.0) return@forEach
            val y = baseline - 0.55
            val open = 0.5
            val (narrow, wide) = if (h.crescendo) start to end else end to start
            out.line(narrow, y, wide, y - open, 0.13, h.id)
            out.line(narrow, y, wide, y + open, 0.13, h.id)
        }
        expressions.forEach { t ->
            val x = extents[t.event]?.second?.plus(0.4) ?: out.eventX[t.event] ?: return@forEach
            out.items += TextItem(t.text, x, baseline, 1.6, TextFace.PLAIN_ITALIC, t.event)
        }
    }

    // ---------------------------------------------------------------- above the staff

    /** Chord symbols on one line above everything near the notes. */
    private fun drawChordSymbols() {
        val symbols = score.markings.filterIsInstance<ChordSymbolMark>().filter { it.event in eventIds }
        if (symbols.isEmpty()) return
        val baseline = min(-2.0, inkTop(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY) - 0.9)
        symbols.forEach { s ->
            val x = out.eventX[s.event] ?: return@forEach
            symbol(s.symbol, x, baseline, 1.9, s.event)
        }
    }

    /** Writes a chord symbol with real ♯ and ♭ signs; returns where it ends. */
    private fun symbol(sym: ChordSymbol, x: Double, baseline: Double, size: Double, owner: ElementId): Double {
        var at = x
        val run = StringBuilder()
        fun flush(face: TextFace = TextFace.PLAIN) {
            if (run.isEmpty()) return
            out.items += TextItem(run.toString(), at, baseline, size, face, owner)
            at += run.length * charW(size)
            run.clear()
        }
        fun acc(alter: Int, raise: Double = 0.0) {
            flush()
            val g = StaffLayout.accidentalGlyph(alter)
            val s = size * 0.38
            out.glyph(g, at + 0.05, baseline - size * 0.42 - raise, owner, s)
            at += g.width * s + 0.12
        }
        fun name(step: String, alter: Int) { run.append(step); flush(TextFace.PLAIN_BOLD); if (alter != 0) acc(alter) }
        name(sym.root.step.name, sym.root.alter)
        sym.quality.forEach { ch ->
            when (ch) {
                '♯' -> acc(1, raise = 0.3)
                '♭' -> acc(-1, raise = 0.3)
                else -> run.append(ch)
            }
        }
        flush()
        sym.bass?.let { b -> run.append("/"); flush(); name(b.step.name, b.alter) }
        return at
    }

    private fun drawTexts() {
        score.markings.filterIsInstance<TextMark>().filter { it.event in eventIds && it.kind != TextKind.EXPRESSION }.forEach { t ->
            val x = out.eventX[t.event] ?: return@forEach
            val (size, face) = when (t.kind) {
                TextKind.SYSTEM -> 1.8 to TextFace.PLAIN_BOLD
                TextKind.TEMPO_CHANGE -> 1.7 to TextFace.PLAIN_ITALIC
                else -> 1.6 to TextFace.PLAIN
            }
            val w = t.text.length * charW(size)
            val baseline = min(-1.4, inkTop(x - 0.2, x + w + 0.2) - 0.5)
            out.items += TextItem(t.text, x, baseline, size, face, t.event)
        }
    }

    /** Repeat endings, jumps, segno and coda signs, repeat counts and rehearsal marks. */
    private fun drawMeasureMarks() {
        score.measures.forEachIndexed { m, info ->
            val span = span(m) ?: return@forEachIndexed
            info.marker?.let { marker ->
                val g = if (marker == Marker.SEGNO) Glyph.SEGNO else Glyph.CODA
                val x = span.contentLeft + 0.3
                val bottom = min(-0.8, inkTop(x, x + g.width) - 0.4)
                out.glyph(g, x, bottom + g.sw.y, null)
            }
            info.jump?.let { j ->
                val size = 1.6
                val tail = if (j == Jump.TO_CODA) Glyph.CODA.width * 0.6 + 0.3 else 0.0
                val w = j.text.length * charW(size) + tail
                val x = span.right - w - 0.2
                val baseline = min(-1.2, inkTop(x, span.right) - 0.5)
                out.items += TextItem(j.text, x, baseline, size, TextFace.PLAIN_ITALIC)
                if (j == Jump.TO_CODA) out.glyph(Glyph.CODA, x + j.text.length * charW(size) + 0.3, baseline, null, 0.6)
            }
            if (info.endBarline == Barline.REPEAT_END && info.repeatTimes > 2) {
                val text = "×${info.repeatTimes}"
                val x = span.right - text.length * charW(1.5) - 0.2
                out.items += TextItem(text, x, min(-1.0, inkTop(x, span.right) - 0.4), 1.5, TextFace.PLAIN)
            }
            info.volta?.let { v ->
                val last = span(min(m + v.length - 1, range.last)) ?: spans.last()
                val x1 = span.left + 0.3
                val x2 = last.right - 0.4
                val y = min(-2.4, inkTop(x1, x2) - 0.8) - 1.4
                val closed = v.numbers.first() == 1
                out.line(x1, y + 1.7, x1, y, 0.13, null)
                out.line(x1, y, x2, y, 0.13, null)
                if (closed) out.line(x2, y, x2, y + 1.7, 0.13, null)
                out.items += TextItem(v.label, x1 + 0.4, y + 1.4, 1.4, TextFace.PLAIN)
            }
            info.rehearsal?.let { r ->
                val size = 1.9
                val x = span.left + 0.1
                val w = r.length * charW(size) + 0.8
                val bottom = min(-1.6, inkTop(x, x + w) - 0.6)
                val top = bottom - size - 0.4
                out.items += TextItem(r, x + 0.4, bottom - 0.45, size, TextFace.PLAIN_BOLD)
                listOf(Pair(x to top, (x + w) to top), Pair(x to bottom, (x + w) to bottom), Pair(x to top, x to bottom), Pair((x + w) to top, (x + w) to bottom)).forEach { (a, b) ->
                    out.line(a.first, a.second, b.first, b.second, 0.14, null)
                }
            }
        }
    }
}
