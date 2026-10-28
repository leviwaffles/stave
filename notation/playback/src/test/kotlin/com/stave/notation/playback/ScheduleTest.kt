package com.stave.notation.playback

import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import com.stave.notation.model.forInstruments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTest {
    private val ids = IdSource.counter(1)
    private val q = Duration(DurationType.QUARTER)
    private val ppq = Fraction.PPQ.toLong()
    private val rate = 48_000

    /** Two bars of quarter notes C D E F G A B C at 120: one note every 24 000 frames. */
    private fun scale(): Score {
        var s = Scores.singleStaff(ids, ScoreInfo("S"), tempo = Tempo(120), measures = 2)
        val steps = listOf(Step.C, Step.D, Step.E, Step.F, Step.G, Step.A, Step.B, Step.C)
        steps.forEachIndexed { i, st ->
            s = EnterEvent(s.parts[0].staves[0].id, 0, Fraction.of(i, 4), q, listOf(Pitch(st, 0, if (i == 7) 5 else 4)), EntryMode.OVERWRITE, ids.next()).apply(s)
        }
        return s
    }

    private fun ons(events: List<SynthEvent>) = events.filterIsInstance<SynthEvent.NoteOn>()

    @Test fun `notes land on exact frames, piece by piece the same as all at once`() {
        val sched = Schedule(Interpreter.perform(scale()), rate, PlayOptions())
        val all = sched.between(0, 10 * rate.toLong())
        assertEquals((0 until 8).map { it * 24_000L }, ons(all).map { it.frame })
        assertEquals(8, all.count { it is SynthEvent.NoteOff })
        assertEquals(4L * rate, sched.endFrame)
        // Asking in 10 ms pieces gives the same events.
        val pieces = (0 until 500).flatMap { sched.between(it * 480L, (it + 1) * 480L) }
        assertEquals(all, pieces)
        assertEquals(2 * ppq, sched.tickAt(rate.toLong()))
    }

    @Test fun `start, tempo, count-in and metronome`() {
        val perf = Interpreter.perform(scale())
        val half = Schedule(perf, rate, PlayOptions(fromTick = 4 * ppq, tempoScale = 0.5, countIn = true, metronome = true))
        val ev = half.between(0, 20L * rate)
        // A bar of count-in at half speed takes four seconds, then the second bar.
        val clicks = ev.filterIsInstance<SynthEvent.Click>()
        assertEquals((0 until 8).map { it * 48_000L }, clicks.map { it.frame })
        assertEquals(listOf(true, false, false, false, true, false, false, false), clicks.map { it.accent })
        assertEquals(listOf(67, 69, 71, 72), ons(ev).map { it.key })
        assertEquals(4L * rate, ons(ev).first().frame)
        assertEquals(4 * ppq, half.tickAt(rate.toLong()))
    }

    @Test fun `a loop plays over and over and cuts notes at the loop point`() {
        val perf = Interpreter.perform(scale())
        val sched = Schedule(perf, rate, PlayOptions(fromTick = 3 * ppq, loop = 2 * ppq..4 * ppq))
        assertNull(sched.endFrame)
        val ev = sched.between(0, 3L * rate)
        // F, then E F E F … (each loop is one second).
        assertEquals(listOf(65, 64, 65, 64, 65, 64), ons(ev).map { it.key })
        assertEquals(listOf(0L, 24_000L, 48_000L, 72_000L, 96_000L, 120_000L), ons(ev).map { it.frame })
        assertEquals(3 * ppq + ppq / 2, sched.tickAt(12_000))
        assertEquals(2 * ppq, sched.tickAt(24_000))
        val offs = ev.filterIsInstance<SynthEvent.NoteOff>()
        assertTrue(offs.all { off -> ons(ev).any { it.key == off.key && it.frame < off.frame } })
    }

    @Test fun `mute and solo choose the parts that sound`() {
        var s = Scores.forInstruments(ids, ScoreInfo("D"), listOf("flute", "violin"), measures = 1)
        s = EnterEvent(s.parts[0].staves[0].id, 0, Fraction.ZERO, q, listOf(Pitch(Step.C, 0, 5)), EntryMode.OVERWRITE, ids.next()).apply(s)
        s = EnterEvent(s.parts[1].staves[0].id, 0, Fraction.ZERO, q, listOf(Pitch(Step.G, 0, 4)), EntryMode.OVERWRITE, ids.next()).apply(s)
        val perf = Interpreter.perform(s)
        fun keys(o: PlayOptions) = ons(Schedule(perf, rate, o).between(0, rate.toLong())).map { it.key }.sorted()
        assertEquals(listOf(67, 72), keys(PlayOptions()))
        assertEquals(listOf(67), keys(PlayOptions(mixer = listOf(Strip(mute = true)))))
        assertEquals(listOf(72), keys(PlayOptions(mixer = listOf(Strip(solo = true), Strip()))))
        val setup = Schedule(perf, rate, PlayOptions(mixer = listOf(Strip(volume = 0.5f, pan = -1f)))).setup()
        assertEquals(SynthEvent.Program(0, 0, 73, false), setup[0])
        assertEquals(SynthEvent.Level(0, 0, 0.5f, -1f), setup[1])
    }
}
