package com.stave.notation.playback

import com.stave.notation.model.Chord
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Mark
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.Slur
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a score into a [Performance]: what a player would do with the page. Repeats are
 * unrolled; dynamics and hairpins set loudness; articulations set length and weight; ties join
 * notes; grace notes, trills, mordents, turns, tremolos and arpeggios are played out; tempo
 * marks, rit./accel. and fermatas shape the tempo.
 */
object Interpreter {
    /** Loudness for each dynamic: the level it sets, and a one-off level for the note it is on. */
    fun velocity(d: DynamicType): Pair<Int?, Int?> = when (d) {
        DynamicType.PPPP -> 16 to null
        DynamicType.PPP -> 24 to null
        DynamicType.PP -> 36 to null
        DynamicType.P -> 50 to null
        DynamicType.MP -> 64 to null
        DynamicType.MF -> 78 to null
        DynamicType.F -> 92 to null
        DynamicType.FF -> 106 to null
        DynamicType.FFF -> 116 to null
        DynamicType.FFFF -> 124 to null
        DynamicType.N -> 8 to null
        DynamicType.FP -> 50 to 92
        DynamicType.SFP, DynamicType.SFZP -> 50 to 112
        DynamicType.SF, DynamicType.SFZ, DynamicType.FZ -> null to 112
        DynamicType.RF, DynamicType.RFZ -> null to 104
        DynamicType.SFFZ -> null to 122
    }

    const val DEFAULT_VELOCITY = 78
    const val DRUM_CHANNEL = 9

    fun perform(score: Score): Performance = Run(score).build()

    /** Each part's channel and sound: drums on channel 10 (9 counting from 0), the rest in turn on the other 15. */
    fun sounds(score: Score): List<PartSound> {
        val free = (0..15).filter { it != DRUM_CHANNEL }
        var next = 0
        return score.parts.map { p ->
            if (p.percussion) PartSound(DRUM_CHANNEL, 0, true)
            else PartSound(free[next++ % free.size], p.program.coerceIn(0, 127), false)
        }
    }
}

private class Run(val score: Score) {
    private val ppq = Fraction.PPQ.toLong()
    private val thirtySecond = ppq / 8

    val bars: List<PlayedBar> = run {
        var t = 0L
        Repeats.unroll(score).map { m -> PlayedBar(m, t, score.lengthOf(m).toTicksRounded()).also { t += it.length } }
    }

    val sounds: List<PartSound> = Interpreter.sounds(score)

    /** One played instance of an event. */
    class Occ(val part: Int, val event: Event, val tick: Long, val length: Long, val measure: Int)

    private val occurrences = HashMap<ElementId, MutableList<Occ>>()
    /** Per played bar, per part, per staff, per voice: the timed events. */
    private class VoiceRun(val part: Int, val bar: PlayedBar, val events: List<Pair<Fraction, Event>>)
    private val voiceRuns = ArrayList<VoiceRun>()

    init {
        bars.forEach { bar ->
            score.parts.forEachIndexed { pi, part ->
                part.staves.forEach { staff ->
                    staff.measures[bar.measure].voices.forEach { voice ->
                        val timed = voice.timed()
                        voiceRuns += VoiceRun(pi, bar, timed)
                        timed.forEach { (pos, e) ->
                            occurrences.getOrPut(e.id) { ArrayList() } +=
                                Occ(pi, e, bar.start + pos.toTicksRounded(), e.duration.length.toTicksRounded(), bar.measure)
                        }
                    }
                }
            }
        }
    }

    /** The first played instance of [id] at or after [tick]. */
    private fun next(id: ElementId, tick: Long): Occ? = occurrences[id]?.firstOrNull { it.tick >= tick }

    // ------------------------------------------------------------------ loudness

    private class Level(val tick: Long, val held: Int?, val once: Int?)
    private class Ramp(val from: Long, val to: Long, val start: Int, val end: Int)

    private val levels: Array<MutableList<Level>> = Array(score.parts.size) { ArrayList() }
    private val ramps: Array<MutableList<Ramp>> = Array(score.parts.size) { ArrayList() }

    private fun heldAt(part: Int, tick: Long): Int =
        levels[part].lastOrNull { it.tick <= tick && it.held != null }?.held ?: Interpreter.DEFAULT_VELOCITY

