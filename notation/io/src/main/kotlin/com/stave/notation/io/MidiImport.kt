package com.stave.notation.io

import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.DrumMap
import com.stave.notation.model.DrumSound
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationMath
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Family
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Instruments
import com.stave.notation.model.KeySignature
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Note
import com.stave.notation.model.Part
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Spelling
import com.stave.notation.model.Staff
import com.stave.notation.model.Tempo
import com.stave.notation.model.Tie
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.Tuplet
import com.stave.notation.model.Voice
import kotlin.math.abs

/**
 * Turns a MIDI file into a score. Times are snapped to sixteenths, or to eighth-note triplets in
 * beats that are clearly played in threes; overlapping notes become chords and up to four voices;
 * pianos split at middle C; channel 10 is the drum kit. Notes across bar lines are tied.
 */
object MidiImport {
    fun read(bytes: ByteArray, ids: IdSource, title: String? = null): Score = Builder(Midi.read(bytes), ids, title).build()

    /**
     * Notes already in a [MidiFile] (a live recording, say) into a score. With [split] false a
     * keyboard's notes stay on one staff.
     */
    fun fromFile(file: MidiFile, ids: IdSource, title: String? = null, split: Boolean = true): Score = Builder(file, ids, title, split).build()

    private class Q(val start: Fraction, val end: Fraction, val key: Int, val velocity: Int)
    private class Group(val track: Int, val channel: Int, val notes: List<MidiNote>)

    private class Builder(val file: MidiFile, val ids: IdSource, val title: String?, val split: Boolean = true) {
        val ppq = file.ppq
        fun whole(tick: Long): Fraction = Fraction.of(tick, 4L * ppq)

        // ------------------------------------------------------------ bars

        /** Bars from the meter changes, out to the last note. */
        val end = file.notes.maxOf { it.end }
        class Bar(val start: Fraction, val time: TimeSignature, val newTime: Boolean)
        val bars: List<Bar> = run {
            val meters = file.meters.map { (t, m) -> whole(t) to runCatching { TimeSignature(m.first, m.second) }.getOrDefault(TimeSignature.FOUR_FOUR) }
            val out = ArrayList<Bar>()
            var pos = Fraction.ZERO
            var time = meters.firstOrNull { it.first.isZero }?.second ?: TimeSignature.FOUR_FOUR
            val last = whole(end)
            while (pos < last || out.isEmpty()) {
                val change = meters.lastOrNull { it.first <= pos }?.second
                val newTime = out.isEmpty() || (change != null && change != time)
                if (change != null) time = change
                out += Bar(pos, time, newTime)
                pos += time.measureLength
                if (out.size > 5000) break
            }
            out
        }
        val barStarts = bars.map { it.start } + (bars.last().start + bars.last().time.measureLength)

        fun barAt(f: Fraction): Int = (barStarts.indexOfLast { it <= f }).coerceIn(0, bars.size - 1)

        /** A beat of the meter. */
        class Beat(val start: Fraction, val length: Fraction)
        val beats: List<Beat> = bars.flatMap { b ->
            val bounds = b.time.beatBoundaries() + b.time.measureLength
            bounds.zipWithNext { a, c -> Beat(b.start + a, c - a) }
        }
        fun beatAt(f: Fraction): Int {
            var lo = 0; var hi = beats.size - 1
            while (lo < hi) { val mid = (lo + hi + 1) / 2; if (beats[mid].start <= f) lo = mid else hi = mid - 1 }
            return lo
        }

        /** The beats (by index) a part plays in threes: in a simple meter, onsets much nearer thirds of the beat than sixteenths. */
        fun tripletBeats(notes: List<MidiNote>): Set<Int> {
            val out = HashSet<Int>()
            notes.map { whole(it.start) }.groupBy { beatAt(it) }.forEach { (i, list) ->
                val beat = beats[i]
                if (isCompound(beat)) return@forEach
                fun err(div: Int) = list.sumOf { f -> val x = ((f - beat.start) / beat.length).toDouble() * div; abs(x - Math.round(x)) / div }
                val straight = err(4)
                val triple = err(3)
                val offGrid = list.any { f -> val x = ((f - beat.start) / beat.length).toDouble() * 3; Math.round(x) % 3 != 0L && abs(x - Math.round(x)) < 0.15 }
                if (offGrid && triple < straight * 0.5) out += i
            }
            return out
        }

