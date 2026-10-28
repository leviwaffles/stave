package com.stave.notation.playback

import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.DrumMap
import com.stave.notation.model.ElementId
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.IdSource
import com.stave.notation.model.Jump
import com.stave.notation.model.Mark
import com.stave.notation.model.Marker
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Slur
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.Volta
import com.stave.notation.model.forInstruments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTest {
    private val ids = IdSource.counter(1000)
    private val q = Duration(DurationType.QUARTER)
    private val h = Duration(DurationType.HALF)
    private val ppq = Fraction.PPQ.toLong()

    private fun score(bars: Int = 4, tempo: Int = 120, time: TimeSignature = TimeSignature.FOUR_FOUR, pickup: Fraction? = null) =
        Scores.singleStaff(ids, ScoreInfo("T"), tempo = Tempo(tempo), measures = bars, time = time, pickup = pickup)

    /** Enters a chord [at] into bar [measure] (EnterEvent counts from the start of the score). */
    private fun Score.put(measure: Int, at: Fraction, d: Duration, vararg p: Pitch, id: ElementId = ids.next(), staff: Int = 0, part: Int = 0): Score {
        var start = at
        for (m in 0 until measure) start += lengthOf(m)
        return EnterEvent(parts[part].staves[staff].id, 0, start, d, p.toList(), EntryMode.OVERWRITE, id).apply(this)
    }

    private fun Score.chord(id: ElementId): Chord =
        parts.flatMap { it.staves }.flatMap { s -> s.measures.flatMap { m -> m.voices.flatMap { it.events } } }.first { it.id == id } as Chord

    private fun Score.withChord(id: ElementId, f: (Chord) -> Chord): Score {
        val loc = locate(id)!!
        return withStaff(loc.staff) { st ->
            st.copy(measures = st.measures.mapIndexed { m, c ->
                if (m != loc.measure) c else c.withVoice(loc.voice, c.voice(loc.voice).copy(events = c.voice(loc.voice).events.map { e -> if (e.id == id) f(e as Chord) else e }))
            })
        }
    }

    private fun Score.bar(m: Int, f: (MeasureInfo) -> MeasureInfo) = copy(measures = measures.mapIndexed { i, info -> if (i == m) f(info) else info })

    private fun c(octave: Int = 4) = Pitch(Step.C, 0, octave)
    private fun d() = Pitch(Step.D, 0, 4)
    private fun e() = Pitch(Step.E, 0, 4)

    @Test fun `quarter notes at 120 are half a second apart and slightly detached`() {
        var s = score(bars = 1)
        listOf(c(), d(), e(), c(5)).forEachIndexed { i, p -> s = s.put(0, Fraction.of(i, 4), q, p) }
        val perf = Interpreter.perform(s)
        assertEquals(listOf(60, 62, 64, 72), perf.notes.map { it.key })
        assertEquals(listOf(0L, ppq, 2 * ppq, 3 * ppq), perf.notes.map { it.start })
        assertEquals(0.5, perf.tempo.seconds(ppq), 1e-9)
        assertEquals(2.0, perf.durationSeconds, 1e-9)
        assertTrue(perf.notes.all { it.end - it.start in (ppq * 0.85).toLong() until ppq })
        assertEquals(Interpreter.DEFAULT_VELOCITY, perf.notes[0].velocity)
    }

    @Test fun `repeats, endings, and D_C_ al Fine unroll in playing order`() {
        // |: 0 1 [1. 2 :|] [2. 3] 4 5
        var s = score(bars = 6)
        s = s.bar(0) { it.copy(startRepeat = true) }
        s = s.bar(2) { it.copy(volta = Volta(listOf(1)), endBarline = Barline.REPEAT_END) }
        s = s.bar(3) { it.copy(volta = Volta(listOf(2))) }
        assertEquals(listOf(0, 1, 2, 0, 1, 3, 4, 5), Repeats.unroll(s))

        // A second repeat without a start sign goes back to just after the first.
        val t = s.bar(5) { it.copy(endBarline = Barline.REPEAT_END) }
        assertEquals(listOf(0, 1, 2, 0, 1, 3, 4, 5, 4, 5), Repeats.unroll(t))

        // 0 1(Fine) 2 3(D.C. al Fine): after the jump, play to Fine.
        var f = score(bars = 4)
        f = f.bar(1) { it.copy(jump = Jump.FINE) }.bar(3) { it.copy(jump = Jump.DC_AL_FINE) }
        assertEquals(listOf(0, 1, 2, 3, 0, 1), Repeats.unroll(f))

        // 0 1(segno) 2(To Coda) 3(D.S. al Coda) 4(coda) 5
        var g = score(bars = 6)
        g = g.bar(1) { it.copy(marker = Marker.SEGNO) }.bar(2) { it.copy(jump = Jump.TO_CODA) }
            .bar(3) { it.copy(jump = Jump.DS_AL_CODA) }.bar(4) { it.copy(marker = Marker.CODA) }
        assertEquals(listOf(0, 1, 2, 3, 1, 2, 4, 5), Repeats.unroll(g))

        // Three times through, and the performance repeats the notes each time.
        var r = score(bars = 2)
        r = r.bar(1) { it.copy(endBarline = Barline.REPEAT_END, repeatTimes = 3) }
        r = r.put(1, Fraction.ZERO, h, c())
        assertEquals(listOf(0, 1, 0, 1, 0, 1), Repeats.unroll(r))
        val perf = Interpreter.perform(r)
        assertEquals(3, perf.notes.size)
        assertEquals(listOf(4 * ppq, 12 * ppq, 20 * ppq), perf.notes.map { it.start })
        assertEquals(1 to Fraction.of(1, 4), perf.positionAt(12 * ppq + ppq))
        assertEquals(8 * ppq, perf.tickOf(0, from = 5 * ppq))
    }

    @Test fun `ties join notes and slurs play joined`() {
        var s = score(bars = 2)
        val a = ElementId(1); val b = ElementId(2)
        s = s.put(0, Fraction.of(1, 2), h, c(), id = a)
        s = s.put(1, Fraction.ZERO, h, c(), id = b)
        s = s.copy(spanners = listOf(Tie(ids.next(), s.chord(a).notes[0].id, s.chord(b).notes[0].id)))
        val perf = Interpreter.perform(s)
        assertEquals(1, perf.notes.size)
        val n = perf.notes[0]
        assertEquals(2 * ppq, n.start)
        assertTrue("held across the bar line", n.end > 5 * ppq)

        var l = score(bars = 1)
        val x = ElementId(3); val y = ElementId(4)
        l = l.put(0, Fraction.ZERO, q, c(), id = x).put(0, Fraction.of(1, 4), q, d(), id = y).put(0, Fraction.of(1, 2), q, e())
        l = l.copy(spanners = listOf(Slur(ids.next(), x, y)))
        val joined = Interpreter.perform(l).notes
        assertEquals(ppq, joined[0].end - joined[0].start)
        assertTrue(joined[2].end - joined[2].start < ppq)
    }

    @Test fun `dynamics, hairpins and accents set loudness`() {
        var s = score(bars = 2)
        val first = ElementId(10); val last = ElementId(11)
        (0 until 4).forEach { i -> s = s.put(0, Fraction.of(i, 4), q, c(), id = if (i == 0) first else ids.next()) }
        s = s.put(1, Fraction.ZERO, q, c(), id = last).put(1, Fraction.of(1, 4), q, c())
        s = s.copy(
            markings = listOf(Dynamic(ids.next(), first, DynamicType.P), Dynamic(ids.next(), last, DynamicType.F)),
            spanners = listOf(Hairpin(ids.next(), first, s.chord(s.parts[0].staves[0].measures[0].voice(0).events[3].id).id, true)),
        )
        val v = Interpreter.perform(s).notes.map { it.velocity }
        assertEquals(50, v[0])
        assertTrue("grows through the hairpin: $v", v[1] > v[0] && v[2] > v[1] && v[3] > v[2])
        assertEquals(92, v[4])
        assertEquals(92, v[5])

        var a = score(bars = 1)
        val acc = ElementId(12)
        a = a.put(0, Fraction.ZERO, q, c(), id = acc).put(0, Fraction.of(1, 4), q, c())
        a = a.withChord(acc) { it.copy(marks = listOf(Mark.ACCENT, Mark.STACCATO)) }
        val n = Interpreter.perform(a).notes
        assertEquals(Interpreter.DEFAULT_VELOCITY + 16, n[0].velocity)
        assertEquals(ppq / 2, n[0].end - n[0].start)
        assertEquals(Interpreter.DEFAULT_VELOCITY, n[1].velocity)
    }

    @Test fun `ornaments, grace notes, tremolo and arpeggio are played out`() {
        var s = score(bars = 1)
        val tr = ElementId(20); val mord = ElementId(21)
        s = s.put(0, Fraction.ZERO, q, c(), id = tr).put(0, Fraction.of(1, 4), q, e(), id = mord)
        s = s.withChord(tr) { it.copy(marks = listOf(Mark.TRILL)) }.withChord(mord) { it.copy(marks = listOf(Mark.MORDENT_LOWER)) }
        val notes = Interpreter.perform(s).notes
        val trill = notes.filter { it.chord == tr }.map { it.key }
        assertTrue(trill.size >= 6)
        assertEquals(listOf(60, 62, 60, 62), trill.take(4))
        assertEquals(listOf(64, 62, 64), notes.filter { it.chord == mord }.map { it.key })

        // An acciaccatura before a note steals a thirty-second from its start.
        var g = score(bars = 1)
        val main = ElementId(22)
        g = g.put(0, Fraction.ZERO, q, e(), id = main)
        val grace = Chord(ids.next(), Duration(DurationType.EIGHTH), listOf(com.stave.notation.model.Note(ids.next(), d())), grace = GraceType.ACCIACCATURA)
        g = g.withStaff(g.parts[0].staves[0].id) { st ->
            st.copy(measures = st.measures.mapIndexed { m, c -> if (m != 0) c else c.withVoice(0, c.voice(0).copy(events = listOf(grace) + c.voice(0).events)) })
        }
        val gn = Interpreter.perform(g).notes
        assertEquals(listOf(62, 64), gn.take(2).map { it.key })
        assertEquals(0L, gn[0].start)
        assertEquals(ppq / 8, gn[1].start)

        var t = score(bars = 1)
        val trem = ElementId(23); val arp = ElementId(24)
        t = t.put(0, Fraction.ZERO, q, c(), id = trem).put(0, Fraction.of(1, 4), q, c(), e(), Pitch(Step.G, 0, 4), id = arp)
        t = t.withChord(trem) { it.copy(tremolo = 2) }.withChord(arp) { it.copy(marks = listOf(Mark.ARPEGGIO)) }
        val tn = Interpreter.perform(t).notes
        assertEquals(4, tn.count { it.chord == trem }) // sixteenths
        val rolled = tn.filter { it.chord == arp }.sortedBy { it.key }
        assertTrue(rolled[0].start < rolled[1].start && rolled[1].start < rolled[2].start)
    }

    @Test fun `tempo marks, rit_ and fermatas shape time`() {
        var s = score(bars = 3, tempo = 60)
        s = s.bar(2) { it.copy(tempo = Tempo(120)) }
        val ferm = ElementId(30)
        s = s.put(0, Fraction.ZERO, q, c(), id = ferm)
        s = s.withChord(ferm) { it.copy(marks = listOf(Mark.FERMATA)) }
        val perf = Interpreter.perform(s)
        // A held quarter at 60 takes two seconds instead of one; the rest of the bar three.
        assertEquals(5.0, perf.tempo.seconds(4 * ppq), 1e-9)
        assertEquals(5.0 + 4.0, perf.tempo.seconds(8 * ppq), 1e-9)
        assertEquals(9.0 + 2.0, perf.tempo.seconds(12 * ppq), 1e-9)

        var r = score(bars = 3, tempo = 100)
        val rit = ElementId(31)
        r = r.put(1, Fraction.ZERO, q, c(), id = rit)
        r = r.copy(markings = listOf(TextMark(ids.next(), rit, "rit.", TextKind.TEMPO_CHANGE)))
        val slow = Interpreter.perform(r).tempo
        assertEquals(100.0, slow.qpmAt(ppq), 1e-9)
        assertTrue(slow.qpmAt(6 * ppq) < 100.0 && slow.qpmAt(6 * ppq) > 70.0)
        assertEquals(70.0, slow.qpmAt(11 * ppq + ppq / 2), 2.5) // nearly there by the last beat
        // Round trip between seconds and ticks.
        val t = 9 * ppq + 77
        assertEquals(t.toDouble(), slow.tickAt(slow.seconds(t)).toDouble(), 1.0)
    }

    @Test fun `metronome clicks follow the meter, pickups and count-in`() {
        val six = Interpreter.perform(score(bars = 2, time = TimeSignature(6, 8)))
        assertEquals(4, six.clicks.size)
        assertEquals(listOf(true, false, true, false), six.clicks.map { it.accent })

        val pickup = Interpreter.perform(score(bars = 2, pickup = Fraction.of(1, 4)))
        assertEquals(listOf(0L, ppq, 2 * ppq, 3 * ppq, 4 * ppq), pickup.clicks.map { it.tick })
        assertEquals(listOf(false, true, false, false, false), pickup.clicks.map { it.accent })

        val count = Interpreter.perform(score(bars = 2, tempo = 120)).countIn(4 * ppq)
        assertEquals(listOf(-2.0, -1.5, -1.0, -0.5), count.map { it.first })
        assertTrue(count[0].second)
    }

    @Test fun `drums play on channel 10 and parts get their own channels and sounds`() {
        var s = Scores.forInstruments(ids, ScoreInfo("B"), listOf("flute", "drum-kit", "violin"), measures = 1)
        val snare = DrumMap.kit.first { it.short == "Snare" }
        s = s.put(0, Fraction.ZERO, q, DrumMap.pitch(snare), part = 1)
        val perf = Interpreter.perform(s)
        assertEquals(listOf(0, 9, 1), perf.sounds.map { it.channel })
        assertEquals(listOf(73, 0, 40), perf.sounds.map { it.program })
        assertTrue(perf.sounds[1].percussion)
        assertEquals(38, perf.notes.single().key)
        assertEquals(9, perf.notes.single().channel)
    }
}