    private fun buildLoudness() {
        score.markings.filterIsInstance<Dynamic>().forEach { d ->
            val (held, once) = Interpreter.velocity(d.level)
            occurrences[d.event]?.forEach { o -> levels[o.part] += Level(o.tick, held, once) }
        }
        levels.forEach { it.sortBy { l -> l.tick } }
        score.spanners.filterIsInstance<Hairpin>().forEach { h ->
            occurrences[h.from]?.forEach { start ->
                val end = next(h.to, start.tick) ?: return@forEach
                val part = start.part
                // A hairpin ends where the next dynamic is written, or after its last note.
                val landing = levels[part].firstOrNull { it.held != null && it.tick in end.tick..end.tick + ppq && it.tick > start.tick }
                val to = landing?.tick ?: (end.tick + end.length)
                if (to <= start.tick) return@forEach
                val from = heldAt(part, start.tick)
                val target = landing?.held ?: (from + if (h.crescendo) 20 else -20).coerceIn(8, 127)
                ramps[part] += Ramp(start.tick, to, from, target)
                if (landing == null) {
                    levels[part] += Level(to, target, null)
                    levels[part].sortBy { it.tick }
                }
            }
        }
    }

    private fun velocityAt(part: Int, tick: Long): Int {
        levels[part].lastOrNull { it.tick == tick && it.once != null }?.let { return it.once!! }
        ramps[part].firstOrNull { tick >= it.from && tick < it.to }?.let { r ->
            val f = (tick - r.from).toDouble() / (r.to - r.from)
            return (r.start + (r.end - r.start) * f).roundToInt()
        }
        return heldAt(part, tick)
    }

    // ------------------------------------------------------------------ phrasing

    /** Ticks inside a slur (up to its last note), by part: notes there are played joined. */
    private val legato: Array<MutableList<LongRange>> = Array(score.parts.size) { ArrayList() }
    /** Tie start note -> tie end note. */
    private val ties = score.spanners.filterIsInstance<Tie>().associate { it.from to it.to }

    private fun buildSlurs() {
        score.spanners.filterIsInstance<Slur>().forEach { s ->
            occurrences[s.from]?.forEach { start ->
                val end = next(s.to, start.tick) ?: return@forEach
                legato[start.part] += start.tick until end.tick
            }
        }
    }

    private fun lengthFactor(part: Int, chord: Chord, tick: Long): Double {
        val marks = chord.marks
        return when {
            Mark.STACCATISSIMO in marks -> 0.25
            Mark.STACCATO in marks -> if (Mark.TENUTO in marks) 0.75 else 0.5
            Mark.MARCATO in marks -> 0.75
            Mark.TENUTO in marks -> 1.0
            legato[part].any { tick in it } -> 1.0
            else -> 0.92
        }
    }

    private fun accent(chord: Chord): Int = when {
        Mark.MARCATO in chord.marks -> 24
        Mark.ACCENT in chord.marks -> 16
        Mark.STACCATISSIMO in chord.marks -> 6
        else -> 0
    }

    // ------------------------------------------------------------------ notes

    private class Building(val part: Int, val channel: Int, val key: Int, val velocity: Int, val start: Long, var end: Long, val chord: ElementId)

    private val built = ArrayList<Building>()
    /** Notes waiting for the note their tie leads to, keyed by that note's id. */
    private val openTies = HashMap<ElementId, Building>()

    private fun add(part: Int, key: Int, velocity: Int, start: Long, end: Long, chord: ElementId): Building {
        val b = Building(part, sounds[part].channel, key.coerceIn(0, 127), velocity.coerceIn(1, 127), start, max(end, start + 1), chord)
        built += b
        return b
    }

    private fun buildNotes() {
        voiceRuns.forEach { run ->
            // Group grace notes with the note they belong to.
            class Item(val pos: Fraction, val event: Event, val before: List<Chord>, val after: MutableList<Chord> = ArrayList())
            val items = ArrayList<Item>()
            val before = ArrayList<Chord>()
            run.events.forEach { (pos, e) ->
                if (e is Chord && e.grace == GraceType.AFTER && items.lastOrNull()?.event is Chord) { items.last().after += e; return@forEach }
                if (e is Chord && e.grace != null) { before += e; return@forEach }
                items += Item(pos, e, before.toList()); before.clear()
            }
            // Grace notes left at the end of a voice play just before the bar line.
            before.forEachIndexed { i, g ->
                val t = run.bar.end - (before.size - i) * thirtySecond
                g.notes.forEach { n -> add(run.part, n.pitch.midi, velocityAt(run.part, t) - 10, t, t + thirtySecond, g.id) }
            }
            items.forEach { item ->
                val chord = item.event as? Chord ?: return@forEach
                var start = run.bar.start + item.pos.toTicksRounded()
                var length = chord.duration.length.toTicksRounded()
                val written = start
                // Before-grace notes take their time from the start of the main note.
                if (item.before.isNotEmpty()) {
                    val each = if (item.before.size == 1 && item.before[0].grace == GraceType.APPOGGIATURA) length / 2
                    else min(thirtySecond, length / (2 * item.before.size))
                    item.before.forEach { g ->
                        g.notes.forEach { n -> add(run.part, n.pitch.midi, velocityAt(run.part, written) - 8, start, start + each, g.id) }
                        start += each
                        length -= each
                    }
                }
                // After-grace notes take theirs from its end.
                if (item.after.isNotEmpty()) {
                    val each = min(thirtySecond, length / (2 * item.after.size))
                    length -= each * item.after.size
                    var t = start + length
                    item.after.forEach { g ->
                        g.notes.forEach { n -> add(run.part, n.pitch.midi, velocityAt(run.part, written) - 8, t, t + each, g.id) }
                        t += each
                    }
                }
                play(run.part, run.bar.measure, chord, start, length, velocityAt(run.part, written) + accent(chord), written)
            }
        }
    }