        /** The triplet beats of the part being built. */
        var triplets: Set<Int> = emptySet()

        private fun isCompound(b: Beat): Boolean = bars[barAt(b.start)].time.isCompound

        /** Snaps a time to its beat's grid: sixteenths, or thirds of the beat. */
        fun snap(tick: Long): Fraction {
            val f = whole(tick)
            val bi = beatAt(f)
            val beat = beats[bi]
            val div = if (bi in triplets) 3 else if (isCompound(beat)) 6 else 4
            val unit = beat.length / div
            val x = ((f - beat.start) / unit).toDouble()
            return beat.start + unit * Math.round(x).toInt()
        }

        fun gridAfter(f: Fraction): Fraction {
            val bi = beatAt(f)
            val beat = beats[bi]
            val div = if (bi in triplets) 3 else if (isCompound(beat)) 6 else 4
            return f + beat.length / div
        }

        // ------------------------------------------------------------ parts

        fun build(): Score {
            val groups = file.notes.groupBy { it.track to it.channel }.map { (k, v) -> Group(k.first, k.second, v) }
                .sortedWith(compareBy({ it.channel == 9 }, { it.track }, { it.channel }))
            val spanners = ArrayList<Tie>()
            val parts = groups.map { g -> part(g, spanners) }
            triplets = emptySet()
            val tempoAt0 = file.tempos.firstOrNull { it.first == 0L }?.second ?: file.tempos.firstOrNull()?.second ?: 500_000
            val tempoChanges = file.tempos.associate { (t, us) -> barAt(snap(t)) to us }
            val keyChanges = file.keys.associate { (t, k) -> barAt(snap(t)) to k }
            val infos = bars.mapIndexed { m, b ->
                MeasureInfo(
                    id = ids.next(),
                    time = if (b.newTime) b.time else null,
                    key = keyChanges[m] ?: if (m == 0) KeySignature.C_MAJOR else null,
                    tempo = if (m == 0) tempoOf(tempoAt0) else tempoChanges[m]?.let { us -> tempoOf(us).takeIf { us != tempoChangeBefore(m) } },
                    endBarline = if (m == bars.lastIndex) com.stave.notation.model.Barline.FINAL else com.stave.notation.model.Barline.NORMAL,
                )
            }
            return Score(
                // The title written in the file, else the file name.
                info = ScoreInfo(title = file.title ?: title ?: "Imported MIDI"),
                measures = infos,
                parts = parts,
                spanners = spanners,
            )
        }

        private fun tempoChangeBefore(m: Int): Int? = file.tempos.lastOrNull { barAt(snap(it.first)) < m }?.second
        private fun tempoOf(us: Int) = Tempo((60_000_000.0 / us).toInt().coerceIn(10, 400))

        private fun part(g: Group, ties: MutableList<Tie>): Part {
            val drums = g.channel == 9
            val program = file.programs[g.track to g.channel] ?: file.programs.entries.firstOrNull { it.key.second == g.channel }?.value ?: 0
            val def = if (drums) Instruments.byId("drum-kit") else Instruments.all.firstOrNull { it.program == program && !it.percussion }
            val keyboard = split && !drums && (program in 0..7 || program in 16..23 || def?.clefs?.size == 2)
            triplets = tripletBeats(g.notes)
            val notes = g.notes.map { n ->
                val s = snap(n.start)
                var e = snap(n.end)
                if (e <= s) e = gridAfter(s)
                Q(s, e, n.key, n.velocity)
            }
            // Pianos: right hand above middle C, left hand below.
            val byStaff: List<List<Q>> = if (keyboard) listOf(notes.filter { it.key >= 60 }, notes.filter { it.key < 60 }) else listOf(notes)
            val staves = byStaff.mapIndexed { si, ns ->
                val clef = when {
                    drums -> Clef.PERCUSSION
                    keyboard -> if (si == 0) Clef.TREBLE else Clef.BASS
                    def != null -> def.clefs.first()
                    ns.isNotEmpty() && ns.map { it.key }.average() < 55 -> Clef.BASS
                    else -> Clef.TREBLE
                }
                Staff(ids.next(), clef, measures(ns, drums, ties))
            }
            val name = file.trackNames[g.track]?.takeIf { it.isNotBlank() && file.notes.any { n -> n.track == g.track } } ?: def?.name ?: "Part"
            return Part(
                id = ids.next(), name = name, abbreviation = def?.abbreviation.orEmpty(), staves = staves,
                transposition = def?.transposition ?: com.stave.notation.model.Interval.UNISON,
                program = if (drums) 0 else program, instrument = def?.id.orEmpty(), family = def?.family ?: Family.OTHER,
                comfortable = def?.comfortable, professional = def?.professional, percussion = drums,
            )
        }

        // ------------------------------------------------------------ voices

        private class Span(val start: Fraction, var end: Fraction, val keys: MutableList<Int>, val velocity: Int)

        /**
         * Players (and Stave's own playback) let go a little early. A note that stops just short of
         * the next note or the next beat — by no more than a sixteenth or a third of its length — is held to it.
         */
        private fun legato(notes: List<Q>): List<Q> {
            val onsets = notes.map { it.start }.distinct().sorted()
            return notes.map { n ->
                val nextOnset = onsets.firstOrNull { it >= n.end }
                val bi = beatAt(n.end)
                val beatEdge = if (beats[bi].start == n.end) n.end else beats[bi].start + beats[bi].length
                val target = listOfNotNull(nextOnset, beatEdge).filter { it > n.end }.minOrNull() ?: return@map n
                if (target > barStarts.last()) return@map n
                val gap = target - n.end
                if (gap <= (n.end - n.start) / 3 || gap <= Fraction.of(1, 16)) Q(n.start, target, n.key, n.velocity) else n
            }
        }

        /** Chords (same start and end) into up to four voices; voice 1 is trimmed rather than crowded. */
        private fun voices(notes: List<Q>): List<List<Span>> {
            val chords = legato(notes).groupBy { it.start to it.end }.map { (k, v) -> Span(k.first, k.second, v.map { it.key }.distinct().sorted().toMutableList(), v.maxOf { it.velocity }) }
                .sortedWith(compareBy({ it.start }, { -it.end.num.toDouble() / it.end.den }))
            val voices = ArrayList<ArrayList<Span>>()
            chords.forEach { c ->
                val free = voices.firstOrNull { it.last().end <= c.start }
                when {
                    free != null -> free += c
                    voices.size < 4 -> voices += arrayListOf(c)
                    else -> {
                        // Too many lines: cut the earliest-ending one short here.
                        val v = voices.minBy { it.last().end }
                        v.last().end = c.start
                        if (v.last().end <= v.last().start) v.removeAt(v.lastIndex)
                        v += c
                    }
                }
            }
            return voices
        }

        private fun measures(notes: List<Q>, drums: Boolean, ties: MutableList<Tie>): List<MeasureContent> {
            val vs = voices(notes)
            val perBar = List(bars.size) { ArrayList<List<Event>>() }
            vs.forEachIndexed { vi, spans ->
                val events = timeline(spans, drums, ties, vi == 0)
                events.forEachIndexed { m, list -> if (vi == 0 || list.any { it is Chord }) perBar[m] += list }
            }
            return perBar.mapIndexed { m, voices ->
                if (voices.isEmpty()) MeasureContent(listOf(Voice(rests(bars[m].start, bars[m].time.measureLength, m, true))))
                else MeasureContent(voices.take(4).map { Voice(it) })
            }
        }

        private fun pitchOf(key: Int, drums: Boolean, bar: Int): Pitch =
            if (drums) DrumMap.pitch(DrumMap.sound(key) ?: DrumSound(key, "", "", 4))
            else Spelling.spell(key, keyAt(bar))

        private fun keyAt(bar: Int): KeySignature = file.keys.lastOrNull { barAt(snap(it.first)) <= bar }?.second ?: KeySignature.C_MAJOR