    private fun play(part: Int, measure: Int, chord: Chord, start: Long, length: Long, velocity: Int, written: Long) {
        val sounding = max(1L, (length * lengthFactor(part, chord, written)).toLong())
        val ornament = chord.marks.firstOrNull { it == Mark.TRILL || it == Mark.MORDENT || it == Mark.MORDENT_LOWER || it == Mark.TURN }
        when {
            chord.tremolo > 0 -> {
                val step = max(thirtySecond / 2, ppq shr chord.tremolo)
                var t = start
                while (t < start + length) {
                    val e = min(start + length, t + step)
                    chord.notes.forEach { n -> add(part, n.pitch.midi, velocity, t, t + max(1L, ((e - t) * 0.9).toLong()), chord.id) }
                    t = e
                }
            }
            ornament != null -> chord.notes.forEach { n -> ornament(part, measure, chord, n.pitch, ornament, start, length, sounding, velocity) }
            else -> {
                val roll = if (Mark.ARPEGGIO in chord.marks) min(ppq / 16, length / (2 * chord.notes.size)) else 0L
                chord.sorted.forEachIndexed { i, n ->
                    val tied = openTies.remove(n.id)
                    val onward = ties[n.id]
                    val end = start + if (onward != null) length else sounding
                    if (tied != null) {
                        tied.end = end
                        if (onward != null) openTies[onward] = tied
                    } else {
                        val s = start + i * roll
                        val b = add(part, n.pitch.midi, velocity, s, max(end, s + 1), chord.id)
                        if (onward != null) openTies[onward] = b
                    }
                }
            }
        }
    }

    /** The scale note [steps] above (or below) [pitch] in the key of [measure]. */
    private fun neighbour(pitch: Pitch, steps: Int, measure: Int): Int {
        val key = score.keyAt(measure)
        val d = pitch.diatonic + steps
        val step = com.stave.notation.model.Step.entries[Math.floorMod(d, 7)]
        return Pitch(step, key.alterFor(step), Math.floorDiv(d, 7)).midi
    }

    private fun ornament(part: Int, measure: Int, chord: Chord, pitch: Pitch, mark: Mark, start: Long, length: Long, sounding: Long, velocity: Int) {
        val main = pitch.midi
        val end = start + sounding
        val q = min(thirtySecond, length / 4).coerceAtLeast(1)
        fun note(key: Int, from: Long, to: Long) { if (to > from) add(part, key, velocity, from, to, chord.id) }
        when (mark) {
            Mark.TRILL -> {
                val upper = neighbour(pitch, 1, measure)
                var t = start
                var up = false
                while (t < end) {
                    val e = min(end, t + q)
                    note(if (up) upper else main, t, e)
                    up = !up
                    t = e
                }
            }
            Mark.MORDENT, Mark.MORDENT_LOWER -> {
                val other = neighbour(pitch, if (mark == Mark.MORDENT) 1 else -1, measure)
                note(main, start, start + q)
                note(other, start + q, start + 2 * q)
                note(main, start + 2 * q, end)
            }
            else -> { // turn: upper, main, lower, main
                val each = max(1L, sounding / 4)
                val keys = listOf(neighbour(pitch, 1, measure), main, neighbour(pitch, -1, measure), main)
                keys.forEachIndexed { i, k -> note(k, start + i * each, if (i == 3) end else start + (i + 1) * each) }
            }
        }
    }

    // ------------------------------------------------------------------ tempo

    private enum class Change { SLOWER, FASTER, RESET }