        /** A voice as events bar by bar: rests in the gaps, notes split (and tied) at bar lines and triplet beats. */
        private fun timeline(spans: List<Span>, drums: Boolean, ties: MutableList<Tie>, first: Boolean): List<List<Event>> {
            tuplets.clear()
            val out = List(bars.size) { ArrayList<Event>() }
            var pos = Fraction.ZERO
            fun fill(from: Fraction, to: Fraction) {
                var a = from
                while (a < to) {
                    val m = barAt(a)
                    val b = minOf(to, barStarts[m + 1])
                    if (b <= a) break
                    out[m] += rests(a, b - a, m, first)
                    a = b
                }
            }
            spans.forEach { s ->
                if (s.start > pos) fill(pos, s.start)
                var previous: Chord? = null
                pieces(s.start, s.end, notes = true).forEach { (a, d) ->
                    val m = barAt(a)
                    val chord = Chord(ids.next(), d, s.keys.map { Note(ids.next(), pitchOf(it, drums, m)) })
                    previous?.let { p -> p.notes.zip(chord.notes).forEach { (x, y) -> ties += Tie(ids.next(), x.id, y.id) } }
                    previous = chord
                    out[m] += chord
                }
                pos = maxOf(pos, s.end)
            }
            val last = barStarts.last()
            if (pos < last) fill(pos, last)
            return out
        }

        /** Rests in one bar from [start] for [len]: by the beat, in tuplets inside triplet beats. */
        private fun rests(start: Fraction, len: Fraction, m: Int, visible: Boolean): List<Event> =
            // (An empty bar gets its own tuplets; a voice clears them when it starts.)
            pieces(start, start + len).map { (_, d) -> Rest(ids.next(), d, visible = true) }

        /** Written values for a stretch: split at bar lines and at triplet beats, each piece one or more values. */
        private fun pieces(from: Fraction, to: Fraction, notes: Boolean = false): List<Pair<Fraction, Duration>> {
            val out = ArrayList<Pair<Fraction, Duration>>()
            var a = from
            while (a < to) {
                val m = barAt(a)
                val barEnd = barStarts[m + 1]
                val bi = beatAt(a)
                val beat = beats[bi]
                val beatEnd = beat.start + beat.length
                // A triplet beat is written in threes only where a note starts or ends inside it;
                // a note covering the whole beat stays a plain value.
                val inThrees = bi in triplets && (a > beat.start || to < beatEnd)
                val b = if (inThrees) minOf(to, beatEnd) else {
                    val next = (bi + 1 until beats.size).firstOrNull { k ->
                        val bk = beats[k]
                        bk.start >= barEnd || (k in triplets && to > bk.start && to < bk.start + bk.length)
                    }
                    minOf(to, barEnd, next?.let { beats[it].start } ?: barEnd)
                }
                if (b <= a) break // past the last bar: nothing more to write
                if (inThrees) {
                    val tuplet = tuplets.getOrPut(bi) { Tuplet(ids.next(), 3, 2, typeFor(beat.length / 2)) }
                    var x = a
                    runCatching { DurationMath.decompose((b - a) * Fraction.of(3, 2)) }.getOrDefault(emptyList()).forEach { d ->
                        out += x to Duration(d.type, d.dots, tuplet)
                        x += d.length * Fraction.of(2, 3)
                    }
                } else {
                    val time = bars[m].time
                    // A note starting on a beat is written as one value when one value fits (a dotted half at the start of a 4/4 bar).
                    val onBeat = beats[bi].start == a
                    val single = if (notes && onBeat) Duration.exactly(b - a)?.let { listOf(it) } else null
                    val durs = single ?: runCatching { DurationMath.restsFor(a - bars[m].start, b - a, time) }.getOrNull()
                        ?: runCatching { DurationMath.decompose(b - a) }.getOrDefault(emptyList())
                    var x = a
                    durs.forEach { d -> out += x to d; x += d.length }
                }
                a = b
            }
            return out
        }

        /** The tuplet of each triplet beat in the voice being built. */
        private val tuplets = HashMap<Int, Tuplet>()

        private fun typeFor(f: Fraction): DurationType = DurationType.entries.firstOrNull { it.length == f } ?: DurationType.EIGHTH
    }
}

private fun Fraction.toDouble(): Double = num.toDouble() / den