    private fun buildTempo(): TempoMap {
        if (bars.isEmpty()) return TempoMap(listOf(TempoMap.Point(0, 120.0)))
        fun base(measure: Int) = score.tempoAt(measure)?.quartersPerMinute?.let { it.num.toDouble() / it.den } ?: 120.0

        // Gradual changes from rit./rall./accel. text; a tempo mark or "a tempo" resets them.
        val changes = ArrayList<Pair<Long, Change>>()
        score.markings.filterIsInstance<TextMark>().filter { it.kind == TextKind.TEMPO_CHANGE }.forEach { t ->
            val text = t.text.lowercase()
            val change = when {
                "a tempo" in text || "tempo i" in text || "tempo primo" in text -> Change.RESET
                "rit" in text || "rall" in text || "allarg" in text || "slow" in text -> Change.SLOWER
                "accel" in text || "string" in text || "faster" in text -> Change.FASTER
                else -> null
            } ?: return@forEach
            occurrences[t.event]?.forEach { changes += it.tick to change }
        }
        bars.forEach { b -> if (score.measures[b.measure].tempo != null) changes += b.start to Change.RESET }
        changes.sortBy { it.first }

        // The factor at a tick: ramp to 70% (rit.) or 130% (accel.) over the rest of the bar and the next.
        class Segment(val tick: Long, val from: Double, val to: Double, val until: Long)
        val segments = ArrayList<Segment>()
        fun factorAt(tick: Long): Double {
            val s = segments.lastOrNull { it.tick <= tick } ?: return 1.0
            if (tick >= s.until) return s.to
            return s.from + (s.to - s.from) * (tick - s.tick).toDouble() / (s.until - s.tick)
        }
        changes.forEach { (tick, change) ->
            val now = factorAt(tick)
            val bi = bars.indexOfLast { it.start <= tick }
            val rampEnd = bars.getOrNull(bi + 1)?.end ?: bars[bi].end
            segments += when (change) {
                Change.RESET -> Segment(tick, 1.0, 1.0, tick)
                Change.SLOWER -> Segment(tick, now, 0.7, rampEnd)
                Change.FASTER -> Segment(tick, now, 1.3, rampEnd)
            }
        }

        // Fermatas hold their notes about twice as long: the whole band waits.
        val holds = ArrayList<LongRange>()
        occurrences.values.flatten().filter { Mark.FERMATA in it.event.marks && it.length > 0 }.forEach { holds += it.tick until it.tick + it.length }
        fun held(tick: Long) = holds.any { tick in it }

        val breaks = sortedSetOf(0L)
        bars.forEach { breaks += it.start }
        segments.forEach { s ->
            breaks += s.tick
            var t = s.tick
            while (t < s.until) { breaks += t; t += thirtySecond * 2 }
            breaks += s.until
        }
        holds.forEach { breaks += it.first; breaks += it.last + 1 }

        val points = ArrayList<TempoMap.Point>()
        breaks.filter { it < bars.last().end }.forEach { t ->
            val measure = bars[bars.indexOfLast { it.start <= t }].measure
            val qpm = base(measure) * factorAt(t) * (if (held(t)) 0.5 else 1.0)
            if (points.lastOrNull()?.qpm != qpm) points += TempoMap.Point(t, qpm)
        }
        if (points.isEmpty()) points += TempoMap.Point(0, base(bars[0].measure))
        return TempoMap(points)
    }

    // ------------------------------------------------------------------ metronome

    fun meterOf(measure: Int): Meter {
        val time = score.timeAt(measure)
        return Meter(time.measureLength.toTicksRounded(), time.beatBoundaries().map { it.toTicksRounded() })
    }

    private fun buildClicks(): List<Click> {
        val clicks = ArrayList<Click>()
        bars.forEach { bar ->
            val meter = meterOf(bar.measure)
            // A pickup bar is the end of a full bar: its beats line up with the bar's end.
            val offset = if (bar.measure == 0 && bar.length < meter.length) meter.length - bar.length else 0L
            meter.beats.filter { it >= offset && it - offset < bar.length }.forEach { b ->
                clicks += Click(bar.start + b - offset, b == 0L)
            }
        }
        return clicks
    }

    fun build(): Performance {
        buildLoudness()
        buildSlurs()
        buildNotes()
        val notes = built.map { PlayedNote(it.part, it.channel, it.key, it.velocity, it.start, it.end, it.chord) }.sortedBy { it.start }
        return Performance(notes, bars, buildTempo(), buildClicks(), sounds, ::meterOf)
    }
}
